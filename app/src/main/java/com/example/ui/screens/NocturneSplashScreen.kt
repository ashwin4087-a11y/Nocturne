package com.example.ui.screens

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Process-scoped session gate guaranteeing the splash animation and programmatic sonic signature
 * run at most once per cold OS process, never replay on warm launches, configuration changes,
 * or recomposition.
 */
object NocturneSplashSession {
    internal val hasStartedColdLaunch = AtomicBoolean(false)
    internal val hasTriggeredAudio = AtomicBoolean(false)

    /** Call only from automated tests when resetting between cold-launch test cases. */
    fun resetForTesting() {
        hasStartedColdLaunch.set(false)
        hasTriggeredAudio.set(false)
    }
}

/**
 * Native Jetpack Compose 3.7-second splash reveal for NOCTURNE:
 * Wordmark -> Journey -> Surprise -> Final reveal.
 *
 * - Duration: exactly 3,700ms on standard cold launch (`t = 0.00s..3.70s` shared deterministic clock);
 *   700ms calm opacity reveal under reduced motion; 0ms immediate bypass on warm launches.
 * - Reproduces the exact choreography, cubic-back/cubic-in-out/cubic-out easing, curved route,
 *   letter wake oscillation, marker landing into 'O', arrival rings, geometric pin, 3-colour
 *   calibration bar, approved logo reveal, and word-by-word tagline reveal.
 * - Synthesizes a cohesive 3.70s sonic signature off the main thread via streaming [AudioTrack]
 *   with zero audio assets, zero network dependencies, partial-write handling, explicit status
 *   logging, and strict suppression on Silent/Vibrate, DND, active external media, or reduced motion.
 */
