package com.example.routing

import com.example.data.remote.rail.OverpassElementDto
import com.example.data.remote.rail.OverpassRailApiClient
import com.example.data.remote.rail.OverpassRailApiService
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

/**
 * Verified OpenStreetMap Railway Data Provider backed by the Overpass API.
 *
 * Completely independent of road routing (OSRM). Queries only OSM `route=train` relations
 * intersecting both the origin and destination station vicinities, and performs strict
 * geometric continuity and endpoint validation before accepting a corridor.
 *
 * Known limitations of public railway data sources:
 * - Public Overpass infrastructure (`overpass-api.de`) is volunteer-operated with no SLA,
 *   strict concurrency/rate limits, and frequent HTTP 429/504 under load.
 * - OSM `route=train` relations are incomplete or split in many regions (especially regional
 *   branches and multi-leg long-distance services), and lack real-time track-block/platform
 *   switching data.
 * - When a continuous verified railway corridor cannot be established, this provider returns
 *   `null` so the caller uses `UNAVAILABLE_GEOMETRY` and disables cross-track deviation checks,
 *   never substituting road routing or straight-line geometry.
 */
class OsmRailProvider(
    private val apiService: OverpassRailApiService = OverpassRailApiClient.create(),
    private val userAgent: String = DEFAULT_USER_AGENT,
    private val minIntervalMs: Long = MIN_REQUEST_INTERVAL_MS,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) }
) : RailDataProvider {

    companion object {
        const val DEFAULT_USER_AGENT = "NocturneTransitCompanion/1.0 (Android; zero-paid-api)"
        const val MIN_REQUEST_INTERVAL_MS = 2_000L
        const val DEFAULT_CACHE_TTL_MS = 6L * 60 * 60 * 1000L

        private const val STATION_SEARCH_RADIUS_METERS = 3500
        private const val MAX_ENDPOINT_GAP_KM = 5.0
        private const val MAX_SEGMENT_STITCH_GAP_KM = 2.0
    }

    private sealed interface CacheState {
        data class Verified(val timestampMs: Long, val corridor: VerifiedRailCorridor) : CacheState
        data class Unavailable(val timestampMs: Long) : CacheState
    }

    private val rateLimitMutex = Mutex()
    private var lastRequestAtMs: Long = 0L
    private val memoryCache = ConcurrentHashMap<String, CacheState>()

    override suspend fun getRailCorridor(
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double
    ): Result<VerifiedRailCorridor?> {
        if (!GeoMath.isValidCoordinate(originLat, originLon) || !GeoMath.isValidCoordinate(destLat, destLon)) {
            return Result.failure(IllegalArgumentException("Invalid origin or destination coordinates"))
        }

        val straightLineKm = GeoMath.calculateDistanceKm(originLat, originLon, destLat, destLon)
        if (straightLineKm < 0.5) {
            return Result.success(null)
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
            when (cached) {
                is CacheState.Verified -> if ((now - cached.timestampMs) < cacheTtlMs) {
                    return Result.success(cached.corridor)
                }
                is CacheState.Unavailable -> if ((now - cached.timestampMs) < cacheTtlMs) {
                    return Result.success(null)
                }
            }
        }

        val query = buildTrainRelationQuery(originLat, originLon, destLat, destLon)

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
                apiService.queryRailRelations(userAgent = userAgent, overpassQuery = query)
            }
        } catch (e: UnknownHostException) {
            return Result.failure(IOException("Offline: OpenStreetMap Overpass rail service unreachable.", e))
        } catch (e: SocketTimeoutException) {
            return Result.failure(IOException("Overpass railway query timed out.", e))
        } catch (e: IOException) {
            return Result.failure(IOException("Network unavailable while querying railway corridor.", e))
        } catch (e: JsonDataException) {
            return Result.failure(IllegalStateException("Malformed Overpass railway payload.", e))
        } catch (e: EOFException) {
            return Result.failure(IllegalStateException("Incomplete Overpass railway response.", e))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return Result.failure(IllegalStateException("Railway geometry lookup failed unexpectedly.", e))
        }

        if (!response.isSuccessful) {
            val err = when (response.code()) {
                429 -> "Overpass rate limit reached (HTTP 429). Verified rail geometry unavailable."
                504 -> "Overpass query timed out on server (HTTP 504). Verified rail geometry unavailable."
                in 500..599 -> "Overpass server error (HTTP ${response.code()}). Verified rail geometry unavailable."
                else -> "Overpass query failed (HTTP ${response.code()})."
            }
            return Result.failure(IllegalStateException(err))
        }

        val body = response.body()
            ?: return Result.failure(IllegalStateException("Empty Overpass railway response."))

        val elements = body.elements.orEmpty()
        val verified = elements
            .asSequence()
            .filter { it.type == "relation" }
            .mapNotNull { extractVerifiedCorridor(it, originLat, originLon, destLat, destLon, straightLineKm) }
            .minByOrNull { it.distanceKm }

        if (verified != null) {
            memoryCache[cacheKey] = CacheState.Verified(clockMs(), verified)
        } else {
            memoryCache[cacheKey] = CacheState.Unavailable(clockMs())
        }
        return Result.success(verified)
    }

    internal fun buildTrainRelationQuery(
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double
    ): String {
        return String.format(
            Locale.US,
            """
            [out:json][timeout:15];
            relation["route"="train"](around:%d,%.6f,%.6f)->.originRels;
            relation["route"="train"](around:%d,%.6f,%.6f)->.destRels;
            rel.originRels.destRels;
            out geom 3;
            """.trimIndent(),
            STATION_SEARCH_RADIUS_METERS, originLat, originLon,
            STATION_SEARCH_RADIUS_METERS, destLat, destLon
        )
    }

    private fun extractVerifiedCorridor(
        relation: OverpassElementDto,
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double,
        straightLineKm: Double
    ): VerifiedRailCorridor? {
        val rawWays = relation.members.orEmpty()
            .filter { member ->
                val role = member.role?.lowercase().orEmpty()
                member.type == "way" &&
                    !role.contains("platform") &&
                    !role.contains("stop") &&
                    !role.contains("station")
            }
            .mapNotNull { member ->
                val pts = member.geometry.orEmpty().mapNotNull { pt ->
                    val lat = pt.lat
                    val lon = pt.lon
                    if (lat != null && lon != null && GeoMath.isValidCoordinate(lat, lon)) {
                        Pair(lat, lon)
                    } else {
                        null
                    }
                }
                if (pts.size >= 2) pts else null
            }

        if (rawWays.isEmpty()) return null

        val stitched = stitchContiguousTrack(rawWays, originLat, originLon, destLat, destLon)
            ?: return null

        if (stitched.size < 2) return null

        val originGap = GeoMath.distanceToPolylineKm(originLat, originLon, stitched)
        val destGap = GeoMath.distanceToPolylineKm(destLat, destLon, stitched)
        if (originGap > MAX_ENDPOINT_GAP_KM || destGap > MAX_ENDPOINT_GAP_KM) {
            return null
        }

        val totalKm = GeoMath.calculatePolylineDistanceKm(stitched)
        if (totalKm < straightLineKm * 0.95 || totalKm > straightLineKm * 2.5) {
            return null
        }

        val routeName = relation.tags?.get("name")?.takeIf { it.isNotBlank() }
            ?: relation.tags?.get("ref")?.takeIf { it.isNotBlank() }
            ?: "OSM Rail Relation #${relation.id ?: 0}"

        return VerifiedRailCorridor(
            distanceKm = totalKm,
            durationMinutes = null,
            polylinePoints = stitched,
            summary = "Verified Rail Corridor: $routeName",
            providerAttribution = "OpenStreetMap / Overpass API (Verified train route relation)"
        )
    }

    /**
     * Greedily stitches contiguous railway track ways starting near [originLat, originLon]
     * and stopping once a contiguous track reaches near [destLat, destLon].
     * Returns null if a discontinuity > [MAX_SEGMENT_STITCH_GAP_KM] prevents reaching destination.
     */
    private fun stitchContiguousTrack(
        ways: List<List<Pair<Double, Double>>>,
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double
    ): List<Pair<Double, Double>>? {
        val remaining = ways.toMutableList()

        // Find the way with an endpoint or segment closest to origin
        var bestIdx = -1
        var bestDist = Double.MAX_VALUE
        var reverseFirst = false

        for (i in remaining.indices) {
            val w = remaining[i]
            val dStart = GeoMath.calculateDistanceKm(originLat, originLon, w.first().first, w.first().second)
            val dEnd = GeoMath.calculateDistanceKm(originLat, originLon, w.last().first, w.last().second)
            val dSeg = GeoMath.distanceToPolylineKm(originLat, originLon, w)
            val candidateDist = minOf(dStart, dEnd, dSeg)
            if (candidateDist < bestDist) {
                bestDist = candidateDist
                bestIdx = i
                reverseFirst = dEnd < dStart
            }
        }

        if (bestIdx < 0 || bestDist > MAX_ENDPOINT_GAP_KM) return null

        val firstWay = remaining.removeAt(bestIdx)
        val result = ArrayList<Pair<Double, Double>>()
        val orderedFirst = if (reverseFirst) firstWay.asReversed() else firstWay
        result.addAll(orderedFirst)

        while (remaining.isNotEmpty()) {
            val tail = result.last()
            val tailToDest = GeoMath.calculateDistanceKm(tail.first, tail.second, destLat, destLon)
            if (tailToDest <= MAX_ENDPOINT_GAP_KM) {
                break
            }

            var nextIdx = -1
            var nextGap = Double.MAX_VALUE
            var reverseNext = false

            for (i in remaining.indices) {
                val w = remaining[i]
                val dStart = GeoMath.calculateDistanceKm(tail.first, tail.second, w.first().first, w.first().second)
                val dEnd = GeoMath.calculateDistanceKm(tail.first, tail.second, w.last().first, w.last().second)
                val minEnd = minOf(dStart, dEnd)
                if (minEnd < nextGap) {
                    nextGap = minEnd
                    nextIdx = i
                    reverseNext = dEnd < dStart
                }
            }

            if (nextIdx < 0 || nextGap > MAX_SEGMENT_STITCH_GAP_KM) {
                // Disconnected railway fragments — refuse to fabricate a jump across unmapped track
                return null
            }

            val nextWay = remaining.removeAt(nextIdx)
            val orderedNext = if (reverseNext) nextWay.asReversed() else nextWay
            for (pt in orderedNext) {
                val prev = result.last()
                if (GeoMath.calculateDistanceKm(prev.first, prev.second, pt.first, pt.second) > 0.001) {
                    result.add(pt)
                }
            }
        }

        return result
    }
}
