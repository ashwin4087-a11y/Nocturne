package com.example

import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import android.os.Vibrator
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.data.model.ObservationEntity
import com.example.data.repository.UserSettingsRepository
import com.example.location.LocationEvent
import com.example.location.LocationPollingProfile
import com.example.location.LocationProvider
import com.example.location.LocationProviderSource
import com.example.location.LocationRequestConfig
import com.example.location.LocationUpdate
import com.example.receiver.NocturneAlarmReceiver
import com.example.service.ElapsedRealtimeClock
import com.example.service.NocturneAlarmManager
import com.example.service.NocturneTrackingService
import com.example.service.NotificationHelper
import com.example.service.RawLocationFix
import com.example.service.SystemElapsedRealtimeClock
import com.example.ui.AlarmActivity
import com.example.ui.viewmodel.NocturneViewModel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class AlarmLifecycleDismissalTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private class DetachedContextWrapper(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
    }

    private class StickyLocationProvider : LocationProvider {
        override val source = LocationProviderSource.PLAY_SERVICES_FUSED
        override fun hasPermission() = true
        override fun isAvailable() = true
        override suspend fun getLastKnownLocation(maxAgeMs: Long, maxAccuracyMeters: Float): Result<LocationUpdate?> = Result.success(null)
        override fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent> = callbackFlow {
            awaitClose {}
        }
    }

    private class FixedTestClock(var nowMs: Long = 100_000L) : ElapsedRealtimeClock {
        override fun elapsedRealtime(): Long = nowMs
    }

    private lateinit var app: NocturneApplication
    private lateinit var db: NocturneDatabase
    private lateinit var testClock: FixedTestClock

    private var activeServiceController: org.robolectric.android.controller.ServiceController<NocturneTrackingService>? = null

    @Before
    fun setUp(): Unit = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        db = NocturneDatabase.getInstance(app)
        db.journeyDao().clearAllJourneys()
        db.observationDao().clearAllObservations()
        db.persistedRouteDao().clearAllRoutes()
        NocturneAlarmManager.resetForTest(app)
        NotificationHelper.cancelAllJourneyNotifications(app)
        testClock = FixedTestClock(100_000L)
        NocturneTrackingService.clock = testClock

        Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        )
    }

    @After
    fun tearDown(): Unit = runBlocking {
        activeServiceController?.let { controller ->
            runCatching {
                controller.get().onStartCommand(
                    Intent(app, NocturneTrackingService::class.java).apply {
                        action = NocturneTrackingService.ACTION_STOP_TRACKING
                    },
                    0,
                    99
                )
            }
            delay(50L)
            runCatching { controller.destroy() }
        }
        activeServiceController = null
        NocturneAlarmManager.resetForTest(app)
        NotificationHelper.cancelAllJourneyNotifications(app)
        NocturneTrackingService.clock = SystemElapsedRealtimeClock
        db.journeyDao().clearAllJourneys()
        db.observationDao().clearAllObservations()
        db.persistedRouteDao().clearAllRoutes()
    }

    @Test
    fun `originating Vibrator is retained and cancelled across distinct Activity Service Receiver and isolated Contexts`(): Unit = runBlocking {
        val cancelledInstances = mutableListOf<Vibrator?>()
        NocturneAlarmManager.onVibratorCancelForTest = { v -> cancelledInstances.add(v) }

        // Start alarm from applicationContext
        NocturneAlarmManager.triggerAlarmNow(app, "Vida Theatre, Tambaram", 13)
        val originatingVibrator = NocturneAlarmManager.getTrackedOriginatingVibratorForTest()
        assertNotNull("Originating Vibrator instance must be retained", originatingVibrator)
        assertTrue(NocturneAlarmManager.isAlarmRinging.value)
        assertTrue(Shadows.shadowOf(originatingVibrator!!).isVibrating)

        // 1. Stop via Activity context (simulates "I'm awake" in AlarmActivity)
        val activity = Robolectric.buildActivity(AlarmActivity::class.java).create().get()
        assertNotSame(activity as Context, app as Context)
        NocturneAlarmManager.dismissAlarmKeepTracking(activity)

        assertFalse(NocturneAlarmManager.isAlarmRinging.value)
        assertFalse(Shadows.shadowOf(originatingVibrator).isVibrating)
        assertSame(originatingVibrator, cancelledInstances.last())
        assertNull(NocturneAlarmManager.getTrackedOriginatingVibratorForTest())

        // 2. Restart from detached BroadcastReceiver-style ContextWrapper (applicationContext returns wrapper)
        // and stop via Service context (simulates Notification End Journey in NocturneTrackingService)
        cancelledInstances.clear()
        val detachedReceiverCtx = DetachedContextWrapper(app)
        NocturneAlarmManager.triggerAlarmNow(detachedReceiverCtx, "Tambaram", 10)
        val secondOriginating = NocturneAlarmManager.getTrackedOriginatingVibratorForTest()
        assertNotNull(secondOriginating)
        assertTrue(Shadows.shadowOf(secondOriginating!!).isVibrating)

        val service = Robolectric.buildService(NocturneTrackingService::class.java).create().get()
        NocturneAlarmManager.cancelAlarm(service)

        assertFalse(NocturneAlarmManager.isAlarmRinging.value)
        assertFalse(Shadows.shadowOf(secondOriginating).isVibrating)
        assertSame(secondOriginating, cancelledInstances.last())
        assertNull(NocturneAlarmManager.getTrackedOriginatingVibratorForTest())

        // 3. Idempotent repeated calls remain safe with zero exceptions
        NocturneAlarmManager.stopSoundAndVibration(activity)
        NocturneAlarmManager.cancelAlarm(service)
        NocturneAlarmManager.dismissAlarmKeepTracking(detachedReceiverCtx)
        assertFalse(NocturneAlarmManager.isAlarmRinging.value)
    }

    @Test
    fun `Im awake stops alarm cancels obsolete pending triggers preserves journey and does not immediately retrigger`(): Unit = runBlocking {
        val now = System.currentTimeMillis()
        val journeyId = db.journeyDao().insertJourney(
            JourneyEntity(
                destinationName = "Vida Theatre, Tambaram",
                destinationLat = 12.9249,
                destinationLon = 80.1000,
                originName = "Central",
                wakeUpBufferMinutes = 20,
                status = JourneyStatus.ACTIVE,
                startTimestamp = now - 600_000L,
                lastFixTimestamp = now - 20_000L,
                remainingDistanceKm = 10.0,
                straightLineDistanceKm = 8.5,
                etaMinutesPoint = 13,
                etaMinutesLower = 10,
                etaMinutesUpper = 18
            )
        )

        val controller = Robolectric.buildService(NocturneTrackingService::class.java)
        activeServiceController = controller
        val service = controller.create().get()
        service.setLocationProviderForTest(StickyLocationProvider())
        service.onStartCommand(
            Intent(app, NocturneTrackingService::class.java).apply {
                action = NocturneTrackingService.ACTION_START_TRACKING
                putExtra(NocturneTrackingService.EXTRA_JOURNEY_ID, journeyId)
            },
            0,
            1
        )
        delay(80L)

        // Simulate an earlier scheduled backup alarm (4401) in AlarmManager
        val alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val shadowAm = Shadows.shadowOf(alarmManager)
        NocturneAlarmManager.scheduleExactAlarm(app, now + 600_000L, "Vida Theatre, Tambaram", 25)
        assertTrue(shadowAm.scheduledAlarms.isNotEmpty())

        // GPS fix enters 20-minute buffer -> triggers alarm and cancels obsolete 4401 schedule
        db.observationDao().insertObservation(
            ObservationEntity(journeyId = journeyId, timestamp = now - 10_000L, lat = 12.990, lon = 80.160, speedKmh = 45.0, accuracyMeters = 10f, distanceToDestKm = 8.0)
        )
        testClock.nowMs += 5_000L
        service.processLocationFixSequentially(
            RawLocationFix(lat = 12.985, lon = 80.155, speedKmh = 45.0, accuracyMeters = 10f, timestamp = now),
            testClock.nowMs
        )
        assertTrue("Alarm must be ringing when ETA enters buffer", NocturneAlarmManager.isAlarmRinging.value)
        assertEquals("Pre-scheduled trigger 4401 must be cancelled on direct trigger", 0, shadowAm.scheduledAlarms.size)
        val originating = NocturneAlarmManager.getTrackedOriginatingVibratorForTest()!!
        assertTrue(Shadows.shadowOf(originating).isVibrating)

        // Tap "I'M AWAKE (KEEP TRACKING)" in AlarmActivity
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)
        assertNotNull(shadowNm.getNotification(NotificationHelper.ALARM_NOTIFICATION_ID))

        val launchIntent = Intent(app, AlarmActivity::class.java).apply {
            putExtra("EXTRA_DESTINATION", "Vida Theatre, Tambaram")
            putExtra("EXTRA_ETA", 13)
        }
        val scenario = ActivityScenario.launch<AlarmActivity>(launchIntent)
        composeRule.onNodeWithTag("alarm_keep_tracking_button").performClick()
        composeRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        scenario.close()

        // Vibration, ringtone, and alarm notification stopped; tracking & ACTIVE journey preserved!
        assertFalse(NocturneAlarmManager.isAlarmRinging.value)
        assertFalse(Shadows.shadowOf(originating).isVibrating)
        assertNull(shadowNm.getNotification(NotificationHelper.ALARM_NOTIFICATION_ID))
        assertEquals(0, shadowAm.scheduledAlarms.size)
        assertTrue("Tracking service must stay active", NocturneTrackingService.isTrackingActive.value)
        val activeAfterAwake = db.journeyDao().getActiveJourneyDirect()!!
        assertEquals(JourneyStatus.ACTIVE, activeAfterAwake.status)
        assertTrue(activeAfterAwake.alarmTriggered)

        // Subsequent GPS fix while still inside buffer must NOT immediately retrigger the dismissed alarm
        testClock.nowMs += 5_000L
        service.processLocationFixSequentially(
            RawLocationFix(lat = 12.980, lon = 80.150, speedKmh = 45.0, accuracyMeters = 10f, timestamp = now + 5_000L),
            testClock.nowMs
        )
        assertFalse("Dismissed alarm must not immediately retrigger", NocturneAlarmManager.isAlarmRinging.value)
        assertFalse(Shadows.shadowOf(originating).isVibrating)

        // Clean stop
        service.onStartCommand(
            Intent(app, NocturneTrackingService::class.java).apply {
                action = NocturneTrackingService.ACTION_STOP_TRACKING
            },
            0,
            2
        )
        delay(80L)
        controller.destroy()
    }

    @Test
    fun `End Journey from AlarmActivity and ViewModel performs complete alarm notification service and DB cleanup`(): Unit = runBlocking {
        val now = System.currentTimeMillis()
        val j1 = db.journeyDao().insertJourney(
            JourneyEntity(
                destinationName = "Tambaram",
                destinationLat = 12.9249,
                destinationLon = 80.1000,
                originName = "Chennai",
                status = JourneyStatus.ACTIVE,
                startTimestamp = now - 300_000L,
                alarmTriggered = true
            )
        )

        val controller = Robolectric.buildService(NocturneTrackingService::class.java)
        activeServiceController = controller
        val service = controller.create().get()
        service.setLocationProviderForTest(StickyLocationProvider())
        service.onStartCommand(
            Intent(app, NocturneTrackingService::class.java).apply {
                action = NocturneTrackingService.ACTION_START_TRACKING
                putExtra(NocturneTrackingService.EXTRA_JOURNEY_ID, j1)
            },
            0,
            1
        )
        delay(80L)

        NocturneAlarmManager.triggerAlarmNow(app, "Tambaram", 10)
        val originating1 = NocturneAlarmManager.getTrackedOriginatingVibratorForTest()!!
        assertTrue(Shadows.shadowOf(originating1).isVibrating)

        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)

        // Click "DISMISS & COMPLETE JOURNEY" on AlarmActivity
        val scenario = ActivityScenario.launch<AlarmActivity>(
            Intent(app, AlarmActivity::class.java).apply {
                putExtra("EXTRA_DESTINATION", "Tambaram")
                putExtra("EXTRA_ETA", 10)
            }
        )
        composeRule.onNodeWithTag("alarm_dismiss_button").performClick()
        composeRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        delay(150L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        scenario.close()

        assertFalse(NocturneAlarmManager.isAlarmRinging.value)
        assertFalse(Shadows.shadowOf(originating1).isVibrating)
        assertNull(shadowNm.getNotification(NotificationHelper.ALARM_NOTIFICATION_ID))
        assertNull(shadowNm.getNotification(NotificationHelper.TRACKING_NOTIFICATION_ID))
        assertEquals(JourneyStatus.COMPLETED, db.journeyDao().getJourneyById(j1)!!.status)
        controller.destroy()

        // Also test NocturneViewModel.endJourney cleanup independently
        val j2 = db.journeyDao().insertJourney(
            JourneyEntity(
                destinationName = "Madurai",
                destinationLat = 9.9252,
                destinationLon = 78.1198,
                originName = "Chennai",
                status = JourneyStatus.ACTIVE,
                startTimestamp = now
            )
        )
        NocturneAlarmManager.triggerAlarmNow(app, "Madurai", 8)
        val originating2 = NocturneAlarmManager.getTrackedOriginatingVibratorForTest()!!
        val vm = NocturneViewModel(
            context = app,
            journeyRepo = app.journeyRepository,
            routingRepo = app.routingRepository,
            settingsRepo = UserSettingsRepository(app)
        )
        vm.endJourney(completed = false)
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline &&
            db.journeyDao().getJourneyById(j2)?.status != JourneyStatus.CANCELLED
        ) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(25L)
        }

        assertFalse(NocturneAlarmManager.isAlarmRinging.value)
        assertFalse(Shadows.shadowOf(originating2).isVibrating)
        assertNull(shadowNm.getNotification(NotificationHelper.ALARM_NOTIFICATION_ID))
        assertNull(shadowNm.getNotification(NotificationHelper.TRACKING_NOTIFICATION_ID))
        assertEquals(JourneyStatus.CANCELLED, db.journeyDao().getJourneyById(j2)!!.status)
    }

    @Test
    fun `Snooze stops current vibration and cancels old alarms before scheduling exactly one snooze`(): Unit = runBlocking {
        val alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val shadowAm = Shadows.shadowOf(alarmManager)

        // Schedule an old primary trigger + ring
        NocturneAlarmManager.scheduleExactAlarm(app, System.currentTimeMillis() + 300_000L, "Tambaram", 15)
        NocturneAlarmManager.triggerAlarmNow(app, "Tambaram", 15)
        val originating = NocturneAlarmManager.getTrackedOriginatingVibratorForTest()!!
        assertTrue(Shadows.shadowOf(originating).isVibrating)

        val scenario = ActivityScenario.launch<AlarmActivity>(
            Intent(app, AlarmActivity::class.java).apply {
                putExtra("EXTRA_DESTINATION", "Tambaram")
                putExtra("EXTRA_ETA", 15)
            }
        )
        composeRule.onNodeWithTag("alarm_snooze_button").performClick()
        composeRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        scenario.close()

        assertFalse(NocturneAlarmManager.isAlarmRinging.value)
        assertFalse(Shadows.shadowOf(originating).isVibrating)
        assertTrue(NocturneAlarmManager.isSnoozePending)
        assertEquals("Exactly one snooze alarm must be scheduled", 1, shadowAm.scheduledAlarms.size)

        // Repeated snooze replaces rather than duplicating
        NocturneAlarmManager.snoozeAlarm(app, "Tambaram", 15, snoozeMinutes = 5, currentTimeMs = 2_000_000_000_000L)
        assertEquals(1, shadowAm.scheduledAlarms.size)
    }

    @Test
    @Config(sdk = [24])
    fun `Android API 24 compatibility supports alarm vibration start and cancellation cleanly`(): Unit = runBlocking {
        NocturneAlarmManager.triggerAlarmNow(app, "Tambaram", 10)
        val originating = NocturneAlarmManager.getTrackedOriginatingVibratorForTest()
        assertNotNull(originating)
        assertTrue(NocturneAlarmManager.isAlarmRinging.value)

        val activity = Robolectric.buildActivity(AlarmActivity::class.java).create().get()
        NocturneAlarmManager.dismissAlarmKeepTracking(activity)
        assertFalse(NocturneAlarmManager.isAlarmRinging.value)
        assertNull(NocturneAlarmManager.getTrackedOriginatingVibratorForTest())
    }
}