@Composable
fun NocturneSplashScreen(
    @DrawableRes darkLogoRes: Int,
    @DrawableRes lightLogoRes: Int,
    onSplashCompleted: () -> Unit,
    modifier: Modifier = Modifier,
    isDarkTheme: Boolean = isSystemInDarkTheme(),
    soundEnabled: Boolean = true,
    isWarmLaunch: Boolean = false,
    wordmarkFontFamily: FontFamily = FontFamily.SansSerif,
    taglineFontFamily: FontFamily = FontFamily.Serif,
    darkBackgroundColor: Color = NocturneSplashPalette.Ink,
    lightBackgroundColor: Color = NocturneSplashPalette.LightBg,
    darkInkColor: Color = NocturneSplashPalette.Mist,
    lightInkColor: Color = NocturneSplashPalette.LightInk,
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val latestOnCompleted by rememberUpdatedState(onSplashCompleted)
    val completionDispatched = remember { AtomicBoolean(false) }

    val dispatchCompletedOnce = remember {
        {
            if (completionDispatched.compareAndSet(false, true)) {
                latestOnCompleted()
            }
        }
    }

    val shouldBypass = remember {
        isWarmLaunch || !NocturneSplashSession.hasStartedColdLaunch.compareAndSet(false, true)
    }

    val bgOuter = if (isDarkTheme) darkBackgroundColor else lightBackgroundColor
    val bgCenter = if (isDarkTheme) NocturneSplashPalette.Deep else NocturneSplashPalette.LightCenter

    if (shouldBypass) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(bgOuter)
        )
        LaunchedEffect(Unit) {
            dispatchCompletedOnce()
        }
        return
    }

    val isReducedMotion = remember(appContext) { isReducedMotionEnabled(appContext) }
    val totalDurationMs = if (isReducedMotion) REDUCED_DURATION_MS else FULL_DURATION_MS
    val timelineSec = remember { Animatable(0f) }
    val sonicEngine = remember(appContext) { NocturneProgrammaticSonicEngine(appContext) }

    DisposableEffect(sonicEngine) {
        onDispose {
            sonicEngine.release()
        }
    }

    LaunchedEffect(Unit) {
        try {
            if (!isReducedMotion && soundEnabled && NocturneSplashSession.hasTriggeredAudio.compareAndSet(false, true)) {
                sonicEngine.playIfAllowed()
            } else if (isReducedMotion) {
                Log.i(AUDIO_LOG_TAG, "Splash audio suppressed: reduced motion enabled.")
            } else if (!soundEnabled) {
                Log.i(AUDIO_LOG_TAG, "Splash audio suppressed: soundEnabled=false.")
            }
            timelineSec.snapTo(0f)
            timelineSec.animateTo(
                targetValue = if (isReducedMotion) 1f else TOTAL_DURATION_SEC,
                animationSpec = tween(durationMillis = totalDurationMs, easing = LinearEasing)
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Log.w(AUDIO_LOG_TAG, "Splash animation interrupted cleanly: ${err.message}")
        } finally {
            dispatchCompletedOnce()
        }
    }

    val logoPainter = painterResource(id = if (isDarkTheme) darkLogoRes else lightLogoRes)
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current

    val mistColor = if (isDarkTheme) darkInkColor else lightInkColor
    val steelColor = if (isDarkTheme) NocturneSplashPalette.Steel else NocturneSplashPalette.LightSteel
    val routeBlue = if (isDarkTheme) NocturneSplashPalette.Blue else NocturneSplashPalette.LightBlue
    val amberColor = NocturneSplashPalette.Amber
    val greenColor = NocturneSplashPalette.Green
    val cutoutColor = if (isDarkTheme) darkBackgroundColor else lightBackgroundColor
    val calMistColor = if (isDarkTheme) NocturneSplashPalette.Mist else NocturneSplashPalette.LightCalMist

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(bgOuter)
            .semantics { contentDescription = "NOCTURNE brand reveal" }
    ) {
        val maxWPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val maxHPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val maxWDp = maxWidth.value.coerceAtLeast(1f)
        val maxHDp = maxHeight.value.coerceAtLeast(1f)

        // Proportionally fit the 390x844 reference stage onto any Android display size cleanly.
        val stageScaleDp = min(maxWDp / STAGE_W, maxHDp / STAGE_H).coerceIn(0.65f, 1.45f)
        val pxPerUnit = stageScaleDp * density.density
        val stageWpx = STAGE_W * pxPerUnit
        val stageHpx = STAGE_H * pxPerUnit
        val stageOriginX = (maxWPx - stageWpx) / 2f
        val stageOriginY = (maxHPx - stageHpx) / 2f

        // Measure NOCTURNE with exact typographic scaling to match 322 reference width.
        val wordGeom = remember(pxPerUnit, wordmarkFontFamily) {
            val baseFontSp = with(density) { (56f * pxPerUnit).toSp() }
            val probeLayout = textMeasurer.measure(
                text = WORDMARK_TEXT,
                style = TextStyle(
                    fontFamily = wordmarkFontFamily,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = baseFontSp,
                    letterSpacing = (-0.02).em,
                ),
                maxLines = 1,
                softWrap = false,
            )
            val measuredW = probeLayout.size.width.toFloat().coerceAtLeast(1f)
            val targetWordWPx = TARGET_WORDMARK_W * pxPerUnit
            val scaledFontPx = (56f * pxPerUnit) * (targetWordWPx / measuredW)
            val scaledFontSp = with(density) { scaledFontPx.toSp() }

            val finalLayout = textMeasurer.measure(
                text = WORDMARK_TEXT,
                style = TextStyle(
                    fontFamily = wordmarkFontFamily,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = scaledFontSp,
                    letterSpacing = (-0.02).em,
                ),
                maxLines = 1,
                softWrap = false,
            )

            val wordBoxW = finalLayout.size.width.toFloat()
            val wordBoxH = finalLayout.size.height.toFloat()
            val wordStartInStageUnits = (STAGE_W - wordBoxW / pxPerUnit) / 2f

            val letterLeftsStage = FloatArray(WORDMARK_TEXT.length)
            val letterWidthsStage = FloatArray(WORDMARK_TEXT.length)
            for (i in WORDMARK_TEXT.indices) {
                val leftPx = finalLayout.getHorizontalPosition(i, usePrimaryDirection = true)
                val rightPx = finalLayout.getHorizontalPosition(i + 1, usePrimaryDirection = true)
                letterLeftsStage[i] = wordStartInStageUnits + leftPx / pxPerUnit
                letterWidthsStage[i] = ((rightPx - leftPx) / pxPerUnit).coerceAtLeast(1f)
            }

            val xl = letterLeftsStage.first()
            val xr = letterLeftsStage.last() + letterWidthsStage.last()
            val xo = letterLeftsStage[1] + letterWidthsStage[1] / 2f
            val wt = WORD_TOP
            val h = WORD_HEIGHT
            val ym = wt + h * 0.53f
            val yb = wt + h + 18f
            val r = (yb - ym) / 2f
            val cx = xr + 34f
            val a = cx + 30f
            val arc = (PI * r).toFloat()
            val ld = a + arc + (cx - xo)
            val yO = ym

            val routePathPx = Path().apply {
                moveTo(-30f * pxPerUnit, ym * pxPerUnit)
                lineTo(cx * pxPerUnit, ym * pxPerUnit)
                arcTo(
                    rect = Rect(
                        left = (cx - r) * pxPerUnit,
                        top = ym * pxPerUnit,
                        right = (cx + r) * pxPerUnit,
                        bottom = yb * pxPerUnit
                    ),
                    startAngleDegrees = -90f,
                    sweepAngleDegrees = 180f,
                    forceMoveTo = false
                )
                lineTo((xl - 30f) * pxPerUnit, yb * pxPerUnit)
            }

            val wakeTimes = FloatArray(WORDMARK_TEXT.length) { i ->
                val tg = letterLeftsStage[i] + letterWidthsStage[i] / 2f + 30f - 8f
                var found = 1.5f
                var q = 0.7f
                while (q < 1.6f) {
                    val s = ld * easeInOutCubic(seg(q, 0.70f, 1.55f))
                    if (s >= tg) {
                        found = q
                        break
                    }
                    q += 0.004f
                }
                found
            }

            WordmarkGeometry(
                fontSizeSp = scaledFontSp,
                textHeightPx = wordBoxH,
                letterLeftsStage = letterLeftsStage,
                letterWidthsStage = letterWidthsStage,
                xl = xl,
                xr = xr,
                xo = xo,
                wt = wt,
                h = h,
                ym = ym,
                yb = yb,
                r = r,
                cx = cx,
                a = a,
                arc = arc,
                ld = ld,
                yO = yO,
                routePathPx = routePathPx,
                wakeTimes = wakeTimes,
            )
        }

        val pathMeasure = remember(wordGeom) { PathMeasure() }
        val routeSegmentPath = remember { Path() }
        val pinPath = remember(pxPerUnit) {
            Path().apply {
                fillType = PathFillType.EvenOdd
                moveTo(0f, 0f)
                cubicTo(
                    -4f * pxPerUnit, -8f * pxPerUnit,
                    -14f * pxPerUnit, -14f * pxPerUnit,
                    -14f * pxPerUnit, -26f * pxPerUnit
                )
                arcTo(
                    rect = Rect(
                        left = -14f * pxPerUnit,
                        top = -40f * pxPerUnit,
                        right = 14f * pxPerUnit,
                        bottom = -12f * pxPerUnit
                    ),
                    startAngleDegrees = 180f,
                    sweepAngleDegrees = 180f,
                    forceMoveTo = false
                )
                cubicTo(
                    14f * pxPerUnit, -14f * pxPerUnit,
                    4f * pxPerUnit, -8f * pxPerUnit,
                    0f, 0f
                )
                close()
                addOval(
                    Rect(
                        left = -5.5f * pxPerUnit,
                        top = -31.5f * pxPerUnit,
                        right = 5.5f * pxPerUnit,
                        bottom = -20.5f * pxPerUnit
                    )
                )
            }
        }

        val t = if (isReducedMotion) TOTAL_DURATION_SEC else timelineSec.value
        val reducedAlpha = if (isReducedMotion) smoothstep(timelineSec.value) else 1f

        // Radial background stage (matches radial-gradient(120% 60% at 50% 52%, #0F2236 0%, #0A1522 70%))
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(bgCenter, bgOuter),
                    center = Offset(size.width * 0.50f, size.height * 0.52f),
                    radius = maxOf(size.width * 0.72f, size.height * 0.44f)
                )
            )
        }

        // Centered scaled 390x844 lockup + logo + tagline container
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = reducedAlpha }
        ) {
            // Lockup container scales gently 1.05 -> 1.00 during Scene 4 settle (2.50-3.20s)
            val lockupScale = if (isReducedMotion) {
                1f
            } else {
                1f + 0.05f * (1f - easeOutCubic(seg(t, 2.50f, 3.20f)))
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(
                            pivotFractionX = (stageOriginX + 195f * pxPerUnit) / maxWPx,
                            pivotFractionY = (stageOriginY + 422f * pxPerUnit) / maxHPx
                        )
                        scaleX = lockupScale
                        scaleY = lockupScale
                    }
            ) {
                // 1. Curved Blue Route Path (0.70-1.55s draw, 1.95-2.40s retract)
                if (!isReducedMotion && t > 0.70f) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val ms = if (t < 1.55f) routeSAt(t, wordGeom.ld) else wordGeom.ld
                        val s0 = wordGeom.ld * easeInOutCubic(seg(t, 1.95f, 2.40f))
                        val visibleLen = (ms - s0).coerceAtLeast(0f)
                        if (visibleLen > 0.5f) {
                            pathMeasure.setPath(wordGeom.routePathPx, forceClosed = false)
                            routeSegmentPath.reset()
                            pathMeasure.getSegment(
                                startDistance = s0 * pxPerUnit,
                                stopDistance = ms * pxPerUnit,
                                destination = routeSegmentPath,
                                startWithMoveTo = true
                            )
                            withTransform({
                                translate(left = stageOriginX, top = stageOriginY)
                            }) {
                                drawPath(
                                    path = routeSegmentPath,
                                    color = routeBlue,
                                    style = Stroke(width = 2f * pxPerUnit, cap = StrokeCap.Round)
                                )
                            }
                        }
                    }
                }

                // 2. Kinetic Staggered Wordmark: N O C T U R N E
                val wordYOffsetPx = (wordGeom.wt + (wordGeom.h * pxPerUnit - wordGeom.textHeightPx) / (2f * pxPerUnit)) * pxPerUnit
                val baselineClipShape = remember(wordGeom, pxPerUnit) {
                    BottomBaselineClipShape(
                        clipBottomPx = (wordGeom.wt + wordGeom.h) * pxPerUnit - wordYOffsetPx
                    )
                }
                val isBeforeClipRelease = !isReducedMotion && t < 0.90f

                for (i in WORDMARK_TEXT.indices) {
                    val ch = WORDMARK_TEXT[i].toString()
                    val st = 0.04f * i
                    val e = if (isReducedMotion) 1f else easeOutBack(seg(t, st, st + 0.40f), 1.5f)
                    var yUnits = 70f * (1f - e)
                    var rotDeg = (1f - e) * if (i % 2 == 1) -10f else 10f

                    if (!isReducedMotion) {
                        val idle = 1.2f * (1f - seg(t, 2.90f, 3.30f))
                        yUnits += sin(t * 6f + i * 1.3f) * idle * seg(t, 0.50f, 0.90f)

                        val dt = t - wordGeom.wakeTimes[i]
                        if (dt > 0f) {
                            val k = exp(-dt * 6f) * sin(dt * 20f)
                            yUnits -= 12f * k
                            rotDeg += (if (i % 2 == 1) 4f else -4f) * k
                        }
                        val d2 = t - (3.10f + i * 0.03f)
                        if (d2 > 0f) {
                            yUnits -= 4f * exp(-d2 * 8f) * sin(min(d2, 0.5f) * 22f)
                        }
                    }

                    val dtColor = t - wordGeom.wakeTimes[i]
                    var letterColor = if (isReducedMotion) {
                        mistColor
                    } else {
                        lerpColor(steelColor, mistColor, seg(dtColor, 0f, 0.15f))
                    }
                    var letterScale = 1f
                    if (!isReducedMotion && i == 1 && t > 1.85f) {
                        val q = t - 1.85f
                        val greenMix = seg(t, 1.85f, 1.95f) * (1f - seg(t, 2.30f, 2.70f))
                        letterColor = lerpColor(mistColor, greenColor, greenMix)
                        letterScale = 1f + 0.14f * exp(-q * 7f) * sin(q * 24f)
                    }

                    val blurUnits = if (!isReducedMotion && e < 0.98f) 4f * (1f - e.coerceIn(0f, 1f)) else 0f
                    val letterAlpha = if (isReducedMotion) 1f else e.coerceIn(0f, 1f)
                    val leftPx = stageOriginX + wordGeom.letterLeftsStage[i] * pxPerUnit
                    val topPx = stageOriginY + wordYOffsetPx
                    val widthDp = with(density) { (wordGeom.letterWidthsStage[i] * pxPerUnit).toDp() }

                    Box(
                        modifier = Modifier
                            .offset { IntOffset(leftPx.roundToInt(), topPx.roundToInt()) }
                            .width(widthDp)
                            .then(if (isBeforeClipRelease) Modifier.clip(baselineClipShape) else Modifier),
                        contentAlignment = Alignment.Center
                    ) {
                        BasicText(
                            text = ch,
                            style = TextStyle(
                                color = letterColor,
                                fontFamily = wordmarkFontFamily,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = wordGeom.fontSizeSp,
                                textAlign = TextAlign.Center,
                            ),
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .then(
                                    if (blurUnits > 0.15f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        Modifier.blur((blurUnits * stageScaleDp).dp)
                                    } else {
                                        Modifier
                                    }
                                )
                                .graphicsLayer {
                                    alpha = letterAlpha
                                    translationY = yUnits * pxPerUnit
                                    rotationZ = rotDeg
                                    scaleX = letterScale
                                    scaleY = letterScale
                                }
                        )
                    }
                }

                // 3. Expanding Green Arrival Rings, Destination Pin & Traveling Amber/Green Marker
                if (!isReducedMotion) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        withTransform({
                            translate(left = stageOriginX, top = stageOriginY)
                        }) {
                            // Two staggered expanding green arrival rings (1.85-2.57s)
                            for (k in 0..1) {
                                val u = seg(t, 1.85f + k * 0.17f, 2.40f + k * 0.17f)
                                if (u > 0f && u < 1f) {
                                    drawCircle(
                                        color = greenColor.copy(alpha = 0.85f * (1f - u)),
                                        radius = (10f + 46f * easeOutCubic(u)) * pxPerUnit,
                                        center = Offset(wordGeom.xo * pxPerUnit, wordGeom.yO * pxPerUnit),
                                        style = Stroke(width = (3f - 2f * u) * pxPerUnit)
                                    )
                                }
                            }

                            // Geometric destination pin settling inside 'O' (1.88-2.50s)
                            val pinScale = (easeOutBack(seg(t, 1.88f, 2.16f), 1.9f) *
                                (1f - easeInCubic(seg(t, 2.30f, 2.50f)))).coerceAtLeast(0f)
                            if (pinScale > 0.005f) {
                                withTransform({
                                    translate(wordGeom.xo * pxPerUnit, wordGeom.yO * pxPerUnit)
                                    scale(pinScale, pinScale, pivot = Offset.Zero)
                                }) {
                                    drawPath(path = pinPath, color = greenColor)
                                }
                            }

                            // Traveling Route Marker (0.70-1.55s curve -> 1.55-1.85s O landing -> 1.85-2.55s green resolve)
                            if (t >= 0.70f) {
                                val mx: Float
                                val my: Float
                                val ang: Float
                                val f: Float
                                if (t < 1.55f) {
                                    val sNow = routeSAt(t, wordGeom.ld)
                                    val p = routePos(sNow, wordGeom)
                                    mx = p.x
                                    my = p.y
                                    ang = p.angleDeg
                                    val sp = (routeSAt(t + 0.01f, wordGeom.ld) - routeSAt(t - 0.01f, wordGeom.ld)) / 0.02f
                                    f = 1f + min(sp / 1500f, 0.45f)
                                } else {
                                    val u = seg(t, 1.55f, 1.85f)
                                    mx = wordGeom.xo
                                    my = wordGeom.yb + (wordGeom.yO - wordGeom.yb) * easeOutBack(u, 1.3f)
                                    ang = -90f
                                    f = 1f + 0.5f * sin(PI.toFloat() * u)
                                }

                                val ds = 1f - easeInOutCubic(seg(t, 2.30f, 2.55f))
                                if (ds > 0.005f) {
                                    val markerColor = if (t >= 1.85f) {
                                        lerpColor(amberColor, greenColor, seg(t, 1.85f, 1.95f))
                                    } else {
                                        amberColor
                                    }
                                    val holeAlpha = 1f - seg(t, 1.85f, 1.95f)
                                    withTransform({
                                        translate(mx * pxPerUnit, my * pxPerUnit)
                                        rotate(ang, pivot = Offset.Zero)
                                        scale(f * ds, ds / sqrt(f), pivot = Offset.Zero)
                                    }) {
                                        drawCircle(
                                            color = markerColor,
                                            radius = 7f * pxPerUnit,
                                            center = Offset.Zero
                                        )
                                        if (holeAlpha > 0.01f) {
                                            drawCircle(
                                                color = cutoutColor.copy(alpha = holeAlpha),
                                                radius = 2.4f * pxPerUnit,
                                                center = Offset.Zero
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 4. Three-Colour Calibration Bar growing outward from 'O' (2.30-2.95s)
                val calWidthUnits = (wordGeom.xr - wordGeom.xl).coerceAtLeast(1f)
                val calLeftPx = stageOriginX + wordGeom.xl * pxPerUnit
                val calTopPx = stageOriginY + (wordGeom.yb - 2f) * pxPerUnit
                val g = if (isReducedMotion) 1f else easeOutCubic(seg(t, 2.30f, 2.95f))
                val rightClipPx = (wordGeom.xr - wordGeom.xo) * (1f - g) * pxPerUnit
                val leftClipPx = (wordGeom.xo - wordGeom.xl) * (1f - g) * pxPerUnit
                val calShape = remember(pxPerUnit) { RoundedCornerShape((2f * stageScaleDp).dp) }

                Row(
                    modifier = Modifier
                        .offset { IntOffset(calLeftPx.roundToInt(), calTopPx.roundToInt()) }
                        .width(with(density) { (calWidthUnits * pxPerUnit).toDp() })
                        .height(with(density) { (4f * pxPerUnit).toDp() })
                        .clip(HorizontalExpandClipShape(leftInsetPx = leftClipPx, rightInsetPx = rightClipPx))
                        .clip(calShape)
                ) {
                    Box(modifier = Modifier.weight(0.34f).fillMaxSize().background(amberColor))
                    Box(modifier = Modifier.weight(0.32f).fillMaxSize().background(calMistColor))
                    Box(modifier = Modifier.weight(0.34f).fillMaxSize().background(greenColor))
                }
            }

            // 5. Scene 4: Approved Original NOCTURNE Logo Reveal (2.55-3.10s)
            val logoU = if (isReducedMotion) 1f else seg(t, 2.55f, 3.10f)
            if (logoU > 0f) {
                val logoClipTopFraction = if (isReducedMotion) 0f else 1f - easeOutCubic(logoU)
                val eb = if (isReducedMotion) 1f else easeOutBack(logoU, 1.4f)
                val logoLeftPx = stageOriginX + 147f * pxPerUnit
                val logoTopPx = stageOriginY + 250f * pxPerUnit
                val logoSizeDp = with(density) { (96f * pxPerUnit).toDp() }
                val logoScale = 0.7f + 0.3f * eb

                Box(
                    modifier = Modifier
                        .offset { IntOffset(logoLeftPx.roundToInt(), logoTopPx.roundToInt()) }
                        .size(logoSizeDp)
                        .clip(TopVerticalRevealClipShape(topHiddenFraction = logoClipTopFraction))
                        .graphicsLayer {
                            translationY = 14f * (1f - eb) * pxPerUnit
                            scaleX = logoScale
                            scaleY = logoScale
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = logoPainter,
                        contentDescription = "NOCTURNE logo",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // 6. Staggered Word-by-Word Tagline Reveal (2.85-3.70s)
            val tagLeftPx = stageOriginX
            val tagTopPx = stageOriginY + 506f * pxPerUnit
            val tagWidthDp = with(density) { stageWpx.toDp() }
            val tagFontSp = with(density) { (17f * pxPerUnit).toSp() }
            val tagLineHeightSp = with(density) { (24f * pxPerUnit).toSp() }

            Row(
                horizontalArrangement = Arrangement.spacedBy(
                    space = with(density) { (4.5f * pxPerUnit).toDp() },
                    alignment = Alignment.CenterHorizontally
                ),
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier
                    .offset { IntOffset(tagLeftPx.roundToInt(), tagTopPx.roundToInt()) }
                    .width(tagWidthDp)
                    .padding(horizontal = with(density) { (14f * pxPerUnit).toDp() })
            ) {
                for (i in TAGLINE_WORDS.indices) {
                    val wu = if (isReducedMotion) {
                        1f
                    } else {
                        easeOutCubic(seg(t, 2.85f + i * 0.06f, 3.25f + i * 0.06f))
                    }
                    Box(modifier = Modifier.clipToBounds()) {
                        BasicText(
                            text = TAGLINE_WORDS[i],
                            style = TextStyle(
                                color = steelColor,
                                fontFamily = taglineFontFamily,
                                fontStyle = FontStyle.Italic,
                                fontWeight = FontWeight.Light,
                                fontSize = tagFontSp,
                                lineHeight = tagLineHeightSp,
                            ),
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .padding(horizontal = with(density) { (1.5f * pxPerUnit).toDp() })
                                .graphicsLayer {
                                    translationY = (1f - wu) * (28f * pxPerUnit)
                                }
                        )
                    }
                }
            }
        }
    }
}

// =================================================================================================
// Programmatic 3.70s Sonic Identity Synthesizer & Streaming AudioTrack Engine
// =================================================================================================

private class NocturneProgrammaticSonicEngine(
    private val appContext: Context,
) {
    private val released = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val trackLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var audioTrack: AudioTrack? = null

    fun playIfAllowed() {
        val gateResult = evaluatePlaybackGate(appContext)
        if (!gateResult.allowed) {
            Log.i(AUDIO_LOG_TAG, "Splash audio suppressed: ${gateResult.reason}")
            return
        }
        if (released.get() || !started.compareAndSet(false, true)) return

        scope.launch {
            var localTrack: AudioTrack? = null
            var totalSamplesWritten = 0
            try {
                val track = buildStreamingStereoTrack(gateResult.streamVolume, gateResult.streamMaxVolume)
                    ?: return@launch
                localTrack = track

                var abortEarly = false
                synchronized(trackLock) {
                    if (released.get()) {
                        abortEarly = true
                    } else {
                        audioTrack = track
                    }
                }
                if (abortEarly) {
                    releaseTrackSafely(track)
                    return@launch
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    track.setVolume(AUDIO_PLAYBACK_GAIN)
                }

                // Synthesize and pre-fill the first 2 chunks (~46ms) before play() for zero underruns.
                val synthState = NocturneSonicSynthesisState()
                val totalFrames = (AUDIO_SAMPLE_RATE * AUDIO_DURATION_SEC).roundToInt()
                val chunkShorts = ShortArray(STREAM_CHUNK_FRAMES * 2)
                var frameCursor = 0
                val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val focusLost = AtomicBoolean(false)
                val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS ||
                        change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                    ) {
                        focusLost.set(true)
                    }
                }
                val focusRequest = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build()
                        )
                        .setOnAudioFocusChangeListener(focusListener)
                        .build()
                } else {
                    null
                }
                if (audioManager != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                        audioManager.requestAudioFocus(focusRequest)
                    } else {
                        @Suppress("DEPRECATION")
                        audioManager.requestAudioFocus(
                            focusListener,
                            AudioManager.STREAM_MUSIC,
                            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                        )
                    }
                }

                try {
                    val prefillFrames = min(STREAM_CHUNK_FRAMES * 2, totalFrames)
                    val firstShorts = ShortArray(prefillFrames * 2)
                    synthState.renderChunk(startFrame = 0, frameCount = prefillFrames, outInterleaved = firstShorts)
                    if (!writeAll(track, firstShorts, prefillFrames * 2)) {
                        Log.w(AUDIO_LOG_TAG, "AudioTrack initial prefill write failed; aborting playback.")
                        return@launch
                    }
                    totalSamplesWritten += prefillFrames * 2
                    frameCursor = prefillFrames

                    track.play()
                    val playStateAfterStart = track.playState
                    Log.i(
                        AUDIO_LOG_TAG,
                        "AudioTrack started: sampleRate=$AUDIO_SAMPLE_RATE, state=${track.state}, " +
                            "playState=$playStateAfterStart, musicVol=${gateResult.streamVolume}/${gateResult.streamMaxVolume}, " +
                            "prefillFrames=$prefillFrames"
                    )
                    if (playStateAfterStart != AudioTrack.PLAYSTATE_PLAYING) {
                        Log.w(AUDIO_LOG_TAG, "AudioTrack did not enter PLAYSTATE_PLAYING (playState=$playStateAfterStart).")
                        return@launch
                    }

                    while (frameCursor < totalFrames && isActive && !released.get()) {
                        // Do NOT check isMusicActive mid-stream because NOCTURNE's own playing AudioTrack flips it true.
                        if (focusLost.get() || !canContinueStreaming(appContext)) {
                            Log.i(AUDIO_LOG_TAG, "Stopping splash audio mid-stream due to audio state/focus change.")
                            break
                        }
                        val count = min(STREAM_CHUNK_FRAMES, totalFrames - frameCursor)
                        synthState.renderChunk(startFrame = frameCursor, frameCount = count, outInterleaved = chunkShorts)
                        if (!writeAll(track, chunkShorts, count * 2)) {
                            Log.w(AUDIO_LOG_TAG, "AudioTrack stream write aborted at frame $frameCursor.")
                            break
                        }
                        totalSamplesWritten += count * 2
                        frameCursor += count
                    }

                    if (!released.get() && isActive) {
                        runCatching { track.stop() } // Drains queued tail samples cleanly for MODE_STREAM.
                        Log.i(AUDIO_LOG_TAG, "AudioTrack completed cleanly: samplesWritten=$totalSamplesWritten")
                    }
                } finally {
                    if (audioManager != null) {
                        runCatching {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                                audioManager.abandonAudioFocusRequest(focusRequest)
                            } else {
                                @Suppress("DEPRECATION")
                                audioManager.abandonAudioFocus(focusListener)
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                Log.i(AUDIO_LOG_TAG, "AudioTrack coroutine cancelled cleanly.")
            } catch (err: Throwable) {
                Log.e(AUDIO_LOG_TAG, "AudioTrack playback failure: ${err.message}", err)
            } finally {
                if (localTrack != null) {
                    synchronized(trackLock) {
                        if (audioTrack === localTrack) {
                            audioTrack = null
                        }
                    }
                    releaseTrackSafely(localTrack)
                }
            }
        }
    }

    private fun writeAll(track: AudioTrack, samples: ShortArray, sampleCount: Int): Boolean {
        var offset = 0
        while (offset < sampleCount && !released.get()) {
            val written = track.write(samples, offset, sampleCount - offset)
            if (written < 0) {
                Log.w(AUDIO_LOG_TAG, "AudioTrack.write returned error code $written")
                return false
            }
            if (written == 0) {
                Thread.sleep(6L)
            } else {
                offset += written
            }
        }
        return offset == sampleCount
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        scope.cancel()
        val trackToRelease = synchronized(trackLock) {
            val current = audioTrack
            audioTrack = null
            current
        }
        if (trackToRelease != null) {
            releaseTrackSafely(trackToRelease)
        }
    }

    private fun releaseTrackSafely(track: AudioTrack) {
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
                track.flush()
                track.stop()
            }
        }.onFailure { err ->
            Log.w(AUDIO_LOG_TAG, "AudioTrack stop warning: ${err.message}")
        }
        runCatching { track.release() }
            .onFailure { err -> Log.w(AUDIO_LOG_TAG, "AudioTrack release warning: ${err.message}") }
    }

    private fun buildStreamingStereoTrack(streamVol: Int, streamMaxVol: Int): AudioTrack? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            Log.w(AUDIO_LOG_TAG, "AudioTrack.Builder unavailable on SDK ${Build.VERSION.SDK_INT}.")
            return null
        }
        val minBytes = AudioTrack.getMinBufferSize(
            AUDIO_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBytes <= 0) {
            Log.e(AUDIO_LOG_TAG, "Invalid AudioTrack.getMinBufferSize=$minBytes")
            return null
        }
        val chunkBytes = STREAM_CHUNK_FRAMES * 2 * 2 // 2 channels * 2 bytes/sample
        val bufferBytes = maxOf(minBytes * 2, chunkBytes * 4)

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(AUDIO_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.onFailure { err ->
            Log.e(AUDIO_LOG_TAG, "AudioTrack.Builder failed: ${err.message}", err)
        }.getOrNull() ?: return null

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            Log.e(
                AUDIO_LOG_TAG,
                "AudioTrack failed STATE_INITIALIZED (state=${track.state}, bufferBytes=$bufferBytes, vol=$streamVol/$streamMaxVol)"
            )
            runCatching { track.release() }
            return null
        }
        return track
    }

    /**
     * Stateful chunked PCM synthesizer synchronized to the 3.70s choreography:
     * - 0.00–0.70s (Wordmark): D3/A3 warm harmonic bed + subtle staggered letter shimmer chimes
     * - 0.70–1.55s (Journey): Continuous tonal glide (A4 -> E5 -> A4) panning L -> R -> center
     * - 1.55–1.85s (Marker Landing): Tactile soft wood/bell settling resonance into D4 inside 'O'
     * - 1.85–2.55s (The Surprise): Warm green D-major add9 resonance blooming with arrival rings
     * - 2.30–2.95s (Calibration Line): Balanced fifth/octave harmonic resolution expanding outward
     * - 2.55–3.10s (Logo Reveal): Gentle felt-celesta confirmation (F#5 -> A5)
     * - 2.85–3.70s (Tagline): Smooth velvet decay to complete silence
     */
}

