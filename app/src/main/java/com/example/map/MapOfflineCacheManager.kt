package com.example.map

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.engine.GeoMath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.math.abs

enum class MapCacheVerificationState {
    NOT_CACHED,
    DOWNLOADING,
    CACHED_COMPLETE,
    PARTIAL_OR_INCOMPLETE,
    ERROR
}

data class MapOfflineCacheStatus(
    val state: MapCacheVerificationState = MapCacheVerificationState.NOT_CACHED,
    val verifiedTileCount: Long = 0L,
    val verifiedBytes: Long = 0L,
    val summary: String = "No offline corridor map pack verified on device"
)

/**
 * Bounded, MapLibre 13.8.0-compatible OfflineManager helper.
 *
 * Strictly reports [MapCacheVerificationState.CACHED_COMPLETE] only when
 * `OfflineRegionStatus.isComplete && completedTileCount > 0` is confirmed by MapLibre.
 * Bounding boxes and zoom bands (`10.0..12.0` around terminal hubs, `6.0..8.0` overview)
 * stay tightly bounded to avoid public tile server abuse and MapLibre tile limits.
 */
class MapOfflineCacheManager(private val context: Context) {

    companion object {
        private const val TAG = "NocturneOfflineMap"
        private const val METADATA_PREFIX = "nocturne_corridor:"
        private const val MAX_HUB_HALF_SPAN_DEG = 0.045 // ~5 km radius around origin/destination
        private const val MAX_OVERVIEW_SPAN_DEG = 7.5
    }

    private val appContext = context.applicationContext
    private val _cacheStatus = MutableStateFlow(MapOfflineCacheStatus())
    val cacheStatus: StateFlow<MapOfflineCacheStatus> = _cacheStatus.asStateFlow()

