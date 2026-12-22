package com.example.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.example.data.model.HumanReadableLocation
import com.example.data.model.LocationAddressStatus
import com.example.engine.GeoMath
import com.example.routing.ReverseGeocodingProvider
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

@JsonClass(generateAdapter = true)
data class CachedAddressRecord(
    val primaryLabel: String,
    val secondaryLabel: String,
    val latitude: Double,
    val longitude: Double,
    val resolvedAtMs: Long
)

interface ReverseAddressCacheStore {
    fun loadLastKnown(): HumanReadableLocation?
    fun saveResolved(location: HumanReadableLocation)
    fun clear()
}

class SharedPrefsReverseAddressCache(context: Context) : ReverseAddressCacheStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val adapter = Moshi.Builder().build().adapter(CachedAddressRecord::class.java)

    override fun loadLastKnown(): HumanReadableLocation? {
        val raw = prefs.getString(KEY_LAST_ADDRESS, null) ?: return null
        return try {
            val rec = adapter.fromJson(raw) ?: return null
            if (rec.primaryLabel.isBlank()) return null
            HumanReadableLocation(
                primaryLabel = rec.primaryLabel,
                secondaryLabel = rec.secondaryLabel,
                latitude = rec.latitude,
                longitude = rec.longitude,
                resolvedAtMs = rec.resolvedAtMs,
                status = LocationAddressStatus.CACHED_LAST_KNOWN
            )
        } catch (_: Exception) {
            null
        }
    }

    override fun saveResolved(location: HumanReadableLocation) {
        if (location.primaryLabel.isBlank()) return
        try {
            val json = adapter.toJson(
                CachedAddressRecord(
                    primaryLabel = location.primaryLabel,
                    secondaryLabel = location.secondaryLabel,
                    latitude = location.latitude,
                    longitude = location.longitude,
                    resolvedAtMs = location.resolvedAtMs
                )
            )
            prefs.edit().putString(KEY_LAST_ADDRESS, json).apply()
        } catch (_: Exception) {}
    }

    override fun clear() {
        prefs.edit().remove(KEY_LAST_ADDRESS).apply()
    }

    companion object {
        private const val PREFS_NAME = "nocturne_reverse_geo_prefs"
        private const val KEY_LAST_ADDRESS = "last_resolved_address_v1"
    }
}

/**
 * Independent, non-blocking reverse-geocoding coordinator layered above the GPS pipeline.
 *
 * - Never blocks GPS fixes, ETA computation, route deviation, or alarms.
 * - Debounces lookups by both displacement ([minMovementMeters]) and elapsed time ([minRefreshIntervalMs]).
 * - Prevents stale or out-of-order responses from overwriting newer requests via monotonic generation counters.
 * - Preserves cached last-known addresses locally and labels them honestly when offline or degraded.
 */
