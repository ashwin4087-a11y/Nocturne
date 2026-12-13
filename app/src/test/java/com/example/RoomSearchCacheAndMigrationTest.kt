package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.model.DestinationSearchState
import com.example.data.model.DestinationSuggestion
import com.example.data.repository.RoutingRepository
import com.example.routing.GeocodingProvider
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RoomSearchCacheAndMigrationTest {

    private lateinit var db: NocturneDatabase

    private class CountingGeocodingProvider(
        private val shouldFail: Boolean = false
    ) : GeocodingProvider {
        var calls = 0
        override suspend fun search(query: String, limit: Int): Result<List<DestinationSuggestion>> {
            calls++
            if (shouldFail) {
                return Result.failure(IOException("Offline: network unreachable"))
            }
            return Result.success(
                listOf(
                    DestinationSuggestion(
                        id = "nominatim_999",
                        name = "Salem Junction",
                        locality = "Salem, Tamil Nadu, India",
                        lat = 11.6698,
                        lon = 78.1112,
                        category = "Station (OSM)",
                        isLocalPreset = false
                    )
                )
            )
        }
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NocturneDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `searchDestinations with allowRemote false never calls network provider`() = runBlocking {
        val fakeProvider = CountingGeocodingProvider()
        val repo = RoutingRepository(
            geocodingProvider = fakeProvider,
            cachedPlaceDao = db.cachedPlaceDao()
        )

        val states = repo.searchDestinations("Salem", allowRemote = false).toList()
        assertEquals(0, fakeProvider.calls)
        assertTrue(states.last() is DestinationSearchState.NoResults)
    }

    @Test
    fun `searchDestinations caches remote Nominatim results in Room and serves offline later`() = runBlocking {
        val onlineProvider = CountingGeocodingProvider(shouldFail = false)
        val onlineRepo = RoutingRepository(
            geocodingProvider = onlineProvider,
            cachedPlaceDao = db.cachedPlaceDao()
        )

        // 1. Explicit remote search hits provider once and writes to Room
        val firstStates = onlineRepo.searchDestinations("Salem", allowRemote = true).toList()
        val firstSuccess = firstStates.filterIsInstance<DestinationSearchState.Success>().last()
        assertEquals(1, onlineProvider.calls)
        assertEquals("Salem Junction", firstSuccess.suggestions.first().name)

        // 2. Subsequent search returns from Room cache with 0 additional network calls
        val cachedStates = onlineRepo.searchDestinations("Salem", allowRemote = true).toList()
        val cachedSuccess = cachedStates.filterIsInstance<DestinationSearchState.Success>().last()
        assertEquals(1, onlineProvider.calls)
        assertTrue(cachedSuccess.isFromCache)
        assertEquals("Salem Junction", cachedSuccess.suggestions.first().name)

        // 3. Typing locally (allowRemote = false) also finds cached place offline
        val offlineProvider = CountingGeocodingProvider(shouldFail = true)
        val offlineRepo = RoutingRepository(
            geocodingProvider = offlineProvider,
            cachedPlaceDao = db.cachedPlaceDao()
        )
        val offlineStates = offlineRepo.searchDestinations("Salem", allowRemote = false).toList()
        val offlineSuccess = offlineStates.filterIsInstance<DestinationSearchState.Success>().last()
        assertEquals(0, offlineProvider.calls)
        assertEquals("Salem Junction", offlineSuccess.suggestions.first().name)
    }

    @Test
    fun `offline error with no local or cached match emits DestinationSearchState Error`() = runBlocking {
        val offlineProvider = CountingGeocodingProvider(shouldFail = true)
        val repo = RoutingRepository(
            geocodingProvider = offlineProvider,
            cachedPlaceDao = db.cachedPlaceDao()
        )

        val states = repo.searchDestinations("UncachedRemoteTown", allowRemote = true).toList()
        val last = states.last()
        assertTrue("Expected Error state when offline with no cached matches", last is DestinationSearchState.Error)
    }

    @Test
    fun `room migration MIGRATION_4_5 preserves existing v4 journeys and creates cached_places`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE journeys (
                            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            destinationName TEXT NOT NULL,
                            destinationLat REAL NOT NULL,
                            destinationLon REAL NOT NULL,
                            wakeUpBufferMinutes INTEGER NOT NULL,
                            status TEXT NOT NULL,
                            startTimestamp INTEGER NOT NULL,
                            completedTimestamp INTEGER,
                            lastKnownLat REAL,
                            lastKnownLon REAL,
                            lastKnownSpeedKmh REAL NOT NULL,
                            lastKnownAccuracyMeters REAL NOT NULL,
                            lastFixTimestamp INTEGER NOT NULL,
                            remainingDistanceKm REAL NOT NULL,
                            straightLineDistanceKm REAL NOT NULL,
                            routeCircuityFactor REAL NOT NULL,
                            isRouteAware INTEGER NOT NULL,
                            etaMinutesPoint INTEGER NOT NULL,
                            etaMinutesLower INTEGER NOT NULL,
                            etaMinutesUpper INTEGER NOT NULL,
                            confidence TEXT NOT NULL,
                            anomalyType TEXT NOT NULL,
                            anomalyDetail TEXT,
                            alarmTriggered INTEGER NOT NULL,
                            alarmTriggeredTimestamp INTEGER,
                            targetScheduledAlarmMs INTEGER NOT NULL,
                            isVehicleStationary INTEGER NOT NULL,
                            stationaryDurationMs INTEGER NOT NULL,
                            gpsStale INTEGER NOT NULL,
                            routeDistanceSource TEXT NOT NULL,
                            referenceRouteSummary TEXT,
                            deviationState TEXT NOT NULL,
                            crossTrackDistanceKm REAL NOT NULL,
                            transportMode TEXT NOT NULL,
                            ticketPnr TEXT,
                            scheduledArrivalTimestamp INTEGER,
                            originName TEXT
                        )
                        """.trimIndent()
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val supportDb = helper.writableDatabase

        supportDb.execSQL(
            """
            INSERT INTO journeys (
                id, destinationName, destinationLat, destinationLon, wakeUpBufferMinutes, status, startTimestamp,
                lastKnownSpeedKmh, lastKnownAccuracyMeters, lastFixTimestamp, remainingDistanceKm, straightLineDistanceKm,
                routeCircuityFactor, isRouteAware, etaMinutesPoint, etaMinutesLower, etaMinutesUpper,
                confidence, anomalyType, alarmTriggered, targetScheduledAlarmMs, isVehicleStationary,
                stationaryDurationMs, gpsStale, routeDistanceSource, deviationState, crossTrackDistanceKm, transportMode
            ) VALUES (
                1, 'Madurai Junction', 9.9195, 78.1118, 30, 'ACTIVE', 1700000000,
                55.0, 10.0, 1700000500, 300.0, 240.0,
                1.25, 1, 320, 290, 360,
                'HIGH', 'NONE', 0, 1700020000, 0,
                0, 0, 'ESTIMATED_ROUTE', 'NORMAL', 0.0, 'BUS'
            )
            """.trimIndent()
        )

        NocturneDatabase.MIGRATION_4_5.migrate(supportDb)

        val journeyCursor = supportDb.query("SELECT destinationName, status FROM journeys WHERE id = 1")
        assertTrue(journeyCursor.moveToFirst())
        assertEquals("Madurai Junction", journeyCursor.getString(0))
        assertEquals("ACTIVE", journeyCursor.getString(1))
        journeyCursor.close()

        supportDb.execSQL(
            """
            INSERT INTO cached_places (
                normalizedQuery, placeId, name, locality, lat, lon, category, provider, cachedAtMs
            ) VALUES (
                'salem', 'nominatim_1', 'Salem Junction', 'Tamil Nadu, India', 11.6698, 78.1112, 'Station (OSM)', 'NOMINATIM', 1700000000
            )
            """.trimIndent()
        )
        val placeCursor = supportDb.query("SELECT name, provider FROM cached_places WHERE normalizedQuery = 'salem'")
        assertTrue(placeCursor.moveToFirst())
        assertEquals("Salem Junction", placeCursor.getString(0))
        assertEquals("NOMINATIM", placeCursor.getString(1))
        placeCursor.close()
        supportDb.close()
    }
}
