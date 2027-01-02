package com.artongx.ezwebp.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import android.content.ClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.artongx.ezwebp.core.ConvertMath
import com.artongx.ezwebp.core.ConvertOptions
import com.artongx.ezwebp.core.CropRect
import com.artongx.ezwebp.core.DiscordTier
import com.artongx.ezwebp.core.EffortLevel
import com.artongx.ezwebp.core.MediaKind
import com.artongx.ezwebp.core.OptimizePreset
import com.artongx.ezwebp.core.OutputFormat
import com.artongx.ezwebp.ui.EzUiState
import com.artongx.ezwebp.ui.PreviewPane
import com.artongx.ezwebp.ui.components.CropControlsBar
import com.artongx.ezwebp.ui.components.CropOverlay
import com.artongx.ezwebp.ui.components.EzWebpLogoMark
import com.artongx.ezwebp.ui.components.TrimTimeline
import com.artongx.ezwebp.ui.theme.EzTheme
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun EditorScreen(
    state: EzUiState,
    onRegisterBounds: (String, Rect) -> Unit,
    onUrlChange: (String) -> Unit,
    onFetch: () -> Unit,
    onCancelFetch: () -> Unit,
    onSignInXFromError: () -> Unit,
    onOpenDevicePicker: () -> Unit,
    onResetEditor: () -> Unit,
    onSetPreviewPane: (PreviewPane) -> Unit,
    onToggleCrop: () -> Unit,
    onCropChange: (CropRect?) -> Unit,
    onSelectCropAspect: (Float?) -> Unit,
    onResetCrop: () -> Unit,
    onToggleCheckerboard: () -> Unit,
    onUpdateOptions: ((ConvertOptions) -> ConvertOptions) -> Unit,
    onSelectClipDiscordTier: (DiscordTier) -> Unit,
    onToggleClipLimitBypass: () -> Unit,
    onApplyPreset: (OptimizePreset) -> Unit,
    onSetScalePercent: (Float) -> Unit,
    onSetWidthPreset: (Int?) -> Unit,
    onSetCustomDimensions: (Int?, Int?) -> Unit,
    onScrubVideo: (Double, Boolean) -> Unit,
    onTrimRangeChange: (Double, Double, Double, Boolean) -> Unit,
    onTogglePreviewPlay: () -> Unit,
    onSetTrimStartAtPlayhead: () -> Unit,
    onSetTrimEndAtPlayhead: () -> Unit,
    onResetTrim: () -> Unit,
    onToggleMoreOptions: () -> Unit,
    onToggleSaveExtras: () -> Unit,
    onOutputNameChange: (String) -> Unit,
    onOutputFolderChange: (String) -> Unit,
    onConvert: (saveAsCopy: Boolean) -> Unit,
    onCancelConvert: () -> Unit,
    onShareResult: () -> Unit,
    onCopyResult: () -> Unit,
    onSaveToLibrary: () -> Unit,
    onAddSourceToLibrary: () -> Unit,
    onSaveToGallery: () -> Unit,
    onSaveOriginal: () -> Unit,
    onViewInLibrary: () -> Unit,
) {
    if (state.mediaInfo == null) {
        EditorLandingView(
            state = state,
            onRegisterBounds = onRegisterBounds,
            onUrlChange = onUrlChange,
            onFetch = onFetch,
            onCancelFetch = onCancelFetch,
            onSignInXFromError = onSignInXFromError,
            onOpenDevicePicker = onOpenDevicePicker,
        )
    } else {
        EditorActiveView(
            state = state,
            onResetEditor = onResetEditor,
            onSetPreviewPane = onSetPreviewPane,
            onToggleCrop = onToggleCrop,
            onCropChange = onCropChange,
            onSelectCropAspect = onSelectCropAspect,
            onResetCrop = onResetCrop,
            onToggleCheckerboard = onToggleCheckerboard,
            onUpdateOptions = onUpdateOptions,
            onSelectClipDiscordTier = onSelectClipDiscordTier,
            onToggleClipLimitBypass = onToggleClipLimitBypass,
            onApplyPreset = onApplyPreset,
            onSetScalePercent = onSetScalePercent,
            onSetWidthPreset = onSetWidthPreset,
            onSetCustomDimensions = onSetCustomDimensions,
            onScrubVideo = onScrubVideo,
            onTrimRangeChange = onTrimRangeChange,
            onTogglePreviewPlay = onTogglePreviewPlay,
            onSetTrimStartAtPlayhead = onSetTrimStartAtPlayhead,
            onSetTrimEndAtPlayhead = onSetTrimEndAtPlayhead,
            onResetTrim = onResetTrim,
            onToggleMoreOptions = onToggleMoreOptions,
            onToggleSaveExtras = onToggleSaveExtras,
            onOutputNameChange = onOutputNameChange,
            onOutputFolderChange = onOutputFolderChange,
            onConvert = onConvert,
            onCancelConvert = onCancelConvert,
            onShareResult = onShareResult,
            onCopyResult = onCopyResult,
            onSaveToLibrary = onSaveToLibrary,
            onAddSourceToLibrary = onAddSourceToLibrary,
            onSaveToGallery = onSaveToGallery,
            onSaveOriginal = onSaveOriginal,
            onViewInLibrary = onViewInLibrary,
        )
    }
}

