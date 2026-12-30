package com.wheelcheck.place

import com.wheelcheck.common.AccessLevel
import com.wheelcheck.common.Category
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.util.*

@Repository
interface PlaceRepository : JpaRepository<Place, UUID> {
    
    @Query(value = """
        SELECT p.*, ST_Distance(p.location::geography, ST_SetSRID(ST_Point(:lng, :lat), 4326)::geography) as distance 
        FROM places p 
        WHERE ST_DWithin(p.location::geography, ST_SetSRID(ST_Point(:lng, :lat), 4326)::geography, :radius)
        AND p.status = 'APPROVED'
        ORDER BY ST_Distance(p.location::geography, ST_SetSRID(ST_Point(:lng, :lat), 4326)::geography)
        LIMIT :limit
    """, nativeQuery = true)
    fun findNearby(
        @Param("lat") lat: Double, 
        @Param("lng") lng: Double, 
        @Param("radius") radius: Int, 
        @Param("limit") limit: Int
    ): List<Place>
    
    @Query(value = """
        SELECT p.*, ST_Distance(p.location::geography, ST_SetSRID(ST_Point(:lng, :lat), 4326)::geography) as distance 
        FROM places p 
        WHERE ST_DWithin(p.location::geography, ST_SetSRID(ST_Point(:lng, :lat), 4326)::geography, :radius)
        AND p.category = :category
        AND p.status = 'APPROVED'
        ORDER BY ST_Distance(p.location::geography, ST_SetSRID(ST_Point(:lng, :lat), 4326)::geography)
        LIMIT :limit
    """, nativeQuery = true)
    fun findNearbyByCategory(
        @Param("lat") lat: Double, 
        @Param("lng") lng: Double, 
        @Param("radius") radius: Int, 
        @Param("category") category: String,
        @Param("limit") limit: Int
    ): List<Place>

    /** Find places within [radiusMeters] of a point (any status) — used for duplicate check */
    @Query(value = """
        SELECT p.* FROM places p
        WHERE ST_DWithin(p.location::geography, ST_SetSRID(ST_Point(:lng, :lat), 4326)::geography, :radius)
        AND p.id != :excludeId
        LIMIT 5
    """, nativeQuery = true)
    fun findNearbyForDuplicateCheck(
        @Param("lat") lat: Double,
        @Param("lng") lng: Double,
        @Param("radius") radius: Int,
        @Param("excludeId") excludeId: UUID
    ): List<Place>

    /** All PENDING places for admin review, newest first */
    @Query("SELECT p FROM Place p WHERE p.status = 'PENDING' ORDER BY p.createdAt DESC")
    fun findPending(pageable: Pageable): Page<Place>

    /** All APPROVED places for public catalog */
    @Query("SELECT p FROM Place p WHERE p.status = 'APPROVED'")
    fun findApproved(pageable: Pageable): Page<Place>

    @Query("SELECT COUNT(p) FROM Place p WHERE p.status = 'PENDING'")
    fun countPending(): Long
    
    @Query(value = """
        SELECT * FROM places 
        WHERE (LOWER(REPLACE(name, ' ', '')) LIKE LOWER(CONCAT('%%', REPLACE(:name, ' ', ''), '%%'))
           OR name ILIKE CONCAT('%%', :name, '%%'))
        AND status = 'APPROVED'
        AND (:country IS NULL OR country_code = :country)
        ORDER BY 
            CASE WHEN name ILIKE :name THEN 0
                 WHEN name ILIKE CONCAT(:name, '%%') THEN 1
                 WHEN name ILIKE CONCAT('%%', :name, '%%') THEN 2
                 ELSE 3
            END
        LIMIT 50
    """, nativeQuery = true)
    fun findByNameContainingIgnoreCaseLimited(
        @Param("name") name: String,
        @Param("country") country: String? = null
    ): List<Place>
    
    fun findByOsmId(osmId: String): Place?

    @Query("SELECT p.osmId FROM Place p WHERE p.osmId IN :osmIds")
    fun findExistingOsmIds(@Param("osmIds") osmIds: Collection<String>): List<String>
    
    fun existsByOsmId(osmId: String): Boolean
    
    fun findByCreatedBy(userId: UUID): List<Place>