internal class NocturneSonicSynthesisState {
        private var glidePhase = 0.0
        private var glideFifthPhase = 0.0
        private val twoPi = 2.0 * PI
        private val invSr = 1.0 / AUDIO_SAMPLE_RATE

        // Soft letter-rise harmonic bells (staggered 0.00..0.32s)
        private val letterBellFreqs = doubleArrayOf(587.33, 659.26, 739.99, 880.00, 987.77, 880.00, 739.99, 1174.66)

        // Arrival & logo felt-celesta confirmation notes
        private val arrivalStarts = doubleArrayOf(1.85, 2.02, 2.35, 2.62, 2.80)
        private val arrivalFreqs = doubleArrayOf(293.6648, 440.0000, 587.3295, 739.9888, 880.0000) // D4, A4, D5, F#5, A5
        private val arrivalDecay = doubleArrayOf(0.42, 0.38, 0.36, 0.44, 0.52)
        private val arrivalAmps = doubleArrayOf(0.32, 0.28, 0.24, 0.26, 0.22)
        private val arrivalPans = doubleArrayOf(0.0, -0.14, 0.14, -0.06, 0.06)

        fun renderChunk(startFrame: Int, frameCount: Int, outInterleaved: ShortArray) {
            for (localIdx in 0 until frameCount) {
                val frame = startFrame + localIdx
                val t = frame * invSr
                var l = 0.0
                var r = 0.0

                // 1. Continuous D-major warm foundation across 0.00–3.66s
                if (t < 3.66) {
                    val bedIn = smoothstepDouble(normDouble(t, 0.00, 0.28))
                    val bedOut = 1.0 - smoothstepDouble(normDouble(t, 2.85, 3.66))
                    val bedEnv = bedIn * bedOut * 0.20
                    val d3 = sin(twoPi * 146.8324 * t) * 0.60 + sin(twoPi * 293.6648 * t) * 0.16
                    val a3 = sin(twoPi * 220.0000 * t) * 0.34
                    val bed = (d3 + a3) * bedEnv
                    l += bed * 0.96
                    r += bed * 1.04
                }

                // 2. Scene 1 (0.00-0.70s): Subtle staggered kinetic letter harmonic textures
                if (t < 0.90) {
                    for (i in 0 until 8) {
                        val dt = t - (i * 0.045)
                        if (dt > 0.0 && dt < 0.42) {
                            val env = smoothstepDouble(normDouble(dt, 0.0, 0.014)) * exp(-dt / 0.085) * 0.065
                            val f = letterBellFreqs[i]
                            val tone = sin(twoPi * f * dt) * env
                            val pan = -0.35 + (i / 7.0) * 0.70
                            l += tone * (1.0 - pan) * 0.5
                            r += tone * (1.0 + pan) * 0.5
                        }
                    }
                }

                // 3. Scene 2 (0.70-1.55s): Smooth curved route marker travel tone (A4 -> E5 -> A4)
                if (t in 0.68..1.60) {
                    val u = normDouble(t, 0.70, 1.55)
                    val arcLift = sin(PI * smootherstepDouble(u))
                    val freq = 440.0 + 219.26 * arcLift // A4 -> E5 around curve -> A4
                    glidePhase += twoPi * freq * invSr
                    glideFifthPhase += twoPi * (freq * 1.5) * invSr

                    val env = smoothstepDouble(normDouble(t, 0.68, 0.80)) *
                        (1.0 - smoothstepDouble(normDouble(t, 1.46, 1.60))) * 0.21
                    val pulse = 0.88 + 0.12 * sin(twoPi * 7.5 * (t - 0.70))
                    val tone = (
                        sin(glidePhase) * 0.76 +
                            sin(glidePhase * 2.0) * 0.16 +
                            sin(glideFifthPhase) * 0.08
                        ) * env * pulse

                    val pan = sin(PI * u) * 0.42 - 0.18 * (1.0 - u)
                    l += tone * (1.0 - pan) * 0.55
                    r += tone * (1.0 + pan) * 0.55
                }

                // 4. Marker landing (1.55-1.85s): Tactile settling thud + tonal lock into 'O'
                if (t in 1.55..2.05) {
                    val dt = t - 1.55
                    val slideFreq = 392.0 - (392.0 - 293.6648) * smoothstepDouble(normDouble(dt, 0.0, 0.28))
                    val bodyEnv = smoothstepDouble(normDouble(dt, 0.0, 0.018)) * exp(-dt / 0.13) * 0.28
                    val settle = (sin(twoPi * slideFreq * dt) * 0.82 + sin(twoPi * 146.8324 * dt) * 0.24) * bodyEnv
                    val pan = -0.18 * (1.0 - smoothstepDouble(normDouble(dt, 0.0, 0.28)))
                    l += settle * (1.0 - pan) * 0.55
                    r += settle * (1.0 + pan) * 0.55
                }

                // 5. Scene 3 & 4 (1.85-3.70s): Green arrival resonance + Calibration resolution + Logo confirmation
                for (n in arrivalStarts.indices) {
                    val dt = t - arrivalStarts[n]
                    if (dt > 0.0) {
                        val attack = smoothstepDouble(normDouble(dt, 0.0, 0.024))
                        val decay = exp(-dt / arrivalDecay[n])
                        val harmDecay = exp(-dt / (arrivalDecay[n] * 0.36))
                        val f = arrivalFreqs[n]
                        val note = (
                            sin(twoPi * f * dt) * 0.80 +
                                sin(twoPi * f * 2.0 * dt) * 0.17 * harmDecay +
                                sin(twoPi * f * 3.0 * dt) * 0.03 * exp(-dt / 0.05)
                            ) * attack * decay * arrivalAmps[n]
                        val pan = arrivalPans[n]
                        l += note * (1.0 - pan) * 0.65
                        r += note * (1.0 + pan) * 0.65
                    }
                }

                // 6. Calibration shimmer pad (2.30-3.35s) expanding symmetrically
                if (t in 2.30..3.40) {
                    val padEnv = smoothstepDouble(normDouble(t, 2.30, 2.52)) *
                        (1.0 - smoothstepDouble(normDouble(t, 2.95, 3.40))) * 0.12
                    val pad = (sin(twoPi * 369.9944 * t) * 0.55 + sin(twoPi * 659.2551 * t) * 0.45) * padEnv
                    l += pad * 0.94
                    r += pad * 1.06
                }

                // Calibrated soft-knee limiter + click-free start/end fades
                val masterFade = smoothstepDouble(normDouble(t, 0.0, 0.015)) *
                    (1.0 - smoothstepDouble(normDouble(t, 3.56, AUDIO_DURATION_SEC)))
                val shapedL = tanh(l * 1.35) / 1.35 * TARGET_PEAK_LINEAR * masterFade
                val shapedR = tanh(r * 1.35) / 1.35 * TARGET_PEAK_LINEAR * masterFade

                outInterleaved[localIdx * 2] = (shapedL * Short.MAX_VALUE).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                outInterleaved[localIdx * 2 + 1] = (shapedR * Short.MAX_VALUE).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
    }

// =================================================================================================
// Geometry, Shapes, System Policy & Easing Helpers
// =================================================================================================

private data class WordmarkGeometry(
    val fontSizeSp: androidx.compose.ui.unit.TextUnit,
    val textHeightPx: Float,
    val letterLeftsStage: FloatArray,
    val letterWidthsStage: FloatArray,
    val xl: Float,
    val xr: Float,
    val xo: Float,
    val wt: Float,
    val h: Float,
    val ym: Float,
    val yb: Float,
    val r: Float,
    val cx: Float,
    val a: Float,
    val arc: Float,
    val ld: Float,
    val yO: Float,
    val routePathPx: Path,
    val wakeTimes: FloatArray,
)

private data class RoutePoint(val x: Float, val y: Float, val angleDeg: Float)

private fun routeSAt(q: Float, ld: Float): Float = ld * easeInOutCubic(seg(q, 0.70f, 1.55f))

private fun routePos(s: Float, g: WordmarkGeometry): RoutePoint {
    if (s <= g.a) return RoutePoint(-30f + s, g.ym, 0f)
    if (s <= g.a + g.arc) {
        val th = (s - g.a) / g.r
        return RoutePoint(
            x = g.cx + g.r * sin(th),
            y = g.ym + g.r - g.r * cos(th),
            angleDeg = th * 180f / PI.toFloat()
        )
    }
    return RoutePoint(g.cx - (s - g.a - g.arc), g.yb, 180f)
}

private class BottomBaselineClipShape(private val clipBottomPx: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val margin = size.height * 2f + 120f
        return Outline.Rectangle(
            Rect(
                left = -margin,
                top = -margin,
                right = size.width + margin,
                bottom = clipBottomPx.coerceAtLeast(1f)
            )
        )
    }
}

private class HorizontalExpandClipShape(
    private val leftInsetPx: Float,
    private val rightInsetPx: Float,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val l = leftInsetPx.coerceIn(0f, size.width)
        val r = (size.width - rightInsetPx).coerceIn(l, size.width)
        return Outline.Rectangle(Rect(left = l, top = 0f, right = r, bottom = size.height))
    }
}

