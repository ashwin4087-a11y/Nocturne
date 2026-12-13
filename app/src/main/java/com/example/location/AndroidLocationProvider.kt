package com.example.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.location.LocationManagerCompat
import com.example.location.AndroidLocationPermissions.toLocationUpdate
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Genuine Android platform LocationManager fallback (zero Play Services dependency).
 */
class AndroidLocationProvider(
    private val context: Context,
    private val locationManagerProvider: () -> LocationManager? = {
        try {
            context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        } catch (_: Throwable) {
            null
        }
    },
    private val permissionChecker: () -> Boolean = {
        AndroidLocationPermissions.hasLocationPermission(context)
    },
    private val timeProviderMs: () -> Long = { System.currentTimeMillis() }
) : LocationProvider {

    override val source: LocationProviderSource = LocationProviderSource.ANDROID_LOCATION_MANAGER

    override fun hasPermission(): Boolean = permissionChecker()

    override fun isAvailable(): Boolean {
        if (!hasPermission()) return false
        val lm = locationManagerProvider() ?: return false
        return enabledProviders(lm).isNotEmpty()
    }

    @SuppressLint("MissingPermission")
    override suspend fun getLastKnownLocation(
        maxAgeMs: Long,
        maxAccuracyMeters: Float
    ): Result<LocationUpdate?> {
        if (!hasPermission()) {
            return Result.failure(SecurityException("Location permission not granted"))
        }
        val lm = locationManagerProvider()
            ?: return Result.failure(IllegalStateException("Android LocationManager unavailable"))
        if (!isLocationEnabledSafe(lm)) {
            return Result.failure(IllegalStateException("Device location services disabled"))
        }

        return try {
            val candidates = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .mapNotNull { provider ->
                    try {
                        lm.getLastKnownLocation(provider)
                    } catch (_: Throwable) {
                        null
                    }
                }
            val now = timeProviderMs()
            val validUpdates = candidates.mapNotNull { loc ->
                when (val event = LocationFixValidator.validate(
                    update = loc.toLocationUpdate(source),
                    nowMs = now,
                    maxStaleFixAgeMs = maxAgeMs,
                    maxAcceptedAccuracyMeters = maxAccuracyMeters
                )) {
                    is LocationEvent.Fix -> event.update
                    else -> null
                }
            }
            val best = validUpdates.maxByOrNull { it.timestampMs }
            Result.success(best)
        } catch (se: SecurityException) {
            Result.failure(se)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    @SuppressLint("MissingPermission")
    override fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent> = callbackFlow {
        if (!hasPermission()) {
            trySend(
                LocationEvent.Unavailable(
                    reason = LocationFailureReason.PERMISSION_MISSING,
                    message = "Location permission missing for Android LocationManager."
                )
            )
            close()
            return@callbackFlow
        }

        val lm = locationManagerProvider()
        if (lm == null) {
            trySend(
                LocationEvent.Unavailable(
                    reason = LocationFailureReason.PROVIDER_UNAVAILABLE,
                    message = "Android LocationManager service unavailable."
                )
            )
            close()
            return@callbackFlow
        }

        val activeProviders = enabledProviders(lm)
        if (!isLocationEnabledSafe(lm) || activeProviders.isEmpty()) {
            trySend(
                LocationEvent.Unavailable(
                    reason = LocationFailureReason.PROVIDERS_DISABLED,
                    message = "GPS and Network location providers are disabled."
                )
            )
            close()
            return@callbackFlow
        }

        var lastGpsFixMs = 0L
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!hasPermission()) {
                    trySend(
                        LocationEvent.Unavailable(
                            reason = LocationFailureReason.PERMISSION_REVOKED,
                            message = "Location permission was revoked."
                        )
                    )
                    close()
                    return
                }

                val now = timeProviderMs()
                // Suppress redundant coarse network fix if fresh GPS fix just arrived
                if (location.provider == LocationManager.NETWORK_PROVIDER &&
                    lastGpsFixMs > 0L &&
                    (now - lastGpsFixMs) < config.intervalMs
                ) {
                    return
                }

                val validated = LocationFixValidator.validate(
                    update = location.toLocationUpdate(source),
                    nowMs = now,
                    maxStaleFixAgeMs = config.maxStaleFixAgeMs,
                    maxAcceptedAccuracyMeters = config.maxAcceptedAccuracyMeters
                )
                if (validated is LocationEvent.Fix && location.provider == LocationManager.GPS_PROVIDER) {
                    lastGpsFixMs = now
                }
                trySend(validated)
            }

            @Deprecated("Deprecated in Android Q")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

            override fun onProviderEnabled(provider: String) {}

            override fun onProviderDisabled(provider: String) {
                if (enabledProviders(lm).isEmpty()) {
                    trySend(
                        LocationEvent.Unavailable(
                            reason = LocationFailureReason.PROVIDERS_DISABLED,
                            message = "All device location providers were disabled."
                        )
                    )
                }
            }
        }

        var registeredAny = false
        for (provider in activeProviders) {
            try {
                lm.requestLocationUpdates(
                    provider,
                    config.intervalMs,
                    config.minDistanceMeters,
                    listener,
                    Looper.getMainLooper()
                )
                registeredAny = true
            } catch (se: SecurityException) {
                trySend(
                    LocationEvent.Unavailable(
                        reason = LocationFailureReason.PERMISSION_REVOKED,
                        message = se.message ?: "Location permission denied."
                    )
                )
                close()
                return@callbackFlow
            } catch (_: Throwable) {
            }
        }

        if (!registeredAny) {
            trySend(
                LocationEvent.Unavailable(
                    reason = LocationFailureReason.PROVIDER_UNAVAILABLE,
                    message = "Unable to register GPS or Network location listener."
                )
            )
            close()
            return@callbackFlow
        }

        awaitClose {
            try {
                lm.removeUpdates(listener)
            } catch (_: Throwable) {
            }
        }
    }

    private fun isLocationEnabledSafe(lm: LocationManager): Boolean {
        return try {
            LocationManagerCompat.isLocationEnabled(lm)
        } catch (_: Throwable) {
            enabledProviders(lm).isNotEmpty()
        }
    }

    private fun enabledProviders(lm: LocationManager): List<String> {
        val providers = mutableListOf<String>()
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                providers.add(LocationManager.GPS_PROVIDER)
            }
        } catch (_: Throwable) {}
        try {
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                providers.add(LocationManager.NETWORK_PROVIDER)
            }
        } catch (_: Throwable) {}
        return providers
    }
}
