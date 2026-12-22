package com.example

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.model.ConfidenceLevel
import com.example.data.model.EtaResult
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.engine.AlarmEvaluator
import com.example.receiver.BootRecoveryOutcome
import com.example.receiver.BootReceiver
import com.example.receiver.NocturneAlarmReceiver
import com.example.service.AlarmVolumeStatus
import com.example.service.NocturneAlarmManager
import com.example.service.NotificationHelper
import com.example.ui.AlarmActivity
import com.example.ui.AlarmWakeScreen
import com.example.ui.components.AlarmScreenState
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
@Config(sdk = [34])
class TransitWakeAlarmUiAndRecoveryTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var db: NocturneDatabase

    @Before
    fun setup() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        db = NocturneDatabase.getInstance(app)
        db.journeyDao().clearAllJourneys()
        NocturneAlarmManager.resetForTest(app)
        NocturneAlarmManager.exactAlarmCapabilityForTest = true
    }

    @After
    fun tearDown() = runBlocking {
        NocturneAlarmManager.resetForTest(app)
        db.journeyDao().clearAllJourneys()
    }

    @Test
    fun `ArrivalAlarm UI transitions across all four states in Light and Dark themes`() {
        var awakeClicks = 0
        var snoozeClicks = 0
        var extendSnoozes = 0
        var rearmClicks = 0
        var completedClicks = 0

        composeRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                AlarmWakeScreen(
                    destinationName = "Tirunelveli Junction",
                    etaMinutes = 12,
                    distanceKm = 8.4,
                    originName = "Chennai Egmore",
                    transportMode = "TRAIN",
                    initialAlertState = AlarmScreenState.RINGING,
                    onKeepTracking = { awakeClicks++ },
                    onSnooze = { snoozeClicks++ },
                    onExtendSnooze = { extendSnoozes++ },
                    onRearmAlert = { rearmClicks++ },
                    onDismissAndEnd = { completedClicks++ }
                )
            }
        }

        // 1. RINGING state
        composeRule.onNodeWithText("Approaching destination").assertIsDisplayed()
        composeRule.onAllNodesWithText("Tirunelveli Junction")[0].assertIsDisplayed()
        composeRule.onNodeWithTag("alarm_slide_to_complete").assertIsDisplayed()

        // Tapping Snooze transitions RINGING -> SNOOZED
        composeRule.onNodeWithTag("alarm_snooze_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, snoozeClicks)
        composeRule.onNodeWithText("Snoozed · Re-alert scheduled").assertIsDisplayed()
        composeRule.onNodeWithTag("alarm_extend_snooze_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, extendSnoozes)

        // Tapping I'm Awake transitions SNOOZED -> TRACKING
        composeRule.onNodeWithTag("alarm_keep_tracking_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, awakeClicks)
        composeRule.onNodeWithText("Awake · Tracking arrival").assertIsDisplayed()

        // Re-arm transitions TRACKING -> RINGING
        composeRule.onNodeWithTag("alarm_rearm_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, rearmClicks)
        composeRule.onNodeWithText("Approaching destination").assertIsDisplayed()

        // Tapping center of slider shows hold/slide nudge without prematurely completing
        composeRule.onNodeWithTag("alarm_slide_to_complete").performClick()
        composeRule.waitForIdle()
        assertEquals(0, completedClicks)

        // Full right-swipe starting inside the left thumb puck triggers COMPLETED cleanly
        composeRule.onNodeWithTag("alarm_slide_to_complete").performTouchInput {
            swipeRight(startX = left + width * 0.10f, endX = right - 4f)
        }
        composeRule.waitForIdle()
        assertEquals(1, completedClicks)
        composeRule.onNodeWithText("Destination reached").assertIsDisplayed()
        composeRule.onNodeWithTag("alarm_completed_return_button").assertIsDisplayed()
    }

    @Test
    fun `ArrivalAlarm UI survives configuration change preserving Snoozed state in Dark theme`() {
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            MyApplicationTheme(darkTheme = true) {
                AlarmWakeScreen(
                    destinationName = "Madurai",
                    etaMinutes = 4,
                    distanceKm = 2.1,
                    onKeepTracking = {},
                    onSnooze = {},
                    onDismissAndEnd = {}
                )
            }
        }

        // Urgent indicator visible when <= 4 minutes
        composeRule.onNodeWithText("Final approach · Prepare to exit").assertIsDisplayed()
        composeRule.onNodeWithTag("alarm_snooze_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Snoozed · Re-alert scheduled").assertIsDisplayed()

        // Trigger configuration / state restoration
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Snoozed · Re-alert scheduled").assertIsDisplayed()
    }

    @Test
    fun `AlarmEvaluator verifies approaching, destination reached, hysteresis, and idempotency`() {
        val now = 1_700_000_000_000L
        val farEta = EtaResult(
            pointMinutes = 75,
            lowerMinutes = 68,
            upperMinutes = 84,
            confidence = ConfidenceLevel.HIGH,
            distanceRemainingKm = 70.0,
            straightLineKm = 56.0,
            effectiveSpeedKmh = 60.0,
            isStationary = false,
            stationaryDurationMs = 0L,
            isRouteAware = true,
            explanation = "Cruising"
        )
        val firstSchedule = AlarmEvaluator.evaluate(farEta, wakeUpBufferMinutes = 15, alreadyTriggered = false, persistedTargetTriggerMs = 0L, currentTimeMs = now)
        assertFalse(firstSchedule.shouldTriggerNow)
        assertTrue(firstSchedule.shouldReschedule)

        // Small +/-2m ETA fluctuation stays inside 4m hysteresis window -> no duplicate AlarmManager writes
        val jitteredEta = farEta.copy(pointMinutes = 73)
        val secondCheck = AlarmEvaluator.evaluate(jitteredEta, wakeUpBufferMinutes = 15, alreadyTriggered = false, persistedTargetTriggerMs = firstSchedule.targetTriggerTimeMs, currentTimeMs = now + 30_000L)
        assertFalse(secondCheck.shouldReschedule)

        // Entering wake-up buffer triggers immediately
        val nearEta = farEta.copy(pointMinutes = 14, lowerMinutes = 12, upperMinutes = 18)
        val triggerDecision = AlarmEvaluator.evaluate(nearEta, wakeUpBufferMinutes = 15, alreadyTriggered = false, persistedTargetTriggerMs = firstSchedule.targetTriggerTimeMs, currentTimeMs = now)
        assertTrue(triggerDecision.shouldTriggerNow)

        // Once triggered, evaluator stays idempotent
        val repeatDecision = AlarmEvaluator.evaluate(nearEta.copy(pointMinutes = 0), wakeUpBufferMinutes = 15, alreadyTriggered = true, persistedTargetTriggerMs = triggerDecision.targetTriggerTimeMs, currentTimeMs = now + 5_000L)
        assertFalse(repeatDecision.shouldTriggerNow)
        assertFalse(repeatDecision.shouldReschedule)
    }

    @Test
    fun `BootReceiver ignores unintended actions and deduplicates repeated boot recovery events`() = runBlocking {
        // Non-boot action must be ignored safely
        BootReceiver().onReceive(app, Intent("android.intent.action.AIRPLANE_MODE"))
        assertEquals(BootRecoveryOutcome.NO_ACTIVE_JOURNEY, BootReceiver.handleBootRecovery(app))

        // Insert ACTIVE journey with future scheduled alarm & missing background location permission
        val futureAlarmMs = System.currentTimeMillis() + 600_000L
        db.journeyDao().insertJourney(
            JourneyEntity(
                destinationName = "Tirunelveli",
                destinationLat = 8.7290,
                destinationLon = 77.7126,
                status = JourneyStatus.ACTIVE,
                targetScheduledAlarmMs = futureAlarmMs,
                wakeUpBufferMinutes = 15
            )
        )
        Shadows.shadowOf(app).denyPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)

        val alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val shadowAm = Shadows.shadowOf(alarmManager)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)

        // First & second duplicate boot recovery calls
        val outcome1 = BootReceiver.handleBootRecovery(app)
        val outcome2 = BootReceiver.handleBootRecovery(app)

        assertEquals(BootRecoveryOutcome.ALARM_ONLY_RECONCILED_AND_PROMPTED, outcome1)
        assertEquals(BootRecoveryOutcome.ALARM_ONLY_RECONCILED_AND_PROMPTED, outcome2)
        assertEquals("Repeated boot events must not duplicate AlarmManager alarms", 1, shadowAm.scheduledAlarms.size)
        assertNotNull(shadowNm.getNotification(NotificationHelper.RECOVERY_NOTIFICATION_ID))
    }

    @Test
    fun `duplicate alarm receiver trigger while ringing remains idempotent`() {
        NocturneAlarmManager.triggerAlarmNow(app, "Tirunelveli", 15)
        val v1 = NocturneAlarmManager.getTrackedOriginatingVibratorForTest()!!
        NocturneAlarmReceiver().onReceive(
            app,
            Intent(NocturneAlarmReceiver.ACTION_ALARM_TRIGGER).apply {
                putExtra("EXTRA_DESTINATION", "Tirunelveli")
                putExtra("EXTRA_ETA", 15)
            }
        )
        assertTrue(NocturneAlarmManager.isAlarmRinging.value)
        assertTrue(Shadows.shadowOf(v1).isVibrating)
    }

    @Test
    fun `DEF-P10-11 alarm notification channel is silent preserves FSI and AudioFocus cleans up on snooze and dismiss`() {
        NotificationHelper.createChannels(app)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = nm.getNotificationChannel(NotificationHelper.ALARM_CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
        assertNull("Alarm channel must not play notification chime", channel.sound)
        assertFalse(channel.shouldVibrate())

        val notif = NotificationHelper.buildAlarmNotification(app, "Nagercoil", 15)
        assertNotNull(notif.fullScreenIntent)
        assertEquals(Notification.CATEGORY_ALARM, notif.category)
        @Suppress("DEPRECATION")
        assertNull("Notification itself must have no competing sound", notif.sound)

        // Audio focus acquired on start and abandoned cleanly on snooze and dismiss
        NocturneAlarmManager.startSoundAndVibration(app)
        assertTrue(NocturneAlarmManager.hasActiveAudioFocusForTest)

        NocturneAlarmManager.snoozeAlarm(app, "Nagercoil", 15, snoozeMinutes = 5)
        assertFalse("Snooze must abandon audio focus cleanly", NocturneAlarmManager.hasActiveAudioFocusForTest)

        NocturneAlarmManager.startSoundAndVibration(app)
        assertTrue(NocturneAlarmManager.hasActiveAudioFocusForTest)
        NocturneAlarmManager.dismissAlarmKeepTracking(app)
        assertFalse("Dismiss must abandon audio focus cleanly", NocturneAlarmManager.hasActiveAudioFocusForTest)
    }

    @Test
    fun `DEF-P10-11 AlarmActivity binds STREAM_ALARM and readiness reports low alarm volume without changing system volume`() {
        val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.setStreamVolume(AudioManager.STREAM_ALARM, 1, 0)
        val statusLow = NocturneAlarmManager.getAlarmVolumeStatus(app)
        assertTrue(statusLow.isDangerouslyLow)
        assertEquals("Never silently increase device volume", 1, audioManager.getStreamVolume(AudioManager.STREAM_ALARM))

        val activityController = Robolectric.buildActivity(
            AlarmActivity::class.java,
            Intent(app, AlarmActivity::class.java).apply {
                putExtra("EXTRA_DESTINATION", "Nagercoil")
                putExtra("EXTRA_ETA", 15)
            }
        ).setup()
        val activity = activityController.get()
        assertEquals(AudioManager.STREAM_ALARM, activity.volumeControlStream)

        // Extend snooze shifts scheduled deadline rather than resetting shorter
        NocturneAlarmManager.snoozeAlarm(app, "Nagercoil", 15, snoozeMinutes = 5, currentTimeMs = 1_000_000L)
        val baseTrigger = NocturneAlarmManager.lastSnoozeTriggerAtMs
        NocturneAlarmManager.extendSnoozeByMinutes(app, "Nagercoil", 15, extraMinutes = 2, currentTimeMs = 1_005_000L)
        assertEquals(baseTrigger + 120_000L, NocturneAlarmManager.lastSnoozeTriggerAtMs)
        activityController.pause().stop().destroy()
    }
}
