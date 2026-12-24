package com.example.location

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Coordinates preferred Play Services Fused Location with Android LocationManager fallback.
 * Guarantees at most one active location provider stream at a time and deduplicates fixes across handoffs.
 */
class FallbackLocationProvider(
    private val preferred: LocationProvider,
    private val fallback: LocationProvider,
    private val preferredStartupTimeoutMs: Long = DEFAULT_STARTUP_TIMEOUT_MS
) : LocationProvider {

    companion object {
        const val DEFAULT_STARTUP_TIMEOUT_MS = 12_000L
        private const val COORD_EPSILON = 1e-6
    }

    override val source: LocationProviderSource = preferred.source

    override fun hasPermission(): Boolean = preferred.hasPermission() || fallback.hasPermission()

    override fun isAvailable(): Boolean = preferred.isAvailable() || fallback.isAvailable()

    override suspend fun getLastKnownLocation(
        maxAgeMs: Long,
        maxAccuracyMeters: Float
    ): Result<LocationUpdate?> {
        if (!hasPermission()) {
            return Result.failure(SecurityException("Location permission not granted"))
        }

        if (preferred.isAvailable()) {
            val preferredResult = preferred.getLastKnownLocation(maxAgeMs, maxAccuracyMeters)
            val preferredFix = preferredResult.getOrNull()
            if (preferredFix != null) {
                return Result.success(preferredFix)
            }
        }

        if (fallback.isAvailable()) {
            return fallback.getLastKnownLocation(maxAgeMs, maxAccuracyMeters)
        }

        return if (!preferred.isAvailable() && !fallback.isAvailable()) {
            Result.failure(IllegalStateException("No available location provider"))
        } else {
            Result.success(null)
        }
    }

    override fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent> = channelFlow {
        if (!hasPermission()) {
            send(
                LocationEvent.Unavailable(
                    reason = LocationFailureReason.PERMISSION_MISSING,
                    message = "Location permission missing."
                )
            )
            return@channelFlow
        }

        var lastDeliveredTimestampMs = Long.MIN_VALUE
        var lastDeliveredLat = Double.NaN
        var lastDeliveredLon = Double.NaN

        suspend fun emitDeduplicated(event: LocationEvent): Boolean {
            if (event is LocationEvent.Fix) {
                val u = event.update
                if (u.timestampMs < lastDeliveredTimestampMs) {
                    return false
                }
                val sameCoord = !lastDeliveredLat.isNaN() &&
                    abs(u.latitude - lastDeliveredLat) < COORD_EPSILON &&
                    abs(u.longitude - lastDeliveredLon) < COORD_EPSILON
                if (u.timestampMs == lastDeliveredTimestampMs && sameCoord) {
                    return false
                }
                lastDeliveredTimestampMs = u.timestampMs
                lastDeliveredLat = u.latitude
                lastDeliveredLon = u.longitude
            }
            send(event)
            return true
        }

        var needFallback = false
        var fallbackReason = "Fused location provider unavailable; falling back to Android LocationManager."

        if (preferred.isAvailable()) {
            send(
                LocationEvent.ProviderSwitched(
                    activeSource = preferred.source,
                    reason = "Active provider: Play Services Fused Location"
                )
            )

            var receivedFirstFix = false
            var permissionOrGlobalDisabled = false
            var preferredCompleted = false
            var consecutiveRejectedFixes = 0
            val runtimeStallMs = (config.maxStaleFixAgeMs.coerceAtLeast(config.intervalMs * 3L)).coerceAtMost(90_000L)

            coroutineScope {
                var startupTimerJob: Job? = null
                var runtimeWatchdogJob: Job? = null
                var preferredJobRef: Job? = null

                fun armRuntimeWatchdog() {
                    runtimeWatchdogJob?.cancel()
                    runtimeWatchdogJob = launch {
                        delay(runtimeStallMs)
                        if (!permissionOrGlobalDisabled && !needFallback) {
                            needFallback = true
                            fallbackReason = "Fused location stalled mid-journey; switching to Android LocationManager GNSS fallback."
                            preferredJobRef?.cancel(AbortPreferredCollection("Runtime GNSS stall"))
                        }
                    }
                }

                val preferredJob = launch {
                    collectUntilFirstFixOrError(
                        provider = preferred,
                        config = config,
                        onEvent = { event ->
                            when (event) {
                                is LocationEvent.Fix -> {
                                    emitDeduplicated(event)
                                    receivedFirstFix = true
                                    consecutiveRejectedFixes = 0
                                    startupTimerJob?.cancel()
                                    armRuntimeWatchdog()
                                    false
                                }
                                is LocationEvent.Unavailable -> {
                                    when (event.reason) {
                                        LocationFailureReason.PERMISSION_MISSING,
                                        LocationFailureReason.PERMISSION_REVOKED,
                                        LocationFailureReason.PROVIDERS_DISABLED -> {
                                            startupTimerJob?.cancel()
                                            runtimeWatchdogJob?.cancel()
                                            emitDeduplicated(event)
                                            permissionOrGlobalDisabled = true
                                            true
                                        }
                                        LocationFailureReason.PROVIDER_UNAVAILABLE,
                                        LocationFailureReason.HARDWARE_ERROR -> {
                                            startupTimerJob?.cancel()
                                            runtimeWatchdogJob?.cancel()
                                            needFallback = true
                                            fallbackReason = event.message
                                            true
                                        }
                                        LocationFailureReason.STALE_FIX,
                                        LocationFailureReason.INACCURATE_FIX -> {
                                            emitDeduplicated(event)
                                            consecutiveRejectedFixes++
                                            if (consecutiveRejectedFixes >= 3) {
                                                startupTimerJob?.cancel()
                                                runtimeWatchdogJob?.cancel()
                                                needFallback = true
                                                fallbackReason = "Play Services emitted repeated coarse/stale fixes; falling back to Android LocationManager GNSS."
                                                true
                                            } else {
                                                false
                                            }
                                        }
                                    }
                                }
                                is LocationEvent.ProviderSwitched -> {
                                    emitDeduplicated(event)
                                    false
                                }
                            }
                        }
                    )
                    preferredCompleted = true
                    startupTimerJob?.cancel()
                    runtimeWatchdogJob?.cancel()
                }
                preferredJobRef = preferredJob

                if (preferredStartupTimeoutMs > 0L) {
                    startupTimerJob = launch {
                        delay(preferredStartupTimeoutMs)
                        if (!receivedFirstFix && !permissionOrGlobalDisabled && !needFallback) {
                            needFallback = true
                            fallbackReason = "Fused location startup timed out; switching to Android LocationManager fallback."
                            preferredJob.cancel(AbortPreferredCollection("Startup timeout"))
                        }
                    }
                }

                preferredJob.join()
                startupTimerJob?.cancel()
                runtimeWatchdogJob?.cancel()
            }

            if (preferredCompleted && !permissionOrGlobalDisabled && !needFallback) {
                needFallback = true
                fallbackReason = "Fused location stream ended; switching to Android LocationManager fallback."
            }

            if (permissionOrGlobalDisabled) {
                return@channelFlow
            }

            // Continue streaming from preferred if initial phase exited early? Note: collectUntilFirstFixOrError
            // only terminates when the underlying Flow terminates/closes or a terminal reason triggers!
        } else {
            needFallback = true
            fallbackReason = if (!hasPermission()) {
                "Location permission missing."
            } else {
                "Play Services Fused Location unavailable; using Android LocationManager fallback."
            }
        }

        if (needFallback) {
            if (fallback.isAvailable()) {
                send(
                    LocationEvent.ProviderSwitched(
                        activeSource = fallback.source,
                        reason = fallbackReason
                    )
                )
                fallback.observeLocationUpdates(config).collect { event ->
                    emitDeduplicated(event)
                }
            } else {
                val finalReason = if (!hasPermission()) {
                    LocationFailureReason.PERMISSION_MISSING
                } else {
                    LocationFailureReason.PROVIDERS_DISABLED
                }
                send(
                    LocationEvent.Unavailable(
                        reason = finalReason,
                        message = "No enabled location provider available (Play Services & LocationManager unavailable)."
                    )
                )
            }
        }
    }

    private suspend fun collectUntilFirstFixOrError(
        provider: LocationProvider,
        config: LocationRequestConfig,
        onEvent: suspend (LocationEvent) -> Boolean
    ) {
        try {
            provider.observeLocationUpdates(config).collect { event ->
                val shouldStop = onEvent(event)
                if (shouldStop) {
                    throw AbortPreferredCollection()
                }
            }
        } catch (_: AbortPreferredCollection) {
            // Intentional handoff to cancel preferred subscription cleanly before fallback starts
        }
    }

    private class AbortPreferredCollection(message: String = "Handoff from preferred provider") : CancellationException(message)
}
