package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.NocturneNumericTypography
import com.example.ui.theme.NocturneTheme

enum class NocturneTone {
    NEUTRAL,
    INFO,
    SUCCESS,
    WARNING,
    ERROR
}

@Composable
fun nocturneEditorialContentPadding(
    horizontal: Dp = NocturneTheme.spacing.screenMargin,
    top: Dp = NocturneTheme.spacing.sm,
    bottom: Dp = NocturneTheme.spacing.xl,
    extraBottom: Dp = 0.dp,
    includeNavBarInset: Boolean = true
): PaddingValues {
    val navBottom = if (includeNavBarInset) {
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    } else {
        0.dp
    }
    return PaddingValues(
        start = horizontal,
        top = top,
        end = horizontal,
        bottom = bottom + navBottom + extraBottom
    )
}

@Composable
fun NocturneScreenScaffoldBackground(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier.background(NocturneTheme.colors.bg)
    ) {
        content()
    }
}

@Composable
fun NocturneHairlineDivider(
    modifier: Modifier = Modifier,
    color: Color = NocturneTheme.colors.border
) {
    HorizontalDivider(
        modifier = modifier,
        thickness = NocturneTheme.borders.hairline,
        color = color
    )
}

/**
 * Editorial Swiss top bar handling system status bar & horizontal display cutouts once.
 */
@Composable
fun NocturneScreenTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    backTestTag: String = "header_back_button",
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable RowScope.() -> Unit)? = null
) {
    val colors = NocturneTheme.colors
    val spacing = NocturneTheme.spacing
    Row(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(
                WindowInsets.statusBars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            )
            .padding(
                start = if (onBack != null) 8.dp else spacing.screenMargin,
                end = if (trailingContent != null) 10.dp else spacing.screenMargin,
                top = 8.dp,
                bottom = 8.dp
            )
            .heightIn(min = NocturneTheme.sizes.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            if (onBack != null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(NocturneTheme.sizes.minTouchTarget)
                        .testTag(backTestTag)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Navigate back",
                        tint = colors.ink
                    )
                }
            }
            if (leadingContent != null) {
                leadingContent()
                Spacer(modifier = Modifier.width(10.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.displayMedium,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() }
            )
        }
        if (trailingContent != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                content = trailingContent
            )
        }
    }
}

/**
 * Legacy-compatible top bar for un-migrated secondary screens until Phase 2 finishes.
 */
