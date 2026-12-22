package com.example.data.repository

import android.util.Log
import com.example.data.db.CachedPlaceDao
import com.example.data.db.PersistedRouteDao
import com.example.data.db.RouteGeometryCodec
import com.example.data.model.CachedPlaceEntity
import com.example.data.model.DestinationSearchState
import com.example.data.model.DestinationSuggestion
import com.example.data.model.DistanceSource
import com.example.data.model.RouteDeviationEvaluation
import com.example.data.model.RouteDeviationState
import com.example.data.model.RouteOption
import com.example.data.model.RouteSearchState
import com.example.data.model.TransitMode
import com.example.engine.GeoMath
import com.example.routing.GeocodingProvider
import com.example.routing.RailDataProvider
import com.example.routing.RoadRoutingProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object ActiveRouteHolder {
    @Volatile
    var activePolylinePoints: List<Pair<Double, Double>> = emptyList()

    @Volatile
    var activeRouteOption: RouteOption? = null

    @Volatile
    var currentTransportMode: String = "BUS" // "BUS", "TRAIN", "CAR"

    @Volatile
    var consecutiveDeviations: Int = 0

    @Volatile
    var previousDeviationState: RouteDeviationState = RouteDeviationState.NORMAL

    @Volatile
    var lastDeviationEvaluation: RouteDeviationEvaluation? = null

    fun clear() {
        activePolylinePoints = emptyList()
        activeRouteOption = null
        currentTransportMode = "BUS"
        consecutiveDeviations = 0
        previousDeviationState = RouteDeviationState.NORMAL
        lastDeviationEvaluation = null
    }
}

