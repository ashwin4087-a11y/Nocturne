package com.example

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import androidx.core.content.IntentCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import com.example.data.db.NocturneDatabase
import com.example.data.model.DestinationSuggestion
import com.example.data.model.ThemePreference
import com.example.data.repository.JourneyRepository
import com.example.data.repository.RoutingRepository
import com.example.data.repository.UserSettingsRepository
import com.example.data.ticket.TicketImportSourceType
import com.example.routing.NominatimGeocodingProvider
import com.example.routing.OsmRailProvider
import com.example.routing.OsrmRoadRoutingProvider
import com.example.ui.components.SmartTicketImportSheet
import com.example.ui.screens.ActiveJourneyScreen
import com.example.ui.screens.DestinationPickerScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.NocturneSplashScreen
import com.example.ui.screens.NocturneSplashSession
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.ReadinessCheckScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.NocturneBgDark
import com.example.ui.theme.NocturneBgLight
import com.example.ui.theme.NocturneInkDark
import com.example.ui.theme.NocturneInkLight
import com.example.ui.viewmodel.NocturneViewModel

enum class ScreenState {
    ONBOARDING,
    HOME,
    PLAN_DESTINATION,
    ACTIVE_JOURNEY,
    READINESS_CHECK,
    SETTINGS
}

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_NAVIGATE_HOME = "EXTRA_NAVIGATE_HOME"
    }

    private val viewModel: NocturneViewModel by viewModels {
        val app = application as? NocturneApplication
        val db = app?.database ?: NocturneDatabase.getInstance(applicationContext)
        val journeyRepo = app?.journeyRepository ?: JourneyRepository(
            journeyDao = db.journeyDao(),
            observationDao = db.observationDao(),
            persistedRouteDao = db.persistedRouteDao()
        )
        val routingRepo = app?.routingRepository ?: RoutingRepository(
            geocodingProvider = NominatimGeocodingProvider(),
            roadRoutingProvider = OsrmRoadRoutingProvider(),
            railDataProvider = OsmRailProvider(),
            cachedPlaceDao = db.cachedPlaceDao(),
            persistedRouteDao = db.persistedRouteDao()
        )
        val settingsRepo = app?.userSettingsRepository ?: UserSettingsRepository(applicationContext)
        val reverseRepo = app?.reverseLocationRepository
            ?: com.example.data.repository.ReverseLocationRepository(
                reverseGeocodingProvider = NominatimGeocodingProvider(),
                cacheStore = com.example.data.repository.SharedPrefsReverseAddressCache(applicationContext)
            )
        val ticketStore = app?.savedTicketStore
            ?: com.example.data.ticket.SharedPrefsSavedTicketStore(applicationContext)
        val mapOfflineMgr = app?.mapOfflineCacheManager
            ?: com.example.map.MapOfflineCacheManager(applicationContext)
        NocturneViewModel.Factory(
            context = applicationContext,
            journeyRepo = journeyRepo,
            settingsRepo = settingsRepo,
            routingRepo = routingRepo,
            reverseLocationRepo = reverseRepo,
            savedTicketStore = ticketStore,
            mapOfflineCacheManager = mapOfflineMgr
        )
    }

    private var navigateHomeNonce by mutableStateOf(0)

    private val pdfPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        viewModel.handlePickedTicketUri(uri, TicketImportSourceType.PDF)
    }

    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        viewModel.handlePickedTicketUri(uri, TicketImportSourceType.IMAGE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val hasIncomingShare = applyIncomingShareIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_NAVIGATE_HOME, false) == true) {
            navigateHomeNonce++
        }
        val isWarmLaunch = savedInstanceState != null || hasIncomingShare

        setContent {
            val themePref by viewModel.themePreference.collectAsState()
            val isDark = when (themePref) {
                ThemePreference.SYSTEM -> isSystemInDarkTheme()
                ThemePreference.LIGHT -> false
                ThemePreference.DARK -> true
            }
            val view = LocalView.current
            if (!view.isInEditMode) {
                SideEffect {
                    enableEdgeToEdge(
                        statusBarStyle = if (isDark) {
                            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                        } else {
                            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                        },
                        navigationBarStyle = if (isDark) {
                            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                        } else {
                            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                        }
                    )
                }
            }

            MyApplicationTheme(darkTheme = isDark) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var showSplash by rememberSaveable {
                        mutableStateOf(!isWarmLaunch && !NocturneSplashSession.hasStartedColdLaunch.get())
                    }
                    val shouldShowSplash = showSplash && !isWarmLaunch

                    if (shouldShowSplash) {
                        NocturneSplashScreen(
                            darkLogoRes = R.drawable.nocturne_symbol_dark,
                            lightLogoRes = R.drawable.nocturne_symbol_light,
                            onSplashCompleted = { showSplash = false },
                            isDarkTheme = isDark,
                            soundEnabled = true,
                            isWarmLaunch = isWarmLaunch,
                            wordmarkFontFamily = MaterialTheme.typography.displayLarge.fontFamily ?: FontFamily.SansSerif,
                            taglineFontFamily = FontFamily.Serif,
                            darkBackgroundColor = NocturneBgDark,
                            lightBackgroundColor = NocturneBgLight,
                            darkInkColor = NocturneInkDark,
                            lightInkColor = NocturneInkLight,
                        )
                    } else {
                        NocturneApp(
                            viewModel = viewModel,
                            navigateHomeNonce = navigateHomeNonce,
                            onRequestPickPdf = { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
                            onRequestPickImage = {
                                imagePickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIncomingShareIntent(intent)
        if (intent.getBooleanExtra(EXTRA_NAVIGATE_HOME, false)) {
            navigateHomeNonce++
        }
    }

    private fun applyIncomingShareIntent(intent: Intent?): Boolean {
        if (intent?.action != Intent.ACTION_SEND) return false
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        val sharedUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        if (sharedText == null && sharedUri == null) return false
        val sharedMime = if (sharedUri != null) {
            intent.type ?: runCatching { contentResolver.getType(sharedUri) }.getOrNull()
        } else {
            null
        }
        if (!viewModel.isOnboardingCompleted()) {
            viewModel.setOnboardingCompleted(true)
        }
        navigateHomeNonce++
        viewModel.handleIncomingShareTicket(
            sharedText = sharedText,
            sharedUri = sharedUri,
            sharedMime = sharedMime
        )
        return true
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshReadiness()
        if (viewModel.activeJourney.value != null) {
            viewModel.reconcileActiveJourneyOnAppOpen()
        }
    }
}

@Composable
fun NocturneApp(
    viewModel: NocturneViewModel,
    navigateHomeNonce: Int = 0,
    onRequestPickPdf: (() -> Unit)? = null,
    onRequestPickImage: (() -> Unit)? = null
) {
    val activeJourney by viewModel.activeJourney.collectAsState()
    val activeJourneyRouteMeta by viewModel.activeJourneyRouteMeta.collectAsState()
    val activeJourneyPolyline by viewModel.activeJourneyPolyline.collectAsState()
    val activeVehicleHeading by viewModel.activeVehicleHeading.collectAsState()
    val journeyHistory by viewModel.journeyHistory.collectAsState()
    val readinessItems by viewModel.readinessState.collectAsState()
    val themePref by viewModel.themePreference.collectAsState()
    val defaultBufferMinutes by viewModel.defaultBufferMinutes.collectAsState()
    val currentScenario by viewModel.currentScenario.collectAsState()
    val isExactAlarmPermitted by viewModel.isExactAlarmPermitted.collectAsState()
    val trackingRecoveryNotice by viewModel.trackingRecoveryNotice.collectAsState()
    val isTrackingRunning by viewModel.isTrackingServiceRunning.collectAsState()
    val runtimeTelemetry by viewModel.activeRuntimeTelemetry.collectAsState()
    val ticketImportState by viewModel.ticketImportState.collectAsState()
    val currentLocationAddress by viewModel.currentLocationAddress.collectAsState()
    val savedTicketRecord by viewModel.savedTicketRecord.collectAsState()
    val mapOfflineCacheStatus by viewModel.mapOfflineCacheStatus.collectAsState()

    val initialScreen = if (viewModel.isOnboardingCompleted()) {
        if (activeJourney != null) ScreenState.ACTIVE_JOURNEY else ScreenState.HOME
    } else {
        ScreenState.ONBOARDING
    }

    var currentScreen by rememberSaveable { mutableStateOf(initialScreen) }
    var hasAutoRestoredActiveScreen by remember { mutableStateOf(activeJourney != null) }

    LaunchedEffect(activeJourney) {
        if (activeJourney != null) {
            if (!hasAutoRestoredActiveScreen && viewModel.isOnboardingCompleted() && currentScreen == ScreenState.HOME) {
                currentScreen = ScreenState.ACTIVE_JOURNEY
            }
            hasAutoRestoredActiveScreen = true
            viewModel.reconcileActiveJourneyOnAppOpen()
        } else {
            hasAutoRestoredActiveScreen = false
            if (currentScreen == ScreenState.ACTIVE_JOURNEY) {
                currentScreen = ScreenState.HOME
            }
        }
    }

    LaunchedEffect(navigateHomeNonce) {
        if (navigateHomeNonce > 0 && viewModel.isOnboardingCompleted()) {
            currentScreen = ScreenState.HOME
        }
    }

    val handleConfirmImportedTicket: (String, Double, Double, Int, String, String?, Long?, String?) -> Unit = { name, lat, lon, buffer, mode, pnr, schedMs, origin ->
        val circuity = when (mode.uppercase()) {
            "TRAIN" -> 1.15
            "CAR" -> 1.20
            else -> 1.25
        }
        viewModel.startJourney(
            destinationName = name,
            destinationLat = lat,
            destinationLon = lon,
            wakeUpBufferMinutes = buffer,
            circuityFactor = circuity,
            routeDistanceSource = "ESTIMATED_ROUTE",
            referenceRouteSummary = "Imported $mode: $name",
            transportMode = mode,
            ticketPnr = pnr,
            scheduledArrivalTimestamp = schedMs,
            originName = origin,
            replaceExisting = (activeJourney != null),
            onStarted = { currentScreen = ScreenState.ACTIVE_JOURNEY }
        )
    }

    val handleLookupTicketDestination: suspend (String) -> Result<DestinationSuggestion?> = { query ->
        viewModel.resolvePlaceForTicket(query)
    }

    when (currentScreen) {
        ScreenState.ONBOARDING -> {
            OnboardingScreen(
                onContinue = {
                    viewModel.setOnboardingCompleted(true)
                    currentScreen = ScreenState.HOME
                }
            )
        }

        ScreenState.HOME -> {
            HomeScreen(
                activeJourney = activeJourney,
                journeyHistory = journeyHistory,
                readinessItems = readinessItems,
                currentLocationAddress = currentLocationAddress,
                savedTicket = savedTicketRecord,
                isTrackingRunning = isTrackingRunning,
                hasLocationPermission = viewModel.hasLocationPermission(),
                isExactAlarmPermitted = isExactAlarmPermitted,
                defaultBufferMinutes = defaultBufferMinutes,
                onRefreshLocationAddress = { viewModel.refreshCurrentLocationAddress(forceRefresh = true) },
                onNavigateToPlan = { currentScreen = ScreenState.PLAN_DESTINATION },
                onNavigateToActive = { currentScreen = ScreenState.ACTIVE_JOURNEY },
                onNavigateToReadiness = { currentScreen = ScreenState.READINESS_CHECK },
                onNavigateToSettings = { currentScreen = ScreenState.SETTINGS },
                onEndJourney = { viewModel.endJourney(completed = false) },
                onConfirmImportedTicket = handleConfirmImportedTicket,
                onLookupTicketDestination = handleLookupTicketDestination,
                onOpenTicketImport = { viewModel.openTicketImportSheet() }
            )
        }

        ScreenState.PLAN_DESTINATION -> {
            BackHandler { currentScreen = ScreenState.HOME }
            DestinationPickerScreen(
                defaultBufferMinutes = defaultBufferMinutes,
                viewModel = viewModel,
                onBack = { currentScreen = ScreenState.HOME },
                onNavigateToReadiness = { currentScreen = ScreenState.READINESS_CHECK },
                onStartJourney = { name, lat, lon, buffer, circuity, distanceSource, routeSummary ->
                    viewModel.startJourney(
                        destinationName = name,
                        destinationLat = lat,
                        destinationLon = lon,
                        wakeUpBufferMinutes = buffer,
                        circuityFactor = circuity,
                        routeDistanceSource = distanceSource,
                        referenceRouteSummary = routeSummary,
                        onStarted = { currentScreen = ScreenState.ACTIVE_JOURNEY }
                    )
                }
            )
        }

        ScreenState.ACTIVE_JOURNEY -> {
            BackHandler { currentScreen = ScreenState.HOME }
            if (activeJourney != null) {
                ActiveJourneyScreen(
                    journey = activeJourney!!,
                    currentScenario = currentScenario,
                    persistedPolylinePoints = activeJourneyPolyline,
                    persistedRouteMeta = activeJourneyRouteMeta,
                    vehicleHeading = activeVehicleHeading,
                    runtimeTelemetry = runtimeTelemetry,
                    currentLocationAddress = currentLocationAddress,
                    savedTicket = savedTicketRecord,
                    recoveryNotice = trackingRecoveryNotice,
                    isTrackingRunning = isTrackingRunning,
                    hasLocationPermission = viewModel.hasLocationPermission(),
                    defaultBufferMinutes = defaultBufferMinutes,
                    onRefreshReadinessAndTracking = {
                        viewModel.refreshReadiness()
                        viewModel.reconcileActiveJourneyOnAppOpen()
                    },
                    onNavigateToReadiness = { currentScreen = ScreenState.READINESS_CHECK },
                    onBack = { currentScreen = ScreenState.HOME },
                    onEndJourney = {
                        viewModel.endJourney(completed = false)
                        currentScreen = ScreenState.HOME
                    },
                    onSelectScenario = { scenario ->
                        viewModel.setSimulationScenario(scenario)
                    },
                    onTriggerTestAlarm = {
                        viewModel.triggerTestAlarm()
                    },
                    isExactAlarmPermitted = isExactAlarmPermitted,
                    onConfirmImportedTicket = handleConfirmImportedTicket,
                    onLookupTicketDestination = handleLookupTicketDestination,
                    onOpenTicketImport = { viewModel.openTicketImportSheet() }
                )
            } else {
                HomeScreen(
                    activeJourney = null,
                    journeyHistory = journeyHistory,
                    readinessItems = readinessItems,
                    currentLocationAddress = currentLocationAddress,
                    savedTicket = savedTicketRecord,
                    isTrackingRunning = false,
                    hasLocationPermission = viewModel.hasLocationPermission(),
                    isExactAlarmPermitted = isExactAlarmPermitted,
                    defaultBufferMinutes = defaultBufferMinutes,
                    onRefreshLocationAddress = { viewModel.refreshCurrentLocationAddress(forceRefresh = true) },
                    onNavigateToPlan = { currentScreen = ScreenState.PLAN_DESTINATION },
                    onNavigateToActive = { currentScreen = ScreenState.ACTIVE_JOURNEY },
                    onNavigateToReadiness = { currentScreen = ScreenState.READINESS_CHECK },
                    onNavigateToSettings = { currentScreen = ScreenState.SETTINGS },
                    onEndJourney = {},
                    onConfirmImportedTicket = handleConfirmImportedTicket,
                    onLookupTicketDestination = handleLookupTicketDestination,
                    onOpenTicketImport = { viewModel.openTicketImportSheet() }
                )
            }
        }

        ScreenState.READINESS_CHECK -> {
            BackHandler { currentScreen = ScreenState.HOME }
            ReadinessCheckScreen(
                readinessItems = readinessItems,
                mapCacheStatus = mapOfflineCacheStatus,
                canPrefetchMap = activeJourney != null,
                onPrefetchOfflineMap = { viewModel.prefetchOfflineMapCorridor() },
                onRefresh = { viewModel.refreshReadiness() },
                onBack = { currentScreen = ScreenState.HOME }
            )
        }

        ScreenState.SETTINGS -> {
            BackHandler { currentScreen = ScreenState.HOME }
            SettingsScreen(
                currentTheme = themePref,
                defaultBufferMinutes = defaultBufferMinutes,
                onSelectTheme = { viewModel.setTheme(it) },
                onSelectDefaultBuffer = { viewModel.setDefaultBufferMinutes(it) },
                onClearHistory = { viewModel.clearHistory() },
                onBack = { currentScreen = ScreenState.HOME },
                readinessItems = readinessItems,
                isExactAlarmPermitted = isExactAlarmPermitted,
                onRefreshPermissions = { viewModel.refreshReadiness() },
                onNavigateToReadiness = { currentScreen = ScreenState.READINESS_CHECK },
                currentScenario = currentScenario,
                onSelectScenario = { scenario -> viewModel.setSimulationScenario(scenario) },
                onTriggerTestAlarm = { viewModel.triggerTestAlarm() }
            )
        }
    }

    if (ticketImportState.isSheetOpen) {
        SmartTicketImportSheet(
            activeJourney = activeJourney,
            savedTicket = savedTicketRecord,
            defaultBufferMinutes = defaultBufferMinutes,
            onLookupDestination = handleLookupTicketDestination,
            importState = ticketImportState,
            onRequestPickPdf = onRequestPickPdf,
            onRequestPickImage = onRequestPickImage,
            onRawTextChange = viewModel::onTicketRawTextChanged,
            onExtractText = viewModel::extractTicketFromRawText,
            onBackToInput = viewModel::backToTicketInput,
            onDismiss = { viewModel.closeTicketImportSheet() },
            onConfirmTicket = { destName, lat, lon, buffer, mode, pnr, schedMs, origin ->
                viewModel.closeTicketImportSheet()
                handleConfirmImportedTicket(destName, lat, lon, buffer, mode, pnr, schedMs, origin)
            }
        )
    }
}
