package com.example.routing

import com.example.data.model.DestinationSuggestion

/**
 * Verified road route geometry returned by an external road routing engine (e.g., OSRM).
 * A road route is an estimate for bus journeys unless matched against an official operator timetable.
 */
data class VerifiedRoadRoute(
    val distanceKm: Double,
    val durationMinutes: Int,
    val polylinePoints: List<Pair<Double, Double>>,
    val summary: String,
    val providerAttribution: String
)

/**
 * Verified railway track corridor geometry returned by a rail data source (e.g., OSM/Overpass).
 * Never substitutes road routes or straight-line interpolations for railway tracks.
 */
data class VerifiedRailCorridor(
    val distanceKm: Double,
    val durationMinutes: Int?,
    val polylinePoints: List<Pair<Double, Double>>,
    val summary: String,
    val providerAttribution: String
)

/**
 * Replaceable place and station search provider (e.g., OpenStreetMap Nominatim).
 */
interface GeocodingProvider {
    suspend fun search(query: String, limit: Int = 8): Result<List<DestinationSuggestion>>
}

/**
 * Replaceable reverse geocoding provider mapping GPS coordinates into a human-readable address.
 */
interface ReverseGeocodingProvider {
    suspend fun reverseGeocode(lat: Double, lon: Double): Result<com.example.data.model.HumanReadableLocation?>
}

/**
 * Replaceable road routing provider (e.g., OSRM).
 */
interface RoadRoutingProvider {
    suspend fun getRoadRoute(
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double
    ): Result<VerifiedRoadRoute?>
}

/**
 * Replaceable railway geometry provider (e.g., OSM railway data / local rail dataset).
 */
interface RailDataProvider {
    suspend fun getRailCorridor(
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double
    ): Result<VerifiedRailCorridor?>
}
