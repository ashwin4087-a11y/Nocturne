package com.example.routing

import com.example.data.model.DestinationSuggestion
import com.example.data.model.HumanReadableLocation
import com.example.data.model.LocationAddressStatus
import com.example.data.remote.geocoding.NominatimApiClient
import com.example.data.remote.geocoding.NominatimApiService
import com.example.data.remote.geocoding.NominatimPlaceDto
import com.example.data.remote.geocoding.NominatimReverseDto
import com.example.engine.GeoMath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * OpenStreetMap Nominatim GeocodingProvider & ReverseGeocodingProvider.
 *
 * Strictly enforces public Nominatim usage policies:
 * - Identifiable application User-Agent header
 * - At most 1 request per second (shared Mutex + monotonic spacing across forward & reverse lookups)
 * - No keystroke-by-keystroke autocomplete (callers must submit or debounce locally)
 * - Public instance has no SLA; errors degrade cleanly to cached/manual options.
 */
class NominatimGeocodingProvider(
    private val apiService: NominatimApiService = NominatimApiClient.create(),
    private val userAgent: String = DEFAULT_USER_AGENT,
    private val minIntervalMs: Long = MIN_REQUEST_INTERVAL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) }
) : GeocodingProvider, ReverseGeocodingProvider {

    companion object {
        const val DEFAULT_USER_AGENT = "NocturneTransitCompanion/1.0 (Android; zero-paid-api; https://github.com/nocturne)"
        const val MIN_REQUEST_INTERVAL_MS = 1_050L

        /**
         * Formats a Nominatim reverse-geocode payload into concise Rapido/Uber-style Primary + Secondary labels,
         * handling missing address fields and deduplicating repeated locality parts cleanly.
         */
        fun formatHumanReadableAddress(
            dto: NominatimReverseDto,
            requestLat: Double,
            requestLon: Double,
            resolvedAtMs: Long
        ): HumanReadableLocation? {
            val addr = dto.address
            val rawParts = dto.displayName
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() }
                .orEmpty()

            val roadLabel = listOfNotNull(
                addr?.road?.trim(),
                addr?.pedestrian?.trim()
            ).firstOrNull { it.isNotBlank() }

            val neighborhoodLabel = listOfNotNull(
                addr?.neighbourhood?.trim(),
                addr?.quarter?.trim(),
                addr?.suburb?.trim(),
                addr?.hamlet?.trim()
            ).firstOrNull { it.isNotBlank() }

            val cityLabel = listOfNotNull(
                addr?.city?.trim(),
                addr?.town?.trim(),
                addr?.village?.trim(),
                addr?.cityDistrict?.trim(),
                addr?.county?.trim()
            ).firstOrNull { it.isNotBlank() }

            val stateLabel = addr?.state?.trim()?.takeIf { it.isNotBlank() }
            val postcodeLabel = addr?.postcode?.trim()?.takeIf { it.isNotBlank() }

            val placeName = dto.name?.trim()?.takeIf { it.isNotBlank() }

            val primary = when {
                placeName != null && neighborhoodLabel != null && !placeName.equals(neighborhoodLabel, ignoreCase = true) ->
                    placeName
                neighborhoodLabel != null -> neighborhoodLabel
                placeName != null -> placeName
                roadLabel != null -> roadLabel
                cityLabel != null -> cityLabel
                rawParts.isNotEmpty() -> rawParts.first()
                else -> return null
            }

            val secondaryCandidates = buildList {
                if (!roadLabel.isNullOrBlank() && !roadLabel.equals(primary, ignoreCase = true)) {
                    add(if (primary == placeName && neighborhoodLabel != null) roadLabel else "Near $roadLabel")
                }
                if (!addr?.suburb.isNullOrBlank() && !addr!!.suburb!!.trim().equals(primary, ignoreCase = true)) {
                    add(addr.suburb!!.trim())
                }
                if (!cityLabel.isNullOrBlank() && !cityLabel.equals(primary, ignoreCase = true)) {
                    add(cityLabel)
                }
                if (!stateLabel.isNullOrBlank() && !stateLabel.equals(primary, ignoreCase = true)) {
                    add(stateLabel)
                }
                if (!postcodeLabel.isNullOrBlank() && size < 3) {
                    add(postcodeLabel)
                }
                if (isEmpty() && rawParts.size > 1) {
                    rawParts.drop(1).take(3).forEach { add(it) }
                }
            }

            val dedupedSecondary = mutableListOf<String>()
            val seenLower = mutableSetOf(primary.lowercase())
            for (candidate in secondaryCandidates) {
                val cleaned = candidate.trim()
                val core = cleaned.removePrefix("Near ").trim().lowercase()
                if (cleaned.isNotBlank() && seenLower.add(core)) {
                    dedupedSecondary.add(cleaned)
                }
                if (dedupedSecondary.size >= 3) break
            }

            return HumanReadableLocation(
                primaryLabel = primary,
                secondaryLabel = dedupedSecondary.joinToString(", "),
                latitude = requestLat,
                longitude = requestLon,
                resolvedAtMs = resolvedAtMs,
                status = LocationAddressStatus.LIVE_RESOLVED
            )
        }
    }

    private val rateLimitMutex = Mutex()
    private var lastRequestAtMs: Long = 0L

    private suspend fun <T> executeRateLimited(block: suspend () -> T): T {
        return rateLimitMutex.withLock {
            val now = clockMs()
            if (lastRequestAtMs > 0L) {
                val elapsed = now - lastRequestAtMs
                if (elapsed < minIntervalMs) {
                    sleeper(minIntervalMs - elapsed)
                }
            }
            lastRequestAtMs = clockMs()
            block()
        }
    }

    override suspend fun search(query: String, limit: Int): Result<List<DestinationSuggestion>> {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            return Result.success(emptyList())
        }

        val response = try {
            executeRateLimited {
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

    override suspend fun reverseGeocode(lat: Double, lon: Double): Result<HumanReadableLocation?> {
        if (!GeoMath.isValidCoordinate(lat, lon)) {
            return Result.failure(IllegalArgumentException("Invalid GPS coordinates for address lookup."))
        }

        val response = try {
            executeRateLimited {
                apiService.reverseGeocode(
                    userAgent = userAgent,
                    lat = lat,
                    lon = lon
                )
            }
        } catch (e: UnknownHostException) {
            return Result.failure(IOException("Offline: unable to resolve current street address.", e))
        } catch (e: SocketTimeoutException) {
            return Result.failure(IOException("Address lookup timed out.", e))
        } catch (e: IOException) {
            return Result.failure(IOException("Network unavailable during address lookup.", e))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return Result.failure(IllegalStateException("Address lookup failed unexpectedly.", e))
        }

        if (!response.isSuccessful) {
            val message = when (response.code()) {
                429 -> "Nominatim rate limit reached (HTTP 429)."
                403 -> "Nominatim reverse lookup rejected (HTTP 403)."
                in 500..599 -> "Nominatim reverse service temporarily unavailable (HTTP ${response.code()})."
                else -> "Address lookup failed (HTTP ${response.code()})."
            }
            return Result.failure(IllegalStateException(message))
        }

        val body = response.body() ?: return Result.success(null)
        return Result.success(
            formatHumanReadableAddress(
                dto = body,
                requestLat = lat,
                requestLon = lon,
                resolvedAtMs = clockMs()
            )
        )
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