@Composable
fun NocturneNavigationTopBar(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    backTestTag: String = "header_back_button",
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null
) {
    val colors = NocturneTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.bg
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(
                        WindowInsets.statusBars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                    )
                    .padding(
                        start = if (onBack != null) 6.dp else NocturneTheme.spacing.screenMargin,
                        end = 12.dp,
                        top = 10.dp,
                        bottom = 10.dp
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    if (onBack != null) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .size(NocturneTheme.sizes.minTouchTarget)
                                .testTag(backTestTag)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Navigate back",
                                tint = colors.ink
                            )
                        }
                        Spacer(modifier = Modifier.width(2.dp))
                    }
                    if (leadingContent != null) {
                        leadingContent()
                        Spacer(modifier = Modifier.width(10.dp))
                    }
                    Column(modifier = Modifier.weight(1f, fill = false)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.headlineMedium,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                if (trailingContent != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    trailingContent()
                }
            }
            NocturneHairlineDivider()
        }
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: String? = null
) {
    val colors = NocturneTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics { heading() },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom
    ) {
        Text(
            text = title.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = colors.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!trailing.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = trailing,
                style = NocturneNumericTypography.metricCaption,
                color = colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Quiet editorial status line with semantic dot, message, and optional inline text action.
 */
@Composable
fun StatusLine(
    text: String,
    tone: NocturneTone,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    tintedBackground: Boolean = true,
    testTag: String? = null
) {
    val colors = NocturneTheme.colors
    val dotColor = when (tone) {
        NocturneTone.SUCCESS -> colors.ok
        NocturneTone.WARNING -> colors.warn
        NocturneTone.ERROR -> colors.danger
        NocturneTone.INFO -> colors.accent
        NocturneTone.NEUTRAL -> colors.muted
    }
    val textColor = when (tone) {
        NocturneTone.SUCCESS -> colors.okText
        NocturneTone.WARNING -> colors.warnText
        NocturneTone.ERROR -> colors.dangerText
        else -> colors.ink
    }
    val containerColor = if (!tintedBackground) {
        Color.Transparent
    } else {
        when (tone) {
            NocturneTone.SUCCESS -> colors.okBg
            NocturneTone.WARNING -> colors.warnBg
            NocturneTone.ERROR -> colors.dangerBg
            NocturneTone.INFO -> colors.infoBg
            NocturneTone.NEUTRAL -> colors.surfaceSubtle
        }
    }

    val clickableMod = if (onActionClick != null) {
        Modifier
            .heightIn(min = NocturneTheme.sizes.minTouchTarget)
            .clickable(role = Role.Button, onClick = onActionClick)
    } else {
        Modifier
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .clip(RoundedCornerShape(NocturneTheme.radius.md))
            .background(containerColor)
            .then(clickableMod)
            .padding(
                horizontal = if (tintedBackground) 14.dp else 0.dp,
                vertical = if (tintedBackground) 10.dp else 4.dp
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(dotColor, CircleShape)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = textColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (!actionLabel.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (tone == NocturneTone.NEUTRAL) colors.accent else textColor,
                maxLines = 1
            )
        }
    }
}

/**
 * Editorial hairline-divided row with minimum 48dp touch height.
 */
@Composable
fun ActionRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    showTopDivider: Boolean = false,
    showBottomDivider: Boolean = true,
    trailing: (@Composable () -> Unit)? = null
) {
    val colors = NocturneTheme.colors
    Column(modifier = modifier.fillMaxWidth()) {
        if (showTopDivider) {
            NocturneHairlineDivider()
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .then(
                    if (onClick != null) {
                        Modifier.clickable(role = Role.Button, onClick = onClick)
                    } else {
                        Modifier
                    }
                )
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = NocturneNumericTypography.metricCaption,
                        color = colors.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (trailing != null) {
                Spacer(modifier = Modifier.width(12.dp))
                trailing()
            }
        }
        if (showBottomDivider) {
            NocturneHairlineDivider()
        }
    }
}

/**
 * Unified Origin -> Destination connector spine shared across planning and active tracking.
 */
@Composable
fun JourneyEndpoints(
    originContent: @Composable () -> Unit,
    destinationContent: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = NocturneTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        // Geometric vertical connector spine
        Column(
            modifier = Modifier
                .padding(top = 12.dp, bottom = 14.dp, end = 14.dp)
                .fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .border(2.dp, colors.accent, CircleShape)
                    .background(colors.bg, CircleShape)
            )
            Box(
                modifier = Modifier
                    .width(1.5.dp)
                    .weight(1f)
                    .padding(vertical = 4.dp)
                    .background(colors.border)
            )
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(colors.warn, RoundedCornerShape(2.dp))
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            originContent()
            NocturneHairlineDivider(modifier = Modifier.padding(vertical = 10.dp))
            destinationContent()
        }
    }
}

/**
 * Hero tabular ETA readout pairing estimated duration, arrival clock, uncertainty window,
 * confidence indicator, and remaining distance without truncation.
 */
