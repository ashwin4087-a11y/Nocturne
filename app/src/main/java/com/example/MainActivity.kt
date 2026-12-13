package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.example.data.db.NocturneDatabase
import com.example.data.model.DestinationSuggestion
import com.example.data.model.ThemePreference
import com.example.data.repository.JourneyRepository
import com.example.data.repository.RoutingRepository
import com.example.data.repository.UserSettingsRepository
import com.example.routing.NominatimGeocodingProvider
import com.example.routing.OsmRailProvider
import com.example.routing.OsrmRoadRoutingProvider
import com.example.ui.screens.ActiveJourneyScreen
import com.example.ui.screens.DestinationPickerScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.ReadinessCheckScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.MyApplicationTheme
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
        NocturneViewModel.Factory(
            applicationContext,
            journeyRepo,
            settingsRepo,
            routingRepo
        )
    }

    private var pendingSharedText by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        pendingSharedText = extractSharedText(intent)

        setContent {
            val themePref by viewModel.themePreference.collectAsState()
            val isDark = when (themePref) {
                ThemePreference.SYSTEM -> isSystemInDarkTheme()
                ThemePreference.LIGHT -> false
                ThemePreference.DARK -> true
            }

            MyApplicationTheme(darkTheme = isDark) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    NocturneApp(
                        viewModel = viewModel,
                        initialSharedTicketText = pendingSharedText,
                        onSharedTicketConsumed = { pendingSharedText = null }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedText(intent)?.let { pendingSharedText = it }
    }

    private fun extractSharedText(intent: Intent?): String? {
        return if (intent?.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        } else {
            null
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshReadiness()
    }
}

@Composable
fun NocturneApp(
    viewModel: NocturneViewModel,
    initialSharedTicketText: String? = null,
    onSharedTicketConsumed: () -> Unit = {}
) {
    val activeJourney by viewModel.activeJourney.collectAsState()
    val activeJourneyRouteMeta by viewModel.activeJourneyRouteMeta.collectAsState()
    val activeJourneyPolyline by viewModel.activeJourneyPolyline.collectAsState()
    val journeyHistory by viewModel.journeyHistory.collectAsState()
    val readinessItems by viewModel.readinessState.collectAsState()
    val themePref by viewModel.themePreference.collectAsState()
    val currentScenario by viewModel.currentScenario.collectAsState()
    val isExactAlarmPermitted by viewModel.isExactAlarmPermitted.collectAsState()
    val trackingRecoveryNotice by viewModel.trackingRecoveryNotice.collectAsState()

    val initialScreen = if (viewModel.isOnboardingCompleted()) {
        if (activeJourney != null) ScreenState.ACTIVE_JOURNEY else ScreenState.HOME
    } else {
        ScreenState.ONBOARDING
    }

    var currentScreen by remember { mutableStateOf(initialScreen) }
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

    LaunchedEffect(initialSharedTicketText) {
        if (!initialSharedTicketText.isNullOrBlank()) {
            if (!viewModel.isOnboardingCompleted()) {
                viewModel.setOnboardingCompleted(true)
            }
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
                onNavigateToPlan = { currentScreen = ScreenState.PLAN_DESTINATION },
                onNavigateToActive = { currentScreen = ScreenState.ACTIVE_JOURNEY },
                onNavigateToReadiness = { currentScreen = ScreenState.READINESS_CHECK },
                onNavigateToSettings = { currentScreen = ScreenState.SETTINGS },
                onEndJourney = { viewModel.endJourney(completed = false) },
                onConfirmImportedTicket = handleConfirmImportedTicket,
                onLookupTicketDestination = handleLookupTicketDestination,
                initialSharedTicketText = initialSharedTicketText,
                onSharedTicketConsumed = onSharedTicketConsumed
            )
        }

        ScreenState.PLAN_DESTINATION -> {
            BackHandler { currentScreen = ScreenState.HOME }
            DestinationPickerScreen(
                defaultBufferMinutes = viewModel.getDefaultBufferMinutes(),
                viewModel = viewModel,
                onBack = { currentScreen = ScreenState.HOME },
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
                    recoveryNotice = trackingRecoveryNotice,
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
                    onLookupTicketDestination = handleLookupTicketDestination
                )
            } else {
                HomeScreen(
                    activeJourney = null,
                    journeyHistory = journeyHistory,
                    onNavigateToPlan = { currentScreen = ScreenState.PLAN_DESTINATION },
                    onNavigateToActive = { currentScreen = ScreenState.ACTIVE_JOURNEY },
                    onNavigateToReadiness = { currentScreen = ScreenState.READINESS_CHECK },
                    onNavigateToSettings = { currentScreen = ScreenState.SETTINGS },
                    onEndJourney = {},
                    onConfirmImportedTicket = handleConfirmImportedTicket,
                    onLookupTicketDestination = handleLookupTicketDestination
                )
            }
        }

        ScreenState.READINESS_CHECK -> {
            BackHandler { currentScreen = ScreenState.HOME }
            ReadinessCheckScreen(
                readinessItems = readinessItems,
                onRefresh = { viewModel.refreshReadiness() },
                onBack = { currentScreen = ScreenState.HOME }
            )
        }

        ScreenState.SETTINGS -> {
            BackHandler { currentScreen = ScreenState.HOME }
            SettingsScreen(
                currentTheme = themePref,
                defaultBufferMinutes = viewModel.getDefaultBufferMinutes(),
                onSelectTheme = { viewModel.setTheme(it) },
                onSelectDefaultBuffer = { viewModel.setDefaultBufferMinutes(it) },
                onClearHistory = { viewModel.clearHistory() },
                onBack = { currentScreen = ScreenState.HOME }
            )
        }
    }
}
