package com.example.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.Flow

/**
 * Replaceable device location provider abstraction decoupling telemetry from specific location APIs.
 */
interface LocationProvider {
    val source: LocationProviderSource

    fun hasPermission(): Boolean

    fun isAvailable(): Boolean

    suspend fun getLastKnownLocation(
        maxAgeMs: Long = 10 * 60_000L,
        maxAccuracyMeters: Float = 200f
    ): Result<LocationUpdate?>

    fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent>
}

internal object AndroidLocationPermissions {
    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun Location.toLocationUpdate(source: LocationProviderSource): LocationUpdate {
        return LocationUpdate(
            latitude = latitude,
            longitude = longitude,
            accuracyMeters = if (hasAccuracy()) accuracy else null,
            speedMetersPerSecond = if (hasSpeed()) speed else null,
            bearingDegrees = if (hasBearing()) bearing else null,
            timestampMs = time,
            elapsedRealtimeNanos = elapsedRealtimeNanos,
            source = source
        )
    }
}
