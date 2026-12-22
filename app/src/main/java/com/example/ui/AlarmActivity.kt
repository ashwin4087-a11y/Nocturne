package com.example.ui

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.key
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.NocturneApplication
import com.example.data.model.ConfidenceLevel
import com.example.data.model.ThemePreference
import com.example.data.repository.ActiveRouteHolder
import com.example.receiver.NocturneAlarmReceiver
import com.example.service.NocturneAlarmManager
import com.example.service.NocturneTrackingService
import com.example.service.NotificationHelper
import com.example.ui.components.AlarmScreenState
import com.example.ui.components.ApproachRadarDial
import com.example.ui.components.NocturneButton
import com.example.ui.components.NocturneHairlineDivider
import com.example.ui.components.SlideToCompleteBar
import com.example.ui.components.TrackHorizonBeam
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.NocturneTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AlarmActivity : ComponentActivity() {

    private var remainOpenOnSilence by mutableStateOf(false)
    private var alarmTriggerNonce by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        volumeControlStream = AudioManager.STREAM_ALARM

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            try {
                keyguardManager?.requestDismissKeyguard(
                    this,
                    object : KeyguardManager.KeyguardDismissCallback() {}
                )
            } catch (_: Exception) {}
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }

        if (intent?.action == NocturneAlarmReceiver.ACTION_DISMISS_ALARM || intent?.action == "ACTION_DISMISS_ALARM") {
            NocturneAlarmManager.dismissAlarmKeepTracking(this)
            finish()
            return
        }

        val initialDestination = intent.getStringExtra("EXTRA_DESTINATION") ?: "Your Destination"
        val initialEta = intent.getIntExtra("EXTRA_ETA", 15).coerceAtLeast(0)
        val app = application as? NocturneApplication
        val settingsRepo = app?.userSettingsRepository

        lifecycleScope.launch {
            var observedRinging = false
            NocturneAlarmManager.isAlarmRinging.collect { ringing ->
                if (ringing) {
                    observedRinging = true
                } else if (observedRinging && !remainOpenOnSilence) {
                    finish()
                }
            }
        }

        setContent {
            val themePref = settingsRepo?.themeFlow?.collectAsState()?.value ?: ThemePreference.SYSTEM
            val systemDark = isSystemInDarkTheme()
            val defaultDark = when (themePref) {
                ThemePreference.SYSTEM -> systemDark
                ThemePreference.LIGHT -> false
                ThemePreference.DARK -> true
            }
            var localDarkOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
            val effectiveDark = localDarkOverride ?: defaultDark

            val activeJourney by (app?.journeyRepository?.activeJourneyFlow?.collectAsState(initial = null)
                ?: remember { mutableStateOf(null) })

            val liveDestination = activeJourney?.destinationName ?: initialDestination
            val liveEta = activeJourney?.etaMinutesPoint?.takeIf { it >= 0 } ?: initialEta
            val liveDistanceKm = activeJourney?.remainingDistanceKm?.takeIf { it > 0.0 }
            val liveOrigin = activeJourney?.originName
            val liveMode = activeJourney?.transportMode ?: "BUS"
            val liveUncertaintyNote = when {
                activeJourney?.gpsStale == true -> "GPS signal delayed · Estimate widened conservatively"
                activeJourney?.confidence == ConfidenceLevel.LOW ||
                    activeJourney?.confidence == ConfidenceLevel.UNRELIABLE ->
                    activeJourney?.anomalyDetail ?: "Low ETA confidence · Collecting telemetry"
                else -> null
            }

            MyApplicationTheme(darkTheme = effectiveDark) {
                key(alarmTriggerNonce) {
                    AlarmWakeScreen(
                        destinationName = liveDestination,
                        etaMinutes = liveEta,
                        distanceKm = liveDistanceKm,
                        originName = liveOrigin,
                        transportMode = liveMode,
                        etaUncertaintyNote = liveUncertaintyNote,
                        reduceMotion = settingsRepo?.isReduceMotionEnabled() == true,
                        onToggleTheme = { localDarkOverride = !effectiveDark },
                        onDismissAndEnd = { dismissAlarmAndEndJourney() },
                        onSnooze = { snoozeAlarm(liveDestination, liveEta, NocturneAlarmManager.DEFAULT_SNOOZE_MINUTES) },
                        onExtendSnooze = { extra -> extendSnooze(liveDestination, liveEta, extra) },
                        onKeepTracking = { keepTrackingAndSilence() }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == NocturneAlarmReceiver.ACTION_DISMISS_ALARM || intent.action == "ACTION_DISMISS_ALARM") {
            remainOpenOnSilence = false
            NocturneAlarmManager.dismissAlarmKeepTracking(this)
            finish()
        } else {
            remainOpenOnSilence = false
            alarmTriggerNonce++
        }
    }

    private fun snoozeAlarm(destinationName: String, etaMinutes: Int, snoozeMinutes: Int = 5) {
        remainOpenOnSilence = true
        NocturneAlarmManager.snoozeAlarm(this, destinationName, etaMinutes, snoozeMinutes)
    }

    private fun extendSnooze(destinationName: String, etaMinutes: Int, extraMinutes: Int) {
        remainOpenOnSilence = true
        NocturneAlarmManager.extendSnoozeByMinutes(this, destinationName, etaMinutes, extraMinutes)
    }

    private fun dismissAlarmAndEndJourney() {
        remainOpenOnSilence = false
        NocturneAlarmManager.cancelAlarm(applicationContext)
        NotificationHelper.cancelAllJourneyNotifications(applicationContext)
        ActiveRouteHolder.clear()

        val app = application as? NocturneApplication
        if (app != null) {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    val active = app.journeyRepository.getActiveJourneyDirect()
                    if (active != null) {
                        app.journeyRepository.endJourney(active.id, completed = true)
                    } else {
                        app.journeyRepository.endAllActiveJourneys(completed = true)
                    }
                }
                stopTrackingServiceSafely()
                navigateToMainAndFinish()
            }
        } else {
            stopTrackingServiceSafely()
            navigateToMainAndFinish()
        }
    }

    private fun stopTrackingServiceSafely() {
        try {
            val stopIntent = Intent(this, NocturneTrackingService::class.java).apply {
                action = NocturneTrackingService.ACTION_STOP_TRACKING
            }
            startService(stopIntent)
        } catch (_: Exception) {
            try {
                stopService(Intent(this, NocturneTrackingService::class.java))
            } catch (_: Exception) {}
        }
    }

    private fun navigateToMainAndFinish() {
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_NAVIGATE_HOME, true)
        }
        startActivity(mainIntent)
        finish()
    }

    private fun keepTrackingAndSilence() {
        remainOpenOnSilence = false
        NocturneAlarmManager.dismissAlarmKeepTracking(this)
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        startActivity(mainIntent)
        finish()
    }
}

