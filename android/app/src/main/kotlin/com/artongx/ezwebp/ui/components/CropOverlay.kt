package com.artongx.ezwebp.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.artongx.ezwebp.core.CropRect
import com.artongx.ezwebp.ui.theme.EzTheme
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private enum class DragHandle {
    NONE, MOVE, TL, TR, BL, BR
}

data class AspectPreset(val label: String, val ratio: Float?)

val CROP_ASPECT_PRESETS = listOf(
    AspectPreset("Free", null),
    AspectPreset("1:1", 1f),
    AspectPreset("16:9", 16f / 9f),
    AspectPreset("4:3", 4f / 3f),
    AspectPreset("9:16", 9f / 16f),
)

/**
 * Interactive touch-friendly rule-of-thirds crop overlay anchored directly over the displayed
 * image rectangle. Works in source pixel coordinates for exact crop-before-resize parity.
 */
@Composable
fun CropOverlay(
    srcWidth: Int,
    srcHeight: Int,
    crop: CropRect,
    aspectRatio: Float?,
    onCropChange: (CropRect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ez = EzTheme.colors
    var activeHandle by remember { mutableStateOf(DragHandle.NONE) }
    var currentCrop by remember(crop) { mutableStateOf(crop) }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(srcWidth, srcHeight, aspectRatio) {
                detectDragGestures(
                    onDragStart = { start ->
                        val cw = size.width.toFloat().coerceAtLeast(1f)
                        val ch = size.height.toFloat().coerceAtLeast(1f)
                        val sx = cw / srcWidth.coerceAtLeast(1)
                        val sy = ch / srcHeight.coerceAtLeast(1)

                        val left = currentCrop.x * sx
                        val top = currentCrop.y * sy
                        val right = (currentCrop.x + currentCrop.width) * sx
                        val bottom = (currentCrop.y + currentCrop.height) * sy
                        val hitRadius = 32.dp.toPx()

                        activeHandle = when {
                            hypot(start.x - left, start.y - top) <= hitRadius -> DragHandle.TL
                            hypot(start.x - right, start.y - top) <= hitRadius -> DragHandle.TR
                            hypot(start.x - left, start.y - bottom) <= hitRadius -> DragHandle.BL
                            hypot(start.x - right, start.y - bottom) <= hitRadius -> DragHandle.BR
                            start.x in left..right && start.y in top..bottom -> DragHandle.MOVE
                            else -> DragHandle.NONE
                        }
                    },
                    onDragEnd = {
                        activeHandle = DragHandle.NONE
                        onCropChange(currentCrop)
                    },
                    onDragCancel = {
                        activeHandle = DragHandle.NONE
                    },
                    onDrag = { change, dragAmount ->
                        if (activeHandle == DragHandle.NONE) return@detectDragGestures
                        change.consume()
                        val cw = size.width.toFloat().coerceAtLeast(1f)
                        val ch = size.height.toFloat().coerceAtLeast(1f)
                        val dx = dragAmount.x * srcWidth / cw
                        val dy = dragAmount.y * srcHeight / ch

                        val minDim = 16
                        var l = currentCrop.x.toFloat()
                        var t = currentCrop.y.toFloat()
                        var r = (currentCrop.x + currentCrop.width).toFloat()
                        var b = (currentCrop.y + currentCrop.height).toFloat()

                        when (activeHandle) {
                            DragHandle.MOVE -> {
                                val w = r - l
                                val h = b - t
                                l = (l + dx).coerceIn(0f, (srcWidth - w).coerceAtLeast(0f))
                                t = (t + dy).coerceIn(0f, (srcHeight - h).coerceAtLeast(0f))
                                r = l + w
                                b = t + h
                            }
                            DragHandle.TL -> {
                                l = (l + dx).coerceIn(0f, r - minDim)
                                t = (t + dy).coerceIn(0f, b - minDim)
                                if (aspectRatio != null) {
                                    val h = (r - l) / aspectRatio
                                    t = (b - h).coerceIn(0f, b - minDim)
                                    l = (r - (b - t) * aspectRatio).coerceIn(0f, r - minDim)
                                }
                            }
                            DragHandle.TR -> {
                                r = (r + dx).coerceIn(l + minDim, srcWidth.toFloat())
                                t = (t + dy).coerceIn(0f, b - minDim)
                                if (aspectRatio != null) {
                                    val h = (r - l) / aspectRatio
                                    t = (b - h).coerceIn(0f, b - minDim)
                                    r = (l + (b - t) * aspectRatio).coerceIn(l + minDim, srcWidth.toFloat())
                                }
                            }
                            DragHandle.BL -> {
                                l = (l + dx).coerceIn(0f, r - minDim)
                                b = (b + dy).coerceIn(t + minDim, srcHeight.toFloat())
                                if (aspectRatio != null) {
                                    val h = (r - l) / aspectRatio
                                    b = (t + h).coerceIn(t + minDim, srcHeight.toFloat())
                                    l = (r - (b - t) * aspectRatio).coerceIn(0f, r - minDim)
                                }
                            }
                            DragHandle.BR -> {
                                r = (r + dx).coerceIn(l + minDim, srcWidth.toFloat())
                                b = (b + dy).coerceIn(t + minDim, srcHeight.toFloat())
                                if (aspectRatio != null) {
                                    val h = (r - l) / aspectRatio
                                    b = (t + h).coerceIn(t + minDim, srcHeight.toFloat())
                                    r = (l + (b - t) * aspectRatio).coerceIn(l + minDim, srcWidth.toFloat())
                                }
                            }
                            DragHandle.NONE -> Unit
                        }

                        val next = CropRect(
                            x = l.roundToInt().coerceIn(0, (srcWidth - 1).coerceAtLeast(0)),
                            y = t.roundToInt().coerceIn(0, (srcHeight - 1).coerceAtLeast(0)),
                            width = (r - l).roundToInt().coerceIn(1, srcWidth - l.roundToInt().coerceIn(0, srcWidth - 1)),
                            height = (b - t).roundToInt().coerceIn(1, srcHeight - t.roundToInt().coerceIn(0, srcHeight - 1)),
                        )
                        currentCrop = next
                        onCropChange(next)
                    },
                )
            },
    ) {
        val sx = size.width / srcWidth.coerceAtLeast(1)
        val sy = size.height / srcHeight.coerceAtLeast(1)
        val left = currentCrop.x * sx
        val top = currentCrop.y * sy
        val w = currentCrop.width * sx
        val h = currentCrop.height * sy
        val right = left + w
        val bottom = top + h

        // Darkened scrim outside crop region
        val scrim = Color.Black.copy(alpha = 0.56f)
        drawRect(scrim, Offset.Zero, Size(size.width, top))
        drawRect(scrim, Offset(0f, bottom), Size(size.width, size.height - bottom))
        drawRect(scrim, Offset(0f, top), Size(left, h))
        drawRect(scrim, Offset(right, top), Size(size.width - right, h))

        // Crop border
        drawRect(
            color = ez.fresh,
            topLeft = Offset(left, top),
            size = Size(w, h),
            style = Stroke(width = 2.dp.toPx()),
        )

        // Rule-of-thirds grid
        val gridColor = Color.White.copy(alpha = 0.45f)
        val gStroke = 1.dp.toPx()
        drawLine(gridColor, Offset(left + w / 3f, top), Offset(left + w / 3f, bottom), gStroke)
        drawLine(gridColor, Offset(left + w * 2f / 3f, top), Offset(left + w * 2f / 3f, bottom), gStroke)
        drawLine(gridColor, Offset(left, top + h / 3f), Offset(right, top + h / 3f), gStroke)
        drawLine(gridColor, Offset(left, top + h * 2f / 3f), Offset(right, top + h * 2f / 3f), gStroke)

        // Bold corner handles
        val handleLen = 18.dp.toPx().coerceAtMost(minOf(w, h) / 2.2f)
        val hStroke = 4.dp.toPx()
        val corners = listOf(
            Offset(left, top) to Pair(Offset(handleLen, 0f), Offset(0f, handleLen)),
            Offset(right, top) to Pair(Offset(-handleLen, 0f), Offset(0f, handleLen)),
            Offset(left, bottom) to Pair(Offset(handleLen, 0f), Offset(0f, -handleLen)),
            Offset(right, bottom) to Pair(Offset(-handleLen, 0f), Offset(0f, -handleLen)),
        )
        for ((corner, dirs) in corners) {
            drawLine(Color.White, corner, corner + dirs.first, hStroke)
            drawLine(Color.White, corner, corner + dirs.second, hStroke)
        }
    }
}

