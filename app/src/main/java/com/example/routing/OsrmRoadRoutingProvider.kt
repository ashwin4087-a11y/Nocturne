package com.example.routing

import com.example.data.remote.road.OsrmApiClient
import com.example.data.remote.road.OsrmApiService
import com.example.engine.GeoMath
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * OSRM RoadRoutingProvider.
 *
 * Designed around a replaceable endpoint (defaults to the public OSRM demo server for evaluation;
 * a self-hosted OSRM instance can be substituted via constructor/configuration without app rewrites).
 *
 * Important limitations:
 * - Public `router.project-osrm.org` is a demo server with no SLA and rate limits (~1 req/s).
 * - OSRM computes car/driving paths; returned geometry is an *estimated road corridor*,
 *   not a verified bus operator itinerary or scheduled stop sequence.
 * - Never substitutes straight-line geometry when routing fails.
 */
class OsrmRoadRoutingProvider(
    private val apiService: OsrmApiService = OsrmApiClient.create(),
    private val userAgent: String = DEFAULT_USER_AGENT,
    private val minIntervalMs: Long = MIN_REQUEST_INTERVAL_MS,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) }
) : RoadRoutingProvider {

    companion object {
        const val DEFAULT_USER_AGENT = "NocturneTransitCompanion/1.0 (Android; zero-paid-api)"
        const val MIN_REQUEST_INTERVAL_MS = 1_050L
        const val DEFAULT_CACHE_TTL_MS = 6L * 60 * 60 * 1000L
    }

    private data class CachedEntry(
        val timestampMs: Long,
        val route: VerifiedRoadRoute
    )

    private val rateLimitMutex = Mutex()
    private var lastRequestAtMs: Long = 0L
    private val memoryCache = ConcurrentHashMap<String, CachedEntry>()

    override suspend fun getRoadRoute(
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double
    ): Result<VerifiedRoadRoute?> {
        if (!GeoMath.isValidCoordinate(originLat, originLon) || !GeoMath.isValidCoordinate(destLat, destLon)) {
            return Result.failure(IllegalArgumentException("Invalid origin or destination coordinates"))
        }

        val cacheKey = String.format(
            Locale.US,
            "%.4f,%.4f->%.4f,%.4f",
            originLat,
            originLon,
            destLat,
            destLon
        )
        val now = clockMs()
        memoryCache[cacheKey]?.let { cached ->
            if ((now - cached.timestampMs) < cacheTtlMs) {
                return Result.success(cached.route)
            }
        }

        // OSRM requires longitude,latitude order
        val coordsPath = String.format(
            Locale.US,
            "%.6f,%.6f;%.6f,%.6f",
            originLon,
            originLat,
            destLon,
            destLat
        )

        val response = try {
            rateLimitMutex.withLock {
                val t = clockMs()
                if (lastRequestAtMs > 0L) {
                    val elapsed = t - lastRequestAtMs
                    if (elapsed < minIntervalMs) {
                        sleeper(minIntervalMs - elapsed)
                    }
                }
                lastRequestAtMs = clockMs()
                apiService.getDrivingRoute(
                    userAgent = userAgent,
                    coordinates = coordsPath
                )
            }
        } catch (e: UnknownHostException) {
            return Result.failure(IOException("Offline: OSRM road routing server unreachable.", e))
        } catch (e: SocketTimeoutException) {
            return Result.failure(IOException("OSRM road routing request timed out.", e))
        } catch (e: IOException) {
            return Result.failure(IOException("Network unavailable while querying OSRM road routing.", e))
        } catch (e: JsonDataException) {
            return Result.failure(IllegalStateException("Malformed OSRM route payload.", e))
        } catch (e: EOFException) {
            return Result.failure(IllegalStateException("Incomplete OSRM route response.", e))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return Result.failure(IllegalStateException("OSRM road routing failed unexpectedly.", e))
        }

        if (!response.isSuccessful) {
            val err = when (response.code()) {
                429 -> "OSRM rate limit reached (HTTP 429). Using local circuity estimate."
                in 500..599 -> "OSRM server error (HTTP ${response.code()}). Using local circuity estimate."
                else -> "OSRM routing rejected request (HTTP ${response.code()})."
            }
            return Result.failure(IllegalStateException(err))
        }

        val body = response.body()
            ?: return Result.failure(IllegalStateException("Empty OSRM response body."))

        if (!body.code.equals("Ok", ignoreCase = true)) {
            return Result.failure(
                IllegalStateException("OSRM returned status '${body.code ?: "Unknown"}': ${body.message ?: "No route"}")
            )
        }

        val routeDto = body.routes?.firstOrNull()
            ?: return Result.failure(IllegalStateException("OSRM returned no drivable route."))

        val distMeters = routeDto.distanceMeters ?: 0.0
        val durSeconds = routeDto.durationSeconds ?: 0.0
        val geometry = routeDto.geometry
        if (distMeters <= 0.0 || geometry == null || !geometry.type.equals("LineString", ignoreCase = true)) {
            return Result.failure(IllegalStateException("Malformed OSRM route distance or LineString geometry."))
        }

        val rawCoords = geometry.coordinates.orEmpty()
        val parsedPoints = rawCoords.mapNotNull { pair ->
            if (pair.size >= 2) {
                val lon = pair[0]
                val lat = pair[1]
                if (GeoMath.isValidCoordinate(lat, lon)) Pair(lat, lon) else null
            } else {
                null
            }
        }

        if (parsedPoints.size < 2 || parsedPoints.size < rawCoords.size / 2) {
            return Result.failure(IllegalStateException("OSRM route geometry lacked valid LineString points."))
        }

        val legSummary = routeDto.legs?.firstOrNull()?.summary?.takeIf { it.isNotBlank() }
        val summary = if (legSummary != null) {
            "Estimated Road Corridor via $legSummary"
        } else {
            "Estimated Road Corridor (OSRM Driving Network)"
        }

        val verified = VerifiedRoadRoute(
            distanceKm = distMeters / 1000.0,
            durationMinutes = (durSeconds / 60.0).roundToInt().coerceAtLeast(1),
            polylinePoints = parsedPoints,
            summary = summary,
            providerAttribution = "OSRM / OpenStreetMap (Estimated road route, not bus operator itinerary)"
        )

        memoryCache[cacheKey] = CachedEntry(clockMs(), verified)
        return Result.success(verified)
    }
}
