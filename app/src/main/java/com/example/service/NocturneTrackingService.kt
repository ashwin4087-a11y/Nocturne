package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.annotation.VisibleForTesting
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.data.db.NocturneDatabase
import com.example.data.model.AnomalyType
import com.example.data.model.ConfidenceLevel
import com.example.data.model.DistanceSource
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.data.model.ObservationEntity
import com.example.data.model.RouteDeviationState
import com.example.data.model.RouteOption
import com.example.data.model.SimulationScenario
import com.example.data.model.SpeedMeasurementSource
import com.example.data.model.TransitMode
import com.example.data.model.VehicleMovementState
import com.example.data.repository.ActiveRouteHolder
import com.example.engine.AlarmEvaluator
import com.example.engine.AnomalyDetector
import com.example.engine.EtaEngine
import com.example.engine.GeoMath
import com.example.engine.HistoricalCalibrationStore
import com.example.engine.JourneyRuntimeTelemetryHolder
import com.example.engine.MovementDetector
import com.example.engine.RouteIntelligence
import com.example.engine.RuntimeTelemetrySnapshot
import com.example.engine.SpatialAnchorFix
import com.example.location.AdaptivePollingPolicy
import com.example.location.AndroidLocationProvider
import com.example.location.FallbackLocationProvider
import com.example.location.FusedLocationProvider
import com.example.location.LocationEvent
import com.example.location.LocationFailureReason
import com.example.location.LocationPollingProfile
import com.example.location.LocationProvider
import com.example.location.LocationProviderSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

data class RawLocationFix(
    val lat: Double,
    val lon: Double,
    val speedKmh: Double,
    val accuracyMeters: Float,
    val timestamp: Long
)

data class TrackingNotificationSignature(
    val destinationName: String,
    val etaMinutes: Int,
    val etaRange: String,
    val roundedDistanceTenthsKm: Int,
    val statusText: String,
    val isGpsStale: Boolean
)

sealed interface TelemetryEvent {
    data class LocationFix(
        val fix: RawLocationFix,
        val receivedElapsedRealtime: Long,
        val generation: Long
    ) : TelemetryEvent

    data class WatchdogCheck(
        val checkElapsedRealtime: Long,
        val generationSnapshot: Long
    ) : TelemetryEvent
}

class NocturneTrackingService : Service() {

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var locationProvider: LocationProvider? = null
    private var locationCollectionJob: Job? = null
    private var currentPollingProfile: LocationPollingProfile = LocationPollingProfile.HIGH_PRECISION_APPROACH
    private var activeProviderSource: LocationProviderSource? = null
    private var hasReceivedRealFix: Boolean = false

    private var currentJourneyId: Long = -1L
    private var simulationJob: Job? = null
    private var watchdogJob: Job? = null

    // Monotonic fix tracking & generation counter for race-free sequential processing
    private var lastAcceptedFixElapsedRealtime: Long = 0L
    private var lastProfileSwitchElapsedRealtime: Long = 0L
    private var isMarkedStale: Boolean = false
    private var lastSpeedAnchor: SpatialAnchorFix? = null
    private var lastMeasuredSpeedSource: SpeedMeasurementSource? = null
    private var lastMovementState: VehicleMovementState? = null
    private var consecutiveAlarmThresholdHits: Int = 0
    private var lastThresholdJourneyId: Long = -1L
    private var lastRecordedCompletionJourneyId: Long = -1L
    private val historicalCalibrationStore by lazy { HistoricalCalibrationStore(applicationContext) }
    private var lastNotificationSignature: TrackingNotificationSignature? = null
    private var notificationDispatchCount: Int = 0
    private val fixGeneration = AtomicLong(0L)

    // Ordered telemetry channel to guarantee sequential, race-free processing
    private val telemetryChannel = Channel<TelemetryEvent>(capacity = Channel.BUFFERED)

    companion object {
        const val ACTION_START_TRACKING = "com.example.nocturne.ACTION_START_TRACKING"
        const val ACTION_STOP_TRACKING = "com.example.nocturne.ACTION_STOP_TRACKING"
        const val ACTION_SET_SCENARIO = "com.example.nocturne.ACTION_SET_SCENARIO"
        const val EXTRA_JOURNEY_ID = "EXTRA_JOURNEY_ID"
        const val EXTRA_SCENARIO = "EXTRA_SCENARIO"

        const val WATCHDOG_INTERVAL_MS = 5_000L // Check every 5 seconds
        const val STALE_GPS_THRESHOLD_MS = 60_000L // Baseline approach-profile threshold (60s)
        const val PROFILE_SWITCH_COOLDOWN_MS = AdaptivePollingPolicy.DEFAULT_PROFILE_SWITCH_COOLDOWN_MS

        // Injectable monotonic clock for testing
        var clock: ElapsedRealtimeClock = SystemElapsedRealtimeClock

        private val _currentScenarioFlow = MutableStateFlow(SimulationScenario.REAL_GPS)
        val currentScenarioFlow = _currentScenarioFlow.asStateFlow()

        private val _isTrackingActive = MutableStateFlow(false)
        val isTrackingActive = _isTrackingActive.asStateFlow()

        private val _latestHardwareBearingFlow = MutableStateFlow<Pair<Long, Float>?>(null)
        val latestHardwareBearingFlow = _latestHardwareBearingFlow.asStateFlow()
    }

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createChannels(this)
        getOrCreateLocationProvider()

