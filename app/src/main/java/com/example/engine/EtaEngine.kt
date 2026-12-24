package com.example.engine

import com.example.data.model.ConfidenceLevel
import com.example.data.model.EtaResult
import com.example.data.model.ObservationEntity
import com.example.data.model.SpeedMeasurementSource
import com.example.data.model.VehicleMovementState
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

object EtaEngine {
    private const val DEFAULT_TRANSIT_SPEED_KMH = 55.0
    private const val DEFAULT_BUS_HIGHWAY_CRUISE_KMH = 56.0
    private const val DEFAULT_TRAIN_CRUISE_KMH = 62.0
    private const val DEFAULT_CAR_HIGHWAY_CRUISE_KMH = 54.0
    private const val TERMINAL_APPROACH_SPEED_KMH = 36.0
    private const val TERMINAL_APPROACH_CAP_KM = 8.0
    private const val MIN_MOVING_SPEED_KMH = 22.0
    private const val MAX_PLAUSIBLE_SPEED_KMH = 140.0
    private const val STOPPED_SPEED_THRESHOLD_KMH = 3.5
    private const val STALE_GPS_THRESHOLD_MS = 5 * 60 * 1000L // 5 minutes
    const val MAX_ARRIVAL_ACCURACY_METERS = 100f

    /**
     * Calculates uncertainty-aware, movement-aware, and horizon-blended ETA.
     */
    fun calculateEta(
        remainingRouteKm: Double,
        straightLineKm: Double,
        recentObservations: List<ObservationEntity>,
        lastFixTimestamp: Long,
        isRouteAware: Boolean = true,
        currentTimeMs: Long = System.currentTimeMillis(),
        hasVerifiedRouteGeometry: Boolean = isRouteAware,
        geometryLimitationReason: String? = null,
        crossTrackOffCorridorKm: Double = 0.0,
        latestAccuracyMeters: Float? = recentObservations.firstOrNull()?.accuracyMeters,
        latestSpeedSource: SpeedMeasurementSource? = null,
        transportMode: String = "BUS",
        historicalSpeedMultiplier: Double = 1.0,
        previousMovementState: VehicleMovementState? = null
    ): EtaResult {
        val geometryUsable = isRouteAware && hasVerifiedRouteGeometry
        val isOffCorridor = geometryUsable && crossTrackOffCorridorKm > RouteIntelligence.OFF_CORRIDOR_ETA_FALLBACK_KM
        val validObs = recentObservations.filter { it.accuracyMeters <= 120f }
        val hasUsableGpsFix = lastFixTimestamp > 0L || validObs.isNotEmpty()
        val fixAgeMs = if (lastFixTimestamp > 0) (currentTimeMs - lastFixTimestamp).coerceAtLeast(0L) else 0L
        val isGpsStale = lastFixTimestamp > 0 && fixAgeMs > STALE_GPS_THRESHOLD_MS

        if (!hasUsableGpsFix) {
            val nominalSpeed = nominalCruiseSpeedFor(transportMode) * historicalSpeedMultiplier.coerceIn(0.85, 1.15)
            val baselinePoint = max(
                10,
                ((remainingRouteKm.coerceAtLeast(15.0) / nominalSpeed) * 60.0).roundToInt()
            )
            return EtaResult(
                pointMinutes = baselinePoint,
                lowerMinutes = max(5, (baselinePoint * 0.55).roundToInt()),
                upperMinutes = max(baselinePoint + 15, (baselinePoint * 1.65).roundToInt()),
                confidence = ConfidenceLevel.UNRELIABLE,
                distanceRemainingKm = remainingRouteKm,
                straightLineKm = straightLineKm,
                effectiveSpeedKmh = 0.0,
                isStationary = false,
                stationaryDurationMs = 0L,
                isRouteAware = geometryUsable,
                explanation = "Awaiting valid GPS fix; arrival estimate cannot be confirmed until signal is acquired.",
                movementState = VehicleMovementState.SPEED_UNKNOWN,
                estimatedArrivalTimeMs = currentTimeMs + baselinePoint * 60_000L
            )
        }

        val isLatestFixAccurateForArrival = (latestAccuracyMeters == null && validObs.isNotEmpty()) ||
            (latestAccuracyMeters != null && GeoMath.isValidAccuracy(latestAccuracyMeters) && latestAccuracyMeters <= MAX_ARRIVAL_ACCURACY_METERS)

        if (!isGpsStale && (remainingRouteKm <= 0.25 || straightLineKm <= 0.20) && isLatestFixAccurateForArrival) {
            return EtaResult(
                pointMinutes = 0,
                lowerMinutes = 0,
                upperMinutes = 1,
                confidence = ConfidenceLevel.HIGH,
                distanceRemainingKm = remainingRouteKm,
                straightLineKm = straightLineKm,
                effectiveSpeedKmh = 0.0,
                isStationary = true,
                stationaryDurationMs = 0L,
                isRouteAware = geometryUsable,
                explanation = "Destination reached or within arrival perimeter.",
                movementState = VehicleMovementState.STATIONARY,
                estimatedArrivalTimeMs = currentTimeMs
            )
        }

        // --- 1. THREE-STATE MOVEMENT CLASSIFICATION (MOVING / STATIONARY / SPEED_UNKNOWN) ---
        val movementClassification = MovementDetector.classify(
            recentObservations = recentObservations,
            currentTimeMs = currentTimeMs,
            isGpsStale = isGpsStale,
            latestSpeedSource = latestSpeedSource,
            previousState = previousMovementState
        )
        val movementState = movementClassification.state
        val isStationary = movementClassification.isStationary
        val stationaryDurationMs = movementClassification.stationaryDurationMs
        val stoppedMinutes = (stationaryDurationMs / 60000).toInt()

        // --- 2. MOVING CRUISING SPEED & HORIZON-BLENDED CORRIDOR MODEL ---
        val movingObs = validObs.filter { it.speedKmh >= STOPPED_SPEED_THRESHOLD_KMH }
        val calibratedPriorCruise = (nominalCruiseSpeedFor(transportMode) * historicalSpeedMultiplier.coerceIn(0.85, 1.15))
            .coerceIn(MIN_MOVING_SPEED_KMH, MAX_PLAUSIBLE_SPEED_KMH)

        val movingCruisingSpeed: Double
        val speedVariance: Double

        if (movingObs.size >= 3) {
            var weightedSpeedSum = 0.0
            var weightSum = 0.0
            var alpha = 1.0

            for (obs in movingObs.take(20)) {
                val clamped = obs.speedKmh.coerceIn(MIN_MOVING_SPEED_KMH, MAX_PLAUSIBLE_SPEED_KMH)
                weightedSpeedSum += clamped * alpha
                weightSum += alpha
                alpha *= 0.85
            }
            movingCruisingSpeed = weightedSpeedSum / weightSum

            val mean = movingObs.take(20).map { it.speedKmh }.average()
            val variance = movingObs.take(20).map { (it.speedKmh - mean) * (it.speedKmh - mean) }.average()
            speedVariance = sqrt(variance)
        } else if (movingObs.isNotEmpty()) {
            movingCruisingSpeed = movingObs.first().speedKmh.coerceIn(MIN_MOVING_SPEED_KMH, MAX_PLAUSIBLE_SPEED_KMH)
            speedVariance = 16.0
        } else {
            movingCruisingSpeed = calibratedPriorCruise
            speedVariance = 20.0
        }

        val movingObsSpanMs = if (movingObs.size >= 2) {
            max(0L, movingObs.first().timestamp - movingObs.last().timestamp)
        } else {
            0L
        }

        // --- 3. HORIZON-BLENDED TRAVEL TIME & TERMINAL APPROACH DECELERATION ---
        val movingTravelMinutes = computeHorizonAwareMovingMinutes(
            remainingRouteKm = remainingRouteKm,
            observedCruiseKmh = movingCruisingSpeed,
            nominalCorridorKmh = calibratedPriorCruise,
            observedSpanMinutes = (movingObsSpanMs / 60_000L).toInt(),
            movingSampleCount = movingObs.size,
            transportMode = transportMode
        )

        val effectiveCorridorSpeedKmh = if (movingTravelMinutes > 0 && remainingRouteKm > 0.5) {
            (remainingRouteKm / (movingTravelMinutes / 60.0)).coerceIn(MIN_MOVING_SPEED_KMH, MAX_PLAUSIBLE_SPEED_KMH)
        } else {
            movingCruisingSpeed
        }

        val baseTravelMinutes: Int
        val lowerMinutes: Int
        val upperMinutes: Int

        if (isStationary) {
            val expectedRemainingStopMinutes = if (stoppedMinutes < 5) 5 else min(25, stoppedMinutes / 2 + 5)
            baseTravelMinutes = movingTravelMinutes + expectedRemainingStopMinutes

            val optimisticMovingMinutes = (remainingRouteKm / min(MAX_PLAUSIBLE_SPEED_KMH, effectiveCorridorSpeedKmh * 1.15) * 60.0).toInt()
            lowerMinutes = max(1, optimisticMovingMinutes)

            val delayBuffer = max(10, (baseTravelMinutes * 0.35).toInt()) + stoppedMinutes
            upperMinutes = baseTravelMinutes + delayBuffer + (if (isGpsStale) (fixAgeMs / 60000).toInt() else 0)
        } else {
            baseTravelMinutes = movingTravelMinutes

            val baseUncertaintyPct = when {
                isGpsStale -> 0.45
                movementState == VehicleMovementState.SPEED_UNKNOWN -> 0.25
                validObs.size < 3 -> 0.30
                speedVariance > 25.0 -> 0.25
                speedVariance > 15.0 -> 0.18
                else -> 0.10
            }
            val uncertaintyPct = when {
                isOffCorridor -> max(baseUncertaintyPct, 0.30)
                !geometryUsable -> max(baseUncertaintyPct, 0.25)
                movingObs.isEmpty() -> max(baseUncertaintyPct, 0.30)
                else -> baseUncertaintyPct
            }

            val spreadMinutes = max(3, (baseTravelMinutes * uncertaintyPct).toInt())
            lowerMinutes = max(1, baseTravelMinutes - spreadMinutes)
            upperMinutes = baseTravelMinutes + spreadMinutes + (if (isGpsStale) (fixAgeMs / 60000).toInt() else 0)
        }

        val arrivalBlockedByAccuracy = (remainingRouteKm <= 0.25 || straightLineKm <= 0.20) && !isLatestFixAccurateForArrival

        // --- 4. CONFIDENCE CLASSIFICATION ---
        val confidence = when {
            isGpsStale -> ConfidenceLevel.UNRELIABLE
            arrivalBlockedByAccuracy -> ConfidenceLevel.LOW
            isStationary && stoppedMinutes > 15 -> ConfidenceLevel.LOW
            !geometryUsable -> ConfidenceLevel.LOW
            isOffCorridor -> ConfidenceLevel.LOW
            movingObs.isEmpty() -> ConfidenceLevel.LOW
            isStationary -> ConfidenceLevel.MEDIUM
            movementState == VehicleMovementState.SPEED_UNKNOWN -> ConfidenceLevel.LOW
            validObs.isEmpty() -> ConfidenceLevel.LOW
            validObs.first().accuracyMeters > 75f -> ConfidenceLevel.LOW
            speedVariance > 25.0 -> ConfidenceLevel.MEDIUM
            movingObs.size >= 5 && validObs.first().accuracyMeters <= 35f -> ConfidenceLevel.HIGH
            else -> ConfidenceLevel.MEDIUM
        }

        val explanation = when {
            isGpsStale -> "GPS fix is stale (${(fixAgeMs / 60000).toInt()} min without fix); prediction interval widened."
            arrivalBlockedByAccuracy -> "Position near destination with low GPS accuracy (±${latestAccuracyMeters?.toInt() ?: 0}m); awaiting accurate fix before triggering arrival."
            isOffCorridor -> "Vehicle is ${((crossTrackOffCorridorKm * 10).toInt() / 10.0)} km off verified route corridor; ETA interval widened defensively."
            !geometryUsable -> geometryLimitationReason
                ?: "Verified route geometry unavailable; using corridor baseline estimate."
            isStationary -> "Vehicle stationary for $stoppedMinutes min; ETA accounts for stop and ${effectiveCorridorSpeedKmh.toInt()} km/h corridor speed."
            movementState == VehicleMovementState.SPEED_UNKNOWN ->
                "Instantaneous GPS speed unavailable; using conservative corridor baseline (~${effectiveCorridorSpeedKmh.toInt()} km/h)."
            movingObs.isEmpty() -> "Awaiting moving GPS speed telemetry; ETA interval widened conservatively."
            confidence == ConfidenceLevel.HIGH -> "High-confidence forecast based on steady velocity of ${movingCruisingSpeed.toInt()} km/h along verified route."
            confidence == ConfidenceLevel.MEDIUM -> "Estimate derived from ${effectiveCorridorSpeedKmh.toInt()} km/h corridor velocity along verified route."
            else -> "Wide interval due to sparse recent GPS fixes or variable speeds."
        }

        val safePointMinutes = if (arrivalBlockedByAccuracy) max(2, baseTravelMinutes) else max(1, baseTravelMinutes)
        return EtaResult(
            pointMinutes = safePointMinutes,
            lowerMinutes = lowerMinutes,
            upperMinutes = max(lowerMinutes + 1, upperMinutes),
            confidence = confidence,
            distanceRemainingKm = remainingRouteKm,
            straightLineKm = straightLineKm,
            effectiveSpeedKmh = movingCruisingSpeed,
            isStationary = isStationary,
            stationaryDurationMs = stationaryDurationMs,
            isRouteAware = geometryUsable,
            explanation = explanation,
            movementState = movementState,
            estimatedArrivalTimeMs = currentTimeMs + safePointMinutes * 60_000L
        )
    }

