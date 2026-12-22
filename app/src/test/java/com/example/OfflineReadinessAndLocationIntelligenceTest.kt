package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.db.RouteGeometryCodec
import com.example.data.model.DestinationSuggestion
import com.example.data.model.DistanceSource
import com.example.data.model.ExtractedTicket
import com.example.data.model.HumanReadableLocation
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.data.model.LocationAddressStatus
import com.example.data.model.PersistedRouteEntity
import com.example.data.model.RouteSearchState
import com.example.data.model.TicketExtractionMethod
import com.example.data.model.TransitMode
import com.example.data.remote.geocoding.NominatimAddressDto
import com.example.data.remote.geocoding.NominatimApiService
import com.example.data.remote.geocoding.NominatimPlaceDto
import com.example.data.remote.geocoding.NominatimReverseDto
import com.example.data.repository.ReverseAddressCacheStore
import com.example.data.repository.ReverseLocationRepository
import com.example.data.repository.RoutingRepository
import com.example.data.repository.SharedPrefsReverseAddressCache
import com.example.data.ticket.SharedPrefsSavedTicketStore
import com.example.routing.NominatimGeocodingProvider
import com.example.routing.RailDataProvider
import com.example.routing.ReverseGeocodingProvider
import com.example.routing.RoadRoutingProvider
import com.example.routing.VerifiedRailCorridor
import com.example.routing.VerifiedRoadRoute
import com.example.ui.components.EtaFigure
import com.example.ui.components.NocturneTone
import com.example.ui.components.SmartTicketImportSheet
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.RecentJourneyRow
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class OfflineReadinessAndLocationIntelligenceTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: NocturneDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, NocturneDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun nominatimReverseGeocodeFormatsCleanPrimaryAndSecondaryAndEnforcesRateLimit() = runBlocking {
        var calls = 0
        val sleepDurations = mutableListOf<Long>()
        var fakeClockMs = 1_000L

        val api = object : NominatimApiService {
            override suspend fun searchPlaces(
                userAgent: String,
                query: String,
                format: String,
                addressDetails: Int,
                limit: Int
            ): Response<List<NominatimPlaceDto>> = Response.success(emptyList())

            override suspend fun reverseGeocode(
                userAgent: String,
                lat: Double,
                lon: Double,
                format: String,
                addressDetails: Int,
                zoom: Int
            ): Response<NominatimReverseDto> {
                calls++
                assertTrue(userAgent.contains("Nocturne"))
                return Response.success(
                    NominatimReverseDto(
                        placeId = 42L,
                        name = "",
                        displayName = "Pondy Bazaar, T. Nagar, Chennai, Tamil Nadu, 600017, India",
                        address = NominatimAddressDto(
                            road = "Pondy Bazaar",
                            neighbourhood = "T. Nagar",
                            city = "Chennai",
                            state = "Tamil Nadu",
                            postcode = "600017",
                            country = "India"
                        )
                    )
                )
            }
        }

        val provider = NominatimGeocodingProvider(
            apiService = api,
            minIntervalMs = 1_050L,
            clockMs = { fakeClockMs },
            sleeper = { ms ->
                sleepDurations.add(ms)
                fakeClockMs += ms
            }
        )

        val first = provider.reverseGeocode(13.0418, 80.2341).getOrNull()
        assertNotNull(first)
        assertEquals("T. Nagar", first!!.primaryLabel)
        assertEquals("Near Pondy Bazaar, Chennai, Tamil Nadu", first.secondaryLabel)
        assertEquals(LocationAddressStatus.LIVE_RESOLVED, first.status)

        fakeClockMs += 200L
        provider.reverseGeocode(13.0500, 80.2400)
        assertEquals(2, calls)
        assertEquals(listOf(850L), sleepDurations)
    }

    @Test
    fun reverseGeocodeHandlesIncompleteAddressWithoutRawCoords() {
        val dto = NominatimReverseDto(
            displayName = "Tambaram Sanatorium, Chengalpattu, Tamil Nadu",
            address = NominatimAddressDto(city = "Tambaram", country = "India")
        )
        val formatted = NominatimGeocodingProvider.formatHumanReadableAddress(
            dto = dto,
            requestLat = 12.9310,
            requestLon = 80.1300,
            resolvedAtMs = 5_000L
        )
        assertNotNull(formatted)
        assertEquals("Tambaram", formatted!!.primaryLabel)
        assertFalse(formatted.displayLine().contains("12.9310"))
    }

    @Test
    fun reverseLocationRepositoryDebouncesStationaryFixesAndRefreshesOnMovement() = runBlocking {
        var providerCalls = 0
        var fakeTimeMs = 100_000L
        val fakeProvider = object : ReverseGeocodingProvider {
            override suspend fun reverseGeocode(lat: Double, lon: Double): Result<HumanReadableLocation?> {
                providerCalls++
                return Result.success(
                    HumanReadableLocation(
                        primaryLabel = if (providerCalls == 1) "Tambaram West" else "Chengalpattu",
                        secondaryLabel = "Chennai Metropolitan Area",
                        latitude = lat,
                        longitude = lon,
                        resolvedAtMs = fakeTimeMs,
                        status = LocationAddressStatus.LIVE_RESOLVED
                    )
                )
            }
        }

        val repo = ReverseLocationRepository(
            reverseGeocodingProvider = fakeProvider,
            cacheStore = SharedPrefsReverseAddressCache(context).apply { clear() },
            minMovementMeters = 150.0,
            minRefreshIntervalMs = 45_000L,
            sameSpotReuseMeters = 80.0,
            timeProviderMs = { fakeTimeMs }
        )

        val res1 = repo.resolveForCoordinates(12.9268, 80.1111)
        assertEquals("Tambaram West", res1.primaryLabel)
        assertEquals(1, providerCalls)

        // Small jitter (<150m, <45s): debounced, zero extra calls
        fakeTimeMs += 10_000L
        val res2 = repo.resolveForCoordinates(12.9269, 80.1112)
        assertEquals("Tambaram West", res2.primaryLabel)
        assertEquals(1, providerCalls)

        // Meaningful movement (>150m) and interval (>=45s): refreshes cleanly
        fakeTimeMs += 50_000L
        val res3 = repo.resolveForCoordinates(12.6918, 79.9760)
        assertEquals("Chengalpattu", res3.primaryLabel)
        assertEquals(2, providerCalls)
    }

    @Test
    fun reverseLocationRepositoryFallsBackToCachedLastKnownOfflineAndRejectsStaleResponses() = runBlocking {
        val store = SharedPrefsReverseAddressCache(context).apply { clear() }
        val preCached = HumanReadableLocation(
            primaryLabel = "Guindy",
            secondaryLabel = "Near Anna Salai, Chennai",
            latitude = 13.0067,
            longitude = 80.2206,
            resolvedAtMs = 1_000L,
            status = LocationAddressStatus.LIVE_RESOLVED
        )
        store.saveResolved(preCached)

        val offlineRepo = ReverseLocationRepository(
            reverseGeocodingProvider = object : ReverseGeocodingProvider {
                override suspend fun reverseGeocode(lat: Double, lon: Double): Result<HumanReadableLocation?> =
                    Result.failure(IOException("Offline"))
            },
            cacheStore = store
        )

        val fallback = offlineRepo.resolveForCoordinates(12.9900, 80.2100, forceRefresh = true)
        assertEquals("Guindy", fallback.primaryLabel)
        assertEquals(LocationAddressStatus.CACHED_LAST_KNOWN, fallback.status)

        // No cache + offline -> explicit Address unavailable
        store.clear()
        val emptyRepo = ReverseLocationRepository(
            reverseGeocodingProvider = object : ReverseGeocodingProvider {
                override suspend fun reverseGeocode(lat: Double, lon: Double): Result<HumanReadableLocation?> =
                    Result.failure(IOException("Offline"))
            },
            cacheStore = store
        )
        val unavailable = emptyRepo.resolveForCoordinates(12.9900, 80.2100, forceRefresh = true)
        assertEquals(LocationAddressStatus.UNAVAILABLE, unavailable.status)
        assertEquals("Address unavailable", unavailable.primaryLabel)

        // Stale out-of-order response guard
        val firstGate = CompletableDeferred<Unit>()
        val inMemoryStore = object : ReverseAddressCacheStore {
            var latest: HumanReadableLocation? = null
            override fun loadLastKnown(): HumanReadableLocation? = latest?.copy(status = LocationAddressStatus.CACHED_LAST_KNOWN)
            override fun saveResolved(location: HumanReadableLocation) { latest = location }
            override fun clear() { latest = null }
        }
        val racingProvider = object : ReverseGeocodingProvider {
            override suspend fun reverseGeocode(lat: Double, lon: Double): Result<HumanReadableLocation?> {
                val isFirst = lat < 10.0
                if (isFirst) firstGate.await()
                return Result.success(
                    HumanReadableLocation(
                        primaryLabel = if (isFirst) "Stale Stop" else "Fresh Stop",
                        secondaryLabel = "Corridor",
                        latitude = lat,
                        longitude = lon,
                        resolvedAtMs = 1L,
                        status = LocationAddressStatus.LIVE_RESOLVED
                    )
                )
            }
        }
        val raceRepo = ReverseLocationRepository(racingProvider, cacheStore = inMemoryStore)
        val firstReq = async { raceRepo.resolveForCoordinates(9.0, 77.0, forceRefresh = true) }
        kotlinx.coroutines.yield()
        val secondRes = raceRepo.resolveForCoordinates(13.0, 80.0, forceRefresh = true)
        assertEquals("Fresh Stop", secondRes.primaryLabel)
        firstGate.complete(Unit)
        firstReq.await()
        assertEquals("Fresh Stop", raceRepo.currentAddress.value?.primaryLabel)
    }

    @Test
    fun offlineRouteReuseValidatesModeStatusAndEndpointsBeforeReusingPastTtlCache() = runBlocking {
        val dao = db.persistedRouteDao()
        val nowMs = 10_000_000_000L
        val originLat = 13.0827
        val originLon = 80.2707
        val destLat = 8.7290
        val destLon = 77.7126
        val roadKey = "HIGHWAY_BUS:13.0827,80.2707->8.7290,77.7126"

        val oldPoints = listOf(13.0827 to 80.2707, 11.0000 to 79.0000, 8.7290 to 77.7126)
        dao.insertRoute(
            PersistedRouteEntity(
                journeyId = null,
                routeKey = roadKey,
                routeType = TransitMode.HIGHWAY_BUS.name,
                providerName = "OSRM",
                providerProvenance = "OSRM Demo",
                verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE,
                summary = "NH-45 Saved Road Corridor",
                distanceKm = 615.0,
                durationMinutes = 610,
                geometryJson = RouteGeometryCodec.serialize(oldPoints)!!,
                retrievedAtMs = nowMs - (48L * 60 * 60 * 1000L) // 48h old (> 6h TTL)
            )
        )

        val offlineRepo = RoutingRepository(
            roadRoutingProvider = object : RoadRoutingProvider {
                override suspend fun getRoadRoute(oLat: Double, oLon: Double, dLat: Double, dLon: Double): Result<VerifiedRoadRoute?> =
                    Result.failure(IOException("Airplane mode"))
            },
            railDataProvider = object : RailDataProvider {
                override suspend fun getRailCorridor(oLat: Double, oLon: Double, dLat: Double, dLon: Double): Result<VerifiedRailCorridor?> =
                    Result.failure(IOException("Airplane mode"))
            },
            persistedRouteDao = dao,
            timeProviderMs = { nowMs }
        )

        val state = offlineRepo.getRouteOptions(originLat, originLon, destLat, destLon, "Tirunelveli")
            .first { it is RouteSearchState.Success } as RouteSearchState.Success

        val roadOption = state.routes.first { it.mode == TransitMode.HIGHWAY_BUS }
        assertEquals(DistanceSource.MAPPED_ROUTE, roadOption.distanceSource)
        assertTrue(roadOption.isCached)
        assertEquals(3, roadOption.polylinePoints.size)
        assertTrue(roadOption.warningNotice.orEmpty().contains("Offline mode"))

        // Rail remained isolated & UNAVAILABLE_GEOMETRY (never copied road geometry)
        val railOption = state.routes.first { it.mode == TransitMode.RAIL_CORRIDOR }
        assertEquals(DistanceSource.ESTIMATED_ROUTE, railOption.distanceSource)
        assertTrue(railOption.polylinePoints.isEmpty())

        // Now corrupt endpoints and verify integrity check rejects corrupted persisted geometry
        dao.replaceCachedRoute(
            PersistedRouteEntity(
                journeyId = null,
                routeKey = roadKey,
                routeType = TransitMode.HIGHWAY_BUS.name,
                providerName = "OSRM",
                providerProvenance = "OSRM Demo",
                verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE,
                summary = "Corrupted Mismatch",
                distanceKm = 500.0,
                durationMinutes = 500,
                geometryJson = RouteGeometryCodec.serialize(listOf(28.6 to 77.2, 19.0 to 72.8))!!, // Delhi->Mumbai!
                retrievedAtMs = nowMs - 1000L
            )
        )
        val invalidState = offlineRepo.getRouteOptions(originLat, originLon, destLat, destLon, "Tirunelveli")
            .first { it is RouteSearchState.Success } as RouteSearchState.Success
        val rejectedRoad = invalidState.routes.first { it.mode == TransitMode.HIGHWAY_BUS }
        assertEquals(DistanceSource.ESTIMATED_ROUTE, rejectedRoad.distanceSource)
        assertTrue(rejectedRoad.polylinePoints.isEmpty())
    }

    @Test
    fun savedTicketStorePersistsConfirmedTicketOfflineAndRendersInSheet() {
        val store = SharedPrefsSavedTicketStore(context).apply { clearAll() }
        val draft = ExtractedTicket(
            origin = "Chennai",
            destination = "Tirunelveli",
            boardingPoint = "Tambaram Hindu Mission Hospital Opp",
            dropOffPoint = "North Bypass Road",
            journeyDateStr = "23-Dec-2026",
            departureTimeStr = "07:25 PM",
            busType = "A/C Sleeper (2+1)",
            seatNumber = "8UB",
            operator = "PLR TRAVELS",
            transportMode = "BUS",
            pnr = "TVDB98966986",
            scheduledArrivalTimeStr = "04:50 AM",
            extractionMethod = TicketExtractionMethod.PDF_OCR
        )
        val record = SharedPrefsSavedTicketStore.fromConfirmedFields(
            journeyId = 77L,
            destinationName = "Tirunelveli",
            originName = "Chennai",
            transportMode = "BUS",
            pnr = "TVDB98966986",
            scheduledArrivalEpochMs = null,
            wakeUpBufferMinutes = 15,
            draft = draft,
            confirmedAtMs = 999_000L
        )
        store.saveTicketForJourney(record)
        val restored = store.getTicketForJourney(77L)
        assertNotNull(restored)
        assertEquals("8UB", restored!!.seatNumber)
        assertEquals("TVDB98966986", restored.pnr)
        assertEquals("Tambaram Hindu Mission Hospital Opp", restored.boardingPoint)

        composeRule.setContent {
            MyApplicationTheme {
                SmartTicketImportSheet(
                    activeJourney = null,
                    savedTicket = restored,
                    onDismiss = {},
                    onConfirmTicket = { _, _, _, _, _, _, _, _ -> }
                )
            }
        }
        composeRule.onNodeWithTag("saved_offline_ticket_card").assertIsDisplayed()
        composeRule.onNodeWithText("#TVDB98966986").assertIsDisplayed()
        composeRule.onNodeWithText("BUS · PLR TRAVELS · A/C Sleeper (2+1) · Seat 8UB").assertIsDisplayed()
    }

    @Test
    fun etaFigureDisplaysFullArrivalTimeWithoutTruncationOnLongJourneys() {
        composeRule.setContent {
            MyApplicationTheme {
                EtaFigure(
                    durationText = "~10h 40m",
                    arrivalClockText = "Arrival ~10:20",
                    windowAndConfidenceText = "Window 552–864 min · Low confidence",
                    confidenceTone = NocturneTone.ERROR,
                    distanceText = "1582.4 km",
                    distanceCaption = "Remaining"
                )
            }
        }
        composeRule.onNodeWithText("~10h 40m").assertIsDisplayed()
        composeRule.onNodeWithText("Arrival ~10:20").assertIsDisplayed()
        composeRule.onNodeWithText("1582.4 km").assertIsDisplayed()
    }

    @Test
    fun homeScreenExcludesActiveJourneyFromRecentHistoryAndLabelsActiveAsLiveNow() {
        val activeTrip = JourneyEntity(
            id = 1L,
            destinationName = "Tirunelveli Junction",
            destinationLat = 8.7290,
            destinationLon = 77.7126,
            status = JourneyStatus.ACTIVE,
            startTimestamp = 1_797_870_000_000L
        )
        val completedTrip = JourneyEntity(
            id = 2L,
            destinationName = "Madurai Junction",
            destinationLat = 9.9195,
            destinationLon = 78.1118,
            status = JourneyStatus.COMPLETED,
            startTimestamp = 1_797_800_000_000L
        )

        composeRule.setContent {
            MyApplicationTheme {
                HomeScreen(
                    activeJourney = activeTrip,
                    journeyHistory = listOf(activeTrip, completedTrip),
                    onNavigateToPlan = {},
                    onNavigateToActive = {},
                    onNavigateToReadiness = {},
                    onNavigateToSettings = {},
                    onEndJourney = {}
                )
            }
        }

        // Only completedTrip (1 logged locally) should appear under Recent journeys, never "Ended early" for ACTIVE
        composeRule.onNodeWithText("1 logged locally").assertIsDisplayed()
        composeRule.onNodeWithText("Completed").assertIsDisplayed()
        composeRule.onNodeWithText("Ended early").assertDoesNotExist()
    }

    @Test
    fun recentJourneyRowNeverLabelsActiveStatusAsEndedEarly() {
        val activeTrip = JourneyEntity(
            id = 9L,
            destinationName = "Coimbatore Junction",
            destinationLat = 11.0016,
            destinationLon = 76.9628,
            status = JourneyStatus.ACTIVE,
            startTimestamp = 1_797_870_000_000L
        )
        composeRule.setContent {
            MyApplicationTheme {
                RecentJourneyRow(journey = activeTrip)
            }
        }
        composeRule.onNodeWithText("Live now").assertIsDisplayed()
        composeRule.onNodeWithText("Ended early").assertDoesNotExist()
    }
}