private class TopVerticalRevealClipShape(private val topHiddenFraction: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val topPx = (size.height * topHiddenFraction).coerceIn(0f, size.height)
        return Outline.Rectangle(Rect(left = 0f, top = topPx, right = size.width, bottom = size.height))
    }
}

private object NocturneSplashPalette {
    val Ink = Color(0xFF0A1522)
    val Deep = Color(0xFF0F2236)
    val Mist = Color(0xFFE8EEF4)
    val Steel = Color(0xFF9DB0C4)
    val Blue = Color(0xFF5E8DBD)
    val Amber = Color(0xFFF4B942)
    val Green = Color(0xFF56A67A)

    val LightBg = Color(0xFFF4F7FA)
    val LightCenter = Color(0xFFFFFFFF)
    val LightInk = Color(0xFF0F1A26)
    val LightSteel = Color(0xFF556B82)
    val LightBlue = Color(0xFF2F6FAE)
    val LightCalMist = Color(0xFFD5DFE9)
}

internal data class AudioGateResult(
    val allowed: Boolean,
    val reason: String,
    val streamVolume: Int = 0,
    val streamMaxVolume: Int = 15,
)

private const val AUDIO_LOG_TAG = "NocturneSplashAudio"
private const val WORDMARK_TEXT = "NOCTURNE"
private val TAGLINE_WORDS = arrayOf("Someone", "ought", "to", "know", "when", "you", "get", "there.")

