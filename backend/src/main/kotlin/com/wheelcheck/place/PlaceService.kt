package com.wheelcheck.place

import com.wheelcheck.admin.UpdatePlaceRequest
import com.wheelcheck.aggregation.GeoRegionResolver
import com.wheelcheck.aggregation.LiveEnrichmentService
import com.wheelcheck.common.AccessLevel
import com.wheelcheck.common.Category
import com.wheelcheck.enrichment.AiEnrichmentRepository
import com.wheelcheck.search.EmbeddingService
import com.wheelcheck.search.PlaceEmbeddingRepository
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.PrecisionModel
import org.springframework.context.event.EventListener
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.*

@Service
class PlaceService(
    private val placeRepository: PlaceRepository,
    private val liveEnrichmentService: LiveEnrichmentService? = null,
    private val embeddingService: EmbeddingService? = null,
    private val embeddingRepository: PlaceEmbeddingRepository? = null,
    private val aiEnrichmentRepository: AiEnrichmentRepository? = null
) {
    private val geometryFactory = GeometryFactory(PrecisionModel(), 4326)
    private val cachedFiltersByCountry = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Map<String, Any>>>()
    private val filtersCacheTtlMs = 10 * 60 * 1000L

    fun invalidateFiltersCache() {
        cachedFiltersByCountry.clear()
    }

    @EventListener
    fun onPlacesEnriched(_event: LiveEnrichmentService.PlacesEnrichedEvent) {
        invalidateFiltersCache()
    }

    @Transactional(readOnly = true)
    fun findById(id: UUID): PlaceDto? {
        val place = placeRepository.findByIdOrNull(id) ?: return null
        val enrichment = aiEnrichmentRepository?.findByPlaceId(place.id)
        val enrichmentMap = enrichment?.let { mapOf(place.id to Pair(it.isAccessible, it.confidenceTier)) } ?: emptyMap()
        return place.toDto(enrichmentMap)
    }

    @Transactional(readOnly = true)
    fun findAll(): List<PlaceDto> {
        return placeRepository.findAll().withEnrichment()
    }

    @Transactional(readOnly = true)
    fun findAll(pageable: Pageable): Page<PlaceDto> {
        return placeRepository.findAll(pageable).withEnrichment()
    }

    @Transactional(readOnly = true)
    fun findApproved(pageable: Pageable): Page<PlaceDto> {
        return placeRepository.findApproved(pageable).withEnrichment()
    }

    @Transactional(readOnly = true)
    fun count(): Long {
        return placeRepository.count()
    }

    fun findNearby(request: NearbyPlacesRequest): List<PlaceDto> {
        val dbDtos = findNearbyFromDb(request)

        // For sparse/unseeded areas (e.g. Germany or new cities), query live Overpass on-demand
        // outside any DB transaction so Hikari connections are never held during external HTTP calls.
        if (dbDtos.size < 10 && liveEnrichmentService != null) {
            val liveDtos = liveEnrichmentService.fetchLiveCandidates(
                request.latitude,
                request.longitude,
                request.radius
            )
            if (liveDtos.isNotEmpty()) {
                return liveEnrichmentService.mergeAndDedupe(dbDtos, liveDtos)
            }
        } else {
            liveEnrichmentService?.triggerShadowEnrichAsync(request.latitude, request.longitude, request.radius)
        }

        return dbDtos
    }

    @Transactional(readOnly = true)
    fun findNearbyFromDb(request: NearbyPlacesRequest): List<PlaceDto> {
        val dbPlaces = if (request.category != null) {
            placeRepository.findNearbyByCategory(
                request.latitude,
                request.longitude,
                request.radius,
                request.category.name,
                request.limit
            )
        } else {
            placeRepository.findNearby(
                request.latitude,
                request.longitude,
                request.radius,
                request.limit
            )
        }
        return dbPlaces.withEnrichment()
    }

    @Transactional(readOnly = true)
    fun searchByName(name: String, country: String? = null): List<PlaceDto> {
        val normalizedCountry = country?.trim()?.uppercase()?.takeIf { it.length == 2 }
        return placeRepository.findByNameContainingIgnoreCaseLimited(expandAbbreviations(name), normalizedCountry).withEnrichment()
    }

    @Transactional(readOnly = true)
    fun semanticSearch(query: String, lat: Double?, lng: Double?, radius: Int = 5000, limit: Int = 20): List<PlaceDto> {
        val vector = embeddingService?.embed(query) ?: return searchByName(query)
        val vectorStr = embeddingService.toVectorString(vector)

        val results = if (lat != null && lng != null) {
            embeddingRepository?.semanticSearch(vectorStr, lat, lng, radius, limit) ?: emptyList()
        } else {
            embeddingRepository?.semanticSearchGlobal(vectorStr, limit) ?: emptyList()
        }

        if (results.isEmpty()) return searchByName(query)

        val ids = results.map { it.id }
        val placesById = placeRepository.findAllById(ids).associateBy { it.id }
        return results.mapNotNull { result -> placesById[result.id] }.withEnrichment()
    }

    @Transactional(readOnly = true)
    fun searchWithFilters(
        query: String?,
        category: String?,
        city: String?,
        accessLevel: String?,
        pageable: Pageable
    ): Page<PlaceDto> {
        val q = query?.takeIf { it.isNotBlank() }?.let { expandAbbreviations(it) }
        val cat = category?.takeIf { it.isNotBlank() }?.let {
            try { Category.valueOf(it.uppercase()) } catch (_: Exception) { null }
        }
        val access = accessLevel?.takeIf { it.isNotBlank() }?.let {
            try { AccessLevel.valueOf(it.uppercase()) } catch (_: Exception) { null }
        }
        val c = city?.takeIf { it.isNotBlank() }

        val unsorted = PageRequest.of(pageable.pageNumber, pageable.pageSize)

        val result: Page<Place> = placeRepository.searchWithAllFilters(
            search = q,
            category = cat?.name,
            city = c,
            accessLevel = access?.name,
            pageable = unsorted
        )

        return result.withEnrichment()
    }

    @Transactional(readOnly = true)
    fun searchApprovedWithFilters(
        query: String?,
        category: String?,
        city: String?,
        accessLevel: String?,
        country: String? = null,
        pageable: Pageable
    ): Page<PlaceDto> {
        val q = query?.takeIf { it.isNotBlank() }?.let { expandAbbreviations(it) }
        val cat = category?.takeIf { it.isNotBlank() }?.let {
            try { Category.valueOf(it.uppercase()) } catch (_: Exception) { null }
        }
        val access = accessLevel?.takeIf { it.isNotBlank() }?.let {
            try { AccessLevel.valueOf(it.uppercase()) } catch (_: Exception) { null }
        }
        val c = city?.takeIf { it.isNotBlank() }
        val normalizedCountry = country?.trim()?.uppercase()?.takeIf { it.length == 2 }

        val unsorted = PageRequest.of(pageable.pageNumber, pageable.pageSize)

        val result: Page<Place> = placeRepository.searchApprovedWithAllFilters(
            search = q,
            category = cat?.name,
            city = c,
            accessLevel = access?.name,
            country = normalizedCountry,
            pageable = unsorted
        )

        return result.withEnrichment()
    }

    /**
     * Expand Malaysian city/state abbreviations so searches like "KL" or "KB"
     * match "Kuala Lumpur" or "Kota Bharu".
     */
    private fun expandAbbreviations(input: String): String {
        val ABBREVIATIONS = mapOf(
            "\\bKL\\b" to "Kuala Lumpur",
            "\\bKB\\b" to "Kota Bharu",
            "\\bKK\\b" to "Kota Kinabalu",
            "\\bJB\\b" to "Johor Bahru",
            "\\bPG\\b" to "Penang",
            "\\bPNG\\b" to "Penang",
            "\\bPenang\\b" to "Penang",
            "\\bIPOH\\b" to "Ipoh",
            "\\bMKK\\b" to "Kota Bharu",
            "\\bKT\\b" to "Kuala Terengganu",
            "\\bALOR SETAR\\b" to "Alor Setar",
            "\\bAS\\b" to "Alor Setar",
            "\\bSBH\\b" to "Sabah",
            "\\bSRWK\\b" to "Sarawak",
            "\\bKCHI\\b" to "Kuching",
            "\\bMY\\b" to "Malaysia",
            "\\bPJ\\b" to "Petaling Jaya",
            "\\bSA\\b" to "Shah Alam",
            "\\bSUBJ\\b" to "Subang Jaya",
            "\\bKLIA\\b" to "KLIA",
            "\\bMV\\b" to "Mid Valley",
            "\\bPVMLL\\b" to "Pavilion",
            "\\bPAV\\b" to "Pavilion",
            "\\bNUEPD\\b" to "Nu Sentral"
        )

        var result = input.trim()
        for ((pattern, expansion) in ABBREVIATIONS) {
            result = result.replace(Regex(pattern, RegexOption.IGNORE_CASE), expansion)
        }
        return result
    }

    @Transactional(readOnly = true)
    fun getAvailableFilters(country: String? = null): Map<String, Any> {
        val normalizedCountry = country?.trim()?.uppercase()?.takeIf { it.length == 2 }
        val cacheKey = normalizedCountry ?: "ALL"
        val now = System.currentTimeMillis()
        cachedFiltersByCountry[cacheKey]?.let { (timestamp, data) ->
            if (now - timestamp < filtersCacheTtlMs) {
                return data
            }
        }
        val countries = placeRepository.findDistinctCountriesWithCount()
        val states = if (normalizedCountry != null) {
            placeRepository.findDistinctStatesWithCountByCountry(normalizedCountry)
        } else {
            placeRepository.findDistinctStatesWithCount()
        }
        val categories = if (normalizedCountry != null) {
            placeRepository.findDistinctCategoriesWithCountByCountry(normalizedCountry)
        } else {
            placeRepository.findDistinctCategoriesWithCount()
        }
        val cities = if (normalizedCountry != null) {
            placeRepository.findDistinctCitiesWithCountByCountry(normalizedCountry)
        } else {
            placeRepository.findDistinctCitiesWithCount()
        }
        val fresh = mapOf(
            "countries" to countries,
            "regions" to states,
            "categories" to categories,
            "cities" to cities
        )
        cachedFiltersByCountry[cacheKey] = now to fresh
        return fresh
    }

    @Transactional(readOnly = true)
    fun findByOwner(userId: UUID): List<PlaceDto> {
        return placeRepository.findByCreatedBy(userId).map { it.toDto() }
    }

    @Transactional
    fun create(request: CreatePlaceRequest, userId: UUID? = null): PlaceDto {
        val point = geometryFactory.createPoint(
            Coordinate(request.longitude, request.latitude)
        )

        val geo = GeoRegionResolver.resolve(request.latitude, request.longitude)

        // Community-submitted places start as PENDING (need admin approval)
        // OSM/seeded data stays APPROVED
        val status = if (userId != null) "PENDING" else "APPROVED"

        val place = Place(
            name = request.name,
            nameMs = request.nameMs,
            location = point,
            address = request.address,
            city = request.city.ifBlank { geo.city },
            state = geo.state,
            countryCode = geo.countryCode,
            country = geo.country,
            category = request.category,
            accessibilityLevel = AccessLevel.UNKNOWN,
            reviewCount = 0,
            createdBy = userId,
            status = status,
            createdAt = Instant.now(),
            updatedAt = Instant.now()
        )

        val savedPlace = placeRepository.save(place)
        invalidateFiltersCache()

        // Check for nearby duplicates (within 100m) and attach warning
        val nearby = try {
            placeRepository.findNearbyForDuplicateCheck(
                request.latitude, request.longitude, 100, savedPlace.id
            )
        } catch (_: Exception) {
            emptyList()
        }
        val withWarning = if (nearby.isNotEmpty()) {
            val names = nearby.take(3).joinToString(", ") { it.name }
            placeRepository.save(savedPlace.copy(
                nearbyWarning = "Nearby places already exist within 100m: $names"
            ))
        } else savedPlace

        embeddingService?.let { svc ->
            embeddingRepository?.let { repo ->
                try {
                    val text = "${withWarning.name} ${withWarning.category.name.lowercase().replace('_', ' ')}"
                    val vector = svc.embed(text)
                    if (vector != null) repo.saveEmbedding(withWarning.id, svc.toVectorString(vector))
                } catch (_: Exception) { }
            }
        }
        return withWarning.toDto()
    }

    @Transactional
    fun approve(placeId: UUID): PlaceDto {
        val place = placeRepository.findByIdOrNull(placeId)
            ?: throw NoSuchElementException("Place not found: $placeId")
        invalidateFiltersCache()
        return placeRepository.save(place.copy(status = "APPROVED", updatedAt = Instant.now())).toDto()
    }

    @Transactional
    fun reject(placeId: UUID, reason: String?): PlaceDto {
        val place = placeRepository.findByIdOrNull(placeId)
            ?: throw NoSuchElementException("Place not found: $placeId")
        invalidateFiltersCache()
        return placeRepository.save(place.copy(
            status = "REJECTED",
            rejectionReason = reason,
            updatedAt = Instant.now()
        )).toDto()
    }

    @Transactional(readOnly = true)
    fun findPending(pageable: Pageable): org.springframework.data.domain.Page<PlaceDto> {
        return placeRepository.findPending(pageable).map { it.toDto() }
    }

    @Transactional(readOnly = true)
    fun countPending(): Long = placeRepository.countPending()

    @Transactional
    fun update(placeId: UUID, request: UpdatePlaceRequest): PlaceDto {
        val place = placeRepository.findByIdOrNull(placeId)
            ?: throw NoSuchElementException("Place not found: $placeId")

        val geo = GeoRegionResolver.resolve(request.latitude, request.longitude)
        val updated = place.copy(
            name = request.name,
            nameMs = request.nameMs,
            location = geometryFactory.createPoint(Coordinate(request.longitude, request.latitude)),
            address = request.address,
            city = request.city.ifBlank { geo.city },
            state = geo.state ?: place.state,
            countryCode = geo.countryCode ?: place.countryCode,
            country = geo.country ?: place.country,
            category = request.category,
            accessibilityLevel = request.accessibilityLevel,
            updatedAt = Instant.now()
        )

        invalidateFiltersCache()
        return placeRepository.save(updated).toDto()
    }

    @Transactional
    fun delete(placeId: UUID) {
        if (!placeRepository.existsById(placeId)) {
            throw NoSuchElementException("Place not found: $placeId")
        }
        placeRepository.deleteById(placeId)
        invalidateFiltersCache()
    }

    @Transactional
    fun updateAccessibilityLevel(placeId: UUID, level: AccessLevel) {
        val place = placeRepository.findByIdOrNull(placeId) ?: return
        val updated = place.copy(
            accessibilityLevel = level,
            updatedAt = Instant.now()
        )
        placeRepository.save(updated)
    }

    @Transactional
    fun incrementReviewCount(placeId: UUID) {
        val place = placeRepository.findByIdOrNull(placeId) ?: return
        val updated = place.copy(
            reviewCount = place.reviewCount + 1,
            updatedAt = Instant.now()
        )
        placeRepository.save(updated)
    }

    private fun Place.toDto(enrichmentMap: Map<UUID, Pair<Boolean?, String?>> = emptyMap()) = PlaceDto(
        id = id,
        name = name,
        nameMs = nameMs,
        latitude = location.y,
        longitude = location.x,
        address = address,
        city = city,
        state = state,
        countryCode = countryCode,
        country = country,
        category = category,
        accessibilityLevel = accessibilityLevel,
        reviewCount = reviewCount,
        createdAt = createdAt,
        createdBy = createdBy,
        status = status,
        nearbyWarning = nearbyWarning,
        rejectionReason = rejectionReason,
        dataSource = dataSource,
        description = osmDescription,
        osmWheelchairTag = osmWheelchairTag,
        osmToiletAccessible = osmToiletAccessible,
        osmTactilePaving = osmTactilePaving,
        osmSurface = osmSurface,
        osmIncline = osmIncline,
        osmEntranceWheelchair = osmEntranceWheelchair,
        osmKerbTactile = osmKerbTactile,
        lastReportedAt = updatedAt,
        aiAccessible = enrichmentMap[id]?.first,
        aiConfidenceTier = enrichmentMap[id]?.second
    )

    private fun List<Place>.withEnrichment(): List<PlaceDto> {
        val ids = map { it.id }
        val enrichmentMap = aiEnrichmentRepository
            ?.findByPlaceIdIn(ids)
            ?.associate { it.placeId to Pair(it.isAccessible, it.confidenceTier) }
            ?: emptyMap()
        return map { it.toDto(enrichmentMap) }
    }

    private fun Page<Place>.withEnrichment(): Page<PlaceDto> {
        val ids = content.map { it.id }
        val enrichmentMap = aiEnrichmentRepository
            ?.findByPlaceIdIn(ids)
            ?.associate { it.placeId to Pair(it.isAccessible, it.confidenceTier) }
            ?: emptyMap()
        return map { it.toDto(enrichmentMap) }
    }
}