        // Sequential event pipeline consumer
        serviceScope.launch {
            for (event in telemetryChannel) {
                when (event) {
                    is TelemetryEvent.LocationFix -> {
                        processLocationFixSequentially(event.fix, event.receivedElapsedRealtime)
                    }
                    is TelemetryEvent.WatchdogCheck -> {
                        processWatchdogCheckSequentially(event.checkElapsedRealtime, event.generationSnapshot)
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_TRACKING -> {
                val journeyId = intent.getLongExtra(EXTRA_JOURNEY_ID, -1L)
                startTracking(journeyId)
            }
            ACTION_STOP_TRACKING -> {
                stopTracking(cancelActiveRoomJourney = true)
            }
            ACTION_SET_SCENARIO -> {
                val scenarioName = intent.getStringExtra(EXTRA_SCENARIO)
                val scenario = scenarioName?.let {
                    try { SimulationScenario.valueOf(it) } catch (e: Exception) { null }
                } ?: SimulationScenario.REAL_GPS
                setScenario(scenario)
            }
            null -> {
                // Process recreated by OS via START_STICKY: recover active journey from Room if valid
                startTracking(-1L)
            }
        }
        return START_STICKY
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun startTracking(journeyId: Long) {
        if (!hasLocationPermission()) {
            android.util.Log.w("NocturneTracking", "Cannot start location foreground service without location permission")
            _isTrackingActive.value = false
            stopSelf()
            return
        }

        // Idempotency guard: avoid resetting telemetry state or duplicating subscriptions on repeated start intents
        val isSameActiveSession = _isTrackingActive.value &&
            currentJourneyId > 0L &&
            (journeyId == currentJourneyId || journeyId <= 0L)
        if (isSameActiveSession) {
            if (_currentScenarioFlow.value == SimulationScenario.REAL_GPS && locationCollectionJob?.isActive != true) {
                startRealLocationUpdates(currentPollingProfile)
            }
            if (watchdogJob?.isActive != true) {
                startGpsWatchdog()
            }
            return
        }

        currentJourneyId = journeyId
        _isTrackingActive.value = true

        // Initialize monotonic reference with journey-start time to handle missing initial fixes safely
        lastAcceptedFixElapsedRealtime = clock.elapsedRealtime()
        lastProfileSwitchElapsedRealtime = lastAcceptedFixElapsedRealtime
        isMarkedStale = false
        lastSpeedAnchor = null
        lastMeasuredSpeedSource = null
        lastMovementState = null
        consecutiveAlarmThresholdHits = 0
        lastThresholdJourneyId = journeyId
        hasReceivedRealFix = false
        activeProviderSource = null
        lastNotificationSignature = null
        notificationDispatchCount = 0

        val initialNotif = NotificationHelper.buildTrackingNotification(
            this,
            "Transit Journey",
            30,
            "Estimating",
            0.0,
            "Acquiring GPS fix..."
        )

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NotificationHelper.TRACKING_NOTIFICATION_ID,
                    initialNotif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(NotificationHelper.TRACKING_NOTIFICATION_ID, initialNotif)
            }
        } catch (e: Exception) {
            android.util.Log.e("NocturneTracking", "Foreground location service blocked by OS policy: ${e.message}")
            _isTrackingActive.value = false
            currentJourneyId = -1L
            stopSelf()
            return
        }

        // Verify active journey exists in Room and reconcile persisted alarm & verified route geometry
        serviceScope.launch {
            val db = NocturneDatabase.getInstance(applicationContext)
            val journey = if (journeyId > 0L) {
                db.journeyDao().getJourneyById(journeyId)
            } else {
                db.journeyDao().getActiveJourneyDirect()
            }

            if (journey == null || journey.status != JourneyStatus.ACTIVE) {
                android.util.Log.i("NocturneTracking", "No active journey in Room for service start ($journeyId); stopping cleanly.")
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    stopTracking(cancelActiveRoomJourney = false)
                }
                return@launch
            }

            currentJourneyId = journey.id

            val persistedRoute = if (journey.routeDistanceSource == "MAPPED_ROUTE") {
                db.persistedRouteDao().getRouteForJourney(journey.id)
            } else {
                null
            }
            val assessment = RouteIntelligence.assessVerifiedGeometry(
                transportMode = journey.transportMode,
                routeDistanceSource = journey.routeDistanceSource,
                persistedRoute = persistedRoute,
                activeRouteOption = ActiveRouteHolder.activeRouteOption,
                activePolylinePoints = ActiveRouteHolder.activePolylinePoints
            )
            if (assessment.isUsable) {
                ActiveRouteHolder.activePolylinePoints = assessment.polylinePoints
                ActiveRouteHolder.currentTransportMode = journey.transportMode
            }

            reconcileAlarmSchedule(db, journey)

            val notificationManager =
                getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
            notificationManager?.cancel(NotificationHelper.RECOVERY_NOTIFICATION_ID)
            publishTrackingNotificationIfChanged(
                destinationName = journey.destinationName,
                etaMinutes = journey.etaMinutesPoint,
                etaRange = "${journey.etaMinutesLower}-${journey.etaMinutesUpper}m",
                distanceKm = journey.remainingDistanceKm,
                statusText = if (journey.gpsStale) "GPS STALE · TRACKING DEGRADED" else "TRACKING ACTIVE",
                isGpsStale = journey.gpsStale
            )
        }

        if (_currentScenarioFlow.value == SimulationScenario.REAL_GPS) {
            startRealLocationUpdates(LocationPollingProfile.HIGH_PRECISION_APPROACH)
        }
        startGpsWatchdog()
    }

