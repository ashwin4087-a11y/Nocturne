package com.example.engine

import com.example.data.model.ObservationEntity
import com.example.data.model.SpeedMeasurementSource
import com.example.data.model.VehicleMovementState
import com.example.service.RawLocationFix
import kotlin.math.max

data class SpatialAnchorFix(
    val lat: Double,
    val lon: Double,
    val accuracyMeters: Float,
    val timestampMs: Long,
    val elapsedRealtimeMs: Long
)

data class SpeedMeasurementResult(
    val speedKmhForStorage: Double,
    val measuredSpeedKmh: Double?,
    val source: SpeedMeasurementSource,
    val updatedAnchor: SpatialAnchorFix
)

data class MovementClassification(
    val state: VehicleMovementState,
    val isStationary: Boolean,
    val stationaryDurationMs: Long,
    val reliableSpeedKmh: Double?,
    val explanation: String
)

/**
 * Classifies genuine vehicle motion using hardware Doppler speed, monotonic-time
 * coordinate displacement, GPS uncertainty gating, and state-transition hysteresis.
 * Never treats missing or inaccurate speed as stopped/stationary.
 */
object MovementDetector {
    const val STOPPED_SPEED_THRESHOLD_KMH = 3.5
    private const val MOVING_SPEED_THRESHOLD_KMH = 4.5
    private const val DISPLACEMENT_CONFIRM_SPEED_KMH = 5.0
    private const val MAX_ACCURACY_FOR_DISPLACEMENT_M = 150f
    private const val MAX_ACCURACY_FOR_STATIONARY_CLAIM_M = 45f
    private const val MAX_ANCHOR_SPAN_MS = 180_000L
    private const val MIN_ANCHOR_DT_MS = 3_000L
    private const val BRIEF_STOP_TOLERANCE_AFTER_MOVING_MS = 90_000L
    private const val COLD_START_STATIONARY_MIN_SPAN_MS = 30_000L

    /**
     * Resolves instantaneous speed without conflating missing/coarse speed with 0.0 stopped.
     * Maintains a sliding spatial anchor so moderate vehicle motion breaks above coarse ±51m noise.
     */
    fun measureSpeed(
        lat: Double,
        lon: Double,
        accuracyMeters: Float,
        timestampMs: Long,
        receivedElapsedRealtimeMs: Long,
        hardwareSpeedMps: Float?,
        previousAnchor: SpatialAnchorFix?
    ): SpeedMeasurementResult {
        val currentAnchorCandidate = SpatialAnchorFix(
            lat = lat,
            lon = lon,
            accuracyMeters = accuracyMeters,
            timestampMs = timestampMs,
            elapsedRealtimeMs = receivedElapsedRealtimeMs
        )

        val validHardwareSpeedKmh = hardwareSpeedMps
            ?.takeIf { !it.isNaN() && !it.isInfinite() && it >= 0f }
            ?.let { it * 3.6 }
            ?.takeIf { GeoMath.isValidSpeed(it) }

        val displacementEstimate = computeDisplacementSpeed(
            lat = lat,
            lon = lon,
            accuracyMeters = accuracyMeters,
            timestampMs = timestampMs,
            elapsedRealtimeMs = receivedElapsedRealtimeMs,
            anchor = previousAnchor
        )

        // If displacement clearly proves real motion above the GPS error radius, never let a stale 0 km/h
        // hardware reading disguise genuine travel.
        if (displacementEstimate != null &&
            (validHardwareSpeedKmh == null ||
                (validHardwareSpeedKmh < STOPPED_SPEED_THRESHOLD_KMH && displacementEstimate.first >= DISPLACEMENT_CONFIRM_SPEED_KMH))
        ) {
            return SpeedMeasurementResult(
                speedKmhForStorage = displacementEstimate.first,
                measuredSpeedKmh = displacementEstimate.first,
                source = SpeedMeasurementSource.DISPLACEMENT_ELAPSED_TIME,
                updatedAnchor = currentAnchorCandidate
            )
        }

        if (validHardwareSpeedKmh != null) {
            val nextAnchor = if (previousAnchor == null ||
                (receivedElapsedRealtimeMs - previousAnchor.elapsedRealtimeMs) >= MAX_ANCHOR_SPAN_MS ||
                validHardwareSpeedKmh >= STOPPED_SPEED_THRESHOLD_KMH
            ) {
                currentAnchorCandidate
            } else {
                previousAnchor
            }
            return SpeedMeasurementResult(
                speedKmhForStorage = validHardwareSpeedKmh,
                measuredSpeedKmh = validHardwareSpeedKmh,
                source = SpeedMeasurementSource.HARDWARE_DOPPLER,
                updatedAnchor = nextAnchor
            )
        }

        // Missing speed and displacement is still within uncertainty circle: keep anchor alive
        // so consecutive fixes over 30s-120s accumulate enough distance to exceed ±51m uncertainty.
        val anchorDt = if (previousAnchor != null) {
            effectiveDeltaMs(previousAnchor, timestampMs, receivedElapsedRealtimeMs)
        } else {
            0L
        }
        val shouldKeepPreviousAnchor = previousAnchor != null &&
            anchorDt in 0L until MAX_ANCHOR_SPAN_MS &&
            accuracyMeters <= MAX_ACCURACY_FOR_DISPLACEMENT_M

        return SpeedMeasurementResult(
            speedKmhForStorage = 0.0,
            measuredSpeedKmh = null,
            source = SpeedMeasurementSource.UNKNOWN,
            updatedAnchor = if (shouldKeepPreviousAnchor) previousAnchor!! else currentAnchorCandidate
        )
    }

