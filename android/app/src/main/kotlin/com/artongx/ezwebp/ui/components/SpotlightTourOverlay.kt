package com.artongx.ezwebp.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.artongx.ezwebp.ui.theme.EzTheme

data class TourStepSpec(
    val targetKey: String,
    val title: String,
    val body: String,
    val preferTop: Boolean = false,
)

val TOUR_STEPS = listOf(
    TourStepSpec(
        targetKey = "url_input",
        title = "Paste any link",
        body = "Paste an X / Twitter, Reddit, or direct video/GIF URL — or share straight to EzWEBP from other apps.",
    ),
    TourStepSpec(
        targetKey = "open_btn",
        title = "Or pick from device",
        body = "Import videos, GIFs, WebPs, or multiple images to turn into an animated clip.",
    ),
    TourStepSpec(
        targetKey = "nav_library",
        title = "Your Library",
        body = "Organize saved clips into folders, star favorites, trim frame-by-frame, or tap Edit to modify in place.",
        preferTop = true,
    ),
    TourStepSpec(
        targetKey = "theme_btn",
        title = "Hold for Pure Black OLED",
        body = "Tap to switch Dark/Light, or press and hold the theme icon for a full-screen OLED eclipse.",
    ),
    TourStepSpec(
        targetKey = "settings_btn",
        title = "Settings & Updates",
        body = "Configure auto-save, Gallery export, auto-copy, Library animation, and GitHub update checks.",
    ),
)

@Composable
fun SpotlightTourOverlay(
    stepIndex: Int,
    targetBounds: Map<String, Rect>,
    onNext: () -> Unit,
    onSkip: () -> Unit,
) {
    val ez = EzTheme.colors
    val step = TOUR_STEPS.getOrNull(stepIndex) ?: return
    val rect = targetBounds[step.targetKey]
    val isLast = stepIndex == TOUR_STEPS.lastIndex

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onNext,
            ),
    ) {
        // Spotlight scrim with crisp transparent cutout around the active button
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
        ) {
            drawRect(color = Color.Black.copy(alpha = 0.72f))
            if (rect != null) {
                val pad = 8.dp.toPx()
                val tl = Offset(rect.left - pad, rect.top - pad)
                val sz = Size(rect.width + pad * 2, rect.height + pad * 2)
                drawRoundRect(
                    color = Color.Transparent,
                    topLeft = tl,
                    size = sz,
                    cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                    blendMode = BlendMode.Clear,
                )
                drawRoundRect(
                    color = ez.fresh,
                    topLeft = tl,
                    size = sz,
                    cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                    style = Stroke(width = 2.5.dp.toPx()),
                )
            }
        }

        // Coachmark card placed safely away from the highlighted control
        val alignment = if (step.preferTop) Alignment.TopCenter else Alignment.BottomCenter
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 96.dp),
            contentAlignment = alignment,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(ez.surface)
                    .border(1.dp, ez.borderStrong, RoundedCornerShape(16.dp))
                    .clickable(enabled = false) {}
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Step ${stepIndex + 1} of ${TOUR_STEPS.size}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ez.fresh,
                )
                Text(
                    text = step.title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ez.ink,
                )
                Text(
                    text = step.body,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp,
                    color = ez.inkSecondary,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Skip",
                        fontSize = 13.sp,
                        color = ez.muted,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onSkip)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(ez.primary)
                            .clickable(onClick = onNext)
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                    ) {
                        Text(
                            text = if (isLast) "Done" else "Next",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ez.primaryInk,
                        )
                    }
                }
            }
        }
    }
}
