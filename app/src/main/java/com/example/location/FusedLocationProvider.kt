package com.example.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import android.os.Looper
import androidx.core.location.LocationManagerCompat
import com.example.location.AndroidLocationPermissions.toLocationUpdate
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Preferred LocationProvider backed by Google Play Services FusedLocationProviderClient.
 * Uses only device location APIs (zero Google Maps SDK / billing dependencies).
 */
class FusedLocationProvider(
    private val context: Context,
    private val clientProvider: () -> FusedLocationProviderClient? = {
        try {
            LocationServices.getFusedLocationProviderClient(context.applicationContext)
        } catch (_: Throwable) {
            null
        }
    },
    private val permissionChecker: () -> Boolean = {
        AndroidLocationPermissions.hasLocationPermission(context)
    },
    private val playServicesChecker: () -> Boolean = {
        try {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
        } catch (_: Throwable) {
            false
        }
    },
    private val locationEnabledChecker: () -> Boolean = {
        try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            lm != null && LocationManagerCompat.isLocationEnabled(lm)
        } catch (_: Throwable) {
            false
        }
    },
    private val timeProviderMs: () -> Long = { System.currentTimeMillis() }
) : LocationProvider {

    override val source: LocationProviderSource = LocationProviderSource.PLAY_SERVICES_FUSED

    override fun hasPermission(): Boolean = permissionChecker()

    override fun isAvailable(): Boolean {
        return hasPermission() && playServicesChecker() && locationEnabledChecker() && clientProvider() != null
    }

    @SuppressLint("MissingPermission")
    override suspend fun getLastKnownLocation(
        maxAgeMs: Long,
        maxAccuracyMeters: Float
    ): Result<LocationUpdate?> {
        if (!hasPermission()) {
            return Result.failure(SecurityException("Location permission not granted"))
        }
        if (!playServicesChecker()) {
            return Result.failure(IllegalStateException("Google Play Services unavailable"))
        }
        if (!locationEnabledChecker()) {
            return Result.failure(IllegalStateException("System location services disabled"))
        }
        val client = clientProvider()
            ?: return Result.failure(IllegalStateException("FusedLocationProviderClient unavailable"))

        return suspendCancellableCoroutine { cont ->
            try {
                client.lastLocation
                    .addOnSuccessListener { location ->
                        if (!cont.isActive) return@addOnSuccessListener
                        if (location == null) {
                            cont.resume(Result.success(null))
                            return@addOnSuccessListener
                        }
                        when (val event = LocationFixValidator.validate(
                            update = location.toLocationUpdate(source),
                            nowMs = timeProviderMs(),
                            maxStaleFixAgeMs = maxAgeMs,
                            maxAcceptedAccuracyMeters = maxAccuracyMeters
                        )) {
                            is LocationEvent.Fix -> cont.resume(Result.success(event.update))
                            is LocationEvent.Unavailable -> cont.resume(Result.success(null))
                            is LocationEvent.ProviderSwitched -> cont.resume(Result.success(null))
                        }
                    }
                    .addOnFailureListener { exc ->
                        if (cont.isActive) {
                            cont.resume(Result.failure(exc))
                        }
                    }
                    .addOnCanceledListener {
                        if (cont.isActive) {
                            cont.resume(Result.success(null))
                        }
                    }
            } catch (se: SecurityException) {
                if (cont.isActive) cont.resume(Result.failure(se))
            } catch (t: Throwable) {
                if (cont.isActive) cont.resume(Result.failure(t))
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent> = callbackFlow {
        if (!hasPermission()) {
            trySend(
                LocationEvent.Unavailable(
                    reason = LocationFailureReason.PERMISSION_MISSING,
                    message = "Location permission missing for Fused Location."
                )
            )
            close()
            return@callbackFlow
        }
        if (!playServicesChecker()) {
            trySend(
                LocationEvent.Unavailable(
                    reason = LocationFailureReason.PROVIDER_UNAVAILABLE,
                    message = "Google Play Services unavailable on device."
                )
            )
            close()
            return@callbackFlow
        }
        if (!locationEnabledChecker()) {
            trySend(
                LocationEvent.Unavailable(
                    reason = LocationFailureReason.PROVIDERS_DISABLED,
                    message = "Device location services are turned off."
                )
            )
            close()
            return@callbackFlow
        }

        val client = clientProvider()
        if (client == null) {
            trySend(
                LocationEvent.Unavailable(
                    reason = LocationFailureReason.PROVIDER_UNAVAILABLE,
                    message = "FusedLocationProviderClient unavailable."
                )
            )
            close()
            return@callbackFlow
        }

        val priority = when (config.profile) {
            LocationPollingProfile.HIGH_PRECISION_APPROACH -> Priority.PRIORITY_HIGH_ACCURACY
            // Keep satellite GNSS active during cruise while preserving the longer 15s polling interval;
            // BALANCED_POWER_ACCURACY drops highway GNSS fixes to coarse ±51m+ cell/Wi-Fi without speed.
            LocationPollingProfile.BALANCED_CRUISE -> Priority.PRIORITY_HIGH_ACCURACY
            LocationPollingProfile.LOW_POWER_STATIONARY -> Priority.PRIORITY_BALANCED_POWER_ACCURACY
        }

        val request = LocationRequest.Builder(priority, config.intervalMs)
            .setMinUpdateIntervalMillis(config.minUpdateIntervalMs)
            .setMinUpdateDistanceMeters(config.minDistanceMeters)
            .build()

        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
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
                val location = result.lastLocation ?: return
                val validated = LocationFixValidator.validate(
                    update = location.toLocationUpdate(source),
                    nowMs = timeProviderMs(),
                    maxStaleFixAgeMs = config.maxStaleFixAgeMs,
                    maxAcceptedAccuracyMeters = config.maxAcceptedAccuracyMeters
                )
                trySend(validated)
            }
        }

        try {
            client.requestLocationUpdates(request, callback, Looper.getMainLooper())
                .addOnFailureListener { err ->
                    trySend(
                        LocationEvent.Unavailable(
                            reason = LocationFailureReason.PROVIDER_UNAVAILABLE,
                            message = err.message ?: "Fused location updates failed to start."
                        )
                    )
                    close()
                }
        } catch (se: SecurityException) {
            trySend(
                LocationEvent.Unavailable(
                    reason = LocationFailureReason.PERMISSION_REVOKED,
                    message = se.message ?: "Location permission denied by OS."
                )
            )
            close()
        } catch (t: Throwable) {
            trySend(
                LocationEvent.Unavailable(
                    reason = LocationFailureReason.PROVIDER_UNAVAILABLE,
                    message = t.message ?: "Fused location provider error."
                )
            )
            close()
        }

        awaitClose {
            try {
                client.removeLocationUpdates(callback)
            } catch (_: Throwable) {
            }
        }
    }
}