class ReverseLocationRepository(
    private val reverseGeocodingProvider: ReverseGeocodingProvider?,
    private val cacheStore: ReverseAddressCacheStore? = null,
    private val minMovementMeters: Double = DEFAULT_MIN_MOVEMENT_METERS,
    private val minRefreshIntervalMs: Long = DEFAULT_MIN_REFRESH_INTERVAL_MS,
    private val sameSpotReuseMeters: Double = DEFAULT_SAME_SPOT_REUSE_METERS,
    private val timeProviderMs: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val DEFAULT_MIN_MOVEMENT_METERS = 150.0
        const val DEFAULT_MIN_REFRESH_INTERVAL_MS = 45_000L
        const val DEFAULT_SAME_SPOT_REUSE_METERS = 80.0
    }

    private val _currentAddress = MutableStateFlow<HumanReadableLocation?>(
        cacheStore?.loadLastKnown()
    )
    val currentAddress: StateFlow<HumanReadableLocation?> = _currentAddress.asStateFlow()

    private val requestGeneration = AtomicLong(0L)
    @Volatile private var lastRequestedLat: Double? = null
    @Volatile private var lastRequestedLon: Double? = null
    @Volatile private var lastRequestedAtMs: Long = 0L

    fun loadCachedOrUnavailable(): HumanReadableLocation {
        val cached = cacheStore?.loadLastKnown()
        if (cached != null) {
            _currentAddress.value = cached
            return cached
        }
        val unavailable = unavailablePlaceholder(Double.NaN, Double.NaN, "Address unavailable offline")
        _currentAddress.value = unavailable
        return unavailable
    }

    /**
     * Asynchronously resolves a human-readable address when movement/debounce thresholds permit.
     * Safe to invoke from ViewModel coroutine scope; never touches GPS foreground service.
     */
    suspend fun resolveForCoordinates(
        lat: Double,
        lon: Double,
        forceRefresh: Boolean = false
    ): HumanReadableLocation = withContext(Dispatchers.IO) {
        if (!GeoMath.isValidCoordinate(lat, lon)) {
            val cached = cacheStore?.loadLastKnown()
            val result = cached ?: unavailablePlaceholder(Double.NaN, Double.NaN, "GPS coordinates unavailable")
            _currentAddress.value = result
            return@withContext result
        }

        val now = timeProviderMs()
        val cached = cacheStore?.loadLastKnown() ?: _currentAddress.value?.takeIf { it.isUsableAddress() }

        // Reuse fresh resolved result without hitting Nominatim if coordinates barely moved
        val existingLive = _currentAddress.value?.takeIf {
            it.status == LocationAddressStatus.LIVE_RESOLVED &&
                GeoMath.isValidCoordinate(it.latitude, it.longitude)
        }
        if (!forceRefresh && existingLive != null) {
            val distFromExistingMeters = GeoMath.calculateDistanceKm(
                existingLive.latitude,
                existingLive.longitude,
                lat,
                lon
            ) * 1000.0
            val ageMs = now - existingLive.resolvedAtMs
            if (distFromExistingMeters < minMovementMeters && ageMs < minRefreshIntervalMs) {
                return@withContext existingLive
            }
            if (distFromExistingMeters < sameSpotReuseMeters && ageMs < minRefreshIntervalMs * 4) {
                return@withContext existingLive
            }
        }

        // Prevent bursts of duplicate requests while stationary or scrolling
        val prevReqLat = lastRequestedLat
        val prevReqLon = lastRequestedLon
        if (!forceRefresh && prevReqLat != null && prevReqLon != null && lastRequestedAtMs > 0L) {
            val distFromLastReqMeters = GeoMath.calculateDistanceKm(prevReqLat, prevReqLon, lat, lon) * 1000.0
            val sinceLastReqMs = now - lastRequestedAtMs
            if (distFromLastReqMeters < minMovementMeters && sinceLastReqMs < minRefreshIntervalMs) {
                return@withContext cached?.copy(status = LocationAddressStatus.CACHED_LAST_KNOWN)
                    ?: unavailablePlaceholder(lat, lon, "Waiting before refreshing address")
            }
        }

        if (reverseGeocodingProvider == null) {
            val fallback = cached?.copy(status = LocationAddressStatus.CACHED_LAST_KNOWN)
                ?: unavailablePlaceholder(lat, lon, "Reverse geocoding unavailable")
            _currentAddress.value = fallback
            return@withContext fallback
        }

        val myGen = requestGeneration.incrementAndGet()
        lastRequestedLat = lat
        lastRequestedLon = lon
        lastRequestedAtMs = now

        val result = try {
            reverseGeocodingProvider.reverseGeocode(lat, lon)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }

        // Drop stale response if a newer coordinate lookup superseded this request
        if (myGen != requestGeneration.get()) {
            return@withContext _currentAddress.value
                ?: cached?.copy(status = LocationAddressStatus.CACHED_LAST_KNOWN)
                ?: unavailablePlaceholder(lat, lon, "Address unavailable")
        }

        val resolved = result.getOrNull()
        if (result.isSuccess && resolved != null && resolved.primaryLabel.isNotBlank()) {
            val live = resolved.copy(
                latitude = lat,
                longitude = lon,
                resolvedAtMs = timeProviderMs(),
                status = LocationAddressStatus.LIVE_RESOLVED
            )
            cacheStore?.saveResolved(live)
            _currentAddress.value = live
            live
        } else {
            val fallback = cached?.copy(status = LocationAddressStatus.CACHED_LAST_KNOWN)
                ?: unavailablePlaceholder(
                    lat,
                    lon,
                    result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                        ?: "Address unavailable offline"
                )
            _currentAddress.value = fallback
            fallback
        }
    }

    fun clearHistory() {
        cacheStore?.clear()
        requestGeneration.incrementAndGet()
        lastRequestedLat = null
        lastRequestedLon = null
        lastRequestedAtMs = 0L
        _currentAddress.value = null
    }

    private fun unavailablePlaceholder(lat: Double, lon: Double, reason: String): HumanReadableLocation {
        return HumanReadableLocation(
            primaryLabel = "Address unavailable",
            secondaryLabel = reason,
            latitude = lat,
            longitude = lon,
            resolvedAtMs = 0L,
            status = LocationAddressStatus.UNAVAILABLE
        )
    }
}