private const val STAGE_W = 390f
private const val STAGE_H = 844f
private const val WORD_TOP = 392f
private const val WORD_HEIGHT = 56f
private const val TARGET_WORDMARK_W = 322f

private const val TOTAL_DURATION_SEC = 3.70f
private const val FULL_DURATION_MS = 3700
private const val REDUCED_DURATION_MS = 700

private const val AUDIO_SAMPLE_RATE = 44100
private const val AUDIO_DURATION_SEC = 3.70
private const val STREAM_CHUNK_FRAMES = 1024
private const val TARGET_PEAK_LINEAR = 0.5623 // -5.0 dBFS peak, polite and clear
private const val AUDIO_PLAYBACK_GAIN = 0.90f

private fun isReducedMotionEnabled(context: Context): Boolean {
    val systemReduced = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    }.getOrDefault(false)
    val appReduced = runCatching {
        context.getSharedPreferences("nocturne_settings", Context.MODE_PRIVATE)
            .getBoolean("reduce_motion", false)
    }.getOrDefault(false)
    return systemReduced || appReduced
}

internal fun evaluatePlaybackGate(context: Context): AudioGateResult {
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        ?: return AudioGateResult(false, "AudioManager unavailable")
    if (audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
        return AudioGateResult(false, "ringerMode=${audioManager.ringerMode} (silent or vibrate)")
    }
    if (audioManager.isMusicActive) {
        return AudioGateResult(false, "external media playback active (isMusicActive=true)")
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val filter = notificationManager?.currentInterruptionFilter
            ?: NotificationManager.INTERRUPTION_FILTER_ALL
        if (filter != NotificationManager.INTERRUPTION_FILTER_ALL) {
            return AudioGateResult(false, "Do Not Disturb active (interruptionFilter=$filter)")
        }
    }
    val streamVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
    val streamMax = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    if (streamVol <= 0) {
        return AudioGateResult(false, "STREAM_MUSIC volume is 0", streamVol, streamMax)
    }
    return AudioGateResult(true, "allowed", streamVol, streamMax)
}

