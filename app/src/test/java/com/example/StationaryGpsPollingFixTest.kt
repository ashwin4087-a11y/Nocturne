package com.example

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.model.AnomalyType
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.location.AdaptivePollingPolicy
import com.example.location.FallbackLocationProvider
import com.example.location.LocationEvent
import com.example.location.LocationFailureReason
import com.example.location.LocationPollingProfile
import com.example.location.LocationProvider
import com.example.location.LocationProviderSource
import com.example.location.LocationRequestConfig
import com.example.location.LocationUpdate
import com.example.service.ElapsedRealtimeClock
import com.example.service.NocturneTrackingService
import com.example.service.NotificationHelper
import com.example.service.RawLocationFix
import com.example.service.SystemElapsedRealtimeClock
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StationaryGpsPollingFixTest {

    private class TestClock(var nowElapsedMs: Long = 100_000L) : ElapsedRealtimeClock {
        override fun elapsedRealtime(): Long = nowElapsedMs
    }

    private class RecordingLocationProvider(
        override val source: LocationProviderSource = LocationProviderSource.PLAY_SERVICES_FUSED,
        private val available: Boolean = true,
        private val permission: Boolean = true
    ) : LocationProvider {
        val observedConfigs = mutableListOf<LocationRequestConfig>()
        var subscribeCount = 0
        var unsubscribeCount = 0
        val upstreamEvents = MutableSharedFlow<LocationEvent>(extraBufferCapacity = 32)

        override fun hasPermission(): Boolean = permission
        override fun isAvailable(): Boolean = available

        override suspend fun getLastKnownLocation(
            maxAgeMs: Long,
            maxAccuracyMeters: Float
        ): Result<LocationUpdate?> = Result.success(null)

        override fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent> = callbackFlow {
            observedConfigs.add(config)
            subscribeCount++
            trySend(
                LocationEvent.ProviderSwitched(
                    activeSource = source,
                    reason = "Active provider: ${source.name}"
                )
            )
            val collectorJob = launch {
                upstreamEvents.collect { event ->
                    trySend(event)
                }
            }
            awaitClose {
                collectorJob.cancel()
                unsubscribeCount++
            }
        }
    }

    private lateinit var context: Context
    private lateinit var database: NocturneDatabase
    private lateinit var testClock: TestClock
    private var journeyId: Long = 0L

    @Before
    fun setUp(): Unit = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        database = NocturneDatabase.getInstance(context)
        database.journeyDao().clearAllJourneys()
        database.observationDao().clearAllObservations()
        database.persistedRouteDao().clearAllRoutes()

        testClock = TestClock(100_000L)
        NocturneTrackingService.clock = testClock

        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        )

        val now = System.currentTimeMillis()
        journeyId = database.journeyDao().insertJourney(
            JourneyEntity(
                destinationName = "Tirunelveli",
                destinationLat = 8.7139,
                destinationLon = 77.7567,
                originName = "Chennai",
                status = JourneyStatus.ACTIVE,
                startTimestamp = now - 600_000L,
                lastFixTimestamp = now - 30_000L,
                remainingDistanceKm = 180.0,
                straightLineDistanceKm = 150.0,
                etaMinutesPoint = 180,
                etaMinutesLower = 155,
                etaMinutesUpper = 215
            )
        )
    }

    @After
    fun tearDown(): Unit = runBlocking {
        NocturneTrackingService.clock = SystemElapsedRealtimeClock
        database.journeyDao().clearAllJourneys()
        database.observationDao().clearAllObservations()
        database.persistedRouteDao().clearAllRoutes()
    }

    @Test
    fun `AdaptivePollingPolicy removes displacement filtering and exposes profile-aware stale windows`() {
        assertEquals(0f, LocationRequestConfig().minDistanceMeters, 0.0001f)

        val approach = AdaptivePollingPolicy.forProfile(LocationPollingProfile.HIGH_PRECISION_APPROACH)
        val cruise = AdaptivePollingPolicy.forProfile(LocationPollingProfile.BALANCED_CRUISE)
        val stationary = AdaptivePollingPolicy.forProfile(LocationPollingProfile.LOW_POWER_STATIONARY)

        assertEquals(0f, approach.minDistanceMeters, 0.0001f)
        assertEquals(0f, cruise.minDistanceMeters, 0.0001f)
        assertEquals(0f, stationary.minDistanceMeters, 0.0001f)

        assertEquals(5_000L, approach.intervalMs)
        assertEquals(15_000L, cruise.intervalMs)
        assertEquals(30_000L, stationary.intervalMs)

        assertEquals(60_000L, AdaptivePollingPolicy.staleThresholdMsFor(LocationPollingProfile.HIGH_PRECISION_APPROACH))
        assertEquals(75_000L, AdaptivePollingPolicy.staleThresholdMsFor(LocationPollingProfile.BALANCED_CRUISE))
        assertEquals(105_000L, AdaptivePollingPolicy.staleThresholdMsFor(LocationPollingProfile.LOW_POWER_STATIONARY))

        // Cooldown prevents rapid churn on step-down, while approach escalation stays immediate
        assertFalse(
            AdaptivePollingPolicy.shouldSwitchProfile(
                currentProfile = LocationPollingProfile.HIGH_PRECISION_APPROACH,
                desiredProfile = LocationPollingProfile.LOW_POWER_STATIONARY,
                remainingDistanceKm = 180.0,
                gpsStale = false,
                hasFixYet = true,
                elapsedSinceLastSwitchMs = 10_000L
            )
        )
        assertTrue(
            AdaptivePollingPolicy.shouldSwitchProfile(
                currentProfile = LocationPollingProfile.HIGH_PRECISION_APPROACH,
                desiredProfile = LocationPollingProfile.LOW_POWER_STATIONARY,
                remainingDistanceKm = 180.0,
                gpsStale = false,
                hasFixYet = true,
                elapsedSinceLastSwitchMs = 30_000L
            )
        )
        assertTrue(
            AdaptivePollingPolicy.shouldSwitchProfile(
                currentProfile = LocationPollingProfile.LOW_POWER_STATIONARY,
                desiredProfile = LocationPollingProfile.HIGH_PRECISION_APPROACH,
                remainingDistanceKm = 12.0,
                gpsStale = false,
                hasFixYet = true,
                elapsedSinceLastSwitchMs = 5_000L
            )
        )
    }

    @Test
    fun `stationary device receiving time-based fixes stays healthy over 4 minutes without stale recovery loops`(): Unit = runBlocking {
        val fakeProvider = RecordingLocationProvider()
        val controller = Robolectric.buildService(NocturneTrackingService::class.java)
        val service = controller.create().get()
        service.setLocationProviderForTest(fakeProvider)

        service.onStartCommand(
            Intent(context, NocturneTrackingService::class.java).apply {
                action = NocturneTrackingService.ACTION_START_TRACKING
                putExtra(NocturneTrackingService.EXTRA_JOURNEY_ID, journeyId)
            },
            0,
            1
        )
        delay(100L)

        // Initial subscription uses HIGH_PRECISION_APPROACH with minDistanceMeters = 0f
        assertEquals(1, fakeProvider.subscribeCount)
        assertEquals(0f, fakeProvider.observedConfigs.first().minDistanceMeters, 0.0001f)

        val wallBase = System.currentTimeMillis() - 300_000L

        // Fix 1 at +5s while stationary at fixed coords (within initial 30s dwell -> stays HIGH_PRECISION_APPROACH)
        testClock.nowElapsedMs += 5_000L
        service.processLocationFixSequentially(
            RawLocationFix(13.0827, 80.2707, speedKmh = 0.0, accuracyMeters = 16f, timestamp = wallBase + 5_000L),
            testClock.nowElapsedMs
        )
        assertEquals(LocationPollingProfile.HIGH_PRECISION_APPROACH, service.getCurrentPollingProfileForTest())
        assertEquals(1, fakeProvider.subscribeCount)

        // Fix 2 at +35s (>30s cooldown, >=2 slow fixes -> EtaEngine marks stationary -> transitions ONCE to LOW_POWER_STATIONARY)
        testClock.nowElapsedMs += 30_000L
        service.processLocationFixSequentially(
            RawLocationFix(13.0827, 80.2707, speedKmh = 0.0, accuracyMeters = 16f, timestamp = wallBase + 35_000L),
            testClock.nowElapsedMs
        )
        delay(80L)
        assertEquals(LocationPollingProfile.LOW_POWER_STATIONARY, service.getCurrentPollingProfileForTest())
        assertEquals(2, fakeProvider.subscribeCount)
        assertEquals(0f, fakeProvider.observedConfigs.last().minDistanceMeters, 0.0001f)

        // Simulate 4+ minutes of locked-screen stationary tracking with realistic Android scheduling jitter (35s..45s intervals)
        val intervals = listOf(35_000L, 45_000L, 38_000L, 42_000L, 35_000L, 45_000L)
        var elapsedOffsetFromFirstStep = 35_000L
        for (stepMs in intervals) {
            // Watchdog fires before the delayed callback arrives (silence still <= 105s)
            testClock.nowElapsedMs += stepMs - 2_000L
            service.processWatchdogCheckSequentially(
                checkElapsedRealtime = testClock.nowElapsedMs,
                generationSnapshot = service.getFixGenerationForTest()
            )
            val duringWait = database.journeyDao().getActiveJourneyDirect()!!
            assertFalse("Stationary device waiting for 30s-45s callback must NOT be marked stale", duringWait.gpsStale)
            assertFalse(service.isMarkedStaleForTest())

            testClock.nowElapsedMs += 2_000L
            elapsedOffsetFromFirstStep += stepMs
            service.processLocationFixSequentially(
                RawLocationFix(13.0827, 80.2707, speedKmh = 0.0, accuracyMeters = 16f, timestamp = wallBase + elapsedOffsetFromFirstStep),
                testClock.nowElapsedMs
            )
            delay(30L)
        }

        val finalJourney = database.journeyDao().getActiveJourneyDirect()!!
        assertTrue("Stationary duration must continue accumulating cleanly", finalJourney.isVehicleStationary)
        assertFalse("GPS health must remain healthy while stationary", finalJourney.gpsStale)
        assertFalse(finalJourney.anomalyType == AnomalyType.STALE_GPS_DATA)
        assertEquals(LocationPollingProfile.LOW_POWER_STATIONARY, service.getCurrentPollingProfileForTest())
        assertEquals("No repeated recovery subscription churn allowed", 2, fakeProvider.subscribeCount)

        service.onStartCommand(
            Intent(context, NocturneTrackingService::class.java).apply {
                action = NocturneTrackingService.ACTION_STOP_TRACKING
            },
            0,
            2
        )
        delay(80L)
        controller.destroy()
        assertEquals(fakeProvider.subscribeCount, fakeProvider.unsubscribeCount)
    }

    @Test
    fun `genuine GPS loss under LOW_POWER_STATIONARY triggers stale detection after 105s and recovers cleanly`(): Unit = runBlocking {
        val fakeProvider = RecordingLocationProvider()
        val controller = Robolectric.buildService(NocturneTrackingService::class.java)
        val service = controller.create().get()
        service.setLocationProviderForTest(fakeProvider)

        service.onStartCommand(
            Intent(context, NocturneTrackingService::class.java).apply {
                action = NocturneTrackingService.ACTION_START_TRACKING
                putExtra(NocturneTrackingService.EXTRA_JOURNEY_ID, journeyId)
            },
            0,
            1
        )
        delay(80L)

        // Move to LOW_POWER_STATIONARY
        service.setPollingProfileForTest(LocationPollingProfile.LOW_POWER_STATIONARY)
        service.setLastAcceptedFixElapsedRealtimeForTest(testClock.nowElapsedMs)
        assertEquals(105_000L, service.getCurrentStaleThresholdMsForTest())

        // At 80s silence (< 105s): tolerates delayed background stationary callback
        service.processWatchdogCheckSequentially(
            checkElapsedRealtime = testClock.nowElapsedMs + 80_000L,
            generationSnapshot = service.getFixGenerationForTest()
        )
        assertFalse(service.isMarkedStaleForTest())
        assertFalse(database.journeyDao().getActiveJourneyDirect()!!.gpsStale)

        // At 110s silence (> 105s): genuine GPS loss triggers stale state and bumps to HIGH_PRECISION_APPROACH
        testClock.nowElapsedMs += 110_000L
        service.processWatchdogCheckSequentially(
            checkElapsedRealtime = testClock.nowElapsedMs,
            generationSnapshot = service.getFixGenerationForTest()
        )
        delay(50L)

        val staleJourney = database.journeyDao().getActiveJourneyDirect()!!
        assertTrue(staleJourney.gpsStale)
        assertTrue(service.isMarkedStaleForTest())
        assertEquals(AnomalyType.STALE_GPS_DATA, staleJourney.anomalyType)
        assertEquals(LocationPollingProfile.HIGH_PRECISION_APPROACH, service.getCurrentPollingProfileForTest())

        // Recovery fix arrives immediately after -> clears stale state without immediately tearing down HIGH_PRECISION_APPROACH
        testClock.nowElapsedMs += 4_000L
        service.processLocationFixSequentially(
            RawLocationFix(13.0827, 80.2707, speedKmh = 0.0, accuracyMeters = 12f, timestamp = System.currentTimeMillis()),
            testClock.nowElapsedMs
        )

        val recovered = database.journeyDao().getActiveJourneyDirect()!!
        assertFalse("GPS stale must clear on valid recovery fix", recovered.gpsStale)
        assertFalse(service.isMarkedStaleForTest())
        assertEquals(
            "Recovery should stay on HIGH_PRECISION_APPROACH during cooldown instead of thrashing",
            LocationPollingProfile.HIGH_PRECISION_APPROACH,
            service.getCurrentPollingProfileForTest()
        )

        service.onStartCommand(
            Intent(context, NocturneTrackingService::class.java).apply {
                action = NocturneTrackingService.ACTION_STOP_TRACKING
            },
            0,
            2
        )
        delay(80L)
        controller.destroy()
    }

    @Test
    fun `notification deduplication avoids flicker on identical updates and fallback preserves 0f displacement`(): Unit = runBlocking {
        val fakeProvider = RecordingLocationProvider()
        val controller = Robolectric.buildService(NocturneTrackingService::class.java)
        val service = controller.create().get()
        service.setLocationProviderForTest(fakeProvider)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        service.onStartCommand(
            Intent(context, NocturneTrackingService::class.java).apply {
                action = NocturneTrackingService.ACTION_START_TRACKING
                putExtra(NocturneTrackingService.EXTRA_JOURNEY_ID, journeyId)
            },
            0,
            1
        )
        delay(100L)
        val dispatchesAfterRestore = service.getNotificationDispatchCountForTest()
        assertTrue(dispatchesAfterRestore >= 1)

        val wallNow = System.currentTimeMillis()
        // Same minute stationary fixes: first fix sets active notification state, next fix 5s later with identical display text is deduplicated
        testClock.nowElapsedMs += 5_000L
        service.processLocationFixSequentially(
            RawLocationFix(13.0827, 80.2707, speedKmh = 0.0, accuracyMeters = 15f, timestamp = wallNow),
            testClock.nowElapsedMs
        )
        val dispatchesAfterFirstFix = service.getNotificationDispatchCountForTest()

        testClock.nowElapsedMs += 5_000L
        service.processLocationFixSequentially(
            RawLocationFix(13.0827, 80.2707, speedKmh = 0.0, accuracyMeters = 15f, timestamp = wallNow + 5_000L),
            testClock.nowElapsedMs
        )
        val dispatchesAfterIdenticalSecondFix = service.getNotificationDispatchCountForTest()

        // Ensure notification content stays valid while duplicate identical dispatches are avoided
        assertNotNull(Shadows.shadowOf(nm).getNotification(NotificationHelper.TRACKING_NOTIFICATION_ID))
        assertEquals(dispatchesAfterFirstFix + 1, dispatchesAfterIdenticalSecondFix)

        // Third identical fix (only 5s later, same stationary minute bucket & same ETA/distance) must NOT dispatch again
        testClock.nowElapsedMs += 5_000L
        service.processLocationFixSequentially(
            RawLocationFix(13.0827, 80.2707, speedKmh = 0.0, accuracyMeters = 15f, timestamp = wallNow + 10_000L),
            testClock.nowElapsedMs
        )
        assertEquals(
            "Identical notification signature should not re-notify NotificationManager",
            dispatchesAfterIdenticalSecondFix,
            service.getNotificationDispatchCountForTest()
        )

        // Verify Fused-to-LocationManager fallback still preserves stationary config (0f minDistanceMeters)
        val unavailablePreferred = object : LocationProvider {
            override val source = LocationProviderSource.PLAY_SERVICES_FUSED
            override fun hasPermission() = true
            override fun isAvailable() = false
            override suspend fun getLastKnownLocation(maxAgeMs: Long, maxAccuracyMeters: Float): Result<LocationUpdate?> = Result.success(null)
            override fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent> = callbackFlow {
                trySend(LocationEvent.Unavailable(LocationFailureReason.PROVIDER_UNAVAILABLE, "Unavailable"))
                close()
                awaitClose {}
            }
        }
        val recordingFallback = RecordingLocationProvider(
            source = LocationProviderSource.ANDROID_LOCATION_MANAGER,
            available = true
        )
        val coordinator = FallbackLocationProvider(unavailablePreferred, recordingFallback)
        val events = coordinator.observeLocationUpdates(
            AdaptivePollingPolicy.forProfile(LocationPollingProfile.LOW_POWER_STATIONARY)
        ).let { flow ->
            val collected = mutableListOf<LocationEvent>()
            val job = launch { flow.collect { collected.add(it) } }
            delay(50L)
            job.cancel()
            collected
        }
        assertTrue(events.any { it is LocationEvent.ProviderSwitched && it.activeSource == LocationProviderSource.ANDROID_LOCATION_MANAGER })
        assertEquals(0f, recordingFallback.observedConfigs.single().minDistanceMeters, 0.0001f)

        service.onStartCommand(
            Intent(context, NocturneTrackingService::class.java).apply {
                action = NocturneTrackingService.ACTION_STOP_TRACKING
            },
            0,
            2
        )
        delay(80L)
        controller.destroy()
    }
}
