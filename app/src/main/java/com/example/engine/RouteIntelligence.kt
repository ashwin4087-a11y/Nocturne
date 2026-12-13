package com.example.engine

import com.example.data.db.RouteGeometryCodec
import com.example.data.model.DistanceSource
import com.example.data.model.PersistedRouteEntity
import com.example.data.model.RouteOption

data class VerifiedGeometryAssessment(
    val isUsable: Boolean,
    val polylinePoints: List<Pair<Double, Double>>,
    val routeType: String?,
    val providerName: String?,
    val verificationStatus: String?,
    val disabledReason: String?
)

data class RemainingDistanceAssessment(
    val effectiveRemainingKm: Double,
    val straightLineKm: Double,
    val isUsingVerifiedPolyline: Boolean,
    val isOffCorridorDetour: Boolean,
    val crossTrackKm: Double,
    val progressFraction: Double,
    val limitationNotice: String?
)

/**
 * Enforces road vs rail route verification and provenance before allowing geometry-dependent
 * remaining-distance, ETA, or route-deviation calculations.
 */
object RouteIntelligence {
    const val OFF_CORRIDOR_ETA_FALLBACK_KM = 10.0

    fun assessVerifiedGeometry(
        transportMode: String,
        routeDistanceSource: String,
        persistedRoute: PersistedRouteEntity?,
        activeRouteOption: RouteOption?,
        activePolylinePoints: List<Pair<Double, Double>>
    ): VerifiedGeometryAssessment {
        if (routeDistanceSource != "MAPPED_ROUTE") {
            return disabled(
                "No mapped route geometry active ($routeDistanceSource). Geometry-dependent ETA and deviation disabled."
            )
        }

        val normalizedMode = transportMode.trim().uppercase()
        val expectedRouteType = if (normalizedMode == "TRAIN") "RAIL_CORRIDOR" else "HIGHWAY_BUS"
        val expectedStatus = if (normalizedMode == "TRAIN") {
            RouteGeometryCodec.STATUS_VERIFIED_RAIL_TRACK
        } else {
            RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE
        }

        // 1. Prefer durably persisted Room route when present
        if (persistedRoute != null) {
            if (persistedRoute.routeType != expectedRouteType ||
                persistedRoute.verificationStatus != expectedStatus
            ) {
                return disabled(
                    "Persisted route type (${persistedRoute.routeType}/${persistedRoute.verificationStatus}) " +
                        "does not match $normalizedMode mode; cross-mode geometry disabled."
                )
            }
            if (persistedRoute.providerName.isBlank() || persistedRoute.providerProvenance.isBlank()) {
                return disabled("Persisted route lacks provider provenance; geometry disabled.")
            }
            val pts = RouteGeometryCodec.deserialize(persistedRoute.geometryJson)
            if (pts.size < 2 || GeoMath.calculatePolylineDistanceKm(pts) <= 0.0) {
                return disabled("Persisted route geometry is malformed or empty; geometry disabled.")
            }
            return VerifiedGeometryAssessment(
                isUsable = true,
                polylinePoints = pts,
                routeType = persistedRoute.routeType,
                providerName = persistedRoute.providerName,
                verificationStatus = persistedRoute.verificationStatus,
                disabledReason = null
            )
        }

        // 2. Otherwise require verified in-memory RouteOption matching mode and provenance
        if (activeRouteOption != null &&
            activeRouteOption.distanceSource == DistanceSource.MAPPED_ROUTE &&
            activeRouteOption.mode.name == expectedRouteType &&
            activeRouteOption.verificationStatus == expectedStatus &&
            !activeRouteOption.providerName.isNullOrBlank() &&
            !activeRouteOption.providerProvenance.isNullOrBlank()
        ) {
            val pts = if (activePolylinePoints.size >= 2) {
                activePolylinePoints
            } else {
                activeRouteOption.polylinePoints
            }
            if (pts.size >= 2 &&
                pts.all { GeoMath.isValidCoordinate(it.first, it.second) } &&
                GeoMath.calculatePolylineDistanceKm(pts) > 0.0
            ) {
                return VerifiedGeometryAssessment(
                    isUsable = true,
                    polylinePoints = pts,
                    routeType = activeRouteOption.mode.name,
                    providerName = activeRouteOption.providerName,
                    verificationStatus = activeRouteOption.verificationStatus,
                    disabledReason = null
                )
            }
        }

        if (activeRouteOption != null && activeRouteOption.mode.name != expectedRouteType) {
            return disabled(
                "Route option mode (${activeRouteOption.mode.name}) cannot be applied to a $normalizedMode journey."
            )
        }

        return disabled(
            "Verified ${if (normalizedMode == "TRAIN") "railway track" else "road"} geometry unavailable; " +
                "geometry-dependent ETA and deviation monitoring disabled."
        )
    }

