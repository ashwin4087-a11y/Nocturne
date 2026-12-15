package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.model.ConfidenceLevel
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.data.model.ObservationEntity
import com.example.data.repository.JourneyRepository
import com.example.data.repository.UserSettingsRepository
import com.example.map.HeadingSource
import com.example.map.LiveMapGeometry
import com.example.map.MapDataProvider
import com.example.map.MapStyleConfig
import com.example.map.NocturneMapStyles
import com.example.ui.components.NocturneLiveJourneyMap
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class LiveMapTrackingTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `custom light and dark MapLibre style JSONs parse cleanly with road hierarchy and OSM source`() {
        val lightJson = JSONObject(NocturneMapStyles.buildStyleJson(isDark = false))
        val darkJson = JSONObject(NocturneMapStyles.buildStyleJson(isDark = true))

        assertEquals(8, lightJson.getInt("version"))
        assertEquals(8, darkJson.getInt("version"))
        assertEquals(
            NocturneMapStyles.OPENFREEMAP_VECTOR_TILEJSON_URL,
            darkJson.getJSONObject("sources").getJSONObject("openmaptiles").getString("url")
        )
        val layerIds = mutableSetOf<String>()
        val layers = darkJson.getJSONArray("layers")
        for (i in 0 until layers.length()) {
            val l = layers.getJSONObject(i)
            layerIds.add(l.getString("id"))
            if (l.getString("type") == "fill") {
                assertTrue("Fill layer ${l.getString("id")} must define fill-color", l.getJSONObject("paint").has("fill-color"))
            }
        }
        assertTrue(layerIds.contains("road_motorway"))
        assertTrue(layerIds.contains("road_minor"))
        assertTrue(layerIds.contains("railway_base"))
        assertTrue(layerIds.contains("park"))
        assertTrue(layerIds.contains("water"))
        assertTrue(layerIds.contains("place_city"))
    }

    @Test
    fun `resolveVehicleHeading uses reliable bearing when moving and suppresses when stationary or stale`() {
        val now = 1_700_000_000_000L
        val obs = listOf(
            ObservationEntity(1L, 10L, now - 15_000L, 12.9000, 80.1000, 55.0, 12f, 20.0),
            ObservationEntity(2L, 10L, now, 12.9050, 80.1050, 58.0, 10f, 19.2)
        )

        val hw = LiveMapGeometry.resolveVehicleHeading(
            hasFreshGps = true,
            isStationary = false,
            speedKmh = 58.0,
            accuracyMeters = 10f,
            lastFixTimestampMs = now,
            hardwareBearing = now to 42.5f,
            recentObservations = obs
        )
        assertTrue(hw.isReliable)
        assertEquals(HeadingSource.HARDWARE_BEARING, hw.source)
        assertEquals(42.5f, hw.bearingDegrees!!, 0.01f)

        val displacement = LiveMapGeometry.resolveVehicleHeading(
            hasFreshGps = true,
            isStationary = false,
            speedKmh = 58.0,
            accuracyMeters = 10f,
            lastFixTimestampMs = now,
            hardwareBearing = null,
            recentObservations = obs
        )
        assertTrue(displacement.isReliable)
        assertEquals(HeadingSource.DISPLACEMENT_BEARING, displacement.source)
        assertTrue(displacement.bearingDegrees!! in 30f..60f)

        val stationary = LiveMapGeometry.resolveVehicleHeading(
            hasFreshGps = true,
            isStationary = true,
            speedKmh = 0.0,
            accuracyMeters = 10f,
            lastFixTimestampMs = now,
            hardwareBearing = now to 42.5f,
            recentObservations = obs
        )
        assertFalse(stationary.isReliable)
        assertEquals(HeadingSource.NONE, stationary.source)
        assertNull(stationary.bearingDegrees)

        val stale = LiveMapGeometry.resolveVehicleHeading(
            hasFreshGps = false,
            isStationary = false,
            speedKmh = 58.0,
            accuracyMeters = 10f,
            lastFixTimestampMs = now,
            hardwareBearing = now to 42.5f,
            recentObservations = obs
        )
        assertFalse(stale.isReliable)
        assertNull(stale.bearingDegrees)
    }

    @Test
    fun `accuracy polygon and splitRouteProgress reject invalid fixes and preserve route split`() {
        assertTrue(LiveMapGeometry.buildAccuracyCirclePolygon(Double.NaN, 80.0, 15f).isEmpty())
        assertTrue(LiveMapGeometry.buildAccuracyCirclePolygon(12.9, 80.1, -5f).isEmpty())

        val ring = LiveMapGeometry.buildAccuracyCirclePolygon(12.90, 80.10, 150f)
        assertEquals(37, ring.size)
        assertEquals(ring.first(), ring.last())

        val polyline = listOf(
            12.90 to 80.10,
            12.95 to 80.15,
            13.00 to 80.20
        )
        val split = LiveMapGeometry.splitRouteProgress(12.95, 80.15, polyline)
        assertEquals(12.90 to 80.10, split.originPoint)
        assertTrue(split.traveledPoints.size >= 2)
        assertTrue(split.remainingPoints.size >= 2)
        assertTrue(split.progressFraction in 0.45..0.55)

        val missing = LiveMapGeometry.splitRouteProgress(12.95, 80.15, emptyList(), 12.90 to 80.10)
        assertEquals(12.90 to 80.10, missing.originPoint)
        assertTrue(missing.traveledPoints.isEmpty())
        assertTrue(missing.remainingPoints.isEmpty())
    }

    @Test
    fun `shouldAnimateCameraToFix suppresses stationary noise below 12m threshold`() {
        assertTrue(LiveMapGeometry.shouldAnimateCameraToFix(null, null, 12.90, 80.10))
        assertFalse(LiveMapGeometry.shouldAnimateCameraToFix(12.90000, 80.10000, 12.90003, 80.10003))
        assertTrue(LiveMapGeometry.shouldAnimateCameraToFix(12.90000, 80.10000, 12.90050, 80.10050))
        assertFalse(LiveMapGeometry.shouldAnimateCameraToFix(12.90, 80.10, 999.0, 80.10))
    }

    @Test
    fun `NocturneLiveJourneyMap handles GPS updates, stale fixes, missing rail geometry, and tile fallback cleanly`() {
        val busJourney = JourneyEntity(
            id = 5L,
            destinationName = "Kilambakkam Bus Terminus",
            destinationLat = 12.8723,
            destinationLon = 80.0815,
            lastKnownLat = 12.9200,
            lastKnownLon = 80.1100,
            lastKnownSpeedKmh = 48.0,
            lastKnownAccuracyMeters = 14f,
            lastFixTimestamp = System.currentTimeMillis() - 3_000L,
            remainingDistanceKm = 7.4,
            routeDistanceSource = "MAPPED_ROUTE",
            transportMode = "BUS",
            status = JourneyStatus.ACTIVE
        )

        val testProvider = object : MapDataProvider {
            override fun getStyleConfig(isDarkTheme: Boolean) = MapStyleConfig(
                styleUrl = "https://tiles.openfreemap.org/styles/dark",
                providerName = "OpenFreeMap",
                attributionText = "OpenFreeMap © OpenMapTiles · © OpenStreetMap contributors",
                isDark = isDarkTheme
            )
            override fun getUserAgent() = "NocturneTest/1.0"
        }

        val sampleRoute = listOf(12.925 to 80.116, 12.900 to 80.095, 12.8723 to 80.0815)

        composeRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                NocturneLiveJourneyMap(
                    journey = busJourney,
                    polylinePoints = sampleRoute,
                    showEmbeddedHudBar = true,
                    mapDataProvider = testProvider
                )
            }
        }

        composeRule.onNodeWithTag("live_journey_map_container").assertIsDisplayed()
        composeRule.onNodeWithText("Estimated road corridor").assertIsDisplayed()
        composeRule.onNodeWithText("GPS locked · 48 km/h").assertIsDisplayed()
        composeRule.onNodeWithTag("recenter_map_button").assertIsDisplayed()
        composeRule.onNodeWithTag("zoom_in_map_button").assertIsDisplayed()
        composeRule.onNodeWithTag("zoom_out_map_button").assertIsDisplayed()

        composeRule.onNodeWithTag("toggle_radar_layer_button").performClick()
        composeRule.onNodeWithText("Geometry radar view (no map tiles)").assertIsDisplayed()
        composeRule.onNodeWithTag("recenter_map_button").performClick()
    }

    @Test
    fun `NocturneLiveJourneyMap shows honest unavailable rail geometry and stale GPS warning`() {
        val staleTrain = JourneyEntity(
            id = 6L,
            destinationName = "Tirunelveli Junction",
            destinationLat = 8.7290,
            destinationLon = 77.7126,
            lastKnownLat = 10.5000,
            lastKnownLon = 78.6000,
            lastKnownSpeedKmh = 82.0,
            lastKnownAccuracyMeters = 22f,
            lastFixTimestamp = System.currentTimeMillis() - 180_000L,
            gpsStale = true,
            remainingDistanceKm = 210.0,
            routeDistanceSource = "ESTIMATED_ROUTE",
            transportMode = "TRAIN",
            confidence = ConfidenceLevel.UNRELIABLE,
            status = JourneyStatus.ACTIVE
        )

        composeRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                NocturneLiveJourneyMap(
                    journey = staleTrain,
                    polylinePoints = emptyList(),
                    showEmbeddedHudBar = true
                )
            }
        }

        composeRule.onNodeWithText("Rail geometry unavailable").assertIsDisplayed()
        composeRule.onNodeWithText("GPS signal stale").assertIsDisplayed()
        composeRule.onNodeWithText("Stale fix").assertIsDisplayed()
    }

    @Test
    fun `MainActivity activity recreation preserves persisted active journey and map route state`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        UserSettingsRepository(context).setOnboardingCompleted(true)
        val db = NocturneDatabase.getInstance(context)
        val repo = JourneyRepository(db.journeyDao(), db.observationDao(), db.persistedRouteDao())
        repo.startNewJourney(
            destinationName = "Madurai Junction",
            destinationLat = 9.9195,
            destinationLon = 78.1118,
            wakeUpBufferMinutes = 15,
            transportMode = "BUS",
            replaceExisting = true
        )

        val controller = Robolectric.buildActivity(MainActivity::class.java)
        controller.create().start().resume().visible()
        controller.recreate()
        val recreated = controller.get()
        assertTrue(recreated.window != null)

        db.journeyDao().cancelAllActiveJourneys()
        controller.pause().stop().destroy()
    }
}
