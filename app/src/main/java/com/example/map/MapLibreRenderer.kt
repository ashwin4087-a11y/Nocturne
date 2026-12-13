package com.example.map

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.sin

object MapLibreInitializer {
    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context, userAgent: String): Boolean {
        if (initialized) return true
        return synchronized(this) {
            if (initialized) return true
            try {
                val client = OkHttpClient.Builder()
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
                MapLibre.getInstance(context.applicationContext)
                initialized = true
                true
            } catch (t: Throwable) {
                false
            }
        }
    }
}

private const val ROUTE_SOURCE_ID = "nocturne-route-source"
private const val ROUTE_LAYER_ID = "nocturne-route-layer"
private const val DEST_SOURCE_ID = "nocturne-dest-source"
private const val DEST_LAYER_ID = "nocturne-dest-layer"
private const val VEHICLE_HALO_LAYER_ID = "nocturne-vehicle-halo-layer"
private const val VEHICLE_SOURCE_ID = "nocturne-vehicle-source"
private const val VEHICLE_LAYER_ID = "nocturne-vehicle-layer"
private const val HEADING_SOURCE_ID = "nocturne-heading-source"
private const val HEADING_LAYER_ID = "nocturne-heading-layer"

/**
 * Pure presentation renderer backed by MapLibre Native Android.
 * Displays verified route geometry, destination marker, live GPS marker, and vehicle heading
 * without calculating journey intelligence.
 */
@Composable
fun MapLibreRenderer(
    styleConfig: MapStyleConfig,
    userAgent: String,
    vehicleLat: Double?,
    vehicleLon: Double?,
    destLat: Double,
    destLon: Double,
    verifiedPolylinePoints: List<Pair<Double, Double>>,
    bearingDegrees: Float,
    hasFreshGps: Boolean,
    isConfirmedDeviation: Boolean,
    followVehicle: Boolean,
    onUserPan: () -> Unit,
    onMapLoadFailed: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val currentOnUserPan by rememberUpdatedState(onUserPan)
    val currentOnMapLoadFailed by rememberUpdatedState(onMapLoadFailed)

    val isReady = remember(context, userAgent) {
        MapLibreInitializer.ensureInitialized(context, userAgent)
    }

    if (!isReady) {
        LaunchedEffect(Unit) {
            currentOnMapLoadFailed("MapLibre native runtime unavailable in this environment.")
        }
        return
    }

    var mapLibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var loadedStyle by remember { mutableStateOf<Style?>(null) }
    var activeStyleUrl by remember { mutableStateOf<String?>(null) }

    val mapView = remember {
        MapView(context).apply {
            onCreate(Bundle())
            addOnDidFailLoadingMapListener { errorMessage ->
                currentOnMapLoadFailed(errorMessage.ifBlank { "Unable to load vector map tiles." })
            }
        }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onDestroy()
        }
    }

    // Apply or switch light/dark style when URL changes
    LaunchedEffect(mapLibreMap, styleConfig.styleUrl) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (activeStyleUrl != styleConfig.styleUrl) {
            loadedStyle = null
            activeStyleUrl = styleConfig.styleUrl
            map.setStyle(Style.Builder().fromUri(styleConfig.styleUrl)) { style ->
                ensureNocturneLayers(style)
                loadedStyle = style
            }
        }
    }

    // Synchronize GeoJSON overlays whenever telemetry or verified route geometry updates
    LaunchedEffect(
        loadedStyle,
        vehicleLat,
        vehicleLon,
        destLat,
        destLon,
        verifiedPolylinePoints,
        bearingDegrees,
        hasFreshGps,
        isConfirmedDeviation
    ) {
        val style = loadedStyle ?: return@LaunchedEffect
        updateNocturneOverlays(
            style = style,
            vehicleLat = vehicleLat,
            vehicleLon = vehicleLon,
            destLat = destLat,
            destLon = destLon,
            verifiedPolylinePoints = verifiedPolylinePoints,
            bearingDegrees = bearingDegrees,
            hasFreshGps = hasFreshGps,
            isConfirmedDeviation = isConfirmedDeviation
        )
    }

    // Camera follow mode
    LaunchedEffect(mapLibreMap, followVehicle, vehicleLat, vehicleLon, destLat, destLon) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (followVehicle) {
            val target = if (vehicleLat != null && vehicleLon != null) {
                LatLng(vehicleLat, vehicleLon)
            } else {
                LatLng(destLat, destLon)
            }
            val zoom = if (vehicleLat != null && vehicleLon != null) 12.5 else 10.5
            map.animateCamera(CameraUpdateFactory.newLatLngZoom(target, zoom), 700)
        }
    }

    AndroidView(
        modifier = modifier,
        factory = {
            mapView.apply {
                getMapAsync { map ->
                    map.uiSettings.apply {
                        isAttributionEnabled = true
                        isLogoEnabled = true
                        isCompassEnabled = false
                        isRotateGesturesEnabled = true
                        isScrollGesturesEnabled = true
                        isZoomGesturesEnabled = true
                        isTiltGesturesEnabled = false
                    }
                    map.addOnCameraMoveStartedListener { reason ->
                        if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                            currentOnUserPan()
                        }
                    }
                    val initialTarget = if (vehicleLat != null && vehicleLon != null) {
                        LatLng(vehicleLat, vehicleLon)
                    } else {
                        LatLng(destLat, destLon)
                    }
                    map.moveCamera(CameraUpdateFactory.newLatLngZoom(initialTarget, 11.5))
                    mapLibreMap = map
                }
            }
        }
    )
}

