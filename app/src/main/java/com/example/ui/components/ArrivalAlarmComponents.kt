package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.NocturneNumericTypography
import com.example.ui.theme.NocturneTheme
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

enum class AlarmScreenState {
    RINGING,
    SNOOZED,
    TRACKING,
    COMPLETED
}

@Composable
fun ApproachRadarDial(
    etaMinutes: Int,
    etaSeconds: Int,
    distanceKm: Double?,
    alertState: AlarmScreenState,
    snoozeSecondsLeft: Int,
    reduceMotion: Boolean = false,
    isUrgent: Boolean = etaMinutes <= 4 && alertState == AlarmScreenState.RINGING,
    arrivalTimeMillis: Long? = null,
    modifier: Modifier = Modifier
) {
    val colors = NocturneTheme.colors
    val isDark = colors.isDark

    val accentPrimary by animateColorAsState(
        targetValue = when (alertState) {
            AlarmScreenState.COMPLETED -> colors.ok
            AlarmScreenState.TRACKING -> if (isDark) Color(0xFF38BDF8) else Color(0xFF0284C7)
            AlarmScreenState.SNOOZED -> if (isDark) Color(0xFF818CF8) else Color(0xFF4F46E5)
            AlarmScreenState.RINGING -> if (isUrgent) colors.danger else colors.warn
        },
        animationSpec = tween(300),
        label = "dialAccentPrimary"
    )

    val accentSecondary = when (alertState) {
        AlarmScreenState.COMPLETED -> Color(0xFF83C9A2)
        AlarmScreenState.TRACKING -> Color(0xFF7DD3FC)
        AlarmScreenState.SNOOZED -> Color(0xFFA5B4FC)
        AlarmScreenState.RINGING -> if (isUrgent) Color(0xFFFF9B8C) else Color(0xFFFDE08D)
    }

    val clampedEta = (etaMinutes + etaSeconds / 60f).coerceIn(0f, 25f)
    val targetProgress = if (alertState == AlarmScreenState.COMPLETED) {
        1f
    } else {
        (1f - clampedEta / 25f).coerceIn(0.08f, 1f)
    }
    val approachProgress by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = tween(durationMillis = if (reduceMotion) 0 else 450),
        label = "approachProgress"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "radarAnim")
    val sweepAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sweepAngle"
    )
    val ripple1 by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ripple1"
    )
    val ripple2 by infiniteTransition.animateFloat(
        initialValue = 0.5f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ripple2"
    )

    val snoozeMin = (snoozeSecondsLeft / 60).coerceAtLeast(0)
    val snoozeSec = (snoozeSecondsLeft % 60).coerceAtLeast(0)
    val snoozeFormatted = "%d:%02d".format(Locale.US, snoozeMin, snoozeSec)

    val arrivalClock = remember(etaMinutes, etaSeconds, arrivalTimeMillis) {
        val targetMs = arrivalTimeMillis ?: (System.currentTimeMillis() + (etaMinutes * 60L + etaSeconds) * 1000L)
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(targetMs))
    }

    val formattedDist = when {
        distanceKm == null || distanceKm < 0.0 -> "— km"
        distanceKm < 1.0 -> "${(distanceKm * 1000).roundToInt()} m"
        else -> String.format(Locale.US, "%.1f km", distanceKm)
    }
    val secStr = "%02d".format(Locale.US, etaSeconds.coerceIn(0, 59))

    Box(
        modifier = modifier
            .size(236.dp)
            .semantics {
                contentDescription = when (alertState) {
                    AlarmScreenState.SNOOZED -> "Alarm snoozed for $snoozeFormatted, arriving in approximately $etaMinutes minutes"
                    AlarmScreenState.COMPLETED -> "Journey completed"
                    else -> "Estimated arrival in $etaMinutes minutes, $formattedDist remaining"
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h / 2f
            val scale = w / 240f
            val mainRadius = 96f * scale

            // Ambient atmospheric luminous halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentPrimary.copy(alpha = if (alertState == AlarmScreenState.RINGING) 0.22f else 0.12f),
                        Color.Transparent
                    ),
                    center = Offset(cx, cy),
                    radius = 114f * scale
                ),
                radius = 114f * scale,
                center = Offset(cx, cy)
            )

            // Expanding acoustic wake rings during active ringing
            if (alertState == AlarmScreenState.RINGING && !reduceMotion) {
                listOf(ripple1, ripple2 % 1f).forEach { t ->
                    val rScale = 0.84f + 0.36f * t
                    val alpha = if (t < 0.7f) 0.45f * (1f - t / 0.9f) else 0.14f * (1f - t) / 0.3f
                    drawCircle(
                        color = accentPrimary.copy(alpha = alpha.coerceIn(0f, 0.5f)),
                        radius = mainRadius * rScale,
                        center = Offset(cx, cy),
                        style = Stroke(width = 1.5f * scale)
                    )
                }
            }

            // Outer chamfer ring
            val bezelStroke = if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFF0F172A).copy(alpha = 0.09f)
            drawCircle(
                color = bezelStroke,
                radius = 112f * scale,
                center = Offset(cx, cy),
                style = Stroke(width = 1f * scale)
            )

            // Recessed optical dial face
            drawCircle(
                brush = Brush.radialGradient(
                    colors = if (isDark) {
                        listOf(Color(0xFF15243A).copy(alpha = 0.72f), Color(0xFF0A1424).copy(alpha = 0.92f))
                    } else {
                        listOf(Color.White.copy(alpha = 0.95f), Color(0xFFE7EEF6).copy(alpha = 0.82f))
                    },
                    center = Offset(cx, cy * 0.55f),
                    radius = 105f * scale
                ),
                radius = 89f * scale,
                center = Offset(cx, cy)
            )
            drawCircle(
                color = bezelStroke,
                radius = 89f * scale,
                center = Offset(cx, cy),
                style = Stroke(width = 1f * scale)
            )

            // Sweeping radar wedge during ringing or live tracking
            if (!reduceMotion && (alertState == AlarmScreenState.RINGING || alertState == AlarmScreenState.TRACKING)) {
                rotate(degrees = sweepAngle, pivot = Offset(cx, cy)) {
                    val sweepRadius = 88f * scale
                    val wedge = Path().apply {
                        moveTo(cx, cy)
                        lineTo(cx, cy - sweepRadius)
                        arcTo(
                            rect = Size(sweepRadius * 2, sweepRadius * 2).let { s ->
                                androidx.compose.ui.geometry.Rect(
                                    Offset(cx - sweepRadius, cy - sweepRadius),
                                    s
                                )
                            },
                            startAngleDegrees = -90f,
                            sweepAngleDegrees = 56f,
                            forceMoveTo = false
                        )
                        close()
                    }
                    drawPath(
                        path = wedge,
                        brush = Brush.linearGradient(
                            colors = listOf(accentPrimary.copy(alpha = 0.24f), Color.Transparent),
                            start = Offset(cx, cy - sweepRadius),
                            end = Offset(cx + sweepRadius, cy)
                        )
                    )
                }
            }

            // 60 Swiss Chronometer radial calibration ticks
            val majorTick = if (isDark) Color(0xFFE2E8F0).copy(alpha = 0.58f) else Color(0xFF0F172A).copy(alpha = 0.45f)
            val minorTick = if (isDark) Color(0xFF94A3B8).copy(alpha = 0.24f) else Color(0xFF0F172A).copy(alpha = 0.14f)
            val outerTickR = 86f * scale
            for (idx in 0 until 60) {
                val deg = idx * 6f - 90f
                val rad = deg * (PI / 180.0)
                val isCardinal = idx % 15 == 0
                val isFive = idx % 5 == 0
                val innerR = (if (isCardinal) 75f else if (isFive) 78.5f else 82f) * scale
                val isLit = (idx / 60f) <= approachProgress && alertState != AlarmScreenState.SNOOZED
                val tickColor = when {
                    isLit && isFive -> accentPrimary.copy(alpha = 0.9f)
                    isCardinal -> majorTick
                    else -> minorTick
                }
                val strokeW = (if (isCardinal) 1.75f else if (isFive) 1.25f else 0.85f) * scale
                drawLine(
                    color = tickColor,
                    start = Offset(cx + (innerR * cos(rad)).toFloat(), cy + (innerR * sin(rad)).toFloat()),
                    end = Offset(cx + (outerTickR * cos(rad)).toFloat(), cy + (outerTickR * sin(rad)).toFloat()),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round
                )
            }

            // Main recessed arc groove
            val trackColor = if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFF0F172A).copy(alpha = 0.08f)
            drawCircle(
                color = trackColor,
                radius = mainRadius,
                center = Offset(cx, cy),
                style = Stroke(width = 6.5f * scale)
            )

            // Luminous progress arc
            drawArc(
                brush = Brush.linearGradient(listOf(accentSecondary, accentPrimary)),
                startAngle = -90f,
                sweepAngle = 360f * approachProgress,
                useCenter = false,
                topLeft = Offset(cx - mainRadius, cy - mainRadius),
                size = Size(mainRadius * 2, mainRadius * 2),
                style = Stroke(width = 6.5f * scale, cap = StrokeCap.Round)
            )

            // Moving arrival beacon at arc tip
            if (alertState != AlarmScreenState.COMPLETED) {
                val tipRad = (approachProgress * 360f - 90f) * (PI / 180.0)
                val bx = cx + (mainRadius * cos(tipRad)).toFloat()
                val by = cy + (mainRadius * sin(tipRad)).toFloat()
                drawCircle(
                    color = accentPrimary.copy(alpha = 0.25f),
                    radius = 9f * scale,
                    center = Offset(bx, by)
                )
                drawCircle(
                    color = if (isDark) Color(0xFF0A1522) else Color.White,
                    radius = 4.5f * scale,
                    center = Offset(bx, by)
                )
                drawCircle(
                    color = accentSecondary,
                    radius = 4.5f * scale,
                    center = Offset(bx, by),
                    style = Stroke(width = 2.4f * scale)
                )
            }

            // 12-o'clock destination target triangle
            val tri = Path().apply {
                moveTo(cx, 16f * scale)
                lineTo(cx - 3.6f * scale, 10f * scale)
                lineTo(cx + 3.6f * scale, 10f * scale)
                close()
            }
            drawPath(tri, color = accentPrimary.copy(alpha = 0.9f))
        }

        // Center Sculptural Telemetry Readout
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 24.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(accentPrimary.copy(alpha = 0.14f))
                    .border(1.dp, accentPrimary.copy(alpha = 0.34f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when (alertState) {
                        AlarmScreenState.RINGING -> Icons.Default.NotificationsActive
                        AlarmScreenState.SNOOZED -> Icons.Default.Schedule
                        AlarmScreenState.TRACKING -> Icons.Default.Navigation
                        AlarmScreenState.COMPLETED -> Icons.Default.Check
                    },
                    contentDescription = null,
                    tint = accentPrimary,
                    modifier = Modifier.size(16.dp)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            when (alertState) {
                AlarmScreenState.SNOOZED -> {
                    Text(
                        text = "Alarm paused",
                        style = MaterialTheme.typography.labelSmall,
                        color = accentPrimary
                    )
                    Text(
                        text = snoozeFormatted,
                        style = NocturneNumericTypography.etaDisplay.copy(fontSize = 36.sp),
                        color = colors.ink
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Arriving ~$etaMinutes min",
                        style = NocturneNumericTypography.metricCaption,
                        color = colors.muted
                    )
                }
                AlarmScreenState.COMPLETED -> {
                    Text(
                        text = "Arrived",
                        style = MaterialTheme.typography.headlineMedium,
                        color = colors.ink
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Journey logged",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.okText
                    )
                }
                else -> {
                    Text(
                        text = if (alertState == AlarmScreenState.TRACKING) "Live ETA" else "Arrival in",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.muted
                    )
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "$etaMinutes",
                            style = NocturneNumericTypography.etaDisplay.copy(
                                fontSize = 50.sp,
                                lineHeight = 52.sp
                            ),
                            color = colors.ink
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Column(
                            horizontalAlignment = Alignment.Start,
                            modifier = Modifier.padding(bottom = 8.dp)
                        ) {
                            Text(
                                text = "min",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = accentPrimary
                            )
                            Text(
                                text = ":$secStr",
                                style = NocturneNumericTypography.metricCaption.copy(fontSize = 10.sp),
                                color = colors.muted
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "$formattedDist · $arrivalClock",
                        style = NocturneNumericTypography.metricCaption,
                        color = colors.muted
                    )
                }
            }
        }
    }
}

