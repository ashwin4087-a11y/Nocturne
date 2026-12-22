package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
            AlarmScreenState.TRACKING -> colors.accent
            AlarmScreenState.SNOOZED -> colors.accent
            AlarmScreenState.RINGING -> if (isUrgent) colors.danger else colors.warn
        },
        animationSpec = tween(350),
        label = "dialAccentPrimary"
    )

    val accentSecondary = when (alertState) {
        AlarmScreenState.COMPLETED -> colors.okText.copy(alpha = 0.78f)
        AlarmScreenState.TRACKING -> colors.accent.copy(alpha = 0.72f)
        AlarmScreenState.SNOOZED -> colors.accent.copy(alpha = 0.72f)
        AlarmScreenState.RINGING -> accentPrimary.copy(alpha = 0.72f)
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

    val infiniteTransition = rememberInfiniteTransition(label = "calmPulseAnim")
    val calmBreath by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "calmBreath"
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

            // Whisper-subtle ambient halo — calm orientation without harsh color glare
            val ambientAlpha = when {
                alertState == AlarmScreenState.RINGING && !reduceMotion ->
                    (if (isUrgent) 0.08f else 0.06f) + 0.04f * calmBreath
                alertState == AlarmScreenState.RINGING ->
                    if (isUrgent) 0.09f else 0.07f
                else -> 0.04f
            }
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentPrimary.copy(alpha = ambientAlpha),
                        Color.Transparent
                    ),
                    center = Offset(cx, cy),
                    radius = 112f * scale
                ),
                radius = 112f * scale,
                center = Offset(cx, cy)
            )

            // Single slow breathing outer cadence hairline during active wake alert
            if (alertState == AlarmScreenState.RINGING && !reduceMotion) {
                val breathAlpha = (0.06f + 0.12f * calmBreath)
                val breathRadius = (103.5f + 4.5f * calmBreath) * scale
                drawCircle(
                    color = accentPrimary.copy(alpha = breathAlpha),
                    radius = breathRadius,
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.1f * scale)
                )
            }

            // Outer chamfer hairline bezel
            val bezelStroke = if (isDark) Color.White.copy(alpha = 0.06f) else colors.border.copy(alpha = 0.75f)
            drawCircle(
                color = bezelStroke,
                radius = 110f * scale,
                center = Offset(cx, cy),
                style = Stroke(width = 1f * scale)
            )

            // Matte Swiss chronometer dial face
            drawCircle(
                brush = Brush.radialGradient(
                    colors = if (isDark) {
                        listOf(colors.surface.copy(alpha = 0.78f), colors.bg.copy(alpha = 0.96f))
                    } else {
                        listOf(colors.surface, colors.surfaceSubtle.copy(alpha = 0.72f))
                    },
                    center = Offset(cx, cy * 0.65f),
                    radius = 104f * scale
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

            // 60 Swiss Chronometer radial calibration ticks (softened for night comfort)
            val majorTick = colors.muted.copy(alpha = if (isDark) 0.42f else 0.48f)
            val minorTick = colors.muted.copy(alpha = if (isDark) 0.14f else 0.18f)
            val outerTickR = 86f * scale
            for (idx in 0 until 60) {
                val deg = idx * 6f - 90f
                val rad = deg * (PI / 180.0)
                val isCardinal = idx % 15 == 0
                val isFive = idx % 5 == 0
                val innerR = (if (isCardinal) 76f else if (isFive) 79f else 82.5f) * scale
                val isLit = (idx / 60f) <= approachProgress && alertState != AlarmScreenState.SNOOZED
                val tickColor = when {
                    isLit && isFive -> accentPrimary.copy(alpha = 0.72f)
                    isCardinal -> majorTick
                    else -> minorTick
                }
                val strokeW = (if (isCardinal) 1.55f else if (isFive) 1.15f else 0.8f) * scale
                drawLine(
                    color = tickColor,
                    start = Offset(cx + (innerR * cos(rad)).toFloat(), cy + (innerR * sin(rad)).toFloat()),
                    end = Offset(cx + (outerTickR * cos(rad)).toFloat(), cy + (outerTickR * sin(rad)).toFloat()),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round
                )
            }

            // Main recessed arc groove
            val trackColor = if (isDark) Color.White.copy(alpha = 0.06f) else colors.border.copy(alpha = 0.65f)
            drawCircle(
                color = trackColor,
                radius = mainRadius,
                center = Offset(cx, cy),
                style = Stroke(width = 4.5f * scale)
            )

            // Refined calibration progress arc
            drawArc(
                brush = Brush.linearGradient(listOf(accentSecondary, accentPrimary)),
                startAngle = -90f,
                sweepAngle = 360f * approachProgress,
                useCenter = false,
                topLeft = Offset(cx - mainRadius, cy - mainRadius),
                size = Size(mainRadius * 2, mainRadius * 2),
                style = Stroke(width = 4.5f * scale, cap = StrokeCap.Round)
            )

            // Clean machined arrival pip at arc tip (no noisy blur smudge)
            if (alertState != AlarmScreenState.COMPLETED) {
                val tipRad = (approachProgress * 360f - 90f) * (PI / 180.0)
                val bx = cx + (mainRadius * cos(tipRad)).toFloat()
                val by = cy + (mainRadius * sin(tipRad)).toFloat()
                drawCircle(
                    color = if (isDark) colors.bg else colors.surface,
                    radius = 4.2f * scale,
                    center = Offset(bx, by)
                )
                drawCircle(
                    color = accentPrimary,
                    radius = 4.2f * scale,
                    center = Offset(bx, by),
                    style = Stroke(width = 2.1f * scale)
                )
            }

            // 12-o'clock destination zenith marker
            val tri = Path().apply {
                moveTo(cx, 16.5f * scale)
                lineTo(cx - 3.2f * scale, 11f * scale)
                lineTo(cx + 3.2f * scale, 11f * scale)
                close()
            }
            drawPath(tri, color = accentPrimary.copy(alpha = 0.85f))
        }

        // Center Sculptural Telemetry Readout
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 24.dp)
        ) {
            Icon(
                imageVector = when (alertState) {
                    AlarmScreenState.RINGING -> Icons.Default.NotificationsActive
                    AlarmScreenState.SNOOZED -> Icons.Default.Schedule
                    AlarmScreenState.TRACKING -> Icons.Default.Navigation
                    AlarmScreenState.COMPLETED -> Icons.Default.Check
                },
                contentDescription = null,
                tint = accentPrimary.copy(alpha = 0.9f),
                modifier = Modifier.size(18.dp)
            )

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
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "min",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = accentPrimary,
                            modifier = Modifier.padding(bottom = 10.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "$formattedDist · ~$arrivalClock",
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

    val trackColor = colors.border.copy(alpha = 0.55f)
    val accentColor = when {
        alertState == AlarmScreenState.COMPLETED -> colors.ok
        isUrgent -> colors.danger.copy(alpha = 0.85f)
        else -> colors.accent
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
                    .height(1.5.dp)
                    .clip(CircleShape)
                    .background(trackColor)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(effectivePercent)
                    .height(2.dp)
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
            .height(54.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceSubtle)
            .border(
                1.dp,
                if (isUrgent) colors.danger.copy(alpha = 0.32f) else colors.border,
                RoundedCornerShape(14.dp)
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
        val handleSizePx = with(density) { 46.dp.toPx() }
        val paddingPx = with(density) { 4.dp.toPx() }
        val maxDragPx = max(1f, with(density) { maxWidth.toPx() } - handleSizePx - paddingPx * 2)
        val animatedDragPx by animateFloatAsState(
            targetValue = dragPx,
            animationSpec = tween(durationMillis = if (isDragging) 0 else 220),
            label = "sliderRelease"
        )
        val progress = (animatedDragPx / maxDragPx).coerceIn(0f, 1f)
        val atThreshold = progress >= 0.78f

        val trailColor = if (atThreshold) colors.ok else colors.accent

        // Calm horizontal progress highlight
        if (progress > 0.02f) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(with(density) { (animatedDragPx + handleSizePx + paddingPx).toDp() })
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(trailColor.copy(alpha = 0.10f), trailColor.copy(alpha = 0.24f))
                        )
                    )
            )
        }

        // Centered instructional prompt + understated directional guide chevrons
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 60.dp, end = 14.dp),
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
                    .alpha(if (atThreshold) 1f else max(0.30f, 1f - progress * 1.15f))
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
                            tint = colors.muted.copy(alpha = 0.78f),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // Machined Swiss-instrument puck (primaryActionBg resting -> emerald ok at threshold)
        val thumbBg = if (atThreshold) colors.ok else colors.primaryActionBg
        val thumbFg = if (atThreshold) Color.White else colors.primaryActionFg
        Box(
            modifier = Modifier
                .padding(4.dp)
                .offset { IntOffset(animatedDragPx.roundToInt(), 0) }
                .size(46.dp)
                .clip(RoundedCornerShape(10.dp))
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
                    tint = thumbFg,
                    modifier = Modifier.size(20.dp)
                )
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.width(2.dp).height(13.dp).clip(CircleShape).background(thumbFg.copy(alpha = 0.55f)))
                    Box(Modifier.width(2.dp).height(17.dp).clip(CircleShape).background(thumbFg.copy(alpha = 0.92f)))
                    Box(Modifier.width(2.dp).height(13.dp).clip(CircleShape).background(thumbFg.copy(alpha = 0.55f)))
                }
            }
        }
    }
}