private fun ensureNocturneLayers(style: Style) {
    if (style.getSource(ROUTE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(ROUTE_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(ROUTE_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(ROUTE_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(Color.parseColor("#F4B942")),
                PropertyFactory.lineWidth(4.5f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
    }

    if (style.getSource(DEST_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(DEST_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(DEST_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(DEST_LAYER_ID, DEST_SOURCE_ID).withProperties(
                PropertyFactory.circleColor(Color.parseColor("#E53935")),
                PropertyFactory.circleRadius(7.5f),
                PropertyFactory.circleStrokeColor(Color.WHITE),
                PropertyFactory.circleStrokeWidth(2.5f)
            )
        )
    }

    if (style.getSource(HEADING_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(HEADING_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(HEADING_LAYER_ID) == null) {
        style.addLayer(
            LineLayer(HEADING_LAYER_ID, HEADING_SOURCE_ID).withProperties(
                PropertyFactory.lineColor(Color.parseColor("#FFD54F")),
                PropertyFactory.lineWidth(3.0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND)
            )
        )
    }

    if (style.getSource(VEHICLE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(VEHICLE_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(VEHICLE_HALO_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(VEHICLE_HALO_LAYER_ID, VEHICLE_SOURCE_ID).withProperties(
                PropertyFactory.circleColor(Color.parseColor("#29B6F6")),
                PropertyFactory.circleOpacity(0.24f),
                PropertyFactory.circleRadius(14.0f)
            )
        )
    }
    if (style.getLayer(VEHICLE_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(VEHICLE_LAYER_ID, VEHICLE_SOURCE_ID).withProperties(
                PropertyFactory.circleColor(Color.parseColor("#29B6F6")),
                PropertyFactory.circleRadius(7.0f),
                PropertyFactory.circleStrokeColor(Color.WHITE),
                PropertyFactory.circleStrokeWidth(2.5f)
            )
        )
    }
}

private fun updateNocturneOverlays(
    style: Style,
    vehicleLat: Double?,
    vehicleLon: Double?,
    destLat: Double,
    destLon: Double,
    verifiedPolylinePoints: List<Pair<Double, Double>>,
    bearingDegrees: Float,
    hasFreshGps: Boolean,
    isConfirmedDeviation: Boolean
) {
    // 1. Verified route geometry (never fabricate when empty)
    val routeFeatures = if (verifiedPolylinePoints.size >= 2) {
        val points = verifiedPolylinePoints.map { Point.fromLngLat(it.second, it.first) }
        arrayOf(Feature.fromGeometry(LineString.fromLngLats(points)))
    } else {
        emptyArray()
    }
    style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE_ID)
        ?.setGeoJson(FeatureCollection.fromFeatures(routeFeatures))
    style.getLayerAs<LineLayer>(ROUTE_LAYER_ID)?.setProperties(
        PropertyFactory.lineColor(
            Color.parseColor(if (isConfirmedDeviation) "#E53935" else "#F4B942")
        )
    )

    // 2. Destination marker
    val destFeature = Feature.fromGeometry(Point.fromLngLat(destLon, destLat))
    style.getSourceAs<GeoJsonSource>(DEST_SOURCE_ID)
        ?.setGeoJson(FeatureCollection.fromFeatures(arrayOf(destFeature)))

    // 3. Vehicle marker & heading vector (only plotted when real GPS coordinates exist)
    if (vehicleLat != null && vehicleLon != null) {
        val vehiclePoint = Point.fromLngLat(vehicleLon, vehicleLat)
        style.getSourceAs<GeoJsonSource>(VEHICLE_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(arrayOf(Feature.fromGeometry(vehiclePoint))))

        val markerHex = if (hasFreshGps) "#29B6F6" else "#FFB300"
        style.getLayerAs<CircleLayer>(VEHICLE_HALO_LAYER_ID)?.setProperties(
            PropertyFactory.circleColor(Color.parseColor(markerHex))
        )
        style.getLayerAs<CircleLayer>(VEHICLE_LAYER_ID)?.setProperties(
            PropertyFactory.circleColor(Color.parseColor(markerHex))
        )

        val headingFeatures = if (hasFreshGps) {
            val bearingRad = Math.toRadians(bearingDegrees.toDouble())
            val dLat = 0.012 * cos(bearingRad)
            val cosLat = cos(Math.toRadians(vehicleLat)).coerceAtLeast(0.15)
            val dLon = (0.012 * sin(bearingRad)) / cosLat
            val tipPoint = Point.fromLngLat(vehicleLon + dLon, vehicleLat + dLat)
            arrayOf(Feature.fromGeometry(LineString.fromLngLats(listOf(vehiclePoint, tipPoint))))
        } else {
            emptyArray()
        }
        style.getSourceAs<GeoJsonSource>(HEADING_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(headingFeatures))
    } else {
        style.getSourceAs<GeoJsonSource>(VEHICLE_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
        style.getSourceAs<GeoJsonSource>(HEADING_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
    }
}
