package com.example

import com.example.data.remote.road.OsrmApiClient
import com.example.data.remote.road.OsrmApiService
import com.example.data.remote.road.OsrmGeometryDto
import com.example.data.remote.road.OsrmLegDto
import com.example.data.remote.road.OsrmRouteDto
import com.example.data.remote.road.OsrmRouteResponse
import com.example.routing.OsrmRoadRoutingProvider
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class OsrmRoadRoutingProviderTest {

    private class FakeOsrmApiService(
        private val handler: (userAgent: String, coordinates: String) -> Response<OsrmRouteResponse>
    ) : OsrmApiService {
        var calls = 0
        var lastCoordinates: String? = null
        var lastUserAgent: String? = null

        override suspend fun getDrivingRoute(
            userAgent: String,
            coordinates: String,
            overview: String,
            geometries: String,
            alternatives: Boolean
        ): Response<OsrmRouteResponse> {
            calls++
            lastUserAgent = userAgent
            lastCoordinates = coordinates
            return handler(userAgent, coordinates)
        }
    }

    @Test
    fun `requests lon-lat order, converts GeoJSON coordinates, labels estimated road route, and caches`() = runTest {
        var fakeTime = 100_000L
        val fakeApi = FakeOsrmApiService { _, _ ->
            Response.success(
                OsrmRouteResponse(
                    code = "Ok",
                    routes = listOf(
                        OsrmRouteDto(
                            distanceMeters = 620_400.0,
                            durationSeconds = 32_400.0,
                            geometry = OsrmGeometryDto(
                                type = "LineString",
                                coordinates = listOf(
                                    listOf(80.2707, 13.0827),
                                    listOf(79.4800, 11.9400),
                                    listOf(77.7126, 8.7290)
                                )
                            ),
                            legs = listOf(OsrmLegDto(summary = "NH44, NH38"))
                        )
                    )
                )
            )
        }

        val provider = OsrmRoadRoutingProvider(
            apiService = fakeApi,
            minIntervalMs = 1050L,
            clockMs = { fakeTime }
        )

        val res = provider.getRoadRoute(13.0827, 80.2707, 8.7290, 77.7126)
        assertTrue(res.isSuccess)
        val route = res.getOrThrow()
        assertNotNull(route)
        assertEquals(620.4, route!!.distanceKm, 0.01)
        assertEquals(540, route.durationMinutes)
        assertEquals(3, route.polylinePoints.size)
        // Verify (lat, lon) order after converting OSRM [lon, lat]
        assertEquals(13.0827, route.polylinePoints[0].first, 0.0001)
        assertEquals(80.2707, route.polylinePoints[0].second, 0.0001)
        assertEquals("80.270700,13.082700;77.712600,8.729000", fakeApi.lastCoordinates)
        assertTrue(route.summary.contains("Estimated"))
        assertTrue(route.providerAttribution.contains("Estimated road route"))
        assertTrue(fakeApi.lastUserAgent?.contains("Nocturne") == true)

        // Second lookup within TTL hits memory cache without another API call
        fakeTime += 5_000L
        val cached = provider.getRoadRoute(13.0827, 80.2707, 8.7290, 77.7126)
        assertTrue(cached.isSuccess)
        assertEquals(1, fakeApi.calls)
    }

    @Test
    fun `handles timeouts, HTTP 429 rate limits, offline errors, and malformed responses without fabricating geometry`() = runTest {
        val timeoutProvider = OsrmRoadRoutingProvider(
            apiService = FakeOsrmApiService { _, _ -> throw SocketTimeoutException("Timeout") },
            minIntervalMs = 0L
        )
        assertTrue(timeoutProvider.getRoadRoute(10.0, 78.0, 11.0, 79.0).isFailure)

        val offlineProvider = OsrmRoadRoutingProvider(
            apiService = FakeOsrmApiService { _, _ -> throw UnknownHostException("Offline") },
            minIntervalMs = 0L
        )
        assertTrue(offlineProvider.getRoadRoute(10.0, 78.0, 11.0, 79.0).isFailure)

        val rateLimitProvider = OsrmRoadRoutingProvider(
            apiService = FakeOsrmApiService { _, _ ->
                Response.error(429, "Rate limited".toResponseBody("text/plain".toMediaType()))
            },
            minIntervalMs = 0L
        )
        val rateRes = rateLimitProvider.getRoadRoute(10.0, 78.0, 11.0, 79.0)
        assertTrue(rateRes.isFailure)
        assertTrue(rateRes.exceptionOrNull()?.message?.contains("429") == true)

        val malformedJsonProvider = OsrmRoadRoutingProvider(
            apiService = FakeOsrmApiService { _, _ -> throw JsonDataException("Bad JSON") },
            minIntervalMs = 0L
        )
        assertTrue(malformedJsonProvider.getRoadRoute(10.0, 78.0, 11.0, 79.0).isFailure)

        val shortGeometryProvider = OsrmRoadRoutingProvider(
            apiService = FakeOsrmApiService { _, _ ->
                Response.success(
                    OsrmRouteResponse(
                        code = "Ok",
                        routes = listOf(
                            OsrmRouteDto(
                                distanceMeters = 10_000.0,
                                durationSeconds = 600.0,
                                geometry = OsrmGeometryDto(
                                    type = "LineString",
                                    coordinates = listOf(listOf(78.0, 10.0)) // Only 1 point
                                )
                            )
                        )
                    )
                )
            },
            minIntervalMs = 0L
        )
        assertTrue(shortGeometryProvider.getRoadRoute(10.0, 78.0, 11.0, 79.0).isFailure)

        val noRouteProvider = OsrmRoadRoutingProvider(
            apiService = FakeOsrmApiService { _, _ ->
                Response.success(OsrmRouteResponse(code = "NoRoute", message = "Impossible route"))
            },
            minIntervalMs = 0L
        )
        assertTrue(noRouteProvider.getRoadRoute(10.0, 78.0, 11.0, 79.0).isFailure)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `OsrmApiClient rejects cleartext HTTP endpoint`() {
        OsrmApiClient.create("http://router.example.org/")
    }
}
