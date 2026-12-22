package com.example.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.model.ReadinessItem
import com.example.map.MapCacheVerificationState
import com.example.map.MapOfflineCacheStatus
import com.example.ui.components.ActionRow
import com.example.ui.components.NocturneButton
import com.example.ui.components.NocturneHairlineDivider
import com.example.ui.components.NocturneScreenScaffoldBackground
import com.example.ui.components.NocturneScreenTopBar
import com.example.ui.components.NocturneTone
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusLine
import com.example.ui.components.nocturneEditorialContentPadding
import com.example.ui.theme.NocturneTheme

@Composable
fun ReadinessCheckScreen(
    readinessItems: List<ReadinessItem>,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    mapCacheStatus: MapOfflineCacheStatus = MapOfflineCacheStatus(),
    canPrefetchMap: Boolean = false,
    onPrefetchOfflineMap: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = NocturneTheme.colors
    val spacing = NocturneTheme.spacing
    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycleOwner = LocalLifecycleOwner.current

    var locationPromptedOnce by remember { mutableStateOf(false) }
    var notifPromptedOnce by remember { mutableStateOf(false) }
    var bgPromptedOnce by remember { mutableStateOf(false) }
    var showSleepTips by remember { mutableStateOf(false) }

    // Never assume permission was granted just because Settings opened; verify on actual OS resume.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val openAppSettings = {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
        context.startActivity(intent)
    }

    val openFullScreenIntentSettings = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val fsiIntent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
            try {
                context.startActivity(fsiIntent)
            } catch (_: Exception) {
                openAppSettings()
            }
        } else {
            openAppSettings()
        }
    }

    val openSoundSettings = {
        try {
            context.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS))
        } catch (_: Exception) {
            openAppSettings()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onRefresh()
    }

    val singlePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        onRefresh()
    }

    val requiredKeys = setOf("FINE_LOCATION", "NOTIFICATIONS", "GPS_HARDWARE")
    val systemItems = readinessItems.filter { !it.key.startsWith("OFFLINE_") }
    val offlineItems = readinessItems.filter { it.key.startsWith("OFFLINE_") }
    val actionNeededItems = systemItems.filter { !it.isReady }
    val requiredNeeded = actionNeededItems.filter { it.key in requiredKeys }
    val recommendedNeeded = actionNeededItems.filter { it.key !in requiredKeys }
    val readyItems = systemItems.filter { it.isReady }
    val fineReady = systemItems.firstOrNull { it.key == "FINE_LOCATION" }?.isReady == true

    NocturneScreenScaffoldBackground(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
        ) {
            NocturneScreenTopBar(
                title = "Pre-flight readiness",
                onBack = onBack,
                backTestTag = "readiness_back_button",
                trailingContent = {
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier
                            .size(NocturneTheme.sizes.minTouchTarget)
                            .testTag("readiness_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh readiness checks",
                            tint = colors.accent
                        )
                    }
                }
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = nocturneEditorialContentPadding(
                    horizontal = spacing.screenMargin,
                    top = 6.dp,
                    bottom = 24.dp,
                    includeNavBarInset = false
                )
            ) {
                // Honest Readiness Overview
                item {
                    val (summaryText, summaryTone) = when {
                        actionNeededItems.isEmpty() ->
                            "All permissions & sensors ready for overnight tracking" to NocturneTone.SUCCESS
                        requiredNeeded.isNotEmpty() ->
                            "${requiredNeeded.size} required check(s) needed before starting" to NocturneTone.ERROR
                        else ->
                            "${recommendedNeeded.size} recommended check(s) for background & exact timing" to NocturneTone.WARNING
                    }
                    StatusLine(
                        text = summaryText,
                        tone = summaryTone,
                        testTag = "readiness_summary_status"
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Before sleeping on a bus or train, verify Android can keep GPS awake and sound wake-up alerts on time.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.muted
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                }

                // Group 1: Required Actions
                if (requiredNeeded.isNotEmpty()) {
                    item {
                        SectionHeader(
                            title = "Required for tracking & alerts",
                            trailing = "${requiredNeeded.size} needed"
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        NocturneHairlineDivider()
                    }
                    items(requiredNeeded, key = { "req_${it.key}" }) { item ->
                        ReadinessActionNeededRow(
                            item = item,
                            priorityLabel = "Required",
                            fineReady = fineReady,
                            locationPromptedOnce = locationPromptedOnce,
                            notifPromptedOnce = notifPromptedOnce,
                            bgPromptedOnce = bgPromptedOnce,
                            activity = activity,
                            onPromptLocation = {
                                locationPromptedOnce = true
                                permissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                    )
                                )
                            },
                            onPromptBackground = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    bgPromptedOnce = true
                                    singlePermissionLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                                }
                            },
                            onPromptNotifications = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notifPromptedOnce = true
                                    singlePermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            },
                            onOpenAppSettings = openAppSettings,
                            onOpenNotificationSettings = {
                                val notifIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                }
                                try {
                                    context.startActivity(notifIntent)
                                } catch (_: Exception) {
                                    openAppSettings()
                                }
                            },
                            onOpenExactAlarmSettings = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    val exactIntent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                        data = Uri.fromParts("package", context.packageName, null)
                                    }
                                    try {
                                        context.startActivity(exactIntent)
                                    } catch (_: Exception) {
                                        openAppSettings()
                                    }
                                }
                            },
                            onOpenFullScreenIntentSettings = openFullScreenIntentSettings,
                            onOpenSoundSettings = openSoundSettings,
                            onOpenLocationSourceSettings = {
                                try {
                                    context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                                } catch (_: Exception) {
                                    openAppSettings()
                                }
                            }
                        )
                    }
                    item { Spacer(modifier = Modifier.height(20.dp)) }
                }

                // Group 2: Recommended Actions (Background Location & Exact Alarms — zero coercion)
                if (recommendedNeeded.isNotEmpty()) {
                    item {
                        SectionHeader(
                            title = "Recommended while sleeping",
                            trailing = "Optional"
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        NocturneHairlineDivider()
                    }
                    items(recommendedNeeded, key = { "rec_${it.key}" }) { item ->
                        ReadinessActionNeededRow(
                            item = item,
                            priorityLabel = "Recommended",
                            fineReady = fineReady,
                            locationPromptedOnce = locationPromptedOnce,
                            notifPromptedOnce = notifPromptedOnce,
                            bgPromptedOnce = bgPromptedOnce,
                            activity = activity,
                            onPromptLocation = {},
                            onPromptBackground = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    bgPromptedOnce = true
                                    singlePermissionLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                                }
                            },
                            onPromptNotifications = {},
                            onOpenAppSettings = openAppSettings,
                            onOpenNotificationSettings = {},
                            onOpenExactAlarmSettings = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    val exactIntent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                        data = Uri.fromParts("package", context.packageName, null)
                                    }
                                    try {
                                        context.startActivity(exactIntent)
                                    } catch (_: Exception) {
                                        openAppSettings()
                                    }
                                }
                            },
                            onOpenFullScreenIntentSettings = openFullScreenIntentSettings,
                            onOpenSoundSettings = openSoundSettings,
                            onOpenLocationSourceSettings = {}
                        )
                    }
                    item { Spacer(modifier = Modifier.height(20.dp)) }
                }

                // Group 3: Ready Items (Calm editorial checklist)
                if (readyItems.isNotEmpty()) {
                    item {
                        SectionHeader(
                            title = "Ready",
                            trailing = "${readyItems.size} active"
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        NocturneHairlineDivider()
                    }
                    items(readyItems, key = { "ok_${it.key}" }) { item ->
                        ActionRow(
                            title = item.title,
                            subtitle = item.explanation,
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .background(colors.ok, CircleShape)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Ready",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.okText
                                    )
                                }
                            }
                        )
                    }
                }

                // Group 3.5: Offline & Pre-Departure Readiness (advisory — never blocks valid trips)
                if (offlineItems.isNotEmpty()) {
                    item {
                        Spacer(modifier = Modifier.height(20.dp))
                        SectionHeader(
                            title = "Offline & pre-departure readiness",
                            trailing = "${offlineItems.count { it.isReady }}/${offlineItems.size} ready"
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        NocturneHairlineDivider()
                    }
                    items(offlineItems, key = { "off_${it.key}" }) { item ->
                        ActionRow(
                            title = item.title,
                            subtitle = item.explanation,
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .background(
                                                if (item.isReady) colors.ok else colors.muted.copy(alpha = 0.65f),
                                                CircleShape
                                            )
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (item.isReady) "Ready" else "Advisory",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (item.isReady) colors.okText else colors.muted
                                    )
                                }
                            }
                        )
                    }
                    if (canPrefetchMap) {
                        item {
                            Spacer(modifier = Modifier.height(10.dp))
                            NocturneButton(
                                text = if (mapCacheStatus.state == MapCacheVerificationState.DOWNLOADING) {
                                    "Caching bounded corridor tiles..."
                                } else {
                                    "Cache bounded map tiles for route"
                                },
                                enabled = mapCacheStatus.state != MapCacheVerificationState.DOWNLOADING,
                                onClick = onPrefetchOfflineMap,
                                isSecondary = true,
                                minHeight = 48.dp,
                                testTag = "prefetch_offline_map_button"
                            )
                        }
                    }
                }

                // Expandable Sleeping & Battery Tips (collapsed by default)
                item {
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = NocturneTheme.sizes.minTouchTarget)
                            .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                            .clickable(role = Role.Button) { showSleepTips = !showSleepTips }
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Sleeping passenger & battery tips",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.ink
                        )
                        Icon(
                            imageVector = if (showSleepTips) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (showSleepTips) "Hide tips" else "Show tips",
                            tint = colors.muted
                        )
                    }
                    AnimatedVisibility(visible = showSleepTips) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TipBullet("Keep your phone plugged into a sleeper coach outlet on long overnight routes.")
                            TipBullet("In Android Battery usage settings, set NOCTURNE to Unrestricted so aggressive OEM battery savers do not pause background GPS.")
                            TipBullet("Keep Alarm volume turned up — wake alerts play over the Android Alarm audio stream.")
                            TipBullet("GPS works completely offline without mobile data, though satellite reception can weaken inside metal coaches or tunnels.")
                        }
                    }
                    NocturneHairlineDivider()
                }
            }
        }
    }
}