    fun findByStateIgnoreCase(state: String): List<Place>

    @Query(value = """
        SELECT * FROM places p
        WHERE LOWER(REPLACE(p.name, ' ', '')) LIKE LOWER(CONCAT('%%', REPLACE(:search, ' ', ''), '%%'))
           OR p.name ILIKE CONCAT('%%', :search, '%%')
           OR p.address ILIKE CONCAT('%%', :search, '%%')
        ORDER BY p.created_at DESC
    """,
    countQuery = """
        SELECT COUNT(*) FROM places p
        WHERE LOWER(REPLACE(p.name, ' ', '')) LIKE LOWER(CONCAT('%%', REPLACE(:search, ' ', ''), '%%'))
           OR p.name ILIKE CONCAT('%%', :search, '%%')
           OR p.address ILIKE CONCAT('%%', :search, '%%')
    """,
    nativeQuery = true)
    fun searchByText(
        @Param("search") search: String,
        pageable: Pageable
    ): Page<Place>

    @Query("SELECT p FROM Place p WHERE p.category = :category")
    fun findByCategoryPaged(
        @Param("category") category: Category,
        pageable: Pageable
    ): Page<Place>

    @Query("SELECT p FROM Place p WHERE p.accessibilityLevel = :accessLevel")
    fun findByAccessLevelPaged(
        @Param("accessLevel") accessLevel: AccessLevel,
        pageable: Pageable
    ): Page<Place>

    @Query(value = """
        SELECT * FROM places p
        WHERE (LOWER(REPLACE(p.name, ' ', '')) LIKE LOWER(CONCAT('%%', REPLACE(:search, ' ', ''), '%%'))
           OR p.name ILIKE CONCAT('%%', :search, '%%')
           OR p.address ILIKE CONCAT('%%', :search, '%%'))
        AND p.category = :category
        ORDER BY p.created_at DESC
    """,
    countQuery = """
        SELECT COUNT(*) FROM places p
        WHERE (LOWER(REPLACE(p.name, ' ', '')) LIKE LOWER(CONCAT('%%', REPLACE(:search, ' ', ''), '%%'))
           OR p.name ILIKE CONCAT('%%', :search, '%%')
           OR p.address ILIKE CONCAT('%%', :search, '%%'))
        AND p.category = :category
    """,
    nativeQuery = true)
    fun searchByTextAndCategory(
        @Param("search") search: String,
        @Param("category") category: String,
        pageable: Pageable
    ): Page<Place>

    @Query(value = """
        SELECT country_code as code, COALESCE(country, country_code) as name, COUNT(*) as count
        FROM places
        WHERE status = 'APPROVED' AND country_code IS NOT NULL AND country_code != ''
        GROUP BY country_code, country
        ORDER BY count DESC
    """, nativeQuery = true)
    fun findDistinctCountriesWithCount(): List<Map<String, Any>>

    @Query(value = """
        SELECT city as name, COUNT(*) as count
        FROM places
        WHERE status = 'APPROVED' AND city IS NOT NULL AND city != ''
        GROUP BY city
        ORDER BY count DESC
        LIMIT 50
    """, nativeQuery = true)
    fun findDistinctCitiesWithCount(): List<Map<String, Any>>

    @Query(value = """
        SELECT city as name, COUNT(*) as count
        FROM places
        WHERE status = 'APPROVED' AND city IS NOT NULL AND city != ''
          AND (:country IS NULL OR country_code = :country)
        GROUP BY city
        ORDER BY count DESC
        LIMIT 50
    """, nativeQuery = true)
    fun findDistinctCitiesWithCountByCountry(@Param("country") country: String?): List<Map<String, Any>>

    @Query(value = """
        SELECT category as name, COUNT(*) as count
        FROM places
        WHERE status = 'APPROVED'
        GROUP BY category
        ORDER BY count DESC
    """, nativeQuery = true)
    fun findDistinctCategoriesWithCount(): List<Map<String, Any>>

    @Query(value = """
        SELECT category as name, COUNT(*) as count
        FROM places
        WHERE status = 'APPROVED'
          AND (:country IS NULL OR country_code = :country)
        GROUP BY category
        ORDER BY count DESC
    """, nativeQuery = true)
    fun findDistinctCategoriesWithCountByCountry(@Param("country") country: String?): List<Map<String, Any>>

