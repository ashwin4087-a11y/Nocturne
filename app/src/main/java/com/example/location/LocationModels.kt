package com.example.location

import com.example.engine.GeoMath

enum class LocationProviderSource {
    PLAY_SERVICES_FUSED,
    ANDROID_LOCATION_MANAGER
}

enum class LocationPollingProfile {
    HIGH_PRECISION_APPROACH,
    BALANCED_CRUISE,
    LOW_POWER_STATIONARY
}

enum class LocationFailureReason {
    PERMISSION_MISSING,
    PERMISSION_REVOKED,
    PROVIDERS_DISABLED,
    PROVIDER_UNAVAILABLE,
    STALE_FIX,
    INACCURATE_FIX,
    HARDWARE_ERROR
}

data class LocationRequestConfig(
    val profile: LocationPollingProfile = LocationPollingProfile.BALANCED_CRUISE,
    val intervalMs: Long = 15_000L,
    val minUpdateIntervalMs: Long = 8_000L,
    val minDistanceMeters: Float = 0f,
    val maxStaleFixAgeMs: Long = 120_000L,
    val maxAcceptedAccuracyMeters: Float = 200f
)

data class LocationUpdate(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
    val speedMetersPerSecond: Float?,
    val bearingDegrees: Float?,
    val timestampMs: Long,
    val elapsedRealtimeNanos: Long?,
    val source: LocationProviderSource
)

sealed interface LocationEvent {
    data class Fix(val update: LocationUpdate) : LocationEvent
    data class Unavailable(
        val reason: LocationFailureReason,
        val message: String
    ) : LocationEvent
    data class ProviderSwitched(
        val activeSource: LocationProviderSource,
        val reason: String
    ) : LocationEvent
}

/**
 * Selects adaptive GPS polling intervals to balance ETA fidelity and long-journey battery draw.
 */
object AdaptivePollingPolicy {
    const val DEFAULT_PROFILE_SWITCH_COOLDOWN_MS = 30_000L

    fun forProfile(profile: LocationPollingProfile): LocationRequestConfig {
        return when (profile) {
            LocationPollingProfile.HIGH_PRECISION_APPROACH -> LocationRequestConfig(
                profile = profile,
                intervalMs = 5_000L,
                minUpdateIntervalMs = 3_000L,
                minDistanceMeters = 0f,
                maxStaleFixAgeMs = 120_000L,
                maxAcceptedAccuracyMeters = 200f
            )
            LocationPollingProfile.BALANCED_CRUISE -> LocationRequestConfig(
                profile = profile,
                intervalMs = 15_000L,
                minUpdateIntervalMs = 8_000L,
                minDistanceMeters = 0f,
                maxStaleFixAgeMs = 120_000L,
                maxAcceptedAccuracyMeters = 200f
            )
            LocationPollingProfile.LOW_POWER_STATIONARY -> LocationRequestConfig(
                profile = profile,
                intervalMs = 30_000L,
                minUpdateIntervalMs = 15_000L,
                minDistanceMeters = 0f,
                maxStaleFixAgeMs = 180_000L,
                maxAcceptedAccuracyMeters = 200f
            )
        }
    }

    /**
     * Profile-aware silence window before classifying GPS callbacks as genuinely stale.
     * Accounts for the configured polling cadence plus Android background scheduling jitter
     * so stationary devices on balanced/low-power cadences do not enter false recovery loops.
     */
    fun staleThresholdMsFor(profile: LocationPollingProfile): Long {
        val config = forProfile(profile)
        return when (profile) {
            LocationPollingProfile.HIGH_PRECISION_APPROACH -> 60_000L
            LocationPollingProfile.BALANCED_CRUISE -> maxOf(60_000L, config.intervalMs * 4 + 15_000L)
            LocationPollingProfile.LOW_POWER_STATIONARY -> maxOf(60_000L, config.intervalMs * 3 + 15_000L)
        }
    }