@Composable
private fun ReadinessActionNeededRow(
    item: ReadinessItem,
    priorityLabel: String,
    fineReady: Boolean,
    locationPromptedOnce: Boolean,
    notifPromptedOnce: Boolean,
    bgPromptedOnce: Boolean,
    activity: Activity?,
    onPromptLocation: () -> Unit,
    onPromptBackground: () -> Unit,
    onPromptNotifications: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenFullScreenIntentSettings: () -> Unit,
    onOpenSoundSettings: () -> Unit,
    onOpenLocationSourceSettings: () -> Unit
) {
    val colors = NocturneTheme.colors
    val isRequired = priorityLabel == "Required"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.ink,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(if (isRequired) colors.danger else colors.warn, CircleShape)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = priorityLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (isRequired) colors.dangerText else colors.warnText
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = item.explanation,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.muted
        )
        Spacer(modifier = Modifier.height(10.dp))

        when (item.key) {
            "FINE_LOCATION" -> {
                val isPermanentlyDenied = locationPromptedOnce &&
                    activity != null &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(
                        activity,
                        Manifest.permission.ACCESS_FINE_LOCATION
                    )
                Text(
                    text = if (isPermanentlyDenied) {
                        "Location access was permanently denied or limited to Approximate. Open Android Settings > Permissions > Location and enable Precise location."
                    } else {
                        "Needed to measure remaining distance and speed accurately along your route."
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                    color = colors.warnText
                )
                Spacer(modifier = Modifier.height(10.dp))
                NocturneButton(
                    text = if (isPermanentlyDenied) "Open Location settings" else "Allow precise location",
                    onClick = if (isPermanentlyDenied) onOpenAppSettings else onPromptLocation,
                    icon = Icons.Default.GpsFixed,
                    minHeight = 48.dp,
                    testTag = "request_fine_location_button"
                )
            }

            "BG_LOCATION" -> {
                Text(
                    text = if (!fineReady) {
                        "Grant Precise location first. You can keep using NOCTURNE with the screen awake, or choose 'Allow all the time' so tracking continues when locked."
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        "Android opens App Settings for background access — choose Location > Allow all the time if you plan to lock the screen and sleep."
                    } else {
                        "Lets tracking continue reliably when the screen locks overnight."
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                    color = colors.muted
                )
                Spacer(modifier = Modifier.height(10.dp))
                NocturneButton(
                    text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || bgPromptedOnce) {
                        "Open Location settings"
                    } else {
                        "Allow background location"
                    },
                    enabled = fineReady,
                    isSecondary = true,
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || bgPromptedOnce) {
                            onOpenAppSettings()
                        } else {
                            onPromptBackground()
                        }
                    },
                    icon = Icons.Default.Settings,
                    minHeight = 48.dp,
                    testTag = "request_bg_location_button"
                )
            }

            "EXACT_ALARM" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Text(
                        text = "Without exact alarm permission, snoozes and wake-up alarms fall back to Android's inexact setAndAllowWhileIdle() and may be delayed by battery batching.",
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                        color = colors.warnText
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    NocturneButton(
                        text = "Allow exact alarms in Settings",
                        isSecondary = true,
                        onClick = onOpenExactAlarmSettings,
                        icon = Icons.Default.Alarm,
                        minHeight = 48.dp,
                        testTag = "request_exact_alarm_button"
                    )
                }
            }

            "FULL_SCREEN_INTENT" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    Text(
                        text = "Android restricts full-screen wake overlays on newer OS releases unless enabled in App Settings.",
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                        color = colors.warnText
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    NocturneButton(
                        text = "Allow full-screen alerts",
                        isSecondary = true,
                        onClick = onOpenFullScreenIntentSettings,
                        icon = Icons.Default.Notifications,
                        minHeight = 48.dp,
                        testTag = "request_full_screen_intent_button"
                    )
                }
            }

            "ALARM_VOLUME" -> {
                Text(
                    text = "NOCTURNE never overrides your phone's volume silently. Raise Alarm volume in Sound settings so your wake-up tone is clearly audible.",
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                    color = colors.warnText
                )
                Spacer(modifier = Modifier.height(10.dp))
                NocturneButton(
                    text = "Open Sound & volume settings",
                    isSecondary = true,
                    onClick = onOpenSoundSettings,
                    icon = Icons.Default.Alarm,
                    minHeight = 48.dp,
                    testTag = "open_sound_settings_button"
                )
            }

            "NOTIFICATIONS" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val isNotifDenied = notifPromptedOnce &&
                        activity != null &&
                        !ActivityCompat.shouldShowRequestPermissionRationale(
                            activity,
                            Manifest.permission.POST_NOTIFICATIONS
                        )
                    Text(
                        text = if (isNotifDenied) {
                            "Notifications were disabled. Open Notification settings so tracking status and full-screen wake alerts can appear."
                        } else {
                            "Required by Android for foreground GPS tracking status and arrival wake alerts."
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                        color = colors.warnText
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    NocturneButton(
                        text = if (isNotifDenied) "Open notification settings" else "Enable notifications",
                        onClick = if (isNotifDenied) onOpenNotificationSettings else onPromptNotifications,
                        icon = Icons.Default.Notifications,
                        minHeight = 48.dp,
                        testTag = "request_notifications_button"
                    )
                }
            }

            "GPS_HARDWARE" -> {
                NocturneButton(
                    text = "Turn on device location",
                    onClick = onOpenLocationSourceSettings,
                    icon = Icons.Default.LocationOn,
                    minHeight = 48.dp,
                    testTag = "open_location_source_settings_button"
                )
            }
        }
    }
    NocturneHairlineDivider()
}

@Composable
private fun TipBullet(text: String) {
    Text(
        text = "• $text",
        style = MaterialTheme.typography.bodyMedium,
        color = NocturneTheme.colors.muted
    )
}
