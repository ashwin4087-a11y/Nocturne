package com.example

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.model.ConfidenceLevel
import com.example.data.model.DistanceSource
import com.example.data.model.EtaResult
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.data.model.ObservationEntity
import com.example.data.model.PersistedRouteEntity
import com.example.data.model.RouteOption
import com.example.data.model.SpeedMeasurementSource
import com.example.data.model.TransitMode
import com.example.data.model.VehicleMovementState
import com.example.data.repository.ActiveRouteHolder
import com.example.data.repository.JourneyRepository
import com.example.data.repository.UserSettingsRepository
import com.example.engine.AlarmEvaluator
import com.example.engine.EtaEngine
import com.example.engine.HistoricalCalibrationStore
import com.example.engine.MovementDetector
import com.example.engine.RouteIntelligence
import com.example.engine.SpatialAnchorFix
import com.example.engine.WakeUpAccuracyEvaluator
import com.example.engine.WakeUpWindowClassification
import com.example.location.FallbackLocationProvider
import com.example.location.LocationEvent
import com.example.location.LocationFailureReason
import com.example.location.LocationPollingProfile
import com.example.location.LocationProvider
import com.example.location.LocationProviderSource
import com.example.location.LocationRequestConfig
import com.example.location.LocationUpdate
import com.example.map.HeadingSource
import com.example.map.LiveMapGeometry
import com.example.receiver.NocturneAlarmReceiver
import com.example.service.NocturneAlarmManager
import com.example.service.NocturneTrackingService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.TimeZone
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RealWorldSprintRegressionTest {

    private lateinit var app: NocturneApplication
    private lateinit var db: NocturneDatabase
    private lateinit var alarmManager: AlarmManager

    @Before
    fun setUp(): Unit = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        db = NocturneDatabase.getInstance(app)
        db.observationDao().clearAllObservations()
        db.persistedRouteDao().clearAllRoutes()
        db.journeyDao().clearAllJourneys()
        ActiveRouteHolder.clear()
        NocturneAlarmManager.resetForTest(app)
        alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        app.getSharedPreferences("nocturne_historical_calibration", Context.MODE_PRIVATE).edit().clear().apply()
    }

    @After
    fun tearDown(): Unit = runBlocking {
        ActiveRouteHolder.clear()
        NocturneAlarmManager.resetForTest(app)
        db.observationDao().clearAllObservations()
        db.persistedRouteDao().clearAllRoutes()
        db.journeyDao().clearAllJourneys()
    }

    // ------------------------------------------------------------------------
    // PRIORITY 1: Wake-up Accuracy, Premature Trigger Prevention, Receiver Guard
    // ------------------------------------------------------------------------

    @Test
    fun `default wake-up target remains 15m and single noisy LOW fix does not trigger prematurely`() {
        assertEquals(15, UserSettingsRepository.DEFAULT_WAKE_UP_BUFFER_MINUTES)
        assertEquals(15, WakeUpAccuracyEvaluator.DEFAULT_TARGET_LEAD_MINUTES)

        val now = 1_766_500_000_000L
        // Point ETA 20m, lower bound 14m, confidence LOW -> previously expanded +6m and triggered immediately!
        val noisyLowConfidenceEta = EtaResult(
            pointMinutes = 20,
            lowerMinutes = 14,
            upperMinutes = 28,
            confidence = ConfidenceLevel.LOW,
            distanceRemainingKm = 18.0,
            straightLineKm = 15.0,
            effectiveSpeedKmh = 54.0,
            isStationary = false,
            stationaryDurationMs = 0L,
            isRouteAware = true,
            explanation = "Variable highway speed",
            movementState = VehicleMovementState.MOVING,
            estimatedArrivalTimeMs = now + 20 * 60_000L
        )
        val decisionLow = AlarmEvaluator.evaluate(
            etaResult = noisyLowConfidenceEta,
            wakeUpBufferMinutes = 15,
            alreadyTriggered = false,
            persistedTargetTriggerMs = 0L,
            currentTimeMs = now,
            consecutiveThresholdHits = 1,
            requiredThresholdConfirmations = 2
        )
        assertFalse("ConfidenceLevel.LOW + 5m must NOT prematurely fire before 15m threshold", decisionLow.shouldTriggerNow)

        // Single outlier fix dipping to 15m still awaits second confirmation unless imminent
        val singleDipEta = noisyLowConfidenceEta.copy(
            pointMinutes = 15,
            distanceRemainingKm = 12.0,
            estimatedArrivalTimeMs = now + 15 * 60_000L
        )
        val singleHitDecision = AlarmEvaluator.evaluate(
            etaResult = singleDipEta,
            wakeUpBufferMinutes = 15,
            alreadyTriggered = false,
            persistedTargetTriggerMs = 0L,
            currentTimeMs = now,
            consecutiveThresholdHits = 1,
            requiredThresholdConfirmations = 2
        )
        assertFalse("Single noisy fix must wait for 2nd confirming fix", singleHitDecision.shouldTriggerNow)

        val confirmedDecision = AlarmEvaluator.evaluate(
            etaResult = singleDipEta,
            wakeUpBufferMinutes = 15,
            alreadyTriggered = false,
            persistedTargetTriggerMs = singleHitDecision.targetTriggerTimeMs,
            currentTimeMs = now + 15_000L,
            consecutiveThresholdHits = 2,
            requiredThresholdConfirmations = 2
        )
        assertTrue("Two consecutive fixes inside 15m buffer must trigger alarm", confirmedDecision.shouldTriggerNow)
    }

    @Test
    fun `rescheduling updates trigger cleanly when ETA shifts 3m+ without duplicates across midnight`() {
        // 23:45 local-independent UTC test crossing midnight cleanly
        val oldTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
            val now = 1_766_513_700_000L // ~23:45 IST
            val etaFirst = EtaResult(
                pointMinutes = 90,
                lowerMinutes = 80,
                upperMinutes = 102,
                confidence = ConfidenceLevel.MEDIUM,
                distanceRemainingKm = 82.0,
                straightLineKm = 70.0,
                effectiveSpeedKmh = 55.0,
                isStationary = false,
                stationaryDurationMs = 0L,
                isRouteAware = true,
                explanation = "Cruising",
                movementState = VehicleMovementState.MOVING,
                estimatedArrivalTimeMs = now + 90 * 60_000L
            )
            val d1 = AlarmEvaluator.evaluate(etaFirst, 15, alreadyTriggered = false, persistedTargetTriggerMs = 0L, currentTimeMs = now)
            assertTrue(d1.shouldReschedule)
            assertEquals(now + 75 * 60_000L, d1.targetTriggerTimeMs)

            // Schedule via NocturneAlarmManager twice for shifted ETA -> PendingIntent deduplication keeps count == 1
            NocturneAlarmManager.exactAlarmCapabilityForTest = true
            NocturneAlarmManager.scheduleExactAlarm(app, d1.targetTriggerTimeMs, "Tirunelveli", 90)
            val shadowAm = Shadows.shadowOf(alarmManager)
            assertEquals(1, shadowAm.scheduledAlarms.size)

            // Traffic delays ETA by 8 minutes -> must reschedule cleanly
            val t2 = now + 60_000L
            val etaDelayed = etaFirst.copy(pointMinutes = 98, estimatedArrivalTimeMs = t2 + 98 * 60_000L)
            val d2 = AlarmEvaluator.evaluate(etaDelayed, 15, alreadyTriggered = false, persistedTargetTriggerMs = d1.targetTriggerTimeMs, currentTimeMs = t2)
            assertTrue(d2.shouldReschedule)
            NocturneAlarmManager.scheduleExactAlarm(app, d2.targetTriggerTimeMs, "Tirunelveli", 98)
            assertEquals("Replacing exact alarm must never leak duplicate alarms", 1, shadowAm.scheduledAlarms.size)
        } finally {
            TimeZone.setDefault(oldTz)
        }
    }

    @Test
    fun `stale AlarmManager non-snooze broadcast reschedules instead of waking 51 minutes early when live GPS disagrees`(): Unit = runBlocking {
        val now = System.currentTimeMillis()
        val jId = JourneyRepository(db.journeyDao(), db.observationDao()).startNewJourney(
            destinationName = "Tirunelveli",
            destinationLat = 8.7290,
            destinationLon = 77.7126,
            wakeUpBufferMinutes = 15
        )
        val active = db.journeyDao().getJourneyById(jId)!!
        db.journeyDao().updateJourney(
            active.copy(
                lastKnownLat = 9.35,
                lastKnownLon = 77.95,
                lastFixTimestamp = now - 20_000L, // Fresh GPS fix 20s ago
                etaMinutesPoint = 51,             // Actual arrival is still 51m away!
                gpsStale = false,
                alarmTriggered = false
            )
        )

        NocturneAlarmManager.exactAlarmCapabilityForTest = true
        NocturneAlarmReceiver().onReceive(
            app,
            Intent(NocturneAlarmReceiver.ACTION_ALARM_TRIGGER).apply {
                putExtra("EXTRA_DESTINATION", "Tirunelveli")
                putExtra("EXTRA_ETA", 15)
                putExtra("EXTRA_IS_SNOOZE", false)
            }
        )
        delay(150L)

        assertFalse("Fresh live GPS showing 51m remaining must block 36m-early alarm firing", NocturneAlarmManager.isAlarmRinging.value)
        val updated = db.journeyDao().getJourneyById(jId)!!
        assertFalse(updated.alarmTriggered)
        assertTrue("Stale broadcast must reschedule alarm closer to actual arrival minus 15m", updated.targetScheduledAlarmMs > now + 20 * 60_000L)
        assertEquals(1, Shadows.shadowOf(alarmManager).scheduledAlarms.size)
    }

    @Test
    fun `WakeUpAccuracyEvaluator computes signed error and HistoricalCalibrationStore learns idempotently only from completed trips`() {
        val arrivalMs = 1_766_545_200_000L // 08:30
        val baseJourney = JourneyEntity(
            id = 42L,
            destinationName = "Tirunelveli",
            destinationLat = 8.7290,
            destinationLon = 77.7126,
            wakeUpBufferMinutes = 15,
            status = JourneyStatus.COMPLETED,
            startTimestamp = arrivalMs - 10 * 3_600_000L,
            completedTimestamp = arrivalMs,
            remainingDistanceKm = 0.2,
            alarmTriggered = true,
            alarmTriggeredTimestamp = arrivalMs - 51 * 60_000L, // 07:39 -> 51m lead!
            transportMode = "BUS"
        )

        val early = WakeUpAccuracyEvaluator.evaluate(baseJourney, arrivalMs)
        assertEquals(WakeUpWindowClassification.BEFORE_WINDOW, early.classification)
        assertEquals(51.0, early.actualLeadTimeMinutes!!, 0.05)
        assertEquals(36.0, early.signedTimingErrorMinutes!!, 0.05)
        assertEquals(36.0, early.absoluteTimingErrorMinutes!!, 0.05)

        val onTarget = WakeUpAccuracyEvaluator.evaluate(baseJourney.copy(alarmTriggeredTimestamp = arrivalMs - 15 * 60_000L), arrivalMs)
        assertEquals(WakeUpWindowClassification.ON_TARGET, onTarget.classification)
        assertEquals(0.0, onTarget.signedTimingErrorMinutes!!, 0.05)

        val late = WakeUpAccuracyEvaluator.evaluate(baseJourney.copy(alarmTriggeredTimestamp = arrivalMs - 6 * 60_000L), arrivalMs)
        assertEquals(WakeUpWindowClassification.AFTER_WINDOW, late.classification)
        assertEquals(-9.0, late.signedTimingErrorMinutes!!, 0.05)

        val notFired = WakeUpAccuracyEvaluator.evaluate(baseJourney.copy(alarmTriggered = false, alarmTriggeredTimestamp = null), arrivalMs)
        assertEquals(WakeUpWindowClassification.NOT_FIRED, notFired.classification)
        assertNull(notFired.actualLeadTimeMinutes)

        val store = HistoricalCalibrationStore(app)
        assertEquals(1.0, store.getSpeedMultiplierForMode("BUS"), 0.001)
        store.recordVerifiedCompletion(baseJourney, arrivalMs, observedTripDistanceKm = 582.0)
        val afterFirst = store.getSpeedMultiplierForMode("BUS")
        assertTrue(afterFirst in 0.85..1.15)
        // Duplicate call for same journeyId must remain idempotent
        store.recordVerifiedCompletion(baseJourney, arrivalMs, observedTripDistanceKm = 582.0)
        assertEquals(afterFirst, store.getSpeedMultiplierForMode("BUS"), 0.0001)
        assertEquals(1, store.getAccuracyRecords().size)
    }

    // ------------------------------------------------------------------------
    // PRIORITY 2: 3-State Movement Detection & Coarse ±51m Missing Speed
    // ------------------------------------------------------------------------

    @Test
    fun `missing speed at +-51m keeps SPEED_UNKNOWN then detects real highway displacement via monotonic time`() {
        val anchor = SpatialAnchorFix(
            lat = 12.9000,
            lon = 80.1000,
            accuracyMeters = 51f,
            timestampMs = 1_000_000L,
            elapsedRealtimeMs = 10_000L
        )

        // Next fix 10s later with tiny noise (20m) and null speed -> must keep anchor & SPEED_UNKNOWN (NOT 0 stationary!)
        val jitter = MovementDetector.measureSpeed(
            lat = 12.90015,
            lon = 80.10010,
            accuracyMeters = 51f,
            timestampMs = 1_010_000L,
            receivedElapsedRealtimeMs = 20_000L,
            hardwareSpeedMps = null,
            previousAnchor = anchor
        )
        assertEquals(SpeedMeasurementSource.UNKNOWN, jitter.source)
        assertEquals(anchor, jitter.updatedAnchor)

        // Classify while speed missing at ±51m -> SPEED_UNKNOWN, never STATIONARY
        val obsUnknown = listOf(
            ObservationEntity(1L, 1L, 1_010_000L, 12.90015, 80.10010, jitter.speedKmhForStorage, 51f, 520.0),
            ObservationEntity(2L, 1L, 1_000_000L, 12.9000, 80.1000, 0.0, 51f, 520.1)
        )
        val unknownClass = MovementDetector.classify(
            recentObservations = obsUnknown,
            currentTimeMs = 1_010_000L,
            isGpsStale = false,
            latestSpeedSource = SpeedMeasurementSource.UNKNOWN
        )
        assertEquals(VehicleMovementState.SPEED_UNKNOWN, unknownClass.state)
        assertFalse(unknownClass.isStationary)

        // Next fix 25s later (from anchor dt = 35s) moved ~680m (~70 km/h) -> breaks ±51m noise floor!
        val moved = MovementDetector.measureSpeed(
            lat = 12.8940,
            lon = 80.0985,
            accuracyMeters = 51f,
            timestampMs = 1_035_000L,
            receivedElapsedRealtimeMs = 45_000L,
            hardwareSpeedMps = null,
            previousAnchor = jitter.updatedAnchor
        )
        assertEquals(SpeedMeasurementSource.DISPLACEMENT_ELAPSED_TIME, moved.source)
        assertNotNull(moved.measuredSpeedKmh)
        assertTrue("Expected displacement speed ~70 km/h, got ${moved.measuredSpeedKmh}", moved.measuredSpeedKmh!! in 55.0..85.0)

        // Bogus 0.0 m/s Doppler speed while displaced 680m in 35s is overridden by real displacement
        val fakeZeroHardware = MovementDetector.measureSpeed(
            lat = 12.8940,
            lon = 80.0985,
            accuracyMeters = 51f,
            timestampMs = 1_035_000L,
            receivedElapsedRealtimeMs = 45_000L,
            hardwareSpeedMps = 0f,
            previousAnchor = anchor
        )
        assertEquals(SpeedMeasurementSource.DISPLACEMENT_ELAPSED_TIME, fakeZeroHardware.source)
        assertTrue(fakeZeroHardware.measuredSpeedKmh!! > 50.0)
    }

    @Test
    fun `brief red-light halt under 90s stays MOVING while sustained stop becomes STATIONARY`() {
        val now = 2_000_000L
        val obsTrafficStop = listOf(
            ObservationEntity(1L, 1L, now, 12.9000, 80.1000, 0.0, 15f, 100.0),
            ObservationEntity(2L, 1L, now - 30_000L, 12.9000, 80.1000, 0.0, 15f, 100.0),
            ObservationEntity(3L, 1L, now - 55_000L, 12.9100, 80.1100, 68.0, 14f, 101.2)
        )
        val trafficClass = MovementDetector.classify(
            recentObservations = obsTrafficStop,
            currentTimeMs = now,
            isGpsStale = false,
            latestSpeedSource = SpeedMeasurementSource.HARDWARE_DOPPLER,
            previousState = VehicleMovementState.MOVING
        )
        assertEquals(VehicleMovementState.MOVING, trafficClass.state)
        assertFalse(trafficClass.isStationary)

        // Sustained 120s halt with 3 stopped fixes -> transitions cleanly to STATIONARY
        val obsLongStop = listOf(
            ObservationEntity(1L, 1L, now, 12.9000, 80.1000, 0.0, 14f, 100.0),
            ObservationEntity(2L, 1L, now - 60_000L, 12.90002, 80.10002, 0.0, 14f, 100.0),
            ObservationEntity(3L, 1L, now - 120_000L, 12.90001, 80.10001, 0.0, 14f, 100.0),
            ObservationEntity(4L, 1L, now - 160_000L, 12.9100, 80.1100, 68.0, 14f, 101.2)
        )
        val stationaryClass = MovementDetector.classify(
            recentObservations = obsLongStop,
            currentTimeMs = now,
            isGpsStale = false,
            latestSpeedSource = SpeedMeasurementSource.HARDWARE_DOPPLER,
            previousState = VehicleMovementState.MOVING
        )
        assertEquals(VehicleMovementState.STATIONARY, stationaryClass.state)
        assertTrue(stationaryClass.isStationary)
        assertTrue(stationaryClass.stationaryDurationMs >= 120_000L)
    }

    // ------------------------------------------------------------------------
    // PRIORITY 3: Runtime Fallback on Mid-Journey Fused Stall / Coarse Stream
    // ------------------------------------------------------------------------

    @Test
    fun `FallbackLocationProvider switches to Android LocationManager on mid-journey Fused stall`(): Unit = runBlocking {
        val preferredFlow = MutableSharedFlow<LocationEvent>(replay = 0)
        val preferred = object : LocationProvider {
            override val source = LocationProviderSource.PLAY_SERVICES_FUSED
            override fun hasPermission() = true
            override fun isAvailable() = true
            override suspend fun getLastKnownLocation(maxAgeMs: Long, maxAccuracyMeters: Float) = Result.success(null)
            override fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent> = preferredFlow
        }
        val fallback = object : LocationProvider {
            override val source = LocationProviderSource.ANDROID_LOCATION_MANAGER
            override fun hasPermission() = true
            override fun isAvailable() = true
            override suspend fun getLastKnownLocation(maxAgeMs: Long, maxAccuracyMeters: Float) = Result.success(null)
            override fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent> = flow {
                emit(
                    LocationEvent.Fix(
                        LocationUpdate(
                            latitude = 11.5000,
                            longitude = 78.9000,
                            accuracyMeters = 11f,
                            speedMetersPerSecond = 21.0f,
                            bearingDegrees = 200f,
                            timestampMs = 5_000L,
                            elapsedRealtimeNanos = null,
                            source = LocationProviderSource.ANDROID_LOCATION_MANAGER
                        )
                    )
                )
            }
        }

        val combined = FallbackLocationProvider(
            preferred = preferred,
            fallback = fallback,
            preferredStartupTimeoutMs = 100L
        )
        // Use tiny maxStaleFixAgeMs/intervalMs so runtime stall fires quickly after Fix #1
        val shortWatchdogConfig = LocationRequestConfig(
            profile = LocationPollingProfile.BALANCED_CRUISE,
            intervalMs = 40L,
            minUpdateIntervalMs = 20L,
            minDistanceMeters = 0f,
            maxStaleFixAgeMs = 80L,
            maxAcceptedAccuracyMeters = 150f
        )

        val collected = mutableListOf<LocationEvent>()
        val job = launch {
            combined.observeLocationUpdates(shortWatchdogConfig).take(4).toList(collected)
        }
        delay(20L)
        preferredFlow.emit(
            LocationEvent.Fix(
                LocationUpdate(
                    latitude = 12.0000,
                    longitude = 79.0000,
                    accuracyMeters = 18f,
                    speedMetersPerSecond = 18f,
                    bearingDegrees = 190f,
                    timestampMs = 1_000L,
                    elapsedRealtimeNanos = null,
                    source = LocationProviderSource.PLAY_SERVICES_FUSED
                )
            )
        )
        job.join()

        assertTrue(collected.any { it is LocationEvent.ProviderSwitched && it.activeSource == LocationProviderSource.ANDROID_LOCATION_MANAGER })
        val fallbackFix = collected.filterIsInstance<LocationEvent.Fix>()
            .lastOrNull { it.update.source == LocationProviderSource.ANDROID_LOCATION_MANAGER }
        assertNotNull("Expected live GNSS fix from Android LocationManager fallback after Fused stall", fallbackFix)
        assertEquals(11f, fallbackFix!!.update.accuracyMeters!!, 0.1f)
    }

    @Test
    fun `FallbackLocationProvider switches to Android LocationManager after repeated inaccurate fixes`(): Unit = runBlocking {
        val preferred = object : LocationProvider {
            override val source = LocationProviderSource.PLAY_SERVICES_FUSED
            override fun hasPermission() = true
            override fun isAvailable() = true
            override suspend fun getLastKnownLocation(maxAgeMs: Long, maxAccuracyMeters: Float) = Result.success(null)
            override fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent> = flow {
                emit(
                    LocationEvent.Fix(
                        LocationUpdate(
                            latitude = 12.1000,
                            longitude = 79.1000,
                            accuracyMeters = 20f,
                            speedMetersPerSecond = 15f,
                            bearingDegrees = 180f,
                            timestampMs = 1_000L,
                            elapsedRealtimeNanos = null,
                            source = LocationProviderSource.PLAY_SERVICES_FUSED
                        )
                    )
                )
                repeat(3) {
                    emit(LocationEvent.Unavailable(LocationFailureReason.INACCURATE_FIX, "Coarse fix rejected"))
                }
            }
        }
        val fallback = object : LocationProvider {
            override val source = LocationProviderSource.ANDROID_LOCATION_MANAGER
            override fun hasPermission() = true
            override fun isAvailable() = true
            override suspend fun getLastKnownLocation(maxAgeMs: Long, maxAccuracyMeters: Float) = Result.success(null)
            override fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent> = flow {
                emit(
                    LocationEvent.Fix(
                        LocationUpdate(
                            latitude = 12.1050,
                            longitude = 79.1010,
                            accuracyMeters = 9f,
                            speedMetersPerSecond = 20f,
                            bearingDegrees = 185f,
                            timestampMs = 2_000L,
                            elapsedRealtimeNanos = null,
                            source = LocationProviderSource.ANDROID_LOCATION_MANAGER
                        )
                    )
                )
            }
        }

        val combined = FallbackLocationProvider(preferred, fallback, preferredStartupTimeoutMs = 5_000L)
        val cfg = LocationRequestConfig(LocationPollingProfile.BALANCED_CRUISE, 10_000L, 5_000L, 0f, 60_000L, 150f)
        val events = combined.observeLocationUpdates(cfg).take(7).toList()

        assertTrue(events.any { it is LocationEvent.ProviderSwitched && it.activeSource == LocationProviderSource.ANDROID_LOCATION_MANAGER })
        val fallbackFix = events.filterIsInstance<LocationEvent.Fix>().lastOrNull()
        assertNotNull(fallbackFix)
        assertEquals(LocationProviderSource.ANDROID_LOCATION_MANAGER, fallbackFix!!.update.source)
    }

    @Test
    fun `LiveMapGeometry resolves displacement heading even when Doppler speed is missing if moving`() {
        val now = 3_000_000L
        val obs = listOf(
            ObservationEntity(1L, 1L, now - 20_000L, 12.0000, 79.0000, 0.0, 20f, 100.0),
            ObservationEntity(2L, 1L, now, 12.0040, 79.0010, 0.0, 20f, 99.5)
        )
        val heading = LiveMapGeometry.resolveVehicleHeading(
            hasFreshGps = true,
            isStationary = false,
            speedKmh = 0.0,
            accuracyMeters = 20f,
            lastFixTimestampMs = now,
            hardwareBearing = null,
            recentObservations = obs
        )
        assertTrue(heading.isReliable)
        assertEquals(HeadingSource.DISPLACEMENT_BEARING, heading.source)
    }

    // ------------------------------------------------------------------------
    // PRIORITY 4: ETA Horizon Blending, No Double Circuity & Snapshot Consistency
    // ------------------------------------------------------------------------

    @Test
    fun `slow city departure at 35_6 kmh over 582 km blends long-haul corridor instead of extrapolating 18h 26m`() {
        val now = 1_766_504_400_000L // ~21:10
        val cityExitObs = (0 until 5).map { idx ->
            ObservationEntity(
                id = idx.toLong() + 1,
                journeyId = 1L,
                timestamp = now - idx * 60_000L,
                lat = 12.90 - idx * 0.005,
                lon = 80.10 - idx * 0.002,
                speedKmh = 35.6,
                accuracyMeters = 18f,
                distanceToDestKm = 582.0 + idx * 0.6
            )
        }
        val eta = EtaEngine.calculateEta(
            remainingRouteKm = 582.0,
            straightLineKm = 525.0,
            recentObservations = cityExitObs,
            lastFixTimestamp = now,
            isRouteAware = true,
            currentTimeMs = now,
            transportMode = "BUS",
            latestSpeedSource = SpeedMeasurementSource.HARDWARE_DOPPLER
        )
        // Raw 582 / 35.6 = 980 min (16h20m), and 656.3 / 35.6 = 1106 min (18h26m).
        // Horizon-blended long-haul bus ETA must stay near ~670-740 min (11h-12h), never 18h+!
        assertTrue("Long-haul blended ETA should be < 780m (13h), got ${eta.pointMinutes}m", eta.pointMinutes in 600..780)
        assertEquals(now + eta.pointMinutes * 60_000L, eta.estimatedArrivalTimeMs)

        // Single coherent snapshot between EtaEngine and AlarmEvaluator
        val decision = AlarmEvaluator.evaluate(
            etaResult = eta,
            wakeUpBufferMinutes = 15,
            alreadyTriggered = false,
            persistedTargetTriggerMs = 0L,
            currentTimeMs = now
        )
        assertEquals(eta.estimatedArrivalTimeMs - 15 * 60_000L, decision.targetTriggerTimeMs)
    }

    @Test
    fun `highway speed 95 kmh inside 30 km approach includes terminal deceleration preventing 36m early wake-up`() {
        val now = 1_766_542_800_000L
        val highwayObs = (0 until 6).map { idx ->
            ObservationEntity(
                id = idx.toLong() + 1,
                journeyId = 1L,
                timestamp = now - idx * 30_000L,
                lat = 8.95 - idx * 0.008,
                lon = 77.78 - idx * 0.002,
                speedKmh = 95.0,
                accuracyMeters = 12f,
                distanceToDestKm = 26.0 + idx * 0.8
            )
        }
        // Raw 26 km / 95 km/h = 16 min -> previously right on 15-16m threshold!
        // With terminal city approach deceleration, final 6.5 km takes longer so pointMinutes >= 21m
        val eta = EtaEngine.calculateEta(
            remainingRouteKm = 26.0,
            straightLineKm = 24.0,
            recentObservations = highwayObs,
            lastFixTimestamp = now,
            isRouteAware = true,
            currentTimeMs = now,
            transportMode = "BUS",
            latestSpeedSource = SpeedMeasurementSource.HARDWARE_DOPPLER
        )
        assertTrue("Expected terminal approach buffer above naive 16m, got ${eta.pointMinutes}m", eta.pointMinutes >= 21)
    }

    @Test
    fun `corridor factor 1_25x is never stacked onto mapped OSRM route geometry`() {
        val mappedPolyline = listOf(
            13.0827 to 80.2707,
            11.0168 to 78.7047,
            9.9252 to 78.1198,
            8.7290 to 77.7126
        )
        val mappedRouteOption = RouteOption(
            id = "osrm_1",
            mode = TransitMode.HIGHWAY_BUS,
            summary = "NH44 Highway",
            distanceKm = 582.0,
            durationMinutes = 610,
            distanceSource = DistanceSource.MAPPED_ROUTE,
            isApproximate = true,
            isCached = false,
            polylinePoints = mappedPolyline,
            providerName = "OSRM",
            verificationStatus = "VERIFIED_ROAD_ESTIMATE"
        )
        val persistedEntity = com.example.data.db.RouteGeometryCodec.buildVerifiedEntityOrNull(
            journeyId = 1L,
            routeKey = "BUS:test",
            routeType = "HIGHWAY_BUS",
            providerName = "OSRM",
            providerProvenance = "OSRM public routing service",
            verificationStatus = com.example.data.db.RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE,
            summary = "NH44 Highway",
            distanceKm = 582.0,
            durationMinutes = 610,
            points = mappedPolyline,
            retrievedAtMs = 1_000L
        )!!
        val geometry = RouteIntelligence.assessVerifiedGeometry(
            transportMode = "BUS",
            routeDistanceSource = "MAPPED_ROUTE",
            persistedRoute = persistedEntity,
            activeRouteOption = mappedRouteOption,
            activePolylinePoints = mappedPolyline
        )
        val assessment = RouteIntelligence.computeRemainingRouteDistance(
            currentLat = 13.0827,
            currentLon = 80.2707,
            destLat = 8.7290,
            destLon = 77.7126,
            circuityFactor = 1.25, // Must be ignored once verified geometry is usable!
            transportMode = "BUS",
            geometryAssessment = geometry
        )
        assertTrue(geometry.isUsable)
        assertTrue("Verified OSRM polyline must be used instead of 1.25x circuity", assessment.isUsingVerifiedPolyline)
        assertTrue(
            "Mapped polyline distance (${assessment.effectiveRemainingKm}) must stay near polyline length (~565km), not 1.25x (>700km)",
            assessment.effectiveRemainingKm < 620.0
        )
    }
}