    @Query(value = """
        SELECT state as name, COUNT(*) as count
        FROM places
        WHERE status = 'APPROVED' AND state IS NOT NULL AND state != ''
        GROUP BY state
        ORDER BY count DESC
    """, nativeQuery = true)
    fun findDistinctStatesWithCount(): List<Map<String, Any>>

    @Query(value = """
        SELECT state as name, COUNT(*) as count
        FROM places
        WHERE status = 'APPROVED' AND state IS NOT NULL AND state != ''
          AND (:country IS NULL OR country_code = :country)
        GROUP BY state
        ORDER BY count DESC
    """, nativeQuery = true)
    fun findDistinctStatesWithCountByCountry(@Param("country") country: String?): List<Map<String, Any>>

    @Query(value = """
        SELECT * FROM places p
        WHERE (:search IS NULL OR (
            LOWER(REPLACE(p.name, ' ', '')) LIKE LOWER(CONCAT('%%', REPLACE(:search, ' ', ''), '%%'))
            OR p.name ILIKE CONCAT('%%', :search, '%%')
            OR p.address ILIKE CONCAT('%%', :search, '%%')
        ))
        AND (:category IS NULL OR p.category = :category)
        AND (:city IS NULL OR p.city = :city OR p.state = :city)
        AND (:accessLevel IS NULL OR p.accessibility_level = :accessLevel)
        ORDER BY p.created_at DESC
    """,
    countQuery = """
        SELECT COUNT(*) FROM places p
        WHERE (:search IS NULL OR (
            LOWER(REPLACE(p.name, ' ', '')) LIKE LOWER(CONCAT('%%', REPLACE(:search, ' ', ''), '%%'))
            OR p.name ILIKE CONCAT('%%', :search, '%%')
            OR p.address ILIKE CONCAT('%%', :search, '%%')
        ))
        AND (:category IS NULL OR p.category = :category)
        AND (:city IS NULL OR p.city = :city OR p.state = :city)
        AND (:accessLevel IS NULL OR p.accessibility_level = :accessLevel)
    """,
    nativeQuery = true)
    fun searchWithAllFilters(
        @Param("search") search: String?,
        @Param("category") category: String?,
        @Param("city") city: String?,
        @Param("accessLevel") accessLevel: String?,
        pageable: Pageable
    ): Page<Place>

    @Query(value = """
        SELECT * FROM places p
        WHERE p.status = 'APPROVED'
        AND (:search IS NULL OR (
            LOWER(REPLACE(p.name, ' ', '')) LIKE LOWER(CONCAT('%%', REPLACE(:search, ' ', ''), '%%'))
            OR p.name ILIKE CONCAT('%%', :search, '%%')
            OR p.address ILIKE CONCAT('%%', :search, '%%')
        ))
        AND (:category IS NULL OR p.category = :category)
        AND (:city IS NULL OR p.city = :city OR p.state = :city)
        AND (:accessLevel IS NULL OR p.accessibility_level = :accessLevel)
        AND (:country IS NULL OR p.country_code = :country)
        ORDER BY p.created_at DESC
    """,
    countQuery = """
        SELECT COUNT(*) FROM places p
        WHERE p.status = 'APPROVED'
        AND (:search IS NULL OR (
            LOWER(REPLACE(p.name, ' ', '')) LIKE LOWER(CONCAT('%%', REPLACE(:search, ' ', ''), '%%'))
            OR p.name ILIKE CONCAT('%%', :search, '%%')
            OR p.address ILIKE CONCAT('%%', :search, '%%')
        ))
        AND (:category IS NULL OR p.category = :category)
        AND (:city IS NULL OR p.city = :city OR p.state = :city)
        AND (:accessLevel IS NULL OR p.accessibility_level = :accessLevel)
        AND (:country IS NULL OR p.country_code = :country)
    """,
    nativeQuery = true)
    fun searchApprovedWithAllFilters(
        @Param("search") search: String?,
        @Param("category") category: String?,
        @Param("city") city: String?,
        @Param("accessLevel") accessLevel: String?,
        @Param("country") country: String? = null,
        pageable: Pageable
    ): Page<Place>
}