    /**
     * Classifies current movement state from recent valid observations, displacement continuity,
     * and speed provenance without oscillating on brief red-light halts or coarse fixes.
     */
    fun classify(
        recentObservations: List<ObservationEntity>,
        currentTimeMs: Long,
        isGpsStale: Boolean,
        latestSpeedSource: SpeedMeasurementSource? = null,
        previousState: VehicleMovementState? = null
    ): MovementClassification {
        val validObs = recentObservations.filter {
            GeoMath.isValidCoordinate(it.lat, it.lon) &&
                GeoMath.isValidAccuracy(it.accuracyMeters) &&
                it.accuracyMeters <= MAX_ACCURACY_FOR_DISPLACEMENT_M
        }

        if (isGpsStale || validObs.isEmpty()) {
            return MovementClassification(
                state = VehicleMovementState.SPEED_UNKNOWN,
                isStationary = false,
                stationaryDurationMs = 0L,
                reliableSpeedKmh = null,
                explanation = if (isGpsStale) "GPS signal stale; movement speed unknown." else "Awaiting valid GPS observations."
            )
        }

        val latest = validObs.first()
        val recentMovingObs = validObs.filter { it.speedKmh >= MOVING_SPEED_THRESHOLD_KMH }
        val wasRecentlyMoving = recentMovingObs.any { (currentTimeMs - it.timestamp) in 1L..300_000L }

        // Check confirmed stationary run FIRST so pre-stop points 160s back on the highway do not
        // falsely mark a parked bus as still moving once it has halted consistently at one spot.
        val allowStationaryCheck = when {
            latestSpeedSource == SpeedMeasurementSource.UNKNOWN -> {
                val accurateStoppedRun = validObs.takeWhile {
                    it.speedKmh < STOPPED_SPEED_THRESHOLD_KMH && it.accuracyMeters <= 35f
                }
                if (accurateStoppedRun.size >= 3) {
                    val oldest = accurateStoppedRun.last()
                    val newest = accurateStoppedRun.first()
                    val spanMs = max(0L, currentTimeMs - oldest.timestamp)
                    val spanM = GeoMath.calculateDistanceKm(oldest.lat, oldest.lon, newest.lat, newest.lon) * 1000.0
                    spanMs >= 120_000L && spanM <= 25.0
                } else {
                    false
                }
            }
            latest.accuracyMeters > MAX_ACCURACY_FOR_STATIONARY_CLAIM_M && latest.speedKmh < STOPPED_SPEED_THRESHOLD_KMH -> false
            else -> true
        }

        if (allowStationaryCheck) {
            val stoppedRun = validObs.takeWhile { it.speedKmh < STOPPED_SPEED_THRESHOLD_KMH }
            val minRequiredFixes = if (wasRecentlyMoving) 3 else 2
            val minRequiredSpanMs = if (wasRecentlyMoving) BRIEF_STOP_TOLERANCE_AFTER_MOVING_MS else COLD_START_STATIONARY_MIN_SPAN_MS

            if (stoppedRun.size >= minRequiredFixes) {
                val oldestStopped = stoppedRun.last()
                val newestStopped = stoppedRun.first()
                val observedStopSpanMs = max(0L, newestStopped.timestamp - oldestStopped.timestamp)
                val durationFromCurrentMs = max(0L, currentTimeMs - oldestStopped.timestamp)

                val spanKm = GeoMath.calculateDistanceKm(oldestStopped.lat, oldestStopped.lon, newestStopped.lat, newestStopped.lon)
                val spanMeters = spanKm * 1000.0
                val stopNoiseFloor = max(35.0, max(oldestStopped.accuracyMeters, newestStopped.accuracyMeters) * 1.4)

                if (spanMeters <= stopNoiseFloor && (observedStopSpanMs >= minRequiredSpanMs || durationFromCurrentMs >= minRequiredSpanMs)) {
                    return MovementClassification(
                        state = VehicleMovementState.STATIONARY,
                        isStationary = true,
                        stationaryDurationMs = durationFromCurrentMs,
                        reliableSpeedKmh = 0.0,
                        explanation = "Vehicle stationary for ${(durationFromCurrentMs / 60_000L)} min."
                    )
                }
            }
        }

        val netDisplacementSpeed = computeWindowDisplacementSpeedKmh(validObs)
        val hasDisplacementMotion = netDisplacementSpeed != null && netDisplacementSpeed >= DISPLACEMENT_CONFIRM_SPEED_KMH

        if (hasDisplacementMotion) {
            val effectiveSpeed = max(latest.speedKmh, netDisplacementSpeed!!)
            return MovementClassification(
                state = VehicleMovementState.MOVING,
                isStationary = false,
                stationaryDurationMs = 0L,
                reliableSpeedKmh = effectiveSpeed,
                explanation = "Vehicle displacement confirms active movement (~${effectiveSpeed.toInt()} km/h)."
            )
        }

        if (latest.speedKmh >= MOVING_SPEED_THRESHOLD_KMH) {
            return MovementClassification(
                state = VehicleMovementState.MOVING,
                isStationary = false,
                stationaryDurationMs = 0L,
                reliableSpeedKmh = latest.speedKmh,
                explanation = "Vehicle moving at ~${latest.speedKmh.toInt()} km/h."
            )
        }

        // Handle explicit missing/unknown speed cleanly without misclassifying coarse fixes as STATIONARY
        if (latestSpeedSource == SpeedMeasurementSource.UNKNOWN) {
            if (wasRecentlyMoving && (currentTimeMs - recentMovingObs.first().timestamp) < BRIEF_STOP_TOLERANCE_AFTER_MOVING_MS) {
                val recentSpeed = recentMovingObs.first().speedKmh
                return MovementClassification(
                    state = VehicleMovementState.MOVING,
                    isStationary = false,
                    stationaryDurationMs = 0L,
                    reliableSpeedKmh = recentSpeed,
                    explanation = "Instantaneous speed temporarily unavailable; retaining recent movement context (~${recentSpeed.toInt()} km/h)."
                )
            }
            return MovementClassification(
                state = VehicleMovementState.SPEED_UNKNOWN,
                isStationary = false,
                stationaryDurationMs = 0L,
                reliableSpeedKmh = null,
                explanation = "Speed metadata unavailable from provider at ±${latest.accuracyMeters.toInt()}m accuracy."
            )
        }

        // Coarse fixes (> 45m) reporting 0 km/h without multi-minute confirmed stillness stay SPEED_UNKNOWN
        if (latest.accuracyMeters > MAX_ACCURACY_FOR_STATIONARY_CLAIM_M && latest.speedKmh < STOPPED_SPEED_THRESHOLD_KMH) {
            return MovementClassification(
                state = VehicleMovementState.SPEED_UNKNOWN,
                isStationary = false,
                stationaryDurationMs = 0L,
                reliableSpeedKmh = null,
                explanation = "Coarse GPS accuracy (±${latest.accuracyMeters.toInt()}m); avoiding premature stationary classification."
            )
        }

        // Hysteresis: retain prior MOVING briefly over short traffic stops (< 90s), otherwise SPEED_UNKNOWN
        if (wasRecentlyMoving || previousState == VehicleMovementState.MOVING) {
            val latestMoving = recentMovingObs.firstOrNull()
            if (latestMoving != null && (currentTimeMs - latestMoving.timestamp) < BRIEF_STOP_TOLERANCE_AFTER_MOVING_MS) {
                return MovementClassification(
                    state = VehicleMovementState.MOVING,
                    isStationary = false,
                    stationaryDurationMs = 0L,
                    reliableSpeedKmh = latestMoving.speedKmh,
                    explanation = "Brief deceleration/halt under 90s; treating stop as transient."
                )
            }
        }

        return MovementClassification(
            state = VehicleMovementState.SPEED_UNKNOWN,
            isStationary = false,
            stationaryDurationMs = 0L,
            reliableSpeedKmh = null,
            explanation = "Collecting additional consistent GPS fixes to classify movement."
        )
    }

