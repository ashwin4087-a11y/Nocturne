package com.example.map

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.engine.GeoMath
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Cache
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

object MapLibreInitializer {
    private const val TAG = "NocturneMap"

    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context, userAgent: String): Boolean {
        if (initialized) return true
        return synchronized(this) {
            if (initialized) return true
            val appContext = context.applicationContext
            try {
                // CRITICAL: MapLibre.getInstance MUST run before HttpRequestUtil or MapView,
                // otherwise HttpRequestImpl.<clinit>() throws MapLibreConfigurationException.
                MapLibre.getInstance(appContext)
            } catch (t: Throwable) {
                Log.e(TAG, "MapLibre.getInstance failed: ${t.message}", t)
                return false
            }

            try {
                val cacheDir = File(appContext.cacheDir, "nocturne_map_http_cache")
                val client = OkHttpClient.Builder()
                    .cache(Cache(cacheDir, OpenFreeMapDataProvider.DEFAULT_HTTP_CACHE_BYTES))
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .addInterceptor { chain ->
                        val request = chain.request().newBuilder()
                            .header("User-Agent", userAgent)
                            .build()
                        chain.proceed(request)
                    }
                    .build()
                HttpRequestUtil.setOkHttpClient(client)
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to install custom cached OkHttpClient for MapLibre: ${t.message}")
            }

            try {
                OfflineManager.getInstance(appContext).setMaximumAmbientCacheSize(
                    OpenFreeMapDataProvider.DEFAULT_AMBIENT_CACHE_BYTES,
                    object : OfflineManager.FileSourceCallback {
                        override fun onSuccess() {}
                        override fun onError(message: String) {
                            Log.w(TAG, "Ambient tile cache resize warning: $message")
                        }
                    }
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to configure MapLibre ambient tile cache: ${t.message}")
            }

            initialized = true
            true
        }
    }
}

private const val ACCURACY_SOURCE_ID = "nocturne-accuracy-source"
private const val ACCURACY_FILL_LAYER_ID = "nocturne-accuracy-fill-layer"
private const val ACCURACY_BORDER_LAYER_ID = "nocturne-accuracy-border-layer"

private const val ROUTE_TRAVELED_SOURCE_ID = "nocturne-route-traveled-source"
private const val ROUTE_TRAVELED_CASING_LAYER_ID = "nocturne-route-traveled-casing-layer"
private const val ROUTE_TRAVELED_LAYER_ID = "nocturne-route-traveled-layer"

private const val ROUTE_REMAINING_SOURCE_ID = "nocturne-route-remaining-source"
private const val ROUTE_REMAINING_CASING_LAYER_ID = "nocturne-route-remaining-casing-layer"
private const val ROUTE_REMAINING_LAYER_ID = "nocturne-route-remaining-layer"

private const val ORIGIN_SOURCE_ID = "nocturne-origin-source"
private const val ORIGIN_RING_LAYER_ID = "nocturne-origin-ring-layer"
private const val ORIGIN_CENTER_LAYER_ID = "nocturne-origin-center-layer"

private const val DEST_SOURCE_ID = "nocturne-dest-source"
private const val DEST_HALO_LAYER_ID = "nocturne-dest-halo-layer"
private const val DEST_RING_LAYER_ID = "nocturne-dest-ring-layer"
private const val DEST_CENTER_LAYER_ID = "nocturne-dest-center-layer"

private const val HEADING_CONE_SOURCE_ID = "nocturne-heading-cone-source"
private const val HEADING_CONE_LAYER_ID = "nocturne-heading-cone-layer"
private const val HEADING_ARROW_SOURCE_ID = "nocturne-heading-arrow-source"
private const val HEADING_ARROW_LAYER_ID = "nocturne-heading-arrow-layer"

private const val VEHICLE_SOURCE_ID = "nocturne-vehicle-source"
private const val VEHICLE_COLLAR_LAYER_ID = "nocturne-vehicle-collar-layer"
private const val VEHICLE_PUCK_LAYER_ID = "nocturne-vehicle-puck-layer"
private const val VEHICLE_CORE_LAYER_ID = "nocturne-vehicle-core-layer"

/**
 * Pure presentation renderer backed by MapLibre Native Android.
 * Displays calibrated Light/Dark OpenStreetMap vector cartography, layered cased routes,
 * geodesic GPS accuracy halo, animated navigation puck with reliable directional beam,
 * compass rotation sync, and viewport-aware framing between overlay sheets.
 */
