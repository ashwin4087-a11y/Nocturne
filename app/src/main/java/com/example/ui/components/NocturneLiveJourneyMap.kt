package com.example.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.DirectionsTransit
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.JourneyEntity
import com.example.data.model.RouteDeviationState
import com.example.engine.GeoMath
import com.example.map.MapDataProvider
import com.example.map.MapLibreRenderer
import com.example.map.OpenFreeMapDataProvider
import com.example.ui.theme.NocturneTheme
import kotlin.math.cos
import kotlin.math.sin

/**
 * Live Journey Map powered by MapLibre Native Android and configurable OSM-compatible vector styles,
 * with explicit OpenStreetMap attribution, light/dark style synchronization, gesture-aware
 * camera follow, and an honest vector-radar fallback when tiles are unavailable offline.
 */
@Composable
fun NocturneLiveJourneyMap(
    journey: JourneyEntity,
    polylinePoints: List<Pair<Double, Double>>,
    modifier: Modifier = Modifier,
    mapDataProvider: MapDataProvider = remember { OpenFreeMapDataProvider() }
) {
    val theme = NocturneTheme.colors

    var followVehicle by remember { mutableStateOf(true) }
    var forceRadarCanvas by remember { mutableStateOf(false) }
    var mapLoadError by remember { mutableStateOf<String?>(null) }
    var retryGeneration by remember { mutableIntStateOf(0) }

    val styleConfig = remember(theme.isDark, mapDataProvider) {
        mapDataProvider.getStyleConfig(theme.isDark)
    }

    val vehicleLat = journey.lastKnownLat
    val vehicleLon = journey.lastKnownLon
    val hasKnownFix = vehicleLat != null && vehicleLon != null
    val hasFreshGps = hasKnownFix && !journey.gpsStale
    val isVerifiedGeometry = polylinePoints.size >= 2 && journey.routeDistanceSource == "MAPPED_ROUTE"
    val verifiedPolyline = if (isVerifiedGeometry) polylinePoints else emptyList()
    val isConfirmedDeviation = journey.deviationState == RouteDeviationState.CONFIRMED_DEVIATION.name

    val rawBearing = remember(vehicleLat, vehicleLon, journey.destinationLat, journey.destinationLon, hasFreshGps) {
        if (hasFreshGps) {
            GeoMath.calculateBearing(vehicleLat, vehicleLon, journey.destinationLat, journey.destinationLon).toFloat()
        } else 0f
    }

    val animatedBearing by animateFloatAsState(
        targetValue = rawBearing,
        animationSpec = tween(durationMillis = 600),
        label = "vehicle_bearing"
    )

    val modeIcon = when (journey.transportMode.uppercase()) {
        "TRAIN" -> Icons.Default.DirectionsTransit
        "CAR" -> Icons.Default.DirectionsCar
        else -> Icons.Default.DirectionsBus
    }

    val modeLabel = when (journey.transportMode.uppercase()) {
        "TRAIN" -> "RAIL CORRIDOR"
        "CAR" -> "EXPRESSWAY CAR"
        else -> "INTERCITY BUS"
    }

    val showMapLibre = !forceRadarCanvas && mapLoadError == null

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(300.dp)
            .clip(RoundedCornerShape(4.dp))
            .border(1.dp, theme.border, RoundedCornerShape(4.dp))
            .testTag("live_journey_map_container")
    ) {
        if (showMapLibre) {
            key(retryGeneration) {
                MapLibreRenderer(
                    styleConfig = styleConfig,
                    userAgent = mapDataProvider.getUserAgent(),
                    vehicleLat = vehicleLat,
                    vehicleLon = vehicleLon,
                    destLat = journey.destinationLat,
                    destLon = journey.destinationLon,
                    verifiedPolylinePoints = verifiedPolyline,
                    bearingDegrees = animatedBearing,
                    hasFreshGps = hasFreshGps,
                    isConfirmedDeviation = isConfirmedDeviation,
                    followVehicle = followVehicle,
                    onUserPan = { followVehicle = false },
                    onMapLoadFailed = { msg -> mapLoadError = msg },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("maplibre_map_view")
                )
            }
        } else {
            AnalogVectorRadarCanvas(
                vehicleLat = vehicleLat,
                vehicleLon = vehicleLon,
                destLat = journey.destinationLat,
                destLon = journey.destinationLon,
                polylinePoints = verifiedPolyline,
                bearing = animatedBearing,
                followVehicle = followVehicle,
                onUserPan = { followVehicle = false },
                hasFreshGps = hasFreshGps
            )
        }

        // Overlay: Corridor Verification & Attribution Badges (Top Left)
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .background(
                        if (isVerifiedGeometry) Color(0xFF1B382B) else Color(0xFF263238),
                        RoundedCornerShape(2.dp)
                    )
                    .border(
                        1.dp,
                        if (isVerifiedGeometry) Color(0xFF4CAF50) else Color(0xFF78909C),
                        RoundedCornerShape(2.dp)
                    )
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(if (isVerifiedGeometry) Color(0xFF4CAF50) else Color(0xFFFFB300), CircleShape)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isVerifiedGeometry) "VERIFIED ROUTE GEOMETRY" else "ESTIMATED CORRIDOR (${journey.routeCircuityFactor}x)",
                        color = Color.White,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // Transport Mode & Map Layer Tag
            Box(
                modifier = Modifier
                    .background(theme.navyDeep.copy(alpha = 0.92f), RoundedCornerShape(2.dp))
                    .border(1.dp, theme.border, RoundedCornerShape(2.dp))
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = modeIcon,
                        contentDescription = modeLabel,
                        tint = theme.warn,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = when {
                            mapLoadError != null -> "$modeLabel • TILES OFFLINE (RADAR)"
                            forceRadarCanvas -> "$modeLabel • RADAR MODE"
                            else -> "$modeLabel • ${styleConfig.providerName.uppercase()}"
                        },
                        color = theme.ink,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            if (showMapLibre) {
                Spacer(modifier = Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .background(theme.navyDeep.copy(alpha = 0.85f), RoundedCornerShape(2.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                        .testTag("osm_attribution_badge")
                ) {
                    Text(
                        text = styleConfig.attributionText,
                        color = Color(0xFFDCE5ED),
                        fontSize = 8.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            } else if (mapLoadError != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .background(theme.warnBg, RoundedCornerShape(2.dp))
                        .border(1.dp, theme.warn, RoundedCornerShape(2.dp))
                        .clickable {
                            mapLoadError = null
                            retryGeneration++
                        }
                        .padding(horizontal = 6.dp, vertical = 3.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Retry map tiles",
                            tint = theme.warnText,
                            modifier = Modifier.size(11.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "RETRY MAP TILES",
                            color = theme.warnText,
                            fontSize = 8.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Layer Toggle & Recenter Controls (Top Right)
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(theme.surface, RoundedCornerShape(4.dp))
                    .border(1.dp, theme.border, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center
            ) {
                IconButton(
                    onClick = { forceRadarCanvas = !forceRadarCanvas },
                    modifier = Modifier.size(34.dp).testTag("toggle_radar_layer_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Layers,
                        contentDescription = "Toggle MapLibre / Radar Fallback",
                        tint = if (forceRadarCanvas) theme.warn else theme.navy,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(
                        if (followVehicle) theme.navyDeep else theme.surface,
                        RoundedCornerShape(4.dp)
                    )
                    .border(
                        1.dp,
                        if (followVehicle) theme.warn else theme.border,
                        RoundedCornerShape(4.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                IconButton(
                    onClick = { followVehicle = true },
                    modifier = Modifier.size(34.dp).testTag("recenter_map_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.MyLocation,
                        contentDescription = "Recenter on vehicle",
                        tint = if (followVehicle) theme.warn else theme.navy,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Bottom Compact ETA / Distance Telemetry HUD
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(theme.navyDeep.copy(alpha = 0.95f))
                .border(1.dp, theme.border)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = modeIcon,
                        contentDescription = null,
                        tint = theme.warn,
                        modifier = Modifier.size(16.dp).rotate(animatedBearing)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = when {
                                !hasKnownFix -> "AWAITING GPS FIX"
                                journey.gpsStale -> "GPS SIGNAL STALE"
                                journey.isVehicleStationary -> "STATIONARY"
                                else -> "CRUISING ${journey.lastKnownSpeedKmh.toInt()} KM/H"
                            },
                            color = theme.ink,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (hasKnownFix) {
                                "${(journey.remainingDistanceKm * 10).toInt() / 10.0} km to ${journey.destinationName}"
                            } else {
                                "Target: ${journey.destinationName}"
                            },
                            color = theme.muted,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = if (hasKnownFix) "ETA ~${journey.etaMinutesPoint} MIN" else "ETA PENDING",
                        color = theme.warnText,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (hasKnownFix) "±${journey.lastKnownAccuracyMeters.toInt()}m precision" else "No fix yet",
                        color = theme.muted,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

/**
 * Offline & Headless-Resilient Analog Vector Radar Canvas.
 * Plots coordinates onto a cos(lat)-corrected local projection with pan, zoom, grid markings,
 * and optional vehicle indicator (only drawn when a real GPS fix exists).
 */
@Composable
private fun AnalogVectorRadarCanvas(
    vehicleLat: Double?,
    vehicleLon: Double?,
    destLat: Double,
    destLon: Double,
    polylinePoints: List<Pair<Double, Double>>,
    bearing: Float,
    followVehicle: Boolean,
    onUserPan: () -> Unit,
    hasFreshGps: Boolean
) {
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var zoomScale by remember { mutableFloatStateOf(1f) }

    LaunchedEffect(followVehicle, vehicleLat, vehicleLon) {
        if (followVehicle) {
            panOffset = Offset.Zero
            zoomScale = 1f
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0F1722))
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

            // 1. Draw Tactical Drafting Grid
            val gridSize = 40.dp.toPx()
            val gridColor = Color(0xFF1E2B3C)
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

            // Coordinate bounding box calculation (never fabricate vehicle position at destination)
            val allPoints = buildList {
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

            val paddingPx = 60.dp.toPx()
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

            // 2. Draw Verified Reference Polyline or Dashed Line from Vehicle to Destination
            if (polylinePoints.size >= 2) {
                val path = Path()
                val first = project(polylinePoints[0].first, polylinePoints[0].second)
                path.moveTo(first.x, first.y)
                for (i in 1 until polylinePoints.size) {
                    val p = project(polylinePoints[i].first, polylinePoints[i].second)
                    path.lineTo(p.x, p.y)
                }
                drawPath(
                    path = path,
                    color = Color(0xFFFFB300),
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

            // 3. Draw Destination Waypoint
            val destOffset = project(destLat, destLon)
            drawCircle(
                color = Color(0xFFE53935),
                radius = 8.dp.toPx(),
                center = destOffset
            )
            drawCircle(
                color = Color.White,
                radius = 3.dp.toPx(),
                center = destOffset
            )

            // 4. Draw Vehicle Position & Heading Vector ONLY when a real GPS fix exists
            if (vehicleLat != null && vehicleLon != null) {
                val vehicleOffset = project(vehicleLat, vehicleLon)

                drawCircle(
                    color = if (hasFreshGps) Color(0x3329B6F6) else Color(0x33FFB300),
                    radius = 16.dp.toPx(),
                    center = vehicleOffset
                )
                drawCircle(
                    color = if (hasFreshGps) Color(0xFF29B6F6) else Color(0xFFFFB300),
                    radius = 7.dp.toPx(),
                    center = vehicleOffset
                )
                drawCircle(
                    color = Color.White,
                    radius = 2.5.dp.toPx(),
                    center = vehicleOffset
                )

                if (hasFreshGps) {
                    val rad = Math.toRadians((bearing - 90.0)).toFloat()
                    val arrowLength = 22.dp.toPx()
                    val tipX = vehicleOffset.x + (cos(rad) * arrowLength)
                    val tipY = vehicleOffset.y + (sin(rad) * arrowLength)
                    drawLine(
                        color = Color(0xFFFFD54F),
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