@Composable
fun CropControlsBar(
    crop: CropRect,
    aspectRatio: Float?,
    onSelectAspect: (Float?) -> Unit,
    onReset: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ez = EzTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(ez.surface, RoundedCornerShape(12.dp))
            .border(1.dp, ez.freshBorder, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(end = 4.dp),
        ) {
            items(CROP_ASPECT_PRESETS) { preset ->
                val selected = (preset.ratio == null && aspectRatio == null) ||
                    (preset.ratio != null && aspectRatio != null && abs(preset.ratio - aspectRatio) < 0.01f)
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) ez.freshBg else ez.surfaceSubtle)
                        .border(1.dp, if (selected) ez.freshBorder else ez.border, RoundedCornerShape(8.dp))
                        .clickable { onSelectAspect(preset.ratio) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = preset.label,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (selected) ez.fresh else ez.inkSecondary,
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "${crop.width}×${crop.height}  (x:${crop.x}, y:${crop.y})",
                fontSize = 12.sp,
                color = ez.muted,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(ez.surfaceSubtle)
                        .border(1.dp, ez.border, RoundedCornerShape(8.dp))
                        .clickable(onClick = onReset)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("Reset", fontSize = 12.sp, color = ez.inkSecondary)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(ez.primary)
                        .clickable(onClick = onDone)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text("Done", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ez.primaryInk)
                }
            }
        }
    }
}
