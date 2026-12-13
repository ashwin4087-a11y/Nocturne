package com.example.data.db

import com.example.data.model.PersistedRouteEntity
import com.example.engine.GeoMath

/**
 * Validates and serializes verified road/rail polylines for Room persistence.
 * Refuses to persist fabricated, unverified, or malformed route geometry.
 */
object RouteGeometryCodec {
    const val STATUS_VERIFIED_ROAD_ESTIMATE = "VERIFIED_ROAD_ESTIMATE"
    const val STATUS_VERIFIED_RAIL_TRACK = "VERIFIED_RAIL_TRACK"

    private val ALLOWED_VERIFIED_STATUSES = setOf(
        STATUS_VERIFIED_ROAD_ESTIMATE,
        STATUS_VERIFIED_RAIL_TRACK
    )

    private val ALLOWED_ROUTE_TYPES = setOf(
        "HIGHWAY_BUS",
        "RAIL_CORRIDOR"
    )

    fun isAllowedVerifiedRoute(
        routeType: String,
        verificationStatus: String,
        providerName: String,
        providerProvenance: String,
        distanceKm: Double,
        points: List<Pair<Double, Double>>
    ): Boolean {
        if (routeType !in ALLOWED_ROUTE_TYPES) return false
        if (verificationStatus !in ALLOWED_VERIFIED_STATUSES) return false
        if (providerName.isBlank() || providerProvenance.isBlank()) return false
        if (distanceKm <= 0.0 || distanceKm.isNaN() || distanceKm.isInfinite()) return false
        if (points.size < 2) return false
        return points.all { GeoMath.isValidCoordinate(it.first, it.second) }
    }

    fun serialize(points: List<Pair<Double, Double>>): String? {
        if (points.size < 2) return null
        val sb = StringBuilder(points.size * 24 + 2)
        sb.append('[')
        for ((index, pt) in points.withIndex()) {
            if (!GeoMath.isValidCoordinate(pt.first, pt.second)) return null
            if (index > 0) sb.append(',')
            sb.append('[').append(pt.first).append(',').append(pt.second).append(']')
        }
        sb.append(']')
        return sb.toString()
    }

    fun deserialize(geometryJson: String?): List<Pair<Double, Double>> {
        if (geometryJson.isNullOrBlank()) return emptyList()
        val trimmed = geometryJson.trim()
        if (trimmed.length < 5 || !trimmed.startsWith('[') || !trimmed.endsWith(']')) {
            return emptyList()
        }
        val inner = trimmed.substring(1, trimmed.length - 1).trim()
        if (inner.isEmpty()) return emptyList()

        val result = ArrayList<Pair<Double, Double>>()
        var i = 0
        val n = inner.length
        while (i < n) {
            while (i < n && inner[i].isWhitespace()) i++
            if (i >= n) break
            if (inner[i] != '[') return emptyList()
            val closeBracket = inner.indexOf(']', startIndex = i + 1)
            if (closeBracket < 0) return emptyList()
            val pairToken = inner.substring(i + 1, closeBracket)
            if (pairToken.contains('[')) return emptyList()
            val parts = pairToken.split(',')
            if (parts.size != 2) return emptyList()
            val lat = parts[0].trim().toDoubleOrNull() ?: return emptyList()
            val lon = parts[1].trim().toDoubleOrNull() ?: return emptyList()
            if (!GeoMath.isValidCoordinate(lat, lon)) return emptyList()
            result.add(Pair(lat, lon))
            i = closeBracket + 1
            while (i < n && inner[i].isWhitespace()) i++
            if (i < n) {
                if (inner[i] != ',') return emptyList()
                i++
                // Reject trailing comma after last element
                var lookahead = i
                while (lookahead < n && inner[lookahead].isWhitespace()) lookahead++
                if (lookahead >= n) return emptyList()
            }
        }
        return if (result.size >= 2) result else emptyList()
    }

    fun buildVerifiedEntityOrNull(
        journeyId: Long? = null,
        routeKey: String,
        routeType: String,
        providerName: String,
        providerProvenance: String,
        verificationStatus: String,
        summary: String,
        distanceKm: Double,
        durationMinutes: Int,
        points: List<Pair<Double, Double>>,
        retrievedAtMs: Long
    ): PersistedRouteEntity? {
        if (!isAllowedVerifiedRoute(
                routeType = routeType,
                verificationStatus = verificationStatus,
                providerName = providerName,
                providerProvenance = providerProvenance,
                distanceKm = distanceKm,
                points = points
            )
        ) {
            return null
        }
        val json = serialize(points) ?: return null
        return PersistedRouteEntity(
            journeyId = journeyId,
            routeKey = routeKey,
            routeType = routeType,
            providerName = providerName,
            providerProvenance = providerProvenance,
            verificationStatus = verificationStatus,
            summary = summary,
            distanceKm = distanceKm,
            durationMinutes = durationMinutes.coerceAtLeast(1),
            geometryJson = json,
            retrievedAtMs = retrievedAtMs
        )
    }
}