@Composable
fun MapLibreRenderer(
    styleConfig: MapStyleConfig,
    userAgent: String,
    vehicleLat: Double?,
    vehicleLon: Double?,
    vehicleAccuracyMeters: Float,
    isVehicleStationary: Boolean,
    originPoint: Pair<Double, Double>?,
    destLat: Double,
    destLon: Double,
    verifiedPolylinePoints: List<Pair<Double, Double>>,
    transportMode: String,
    resolvedHeading: ResolvedVehicleHeading,
    hasFreshGps: Boolean,
    isConfirmedDeviation: Boolean,
    followVehicle: Boolean,
    recenterTrigger: Int,
    zoomInTrigger: Int,
    zoomOutTrigger: Int,
    resetBearingTrigger: Int,
    topContentPadding: Dp = 96.dp,
    bottomContentPadding: Dp = 172.dp,
    onCameraBearingChanged: (Float) -> Unit = {},
    onUserPan: () -> Unit,
    onTileStateChanged: (MapTileLoadState, String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current

    val currentOnUserPan by rememberUpdatedState(onUserPan)
    val currentOnTileStateChanged by rememberUpdatedState(onTileStateChanged)
    val currentOnCameraBearingChanged by rememberUpdatedState(onCameraBearingChanged)

    val isReady = remember(context, userAgent) {
        MapLibreInitializer.ensureInitialized(context, userAgent)
    }

    if (!isReady) {
        LaunchedEffect(Unit) {
            currentOnTileStateChanged(
                MapTileLoadState.TILE_ERROR,
                "MapLibre native runtime unavailable in this environment."
            )
        }
        return
    }

    var mapLibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var loadedStyle by remember { mutableStateOf<Style?>(null) }
    var activeStyleSignature by remember { mutableStateOf<String?>(null) }
    var currentCameraZoom by remember { mutableDoubleStateOf(13.5) }
    var hasAppliedInitialCamera by remember { mutableStateOf(false) }
    var lastFollowedLat by remember { mutableStateOf<Double?>(null) }
    var lastFollowedLon by remember { mutableStateOf<Double?>(null) }
    var isDestroyed by remember { mutableStateOf(false) }

    val topPadPx = with(density) { topContentPadding.roundToPx() }
    val bottomPadPx = with(density) { bottomContentPadding.roundToPx() }
    val sidePadPx = with(density) { 40.dp.roundToPx() }
    val attrLeftPx = with(density) { 12.dp.roundToPx() }

    val validVehicleLat = vehicleLat?.takeIf { GeoMath.isValidCoordinate(it, vehicleLon ?: Double.NaN) }
    val validVehicleLon = vehicleLon?.takeIf { validVehicleLat != null && GeoMath.isValidCoordinate(validVehicleLat, it) }

    // Smooth full Double-precision marker interpolation (avoids Float coordinate quantization)
    val animProgress = remember { Animatable(1f, Float.VectorConverter) }
    var animFromLat by remember { mutableStateOf(validVehicleLat) }
    var animFromLon by remember { mutableStateOf(validVehicleLon) }
    var animToLat by remember { mutableStateOf(validVehicleLat) }
    var animToLon by remember { mutableStateOf(validVehicleLon) }
    var hasInitializedAnimCoords by remember { mutableStateOf(false) }

    LaunchedEffect(validVehicleLat, validVehicleLon, isVehicleStationary) {
        if (validVehicleLat != null && validVehicleLon != null) {
            if (!hasInitializedAnimCoords || isVehicleStationary || animToLat == null || animToLon == null) {
                animFromLat = validVehicleLat
                animFromLon = validVehicleLon
                animToLat = validVehicleLat
                animToLon = validVehicleLon
                animProgress.snapTo(1f)
                hasInitializedAnimCoords = true
            } else {
                val p = animProgress.value.toDouble().coerceIn(0.0, 1.0)
                val currentLat = (animFromLat ?: animToLat!!) + ((animToLat!! - (animFromLat ?: animToLat!!)) * p)
                val currentLon = (animFromLon ?: animToLon!!) + ((animToLon!! - (animFromLon ?: animToLon!!)) * p)
                val jumpKm = GeoMath.calculateDistanceKm(currentLat, currentLon, validVehicleLat, validVehicleLon)
                if (jumpKm > 50.0 || jumpKm < 0.002) {
                    animFromLat = validVehicleLat
                    animFromLon = validVehicleLon
                    animToLat = validVehicleLat
                    animToLon = validVehicleLon
                    animProgress.snapTo(1f)
                } else {
                    animFromLat = currentLat
                    animFromLon = currentLon
                    animToLat = validVehicleLat
                    animToLon = validVehicleLon
                    animProgress.snapTo(0f)
                    animProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing)
                    )
                }
            }
        } else {
            hasInitializedAnimCoords = false
            animFromLat = null
            animFromLon = null
            animToLat = null
            animToLon = null
        }
    }

    // Smooth shortest-path rotation only when travel bearing is genuinely reliable
    val animatedBearing = remember { Animatable(resolvedHeading.bearingDegrees ?: 0f, Float.VectorConverter) }
    var hasInitializedBearing by remember { mutableStateOf(false) }
    LaunchedEffect(resolvedHeading.isReliable, resolvedHeading.bearingDegrees) {
        val target = resolvedHeading.bearingDegrees
        if (resolvedHeading.isReliable && target != null) {
            if (!hasInitializedBearing) {
                animatedBearing.snapTo(LiveMapGeometry.normalizeDegrees(target))
                hasInitializedBearing = true
            } else {
                val shortestTarget = LiveMapGeometry.shortestAngleTarget(animatedBearing.value, target)
                animatedBearing.animateTo(
                    targetValue = shortestTarget,
                    animationSpec = tween(durationMillis = 500, easing = FastOutSlowInEasing)
                )
            }
        } else {
            hasInitializedBearing = false
        }
    }

    var mapFailListenerRef by remember { mutableStateOf<MapView.OnDidFailLoadingMapListener?>(null) }

    val mapView = remember {
        MapView(context).apply {
            onCreate(Bundle())
            val listener = MapView.OnDidFailLoadingMapListener { errorMessage ->
                if (loadedStyle == null) {
                    currentOnTileStateChanged(
                        MapTileLoadState.TILE_ERROR,
                        errorMessage.ifBlank { "Unable to load OpenStreetMap vector style." }
                    )
                } else {
                    Log.w("NocturneMap", "Map tile unavailable offline/network while cached style active: $errorMessage")
                    currentOnTileStateChanged(
                        MapTileLoadState.PARTIAL_OFFLINE,
                        errorMessage.ifBlank { "Some uncached map tiles are unavailable offline." }
                    )
                }
            }
            mapFailListenerRef = listener
            addOnDidFailLoadingMapListener(listener)
        }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            if (isDestroyed) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> {
                    isDestroyed = true
                    mapFailListenerRef?.let { mapView.removeOnDidFailLoadingMapListener(it) }
                    mapView.onDestroy()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            mapView.onStart()
        }
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            mapView.onResume()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (!isDestroyed) {
                isDestroyed = true
                mapFailListenerRef?.let { mapView.removeOnDidFailLoadingMapListener(it) }
                try {
                    mapView.onPause()
                    mapView.onStop()
                    mapView.onDestroy()
                } catch (_: Throwable) {}
            }
        }
    }

    val styleSignature = remember(styleConfig) {
        "${styleConfig.isDark}|${styleConfig.styleUrl}|${styleConfig.styleJson?.hashCode() ?: 0}"
    }

    LaunchedEffect(mapLibreMap, styleSignature) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (activeStyleSignature != styleSignature) {
            loadedStyle = null
            activeStyleSignature = styleSignature
            currentOnTileStateChanged(MapTileLoadState.LOADING_STYLE, null)
            try {
                val builder = if (!styleConfig.styleJson.isNullOrBlank()) {
                    Style.Builder().fromJson(styleConfig.styleJson)
                } else {
                    Style.Builder().fromUri(styleConfig.styleUrl)
                }
                map.setStyle(builder) { style ->
                    ensureNocturneLayers(style, styleConfig.isDark)
                    loadedStyle = style
                    currentOnTileStateChanged(MapTileLoadState.READY, null)
                }
            } catch (t: Throwable) {
                currentOnTileStateChanged(
                    MapTileLoadState.TILE_ERROR,
                    t.message ?: "Unable to initialize OpenStreetMap style."
                )
            }
        }
    }

    LaunchedEffect(activeStyleSignature, loadedStyle) {
        if (activeStyleSignature != null && loadedStyle == null) {
            delay(15_000L)
            if (loadedStyle == null) {
                currentOnTileStateChanged(
                    MapTileLoadState.TILE_ERROR,
                    "Map style timed out; tiles unavailable offline."
                )
            }
        }
    }

    // Keep MapLibre built-in attribution badge positioned cleanly above bottom ETA sheet
    LaunchedEffect(mapLibreMap, bottomPadPx, styleConfig.isDark) {
        val map = mapLibreMap ?: return@LaunchedEffect
        map.uiSettings.setAttributionMargins(attrLeftPx, 0, 0, bottomPadPx)
        map.uiSettings.setAttributionTintColor(
            if (styleConfig.isDark) Color.parseColor("#9DB0C4") else Color.parseColor("#5B6B80")
        )
    }

    val routeSplit = remember(
        validVehicleLat,
        validVehicleLon,
        verifiedPolylinePoints,
        originPoint
    ) {
        LiveMapGeometry.splitRouteProgress(
            vehicleLat = validVehicleLat,
            vehicleLon = validVehicleLon,
            verifiedPolylinePoints = verifiedPolylinePoints,
            explicitOriginPoint = originPoint
        )
    }

    val progressFraction = animProgress.value.toDouble().coerceIn(0.0, 1.0)
    val displayLat = if (hasInitializedAnimCoords && animFromLat != null && animToLat != null) {
        animFromLat!! + ((animToLat!! - animFromLat!!) * progressFraction)
    } else {
        validVehicleLat
    }
    val displayLon = if (hasInitializedAnimCoords && animFromLon != null && animToLon != null) {
        animFromLon!! + ((animToLon!! - animFromLon!!) * progressFraction)
    } else {
        validVehicleLon
    }
    val displayBearing = LiveMapGeometry.normalizeDegrees(animatedBearing.value)

    LaunchedEffect(
        loadedStyle,
        styleConfig.isDark,
        displayLat,
        displayLon,
        vehicleAccuracyMeters,
        isVehicleStationary,
        routeSplit,
        destLat,
        destLon,
        transportMode,
        resolvedHeading.isReliable,
        displayBearing,
        hasFreshGps,
        isConfirmedDeviation,
        currentCameraZoom
    ) {
        val style = loadedStyle ?: return@LaunchedEffect
        updateNocturneOverlays(
            style = style,
            isDarkMap = styleConfig.isDark,
            vehicleLat = displayLat,
            vehicleLon = displayLon,
            accuracyMeters = vehicleAccuracyMeters,
            isStationary = isVehicleStationary,
            routeSplit = routeSplit,
            destLat = destLat,
            destLon = destLon,
            transportMode = transportMode,
            showReliableHeading = resolvedHeading.isReliable,
            bearingDegrees = displayBearing,
            hasFreshGps = hasFreshGps,
            isConfirmedDeviation = isConfirmedDeviation,
            zoomLevel = currentCameraZoom
        )
    }

    // Initial corridor framing or live vehicle focus
    LaunchedEffect(
        mapLibreMap,
        hasAppliedInitialCamera,
        validVehicleLat,
        validVehicleLon,
        verifiedPolylinePoints.size
    ) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (!hasAppliedInitialCamera) {
            if (validVehicleLat != null && validVehicleLon != null) {
                map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(validVehicleLat, validVehicleLon), 14.5))
                lastFollowedLat = validVehicleLat
                lastFollowedLon = validVehicleLon
                hasAppliedInitialCamera = true
            } else {
                val corridorPts = buildList {
                    routeSplit.originPoint?.let { add(LatLng(it.first, it.second)) }
                    verifiedPolylinePoints.forEach { add(LatLng(it.first, it.second)) }
                    if (GeoMath.isValidCoordinate(destLat, destLon)) {
                        add(LatLng(destLat, destLon))
                    }
                }
                if (corridorPts.size >= 2) {
                    val builder = LatLngBounds.Builder()
                    corridorPts.forEach { builder.include(it) }
                    try {
                        map.moveCamera(
                            CameraUpdateFactory.newLatLngBounds(
                                builder.build(),
                                sidePadPx,
                                topPadPx,
                                sidePadPx,
                                bottomPadPx
                            )
                        )
                        hasAppliedInitialCamera = true
                    } catch (_: Throwable) {
                        map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(destLat, destLon), 12.2))
                        hasAppliedInitialCamera = true
                    }
                } else if (GeoMath.isValidCoordinate(destLat, destLon)) {
                    map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(destLat, destLon), 12.2))
                    hasAppliedInitialCamera = true
                }
            }
        }
    }

    // Smooth camera follow with stationary jitter suppression
    LaunchedEffect(mapLibreMap, followVehicle, validVehicleLat, validVehicleLon) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (!followVehicle) return@LaunchedEffect
        if (validVehicleLat != null && validVehicleLon != null &&
            LiveMapGeometry.shouldAnimateCameraToFix(lastFollowedLat, lastFollowedLon, validVehicleLat, validVehicleLon)
        ) {
            val targetZoom = maxOf(currentCameraZoom, 13.8).coerceAtMost(16.8)
            map.animateCamera(
                CameraUpdateFactory.newLatLngZoom(LatLng(validVehicleLat, validVehicleLon), targetZoom),
                750
            )
            lastFollowedLat = validVehicleLat
            lastFollowedLon = validVehicleLon
        }
    }

    LaunchedEffect(recenterTrigger) {
        if (recenterTrigger == 0) return@LaunchedEffect
        val map = mapLibreMap ?: return@LaunchedEffect
        if (validVehicleLat != null && validVehicleLon != null) {
            val targetZoom = maxOf(currentCameraZoom, 14.5).coerceAtMost(16.8)
            map.animateCamera(
                CameraUpdateFactory.newLatLngZoom(LatLng(validVehicleLat, validVehicleLon), targetZoom),
                600
            )
            lastFollowedLat = validVehicleLat
            lastFollowedLon = validVehicleLon
        } else {
            val corridorPts = buildList {
                routeSplit.originPoint?.let { add(LatLng(it.first, it.second)) }
                verifiedPolylinePoints.forEach { add(LatLng(it.first, it.second)) }
                if (GeoMath.isValidCoordinate(destLat, destLon)) {
                    add(LatLng(destLat, destLon))
                }
            }
            if (corridorPts.size >= 2) {
                val builder = LatLngBounds.Builder()
                corridorPts.forEach { builder.include(it) }
                try {
                    map.animateCamera(
                        CameraUpdateFactory.newLatLngBounds(
                            builder.build(),
                            sidePadPx,
                            topPadPx,
                            sidePadPx,
                            bottomPadPx
                        ),
                        600
                    )
                } catch (_: Throwable) {}
            } else if (GeoMath.isValidCoordinate(destLat, destLon)) {
                map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(destLat, destLon), 12.5), 600)
            }
        }
    }

    LaunchedEffect(zoomInTrigger) {
        if (zoomInTrigger == 0) return@LaunchedEffect
        mapLibreMap?.animateCamera(CameraUpdateFactory.zoomIn(), 240)
    }

    LaunchedEffect(zoomOutTrigger) {
        if (zoomOutTrigger == 0) return@LaunchedEffect
        mapLibreMap?.animateCamera(CameraUpdateFactory.zoomOut(), 240)
    }

    LaunchedEffect(resetBearingTrigger) {
        if (resetBearingTrigger == 0) return@LaunchedEffect
        val map = mapLibreMap ?: return@LaunchedEffect
        val resetPos = CameraPosition.Builder(map.cameraPosition)
            .bearing(0.0)
            .build()
        map.animateCamera(CameraUpdateFactory.newCameraPosition(resetPos), 420)
    }

    AndroidView(
        modifier = modifier,
        factory = {
            mapView.apply {
                getMapAsync { map ->
                    map.setTileCacheEnabled(true)
                    map.setMinZoomPreference(2.5)
                    map.setMaxZoomPreference(18.5)
                    map.uiSettings.apply {
                        isAttributionEnabled = true
                        isLogoEnabled = false
                        isCompassEnabled = false
                        isRotateGesturesEnabled = true
                        isScrollGesturesEnabled = true
                        isZoomGesturesEnabled = true
                        isTiltGesturesEnabled = false
                        setAttributionMargins(attrLeftPx, 0, 0, bottomPadPx)
                    }
                    map.addOnCameraMoveStartedListener { reason ->
                        if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                            currentOnUserPan()
                        }
                    }
                    map.addOnCameraMoveListener {
                        currentOnCameraBearingChanged(map.cameraPosition.bearing.toFloat())
                    }
                    map.addOnCameraIdleListener {
                        currentCameraZoom = map.cameraPosition.zoom
                        currentOnCameraBearingChanged(map.cameraPosition.bearing.toFloat())
                    }
                    mapLibreMap = map
                }
            }
        }
    )
}

