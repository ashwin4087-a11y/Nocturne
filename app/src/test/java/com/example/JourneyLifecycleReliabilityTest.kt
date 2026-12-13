package com.example

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.db.RouteGeometryCodec
import com.example.data.model.ConfidenceLevel
import com.example.data.model.DistanceSource
import com.example.data.model.JourneyStatus
import com.example.data.model.ObservationEntity
import com.example.data.model.RouteOption
import com.example.data.model.SimulationScenario
import com.example.data.model.TransitMode
import com.example.data.repository.ActiveRouteHolder
import com.example.data.repository.JourneyRepository
import com.example.data.repository.RoutingRepository
import com.example.data.repository.UserSettingsRepository
import com.example.engine.AlarmEvaluator
import com.example.engine.EtaEngine
import com.example.location.LocationEvent
import com.example.location.LocationFailureReason
import com.example.location.LocationProvider
import com.example.location.LocationProviderSource
import com.example.location.LocationRequestConfig
import com.example.location.LocationUpdate
import com.example.receiver.BootReceiver
import com.example.receiver.BootRecoveryOutcome
import com.example.receiver.NocturneAlarmReceiver
import com.example.service.AlarmScheduleStatus
import com.example.service.NocturneAlarmManager
import com.example.service.NocturneTrackingService
import com.example.service.NotificationHelper
import com.example.ui.viewmodel.NocturneViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class JourneyLifecycleReliabilityTest {

    private lateinit var inMemoryDb: NocturneDatabase
    private var touchedSingletonDb = false

    private class ControllableLocationProvider(
        override val source: LocationProviderSource = LocationProviderSource.PLAY_SERVICES_FUSED,
        var permissionGranted: Boolean = true,
        var flowProvider: () -> Flow<LocationEvent> = {
            callbackFlow {
                awaitClose {}
            }
        }
    ) : LocationProvider {
        var subscribeCount = 0
        var unsubscribeCount = 0

        override fun hasPermission(): Boolean = permissionGranted
        override fun isAvailable(): Boolean = permissionGranted
        override suspend fun getLastKnownLocation(maxAgeMs: Long, maxAccuracyMeters: Float): Result<LocationUpdate?> =
            Result.success(null)

        override fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent> = callbackFlow {
            subscribeCount++
            val job = launch {
                flowProvider().collect { send(it) }
                close()
            }
            awaitClose {
                job.cancel()
                unsubscribeCount++
            }
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_500L, condition: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            delay(25L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Before
    fun setUp() {
        ActiveRouteHolder.clear()
        touchedSingletonDb = false
        val context = ApplicationProvider.getApplicationContext<Context>()
        NocturneAlarmManager.cancelAlarm(context)
        inMemoryDb = Room.inMemoryDatabaseBuilder(context, NocturneDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        ActiveRouteHolder.clear()
        val context = ApplicationProvider.getApplicationContext<Context>()
        NocturneAlarmManager.cancelAlarm(context)
        inMemoryDb.close()
        if (touchedSingletonDb) {
            runBlocking(Dispatchers.IO) {
                NocturneDatabase.getInstance(context).clearAllTables()
            }
        }
    }

    @Test
    fun `journey lifecycle rejects duplicate active journeys and invalid state transitions`() = runBlocking<Unit> {
        val repo = JourneyRepository(inMemoryDb.journeyDao(), inMemoryDb.observationDao(), inMemoryDb.persistedRouteDao())

        // 1. Draft IDLE journey is not active until explicitly activated
        val draftId = repo.prepareDraftJourney(
            destinationName = "Trichy Junction",
            destinationLat = 10.7905,
            destinationLon = 78.7047,
            wakeUpBufferMinutes = 25
        )
        assertNull(repo.getActiveJourneyDirect())
        assertTrue(repo.activateDraftJourney(draftId))
        val active = repo.getActiveJourneyDirect()
        assertNotNull(active)
        assertEquals(JourneyStatus.ACTIVE, active!!.status)

        // 2. Starting a second active journey without replaceExisting must fail cleanly
        val duplicateAttempt = repo.tryStartNewJourney(
            destinationName = "Coimbatore Junction",
            destinationLat = 10.9974,
            destinationLon = 76.9665,
            wakeUpBufferMinutes = 30,
            replaceExisting = false
        )
        assertTrue(duplicateAttempt.isFailure)
        assertEquals(1, inMemoryDb.journeyDao().countActiveJourneys())
        assertEquals(draftId, repo.getActiveJourneyDirect()!!.id)

        // 3. Completing active journey succeeds, then subsequent invalid transitions are rejected
        assertTrue(repo.endJourney(draftId, completed = true))
        val completed = inMemoryDb.journeyDao().getJourneyById(draftId)!!
        assertEquals(JourneyStatus.COMPLETED, completed.status)

        assertFalse("Completed journey cannot transition to CANCELLED", repo.endJourney(draftId, completed = false))
        assertFalse("Completed journey cannot reactivate", repo.activateDraftJourney(draftId))
        assertEquals(JourneyStatus.COMPLETED, inMemoryDb.journeyDao().getJourneyById(draftId)!!.status)
    }

    @Test
    fun `ViewModel blocks duplicate active journey start and enforces permission recovery check`() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = JourneyRepository(inMemoryDb.journeyDao(), inMemoryDb.observationDao(), inMemoryDb.persistedRouteDao())
        val settings = UserSettingsRepository(app)

        // Grant permission initially
        Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        )

        val existingId = repo.startNewJourney("Madurai", 9.9195, 78.1118, 25)
        ActiveRouteHolder.activePolylinePoints = listOf(13.08 to 80.27, 9.9195 to 78.1118)

        val vm = NocturneViewModel(app, repo, settings, RoutingRepository())
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        delay(30L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        var startedCalled = false
        vm.startJourney(
            destinationName = "Salem",
            destinationLat = 11.6698,
            destinationLon = 78.1112,
            wakeUpBufferMinutes = 30,
            onStarted = { startedCalled = true }
        )
        waitUntil { vm.startJourneyError.value != null }

        assertFalse(startedCalled)
        assertNotNull(vm.startJourneyError.value)
        assertEquals(existingId, repo.getActiveJourneyDirect()!!.id)
        assertEquals(2, ActiveRouteHolder.activePolylinePoints.size)

        // If permission is missing on reopen, reconcileActiveJourneyOnAppOpen must NOT claim tracking is active
        Shadows.shadowOf(app).denyPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        )
        vm.reconcileActiveJourneyOnAppOpen()
        waitUntil { vm.trackingRecoveryNotice.value != null }

        assertNotNull(vm.trackingRecoveryNotice.value)
        assertTrue(vm.trackingRecoveryNotice.value!!.contains("permission is missing"))
        assertFalse(NocturneTrackingService.isTrackingActive.value)

        // Cleanup via ViewModel.endJourney cancels Room active state, alarms, and in-memory holder
        vm.endJourney(completed = false)
        waitUntil { repo.getActiveJourneyDirect() == null && ActiveRouteHolder.activePolylinePoints.isEmpty() }
        assertNull(repo.getActiveJourneyDirect())
        assertTrue(ActiveRouteHolder.activePolylinePoints.isEmpty())
    }

    @Test
    fun `tracking service prevents duplicate subscriptions, handles notification stop, and recovers via START_STICKY`() = runBlocking<Unit> {
        touchedSingletonDb = true
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = NocturneDatabase.getInstance(app)
        withContext(Dispatchers.IO) { db.clearAllTables() }

        Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        )

        val journeyRepo = JourneyRepository(db.journeyDao(), db.observationDao(), db.persistedRouteDao())
        val journeyId = journeyRepo.startNewJourney(
            destinationName = "Trichy Junction",
            destinationLat = 10.7905,
            destinationLon = 78.7047,
            wakeUpBufferMinutes = 30,
            circuityFactor = 1.15,
            routeDistanceSource = "MAPPED_ROUTE",
            transportMode = "TRAIN"
        )
        val railRoute = RouteOption(
            id = "rail_trichy",
            mode = TransitMode.RAIL_CORRIDOR,
            summary = "OSM Rail",
            distanceKm = 336.0,
            durationMinutes = 310,
            distanceSource = DistanceSource.MAPPED_ROUTE,
            isApproximate = false,
            isCached = false,
            polylinePoints = listOf(13.0827 to 80.2707, 11.9401 to 79.4861, 10.7905 to 78.7047),
            providerName = "OSM_OVERPASS",
            providerProvenance = "OpenStreetMap railway=* corridor",
            verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_RAIL_TRACK,
            retrievedAtMs = System.currentTimeMillis()
        )
        assertTrue(journeyRepo.saveVerifiedJourneyRoute(journeyId, railRoute, 13.0827, 80.2707, 10.7905, 78.7047))
        // Set future persisted alarm in Room to verify reconciliation on restart
        val futureAlarmMs = System.currentTimeMillis() + 30 * 60_000L
        withContext(Dispatchers.IO) {
            val j = db.journeyDao().getJourneyById(journeyId)!!
            db.journeyDao().updateJourney(j.copy(targetScheduledAlarmMs = futureAlarmMs))
        }

        val fakeProvider = ControllableLocationProvider()
        val controller = Robolectric.buildService(NocturneTrackingService::class.java)
        val service = controller.create().get()
        service.setLocationProviderForTest(fakeProvider)

        val startIntent = Intent(app, NocturneTrackingService::class.java).apply {
            action = NocturneTrackingService.ACTION_START_TRACKING
            putExtra(NocturneTrackingService.EXTRA_JOURNEY_ID, journeyId)
        }
        service.onStartCommand(startIntent, 0, 1)
        waitUntil { fakeProvider.subscribeCount == 1 }

        assertTrue(NocturneTrackingService.isTrackingActive.value)
        assertEquals(1, fakeProvider.subscribeCount)
        val firstElapsed = service.getLastAcceptedFixElapsedRealtime()

        // Duplicate start command for the same active journey must NOT duplicate subscriptions or reset monotonic clock
        service.onStartCommand(startIntent, 0, 2)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        delay(50L)
        assertEquals(1, fakeProvider.subscribeCount)
        assertEquals(firstElapsed, service.getLastAcceptedFixElapsedRealtime())

        // Notification 'End Journey' (ACTION_STOP_TRACKING) must stop tracking AND transition Room journey -> CANCELLED
        val stopIntent = Intent(app, NocturneTrackingService::class.java).apply {
            action = NocturneTrackingService.ACTION_STOP_TRACKING
        }
        service.onStartCommand(stopIntent, 0, 3)
        waitUntil {
            !NocturneTrackingService.isTrackingActive.value &&
                fakeProvider.unsubscribeCount == 1 &&
                withContext(Dispatchers.IO) { db.journeyDao().getJourneyById(journeyId)?.status == JourneyStatus.CANCELLED }
        }

        assertFalse(NocturneTrackingService.isTrackingActive.value)
        assertEquals(1, fakeProvider.unsubscribeCount)
        val cancelled = withContext(Dispatchers.IO) { db.journeyDao().getJourneyById(journeyId)!! }
        assertEquals(JourneyStatus.CANCELLED, cancelled.status)
        controller.destroy()

        // Now test START_STICKY (null intent) recovery with an ACTIVE journey persisted in Room
        ActiveRouteHolder.clear()
        val resumedId = journeyRepo.startNewJourney(
            destinationName = "Trichy Junction",
            destinationLat = 10.7905,
            destinationLon = 78.7047,
            wakeUpBufferMinutes = 30,
            circuityFactor = 1.15,
            routeDistanceSource = "MAPPED_ROUTE",
            transportMode = "TRAIN"
        )
        assertTrue(journeyRepo.saveVerifiedJourneyRoute(resumedId, railRoute, 13.0827, 80.2707, 10.7905, 78.7047))
        withContext(Dispatchers.IO) {
            val j = db.journeyDao().getJourneyById(resumedId)!!
            db.journeyDao().updateJourney(j.copy(targetScheduledAlarmMs = futureAlarmMs))
        }

        val stickyProvider = ControllableLocationProvider()
        val stickyController = Robolectric.buildService(NocturneTrackingService::class.java)
        val stickyService = stickyController.create().get()
        stickyService.setLocationProviderForTest(stickyProvider)
        stickyService.onStartCommand(null, 0, 1)
        waitUntil {
            NocturneTrackingService.isTrackingActive.value &&
                ActiveRouteHolder.activePolylinePoints.size == 3 &&
                NocturneAlarmManager.lastScheduledTriggerAtMs == futureAlarmMs
        }

        assertTrue(NocturneTrackingService.isTrackingActive.value)
        assertEquals(3, ActiveRouteHolder.activePolylinePoints.size)
        assertEquals(futureAlarmMs, NocturneAlarmManager.lastScheduledTriggerAtMs)

        stickyService.onStartCommand(stopIntent, 0, 2)
        waitUntil { !NocturneTrackingService.isTrackingActive.value && stickyProvider.unsubscribeCount == 1 }
        stickyController.destroy()
    }

    @Test
    fun `permission revocation during tracking stops service honestly while preserving active Room journey`() = runBlocking<Unit> {
        touchedSingletonDb = true
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = NocturneDatabase.getInstance(app)
        withContext(Dispatchers.IO) { db.clearAllTables() }

        Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        )

        val journeyRepo = JourneyRepository(db.journeyDao(), db.observationDao(), db.persistedRouteDao())
        val journeyId = journeyRepo.startNewJourney("Madurai", 9.9195, 78.1118, 25)

        val revokingProvider = ControllableLocationProvider(
            flowProvider = {
                callbackFlow {
                    trySend(
                        LocationEvent.Unavailable(
                            LocationFailureReason.PERMISSION_REVOKED,
                            "Permission revoked mid-journey"
                        )
                    )
                    awaitClose {}
                }
            }
        )

        val controller = Robolectric.buildService(NocturneTrackingService::class.java)
        val service = controller.create().get()
        service.setLocationProviderForTest(revokingProvider)

        val startIntent = Intent(app, NocturneTrackingService::class.java).apply {
            action = NocturneTrackingService.ACTION_START_TRACKING
            putExtra(NocturneTrackingService.EXTRA_JOURNEY_ID, journeyId)
        }
        service.onStartCommand(startIntent, 0, 1)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        delay(180L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse("Tracking must stop when permission is revoked", NocturneTrackingService.isTrackingActive.value)
        val preserved = withContext(Dispatchers.IO) { db.journeyDao().getJourneyById(journeyId)!! }
        assertEquals("Journey stays ACTIVE in Room for honest recovery", JourneyStatus.ACTIVE, preserved.status)
        assertEquals(ConfidenceLevel.UNRELIABLE, preserved.confidence)

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)
        assertNotNull(shadowNm.getNotification(NotificationHelper.RECOVERY_NOTIFICATION_ID))

        controller.destroy()
    }

    @Test
    fun `boot recovery restarts FGS when permitted or reconciles overdue alarm and posts prompt when restricted`() = runBlocking<Unit> {
        touchedSingletonDb = true
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = NocturneDatabase.getInstance(app)
        withContext(Dispatchers.IO) { db.clearAllTables() }

        // 1. No active journey -> NO_ACTIVE_JOURNEY
        assertEquals(BootRecoveryOutcome.NO_ACTIVE_JOURNEY, BootReceiver.handleBootRecovery(app))

        // 2. Active journey with elapsed alarm while device was rebooted + no background permission (API 36)
        val journeyRepo = JourneyRepository(db.journeyDao(), db.observationDao(), db.persistedRouteDao())
        val jId = journeyRepo.startNewJourney("Tirunelveli", 8.7139, 77.7567, 20)
        withContext(Dispatchers.IO) {
            val j = db.journeyDao().getJourneyById(jId)!!
            db.journeyDao().updateJourney(
                j.copy(targetScheduledAlarmMs = System.currentTimeMillis() - 60_000L, alarmTriggered = false)
            )
        }

        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        Shadows.shadowOf(app).denyPermissions(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)

        val restrictedOutcome = BootReceiver.handleBootRecovery(app)
        assertEquals(BootRecoveryOutcome.ALARM_ONLY_RECONCILED_AND_PROMPTED, restrictedOutcome)

        val updatedAfterBoot = withContext(Dispatchers.IO) { db.journeyDao().getJourneyById(jId)!! }
        assertTrue("Overdue persisted alarm must fire after reboot", updatedAfterBoot.alarmTriggered)

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNotNull(Shadows.shadowOf(nm).getNotification(NotificationHelper.RECOVERY_NOTIFICATION_ID))
        NocturneAlarmManager.cancelAlarm(app)

        // 3. When both foreground AND background location permissions are granted, BootReceiver restarts tracking FGS
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        val permittedOutcome = BootReceiver.handleBootRecovery(app)
        assertEquals(BootRecoveryOutcome.FGS_RESTARTED, permittedOutcome)
        val startedService = Shadows.shadowOf(app).nextStartedService
        assertNotNull(startedService)
        assertEquals(NocturneTrackingService.ACTION_START_TRACKING, startedService.action)
    }

    @Test
    fun `alarm snooze, cancellation, duplicate prevention, and inaccurate GPS false-arrival guard work cleanly`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val shadowAm = Shadows.shadowOf(alarmManager)

        // 1. Exact/inexact schedule + snooze schedules distinct PendingIntent cleanly and stops ringing
        val now = 1_700_000_000_000L
        NocturneAlarmManager.triggerAlarmNow(app, "Coimbatore Junction", 12)
        assertTrue(NocturneAlarmManager.isAlarmRinging.value)

        val snoozeStatus = NocturneAlarmManager.snoozeAlarm(
            context = app,
            destinationName = "Coimbatore Junction",
            etaMinutes = 12,
            snoozeMinutes = 5,
            currentTimeMs = now
        )
        assertTrue(snoozeStatus == AlarmScheduleStatus.EXACT || snoozeStatus == AlarmScheduleStatus.INEXACT_FALLBACK)
        assertFalse(NocturneAlarmManager.isAlarmRinging.value)
        assertTrue(NocturneAlarmManager.isSnoozePending)
        assertEquals(now + 5 * 60_000L, NocturneAlarmManager.lastScheduledTriggerAtMs)
        assertTrue(shadowAm.scheduledAlarms.isNotEmpty())

        // Receiver ACTION_DISMISS_ALARM stops active alarm
        NocturneAlarmManager.triggerAlarmNow(app, "Coimbatore Junction", 7)
        NocturneAlarmReceiver().onReceive(
            app,
            Intent(NocturneAlarmReceiver.ACTION_DISMISS_ALARM)
        )
        assertFalse(NocturneAlarmManager.isAlarmRinging.value)

        // Cancel clears all scheduled alarms (main + snooze)
        NocturneAlarmManager.cancelAlarm(app)
        assertFalse(NocturneAlarmManager.isSnoozePending)
        assertEquals(0L, NocturneAlarmManager.lastScheduledTriggerAtMs)
        assertEquals(0, shadowAm.scheduledAlarms.size)

        // 2. Already-triggered alarm never fires duplicates
        val dupDecision = AlarmEvaluator.evaluate(
            etaResult = EtaEngine.calculateEta(
                remainingRouteKm = 0.1,
                straightLineKm = 0.1,
                recentObservations = listOf(ObservationEntity(1, 1, now, 10.99, 76.96, 20.0, 10f, 0.1)),
                lastFixTimestamp = now,
                isRouteAware = true,
                currentTimeMs = now
            ),
            wakeUpBufferMinutes = 30,
            alreadyTriggered = true,
            currentTimeMs = now
        )
        assertFalse(dupDecision.shouldTriggerNow)
        assertFalse(dupDecision.shouldReschedule)

        // 3. Inaccurate GPS jump (180m error) inside 0.2km arrival perimeter must NOT trigger 0-min HIGH arrival
        val inaccurateArrivalEta = EtaEngine.calculateEta(
            remainingRouteKm = 0.18,
            straightLineKm = 0.18,
            recentObservations = listOf(
                ObservationEntity(1, 1, now - 5_000L, 10.997, 76.966, 40.0, 180f, 0.18)
            ),
            lastFixTimestamp = now - 5_000L,
            isRouteAware = true,
            currentTimeMs = now,
            latestAccuracyMeters = 180f
        )
        assertTrue("Inaccurate GPS must not report 0-min arrival", inaccurateArrivalEta.pointMinutes >= 2)
        assertEquals(ConfidenceLevel.LOW, inaccurateArrivalEta.confidence)
        assertTrue(inaccurateArrivalEta.explanation.contains("low GPS accuracy"))
    }
}
