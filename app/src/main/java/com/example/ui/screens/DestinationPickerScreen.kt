package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.DirectionsRailway
import androidx.compose.material.icons.filled.DirectionsTransit
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.DestinationSearchState
import com.example.data.model.DestinationSuggestion
import com.example.data.model.DistanceSource
import com.example.data.model.RouteOption
import com.example.data.model.RouteSearchState
import com.example.data.model.TransitMode
import com.example.data.repository.RoutingRepository
import com.example.ui.components.DraftingGridBackground
import com.example.ui.components.HardShadowBox
import com.example.ui.components.PerforatedTicketSlip
import com.example.ui.components.TactileButton
import com.example.ui.components.TricolorStripe
import com.example.ui.theme.NocturneTheme
import com.example.ui.viewmodel.NocturneViewModel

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
    modifier: Modifier = Modifier
) {
    val theme = NocturneTheme.colors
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
    var selectedBuffer by remember { mutableIntStateOf(defaultBufferMinutes) }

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

    val bufferOptions = listOf(15, 20, 30, 45, 60)

    DraftingGridBackground(modifier = modifier) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(theme.surface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("picker_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = theme.ink
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Column {
                    Text(
                        text = "Where are you headed?",
                        color = theme.ink,
                        fontSize = 17.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp
                    )
                    Text(
                        text = "TARGET CALIBRATION & ROUTE DISCOVERY",
                        color = theme.muted,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            TricolorStripe()

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 0. Origin Selection (Optional GPS or Hub; never hardcoded)
                item {
                    HardShadowBox(backgroundColor = theme.surface) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "ORIGIN POINT (OPTIONAL)",
                                    color = theme.muted,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                                if (selectedOrigin != null) {
                                    Text(
                                        text = "CLEAR",
                                        color = theme.warnText,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.clickable { viewModel.setOrigin(null) }
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = selectedOrigin?.let { "${it.name} (${it.locality})" }
                                    ?: "Not set — destination-only tracking or tap below to capture current GPS.",
                                color = if (selectedOrigin != null) theme.ink else theme.muted,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            if (!originStatusMessage.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = originStatusMessage!!,
                                    color = theme.warnText,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TactileButton(
                                    text = "CURRENT GPS",
                                    onClick = { viewModel.captureCurrentGpsOrigin() },
                                    isSecondary = true,
                                    icon = Icons.Default.Navigation,
                                    testTag = "capture_gps_origin_button",
                                    minHeight = 40.dp,
                                    modifier = Modifier.weight(1f)
                                )
                                TactileButton(
                                    text = if (showOriginSearch) "HIDE ORIGIN" else "SEARCH ORIGIN",
                                    onClick = { showOriginSearch = !showOriginSearch },
                                    isSecondary = true,
                                    icon = Icons.Default.Search,
                                    testTag = "toggle_origin_search_button",
                                    minHeight = 40.dp,
                                    modifier = Modifier.weight(1f)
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
                                            fontSize = 12.sp,
                                            color = theme.muted
                                        )
                                    },
                                    trailingIcon = {
                                        if (originSearchQuery.isNotEmpty()) {
                                            IconButton(onClick = { viewModel.clearOriginSearch() }) {
                                                Icon(
                                                    imageVector = Icons.Default.Clear,
                                                    contentDescription = "Clear origin search",
                                                    tint = theme.muted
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
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("origin_search_input"),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = theme.navy,
                                        unfocusedBorderColor = theme.border
                                    )
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    TactileButton(
                                        text = "SEARCH OSM",
                                        onClick = {
                                            focusManager.clearFocus()
                                            viewModel.submitOriginSearch()
                                        },
                                        minHeight = 38.dp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TactileButton(
                                        text = if (showOriginManual) "HIDE COORDS" else "MANUAL COORDS",
                                        onClick = { showOriginManual = !showOriginManual },
                                        isSecondary = true,
                                        minHeight = 38.dp,
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                when (val oState = originSearchState) {
                                    is DestinationSearchState.Searching -> {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = "Searching origin cache & Nominatim...",
                                            color = theme.muted,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    is DestinationSearchState.Success -> {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        if (!oState.notice.isNullOrBlank()) {
                                            Text(
                                                text = oState.notice,
                                                color = theme.warnText,
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                        }
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            oState.suggestions.take(4).forEach { sug ->
                                                SuggestionItemCard(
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
                                    }
                                    is DestinationSearchState.NoResults -> {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = "No cached/OSM origin matched \"${oState.query}\". Press SEARCH OSM or enter manual coordinates.",
                                            color = theme.warnText,
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    is DestinationSearchState.Error -> {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = oState.message,
                                            color = theme.warnText,
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    is DestinationSearchState.Idle -> {}
                                }

                                if (showOriginManual) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    OutlinedTextField(
                                        value = originManualName,
                                        onValueChange = { originManualName = it },
                                        label = { Text("Origin Name") },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedTextField(
                                            value = originManualLat,
                                            onValueChange = { originManualLat = it },
                                            label = { Text("Origin Lat") },
                                            modifier = Modifier.weight(1f)
                                        )
                                        OutlinedTextField(
                                            value = originManualLon,
                                            onValueChange = { originManualLon = it },
                                            label = { Text("Origin Lon") },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    TactileButton(
                                        text = "APPLY MANUAL ORIGIN",
                                        onClick = {
                                            val lat = originManualLat.trim().toDoubleOrNull()
                                            val lon = originManualLon.trim().toDoubleOrNull()
                                            if (originManualName.isNotBlank() && lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
                                                viewModel.setOrigin(
                                                    DestinationSuggestion(
                                                        id = "manual_origin",
                                                        name = originManualName.trim(),
                                                        locality = String.format("%.4f, %.4f", lat, lon),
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
                                        minHeight = 38.dp,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }

                // 1. Destination Search Box
                item {
                    HardShadowBox(backgroundColor = theme.surface) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "DESTINATION SEARCH",
                                color = theme.muted,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            )
                            Spacer(modifier = Modifier.height(8.dp))

                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { viewModel.onSearchQueryChanged(it) },
                                placeholder = {
                                    Text(
                                        "Search station, city or destination",
                                        fontSize = 13.sp,
                                        color = theme.muted
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = "Search",
                                        tint = theme.navy
                                    )
                                },
                                trailingIcon = {
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { viewModel.clearSearch() }) {
                                            Icon(
                                                imageVector = Icons.Default.Clear,
                                                contentDescription = "Clear search",
                                                tint = theme.muted
                                            )
                                        }
                                    }
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = {
                                    focusManager.clearFocus()
                                    viewModel.submitDestinationSearch()
                                }),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("destination_search_input"),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = theme.navy,
                                    unfocusedBorderColor = theme.border
                                )
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Typing filters local cache; Search queries OSM Nominatim (max 1/s).",
                                    color = theme.muted,
                                    fontSize = 9.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                TactileButton(
                                    text = "SEARCH",
                                    onClick = {
                                        focusManager.clearFocus()
                                        viewModel.submitDestinationSearch()
                                    },
                                    testTag = "destination_search_submit_button",
                                    minHeight = 36.dp,
                                    modifier = Modifier.width(108.dp)
                                )
                            }
                        }
                    }
                }

                // 2. Search Results / Suggestions Drawer
                when (val state = searchState) {
                    is DestinationSearchState.Searching -> {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = theme.navy,
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "Searching Room cache & OpenStreetMap...",
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = theme.muted
                                    )
                                }
                            }
                        }
                    }

                    is DestinationSearchState.Success -> {
                        item {
                            Column {
                                Text(
                                    text = if (state.isFromCache) {
                                        "CACHED & LOCAL RESULTS (${state.suggestions.size})"
                                    } else {
                                        "SEARCH RESULTS (${state.suggestions.size})"
                                    },
                                    color = theme.muted,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                                if (!state.notice.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = state.notice,
                                        color = theme.warnText,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                        items(state.suggestions) { suggestion ->
                            val isSelected = selectedDestination?.name == suggestion.name && selectedDestination?.lat == suggestion.lat
                            SuggestionItemCard(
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
                            HardShadowBox(backgroundColor = theme.surface) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Text(
                                        text = "NO MATCHING PLACES FOUND",
                                        color = theme.warnText,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "No cached hub or result matched \"${state.query}\". Tap SEARCH OSM above to query OpenStreetMap, or enter manual GPS coordinates below.",
                                        color = theme.muted,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    TactileButton(
                                        text = "SEARCH OPENSTREETMAP",
                                        onClick = {
                                            focusManager.clearFocus()
                                            viewModel.submitDestinationSearch()
                                        },
                                        isSecondary = true,
                                        minHeight = 38.dp,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }

                    is DestinationSearchState.Idle -> {
                        if (selectedDestination == null) {
                            if (recentCachedPlaces.isNotEmpty()) {
                                item {
                                    Text(
                                        text = "RECENT CACHED SEARCHES (${recentCachedPlaces.size})",
                                        color = theme.muted,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                items(recentCachedPlaces) { cached ->
                                    SuggestionItemCard(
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
                                Text(
                                    text = "POPULAR TRANSIT DESTINATIONS",
                                    color = theme.muted,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            items(RoutingRepository.PRESET_TRANSIT_STATIONS.take(6)) { preset ->
                                SuggestionItemCard(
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

                    is DestinationSearchState.Error -> {
                        item {
                            HardShadowBox(backgroundColor = theme.surface) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Text(
                                        text = "GEOCODING UNAVAILABLE",
                                        color = theme.warnText,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = state.message,
                                        color = theme.muted,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    TactileButton(
                                        text = "RETRY SEARCH",
                                        onClick = { viewModel.submitDestinationSearch() },
                                        isSecondary = true,
                                        minHeight = 38.dp,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }

                // 3. Selected Target & Route Discovery Section
                val parsedManualLat = manualLat.trim().toDoubleOrNull()
                val parsedManualLon = manualLon.trim().toDoubleOrNull()
                val hasValidManualTarget = manualName.isNotBlank() &&
                    parsedManualLat != null && parsedManualLat in -90.0..90.0 &&
                    parsedManualLon != null && parsedManualLon in -180.0..180.0

                val activeDest: DestinationSuggestion? = selectedDestination ?: if (hasValidManualTarget) {
                    DestinationSuggestion(
                        id = "manual_target",
                        name = manualName.trim(),
                        locality = String.format("%.4f, %.4f", parsedManualLat, parsedManualLon),
                        lat = parsedManualLat!!,
                        lon = parsedManualLon!!,
                        category = "Manual Coordinates",
                        isLocalPreset = false
                    )
                } else {
                    null
                }

                item {
                    PerforatedTicketSlip {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Place,
                                        contentDescription = null,
                                        tint = theme.navy,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "TARGET DESTINATION",
                                        color = theme.ink,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                if (activeDest != null) {
                                    Box(
                                        modifier = Modifier
                                            .background(theme.navyDeep, RoundedCornerShape(2.dp))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = if (activeDest.isLocalPreset) "PRESET HUB" else "CUSTOM TARGET",
                                            color = Color.White,
                                            fontSize = 9.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            if (activeDest != null) {
                                Text(
                                    text = activeDest.name,
                                    color = theme.ink,
                                    fontSize = 17.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${activeDest.locality} • ${activeDest.category}",
                                    color = theme.muted,
                                    fontSize = 12.sp
                                )
                                Text(
                                    text = "Coordinates: ${String.format("%.4f", activeDest.lat)}, ${String.format("%.4f", activeDest.lon)}",
                                    color = theme.warnText,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            } else {
                                Text(
                                    text = "NO DESTINATION SELECTED",
                                    color = theme.warnText,
                                    fontSize = 14.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Search above, select a transit hub, or enter valid manual coordinates below.",
                                    color = theme.muted,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }

                // 4. Transit Route Options
                item {
                    Text(
                        text = "TRANSIT ROUTE SELECTION & REFERENCE DATA",
                        color = theme.muted,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }

                when (val routeState = routeSearchState) {
                    is RouteSearchState.Loading -> {
                        item {
                            HardShadowBox(backgroundColor = theme.surface) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        color = theme.navy,
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = "DISCOVERING TRANSIT CORRIDORS...",
                                            color = theme.ink,
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "Computing corridor options & local route cache.",
                                            color = theme.muted,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                        }
                    }

                    is RouteSearchState.Success -> {
                        items(routeState.routes) { route ->
                            val isSelected = selectedRoute?.id == route.id
                            RouteOptionCard(
                                route = route,
                                isSelected = isSelected,
                                onSelect = { viewModel.selectRoute(route) }
                            )
                        }
                    }

                    is RouteSearchState.Error -> {
                        item {
                            HardShadowBox(backgroundColor = theme.surface) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Text(
                                        text = "ROUTING LOOKUP DEGRADED",
                                        color = theme.warnText,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "${routeState.message} Defaulting to local corridor circuity heuristic.",
                                        color = theme.muted,
                                        fontSize = 11.sp
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    TactileButton(
                                        text = "RETRY ROUTING",
                                        onClick = { viewModel.retryRouteSearch() },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }

                    is RouteSearchState.Empty -> {
                        item {
                            Text(
                                text = routeState.reason,
                                color = theme.muted,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    is RouteSearchState.Idle -> {
                        item {
                            TactileButton(
                                text = "CALCULATE CORRIDOR ROUTES",
                                onClick = { viewModel.retryRouteSearch() },
                                icon = Icons.AutoMirrored.Filled.AltRoute,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                // 5. Route Preview & Milestone Summary
                val currentRoute = selectedRoute
                if (currentRoute != null) {
                    item {
                        HardShadowBox(backgroundColor = theme.surface) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Navigation,
                                        contentDescription = null,
                                        tint = theme.navy,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "CORRIDOR PREVIEW & REFERENCE SUMMARY",
                                        color = theme.ink,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column {
                                        Text(text = "TOTAL ROUTE DISTANCE", color = theme.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                        Text(
                                            text = "${(currentRoute.distanceKm * 10).toInt() / 10.0} km",
                                            color = theme.ink,
                                            fontSize = 15.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Column {
                                        Text(text = "ESTIMATED DURATION", color = theme.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                        val hrs = currentRoute.durationMinutes / 60
                                        val mins = currentRoute.durationMinutes % 60
                                        Text(
                                            text = if (hrs > 0) "${hrs}h ${mins}m" else "${mins}m",
                                            color = theme.warnText,
                                            fontSize = 15.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Info,
                                        contentDescription = null,
                                        tint = theme.muted,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = currentRoute.warningNotice ?: "Reference route models highway network contours.",
                                        color = theme.muted,
                                        fontSize = 10.sp,
                                        lineHeight = 13.sp
                                    )
                                }
                            }
                        }
                    }
                }

                // 6. Wake-Up Buffer Setting
                item {
                    PerforatedTicketSlip {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Alarm,
                                        contentDescription = null,
                                        tint = theme.warnText,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "WAKE-UP BUFFER",
                                        color = theme.ink,
                                        fontSize = 13.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    text = "$selectedBuffer MIN PRIOR",
                                    color = theme.warnText,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Text(
                                text = "How far before arrival should the alarm alert you? 30 minutes is standard for luggage packing and disembarking.",
                                color = theme.muted,
                                fontSize = 12.sp,
                                lineHeight = 16.sp
                            )

                            Spacer(modifier = Modifier.height(12.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                bufferOptions.forEach { buffer ->
                                    val isSelected = buffer == selectedBuffer
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(40.dp)
                                            .background(
                                                if (isSelected) theme.navy else theme.bg,
                                                RoundedCornerShape(2.dp)
                                            )
                                            .border(
                                                1.5.dp,
                                                if (isSelected) theme.navyDeep else theme.border,
                                                RoundedCornerShape(2.dp)
                                            )
                                            .clickable { selectedBuffer = buffer },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "${buffer}m",
                                            color = if (isSelected) Color.White else theme.ink,
                                            fontSize = 13.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 7. Manual Coordinates Accordion Toggle
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showManualCoords = !showManualCoords }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (showManualCoords) "▲ HIDE MANUAL COORDINATE INPUT" else "▼ ADVANCED MANUAL COORDINATES",
                            color = theme.muted,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                if (showManualCoords) {
                    item {
                        HardShadowBox(backgroundColor = theme.surface) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                OutlinedTextField(
                                    value = manualName,
                                    onValueChange = { manualName = it },
                                    label = { Text("Destination Name") },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = theme.navy,
                                        unfocusedBorderColor = theme.border
                                    )
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = manualLat,
                                        onValueChange = { manualLat = it },
                                        label = { Text("Latitude") },
                                        modifier = Modifier.weight(1f),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = theme.navy,
                                            unfocusedBorderColor = theme.border
                                        )
                                    )
                                    OutlinedTextField(
                                        value = manualLon,
                                        onValueChange = { manualLon = it },
                                        label = { Text("Longitude") },
                                        modifier = Modifier.weight(1f),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = theme.navy,
                                            unfocusedBorderColor = theme.border
                                        )
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                TactileButton(
                                    text = "APPLY MANUAL DESTINATION",
                                    onClick = {
                                        if (hasValidManualTarget) {
                                            viewModel.selectDestination(
                                                DestinationSuggestion(
                                                    id = "manual_target",
                                                    name = manualName.trim(),
                                                    locality = String.format("%.4f, %.4f", parsedManualLat, parsedManualLon),
                                                    lat = parsedManualLat!!,
                                                    lon = parsedManualLon!!,
                                                    category = "Manual Coordinates",
                                                    isLocalPreset = false
                                                )
                                            )
                                            focusManager.clearFocus()
                                        }
                                    },
                                    isSecondary = true,
                                    minHeight = 40.dp,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }

                // 8. Start Journey Button (with Validation, Debounce & Duplicate Prevention)
                if (!startJourneyError.isNullOrBlank()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(theme.warnBg, RoundedCornerShape(2.dp))
                                .border(1.dp, theme.warn, RoundedCornerShape(2.dp))
                                .padding(12.dp)
                        ) {
                            Text(
                                text = startJourneyError!!,
                                color = theme.warnText,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                item {
                    val finalDestName = activeDest?.name?.trim()?.take(100) ?: ""
                    val finalLat = activeDest?.lat ?: Double.NaN
                    val finalLon = activeDest?.lon ?: Double.NaN
                    val isLatValid = !finalLat.isNaN() && finalLat in -90.0..90.0
                    val isLonValid = !finalLon.isNaN() && finalLon in -180.0..180.0
                    val isNameValid = finalDestName.isNotBlank()
                    val canStart = activeDest != null && isNameValid && isLatValid && isLonValid && !isStarting

                    val effectiveCircuity = selectedRoute?.mode?.circuityFactor ?: 1.25
                    val effectiveSource = selectedRoute?.distanceSource?.name ?: DistanceSource.ESTIMATED_ROUTE.name
                    val effectiveSummary = selectedRoute?.summary

                    TactileButton(
                        text = if (isStarting) "INITIALIZING JOURNEY..." else "START ACTIVE TRACKING",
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
                        icon = Icons.Default.PlayArrow,
                        testTag = "start_active_journey_button",
                        backgroundColor = if (canStart) theme.navy else theme.muted,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun SuggestionItemCard(
    suggestion: DestinationSuggestion,
    isSelected: Boolean,
    onSelect: () -> Unit
) {
    val theme = NocturneTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (isSelected) theme.navyDeep else theme.surface,
                RoundedCornerShape(2.dp)
            )
            .border(
                1.5.dp,
                if (isSelected) theme.warn else theme.border,
                RoundedCornerShape(2.dp)
            )
            .clickable(onClick = onSelect)
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = suggestion.name,
                    color = if (isSelected) Color.White else theme.ink,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${suggestion.locality} • ${suggestion.category}",
                    color = if (isSelected) Color(0xFF9DB0C4) else theme.muted,
                    fontSize = 11.sp
                )
            }
            if (isSelected) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = "Selected",
                    tint = theme.warn,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun RouteOptionCard(
    route: RouteOption,
    isSelected: Boolean,
    onSelect: () -> Unit
) {
    val theme = NocturneTheme.colors
    val modeIcon = when (route.mode) {
        TransitMode.HIGHWAY_BUS -> Icons.Default.DirectionsBus
        TransitMode.RAIL_CORRIDOR -> Icons.Default.DirectionsRailway
        TransitMode.DIRECT_TERRAIN -> Icons.Default.Explore
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (isSelected) theme.navyDeep else theme.surface,
                RoundedCornerShape(2.dp)
            )
            .border(
                1.5.dp,
                if (isSelected) theme.warn else theme.border,
                RoundedCornerShape(2.dp)
            )
            .clickable(onClick = onSelect)
            .padding(14.dp)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = modeIcon,
                        contentDescription = null,
                        tint = if (isSelected) theme.warn else theme.navy,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = route.mode.label.uppercase(),
                        color = if (isSelected) Color.White else theme.ink,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }

                Box(
                    modifier = Modifier
                        .background(
                            if (route.distanceSource == DistanceSource.MAPPED_ROUTE) Color(0xFF2E7D32) else theme.navy,
                            RoundedCornerShape(2.dp)
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = route.distanceSource.label,
                        color = Color.White,
                        fontSize = 8.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = route.summary,
                color = if (isSelected) Color(0xFFDCE5ED) else theme.muted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${(route.distanceKm * 10).toInt() / 10.0} km",
                    color = if (isSelected) theme.warn else theme.ink,
                    fontSize = 16.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )

                val hrs = route.durationMinutes / 60
                val mins = route.durationMinutes % 60
                Text(
                    text = if (hrs > 0) "~${hrs}h ${mins}m" else "~${mins}m",
                    color = if (isSelected) Color.White else theme.ink,
                    fontSize = 14.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