@Composable
fun AlarmWakeScreen(
    destinationName: String,
    etaMinutes: Int,
    onDismissAndEnd: () -> Unit,
    onSnooze: () -> Unit = {},
    onKeepTracking: () -> Unit,
    distanceKm: Double? = null,
    originName: String? = null,
    transportMode: String = "BUS",
    etaUncertaintyNote: String? = null,
    initialAlertState: AlarmScreenState = AlarmScreenState.RINGING,
    initialSnoozeSecondsLeft: Int = 300,
    reduceMotion: Boolean = false,
    onExtendSnooze: ((Int) -> Unit)? = null,
    onRearmAlert: (() -> Unit)? = null,
    onToggleTheme: (() -> Unit)? = null
) {
    val colors = NocturneTheme.colors
    var alertStateName by rememberSaveable(initialAlertState) { mutableStateOf(initialAlertState.name) }
    val alertState = runCatching { AlarmScreenState.valueOf(alertStateName) }.getOrDefault(AlarmScreenState.RINGING)
    var snoozeSecondsLeft by rememberSaveable(initialSnoozeSecondsLeft) { mutableIntStateOf(initialSnoozeSecondsLeft) }
    var etaSeconds by rememberSaveable { mutableIntStateOf(0) }

    // Synchronized countdown clock for live readability while visible
    LaunchedEffect(alertState) {
        if (alertState == AlarmScreenState.COMPLETED) return@LaunchedEffect
        while (true) {
            delay(1000L)
            if (alertState == AlarmScreenState.SNOOZED && snoozeSecondsLeft > 0) {
                snoozeSecondsLeft -= 1
            }
            etaSeconds = if (etaSeconds > 0) etaSeconds - 1 else 59
        }
    }

    val isUrgent = etaMinutes <= 4 && alertState == AlarmScreenState.RINGING
    val lineColor = when {
        alertState == AlarmScreenState.COMPLETED -> colors.ok
        isUrgent -> colors.danger
        transportMode.equals("TRAIN", ignoreCase = true) -> colors.accent
        else -> colors.warn
    }

    val horizonGlow = when (alertState) {
        AlarmScreenState.COMPLETED -> colors.ok.copy(alpha = 0.16f)
        AlarmScreenState.TRACKING -> Color(0xFF38BDF8).copy(alpha = 0.14f)
        AlarmScreenState.SNOOZED -> Color(0xFF818CF8).copy(alpha = 0.14f)
        AlarmScreenState.RINGING -> if (isUrgent) colors.danger.copy(alpha = 0.22f) else colors.warn.copy(alpha = 0.16f)
    }

    val statusKicker = when (alertState) {
        AlarmScreenState.COMPLETED -> "Destination reached"
        AlarmScreenState.TRACKING -> "Awake · Tracking arrival"
        AlarmScreenState.SNOOZED -> "Snoozed · Re-alert scheduled"
        AlarmScreenState.RINGING -> if (isUrgent) "Final approach · Prepare to exit" else "Approaching destination"
    }

    val kickerColor = when (alertState) {
        AlarmScreenState.COMPLETED -> colors.okText
        AlarmScreenState.TRACKING -> colors.accent
        AlarmScreenState.SNOOZED -> if (colors.isDark) Color(0xFFA5B4FC) else Color(0xFF4F46E5)
        AlarmScreenState.RINGING -> if (isUrgent) colors.dangerText else colors.warnText
    }

    val progressFraction = ((25f - etaMinutes.coerceIn(0, 25)) / 25f).coerceIn(0.15f, 0.96f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg)
    ) {
        // Subtle atmospheric horizon tint
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(horizonGlow, Color.Transparent)
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top Context Bar + Destination Identity
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = NocturneTheme.spacing.screenMargin, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .width(4.dp)
                                .height(16.dp)
                                .clip(CircleShape)
                                .background(lineColor)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (transportMode.equals("TRAIN", ignoreCase = true)) {
                                "RAIL CORRIDOR"
                            } else {
                                "TRANSIT WAKE"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.muted
                        )
                    }

                    if (onToggleTheme != null) {
                        IconButton(
                            onClick = onToggleTheme,
                            modifier = Modifier.size(NocturneTheme.sizes.minTouchTarget)
                        ) {
                            Icon(
                                imageVector = if (colors.isDark) Icons.Default.LightMode else Icons.Default.DarkMode,
                                contentDescription = if (colors.isDark) "Switch to daylight mode" else "Switch to night mode",
                                tint = colors.muted
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = statusKicker,
                    style = MaterialTheme.typography.labelLarge,
                    color = kickerColor,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("alarm_status_kicker")
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = destinationName,
                    style = MaterialTheme.typography.headlineLarge,
                    color = colors.ink,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                if (!etaUncertaintyNote.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = etaUncertaintyNote,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.warnText,
                        textAlign = TextAlign.Center
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                ApproachRadarDial(
                    etaMinutes = etaMinutes,
                    etaSeconds = etaSeconds,
                    distanceKm = distanceKm,
                    alertState = alertState,
                    snoozeSecondsLeft = snoozeSecondsLeft,
                    reduceMotion = reduceMotion,
                    isUrgent = isUrgent
                )

                Spacer(modifier = Modifier.height(24.dp))
                NocturneHairlineDivider()
                Spacer(modifier = Modifier.height(14.dp))

                TrackHorizonBeam(
                    originLabel = originName,
                    destinationLabel = destinationName,
                    progressFraction = progressFraction,
                    alertState = alertState,
                    isUrgent = isUrgent
                )
            }

            // Bottom Thumb-Zone Action Deck covering all 4 states
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface)
                    .padding(horizontal = NocturneTheme.spacing.screenMargin, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (alertState) {
                    AlarmScreenState.RINGING -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            NocturneButton(
                                text = "I'm Awake",
                                onClick = {
                                    alertStateName = AlarmScreenState.TRACKING.name
                                    onKeepTracking()
                                },
                                icon = Icons.Default.Visibility,
                                minHeight = 48.dp,
                                testTag = "alarm_keep_tracking_button",
                                modifier = Modifier.weight(1f)
                            )
                            NocturneButton(
                                text = "Snooze 5 min",
                                onClick = {
                                    snoozeSecondsLeft = 300
                                    alertStateName = AlarmScreenState.SNOOZED.name
                                    onSnooze()
                                },
                                isSecondary = true,
                                icon = Icons.Default.Schedule,
                                minHeight = 48.dp,
                                testTag = "alarm_snooze_button",
                                modifier = Modifier.weight(1f)
                            )
                        }

                        SlideToCompleteBar(
                            onComplete = {
                                alertStateName = AlarmScreenState.COMPLETED.name
                                onDismissAndEnd()
                            },
                            isUrgent = isUrgent
                        )

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                                .clickable(role = Role.Button) {
                                    alertStateName = AlarmScreenState.COMPLETED.name
                                    onDismissAndEnd()
                                }
                                .testTag("alarm_dismiss_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Confirm arrival & complete journey",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.dangerText
                            )
                        }
                    }

                    AlarmScreenState.SNOOZED -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            NocturneButton(
                                text = "Add 2 min",
                                onClick = {
                                    snoozeSecondsLeft += 120
                                    onExtendSnooze?.invoke(2)
                                },
                                isSecondary = true,
                                icon = Icons.Default.Add,
                                minHeight = 48.dp,
                                testTag = "alarm_extend_snooze_button",
                                modifier = Modifier.weight(1f)
                            )
                            NocturneButton(
                                text = "I'm Awake",
                                onClick = {
                                    alertStateName = AlarmScreenState.TRACKING.name
                                    onKeepTracking()
                                },
                                icon = Icons.Default.Visibility,
                                minHeight = 48.dp,
                                testTag = "alarm_keep_tracking_button",
                                modifier = Modifier.weight(1f)
                            )
                        }

                        SlideToCompleteBar(
                            onComplete = {
                                alertStateName = AlarmScreenState.COMPLETED.name
                                onDismissAndEnd()
                            }
                        )

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable(role = Role.Button) {
                                    alertStateName = AlarmScreenState.COMPLETED.name
                                    onDismissAndEnd()
                                }
                                .testTag("alarm_dismiss_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Confirm arrival & complete journey",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.dangerText
                            )
                        }
                    }

                    AlarmScreenState.TRACKING -> {
                        NocturneButton(
                            text = "Re-arm Wake Alert",
                            onClick = {
                                alertStateName = AlarmScreenState.RINGING.name
                                onRearmAlert?.invoke()
                            },
                            isSecondary = true,
                            icon = Icons.Default.NotificationsActive,
                            minHeight = 48.dp,
                            testTag = "alarm_rearm_button",
                            modifier = Modifier.fillMaxWidth()
                        )

                        SlideToCompleteBar(
                            onComplete = {
                                alertStateName = AlarmScreenState.COMPLETED.name
                                onDismissAndEnd()
                            },
                            label = "Slide to complete journey"
                        )

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable(role = Role.Button) {
                                    alertStateName = AlarmScreenState.COMPLETED.name
                                    onDismissAndEnd()
                                }
                                .testTag("alarm_dismiss_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Confirm arrival & complete journey",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.dangerText
                            )
                        }
                    }

                    AlarmScreenState.COMPLETED -> {
                        NocturneButton(
                            text = "Journey Completed · Return Home",
                            onClick = onDismissAndEnd,
                            icon = Icons.Default.Check,
                            minHeight = 52.dp,
                            testTag = "alarm_completed_return_button",
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

