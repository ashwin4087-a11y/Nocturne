package com.example.map

import com.example.data.model.ObservationEntity
import com.example.engine.GeoMath
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

enum class MapTileLoadState {
    LOADING_STYLE,
    READY,
    PARTIAL_OFFLINE,
    TILE_ERROR,
    MANUAL_RADAR
}

enum class HeadingSource {
    NONE,
    HARDWARE_BEARING,
    DISPLACEMENT_BEARING
}

data class ResolvedVehicleHeading(
    val bearingDegrees: Float?,
    val isReliable: Boolean,
    val source: HeadingSource
)

data class RouteVisualSplit(
    val originPoint: Pair<Double, Double>?,
    val traveledPoints: List<Pair<Double, Double>>,
    val remainingPoints: List<Pair<Double, Double>>,
    val crossTrackKm: Double,
    val progressFraction: Double
)

/**
 * Pure presentation helpers for map overlays, smooth marker movement, accuracy radius geometry,
 * and honest vehicle bearing without modifying ETA, alarm, or GPS polling engines.
 */
object LiveMapGeometry {
    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val MIN_MOVING_SPEED_KMH = 3.5
    private const val MAX_RELIABLE_HEADING_ACCURACY_M = 75f
    private const val MIN_DISPLACEMENT_FOR_HEADING_KM = 0.025 // 25 meters
    private const val MAX_OBSERVATION_GAP_FOR_HEADING_MS = 5 * 60_000L

    /**
     * Resolves an honest travel heading from hardware GPS bearing or recent validated displacement.
     * Never fabricates a heading when stationary, missing a fresh fix, or moving negligibly.
     */
    fun resolveVehicleHeading(
        hasFreshGps: Boolean,
        isStationary: Boolean,
        speedKmh: Double,
        accuracyMeters: Float,
        lastFixTimestampMs: Long,
        hardwareBearing: Pair<Long, Float>?,
        recentObservations: List<ObservationEntity>
    ): ResolvedVehicleHeading {
        if (!hasFreshGps || isStationary) {
            return ResolvedVehicleHeading(null, isReliable = false, source = HeadingSource.NONE)
        }

        if (speedKmh >= MIN_MOVING_SPEED_KMH &&
            hardwareBearing != null &&
            accuracyMeters in 0.1f..MAX_RELIABLE_HEADING_ACCURACY_M &&
            kotlin.math.abs(lastFixTimestampMs - hardwareBearing.first) <= 20_000L &&
            !hardwareBearing.second.isNaN() &&
            !hardwareBearing.second.isInfinite()
        ) {
            return ResolvedVehicleHeading(
                bearingDegrees = normalizeDegrees(hardwareBearing.second),
                isReliable = true,
                source = HeadingSource.HARDWARE_BEARING
            )
        }

        // Fall back to true displacement bearing from persisted valid observations.
        // When hardware Doppler speed is missing (0.0 fallback) while !isStationary, confirmed displacement >= 5 km/h still supplies honest heading.
        val ordered = recentObservations
            .filter { GeoMath.isValidCoordinate(it.lat, it.lon) && it.accuracyMeters in 0.1f..MAX_RELIABLE_HEADING_ACCURACY_M }
            .sortedBy { it.timestamp }
        val latest = ordered.lastOrNull() ?: return ResolvedVehicleHeading(null, isReliable = false, source = HeadingSource.NONE)

        for (i in ordered.size - 2 downTo 0) {
            val prev = ordered[i]
            val dt = latest.timestamp - prev.timestamp
            if (dt in 1_000L..MAX_OBSERVATION_GAP_FOR_HEADING_MS) {
                val distKm = GeoMath.calculateDistanceKm(prev.lat, prev.lon, latest.lat, latest.lon)
                val impliedSpeedKmh = distKm / (dt / 3_600_000.0)
                if (distKm >= MIN_DISPLACEMENT_FOR_HEADING_KM && (speedKmh >= MIN_MOVING_SPEED_KMH || impliedSpeedKmh >= 5.0)) {
                    val bearing = GeoMath.calculateBearing(prev.lat, prev.lon, latest.lat, latest.lon).toFloat()
                    return ResolvedVehicleHeading(
                        bearingDegrees = normalizeDegrees(bearing),
                        isReliable = true,
                        source = HeadingSource.DISPLACEMENT_BEARING
                    )
                }
            }
        }

        return ResolvedVehicleHeading(null, isReliable = false, source = HeadingSource.NONE)
    }

