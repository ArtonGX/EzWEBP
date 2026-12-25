package com.artongx.ezwebp.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.artongx.ezwebp.data.ThemeMode
import com.artongx.ezwebp.ui.theme.EzTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot

data class OledEclipseEvent(
    val id: Long,
    val origin: Offset,
    val enteringOled: Boolean,
)

/**
 * Top-bar theme button:
 * - Quick tap toggles Dark ↔ Light (or OLED → Dark).
 * - Press-and-hold (550ms) charges a luminous ring and launches a full-screen radial
 *   eclipse ripple toggling Pure Black OLED mode!
 */
@Composable
fun HoldForOledThemeButton(
    themeMode: ThemeMode,
    onQuickToggle: () -> Unit,
    onTriggerOled: (origin: Offset, enteringOled: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ez = EzTheme.colors
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val charge = remember { Animatable(0f) }
    var centerInRoot by remember { mutableStateOf(Offset.Zero) }
    var holdTriggered by remember { mutableStateOf(false) }

    val icon = when (themeMode) {
        ThemeMode.LIGHT -> Icons.Rounded.DarkMode
        ThemeMode.OLED -> Icons.Rounded.Contrast
        ThemeMode.DARK -> Icons.Rounded.LightMode
    }
    val tint = if (themeMode == ThemeMode.OLED) ez.accent else ez.inkSecondary

    Box(
        modifier = modifier
            .size(38.dp)
            .onGloballyPositioned { coords ->
                val pos = coords.positionInRoot()
                val sz = coords.size.toSize()
                centerInRoot = Offset(pos.x + sz.width / 2f, pos.y + sz.height / 2f)
            }
            .clip(CircleShape)
            .background(if (themeMode == ThemeMode.OLED) ez.accentBg else ez.surfaceSubtle)
            .border(
                width = 1.dp,
                color = if (themeMode == ThemeMode.OLED) ez.accentBorder else ez.border,
                shape = CircleShape,
            )
            .semantics {
                role = Role.Button
                contentDescription = "Theme toggle. Hold for Pure Black OLED mode."
            }
            .pointerInput(themeMode) {
                detectTapGestures(
                    onPress = {
                        holdTriggered = false
                        val chargeJob: Job = scope.launch {
                            delay(90)
                            charge.animateTo(
                                targetValue = 1f,
                                animationSpec = tween(durationMillis = 460, easing = FastOutSlowInEasing),
                            )
                            holdTriggered = true
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            val entering = themeMode != ThemeMode.OLED
                            onTriggerOled(centerInRoot, entering)
                            charge.snapTo(0f)
                        }
                        try {
                            awaitRelease()
                        } finally {
                            chargeJob.cancel()
                            if (!holdTriggered) {
                                scope.launch { charge.animateTo(0f, tween(140)) }
                            }
                        }
                    },
                    onTap = {
                        if (!holdTriggered) {
                            onQuickToggle()
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (charge.value > 0.01f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 2.6.dp.toPx()
                drawArc(
                    color = if (themeMode == ThemeMode.OLED) ez.fresh else ez.accent,
                    startAngle = -90f,
                    sweepAngle = 360f * charge.value,
                    useCenter = false,
                    topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
        }
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * Full-screen expanding radial eclipse overlay triggered when holding the theme icon.
 */
@Composable
fun OledEclipseOverlay(
    event: OledEclipseEvent?,
    onFinished: () -> Unit,
) {
    if (event == null) return
    val progress = remember(event.id) { Animatable(0f) }

    LaunchedEffect(event.id) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 680, easing = FastOutSlowInEasing),
        )
        onFinished()
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val p = progress.value
        val maxRadius = hypot(
            maxOf(event.origin.x, size.width - event.origin.x),
            maxOf(event.origin.y, size.height - event.origin.y),
        ) * 1.15f
        val radius = maxRadius * p
        val fade = (1f - (p - 0.55f).coerceAtLeast(0f) / 0.45f).coerceIn(0f, 1f)

        val coreColor = if (event.enteringOled) Color.Black else Color(0xFF1A1A22)
        val haloColor = if (event.enteringOled) Color(0xFFA78BFA) else Color(0xFF2DD4BF)

        // Expanding eclipse fill
        drawCircle(
            color = coreColor.copy(alpha = fade * 0.92f),
            radius = radius,
            center = event.origin,
        )

        // Glowing solar corona rim
        val ringWidth = (18.dp.toPx() * (1f - p * 0.55f)).coerceAtLeast(2.dp.toPx())
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color.Transparent,
                    haloColor.copy(alpha = fade * 0.72f),
                    Color.Transparent,
                ),
                center = event.origin,
                radius = (radius + ringWidth).coerceAtLeast(1f),
            ),
            radius = radius + ringWidth,
            center = event.origin,
            style = Stroke(width = ringWidth * 1.8f),
        )
    }
}
