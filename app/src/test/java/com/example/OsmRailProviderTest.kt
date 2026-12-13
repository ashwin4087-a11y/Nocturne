package com.example

import com.example.data.model.DistanceSource
import com.example.data.model.RouteSearchState
import com.example.data.model.TransitMode
import com.example.data.remote.rail.OverpassElementDto
import com.example.data.remote.rail.OverpassLatLonDto
import com.example.data.remote.rail.OverpassMemberDto
import com.example.data.remote.rail.OverpassRailApiClient
import com.example.data.remote.rail.OverpassRailApiService
import com.example.data.remote.rail.OverpassResponseDto
import com.example.data.repository.RoutingRepository
import com.example.routing.OsmRailProvider
import com.example.routing.RoadRoutingProvider
import com.example.routing.VerifiedRoadRoute
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class OsmRailProviderTest {

    private class FakeOverpassRailApiService(
        private val handler: (query: String) -> Response<OverpassResponseDto>
    ) : OverpassRailApiService {
        var calls = 0
        var lastQuery: String? = null

        override suspend fun queryRailRelations(
            userAgent: String,
            overpassQuery: String
        ): Response<OverpassResponseDto> {
            calls++
            lastQuery = overpassQuery
            return handler(overpassQuery)
        }
    }

    @Test
    fun `stitches valid OSM train relation track ways while ignoring platforms and caches result`() = runTest {
        var fakeTime = 50_000L
        val fakeApi = FakeOverpassRailApiService {
            Response.success(
                OverpassResponseDto(
                    elements = listOf(
                        OverpassElementDto(
                            type = "relation",
                            id = 55123L,
                            tags = mapOf("route" to "train", "name" to "Southern Express Line"),
                            members = listOf(
                                // Platform member should be ignored
                                OverpassMemberDto(
                                    type = "way",
                                    role = "platform",
                                    geometry = listOf(
                                        OverpassLatLonDto(13.0830, 80.2710),
                                        OverpassLatLonDto(13.0831, 80.2711)
                                    )
                                ),
                                // First track segment (origin -> mid)
                                OverpassMemberDto(
                                    type = "way",
                                    role = "",
                                    geometry = listOf(
                                        OverpassLatLonDto(13.0827, 80.2707),
                                        OverpassLatLonDto(12.5000, 79.8000)
                                    )
                                ),
                                // Second track segment reversed in OSM relation (dest -> mid)
                                OverpassMemberDto(
                                    type = "way",
                                    role = "backward",
                                    geometry = listOf(
                                        OverpassLatLonDto(11.9400, 79.4800),
                                        OverpassLatLonDto(12.5000, 79.8000)
                                    )
                                )
                            )
                        )
                    )
                )
            )
        }

        val provider = OsmRailProvider(
            apiService = fakeApi,
            minIntervalMs = 2000L,
            clockMs = { fakeTime }
        )

        val result = provider.getRailCorridor(13.0827, 80.2707, 11.9400, 79.4800)
        assertTrue(result.isSuccess)
        val corridor = result.getOrThrow()
        assertNotNull(corridor)
        assertTrue(corridor!!.summary.contains("Southern Express Line"))
        assertEquals(3, corridor.polylinePoints.size)
        assertEquals(13.0827, corridor.polylinePoints.first().first, 0.0001)
        assertEquals(11.9400, corridor.polylinePoints.last().first, 0.0001)
        assertTrue(corridor.distanceKm > 140.0)
        assertTrue(fakeApi.lastQuery?.contains("""relation["route"="train"]""") == true)

        // Second call hits cache
        fakeTime += 5_000L
        val cached = provider.getRailCorridor(13.0827, 80.2707, 11.9400, 79.4800)
        assertTrue(cached.isSuccess)
        assertEquals(1, fakeApi.calls)
    }

    @Test
    fun `returns null instead of fabricating geometry when track fragments are disconnected`() = runTest {
        val disconnectedApi = FakeOverpassRailApiService {
            Response.success(
                OverpassResponseDto(
                    elements = listOf(
                        OverpassElementDto(
                            type = "relation",
                            id = 999L,
                            tags = mapOf("route" to "train", "name" to "Broken Corridor"),
                            members = listOf(
                                OverpassMemberDto(
                                    type = "way",
                                    role = "",
                                    geometry = listOf(
                                        OverpassLatLonDto(13.0827, 80.2707),
                                        OverpassLatLonDto(13.0000, 80.2000)
                                    )
                                ),
                                // 50+ km unmapped gap! Must be rejected.
                                OverpassMemberDto(
                                    type = "way",
                                    role = "",
                                    geometry = listOf(
                                        OverpassLatLonDto(12.2000, 79.6000),
                                        OverpassLatLonDto(11.9400, 79.4800)
                                    )
                                )
                            )
                        )
                    )
                )
            )
        }

        val provider = OsmRailProvider(apiService = disconnectedApi, minIntervalMs = 0L)
        val result = provider.getRailCorridor(13.0827, 80.2707, 11.9400, 79.4800)
        assertTrue(result.isSuccess)
        assertNull("Disconnected rail fragments must yield null (UNAVAILABLE_GEOMETRY)", result.getOrThrow())
    }

    @Test
    fun `handles empty elements, timeouts, HTTP 429, and offline failures without road fallback`() = runTest {
        val emptyProvider = OsmRailProvider(
            apiService = FakeOverpassRailApiService { Response.success(OverpassResponseDto(elements = emptyList())) },
            minIntervalMs = 0L
        )
        val emptyRes = emptyProvider.getRailCorridor(13.0827, 80.2707, 11.9400, 79.4800)
        assertTrue(emptyRes.isSuccess)
        assertNull(emptyRes.getOrThrow())

        val timeoutProvider = OsmRailProvider(
            apiService = FakeOverpassRailApiService { throw SocketTimeoutException("Timeout") },
            minIntervalMs = 0L
        )
        assertTrue(timeoutProvider.getRailCorridor(13.0827, 80.2707, 11.9400, 79.4800).isFailure)

        val offlineProvider = OsmRailProvider(
            apiService = FakeOverpassRailApiService { throw UnknownHostException("Offline") },
            minIntervalMs = 0L
        )
        assertTrue(offlineProvider.getRailCorridor(13.0827, 80.2707, 11.9400, 79.4800).isFailure)

        val rateLimitProvider = OsmRailProvider(
            apiService = FakeOverpassRailApiService {
                Response.error(429, "Too Many Requests".toResponseBody("text/plain".toMediaType()))
            },
            minIntervalMs = 0L
        )
        assertTrue(rateLimitProvider.getRailCorridor(13.0827, 80.2707, 11.9400, 79.4800).isFailure)
    }

    @Test
    fun `RoutingRepository never substitutes OSRM road geometry into RAIL_CORRIDOR when rail data is unavailable`() = runTest {
        val workingRoadProvider = object : RoadRoutingProvider {
            override suspend fun getRoadRoute(
                originLat: Double,
                originLon: Double,
                destLat: Double,
                destLon: Double
            ): Result<VerifiedRoadRoute?> {
                return Result.success(
                    VerifiedRoadRoute(
                        distanceKm = 180.0,
                        durationMinutes = 190,
                        polylinePoints = listOf(Pair(originLat, originLon), Pair(12.5, 79.9), Pair(destLat, destLon)),
                        summary = "Estimated Road Corridor via NH32",
                        providerAttribution = "OSRM"
                    )
                )
            }
        }
        val unavailableRailProvider = OsmRailProvider(
            apiService = FakeOverpassRailApiService { Response.success(OverpassResponseDto(elements = emptyList())) },
            minIntervalMs = 0L
        )

        val repo = RoutingRepository(
            roadRoutingProvider = workingRoadProvider,
            railDataProvider = unavailableRailProvider
        )
        val states = repo.getRouteOptions(13.0827, 80.2707, 11.9400, 79.4800, "Villupuram").toList()
        val success = states.filterIsInstance<RouteSearchState.Success>().last()

        val busRoute = success.routes.first { it.mode == TransitMode.HIGHWAY_BUS }
        assertEquals(DistanceSource.MAPPED_ROUTE, busRoute.distanceSource)
        assertEquals(3, busRoute.polylinePoints.size)

        val railRoute = success.routes.first { it.mode == TransitMode.RAIL_CORRIDOR }
        assertEquals(DistanceSource.ESTIMATED_ROUTE, railRoute.distanceSource)
        assertTrue("Rail route must NOT copy road polyline", railRoute.polylinePoints.isEmpty())
        assertTrue(railRoute.warningNotice?.contains("UNAVAILABLE_GEOMETRY") == true)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `OverpassRailApiClient rejects cleartext HTTP endpoint`() {
        OverpassRailApiClient.create("http://overpass.example.org/")
    }
}
