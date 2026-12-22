package com.example

import com.example.data.remote.geocoding.NominatimAddressDto
import com.example.data.remote.geocoding.NominatimApiService
import com.example.data.remote.geocoding.NominatimPlaceDto
import com.example.data.remote.geocoding.NominatimReverseDto
import com.example.routing.NominatimGeocodingProvider
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.net.UnknownHostException

class NominatimGeocodingProviderTest {

    private class FakeNominatimApiService(
        private val handler: (userAgent: String, query: String) -> Response<List<NominatimPlaceDto>>
    ) : NominatimApiService {
        val capturedUserAgents = mutableListOf<String>()
        var callCount = 0

        override suspend fun searchPlaces(
            userAgent: String,
            query: String,
            format: String,
            addressDetails: Int,
            limit: Int
        ): Response<List<NominatimPlaceDto>> {
            callCount++
            capturedUserAgents.add(userAgent)
            return handler(userAgent, query)
        }

        override suspend fun reverseGeocode(
            userAgent: String,
            lat: Double,
            lon: Double,
            format: String,
            addressDetails: Int,
            zoom: Int
        ): Response<NominatimReverseDto> = Response.success(NominatimReverseDto())
    }

    @Test
    fun `enforces at most 1 request per second and sends identifiable User-Agent`() = runTest {
        var fakeTimeMs = 10_000L
        val recordedSleeps = mutableListOf<Long>()

        val fakeApi = FakeNominatimApiService { _, query ->
            Response.success(
                listOf(
                    NominatimPlaceDto(
                        placeId = 101L,
                        displayName = "$query Junction, Tamil Nadu, India",
                        name = "$query Junction",
                        lat = "9.9195",
                        lon = "78.1118",
                        category = "railway",
                        type = "station",
                        address = NominatimAddressDto(city = query, state = "Tamil Nadu", country = "India")
                    )
                )
            )
        }

        val provider = NominatimGeocodingProvider(
            apiService = fakeApi,
            userAgent = "NocturneTestAgent/1.0",
            minIntervalMs = 1050L,
            clockMs = { fakeTimeMs },
            sleeper = { delayMs ->
                recordedSleeps.add(delayMs)
                fakeTimeMs += delayMs
            }
        )

        val first = provider.search("Madurai")
        assertTrue(first.isSuccess)
        assertEquals(0, recordedSleeps.size)

        // Second call only 200ms later must sleep 850ms to satisfy >= 1050ms spacing
        fakeTimeMs += 200L
        val second = provider.search("Trichy")
        assertTrue(second.isSuccess)
        assertEquals(listOf(850L), recordedSleeps)
        assertEquals(listOf("NocturneTestAgent/1.0", "NocturneTestAgent/1.0"), fakeApi.capturedUserAgents)
    }

    @Test
    fun `filters invalid coordinates and maps valid OSM places cleanly`() = runTest {
        val fakeApi = FakeNominatimApiService { _, _ ->
            Response.success(
                listOf(
                    NominatimPlaceDto(1L, "Valid Bus Stand, Pune, India", "Swargate Bus Stand", "18.5018", "73.8636", "amenity", "bus_station"),
                    NominatimPlaceDto(2L, "Corrupt Place", "Invalid Lat", "99.5", "73.0", "place", "city"),
                    NominatimPlaceDto(3L, "Non-Numeric", "NaN Place", "abc", "73.0", "place", "city")
                )
            )
        }

        val provider = NominatimGeocodingProvider(apiService = fakeApi, minIntervalMs = 0L)
        val result = provider.search("Swargate")

        assertTrue(result.isSuccess)
        val items = result.getOrThrow()
        assertEquals(1, items.size)
        assertEquals("Swargate Bus Stand", items[0].name)
        assertEquals(18.5018, items[0].lat, 0.0001)
        assertEquals(73.8636, items[0].lon, 0.0001)
        assertTrue(items[0].category.contains("OSM"))
    }

    @Test
    fun `surfaces HTTP 429 and offline UnknownHostException clearly`() = runTest {
        val rateLimitedApi = FakeNominatimApiService { _, _ ->
            Response.error(429, "Too Many Requests".toResponseBody("text/plain".toMediaType()))
        }
        val rateLimitedProvider = NominatimGeocodingProvider(apiService = rateLimitedApi, minIntervalMs = 0L)
        val rateResult = rateLimitedProvider.search("Salem")
        assertTrue(rateResult.isFailure)
        assertTrue(rateResult.exceptionOrNull()?.message?.contains("429") == true)

        val offlineApi = FakeNominatimApiService { _, _ ->
            throw UnknownHostException("Unable to resolve host")
        }
        val offlineProvider = NominatimGeocodingProvider(apiService = offlineApi, minIntervalMs = 0L)
        val offlineResult = offlineProvider.search("Salem")
        assertTrue(offlineResult.isFailure)
        assertTrue(offlineResult.exceptionOrNull()?.message?.contains("Offline", ignoreCase = true) == true)
    }
}
