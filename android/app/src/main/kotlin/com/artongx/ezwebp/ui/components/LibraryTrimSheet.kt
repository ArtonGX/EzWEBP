package com.artongx.ezwebp.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.artongx.ezwebp.ui.TrimSheetState
import com.artongx.ezwebp.ui.theme.EzTheme
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryTrimSheet(
    state: TrimSheetState,
    onRangeChange: (Int, Int) -> Unit,
    onSave: (saveAsCopy: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val ez = EzTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var previewIndex by remember(state.frames.size) { mutableIntStateOf(state.startIdx) }
    var isPlaying by remember(state.frames.size) { mutableStateOf(false) }

    LaunchedEffect(isPlaying, state.startIdx, state.endIdx, state.frames.size) {
        if (!isPlaying || state.frames.isEmpty()) return@LaunchedEffect
        val s = state.startIdx.coerceIn(0, state.frames.lastIndex)
        val e = state.endIdx.coerceIn(s, state.frames.lastIndex)
        if (previewIndex < s || previewIndex > e) previewIndex = s
        while (true) {
            delay(90L)
            previewIndex = if (previewIndex >= e) s else previewIndex + 1
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!state.isSaving) onDismiss() },
        sheetState = sheetState,
        containerColor = ez.surface,
        contentColor = ez.ink,
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(ez.borderStrong),
                )
            }
        },
        modifier = Modifier
            .statusBarsPadding()
            .padding(top = 12.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Trim frames", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = ez.ink)
                    Text(state.item.name, fontSize = 12.sp, color = ez.muted, maxLines = 1)
                }
                IconButton(enabled = !state.isSaving, onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = ez.muted)
                }
            }

            if (state.isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(200.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(color = ez.fresh, strokeWidth = 2.5.dp)
                        Text(state.statusText, fontSize = 12.5.sp, color = ez.muted)
                    }
                }
            } else if (state.frames.isNotEmpty()) {
                val maxIdx = max(1, state.frames.lastIndex)
                val safeIdx = previewIndex.coerceIn(0, state.frames.lastIndex)
                val bmp = state.frames[safeIdx]
                val realStart = state.sourceIndices.getOrElse(state.startIdx) { state.startIdx }
                val realEnd = state.sourceIndices.getOrElse(state.endIdx) { state.endIdx }
                val realCurrent = state.sourceIndices.getOrElse(safeIdx) { safeIdx }
                val realTotal = if (state.totalSourceFrames > 0) state.totalSourceFrames else state.frames.size

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(ez.bg)
                        .border(1.dp, ez.border, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Frame preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                    )
                }

                // Frame readout above timeline
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Frame #${realCurrent + 1} / $realTotal",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = ez.inkSecondary,
                    )
                    Text(
                        text = "Keeping ${realEnd - realStart + 1} frames (#${realStart + 1}–#${realEnd + 1})",
                        fontSize = 11.5.sp,
                        color = ez.muted,
                    )
                }

                // Same Segra-style visual timeline used in the Editor (with filmstrip thumbnails)
                val frameStepSec = 0.1
                val virtualDur = maxIdx * frameStepSec
                val stripFrames = remember(state.frames) {
                    val total = state.frames.size
                    val count = 10
                    if (total <= count) {
                        state.frames
                    } else {
                        val step = (total - 1).toDouble() / (count - 1)
                        (0 until count).map { state.frames[(it * step).roundToInt().coerceIn(0, total - 1)] }
                    }
                }
                TrimTimeline(
                    durationSec = virtualDur,
                    trimStartSec = state.startIdx * frameStepSec,
                    trimEndSec = state.endIdx * frameStepSec,
                    playheadSec = safeIdx * frameStepSec,
                    isPlaying = isPlaying,
                    filmstrip = stripFrames,
                    onTrimRangeChange = { sSec, eSec, scrubbedSec, _ ->
                        isPlaying = false
                        val sIdx = (sSec / frameStepSec).roundToInt().coerceIn(0, state.frames.lastIndex - 1)
                        val eIdx = (eSec / frameStepSec).roundToInt().coerceIn(sIdx + 1, state.frames.lastIndex)
                        previewIndex = (scrubbedSec / frameStepSec).roundToInt().coerceIn(0, state.frames.lastIndex)
                        onRangeChange(sIdx, eIdx)
                    },
                    onScrub = { sec, _ ->
                        isPlaying = false
                        previewIndex = (sec / frameStepSec).roundToInt().coerceIn(0, state.frames.lastIndex)
                    },
                    onTogglePlay = {
                        isPlaying = !isPlaying
                    },
                    onSetStartAtPlayhead = {
                        isPlaying = false
                        val cur = safeIdx.coerceIn(0, state.frames.lastIndex - 1)
                        val newEnd = if (cur >= state.endIdx) state.frames.lastIndex else state.endIdx
                        onRangeChange(cur, newEnd)
                    },
                    onSetEndAtPlayhead = {
                        isPlaying = false
                        val cur = safeIdx.coerceIn(1, state.frames.lastIndex)
                        val newStart = if (cur <= state.startIdx) 0 else state.startIdx
                        onRangeChange(newStart, cur)
                    },
                    onReset = {
                        isPlaying = false
                        previewIndex = 0
                        onRangeChange(0, state.frames.lastIndex)
                    },
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(ez.surfaceSubtle)
                            .border(1.dp, ez.borderStrong, RoundedCornerShape(10.dp))
                            .clickable(enabled = !state.isSaving) {
                                isPlaying = false
                                onSave(true)
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Save as Copy", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = ez.ink)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(ez.primary)
                            .clickable(enabled = !state.isSaving) {
                                isPlaying = false
                                onSave(false)
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (state.isSaving) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    strokeWidth = 2.dp,
                                    color = ez.primaryInk,
                                )
                                Text(state.statusText.ifBlank { "Saving…" }, fontSize = 13.sp, color = ez.primaryInk)
                            }
                        } else {
                            Text("Save Changes", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = ez.primaryInk)
                        }
                    }
                }
            }
        }
    }
}
