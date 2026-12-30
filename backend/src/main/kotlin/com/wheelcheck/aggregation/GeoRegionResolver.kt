package com.wheelcheck.aggregation

object GeoRegionResolver {

    data class ResolvedGeo(
        val city: String,
        val state: String?,
        val countryCode: String?,
        val country: String?
    )

    private val COUNTRY_NAMES = mapOf(
        "MY" to "Malaysia",
        "DE" to "Germany",
        "SG" to "Singapore",
        "ID" to "Indonesia",
        "TH" to "Thailand",
        "BN" to "Brunei",
        "GB" to "United Kingdom",
        "US" to "United States",
        "JP" to "Japan",
        "AU" to "Australia",
        "FR" to "France",
        "NL" to "Netherlands",
        "CH" to "Switzerland",
        "AT" to "Austria",
        "PL" to "Poland",
        "CZ" to "Czechia",
        "DK" to "Denmark",
        "BE" to "Belgium",
        "LU" to "Luxembourg"
    )

    // German major cities first, then Bundesländer bounding boxes
    private val GERMAN_REGIONS: List<Pair<BoundingBox, Pair<String, String>>> = listOf(
        bbox(52.34, 13.09, 52.68, 13.76) to ("Berlin" to "Berlin"),
        bbox(53.40, 9.73, 53.73, 10.33) to ("Hamburg" to "Hamburg"),
        bbox(48.06, 11.36, 48.25, 11.72) to ("München" to "Bayern"),
        bbox(50.01, 8.47, 50.23, 8.80) to ("Frankfurt am Main" to "Hessen"),
        bbox(50.83, 6.77, 51.08, 7.16) to ("Köln" to "Nordrhein-Westfalen"),
        bbox(48.69, 9.04, 48.87, 9.32) to ("Stuttgart" to "Baden-Württemberg"),
        bbox(51.12, 6.69, 51.35, 6.94) to ("Düsseldorf" to "Nordrhein-Westfalen"),
        bbox(51.42, 7.30, 51.60, 7.64) to ("Dortmund" to "Nordrhein-Westfalen"),
        bbox(51.35, 6.89, 51.53, 7.14) to ("Essen" to "Nordrhein-Westfalen"),
        bbox(51.24, 12.24, 51.45, 12.54) to ("Leipzig" to "Sachsen"),
        bbox(53.01, 8.65, 53.23, 8.99) to ("Bremen" to "Bremen"),
        bbox(50.98, 13.58, 51.18, 13.97) to ("Dresden" to "Sachsen"),
        bbox(52.30, 9.61, 52.46, 9.91) to ("Hannover" to "Niedersachsen"),
        bbox(49.36, 10.98, 49.54, 11.21) to ("Nürnberg" to "Bayern"),

        // Bundesländer fallbacks
        bbox(47.27, 8.97, 50.56, 13.84) to ("Bayern" to "Bayern"),
        bbox(47.53, 7.51, 49.79, 10.50) to ("Baden-Württemberg" to "Baden-Württemberg"),
        bbox(50.32, 5.87, 52.53, 9.46) to ("Nordrhein-Westfalen" to "Nordrhein-Westfalen"),
        bbox(49.39, 7.77, 51.66, 10.23) to ("Hessen" to "Hessen"),
        bbox(51.30, 6.65, 53.89, 11.60) to ("Niedersachsen" to "Niedersachsen"),
        bbox(48.97, 6.11, 50.94, 8.51) to ("Rheinland-Pfalz" to "Rheinland-Pfalz"),
        bbox(49.11, 6.36, 49.64, 7.40) to ("Saarland" to "Saarland"),
        bbox(53.36, 8.28, 55.06, 11.31) to ("Schleswig-Holstein" to "Schleswig-Holstein"),
        bbox(53.11, 10.59, 54.68, 14.41) to ("Mecklenburg-Vorpommern" to "Mecklenburg-Vorpommern"),
        bbox(51.36, 11.27, 53.56, 14.77) to ("Brandenburg" to "Brandenburg"),
        bbox(50.94, 10.56, 53.04, 13.19) to ("Sachsen-Anhalt" to "Sachsen-Anhalt"),
        bbox(50.20, 9.88, 51.65, 12.65) to ("Thüringen" to "Thüringen"),
        bbox(50.17, 11.87, 51.68, 15.04) to ("Sachsen" to "Sachsen")
    )

    fun isSaneCoordinate(lat: Double, lng: Double): Boolean {
        if (!lat.isFinite() || !lng.isFinite()) return false
        if (lat !in -85.0..85.0 || lng !in -180.0..180.0) return false
        if (lat == 0.0 && lng == 0.0) return false
        return true
    }

    fun isWithinGermany(lat: Double, lng: Double): Boolean {
        return lat in 47.27..55.06 && lng in 5.87..15.04
    }

    fun resolve(lat: Double, lng: Double, osmTags: Map<String, String> = emptyMap()): ResolvedGeo {
        val rawCountry = osmTags["addr:country"]?.trim()?.uppercase()
            ?.takeIf { it.length == 2 && it.all { ch -> ch in 'A'..'Z' } }
        val osmCity = (osmTags["addr:city"] ?: osmTags["addr:town"] ?: osmTags["addr:village"])
            ?.trim()?.takeIf { it.isNotBlank() }
        val osmState = osmTags["addr:state"]?.trim()?.takeIf { it.isNotBlank() }

        val inMalaysia = rawCountry == "MY" || (rawCountry == null && MalaysiaGeoUtils.isWithinMalaysia(lat, lng))
        if (inMalaysia) {
            val my = MalaysiaGeoUtils.lookup(lat, lng)
            val resolvedState = osmState ?: my.state.takeUnless { it == "Malaysia" }
            val resolvedCity = osmCity ?: my.city.takeUnless { it == "Malaysia" } ?: resolvedState ?: ""
            return ResolvedGeo(
                city = resolvedCity,
                state = resolvedState,
                countryCode = "MY",
                country = "Malaysia"
            )
        }

        val inGermany = rawCountry == "DE" || (rawCountry == null && isWithinGermany(lat, lng))
        if (inGermany) {
            val matched = GERMAN_REGIONS.firstOrNull { (box, _) ->
                lat in box.south..box.north && lng in box.west..box.east
            }?.second
            val resolvedState = osmState ?: matched?.second
            val resolvedCity = osmCity ?: matched?.first ?: resolvedState ?: ""
            return ResolvedGeo(
                city = resolvedCity,
                state = resolvedState,
                countryCode = "DE",
                country = "Germany"
            )
        }

        val countryName = rawCountry?.let { COUNTRY_NAMES[it] ?: it }
        return ResolvedGeo(
            city = osmCity ?: osmState ?: "",
            state = osmState,
            countryCode = rawCountry,
            country = countryName
        )
    }

    private fun bbox(south: Double, west: Double, north: Double, east: Double) =
        BoundingBox(south = south, west = west, north = north, east = east)
}