@Composable
private fun EditorLandingView(
    state: EzUiState,
    onRegisterBounds: (String, Rect) -> Unit,
    onUrlChange: (String) -> Unit,
    onFetch: () -> Unit,
    onCancelFetch: () -> Unit,
    onSignInXFromError: () -> Unit,
    onOpenDevicePicker: () -> Unit,
) {
    val ez = EzTheme.colors
    val context = LocalContext.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        contentPadding = PaddingValues(vertical = 28.dp),
    ) {
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EzWebpLogoMark(size = 56.dp)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Convert & optimize WebP",
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold,
                    color = ez.ink,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "Download videos or GIFs from X / Twitter and more, crop, trim, resize, and save to your Library.",
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp,
                    color = ez.muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )

                Spacer(Modifier.height(10.dp))

                // URL Input Card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { onRegisterBounds("url_input", it.boundsInRoot()) }
                        .clip(RoundedCornerShape(14.dp))
                        .background(ez.surface)
                        .border(1.dp, ez.border, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = state.urlInput,
                        onValueChange = onUrlChange,
                        placeholder = {
                            Text("Paste X / Twitter, video, or GIF URL…", fontSize = 13.sp, color = ez.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        leadingIcon = {
                            Icon(Icons.Rounded.Link, contentDescription = null, tint = ez.muted, modifier = Modifier.size(18.dp))
                        },
                        trailingIcon = {
                            if (state.urlInput.isBlank()) {
                                Icon(
                                    Icons.Rounded.ContentPaste,
                                    contentDescription = "Paste link",
                                    tint = ez.info,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            val cm = context.getSystemService(ClipboardManager::class.java)
                                            val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                                            if (!text.isNullOrBlank()) onUrlChange(text)
                                        }
                                        .padding(6.dp)
                                        .size(18.dp),
                                )
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { onFetch() }),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ez.borderStrong,
                            unfocusedBorderColor = ez.border,
                            focusedContainerColor = ez.bg,
                            unfocusedContainerColor = ez.bg,
                            focusedTextColor = ez.ink,
                            unfocusedTextColor = ez.ink,
                            cursorColor = ez.fresh,
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (state.isFetching) ez.surfaceHover else ez.primary)
                            .clickable(enabled = !state.isFetching, onClick = onFetch)
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (state.isFetching) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = ez.ink)
                                Text(state.fetchStatus.ifBlank { "Fetching…" }, fontSize = 13.5.sp, color = ez.ink)
                            }
                        } else {
                            Text("Fetch media", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ez.primaryInk)
                        }
                    }

                    if (state.isFetching && state.fetchProgress > 0f) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LinearProgressIndicator(
                                progress = { state.fetchProgress.coerceIn(0f, 1f) },
                                modifier = Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(99.dp)),
                                color = ez.fresh,
                                trackColor = ez.surfaceHover,
                            )
                            Text(
                                text = "Cancel",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ez.danger,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(ez.dangerBg)
                                    .border(1.dp, ez.dangerBorder, RoundedCornerShape(6.dp))
                                    .clickable(onClick = onCancelFetch)
                                    .padding(horizontal = 9.dp, vertical = 3.dp),
                            )
                        }
                    }

                    Text(
                        text = "X / Twitter · fxtwitter · Reddit · Giphy · Tenor · direct links",
                        fontSize = 11.5.sp,
                        color = ez.muted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (state.fetchError != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(ez.dangerBg)
                                .border(1.dp, ez.dangerBorder, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = state.fetchError,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = ez.danger,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (state.fetchNeedsXSignIn) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(ez.freshBg)
                                        .border(1.dp, ez.freshBorder, RoundedCornerShape(8.dp))
                                        .clickable(onClick = onSignInXFromError)
                                        .padding(horizontal = 14.dp, vertical = 7.dp),
                                ) {
                                    Text(
                                        text = "Sign in to X",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = ez.fresh,
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(modifier = Modifier.weight(1f).height(1.dp).background(ez.border))
                    Text("or", fontSize = 12.sp, color = ez.muted)
                    Box(modifier = Modifier.weight(1f).height(1.dp).background(ez.border))
                }

                // Device picker card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { onRegisterBounds("open_btn", it.boundsInRoot()) }
                        .clip(RoundedCornerShape(14.dp))
                        .background(ez.surface)
                        .border(1.dp, ez.borderStrong, RoundedCornerShape(14.dp))
                        .clickable(onClick = onOpenDevicePicker)
                        .padding(vertical = 22.dp, horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(ez.freshBg)
                            .border(1.dp, ez.freshBorder, RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, tint = ez.fresh, modifier = Modifier.size(22.dp))
                    }
                    Text("Open from device", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = ez.ink)
                    Text("Videos, GIFs, WebPs, or multiple images", fontSize = 12.sp, color = ez.muted)
                }
            }
        }
    }
}