@Composable
fun EtaFigure(
    durationText: String,
    arrivalClockText: String,
    windowAndConfidenceText: String,
    confidenceTone: NocturneTone,
    distanceText: String,
    distanceCaption: String,
    modifier: Modifier = Modifier
) {
    val colors = NocturneTheme.colors
    val dotColor = when (confidenceTone) {
        NocturneTone.SUCCESS -> colors.ok
        NocturneTone.WARNING -> colors.warn
        NocturneTone.ERROR -> colors.danger
        NocturneTone.INFO -> colors.accent
        NocturneTone.NEUTRAL -> colors.muted
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = durationText,
                style = NocturneNumericTypography.etaDisplay,
                color = colors.ink,
                maxLines = 1
            )
            if (arrivalClockText.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = arrivalClockText,
                    style = NocturneNumericTypography.metricCaption.copy(
                        fontSize = 14.spCompat(),
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = colors.ink.copy(alpha = 0.78f),
                    maxLines = 2
                )
            }
            Spacer(modifier = Modifier.height(5.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(dotColor, CircleShape)
                )
                Spacer(modifier = Modifier.width(7.dp))
                Text(
                    text = windowAndConfidenceText,
                    style = NocturneNumericTypography.metricCaption,
                    color = colors.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = distanceText,
                style = NocturneNumericTypography.metricValue,
                color = colors.ink,
                maxLines = 1
            )
            Text(
                text = distanceCaption,
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.spCompat()),
                color = colors.muted,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun Int.spCompat() = androidx.compose.ui.unit.TextUnit(this.toFloat(), androidx.compose.ui.unit.TextUnitType.Sp)

@Composable
private fun Double.spCompat() = androidx.compose.ui.unit.TextUnit(this.toFloat(), androidx.compose.ui.unit.TextUnitType.Sp)

/**
 * Elevated surface footer/sheet that owns navigationBar + IME bottom insets cleanly once.
 */
@Composable
fun BottomPanel(
    modifier: Modifier = Modifier,
    topCornerRadius: Dp = 0.dp,
    shadowElevation: Dp = NocturneTheme.elevation.sheet,
    handleIme: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(
        horizontal = NocturneTheme.spacing.screenMargin,
        vertical = 14.dp
    ),
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = NocturneTheme.colors
    val shape = if (topCornerRadius > 0.dp) {
        RoundedCornerShape(topStart = topCornerRadius, topEnd = topCornerRadius)
    } else {
        androidx.compose.ui.graphics.RectangleShape
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = colors.surface.copy(alpha = 0.99f),
        shadowElevation = shadowElevation,
        border = BorderStroke(NocturneTheme.borders.hairline, colors.border)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.navigationBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                )
                .then(if (handleIme) Modifier.imePadding() else Modifier)
                .padding(contentPadding),
            content = content
        )
    }
}

@Composable
fun NocturneSurfaceCard(
    modifier: Modifier = Modifier,
    containerColor: Color = NocturneTheme.colors.surface,
    borderColor: Color = NocturneTheme.colors.border,
    cornerRadius: Dp = NocturneTheme.radius.md,
    elevation: Dp = NocturneTheme.elevation.none,
    contentPadding: PaddingValues = PaddingValues(NocturneTheme.spacing.md),
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
        shadowElevation = elevation,
        border = BorderStroke(NocturneTheme.borders.hairline, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content
        )
    }
}

