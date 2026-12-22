package com.example

import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.model.AnomalyType
import com.example.data.model.ConfidenceLevel
import com.example.data.model.DistanceSource
import com.example.data.model.JourneyStatus
import com.example.data.model.ObservationEntity
import com.example.data.model.RouteDeviationState
import com.example.data.model.RouteOption
import com.example.data.model.TransitMode
import com.example.data.repository.ActiveRouteHolder
import com.example.data.repository.JourneyRepository
import com.example.data.repository.RoutingRepository
import com.example.engine.EtaEngine
import com.example.engine.GeoMath
import com.example.engine.RouteDeviationEvaluator
import com.example.engine.RouteIntelligence
import com.example.location.LocationEvent
import com.example.location.LocationProvider
import com.example.location.LocationProviderSource
import com.example.location.LocationRequestConfig
import com.example.location.LocationUpdate
import com.example.service.ElapsedRealtimeClock
import com.example.service.NocturneAlarmManager
import com.example.service.NocturneTrackingService
import com.example.service.RawLocationFix
import com.example.service.SystemElapsedRealtimeClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TelemetryAndRouteSimulationTest {

    private class FakeClock(var elapsedMs: Long = 10_000L) : ElapsedRealtimeClock {
        override fun elapsedRealtime(): Long = elapsedMs
    }

    private class InjectedFakeLocationProvider : LocationProvider {
        val updates = MutableSharedFlow<LocationEvent>(replay = 1, extraBufferCapacity = 16)
        override val source: LocationProviderSource = LocationProviderSource.PLAY_SERVICES_FUSED
        override fun hasPermission(): Boolean = true
        override fun isAvailable(): Boolean = true
        override suspend fun getLastKnownLocation(maxAgeMs: Long, maxAccuracyMeters: Float): Result<LocationUpdate?> =
            Result.success(null)
        override fun observeLocationUpdates(config: LocationRequestConfig): Flow<LocationEvent> = updates
    }

    private lateinit var app: Application
    private lateinit var db: NocturneDatabase
    private lateinit var fakeClock: FakeClock
    private var controller: ServiceController<NocturneTrackingService>? = null

    @Before
    fun setup() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        )
        fakeClock = FakeClock(50_000L)
        NocturneTrackingService.clock = fakeClock
        db = NocturneDatabase.getInstance(app)
        db.journeyDao().clearAllJourneys()
        db.observationDao().clearAllObservations()
        db.persistedRouteDao().clearAllRoutes()
        ActiveRouteHolder.clear()
        NocturneAlarmManager.resetForTest(app)
    }

    @After
    fun tearDown() = runBlocking {
        controller?.destroy()
        NocturneTrackingService.clock = SystemElapsedRealtimeClock
        ActiveRouteHolder.clear()
        db.observationDao().clearAllObservations()
        db.persistedRouteDao().clearAllRoutes()
        db.journeyDao().clearAllJourneys()
        NocturneAlarmManager.resetForTest(app)
    }

    @Test
    fun `missing GPS never produces zero ETA and reports unreliable uncertainty`() {
        val etaZeroDistNoFix = EtaEngine.calculateEta(
            remainingRouteKm = 0.0,
            straightLineKm = 0.0,
            recentObservations = emptyList(),
            lastFixTimestamp = 0L,
            isRouteAware = false,
            currentTimeMs = 1_000_000L
        )
        assertTrue("Missing GPS must never produce 0 ETA", etaZeroDistNoFix.pointMinutes > 0)
        assertEquals(ConfidenceLevel.UNRELIABLE, etaZeroDistNoFix.confidence)
    }

    @Test
    fun `telemetry rejects invalid coords, out-of-order timestamps, duplicates, and filters stationary jitter`() = runBlocking {
        val fakeProvider = InjectedFakeLocationProvider()
        val journeyId = JourneyRepository(db.journeyDao(), db.observationDao()).startNewJourney(
            destinationName = "Tirunelveli",
            destinationLat = 8.7290,
            destinationLon = 77.7126,
            wakeUpBufferMinutes = 15
        )
        controller = Robolectric.buildService(NocturneTrackingService::class.java)
        val service = controller!!.create().get()
        service.setLocationProviderForTest(fakeProvider)
        service.onStartCommand(
            Intent(app, NocturneTrackingService::class.java).apply {
                action = NocturneTrackingService.ACTION_START_TRACKING
                putExtra(NocturneTrackingService.EXTRA_JOURNEY_ID, journeyId)
            },
            0,
            1
        )
        delay(80L)

        // Invalid coordinate rejected by enqueueLocationFix & processLocationFixSequentially
        service.enqueueLocationFix(Double.NaN, 80.27, 40.0, 12f, 1_000_000L)
        service.processLocationFixSequentially(RawLocationFix(95.0, 80.27, 40.0, 12f, 1_000_000L), 51_000L)
        assertEquals(0, db.observationDao().getRecentObservations(journeyId).size)

        // Valid fix #1
        service.processLocationFixSequentially(
            RawLocationFix(12.9000, 80.1000, speedKmh = 62.0, accuracyMeters = 12f, timestamp = 1_000_000L),
            52_000L
        )
        assertEquals(1, db.observationDao().getRecentObservations(journeyId).size)

        // Duplicate identical timestamp + coordinates must be dropped
        service.processLocationFixSequentially(
            RawLocationFix(12.9000, 80.1000, speedKmh = 62.0, accuracyMeters = 12f, timestamp = 1_000_000L),
            53_000L
        )
        assertEquals(1, db.observationDao().getRecentObservations(journeyId).size)

        // Out-of-order older timestamp must be dropped
        service.processLocationFixSequentially(
            RawLocationFix(12.8500, 80.0500, speedKmh = 95.0, accuracyMeters = 12f, timestamp = 995_000L),
            54_000L
        )
        val obsAfterOutOfOrder = db.observationDao().getRecentObservations(journeyId)
        assertEquals(1, obsAfterOutOfOrder.size)
        assertEquals(1_000_000L, db.journeyDao().getJourneyById(journeyId)!!.lastFixTimestamp)

        // Stationary jitter emitted without hardware speed (null speedMetersPerSecond, ~5m drift inside 20m accuracy)
        fakeProvider.updates.emit(
            LocationEvent.Fix(
                LocationUpdate(
                    latitude = 12.9000,
                    longitude = 80.1000,
                    accuracyMeters = 20f,
                    speedMetersPerSecond = null,
                    bearingDegrees = null,
                    timestampMs = 1_010_000L,
                    elapsedRealtimeNanos = 60_000_000_000L,
                    source = LocationProviderSource.PLAY_SERVICES_FUSED
                )
            )
        )
        delay(60L)
        fakeProvider.updates.emit(
            LocationEvent.Fix(
                LocationUpdate(
                    latitude = 12.90004,
                    longitude = 80.10003,
                    accuracyMeters = 20f,
                    speedMetersPerSecond = null,
                    bearingDegrees = null,
                    timestampMs = 1_020_000L,
                    elapsedRealtimeNanos = 70_000_000_000L,
                    source = LocationProviderSource.PLAY_SERVICES_FUSED
                )
            )
        )
        delay(120L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val latest = db.journeyDao().getJourneyById(journeyId)!!
        assertEquals(0.0, latest.lastKnownSpeedKmh, 0.01)
    }

    @Test
    fun `watchdog triggers stale GPS after 60s silence and recovers cleanly on new moving fix`() = runBlocking {
        val journeyId = JourneyRepository(db.journeyDao(), db.observationDao()).startNewJourney(
            destinationName = "Madurai",
            destinationLat = 9.9195,
            destinationLon = 78.1118,
            wakeUpBufferMinutes = 15
        )
        controller = Robolectric.buildService(NocturneTrackingService::class.java)
        val service = controller!!.create().get()
        service.setLocationProviderForTest(InjectedFakeLocationProvider())
        service.onStartCommand(
            Intent(app, NocturneTrackingService::class.java).apply {
                action = NocturneTrackingService.ACTION_START_TRACKING
                putExtra(NocturneTrackingService.EXTRA_JOURNEY_ID, journeyId)
            },
            0,
            1
        )
        delay(60L)

        // Check at +5s (not stale)
        fakeClock.elapsedMs += 5_000L
        service.processWatchdogCheckSequentially(fakeClock.elapsedMs, service.getFixGenerationForTest())
        assertFalse(db.journeyDao().getJourneyById(journeyId)!!.gpsStale)

        // Silence > 60s (5s * 13 = 65s) triggers stale GPS + widened ETA upper bound
        fakeClock.elapsedMs += 65_000L
        service.processWatchdogCheckSequentially(fakeClock.elapsedMs, service.getFixGenerationForTest())
        val stale = db.journeyDao().getJourneyById(journeyId)!!
        assertTrue(stale.gpsStale)
        assertEquals(ConfidenceLevel.UNRELIABLE, stale.confidence)
        assertEquals(AnomalyType.STALE_GPS_DATA, stale.anomalyType)

        // Fresh moving fix clears gpsStale cleanly
        fakeClock.elapsedMs += 5_000L
        service.processLocationFixSequentially(
            RawLocationFix(10.60, 78.40, speedKmh = 68.0, accuracyMeters = 10f, timestamp = 2_000_000L),
            fakeClock.elapsedMs
        )
        val recovered = db.journeyDao().getJourneyById(journeyId)!!
        assertFalse(recovered.gpsStale)
    }

    @Test
    fun `sudden GPS jump and noisy low-accuracy reading do not spike ETA or trigger false route deviation`() {
        val corridor = listOf(
            13.00 to 80.00,
            12.50 to 79.50,
            12.00 to 79.00
        )
        val noisyObservations = listOf(
            ObservationEntity(journeyId = 1L, timestamp = 1_000_000L, lat = 12.60, lon = 79.60, speedKmh = 60.0, accuracyMeters = 15f, distanceToDestKm = 90.0),
            ObservationEntity(journeyId = 1L, timestamp = 995_000L, lat = 12.65, lon = 79.65, speedKmh = 62.0, accuracyMeters = 15f, distanceToDestKm = 96.0),
            ObservationEntity(journeyId = 1L, timestamp = 990_000L, lat = 12.70, lon = 79.70, speedKmh = 58.0, accuracyMeters = 15f, distanceToDestKm = 102.0),
            // Sudden low-accuracy noisy jump (accuracy 250m > 120m filter)
            ObservationEntity(journeyId = 1L, timestamp = 1_005_000L, lat = 13.80, lon = 78.20, speedKmh = 140.0, accuracyMeters = 250f, distanceToDestKm = 210.0)
        )

        val eta = EtaEngine.calculateEta(
            remainingRouteKm = 85.0,
            straightLineKm = 75.0,
            recentObservations = noisyObservations.sortedByDescending { it.timestamp },
            lastFixTimestamp = 1_000_000L,
            isRouteAware = true,
            currentTimeMs = 1_005_000L
        )
        // Accuracy 250m excluded -> speed remains ~60 km/h, not 140 km/h
        assertTrue("Noisy 250m spike must not skew effective speed", eta.effectiveSpeedKmh in 50.0..68.0)

        // GPS drift with 250m accuracy must not advance deviation count
        val driftEval = RouteDeviationEvaluator.evaluate(
            currentLat = 12.75,
            currentLon = 79.10,
            currentAccuracyMeters = 250f,
            lastFixTimestamp = 1_000_000L,
            currentTimeMs = 1_005_000L,
            referencePolyline = corridor,
            recentObservations = emptyList(),
            previousState = RouteDeviationState.NORMAL
        )
        assertEquals(RouteDeviationState.NORMAL, driftEval.state)
        assertEquals(0, driftEval.consecutiveFixCount)
    }

    @Test
    fun `route simulation verifies circuity, progress percentage, deviation, recovery, and invalid geometry honesty`() {
        // Known circuity verification
        val busDist = GeoMath.calculateRouteDistanceKm(13.0, 80.0, 12.0, 79.0, GeoMath.DEFAULT_ROAD_CIRCUITY_FACTOR)
        val railDist = GeoMath.calculateRouteDistanceKm(13.0, 80.0, 12.0, 79.0, GeoMath.DEFAULT_RAIL_CIRCUITY_FACTOR)
        val straightDist = GeoMath.calculateDistanceKm(13.0, 80.0, 12.0, 79.0)
        assertEquals(straightDist * 1.25, busDist, 0.05)
        assertEquals(straightDist * 1.15, railDist, 0.05)

        val verifiedRoute = RouteOption(
            id = "osrm_sim",
            mode = TransitMode.HIGHWAY_BUS,
            summary = "NH Highway",
            distanceKm = 220.0,
            durationMinutes = 200,
            distanceSource = DistanceSource.MAPPED_ROUTE,
            isApproximate = true,
            isCached = false,
            polylinePoints = listOf(13.0 to 80.0, 12.5 to 79.5, 12.0 to 79.0),
            providerName = "OSRM",
            providerProvenance = "OSRM public road estimate (not actual operator bus itinerary)",
            verificationStatus = "VERIFIED_ROAD_ESTIMATE",
            retrievedAtMs = 1_000_000L
        )
        val verifiedAssessment = RouteIntelligence.assessVerifiedGeometry(
            transportMode = "BUS",
            routeDistanceSource = "MAPPED_ROUTE",
            persistedRoute = null,
            activeRouteOption = verifiedRoute,
            activePolylinePoints = verifiedRoute.polylinePoints
        )
        assertTrue(verifiedAssessment.isUsable)

        // Following corridor shows increasing progress fraction
        val pStart = RouteIntelligence.computeRemainingRouteDistance(12.95, 79.95, 12.0, 79.0, 1.25, "BUS", verifiedAssessment)
        val pMid = RouteIntelligence.computeRemainingRouteDistance(12.50, 79.50, 12.0, 79.0, 1.25, "BUS", verifiedAssessment)
        val pNear = RouteIntelligence.computeRemainingRouteDistance(12.05, 79.05, 12.0, 79.0, 1.25, "BUS", verifiedAssessment)
        assertTrue(pStart.progressFraction < pMid.progressFraction)
        assertTrue(pMid.progressFraction < pNear.progressFraction)
        assertTrue(pMid.isUsingVerifiedPolyline)

        // Deviating -> 1st off-track = POSSIBLE, 2nd = CONFIRMED, returning < 0.8 km = RECOVERED
        val eval1 = RouteDeviationEvaluator.evaluate(12.55, 79.40, 12f, 1000L, 2000L, verifiedRoute.polylinePoints, emptyList(), RouteDeviationState.NORMAL, 0)
        assertEquals(RouteDeviationState.POSSIBLE_DEVIATION, eval1.state)
        val eval2 = RouteDeviationEvaluator.evaluate(12.56, 79.38, 12f, 2000L, 3000L, verifiedRoute.polylinePoints, emptyList(), eval1.state, eval1.consecutiveFixCount)
        assertEquals(RouteDeviationState.CONFIRMED_DEVIATION, eval2.state)
        val recovered = RouteDeviationEvaluator.evaluate(12.50, 79.50, 12f, 3000L, 4000L, verifiedRoute.polylinePoints, emptyList(), eval2.state, eval2.consecutiveFixCount)
        assertEquals(RouteDeviationState.NORMAL, recovered.state)
        assertTrue(recovered.isRecovered)

        // Missing, invalid, and cross-mode geometries must honestly disable geometry intelligence
        val invalidPoly = RouteDeviationEvaluator.evaluate(12.5, 79.5, 10f, 1000L, 2000L, listOf(Double.NaN to 79.5, 12.0 to 79.0), emptyList())
        assertEquals(RouteDeviationState.UNAVAILABLE_GEOMETRY, invalidPoly.state)

        val estimatedOnly = RouteIntelligence.assessVerifiedGeometry("BUS", "ESTIMATED_ROUTE", null, verifiedRoute, verifiedRoute.polylinePoints)
        assertFalse(estimatedOnly.isUsable)

        val railUsingRoadRoute = RouteIntelligence.assessVerifiedGeometry("TRAIN", "MAPPED_ROUTE", null, verifiedRoute, verifiedRoute.polylinePoints)
        assertFalse("Road route must NEVER verify as rail track", railUsingRoadRoute.isUsable)
    }
}
