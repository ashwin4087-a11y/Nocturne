package com.example.routing

import com.example.data.model.DestinationSuggestion
import com.example.data.remote.geocoding.NominatimApiClient
import com.example.data.remote.geocoding.NominatimApiService
import com.example.data.remote.geocoding.NominatimPlaceDto
import com.example.engine.GeoMath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * OpenStreetMap Nominatim GeocodingProvider.
 *
 * Strictly enforces public Nominatim usage policies:
 * - Identifiable application User-Agent header
 * - At most 1 request per second (enforced via Mutex + monotonic spacing)
 * - No keystroke-by-keystroke autocomplete (callers must submit or debounce locally)
 * - Public instance has no SLA; errors degrade cleanly to cached/manual options.
 */
class NominatimGeocodingProvider(
    private val apiService: NominatimApiService = NominatimApiClient.create(),
    private val userAgent: String = DEFAULT_USER_AGENT,
    private val minIntervalMs: Long = MIN_REQUEST_INTERVAL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) }
) : GeocodingProvider {

    companion object {
        const val DEFAULT_USER_AGENT = "NocturneTransitCompanion/1.0 (Android; zero-paid-api; https://github.com/nocturne)"
        const val MIN_REQUEST_INTERVAL_MS = 1_050L
    }

    private val rateLimitMutex = Mutex()
    private var lastRequestAtMs: Long = 0L

    override suspend fun search(query: String, limit: Int): Result<List<DestinationSuggestion>> {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            return Result.success(emptyList())
        }

        val response = try {
            rateLimitMutex.withLock {
                val now = clockMs()
                if (lastRequestAtMs > 0L) {
                    val elapsed = now - lastRequestAtMs
                    if (elapsed < minIntervalMs) {
                        sleeper(minIntervalMs - elapsed)
                    }
                }
                lastRequestAtMs = clockMs()
                apiService.searchPlaces(
                    userAgent = userAgent,
                    query = trimmed,
                    limit = limit.coerceIn(1, 10)
                )
            }
        } catch (e: UnknownHostException) {
            return Result.failure(IOException("Offline: unable to reach OpenStreetMap Nominatim. Use cached hubs or manual coordinates.", e))
        } catch (e: SocketTimeoutException) {
            return Result.failure(IOException("Geocoding request timed out. Try again or enter coordinates manually.", e))
        } catch (e: IOException) {
            return Result.failure(IOException("Network unavailable while searching OpenStreetMap Nominatim.", e))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return Result.failure(IllegalStateException("Place search failed unexpectedly.", e))
        }

        if (!response.isSuccessful) {
            val message = when (response.code()) {
                429 -> "Nominatim rate limit reached (HTTP 429). Please wait a few seconds before searching again."
                403 -> "Nominatim access rejected (HTTP 403). Check application User-Agent policy."
                in 500..599 -> "Nominatim service temporarily unavailable (HTTP ${response.code()}). Use cached results or manual coordinates."
                else -> "Place search failed (HTTP ${response.code()})."
            }
            return Result.failure(IllegalStateException(message))
        }

        val body = response.body().orEmpty()
        val mapped = body.mapNotNull { mapDtoToSuggestion(it) }
        return Result.success(mapped)
    }

    private fun mapDtoToSuggestion(dto: NominatimPlaceDto): DestinationSuggestion? {
        val lat = dto.lat.toDoubleOrNull() ?: return null
        val lon = dto.lon.toDoubleOrNull() ?: return null
        if (!GeoMath.isValidCoordinate(lat, lon)) return null

        val primaryName = dto.name?.takeIf { it.isNotBlank() }
            ?: dto.displayName.substringBefore(",").trim().takeIf { it.isNotBlank() }
            ?: return null

        val localityParts = listOfNotNull(
            dto.address?.city ?: dto.address?.town ?: dto.address?.village,
            dto.address?.state,
            dto.address?.country
        ).distinct()

        val locality = if (localityParts.isNotEmpty()) {
            localityParts.joinToString(", ")
        } else {
            dto.displayName.substringAfter(",", "").trim().ifBlank { "OpenStreetMap" }
        }

        val categoryLabel = formatCategory(dto.category, dto.type)

        return DestinationSuggestion(
            id = "nominatim_${dto.placeId}",
            name = primaryName,
            locality = locality,
            lat = lat,
            lon = lon,
            category = categoryLabel,
            isLocalPreset = false
        )
    }

    private fun formatCategory(category: String?, type: String?): String {
        val rawType = type?.replace("_", " ")?.trim().orEmpty()
        val rawCat = category?.replace("_", " ")?.trim().orEmpty()
        val combined = when {
            rawType.isNotBlank() -> rawType.replaceFirstChar { it.uppercase() }
            rawCat.isNotBlank() -> rawCat.replaceFirstChar { it.uppercase() }
            else -> "Place"
        }
        return "$combined (OSM)"
    }
}