    private fun stopTracking(cancelActiveRoomJourney: Boolean = true) {
        val trackedId = currentJourneyId
        _isTrackingActive.value = false
        _latestHardwareBearingFlow.value = null
        currentJourneyId = -1L
        lastProfileSwitchElapsedRealtime = 0L
        lastSpeedAnchor = null
        lastMeasuredSpeedSource = null
        lastMovementState = null
        consecutiveAlarmThresholdHits = 0
        JourneyRuntimeTelemetryHolder.clearForJourney()
        lastNotificationSignature = null
        stopLocationUpdates()
        simulationJob?.cancel()
        simulationJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        ActiveRouteHolder.clear()
        NocturneAlarmManager.cancelAlarm(applicationContext)
        if (cancelActiveRoomJourney) {
            NotificationHelper.cancelAllJourneyNotifications(applicationContext)
        } else {
            NotificationHelper.cancelActiveTrackingNotifications(applicationContext)
        }

        if (cancelActiveRoomJourney) {
            val appCtx = applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val db = NocturneDatabase.getInstance(appCtx)
                    val target = if (trackedId > 0L) {
                        db.journeyDao().getJourneyById(trackedId)
                    } else {
                        db.journeyDao().getActiveJourneyDirect()
                    }
                    if (target != null && target.status == JourneyStatus.ACTIVE) {
                        db.journeyDao().transitionActiveJourneyStatus(
                            journeyId = target.id,
                            newStatus = JourneyStatus.CANCELLED,
                            completedAt = System.currentTimeMillis()
                        )
                    }
                } catch (e: Exception) {
                    android.util.Log.w("NocturneTracking", "Unable to update cancelled journey state on stop: ${e.message}")
                }
            }
        }

        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {}
        stopSelf()
    }

    /**
     * Dedicated lifecycle-aware Coroutine checking GPS freshness every 5 seconds.
     */
    private fun startGpsWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = serviceScope.launch {
            while (isActive && _isTrackingActive.value) {
                delay(WATCHDOG_INTERVAL_MS)
                if (isActive && _isTrackingActive.value) {
                    val currentGen = fixGeneration.get()
                    val checkTime = clock.elapsedRealtime()
                    telemetryChannel.send(TelemetryEvent.WatchdogCheck(checkTime, currentGen))
                }
            }
        }
    }

    /**
     * Sequential watchdog check executed within the single ordered telemetry pipeline.
     */
    @VisibleForTesting
    suspend fun processWatchdogCheckSequentially(
        checkElapsedRealtime: Long,
        generationSnapshot: Long
    ) {
        // Race condition safeguard: if a newer location fix arrived after this check was enqueued, abort stale update
        if (fixGeneration.get() > generationSnapshot) {
            return
        }

        val silenceDurationMs = checkElapsedRealtime - lastAcceptedFixElapsedRealtime
        val staleThresholdMs = AdaptivePollingPolicy.staleThresholdMsFor(currentPollingProfile)

        if (silenceDurationMs > staleThresholdMs) {
            // Avoid redundant database writes and notification updates while GPS remains stale
            if (isMarkedStale) {
                return
            }

            val db = NocturneDatabase.getInstance(applicationContext)
            val journey = db.journeyDao().getActiveJourneyDirect() ?: return
            if (journey.status != JourneyStatus.ACTIVE) return

            isMarkedStale = true

            // Set degraded state: confidence = UNRELIABLE, gpsStale = true, anomaly = STALE_GPS_DATA
            // Widen upper ETA bound by silence duration without fabricating a new point ETA.
            val silenceMinutes = (silenceDurationMs / 60_000L).toInt().coerceAtLeast(1)
            val widenedUpper = if (journey.etaMinutesUpper > 0) {
                journey.etaMinutesUpper + silenceMinutes
            } else {
                0
            }
            val updatedJourney = journey.copy(
                gpsStale = true,
                confidence = ConfidenceLevel.UNRELIABLE,
                anomalyType = AnomalyType.STALE_GPS_DATA,
                etaMinutesUpper = widenedUpper,
                anomalyDetail = "GPS silent for ${(silenceDurationMs / 1000)}s · Tracking degraded"
            )
            db.journeyDao().updateJourney(updatedJourney)

            // Bump polling profile to high precision while recovering from stale GPS silence
            if (_isTrackingActive.value &&
                _currentScenarioFlow.value == SimulationScenario.REAL_GPS &&
                locationCollectionJob != null &&
                currentPollingProfile != LocationPollingProfile.HIGH_PRECISION_APPROACH
            ) {
                startRealLocationUpdates(LocationPollingProfile.HIGH_PRECISION_APPROACH)
            }

            // Update foreground notification to clearly display "GPS STALE · TRACKING DEGRADED"
            publishTrackingNotificationIfChanged(
                destinationName = journey.destinationName,
                etaMinutes = journey.etaMinutesPoint,
                etaRange = "${journey.etaMinutesLower}-${journey.etaMinutesUpper}m",
                distanceKm = journey.remainingDistanceKm,
                statusText = "GPS STALE · TRACKING DEGRADED",
                isGpsStale = true
            )
        } else {
            // GPS is not stale; ensure flag is reset if within threshold
            if (isMarkedStale) {
                isMarkedStale = false
            }
        }
    }

    private suspend fun reconcileAlarmSchedule(db: NocturneDatabase, journey: JourneyEntity) {
        val decision = AlarmEvaluator.reconcileAlarmOrSnoozeOnRestart(
            persistedScheduledTimestamp = journey.targetScheduledAlarmMs,
            persistedSnoozeTriggerMs = journey.snoozeTriggerAtMs,
            alreadyTriggered = journey.alarmTriggered,
            currentTimeMs = System.currentTimeMillis()
        )

        if (decision.shouldTriggerNow) {
            db.journeyDao().updateJourney(
                journey.copy(
                    alarmTriggered = true,
                    alarmTriggeredTimestamp = System.currentTimeMillis(),
                    snoozeTriggerAtMs = 0L
                )
            )
            NocturneAlarmManager.triggerAlarmNow(
                applicationContext,
                journey.destinationName,
                journey.etaMinutesPoint
            )
        } else if (decision.shouldReschedule) {
            if (decision.isSnooze) {
                NocturneAlarmManager.restoreScheduledSnooze(
                    context = applicationContext,
                    triggerAtMillis = decision.targetTriggerTimeMs,
                    destinationName = journey.destinationName,
                    etaMinutes = journey.etaMinutesPoint
                )
            } else {
                NocturneAlarmManager.scheduleExactAlarm(
                    applicationContext,
                    decision.targetTriggerTimeMs,
                    journey.destinationName,
                    journey.etaMinutesPoint
                )
            }
        }
    }

    private fun getOrCreateLocationProvider(): LocationProvider {
        return locationProvider ?: FallbackLocationProvider(
            preferred = FusedLocationProvider(applicationContext),
            fallback = AndroidLocationProvider(applicationContext)
        ).also { locationProvider = it }
    }

    @SuppressLint("MissingPermission")
    private fun startRealLocationUpdates(
        profile: LocationPollingProfile = LocationPollingProfile.HIGH_PRECISION_APPROACH
    ) {
        if (locationCollectionJob?.isActive == true && currentPollingProfile == profile) {
            return
        }
        locationCollectionJob?.cancel()
        currentPollingProfile = profile
        lastProfileSwitchElapsedRealtime = clock.elapsedRealtime()
        val config = AdaptivePollingPolicy.forProfile(profile)
        val provider = getOrCreateLocationProvider()

        locationCollectionJob = serviceScope.launch {
            provider.observeLocationUpdates(config).collect { event ->
                when (event) {
                    is LocationEvent.ProviderSwitched -> {
                        val previousSource = activeProviderSource
                        activeProviderSource = event.activeSource
                        if (previousSource != event.activeSource) {
                            android.util.Log.i("NocturneTracking", event.reason)
                        }
                    }
                    is LocationEvent.Fix -> {
                        if (_currentScenarioFlow.value == SimulationScenario.REAL_GPS) {
                            val u = event.update
                            val accuracy = u.accuracyMeters ?: return@collect
                            hasReceivedRealFix = true
                            val rawBearing = u.bearingDegrees
                            if (rawBearing != null && !rawBearing.isNaN() && !rawBearing.isInfinite()) {
                                val normalized = ((rawBearing % 360f) + 360f) % 360f
                                _latestHardwareBearingFlow.value = u.timestampMs to normalized
                            }
                            val speedResult = MovementDetector.measureSpeed(
                                lat = u.latitude,
                                lon = u.longitude,
                                accuracyMeters = accuracy,
                                timestampMs = u.timestampMs,
                                receivedElapsedRealtimeMs = clock.elapsedRealtime(),
                                hardwareSpeedMps = u.speedMetersPerSecond,
                                previousAnchor = lastSpeedAnchor
                            )
                            lastSpeedAnchor = speedResult.updatedAnchor
                            lastMeasuredSpeedSource = speedResult.source
                            enqueueLocationFix(
                                lat = u.latitude,
                                lon = u.longitude,
                                speedKmh = speedResult.speedKmhForStorage,
                                accuracyMeters = accuracy,
                                timestamp = u.timestampMs
                            )
                        }
                    }
                    is LocationEvent.Unavailable -> {
                        when (event.reason) {
                            LocationFailureReason.PERMISSION_MISSING,
                            LocationFailureReason.PERMISSION_REVOKED -> {
                                android.util.Log.w("NocturneTracking", event.message)
                                reportPermissionRevokedAndStop()
                            }
                            LocationFailureReason.PROVIDERS_DISABLED,
                            LocationFailureReason.PROVIDER_UNAVAILABLE,
                            LocationFailureReason.HARDWARE_ERROR -> {
                                android.util.Log.w("NocturneTracking", event.message)
                                reportProviderUnavailableStatus(event.message)
                            }
                            LocationFailureReason.STALE_FIX,
                            LocationFailureReason.INACCURATE_FIX -> {
                                android.util.Log.d("NocturneTracking", event.message)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun reportPermissionRevokedAndStop() {
        try {
            val db = NocturneDatabase.getInstance(applicationContext)
            val journey = db.journeyDao().getActiveJourneyDirect()
            if (journey != null && journey.status == JourneyStatus.ACTIVE) {
                db.journeyDao().updateJourney(
                    journey.copy(
                        confidence = ConfidenceLevel.UNRELIABLE,
                        anomalyDetail = "Location permission revoked; live GPS tracking stopped. Grant location access in NOCTURNE to resume."
                    )
                )
                NotificationHelper.createChannels(applicationContext)
                val notif = NotificationHelper.buildRecoveryPromptNotification(
                    context = applicationContext,
                    destinationName = journey.destinationName,
                    permissionMissing = true
                )
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
                nm?.notify(NotificationHelper.RECOVERY_NOTIFICATION_ID, notif)
            }
        } catch (_: Exception) {}
        kotlinx.coroutines.withContext(Dispatchers.Main) {
            // Preserve journey as ACTIVE in Room while halting location FGS honestly until user grants permission
            stopTracking(cancelActiveRoomJourney = false)
        }
    }

    private suspend fun reportProviderUnavailableStatus(reason: String) {
        val db = NocturneDatabase.getInstance(applicationContext)
        val journey = db.journeyDao().getActiveJourneyDirect() ?: return
        if (journey.status != JourneyStatus.ACTIVE) return
        val updated = journey.copy(
            confidence = ConfidenceLevel.UNRELIABLE,
            anomalyDetail = reason
        )
        db.journeyDao().updateJourney(updated)
        publishTrackingNotificationIfChanged(
            destinationName = journey.destinationName,
            etaMinutes = journey.etaMinutesPoint,
            etaRange = "${journey.etaMinutesLower}-${journey.etaMinutesUpper}m",
            distanceKm = journey.remainingDistanceKm,
            statusText = "LOCATION UNAVAILABLE · PAUSED",
            isGpsStale = true
        )
    }

    private fun stopLocationUpdates() {
        locationCollectionJob?.cancel()
        locationCollectionJob = null
        activeProviderSource = null
    }

    fun setScenario(scenario: SimulationScenario) {
        _currentScenarioFlow.value = scenario
        simulationJob?.cancel()

        if (scenario == SimulationScenario.REAL_GPS) {
            if (_isTrackingActive.value) {
                startRealLocationUpdates(currentPollingProfile)
            }
        } else {
            stopLocationUpdates()
            startSimulationLoop(scenario)
        }
    }

    private fun startSimulationLoop(scenario: SimulationScenario) {
        simulationJob = serviceScope.launch {
            val db = NocturneDatabase.getInstance(applicationContext)
            var currentJourney = db.journeyDao().getActiveJourneyDirect() ?: return@launch
            val destLat = currentJourney.destinationLat
            val destLon = currentJourney.destinationLon

            var simLat = destLat - 0.50
            var simLon = destLon - 0.40
            var simSpeed = 70.0

            while (isActive && _isTrackingActive.value) {
                currentJourney = db.journeyDao().getActiveJourneyDirect() ?: break
                if (currentJourney.status != JourneyStatus.ACTIVE) break

                when (scenario) {
                    SimulationScenario.STEADY_CRUISE -> {
                        simSpeed = 65.0
                        simLat += (destLat - simLat) * 0.03
                        simLon += (destLon - simLon) * 0.03
                    }
                    SimulationScenario.EXTENDED_REST_STOP -> {
                        simSpeed = 0.5 // Vehicle stationary at rest stop
                    }
                    SimulationScenario.EARLY_FAST_RUN -> {
                        simSpeed = 105.0 // High-speed expressway run
                        simLat += (destLat - simLat) * 0.06
                        simLon += (destLon - simLon) * 0.06
                    }
                    SimulationScenario.OFF_ROUTE_DIVERSION -> {
                        simSpeed = 60.0
                        simLat -= 0.015 // Moving away from destination
                        simLon -= 0.015
                    }
                    SimulationScenario.GPS_TUNNEL_BLACKOUT -> {
                        delay(6000L) // No fixes emitted! Watchdog will detect silence > 60s
                        continue
                    }
                    else -> {}
                }

                enqueueLocationFix(
                    lat = simLat,
                    lon = simLon,
                    speedKmh = simSpeed,
                    accuracyMeters = 15f,
                    timestamp = System.currentTimeMillis()
                )

                delay(4000L)
            }
        }
    }

    @VisibleForTesting
    fun enqueueLocationFix(
        lat: Double,
        lon: Double,
        speedKmh: Double,
        accuracyMeters: Float,
        timestamp: Long
    ) {
        // Enforce boundary checks: reject malformed or out-of-range coordinates
        if (!GeoMath.isValidCoordinate(lat, lon)) {
            return
        }
        val safeSpeed = if (GeoMath.isValidSpeed(speedKmh)) speedKmh else 0.0
        val safeAccuracy = if (GeoMath.isValidAccuracy(accuracyMeters)) accuracyMeters else 50f
        val safeTimestamp = if (timestamp > 0) timestamp else System.currentTimeMillis()

        val gen = fixGeneration.incrementAndGet()
        val fix = RawLocationFix(lat, lon, safeSpeed, safeAccuracy, safeTimestamp)
        val event = TelemetryEvent.LocationFix(
            fix = fix,
            receivedElapsedRealtime = clock.elapsedRealtime(),
            generation = gen
        )
        telemetryChannel.trySend(event)
    }

    /**
     * Sequential, race-free processing of incoming location observations.
     */
    @VisibleForTesting
    suspend fun processLocationFixSequentially(
        fix: RawLocationFix,
        receivedElapsedRealtime: Long
    ) {
        if (!GeoMath.isValidCoordinate(fix.lat, fix.lon) || !GeoMath.isValidAccuracy(fix.accuracyMeters)) {
            return
        }
        val db = NocturneDatabase.getInstance(applicationContext)
        val journey = db.journeyDao().getActiveJourneyDirect() ?: return
        if (journey.status != JourneyStatus.ACTIVE) return

        // Reject out-of-order or exact duplicate GPS timestamps once a real coordinate fix exists
        val hasPreviousFixCoords = journey.lastKnownLat != null && journey.lastKnownLon != null
        if (hasPreviousFixCoords && journey.lastFixTimestamp > 0L && fix.timestamp < journey.lastFixTimestamp) {
            return
        }
        if (hasPreviousFixCoords &&
            journey.lastFixTimestamp > 0L &&
            fix.timestamp == journey.lastFixTimestamp &&
            kotlin.math.abs(fix.lat - journey.lastKnownLat!!) < 1e-6 &&
            kotlin.math.abs(fix.lon - journey.lastKnownLon!!) < 1e-6
        ) {
            return
        }

        // Update monotonic fix timestamp & clear stale state on GPS recovery
        lastAcceptedFixElapsedRealtime = receivedElapsedRealtime
        isMarkedStale = false

        // 1. Verify persisted/active route geometry (separating road & rail modes) and compute polyline-aware distance
        val persistedRoute = if (journey.routeDistanceSource == "MAPPED_ROUTE") {
            db.persistedRouteDao().getRouteForJourney(journey.id)
        } else {
            null
        }
        val geometryAssessment = RouteIntelligence.assessVerifiedGeometry(
            transportMode = journey.transportMode,
            routeDistanceSource = journey.routeDistanceSource,
            persistedRoute = persistedRoute,
            activeRouteOption = ActiveRouteHolder.activeRouteOption,
            activePolylinePoints = ActiveRouteHolder.activePolylinePoints
        )
        if (geometryAssessment.isUsable) {
            ActiveRouteHolder.activePolylinePoints = geometryAssessment.polylinePoints
            ActiveRouteHolder.currentTransportMode = journey.transportMode
            if (ActiveRouteHolder.activeRouteOption == null && persistedRoute != null) {
                ActiveRouteHolder.activeRouteOption = RouteOption(
                    id = "persisted_${persistedRoute.id}",
                    mode = if (persistedRoute.routeType == "RAIL_CORRIDOR") TransitMode.RAIL_CORRIDOR else TransitMode.HIGHWAY_BUS,
                    summary = persistedRoute.summary,
                    distanceKm = persistedRoute.distanceKm,
                    durationMinutes = persistedRoute.durationMinutes,
                    distanceSource = DistanceSource.MAPPED_ROUTE,
                    isApproximate = persistedRoute.routeType != "RAIL_CORRIDOR",
                    isCached = true,
                    polylinePoints = geometryAssessment.polylinePoints,
                    providerName = persistedRoute.providerName,
                    providerProvenance = persistedRoute.providerProvenance,
                    verificationStatus = persistedRoute.verificationStatus,
                    retrievedAtMs = persistedRoute.retrievedAtMs
                )
            }
        } else {
            ActiveRouteHolder.activePolylinePoints = emptyList()
        }

        val distanceAssessment = RouteIntelligence.computeRemainingRouteDistance(
            currentLat = fix.lat,
            currentLon = fix.lon,
            destLat = journey.destinationLat,
            destLon = journey.destinationLon,
            circuityFactor = journey.routeCircuityFactor,
            transportMode = journey.transportMode,
            geometryAssessment = geometryAssessment
        )
        val straightLineKm = distanceAssessment.straightLineKm
        val remainingRouteKm = distanceAssessment.effectiveRemainingKm

        // 2. Persist Observation
        val observation = ObservationEntity(
            journeyId = journey.id,
            timestamp = fix.timestamp,
            lat = fix.lat,
            lon = fix.lon,
            speedKmh = fix.speedKmh,
            accuracyMeters = fix.accuracyMeters,
            distanceToDestKm = remainingRouteKm
        )
        db.observationDao().insertObservation(observation)

        val recentObservations = db.observationDao().getRecentObservations(journey.id)

        if (lastThresholdJourneyId != journey.id) {
            lastThresholdJourneyId = journey.id
            consecutiveAlarmThresholdHits = 0
            lastMovementState = null
        }

        // 3. Stop-Aware, Movement-Aware, and Verified-Route-Aware ETA Calculation
        val historicalSpeedMultiplier = historicalCalibrationStore.getSpeedMultiplierForMode(journey.transportMode)
        val etaResult = EtaEngine.calculateEta(
            remainingRouteKm = remainingRouteKm,
            straightLineKm = straightLineKm,
            recentObservations = recentObservations,
            lastFixTimestamp = fix.timestamp,
            isRouteAware = geometryAssessment.isUsable,
            currentTimeMs = fix.timestamp,
            hasVerifiedRouteGeometry = geometryAssessment.isUsable,
            geometryLimitationReason = distanceAssessment.limitationNotice,
            crossTrackOffCorridorKm = distanceAssessment.crossTrackKm,
            latestAccuracyMeters = fix.accuracyMeters,
            latestSpeedSource = lastMeasuredSpeedSource,
            transportMode = journey.transportMode,
            historicalSpeedMultiplier = historicalSpeedMultiplier,
            previousMovementState = lastMovementState
        )
        lastMovementState = etaResult.movementState

        // Adapt location polling cadence to distance, motion, and GPS state with hysteresis
        if (_isTrackingActive.value &&
            _currentScenarioFlow.value == SimulationScenario.REAL_GPS &&
            locationCollectionJob != null
        ) {
            val desiredProfile = AdaptivePollingPolicy.selectProfile(
                remainingDistanceKm = remainingRouteKm,
                speedKmh = if (etaResult.movementState == VehicleMovementState.SPEED_UNKNOWN) etaResult.effectiveSpeedKmh else fix.speedKmh,
                isStationary = etaResult.isStationary,
                gpsStale = false,
                hasFixYet = true
            )
            val elapsedSinceSwitch = (receivedElapsedRealtime - lastProfileSwitchElapsedRealtime).coerceAtLeast(0L)
            if (AdaptivePollingPolicy.shouldSwitchProfile(
                    currentProfile = currentPollingProfile,
                    desiredProfile = desiredProfile,
                    remainingDistanceKm = remainingRouteKm,
                    gpsStale = false,
                    hasFixYet = true,
                    elapsedSinceLastSwitchMs = elapsedSinceSwitch,
                    cooldownMs = PROFILE_SWITCH_COOLDOWN_MS
                )
            ) {
                startRealLocationUpdates(desiredProfile)
            }
        }

        // Restore persisted deviation hysteresis state across process death if in-memory cache was cleared
        if (ActiveRouteHolder.lastDeviationEvaluation == null && journey.deviationState.isNotBlank()) {
            val restoredState = runCatching { RouteDeviationState.valueOf(journey.deviationState) }.getOrNull()
            if (restoredState != null && restoredState != RouteDeviationState.UNAVAILABLE_GEOMETRY) {
                ActiveRouteHolder.previousDeviationState = restoredState
                if (restoredState == RouteDeviationState.CONFIRMED_DEVIATION) {
                    ActiveRouteHolder.consecutiveDeviations = maxOf(
                        ActiveRouteHolder.consecutiveDeviations,
                        com.example.engine.RouteDeviationEvaluator.REQUIRED_CONSECUTIVE_FIXES
                    )
                }
            }
        }

        // 4. Transparent Anomaly Detection with verified corridor geometry deviation support
        val verifiedPolyline = geometryAssessment.polylinePoints
        val anomalyResult = AnomalyDetector.detectAnomaly(
            currentRemainingKm = remainingRouteKm,
            currentEtaMinutes = etaResult.pointMinutes,
            previousEtaMinutes = journey.etaMinutesPoint,
            lastFixTimestamp = fix.timestamp,
            recentObservations = recentObservations,
            currentTimeMs = fix.timestamp,
            currentLat = fix.lat,
            currentLon = fix.lon,
            currentAccuracyMeters = fix.accuracyMeters,
            referencePolyline = verifiedPolyline,
            hasVerifiedRouteGeometry = geometryAssessment.isUsable
        )

        // 5. Durable Alarm Evaluation with consecutive confirmation gating
        val inThresholdBand = etaResult.pointMinutes <= journey.wakeUpBufferMinutes ||
            (etaResult.confidence == ConfidenceLevel.UNRELIABLE &&
                etaResult.lowerMinutes <= journey.wakeUpBufferMinutes &&
                (etaResult.pointMinutes - journey.wakeUpBufferMinutes) <= 4)
        if (inThresholdBand && !journey.alarmTriggered) {
            consecutiveAlarmThresholdHits++
        } else if (!inThresholdBand) {
            consecutiveAlarmThresholdHits = 0
        }

        val alarmDecision = AlarmEvaluator.evaluate(
            etaResult = etaResult,
            wakeUpBufferMinutes = journey.wakeUpBufferMinutes,
            alreadyTriggered = journey.alarmTriggered,
            persistedTargetTriggerMs = journey.targetScheduledAlarmMs,
            currentTimeMs = fix.timestamp,
            consecutiveThresholdHits = consecutiveAlarmThresholdHits,
            requiredThresholdConfirmations = if (lastMeasuredSpeedSource == null) 1 else 2
        )

        var newAlarmTriggered = journey.alarmTriggered
        var alarmTriggeredTimestamp = journey.alarmTriggeredTimestamp
        var updatedScheduledTimeMs = journey.targetScheduledAlarmMs

        if (alarmDecision.shouldTriggerNow && !journey.alarmTriggered) {
            newAlarmTriggered = true
            alarmTriggeredTimestamp = System.currentTimeMillis()
            updatedScheduledTimeMs = fix.timestamp
            // Persist alarmTriggered = true before firing so restarts or concurrent checks cannot double-fire
            db.journeyDao().updateJourney(
                journey.copy(
                    alarmTriggered = true,
                    alarmTriggeredTimestamp = alarmTriggeredTimestamp,
                    targetScheduledAlarmMs = updatedScheduledTimeMs
                )
            )
            NocturneAlarmManager.triggerAlarmNow(
                applicationContext,
                journey.destinationName,
                etaResult.pointMinutes
            )
        } else if (alarmDecision.shouldReschedule) {
            updatedScheduledTimeMs = alarmDecision.targetTriggerTimeMs
            NocturneAlarmManager.scheduleExactAlarm(
                applicationContext,
                alarmDecision.targetTriggerTimeMs,
                journey.destinationName,
                etaResult.pointMinutes
            )
        }

        val eval = ActiveRouteHolder.lastDeviationEvaluation
        val devStateStr = eval?.state?.name
            ?: (if (!geometryAssessment.isUsable) RouteDeviationState.UNAVAILABLE_GEOMETRY.name else RouteDeviationState.NORMAL.name)
        val crossTrackKm = eval?.crossTrackDistanceKm ?: distanceAssessment.crossTrackKm

        // Preserve any concurrent active snooze trigger without re-injecting stale pre-dismissal snapshots
        val latestSnoozeMs = if (alarmDecision.shouldTriggerNow && !journey.alarmTriggered) {
            0L
        } else if (NocturneAlarmManager.isSnoozePending) {
            val dbSnooze = db.journeyDao().getJourneyById(journey.id)?.snoozeTriggerAtMs ?: 0L
            maxOf(dbSnooze, NocturneAlarmManager.lastSnoozeTriggerAtMs)
        } else {
            db.journeyDao().getJourneyById(journey.id)?.snoozeTriggerAtMs ?: 0L
        }

        // 6. Persist Updated Journey State Durably in Room (clearing gpsStale on recovery)
        val persistedSpeedKmh = if (etaResult.movementState == VehicleMovementState.STATIONARY) 0.0 else fix.speedKmh
        val updatedJourney = journey.copy(
            lastKnownLat = fix.lat,
            lastKnownLon = fix.lon,
            lastKnownSpeedKmh = persistedSpeedKmh,
            lastKnownAccuracyMeters = fix.accuracyMeters,
            lastFixTimestamp = fix.timestamp,
            remainingDistanceKm = remainingRouteKm,
            straightLineDistanceKm = straightLineKm,
            isRouteAware = etaResult.isRouteAware,
            etaMinutesPoint = etaResult.pointMinutes,
            etaMinutesLower = etaResult.lowerMinutes,
            etaMinutesUpper = etaResult.upperMinutes,
            confidence = if (anomalyResult.isAnomaly) anomalyResult.confidenceImpact else etaResult.confidence,
            anomalyType = anomalyResult.type,
            anomalyDetail = if (anomalyResult.isAnomaly) anomalyResult.explanation else etaResult.explanation,
            alarmTriggered = newAlarmTriggered,
            alarmTriggeredTimestamp = alarmTriggeredTimestamp,
            targetScheduledAlarmMs = updatedScheduledTimeMs,
            snoozeTriggerAtMs = latestSnoozeMs,
            isVehicleStationary = etaResult.isStationary,
            stationaryDurationMs = etaResult.stationaryDurationMs,
            gpsStale = false, // Cleanly cleared on recovery
            deviationState = devStateStr,
            crossTrackDistanceKm = crossTrackKm
        )
        db.journeyDao().updateJourney(updatedJourney)

        // Publish live runtime snapshot so UI arrival time and 3-state movement label stay coherent
        JourneyRuntimeTelemetryHolder.publish(
            RuntimeTelemetrySnapshot(
                journeyId = journey.id,
                estimatedArrivalTimeMs = etaResult.estimatedArrivalTimeMs,
                etaEvaluatedAtMs = fix.timestamp,
                movementState = etaResult.movementState,
                effectiveSpeedKmh = etaResult.effectiveSpeedKmh,
                targetAlarmTriggerMs = updatedScheduledTimeMs
            )
        )

        // Record objective wake-up timing metric on verified physical arrival inside destination perimeter
        if (updatedJourney.alarmTriggered &&
            (updatedJourney.alarmTriggeredTimestamp ?: 0L) > 0L &&
            (remainingRouteKm <= 0.25 || straightLineKm <= 0.20) &&
            fix.accuracyMeters <= EtaEngine.MAX_ARRIVAL_ACCURACY_METERS &&
            lastRecordedCompletionJourneyId != updatedJourney.id
        ) {
            lastRecordedCompletionJourneyId = updatedJourney.id
            historicalCalibrationStore.recordVerifiedCompletion(
                journey = updatedJourney,
                actualArrivalTimestampMs = fix.timestamp,
                observedTripDistanceKm = persistedRoute?.distanceKm ?: 0.0
            )
        }

        // 7. Update Ongoing Foreground Notification (deduplicated to avoid binder/UI churn)
        publishTrackingNotificationIfChanged(
            destinationName = journey.destinationName,
            etaMinutes = etaResult.pointMinutes,
            etaRange = "${etaResult.lowerMinutes}-${etaResult.upperMinutes}m",
            distanceKm = remainingRouteKm,
            statusText = if (etaResult.isStationary) "STOPPED (${(etaResult.stationaryDurationMs/60000)}m)" else if (anomalyResult.isAnomaly) anomalyResult.type.name else etaResult.confidence.name,
            isGpsStale = false
        )
    }

    private fun publishTrackingNotificationIfChanged(
        destinationName: String,
        etaMinutes: Int,
        etaRange: String,
        distanceKm: Double,
        statusText: String,
        isGpsStale: Boolean
    ) {
        val signature = TrackingNotificationSignature(
            destinationName = destinationName,
            etaMinutes = etaMinutes,
            etaRange = etaRange,
            roundedDistanceTenthsKm = (distanceKm * 10).toInt(),
            statusText = statusText,
            isGpsStale = isGpsStale
        )
        if (signature == lastNotificationSignature) {
            return
        }
        lastNotificationSignature = signature
        val notif = NotificationHelper.buildTrackingNotification(
            context = applicationContext,
            destinationName = destinationName,
            etaMinutes = etaMinutes,
            etaRange = etaRange,
            distanceKm = distanceKm,
            statusText = statusText,
            isGpsStale = isGpsStale
        )
        val notificationManager =
            getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
        notificationManager?.notify(NotificationHelper.TRACKING_NOTIFICATION_ID, notif)
        notificationDispatchCount++
    }

    override fun onDestroy() {
        stopLocationUpdates()
        simulationJob?.cancel()
        watchdogJob?.cancel()
        telemetryChannel.close()
        serviceScope.cancel()
        _isTrackingActive.value = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // Testing hooks
    @VisibleForTesting
    fun getLastAcceptedFixElapsedRealtime(): Long = lastAcceptedFixElapsedRealtime

    @VisibleForTesting
    fun setLastAcceptedFixElapsedRealtimeForTest(time: Long) {
        lastAcceptedFixElapsedRealtime = time
    }

    @VisibleForTesting
    fun isMarkedStaleForTest(): Boolean = isMarkedStale

    @VisibleForTesting
    fun getFixGenerationForTest(): Long = fixGeneration.get()

    @VisibleForTesting
    fun setLocationProviderForTest(provider: LocationProvider) {
        locationProvider = provider
    }

    @VisibleForTesting
    fun getCurrentPollingProfileForTest(): LocationPollingProfile = currentPollingProfile

    @VisibleForTesting
    fun setPollingProfileForTest(profile: LocationPollingProfile) {
        currentPollingProfile = profile
    }

    @VisibleForTesting
    fun getCurrentStaleThresholdMsForTest(): Long =
        AdaptivePollingPolicy.staleThresholdMsFor(currentPollingProfile)

    @VisibleForTesting
    fun getNotificationDispatchCountForTest(): Int = notificationDispatchCount

    @VisibleForTesting
    fun getActiveProviderSourceForTest(): LocationProviderSource? = activeProviderSource
}
