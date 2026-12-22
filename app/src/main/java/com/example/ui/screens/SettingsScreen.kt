package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.model.ReadinessItem
import com.example.data.model.SimulationScenario
import com.example.data.model.ThemePreference
import com.example.ui.components.ActionRow
import com.example.ui.components.NocturneBrandLogo
import com.example.ui.components.NocturneButton
import com.example.ui.components.NocturneHairlineDivider
import com.example.ui.components.NocturneScreenScaffoldBackground
import com.example.ui.components.NocturneScreenTopBar
import com.example.ui.components.SectionHeader
import com.example.ui.components.nocturneEditorialContentPadding
import com.example.ui.theme.NocturneNumericTypography
import com.example.ui.theme.NocturneTheme

@Composable
fun SettingsScreen(
    currentTheme: ThemePreference,
    defaultBufferMinutes: Int,
    onSelectTheme: (ThemePreference) -> Unit,
    onSelectDefaultBuffer: (Int) -> Unit,
    onClearHistory: () -> Unit,
    onBack: () -> Unit,
    readinessItems: List<ReadinessItem> = emptyList(),
    isExactAlarmPermitted: Boolean = true,
    onRefreshPermissions: () -> Unit = {},
    onNavigateToReadiness: () -> Unit = {},
    currentScenario: SimulationScenario = SimulationScenario.REAL_GPS,
    onSelectScenario: (SimulationScenario) -> Unit = {},
    onTriggerTestAlarm: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = NocturneTheme.colors
    val spacing = NocturneTheme.spacing
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val bufferOptions = com.example.data.repository.UserSettingsRepository.SUPPORTED_WAKE_UP_BUFFERS

    var showDiagnostics by remember { mutableStateOf(false) }
    var showClearHistoryDialog by remember { mutableStateOf(false) }

    // Reflect OS permission updates cleanly when returning from Android Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val fineReady = readinessItems.firstOrNull { it.key == "FINE_LOCATION" }?.isReady
    val bgReady = readinessItems.firstOrNull { it.key == "BG_LOCATION" }?.isReady

    NocturneScreenScaffoldBackground(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
        ) {
            NocturneScreenTopBar(
                title = "Settings",
                onBack = onBack,
                backTestTag = "settings_back_button"
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        nocturneEditorialContentPadding(
                            horizontal = spacing.screenMargin,
                            top = 8.dp,
                            bottom = 24.dp,
                            includeNavBarInset = false
                        )
                    )
            ) {
                // 1. Journey Preferences: Appearance + Default Wake-Up Buffer
                SectionHeader(title = "Journey preferences")
                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "Appearance",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.ink
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Match Android system theme or fix Light / Dark appearance.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.muted
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val themes = listOf(
                            ThemePreference.SYSTEM to "System",
                            ThemePreference.LIGHT to "Light",
                            ThemePreference.DARK to "Dark"
                        )
                        themes.forEach { (pref, label) ->
                            val isSelected = currentTheme == pref
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = NocturneTheme.sizes.minTouchTarget)
                                    .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                                    .background(if (isSelected) colors.primaryActionBg else colors.surfaceSubtle)
                                    .semantics { selected = isSelected }
                                    .clickable(role = Role.RadioButton) { onSelectTheme(pref) }
                                    .testTag("settings_theme_${pref.name.lowercase()}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (isSelected) colors.primaryActionFg else colors.ink
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom
                    ) {
                        Text(
                            text = "Default wake-up buffer",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.ink
                        )
                        Text(
                            text = "${defaultBufferMinutes}m prior",
                            style = NocturneNumericTypography.metricCaption.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.warnText
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Pre-selected for new trips and imported tickets (default: 15 minutes).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.muted
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        bufferOptions.forEach { buf ->
                            val isSelected = buf == defaultBufferMinutes
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = NocturneTheme.sizes.minTouchTarget)
                                    .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                                    .background(if (isSelected) colors.primaryActionBg else colors.surfaceSubtle)
                                    .semantics { selected = isSelected }
                                    .clickable(role = Role.RadioButton) { onSelectDefaultBuffer(buf) }
                                    .testTag("settings_buffer_${buf}m"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${buf}m",
                                    style = NocturneNumericTypography.metricCaption.copy(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = if (isSelected) colors.primaryActionFg else colors.ink
                                )
                            }
                        }
                    }

                Spacer(modifier = Modifier.height(22.dp))
                NocturneHairlineDivider()
                Spacer(modifier = Modifier.height(18.dp))

                // 2. Permissions & Alarm Delivery Status (updates live on ON_RESUME)
                SectionHeader(title = "Permissions & alarm timing")
                    Spacer(modifier = Modifier.height(6.dp))

                    val locationSummary = when {
                        fineReady == true && bgReady == true -> "Precise & background GPS enabled"
                        fineReady == true -> "Precise GPS while app active"
                        fineReady == false -> "Precise location needed"
                        else -> "Tap to inspect Android permissions"
                    }
                    ActionRow(
                        title = "Location & device readiness",
                        subtitle = locationSummary,
                        onClick = onNavigateToReadiness,
                        modifier = Modifier.testTag("settings_location_permissions_row"),
                        trailing = {
                            StatusDotText(
                                text = if (fineReady == true) "Ready" else "Review",
                                isPositive = fineReady == true
                            )
                        }
                    )

                    val alarmSubtitle = if (isExactAlarmPermitted) {
                        "Exact AlarmManager wake-up and snooze timing enabled"
                    } else {
                        "Restricted by Android — using inexact setAndAllowWhileIdle() fallback"
                    }
                    ActionRow(
                        title = "Exact alarms (Alarms & reminders)",
                        subtitle = alarmSubtitle,
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                val exactIntent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                    data = Uri.fromParts("package", context.packageName, null)
                                }
                                val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.fromParts("package", context.packageName, null)
                                }
                                try {
                                    context.startActivity(exactIntent)
                                } catch (_: Exception) {
                                    context.startActivity(fallback)
                                }
                            } else {
                                onNavigateToReadiness()
                            }
                        },
                        showBottomDivider = false,
                        modifier = Modifier.testTag("settings_exact_alarm_row"),
                        trailing = {
                            StatusDotText(
                                text = if (isExactAlarmPermitted) "Exact" else "Inexact",
                                isPositive = isExactAlarmPermitted
                            )
                        }
                    )

                Spacer(modifier = Modifier.height(14.dp))
                NocturneHairlineDivider()
                Spacer(modifier = Modifier.height(18.dp))

                // 3. Data Locality & Confirmation-Protected History Deletion
                SectionHeader(title = "Data locality & privacy")
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "All GPS observations, journeys, cached searches, and ETA estimates stay strictly on your device in local Room storage. Nothing is uploaded.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.muted
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    NocturneButton(
                        text = "Delete all journey history",
                        onClick = { showClearHistoryDialog = true },
                        isSoftDanger = true,
                        minHeight = 48.dp,
                        testTag = "clear_history_button",
                        modifier = Modifier.fillMaxWidth()
                    )

                Spacer(modifier = Modifier.height(22.dp))
                NocturneHairlineDivider()
                Spacer(modifier = Modifier.height(18.dp))

                // 4. App Information & Honest Limitations
                SectionHeader(title = "Honest reliability & about")
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LimitationLine("NOCTURNE is an assistive transit companion, not a safety or arrival guarantee.")
                        LimitationLine("GPS tracking and local wake-up alarms never require mobile data or a backend server.")
                        LimitationLine("OSRM road corridors estimate intercity highway routes; actual bus operator stops and detours may vary.")
                        LimitationLine("Railway monitoring activates only when verified OpenStreetMap track geometry is established.")
                    }

                    Spacer(modifier = Modifier.height(18.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        NocturneBrandLogo(
                            size = 38.dp,
                            onDarkSurface = colors.isDark,
                            hasBackgroundPadding = false,
                            contentDescription = "NOCTURNE Official Symbol"
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Nocturne v1.0",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.ink
                            )
                            Text(
                                text = "Someone ought to know when you get there.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.muted
                            )
                        }
                    }

                Spacer(modifier = Modifier.height(22.dp))
                NocturneHairlineDivider()
                Spacer(modifier = Modifier.height(14.dp))

                // 5. Clearly Separated Advanced Section: Diagnostics & Field Simulator
                SectionHeader(
                        title = "Advanced",
                        trailing = "Field verification"
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = NocturneTheme.sizes.minTouchTarget)
                            .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                            .clickable(role = Role.Button) { showDiagnostics = !showDiagnostics }
                            .padding(vertical = 8.dp)
                            .testTag("settings_diagnostics_toggle"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Diagnostics & field simulator",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.ink
                            )
                            Text(
                                text = "Simulate movement profiles or trigger a test wake-up alarm.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.muted
                            )
                        }
                        Icon(
                            imageVector = if (showDiagnostics) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (showDiagnostics) "Hide diagnostics" else "Show diagnostics",
                            tint = colors.muted
                        )
                    }

                    AnimatedVisibility(visible = showDiagnostics) {
                        val scenarios = listOf(
                            SimulationScenario.REAL_GPS to "Real hardware GPS",
                            SimulationScenario.STEADY_CRUISE to "Steady cruise (65 km/h)",
                            SimulationScenario.EXTENDED_REST_STOP to "Extended stop (0 km/h)",
                            SimulationScenario.EARLY_FAST_RUN to "Early fast run (105 km/h)",
                            SimulationScenario.OFF_ROUTE_DIVERSION to "Route diversion",
                            SimulationScenario.GPS_TUNNEL_BLACKOUT to "GPS signal blackout"
                        )
                        Column(
                            modifier = Modifier.padding(top = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            scenarios.forEach { (scen, label) ->
                                val isSelected = currentScenario == scen
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = NocturneTheme.sizes.minTouchTarget)
                                        .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                                        .background(if (isSelected) colors.primaryActionBg else colors.surfaceSubtle)
                                        .semantics { selected = isSelected }
                                        .clickable(role = Role.RadioButton) { onSelectScenario(scen) }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    Text(
                                        text = if (isSelected) "• $label" else label,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                        ),
                                        color = if (isSelected) colors.primaryActionFg else colors.ink
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            NocturneButton(
                                text = "Fire test wake-up alarm",
                                onClick = onTriggerTestAlarm,
                                isSecondary = true,
                                icon = Icons.Default.NotificationsActive,
                                minHeight = 48.dp,
                                testTag = "test_alarm_button",
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
            }
        }
    }

    // Confirmation Dialog Protecting Destructive History Deletion
    if (showClearHistoryDialog) {
        AlertDialog(
            onDismissRequest = { showClearHistoryDialog = false },
            containerColor = colors.surface,
            titleContentColor = colors.ink,
            textContentColor = colors.muted,
            title = {
                Text(
                    text = "Delete all journey history?",
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = "This permanently removes all logged past trips and telemetry observations from local Room storage. Any active journey remains running.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearHistoryDialog = false
                        onClearHistory()
                    },
                    modifier = Modifier
                        .heightIn(min = NocturneTheme.sizes.minTouchTarget)
                        .testTag("confirm_clear_history_button")
                ) {
                    Text(
                        text = "Delete history",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.dangerText
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearHistoryDialog = false },
                    modifier = Modifier.heightIn(min = NocturneTheme.sizes.minTouchTarget)
                ) {
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.ink
                    )
                }
            }
        )
    }
}

@Composable
private fun StatusDotText(
    text: String,
    isPositive: Boolean
) {
    val colors = NocturneTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .background(if (isPositive) colors.ok else colors.warn, CircleShape)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (isPositive) colors.okText else colors.warnText
        )
    }
}

@Composable
private fun LimitationLine(text: String) {
    Text(
        text = "• $text",
        style = MaterialTheme.typography.bodyMedium,
        color = NocturneTheme.colors.muted
    )
}