internal fun canContinueStreaming(context: Context): Boolean {
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
    if (audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        if (filter != NotificationManager.INTERRUPTION_FILTER_ALL) return false
    }
    return audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) > 0
}

private fun seg(t: Float, a: Float, b: Float): Float = ((t - a) / (b - a)).coerceIn(0f, 1f)

private fun easeOutBack(x: Float, s: Float = 1.7f): Float {
    val c = x.coerceIn(0f, 1f)
    return 1f + (s + 1f) * (c - 1f).pow(3) + s * (c - 1f).pow(2)
}

private fun easeInOutCubic(x: Float): Float {
    val c = x.coerceIn(0f, 1f)
    return if (c < 0.5f) 4f * c * c * c else 1f - (-2f * c + 2f).pow(3) / 2f
}

private fun easeOutCubic(x: Float): Float = 1f - (1f - x.coerceIn(0f, 1f)).pow(3)

private fun easeInCubic(x: Float): Float = x.coerceIn(0f, 1f).pow(3)

private fun smoothstep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

private fun normDouble(t: Double, start: Double, end: Double): Double =
    ((t - start) / (end - start)).coerceIn(0.0, 1.0)

private fun smoothstepDouble(t: Double): Double {
    val x = t.coerceIn(0.0, 1.0)
    return x * x * (3.0 - 2.0 * x)
}

private fun smootherstepDouble(t: Double): Double {
    val x = t.coerceIn(0.0, 1.0)
    return x * x * x * (x * (x * 6.0 - 15.0) + 10.0)
}