@Composable
fun NocturneStatusPill(
    text: String,
    tone: NocturneTone,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    showDot: Boolean = false
) {
    val colors = NocturneTheme.colors
    val bg = when (tone) {
        NocturneTone.SUCCESS -> colors.okBg
        NocturneTone.WARNING -> colors.warnBg
        NocturneTone.ERROR -> colors.dangerBg
        NocturneTone.INFO -> colors.infoBg
        NocturneTone.NEUTRAL -> colors.surfaceSubtle
    }
    val fg = when (tone) {
        NocturneTone.SUCCESS -> colors.okText
        NocturneTone.WARNING -> colors.warnText
        NocturneTone.ERROR -> colors.dangerText
        NocturneTone.INFO -> colors.accent
        NocturneTone.NEUTRAL -> colors.muted
    }
    val dotColor = when (tone) {
        NocturneTone.SUCCESS -> colors.ok
        NocturneTone.WARNING -> colors.warn
        NocturneTone.ERROR -> colors.danger
        NocturneTone.INFO -> colors.accent
        NocturneTone.NEUTRAL -> colors.muted
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(NocturneTheme.radius.full))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 5.dp)
            .semantics { contentDescription = "Status: $text" },
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showDot) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(dotColor, CircleShape)
            )
            Spacer(modifier = Modifier.width(6.dp))
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
        }
        Text(
            text = text,
            style = NocturneNumericTypography.metricCaption.copy(fontWeight = FontWeight.SemiBold),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun NocturneButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: NocturneTone = NocturneTone.INFO,
    isSecondary: Boolean = false,
    isSoftDanger: Boolean = false,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    leadingIconContent: (@Composable () -> Unit)? = null,
    testTag: String = "nocturne_button",
    minHeight: Dp = NocturneTheme.sizes.primaryButtonHeight
) {
    val colors = NocturneTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.985f else 1f,
        animationSpec = tween(durationMillis = NocturneTheme.motion.fastMs),
        label = "nocturne_button_scale"
    )

    val container = when {
        !enabled -> colors.border.copy(alpha = 0.65f)
        isSoftDanger -> colors.dangerBg
        isSecondary -> Color.Transparent
        tone == NocturneTone.ERROR -> colors.danger
        tone == NocturneTone.WARNING -> colors.warn
        tone == NocturneTone.SUCCESS -> colors.ok
        else -> colors.primaryActionBg
    }

    val contentColor = when {
        !enabled -> colors.muted
        isSoftDanger -> if (colors.isDark) colors.danger else colors.dangerText
        isSecondary -> colors.ink
        tone == NocturneTone.WARNING -> colors.navyDeep
        tone == NocturneTone.ERROR -> Color.White
        else -> colors.primaryActionFg
    }

    val borderStroke = if (isSecondary) {
        BorderStroke(NocturneTheme.borders.hairline, colors.border)
    } else {
        null
    }

    Surface(
        modifier = modifier
            .scale(scale)
            .heightIn(min = maxOf(minHeight, NocturneTheme.sizes.minTouchTarget))
            .testTag(testTag)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        shape = RoundedCornerShape(NocturneTheme.radius.md),
        color = container,
        border = borderStroke
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NocturneTheme.spacing.md, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (leadingIconContent != null) {
                leadingIconContent()
                Spacer(modifier = Modifier.width(8.dp))
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (isSecondary && !isSoftDanger && tone == NocturneTone.INFO) colors.accent else contentColor,
                    modifier = Modifier.size(NocturneTheme.sizes.iconSm)
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.5.spCompat()),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun NocturneFloatingMapButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isActive: Boolean = false,
    iconRotationDegrees: Float = 0f,
    shape: Shape = CircleShape,
    testTag: String = "floating_map_button"
) {
    val colors = NocturneTheme.colors
    val bgColor by animateColorAsState(
        targetValue = if (isActive) colors.navyDeep else colors.surface.copy(alpha = 0.94f),
        animationSpec = tween(durationMillis = NocturneTheme.motion.fastMs),
        label = "floating_map_btn_bg"
    )
    val iconColor by animateColorAsState(
        targetValue = if (isActive) colors.warn else colors.ink,
        animationSpec = tween(durationMillis = NocturneTheme.motion.fastMs),
        label = "floating_map_btn_fg"
    )
    val borderColor = if (isActive) colors.warn.copy(alpha = 0.8f) else colors.border

    Surface(
        modifier = modifier
            .size(NocturneTheme.sizes.mapControlSize)
            .testTag(testTag)
            .semantics { this.contentDescription = contentDescription },
        shape = shape,
        color = bgColor,
        shadowElevation = NocturneTheme.elevation.floating,
        border = BorderStroke(NocturneTheme.borders.hairline, borderColor),
        onClick = onClick
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = iconColor,
                modifier = Modifier
                    .size(NocturneTheme.sizes.iconMd)
                    .let { if (iconRotationDegrees != 0f) it.rotate(iconRotationDegrees) else it }
            )
        }
    }
}

@Composable
fun NocturneAlertBanner(
    message: String,
    tone: NocturneTone,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    title: String? = null,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null
) {
    val colors = NocturneTheme.colors
    val bg = when (tone) {
        NocturneTone.ERROR -> colors.dangerBg
        NocturneTone.WARNING -> colors.warnBg
        NocturneTone.SUCCESS -> colors.okBg
        else -> colors.infoBg
    }
    val border = when (tone) {
        NocturneTone.ERROR -> colors.danger.copy(alpha = 0.5f)
        NocturneTone.WARNING -> colors.warn.copy(alpha = 0.55f)
        NocturneTone.SUCCESS -> colors.ok.copy(alpha = 0.5f)
        else -> colors.accent.copy(alpha = 0.4f)
    }
    val fg = when (tone) {
        NocturneTone.ERROR -> colors.dangerText
        NocturneTone.WARNING -> colors.warnText
        NocturneTone.SUCCESS -> colors.okText
        else -> colors.ink
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(NocturneTheme.radius.md),
        color = bg,
        border = BorderStroke(NocturneTheme.borders.hairline, border),
        shadowElevation = NocturneTheme.elevation.subtle
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                if (!title.isNullOrBlank()) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        color = fg
                    )
                }
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = fg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!actionLabel.isNullOrBlank() && onActionClick != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .heightIn(min = NocturneTheme.sizes.minTouchTarget)
                        .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                        .clickable(role = Role.Button, onClick = onActionClick)
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = fg
                    )
                }
            }
        }
    }
}

