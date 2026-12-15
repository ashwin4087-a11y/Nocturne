package com.example.ui.viewmodel

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.db.RouteGeometryCodec
import com.example.data.model.DestinationSearchState
import com.example.data.model.DestinationSuggestion
import com.example.data.model.DistanceSource
import com.example.data.model.JourneyEntity
import com.example.data.model.PersistedRouteEntity
import com.example.data.model.ReadinessItem
import com.example.data.model.RouteOption
import com.example.data.model.RouteSearchState
import com.example.data.model.SimulationScenario
import com.example.data.model.ThemePreference
import com.example.data.model.TransitMode
import com.example.data.repository.ActiveRouteHolder
import com.example.data.repository.JourneyRepository
import com.example.data.repository.RoutingRepository
import com.example.data.repository.UserSettingsRepository
import com.example.engine.GeoMath
import com.example.engine.RouteIntelligence
import com.example.location.AndroidLocationProvider
import com.example.location.FallbackLocationProvider
import com.example.location.FusedLocationProvider
import com.example.location.LocationProvider
import com.example.location.LocationProviderSource
import com.example.map.LiveMapGeometry
import com.example.map.ResolvedVehicleHeading
import com.example.service.NocturneAlarmManager
import com.example.service.NocturneTrackingService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class NocturneViewModel(
    private val context: Context,
    private val journeyRepo: JourneyRepository,
    private val settingsRepo: UserSettingsRepository,
    private val routingRepo: RoutingRepository = RoutingRepository(),
    private val customLocationProvider: LocationProvider? = null
) : ViewModel() {

    private val resolvedLocationProvider: LocationProvider by lazy {
        customLocationProvider ?: FallbackLocationProvider(
            preferred = FusedLocationProvider(context.applicationContext),
            fallback = AndroidLocationProvider(context.applicationContext)
        )
    }

    val activeJourney: StateFlow<JourneyEntity?> = journeyRepo.activeJourneyFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val activeJourneyRouteMeta: StateFlow<PersistedRouteEntity?> = activeJourney
        .flatMapLatest { journey ->
            if (journey != null) {
                journeyRepo.observeVerifiedRouteForJourney(journey.id)
            } else {
                flowOf(null)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val activeJourneyPolyline: StateFlow<List<Pair<Double, Double>>> =
        combine(activeJourney, activeJourneyRouteMeta) { journey, persisted ->
            if (journey == null) {
                emptyList()
            } else {
                RouteIntelligence.assessVerifiedGeometry(
                    transportMode = journey.transportMode,
                    routeDistanceSource = journey.routeDistanceSource,
                    persistedRoute = persisted,
                    activeRouteOption = ActiveRouteHolder.activeRouteOption,
                    activePolylinePoints = ActiveRouteHolder.activePolylinePoints
                ).polylinePoints
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val activeJourneyObservations: StateFlow<List<com.example.data.model.ObservationEntity>> = activeJourney
        .flatMapLatest { journey ->
            if (journey != null) {
                journeyRepo.observeRecentObservations(journey.id)
            } else {
                flowOf(emptyList())
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeVehicleHeading: StateFlow<ResolvedVehicleHeading> =
        combine(
            activeJourney,
            activeJourneyObservations,
            NocturneTrackingService.latestHardwareBearingFlow
        ) { journey, observations, hardwareBearing ->
            if (journey == null) {
                ResolvedVehicleHeading(null, isReliable = false, source = com.example.map.HeadingSource.NONE)
            } else {
                val hasKnownFix = journey.lastKnownLat != null && journey.lastKnownLon != null && journey.lastFixTimestamp > 0L
                val hasFreshGps = hasKnownFix && !journey.gpsStale
                LiveMapGeometry.resolveVehicleHeading(
                    hasFreshGps = hasFreshGps,
                    isStationary = journey.isVehicleStationary,
                    speedKmh = journey.lastKnownSpeedKmh,
                    accuracyMeters = journey.lastKnownAccuracyMeters,
                    lastFixTimestampMs = journey.lastFixTimestamp,
                    hardwareBearing = hardwareBearing,
                    recentObservations = observations
                )
            }
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            ResolvedVehicleHeading(null, isReliable = false, source = com.example.map.HeadingSource.NONE)
        )

    val journeyHistory: StateFlow<List<JourneyEntity>> = journeyRepo.allJourneysFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val themePreference: StateFlow<ThemePreference> = settingsRepo.themeFlow
    val defaultBufferMinutes: StateFlow<Int> = settingsRepo.defaultBufferFlow
    val currentScenario: StateFlow<SimulationScenario> = NocturneTrackingService.currentScenarioFlow

    private val _readinessState = MutableStateFlow<List<ReadinessItem>>(emptyList())
    val readinessState = _readinessState.asStateFlow()

    private val _isExactAlarmPermitted = MutableStateFlow(true)
    val isExactAlarmPermitted = _isExactAlarmPermitted.asStateFlow()

    // --- Origin, Destination Search & Routing UI State ---
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchState = MutableStateFlow<DestinationSearchState>(DestinationSearchState.Idle)
    val searchState: StateFlow<DestinationSearchState> = _searchState.asStateFlow()

    private val _originSearchQuery = MutableStateFlow("")
    val originSearchQuery: StateFlow<String> = _originSearchQuery.asStateFlow()

    private val _originSearchState = MutableStateFlow<DestinationSearchState>(DestinationSearchState.Idle)
    val originSearchState: StateFlow<DestinationSearchState> = _originSearchState.asStateFlow()

    private val _recentCachedPlaces = MutableStateFlow<List<DestinationSuggestion>>(emptyList())
    val recentCachedPlaces: StateFlow<List<DestinationSuggestion>> = _recentCachedPlaces.asStateFlow()

    private val _routeSearchState = MutableStateFlow<RouteSearchState>(RouteSearchState.Idle)
    val routeSearchState: StateFlow<RouteSearchState> = _routeSearchState.asStateFlow()

    private val _selectedOrigin = MutableStateFlow<DestinationSuggestion?>(null)
    val selectedOrigin: StateFlow<DestinationSuggestion?> = _selectedOrigin.asStateFlow()

    private val _originStatusMessage = MutableStateFlow<String?>(null)
    val originStatusMessage: StateFlow<String?> = _originStatusMessage.asStateFlow()

    private val _selectedDestination = MutableStateFlow<DestinationSuggestion?>(null)
    val selectedDestination: StateFlow<DestinationSuggestion?> = _selectedDestination.asStateFlow()

    private val _selectedRoute = MutableStateFlow<RouteOption?>(null)
    val selectedRoute: StateFlow<RouteOption?> = _selectedRoute.asStateFlow()

    private val _isStartingJourney = MutableStateFlow(false)
    val isStartingJourney: StateFlow<Boolean> = _isStartingJourney.asStateFlow()

    private val _startJourneyError = MutableStateFlow<String?>(null)
    val startJourneyError: StateFlow<String?> = _startJourneyError.asStateFlow()

    private val _trackingRecoveryNotice = MutableStateFlow<String?>(null)
    val trackingRecoveryNotice: StateFlow<String?> = _trackingRecoveryNotice.asStateFlow()

    val isTrackingServiceRunning: StateFlow<Boolean> = NocturneTrackingService.isTrackingActive

    private var searchJob: Job? = null
    private var originSearchJob: Job? = null
    private var routeJob: Job? = null
    private val startJourneyInProgress = AtomicBoolean(false)

    init {
        refreshReadiness()
        refreshRecentCachedPlaces()
        reconcileActiveJourneyOnAppOpen()
    }

    /**
     * Reconciles persisted active journey against running tracking service after process death or reopen.
     * Never silently restarts foreground tracking when required location permissions were revoked.
     */
    fun reconcileActiveJourneyOnAppOpen() {
        viewModelScope.launch {
            val active = try {
                journeyRepo.getActiveJourneyDirect()
            } catch (_: Exception) {
                null
            }
            if (active == null) {
                _trackingRecoveryNotice.value = null
                return@launch
            }
            if (NocturneTrackingService.isTrackingActive.value) {
                _trackingRecoveryNotice.value = null
                return@launch
            }
            if (!hasLocationPermission()) {
                _trackingRecoveryNotice.value =
                    "Active journey to ${active.destinationName} recovered from storage, " +
                    "but location permission is missing. Grant location access to resume live GPS tracking."
                return@launch
            }
            try {
                val serviceIntent = Intent(context, NocturneTrackingService::class.java).apply {
                    action = NocturneTrackingService.ACTION_START_TRACKING
                    putExtra(NocturneTrackingService.EXTRA_JOURNEY_ID, active.id)
                }
                ContextCompat.startForegroundService(context, serviceIntent)
                _trackingRecoveryNotice.value = null
            } catch (se: SecurityException) {
                _trackingRecoveryNotice.value =
                    "Location foreground service blocked by OS permission policy. Grant permissions to resume."
            } catch (e: Exception) {
                _trackingRecoveryNotice.value =
                    "Unable to auto-resume GPS service in background (${e.message ?: "OS restriction"}). Tap resume or reopen."
            }
        }
    }

    fun refreshRecentCachedPlaces() {
        viewModelScope.launch {
            _recentCachedPlaces.value = routingRepo.getRecentCachedPlaces()
        }
    }

    /**
     * Local-only filter while typing (Room cache + presets + coordinates).
     * Never fires keystroke-by-keystroke Nominatim requests.
     */
    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
        searchJob?.cancel()

        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _searchState.value = DestinationSearchState.Idle
            return
        }

        searchJob = viewModelScope.launch {
            delay(250L)
            routingRepo.searchDestinations(trimmed, allowRemote = false).collect { state ->
                _searchState.value = state
            }
        }
    }

    /**
     * Explicit destination search submission (checks Room cache first, then throttled Nominatim).
     */
    fun submitDestinationSearch() {
        val trimmed = _searchQuery.value.trim()
        searchJob?.cancel()
        if (trimmed.isEmpty()) {
            _searchState.value = DestinationSearchState.Idle
            return
        }
        searchJob = viewModelScope.launch {
            routingRepo.searchDestinations(trimmed, allowRemote = true).collect { state ->
                _searchState.value = state
                if (state is DestinationSearchState.Success && !state.isFromCache) {
                    refreshRecentCachedPlaces()
                }
            }
        }
    }

    fun clearSearch() {
        _searchQuery.value = ""
        _searchState.value = DestinationSearchState.Idle
        searchJob?.cancel()
    }

    fun onOriginSearchQueryChanged(query: String) {
        _originSearchQuery.value = query
        originSearchJob?.cancel()

        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _originSearchState.value = DestinationSearchState.Idle
            return
        }

        originSearchJob = viewModelScope.launch {
            delay(250L)
            routingRepo.searchDestinations(trimmed, allowRemote = false).collect { state ->
                _originSearchState.value = state
            }
        }
    }

    fun submitOriginSearch() {
        val trimmed = _originSearchQuery.value.trim()
        originSearchJob?.cancel()
        if (trimmed.isEmpty()) {
            _originSearchState.value = DestinationSearchState.Idle
            return
        }
        originSearchJob = viewModelScope.launch {
            routingRepo.searchDestinations(trimmed, allowRemote = true).collect { state ->
                _originSearchState.value = state
                if (state is DestinationSearchState.Success && !state.isFromCache) {
                    refreshRecentCachedPlaces()
                }
            }
        }
    }

    fun clearOriginSearch() {
        _originSearchQuery.value = ""
        _originSearchState.value = DestinationSearchState.Idle
        originSearchJob?.cancel()
    }

    suspend fun resolvePlaceForTicket(query: String): Result<DestinationSuggestion?> {
        val result = routingRepo.resolvePlace(query)
        if (result.isSuccess && result.getOrNull() != null) {
            refreshRecentCachedPlaces()
        }
        return result
    }

    fun setOrigin(origin: DestinationSuggestion?) {
        _selectedOrigin.value = origin
        _originStatusMessage.value = null
        val dest = _selectedDestination.value
        if (dest != null) {
            if (origin != null) {
                fetchRoutes(origin.lat, origin.lon, dest.lat, dest.lon, dest.name)
            } else {
                _routeSearchState.value = RouteSearchState.Empty(
                    "Origin not set. Choose an origin or GPS fix to estimate route corridors, or start destination-only tracking."
                )
                _selectedRoute.value = null
            }
        }
    }

    fun captureCurrentGpsOrigin() {
        if (!resolvedLocationProvider.hasPermission()) {
            _originStatusMessage.value = "Grant location permission to use current GPS as origin."
            return
        }

        _originStatusMessage.value = "Acquiring last known GPS position..."
        viewModelScope.launch {
            val result = resolvedLocationProvider.getLastKnownLocation(
                maxAgeMs = 15 * 60_000L,
                maxAccuracyMeters = 250f
            )
            if (result.isSuccess) {
                val update = result.getOrNull()
                if (update != null) {
                    val label = if (update.source == LocationProviderSource.PLAY_SERVICES_FUSED) {
                        "Current GPS Fix"
                    } else {
                        "Device GPS Origin"
                    }
                    applyCapturedOrigin(update.latitude, update.longitude, label)
                } else {
                    _originStatusMessage.value = "No recent GPS fix available yet. Select an origin hub or start destination-only tracking."
                }
            } else {
                val err = result.exceptionOrNull()
                _originStatusMessage.value = if (err is SecurityException) {
                    "Location permission denied."
                } else {
                    err?.message ?: "Unable to read device GPS origin."
                }
            }
        }
    }

    private fun applyCapturedOrigin(lat: Double, lon: Double, label: String) {
        val origin = DestinationSuggestion(
            id = "gps_origin",
            name = label,
            locality = String.format("%.4f, %.4f", lat, lon),
            lat = lat,
            lon = lon,
            category = "Device GPS",
            isLocalPreset = false
        )
        setOrigin(origin)
    }

    fun selectDestination(
        suggestion: DestinationSuggestion,
        originLat: Double? = null,
        originLon: Double? = null
    ) {
        _selectedDestination.value = suggestion
        _selectedRoute.value = null
        _startJourneyError.value = null

        val resolvedOriginLat = originLat ?: _selectedOrigin.value?.lat
        val resolvedOriginLon = originLon ?: _selectedOrigin.value?.lon

        if (resolvedOriginLat != null && resolvedOriginLon != null) {
            fetchRoutes(
                originLat = resolvedOriginLat,
                originLon = resolvedOriginLon,
                destLat = suggestion.lat,
                destLon = suggestion.lon,
                destName = suggestion.name
            )
        } else {
            _routeSearchState.value = RouteSearchState.Empty(
                "Origin not selected. Tap 'Use Current GPS' or pick an origin hub to preview route corridors, or start destination-only tracking."
            )
        }
    }

    fun selectRoute(route: RouteOption) {
        _selectedRoute.value = route
        ActiveRouteHolder.activePolylinePoints =
            if (route.distanceSource == DistanceSource.MAPPED_ROUTE && route.polylinePoints.size >= 2) {
                route.polylinePoints
            } else {
                emptyList()
            }
        ActiveRouteHolder.activeRouteOption = route
    }

    fun fetchRoutes(
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double,
        destName: String
    ) {
        routeJob?.cancel()
        routeJob = viewModelScope.launch {
            routingRepo.getRouteOptions(originLat, originLon, destLat, destLon, destName).collect { state ->
                _routeSearchState.value = state
                if (state is RouteSearchState.Success && state.routes.isNotEmpty()) {
                    selectRoute(state.routes[0])
                }
            }
        }
    }

    fun retryRouteSearch(originLat: Double? = null, originLon: Double? = null) {
        val dest = _selectedDestination.value ?: return
        val resolvedOriginLat = originLat ?: _selectedOrigin.value?.lat
        val resolvedOriginLon = originLon ?: _selectedOrigin.value?.lon
        if (resolvedOriginLat == null || resolvedOriginLon == null) {
            _routeSearchState.value = RouteSearchState.Empty(
                "Origin coordinates are required before calculating routes."
            )
            return
        }
        fetchRoutes(
            originLat = resolvedOriginLat,
            originLon = resolvedOriginLon,
            destLat = dest.lat,
            destLon = dest.lon,
            destName = dest.name
        )
    }

    fun clearStartJourneyError() {
        _startJourneyError.value = null
    }

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun refreshReadiness() {
        val list = mutableListOf<ReadinessItem>()

        // 1. Fine Location
        val fineLocationGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        list.add(
            ReadinessItem(
                key = "FINE_LOCATION",
                title = "Precise Location Permission",
                explanation = "Required to calculate real remaining distance and velocity toward destination.",
                isReady = fineLocationGranted
            )
        )

        // 2. Background Location
        val bgLocationGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        list.add(
            ReadinessItem(
                key = "BG_LOCATION",
                title = "Background Location Access",
                explanation = "Allows continuous journey tracking while phone screen is off or passenger sleeps.",
                isReady = bgLocationGranted,
                isOptional = false
            )
        )

        // 3. Exact Alarm (authoritative runtime capability check via AlarmManager.canScheduleExactAlarms)
        val exactAlarmGranted = NocturneAlarmManager.canScheduleExactAlarms(context)
        list.add(
            ReadinessItem(
                key = "EXACT_ALARM",
                title = "Exact Alarm Access (Alarms & Reminders)",
                explanation = if (exactAlarmGranted) {
                    "Exact wake-up and snooze timing enabled via AlarmManager."
                } else {
                    "Exact alarms are restricted. Snooze and arrival alerts use inexact setAndAllowWhileIdle() and may be delayed by OS batching. Tap below to grant 'Alarms & reminders'."
                },
                isReady = exactAlarmGranted
            )
        )

        // 4. Notifications
        val notifGranted = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        } catch (e: Throwable) {
            true
        }
        list.add(
            ReadinessItem(
                key = "NOTIFICATIONS",
                title = "Notification Delivery",
                explanation = "Displays persistent journey tracking and critical arrival wake-up screens.",
                isReady = notifGranted
            )
        )

        // 5. GPS Hardware Services Enabled
        val gpsEnabled = try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true
        } catch (e: Throwable) {
            false
        }
        list.add(
            ReadinessItem(
                key = "GPS_HARDWARE",
                title = "GPS Satellite Receiver",
                explanation = "Device location sensor must be turned on to compute position.",
                isReady = gpsEnabled
            )
        )

        _readinessState.value = list
        _isExactAlarmPermitted.value = exactAlarmGranted
    }

    fun startJourney(
        destinationName: String,
        destinationLat: Double,
        destinationLon: Double,
        wakeUpBufferMinutes: Int,
        circuityFactor: Double = 1.25,
        routeDistanceSource: String = "ESTIMATED_ROUTE",
        referenceRouteSummary: String? = null,
        transportMode: String = "BUS",
        ticketPnr: String? = null,
        scheduledArrivalTimestamp: Long? = null,
        originName: String? = null,
        replaceExisting: Boolean = false,
        onStarted: () -> Unit = {}
    ) {
        if (!GeoMath.isValidCoordinate(destinationLat, destinationLon) || destinationName.isBlank()) {
            _startJourneyError.value = "Valid destination name and coordinates are required."
            return
        }

        // Prevent Android 14+ ForegroundService SecurityException when location permission is missing
        if (!hasLocationPermission()) {
            _startJourneyError.value = "Location permission is required before starting foreground GPS tracking. Grant location access in Pre-Flight Readiness Check."
            return
        }

        // Prevent race condition / duplicate journey creation from rapid taps
        if (!startJourneyInProgress.compareAndSet(false, true)) {
            return
        }
        _startJourneyError.value = null
        _isStartingJourney.value = true

        val preservedRoute = _selectedRoute.value?.takeIf {
            it.distanceSource == DistanceSource.MAPPED_ROUTE && it.polylinePoints.size >= 2
        }
        val effectiveTransportMode = if (preservedRoute?.mode == TransitMode.RAIL_CORRIDOR && transportMode == "BUS") {
            "TRAIN"
        } else {
            transportMode
        }
        val resolvedOriginName = originName ?: _selectedOrigin.value?.name

        viewModelScope.launch {
            var createdJourneyId: Long? = null
            try {
                val startResult = journeyRepo.tryStartNewJourney(
                    destinationName = destinationName.trim(),
                    destinationLat = destinationLat,
                    destinationLon = destinationLon,
                    wakeUpBufferMinutes = wakeUpBufferMinutes,
                    circuityFactor = circuityFactor,
                    routeDistanceSource = routeDistanceSource,
                    referenceRouteSummary = referenceRouteSummary,
                    transportMode = effectiveTransportMode,
                    ticketPnr = ticketPnr,
                    scheduledArrivalTimestamp = scheduledArrivalTimestamp,
                    originName = resolvedOriginName,
                    replaceExisting = replaceExisting
                )

                if (startResult.isFailure) {
                    _startJourneyError.value = startResult.exceptionOrNull()?.message
                        ?: "An active journey is already in progress. End or complete it first."
                    return@launch
                }

                val journeyId = startResult.getOrThrow()
                createdJourneyId = journeyId

                ActiveRouteHolder.clear()
                ActiveRouteHolder.currentTransportMode = effectiveTransportMode
                if (preservedRoute != null) {
                    ActiveRouteHolder.activeRouteOption = preservedRoute
                    ActiveRouteHolder.activePolylinePoints = preservedRoute.polylinePoints
                    journeyRepo.saveVerifiedJourneyRoute(
                        journeyId = journeyId,
                        route = preservedRoute,
                        originLat = _selectedOrigin.value?.lat,
                        originLon = _selectedOrigin.value?.lon,
                        destLat = destinationLat,
                        destLon = destinationLon
                    )
                }

                val serviceIntent = Intent(context, NocturneTrackingService::class.java).apply {
                    action = NocturneTrackingService.ACTION_START_TRACKING
                    putExtra(NocturneTrackingService.EXTRA_JOURNEY_ID, journeyId)
                }
                ContextCompat.startForegroundService(context, serviceIntent)
                _trackingRecoveryNotice.value = null
                onStarted()
            } catch (e: Exception) {
                // Roll back newly persisted active journey if foreground service cannot start
                createdJourneyId?.let { id ->
                    try {
                        journeyRepo.endJourney(id, completed = false)
                    } catch (_: Exception) {}
                    ActiveRouteHolder.clear()
                }
                _startJourneyError.value = when (e) {
                    is SecurityException -> "Location foreground service blocked by OS permissions."
                    else -> "Unable to start foreground GPS tracking (${e.message ?: "OS foreground restriction"})."
                }
            } finally {
                _isStartingJourney.value = false
                startJourneyInProgress.set(false)
            }
        }
    }

    fun endJourney(completed: Boolean) {
        // Silence alarm, vibration, and notifications immediately before async DB work
        com.example.service.NotificationHelper.cancelAllJourneyNotifications(context)
        NocturneAlarmManager.cancelAlarm(context)
        ActiveRouteHolder.clear()
        _trackingRecoveryNotice.value = null

        viewModelScope.launch {
            val active = activeJourney.value ?: journeyRepo.getActiveJourneyDirect()
            if (active != null) {
                journeyRepo.endJourney(active.id, completed)
            } else {
                journeyRepo.endAllActiveJourneys(completed)
            }
            try {
                val stopIntent = Intent(context, NocturneTrackingService::class.java).apply {
                    action = NocturneTrackingService.ACTION_STOP_TRACKING
                }
                context.startService(stopIntent)
            } catch (_: Exception) {
                // Service already stopped or background-restricted; ensure stopService & alarm cleanup
                try {
                    context.stopService(Intent(context, NocturneTrackingService::class.java))
                } catch (_: Exception) {}
            }
            NocturneAlarmManager.cancelAlarm(context)
            com.example.service.NotificationHelper.cancelAllJourneyNotifications(context)
        }
    }

    fun setSimulationScenario(scenario: SimulationScenario) {
        val intent = Intent(context, NocturneTrackingService::class.java).apply {
            action = NocturneTrackingService.ACTION_SET_SCENARIO
            putExtra(NocturneTrackingService.EXTRA_SCENARIO, scenario.name)
        }
        context.startService(intent)
    }

    fun triggerTestAlarm() {
        val dest = activeJourney.value?.destinationName ?: "Manual Test Destination"
        val eta = activeJourney.value?.etaMinutesPoint ?: 15
        NocturneAlarmManager.triggerAlarmNow(context, dest, eta)
    }

    fun setTheme(pref: ThemePreference) {
        settingsRepo.setThemePreference(pref)
    }

    fun clearHistory() {
        viewModelScope.launch {
            journeyRepo.clearHistory()
        }
    }

    fun getDefaultBufferMinutes(): Int {
        return settingsRepo.getDefaultBufferMinutes()
    }

    fun setDefaultBufferMinutes(minutes: Int) {
        settingsRepo.setDefaultBufferMinutes(minutes)
    }

    fun isOnboardingCompleted(): Boolean {
        return settingsRepo.isOnboardingCompleted()
    }

    fun setOnboardingCompleted(completed: Boolean) {
        settingsRepo.setOnboardingCompleted(completed)
    }

    class Factory(
        private val context: Context,
        private val journeyRepo: JourneyRepository,
        private val settingsRepo: UserSettingsRepository,
        private val routingRepo: RoutingRepository = RoutingRepository()
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return NocturneViewModel(context, journeyRepo, settingsRepo, routingRepo) as T
        }
    }
}