@Composable
fun TrackHorizonBeam(
    originLabel: String?,
    destinationLabel: String,
    progressFraction: Float,
    alertState: AlarmScreenState,
    isUrgent: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = NocturneTheme.colors
    val effectivePercent = when {
        alertState == AlarmScreenState.COMPLETED -> 1f
        progressFraction > 0.05f -> progressFraction.coerceIn(0.08f, 0.96f)
        else -> 0.45f
    }

    val trackColor = colors.border.copy(alpha = 0.6f)
    val accentColor = when {
        alertState == AlarmScreenState.COMPLETED -> colors.ok
        isUrgent -> colors.danger
        else -> colors.warn
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Track horizon",
                style = MaterialTheme.typography.labelSmall,
                color = colors.muted
            )
            Text(
                text = if (alertState == AlarmScreenState.COMPLETED) {
                    "At terminal"
                } else {
                    "${(effectivePercent * 100).roundToInt()}% covered"
                },
                style = NocturneNumericTypography.metricCaption,
                color = colors.ink
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(16.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .clip(CircleShape)
                    .background(trackColor)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(effectivePercent)
                    .height(2.5.dp)
                    .clip(CircleShape)
                    .background(accentColor)
            )
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (alertState == AlarmScreenState.COMPLETED) colors.ok else colors.surface)
                    .border(1.5.dp, if (alertState == AlarmScreenState.COMPLETED) colors.ok else colors.ink, CircleShape)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = originLabel?.takeIf { it.isNotBlank() } ?: "Origin",
                style = MaterialTheme.typography.labelSmall,
                color = colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "Approaching",
                style = MaterialTheme.typography.labelSmall,
                color = colors.muted,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = destinationLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
fun SlideToCompleteBar(
    onComplete: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Slide to dismiss & complete",
    isUrgent: Boolean = false,
    enabled: Boolean = true,
    testTag: String = "alarm_slide_to_complete"
) {
    val colors = NocturneTheme.colors
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var dragPx by remember { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }
    var showTapNudge by remember { mutableStateOf(false) }
    var crossedThresholdNotched by remember { mutableStateOf(false) }

    LaunchedEffect(showTapNudge) {
        if (showTapNudge) {
            delay(1800L)
            showTapNudge = false
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (isUrgent) colors.dangerBg else colors.surfaceSubtle
            )
            .border(
                1.dp,
                if (isUrgent) colors.danger.copy(alpha = 0.4f) else colors.border,
                RoundedCornerShape(16.dp)
            )
            .testTag(testTag)
            .semantics {
                contentDescription = label
                stateDescription = if (dragPx > 0f) "Sliding" else "Ready to slide"
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    showTapNudge = true
                }
            }
    ) {
        val handleSizePx = with(density) { 48.dp.toPx() }
        val paddingPx = with(density) { 4.dp.toPx() }
        val maxDragPx = max(1f, with(density) { maxWidth.toPx() } - handleSizePx - paddingPx * 2)
        val animatedDragPx by animateFloatAsState(
            targetValue = dragPx,
            animationSpec = tween(durationMillis = if (isDragging) 0 else 220),
            label = "sliderRelease"
        )
        val progress = (animatedDragPx / maxDragPx).coerceIn(0f, 1f)
        val atThreshold = progress >= 0.78f

        val trailColor = if (atThreshold) colors.ok else colors.danger

        // Progress trail highlight
        if (progress > 0.02f) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(with(density) { (animatedDragPx + handleSizePx + paddingPx).toDp() })
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(trailColor.copy(alpha = 0.16f), trailColor.copy(alpha = 0.42f))
                        )
                    )
            )
        }

        // Centered instructional prompt + flowing directional guide chevrons
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 62.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = when {
                    atThreshold -> "Release to complete"
                    showTapNudge -> "Hold & slide across to finish"
                    else -> label
                },
                style = MaterialTheme.typography.labelLarge,
                color = when {
                    atThreshold -> colors.okText
                    showTapNudge -> colors.warnText
                    else -> colors.ink
                },
                modifier = Modifier
                    .weight(1f)
                    .alpha(if (atThreshold) 1f else max(0.25f, 1f - progress * 1.15f))
            )

            if (!atThreshold) {
                Row(
                    modifier = Modifier.alpha(max(0f, 1f - progress * 1.6f)),
                    horizontalArrangement = Arrangement.spacedBy((-6).dp)
                ) {
                    repeat(3) {
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = null,
                            tint = colors.muted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // Machined draggable puck
        val thumbBg = when {
            atThreshold -> colors.ok
            else -> colors.danger
        }
        Box(
            modifier = Modifier
                .padding(4.dp)
                .offset { IntOffset(animatedDragPx.roundToInt(), 0) }
                .size(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(thumbBg)
                .pointerInput(enabled, maxDragPx) {
                    if (!enabled) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = {
                            isDragging = true
                            showTapNudge = false
                            crossedThresholdNotched = false
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        onDragCancel = {
                            isDragging = false
                            dragPx = 0f
                        },
                        onDragEnd = {
                            isDragging = false
                            if (dragPx >= maxDragPx * 0.78f) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                dragPx = maxDragPx
                                onComplete()
                            } else {
                                dragPx = 0f
                            }
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            val next = (dragPx + dragAmount).coerceIn(0f, maxDragPx)
                            if (next >= maxDragPx * 0.78f && !crossedThresholdNotched) {
                                crossedThresholdNotched = true
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            } else if (next < maxDragPx * 0.72f) {
                                crossedThresholdNotched = false
                            }
                            dragPx = next
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            if (atThreshold) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.width(2.dp).height(14.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.55f)))
                    Box(Modifier.width(2.dp).height(18.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.92f)))
                    Box(Modifier.width(2.dp).height(14.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.55f)))
                }
            }
        }
    }
}
