package com.example

import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.repository.JourneyRepository
import com.example.location.AdaptivePollingPolicy
import com.example.location.AndroidLocationProvider
import com.example.location.FallbackLocationProvider
import com.example.location.FusedLocationProvider
import com.example.location.LocationEvent
import com.example.location.LocationFailureReason
import com.example.location.LocationFixValidator
import com.example.location.LocationPollingProfile
import com.example.location.LocationProvider
import com.example.location.LocationProviderSource
import com.example.location.LocationRequestConfig
import com.example.location.LocationUpdate
import com.example.service.NocturneTrackingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocationProviderTest {

    private var touchedSingletonDb = false

    private class FakeLocationProvider(
        override val source: LocationProviderSource,
        var permissionGranted: Boolean = true,
        var available: Boolean = true,
        var lastKnownResult: Result<LocationUpdate?> = Result.success(null),
        private val activeCounter: AtomicInteger? = null,
        private val maxConcurrentCounter: AtomicInteger? = null,
        var flowBuilder: (LocationRequestConfig) -> Flow<LocationEvent> = {
            callbackFlow {
                awaitClose {}
            }
        }
    ) : LocationProvider {
        var subscribeCount = 0
        var unsubscribeCount = 0
        var lastRequestedConfig: LocationRequestConfig? = null

        override fun hasPermission(): Boolean = permissionGranted

        override fun isAvailable(): Boolean = available

        override suspend fun getLastKnownLocation(
            maxAgeMs: Long,
            maxAccuracyMeters: Float
        ): Result<LocationUpdate?> = lastKnownResult

        override fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent> = callbackFlow {
            subscribeCount++
            lastRequestedConfig = config
            val currentActive = activeCounter?.incrementAndGet() ?: 0
            maxConcurrentCounter?.updateAndGet { prev -> maxOf(prev, currentActive) }

            val job = launch {
                flowBuilder(config).collect { send(it) }
                close()
            }

            awaitClose {
                job.cancel()
                unsubscribeCount++
                activeCounter?.decrementAndGet()
            }
        }
    }

    @Before
    fun setUp() {
        touchedSingletonDb = false
    }

    @After
    fun tearDown() {
        if (touchedSingletonDb) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            runBlocking(Dispatchers.IO) {
                NocturneDatabase.getInstance(context).clearAllTables()
            }
        }
    }

    private fun sampleUpdate(
        lat: Double = 13.0827,
        lon: Double = 80.2707,
        accuracy: Float? = 12f,
        speedMps: Float? = 18.0f,
        timestampMs: Long = 1_700_000_000_000L,
        source: LocationProviderSource = LocationProviderSource.PLAY_SERVICES_FUSED
    ): LocationUpdate {
        return LocationUpdate(
            latitude = lat,
            longitude = lon,
            accuracyMeters = accuracy,
            speedMetersPerSecond = speedMps,
            bearingDegrees = 180f,
            timestampMs = timestampMs,
            elapsedRealtimeNanos = 1_000_000L,
            source = source
        )
    }

    @Test
    fun `fallback provider prefers Play Services Fused when available without activating Android fallback`() = runBlocking {
        val active = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)

        val preferred = FakeLocationProvider(
            source = LocationProviderSource.PLAY_SERVICES_FUSED,
            activeCounter = active,
            maxConcurrentCounter = maxConcurrent,
            flowBuilder = {
                callbackFlow {
                    trySend(LocationEvent.Fix(sampleUpdate(timestampMs = 10_000L, source = LocationProviderSource.PLAY_SERVICES_FUSED)))
                    trySend(LocationEvent.Fix(sampleUpdate(lat = 13.09, timestampMs = 15_000L, source = LocationProviderSource.PLAY_SERVICES_FUSED)))
                    awaitClose {}
                }
            }
        )
        val fallback = FakeLocationProvider(
            source = LocationProviderSource.ANDROID_LOCATION_MANAGER,
            activeCounter = active,
            maxConcurrentCounter = maxConcurrent
        )

        val coordinator = FallbackLocationProvider(preferred, fallback, preferredStartupTimeoutMs = 500L)
        val collected = coordinator.observeLocationUpdates(AdaptivePollingPolicy.forProfile(LocationPollingProfile.BALANCED_CRUISE))
            .take(3)
            .toList()

        assertTrue(collected[0] is LocationEvent.ProviderSwitched)
        assertEquals(LocationProviderSource.PLAY_SERVICES_FUSED, (collected[0] as LocationEvent.ProviderSwitched).activeSource)
        assertTrue(collected[1] is LocationEvent.Fix)
        assertTrue(collected[2] is LocationEvent.Fix)
        assertEquals(1, preferred.subscribeCount)
        assertEquals(0, fallback.subscribeCount)
        assertEquals(1, preferred.unsubscribeCount)
        assertEquals(1, maxConcurrent.get())
    }

    @Test
    fun `fallback provider cancels preferred and deduplicates fixes when switching to Android LocationManager`() = runBlocking {
        val active = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val fix1 = sampleUpdate(lat = 13.0827, lon = 80.2707, timestampMs = 20_000L, source = LocationProviderSource.PLAY_SERVICES_FUSED)
        val olderFallback = sampleUpdate(lat = 13.0800, lon = 80.2700, timestampMs = 19_000L, source = LocationProviderSource.ANDROID_LOCATION_MANAGER)
        val duplicateFallback = sampleUpdate(lat = 13.0827, lon = 80.2707, timestampMs = 20_000L, source = LocationProviderSource.ANDROID_LOCATION_MANAGER)
        val freshFallback = sampleUpdate(lat = 13.0900, lon = 80.2800, timestampMs = 26_000L, source = LocationProviderSource.ANDROID_LOCATION_MANAGER)

        val preferred = FakeLocationProvider(
            source = LocationProviderSource.PLAY_SERVICES_FUSED,
            activeCounter = active,
            maxConcurrentCounter = maxConcurrent,
            flowBuilder = {
                flow {
                    emit(LocationEvent.Fix(fix1))
                    delay(20)
                    emit(LocationEvent.Unavailable(LocationFailureReason.PROVIDER_UNAVAILABLE, "Fused disconnected"))
                    awaitCancellation()
                }
            }
        )
        val fallback = FakeLocationProvider(
            source = LocationProviderSource.ANDROID_LOCATION_MANAGER,
            activeCounter = active,
            maxConcurrentCounter = maxConcurrent,
            flowBuilder = {
                callbackFlow {
                    trySend(LocationEvent.Fix(olderFallback))
                    trySend(LocationEvent.Fix(duplicateFallback))
                    trySend(LocationEvent.Fix(freshFallback))
                    awaitClose {}
                }
            }
        )

        val coordinator = FallbackLocationProvider(preferred, fallback, preferredStartupTimeoutMs = 500L)
        val events = coordinator.observeLocationUpdates(AdaptivePollingPolicy.forProfile(LocationPollingProfile.BALANCED_CRUISE))
            .take(4) // Switch(Fused), Fix1, Switch(LocationManager), freshFallback (older & duplicate filtered!)
            .toList()

        val fixes = events.filterIsInstance<LocationEvent.Fix>().map { it.update }
        assertEquals(2, fixes.size)
        assertEquals(20_000L, fixes[0].timestampMs)
        assertEquals(LocationProviderSource.PLAY_SERVICES_FUSED, fixes[0].source)
        assertEquals(26_000L, fixes[1].timestampMs)
        assertEquals(LocationProviderSource.ANDROID_LOCATION_MANAGER, fixes[1].source)
        assertEquals(1, preferred.unsubscribeCount)
        assertEquals(1, fallback.unsubscribeCount)
        assertEquals(1, maxConcurrent.get())
    }

    @Test
    fun `fallback provider switches after preferred startup timeout when Play Services hangs silently`() = runBlocking {
        val preferred = FakeLocationProvider(
            source = LocationProviderSource.PLAY_SERVICES_FUSED,
            flowBuilder = {
                callbackFlow {
                    // Never emits first fix
                    awaitClose {}
                }
            }
        )
        val fallback = FakeLocationProvider(
            source = LocationProviderSource.ANDROID_LOCATION_MANAGER,
            flowBuilder = {
                callbackFlow {
                    trySend(LocationEvent.Fix(sampleUpdate(timestampMs = 30_000L, source = LocationProviderSource.ANDROID_LOCATION_MANAGER)))
                    awaitClose {}
                }
            }
        )

        val coordinator = FallbackLocationProvider(preferred, fallback, preferredStartupTimeoutMs = 60L)
        val events = coordinator.observeLocationUpdates(AdaptivePollingPolicy.forProfile(LocationPollingProfile.HIGH_PRECISION_APPROACH))
            .take(3)
            .toList()

        assertTrue(events[1] is LocationEvent.ProviderSwitched)
        assertEquals(LocationProviderSource.ANDROID_LOCATION_MANAGER, (events[1] as LocationEvent.ProviderSwitched).activeSource)
        assertTrue(events[2] is LocationEvent.Fix)
        assertEquals(1, preferred.unsubscribeCount)
    }

    @Test
    fun `permission missing or revoked stops immediately without fallback and getLastKnownLocation falls back cleanly`() = runBlocking {
        val deniedPreferred = FakeLocationProvider(
            source = LocationProviderSource.PLAY_SERVICES_FUSED,
            permissionGranted = false,
            available = false
        )
        val deniedFallback = FakeLocationProvider(
            source = LocationProviderSource.ANDROID_LOCATION_MANAGER,
            permissionGranted = false,
            available = false
        )
        val deniedCoordinator = FallbackLocationProvider(deniedPreferred, deniedFallback)
        val deniedEvents = deniedCoordinator.observeLocationUpdates(LocationRequestConfig()).toList()
        assertEquals(1, deniedEvents.size)
        assertEquals(LocationFailureReason.PERMISSION_MISSING, (deniedEvents[0] as LocationEvent.Unavailable).reason)
        assertTrue(deniedCoordinator.getLastKnownLocation().isFailure)

        // Revoked mid-stream must stop cleanly without falling back
        val preferredRevoked = FakeLocationProvider(
            source = LocationProviderSource.PLAY_SERVICES_FUSED,
            flowBuilder = {
                flow {
                    emit(LocationEvent.Unavailable(LocationFailureReason.PERMISSION_REVOKED, "Revoked at runtime"))
                }
            }
        )
        val healthyFallback = FakeLocationProvider(source = LocationProviderSource.ANDROID_LOCATION_MANAGER)
        val revokedCoordinator = FallbackLocationProvider(preferredRevoked, healthyFallback)
        val revokedEvents = revokedCoordinator.observeLocationUpdates(LocationRequestConfig()).toList()
        assertTrue(revokedEvents.any { it is LocationEvent.Unavailable && it.reason == LocationFailureReason.PERMISSION_REVOKED })
        assertEquals(0, healthyFallback.subscribeCount)

        // getLastKnownLocation falls back to Android LocationManager when Fused is unavailable
        val fusedDown = FakeLocationProvider(
            source = LocationProviderSource.PLAY_SERVICES_FUSED,
            available = false
        )
        val expectedFallbackFix = sampleUpdate(lat = 9.9195, lon = 78.1118, speedMps = null, source = LocationProviderSource.ANDROID_LOCATION_MANAGER)
        val lmAvailable = FakeLocationProvider(
            source = LocationProviderSource.ANDROID_LOCATION_MANAGER,
            lastKnownResult = Result.success(expectedFallbackFix)
        )
        val fallbackLastKnown = FallbackLocationProvider(fusedDown, lmAvailable).getLastKnownLocation()
        assertTrue(fallbackLastKnown.isSuccess)
        assertEquals(9.9195, fallbackLastKnown.getOrNull()!!.latitude, 0.0001)
        assertNull(fallbackLastKnown.getOrNull()!!.speedMetersPerSecond)
    }

    @Test
    fun `AndroidLocationProvider delivers genuine GPS fixes without fabricating speed and cleans up on cancel`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val shadowLm = Shadows.shadowOf(lm)
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)

        var simulatedNow = 1_700_000_100_000L
        val provider = AndroidLocationProvider(
            context = context,
            locationManagerProvider = { lm },
            permissionChecker = { true },
            timeProviderMs = { simulatedNow }
        )

        assertTrue(provider.isAvailable())

        val received = mutableListOf<LocationEvent>()
        val job = launch {
            provider.observeLocationUpdates(
                LocationRequestConfig(
                    profile = LocationPollingProfile.BALANCED_CRUISE,
                    intervalMs = 0L,
                    minUpdateIntervalMs = 0L,
                    minDistanceMeters = 0f,
                    maxStaleFixAgeMs = 120_000L,
                    maxAcceptedAccuracyMeters = 200f
                )
            ).collect { received.add(it) }
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        repeat(20) {
            if (shadowLm.requestLocationUpdateListeners.isNotEmpty()) return@repeat
            delay(10L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        // Register listener confirmed; simulate GPS fix WITHOUT speed metadata
        @Suppress("DEPRECATION")
        assertEquals(1, shadowLm.requestLocationUpdateListeners.size)
        val locWithoutSpeed = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 11.6698
            longitude = 78.1112
            accuracy = 14f
            time = simulatedNow - 1_000L
            // speed intentionally NOT set -> hasSpeed() == false
        }
        shadowLm.simulateLocation(locWithoutSpeed)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        delay(20L)

        // Simulate inaccurate fix (>200m) -> rejected
        simulatedNow += 20_000L
        val inaccurateLoc = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 11.6800
            longitude = 78.1200
            accuracy = 450f
            time = simulatedNow - 500L
        }
        shadowLm.simulateLocation(inaccurateLoc)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        delay(20L)

        // Simulate delayed/stale fix (>120s behind current wall clock) -> rejected
        val staleTimestamp = simulatedNow + 1_000L
        simulatedNow += 200_000L
        val staleLoc = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 11.6900
            longitude = 78.1300
            accuracy = 10f
            time = staleTimestamp
        }
        shadowLm.simulateLocation(staleLoc)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        delay(20L)

        job.cancel()
        job.join()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // Cleanup verified
        @Suppress("DEPRECATION")
        assertEquals(0, shadowLm.requestLocationUpdateListeners.size)

        assertEquals(3, received.size)
        val firstFix = received[0] as LocationEvent.Fix
        assertEquals(LocationProviderSource.ANDROID_LOCATION_MANAGER, firstFix.update.source)
        assertNull("Speed must remain null when OS does not provide speed", firstFix.update.speedMetersPerSecond)

        assertEquals(LocationFailureReason.INACCURATE_FIX, (received[1] as LocationEvent.Unavailable).reason)
        assertEquals(LocationFailureReason.STALE_FIX, (received[2] as LocationEvent.Unavailable).reason)
    }

    @Test
    fun `LocationFixValidator and FusedLocationProvider reject missing permissions, disabled providers, missing accuracy, and stale fixes`() = runBlocking {
        val now = 1_700_000_500_000L

        val missingAcc = LocationFixValidator.validate(
            update = sampleUpdate(accuracy = null, timestampMs = now - 1000L),
            nowMs = now,
            maxStaleFixAgeMs = 120_000L,
            maxAcceptedAccuracyMeters = 200f
        )
        assertEquals(LocationFailureReason.INACCURATE_FIX, (missingAcc as LocationEvent.Unavailable).reason)

        val invalidCoord = LocationFixValidator.validate(
            update = sampleUpdate(lat = Double.NaN, lon = 80.2, timestampMs = now - 1000L),
            nowMs = now,
            maxStaleFixAgeMs = 120_000L,
            maxAcceptedAccuracyMeters = 200f
        )
        assertEquals(LocationFailureReason.INACCURATE_FIX, (invalidCoord as LocationEvent.Unavailable).reason)

        val stale = LocationFixValidator.validate(
            update = sampleUpdate(timestampMs = now - 180_000L),
            nowMs = now,
            maxStaleFixAgeMs = 120_000L,
            maxAcceptedAccuracyMeters = 200f
        )
        assertEquals(LocationFailureReason.STALE_FIX, (stale as LocationEvent.Unavailable).reason)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val fusedDisabled = FusedLocationProvider(
            context = context,
            permissionChecker = { true },
            playServicesChecker = { true },
            locationEnabledChecker = { false }
        )
        assertFalse(fusedDisabled.isAvailable())
        val disabledEvents = fusedDisabled.observeLocationUpdates(LocationRequestConfig()).toList()
        assertEquals(LocationFailureReason.PROVIDERS_DISABLED, (disabledEvents.single() as LocationEvent.Unavailable).reason)

        val fusedNoPlayServices = FusedLocationProvider(
            context = context,
            permissionChecker = { true },
            playServicesChecker = { false },
            locationEnabledChecker = { true }
        )
        assertFalse(fusedNoPlayServices.isAvailable())
        val unavailableEvents = fusedNoPlayServices.observeLocationUpdates(LocationRequestConfig()).toList()
        assertEquals(LocationFailureReason.PROVIDER_UNAVAILABLE, (unavailableEvents.single() as LocationEvent.Unavailable).reason)
    }

    @Test
    fun `AdaptivePollingPolicy selects approach, cruise, and stationary cadences and tracking service cleans up on destroy`() = runBlocking {
        assertEquals(
            LocationPollingProfile.HIGH_PRECISION_APPROACH,
            AdaptivePollingPolicy.selectProfile(remainingDistanceKm = 120.0, speedKmh = 60.0, isStationary = false, gpsStale = false, hasFixYet = false)
        )
        assertEquals(
            LocationPollingProfile.BALANCED_CRUISE,
            AdaptivePollingPolicy.selectProfile(remainingDistanceKm = 120.0, speedKmh = 60.0, isStationary = false, gpsStale = false, hasFixYet = true)
        )
        assertEquals(
            LocationPollingProfile.LOW_POWER_STATIONARY,
            AdaptivePollingPolicy.selectProfile(remainingDistanceKm = 120.0, speedKmh = 0.0, isStationary = true, gpsStale = false, hasFixYet = true)
        )
        assertEquals(
            LocationPollingProfile.HIGH_PRECISION_APPROACH,
            AdaptivePollingPolicy.selectProfile(remainingDistanceKm = 10.0, speedKmh = 60.0, isStationary = false, gpsStale = false, hasFixYet = true)
        )

        touchedSingletonDb = true
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = NocturneDatabase.getInstance(context)
        withContext(Dispatchers.IO) {
            db.clearAllTables()
        }
        val journeyRepo = JourneyRepository(db.journeyDao(), db.observationDao(), db.persistedRouteDao())
        val journeyId = journeyRepo.startNewJourney(
            destinationName = "Tirunelveli",
            destinationLat = 8.7139,
            destinationLon = 77.7567,
            wakeUpBufferMinutes = 20,
            circuityFactor = 1.25
        )

        // Grant permissions via Robolectric application shadow
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        )

        val now = System.currentTimeMillis()
        val fakeProvider = FakeLocationProvider(
            source = LocationProviderSource.PLAY_SERVICES_FUSED,
            flowBuilder = {
                callbackFlow {
                    trySend(
                        LocationEvent.Fix(
                            sampleUpdate(
                                lat = 13.0827,
                                lon = 80.2707,
                                accuracy = 10f,
                                speedMps = null,
                                timestampMs = now,
                                source = LocationProviderSource.PLAY_SERVICES_FUSED
                            )
                        )
                    )
                    awaitClose {}
                }
            }
        )

        val controller = Robolectric.buildService(NocturneTrackingService::class.java)
        val service = controller.create().get()
        service.setLocationProviderForTest(fakeProvider)

        val startIntent = Intent(context, NocturneTrackingService::class.java).apply {
            action = NocturneTrackingService.ACTION_START_TRACKING
            putExtra(NocturneTrackingService.EXTRA_JOURNEY_ID, journeyId)
        }
        service.onStartCommand(startIntent, 0, 1)
        delay(250L)

        // Adaptive switch: distance is ~518 km away, speed is non-stationary (first fix without speed -> 0.0 and not marked stationary until >=2 slow fixes)
        // Ensure observation persisted with 0.0 speed (never fabricated!) and provider subscribed cleanly
        val obs = withContext(Dispatchers.IO) {
            db.observationDao().getRecentObservations(journeyId)
        }
        assertTrue(obs.isNotEmpty())
        assertEquals(0.0, obs.first().speedKmh, 0.001)
        assertTrue(fakeProvider.subscribeCount >= 1)

        // Stopping service cancels subscription cleanly
        val stopIntent = Intent(context, NocturneTrackingService::class.java).apply {
            action = NocturneTrackingService.ACTION_STOP_TRACKING
        }
        service.onStartCommand(stopIntent, 0, 2)
        delay(100L)
        controller.destroy()

        assertEquals(fakeProvider.subscribeCount, fakeProvider.unsubscribeCount)
        assertFalse(NocturneTrackingService.isTrackingActive.value)
    }
}