@Composable
private fun EditorActiveView(
    state: EzUiState,
    onResetEditor: () -> Unit,
    onSetPreviewPane: (PreviewPane) -> Unit,
    onToggleCrop: () -> Unit,
    onCropChange: (CropRect?) -> Unit,
    onSelectCropAspect: (Float?) -> Unit,
    onResetCrop: () -> Unit,
    onToggleCheckerboard: () -> Unit,
    onUpdateOptions: ((ConvertOptions) -> ConvertOptions) -> Unit,
    onSelectClipDiscordTier: (DiscordTier) -> Unit,
    onToggleClipLimitBypass: () -> Unit,
    onApplyPreset: (OptimizePreset) -> Unit,
    onSetScalePercent: (Float) -> Unit,
    onSetWidthPreset: (Int?) -> Unit,
    onSetCustomDimensions: (Int?, Int?) -> Unit,
    onScrubVideo: (Double, Boolean) -> Unit,
    onTrimRangeChange: (Double, Double, Double, Boolean) -> Unit,
    onTogglePreviewPlay: () -> Unit,
    onSetTrimStartAtPlayhead: () -> Unit,
    onSetTrimEndAtPlayhead: () -> Unit,
    onResetTrim: () -> Unit,
    onToggleMoreOptions: () -> Unit,
    onToggleSaveExtras: () -> Unit,
    onOutputNameChange: (String) -> Unit,
    onOutputFolderChange: (String) -> Unit,
    onConvert: (saveAsCopy: Boolean) -> Unit,
    onCancelConvert: () -> Unit,
    onShareResult: () -> Unit,
    onCopyResult: () -> Unit,
    onSaveToLibrary: () -> Unit,
    onAddSourceToLibrary: () -> Unit,
    onSaveToGallery: () -> Unit,
    onSaveOriginal: () -> Unit,
    onViewInLibrary: () -> Unit,
) {
    val ez = EzTheme.colors
    val info = state.mediaInfo ?: return
    val options = state.options
    val haptic = LocalHapticFeedback.current
    var lastSnapped by remember { mutableIntStateOf(options.scalePercent) }
    var skipMenuExpanded by remember { mutableStateOf(false) }
    var folderMenuExpanded by remember { mutableStateOf(false) }
    val showTargetKb = options.targetSizeKb != null
    var showCustomDimDialog by remember { mutableStateOf(false) }

    val cropBaseW = options.crop?.width ?: info.width
    val cropBaseH = options.crop?.height ?: info.height
    val (estW, estH) = ConvertMath.computeTargetDimensions(
        srcW = cropBaseW,
        srcH = cropBaseH,
        reqW = options.targetWidth,
        reqH = options.targetHeight,
        keepAspect = options.keepAspect,
        scalePercent = options.scalePercent,
    )

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(top = 10.dp, bottom = 18.dp),
        ) {
            // Preview toolbar
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Source | Output segmented switch
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(ez.surfaceSubtle)
                            .border(1.dp, ez.border, RoundedCornerShape(9.dp))
                            .padding(3.dp),
                    ) {
                        SmallSegTab("Source", state.previewPane == PreviewPane.SOURCE) {
                            onSetPreviewPane(PreviewPane.SOURCE)
                        }
                        SmallSegTab(
                            "Output",
                            state.previewPane == PreviewPane.OUTPUT,
                            enabled = state.convertResult != null,
                        ) {
                            onSetPreviewPane(PreviewPane.OUTPUT)
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    if (info.kind != MediaKind.IMAGE_SEQUENCE && state.editingLibraryItem == null) {
                        val origExt = remember(info.path) {
                            File(info.path).extension.uppercase().ifBlank { "Orig" }
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(9.dp))
                                .background(ez.successBg)
                                .border(1.dp, ez.successBorder, RoundedCornerShape(9.dp))
                                .clickable(onClick = onSaveOriginal)
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.Download,
                                    contentDescription = "Save original $origExt",
                                    modifier = Modifier.size(14.dp),
                                    tint = ez.success,
                                )
                                Text(
                                    text = origExt,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ez.success,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    IconActionChip(
                        icon = Icons.Rounded.Crop,
                        active = state.cropActive || options.crop != null,
                        activeColor = ez.fresh,
                        activeBg = ez.freshBg,
                        activeBorder = ez.freshBorder,
                        contentDescription = "Crop",
                        onClick = onToggleCrop,
                    )
                    IconActionChip(
                        icon = Icons.Rounded.GridOn,
                        active = state.showCheckerboard,
                        activeColor = ez.info,
                        activeBg = ez.infoBg,
                        activeBorder = ez.infoBorder,
                        contentDescription = "Transparency grid",
                        onClick = onToggleCheckerboard,
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (state.editingLibraryItem != null) ez.surfaceSubtle else ez.freshBg)
                            .border(
                                1.dp,
                                if (state.editingLibraryItem != null) ez.border else ez.freshBorder,
                                RoundedCornerShape(9.dp),
                            )
                            .clickable(onClick = onResetEditor)
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (state.editingLibraryItem != null) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, modifier = Modifier.size(14.dp), tint = ez.inkSecondary)
                                Text("Library", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ez.inkSecondary)
                            } else {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(14.dp), tint = ez.fresh)
                                Text("New", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ez.fresh)
                            }
                        }
                    }
                }
            }

            // Preview Stage
            item {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(256.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(ez.surface)
                        .border(1.dp, ez.border, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (state.showCheckerboard) {
                        CheckerboardBackground(ez.checkerA, ez.checkerB)
                    }

                    val showOutput = state.previewPane == PreviewPane.OUTPUT && state.convertResult != null
                    val aspect = info.width.toFloat().coerceAtLeast(1f) / info.height.toFloat().coerceAtLeast(1f)
                    val maxW = maxWidth
                    val maxH = maxHeight
                    val scale = min(maxW.value / info.width.coerceAtLeast(1), maxH.value / info.height.coerceAtLeast(1))
                    val dispW = (info.width * scale).dp
                    val dispH = (info.height * scale).dp

                    if (showOutput) {
                        val outFile = File(state.convertResult.outputPath)
                        AsyncImage(
                            model = outFile,
                            contentDescription = "Output preview",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(6.dp),
                        )
                    } else if (state.cropActive) {
                        Box(modifier = Modifier.size(dispW, dispH)) {
                            if (state.sourcePreviewBitmap != null) {
                                Image(
                                    bitmap = state.sourcePreviewBitmap.asImageBitmap(),
                                    contentDescription = "Source frame",
                                    contentScale = ContentScale.FillBounds,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            CropOverlay(
                                srcWidth = info.width,
                                srcHeight = info.height,
                                crop = options.crop ?: CropRect(0, 0, info.width, info.height),
                                aspectRatio = state.cropAspect,
                                onCropChange = onCropChange,
                            )
                        }
                    } else {
                        if (info.kind == MediaKind.ANIMATED_WEBP || info.kind == MediaKind.ANIMATED_GIF || info.kind == MediaKind.STATIC_IMAGE) {
                            if (state.isScrubbedFrame && state.sourcePreviewBitmap != null && info.isAnimated) {
                                Image(
                                    bitmap = state.sourcePreviewBitmap.asImageBitmap(),
                                    contentDescription = "Scrubbed frame preview",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize().padding(6.dp),
                                )
                            } else {
                                AsyncImage(
                                    model = File(info.path),
                                    contentDescription = "Source preview",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize().padding(6.dp),
                                )
                            }
                        } else if (state.sourcePreviewBitmap != null) {
                            Image(
                                bitmap = state.sourcePreviewBitmap.asImageBitmap(),
                                contentDescription = "Video frame preview",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize().padding(6.dp),
                            )
                        }
                        if (aspect > 0f && info.kind == MediaKind.VIDEO) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(10.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color.Black.copy(alpha = 0.65f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            ) {
                                Text(
                                    text = "VIDEO · ${ConvertMath.formatDuration(info.durationSec)}",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                )
                            }
                        }
                    }
                }
            }

            // Crop Controls Bar (visible when Crop active)
            if (state.cropActive) {
                item {
                    CropControlsBar(
                        crop = options.crop ?: CropRect(0, 0, info.width, info.height),
                        aspectRatio = state.cropAspect,
                        onSelectAspect = onSelectCropAspect,
                        onReset = onResetCrop,
                        onDone = onToggleCrop,
                    )
                }
            }

            // Inline Segra-style Visual Trim Timeline (for video, animated WebP, animated GIF)
            if (info.isAnimated && info.kind != MediaKind.IMAGE_SEQUENCE && info.durationSec > 0.25) {
                item {
                    val trimEnd = (options.trimEndSec ?: info.durationSec).coerceIn(0.1, info.durationSec)
                    val trimStart = options.trimStartSec.coerceIn(0.0, (trimEnd - 0.1).coerceAtLeast(0.0))
                    TrimTimeline(
                        durationSec = info.durationSec,
                        trimStartSec = trimStart,
                        trimEndSec = trimEnd,
                        playheadSec = state.playheadSec,
                        isPlaying = state.isPlayingPreview,
                        filmstrip = state.trimFilmstrip,
                        onTrimRangeChange = onTrimRangeChange,
                        onScrub = onScrubVideo,
                        onTogglePlay = onTogglePreviewPlay,
                        onSetStartAtPlayhead = onSetTrimStartAtPlayhead,
                        onSetEndAtPlayhead = onSetTrimEndAtPlayhead,
                        onReset = onResetTrim,
                    )
                }
            }

            // Source -> Target summary line
            item {
                Text(
                    text = buildString {
                        append("Source ${info.width}×${info.height} → ${estW}×${estH}")
                        if (info.fps > 0) append(" · ${ConvertMath.formatFps(info.fps)} fps")
                        if (info.durationSec > 0) append(" · ${ConvertMath.formatDuration(info.durationSec)}")
                        append(" · ${ConvertMath.formatFileSize(info.fileSizeBytes)}")
                    },
                    fontSize = 11.5.sp,
                    color = ez.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
            }

            // Direct Add to Library shortcut when source is already a WebP
            val isSourceWebp = info.kind != MediaKind.IMAGE_SEQUENCE &&
                state.editingLibraryItem == null &&
                (info.kind == MediaKind.ANIMATED_WEBP || File(info.path).extension.equals("webp", ignoreCase = true))
            if (isSourceWebp) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ez.freshBg)
                            .border(1.dp, ez.freshBorder, RoundedCornerShape(10.dp))
                            .clickable(onClick = onAddSourceToLibrary)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = if (state.sourceAddedToLibrary) Icons.Rounded.CheckCircle else Icons.Rounded.LibraryAdd,
                            contentDescription = null,
                            tint = ez.fresh,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (state.sourceAddedToLibrary) "Added to Library" else "Add WebP to Library",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ez.fresh,
                            modifier = Modifier.weight(1f),
                        )
                        if (state.sourceAddedToLibrary) {
                            Text(
                                text = "View",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ez.ink,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(ez.surface)
                                    .border(1.dp, ez.border, RoundedCornerShape(6.dp))
                                    .clickable(onClick = onViewInLibrary)
                                    .padding(horizontal = 9.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }

            // Resize Card
            item {
                ControlCard("Resize", trailing = "${options.scalePercent}%") {
                    val widthPresets = listOf<Int?>(null, 720, 480, 360, 240)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(widthPresets) { wp ->
                            val selected = options.targetWidth == wp && (wp != null || options.scalePercent == 100)
                            FilterPill(
                                label = wp?.toString() ?: "Orig",
                                selected = selected,
                                onClick = { onSetWidthPreset(wp) },
                            )
                        }
                    }
                    Slider(
                        value = options.scalePercent.toFloat(),
                        onValueChange = { raw ->
                            val snapped = ConvertMath.snapScalePercent(raw)
                            if (snapped != lastSnapped && snapped in ConvertMath.SNAP_TARGETS) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            lastSnapped = snapped
                            onSetScalePercent(raw)
                        },
                        valueRange = 10f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = ez.primary,
                            activeTrackColor = ez.primary,
                            inactiveTrackColor = ez.surfaceHover,
                        ),
                    )
                    Text(
                        text = "Snaps easily to 25% · 50% · 75%",
                        fontSize = 10.5.sp,
                        color = ez.muted,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DimChip(
                            "W",
                            estW.toString(),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { showCustomDimDialog = true },
                        )
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (options.keepAspect) ez.freshBg else ez.surfaceSubtle)
                                .border(1.dp, if (options.keepAspect) ez.freshBorder else ez.border, RoundedCornerShape(8.dp))
                                .clickable { onUpdateOptions { it.copy(keepAspect = !it.keepAspect) } },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (options.keepAspect) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                                contentDescription = "Aspect lock",
                                modifier = Modifier.size(16.dp),
                                tint = if (options.keepAspect) ez.fresh else ez.muted,
                            )
                        }
                        DimChip(
                            "H",
                            estH.toString(),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { showCustomDimDialog = true },
                        )
                    }
                }
            }

            // Optimize Card
            item {
                ControlCard("Optimize", trailing = "Quality ${options.quality}") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OptimizePreset.entries.forEach { preset ->
                            FilterPill(
                                label = preset.label,
                                selected = state.activePreset == preset,
                                modifier = Modifier.weight(1f),
                                onClick = { onApplyPreset(preset) },
                            )
                        }
                    }

                    Slider(
                        value = options.quality.toFloat(),
                        onValueChange = { q ->
                            onUpdateOptions { it.copy(quality = q.roundToInt().coerceIn(10, 100), lossless = false) }
                        },
                        valueRange = 10f..100f,
                        enabled = !options.lossless,
                        colors = SliderDefaults.colors(
                            thumbColor = ez.primary,
                            activeTrackColor = ez.primary,
                            inactiveTrackColor = ez.surfaceHover,
                        ),
                    )

                    // FPS row with Original FPS readout
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Frame rate (FPS)", fontSize = 12.sp, color = ez.inkSecondary)
                        Text(
                            text = if (info.fps > 0) "Orig (${ConvertMath.formatFps(info.fps)})" else "Static",
                            fontSize = 11.5.sp,
                            color = ez.muted,
                        )
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val fpsChoices = listOf<Int?>(null, 24, 15, 12, 10)
                        items(fpsChoices) { fps ->
                            FilterPill(
                                label = fps?.toString() ?: "Orig",
                                selected = options.fps == fps,
                                onClick = { onUpdateOptions { it.copy(fps = fps) } },
                            )
                        }
                    }

                    // Effort segmented control
                    Text("Compression effort", fontSize = 12.sp, color = ez.inkSecondary)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        EffortLevel.entries.forEach { lvl ->
                            FilterPill(
                                label = lvl.label,
                                selected = options.effort == lvl,
                                modifier = Modifier.weight(1f),
                                onClick = { onUpdateOptions { it.copy(effort = lvl) } },
                            )
                        }
                    }

                    // Lossless + Skip frames
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Switch(
                                checked = options.lossless,
                                onCheckedChange = { v -> onUpdateOptions { it.copy(lossless = v) } },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = ez.primaryInk,
                                    checkedTrackColor = ez.fresh,
                                ),
                            )
                            Text("Lossless", fontSize = 12.5.sp, color = ez.ink)
                        }

                        Box {
                            val skipLabel = if (options.dropEvery >= 2) "Skip 1/${options.dropEvery}" else "Skip: Off"
                            FilterPill(label = skipLabel, selected = options.dropEvery >= 2) {
                                skipMenuExpanded = true
                            }
                            DropdownMenu(
                                expanded = skipMenuExpanded,
                                onDismissRequest = { skipMenuExpanded = false },
                                containerColor = ez.surface,
                            ) {
                                listOf(0 to "Off", 2 to "Every 2nd", 3 to "Every 3rd", 4 to "Every 4th").forEach { (valInt, lbl) ->
                                    DropdownMenuItem(
                                        text = { Text(lbl, color = ez.ink, fontSize = 13.sp) },
                                        onClick = {
                                            skipMenuExpanded = false
                                            onUpdateOptions { it.copy(dropEvery = valInt) }
                                        },
                                    )
                                }
                            }
                        }
                    }

                    // Discord upload limit presets + custom target size (KB)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ez.bg)
                            .border(
                                1.dp,
                                if (options.effectiveTargetKb != null) ez.warningBorder else ez.border,
                                RoundedCornerShape(10.dp),
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Discord upload limit", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ez.inkSecondary)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            listOf(
                                DiscordTier.NONE to "Off",
                                DiscordTier.FREE to "20 MB",
                                DiscordTier.NITRO_BASIC to "50 MB",
                                DiscordTier.NITRO to "1 GB",
                            ).forEach { (tier, lbl) ->
                                FilterPill(
                                    label = lbl,
                                    selected = !showTargetKb && options.discordTier == tier,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onSelectClipDiscordTier(tier) },
                                )
                            }
                        }

                        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(ez.border))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Custom target size", fontSize = 12.5.sp, color = ez.ink)
                            Switch(
                                checked = showTargetKb,
                                onCheckedChange = { enabled ->
                                    onUpdateOptions {
                                        it.copy(
                                            targetSizeKb = if (enabled) it.targetSizeKb ?: 2048 else null,
                                            targetLabel = "",
                                        )
                                    }
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = ez.primaryInk,
                                    checkedTrackColor = ez.warning,
                                ),
                            )
                        }
                        AnimatedVisibility(visible = showTargetKb) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                OutlinedTextField(
                                    value = if ((options.targetSizeKb ?: 0) > 0) options.targetSizeKb.toString() else "",
                                    onValueChange = { txt ->
                                        val digits = txt.filter { it.isDigit() }
                                        val kb = if (digits.isEmpty()) 0 else digits.toIntOrNull()?.coerceIn(1, 1_048_576) ?: 0
                                        onUpdateOptions { it.copy(targetSizeKb = kb, targetLabel = "") }
                                    },
                                    label = { Text("Max KB", fontSize = 12.sp) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = ez.warning,
                                        unfocusedBorderColor = ez.borderStrong,
                                        focusedTextColor = ez.ink,
                                        unfocusedTextColor = ez.ink,
                                    ),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    listOf(
                                        512 to "512 KB",
                                        2048 to "2 MB",
                                        8192 to "8 MB",
                                        20480 to "20 MB",
                                    ).forEach { (presetKb, lbl) ->
                                        FilterPill(
                                            label = lbl,
                                            selected = options.targetSizeKb == presetKb,
                                            modifier = Modifier.weight(1f),
                                            onClick = { onUpdateOptions { it.copy(targetSizeKb = presetKb, targetLabel = "") } },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Collapsible More options card
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(ez.surface)
                        .border(1.dp, ez.border, RoundedCornerShape(14.dp)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onToggleMoreOptions)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("More options", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = ez.ink)
                            if (options.outputFormat == OutputFormat.GIF || options.boomerang || options.reverse) {
                                Text(
                                    buildString {
                                        if (options.outputFormat == OutputFormat.GIF) append("GIF ")
                                        if (options.boomerang) append("Boomerang ")
                                        if (options.reverse) append("Reverse")
                                    }.trim(),
                                    fontSize = 11.sp,
                                    color = ez.accent,
                                )
                            }
                        }
                        Icon(
                            if (state.moreOptionsExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = ez.muted,
                        )
                    }

                    AnimatedVisibility(visible = state.moreOptionsExpanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            // Format toggle (WebP | GIF)
                            Text("Output format", fontSize = 12.sp, color = ez.inkSecondary)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutputFormat.entries.forEach { fmt ->
                                    FilterPill(
                                        label = fmt.label,
                                        selected = options.outputFormat == fmt,
                                        modifier = Modifier.weight(1f),
                                        onClick = { onUpdateOptions { it.copy(outputFormat = fmt) } },
                                    )
                                }
                            }

                            // Boomerang & Reverse
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                MiniToggleChip(
                                    label = "Boomerang",
                                    checked = options.boomerang,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onUpdateOptions { it.copy(boomerang = !it.boomerang) } },
                                )
                                MiniToggleChip(
                                    label = "Reverse",
                                    checked = options.reverse,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onUpdateOptions { it.copy(reverse = !it.reverse) } },
                                )
                            }

                            // Speed
                            Text("Playback speed", fontSize = 12.sp, color = ez.inkSecondary)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                listOf(0.5 to "0.5×", 1.0 to "1×", 1.5 to "1.5×", 2.0 to "2×").forEach { (spd, lbl) ->
                                    FilterPill(
                                        label = lbl,
                                        selected = kotlin.math.abs(options.speed - spd) < 0.05,
                                        modifier = Modifier.weight(1f),
                                        onClick = { onUpdateOptions { it.copy(speed = spd) } },
                                    )
                                }
                            }

                            // Loop count
                            Text("Loop", fontSize = 12.sp, color = ez.inkSecondary)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                listOf(0 to "Forever", 1 to "Once", 3 to "3×").forEach { (lp, lbl) ->
                                    FilterPill(
                                        label = lbl,
                                        selected = options.loopCount == lp,
                                        modifier = Modifier.weight(1f),
                                        onClick = { onUpdateOptions { it.copy(loopCount = lp) } },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Pinned bottom Convert / Save Footer
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(ez.surface)
                .border(width = 1.dp, color = ez.border)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.convertError != null) {
                Text(
                    text = state.convertError,
                    fontSize = 12.sp,
                    color = ez.danger,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Active upload limit banner with 1-tap "No limit" bypass
            val limitActive = options.effectiveTargetKb != null
            val hasDefaultTier = state.settings.discordTier != DiscordTier.NONE
            if (!state.isConverting && (limitActive || hasDefaultTier)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (limitActive) ez.warningBg else ez.surfaceSubtle)
                        .border(
                            1.dp,
                            if (limitActive) ez.warningBorder else ez.border,
                            RoundedCornerShape(8.dp),
                        )
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (limitActive) {
                            "Limited to ${options.effectiveTargetLabel}"
                        } else {
                            "No size limit for this clip"
                        },
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (limitActive) ez.ink else ez.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(if (limitActive) ez.surface else ez.freshBg)
                            .border(
                                1.dp,
                                if (limitActive) ez.warningBorder else ez.freshBorder,
                                RoundedCornerShape(99.dp),
                            )
                            .clickable(onClick = onToggleClipLimitBypass)
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = if (limitActive) "No limit" else "Limit ${state.settings.discordTier.limitLabel}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (limitActive) ez.ink else ez.fresh,
                        )
                    }
                }
            }

            if (state.isConverting) {
                val prog = state.convertProgress
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = prog?.stage ?: "Converting…",
                            fontSize = 12.sp,
                            color = ez.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (prog != null && prog.totalFrames > 0) {
                            Text("${prog.currentFrame}/${prog.totalFrames}", fontSize = 12.sp, color = ez.muted)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(ez.dangerBg)
                                .border(1.dp, ez.dangerBorder, RoundedCornerShape(7.dp))
                                .clickable(onClick = onCancelConvert)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "Cancel",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ez.danger,
                            )
                        }
                    }
                    LinearProgressIndicator(
                        progress = { (prog?.fraction ?: 0.2f).coerceIn(0.05f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(99.dp)),
                        color = ez.fresh,
                        trackColor = ez.surfaceHover,
                    )
                }
            } else {
                // Primary Convert / Save Changes action row
                if (state.editingLibraryItem != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(ez.surfaceSubtle)
                                .border(1.dp, ez.borderStrong, RoundedCornerShape(10.dp))
                                .clickable { onConvert(true) }
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Save as Copy", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = ez.ink)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1.2f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(ez.primary)
                                .clickable { onConvert(false) }
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Save Changes", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = ez.primaryInk)
                        }
                    }
                } else {
                    val label = if (state.convertResult != null) {
                        "Re-convert to ${options.outputFormat.label}"
                    } else {
                        "Convert to ${options.outputFormat.label}"
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ez.primary)
                            .clickable { onConvert(false) }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ez.primaryInk)
                    }
                }
            }

            // Decluttered post-convert confirmation & Share / Copy strip
            val res = state.convertResult
            if (res != null && !state.isConverting) {
                val popScale = remember(state.copyReadyPulse) { Animatable(1f) }
                LaunchedEffect(state.copyReadyPulse) {
                    if (state.copyReadyPulse > 0) {
                        popScale.snapTo(0.92f)
                        popScale.animateTo(
                            1f,
                            animationSpec = spring(dampingRatio = 0.48f, stiffness = Spring.StiffnessMedium),
                        )
                    }
                }

                // Auto-saved status strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(9.dp))
                        .background(ez.successBg)
                        .border(1.dp, ez.successBorder, RoundedCornerShape(9.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp), tint = ez.success)
                        val savings = if (res.savingsPercent > 0) " (−${res.savingsPercent}%)" else ""
                        val limitNote = when {
                            options.effectiveTargetKb == null -> ""
                            !res.targetMet -> " · Over limit"
                            options.targetSizeKb == null && options.discordTier != DiscordTier.NONE -> " · Fits ${options.discordTier.limitLabel}"
                            else -> " · Fits limit"
                        }
                        val savedText = if (state.savedLibraryItem != null) {
                            "Saved · ${ConvertMath.formatFileSize(res.fileSizeBytes)}$savings$limitNote"
                        } else {
                            "${ConvertMath.formatFileSize(res.fileSizeBytes)}$savings$limitNote"
                        }
                        Text(savedText, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ez.success, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (state.savedLibraryItem != null) {
                        Text(
                            text = "View",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ez.ink,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onViewInLibrary)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                // Primary ready actions: Share | Copy | More
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1.2f)
                            .graphicsLayer { scaleX = popScale.value; scaleY = popScale.value }
                            .clip(RoundedCornerShape(9.dp))
                            .background(ez.infoBg)
                            .border(1.dp, ez.infoBorder, RoundedCornerShape(9.dp))
                            .clickable(onClick = onShareResult)
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(15.dp), tint = ez.info)
                            Text("Share", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = ez.info)
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(ez.surfaceSubtle)
                            .border(1.dp, ez.borderStrong, RoundedCornerShape(9.dp))
                            .clickable(onClick = onCopyResult)
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp), tint = ez.ink)
                            Text("Copy", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ez.ink)
                        }
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(ez.surfaceSubtle)
                            .border(1.dp, ez.border, RoundedCornerShape(9.dp))
                            .clickable(onClick = onToggleSaveExtras)
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(if (state.saveExtrasExpanded) "Less" else "Save…", fontSize = 12.5.sp, color = ez.inkSecondary)
                    }
                }

                AnimatedVisibility(visible = state.saveExtrasExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = state.outputFileName,
                            onValueChange = onOutputNameChange,
                            label = { Text("File name", fontSize = 11.5.sp) },
                            suffix = { Text(".${res.outputFormat.ext}", fontSize = 12.sp, color = ez.muted) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = ez.borderStrong,
                                unfocusedBorderColor = ez.border,
                                focusedTextColor = ez.ink,
                                unfocusedTextColor = ez.ink,
                            ),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(modifier = Modifier.weight(1f)) {
                                FilterPill(
                                    label = state.outputFolder.ifBlank { "Unsorted" },
                                    selected = false,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { folderMenuExpanded = true },
                                )
                                DropdownMenu(
                                    expanded = folderMenuExpanded,
                                    onDismissRequest = { folderMenuExpanded = false },
                                    containerColor = ez.surface,
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Unsorted", color = ez.ink) },
                                        onClick = { folderMenuExpanded = false; onOutputFolderChange("") },
                                    )
                                    state.library.folders.forEach { folder ->
                                        DropdownMenuItem(
                                            text = { Text(folder, color = ez.ink) },
                                            onClick = { folderMenuExpanded = false; onOutputFolderChange(folder) },
                                        )
                                    }
                                }
                            }
                            FilterPill(label = "To Library", selected = false, onClick = onSaveToLibrary)
                            FilterPill(label = "Gallery", selected = false, onClick = onSaveToGallery)
                        }
                    }
                }
            }
        }
    }

    if (showCustomDimDialog) {
        var widthText by remember(estW) { mutableStateOf(estW.toString()) }
        var heightText by remember(estH) { mutableStateOf(estH.toString()) }
        AlertDialog(
            onDismissRequest = { showCustomDimDialog = false },
            containerColor = ez.surface,
            title = { Text("Custom size", color = ez.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = widthText,
                        onValueChange = { widthText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Width (px)", fontSize = 12.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ez.fresh,
                            unfocusedBorderColor = ez.borderStrong,
                            focusedTextColor = ez.ink,
                            unfocusedTextColor = ez.ink,
                        ),
                    )
                    OutlinedTextField(
                        value = heightText,
                        onValueChange = { heightText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Height (px)", fontSize = 12.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ez.fresh,
                            unfocusedBorderColor = ez.borderStrong,
                            focusedTextColor = ez.ink,
                            unfocusedTextColor = ez.ink,
                        ),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val w = widthText.toIntOrNull()
                        val h = heightText.toIntOrNull()
                        if (options.keepAspect && w != null && w != estW) {
                            onSetCustomDimensions(w, null)
                        } else if (options.keepAspect && h != null && h != estH) {
                            onSetCustomDimensions(null, h)
                        } else {
                            onSetCustomDimensions(w, h)
                        }
                        showCustomDimDialog = false
                    },
                ) {
                    Text("Apply", color = ez.fresh, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCustomDimDialog = false }) { Text("Cancel", color = ez.muted) }
            },
        )
    }
}

