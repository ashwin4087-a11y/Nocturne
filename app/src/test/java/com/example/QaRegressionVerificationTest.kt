package com.example

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.data.model.ReadinessItem
import com.example.data.model.ThemePreference
import com.example.data.repository.JourneyRepository
import com.example.data.ticket.TicketImportManager
import com.example.data.ticket.TicketImportResult
import com.example.service.RawLocationFix
import com.example.service.NocturneAlarmManager
import com.example.service.NocturneTrackingService
import com.example.ui.AlarmWakeScreen
import com.example.ui.components.SmartTicketImportSheet
import com.example.ui.screens.ReadinessCheckScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.canContinueStreaming
import com.example.ui.screens.evaluatePlaybackGate
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class QaRegressionVerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `DEF-QA-01 splash streaming gate does not self-terminate when own AudioTrack triggers isMusicActive`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val shadowAudio = Shadows.shadowOf(audioManager)

        audioManager.ringerMode = AudioManager.RINGER_MODE_NORMAL
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 10, 0)

        // External music playing BEFORE splash starts suppresses initial playback
        shadowAudio.setIsMusicActive(true)
        assertFalse(evaluatePlaybackGate(context).allowed)

        // During streaming after NOCTURNE AudioTrack.play() flips isMusicActive=true,
        // canContinueStreaming must still allow completion while respecting ringer/volume
        assertTrue(canContinueStreaming(context))

        audioManager.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        assertFalse(canContinueStreaming(context))

        audioManager.ringerMode = AudioManager.RINGER_MODE_NORMAL
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        assertFalse(canContinueStreaming(context))
    }

    @Test
    fun `DEF-QA-02 TicketImportManager rejects corrupted, empty, oversized files cleanly`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val badPdf = File(context.cacheDir, "bad_header.pdf").apply {
            writeText("NOT_A_PDF_HEADER hello world")
        }
        val badPdfResult = TicketImportManager.extractFromPdfResult(context, Uri.fromFile(badPdf))
        assertTrue(badPdfResult is TicketImportResult.Failure)
        assertTrue((badPdfResult as TicketImportResult.Failure).message.contains("Invalid or corrupted PDF", ignoreCase = true))
        badPdf.delete()

        val emptyImg = File(context.cacheDir, "corrupt_img.png").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val emptyImgResult = TicketImportManager.extractFromImageResult(context, Uri.fromFile(emptyImg))
        assertTrue(emptyImgResult is TicketImportResult.Failure)
        emptyImg.delete()

        assertEquals(1, TicketImportManager.calculateInSampleSize(1200, 1200, 1800))
        assertEquals(2, TicketImportManager.calculateInSampleSize(3200, 2400, 1800))
        assertEquals(4, TicketImportManager.calculateInSampleSize(5000, 4000, 1800))
    }

    @Test
    fun `DEF-QA-04 dismissed snooze is never restored in Room by concurrent GPS fix processing`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = NocturneDatabase.getInstance(context)
        db.journeyDao().clearAllJourneys()
        NocturneAlarmManager.resetForTest(context)
        NocturneAlarmManager.exactAlarmCapabilityForTest = true

        val repo = JourneyRepository(db.journeyDao(), db.observationDao())
        val jId = repo.startNewJourney(
            destinationName = "Madurai Junction",
            destinationLat = 9.9195,
            destinationLon = 78.1118,
            wakeUpBufferMinutes = 15
        )
        val snoozeTarget = System.currentTimeMillis() + 300_000L
        db.journeyDao().updateActiveSnoozeTriggerAtMs(snoozeTarget)

        // Dismiss snooze cleanly before telemetry runs
        NocturneAlarmManager.dismissAlarmKeepTracking(context)
        db.journeyDao().updateActiveSnoozeTriggerAtMs(0L)
        assertEquals(0L, NocturneAlarmManager.lastSnoozeTriggerAtMs)
        assertFalse(NocturneAlarmManager.isSnoozePending)

        val service = Robolectric.buildService(NocturneTrackingService::class.java).create().get()
        service.processLocationFixSequentially(
            fix = RawLocationFix(
                lat = 10.5,
                lon = 78.3,
                speedKmh = 62.0,
                accuracyMeters = 14f,
                timestamp = System.currentTimeMillis()
            ),
            receivedElapsedRealtime = 123_456L
        )

        val reloaded = db.journeyDao().getJourneyById(jId)
        assertEquals(0L, reloaded?.snoozeTriggerAtMs ?: -1L)
        db.journeyDao().clearAllJourneys()
    }

    @Test
    fun `ReadinessCheckScreen separates required, recommended, and ready items`() {
        val items = listOf(
            ReadinessItem("FINE_LOCATION", "Precise Location Permission", "Distance tracking", isReady = false),
            ReadinessItem("EXACT_ALARM", "Exact Alarm Access", "Exact alert timing", isReady = false),
            ReadinessItem("NOTIFICATIONS", "Notification Delivery", "Foreground alert", isReady = true)
        )
        composeRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                ReadinessCheckScreen(
                    readinessItems = items,
                    onRefresh = {},
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithText("REQUIRED FOR TRACKING & ALERTS").assertIsDisplayed()
        composeRule.onNodeWithText("RECOMMENDED WHILE SLEEPING").assertIsDisplayed()
        composeRule.onNodeWithText("READY").assertIsDisplayed()
        composeRule.onNodeWithTag("request_fine_location_button").assertIsDisplayed()
    }

    @Test
    fun `SettingsScreen protects journey history deletion behind confirmation dialog`() {
        var cleared = false
        composeRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                SettingsScreen(
                    currentTheme = ThemePreference.DARK,
                    defaultBufferMinutes = 15,
                    onSelectTheme = {},
                    onSelectDefaultBuffer = {},
                    onClearHistory = { cleared = true },
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithTag("clear_history_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse("Single click must not wipe history without confirmation", cleared)

        composeRule.onNodeWithText("Delete all journey history?").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_clear_history_button").performClick()
        composeRule.waitForIdle()
        assertTrue(cleared)
    }

    @Test
    fun `SmartTicketImportSheet requires explicit confirmation and preserves editable draft review`() {
        var confirmedDest = ""
        composeRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                SmartTicketImportSheet(
                    activeJourney = null,
                    defaultBufferMinutes = 15,
                    onDismiss = {},
                    onConfirmTicket = { dest, _, _, _, _, _, _, _ -> confirmedDest = dest },
                    initialSharedText = "PNR: 452-9182341 Train: 12631 From: Chennai Central To: Tirunelveli Junction Scheduled Arrival: 06:40"
                )
            }
        }

        composeRule.waitForIdle()
        // Shared text opens review draft directly without auto-starting a journey
        assertEquals("", confirmedDest)
        composeRule.onNodeWithTag("ticket_extraction_confidence_status").assertIsDisplayed()
        composeRule.onNodeWithTag("ticket_edit_destination").performTextReplacement("Tirunelveli Junction")
        composeRule.onNodeWithTag("confirm_ticket_import_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("Tirunelveli Junction", confirmedDest)
    }

    @Test
    fun `DEF-QA-05 AlarmWakeScreen displays all three high-contrast alarm action buttons cleanly`() {
        var snoozed = false
        var keepTracking = false
        composeRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                AlarmWakeScreen(
                    destinationName = "Tirunelveli Junction",
                    etaMinutes = 15,
                    onDismissAndEnd = {},
                    onSnooze = { snoozed = true },
                    onKeepTracking = { keepTracking = true }
                )
            }
        }

        composeRule.onNodeWithTag("alarm_dismiss_button").assertIsDisplayed()
        composeRule.onNodeWithTag("alarm_snooze_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("alarm_keep_tracking_button").assertIsDisplayed().performClick()
        assertTrue(snoozed)
        assertTrue(keepTracking)
    }
}
