package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.GpsNotFixed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.AnomalyType
import com.example.data.model.ConfidenceLevel
import com.example.data.model.DestinationSuggestion
import com.example.data.model.HumanReadableLocation
import com.example.data.model.JourneyEntity
import com.example.data.model.LocationAddressStatus
import com.example.data.model.PersistedRouteEntity
import com.example.data.model.SimulationScenario
import com.example.data.model.VehicleMovementState
import com.example.data.repository.ActiveRouteHolder
import com.example.data.ticket.SavedTicketRecord
import com.example.engine.GeoMath
import com.example.engine.RuntimeTelemetrySnapshot
import com.example.map.HeadingSource
import com.example.map.ResolvedVehicleHeading
import com.example.service.AlarmScheduleStatus
import com.example.service.NocturneAlarmManager
import com.example.ui.components.BottomPanel
import com.example.ui.components.EtaFigure
import com.example.ui.components.NocturneAlertBanner
import com.example.ui.components.NocturneBrandLogo
import com.example.ui.components.NocturneButton
import com.example.ui.components.NocturneHairlineDivider
import com.example.ui.components.NocturneLiveJourneyMap
import com.example.ui.components.NocturneReadinessInstrumentIcon
import com.example.ui.components.NocturneStatusPill
import com.example.ui.components.NocturneTone
import com.example.ui.components.RouteDeviationBanner
import com.example.ui.components.SmartTicketImportSheet
import com.example.ui.components.StatusLine
import com.example.ui.theme.NocturneNumericTypography
import com.example.ui.theme.NocturneTheme
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Suppress("UNUSED_PARAMETER")
@Composable
fun ActiveJourneyScreen(
    journey: JourneyEntity,
    currentScenario: SimulationScenario,
    onBack: () -> Unit,
    onEndJourney: () -> Unit,
    onSelectScenario: (SimulationScenario) -> Unit = {},
    onTriggerTestAlarm: () -> Unit = {},
    isExactAlarmPermitted: Boolean = true,
    persistedPolylinePoints: List<Pair<Double, Double>> = emptyList(),
    persistedRouteMeta: PersistedRouteEntity? = null,
    vehicleHeading: ResolvedVehicleHeading = ResolvedVehicleHeading(null, false, HeadingSource.NONE),
    runtimeTelemetry: RuntimeTelemetrySnapshot? = null,
    currentLocationAddress: HumanReadableLocation? = null,
    savedTicket: SavedTicketRecord? = null,
    recoveryNotice: String? = null,
    isTrackingRunning: Boolean = true,
    hasLocationPermission: Boolean = true,
    onRefreshReadinessAndTracking: () -> Unit = {},
    onNavigateToReadiness: () -> Unit = {},
    defaultBufferMinutes: Int = com.example.data.repository.UserSettingsRepository.DEFAULT_WAKE_UP_BUFFER_MINUTES,
    onConfirmImportedTicket: ((
        destinationName: String,
        destinationLat: Double,
        destinationLon: Double,
        wakeUpBufferMinutes: Int,
        transportMode: String,
        pnr: String?,
        scheduledArrivalMs: Long?,
        originName: String?
    ) -> Unit)? = null,
    onLookupTicketDestination: (suspend (String) -> Result<DestinationSuggestion?>)? = null,
    onOpenTicketImport: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val colors = NocturneTheme.colors
    val spacing = NocturneTheme.spacing

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onRefreshReadinessAndTracking()
    }

    val isApprox = journey.confidence == ConfidenceLevel.LOW ||
        journey.confidence == ConfidenceLevel.UNRELIABLE ||
        journey.gpsStale

    val hasKnownFix = journey.lastKnownLat != null &&
        journey.lastKnownLon != null &&
        journey.lastFixTimestamp > 0L

    var uiNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(journey.id, journey.lastFixTimestamp) {
        uiNowMs = System.currentTimeMillis()
        while (true) {
            delay(15_000L)
            uiNowMs = System.currentTimeMillis()
        }
    }

    val lastFixAgeShort = if (hasKnownFix) {
        val diffSec = ((uiNowMs - journey.lastFixTimestamp) / 1000L).coerceAtLeast(0L)
        if (diffSec < 60L) "${diffSec}s" else "${diffSec / 60L}m"
    } else {
        "No fix"
    }

    val currentMovementState = runtimeTelemetry?.takeIf { it.journeyId == journey.id }?.movementState
        ?: when {
            journey.isVehicleStationary -> VehicleMovementState.STATIONARY
            journey.gpsStale || !hasKnownFix || (journey.lastKnownSpeedKmh < 0.5 && journey.lastKnownAccuracyMeters > 45f) ->
                VehicleMovementState.SPEED_UNKNOWN
            journey.lastKnownSpeedKmh >= 3.5 -> VehicleMovementState.MOVING
            else -> VehicleMovementState.SPEED_UNKNOWN
        }

    val alarmScheduleStatus by NocturneAlarmManager.alarmScheduleStatus.collectAsState()
    val hasExactAlarmCapability = isExactAlarmPermitted && NocturneAlarmManager.canScheduleExactAlarms(context)
    val isInexactAlarm = !hasExactAlarmCapability || alarmScheduleStatus == AlarmScheduleStatus.INEXACT_FALLBACK
    val hasPendingSnooze = journey.snoozeTriggerAtMs > 0L
    val effectiveAlarmMs = if (hasPendingSnooze) journey.snoozeTriggerAtMs else journey.targetScheduledAlarmMs
    val formattedAlarmTime = if (effectiveAlarmMs > 0L) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(effectiveAlarmMs))
    } else {
        null
    }

    val predictedArrivalClockStr = if (hasKnownFix && journey.etaMinutesPoint > 0) {
        val snapshotArrivalMs = runtimeTelemetry?.takeIf {
            it.journeyId == journey.id && it.estimatedArrivalTimeMs > 0L
        }?.estimatedArrivalTimeMs
        val arrivalMs = snapshotArrivalMs
            ?: (maxOf(journey.lastFixTimestamp, uiNowMs - 60_000L) + (journey.etaMinutesPoint * 60_000L))
        val formatted = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(arrivalMs))
        val nowCal = Calendar.getInstance().apply { timeInMillis = uiNowMs }
        val arrCal = Calendar.getInstance().apply { timeInMillis = arrivalMs }
        val crossesMidnight = arrCal.get(Calendar.DAY_OF_YEAR) != nowCal.get(Calendar.DAY_OF_YEAR) ||
            arrCal.get(Calendar.YEAR) != nowCal.get(Calendar.YEAR)
        val suffix = if (crossesMidnight) " (+1d)" else ""
        if (isApprox) "Arrival ~$formatted$suffix" else "Arrival $formatted$suffix"
    } else {
        "No fix yet"
    }

    val durationHeadline = when {
        !hasKnownFix -> "Estimating"
        journey.etaMinutesPoint >= 60 -> {
            val h = journey.etaMinutesPoint / 60
            val m = journey.etaMinutesPoint % 60
            if (isApprox) "~${h}h ${m}m" else "${h}h ${m}m"
        }
        journey.etaMinutesPoint > 0 -> {
            if (isApprox) "~${journey.etaMinutesPoint} min" else "${journey.etaMinutesPoint} min"
        }
        else -> "Arriving"
    }

    val confidenceLabel = when (journey.confidence) {
        ConfidenceLevel.HIGH -> "Good confidence"
        ConfidenceLevel.MEDIUM -> "Moderate confidence"
        ConfidenceLevel.LOW -> "Low confidence"
        ConfidenceLevel.UNRELIABLE -> "Uncertain estimate"
    }
    val confidenceTone = when (journey.confidence) {
        ConfidenceLevel.HIGH -> NocturneTone.SUCCESS
        ConfidenceLevel.MEDIUM -> NocturneTone.WARNING
        ConfidenceLevel.LOW, ConfidenceLevel.UNRELIABLE -> NocturneTone.ERROR
    }

    val windowAndConfidenceText = if (hasKnownFix) {
        "Window ${journey.etaMinutesLower}–${journey.etaMinutesUpper} min · $confidenceLabel"
    } else {
        "$confidenceLabel · Collecting fixes"
    }

    val distanceText = if (hasKnownFix) {
        "${(journey.remainingDistanceKm * 10).toInt() / 10.0} km"
    } else {
        "— km"
    }

    val headerAlarmText = when {
        hasPendingSnooze && formattedAlarmTime != null ->
            if (isInexactAlarm) "Snooze ~$formattedAlarmTime" else "Snooze $formattedAlarmTime"
        journey.alarmTriggered -> "Fired"
        formattedAlarmTime != null ->
            if (isInexactAlarm) "~$formattedAlarmTime" else formattedAlarmTime
        else -> "Pending"
    }
    val headerAlarmTone = when {
        journey.alarmTriggered && !hasPendingSnooze -> NocturneTone.WARNING
        isInexactAlarm && formattedAlarmTime != null -> NocturneTone.WARNING
        formattedAlarmTime != null -> NocturneTone.SUCCESS
        else -> NocturneTone.NEUTRAL
    }

    val modeLabel = when (journey.transportMode.uppercase()) {
        "TRAIN" -> "Train"
        "CAR" -> "Car"
        else -> "Bus"
    }

    val headerSubtitle = buildString {
        if (!journey.originName.isNullOrBlank()) {
            append("From ${journey.originName} · ")
        }
        append(modeLabel)
        when {
            !hasLocationPermission || !isTrackingRunning -> append(" · Tracking paused")
            !hasKnownFix -> append(" · Acquiring GPS")
            journey.gpsStale -> append(" · GPS delayed")
        }
    }

    val currentLocationText = when {
        currentLocationAddress != null && currentLocationAddress.status == LocationAddressStatus.LIVE_RESOLVED ->
            currentLocationAddress.displayLine()
        currentLocationAddress != null && currentLocationAddress.status == LocationAddressStatus.CACHED_LAST_KNOWN ->
            "Last known: ${currentLocationAddress.displayLine()}"
        hasKnownFix -> "Address unavailable offline"
        else -> null
    }

    var isSheetExpanded by rememberSaveable { mutableStateOf(false) }
    var showTicketSheet by rememberSaveable { mutableStateOf(false) }

    // Dynamically measure floating chrome so map controls and attribution never overlap banners or sheet
    var topChromeHeightPx by remember { mutableIntStateOf(0) }
    var bottomPanelHeightPx by remember { mutableIntStateOf(0) }

    val measuredTopPadding = with(density) {
        if (topChromeHeightPx > 0) topChromeHeightPx.toDp() + 8.dp else 96.dp
    }
    val measuredBottomPadding = with(density) {
        if (bottomPanelHeightPx > 0) bottomPanelHeightPx.toDp() + 8.dp else 148.dp
    }

    val polylinePoints = remember(
        journey.id,
        journey.routeDistanceSource,
        journey.destinationLat,
        journey.destinationLon,
        persistedPolylinePoints
    ) {
        if (journey.routeDistanceSource == "MAPPED_ROUTE") {
            persistedPolylinePoints.takeIf { it.size >= 2 }
                ?: ActiveRouteHolder.activePolylinePoints.takeIf { it.size >= 2 }
                ?: emptyList()
        } else {
            emptyList()
        }
    }

    val originPoint = remember(polylinePoints) {
        polylinePoints.firstOrNull()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
    ) {
        // 1. Full-Bleed MapLibre Navigation Map (maximizes vertical space in both sheet states)
        NocturneLiveJourneyMap(
            journey = journey,
            polylinePoints = polylinePoints,
            vehicleHeading = vehicleHeading,
            originPoint = originPoint,
            topOverlayPadding = measuredTopPadding,
            bottomOverlayPadding = measuredBottomPadding,
            showEmbeddedHudBar = false,
            modifier = Modifier.fillMaxSize()
        )

        // 2. Top Translucent Floating Header + Non-Overlapping Contextual Notices
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .onSizeChanged { topChromeHeightPx = it.height }
                .windowInsetsPadding(
                    WindowInsets.statusBars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                )
                .padding(horizontal = spacing.md, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = colors.surface.copy(alpha = 0.94f),
                shadowElevation = NocturneTheme.elevation.floating,
                border = BorderStroke(NocturneTheme.borders.hairline, colors.border)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .size(NocturneTheme.sizes.minTouchTarget)
                                .testTag("active_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Navigate back",
                                tint = colors.ink
                            )
                        }
                        NocturneBrandLogo(
                            size = 24.dp,
                            onDarkSurface = colors.isDark,
                            hasBackgroundPadding = false,
                            contentDescription = "NOCTURNE Symbol"
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                text = journey.destinationName,
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = headerSubtitle,
                                style = NocturneNumericTypography.metricCaption.copy(fontSize = 11.5.sp),
                                color = if (!hasLocationPermission || !isTrackingRunning || journey.gpsStale) {
                                    colors.warnText
                                } else {
                                    colors.muted
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))
                    NocturneStatusPill(
                        text = headerAlarmText,
                        tone = headerAlarmTone,
                        showDot = true
                    )
                }
            }

            if (!recoveryNotice.isNullOrBlank() || !hasLocationPermission) {
                Surface(
                    shape = RoundedCornerShape(NocturneTheme.radius.md),
                    color = colors.dangerBg,
                    border = BorderStroke(NocturneTheme.borders.hairline, colors.danger.copy(alpha = 0.5f)),
                    shadowElevation = NocturneTheme.elevation.floating,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.GpsNotFixed,
                                contentDescription = null,
                                tint = colors.dangerText,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = recoveryNotice ?: "Location permission is required for live tracking.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.dangerText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            NocturneButton(
                                text = "Allow location",
                                onClick = {
                                    locationPermissionLauncher.launch(
                                        arrayOf(
                                            Manifest.permission.ACCESS_FINE_LOCATION,
                                            Manifest.permission.ACCESS_COARSE_LOCATION
                                        )
                                    )
                                },
                                icon = Icons.Default.GpsFixed,
                                minHeight = 48.dp,
                                modifier = Modifier.weight(1f)
                            )
                            NocturneButton(
                                text = "Readiness",
                                onClick = onNavigateToReadiness,
                                leadingIconContent = {
                                    NocturneReadinessInstrumentIcon(
                                        tone = NocturneTone.ERROR,
                                        size = 18.dp,
                                        tint = colors.ink,
                                        cutoutColor = colors.surface,
                                        showStatusJewel = false
                                    )
                                },
                                isSecondary = true,
                                minHeight = 48.dp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            RouteDeviationBanner(
                journey = journey,
                onlyShowDeviations = true
            )

            if (journey.gpsStale && hasLocationPermission) {
                val staleMessage = if (hasKnownFix) {
                    val staleMinutes = ((System.currentTimeMillis() - journey.lastFixTimestamp) / 60_000L).coerceAtLeast(1L)
                    "No fresh GPS fix for ${staleMinutes}m · arrival window widened."
                } else {
                    "Waiting for initial satellite fix · movement estimates paused."
                }
                NocturneAlertBanner(
                    message = staleMessage,
                    tone = NocturneTone.WARNING,
                    icon = Icons.Default.GpsNotFixed
                )
            } else if (journey.anomalyType == AnomalyType.UNUSUALLY_LONG_STOP && !journey.anomalyDetail.isNullOrBlank()) {
                NocturneAlertBanner(
                    message = journey.anomalyDetail!!,
                    tone = NocturneTone.WARNING,
                    icon = Icons.Default.Warning
                )
            }
        }

        // 3. Swiss Instrument BottomPanel (Expanded keeps generous map space above it; Diagnostics relocated to Settings)
        BottomPanel(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { bottomPanelHeightPx = it.height },
            topCornerRadius = NocturneTheme.radius.xl,
            contentPadding = PaddingValues(
                start = spacing.screenMargin,
                end = spacing.screenMargin,
                top = 10.dp,
                bottom = 12.dp
            )
        ) {
            // Drag Handle + Collapsed Hero EtaFigure
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = NocturneTheme.sizes.minTouchTarget)
                    .clip(RoundedCornerShape(NocturneTheme.radius.md))
                    .clickable(role = Role.Button) { isSheetExpanded = !isSheetExpanded }
                    .padding(bottom = 4.dp)
                    .testTag("eta_sheet_toggle")
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(width = 36.dp, height = 4.dp)
                        .clip(RoundedCornerShape(NocturneTheme.radius.full))
                        .background(colors.border)
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    EtaFigure(
                        durationText = durationHeadline,
                        arrivalClockText = predictedArrivalClockStr,
                        windowAndConfidenceText = windowAndConfidenceText,
                        confidenceTone = confidenceTone,
                        distanceText = distanceText,
                        distanceCaption = "Remaining",
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = if (isSheetExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (isSheetExpanded) "Collapse journey details" else "Expand journey details",
                        tint = colors.muted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Expanded Swiss Instrument Details (intentionally compact ~220-260dp so map keeps >=60% viewport)
            AnimatedVisibility(
                visible = isSheetExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    NocturneHairlineDivider()

                    // 3-Column Tabular Instrument Telemetry
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        InstrumentMetricCell(
                            label = "Speed",
                            value = when {
                                !hasKnownFix -> "Awaiting GPS"
                                currentMovementState == VehicleMovementState.STATIONARY -> "Stationary"
                                currentMovementState == VehicleMovementState.SPEED_UNKNOWN -> "Speed unknown"
                                else -> {
                                    val movingSpeed = if (journey.lastKnownSpeedKmh >= 3.5) {
                                        journey.lastKnownSpeedKmh
                                    } else {
                                        runtimeTelemetry?.takeIf { it.journeyId == journey.id }?.effectiveSpeedKmh
                                            ?: journey.lastKnownSpeedKmh
                                    }
                                    "${movingSpeed.toInt()} km/h"
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        InstrumentMetricCell(
                            label = "GPS fix",
                            value = if (hasKnownFix) "$lastFixAgeShort · ±${journey.lastKnownAccuracyMeters.toInt()}m" else "No fix",
                            modifier = Modifier.weight(1f)
                        )
                        InstrumentMetricCell(
                            label = "Wake alarm",
                            value = when {
                                formattedAlarmTime == null -> "Waiting ETA"
                                hasPendingSnooze && isInexactAlarm -> "Snooze ~$formattedAlarmTime"
                                hasPendingSnooze -> "Snooze $formattedAlarmTime"
                                isInexactAlarm -> "~$formattedAlarmTime (inexact)"
                                else -> "$formattedAlarmTime (exact)"
                            },
                            valueColor = when {
                                isInexactAlarm && formattedAlarmTime != null -> colors.warnText
                                formattedAlarmTime != null -> colors.okText
                                else -> colors.ink
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    NocturneHairlineDivider()

                    if (!currentLocationText.isNullOrBlank()) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Current location",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.muted
                            )
                            Text(
                                text = currentLocationText,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = if (currentLocationAddress?.status == LocationAddressStatus.CACHED_LAST_KNOWN) {
                                    colors.warnText
                                } else {
                                    colors.ink
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("active_human_address_text")
                            )
                        }
                        NocturneHairlineDivider()
                    }

                    // Single Quiet Provenance & Ticket Summary Line
                    val routeBasisLabel = when {
                        journey.transportMode.equals("TRAIN", ignoreCase = true) && journey.routeDistanceSource == "MAPPED_ROUTE" ->
                            "Verified OSM rail corridor"
                        journey.transportMode.equals("TRAIN", ignoreCase = true) ->
                            "Unmapped rail corridor estimate (${journey.routeCircuityFactor}x)"
                        journey.routeDistanceSource == "MAPPED_ROUTE" ->
                            "OSRM road corridor (${polylinePoints.size} pts)"
                        else ->
                            "Corridor estimate (${journey.routeCircuityFactor}x)"
                    }
                    val ticketSegment = buildList {
                        add("${journey.wakeUpBufferMinutes}m buffer")
                        journey.ticketPnr?.takeIf { it.isNotBlank() }?.let { add("Ticket #$it") }
                        journey.scheduledArrivalTimestamp?.takeIf { it > 0L }?.let { ts ->
                            val schedStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
                            add("Sched $schedStr")
                        }
                    }.joinToString(" · ")

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "$routeBasisLabel · $ticketSegment",
                            style = NocturneNumericTypography.metricCaption,
                            color = colors.muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (persistedRouteMeta == null && !journey.transportMode.equals("TRAIN", ignoreCase = true)) {
                            Text(
                                text = "Estimated road network; actual operator stops and detours may vary.",
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.5.sp),
                                color = colors.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Compact Exact Alarm Permission Inline Action (only when OS restricts exact alarms)
                    if (isInexactAlarm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        StatusLine(
                            text = "Exact alarms restricted — Android may delay alert",
                            tone = NocturneTone.WARNING,
                            actionLabel = "Allow",
                            onActionClick = {
                                val exactIntent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                    data = Uri.fromParts("package", context.packageName, null)
                                }
                                val fallbackIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.fromParts("package", context.packageName, null)
                                }
                                try {
                                    context.startActivity(exactIntent)
                                } catch (_: Exception) {
                                    context.startActivity(fallbackIntent)
                                }
                            }
                        )
                    }

                    // Action Pair: Calm Soft Danger End + Secondary + Ticket
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        NocturneButton(
                            text = "End journey",
                            onClick = onEndJourney,
                            isSoftDanger = true,
                            minHeight = 48.dp,
                            testTag = "terminate_journey_button",
                            modifier = Modifier.weight(1f)
                        )
                        if (onConfirmImportedTicket != null || onOpenTicketImport != null) {
                            NocturneButton(
                                text = if (savedTicket != null) "Saved ticket" else "Ticket",
                                onClick = {
                                    if (onOpenTicketImport != null) {
                                        onOpenTicketImport()
                                    } else {
                                        showTicketSheet = true
                                    }
                                },
                                isSecondary = true,
                                icon = Icons.Default.Add,
                                minHeight = 48.dp,
                                testTag = "smart_ticket_fab",
                                modifier = Modifier.width(if (savedTicket != null) 142.dp else 114.dp)
                            )
                        }
                    }
                }
            }
        }

        if (onOpenTicketImport == null && showTicketSheet && onConfirmImportedTicket != null) {
            SmartTicketImportSheet(
                activeJourney = journey,
                defaultBufferMinutes = defaultBufferMinutes,
                onLookupDestination = onLookupTicketDestination,
                onDismiss = { showTicketSheet = false },
                onConfirmTicket = { destName, lat, lon, buffer, mode, pnr, schedMs, origin ->
                    showTicketSheet = false
                    onConfirmImportedTicket(destName, lat, lon, buffer, mode, pnr, schedMs, origin)
                }
            )
        }
    }
}

@Composable
private fun InstrumentMetricCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = NocturneTheme.colors.ink
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = NocturneTheme.colors.muted,
            maxLines = 1
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = NocturneNumericTypography.metricCaption.copy(
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold
            ),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