@Composable
private fun ControlCard(
    title: String,
    trailing: String? = null,
    content: @Composable () -> Unit,
) {
    val ez = EzTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ez.surface)
            .border(1.dp, ez.border, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title.uppercase(),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp,
                color = ez.muted,
            )
            if (trailing != null) {
                Text(trailing, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ez.inkSecondary)
            }
        }
        content()
    }
}

@Composable
private fun FilterPill(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val ez = EzTheme.colors
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) ez.primary else ez.surfaceSubtle)
            .border(1.dp, if (selected) ez.primary else ez.border, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) ez.primaryInk else ez.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MiniToggleChip(
    label: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val ez = EzTheme.colors
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (checked) ez.accentBg else ez.surfaceSubtle)
            .border(1.dp, if (checked) ez.accentBorder else ez.border, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = if (checked) ez.accent else ez.inkSecondary,
        )
    }
}

@Composable
private fun SmallSegTab(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val ez = EzTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) ez.surface else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = when {
                !enabled -> ez.muted.copy(alpha = 0.45f)
                selected -> ez.ink
                else -> ez.muted
            },
        )
    }
}

@Composable
private fun IconActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean,
    activeColor: Color,
    activeBg: Color,
    activeBorder: Color,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val ez = EzTheme.colors
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (active) activeBg else ez.surfaceSubtle)
            .border(1.dp, if (active) activeBorder else ez.border, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(16.dp),
            tint = if (active) activeColor else ez.inkSecondary,
        )
    }
}

@Composable
private fun DimChip(label: String, value: String, modifier: Modifier = Modifier) {
    val ez = EzTheme.colors
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ez.bg)
            .border(1.dp, ez.border, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 11.5.sp, color = ez.muted)
        Text(value, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = ez.ink)
    }
}

@Composable
fun CheckerboardBackground(colorA: Color, colorB: Color) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val cell = 12.dp.toPx()
        val cols = (size.width / cell).toInt() + 1
        val rows = (size.height / cell).toInt() + 1
        for (r in 0..rows) {
            for (c in 0..cols) {
                drawRect(
                    color = if ((r + c) % 2 == 0) colorA else colorB,
                    topLeft = Offset(c * cell, r * cell),
                    size = Size(cell, cell),
                )
            }
        }
    }
}