/**
 * Swiss transit flight-deck calibration gauge representing Pre-Flight Readiness.
 * Drawn with optical bezel proportions, 4 cardinal calibration ticks, a broken horizon
 * datum line, a northbound transit waypoint chevron, and a bezel-seated status jewel.
 */
@Composable
fun NocturneReadinessInstrumentIcon(
    tone: NocturneTone,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    tint: Color = NocturneTheme.colors.ink,
    showStatusJewel: Boolean = true,
    cutoutColor: Color = NocturneTheme.colors.bg,
    contentDescription: String? = null
) {
    val colors = NocturneTheme.colors
    val jewelColor = when (tone) {
        NocturneTone.SUCCESS -> colors.ok
        NocturneTone.WARNING -> colors.warn
        NocturneTone.ERROR -> colors.danger
        NocturneTone.INFO -> colors.accent
        NocturneTone.NEUTRAL -> colors.muted
    }

    val semMod = if (!contentDescription.isNullOrBlank()) {
        modifier.semantics { this.contentDescription = contentDescription }
    } else {
        modifier
    }

    Canvas(
        modifier = semMod.size(size)
    ) {
        val w = this.size.width
        val h = this.size.height
        val unit = minOf(w, h) / 24f
        val cx = w / 2f
        val cy = h / 2f
        val bezelRadius = 9.2f * unit
        val strokePrimary = 1.55f * unit
        val strokeFine = 1.2f * unit

        // Outer calibrated bezel with subtle top-right clearance when status jewel is active
        if (showStatusJewel) {
            drawArc(
                color = tint.copy(alpha = 0.88f),
                startAngle = -20f,
                sweepAngle = 318f,
                useCenter = false,
                topLeft = Offset(cx - bezelRadius, cy - bezelRadius),
                size = Size(bezelRadius * 2f, bezelRadius * 2f),
                style = Stroke(width = strokePrimary, cap = StrokeCap.Round)
            )
        } else {
            drawCircle(
                color = tint.copy(alpha = 0.88f),
                radius = bezelRadius,
                center = Offset(cx, cy),
                style = Stroke(width = strokePrimary)
            )
        }

        // Four crisp cardinal calibration ticks inset inside bezel (N omitted above arrow apex for clean breathing room)
        val tickColor = tint.copy(alpha = 0.48f)
        // Top zenith short tick
        drawLine(
            color = tickColor,
            start = Offset(cx, cy - bezelRadius),
            end = Offset(cx, cy - 7.3f * unit),
            strokeWidth = strokeFine,
            cap = StrokeCap.Round
        )
        // Bottom nadir tick
        drawLine(
            color = tickColor,
            start = Offset(cx, cy + 7.4f * unit),
            end = Offset(cx, cy + bezelRadius),
            strokeWidth = strokeFine,
            cap = StrokeCap.Round
        )
        // Left horizontal datum tick
        drawLine(
            color = tickColor,
            start = Offset(cx - bezelRadius, cy + 0.8f * unit),
            end = Offset(cx - 5.2f * unit, cy + 0.8f * unit),
            strokeWidth = strokeFine,
            cap = StrokeCap.Round
        )
        // Right horizontal datum tick
        drawLine(
            color = tickColor,
            start = Offset(cx + 5.2f * unit, cy + 0.8f * unit),
            end = Offset(cx + bezelRadius, cy + 0.8f * unit),
            strokeWidth = strokeFine,
            cap = StrokeCap.Round
        )

        // Northbound transit waypoint chevron centered cleanly in the instrument bore
        val waypoint = Path().apply {
            moveTo(cx, cy - 5.2f * unit)
            lineTo(cx + 3.65f * unit, cy + 3.2f * unit)
            lineTo(cx, cy + 1.55f * unit)
            lineTo(cx - 3.65f * unit, cy + 3.2f * unit)
            close()
        }
        drawPath(
            path = waypoint,
            color = tint,
            style = Stroke(
                width = strokePrimary,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )

        // Fine center datum dot anchored beneath chevron notch
        drawCircle(
            color = if (showStatusJewel) jewelColor else tint.copy(alpha = 0.85f),
            radius = 1.15f * unit,
            center = Offset(cx, cy + 4.9f * unit)
        )

        // Precision bezel-seated status jewel at ~1:30 clock shoulder
        if (showStatusJewel) {
            val jx = cx + 6.95f * unit
            val jy = cy - 6.75f * unit
            drawCircle(
                color = cutoutColor,
                radius = 3.55f * unit,
                center = Offset(jx, jy)
            )
            drawCircle(
                color = jewelColor,
                radius = 2.35f * unit,
                center = Offset(jx, jy)
            )
        }
    }
}

/**
 * Shared Pre-Flight Readiness instrument card visually paired with [NocturneReadinessInstrumentIcon].
 */
@Composable
fun NocturneReadinessCard(
    headline: String,
    tone: NocturneTone,
    modifier: Modifier = Modifier,
    overline: String = "PRE-FLIGHT INSTRUMENT",
    subtitle: String? = null,
    actionLabel: String? = null,
    onClick: (() -> Unit)? = null,
    compact: Boolean = false,
    testTag: String? = null
) {
    val colors = NocturneTheme.colors
    val containerColor = when (tone) {
        NocturneTone.ERROR -> colors.dangerBg
        NocturneTone.WARNING -> colors.warnBg
        NocturneTone.SUCCESS -> colors.surfaceSubtle
        else -> colors.surfaceSubtle
    }
    val borderColor = when (tone) {
        NocturneTone.ERROR -> colors.danger.copy(alpha = 0.42f)
        NocturneTone.WARNING -> colors.warn.copy(alpha = 0.44f)
        NocturneTone.SUCCESS -> colors.border
        else -> colors.border
    }
    val accentFg = when (tone) {
        NocturneTone.ERROR -> colors.dangerText
        NocturneTone.WARNING -> colors.warnText
        NocturneTone.SUCCESS -> colors.okText
        NocturneTone.INFO -> colors.accent
        NocturneTone.NEUTRAL -> colors.muted
    }
    val housingBg = when (tone) {
        NocturneTone.ERROR -> colors.danger.copy(alpha = if (colors.isDark) 0.16f else 0.10f)
        NocturneTone.WARNING -> colors.warn.copy(alpha = if (colors.isDark) 0.16f else 0.12f)
        NocturneTone.SUCCESS -> colors.ok.copy(alpha = if (colors.isDark) 0.14f else 0.10f)
        else -> colors.surface
    }
    val housingBorder = when (tone) {
        NocturneTone.ERROR -> colors.danger.copy(alpha = 0.35f)
        NocturneTone.WARNING -> colors.warn.copy(alpha = 0.38f)
        NocturneTone.SUCCESS -> colors.ok.copy(alpha = 0.35f)
        else -> colors.border
    }

    val shape = RoundedCornerShape(NocturneTheme.radius.md)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .clip(shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                }
            ),
        shape = shape,
        color = containerColor,
        border = BorderStroke(NocturneTheme.borders.hairline, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = 14.dp,
                    vertical = if (compact) 10.dp else 13.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(if (compact) 34.dp else 40.dp)
                    .clip(CircleShape)
                    .background(housingBg)
                    .border(NocturneTheme.borders.hairline, housingBorder, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                NocturneReadinessInstrumentIcon(
                    tone = tone,
                    size = if (compact) 20.dp else 23.dp,
                    tint = if (tone == NocturneTone.SUCCESS) colors.ink else accentFg,
                    cutoutColor = containerColor,
                    showStatusJewel = true
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                if (!compact) {
                    Text(
                        text = overline,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (tone == NocturneTone.SUCCESS) colors.muted else accentFg.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                }
                Text(
                    text = headline,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = if (tone == NocturneTone.SUCCESS) colors.ink else accentFg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = NocturneNumericTypography.metricCaption,
                        color = colors.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (!actionLabel.isNullOrBlank()) {
                Spacer(modifier = Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                        .background(colors.surface.copy(alpha = if (colors.isDark) 0.55f else 0.72f))
                        .border(NocturneTheme.borders.hairline, borderColor, RoundedCornerShape(NocturneTheme.radius.sm))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = accentFg,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