    /**
     * Generates a closed geodesic ring representing horizontal GPS uncertainty in meters.
     */
    fun buildAccuracyCirclePolygon(
        centerLat: Double,
        centerLon: Double,
        accuracyMeters: Float,
        vertexCount: Int = 36
    ): List<Pair<Double, Double>> {
        if (!GeoMath.isValidCoordinate(centerLat, centerLon) ||
            accuracyMeters.isNaN() ||
            accuracyMeters.isInfinite() ||
            accuracyMeters <= 0f
        ) {
            return emptyList()
        }
        val clampedRadiusM = accuracyMeters.coerceIn(5f, 5_000f).toDouble()
        val angularDist = clampedRadiusM / EARTH_RADIUS_METERS
        val lat1 = Math.toRadians(centerLat)
        val lon1 = Math.toRadians(centerLon)
        val sinLat1 = sin(lat1)
        val cosLat1 = cos(lat1)
        val sinAng = sin(angularDist)
        val cosAng = cos(angularDist)

        val steps = vertexCount.coerceAtLeast(12)
        val ring = ArrayList<Pair<Double, Double>>(steps + 1)
        for (i in 0 until steps) {
            val bearing = 2.0 * Math.PI * i / steps
            val lat2 = asin((sinLat1 * cosAng + cosLat1 * sinAng * cos(bearing)).coerceIn(-1.0, 1.0))
            val lon2 = lon1 + atan2(
                sin(bearing) * sinAng * cosLat1,
                cosAng - sinLat1 * sin(lat2)
            )
            ring.add(Pair(Math.toDegrees(lat2), Math.toDegrees(lon2)))
        }
        ring.add(ring.first())
        return ring
    }

    /**
     * Splits a verified polyline into traveled prefix and remaining portion relative to the current GPS fix.
     * Never fabricates a route when fewer than 2 verified coordinates exist.
     */
    fun splitRouteProgress(
        vehicleLat: Double?,
        vehicleLon: Double?,
        verifiedPolylinePoints: List<Pair<Double, Double>>,
        explicitOriginPoint: Pair<Double, Double>? = null
    ): RouteVisualSplit {
        if (verifiedPolylinePoints.size < 2) {
            val validOrigin = explicitOriginPoint?.takeIf { GeoMath.isValidCoordinate(it.first, it.second) }
            return RouteVisualSplit(
                originPoint = validOrigin,
                traveledPoints = emptyList(),
                remainingPoints = emptyList(),
                crossTrackKm = 0.0,
                progressFraction = 0.0
            )
        }

        val origin = explicitOriginPoint?.takeIf { GeoMath.isValidCoordinate(it.first, it.second) }
            ?: verifiedPolylinePoints.first()

        if (vehicleLat == null || vehicleLon == null || !GeoMath.isValidCoordinate(vehicleLat, vehicleLon)) {
            return RouteVisualSplit(
                originPoint = origin,
                traveledPoints = emptyList(),
                remainingPoints = verifiedPolylinePoints,
                crossTrackKm = 0.0,
                progressFraction = 0.0
            )
        }

        val projection = GeoMath.projectOntoPolyline(vehicleLat, vehicleLon, verifiedPolylinePoints)
            ?: return RouteVisualSplit(
                originPoint = origin,
                traveledPoints = emptyList(),
                remainingPoints = verifiedPolylinePoints,
                crossTrackKm = 0.0,
                progressFraction = 0.0
            )

        val projected = Pair(projection.projectedLat, projection.projectedLon)
        val splitIndex = projection.segmentIndex.coerceIn(0, verifiedPolylinePoints.size - 2)

        val traveled = buildList {
            for (i in 0..splitIndex) {
                add(verifiedPolylinePoints[i])
            }
            if (lastOrNull() != projected) add(projected)
        }.let { if (it.size >= 2) it else emptyList() }

        val remaining = buildList {
            add(projected)
            for (i in (splitIndex + 1) until verifiedPolylinePoints.size) {
                val p = verifiedPolylinePoints[i]
                if (lastOrNull() != p) add(p)
            }
        }.let { if (it.size >= 2) it else verifiedPolylinePoints }

        return RouteVisualSplit(
            originPoint = origin,
            traveledPoints = traveled,
            remainingPoints = remaining,
            crossTrackKm = projection.crossTrackKm,
            progressFraction = projection.progressFraction
        )
    }

    /**
     * Suppresses tiny stationary GPS jitter so auto-follow camera remains smooth.
     */
    fun shouldAnimateCameraToFix(
        lastCameraLat: Double?,
        lastCameraLon: Double?,
        targetLat: Double,
        targetLon: Double,
        minDisplacementMeters: Double = 12.0
    ): Boolean {
        if (!GeoMath.isValidCoordinate(targetLat, targetLon)) return false
        if (lastCameraLat == null || lastCameraLon == null) return true
        val distMeters = GeoMath.calculateDistanceKm(lastCameraLat, lastCameraLon, targetLat, targetLon) * 1000.0
        return distMeters >= minDisplacementMeters
    }

    /**
     * Returns shortest-path target angle relative to [currentDegrees] so crossing north
     * (e.g. 350° -> 10°) never spins backwards 340°.
     */
    fun shortestAngleTarget(currentDegrees: Float, targetDegrees: Float): Float {
        val currentMod = normalizeDegrees(currentDegrees)
        val targetMod = normalizeDegrees(targetDegrees)
        var delta = targetMod - currentMod
        if (delta > 180f) delta -= 360f
        if (delta < -180f) delta += 360f
        return currentDegrees + delta
    }

    fun normalizeDegrees(deg: Float): Float {
        val m = deg % 360f
        return if (m < 0f) m + 360f else m
    }
}
