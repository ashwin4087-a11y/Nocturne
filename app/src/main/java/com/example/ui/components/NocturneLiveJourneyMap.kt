package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.JourneyEntity
import com.example.data.model.RouteDeviationState
import com.example.engine.GeoMath
import com.example.map.HeadingSource
import com.example.map.LiveMapGeometry
import com.example.map.MapDataProvider
import com.example.map.MapLibreRenderer
import com.example.map.MapTileLoadState
import com.example.map.OpenFreeMapDataProvider
import com.example.map.ResolvedVehicleHeading
import com.example.ui.theme.NocturneTheme
import kotlin.math.cos
import kotlin.math.sin

/**
 * Full-bleed live navigation map powered by MapLibre Native Android and OpenStreetMap vector data,
 * featuring NOCTURNE Swiss-Utility Light/Dark cartography, layered cased routes, directional
 * navigation puck with meter-scaled accuracy halo, circular floating controls (Compass, Layers,
 * Recenter, Zoom), and honest offline radar fallback.
 */
@Composable
fun NocturneLiveJourneyMap(
    journey: JourneyEntity,
    polylinePoints: List<Pair<Double, Double>>,
    modifier: Modifier = Modifier,
    vehicleHeading: ResolvedVehicleHeading = ResolvedVehicleHeading(null, false, HeadingSource.NONE),
    originPoint: Pair<Double, Double>? = null,
    topOverlayPadding: Dp = 12.dp,
    bottomOverlayPadding: Dp = 12.dp,
    showEmbeddedHudBar: Boolean = false,
    mapDataProvider: MapDataProvider = remember { OpenFreeMapDataProvider() }
) {
    val colors = NocturneTheme.colors

    var followVehicle by rememberSaveable { mutableStateOf(true) }
    var forceRadarCanvas by rememberSaveable { mutableStateOf(false) }
    var tileLoadState by remember { mutableStateOf(MapTileLoadState.LOADING_STYLE) }
    var mapLoadError by remember { mutableStateOf<String?>(null) }
    var retryGeneration by remember { mutableIntStateOf(0) }
    var recenterTrigger by remember { mutableIntStateOf(0) }
    var zoomInTrigger by remember { mutableIntStateOf(0) }
    var zoomOutTrigger by remember { mutableIntStateOf(0) }
    var resetBearingTrigger by remember { mutableIntStateOf(0) }
    var cameraBearingDegrees by remember { mutableFloatStateOf(0f) }
    var radarZoomScale by remember { mutableFloatStateOf(1f) }

    val styleConfig = remember(colors.isDark, mapDataProvider) {
        mapDataProvider.getStyleConfig(colors.isDark)
    }

    val vehicleLat = journey.lastKnownLat?.takeIf { GeoMath.isValidCoordinate(it, journey.lastKnownLon ?: Double.NaN) }
    val vehicleLon = journey.lastKnownLon?.takeIf { vehicleLat != null && GeoMath.isValidCoordinate(vehicleLat, it) }
    val hasKnownFix = vehicleLat != null && vehicleLon != null && journey.lastFixTimestamp > 0L
    val hasFreshGps = hasKnownFix && !journey.gpsStale
    val isTrain = journey.transportMode.equals("TRAIN", ignoreCase = true)
    val isVerifiedGeometry = polylinePoints.size >= 2 && journey.routeDistanceSource == "MAPPED_ROUTE"
    val verifiedPolyline = if (isVerifiedGeometry) polylinePoints else emptyList()
    val isConfirmedDeviation = journey.deviationState == RouteDeviationState.CONFIRMED_DEVIATION.name
    val effectiveOrigin = originPoint ?: verifiedPolyline.firstOrNull()

    val routeStatusText = when {
        isConfirmedDeviation -> "Off expected corridor"
        isVerifiedGeometry && isTrain -> "Verified rail track"
        isVerifiedGeometry -> "Estimated road corridor"
        isTrain -> "Rail geometry unavailable"
        else -> "Corridor estimate (${journey.routeCircuityFactor}x)"
    }

    val routeStatusTone = when {
        isConfirmedDeviation -> NocturneTone.ERROR
        isVerifiedGeometry && isTrain -> NocturneTone.SUCCESS
        isVerifiedGeometry -> NocturneTone.WARNING
        else -> NocturneTone.NEUTRAL
    }

    val showMapLibre = !forceRadarCanvas && mapLoadError == null

    Box(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 320.dp)
            .testTag("live_journey_map_container")
    ) {
        if (showMapLibre) {
            key(retryGeneration) {
                MapLibreRenderer(
                    styleConfig = styleConfig,
                    userAgent = mapDataProvider.getUserAgent(),
                    vehicleLat = vehicleLat,
                    vehicleLon = vehicleLon,
                    vehicleAccuracyMeters = journey.lastKnownAccuracyMeters,
                    isVehicleStationary = journey.isVehicleStationary,
                    originPoint = effectiveOrigin,
                    destLat = journey.destinationLat,
                    destLon = journey.destinationLon,
                    verifiedPolylinePoints = verifiedPolyline,
                    transportMode = journey.transportMode,
                    resolvedHeading = vehicleHeading,
                    hasFreshGps = hasFreshGps,
                    isConfirmedDeviation = isConfirmedDeviation,
                    followVehicle = followVehicle,
                    recenterTrigger = recenterTrigger,
                    zoomInTrigger = zoomInTrigger,
                    zoomOutTrigger = zoomOutTrigger,
                    resetBearingTrigger = resetBearingTrigger,
                    topContentPadding = topOverlayPadding + 44.dp,
                    bottomContentPadding = bottomOverlayPadding + if (showEmbeddedHudBar) 64.dp else 16.dp,
                    onCameraBearingChanged = { bearing -> cameraBearingDegrees = bearing },
                    onUserPan = { followVehicle = false },
                    onTileStateChanged = { state, errorMsg ->
                        tileLoadState = state
                        if (state == MapTileLoadState.TILE_ERROR) {
                            mapLoadError = errorMsg ?: "Map tiles unavailable offline."
                        } else if (state == MapTileLoadState.READY) {
                            mapLoadError = null
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("maplibre_map_view")
                )
            }
        } else {
            AnalogVectorRadarCanvas(
                vehicleLat = vehicleLat,
                vehicleLon = vehicleLon,
                accuracyMeters = journey.lastKnownAccuracyMeters,
                originPoint = effectiveOrigin,
                destLat = journey.destinationLat,
                destLon = journey.destinationLon,
                polylinePoints = verifiedPolyline,
                resolvedHeading = vehicleHeading,
                followVehicle = followVehicle,
                externalZoomScale = radarZoomScale,
                recenterTrigger = recenterTrigger,
                isDark = colors.isDark,
                onUserPan = { followVehicle = false },
                hasFreshGps = hasFreshGps
            )
        }

        // Compact Top-Left Route Provenance & Loading / Offline Chips
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 12.dp, top = topOverlayPadding, end = 68.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            NocturneStatusPill(
                text = routeStatusText,
                tone = routeStatusTone,
                showDot = true
            )

            AnimatedVisibility(
                visible = forceRadarCanvas ||
                    mapLoadError != null ||
                    tileLoadState == MapTileLoadState.LOADING_STYLE ||
                    tileLoadState == MapTileLoadState.PARTIAL_OFFLINE,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Surface(
                    shape = RoundedCornerShape(NocturneTheme.radius.full),
                    color = colors.surface.copy(alpha = 0.94f),
                    shadowElevation = NocturneTheme.elevation.floating,
                    border = BorderStroke(NocturneTheme.borders.hairline, colors.border),
                    modifier = Modifier.testTag("map_tile_status_chip")
                ) {
                    Text(
                        text = when {
                            forceRadarCanvas -> "Geometry radar view (no map tiles)"
                            mapLoadError != null -> "Map tiles offline · Geometry radar"
                            tileLoadState == MapTileLoadState.PARTIAL_OFFLINE -> "Cached map tiles · Offline area partial"
                            else -> "Loading OpenStreetMap..."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (mapLoadError != null || tileLoadState == MapTileLoadState.PARTIAL_OFFLINE) colors.warnText else colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            if (mapLoadError != null && !forceRadarCanvas) {
                Surface(
                    shape = RoundedCornerShape(NocturneTheme.radius.full),
                    color = colors.warnBg,
                    border = BorderStroke(NocturneTheme.borders.hairline, colors.warn),
                    shadowElevation = NocturneTheme.elevation.floating,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button) {
                            mapLoadError = null
                            tileLoadState = MapTileLoadState.LOADING_STYLE
                            forceRadarCanvas = false
                            retryGeneration++
                        }
                        .testTag("retry_map_tiles_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Retry map tiles",
                            tint = colors.warnText,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Retry tiles",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.warnText
                        )
                    }
                }
            }
        }

        // Right-Edge Refined Circular Navigation Controls (48dp touch targets)
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = topOverlayPadding, end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (showMapLibre) {
                NocturneFloatingMapButton(
                    icon = Icons.Default.Explore,
                    contentDescription = "Reset map north orientation",
                    isActive = kotlin.math.abs(cameraBearingDegrees) > 2f,
                    iconRotationDegrees = -cameraBearingDegrees,
                    testTag = "compass_reset_button",
                    onClick = { resetBearingTrigger++ }
                )
            }

            NocturneFloatingMapButton(
                icon = Icons.Default.Layers,
                contentDescription = "Toggle map tiles or geometry radar",
                isActive = forceRadarCanvas,
                testTag = "toggle_radar_layer_button",
                onClick = {
                    forceRadarCanvas = !forceRadarCanvas
                    if (!forceRadarCanvas && mapLoadError != null) {
                        mapLoadError = null
                        tileLoadState = MapTileLoadState.LOADING_STYLE
                        retryGeneration++
                    }
                }
            )

            NocturneFloatingMapButton(
                icon = Icons.Default.MyLocation,
                contentDescription = if (followVehicle) "Following current location" else "Recenter map",
                isActive = followVehicle,
                testTag = "recenter_map_button",
                onClick = {
                    followVehicle = true
                    recenterTrigger++
                }
            )

            // Compact stacked Zoom In / Zoom Out capsule
            Surface(
                shape = RoundedCornerShape(NocturneTheme.radius.full),
                color = colors.surface.copy(alpha = 0.95f),
                shadowElevation = NocturneTheme.elevation.floating,
                border = BorderStroke(NocturneTheme.borders.hairline, colors.border)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clickable(role = Role.Button) {
                                if (showMapLibre) zoomInTrigger++
                                else radarZoomScale = (radarZoomScale * 1.35f).coerceIn(0.5f, 5.0f)
                            }
                            .testTag("zoom_in_map_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Zoom in map",
                            tint = colors.ink,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    NocturneHairlineDivider(modifier = Modifier.width(28.dp))
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clickable(role = Role.Button) {
                                if (showMapLibre) zoomOutTrigger++
                                else radarZoomScale = (radarZoomScale / 1.35f).coerceIn(0.5f, 5.0f)
                            }
                            .testTag("zoom_out_map_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Remove,
                            contentDescription = "Zoom out map",
                            tint = colors.ink,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        // OpenStreetMap Attribution Chip (unobtrusive above bottom overlay)
        if (showMapLibre) {
            Surface(
                shape = RoundedCornerShape(NocturneTheme.radius.xs),
                color = colors.surface.copy(alpha = 0.78f),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(
                        start = 10.dp,
                        bottom = bottomOverlayPadding + if (showEmbeddedHudBar) 56.dp else 6.dp
                    )
                    .testTag("osm_attribution_badge")
            ) {
                Text(
                    text = styleConfig.attributionText,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                    color = colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        // Optional Compact HUD Bar when embedded standalone (e.g., component tests)
        if (showEmbeddedHudBar) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(8.dp),
                shape = RoundedCornerShape(NocturneTheme.radius.md),
                color = colors.surface.copy(alpha = 0.95f),
                shadowElevation = NocturneTheme.elevation.floating,
                border = BorderStroke(NocturneTheme.borders.hairline, colors.border)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                !hasKnownFix -> "Awaiting GPS fix"
                                journey.gpsStale -> "GPS signal stale"
                                journey.isVehicleStationary -> "Stationary"
                                else -> "GPS locked · ${journey.lastKnownSpeedKmh.toInt()} km/h"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.ink,
                            maxLines = 1
                        )
                        Text(
                            text = if (hasKnownFix) {
                                "${(journey.remainingDistanceKm * 10).toInt() / 10.0} km to ${journey.destinationName}"
                            } else {
                                journey.destinationName
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = when {
                            !hasKnownFix -> "No fix"
                            journey.gpsStale -> "Stale fix"
                            else -> "±${journey.lastKnownAccuracyMeters.toInt()} m"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (!hasKnownFix || journey.gpsStale) colors.warnText else colors.okText
                    )
                }
            }
        }
    }
}

/**
 * Offline & Headless-Resilient Geometry Radar Canvas.
 * Clearly labeled as a non-map geometry fallback when vector tiles are unavailable.
 */
@Composable
private fun AnalogVectorRadarCanvas(
    vehicleLat: Double?,
    vehicleLon: Double?,
    accuracyMeters: Float,
    originPoint: Pair<Double, Double>?,
    destLat: Double,
    destLon: Double,
    polylinePoints: List<Pair<Double, Double>>,
    resolvedHeading: ResolvedVehicleHeading,
    followVehicle: Boolean,
    externalZoomScale: Float,
    recenterTrigger: Int,
    isDark: Boolean,
    onUserPan: () -> Unit,
    hasFreshGps: Boolean
) {
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var zoomScale by remember { mutableFloatStateOf(externalZoomScale) }

    LaunchedEffect(externalZoomScale) {
        zoomScale = externalZoomScale
    }

    LaunchedEffect(followVehicle, recenterTrigger, vehicleLat, vehicleLon) {
        if (followVehicle) {
            panOffset = Offset.Zero
            zoomScale = 1f
        }
    }

    val routeSplit = remember(vehicleLat, vehicleLon, polylinePoints, originPoint) {
        LiveMapGeometry.splitRouteProgress(vehicleLat, vehicleLon, polylinePoints, originPoint)
    }

    val bgColor = if (isDark) Color(0xFF0E1B2A) else Color(0xFFF1F5F9)
    val gridColor = if (isDark) Color(0xFF1A2D42) else Color(0xFFDCE5ED)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    onUserPan()
                    panOffset += pan
                    zoomScale = (zoomScale * zoom).coerceIn(0.5f, 5.0f)
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            val gridSize = 40.dp.toPx()
            var x = 0f
            while (x <= w) {
                drawLine(gridColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
                x += gridSize
            }
            var y = 0f
            while (y <= h) {
                drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                y += gridSize
            }

            val allPoints = buildList {
                routeSplit.originPoint?.let { add(it) }
                addAll(polylinePoints)
                if (vehicleLat != null && vehicleLon != null) {
                    add(Pair(vehicleLat, vehicleLon))
                }
                add(Pair(destLat, destLon))
            }

            val minLat = allPoints.minOf { it.first }
            val maxLat = allPoints.maxOf { it.first }
            val minLon = allPoints.minOf { it.second }
            val maxLon = allPoints.maxOf { it.second }
            val midLatRad = Math.toRadians((minLat + maxLat) / 2.0)
            val cosLat = cos(midLatRad).coerceAtLeast(0.1)

            val latSpan = (maxLat - minLat).coerceAtLeast(0.01)
            val lonSpanScaled = ((maxLon - minLon) * cosLat).coerceAtLeast(0.01)
            val uniformSpan = maxOf(latSpan, lonSpanScaled)

            val paddingPx = 68.dp.toPx()
            val usableSize = minOf(w - paddingPx * 2, h - paddingPx * 2).coerceAtLeast(40f)
            val originX = (w - usableSize) / 2f
            val originY = (h - usableSize) / 2f
            val centerLat = (minLat + maxLat) / 2.0
            val centerLon = (minLon + maxLon) / 2.0

            fun project(lat: Double, lon: Double): Offset {
                val relX = 0.5f + (((lon - centerLon) * cosLat) / uniformSpan).toFloat()
                val relY = 0.5f - ((lat - centerLat) / uniformSpan).toFloat()

                val centerX = w / 2f
                val centerY = h / 2f

                val basePxX = originX + (relX * usableSize)
                val basePxY = originY + (relY * usableSize)

                val scaledX = centerX + (basePxX - centerX) * zoomScale + panOffset.x
                val scaledY = centerY + (basePxY - centerY) * zoomScale + panOffset.y
                return Offset(scaledX, scaledY)
            }

            if (routeSplit.traveledPoints.size >= 2) {
                val path = Path()
                val first = project(routeSplit.traveledPoints[0].first, routeSplit.traveledPoints[0].second)
                path.moveTo(first.x, first.y)
                for (i in 1 until routeSplit.traveledPoints.size) {
                    val p = project(routeSplit.traveledPoints[i].first, routeSplit.traveledPoints[i].second)
                    path.lineTo(p.x, p.y)
                }
                drawPath(
                    path = path,
                    color = Color(0xFF64748B),
                    style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }

            if (routeSplit.remainingPoints.size >= 2) {
                val path = Path()
                val first = project(routeSplit.remainingPoints[0].first, routeSplit.remainingPoints[0].second)
                path.moveTo(first.x, first.y)
                for (i in 1 until routeSplit.remainingPoints.size) {
                    val p = project(routeSplit.remainingPoints[i].first, routeSplit.remainingPoints[i].second)
                    path.lineTo(p.x, p.y)
                }
                drawPath(
                    path = path,
                    color = Color(0xFF0C2A47),
                    style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                drawPath(
                    path = path,
                    color = Color(0xFFF4B942),
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            } else if (vehicleLat != null && vehicleLon != null) {
                val start = project(vehicleLat, vehicleLon)
                val end = project(destLat, destLon)
                drawLine(
                    color = Color(0xFF78909C),
                    start = start,
                    end = end,
                    strokeWidth = 2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))
                )
            }

            routeSplit.originPoint?.let { orig ->
                val origOffset = project(orig.first, orig.second)
                drawCircle(color = Color(0xFF56A67A), radius = 6.dp.toPx(), center = origOffset)
                drawCircle(color = Color.White, radius = 2.dp.toPx(), center = origOffset)
            }

            val destOffset = project(destLat, destLon)
            drawCircle(color = Color(0x33C95C5C), radius = 14.dp.toPx(), center = destOffset)
            drawCircle(color = Color(0xFFC95C5C), radius = 7.5.dp.toPx(), center = destOffset)
            drawCircle(color = Color.White, radius = 2.5.dp.toPx(), center = destOffset)

            if (vehicleLat != null && vehicleLon != null) {
                val vehicleOffset = project(vehicleLat, vehicleLon)
                val puckColor = if (hasFreshGps) Color(0xFF1D8FE1) else Color(0xFFF4B942)
                val haloColor = puckColor.copy(alpha = 0.22f)
                val radiusScale = if (accuracyMeters > 50f) 24.dp.toPx() else 16.dp.toPx()

                drawCircle(color = haloColor, radius = radiusScale, center = vehicleOffset)
                drawCircle(color = Color.White, radius = 9.dp.toPx(), center = vehicleOffset)
                drawCircle(color = puckColor, radius = 6.5.dp.toPx(), center = vehicleOffset)
                drawCircle(color = Color.White, radius = 2.dp.toPx(), center = vehicleOffset)

                if (resolvedHeading.isReliable && resolvedHeading.bearingDegrees != null) {
                    val rad = Math.toRadians((resolvedHeading.bearingDegrees - 90.0)).toFloat()
                    val arrowLength = 22.dp.toPx()
                    val tipX = vehicleOffset.x + (cos(rad) * arrowLength)
                    val tipY = vehicleOffset.y + (sin(rad) * arrowLength)
                    drawLine(
                        color = Color(0xFFF4B942),
                        start = vehicleOffset,
                        end = Offset(tipX, tipY),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}