    fun computeRemainingRouteDistance(
        currentLat: Double,
        currentLon: Double,
        destLat: Double,
        destLon: Double,
        circuityFactor: Double,
        transportMode: String,
        geometryAssessment: VerifiedGeometryAssessment
    ): RemainingDistanceAssessment {
        val straightLineKm = GeoMath.calculateDistanceKm(currentLat, currentLon, destLat, destLon)

        if (!geometryAssessment.isUsable) {
            val fallbackKm = if (circuityFactor > 1.0) {
                GeoMath.calculateRouteDistanceKm(currentLat, currentLon, destLat, destLon, circuityFactor)
            } else {
                straightLineKm
            }
            return RemainingDistanceAssessment(
                effectiveRemainingKm = fallbackKm,
                straightLineKm = straightLineKm,
                isUsingVerifiedPolyline = false,
                isOffCorridorDetour = false,
                crossTrackKm = 0.0,
                progressFraction = 0.0,
                limitationNotice = geometryAssessment.disabledReason
                    ?: "Verified route geometry unavailable for $transportMode."
            )
        }

        val pts = geometryAssessment.polylinePoints
        val projection = GeoMath.projectOntoPolyline(currentLat, currentLon, pts)
        if (projection == null) {
            val fallbackKm = GeoMath.calculateRouteDistanceKm(currentLat, currentLon, destLat, destLon, circuityFactor)
            return RemainingDistanceAssessment(
                effectiveRemainingKm = fallbackKm,
                straightLineKm = straightLineKm,
                isUsingVerifiedPolyline = false,
                isOffCorridorDetour = false,
                crossTrackKm = 0.0,
                progressFraction = 0.0,
                limitationNotice = "Unable to project current coordinates onto verified route polyline."
            )
        }

        // Account cleanly if mapped polyline terminates slightly short of destination pin
        val endGapKm = GeoMath.calculateDistanceKm(
            pts.last().first, pts.last().second,
            destLat, destLon
        )
        val routeTailOffsetKm = if (endGapKm in 0.05..3.0 && straightLineKm > 0.25) endGapKm else 0.0
        val polyRemainingKm = projection.remainingAlongPolylineKm + routeTailOffsetKm

        return if (projection.crossTrackKm > OFF_CORRIDOR_ETA_FALLBACK_KM) {
            RemainingDistanceAssessment(
                effectiveRemainingKm = maxOf(polyRemainingKm, straightLineKm),
                straightLineKm = straightLineKm,
                isUsingVerifiedPolyline = false,
                isOffCorridorDetour = true,
                crossTrackKm = projection.crossTrackKm,
                progressFraction = projection.progressFraction,
                limitationNotice = "Vehicle is ${((projection.crossTrackKm * 10).toInt() / 10.0)} km off verified corridor; using conservative distance estimate."
            )
        } else {
            RemainingDistanceAssessment(
                effectiveRemainingKm = polyRemainingKm,
                straightLineKm = straightLineKm,
                isUsingVerifiedPolyline = true,
                isOffCorridorDetour = false,
                crossTrackKm = projection.crossTrackKm,
                progressFraction = projection.progressFraction,
                limitationNotice = null
            )
        }
    }

    private fun disabled(reason: String): VerifiedGeometryAssessment {
        return VerifiedGeometryAssessment(
            isUsable = false,
            polylinePoints = emptyList(),
            routeType = null,
            providerName = null,
            verificationStatus = null,
            disabledReason = reason
        )
    }
}
