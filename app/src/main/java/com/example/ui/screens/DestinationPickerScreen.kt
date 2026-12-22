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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.DestinationSearchState
import com.example.data.model.DestinationSuggestion
import com.example.data.model.DistanceSource
import com.example.data.model.RouteOption
import com.example.data.model.RouteSearchState
import com.example.data.model.TransitMode
import com.example.data.repository.RoutingRepository
import com.example.ui.components.ActionRow
import com.example.ui.components.BottomPanel
import com.example.ui.components.JourneyEndpoints
import com.example.ui.components.NocturneButton
import com.example.ui.components.NocturneHairlineDivider
import com.example.ui.components.NocturneScreenScaffoldBackground
import com.example.ui.components.NocturneScreenTopBar
import com.example.ui.components.NocturneTone
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusLine
import com.example.ui.theme.NocturneNumericTypography
import com.example.ui.theme.NocturneTheme
import com.example.ui.viewmodel.NocturneViewModel
import java.util.Locale

@Composable
fun DestinationPickerScreen(
    defaultBufferMinutes: Int,
    viewModel: NocturneViewModel,
    onBack: () -> Unit,
    onStartJourney: (
        destinationName: String,
        lat: Double,
        lon: Double,
        bufferMinutes: Int,
        circuityFactor: Double,
        distanceSource: String,
        routeSummary: String?
    ) -> Unit,
    onNavigateToReadiness: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = NocturneTheme.colors
    val spacing = NocturneTheme.spacing
    val focusManager = LocalFocusManager.current

    val searchQuery by viewModel.searchQuery.collectAsState()
    val searchState by viewModel.searchState.collectAsState()
    val routeSearchState by viewModel.routeSearchState.collectAsState()
    val selectedDestination by viewModel.selectedDestination.collectAsState()
    val selectedRoute by viewModel.selectedRoute.collectAsState()
    val isStarting by viewModel.isStartingJourney.collectAsState()

    var manualLat by remember { mutableStateOf("") }
    var manualLon by remember { mutableStateOf("") }
    var manualName by remember { mutableStateOf("") }
    var showManualCoords by remember { mutableStateOf(false) }
    var selectedBuffer by remember(defaultBufferMinutes) { mutableIntStateOf(defaultBufferMinutes) }

    val selectedOrigin by viewModel.selectedOrigin.collectAsState()
    val originStatusMessage by viewModel.originStatusMessage.collectAsState()
    val originSearchQuery by viewModel.originSearchQuery.collectAsState()
    val originSearchState by viewModel.originSearchState.collectAsState()
    val recentCachedPlaces by viewModel.recentCachedPlaces.collectAsState()
    val startJourneyError by viewModel.startJourneyError.collectAsState()

    var showOriginSearch by remember { mutableStateOf(false) }
    var showOriginManual by remember { mutableStateOf(false) }
    var originManualName by remember { mutableStateOf("") }
    var originManualLat by remember { mutableStateOf("") }
    var originManualLon by remember { mutableStateOf("") }

    val bufferOptions = com.example.data.repository.UserSettingsRepository.SUPPORTED_WAKE_UP_BUFFERS

    val parsedManualLat = manualLat.trim().toDoubleOrNull()
    val parsedManualLon = manualLon.trim().toDoubleOrNull()
    val hasValidManualTarget = manualName.isNotBlank() &&
        parsedManualLat != null && parsedManualLat in -90.0..90.0 &&
        parsedManualLon != null && parsedManualLon in -180.0..180.0

    val activeDest: DestinationSuggestion? = selectedDestination ?: if (hasValidManualTarget) {
        DestinationSuggestion(
            id = "manual_target",
            name = manualName.trim(),
            locality = String.format(Locale.US, "%.4f, %.4f", parsedManualLat, parsedManualLon),
            lat = parsedManualLat!!,
            lon = parsedManualLon!!,
            category = "Manual Coordinates",
            isLocalPreset = false
        )
    } else {
        null
    }

    NocturneScreenScaffoldBackground(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            NocturneScreenTopBar(
                title = "Plan journey",
                onBack = onBack,
                backTestTag = "picker_back_button",
                trailingContent = {
                    Box(
                        modifier = Modifier
                            .heightIn(min = NocturneTheme.sizes.minTouchTarget)
                            .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                            .clickable(role = Role.Button) { showManualCoords = !showManualCoords }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (showManualCoords) "Hide coords" else "Coordinates",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.accent
                        )
                    }
                }
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = spacing.screenMargin,
                    end = spacing.screenMargin,
                    top = 8.dp,
                    bottom = 16.dp
                ),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                // 1. Unified Origin -> Destination Endpoints Connector
                item {
                    JourneyEndpoints(
                        originContent = {
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "ORIGIN",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.muted
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = selectedOrigin?.let { "${it.name} · ${it.locality}" }
                                                ?: "Not set (destination-only tracking)",
                                            style = NocturneNumericTypography.metricCaption.copy(
                                                fontSize = 14.sp,
                                                fontWeight = if (selectedOrigin != null) FontWeight.SemiBold else FontWeight.Normal
                                            ),
                                            color = if (selectedOrigin != null) colors.ink else colors.muted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (selectedOrigin != null) {
                                            InlineTextAction(
                                                label = "Clear",
                                                color = colors.muted,
                                                onClick = { viewModel.setOrigin(null) }
                                            )
                                        }
                                        InlineTextAction(
                                            label = if (showOriginSearch) "Close" else "Change",
                                            color = colors.accent,
                                            testTag = "toggle_origin_search_button",
                                            onClick = { showOriginSearch = !showOriginSearch }
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(6.dp))

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CompactActionChip(
                                        text = "Use current GPS",
                                        icon = Icons.Default.Navigation,
                                        testTag = "capture_gps_origin_button",
                                        onClick = { viewModel.captureCurrentGpsOrigin() }
                                    )
                                }

                                if (!originStatusMessage.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = originStatusMessage!!,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.warnText
                                    )
                                }

                                if (showOriginSearch) {
                                    Spacer(modifier = Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = originSearchQuery,
                                        onValueChange = { viewModel.onOriginSearchQueryChanged(it) },
                                        placeholder = {
                                            Text(
                                                "Origin city, station, or lat, lon",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.muted
                                            )
                                        },
                                        trailingIcon = {
                                            if (originSearchQuery.isNotEmpty()) {
                                                IconButton(onClick = { viewModel.clearOriginSearch() }) {
                                                    Icon(
                                                        imageVector = Icons.Default.Clear,
                                                        contentDescription = "Clear origin search",
                                                        tint = colors.muted
                                                    )
                                                }
                                            }
                                        },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                        keyboardActions = KeyboardActions(onSearch = {
                                            focusManager.clearFocus()
                                            viewModel.submitOriginSearch()
                                        }),
                                        shape = RoundedCornerShape(NocturneTheme.radius.sm),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("origin_search_input"),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = colors.accent,
                                            unfocusedBorderColor = colors.border,
                                            focusedTextColor = colors.ink,
                                            unfocusedTextColor = colors.ink
                                        )
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        NocturneButton(
                                            text = "Search OSM",
                                            onClick = {
                                                focusManager.clearFocus()
                                                viewModel.submitOriginSearch()
                                            },
                                            minHeight = 48.dp,
                                            modifier = Modifier.weight(1f)
                                        )
                                        NocturneButton(
                                            text = if (showOriginManual) "Hide coords" else "Manual coords",
                                            onClick = { showOriginManual = !showOriginManual },
                                            isSecondary = true,
                                            minHeight = 48.dp,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }

                                    when (val oState = originSearchState) {
                                        is DestinationSearchState.Searching -> {
                                            Spacer(modifier = Modifier.height(8.dp))
                                            Text(
                                                text = "Searching origin cache & OpenStreetMap...",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.muted
                                            )
                                        }
                                        is DestinationSearchState.Success -> {
                                            Spacer(modifier = Modifier.height(8.dp))
                                            if (!oState.notice.isNullOrBlank()) {
                                                Text(
                                                    text = oState.notice,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = colors.warnText
                                                )
                                            }
                                            oState.suggestions.take(4).forEach { sug ->
                                                SuggestionActionRow(
                                                    suggestion = sug,
                                                    isSelected = selectedOrigin?.name == sug.name && selectedOrigin?.lat == sug.lat,
                                                    onSelect = {
                                                        viewModel.setOrigin(sug)
                                                        showOriginSearch = false
                                                        focusManager.clearFocus()
                                                    }
                                                )
                                            }
                                        }
                                        is DestinationSearchState.NoResults -> {
                                            Spacer(modifier = Modifier.height(8.dp))
                                            Text(
                                                text = "No cached/OSM origin matched \"${oState.query}\". Tap Search OSM or enter manual coordinates.",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.warnText
                                            )
                                        }
                                        is DestinationSearchState.Error -> {
                                            Spacer(modifier = Modifier.height(8.dp))
                                            Text(
                                                text = oState.message,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.warnText
                                            )
                                        }
                                        is DestinationSearchState.Idle -> {}
                                    }

                                    if (showOriginManual) {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        OutlinedTextField(
                                            value = originManualName,
                                            onValueChange = { originManualName = it },
                                            label = { Text("Origin name") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth(),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = colors.accent,
                                                unfocusedBorderColor = colors.border,
                                                focusedTextColor = colors.ink,
                                                unfocusedTextColor = colors.ink
                                            )
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedTextField(
                                                value = originManualLat,
                                                onValueChange = { originManualLat = it },
                                                label = { Text("Lat") },
                                                singleLine = true,
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                                modifier = Modifier.weight(1f),
                                                colors = OutlinedTextFieldDefaults.colors(
                                                    focusedBorderColor = colors.accent,
                                                    unfocusedBorderColor = colors.border,
                                                    focusedTextColor = colors.ink,
                                                    unfocusedTextColor = colors.ink
                                                )
                                            )
                                            OutlinedTextField(
                                                value = originManualLon,
                                                onValueChange = { originManualLon = it },
                                                label = { Text("Lon") },
                                                singleLine = true,
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                                modifier = Modifier.weight(1f),
                                                colors = OutlinedTextFieldDefaults.colors(
                                                    focusedBorderColor = colors.accent,
                                                    unfocusedBorderColor = colors.border,
                                                    focusedTextColor = colors.ink,
                                                    unfocusedTextColor = colors.ink
                                                )
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(8.dp))
                                        NocturneButton(
                                            text = "Apply manual origin",
                                            onClick = {
                                                val lat = originManualLat.trim().toDoubleOrNull()
                                                val lon = originManualLon.trim().toDoubleOrNull()
                                                if (originManualName.isNotBlank() && lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
                                                    viewModel.setOrigin(
                                                        DestinationSuggestion(
                                                            id = "manual_origin",
                                                            name = originManualName.trim(),
                                                            locality = String.format(Locale.US, "%.4f, %.4f", lat, lon),
                                                            lat = lat,
                                                            lon = lon,
                                                            category = "Manual Coordinates",
                                                            isLocalPreset = false
                                                        )
                                                    )
                                                    showOriginSearch = false
                                                    focusManager.clearFocus()
                                                }
                                            },
                                            isSecondary = true,
                                            minHeight = 48.dp,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        },
                        destinationContent = {
                            Column {
                                Text(
                                    text = "DESTINATION",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.muted
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = searchQuery,
                                        onValueChange = { viewModel.onSearchQueryChanged(it) },
                                        placeholder = {
                                            Text(
                                                "Search city or station",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.muted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Default.Search,
                                                contentDescription = "Search",
                                                tint = colors.accent,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        },
                                        trailingIcon = {
                                            if (searchQuery.isNotEmpty()) {
                                                IconButton(onClick = { viewModel.clearSearch() }) {
                                                    Icon(
                                                        imageVector = Icons.Default.Clear,
                                                        contentDescription = "Clear search",
                                                        tint = colors.muted
                                                    )
                                                }
                                            }
                                        },
                                        singleLine = true,
                                        shape = RoundedCornerShape(NocturneTheme.radius.sm),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                        keyboardActions = KeyboardActions(onSearch = {
                                            focusManager.clearFocus()
                                            viewModel.submitDestinationSearch()
                                        }),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("destination_search_input"),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = colors.accent,
                                            unfocusedBorderColor = colors.border,
                                            focusedTextColor = colors.ink,
                                            unfocusedTextColor = colors.ink
                                        )
                                    )
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 52.dp)
                                            .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                                            .background(colors.surfaceSubtle)
                                            .clickable(role = Role.Button) {
                                                focusManager.clearFocus()
                                                viewModel.submitDestinationSearch()
                                            }
                                            .padding(horizontal = 12.dp)
                                            .testTag("destination_search_submit_button"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "Search OSM",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = colors.accent
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Typing filters local Room cache · Tap Search OSM to query OpenStreetMap (max 1/s)",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.5.sp),
                                    color = colors.muted
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                            }
                        }
                    )
                }

                // 2. Improved Selected Destination Summary Strip (reduces guesswork and clutter)
                if (activeDest != null) {
                    item {
                        NocturneHairlineDivider()
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (activeDest.isLocalPreset) "SELECTED HUB" else "SELECTED DESTINATION",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.accent
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = activeDest.name,
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = colors.ink,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "${activeDest.locality} · ${activeDest.category}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.muted,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "%.4f° N, %.4f° E",
                                        activeDest.lat,
                                        activeDest.lon
                                    ),
                                    style = NocturneNumericTypography.technicalCode,
                                    color = colors.muted
                                )
                            }
                            if (selectedDestination != null) {
                                InlineTextAction(
                                    label = "Change",
                                    color = colors.accent,
                                    onClick = { viewModel.clearSearch() }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                    }
                }

                // 3. Destination Search Results / Cached Places / Hubs
                when (val state = searchState) {
                    is DestinationSearchState.Searching -> {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = colors.accent,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "Searching Room cache & OpenStreetMap...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.muted
                                )
                            }
                        }
                    }

                    is DestinationSearchState.Success -> {
                        item {
                            SectionHeader(
                                title = if (state.isFromCache) "Cached & local results" else "OpenStreetMap results",
                                trailing = "${state.suggestions.size} matches"
                            )
                            if (!state.notice.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                StatusLine(
                                    text = state.notice,
                                    tone = NocturneTone.WARNING
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            NocturneHairlineDivider()
                        }
                        items(state.suggestions) { suggestion ->
                            val isSelected = selectedDestination?.name == suggestion.name && selectedDestination?.lat == suggestion.lat
                            SuggestionActionRow(
                                suggestion = suggestion,
                                isSelected = isSelected,
                                onSelect = {
                                    viewModel.selectDestination(suggestion)
                                    manualName = suggestion.name
                                    manualLat = suggestion.lat.toString()
                                    manualLon = suggestion.lon.toString()
                                    focusManager.clearFocus()
                                }
                            )
                        }
                    }

                    is DestinationSearchState.NoResults -> {
                        item {
                            StatusLine(
                                text = "No local match for \"${state.query}\" — tap Search OSM or enter coordinates.",
                                tone = NocturneTone.WARNING,
                                actionLabel = "Search OSM",
                                onActionClick = {
                                    focusManager.clearFocus()
                                    viewModel.submitDestinationSearch()
                                }
                            )
                        }
                    }

                    is DestinationSearchState.Error -> {
                        item {
                            StatusLine(
                                text = state.message,
                                tone = NocturneTone.WARNING,
                                actionLabel = "Retry",
                                onActionClick = { viewModel.submitDestinationSearch() }
                            )
                        }
                    }

                    is DestinationSearchState.Idle -> {
                        if (activeDest == null) {
                            if (recentCachedPlaces.isNotEmpty()) {
                                item {
                                    SectionHeader(
                                        title = "Recent cached places",
                                        trailing = "${recentCachedPlaces.size} offline"
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    NocturneHairlineDivider()
                                }
                                items(recentCachedPlaces) { cached ->
                                    SuggestionActionRow(
                                        suggestion = cached,
                                        isSelected = false,
                                        onSelect = {
                                            viewModel.selectDestination(cached)
                                            manualName = cached.name
                                            manualLat = cached.lat.toString()
                                            manualLon = cached.lon.toString()
                                        }
                                    )
                                }
                            }
                            item {
                                Spacer(modifier = Modifier.height(16.dp))
                                SectionHeader(title = "Popular transit destinations")
                                Spacer(modifier = Modifier.height(6.dp))
                                NocturneHairlineDivider()
                            }
                            items(RoutingRepository.PRESET_TRANSIT_STATIONS.take(6)) { preset ->
                                SuggestionActionRow(
                                    suggestion = preset,
                                    isSelected = false,
                                    onSelect = {
                                        viewModel.selectDestination(preset)
                                        manualName = preset.name
                                        manualLat = preset.lat.toString()
                                        manualLon = preset.lon.toString()
                                    }
                                )
                            }
                        }
                    }
                }

                // 4. Corridors & Honest Provenance
                if (activeDest != null) {
                    item {
                        NocturneHairlineDivider()
                        Spacer(modifier = Modifier.height(14.dp))
                        SectionHeader(
                            title = "Corridors & provenance",
                            trailing = "Verify route type"
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    when (val routeState = routeSearchState) {
                        is RouteSearchState.Loading -> {
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = colors.accent,
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "Checking OSRM road corridor & OSM rail track...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.muted
                                    )
                                }
                            }
                        }

                        is RouteSearchState.Success -> {
                            items(routeState.routes) { route ->
                                val isSelected = selectedRoute?.id == route.id
                                CorridorSelectionRow(
                                    route = route,
                                    isSelected = isSelected,
                                    onSelect = { viewModel.selectRoute(route) }
                                )
                            }
                        }

                        is RouteSearchState.Error -> {
                            item {
                                StatusLine(
                                    text = "${routeState.message} Using local circuity estimate.",
                                    tone = NocturneTone.WARNING,
                                    actionLabel = "Retry",
                                    onActionClick = { viewModel.retryRouteSearch() }
                                )
                            }
                        }

                        is RouteSearchState.Empty -> {
                            item {
                                Text(
                                    text = routeState.reason,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.muted
                                )
                            }
                        }

                        is RouteSearchState.Idle -> {
                            item {
                                NocturneButton(
                                    text = "Calculate corridor routes",
                                    onClick = { viewModel.retryRouteSearch() },
                                    isSecondary = true,
                                    minHeight = 48.dp,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    // 5. Wake-Up Buffer Segmented Strip (tight rhythm directly beneath corridors)
                    item {
                        Spacer(modifier = Modifier.height(6.dp))
                        NocturneHairlineDivider()
                        Spacer(modifier = Modifier.height(14.dp))
                        SectionHeader(
                            title = "Wake-up buffer",
                            trailing = "$selectedBuffer min prior"
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            bufferOptions.forEach { buffer ->
                                val isSelected = buffer == selectedBuffer
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                                        .background(if (isSelected) colors.primaryActionBg else colors.surfaceSubtle)
                                        .semantics { selected = isSelected }
                                        .clickable(role = Role.RadioButton) { selectedBuffer = buffer },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "${buffer}m",
                                        style = NocturneNumericTypography.metricCaption.copy(
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = if (isSelected) colors.primaryActionFg else colors.ink
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                    }
                }

                // 6. Compact Manual Coordinates Expandable Row (keeps layout balanced with zero dead space)
                item {
                    NocturneHairlineDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button) { showManualCoords = !showManualCoords }
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Manual destination coordinates",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.muted
                        )
                        Icon(
                            imageVector = if (showManualCoords) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (showManualCoords) "Hide manual coordinates" else "Show manual coordinates",
                            tint = colors.muted
                        )
                    }
                }

                if (showManualCoords) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = manualName,
                                onValueChange = { manualName = it },
                                label = { Text("Destination name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = colors.accent,
                                    unfocusedBorderColor = colors.border,
                                    focusedTextColor = colors.ink,
                                    unfocusedTextColor = colors.ink
                                )
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = manualLat,
                                    onValueChange = { manualLat = it },
                                    label = { Text("Latitude") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier.weight(1f),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = colors.accent,
                                        unfocusedBorderColor = colors.border,
                                        focusedTextColor = colors.ink,
                                        unfocusedTextColor = colors.ink
                                    )
                                )
                                OutlinedTextField(
                                    value = manualLon,
                                    onValueChange = { manualLon = it },
                                    label = { Text("Longitude") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier.weight(1f),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = colors.accent,
                                        unfocusedBorderColor = colors.border,
                                        focusedTextColor = colors.ink,
                                        unfocusedTextColor = colors.ink
                                    )
                                )
                            }
                            NocturneButton(
                                text = "Apply manual destination",
                                onClick = {
                                    if (hasValidManualTarget) {
                                        viewModel.selectDestination(
                                            DestinationSuggestion(
                                                id = "manual_target",
                                                name = manualName.trim(),
                                                locality = String.format(Locale.US, "%.4f, %.4f", parsedManualLat, parsedManualLon),
                                                lat = parsedManualLat!!,
                                                lon = parsedManualLon!!,
                                                category = "Manual Coordinates",
                                                isLocalPreset = false
                                            )
                                        )
                                        focusManager.clearFocus()
                                    }
                                },
                                enabled = hasValidManualTarget,
                                isSecondary = true,
                                minHeight = 48.dp,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            // 7. Sticky BottomPanel Pinned Cleanly Above System Navigation & Keyboard
            val finalDestName = activeDest?.name?.trim()?.take(100) ?: ""
            val finalLat = activeDest?.lat ?: Double.NaN
            val finalLon = activeDest?.lon ?: Double.NaN
            val canStart = activeDest != null &&
                finalDestName.isNotBlank() &&
                !finalLat.isNaN() && finalLat in -90.0..90.0 &&
                !finalLon.isNaN() && finalLon in -180.0..180.0 &&
                !isStarting

            val effectiveCircuity = selectedRoute?.mode?.circuityFactor ?: 1.25
            val effectiveSource = selectedRoute?.distanceSource?.name ?: DistanceSource.ESTIMATED_ROUTE.name
            val effectiveSummary = selectedRoute?.summary

            BottomPanel(handleIme = true) {
                if (!startJourneyError.isNullOrBlank()) {
                    StatusLine(
                        text = startJourneyError!!,
                        tone = NocturneTone.WARNING,
                        actionLabel = if (startJourneyError!!.contains("permission", ignoreCase = true)) "Readiness" else null,
                        onActionClick = if (startJourneyError!!.contains("permission", ignoreCase = true)) onNavigateToReadiness else null
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }

                if (activeDest != null) {
                    val basisSummary = when {
                        selectedRoute?.mode == TransitMode.RAIL_CORRIDOR && selectedRoute?.distanceSource == DistanceSource.MAPPED_ROUTE ->
                            "OSM rail · ${(selectedRoute!!.distanceKm * 10).toInt() / 10.0} km"
                        selectedRoute?.distanceSource == DistanceSource.MAPPED_ROUTE ->
                            "OSRM road · ${(selectedRoute!!.distanceKm * 10).toInt() / 10.0} km"
                        selectedRoute != null ->
                            "${selectedRoute!!.mode.label} · ${(selectedRoute!!.distanceKm * 10).toInt() / 10.0} km"
                        else -> "Destination-only"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = activeDest.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "$basisSummary · ${selectedBuffer}m alarm",
                            style = NocturneNumericTypography.metricCaption,
                            color = colors.muted,
                            maxLines = 1
                        )
                    }
                }

                NocturneButton(
                    text = if (isStarting) "Initializing journey..." else "Start active tracking",
                    onClick = {
                        if (canStart) {
                            onStartJourney(
                                finalDestName,
                                finalLat,
                                finalLon,
                                selectedBuffer,
                                effectiveCircuity,
                                effectiveSource,
                                effectiveSummary
                            )
                        }
                    },
                    enabled = canStart,
                    icon = Icons.Default.PlayArrow,
                    testTag = "start_active_journey_button",
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun InlineTextAction(
    label: String,
    color: Color,
    onClick: () -> Unit,
    testTag: String? = null
) {
    Box(
        modifier = Modifier
            .heightIn(min = NocturneTheme.sizes.minTouchTarget)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .clip(RoundedCornerShape(NocturneTheme.radius.sm))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = color
        )
    }
}

@Composable
private fun CompactActionChip(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    testTag: String,
    onClick: () -> Unit
) {
    val colors = NocturneTheme.colors
    Surface(
        shape = RoundedCornerShape(NocturneTheme.radius.sm),
        color = colors.surfaceSubtle,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag(testTag)
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink
            )
        }
    }
}

@Composable
private fun SuggestionActionRow(
    suggestion: DestinationSuggestion,
    isSelected: Boolean,
    onSelect: () -> Unit
) {
    val colors = NocturneTheme.colors
    val sourceLabel = when {
        suggestion.isLocalPreset -> "Hub"
        suggestion.category.contains("Cache", ignoreCase = true) -> "Cached"
        suggestion.category.contains("Manual", ignoreCase = true) -> "Manual"
        else -> "OSM"
    }

    ActionRow(
        title = suggestion.name,
        subtitle = "${suggestion.locality} · ${suggestion.category}",
        onClick = onSelect,
        modifier = Modifier.semantics { selected = isSelected },
        trailing = {
            Text(
                text = if (isSelected) "Selected" else sourceLabel,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                ),
                color = if (isSelected) colors.accent else colors.muted
            )
        }
    )
}

@Composable
private fun CorridorSelectionRow(
    route: RouteOption,
    isSelected: Boolean,
    onSelect: () -> Unit
) {
    val colors = NocturneTheme.colors
    val hrs = route.durationMinutes / 60
    val mins = route.durationMinutes % 60
    val durationLabel = if (hrs > 0) "~${hrs}h ${mins}m" else "~${mins}m"
    val distLabel = "${(route.distanceKm * 10).toInt() / 10.0} km"

    val provenanceCaption = route.warningNotice ?: when {
        route.mode == TransitMode.RAIL_CORRIDOR && route.distanceSource == DistanceSource.MAPPED_ROUTE ->
            "Verified OpenStreetMap railway track corridor."
        route.mode == TransitMode.RAIL_CORRIDOR ->
            "Verified OSM rail corridor unavailable; road routes are never used for rail."
        route.distanceSource == DistanceSource.MAPPED_ROUTE ->
            "Estimated OSRM road network; operator stops & detours may vary."
        else ->
            "Conservative circuity corridor estimate; deviation detection disabled."
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (isSelected) colors.surface else Color.Transparent)
                .then(
                    if (isSelected) {
                        Modifier.border(
                            NocturneTheme.borders.hairline,
                            colors.border,
                            RoundedCornerShape(10.dp)
                        )
                    } else {
                        Modifier
                    }
                )
                .semantics { selected = isSelected }
                .clickable(role = Role.RadioButton, onClick = onSelect)
                .padding(horizontal = if (isSelected) 12.dp else 0.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isSelected) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .height(34.dp)
                        .background(colors.accent, RoundedCornerShape(2.dp))
                )
                Spacer(modifier = Modifier.width(10.dp))
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = route.mode.label,
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (isSelected) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Selected",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.accent,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "$distLabel · $durationLabel",
                        style = NocturneNumericTypography.metricCaption.copy(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = if (isSelected) colors.ink else colors.muted,
                        maxLines = 1
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = provenanceCaption,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                    color = colors.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (!isSelected) {
            NocturneHairlineDivider()
        }
    }
}
