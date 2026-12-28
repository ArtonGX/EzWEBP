package com.artongx.ezwebp.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.artongx.ezwebp.core.ConvertMath
import com.artongx.ezwebp.ui.theme.EzTheme
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private enum class TrimDragTarget { NONE, START, END, PLAYHEAD }

@Composable
fun TrimTimeline(
    durationSec: Double,
    trimStartSec: Double,
    trimEndSec: Double,
    playheadSec: Double,
    isPlaying: Boolean,
    filmstrip: List<Bitmap> = emptyList(),
    onTrimRangeChange: (startSec: Double, endSec: Double, scrubbedSec: Double, exact: Boolean) -> Unit,
    onScrub: (sec: Double, exact: Boolean) -> Unit,
    onTogglePlay: () -> Unit,
    onSetStartAtPlayhead: () -> Unit,
    onSetEndAtPlayhead: () -> Unit,
    onReset: () -> Unit,
) {
    val ez = EzTheme.colors
    val safeDur = max(0.1, durationSec)
    val safeEnd = trimEndSec.coerceIn(0.1, safeDur)
    val safeStart = trimStartSec.coerceIn(0.0, (safeEnd - 0.1).coerceAtLeast(0.0))
    val safePlayhead = playheadSec.coerceIn(0.0, safeDur)
    val clipLen = (safeEnd - safeStart).coerceAtLeast(0.1)
    val isFullRange = safeStart <= 0.02 && safeEnd >= safeDur - 0.05

    val trimAccent = ez.trimAccent
    val trimAccentBright = ez.trimAccentBright
    val trimAccentBg = ez.trimAccentBg
    val trimAccentBorder = ez.trimAccentBorder
    val trimCutBg = ez.trimCutBg
    val trimCutStripe = ez.trimCutStripe
    val trimTrackBg = ez.trimTrackBg
    val playheadColor = ez.trimPlayhead

    var dragTarget by remember { mutableStateOf(TrimDragTarget.NONE) }

    // Keep live state readable inside pointerInput(Unit) so drags NEVER cancel when start/end update.
    val curDurState by rememberUpdatedState(safeDur)
    val curStartState by rememberUpdatedState(safeStart)
    val curEndState by rememberUpdatedState(safeEnd)
    val onTrimRangeState by rememberUpdatedState(onTrimRangeChange)
    val onScrubState by rememberUpdatedState(onScrub)

    val majorStep = remember(safeDur) { ConvertMath.timelineTickInterval(safeDur) }
    val rulerLabels = remember(safeDur, majorStep) {
        val list = mutableListOf<Pair<Float, String>>()
        val showTenths = majorStep < 1.0
        var t = 0.0
        while (t < safeDur - majorStep * 0.35) {
            list += (t / safeDur).toFloat().coerceIn(0f, 1f) to ConvertMath.formatTimelineTime(t, showTenths)
            t += majorStep
        }
        list += 1f to ConvertMath.formatTimelineTime(safeDur, safeDur < 10.0)
        list
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ez.surface)
            .border(1.dp, ez.border, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Header row: Playhead readout + Clip duration pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "TRIM",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp,
                color = ez.muted,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "${ConvertMath.formatTimelineTime(safePlayhead, true)} / ${ConvertMath.formatTimelineTime(safeDur, true)}",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = ez.inkSecondary,
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(trimAccentBg)
                        .border(1.dp, trimAccentBorder, RoundedCornerShape(99.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "Clip ${String.format(java.util.Locale.US, "%.1fs", clipLen)}",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = trimAccent,
                    )
                }
            }
        }

        // Ruler labels above track
        Box(modifier = Modifier.fillMaxWidth().height(15.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val visibleLabels = if (rulerLabels.size > 5) {
                    listOf(
                        rulerLabels.first(),
                        rulerLabels[rulerLabels.size / 3],
                        rulerLabels[(rulerLabels.size * 2) / 3],
                        rulerLabels.last(),
                    )
                } else {
                    rulerLabels
                }
                visibleLabels.forEach { (_, text) ->
                    Text(
                        text = text,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = ez.muted,
                    )
                }
            }
        }

        // Segra-style visual timeline Canvas — single unkeyed gesture loop for 1:1 smooth dragging
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val w = max(1f, size.width.toFloat())
                        val dur = curDurState
                        var localStart = curStartState
                        var localEnd = curEndState

                        val startX = (localStart / dur).toFloat() * w
                        val endX = (localEnd / dur).toFloat() * w
                        val outerHit = 22.dp.toPx()
                        val innerHit = 16.dp.toPx()

                        val nearStart = down.position.x in (startX - outerHit)..(startX + innerHit)
                        val nearEnd = down.position.x in (endX - innerHit)..(endX + outerHit)

                        val target = when {
                            nearStart && nearEnd -> if (abs(down.position.x - startX) <= abs(down.position.x - endX)) {
                                TrimDragTarget.START
                            } else {
                                TrimDragTarget.END
                            }
                            nearStart -> TrimDragTarget.START
                            nearEnd -> TrimDragTarget.END
                            else -> TrimDragTarget.PLAYHEAD
                        }

                        dragTarget = target
                        down.consume()

                        var lastSec = ((down.position.x / w).coerceIn(0f, 1f)) * dur

                        fun applyAt(sec: Double, exact: Boolean) {
                            when (target) {
                                TrimDragTarget.START -> {
                                    val s = sec.coerceIn(0.0, max(0.0, localEnd - 0.1))
                                    localStart = s
                                    lastSec = s
                                    onTrimRangeState(localStart, localEnd, s, exact)
                                }
                                TrimDragTarget.END -> {
                                    val e = sec.coerceIn(min(dur, localStart + 0.1), dur)
                                    localEnd = e
                                    lastSec = e
                                    onTrimRangeState(localStart, localEnd, e, exact)
                                }
                                TrimDragTarget.PLAYHEAD -> {
                                    val p = sec.coerceIn(0.0, dur)
                                    lastSec = p
                                    onScrubState(p, exact)
                                }
                                TrimDragTarget.NONE -> Unit
                            }
                        }

                        applyAt(lastSec, exact = false)

                        var pointerId = down.id
                        while (true) {
                            val event = awaitPointerEvent()
                            val tracked = event.changes.firstOrNull { it.id == pointerId }
                                ?: event.changes.firstOrNull()
                                ?: break
                            pointerId = tracked.id
                            if (!tracked.pressed) {
                                tracked.consume()
                                break
                            }
                            if (tracked.positionChanged()) {
                                tracked.consume()
                                val sec = ((tracked.position.x / w).coerceIn(0f, 1f)) * dur
                                applyAt(sec, exact = false)
                            }
                        }

                        // Settle on the exact frame once the finger lifts
                        applyAt(lastSec, exact = true)
                        dragTarget = TrimDragTarget.NONE
                    }
                },
        ) {
            val w = size.width
            val h = size.height
            val trackTop = 8.dp.toPx()
            val trackBottom = h - 2.dp.toPx()
            val trackH = trackBottom - trackTop
            val radius = CornerRadius(8.dp.toPx(), 8.dp.toPx())

            // Base rounded track
            val trackPath = Path().apply {
                addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        rect = Rect(0f, trackTop, w, trackBottom),
                        cornerRadius = radius,
                    ),
                )
            }
            drawRoundRect(
                color = trimTrackBg,
                topLeft = Offset(0f, trackTop),
                size = Size(w, trackH),
                cornerRadius = radius,
            )

            // Filmstrip thumbnails & minor tick marks clipped cleanly inside rounded track
            clipPath(trackPath) {
                if (filmstrip.isNotEmpty()) {
                    val n = filmstrip.size
                    val tileW = w / n
                    val tileH = trackH
                    val tileAspect = tileW / max(1f, tileH)
                    for (i in 0 until n) {
                        val bmp = filmstrip[i]
                        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) continue
                        val imgBmp = bmp.asImageBitmap()
                        val srcAspect = bmp.width.toFloat() / bmp.height.toFloat()
                        val (srcX, srcY, srcW, srcH) = if (srcAspect > tileAspect) {
                            val cw = (bmp.height * tileAspect).toInt().coerceIn(1, bmp.width)
                            val cx = (bmp.width - cw) / 2
                            listOf(cx, 0, cw, bmp.height)
                        } else {
                            val ch = (bmp.width / tileAspect).toInt().coerceIn(1, bmp.height)
                            val cy = (bmp.height - ch) / 2
                            listOf(0, cy, bmp.width, ch)
                        }
                        val dstLeft = (i * tileW).toInt()
                        val dstRight = if (i == n - 1) w.toInt() else ((i + 1) * tileW).toInt()
                        drawImage(
                            image = imgBmp,
                            srcOffset = IntOffset(srcX, srcY),
                            srcSize = IntSize(srcW, srcH),
                            dstOffset = IntOffset(dstLeft, trackTop.toInt()),
                            dstSize = IntSize(max(1, dstRight - dstLeft), max(1, tileH.toInt())),
                            alpha = 0.9f,
                        )
                    }
                } else {
                    val tickCount = 20
                    for (i in 1 until tickCount) {
                        val tx = (w * i) / tickCount
                        val isMajorTick = i % 5 == 0
                        drawLine(
                            color = ez.borderStrong.copy(alpha = if (isMajorTick) 0.85f else 0.4f),
                            start = Offset(tx, trackTop),
                            end = Offset(tx, trackTop + if (isMajorTick) 8.dp.toPx() else 4.dp.toPx()),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                }
            }

            val startX = ((safeStart / safeDur).toFloat() * w).coerceIn(0f, w)
            val endX = ((safeEnd / safeDur).toFloat() * w).coerceIn(startX, w)

            // Dimmed & hatched cut-out regions
            clipPath(trackPath) {
                if (startX > 0f) {
                    drawRect(color = trimCutBg, topLeft = Offset(0f, trackTop), size = Size(startX, trackH))
                    clipRect(0f, trackTop, startX, trackBottom) {
                        var sx = -trackH
                        while (sx < startX + trackH) {
                            drawLine(
                                color = trimCutStripe,
                                start = Offset(sx, trackBottom),
                                end = Offset(sx + trackH, trackTop),
                                strokeWidth = 2.dp.toPx(),
                            )
                            sx += 10.dp.toPx()
                        }
                    }
                }
                if (endX < w) {
                    drawRect(color = trimCutBg, topLeft = Offset(endX, trackTop), size = Size(w - endX, trackH))
                    clipRect(endX, trackTop, w, trackBottom) {
                        var sx = endX - trackH
                        while (sx < w + trackH) {
                            drawLine(
                                color = trimCutStripe,
                                start = Offset(sx, trackBottom),
                                end = Offset(sx + trackH, trackTop),
                                strokeWidth = 2.dp.toPx(),
                            )
                            sx += 10.dp.toPx()
                        }
                    }
                }
            }

            // Active highlighted segment
            val selW = max(8.dp.toPx(), endX - startX)
            val selLeft = min(startX, w - selW)
            drawRoundRect(
                color = trimAccentBg,
                topLeft = Offset(selLeft, trackTop),
                size = Size(selW, trackH),
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
            )
            val borderThick = 2.dp.toPx()
            drawLine(
                color = trimAccent,
                start = Offset(selLeft, trackTop + borderThick / 2f),
                end = Offset(selLeft + selW, trackTop + borderThick / 2f),
                strokeWidth = borderThick,
            )
            drawLine(
                color = trimAccent,
                start = Offset(selLeft, trackBottom - borderThick / 2f),
                end = Offset(selLeft + selW, trackBottom - borderThick / 2f),
                strokeWidth = borderThick,
            )

            // Left & right amber bracket handles (brighten active handle while dragging)
            val handleW = 10.dp.toPx()
            val leftHandleColor = if (dragTarget == TrimDragTarget.START) trimAccentBright else trimAccent
            val rightHandleColor = if (dragTarget == TrimDragTarget.END) trimAccentBright else trimAccent
            drawRoundRect(
                color = leftHandleColor,
                topLeft = Offset(selLeft, trackTop),
                size = Size(handleW, trackH),
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
            )
            drawRoundRect(
                color = rightHandleColor,
                topLeft = Offset(selLeft + selW - handleW, trackTop),
                size = Size(handleW, trackH),
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
            )
            // Grip lines inside handles
            val gripColor = Color.Black.copy(alpha = 0.55f)
            val gripTop = trackTop + trackH * 0.28f
            val gripBottom = trackTop + trackH * 0.72f
            drawLine(
                color = gripColor,
                start = Offset(selLeft + handleW / 2f, gripTop),
                end = Offset(selLeft + handleW / 2f, gripBottom),
                strokeWidth = 2.dp.toPx(),
            )
            drawLine(
                color = gripColor,
                start = Offset(selLeft + selW - handleW / 2f, gripTop),
                end = Offset(selLeft + selW - handleW / 2f, gripBottom),
                strokeWidth = 2.dp.toPx(),
            )

            // Vertical high-contrast playhead cursor with top pointer cap
            val px = ((safePlayhead / safeDur).toFloat() * w).coerceIn(1.5.dp.toPx(), w - 1.5.dp.toPx())
            drawLine(
                color = Color.Black.copy(alpha = 0.45f),
                start = Offset(px, 2.dp.toPx()),
                end = Offset(px, h),
                strokeWidth = 4.5.dp.toPx(),
            )
            drawLine(
                color = playheadColor,
                start = Offset(px, 2.dp.toPx()),
                end = Offset(px, h),
                strokeWidth = 2.5.dp.toPx(),
            )
            val capHalf = 5.5.dp.toPx()
            val capPath = Path().apply {
                moveTo(px - capHalf, 0f)
                lineTo(px + capHalf, 0f)
                lineTo(px + capHalf, 4.dp.toPx())
                lineTo(px, 9.dp.toPx())
                lineTo(px - capHalf, 4.dp.toPx())
                close()
            }
            drawPath(path = capPath, color = playheadColor)
        }

        // Action row: Play/Pause, Set Start, Set End, Reset
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(ez.surfaceSubtle)
                    .border(1.dp, ez.borderStrong, RoundedCornerShape(9.dp))
                    .clickable(onClick = onTogglePlay),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Pause preview" else "Play preview",
                    tint = ez.ink,
                    modifier = Modifier.size(18.dp),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(trimAccentBg)
                    .border(1.dp, trimAccentBorder, RoundedCornerShape(9.dp))
                    .clickable(onClick = onSetStartAtPlayhead),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Set Start",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = trimAccent,
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(trimAccentBg)
                    .border(1.dp, trimAccentBorder, RoundedCornerShape(9.dp))
                    .clickable(onClick = onSetEndAtPlayhead),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Set End",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = trimAccent,
                )
            }

            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (isFullRange) ez.surfaceSubtle.copy(alpha = 0.5f) else ez.surfaceSubtle)
                    .border(1.dp, ez.border, RoundedCornerShape(9.dp))
                    .clickable(enabled = !isFullRange, onClick = onReset),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Reset trim",
                    tint = if (isFullRange) ez.muted.copy(alpha = 0.45f) else ez.inkSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
