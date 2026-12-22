package com.example

import android.content.Context
import android.graphics.BitmapFactory
import android.media.AudioManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ConfidenceLevel
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.data.model.ReadinessItem
import com.example.data.model.SimulationScenario
import com.example.service.NotificationHelper
import com.example.ui.screens.ActiveJourneyScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.NocturneSonicSynthesisState
import com.example.ui.screens.NocturneSplashScreen
import com.example.ui.screens.NocturneSplashSession
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.evaluatePlaybackGate
import com.example.ui.theme.MyApplicationTheme
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class P3UiAndBrandAssetTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `approved 1024x1024 brand assets and monochrome notification icon load cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val darkBgBitmap = BitmapFactory.decodeResource(context.resources, R.drawable.nocturne_symbol_dark_background)
        val lightBgBitmap = BitmapFactory.decodeResource(context.resources, R.drawable.nocturne_symbol_light_background)
        val fgBitmap = BitmapFactory.decodeResource(context.resources, R.drawable.ic_launcher_foreground)
        val statBitmap = BitmapFactory.decodeResource(context.resources, R.drawable.ic_stat_nocturne)

        assertNotNull(darkBgBitmap)
        assertNotNull(lightBgBitmap)
        assertNotNull(fgBitmap)
        assertNotNull(statBitmap)

        assertEquals(1024, darkBgBitmap.width)
        assertEquals(1024, darkBgBitmap.height)
        assertEquals(1024, lightBgBitmap.width)
        assertEquals(1024, lightBgBitmap.height)
        assertEquals(1024, fgBitmap.width)
        assertEquals(1024, fgBitmap.height)

        val trackingNotif = NotificationHelper.buildTrackingNotification(
            context = context,
            destinationName = "Tambaram",
            etaMinutes = 25,
            etaRange = "22-28m",
            distanceKm = 18.4,
            statusText = "TRACKING ACTIVE"
        )
        assertEquals(R.drawable.ic_stat_nocturne, trackingNotif.smallIcon.resId)
        assertTrue(trackingNotif.extras.getString("android.title")?.contains("NOCTURNE") == true)
    }

    @Test
    fun `HomeScreen never claims active tracking when location permission is missing`() {
        val activeJourney = JourneyEntity(
            id = 1L,
            destinationName = "Tambaram",
            destinationLat = 12.9249,
            destinationLon = 80.1000,
            wakeUpBufferMinutes = 15,
            status = JourneyStatus.ACTIVE,
            etaMinutesPoint = 35,
            etaMinutesLower = 30,
            etaMinutesUpper = 42,
            confidence = ConfidenceLevel.MEDIUM
        )
        composeRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                HomeScreen(
                    activeJourney = activeJourney,
                    journeyHistory = emptyList(),
                    readinessItems = listOf(
                        ReadinessItem("FINE_LOCATION", "Precise Location", "Needed", isReady = false)
                    ),
                    isTrackingRunning = false,
                    hasLocationPermission = false,
                    isExactAlarmPermitted = true,
                    onNavigateToPlan = {},
                    onNavigateToActive = {},
                    onNavigateToReadiness = {},
                    onNavigateToSettings = {},
                    onEndJourney = {}
                )
            }
        }

        composeRule.onNodeWithTag("nocturne_brand_logo").assertIsDisplayed()
        composeRule.onNodeWithText("Permission missing", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("1 check needed", substring = true).assertIsDisplayed()
    }

    @Test
    fun `UserSettingsRepository defaults wake-up buffer to 15 minutes and emits reactive updates`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("nocturne_settings", Context.MODE_PRIVATE).edit().clear().commit()
        val repo = com.example.data.repository.UserSettingsRepository(context)
        assertEquals(15, repo.getDefaultBufferMinutes())
        assertEquals(15, repo.defaultBufferFlow.value)

        repo.setDefaultBufferMinutes(30)
        assertEquals(30, repo.getDefaultBufferMinutes())
        assertEquals(30, repo.defaultBufferFlow.value)
    }

    @Test
    fun `ActiveJourneyScreen renders brand header and keeps simulator collapsed by default`() {
        val journey = JourneyEntity(
            id = 2L,
            destinationName = "Madurai Junction",
            destinationLat = 9.9195,
            destinationLon = 78.1118,
            wakeUpBufferMinutes = 15,
            status = JourneyStatus.ACTIVE,
            etaMinutesPoint = 48,
            etaMinutesLower = 42,
            etaMinutesUpper = 56,
            lastFixTimestamp = System.currentTimeMillis() - 5_000L,
            lastKnownSpeedKmh = 64.0,
            lastKnownAccuracyMeters = 12f,
            remainingDistanceKm = 52.0,
            straightLineDistanceKm = 44.0
        )
        composeRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                ActiveJourneyScreen(
                    journey = journey,
                    currentScenario = SimulationScenario.REAL_GPS,
                    onBack = {},
                    onEndJourney = {},
                    onSelectScenario = {},
                    onTriggerTestAlarm = {}
                )
            }
        }

        composeRule.onNodeWithTag("nocturne_brand_logo").assertIsDisplayed()
        composeRule.onNodeWithTag("test_alarm_button").assertDoesNotExist()
    }

    @Test
    fun `SettingsScreen hosts diagnostics simulator and test alarm trigger`() {
        var triggeredAlarm = false
        var selectedScenario: SimulationScenario? = null
        composeRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                com.example.ui.screens.SettingsScreen(
                    currentTheme = com.example.data.model.ThemePreference.DARK,
                    defaultBufferMinutes = 15,
                    onSelectTheme = {},
                    onSelectDefaultBuffer = {},
                    onClearHistory = {},
                    onBack = {},
                    currentScenario = SimulationScenario.REAL_GPS,
                    onSelectScenario = { selectedScenario = it },
                    onTriggerTestAlarm = { triggeredAlarm = true }
                )
            }
        }

        composeRule.onNodeWithTag("test_alarm_button").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_diagnostics_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Steady cruise (65 km/h)").performScrollTo().performClick()
        composeRule.onNodeWithTag("test_alarm_button").performScrollTo().assertIsDisplayed().performClick()

        assertEquals(SimulationScenario.STEADY_CRUISE, selectedScenario)
        assertTrue(triggeredAlarm)
    }

    @Test
    fun `OnboardingScreen renders single official header logo`() {
        composeRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                OnboardingScreen(onContinue = {})
            }
        }
        composeRule.onNodeWithTag("nocturne_brand_logo").assertIsDisplayed()
    }

    @Test
    fun `NocturneSplashScreen completes 3_7s cold timeline once and bypasses warm launch`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("nocturne_settings", Context.MODE_PRIVATE).edit().clear().commit()
        NocturneSplashSession.resetForTesting()

        var completions = 0
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            NocturneSplashScreen(
                darkLogoRes = R.drawable.nocturne_symbol_dark,
                lightLogoRes = R.drawable.nocturne_symbol_light,
                onSplashCompleted = { completions++ },
                isDarkTheme = true,
                soundEnabled = false,
                isWarmLaunch = false,
            )
        }

        composeRule.mainClock.advanceTimeBy(3500L)
        composeRule.waitForIdle()
        assertEquals(0, completions)
        composeRule.onNodeWithContentDescription("NOCTURNE logo").assertExists()

        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        assertEquals(1, completions)
    }

    @Test
    fun `NocturneSplashScreen bypasses immediately on warm launch`() {
        NocturneSplashSession.resetForTesting()

        var warmCompletions = 0
        composeRule.setContent {
            NocturneSplashScreen(
                darkLogoRes = R.drawable.nocturne_symbol_dark,
                lightLogoRes = R.drawable.nocturne_symbol_light,
                onSplashCompleted = { warmCompletions++ },
                isDarkTheme = false,
                soundEnabled = false,
                isWarmLaunch = true,
            )
        }
        composeRule.waitForIdle()
        assertEquals(1, warmCompletions)
    }

    @Test
    fun `NocturneSplashScreen completes calmly in 700ms under reduced motion`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        NocturneSplashSession.resetForTesting()
        context.getSharedPreferences("nocturne_settings", Context.MODE_PRIVATE)
            .edit().putBoolean("reduce_motion", true).commit()

        var reducedCompletions = 0
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            NocturneSplashScreen(
                darkLogoRes = R.drawable.nocturne_symbol_dark,
                lightLogoRes = R.drawable.nocturne_symbol_light,
                onSplashCompleted = { reducedCompletions++ },
                isDarkTheme = false,
                soundEnabled = true,
                isWarmLaunch = false,
            )
        }
        composeRule.mainClock.advanceTimeBy(750L)
        composeRule.waitForIdle()
        assertEquals(1, reducedCompletions)

        context.getSharedPreferences("nocturne_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun `NocturneSplash audio synthesizer produces audible unclipped PCM and honors silent mode`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.ringerMode = AudioManager.RINGER_MODE_SILENT
        val silentGate = evaluatePlaybackGate(context)
        assertEquals(false, silentGate.allowed)

        // Verify full 3.70s synthesized stereo PCM is audible and non-clipping across all scenes
        val totalFrames = (44100 * 3.70).toInt()
        val chunkFrames = 1024
        val buf = ShortArray(chunkFrames * 2)
        val synth = NocturneSonicSynthesisState()
        var maxSample = 0
        var nonZero = 0
        var cursor = 0
        while (cursor < totalFrames) {
            val count = minOf(chunkFrames, totalFrames - cursor)
            synth.renderChunk(cursor, count, buf)
            for (idx in 0 until count * 2) {
                val amp = abs(buf[idx].toInt())
                if (amp > 0) nonZero++
                if (amp > maxSample) maxSample = amp
            }
            cursor += count
        }
        assertTrue("Expected non-zero PCM signal", nonZero > totalFrames)
        assertTrue("Expected audible peak > 4000, got $maxSample", maxSample > 4000)
        assertTrue("Expected unclipped PCM <= Short.MAX_VALUE", maxSample <= Short.MAX_VALUE.toInt())
    }

    @Test
    fun `bundled local fonts and redesigned HomeScreen editorial composition render cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(context.resources.getResourceTypeName(R.font.bricolage_grotesque_extrabold) == "font")
        assertTrue(context.resources.getResourceTypeName(R.font.inter_regular) == "font")

        val history = listOf(
            JourneyEntity(
                id = 10L,
                destinationName = "Tirunelveli Junction (TEN)",
                destinationLat = 8.729,
                destinationLon = 77.7126,
                wakeUpBufferMinutes = 20,
                status = JourneyStatus.COMPLETED,
                transportMode = "TRAIN"
            )
        )
        composeRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                HomeScreen(
                    activeJourney = null,
                    journeyHistory = history,
                    onNavigateToPlan = {},
                    onNavigateToActive = {},
                    onNavigateToReadiness = {},
                    onNavigateToSettings = {},
                    onEndJourney = {},
                    onConfirmImportedTicket = { _, _, _, _, _, _, _, _ -> }
                )
            }
        }

        composeRule.onNodeWithTag("nocturne_brand_logo").assertIsDisplayed()
        composeRule.onNodeWithText("Someone ought to know when you get there.").assertIsDisplayed()
        composeRule.onNodeWithTag("plan_journey_button").assertIsDisplayed()
        composeRule.onNodeWithTag("home_ticket_fab").assertIsDisplayed()
        composeRule.onNodeWithText("RECENT JOURNEYS").assertIsDisplayed()
        composeRule.onNodeWithText("Tirunelveli Junction (TEN)").assertIsDisplayed()
    }

    @Test
    fun `ActiveJourneyScreen expands telemetry sheet without diagnostic simulator clutter`() {
        val journey = JourneyEntity(
            id = 21L,
            destinationName = "Kilambakkam Bus Terminus",
            destinationLat = 12.8723,
            destinationLon = 80.0815,
            wakeUpBufferMinutes = 20,
            status = JourneyStatus.ACTIVE,
            etaMinutesPoint = 38,
            etaMinutesLower = 32,
            etaMinutesUpper = 46,
            lastFixTimestamp = System.currentTimeMillis() - 4_000L,
            lastKnownLat = 12.90,
            lastKnownLon = 80.09,
            lastKnownSpeedKmh = 54.0,
            lastKnownAccuracyMeters = 12f,
            remainingDistanceKm = 24.6,
            confidence = ConfidenceLevel.MEDIUM,
            originName = "Tambaram"
        )
        composeRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                ActiveJourneyScreen(
                    journey = journey,
                    currentScenario = SimulationScenario.REAL_GPS,
                    onBack = {},
                    onEndJourney = {}
                )
            }
        }

        composeRule.onNodeWithText("38 min", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("eta_sheet_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("terminate_journey_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("test_alarm_button").assertDoesNotExist()
    }

    @Test
    fun `HomeScreen links Pre-Flight Readiness instrument icon and card across pending and ready states`() {
        val allReady = listOf(
            ReadinessItem("FINE_LOCATION", "Precise Location", "Ready", isReady = true),
            ReadinessItem("NOTIFICATIONS", "Notification Delivery", "Ready", isReady = true),
            ReadinessItem("OFFLINE_ROUTE_CACHE", "Offline Route", "Ready", isReady = true, isOptional = true)
        )
        composeRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                HomeScreen(
                    activeJourney = null,
                    journeyHistory = emptyList(),
                    readinessItems = allReady,
                    onNavigateToPlan = {},
                    onNavigateToActive = {},
                    onNavigateToReadiness = {},
                    onNavigateToSettings = {},
                    onEndJourney = {}
                )
            }
        }

        composeRule.onNodeWithContentDescription("Pre-Flight Readiness Checklist").assertIsDisplayed()
        composeRule.onNodeWithTag("readiness_check_button").assertIsDisplayed()
        composeRule.onNodeWithTag("home_readiness_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Pre-flight systems ready").assertIsDisplayed()
        composeRule.onNodeWithText("Inspect →").assertIsDisplayed()
    }

    @Test
    fun `AlarmWakeScreen renders calm arrival dial without noisy seconds readout while ringing`() {
        composeRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                com.example.ui.AlarmWakeScreen(
                    destinationName = "Tirunelveli Junction",
                    etaMinutes = 14,
                    distanceKm = 9.2,
                    originName = "Tambaram",
                    onDismissAndEnd = {},
                    onKeepTracking = {}
                )
            }
        }

        composeRule.onNodeWithText("Approaching destination").assertIsDisplayed()
        composeRule.onNodeWithText("14").assertIsDisplayed()
        composeRule.onNodeWithText("9.2 km · ~", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("alarm_slide_to_complete").assertIsDisplayed()
    }
}