    /**
     * Applies cooldown hysteresis to non-urgent cadence changes while allowing immediate
     * escalation to high precision during approach, initial fix acquisition, or stale recovery.
     */
    fun shouldSwitchProfile(
        currentProfile: LocationPollingProfile,
        desiredProfile: LocationPollingProfile,
        remainingDistanceKm: Double,
        gpsStale: Boolean,
        hasFixYet: Boolean,
        elapsedSinceLastSwitchMs: Long,
        cooldownMs: Long = DEFAULT_PROFILE_SWITCH_COOLDOWN_MS
    ): Boolean {
        if (currentProfile == desiredProfile) return false
        if (desiredProfile == LocationPollingProfile.HIGH_PRECISION_APPROACH &&
            (!hasFixYet || gpsStale || remainingDistanceKm in 0.01..15.0)
        ) {
            return true
        }
        return elapsedSinceLastSwitchMs >= cooldownMs
    }

    fun selectProfile(
        remainingDistanceKm: Double,
        speedKmh: Double,
        isStationary: Boolean,
        gpsStale: Boolean,
        hasFixYet: Boolean
    ): LocationPollingProfile {
        if (!hasFixYet || gpsStale) {
            return LocationPollingProfile.HIGH_PRECISION_APPROACH
        }
        if (remainingDistanceKm in 0.01..15.0) {
            return LocationPollingProfile.HIGH_PRECISION_APPROACH
        }
        if (isStationary && speedKmh < 3.5) {
            return LocationPollingProfile.LOW_POWER_STATIONARY
        }
        return LocationPollingProfile.BALANCED_CRUISE
    }
}

/**
 * Validates raw location updates without fabricating coordinates, accuracy, or speed.
 */
object LocationFixValidator {
    private const val MAX_FUTURE_CLOCK_SKEW_MS = 60_000L

    fun validate(
        update: LocationUpdate,
        nowMs: Long,
        maxStaleFixAgeMs: Long,
        maxAcceptedAccuracyMeters: Float
    ): LocationEvent {
        if (!GeoMath.isValidCoordinate(update.latitude, update.longitude)) {
            return LocationEvent.Unavailable(
                reason = LocationFailureReason.INACCURATE_FIX,
                message = "Rejected invalid GPS coordinates."
            )
        }

        val acc = update.accuracyMeters
        if (acc == null || !GeoMath.isValidAccuracy(acc) || acc > maxAcceptedAccuracyMeters) {
            return LocationEvent.Unavailable(
                reason = LocationFailureReason.INACCURATE_FIX,
                message = if (acc == null) {
                    "Rejected GPS fix without horizontal accuracy metadata."
                } else {
                    "Rejected low-accuracy GPS fix (${acc.toInt()}m > ${maxAcceptedAccuracyMeters.toInt()}m)."
                }
            )
        }

        if (update.timestampMs <= 0L) {
            return LocationEvent.Unavailable(
                reason = LocationFailureReason.STALE_FIX,
                message = "Rejected GPS fix with invalid timestamp."
            )
        }

        val ageMs = nowMs - update.timestampMs
        if (ageMs > maxStaleFixAgeMs || ageMs < -MAX_FUTURE_CLOCK_SKEW_MS) {
            return LocationEvent.Unavailable(
                reason = LocationFailureReason.STALE_FIX,
                message = "Rejected stale GPS fix (${(ageMs / 1000L)}s old)."
            )
        }

        val rawSpeed = update.speedMetersPerSecond
        val sanitizedSpeed = if (
            rawSpeed != null &&
            !rawSpeed.isNaN() &&
            !rawSpeed.isInfinite() &&
            rawSpeed >= 0f &&
            GeoMath.isValidSpeed(rawSpeed * 3.6)
        ) {
            rawSpeed
        } else {
            null
        }

        return LocationEvent.Fix(
            update.copy(speedMetersPerSecond = sanitizedSpeed)
        )
    }
}
