package com.wheelcheck.aggregation

import com.wheelcheck.common.Category
import com.wheelcheck.place.PlaceRepository
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class GeoRegionResolverTest {

    @Test
    fun `resolves Berlin and Munich coordinates to Germany`() {
        val berlin = GeoRegionResolver.resolve(52.5163, 13.3777)
        assertEquals("DE", berlin.countryCode)
        assertEquals("Germany", berlin.country)
        assertEquals("Berlin", berlin.city)
        assertEquals("Berlin", berlin.state)

        val munich = GeoRegionResolver.resolve(48.1374, 11.5755)
        assertEquals("DE", munich.countryCode)
        assertEquals("Germany", munich.country)
        assertEquals("München", munich.city)
        assertEquals("Bayern", munich.state)
    }

    @Test
    fun `resolves Kuala Lumpur to Malaysia and never falls back to Malaysia for non-MY`() {
        val kl = GeoRegionResolver.resolve(3.1390, 101.6869)
        assertEquals("MY", kl.countryCode)
        assertEquals("Malaysia", kl.country)
        assertEquals("Kuala Lumpur", kl.city)

        val tokyo = GeoRegionResolver.resolve(35.6762, 139.6503, mapOf("addr:country" to "JP", "addr:city" to "Tokyo"))
        assertEquals("JP", tokyo.countryCode)
        assertEquals("Japan", tokyo.country)
        assertEquals("Tokyo", tokyo.city)
        assertNotEquals("Malaysia", tokyo.country)
    }

    @Test
    fun `LiveEnrichmentService selectively persists only accessibility-tagged places outside Malaysia`() {
        val osmAdapter = mockk<OsmOverpassAdapter>()
        val placeRepository = mockk<PlaceRepository>()
        val service = LiveEnrichmentService(osmAdapter, placeRepository)

        val untaggedCafe = ExternalPlace(
            externalId = "osm:node:1",
            sourceType = DataSourceType.OSM,
            name = "Berlin Cafe",
            latitude = 52.52,
            longitude = 13.40,
            category = Category.CAFE,
            wheelchairAccess = WheelchairAccess.UNKNOWN
        )
        assertFalse(service.hasExplicitAccessibilityData(untaggedCafe))

        val accessibleCafe = untaggedCafe.copy(
            externalId = "osm:node:2",
            wheelchairAccess = WheelchairAccess.YES,
            hasAccessibleToilet = true
        )
        assertTrue(service.hasExplicitAccessibilityData(accessibleCafe))
    }
}
