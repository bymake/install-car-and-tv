package app.pwhs.tv.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.pwhs.tv.LocalTvCompactLayout

private val ApplePressEase = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

/**
 * Shared Apple-style button surface: vertical gradient, white top gloss, inset bottom shade,
 * soft drop shadow and a 180ms press response (scale .96 + translateY 1dp + inset flip).
 * Colours always come from the current MaterialTheme accent, never a hard-coded blue.
 * In TV mode (non-compact layout) it also draws a focus ring and a slight focus scale so the
 * same control stays remote-friendly.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun AppleButtonSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(14.dp),
    enabled: Boolean = true,
    primary: Boolean = true,
    destructive: Boolean = false,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val isTv = !LocalTvCompactLayout.current
    val focusActive = isTv && focused
    val colored = primary || destructive

    // Touch-down must feel instant: reach most of the press-in within 1-2 frames
    // instead of easing over 180ms (which read as input lag on the car unit).
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.96f
            focusActive -> 1.04f
            else -> 1f
        },
        animationSpec = tween(durationMillis = 55, easing = ApplePressEase),
        label = "appleBtnScale",
    )
    val pressShift by animateDpAsState(
        targetValue = if (pressed) 1.dp else 0.dp,
        animationSpec = tween(durationMillis = 55, easing = ApplePressEase),
        label = "appleBtnShift",
    )
    val shadowElevation by animateDpAsState(
        targetValue = when {
            !enabled -> 0.dp
            pressed -> 0.8.dp
            focusActive -> 3.2.dp
            else -> 2.5.dp
        },
        animationSpec = tween(durationMillis = 70),
        label = "appleBtnShadow",
    )

    val base = when {
        destructive -> cs.error
        primary -> cs.primary
        else -> lerp(cs.surfaceVariant, cs.surface, 0.45f)
    }
    val bgTop = lerp(base, Color.White, if (colored) 0.22f else 0.55f)
    val bgBottom = lerp(base, Color.Black, if (colored) 0.12f else 0.07f)
    val borderColor = if (colored) Color.White.copy(alpha = 0.24f)
    else cs.onSurface.copy(alpha = 0.08f)
    val innerTop = when {
        pressed -> Color.White.copy(alpha = if (colored) 0.08f else 0.12f)
        colored -> Color.White.copy(alpha = 0.26f)
        else -> Color.White.copy(alpha = 0.22f)
    }
    val innerBottom = when {
        pressed -> Color.Black.copy(alpha = if (colored) 0.22f else 0.10f)
        colored -> Color.Black.copy(alpha = 0.10f)
        else -> Color.Black.copy(alpha = 0.06f)
    }
    val focusColor = if (colored) cs.onSurface.copy(alpha = 0.82f) else cs.primary

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationY = pressShift.toPx()
                alpha = if (enabled) 1f else 0.45f
            }
            .shadow(elevation = shadowElevation, shape = shape, clip = false)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(bgTop, base, bgBottom)))
            .border(1.dp, borderColor, shape)
            .then(if (focusActive) Modifier.border(2.dp, focusColor, shape) else Modifier)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
        contentAlignment = contentAlignment,
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0f to innerTop,
                            0.42f to Color.Transparent,
                            0.72f to Color.Transparent,
                            1f to innerBottom,
                        ),
                    ),
                ),
        )
        content()
    }
}

/** TV-sized Apple-style button for the landscape TV layouts (focus ring + D-pad friendly). */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun AppleTvButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    destructive: Boolean = false,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    shape: Shape = RoundedCornerShape(14.dp),
    textStyle: TextStyle? = null,
) {
    val cs = MaterialTheme.colorScheme
    val fg = when {
        destructive -> cs.onError
        primary -> cs.onPrimary
        else -> cs.onSurface
    }
    AppleButtonSurface(
        onClick = onClick,
        enabled = enabled,
        primary = primary,
        destructive = destructive,
        shape = shape,
        modifier = modifier.heightIn(min = 48.dp).defaultMinSize(minWidth = 88.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                style = textStyle ?: MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Shared glossy slide switch in the project accent palette:
 * - on: primary gradient track + onPrimary glossy thumb
 * - off: surfaceVariant gradient track + onSurfaceVariant glossy thumb
 * - compact = 30x17dp (phone UI), regular = 56x32dp (TV UI)
 * - thumb stays vertically centred with equal margins; press stretches it while keeping the
 *   anchored edge fixed so it never leaves the track.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun AppleSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val isTv = !LocalTvCompactLayout.current

    val trackW = if (compact) 30.dp else 56.dp
    val trackH = if (compact) 17.dp else 32.dp
    val thumbSize = if (compact) 13.dp else 26.dp
    val margin = if (compact) 2.dp else 3.dp
    val pressedThumb = thumbSize + 4.dp
    val maxLeft = trackW - margin - thumbSize
    val pressedCheckedLeft = trackW - margin - pressedThumb

    val trackTop by animateColorAsState(
        targetValue = if (checked) lerp(cs.primary, Color.White, 0.16f)
        else lerp(cs.surfaceVariant, Color.White, 0.20f),
        animationSpec = tween(260),
        label = "appleSwitchTrackTop",
    )
    val trackMid by animateColorAsState(
        targetValue = if (checked) cs.primary else cs.surfaceVariant,
        animationSpec = tween(260),
        label = "appleSwitchTrackMid",
    )
    val trackBottom by animateColorAsState(
        targetValue = if (checked) lerp(cs.primary, Color.Black, 0.10f)
        else lerp(cs.surfaceVariant, Color.Black, 0.07f),
        animationSpec = tween(260),
        label = "appleSwitchTrackBottom",
    )
    val trackBorder by animateColorAsState(
        targetValue = if (checked) lerp(cs.primary, Color.Black, 0.26f).copy(alpha = 0.55f)
        else cs.onSurface.copy(alpha = 0.12f),
        animationSpec = tween(260),
        label = "appleSwitchTrackBorder",
    )
    val thumbTop by animateColorAsState(
        targetValue = if (checked) cs.onPrimary
        else lerp(cs.onSurfaceVariant, Color.White, 0.24f),
        animationSpec = tween(220),
        label = "appleSwitchThumbTop",
    )
    val thumbMid by animateColorAsState(
        targetValue = if (checked) lerp(cs.onPrimary, Color.Black, 0.025f)
        else cs.onSurfaceVariant,
        animationSpec = tween(220),
        label = "appleSwitchThumbMid",
    )
    val thumbBottom by animateColorAsState(
        targetValue = if (checked) lerp(cs.onPrimary, Color.Black, 0.10f)
        else lerp(cs.onSurfaceVariant, Color.Black, 0.12f),
        animationSpec = tween(220),
        label = "appleSwitchThumbBottom",
    )
    val trackInset by animateColorAsState(
        targetValue = if (checked) Color.Black.copy(alpha = 0.20f) else Color.Black.copy(alpha = 0.12f),
        animationSpec = tween(260),
        label = "appleSwitchInset",
    )
    val trackGloss by animateColorAsState(
        targetValue = if (checked) Color.White.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.42f),
        animationSpec = tween(260),
        label = "appleSwitchGloss",
    )

    val offset by animateDpAsState(
        targetValue = when {
            pressed && checked -> pressedCheckedLeft
            checked -> maxLeft
            else -> margin
        },
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 800f),
        label = "appleSwitchOffset",
    )
    val thumbWidth by animateDpAsState(
        targetValue = if (pressed) pressedThumb else thumbSize,
        animationSpec = tween(durationMillis = 55),
        label = "appleSwitchWidth",
    )
    val thumbElevation by animateDpAsState(
        targetValue = if (pressed) (if (compact) 4.dp else 6.dp) else (if (compact) 2.5.dp else 4.dp),
        animationSpec = tween(180),
        label = "appleSwitchElevation",
    )
    val corner = trackH / 2
    val thumbCorner = thumbSize / 2

    Box(
        modifier = modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .size(trackW, trackH)
            .then(
                if (isTv && focused) Modifier.border(2.dp, cs.primary, RoundedCornerShape(corner))
                else Modifier
            )
            .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
                onCheckedChange(!checked)
            },
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(RoundedCornerShape(corner))
                .background(Brush.verticalGradient(listOf(trackTop, trackMid, trackBottom)))
                .border(1.dp, trackBorder, RoundedCornerShape(corner)),
        )
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(RoundedCornerShape(corner))
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0f to trackInset,
                            0.42f to Color.Transparent,
                            0.78f to Color.Transparent,
                            1f to trackGloss,
                        ),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .offset(x = offset, y = (trackH - thumbSize) / 2)
                .width(thumbWidth)
                .height(thumbSize)
                .shadow(elevation = thumbElevation, shape = RoundedCornerShape(thumbCorner), clip = false)
                .clip(RoundedCornerShape(thumbCorner))
                .background(Brush.verticalGradient(listOf(thumbTop, thumbMid, thumbBottom)))
                .border(
                    0.5.dp,
                    Color.White.copy(alpha = if (checked) 0.85f else 0.35f),
                    RoundedCornerShape(thumbCorner),
                ),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = thumbSize * 0.12f)
                    .width(thumbSize * 0.62f)
                    .height(thumbSize * 0.26f)
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = if (checked) 0.95f else 0.55f),
                                Color.Transparent,
                            ),
                        ),
                    ),
            )
        }
    }
}