    private fun nominalCruiseSpeedFor(mode: String): Double {
        return when (mode.trim().uppercase()) {
            "TRAIN", "RAIL_CORRIDOR" -> DEFAULT_TRAIN_CRUISE_KMH
            "BUS", "HIGHWAY_BUS" -> DEFAULT_BUS_HIGHWAY_CRUISE_KMH
            else -> DEFAULT_CAR_HIGHWAY_CRUISE_KMH
        }
    }

    private fun computeHorizonAwareMovingMinutes(
        remainingRouteKm: Double,
        observedCruiseKmh: Double,
        nominalCorridorKmh: Double,
        observedSpanMinutes: Int,
        movingSampleCount: Int,
        transportMode: String
    ): Int {
        if (remainingRouteKm <= 0.0) return 0

        // Prevent short slow city departure traffic (e.g. 35 km/h over 5-15 min) from extrapolating over 500+ km
        val shouldBlendLongDistancePrior = remainingRouteKm > 120.0 &&
            (observedCruiseKmh < 45.0 || movingSampleCount < 6 || observedSpanMinutes < 35)

        val totalHours = if (shouldBlendLongDistancePrior) {
            val localHorizonKm = min(remainingRouteKm, 25.0)
            val longHaulKm = (remainingRouteKm - localHorizonKm).coerceAtLeast(0.0)
            val priorWeight = when {
                observedSpanMinutes < 15 || movingSampleCount < 4 -> 0.78
                observedCruiseKmh < 42.0 -> 0.72
                else -> 0.50
            }
            val longHaulSpeedKmh = (observedCruiseKmh * (1.0 - priorWeight) + nominalCorridorKmh * priorWeight)
                .coerceIn(MIN_MOVING_SPEED_KMH, MAX_PLAUSIBLE_SPEED_KMH)
            (localHorizonKm / max(observedCruiseKmh, MIN_MOVING_SPEED_KMH)) +
                (longHaulKm / max(longHaulSpeedKmh, MIN_MOVING_SPEED_KMH))
        } else {
            remainingRouteKm / max(observedCruiseKmh, MIN_MOVING_SPEED_KMH)
        }

        // Terminal approach deceleration for road vehicles: high highway speeds (> 58 km/h) cannot be
        // maintained all the way through final city exit streets to the terminus.
        val isRail = transportMode.trim().uppercase().let { it == "TRAIN" || it == "RAIL_CORRIDOR" }
        val terminalAdjustmentHours = if (
            !isRail &&
            remainingRouteKm in 2.5..40.0 &&
            observedCruiseKmh > 58.0
        ) {
            val approachKm = min(remainingRouteKm * 0.25, TERMINAL_APPROACH_CAP_KM)
            val naiveHours = approachKm / observedCruiseKmh
            val deceleratedHours = approachKm / TERMINAL_APPROACH_SPEED_KMH
            (deceleratedHours - naiveHours).coerceAtLeast(0.0)
        } else {
            0.0
        }

        return ((totalHours + terminalAdjustmentHours) * 60.0).toInt()
    }
}