    private fun computeDisplacementSpeed(
        lat: Double,
        lon: Double,
        accuracyMeters: Float,
        timestampMs: Long,
        elapsedRealtimeMs: Long,
        anchor: SpatialAnchorFix?
    ): Pair<Double, Double>? {
        val ref = anchor ?: return null
        if (accuracyMeters > MAX_ACCURACY_FOR_DISPLACEMENT_M || ref.accuracyMeters > MAX_ACCURACY_FOR_DISPLACEMENT_M) {
            return null
        }
        val dtMs = effectiveDeltaMs(ref, timestampMs, elapsedRealtimeMs)
        if (dtMs !in MIN_ANCHOR_DT_MS..MAX_ANCHOR_SPAN_MS) {
            return null
        }
        val distKm = GeoMath.calculateDistanceKm(ref.lat, ref.lon, lat, lon)
        val distMeters = distKm * 1000.0
        val noiseFloorMeters = max(18.0, (accuracyMeters + ref.accuracyMeters) * 0.85)
        if (distMeters <= noiseFloorMeters) {
            return null
        }
        val dtHours = dtMs / 3_600_000.0
        val speedKmh = distKm / dtHours
        return if (GeoMath.isValidSpeed(speedKmh) && speedKmh <= 150.0) {
            Pair(speedKmh, distMeters)
        } else {
            null
        }
    }

