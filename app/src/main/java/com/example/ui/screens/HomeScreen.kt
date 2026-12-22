package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.DestinationSuggestion
import com.example.data.model.HumanReadableLocation
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.data.model.LocationAddressStatus
import com.example.data.model.ReadinessItem
import com.example.data.ticket.SavedTicketRecord
import com.example.ui.components.ActionRow
import com.example.ui.components.NocturneBrandLogo
import com.example.ui.components.NocturneButton
import com.example.ui.components.NocturneHairlineDivider
import com.example.ui.components.NocturneReadinessCard
import com.example.ui.components.NocturneReadinessInstrumentIcon
import com.example.ui.components.NocturneScreenScaffoldBackground
import com.example.ui.components.NocturneScreenTopBar
import com.example.ui.components.NocturneSurfaceCard
import com.example.ui.components.NocturneTone
import com.example.ui.components.SectionHeader
import com.example.ui.components.SmartTicketImportSheet
import com.example.ui.components.StatusLine
import com.example.ui.components.nocturneEditorialContentPadding
import com.example.ui.theme.NocturneNumericTypography
import com.example.ui.theme.NocturneTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(
    activeJourney: JourneyEntity?,
    journeyHistory: List<JourneyEntity>,
    onNavigateToPlan: () -> Unit,
    onNavigateToActive: () -> Unit,
    onNavigateToReadiness: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onEndJourney: () -> Unit,
    readinessItems: List<ReadinessItem> = emptyList(),
    currentLocationAddress: HumanReadableLocation? = null,
    savedTicket: SavedTicketRecord? = null,
    isTrackingRunning: Boolean = false,
    hasLocationPermission: Boolean = true,
    isExactAlarmPermitted: Boolean = true,
    defaultBufferMinutes: Int = com.example.data.repository.UserSettingsRepository.DEFAULT_WAKE_UP_BUFFER_MINUTES,
    onRefreshLocationAddress: () -> Unit = {},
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
    initialSharedTicketText: String? = null,
    initialSharedTicketUri: android.net.Uri? = null,
    initialSharedTicketMime: String? = null,
    onSharedTicketConsumed: () -> Unit = {},
    onOpenTicketImport: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = NocturneTheme.colors
    val spacing = NocturneTheme.spacing
    var showTicketSheet by rememberSaveable { mutableStateOf(false) }
    val systemReadinessItems = readinessItems.filter { !it.key.startsWith("OFFLINE_") && !it.isOptional }
    val pendingReadinessCount = readinessItems.count { !it.isReady && !it.isOptional }
    val requiredMissingCount = readinessItems.count {
        !it.isReady && it.key in setOf("FINE_LOCATION", "NOTIFICATIONS", "GPS_HARDWARE")
    }
    val readinessTone = when {
        requiredMissingCount > 0 -> NocturneTone.ERROR
        pendingReadinessCount > 0 -> NocturneTone.WARNING
        systemReadinessItems.isNotEmpty() -> NocturneTone.SUCCESS
        else -> NocturneTone.NEUTRAL
    }
    val historicalJourneys = remember(journeyHistory) {
        journeyHistory.filter { it.status != JourneyStatus.ACTIVE }
    }

    LaunchedEffect(initialSharedTicketText, initialSharedTicketUri) {
        if (!initialSharedTicketText.isNullOrBlank() || initialSharedTicketUri != null) {
            showTicketSheet = true
        }
    }

    NocturneScreenScaffoldBackground(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
        ) {
            NocturneScreenTopBar(
                title = "Nocturne",
                leadingContent = {
                    NocturneBrandLogo(
                        size = NocturneTheme.sizes.topBarLogoSize,
                        onDarkSurface = colors.isDark,
                        hasBackgroundPadding = false,
                        contentDescription = "NOCTURNE Official Logo"
                    )
                },
                trailingContent = {
                    IconButton(
                        onClick = onNavigateToReadiness,
                        modifier = Modifier
                            .size(NocturneTheme.sizes.minTouchTarget)
                            .testTag("readiness_check_button")
                    ) {
                        val dialBorderColor = when (readinessTone) {
                            NocturneTone.ERROR -> colors.danger.copy(alpha = 0.45f)
                            NocturneTone.WARNING -> colors.warn.copy(alpha = 0.50f)
                            NocturneTone.SUCCESS -> colors.border
                            else -> colors.border
                        }
                        val dialContainerColor = when (readinessTone) {
                            NocturneTone.ERROR -> colors.dangerBg
                            NocturneTone.WARNING -> colors.warnBg
                            else -> colors.surfaceSubtle
                        }
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(dialContainerColor)
                                .border(NocturneTheme.borders.hairline, dialBorderColor, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            NocturneReadinessInstrumentIcon(
                                tone = readinessTone,
                                size = 21.dp,
                                tint = colors.ink,
                                cutoutColor = dialContainerColor,
                                showStatusJewel = systemReadinessItems.isNotEmpty() || pendingReadinessCount > 0,
                                contentDescription = "Pre-Flight Readiness Checklist"
                            )
                        }
                    }
                    IconButton(
                        onClick = onNavigateToSettings,
                        modifier = Modifier
                            .size(NocturneTheme.sizes.minTouchTarget)
                            .testTag("settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Settings",
                            tint = colors.muted,
                            modifier = Modifier.size(20.dp)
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
                // Pre-Flight Readiness Instrument Card (visually paired with the top-bar flight-deck gauge)
                if (pendingReadinessCount > 0) {
                    item {
                        val checkText = if (pendingReadinessCount == 1) {
                            "1 check needed before sleeping"
                        } else {
                            "$pendingReadinessCount checks needed · GPS & alarm setup"
                        }
                        NocturneReadinessCard(
                            headline = checkText,
                            subtitle = "Verify GPS & wake alerts before resting on board",
                            tone = if (requiredMissingCount > 0) NocturneTone.ERROR else NocturneTone.WARNING,
                            actionLabel = "Review →",
                            onClick = onNavigateToReadiness,
                            testTag = "home_readiness_banner"
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                    }
                } else if (systemReadinessItems.isNotEmpty()) {
                    item {
                        val readyOfflineCount = readinessItems.count { it.key.startsWith("OFFLINE_") && it.isReady }
                        val totalOfflineCount = readinessItems.count { it.key.startsWith("OFFLINE_") }
                        val offlineSummary = if (totalOfflineCount > 0) {
                            "GPS & alerts armed · $readyOfflineCount/$totalOfflineCount offline checks ready"
                        } else {
                            "GPS & wake alerts armed for overnight sleep"
                        }
                        NocturneReadinessCard(
                            headline = "Pre-flight systems ready",
                            subtitle = offlineSummary,
                            tone = NocturneTone.SUCCESS,
                            actionLabel = "Inspect →",
                            onClick = onNavigateToReadiness,
                            compact = true,
                            testTag = "home_readiness_banner"
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                    }
                } else {
                    item {
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                }

                // Active Journey Focal Block (only when a journey is actively running)
                if (activeJourney != null && activeJourney.status == JourneyStatus.ACTIVE) {
                    item {
                        ActiveJourneySummaryPanel(
                            journey = activeJourney,
                            isTrackingRunning = isTrackingRunning,
                            hasLocationPermission = hasLocationPermission,
                            isExactAlarmPermitted = isExactAlarmPermitted,
                            onOpenDashboard = onNavigateToActive,
                            onEndJourney = onEndJourney
                        )
                        Spacer(modifier = Modifier.height(22.dp))
                    }
                }

                // Asymmetric Editorial Hero Block
                item {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "OVERNIGHT BUS & RAIL COMPANION",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.muted
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Sleep on board. Wake before your stop.",
                            style = MaterialTheme.typography.displayLarge,
                            color = colors.ink
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Someone ought to know when you get there.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.muted
                        )

                        Spacer(modifier = Modifier.height(20.dp))

                        NocturneButton(
                            text = "Plan a journey",
                            onClick = onNavigateToPlan,
                            icon = Icons.AutoMirrored.Filled.ArrowForward,
                            testTag = "plan_journey_button",
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (onConfirmImportedTicket != null || onOpenTicketImport != null) {
                            Spacer(modifier = Modifier.height(10.dp))
                            NocturneButton(
                                text = if (savedTicket != null) {
                                    "Ticket (${savedTicket.destinationName}) · Import"
                                } else {
                                    "Import ticket (PDF, SMS, photo)"
                                },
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
                                testTag = "home_ticket_fab",
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (currentLocationAddress != null) {
                            Spacer(modifier = Modifier.height(14.dp))
                            CurrentAddressSummaryRow(
                                address = currentLocationAddress,
                                onRefresh = onRefreshLocationAddress
                            )
                        }
                    }
                }

                // Recent Journeys Section (strictly historical rows; ACTIVE trips stay in top focal block)
                item {
                    Spacer(modifier = Modifier.height(26.dp))
                    SectionHeader(
                        title = "Recent journeys",
                        trailing = "${historicalJourneys.size} logged locally",
                        modifier = Modifier.padding(bottom = 10.dp)
                    )
                    NocturneHairlineDivider()
                }

                if (historicalJourneys.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp)
                        ) {
                            Text(
                                text = "No past trips recorded yet. Start a journey to keep arrival logs and wake-up alarms strictly on this device.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.muted
                            )
                        }
                        NocturneHairlineDivider()
                    }
                } else {
                    val displayedTrips = historicalJourneys.take(8)
                    itemsIndexed(displayedTrips, key = { _, item -> item.id }) { _, trip ->
                        RecentJourneyRow(journey = trip)
                    }
                }
            }
        }

        if (onOpenTicketImport == null && showTicketSheet && onConfirmImportedTicket != null) {
            SmartTicketImportSheet(
                activeJourney = activeJourney,
                defaultBufferMinutes = defaultBufferMinutes,
                onLookupDestination = onLookupTicketDestination,
                initialSharedText = initialSharedTicketText,
                initialSharedUri = initialSharedTicketUri,
                initialSharedMime = initialSharedTicketMime,
                onDismiss = {
                    showTicketSheet = false
                    onSharedTicketConsumed()
                },
                onConfirmTicket = { destName, lat, lon, buffer, mode, pnr, schedMs, origin ->
                    showTicketSheet = false
                    onSharedTicketConsumed()
                    onConfirmImportedTicket(destName, lat, lon, buffer, mode, pnr, schedMs, origin)
                }
            )
        }
    }
}

@Composable
private fun ActiveJourneySummaryPanel(
    journey: JourneyEntity,
    isTrackingRunning: Boolean,
    hasLocationPermission: Boolean,
    isExactAlarmPermitted: Boolean,
    onOpenDashboard: () -> Unit,
    onEndJourney: () -> Unit
) {
    val colors = NocturneTheme.colors

    val trackingStatusText = when {
        !hasLocationPermission -> "Permission missing"
        !isTrackingRunning -> "Tracking paused"
        journey.gpsStale -> "GPS signal delayed"
        else -> "Live tracking"
    }
    val trackingTone = when {
        !hasLocationPermission || !isTrackingRunning -> NocturneTone.ERROR
        journey.gpsStale -> NocturneTone.WARNING
        else -> NocturneTone.SUCCESS
    }

    val alarmStatusText = when {
        journey.snoozeTriggerAtMs > 0L -> if (isExactAlarmPermitted) "Snoozed" else "Snoozed · inexact"
        journey.alarmTriggered -> "Alarm fired"
        journey.targetScheduledAlarmMs > 0L -> if (isExactAlarmPermitted) "Alarm armed" else "Alarm inexact"
        else -> "Alarm pending"
    }

    NocturneSurfaceCard(
        containerColor = colors.surface,
        borderColor = colors.border,
        cornerRadius = NocturneTheme.radius.lg,
        contentPadding = PaddingValues(18.dp)
    ) {
        StatusLine(
            text = "$trackingStatusText · $alarmStatusText",
            tone = trackingTone,
            tintedBackground = false
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = journey.destinationName,
            style = MaterialTheme.typography.headlineMedium,
            color = colors.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Column {
                Text(
                    text = "ETA estimate",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.muted
                )
                Text(
                    text = if (journey.etaMinutesPoint > 0) {
                        "~${journey.etaMinutesPoint} min (${journey.etaMinutesLower}–${journey.etaMinutesUpper}m)"
                    } else {
                        "Estimating arrival"
                    },
                    style = NocturneNumericTypography.metricValue,
                    color = colors.ink
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "Wake buffer",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.muted
                )
                Text(
                    text = "${journey.wakeUpBufferMinutes}m prior",
                    style = NocturneNumericTypography.metricCaption.copy(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = colors.warnText
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            NocturneButton(
                text = "Live map",
                onClick = onOpenDashboard,
                icon = Icons.AutoMirrored.Filled.ArrowForward,
                minHeight = 48.dp,
                testTag = "open_dashboard_button",
                modifier = Modifier.weight(1f)
            )
            NocturneButton(
                text = "End",
                onClick = onEndJourney,
                isSoftDanger = true,
                minHeight = 48.dp,
                testTag = "home_end_journey_button",
                modifier = Modifier.width(92.dp)
            )
        }
    }
}

@Composable
private fun CurrentAddressSummaryRow(
    address: HumanReadableLocation,
    onRefresh: () -> Unit
) {
    val colors = NocturneTheme.colors
    val prefix = when (address.status) {
        LocationAddressStatus.LIVE_RESOLVED -> "Current area"
        LocationAddressStatus.CACHED_LAST_KNOWN -> "Last known area"
        LocationAddressStatus.RESOLVING -> "Locating"
        LocationAddressStatus.UNAVAILABLE -> "Location"
    }
    NocturneSurfaceCard(
        containerColor = colors.surfaceSubtle,
        borderColor = colors.border,
        cornerRadius = NocturneTheme.radius.md,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("home_current_location_card"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$prefix · ${address.primaryLabel}",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (address.secondaryLabel.isNotBlank()) {
                    Text(
                        text = address.secondaryLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .heightIn(min = 36.dp)
                    .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                    .clickable(role = Role.Button, onClick = onRefresh)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Refresh",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.accent
                )
            }
        }
    }
}

@Composable
internal fun RecentJourneyRow(journey: JourneyEntity) {
    val colors = NocturneTheme.colors
    val dateStr = remember(journey.startTimestamp) {
        SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()).format(Date(journey.startTimestamp))
    }
    val modeLabel = when (journey.transportMode.uppercase()) {
        "TRAIN" -> "Rail corridor"
        "CAR" -> "Road"
        else -> if (journey.routeDistanceSource == "MAPPED_ROUTE") "OSRM road" else "Bus"
    }
    val (statusLabel, dotColor, statusTextColor) = when (journey.status) {
        JourneyStatus.ACTIVE -> Triple("Live now", colors.ok, colors.okText)
        JourneyStatus.COMPLETED -> Triple("Completed", colors.ok, colors.okText)
        else -> Triple("Ended early", colors.muted.copy(alpha = 0.65f), colors.muted)
    }

    ActionRow(
        title = journey.destinationName,
        subtitle = "$dateStr · $modeLabel · ${journey.wakeUpBufferMinutes}m buffer",
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(
                            color = dotColor,
                            shape = CircleShape
                        )
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (journey.status != JourneyStatus.CANCELLED && journey.status != JourneyStatus.IDLE) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = statusTextColor
                )
            }
        }
    )
}