class RoutingRepository(
    private val geocodingProvider: GeocodingProvider? = null,
    private val roadRoutingProvider: RoadRoutingProvider? = null,
    private val railDataProvider: RailDataProvider? = null,
    private val cachedPlaceDao: CachedPlaceDao? = null,
    private val persistedRouteDao: PersistedRouteDao? = null,
    private val timeProviderMs: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        private const val TAG = "NocturneRouting"
        private const val CACHE_EXPIRATION_MS = 6 * 60 * 60 * 1000L // 6 hours
        private const val PLACE_CACHE_TTL_MS = 7L * 24 * 60 * 60 * 1000L // 7 days

        // Built-in curated transit hub catalog for dependable offline discovery
        val PRESET_TRANSIT_STATIONS = listOf(
            DestinationSuggestion("hub_1", "Tirunelveli Junction", "Tamil Nadu, India", 8.7290, 77.7126, "Southern Terminus", true),
            DestinationSuggestion("hub_2", "Chennai Central (MAS)", "Tamil Nadu, India", 13.0827, 80.2707, "Major Junction", true),
            DestinationSuggestion("hub_3", "Madurai Junction", "Tamil Nadu, India", 9.9195, 78.1118, "Southern Mainline", true),
            DestinationSuggestion("hub_4", "Kanyakumari Terminal", "Tamil Nadu, India", 8.0883, 77.5385, "Coastal Terminus", true),
            DestinationSuggestion("hub_5", "Coimbatore Junction", "Tamil Nadu, India", 11.0016, 76.9628, "Western Corridor", true),
            DestinationSuggestion("hub_6", "Bangalore City (SBC)", "Karnataka, India", 12.9781, 77.5696, "Intercity Terminal", true),
            DestinationSuggestion("hub_7", "Mumbai CSMT", "Maharashtra, India", 18.9400, 72.8353, "Central Hub", true),
            DestinationSuggestion("hub_8", "New Delhi Railway Station", "Delhi, India", 28.6429, 77.2195, "Northern Gateway", true),
            DestinationSuggestion("hub_9", "Grand Central Terminal", "New York, USA", 40.7527, -73.9772, "Rail Terminal", true),
            DestinationSuggestion("hub_10", "Union Station", "Chicago, USA", 41.8787, -87.6402, "Intercity Rail & Bus", true),
            DestinationSuggestion("hub_11", "King's Cross Station", "London, UK", 51.5308, -0.1238, "Intercity Terminal", true),
            DestinationSuggestion("hub_12", "Shinjuku Station", "Tokyo, Japan", 35.6896, 139.7006, "Transit Mega-Hub", true),
            DestinationSuggestion("hub_13", "Berlin Hauptbahnhof", "Berlin, Germany", 52.5251, 13.3694, "Central Station", true),
            DestinationSuggestion("hub_14", "Gare de Lyon", "Paris, France", 48.8443, 2.3744, "TGV Terminal", true)
        )
    }

    private data class CachedRoute(
        val timestamp: Long,
        val routes: List<RouteOption>
    )

    private val routeCache = ConcurrentHashMap<String, CachedRoute>()

    /**
     * Searches place suggestions.
     *
     * When [allowRemote] is false (typing), queries ONLY coordinate parsing, Room cached places,
     * and curated offline presets — avoiding keystroke-by-keystroke network autocomplete.
     * When [allowRemote] is true (explicit search submission), checks Room cache first and
     * queries [geocodingProvider] (e.g., throttled Nominatim) on cache miss/expiry.
     */
    fun searchDestinations(
        query: String,
        allowRemote: Boolean = false
    ): Flow<DestinationSearchState> = flow {
        val sanitized = query.trim()
        if (sanitized.isEmpty()) {
            emit(DestinationSearchState.Idle)
            return@flow
        }

        emit(DestinationSearchState.Searching)

        // 1. Direct coordinate format (e.g. "8.7290, 77.7126")
        parseCoordinateSuggestion(sanitized)?.let { coordSuggestion ->
            emit(DestinationSearchState.Success(listOf(coordSuggestion)))
            return@flow
        }

        val normalizedQuery = normalizeQuery(sanitized)
        val now = timeProviderMs()

        // 2. Local curated catalog fuzzy match
        val localMatches = matchLocalPresets(normalizedQuery)

        // 3. Room cached places (exact query match + fuzzy name/locality match)
        val exactCached = try {
            cachedPlaceDao?.getExactQueryMatches(normalizedQuery).orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        val fuzzyCached = try {
            cachedPlaceDao?.searchCachedPlaces(normalizedQuery).orEmpty()
        } catch (e: Exception) {
            emptyList()
        }

        val hasFreshExactCache = exactCached.isNotEmpty() &&
            exactCached.all { (now - it.cachedAtMs) < PLACE_CACHE_TTL_MS }

        val cachedSuggestions = (exactCached + fuzzyCached).map { it.toSuggestion() }

        if (!allowRemote) {
            val localCombined = dedupeSuggestions(cachedSuggestions + localMatches)
            if (localCombined.isNotEmpty()) {
                emit(
                    DestinationSearchState.Success(
                        suggestions = localCombined,
                        isFromCache = cachedSuggestions.isNotEmpty()
                    )
                )
            } else {
                emit(DestinationSearchState.NoResults(sanitized))
            }
            return@flow
        }

        // 4. Remote search path: return fresh exact Room cache without hitting Nominatim
        if (hasFreshExactCache) {
            val combined = dedupeSuggestions(exactCached.map { it.toSuggestion() } + localMatches)
            emit(
                DestinationSearchState.Success(
                    suggestions = combined,
                    isFromCache = true,
                    notice = "Loaded from local Room search cache."
                )
            )
            return@flow
        }

        if (geocodingProvider == null) {
            val combined = dedupeSuggestions(cachedSuggestions + localMatches)
            if (combined.isNotEmpty()) {
                emit(DestinationSearchState.Success(combined, isFromCache = cachedSuggestions.isNotEmpty()))
            } else {
                emit(DestinationSearchState.NoResults(sanitized))
            }
            return@flow
        }

        // 5. Query external GeocodingProvider (throttled Nominatim)
        val remoteResult = geocodingProvider.search(sanitized)
        if (remoteResult.isSuccess) {
            val remoteList = remoteResult.getOrNull().orEmpty()
            if (remoteList.isNotEmpty() && cachedPlaceDao != null) {
                try {
                    val entities = remoteList.map {
                        CachedPlaceEntity(
                            normalizedQuery = normalizedQuery,
                            placeId = it.id,
                            name = it.name,
                            locality = it.locality,
                            lat = it.lat,
                            lon = it.lon,
                            category = it.category,
                            provider = "NOMINATIM",
                            cachedAtMs = now
                        )
                    }
                    cachedPlaceDao.replaceQueryCache(normalizedQuery, entities)
                } catch (e: Exception) {
                    logWarn("Failed to persist search results into Room cache")
                }
            }

            val combined = dedupeSuggestions(remoteList + cachedSuggestions + localMatches)
            if (combined.isNotEmpty()) {
                emit(DestinationSearchState.Success(suggestions = combined, isFromCache = false))
            } else {
                emit(DestinationSearchState.NoResults(sanitized))
            }
        } else {
            val errorMsg = remoteResult.exceptionOrNull()?.message
                ?: "Place search unavailable. Check connectivity or enter manual coordinates."
            val fallbackCombined = dedupeSuggestions(cachedSuggestions + localMatches)
            if (fallbackCombined.isNotEmpty()) {
                emit(
                    DestinationSearchState.Success(
                        suggestions = fallbackCombined,
                        isFromCache = cachedSuggestions.isNotEmpty(),
                        notice = "$errorMsg Showing offline/cached matches."
                    )
                )
            } else {
                emit(DestinationSearchState.Error(errorMsg))
            }
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Resolves a single best place match for a station or city name (used by ticket import).
     * Checks local presets and Room cache before querying Nominatim.
     */
    suspend fun resolvePlace(query: String): Result<DestinationSuggestion?> = withContext(Dispatchers.IO) {
        val sanitized = query.trim()
        if (sanitized.isEmpty()) return@withContext Result.success(null)

        parseCoordinateSuggestion(sanitized)?.let { return@withContext Result.success(it) }

        val normalized = normalizeQuery(sanitized)
        val presetMatch = matchLocalPresets(normalized).firstOrNull()
        if (presetMatch != null) return@withContext Result.success(presetMatch)

        val now = timeProviderMs()
        val exactCached = try {
            cachedPlaceDao?.getExactQueryMatches(normalized).orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        if (exactCached.isNotEmpty() && exactCached.all { (now - it.cachedAtMs) < PLACE_CACHE_TTL_MS }) {
            return@withContext Result.success(exactCached.first().toSuggestion())
        }

        val provider = geocodingProvider ?: return@withContext Result.success(exactCached.firstOrNull()?.toSuggestion())
        val remoteResult = provider.search(sanitized, limit = 5)
        if (remoteResult.isSuccess) {
            val remoteList = remoteResult.getOrNull().orEmpty()
            if (remoteList.isNotEmpty() && cachedPlaceDao != null) {
                try {
                    cachedPlaceDao.replaceQueryCache(
                        normalized,
                        remoteList.map {
                            CachedPlaceEntity(
                                normalizedQuery = normalized,
                                placeId = it.id,
                                name = it.name,
                                locality = it.locality,
                                lat = it.lat,
                                lon = it.lon,
                                category = it.category,
                                provider = "NOMINATIM",
                                cachedAtMs = now
                            )
                        }
                    )
                } catch (ignored: Exception) {}
            }
            Result.success(remoteList.firstOrNull())
        } else {
            val staleCached = exactCached.firstOrNull()?.toSuggestion()
            if (staleCached != null) {
                Result.success(staleCached)
            } else {
                Result.failure(remoteResult.exceptionOrNull() ?: IllegalStateException("Geocoding lookup failed"))
            }
        }
    }

    suspend fun getRecentCachedPlaces(limit: Int = 6): List<DestinationSuggestion> = withContext(Dispatchers.IO) {
        try {
            dedupeSuggestions(cachedPlaceDao?.getRecentCachedPlaces(limit).orEmpty().map { it.toSuggestion() })
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Computes route options between explicit origin and destination coordinates.
     * Uses replaceable zero-paid-API providers when available and never fabricates polylines
     * for unmapped corridors or railway routes.
     */
    fun getRouteOptions(
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double,
        destName: String
    ): Flow<RouteSearchState> = flow {
        if (!GeoMath.isValidCoordinate(originLat, originLon) || !GeoMath.isValidCoordinate(destLat, destLon)) {
            emit(RouteSearchState.Error("Invalid origin or destination coordinates.", canRetry = false))
            return@flow
        }

        emit(RouteSearchState.Loading)

        val cacheKey = String.format("%.4f,%.4f->%.4f,%.4f", originLat, originLon, destLat, destLon)
        val now = timeProviderMs()

        routeCache[cacheKey]?.let { cached ->
            if (now - cached.timestamp < CACHE_EXPIRATION_MS) {
                emit(RouteSearchState.Success(cached.routes.map { it.copy(isCached = true) }))
                return@flow
            }
        }

        val straightLineKm = GeoMath.calculateDistanceKm(originLat, originLon, destLat, destLon)
        val roadRouteKey = String.format(Locale.US, "HIGHWAY_BUS:%.4f,%.4f->%.4f,%.4f", originLat, originLon, destLat, destLon)
        val railRouteKey = String.format(Locale.US, "RAIL_CORRIDOR:%.4f,%.4f->%.4f,%.4f", originLat, originLon, destLat, destLon)

        // 1. Road routing: check persistent Room cache first, then RoadRoutingProvider (OSRM)
        var roadErrorReason: String? = null
        var roadFromDbCache = false
        var roadFromStaleOfflineCache = false
        var roadRetrievedAtMs: Long? = null
        var roadProviderName: String? = null
        var roadVerificationStatus = "UNVERIFIED"

        val persistedRoadEntity = try {
            persistedRouteDao?.getCachedRouteByKey(roadRouteKey)
        } catch (e: Exception) {
            null
        }
        val validatedFreshRoad = persistedRoadEntity
            ?.takeIf { (now - it.retrievedAtMs) < CACHE_EXPIRATION_MS }
            ?.let {
                validatePersistedRoadRoute(
                    entity = it,
                    originLat = originLat,
                    originLon = originLon,
                    destLat = destLat,
                    destLon = destLon
                )
            }

        var mappedRoad = if (validatedFreshRoad != null) {
            roadFromDbCache = true
            roadRetrievedAtMs = persistedRoadEntity!!.retrievedAtMs
            roadProviderName = persistedRoadEntity.providerName
            roadVerificationStatus = persistedRoadEntity.verificationStatus
            validatedFreshRoad
        } else if (roadRoutingProvider != null) {
            try {
                val res = roadRoutingProvider.getRoadRoute(originLat, originLon, destLat, destLon)
                if (res.isFailure) {
                    roadErrorReason = res.exceptionOrNull()?.message
                }
                res.getOrNull()?.also { road ->
                    val retrieved = timeProviderMs()
                    roadRetrievedAtMs = retrieved
                    roadProviderName = "OSRM"
                    roadVerificationStatus = RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE
                    RouteGeometryCodec.buildVerifiedEntityOrNull(
                        journeyId = null,
                        routeKey = roadRouteKey,
                        routeType = TransitMode.HIGHWAY_BUS.name,
                        providerName = "OSRM",
                        providerProvenance = road.providerAttribution,
                        verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE,
                        summary = road.summary,
                        distanceKm = road.distanceKm,
                        durationMinutes = road.durationMinutes,
                        points = road.polylinePoints,
                        retrievedAtMs = retrieved
                    )?.let { entity ->
                        try {
                            persistedRouteDao?.replaceCachedRoute(entity)
                        } catch (ignored: Exception) {}
                    }
                }
            } catch (e: Exception) {
                logWarn("Road routing provider unavailable; checking saved offline corridor fallback")
                roadErrorReason = e.message
                null
            }
        } else {
            null
        }

        // Offline fallback: reuse validated Room route geometry even past TTL when live routing failed
        if (mappedRoad == null && persistedRoadEntity != null) {
            val offlineFallbackRoad = validatePersistedRoadRoute(
                entity = persistedRoadEntity,
                originLat = originLat,
                originLon = originLon,
                destLat = destLat,
                destLon = destLon
            )
            if (offlineFallbackRoad != null) {
                mappedRoad = offlineFallbackRoad
                roadFromDbCache = true
                roadFromStaleOfflineCache = true
                roadRetrievedAtMs = persistedRoadEntity.retrievedAtMs
                roadProviderName = persistedRoadEntity.providerName
                roadVerificationStatus = persistedRoadEntity.verificationStatus
            }
        }

        // 2. Rail routing: check persistent Room cache first, then RailDataProvider (never falls back to road geometry)
        var railErrorReason: String? = null
        var railFromDbCache = false
        var railFromStaleOfflineCache = false
        var railRetrievedAtMs: Long? = null
        var railProviderName: String? = null
        var railVerificationStatus = "UNVERIFIED"

        val persistedRailEntity = try {
            persistedRouteDao?.getCachedRouteByKey(railRouteKey)
        } catch (e: Exception) {
            null
        }
        val validatedFreshRail = persistedRailEntity
            ?.takeIf { (now - it.retrievedAtMs) < CACHE_EXPIRATION_MS }
            ?.let {
                validatePersistedRailCorridor(
                    entity = it,
                    originLat = originLat,
                    originLon = originLon,
                    destLat = destLat,
                    destLon = destLon
                )
            }

        var mappedRail = if (validatedFreshRail != null) {
            railFromDbCache = true
            railRetrievedAtMs = persistedRailEntity!!.retrievedAtMs
            railProviderName = persistedRailEntity.providerName
            railVerificationStatus = persistedRailEntity.verificationStatus
            validatedFreshRail
        } else if (railDataProvider != null) {
            try {
                val res = railDataProvider.getRailCorridor(originLat, originLon, destLat, destLon)
                if (res.isFailure) {
                    railErrorReason = res.exceptionOrNull()?.message
                }
                res.getOrNull()?.also { rail ->
                    val retrieved = timeProviderMs()
                    val computedDuration = rail.durationMinutes ?: ((rail.distanceKm / 65.0) * 60.0).toInt().coerceAtLeast(1)
                    railRetrievedAtMs = retrieved
                    railProviderName = "OSM_OVERPASS"
                    railVerificationStatus = RouteGeometryCodec.STATUS_VERIFIED_RAIL_TRACK
                    RouteGeometryCodec.buildVerifiedEntityOrNull(
                        journeyId = null,
                        routeKey = railRouteKey,
                        routeType = TransitMode.RAIL_CORRIDOR.name,
                        providerName = "OSM_OVERPASS",
                        providerProvenance = rail.providerAttribution,
                        verificationStatus = RouteGeometryCodec.STATUS_VERIFIED_RAIL_TRACK,
                        summary = rail.summary,
                        distanceKm = rail.distanceKm,
                        durationMinutes = computedDuration,
                        points = rail.polylinePoints,
                        retrievedAtMs = retrieved
                    )?.let { entity ->
                        try {
                            persistedRouteDao?.replaceCachedRoute(entity)
                        } catch (ignored: Exception) {}
                    }
                }
            } catch (e: Exception) {
                logWarn("Rail geometry provider unavailable; checking saved offline rail corridor")
                railErrorReason = e.message
                null
            }
        } else {
            null
        }

        // Offline fallback: reuse validated Room rail track even past TTL when live Overpass query failed
        if (mappedRail == null && persistedRailEntity != null) {
            val offlineFallbackRail = validatePersistedRailCorridor(
                entity = persistedRailEntity,
                originLat = originLat,
                originLon = originLon,
                destLat = destLat,
                destLon = destLon
            )
            if (offlineFallbackRail != null) {
                mappedRail = offlineFallbackRail
                railFromDbCache = true
                railFromStaleOfflineCache = true
                railRetrievedAtMs = persistedRailEntity.retrievedAtMs
                railProviderName = persistedRailEntity.providerName
                railVerificationStatus = persistedRailEntity.verificationStatus
            }
        }

        val routes = mutableListOf<RouteOption>()

        // Option A: Highway Bus / Road Corridor
        val hasRoadGeometry = mappedRoad != null && mappedRoad.polylinePoints.size >= 2 && mappedRoad.distanceKm > 0.0
        val busDistance = if (hasRoadGeometry) mappedRoad!!.distanceKm else (straightLineKm * GeoMath.DEFAULT_ROAD_CIRCUITY_FACTOR)
        val busDuration = if (hasRoadGeometry && mappedRoad!!.durationMinutes > 0) {
            mappedRoad.durationMinutes
        } else {
            ((busDistance / 55.0) * 60.0).toInt().coerceAtLeast(1)
        }
        routes.add(
            RouteOption(
                id = "route_bus",
                mode = TransitMode.HIGHWAY_BUS,
                summary = if (hasRoadGeometry) mappedRoad!!.summary else "Intercity Bus Corridor (1.25x circuity estimate)",
                distanceKm = busDistance,
                durationMinutes = busDuration,
                distanceSource = if (hasRoadGeometry) DistanceSource.MAPPED_ROUTE else DistanceSource.ESTIMATED_ROUTE,
                isApproximate = true,
                isCached = roadFromDbCache,
                encodedPolyline = null,
                polylinePoints = if (hasRoadGeometry) mappedRoad!!.polylinePoints else emptyList(),
                corridorMilestones = generateMilestoneLabels(destName),
                warningNotice = when {
                    hasRoadGeometry && roadFromStaleOfflineCache ->
                        "Offline mode: reusing saved road corridor from Room cache (${mappedRoad!!.providerAttribution}). Actual stops may vary."
                    hasRoadGeometry ->
                        "Estimated road route (${mappedRoad!!.providerAttribution}). Actual bus stops and detours may vary."
                    !roadErrorReason.isNullOrBlank() ->
                        "$roadErrorReason Using 1.25x circuity estimate; deviation detection disabled."
                    else ->
                        "Estimated 1.25x road circuity. No mapped polyline available; cross-track deviation detection disabled."
                },
                providerName = if (hasRoadGeometry) roadProviderName else null,
                providerProvenance = if (hasRoadGeometry) mappedRoad!!.providerAttribution else null,
                verificationStatus = if (hasRoadGeometry) roadVerificationStatus else "UNVERIFIED",
                retrievedAtMs = if (hasRoadGeometry) roadRetrievedAtMs else null
            )
        )

        // Option B: Express Rail Corridor (strictly separate from road routing)
        val hasRailGeometry = mappedRail != null && mappedRail.polylinePoints.size >= 2 && mappedRail.distanceKm > 0.0
        val railDistance = if (hasRailGeometry) mappedRail!!.distanceKm else (straightLineKm * GeoMath.DEFAULT_RAIL_CIRCUITY_FACTOR)
        val railDuration = mappedRail?.durationMinutes ?: ((railDistance / 65.0) * 60.0).toInt().coerceAtLeast(1)
        routes.add(
            RouteOption(
                id = "route_rail",
                mode = TransitMode.RAIL_CORRIDOR,
                summary = if (hasRailGeometry) mappedRail!!.summary else "Mainline Rail Corridor (1.15x circuity estimate)",
                distanceKm = railDistance,
                durationMinutes = railDuration,
                distanceSource = if (hasRailGeometry) DistanceSource.MAPPED_ROUTE else DistanceSource.ESTIMATED_ROUTE,
                isApproximate = !hasRailGeometry,
                isCached = railFromDbCache,
                encodedPolyline = null,
                polylinePoints = if (hasRailGeometry) mappedRail!!.polylinePoints else emptyList(),
                corridorMilestones = generateMilestoneLabels(destName),
                warningNotice = when {
                    hasRailGeometry && railFromStaleOfflineCache ->
                        "Offline mode: reusing saved railway corridor from Room cache (${mappedRail!!.providerAttribution})."
                    hasRailGeometry ->
                        "Verified railway track corridor (${mappedRail!!.providerAttribution}). Road traffic does not apply."
                    !railErrorReason.isNullOrBlank() ->
                        "$railErrorReason Using 1.15x rail circuity for ETA; deviation monitoring disabled (UNAVAILABLE_GEOMETRY)."
                    else ->
                        "Verified railway track geometry unavailable (UNAVAILABLE_GEOMETRY). Using 1.15x rail circuity for ETA; deviation monitoring disabled."
                },
                providerName = if (hasRailGeometry) railProviderName else null,
                providerProvenance = if (hasRailGeometry) mappedRail!!.providerAttribution else null,
                verificationStatus = if (hasRailGeometry) railVerificationStatus else "UNVERIFIED",
                retrievedAtMs = if (hasRailGeometry) railRetrievedAtMs else null
            )
        )

        // Option C: Direct Baseline
        routes.add(
            RouteOption(
                id = "route_direct",
                mode = TransitMode.DIRECT_TERRAIN,
                summary = "Direct Great-Circle Baseline",
                distanceKm = straightLineKm,
                durationMinutes = ((straightLineKm / 60.0) * 60.0).toInt().coerceAtLeast(1),
                distanceSource = DistanceSource.STRAIGHT_LINE_FALLBACK,
                isApproximate = true,
                isCached = false,
                encodedPolyline = null,
                polylinePoints = emptyList(),
                corridorMilestones = listOf("Departure Point", destName),
                warningNotice = "Straight-line baseline only; does not represent actual road or rail geometry.",
                verificationStatus = "UNVERIFIED"
            )
        )

        // Only cache in memory when at least one non-stale mapped geometry was resolved, so retries recover once online
        if ((hasRoadGeometry && !roadFromStaleOfflineCache) || (hasRailGeometry && !railFromStaleOfflineCache)) {
            routeCache[cacheKey] = CachedRoute(timestamp = now, routes = routes)
        }
        emit(RouteSearchState.Success(routes = routes, selectedIndex = 0))
    }.flowOn(Dispatchers.IO)

    private fun parseCoordinateSuggestion(sanitized: String): DestinationSuggestion? {
        val parts = sanitized.split(",", " ").filter { it.isNotBlank() }
        if (parts.size != 2) return null
        val lat = parts[0].trim().toDoubleOrNull() ?: return null
        val lon = parts[1].trim().toDoubleOrNull() ?: return null
        if (!GeoMath.isValidCoordinate(lat, lon)) return null
        return DestinationSuggestion(
            id = "custom_coord_${String.format("%.4f_%.4f", lat, lon)}",
            name = "Custom Target Coordinates",
            locality = String.format("%.4f, %.4f", lat, lon),
            lat = lat,
            lon = lon,
            category = "GPS Coordinate Target",
            isLocalPreset = false
        )
    }

    private fun matchLocalPresets(normalizedLower: String): List<DestinationSuggestion> {
        return PRESET_TRANSIT_STATIONS.filter {
            it.name.lowercase().contains(normalizedLower) ||
                it.locality.lowercase().contains(normalizedLower) ||
                it.category.lowercase().contains(normalizedLower)
        }
    }

    private fun normalizeQuery(query: String): String {
        return query.trim().lowercase().replace(Regex("\\s+"), " ")
    }

    private fun dedupeSuggestions(items: List<DestinationSuggestion>): List<DestinationSuggestion> {
        return items.distinctBy {
            "${String.format("%.4f", it.lat)},${String.format("%.4f", it.lon)}"
        }
    }

    private fun CachedPlaceEntity.toSuggestion(): DestinationSuggestion {
        return DestinationSuggestion(
            id = placeId,
            name = name,
            locality = locality,
            lat = lat,
            lon = lon,
            category = category,
            isLocalPreset = false
        )
    }

    private fun logWarn(message: String) {
        try {
            Log.w(TAG, message)
        } catch (_: RuntimeException) {
            // Pure-JVM unit tests run without Robolectric android.util.Log stubs
        }
    }

    private fun validatePersistedRoadRoute(
        entity: com.example.data.model.PersistedRouteEntity,
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double
    ): com.example.routing.VerifiedRoadRoute? {
        if (entity.routeType != TransitMode.HIGHWAY_BUS.name) return null
        if (entity.verificationStatus != RouteGeometryCodec.STATUS_VERIFIED_ROAD_ESTIMATE) return null
        if (entity.distanceKm <= 0.0) return null
        val pts = RouteGeometryCodec.deserialize(entity.geometryJson)
        if (!hasValidCorridorEndpoints(pts, originLat, originLon, destLat, destLon, maxEndpointOffsetKm = 2.5)) {
            return null
        }
        return com.example.routing.VerifiedRoadRoute(
            distanceKm = entity.distanceKm,
            durationMinutes = entity.durationMinutes,
            polylinePoints = pts,
            summary = entity.summary,
            providerAttribution = entity.providerProvenance
        )
    }

    private fun validatePersistedRailCorridor(
        entity: com.example.data.model.PersistedRouteEntity,
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double
    ): com.example.routing.VerifiedRailCorridor? {
        if (entity.routeType != TransitMode.RAIL_CORRIDOR.name) return null
        if (entity.verificationStatus != RouteGeometryCodec.STATUS_VERIFIED_RAIL_TRACK) return null
        if (entity.distanceKm <= 0.0) return null
        val pts = RouteGeometryCodec.deserialize(entity.geometryJson)
        if (!hasValidCorridorEndpoints(pts, originLat, originLon, destLat, destLon, maxEndpointOffsetKm = 5.0)) {
            return null
        }
        return com.example.routing.VerifiedRailCorridor(
            distanceKm = entity.distanceKm,
            durationMinutes = entity.durationMinutes,
            polylinePoints = pts,
            summary = entity.summary,
            providerAttribution = entity.providerProvenance
        )
    }

    private fun hasValidCorridorEndpoints(
        pts: List<Pair<Double, Double>>,
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double,
        maxEndpointOffsetKm: Double
    ): Boolean {
        if (pts.size < 2) return false
        val start = pts.first()
        val end = pts.last()
        val startOffsetKm = GeoMath.calculateDistanceKm(originLat, originLon, start.first, start.second)
        val endOffsetKm = GeoMath.calculateDistanceKm(destLat, destLon, end.first, end.second)
        return startOffsetKm <= maxEndpointOffsetKm && endOffsetKm <= maxEndpointOffsetKm
    }

    private fun generateMilestoneLabels(destName: String): List<String> {
        return listOf(
            "Departure Point",
            "Mid-Corridor Sector",
            "Terminal Approach",
            destName
        )
    }
}