    private fun computeWindowDisplacementSpeedKmh(validObs: List<ObservationEntity>): Double? {
        if (validObs.size < 2) return null
        val newest = validObs.first()
        for (i in 1 until minOf(validObs.size, 8)) {
            val older = validObs[i]
            val dtMs = newest.timestamp - older.timestamp
            if (dtMs < MIN_ANCHOR_DT_MS) continue
            if (dtMs > MAX_ANCHOR_SPAN_MS) break
            val distKm = GeoMath.calculateDistanceKm(older.lat, older.lon, newest.lat, newest.lon)
            val distMeters = distKm * 1000.0
            val noiseFloorMeters = max(25.0, (newest.accuracyMeters + older.accuracyMeters) * 1.1)
            if (distMeters > noiseFloorMeters) {
                val speed = distKm / (dtMs / 3_600_000.0)
                if (GeoMath.isValidSpeed(speed) && speed <= 150.0) {
                    return speed
                }
            }
        }
        return null
    }

    private fun effectiveDeltaMs(
        anchor: SpatialAnchorFix,
        timestampMs: Long,
        elapsedRealtimeMs: Long
    ): Long {
        val elapsedDelta = elapsedRealtimeMs - anchor.elapsedRealtimeMs
        return if (elapsedDelta > 0L) elapsedDelta else (timestampMs - anchor.timestampMs)
    }
}