    fun refreshVerifiedCoverageStatus() {
        try {
            if (!MapLibreInitializer.ensureInitialized(appContext, OpenFreeMapDataProvider.DEFAULT_USER_AGENT)) {
                _cacheStatus.value = MapOfflineCacheStatus(
                    state = MapCacheVerificationState.NOT_CACHED,
                    summary = "Map runtime not initialized yet"
                )
                return
            }
            val offlineManager = OfflineManager.getInstance(appContext)
            offlineManager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) {
                    val nocturneRegions = offlineRegions
                        ?.filter {
                            val meta = runCatching { String(it.metadata, StandardCharsets.UTF_8) }.getOrNull().orEmpty()
                            meta.startsWith(METADATA_PREFIX)
                        }
                        .orEmpty()

                    if (nocturneRegions.isEmpty()) {
                        _cacheStatus.value = MapOfflineCacheStatus(
                            state = MapCacheVerificationState.NOT_CACHED,
                            summary = "Not downloaded — map falls back to Geometry Radar offline"
                        )
                        return
                    }

                    var remaining = nocturneRegions.size
                    var completeRegions = 0
                    var partialRegions = 0
                    var totalTiles = 0L
                    var totalBytes = 0L

                    nocturneRegions.forEach { region ->
                        region.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
                            override fun onStatus(status: OfflineRegionStatus?) {
                                if (status != null) {
                                    totalTiles += status.completedTileCount
                                    totalBytes += status.completedResourceSize
                                    if (status.isComplete && status.completedTileCount > 0L) {
                                        completeRegions++
                                    } else {
                                        partialRegions++
                                    }
                                } else {
                                    partialRegions++
                                }
                                remaining--
                                if (remaining == 0) {
                                    publishAggregatedStatus(completeRegions, partialRegions, totalTiles, totalBytes)
                                }
                            }

                            override fun onError(error: String?) {
                                partialRegions++
                                remaining--
                                if (remaining == 0) {
                                    publishAggregatedStatus(completeRegions, partialRegions, totalTiles, totalBytes)
                                }
                            }
                        })
                    }
                }

                override fun onError(error: String) {
                    _cacheStatus.value = MapOfflineCacheStatus(
                        state = MapCacheVerificationState.ERROR,
                        summary = "Unable to inspect offline map cache ($error)"
                    )
                }
            })
        } catch (t: Throwable) {
            _cacheStatus.value = MapOfflineCacheStatus(
                state = MapCacheVerificationState.NOT_CACHED,
                summary = "Offline map cache unavailable on this runtime"
            )
        }
    }

    private fun publishAggregatedStatus(
        completeRegions: Int,
        partialRegions: Int,
        totalTiles: Long,
        totalBytes: Long
    ) {
        val mb = String.format(java.util.Locale.US, "%.1f MB", totalBytes / (1024.0 * 1024.0))
        _cacheStatus.value = when {
            completeRegions > 0 && partialRegions == 0 && totalTiles > 0L -> MapOfflineCacheStatus(
                state = MapCacheVerificationState.CACHED_COMPLETE,
                verifiedTileCount = totalTiles,
                verifiedBytes = totalBytes,
                summary = "Verified $completeRegions corridor zone(s) cached ($totalTiles tiles · $mb)"
            )
            completeRegions > 0 || totalTiles > 0L -> MapOfflineCacheStatus(
                state = MapCacheVerificationState.PARTIAL_OR_INCOMPLETE,
                verifiedTileCount = totalTiles,
                verifiedBytes = totalBytes,
                summary = "Partial offline tile cache ($totalTiles tiles · $mb) — missing areas use Geometry Radar"
            )
            else -> MapOfflineCacheStatus(
                state = MapCacheVerificationState.NOT_CACHED,
                summary = "Offline map pack incomplete — Geometry Radar available offline"
            )
        }
    }

    /**
     * Prefetches bounded vector tiles around origin and destination terminals before departure
     * using the active dark/light OpenFreeMap style definition.
     */
    fun prefetchBoundedJourneyRegions(
        originLat: Double?,
        originLon: Double?,
        destLat: Double,
        destLon: Double,
        isDarkTheme: Boolean
    ) {
        if (!GeoMath.isValidCoordinate(destLat, destLon)) return
        try {
            if (!MapLibreInitializer.ensureInitialized(appContext, OpenFreeMapDataProvider.DEFAULT_USER_AGENT)) {
                return
            }
            val styleFile = File(
                appContext.filesDir,
                if (isDarkTheme) "nocturne_offline_style_dark.json" else "nocturne_offline_style_light.json"
            )
            styleFile.writeText(NocturneMapStyles.buildStyleJson(isDark = isDarkTheme), StandardCharsets.UTF_8)
            val styleUri = Uri.fromFile(styleFile).toString()
            val pixelRatio = appContext.resources.displayMetrics.density.coerceIn(1f, 2f)

            val offlineManager = OfflineManager.getInstance(appContext)
            _cacheStatus.value = MapOfflineCacheStatus(
                state = MapCacheVerificationState.DOWNLOADING,
                summary = "Caching bounded terminal map tiles..."
            )

            // Prune prior auto-cached corridor zones so offline storage remains bounded
            offlineManager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) {
                    val stale = offlineRegions
                        ?.filter {
                            val meta = runCatching { String(it.metadata, StandardCharsets.UTF_8) }.getOrNull().orEmpty()
                            meta.startsWith(METADATA_PREFIX)
                        }
                        .orEmpty()
                    stale.forEach { old ->
                        old.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                            override fun onDelete() {}
                            override fun onError(error: String) {}
                        })
                    }

                    val zones = buildBoundedZones(originLat, originLon, destLat, destLon)
                    zones.forEach { (tag, bounds, zoomRange) ->
                        val definition = OfflineTilePyramidRegionDefinition(
                            styleUri,
                            bounds,
                            zoomRange.first,
                            zoomRange.second,
                            pixelRatio,
                            true
                        )
                        val metadata = "$METADATA_PREFIX$tag".toByteArray(StandardCharsets.UTF_8)
                        offlineManager.createOfflineRegion(
                            definition,
                            metadata,
                            object : OfflineManager.CreateOfflineRegionCallback {
                                override fun onCreate(offlineRegion: OfflineRegion) {
                                    offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                                        override fun onStatusChanged(status: OfflineRegionStatus) {
                                            if (status.isComplete) {
                                                offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                                refreshVerifiedCoverageStatus()
                                            }
                                        }

                                        override fun onError(error: OfflineRegionError) {
                                            Log.w(TAG, "Offline region error ($tag): ${error.message}")
                                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                            refreshVerifiedCoverageStatus()
                                        }

                                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                                            Log.w(TAG, "Offline region tile cap reached ($limit)")
                                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                            refreshVerifiedCoverageStatus()
                                        }
                                    })
                                    offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                                }

                                override fun onError(error: String) {
                                    Log.w(TAG, "Unable to create offline region $tag: $error")
                                    refreshVerifiedCoverageStatus()
                                }
                            }
                        )
                    }
                }

                override fun onError(error: String) {
                    refreshVerifiedCoverageStatus()
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "Offline tile prefetch skipped: ${t.message}")
            refreshVerifiedCoverageStatus()
        }
    }

    private fun buildBoundedZones(
        originLat: Double?,
        originLon: Double?,
        destLat: Double,
        destLon: Double
    ): List<Triple<String, LatLngBounds, Pair<Double, Double>>> {
        val result = mutableListOf<Triple<String, LatLngBounds, Pair<Double, Double>>>()
        result.add(Triple("dest", boxAround(destLat, destLon, MAX_HUB_HALF_SPAN_DEG), 9.0 to 12.0))

        if (originLat != null && originLon != null && GeoMath.isValidCoordinate(originLat, originLon)) {
            val samePlace = GeoMath.calculateDistanceKm(originLat, originLon, destLat, destLon) < 4.0
            if (!samePlace) {
                result.add(Triple("origin", boxAround(originLat, originLon, MAX_HUB_HALF_SPAN_DEG), 9.0 to 12.0))
            }
            val latSpan = abs(originLat - destLat)
            val lonSpan = abs(originLon - destLon)
            if (latSpan <= MAX_OVERVIEW_SPAN_DEG && lonSpan <= MAX_OVERVIEW_SPAN_DEG) {
                val overviewBounds = LatLngBounds.Builder()
                    .include(LatLng(originLat, originLon))
                    .include(LatLng(destLat, destLon))
                    .build()
                result.add(Triple("corridor", overviewBounds, 6.0 to 8.0))
            }
        }
        return result
    }

    private fun boxAround(lat: Double, lon: Double, halfSpanDeg: Double): LatLngBounds {
        val north = (lat + halfSpanDeg).coerceAtMost(85.0)
        val south = (lat - halfSpanDeg).coerceAtLeast(-85.0)
        val east = (lon + halfSpanDeg).coerceAtMost(179.9)
        val west = (lon - halfSpanDeg).coerceAtLeast(-179.9)
        return LatLngBounds.Builder()
            .include(LatLng(north, east))
            .include(LatLng(south, west))
            .build()
    }
}
