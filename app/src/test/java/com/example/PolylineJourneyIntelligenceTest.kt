package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.db.RouteGeometryCodec
import com.example.data.model.AnomalyType
import com.example.data.model.ConfidenceLevel
import com.example.data.model.DistanceSource
import com.example.data.model.ObservationEntity
import com.example.data.model.PersistedRouteEntity
import com.example.data.model.RouteDeviationState
import com.example.data.model.RouteOption
import com.example.data.model.TransitMode
import com.example.data.repository.ActiveRouteHolder
import com.example.data.repository.JourneyRepository
import com.example.engine.EtaEngine
import com.example.engine.GeoMath
import com.example.engine.RouteDeviationEvaluator
import com.example.engine.RouteIntelligence
import com.example.service.NocturneTrackingService
import com.example.service.RawLocationFix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PolylineJourneyIntelligenceTest {

    private var touchedSingletonDb = false

    // Curved L-shaped corridor: West -> East bend -> South (straight-line start->end is much shorter than curve)
    private val curvedCorridor = listOf(
        13.0000 to 79.0000, // Start (West)
        13.0000 to 80.0000, // Mid bend (~108 km east)
        12.0000 to 80.0000  // Destination (~111 km south; total ~219 km, straight-line ~155 km)
    )

    @Before
    fun setUp() {
        ActiveRouteHolder.clear()
        touchedSingletonDb = false
    }

    @After
    fun tearDown() {
        ActiveRouteHolder.clear()
        if (touchedSingletonDb) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            runBlocking(Dispatchers.IO) {
                NocturneDatabase.getInstance(context).clearAllTables()
            }
        }
    }

    private fun verifiedBusAssessment(): com.example.engine.VerifiedGeometryAssessment {
        val option = RouteOption(
            id = "osrm_curved",
            mode = TransitMode.HIGHWAY_BUS,
            summary = "Curved Highway NH",
            distanceKm = GeoMath.calculatePolylineDistanceKm(curvedCorridor),
            durationMinutes = 220,
            distanceSource = DistanceSource.MAPPED_ROUTE,
            isApproximate = true,
            isCached = false,
            polylinePoints = curvedCorridor,
            providerName = "OSRM",
            providerProvenance = "OSRM / OpenStreetMap road network",
            verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE,
            retrievedAtMs = 1_700_000_000_000L
        )
        return RouteIntelligence.assessVerifiedGeometry(
            transportMode = "BUS",
            routeDistanceSource = "MAPPED_ROUTE",
            persistedRoute = null,
            activeRouteOption = option,
            activePolylinePoints = curvedCorridor
        )
    }

    @Test
    fun `vehicle near start middle and destination computes accurate curved remaining distance and shrinking ETA`() {
        val geometry = verifiedBusAssessment()
        assertTrue(geometry.isUsable)

        val totalCurveKm = GeoMath.calculatePolylineDistanceKm(curvedCorridor)
        val destLat = curvedCorridor.last().first
        val destLon = curvedCorridor.last().second

        // 1. Near start (slightly offset 0.2 km from start)
        val startAssess = RouteIntelligence.computeRemainingRouteDistance(
            currentLat = 13.002,
            currentLon = 79.000,
            destLat = destLat,
            destLon = destLon,
            circuityFactor = 1.25,
            transportMode = "BUS",
            geometryAssessment = geometry
        )
        assertTrue(startAssess.isUsingVerifiedPolyline)
        assertTrue(startAssess.effectiveRemainingKm > startAssess.straightLineKm + 30.0)
        assertEquals(totalCurveKm, startAssess.effectiveRemainingKm, 1.0)
        assertTrue(startAssess.progressFraction < 0.05)

        // 2. Progressing along first leg toward bend (halfway to bend at 13.000, 79.500)
        val firstLegMidAssess = RouteIntelligence.computeRemainingRouteDistance(
            currentLat = 13.000,
            currentLon = 79.500,
            destLat = destLat,
            destLon = destLon,
            circuityFactor = 1.25,
            transportMode = "BUS",
            geometryAssessment = geometry
        )
        assertTrue(firstLegMidAssess.isUsingVerifiedPolyline)
        assertTrue(firstLegMidAssess.effectiveRemainingKm < startAssess.effectiveRemainingKm - 40.0)
        assertTrue(firstLegMidAssess.progressFraction in 0.15..0.35)

        // 3. Past midpoint bend moving south (12.500, 80.000)
        val secondLegMidAssess = RouteIntelligence.computeRemainingRouteDistance(
            currentLat = 12.500,
            currentLon = 80.000,
            destLat = destLat,
            destLon = destLon,
            circuityFactor = 1.25,
            transportMode = "BUS",
            geometryAssessment = geometry
        )
        assertEquals(55.6, secondLegMidAssess.effectiveRemainingKm, 2.0)
        assertTrue(secondLegMidAssess.progressFraction in 0.70..0.80)

        // 4. Near destination (12.001, 80.000)
        val arrivalAssess = RouteIntelligence.computeRemainingRouteDistance(
            currentLat = 12.001,
            currentLon = 80.000,
            destLat = destLat,
            destLon = destLon,
            circuityFactor = 1.25,
            transportMode = "BUS",
            geometryAssessment = geometry
        )
        assertTrue(arrivalAssess.effectiveRemainingKm < 0.25)
        assertTrue(arrivalAssess.progressFraction > 0.99)

        // Check EtaEngine pointMinutes reflect curved remaining distance
        val now = 1_700_000_000_000L
        val obs = listOf(
            ObservationEntity(1, 1, now - 10_000L, 13.0, 79.5, 60.0, 10f, 160.0),
            ObservationEntity(2, 1, now - 20_000L, 13.0, 79.48, 60.0, 10f, 162.0),
            ObservationEntity(3, 1, now - 30_000L, 13.0, 79.46, 60.0, 10f, 164.0)
        )
        val etaMid1 = EtaEngine.calculateEta(
            remainingRouteKm = firstLegMidAssess.effectiveRemainingKm,
            straightLineKm = firstLegMidAssess.straightLineKm,
            recentObservations = obs,
            lastFixTimestamp = now - 2_000L,
            isRouteAware = true,
            currentTimeMs = now,
            hasVerifiedRouteGeometry = true
        )
        val etaMid2 = EtaEngine.calculateEta(
            remainingRouteKm = secondLegMidAssess.effectiveRemainingKm,
            straightLineKm = secondLegMidAssess.straightLineKm,
            recentObservations = obs,
            lastFixTimestamp = now - 2_000L,
            isRouteAware = true,
            currentTimeMs = now,
            hasVerifiedRouteGeometry = true
        )
        val etaArrival = EtaEngine.calculateEta(
            remainingRouteKm = arrivalAssess.effectiveRemainingKm,
            straightLineKm = arrivalAssess.straightLineKm,
            recentObservations = obs,
            lastFixTimestamp = now - 2_000L,
            isRouteAware = true,
            currentTimeMs = now,
            hasVerifiedRouteGeometry = true
        )
        assertTrue(etaMid1.isRouteAware)
        assertTrue(etaMid1.pointMinutes > etaMid2.pointMinutes + 80)
        assertEquals(0, etaArrival.pointMinutes)
    }

    @Test
    fun `noisy GPS fixes do not trigger false deviation alerts while genuine detour confirms and degrades ETA`() {
        val now = 1_700_000_000_000L

        // 1. Very inaccurate GPS reading (250m) displaced 4 km north of corridor must NOT trigger POSSIBLE or CONFIRMED deviation
        val noisyEval = RouteDeviationEvaluator.evaluate(
            currentLat = 13.036,
            currentLon = 79.500,
            currentAccuracyMeters = 250f,
            lastFixTimestamp = now - 5_000L,
            currentTimeMs = now,
            referencePolyline = curvedCorridor,
            recentObservations = emptyList(),
            previousState = RouteDeviationState.NORMAL,
            consecutiveOffTrackCount = 0
        )
        assertEquals(RouteDeviationState.NORMAL, noisyEval.state)
        assertEquals(0, noisyEval.consecutiveFixCount)
        assertTrue(noisyEval.explanation.contains("Noisy GPS"))

        // 2. Single accurate off-corridor fix (> 3.3 km) flags POSSIBLE_DEVIATION (awaiting confirmation), NOT CONFIRMED
        val firstOff = RouteDeviationEvaluator.evaluate(
            currentLat = 13.030,
            currentLon = 79.500,
            currentAccuracyMeters = 15f,
            lastFixTimestamp = now - 5_000L,
            currentTimeMs = now,
            referencePolyline = curvedCorridor,
            recentObservations = emptyList(),
            previousState = RouteDeviationState.NORMAL,
            consecutiveOffTrackCount = 0
        )
        assertEquals(RouteDeviationState.POSSIBLE_DEVIATION, firstOff.state)
        assertEquals(1, firstOff.consecutiveFixCount)

        // 3. Second consecutive accurate off-corridor fix confirms genuine route deviation
        val confirmedOff = RouteDeviationEvaluator.evaluate(
            currentLat = 13.035,
            currentLon = 79.520,
            currentAccuracyMeters = 15f,
            lastFixTimestamp = now,
            currentTimeMs = now + 5_000L,
            referencePolyline = curvedCorridor,
            recentObservations = emptyList(),
            previousState = firstOff.state,
            consecutiveOffTrackCount = firstOff.consecutiveFixCount
        )
        assertEquals(RouteDeviationState.CONFIRMED_DEVIATION, confirmedOff.state)
        assertEquals(2, confirmedOff.consecutiveFixCount)

        // 4. Far off-corridor position (>10 km) disables curve trust and drops ETA confidence to LOW
        val farDetourAssess = RouteIntelligence.computeRemainingRouteDistance(
            currentLat = 13.150, // ~16.7 km north of east-west leg
            currentLon = 79.500,
            destLat = curvedCorridor.last().first,
            destLon = curvedCorridor.last().second,
            circuityFactor = 1.25,
            transportMode = "BUS",
            geometryAssessment = verifiedBusAssessment()
        )
        assertTrue(farDetourAssess.isOffCorridorDetour)
        assertFalse(farDetourAssess.isUsingVerifiedPolyline)

        val obs = List(5) { idx ->
            ObservationEntity(idx.toLong(), 1, now - idx * 10_000L, 13.15, 79.5, 65.0, 12f, 180.0)
        }
        val offCorridorEta = EtaEngine.calculateEta(
            remainingRouteKm = farDetourAssess.effectiveRemainingKm,
            straightLineKm = farDetourAssess.straightLineKm,
            recentObservations = obs,
            lastFixTimestamp = now,
            isRouteAware = true,
            currentTimeMs = now,
            hasVerifiedRouteGeometry = true,
            crossTrackOffCorridorKm = farDetourAssess.crossTrackKm
        )
        assertEquals(ConfidenceLevel.LOW, offCorridorEta.confidence)
        assertTrue(offCorridorEta.explanation.contains("off verified route corridor"))
    }

    @Test
    fun `missing invalid or unverified geometry explicitly disables geometry dependent ETA and deviation`() {
        // 1. In-memory points without verified RouteOption or Room row must be rejected
        val anonymousPoints = RouteIntelligence.assessVerifiedGeometry(
            transportMode = "BUS",
            routeDistanceSource = "MAPPED_ROUTE",
            persistedRoute = null,
            activeRouteOption = null,
            activePolylinePoints = curvedCorridor
        )
        assertFalse(anonymousPoints.isUsable)
        assertTrue(anonymousPoints.polylinePoints.isEmpty())

        // 2. ESTIMATED_ROUTE disables mapped geometry even if ActiveRouteOption carries points
        val estimatedSource = RouteIntelligence.assessVerifiedGeometry(
            transportMode = "BUS",
            routeDistanceSource = "ESTIMATED_ROUTE",
            persistedRoute = null,
            activeRouteOption = verifiedBusAssessment().let {
                RouteOption(
                    id = "est", mode = TransitMode.HIGHWAY_BUS, summary = "Est",
                    distanceKm = 200.0, durationMinutes = 220, distanceSource = DistanceSource.MAPPED_ROUTE,
                    isApproximate = true, isCached = false, polylinePoints = curvedCorridor,
                    providerName = "OSRM", providerProvenance = "OSRM",
                    verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE
                )
            },
            activePolylinePoints = curvedCorridor
        )
        assertFalse(estimatedSource.isUsable)

        // 3. Invalid NaN vertex in polyline disables RouteDeviationEvaluator
        val invalidEval = RouteDeviationEvaluator.evaluate(
            currentLat = 13.0,
            currentLon = 79.5,
            currentAccuracyMeters = 10f,
            lastFixTimestamp = 100_000L,
            currentTimeMs = 101_000L,
            referencePolyline = listOf(13.0 to 79.0, Double.NaN to 80.0),
            recentObservations = emptyList(),
            isGeometryVerified = true
        )
        assertEquals(RouteDeviationState.UNAVAILABLE_GEOMETRY, invalidEval.state)

        // 4. EtaEngine disables isRouteAware and caps confidence at LOW when geometry is unavailable
        val now = 1_700_000_000_000L
        val obs = List(5) { idx ->
            ObservationEntity(idx.toLong(), 1, now - idx * 10_000L, 13.0, 79.5, 65.0, 10f, 150.0)
        }
        val etaWithoutGeometry = EtaEngine.calculateEta(
            remainingRouteKm = 180.0,
            straightLineKm = 150.0,
            recentObservations = obs,
            lastFixTimestamp = now,
            isRouteAware = false,
            currentTimeMs = now,
            hasVerifiedRouteGeometry = false,
            geometryLimitationReason = "Railway track geometry unavailable."
        )
        assertFalse(etaWithoutGeometry.isRouteAware)
        assertEquals(ConfidenceLevel.LOW, etaWithoutGeometry.confidence)
        assertTrue(etaWithoutGeometry.explanation.contains("Railway track geometry unavailable"))
    }

    @Test
    fun `road and rail route handling stays strictly separated`() {
        val persistedRoad = PersistedRouteEntity(
            journeyId = 10L,
            routeKey = "road_10",
            routeType = "HIGHWAY_BUS",
            providerName = "OSRM",
            providerProvenance = "OSRM / OSM road network",
            verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE,
            summary = "Highway route",
            distanceKm = 219.0,
            durationMinutes = 240,
            geometryJson = RouteGeometryCodec.serialize(curvedCorridor)!!,
            retrievedAtMs = 1_700_000_000_000L
        )
        val persistedRail = persistedRoad.copy(
            routeKey = "rail_10",
            routeType = "RAIL_CORRIDOR",
            providerName = "OSM_OVERPASS",
            providerProvenance = "OSM railway=* corridor",
            verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_RAIL_TRACK
        )

        // Road geometry MUST NEVER be used for a TRAIN journey
        val roadForTrain = RouteIntelligence.assessVerifiedGeometry(
            transportMode = "TRAIN",
            routeDistanceSource = "MAPPED_ROUTE",
            persistedRoute = persistedRoad,
            activeRouteOption = null,
            activePolylinePoints = curvedCorridor
        )
        assertFalse(roadForTrain.isUsable)
        assertTrue(roadForTrain.disabledReason!!.contains("cross-mode geometry disabled"))

        // Rail geometry MUST NEVER be used for a BUS journey
        val railForBus = RouteIntelligence.assessVerifiedGeometry(
            transportMode = "BUS",
            routeDistanceSource = "MAPPED_ROUTE",
            persistedRoute = persistedRail,
            activeRouteOption = null,
            activePolylinePoints = curvedCorridor
        )
        assertFalse(railForBus.isUsable)

        // Matching TRAIN + RAIL_CORRIDOR is accepted
        val railForTrain = RouteIntelligence.assessVerifiedGeometry(
            transportMode = "TRAIN",
            routeDistanceSource = "MAPPED_ROUTE",
            persistedRoute = persistedRail,
            activeRouteOption = null,
            activePolylinePoints = emptyList()
        )
        assertTrue(railForTrain.isUsable)
        assertEquals(3, railForTrain.polylinePoints.size)
        assertEquals(RouteGeometryCodec.STATUS_VERIFIED_RAIL_TRACK, railForTrain.verificationStatus)
    }

    @Test
    fun `tracking service restores persisted curved geometry after process death and disables deviation when mismatched`() = runBlocking {
        touchedSingletonDb = true
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = NocturneDatabase.getInstance(context)
        withContext(Dispatchers.IO) {
            db.clearAllTables()
        }

        val journeyRepo = JourneyRepository(db.journeyDao(), db.observationDao(), db.persistedRouteDao())
        val destLat = curvedCorridor.last().first
        val destLon = curvedCorridor.last().second

        val busJourneyId = journeyRepo.startNewJourney(
            destinationName = "Terminal South",
            destinationLat = destLat,
            destinationLon = destLon,
            wakeUpBufferMinutes = 20,
            circuityFactor = 1.25,
            routeDistanceSource = "MAPPED_ROUTE",
            referenceRouteSummary = "OSRM Curved Highway",
            transportMode = "BUS"
        )
        val busRouteOption = RouteOption(
            id = "osrm_curved",
            mode = TransitMode.HIGHWAY_BUS,
            summary = "OSRM Curved Highway",
            distanceKm = GeoMath.calculatePolylineDistanceKm(curvedCorridor),
            durationMinutes = 220,
            distanceSource = DistanceSource.MAPPED_ROUTE,
            isApproximate = true,
            isCached = false,
            polylinePoints = curvedCorridor,
            providerName = "OSRM",
            providerProvenance = "OSRM / OSM road network",
            verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE,
            retrievedAtMs = System.currentTimeMillis()
        )
        assertTrue(
            journeyRepo.saveVerifiedJourneyRoute(
                journeyId = busJourneyId,
                route = busRouteOption,
                originLat = curvedCorridor.first().first,
                originLon = curvedCorridor.first().second,
                destLat = destLat,
                destLon = destLon
            )
        )

        // Wipe memory to simulate process death + service restart
        ActiveRouteHolder.clear()

        val service = Robolectric.buildService(NocturneTrackingService::class.java).create().get()
        val now = System.currentTimeMillis()
        // Position along the start-to-bend segment at (13.000, 79.500):
        // Straight line to (12.000, 80.000) is ~123 km (* 1.25 = ~154 km),
        // while remaining along the curved route via (13.000, 80.000) is ~165 km!
        service.processLocationFixSequentially(
            fix = RawLocationFix(13.000, 79.500, speedKmh = 60.0, accuracyMeters = 10f, timestamp = now),
            receivedElapsedRealtime = 10_000L
        )

        val updatedBus = withContext(Dispatchers.IO) { db.journeyDao().getJourneyById(busJourneyId) }
        assertNotNull(updatedBus)
        assertTrue(updatedBus!!.isRouteAware)
        assertEquals(RouteDeviationState.NORMAL.name, updatedBus.deviationState)
        assertTrue(
            "Remaining distance must follow curved polyline (~165 km), got ${updatedBus.remainingDistanceKm}",
            updatedBus.remainingDistanceKm in 160.0..170.0
        )
        assertNotNull(ActiveRouteHolder.activeRouteOption)
        assertEquals("OSRM", ActiveRouteHolder.activeRouteOption!!.providerName)

        // Two consecutive off-corridor fixes trigger confirmed deviation
        service.processLocationFixSequentially(
            fix = RawLocationFix(13.040, 79.500, speedKmh = 60.0, accuracyMeters = 12f, timestamp = now + 5_000L),
            receivedElapsedRealtime = 15_000L
        )
        val possibleBus = withContext(Dispatchers.IO) { db.journeyDao().getJourneyById(busJourneyId) }!!
        assertEquals(RouteDeviationState.POSSIBLE_DEVIATION.name, possibleBus.deviationState)

        service.processLocationFixSequentially(
            fix = RawLocationFix(13.045, 79.520, speedKmh = 60.0, accuracyMeters = 12f, timestamp = now + 10_000L),
            receivedElapsedRealtime = 20_000L
        )
        val confirmedBus = withContext(Dispatchers.IO) { db.journeyDao().getJourneyById(busJourneyId) }!!
        assertEquals(RouteDeviationState.CONFIRMED_DEVIATION.name, confirmedBus.deviationState)
        assertEquals(AnomalyType.PERSISTENT_ROUTE_DEVIATION, confirmedBus.anomalyType)

        // Next: end active bus journey cleanly before starting TRAIN journey without mapped rail geometry
        assertTrue(journeyRepo.endJourney(busJourneyId, completed = true))
        ActiveRouteHolder.clear()
        val trainJourneyId = journeyRepo.startNewJourney(
            destinationName = "Southern Rail Terminus",
            destinationLat = destLat,
            destinationLon = destLon,
            wakeUpBufferMinutes = 20,
            circuityFactor = 1.15,
            routeDistanceSource = "ESTIMATED_ROUTE",
            referenceRouteSummary = "Rail corridor estimate (unmapped)",
            transportMode = "TRAIN"
        )
        // Put stale off-route polyline into ActiveRouteHolder illegally; service must ignore it!
        ActiveRouteHolder.activePolylinePoints = curvedCorridor

        service.processLocationFixSequentially(
            fix = RawLocationFix(13.045, 79.520, speedKmh = 75.0, accuracyMeters = 10f, timestamp = now + 20_000L),
            receivedElapsedRealtime = 30_000L
        )
        val updatedTrain = withContext(Dispatchers.IO) { db.journeyDao().getJourneyById(trainJourneyId) }!!
        assertFalse(updatedTrain.isRouteAware)
        assertEquals(RouteDeviationState.UNAVAILABLE_GEOMETRY.name, updatedTrain.deviationState)
        assertEquals(ConfidenceLevel.LOW, updatedTrain.confidence)
        assertEquals(AnomalyType.NONE, updatedTrain.anomalyType)
    }
}