private fun ensureNocturneLayers(style: Style, isDarkMap: Boolean) {
    // 1. Accuracy Halo
    if (style.getSource(ACCURACY_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(ACCURACY_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(ACCURACY_FILL_LAYER_ID) == null) {
        style.addLayer(
            FillLayer(ACCURACY_FILL_LAYER_ID, ACCURACY_SOURCE_ID).withProperties(
                PropertyFactory.fillColor(Color.parseColor("#38BDF8")),
                PropertyFactory.fillOpacity(0.14f)
            )
        )
    }
    if (style.getLayer(ACCURACY_BORDER_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(ACCURACY_BORDER_LAYER_ID, ACCURACY_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(Color.parseColor("#38BDF8")),
                PropertyFactory.lineWidth(1.2f),
                PropertyFactory.lineOpacity(0.45f)
            )
        )
    }

    // 2. Layered Traveled Corridor
    if (style.getSource(ROUTE_TRAVELED_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(ROUTE_TRAVELED_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(ROUTE_TRAVELED_CASING_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(ROUTE_TRAVELED_CASING_LAYER_ID, ROUTE_TRAVELED_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(Color.parseColor(if (isDarkMap) "#07121E" else "#94A3B8")),
                PropertyFactory.lineWidth(5.5f),
                PropertyFactory.lineOpacity(0.55f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
    }
    if (style.getLayer(ROUTE_TRAVELED_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(ROUTE_TRAVELED_LAYER_ID, ROUTE_TRAVELED_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(Color.parseColor(if (isDarkMap) "#3B546E" else "#CBD5E1")),
                PropertyFactory.lineWidth(3.2f),
                PropertyFactory.lineOpacity(0.8f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
    }

    // 3. Layered Active Remaining Corridor (Outer casing + Crisp inner line)
    if (style.getSource(ROUTE_REMAINING_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(ROUTE_REMAINING_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(ROUTE_REMAINING_CASING_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(ROUTE_REMAINING_CASING_LAYER_ID, ROUTE_REMAINING_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(Color.parseColor("#0C2A47")),
                PropertyFactory.lineWidth(8.0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
    }
    if (style.getLayer(ROUTE_REMAINING_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(ROUTE_REMAINING_LAYER_ID, ROUTE_REMAINING_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(Color.parseColor("#F4B942")),
                PropertyFactory.lineWidth(4.5f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
    }

    // 4. Origin Pin
    if (style.getSource(ORIGIN_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(ORIGIN_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(ORIGIN_RING_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(ORIGIN_RING_LAYER_ID, ORIGIN_SOURCE_ID).withProperties(
                PropertyFactory.circleColor(Color.parseColor("#56A67A")),
                PropertyFactory.circleRadius(7.0f),
                PropertyFactory.circleStrokeColor(Color.WHITE),
                PropertyFactory.circleStrokeWidth(2.2f)
            )
        )
    }
    if (style.getLayer(ORIGIN_CENTER_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(ORIGIN_CENTER_LAYER_ID, ORIGIN_SOURCE_ID).withProperties(
                PropertyFactory.circleColor(Color.WHITE),
                PropertyFactory.circleRadius(2.4f)
            )
        )
    }

    // 5. Destination Swiss Beacon
    if (style.getSource(DEST_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(DEST_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(DEST_HALO_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(DEST_HALO_LAYER_ID, DEST_SOURCE_ID).withProperties(
                PropertyFactory.circleColor(Color.parseColor("#C95C5C")),
                PropertyFactory.circleOpacity(0.22f),
                PropertyFactory.circleRadius(14.5f)
            )
        )
    }
    if (style.getLayer(DEST_RING_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(DEST_RING_LAYER_ID, DEST_SOURCE_ID).withProperties(
                PropertyFactory.circleColor(Color.parseColor("#C95C5C")),
                PropertyFactory.circleRadius(8.5f),
                PropertyFactory.circleStrokeColor(Color.WHITE),
                PropertyFactory.circleStrokeWidth(2.5f)
            )
        )
    }
    if (style.getLayer(DEST_CENTER_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(DEST_CENTER_LAYER_ID, DEST_SOURCE_ID).withProperties(
                PropertyFactory.circleColor(Color.parseColor("#0C2A47")),
                PropertyFactory.circleRadius(3.0f)
            )
        )
    }

    // 6. Directional Heading Beam Cone & Chevron
    if (style.getSource(HEADING_CONE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(HEADING_CONE_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(HEADING_CONE_LAYER_ID) == null) {
        style.addLayer(
            FillLayer(HEADING_CONE_LAYER_ID, HEADING_CONE_SOURCE_ID).withProperties(
                PropertyFactory.fillColor(Color.parseColor("#1D8FE1")),
                PropertyFactory.fillOpacity(0.28f)
            )
        )
    }
    if (style.getSource(HEADING_ARROW_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(HEADING_ARROW_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(HEADING_ARROW_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(HEADING_ARROW_LAYER_ID, HEADING_ARROW_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(Color.parseColor("#F4B942")),
                PropertyFactory.lineWidth(2.6f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
    }

    // 7. Directional Live Navigation Puck
    if (style.getSource(VEHICLE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(VEHICLE_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(VEHICLE_COLLAR_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(VEHICLE_COLLAR_LAYER_ID, VEHICLE_SOURCE_ID).withProperties(
                PropertyFactory.circleColor(Color.WHITE),
                PropertyFactory.circleRadius(10.0f)
            )
        )
    }
    if (style.getLayer(VEHICLE_PUCK_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(VEHICLE_PUCK_LAYER_ID, VEHICLE_SOURCE_ID).withProperties(
                PropertyFactory.circleColor(Color.parseColor("#1D8FE1")),
                PropertyFactory.circleRadius(7.5f)
            )
        )
    }
    if (style.getLayer(VEHICLE_CORE_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(VEHICLE_CORE_LAYER_ID, VEHICLE_SOURCE_ID).withProperties(
                PropertyFactory.circleColor(Color.WHITE),
                PropertyFactory.circleRadius(2.4f)
            )
        )
    }
}

private fun updateNocturneOverlays(
    style: Style,
    isDarkMap: Boolean,
    vehicleLat: Double?,
    vehicleLon: Double?,
    accuracyMeters: Float,
    isStationary: Boolean,
    routeSplit: RouteVisualSplit,
    destLat: Double,
    destLon: Double,
    transportMode: String,
    showReliableHeading: Boolean,
    bearingDegrees: Float,
    hasFreshGps: Boolean,
    isConfirmedDeviation: Boolean,
    zoomLevel: Double
) {
    // 1. Traveled & Remaining Verified Route Polylines
    val traveledFeatures = if (routeSplit.traveledPoints.size >= 2) {
        val pts = routeSplit.traveledPoints.map { Point.fromLngLat(it.second, it.first) }
        arrayOf(Feature.fromGeometry(LineString.fromLngLats(pts)))
    } else {
        emptyArray()
    }
    style.getSourceAs<GeoJsonSource>(ROUTE_TRAVELED_SOURCE_ID)
        ?.setGeoJson(FeatureCollection.fromFeatures(traveledFeatures))

    val remainingFeatures = if (routeSplit.remainingPoints.size >= 2) {
        val pts = routeSplit.remainingPoints.map { Point.fromLngLat(it.second, it.first) }
        arrayOf(Feature.fromGeometry(LineString.fromLngLats(pts)))
    } else {
        emptyArray()
    }
    style.getSourceAs<GeoJsonSource>(ROUTE_REMAINING_SOURCE_ID)
        ?.setGeoJson(FeatureCollection.fromFeatures(remainingFeatures))

    val isTrain = transportMode.equals("TRAIN", ignoreCase = true)
    val routeCasingHex = when {
        isConfirmedDeviation -> "#6E2323"
        isTrain -> "#1D4A35"
        isDarkMap -> "#071422"
        else -> "#0C2A47"
    }
    val routeCoreHex = when {
        isConfirmedDeviation -> if (isDarkMap) "#E07A7A" else "#C95C5C"
        isTrain -> "#56A67A"
        else -> "#F4B942"
    }
    style.getLayerAs<LineLayer>(ROUTE_REMAINING_CASING_LAYER_ID)?.setProperties(
        PropertyFactory.lineColor(Color.parseColor(routeCasingHex))
    )
    style.getLayerAs<LineLayer>(ROUTE_REMAINING_LAYER_ID)?.setProperties(
        PropertyFactory.lineColor(Color.parseColor(routeCoreHex))
    )

    // 2. Origin & Destination pins
    val originFeatures = routeSplit.originPoint?.let { orig ->
        arrayOf(Feature.fromGeometry(Point.fromLngLat(orig.second, orig.first)))
    } ?: emptyArray()
    style.getSourceAs<GeoJsonSource>(ORIGIN_SOURCE_ID)
        ?.setGeoJson(FeatureCollection.fromFeatures(originFeatures))

    val destFeatures = if (GeoMath.isValidCoordinate(destLat, destLon)) {
        arrayOf(Feature.fromGeometry(Point.fromLngLat(destLon, destLat)))
    } else {
        emptyArray()
    }
    style.getSourceAs<GeoJsonSource>(DEST_SOURCE_ID)
        ?.setGeoJson(FeatureCollection.fromFeatures(destFeatures))

    // 3. Directional Live Puck, Meter-Scaled Accuracy Halo & Reliable Bearing Beam
    if (vehicleLat != null && vehicleLon != null && GeoMath.isValidCoordinate(vehicleLat, vehicleLon)) {
        val vehiclePoint = Point.fromLngLat(vehicleLon, vehicleLat)
        style.getSourceAs<GeoJsonSource>(VEHICLE_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(arrayOf(Feature.fromGeometry(vehiclePoint))))

        val isWeakAccuracy = accuracyMeters > 50f
        val puckHex = when {
            !hasFreshGps -> "#F4B942"
            isWeakAccuracy -> "#F4B942"
            isStationary -> "#5E8DBD"
            else -> "#1D8FE1"
        }
        val puckColor = Color.parseColor(puckHex)
        style.getLayerAs<CircleLayer>(VEHICLE_PUCK_LAYER_ID)?.setProperties(
            PropertyFactory.circleColor(puckColor)
        )

        val ring = LiveMapGeometry.buildAccuracyCirclePolygon(vehicleLat, vehicleLon, accuracyMeters)
        val accuracyFeatures = if (ring.size >= 4) {
            val lngLats = ring.map { Point.fromLngLat(it.second, it.first) }
            arrayOf(Feature.fromGeometry(Polygon.fromLngLats(listOf(lngLats))))
        } else {
            emptyArray()
        }
        style.getSourceAs<GeoJsonSource>(ACCURACY_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(accuracyFeatures))
        style.getLayerAs<FillLayer>(ACCURACY_FILL_LAYER_ID)?.setProperties(
            PropertyFactory.fillColor(puckColor),
            PropertyFactory.fillOpacity(if (!hasFreshGps || isWeakAccuracy) 0.18f else 0.12f)
        )
        style.getLayerAs<LineLayer>(ACCURACY_BORDER_LAYER_ID)?.setProperties(
            PropertyFactory.lineColor(puckColor)
        )

        if (showReliableHeading) {
            val stepDeg = (0.048 / 2.0.pow((zoomLevel - 10.0).coerceIn(-3.0, 6.0))).coerceIn(0.00045, 0.25)
            val cosLat = cos(Math.toRadians(vehicleLat)).coerceAtLeast(0.15)
            val leftConeRad = Math.toRadians((bearingDegrees - 26.0))
            val rightConeRad = Math.toRadians((bearingDegrees + 26.0))
            val centerRad = Math.toRadians(bearingDegrees.toDouble())

            val coneLeft = Point.fromLngLat(
                vehicleLon + (stepDeg * 1.35 * sin(leftConeRad)) / cosLat,
                vehicleLat + stepDeg * 1.35 * cos(leftConeRad)
            )
            val coneRight = Point.fromLngLat(
                vehicleLon + (stepDeg * 1.35 * sin(rightConeRad)) / cosLat,
                vehicleLat + stepDeg * 1.35 * cos(rightConeRad)
            )
            val tipPoint = Point.fromLngLat(
                vehicleLon + (stepDeg * sin(centerRad)) / cosLat,
                vehicleLat + stepDeg * cos(centerRad)
            )
            val leftWingRad = Math.toRadians((bearingDegrees - 142.0))
            val rightWingRad = Math.toRadians((bearingDegrees + 142.0))
            val wingDeg = stepDeg * 0.40
            val leftArrow = Point.fromLngLat(
                tipPoint.longitude() + (wingDeg * sin(leftWingRad)) / cosLat,
                tipPoint.latitude() + wingDeg * cos(leftWingRad)
            )
            val rightArrow = Point.fromLngLat(
                tipPoint.longitude() + (wingDeg * sin(rightWingRad)) / cosLat,
                tipPoint.latitude() + wingDeg * cos(rightWingRad)
            )

            style.getSourceAs<GeoJsonSource>(HEADING_CONE_SOURCE_ID)?.setGeoJson(
                FeatureCollection.fromFeatures(
                    arrayOf(Feature.fromGeometry(Polygon.fromLngLats(listOf(listOf(vehiclePoint, coneLeft, coneRight, vehiclePoint)))))
                )
            )
            style.getSourceAs<GeoJsonSource>(HEADING_ARROW_SOURCE_ID)?.setGeoJson(
                FeatureCollection.fromFeatures(
                    arrayOf(Feature.fromGeometry(LineString.fromLngLats(listOf(leftArrow, tipPoint, rightArrow))))
                )
            )
        } else {
            style.getSourceAs<GeoJsonSource>(HEADING_CONE_SOURCE_ID)
                ?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
            style.getSourceAs<GeoJsonSource>(HEADING_ARROW_SOURCE_ID)
                ?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
        }
    } else {
        style.getSourceAs<GeoJsonSource>(VEHICLE_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
        style.getSourceAs<GeoJsonSource>(ACCURACY_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
        style.getSourceAs<GeoJsonSource>(HEADING_CONE_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
        style.getSourceAs<GeoJsonSource>(HEADING_ARROW_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
    }
}
