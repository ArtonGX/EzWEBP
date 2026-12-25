package com.artongx.ezwebp.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Crisp Compose vector logo mark matching EzWEBP's stacked-frame identity.
 */
@Composable
fun EzWebpLogoMark(
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    showBadgeBackground: Boolean = true,
) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension / 64f

        if (showBadgeBackground) {
            drawRoundRect(
                color = Color(0xFF141418),
                topLeft = Offset(2.5f * s, 2.5f * s),
                size = Size(59f * s, 59f * s),
                cornerRadius = CornerRadius(15f * s, 15f * s),
            )
            drawRoundRect(
                color = Color(0xFF34343E),
                topLeft = Offset(2.5f * s, 2.5f * s),
                size = Size(59f * s, 59f * s),
                cornerRadius = CornerRadius(15f * s, 15f * s),
                style = Stroke(width = 1.6f * s),
            )
        }

        // Back emerald frame
        drawRoundRect(
            color = Color(0x2E22C55E),
            topLeft = Offset(19f * s, 13.5f * s),
            size = Size(32f * s, 31.5f * s),
            cornerRadius = CornerRadius(7f * s, 7f * s),
        )
        drawRoundRect(
            color = Color(0xFF22C55E),
            topLeft = Offset(19f * s, 13.5f * s),
            size = Size(32f * s, 31.5f * s),
            cornerRadius = CornerRadius(7f * s, 7f * s),
            style = Stroke(width = 3.2f * s, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        // Front dark frame
        drawRoundRect(
            color = Color(0xFF141418),
            topLeft = Offset(12.5f * s, 19.5f * s),
            size = Size(32.5f * s, 31.5f * s),
            cornerRadius = CornerRadius(7f * s, 7f * s),
        )
        drawRoundRect(
            color = Color(0xFFF4F4F6),
            topLeft = Offset(12.5f * s, 19.5f * s),
            size = Size(32.5f * s, 31.5f * s),
            cornerRadius = CornerRadius(7f * s, 7f * s),
            style = Stroke(width = 3.4f * s, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        // Play triangle
        val play = Path().apply {
            moveTo(24.5f * s, 29.2f * s)
            lineTo(24.5f * s, 41.4f * s)
            lineTo(35.1f * s, 35.3f * s)
            close()
        }
        drawPath(play, color = Color(0xFF22C55E))

        // Corner accent dot
        drawCircle(
            color = Color(0xFF4ADE80),
            radius = 2.8f * s,
            center = Offset(50.5f * s, 14f * s),
        )
    }
}
