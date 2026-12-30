package com.wheelcheck.place

import com.wheelcheck.common.Category
import com.wheelcheck.review.ReviewDto
import com.wheelcheck.review.ReviewService
import com.wheelcheck.enrichment.AiEnrichmentDto
import com.wheelcheck.enrichment.AiEnrichmentService
import com.wheelcheck.user.UserRepository
import jakarta.validation.Valid
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.repository.findByIdOrNull
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*
import java.util.*
import java.util.concurrent.TimeUnit

@RestController
@RequestMapping("/api/places")
class PlaceController(
    private val placeService: PlaceService,
    private val reviewService: ReviewService,
    private val userRepository: UserRepository,
    private val enrichmentService: AiEnrichmentService? = null
) {
    
    @GetMapping
    fun getAllPlaces(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) category: String?,
        @RequestParam(required = false) city: String?,
        @RequestParam(required = false) accessLevel: String?,
        @RequestParam(required = false) country: String?
    ): ResponseEntity<Page<PlaceDto>> {
        val pageable = PageRequest.of(page.coerceAtLeast(0), size.coerceIn(1, 100))
        val hasFilters = listOf(q, category, city, accessLevel, country).any { !it.isNullOrBlank() }
        return if (hasFilters) {
            ResponseEntity.ok(placeService.searchApprovedWithFilters(q, category, city, accessLevel, country, pageable))
        } else {
            ResponseEntity.ok(placeService.findApproved(pageable))
        }
    }

    @GetMapping("/filters")
    fun getAvailableFilters(@RequestParam(required = false) country: String?): ResponseEntity<Map<String, Any>> {
        val filters = placeService.getAvailableFilters(country)
        return ResponseEntity.ok()
            .cacheControl(CacheControl.maxAge(5, TimeUnit.MINUTES).cachePublic().staleWhileRevalidate(10, TimeUnit.MINUTES))
            .body(filters)
    }
    
    @GetMapping("/{id}")
    fun getPlaceById(
        @PathVariable id: UUID,
        authentication: Authentication?
    ): ResponseEntity<PlaceDto> {
        val place = placeService.findById(id)
            ?: return ResponseEntity.notFound().build()
        if (place.status != "APPROVED") {
            val userId = authentication?.principal as? UUID
            if (userId == null || !isOwnerOrAdmin(place, userId)) {
                return ResponseEntity.notFound().build()
            }
        }
        return ResponseEntity.ok(place)
    }

    @GetMapping("/{id}/reports")
    fun getPlaceReports(@PathVariable id: UUID): ResponseEntity<List<ReviewDto>> {
        val reviews = reviewService.findByPlaceId(id)
        return ResponseEntity.ok(reviews)
    }

    @GetMapping("/{id}/enrichment")
    fun getPlaceEnrichment(@PathVariable id: UUID): ResponseEntity<AiEnrichmentDto> {
        val enrichment = enrichmentService?.getEnrichment(id)
            ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(enrichment)
    }
    
    @GetMapping("/nearby")
    fun getNearbyPlaces(
        @RequestParam lat: Double,
        @RequestParam lng: Double,
        @RequestParam(defaultValue = "5000") radius: Int,
        @RequestParam(required = false) category: Category?,
        @RequestParam(defaultValue = "200") limit: Int
    ): ResponseEntity<List<PlaceDto>> {
        val request = NearbyPlacesRequest(
            latitude = lat.coerceIn(-90.0, 90.0),
            longitude = lng.coerceIn(-180.0, 180.0),
            radius = radius.coerceIn(100, 50000),
            category = category,
            limit = limit.coerceIn(1, 500)
        )
        val places = placeService.findNearby(request)
        return ResponseEntity.ok()
            .cacheControl(CacheControl.maxAge(60, TimeUnit.SECONDS).cachePublic().staleWhileRevalidate(5, TimeUnit.MINUTES))
            .body(places)
    }

    @PostMapping("/nearby")
    fun findNearbyPlaces(
        @Valid @RequestBody request: NearbyPlacesRequest
    ): ResponseEntity<List<PlaceDto>> {
        val bounded = request.copy(
            latitude = request.latitude.coerceIn(-90.0, 90.0),
            longitude = request.longitude.coerceIn(-180.0, 180.0),
            radius = request.radius.coerceIn(100, 50000),
            limit = request.limit.coerceIn(1, 500)
        )
        val places = placeService.findNearby(bounded)
        return ResponseEntity.ok(places)
    }
    
    @GetMapping("/search")
    fun searchPlaces(
        @RequestParam name: String,
        @RequestParam(required = false) country: String?
    ): ResponseEntity<List<PlaceDto>> {
        val places = placeService.searchByName(name, country)
        return ResponseEntity.ok(places)
    }

    @GetMapping("/semantic-search")
    fun semanticSearchPlaces(
        @RequestParam q: String,
        @RequestParam(required = false) lat: Double?,
        @RequestParam(required = false) lng: Double?,
        @RequestParam(defaultValue = "5000") radius: Int,
        @RequestParam(defaultValue = "20") limit: Int
    ): ResponseEntity<List<PlaceDto>> {
        val places = placeService.semanticSearch(
            q,
            lat?.coerceIn(-90.0, 90.0),
            lng?.coerceIn(-180.0, 180.0),
            radius.coerceIn(100, 50000),
            limit.coerceIn(1, 50)
        )
        return ResponseEntity.ok(places)
    }
    
    @PostMapping
    fun createPlace(
        @Valid @RequestBody request: CreatePlaceRequest,
        authentication: Authentication?
    ): ResponseEntity<PlaceDto> {
        val userId = authentication?.principal as? UUID
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        val place = placeService.create(request, userId)
        return ResponseEntity.status(HttpStatus.CREATED).body(place)
    }

    @PutMapping("/{id}")
    fun updatePlace(
        @PathVariable id: UUID,
        @Valid @RequestBody request: CreatePlaceRequest,
        authentication: Authentication?
    ): ResponseEntity<PlaceDto> {
        val userId = authentication?.principal as? UUID
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()

        val existing = placeService.findById(id)
            ?: return ResponseEntity.notFound().build()

        if (!isOwnerOrAdmin(existing, userId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build()
        }

        val updated = placeService.update(id, com.wheelcheck.admin.UpdatePlaceRequest(
            name = request.name,
            nameMs = request.nameMs,
            latitude = request.latitude,
            longitude = request.longitude,
            address = request.address,
            city = request.city,
            category = request.category,
            accessibilityLevel = existing.accessibilityLevel
        ))
        return ResponseEntity.ok(updated)
    }

    @DeleteMapping("/{id}")
    fun deletePlace(
        @PathVariable id: UUID,
        authentication: Authentication?
    ): ResponseEntity<Void> {
        val userId = authentication?.principal as? UUID
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()

        val existing = placeService.findById(id)
            ?: return ResponseEntity.notFound().build()

        if (!isOwnerOrAdmin(existing, userId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build()
        }

        placeService.delete(id)
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/my")
    fun getMyPlaces(authentication: Authentication?): ResponseEntity<List<PlaceDto>> {
        val userId = authentication?.principal as? UUID
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        return ResponseEntity.ok(placeService.findByOwner(userId))
    }

    private fun isOwnerOrAdmin(place: PlaceDto, userId: UUID): Boolean {
        if (place.createdBy == userId) return true
        val user = userRepository.findByIdOrNull(userId) ?: return false
        return user.role.uppercase() == "ADMIN"
    }
}
