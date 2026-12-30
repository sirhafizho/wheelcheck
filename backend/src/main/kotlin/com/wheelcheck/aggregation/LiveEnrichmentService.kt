package com.wheelcheck.aggregation

import com.wheelcheck.common.AccessLevel
import com.wheelcheck.place.Place
import com.wheelcheck.place.PlaceDto
import com.wheelcheck.place.PlaceRepository
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.PrecisionModel
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.cos

/**
 * Live enrichment service that queries external data sources (Overpass) in parallel
 * or on-demand for unseeded regions (e.g. Germany / global).
 *
 * Uses a 10-minute grid cache and selective persistence outside Malaysia on a dedicated
 * background executor so HTTP responses stay fast and never hold DB transactions open.
 */
@Service
class LiveEnrichmentService(
    private val osmAdapter: OsmOverpassAdapter,
    private val placeRepository: PlaceRepository,
    private val eventPublisher: ApplicationEventPublisher? = null
) {
    data class PlacesEnrichedEvent(val savedCount: Int)
    private val logger = LoggerFactory.getLogger(LiveEnrichmentService::class.java)
    private val geometryFactory = GeometryFactory(PrecisionModel(), 4326)
    private val bgExecutor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "wheelcheck-shadow-enrich").apply { isDaemon = true }
    }

    private val cache = ConcurrentHashMap<String, CachedResult>()
    private val cacheTtlMs = TimeUnit.MINUTES.toMillis(10)
    private val gridSizeDegrees = 0.02 // ~2km grid cells

    data class CachedResult(
        val timestamp: Long,
        val places: List<ExternalPlace>
    )

    private val enrichedRecently = ConcurrentHashMap<String, Long>()
    private val enrichCooldownMs = TimeUnit.MINUTES.toMillis(10)

    /**
     * Fetch live places from the grid cache or fast Overpass query (for unseeded areas),
     * and schedule selective persistence asynchronously off the request thread.
     */
    fun fetchLiveCandidates(lat: Double, lng: Double, radiusMeters: Int): List<PlaceDto> {
        if (!GeoRegionResolver.isSaneCoordinate(lat, lng)) {
            return emptyList()
        }
        val cappedRadius = radiusMeters.coerceIn(200, 2000)
        val bbox = radiusToBbox(lat, lng, cappedRadius)
        val cacheKey = bboxToGridKey(bbox)

        val now = System.currentTimeMillis()
        val cached = cache[cacheKey]
        val externalPlaces = if (cached != null && (now - cached.timestamp) < cacheTtlMs) {
            cached.places
        } else {
            val fetched = try {
                osmAdapter.fetchLivePlaces(bbox)
            } catch (e: Exception) {
                logger.debug("Live Overpass skipped for $cacheKey: ${e.message}")
                emptyList()
            }
            cache[cacheKey] = CachedResult(now, fetched)
            if (fetched.isNotEmpty()) {
                val lastEnriched = enrichedRecently[cacheKey]
                if (lastEnriched == null || (now - lastEnriched) >= enrichCooldownMs) {
                    enrichedRecently[cacheKey] = now
                    CompletableFuture.runAsync({ shadowSaveInternal(fetched) }, bgExecutor)
                }
            }
            fetched
        }

        return externalPlaces.map { it.toDto() }
    }

    /**
     * Trigger background shadow enrichment without blocking the caller.
     * Throttled per grid cell to avoid hammering OSM on every map move.
     */
    @Async
    fun triggerShadowEnrichAsync(lat: Double, lng: Double, radiusMeters: Int) {
        if (!GeoRegionResolver.isSaneCoordinate(lat, lng)) {
            return
        }
        val bbox = radiusToBbox(lat, lng, radiusMeters.coerceIn(200, 5000))
        val cacheKey = bboxToGridKey(bbox)

        val now = System.currentTimeMillis()
        val lastEnriched = enrichedRecently[cacheKey]
        if (lastEnriched != null && (now - lastEnriched) < enrichCooldownMs) {
            return
        }
        enrichedRecently[cacheKey] = now

        try {
            val cached = cache[cacheKey]
            val externalPlaces = if (cached != null && (now - cached.timestamp) < cacheTtlMs) {
                cached.places
            } else {
                val fetched = if (MalaysiaGeoUtils.isWithinMalaysia(lat, lng)) {
                    osmAdapter.fetchPlaces(bbox)
                } else {
                    osmAdapter.fetchLivePlaces(bbox)
                }
                cache[cacheKey] = CachedResult(now, fetched)
                fetched
            }
            shadowSaveInternal(externalPlaces)
        } catch (e: Exception) {
            logger.debug("Background enrichment skipped for $cacheKey: ${e.message}")
        }
    }

    /**
     * Merge DB results with live results, deduplicating by externalId or name+proximity.
     */
    fun mergeAndDedupe(dbPlaces: List<PlaceDto>, livePlaces: List<PlaceDto>): List<PlaceDto> {
        if (livePlaces.isEmpty()) return dbPlaces

        val merged = dbPlaces.toMutableList()
        val dbIds = dbPlaces.map { it.id }.toSet()
        val dbNames = dbPlaces.map { it.name.lowercase().replace(" ", "") }.toSet()
        val dbCoords = dbPlaces.map { Pair(it.latitude, it.longitude) }

        for (livePlace in livePlaces) {
            if (livePlace.id in dbIds) continue
            val normalizedName = livePlace.name.lowercase().replace(" ", "")
            if (normalizedName in dbNames) continue

            val tooClose = dbCoords.any { (lat, lng) ->
                haversineDistance(lat, lng, livePlace.latitude, livePlace.longitude) < 50
            }
            if (tooClose) continue

            merged.add(livePlace)
        }

        return merged
    }

    internal fun hasExplicitAccessibilityData(ep: ExternalPlace): Boolean {
        return ep.wheelchairAccess != WheelchairAccess.UNKNOWN ||
            ep.hasAccessibleToilet != null ||
            ep.hasTactilePaving != null ||
            !ep.osmEntranceWheelchair.isNullOrBlank() ||
            ep.osmKerbTactile != null ||
            !ep.rawTags["ramp:wheelchair"].isNullOrBlank()
    }

    @Async
    fun shadowSaveAsync(externalPlaces: List<ExternalPlace>) {
        shadowSaveInternal(externalPlaces)
    }

    private fun shadowSaveInternal(externalPlaces: List<ExternalPlace>) {
        if (externalPlaces.isEmpty()) return
        var saved = 0
        var skipped = 0
        val maxSavePerBatch = 100

        val existingOsmIds: Set<String>? = try {
            externalPlaces
                .map { it.externalId }
                .chunked(500)
                .flatMap { chunk -> placeRepository.findExistingOsmIds(chunk) }
                .toHashSet()
        } catch (_: Exception) {
            null
        }

        for (ep in externalPlaces) {
            if (saved >= maxSavePerBatch) break
            try {
                if (!GeoRegionResolver.isSaneCoordinate(ep.latitude, ep.longitude)) {
                    skipped++
                    continue
                }

                val geo = GeoRegionResolver.resolve(ep.latitude, ep.longitude, ep.rawTags)
                val countryCode = ep.countryCode ?: geo.countryCode

                // Selective persistence outside MY: only persist explicitly accessibility-tagged venues
                if (countryCode != "MY" && !hasExplicitAccessibilityData(ep)) {
                    skipped++
                    continue
                }

                val alreadyExists = if (existingOsmIds != null) {
                    ep.externalId in existingOsmIds
                } else {
                    placeRepository.findByOsmId(ep.externalId) != null
                }
                if (alreadyExists) {
                    skipped++
                    continue
                }

                val deterministicId = UUID.nameUUIDFromBytes(ep.externalId.toByteArray())
                if (placeRepository.existsById(deterministicId)) {
                    skipped++
                    continue
                }

                val nearby = placeRepository.findNearby(ep.latitude, ep.longitude, 50, 5)
                val nameMatch = nearby.any { it.name.equals(ep.name, ignoreCase = true) }
                if (nameMatch) {
                    skipped++
                    continue
                }

                val point = geometryFactory.createPoint(Coordinate(ep.longitude, ep.latitude))
                val place = Place(
                    id = deterministicId,
                    name = ep.name,
                    nameMs = ep.nameMs,
                    location = point,
                    address = ep.address,
                    city = ep.city.ifBlank { geo.city },
                    state = ep.state ?: geo.state,
                    countryCode = countryCode,
                    country = ep.country ?: geo.country,
                    category = ep.category,
                    accessibilityLevel = ep.wheelchairAccess.toAccessLevel(),
                    osmId = ep.externalId,
                    dataSource = ep.sourceType.name,
                    osmWheelchairTag = ep.rawTags["wheelchair"],
                    osmToiletAccessible = ep.hasAccessibleToilet,
                    osmTactilePaving = ep.hasTactilePaving,
                    osmDescription = ep.description,
                    osmSurface = ep.osmSurface,
                    osmIncline = ep.osmIncline,
                    osmEntranceWheelchair = ep.osmEntranceWheelchair,
                    osmKerbTactile = ep.osmKerbTactile,
                    createdAt = Instant.now(),
                    updatedAt = Instant.now()
                )
                placeRepository.save(place)
                saved++
            } catch (e: Exception) {
                logger.warn("Shadow save failed for ${ep.name}: ${e.message}")
            }
        }

        if (saved > 0) {
            logger.info("Shadow enrichment: saved $saved new places, skipped $skipped")
            eventPublisher?.publishEvent(PlacesEnrichedEvent(saved))
        }
    }

    private fun radiusToBbox(lat: Double, lng: Double, radiusMeters: Int): BoundingBox {
        val latDelta = radiusMeters / 111_320.0
        val cosLat = cos(Math.toRadians(lat)).coerceAtLeast(0.1)
        val lngDelta = radiusMeters / (111_320.0 * cosLat)
        return BoundingBox(
            south = (lat - latDelta).coerceIn(-85.0, 85.0),
            west = (lng - lngDelta).coerceIn(-180.0, 180.0),
            north = (lat + latDelta).coerceIn(-85.0, 85.0),
            east = (lng + lngDelta).coerceIn(-180.0, 180.0)
        )
    }

    private fun bboxToGridKey(bbox: BoundingBox): String {
        val gridLat = (bbox.south / gridSizeDegrees).toInt()
        val gridLng = (bbox.west / gridSizeDegrees).toInt()
        val gridLatEnd = (bbox.north / gridSizeDegrees).toInt()
        val gridLngEnd = (bbox.east / gridSizeDegrees).toInt()
        return "$gridLat,$gridLng-$gridLatEnd,$gridLngEnd"
    }

    private fun haversineDistance(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val R = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            Math.sin(dLng / 2) * Math.sin(dLng / 2)
        val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
        return R * c
    }

    private fun ExternalPlace.toDto(): PlaceDto {
        val geo = GeoRegionResolver.resolve(latitude, longitude, rawTags)
        return PlaceDto(
            id = UUID.nameUUIDFromBytes(externalId.toByteArray()),
            name = name,
            nameMs = nameMs,
            latitude = latitude,
            longitude = longitude,
            address = address,
            city = city.ifBlank { geo.city },
            state = state ?: geo.state,
            countryCode = countryCode ?: geo.countryCode,
            country = country ?: geo.country,
            category = category,
            accessibilityLevel = wheelchairAccess.toAccessLevel(),
            reviewCount = 0,
            createdAt = Instant.now(),
            isLive = true,
            dataSource = sourceType.name,
            description = description,
            osmWheelchairTag = rawTags["wheelchair"],
            osmToiletAccessible = hasAccessibleToilet,
            osmTactilePaving = hasTactilePaving,
            osmSurface = rawTags["surface"],
            osmIncline = rawTags["incline"],
            osmEntranceWheelchair = rawTags["entrance:wheelchair"] ?: rawTags["_entrance_wheelchair"],
            osmKerbTactile = (rawTags["kerb:tactile_paving"] ?: rawTags["_kerb"])?.let { it == "yes" }
        )
    }

    fun evictStaleCache() {
        val now = System.currentTimeMillis()
        cache.entries.removeIf { (now - it.value.timestamp) > cacheTtlMs }
    }
}
