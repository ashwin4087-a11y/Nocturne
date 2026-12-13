package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.db.RouteGeometryCodec
import com.example.data.model.DistanceSource
import com.example.data.model.PersistedRouteEntity
import com.example.data.model.RouteOption
import com.example.data.model.RouteSearchState
import com.example.data.model.TransitMode
import com.example.data.repository.ActiveRouteHolder
import com.example.data.repository.JourneyRepository
import com.example.data.repository.RoutingRepository
import com.example.routing.RailDataProvider
import com.example.routing.RoadRoutingProvider
import com.example.routing.VerifiedRailCorridor
import com.example.routing.VerifiedRoadRoute
import com.example.service.NocturneTrackingService
import com.example.service.RawLocationFix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RoomRoutePersistenceAndMigrationTest {

    private lateinit var inMemoryDb: NocturneDatabase
    private val tempDbFiles = mutableListOf<File>()

    private class StubRoadProvider(
        private val result: Result<VerifiedRoadRoute?>
    ) : RoadRoutingProvider {
        var calls = 0
        override suspend fun getRoadRoute(
            originLat: Double,
            originLon: Double,
            destLat: Double,
            destLon: Double
        ): Result<VerifiedRoadRoute?> {
            calls++
            return result
        }
    }

    private class StubRailProvider(
        private val result: Result<VerifiedRailCorridor?>
    ) : RailDataProvider {
        var calls = 0
        override suspend fun getRailCorridor(
            originLat: Double,
            originLon: Double,
            destLat: Double,
            destLon: Double
        ): Result<VerifiedRailCorridor?> {
            calls++
            return result
        }
    }

    private var touchedSingletonDb = false

    @Before
    fun setUp() {
        ActiveRouteHolder.clear()
        touchedSingletonDb = false
        val context = ApplicationProvider.getApplicationContext<Context>()
        inMemoryDb = Room.inMemoryDatabaseBuilder(context, NocturneDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        ActiveRouteHolder.clear()
        inMemoryDb.close()
        if (touchedSingletonDb) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            runBlocking(Dispatchers.IO) {
                NocturneDatabase.getInstance(context).clearAllTables()
            }
        }
        tempDbFiles.forEach { file ->
            file.delete()
            File("${file.path}-wal").delete()
            File("${file.path}-shm").delete()
            File("${file.path}-journal").delete()
        }
    }

    @Test
    fun `migration 5 to 6 on real v5 SQLite fixture preserves all tables and passes Room schema check`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(context.cacheDir, "nocturne_v5_fixture_${System.nanoTime()}.db").also {
            tempDbFiles.add(it)
        }

        // Build an authentic Room v5 SQLite database file
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `journeys` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `destinationName` TEXT NOT NULL,
                            `destinationLat` REAL NOT NULL,
                            `destinationLon` REAL NOT NULL,
                            `wakeUpBufferMinutes` INTEGER NOT NULL,
                            `status` TEXT NOT NULL,
                            `startTimestamp` INTEGER NOT NULL,
                            `completedTimestamp` INTEGER,
                            `lastKnownLat` REAL,
                            `lastKnownLon` REAL,
                            `lastKnownSpeedKmh` REAL NOT NULL,
                            `lastKnownAccuracyMeters` REAL NOT NULL,
                            `lastFixTimestamp` INTEGER NOT NULL,
                            `remainingDistanceKm` REAL NOT NULL,
                            `straightLineDistanceKm` REAL NOT NULL,
                            `routeCircuityFactor` REAL NOT NULL,
                            `isRouteAware` INTEGER NOT NULL,
                            `etaMinutesPoint` INTEGER NOT NULL,
                            `etaMinutesLower` INTEGER NOT NULL,
                            `etaMinutesUpper` INTEGER NOT NULL,
                            `confidence` TEXT NOT NULL,
                            `anomalyType` TEXT NOT NULL,
                            `anomalyDetail` TEXT,
                            `alarmTriggered` INTEGER NOT NULL,
                            `alarmTriggeredTimestamp` INTEGER,
                            `targetScheduledAlarmMs` INTEGER NOT NULL,
                            `isVehicleStationary` INTEGER NOT NULL,
                            `stationaryDurationMs` INTEGER NOT NULL,
                            `gpsStale` INTEGER NOT NULL,
                            `routeDistanceSource` TEXT NOT NULL,
                            `referenceRouteSummary` TEXT,
                            `deviationState` TEXT NOT NULL,
                            `crossTrackDistanceKm` REAL NOT NULL,
                            `transportMode` TEXT NOT NULL,
                            `ticketPnr` TEXT,
                            `scheduledArrivalTimestamp` INTEGER,
                            `originName` TEXT
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `observations` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `journeyId` INTEGER NOT NULL,
                            `timestamp` INTEGER NOT NULL,
                            `lat` REAL NOT NULL,
                            `lon` REAL NOT NULL,
                            `speedKmh` REAL NOT NULL,
                            `accuracyMeters` REAL NOT NULL,
                            `distanceToDestKm` REAL NOT NULL
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `cached_places` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `normalizedQuery` TEXT NOT NULL,
                            `placeId` TEXT NOT NULL,
                            `name` TEXT NOT NULL,
                            `locality` TEXT NOT NULL,
                            `lat` REAL NOT NULL,
                            `lon` REAL NOT NULL,
                            `category` TEXT NOT NULL,
                            `provider` TEXT NOT NULL,
                            `cachedAtMs` INTEGER NOT NULL
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_cached_places_normalizedQuery` ON `cached_places` (`normalizedQuery`)"
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val v5Db = helper.writableDatabase
        v5Db.execSQL(
            """
            INSERT INTO journeys (
                id, destinationName, destinationLat, destinationLon, wakeUpBufferMinutes, status, startTimestamp,
                lastKnownSpeedKmh, lastKnownAccuracyMeters, lastFixTimestamp, remainingDistanceKm, straightLineDistanceKm,
                routeCircuityFactor, isRouteAware, etaMinutesPoint, etaMinutesLower, etaMinutesUpper,
                confidence, anomalyType, alarmTriggered, targetScheduledAlarmMs, isVehicleStationary,
                stationaryDurationMs, gpsStale, routeDistanceSource, deviationState, crossTrackDistanceKm, transportMode,
                originName
            ) VALUES (
                7, 'Coimbatore Junction', 10.9974, 76.9665, 25, 'ACTIVE', 1700000000,
                62.0, 12.0, 1700001000, 180.0, 150.0,
                1.15, 1, 175, 155, 200,
                'HIGH', 'NONE', 0, 1700010000, 0,
                0, 0, 'ESTIMATED_ROUTE', 'NORMAL', 0.0, 'TRAIN',
                'Chennai Central'
            )
            """.trimIndent()
        )
        v5Db.execSQL(
            """
            INSERT INTO observations (
                id, journeyId, timestamp, lat, lon, speedKmh, accuracyMeters, distanceToDestKm
            ) VALUES (
                11, 7, 1700001000, 12.9716, 79.1585, 62.0, 12.0, 180.0
            )
            """.trimIndent()
        )
        v5Db.execSQL(
            """
            INSERT INTO cached_places (
                id, normalizedQuery, placeId, name, locality, lat, lon, category, provider, cachedAtMs
            ) VALUES (
                3, 'coimbatore', 'nominatim_77', 'Coimbatore Junction', 'Tamil Nadu, India', 10.9974, 76.9665, 'Station (OSM)', 'NOMINATIM', 1700000000
            )
            """.trimIndent()
        )
        v5Db.close()
        helper.close()

        // Open the v5 file with Room v7 + MIGRATION_5_6 + MIGRATION_6_7 so Room validates the full schema integrity
        val migratedDb = Room.databaseBuilder(context, NocturneDatabase::class.java, dbFile.absolutePath)
            .addMigrations(NocturneDatabase.MIGRATION_5_6, NocturneDatabase.MIGRATION_6_7)
            .allowMainThreadQueries()
            .build()

        try {
            val activeJourney = migratedDb.journeyDao().getActiveJourneyDirect()
            assertNotNull(activeJourney)
            assertEquals(7L, activeJourney!!.id)
            assertEquals("Coimbatore Junction", activeJourney.destinationName)
            assertEquals("Chennai Central", activeJourney.originName)

            val observations = migratedDb.observationDao().getRecentObservations(7L)
            assertEquals(1, observations.size)
            assertEquals(180.0, observations.first().distanceToDestKm, 0.001)

            val cachedPlaces = migratedDb.cachedPlaceDao().getExactQueryMatches("coimbatore")
            assertEquals(1, cachedPlaces.size)
            assertEquals("NOMINATIM", cachedPlaces.first().provider)

            val persistedRoute = PersistedRouteEntity(
                routeKey = "13.0827,80.2707->10.9974,76.9665|RAIL_CORRIDOR",
                journeyId = 7L,
                routeType = "RAIL_CORRIDOR",
                providerName = "OSM Rail",
                providerProvenance = "OpenStreetMap railway=* corridor",
                verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_RAIL_TRACK,
                summary = "Verified rail corridor",
                distanceKm = 492.0,
                durationMinutes = 420,
                geometryJson = RouteGeometryCodec.serialize(
                    listOf(13.0827 to 80.2707, 11.6643 to 78.1460, 10.9974 to 76.9665)
                )!!,
                retrievedAtMs = 1700000500L
            )
            migratedDb.persistedRouteDao().replaceJourneyRoute(7L, persistedRoute)

            val loadedRoute = migratedDb.persistedRouteDao().getRouteForJourney(7L)
            assertNotNull(loadedRoute)
            assertEquals("OSM Rail", loadedRoute!!.providerName)
            assertEquals(RouteGeometryCodec.STATUS_VERIFIED_RAIL_TRACK, loadedRoute.verificationStatus)
            assertEquals(3, RouteGeometryCodec.deserialize(loadedRoute.geometryJson).size)
        } finally {
            migratedDb.close()
        }
    }

    @Test
    fun `routing repository persists verified road and rail routes in Room and serves offline cache`() = runBlocking {
        val roadPolyline = listOf(13.0827 to 80.2707, 12.2253 to 79.0747, 10.7905 to 78.7047)
        val railPolyline = listOf(13.0827 to 80.2707, 11.9401 to 79.4861, 10.7905 to 78.7047)

        val onlineRoad = StubRoadProvider(
            Result.success(
                VerifiedRoadRoute(
                    distanceKm = 332.5,
                    durationMinutes = 355,
                    polylinePoints = roadPolyline,
                    summary = "NH38 road route",
                    providerAttribution = "OSRM / OpenStreetMap road network"
                )
            )
        )
        val onlineRail = StubRailProvider(
            Result.success(
                VerifiedRailCorridor(
                    distanceKm = 336.0,
                    durationMinutes = 310,
                    polylinePoints = railPolyline,
                    summary = "Southern Railway track corridor",
                    providerAttribution = "OpenStreetMap railway=* Overpass corridor"
                )
            )
        )

        val onlineRepo = RoutingRepository(
            roadRoutingProvider = onlineRoad,
            railDataProvider = onlineRail,
            persistedRouteDao = inMemoryDb.persistedRouteDao()
        )

        val onlineStates = onlineRepo.getRouteOptions(13.0827, 80.2707, 10.7905, 78.7047, "Trichy Junction").toList()
        val onlineSuccess = onlineStates.filterIsInstance<RouteSearchState.Success>().last()
        assertEquals(1, onlineRoad.calls)
        assertEquals(1, onlineRail.calls)

        val mappedRoutes = onlineSuccess.routes.filter { it.distanceSource == DistanceSource.MAPPED_ROUTE }
        assertEquals(2, mappedRoutes.size)
        val busRoute = mappedRoutes.first { it.mode == TransitMode.HIGHWAY_BUS }
        val railRoute = mappedRoutes.first { it.mode == TransitMode.RAIL_CORRIDOR }
        assertEquals(RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE, busRoute.verificationStatus)
        assertEquals(RouteGeometryCodec.STATUS_VERIFIED_RAIL_TRACK, railRoute.verificationStatus)
        assertEquals("OSRM / OpenStreetMap road network", busRoute.providerProvenance)

        // Fresh repository with failing offline providers must recover verified road & rail routes from Room
        val offlineRoad = StubRoadProvider(Result.failure(IOException("Offline")))
        val offlineRail = StubRailProvider(Result.failure(IOException("Offline")))
        val offlineRepo = RoutingRepository(
            roadRoutingProvider = offlineRoad,
            railDataProvider = offlineRail,
            persistedRouteDao = inMemoryDb.persistedRouteDao()
        )

        val offlineStates = offlineRepo.getRouteOptions(13.0827, 80.2707, 10.7905, 78.7047, "Trichy Junction").toList()
        val offlineSuccess = offlineStates.filterIsInstance<RouteSearchState.Success>().last()
        assertEquals(0, offlineRoad.calls)
        assertEquals(0, offlineRail.calls)

        val cachedMapped = offlineSuccess.routes.filter { it.distanceSource == DistanceSource.MAPPED_ROUTE }
        assertEquals(2, cachedMapped.size)
        assertTrue(cachedMapped.all { it.isCached })
        assertEquals(roadPolyline, cachedMapped.first { it.mode == TransitMode.HIGHWAY_BUS }.polylinePoints)
        assertEquals(railPolyline, cachedMapped.first { it.mode == TransitMode.RAIL_CORRIDOR }.polylinePoints)
    }

    @Test
    fun `unverified or straight line routes are never persisted as verified journey geometry`() = runBlocking {
        val journeyRepo = JourneyRepository(
            journeyDao = inMemoryDb.journeyDao(),
            observationDao = inMemoryDb.observationDao(),
            persistedRouteDao = inMemoryDb.persistedRouteDao()
        )
        val journeyId = journeyRepo.startNewJourney(
            destinationName = "Madurai",
            destinationLat = 9.9195,
            destinationLon = 78.1118,
            wakeUpBufferMinutes = 20,
            circuityFactor = 1.0,
            routeDistanceSource = "STRAIGHT_LINE_FALLBACK"
        )

        val straightLineAttempt = RouteOption(
            id = "fake_line",
            mode = TransitMode.DIRECT_TERRAIN,
            summary = "Straight line fallback",
            distanceKm = 420.0,
            durationMinutes = 400,
            distanceSource = DistanceSource.STRAIGHT_LINE_FALLBACK,
            isApproximate = true,
            isCached = false,
            polylinePoints = listOf(13.0827 to 80.2707, 9.9195 to 78.1118),
            verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE
        )
        assertFalse(
            journeyRepo.saveVerifiedJourneyRoute(
                journeyId = journeyId,
                route = straightLineAttempt,
                originLat = 13.0827,
                originLon = 80.2707,
                destLat = 9.9195,
                destLon = 78.1118
            )
        )

        val estimatedNonMappedAttempt = RouteOption(
            id = "estimated_bus",
            mode = TransitMode.HIGHWAY_BUS,
            summary = "Circuity estimate without mapped geometry",
            distanceKm = 450.0,
            durationMinutes = 480,
            distanceSource = DistanceSource.ESTIMATED_ROUTE,
            isApproximate = true,
            isCached = false,
            polylinePoints = listOf(13.0827 to 80.2707, 9.9195 to 78.1118),
            providerName = "Fallback",
            providerProvenance = "Circuity multiplier",
            verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE
        )
        assertFalse(
            journeyRepo.saveVerifiedJourneyRoute(
                journeyId = journeyId,
                route = estimatedNonMappedAttempt,
                originLat = 13.0827,
                originLon = 80.2707,
                destLat = 9.9195,
                destLon = 78.1118
            )
        )

        val unverifiedMappedAttempt = RouteOption(
            id = "unverified_bus",
            mode = TransitMode.HIGHWAY_BUS,
            summary = "Unverified geometry",
            distanceKm = 450.0,
            durationMinutes = 480,
            distanceSource = DistanceSource.MAPPED_ROUTE,
            isApproximate = false,
            isCached = false,
            polylinePoints = listOf(13.0827 to 80.2707, 9.9195 to 78.1118),
            verificationStatus = "UNVERIFIED"
        )
        assertFalse(
            journeyRepo.saveVerifiedJourneyRoute(
                journeyId = journeyId,
                route = unverifiedMappedAttempt,
                originLat = 13.0827,
                originLon = 80.2707,
                destLat = 9.9195,
                destLon = 78.1118
            )
        )

        val nanAttempt = RouteOption(
            id = "nan_rail",
            mode = TransitMode.RAIL_CORRIDOR,
            summary = "Corrupt rail geometry",
            distanceKm = 450.0,
            durationMinutes = 480,
            distanceSource = DistanceSource.MAPPED_ROUTE,
            isApproximate = false,
            isCached = false,
            polylinePoints = listOf(13.0827 to 80.2707, Double.NaN to 78.1118),
            verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_RAIL_TRACK
        )
        assertFalse(
            journeyRepo.saveVerifiedJourneyRoute(
                journeyId = journeyId,
                route = nanAttempt,
                originLat = 13.0827,
                originLon = 80.2707,
                destLat = 9.9195,
                destLon = 78.1118
            )
        )

        assertNull(journeyRepo.getVerifiedRouteForJourney(journeyId))

        // Saving a valid verified route works, and clearHistory removes journey-bound routes while keeping cached queries
        val validBusRoute = RouteOption(
            id = "osrm_valid",
            mode = TransitMode.HIGHWAY_BUS,
            summary = "NH38 Verified OSRM",
            distanceKm = 460.0,
            durationMinutes = 490,
            distanceSource = DistanceSource.MAPPED_ROUTE,
            isApproximate = true,
            isCached = false,
            polylinePoints = listOf(13.0827 to 80.2707, 10.7905 to 78.7047, 9.9195 to 78.1118),
            providerName = "OSRM",
            providerProvenance = "OSRM public road routing",
            verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE,
            retrievedAtMs = 1700000100L
        )
        assertTrue(
            journeyRepo.saveVerifiedJourneyRoute(
                journeyId = journeyId,
                route = validBusRoute,
                originLat = 13.0827,
                originLon = 80.2707,
                destLat = 9.9195,
                destLon = 78.1118
            )
        )
        inMemoryDb.persistedRouteDao().replaceCachedRoute(
            RouteGeometryCodec.buildVerifiedEntityOrNull(
                journeyId = null,
                routeKey = "13.0827,80.2707->9.9195,78.1118|HIGHWAY_BUS",
                routeType = validBusRoute.mode.name,
                providerName = validBusRoute.providerName!!,
                providerProvenance = validBusRoute.providerProvenance!!,
                verificationStatus = validBusRoute.verificationStatus,
                summary = validBusRoute.summary,
                distanceKm = validBusRoute.distanceKm,
                durationMinutes = validBusRoute.durationMinutes,
                points = validBusRoute.polylinePoints,
                retrievedAtMs = validBusRoute.retrievedAtMs!!
            )!!
        )

        val observed = journeyRepo.observeVerifiedRouteForJourney(journeyId).first()
        assertNotNull(observed)
        assertEquals(3, RouteGeometryCodec.deserialize(observed!!.geometryJson).size)

        journeyRepo.clearHistory()
        assertNull(journeyRepo.getVerifiedRouteForJourney(journeyId))
        assertNotNull(inMemoryDb.persistedRouteDao().getCachedRouteByKey("13.0827,80.2707->9.9195,78.1118|HIGHWAY_BUS"))
    }

    @Test
    fun `tracking service restores verified polyline from Room after process death clears ActiveRouteHolder`() = runBlocking {
        touchedSingletonDb = true
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = NocturneDatabase.getInstance(context)
        withContext(Dispatchers.IO) {
            db.clearAllTables()
        }

        val journeyRepo = JourneyRepository(
            journeyDao = db.journeyDao(),
            observationDao = db.observationDao(),
            persistedRouteDao = db.persistedRouteDao()
        )

        val journeyId = journeyRepo.startNewJourney(
            destinationName = "Trichy Junction",
            destinationLat = 10.7905,
            destinationLon = 78.7047,
            wakeUpBufferMinutes = 20,
            circuityFactor = 1.15,
            routeDistanceSource = "MAPPED_ROUTE",
            referenceRouteSummary = "OSM Rail Corridor",
            transportMode = "TRAIN"
        )

        val verifiedRail = RouteOption(
            id = "osm_rail_trichy",
            mode = TransitMode.RAIL_CORRIDOR,
            summary = "Verified Rail Corridor",
            distanceKm = 336.0,
            durationMinutes = 300,
            distanceSource = DistanceSource.MAPPED_ROUTE,
            isApproximate = false,
            isCached = false,
            polylinePoints = listOf(
                13.0827 to 80.2707,
                11.9401 to 79.4861,
                10.7905 to 78.7047
            ),
            providerName = "OSM Rail",
            providerProvenance = "OpenStreetMap Overpass railway=*",
            verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_RAIL_TRACK,
            retrievedAtMs = System.currentTimeMillis()
        )
        assertTrue(
            journeyRepo.saveVerifiedJourneyRoute(
                journeyId = journeyId,
                route = verifiedRail,
                originLat = 13.0827,
                originLon = 80.2707,
                destLat = 10.7905,
                destLon = 78.7047
            )
        )

        // Simulate process death wiping in-memory ActiveRouteHolder
        ActiveRouteHolder.clear()
        assertTrue(ActiveRouteHolder.activePolylinePoints.isEmpty())

        val service = Robolectric.buildService(NocturneTrackingService::class.java).create().get()
        service.processLocationFixSequentially(
            fix = RawLocationFix(
                lat = 11.9401,
                lon = 79.4861,
                speedKmh = 72.0,
                accuracyMeters = 10f,
                timestamp = System.currentTimeMillis()
            ),
            receivedElapsedRealtime = 5_000L
        )

        assertEquals(3, ActiveRouteHolder.activePolylinePoints.size)
        assertEquals(11.9401, ActiveRouteHolder.activePolylinePoints[1].first, 0.0001)
    }
}
