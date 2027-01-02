package com.artongx.ezwebp

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.Coil
import coil.ImageLoader
import coil.decode.ImageDecoderDecoder
import com.artongx.ezwebp.ui.AppTab
import com.artongx.ezwebp.ui.EzUiState
import com.artongx.ezwebp.ui.FirstConvertPopout
import com.artongx.ezwebp.ui.MainViewModel
import com.artongx.ezwebp.ui.components.DiscordTierDialog
import com.artongx.ezwebp.ui.components.EzWebpLogoMark
import com.artongx.ezwebp.ui.components.HoldForOledThemeButton
import com.artongx.ezwebp.ui.components.LibraryTrimSheet
import com.artongx.ezwebp.ui.components.OledEclipseOverlay
import com.artongx.ezwebp.ui.components.SettingsSheet
import com.artongx.ezwebp.ui.components.SpotlightTourOverlay
import com.artongx.ezwebp.ui.components.WhatsNewDialog
import com.artongx.ezwebp.ui.components.XLoginDialog
import com.artongx.ezwebp.ui.screens.EditorScreen
import com.artongx.ezwebp.ui.screens.LibraryScreen
import com.artongx.ezwebp.ui.theme.EzTheme
import com.artongx.ezwebp.ui.theme.EzWebpTheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Configure Coil globally with native API 28+ ImageDecoderDecoder for animated WebP & GIF
        val imageLoader = ImageLoader.Builder(this)
            .components {
                add(ImageDecoderDecoder.Factory())
            }
            .crossfade(false)
            .build()
        Coil.setImageLoader(imageLoader)

        if (savedInstanceState == null) {
            viewModel.handleIncomingIntent(intent)
        }

        setContent {
            val state by viewModel.state.collectAsState()

            val mediaPicker = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenMultipleDocuments(),
            ) { uris ->
                if (uris.isNotEmpty()) {
                    viewModel.loadFromUris(uris)
                }
            }

            val libraryImportPicker = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenMultipleDocuments(),
            ) { uris ->
                if (uris.isNotEmpty()) {
                    viewModel.importFilesToLibrary(uris)
                }
            }

            EzWebpTheme(themeMode = state.settings.theme) {
                EzWebpAppShell(
                    state = state,
                    onOpenPicker = { mediaPicker.launch(arrayOf("video/*", "image/*")) },
                    onImportToLibrary = { libraryImportPicker.launch(arrayOf("image/webp", "image/gif")) },
                    vm = viewModel,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.retryPendingInstallIfPermitted()
    }
}

@Composable
fun EzWebpAppShell(
    state: EzUiState,
    onOpenPicker: () -> Unit,
    onImportToLibrary: () -> Unit,
    vm: MainViewModel,
) {
    val ez = EzTheme.colors
    val targetBounds = remember { mutableStateMapOf<String, Rect>() }

    // Auto-dismiss transient toast
    LaunchedEffect(state.toastId) {
        if (state.toastMessage != null) {
            delay(2600)
            vm.clearToast()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ez.bg),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // Compact non-overlapping Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .background(ez.surface)
                    .border(width = 1.dp, color = ez.border)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EzWebpLogoMark(size = 26.dp)
                Text(
                    text = "EzWEBP",
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = ez.ink,
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))

                TopBarIconBtn(
                    icon = Icons.Rounded.FolderOpen,
                    description = "Open media",
                    tint = ez.fresh,
                    onClick = onOpenPicker,
                )
                TopBarIconBtn(
                    icon = Icons.AutoMirrored.Rounded.HelpOutline,
                    description = "Replay tour",
                    tint = ez.muted,
                    onClick = vm::startTour,
                )
                Box(modifier = Modifier.onGloballyPositioned { targetBounds["settings_btn"] = it.boundsInRoot() }) {
                    TopBarIconBtn(
                        icon = Icons.Rounded.Settings,
                        description = "Settings",
                        tint = ez.inkSecondary,
                        onClick = vm::openSettings,
                    )
                }
                Box(modifier = Modifier.onGloballyPositioned { targetBounds["theme_btn"] = it.boundsInRoot() }) {
                    HoldForOledThemeButton(
                        themeMode = state.settings.theme,
                        onQuickToggle = vm::quickToggleTheme,
                        onTriggerOled = vm::triggerOledEclipse,
                    )
                }
            }

            // Compact in-app Update Available banner
            val update = state.updateInfo
            AnimatedVisibility(visible = update?.updateAvailable == true && !state.updateBannerDismissed) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ez.successBg)
                        .border(width = 1.dp, color = ez.successBorder)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Download,
                            contentDescription = null,
                            tint = ez.success,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (state.updateDownloading) {
                                "Downloading v${update?.latestVersion}… ${(state.updateDownloadProgress * 100).toInt()}%"
                            } else {
                                "Update v${update?.latestVersion} available"
                            },
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ez.success,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (state.updateDownloading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = ez.success,
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(ez.success)
                                    .clickable(onClick = vm::downloadAndInstallUpdate)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    "Update now",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF0A0A0C),
                                )
                            }
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "Dismiss update",
                                tint = ez.muted,
                                modifier = Modifier
                                    .size(20.dp)
                                    .clickable(onClick = vm::dismissUpdateBanner),
                            )
                        }
                    }
                    if (state.updateDownloading) {
                        LinearProgressIndicator(
                            progress = { state.updateDownloadProgress.coerceIn(0.02f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(99.dp)),
                            color = ez.success,
                            trackColor = ez.surfaceHover,
                        )
                    }
                }
            }

            // Main Screen Content
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (state.activeTab) {
                    AppTab.EDITOR -> EditorScreen(
                        state = state,
                        onRegisterBounds = { key, rect -> targetBounds[key] = rect },
                        onUrlChange = vm::setUrlInput,
                        onFetch = { vm.fetchUrl() },
                        onCancelFetch = vm::cancelFetch,
                        onSignInXFromError = { vm.openXLogin(retryCurrentUrl = true) },
                        onOpenDevicePicker = onOpenPicker,
                        onResetEditor = vm::resetEditor,
                        onSetPreviewPane = vm::setPreviewPane,
                        onToggleCrop = vm::toggleCropMode,
                        onCropChange = vm::setCropRect,
                        onSelectCropAspect = vm::setCropAspect,
                        onResetCrop = vm::resetCrop,
                        onToggleCheckerboard = vm::toggleCheckerboard,
                        onUpdateOptions = vm::updateOptions,
                        onSelectClipDiscordTier = vm::setClipDiscordTier,
                        onToggleClipLimitBypass = vm::toggleClipLimitBypass,
                        onApplyPreset = vm::applyPreset,
                        onSetScalePercent = vm::setScalePercent,
                        onSetWidthPreset = vm::setWidthPreset,
                        onSetCustomDimensions = vm::setCustomDimensions,
                        onScrubVideo = vm::scrubVideoPreview,
                        onTrimRangeChange = vm::setTrimRange,
                        onTogglePreviewPlay = vm::togglePreviewPlayback,
                        onSetTrimStartAtPlayhead = vm::setTrimStartAtPlayhead,
                        onSetTrimEndAtPlayhead = vm::setTrimEndAtPlayhead,
                        onResetTrim = vm::resetTrim,
                        onToggleMoreOptions = vm::toggleMoreOptions,
                        onToggleSaveExtras = vm::toggleSaveExtras,
                        onOutputNameChange = vm::setOutputFileName,
                        onOutputFolderChange = vm::setOutputFolder,
                        onConvert = vm::convert,
                        onCancelConvert = vm::cancelConvert,
                        onShareResult = vm::shareResult,
                        onCopyResult = vm::copyResult,
                        onSaveToLibrary = vm::saveResultToLibrary,
                        onAddSourceToLibrary = vm::addOriginalWebpToLibrary,
                        onSaveToGallery = vm::saveResultToGallery,
                        onSaveOriginal = vm::saveOriginalSource,
                        onViewInLibrary = { vm.setTab(AppTab.LIBRARY) },
                    )
                    AppTab.LIBRARY -> LibraryScreen(
                        state = state,
                        onFilterChange = vm::setLibraryFilter,
                        onSearchChange = vm::setLibrarySearch,
                        onSortChange = vm::setLibrarySort,
                        onToggleSelectMode = vm::toggleSelectMode,
                        onToggleSelectItem = vm::toggleSelectItem,
                        onSelectAll = vm::selectAllVisible,
                        onMoveSelected = vm::moveSelectedItems,
                        onDeleteSelected = vm::deleteSelectedItems,
                        onCreateFolder = { vm.createFolder(it) },
                        onRenameFolder = vm::renameFolder,
                        onDeleteFolder = vm::deleteFolder,
                        onMoveItem = vm::moveSingleItem,
                        onToggleFavorite = vm::toggleFavorite,
                        onRenameItem = vm::renameLibraryItem,
                        onDeleteItem = vm::deleteLibraryItem,
                        onEditItem = vm::openLibraryItemInEditor,
                        onTrimItem = vm::openTrimSheet,
                        onShareItem = vm::shareLibraryItem,
                        onCopyItem = vm::copyLibraryItem,
                        onSaveToGallery = vm::saveLibraryItemToGallery,
                        onOpenLightbox = vm::openLightbox,
                        onCloseLightbox = vm::closeLightbox,
                        onImportFiles = onImportToLibrary,
                    )
                }
            }

            // Bottom Navigation Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp)
                    .background(ez.surface)
                    .border(width = 1.dp, color = ez.border)
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BottomNavButton(
                    label = "Editor",
                    icon = Icons.Rounded.Movie,
                    selected = state.activeTab == AppTab.EDITOR,
                    badge = null,
                    modifier = Modifier.weight(1f),
                    onClick = { vm.setTab(AppTab.EDITOR) },
                )
                BottomNavButton(
                    label = "Library",
                    icon = Icons.Rounded.Collections,
                    selected = state.activeTab == AppTab.LIBRARY,
                    badge = state.library.items.size.takeIf { it > 0 }?.toString(),
                    modifier = Modifier
                        .weight(1f)
                        .onGloballyPositioned { targetBounds["nav_library"] = it.boundsInRoot() },
                    onClick = { vm.setTab(AppTab.LIBRARY) },
                )
            }
        }

        // Subtle non-blocking first-convert popout card
        AnimatedVisibility(
            visible = state.activePopout != null,
            enter = slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it / 2 }) + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 70.dp, start = 14.dp, end = 14.dp),
        ) {
            val popout = state.activePopout
            if (popout != null) {
                val isAutoSave = popout == FirstConvertPopout.AUTO_SAVED_LIBRARY
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(ez.surface)
                        .border(1.dp, ez.freshBorder, RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(ez.fresh),
                        )
                        Text(
                            text = if (isAutoSave) "Auto-saved to Library" else "Auto-copy converted WebPs?",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ez.ink,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Dismiss",
                            tint = ez.muted,
                            modifier = Modifier
                                .size(20.dp)
                                .clickable(onClick = vm::dismissActivePopout),
                        )
                    }
                    Text(
                        text = if (isAutoSave) {
                            "Converted WebPs save to your Library automatically. Keep it on?"
                        } else {
                            "Automatically copy each WebP to your clipboard right after converting?"
                        },
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = ez.inkSecondary,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(ez.primary)
                                .clickable {
                                    if (isAutoSave) vm.onPopoutKeepAutoSave() else vm.onPopoutEnableAutoCopy()
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = if (isAutoSave) "Keep on" else "Yes, turn on",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ez.primaryInk,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(ez.surfaceSubtle)
                                .border(1.dp, ez.border, RoundedCornerShape(8.dp))
                                .clickable {
                                    if (isAutoSave) vm.onPopoutDisableAutoSave() else vm.onPopoutDeclineAutoCopy()
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = if (isAutoSave) "Turn off" else "No thanks",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = ez.inkSecondary,
                            )
                        }
                    }
                }
            }
        }

        // Transient Toast Pill (clamped neatly above bottom nav / popout)
        AnimatedVisibility(
            visible = state.toastMessage != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = if (state.activePopout != null) 202.dp else 72.dp, start = 24.dp, end = 24.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(ez.ink)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Text(
                    text = state.toastMessage.orEmpty(),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = ez.primaryInk,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Multi-clip X / Twitter picker dialog
        state.multiClipPicker?.let { picker ->
            AlertDialog(
                onDismissRequest = vm::dismissClipPicker,
                containerColor = ez.surface,
                title = { Text("Choose a clip", color = ez.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        picker.clips.forEachIndexed { idx, clip ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(ez.surfaceSubtle)
                                    .border(1.dp, ez.border, RoundedCornerShape(10.dp))
                                    .clickable { vm.pickClip(clip) }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                            ) {
                                Text(
                                    text = "Clip ${idx + 1}${if (clip.isGif) " (GIF)" else " (Video)"}",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = ez.ink,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = vm::dismissClipPicker) { Text("Cancel", color = ez.muted) }
                },
            )
        }

        // Settings Sheet
        if (state.showSettings) {
            SettingsSheet(
                settings = state.settings,
                folders = state.library.folders,
                xSignedIn = state.xSignedIn,
                updateChecking = state.updateChecking,
                updateInfo = state.updateInfo,
                updateError = state.updateError,
                updateDownloading = state.updateDownloading,
                updateDownloadProgress = state.updateDownloadProgress,
                onDismiss = vm::closeSettings,
                onSelectTheme = vm::setThemeMode,
                onSelectDiscordTier = vm::setDefaultDiscordTier,
                onSignInX = { vm.openXLogin(retryCurrentUrl = false) },
                onSignOutX = vm::signOutX,
                onUpdateSettings = vm::updateSettings,
                onCheckUpdates = { vm.checkForUpdates(silentIfCurrent = false) },
                onInstallUpdate = vm::downloadAndInstallUpdate,
                onStartTour = vm::startTour,
                onOpenWhatsNew = vm::openWhatsNew,
            )
        }

        // Library Frame Trim Sheet
        state.trimSheet?.let { ts ->
            LibraryTrimSheet(
                state = ts,
                onRangeChange = vm::updateTrimSheetRange,
                onSave = vm::applyTrimSheet,
                onDismiss = vm::closeTrimSheet,
            )
        }

        // Startup Discord Upload Limit picker (shown before tour / What's New)
        if (state.showDiscordTierPrompt) {
            DiscordTierDialog(
                onConfirm = vm::selectStartupDiscordTier,
            )
        }

        // What's New dialog
        state.whatsNewSection?.let { section ->
            WhatsNewDialog(section = section, onDismiss = vm::dismissWhatsNew)
        }

        // Interactive Spotlight Tour Overlay
        state.tourStep?.let { step ->
            SpotlightTourOverlay(
                stepIndex = step,
                targetBounds = targetBounds,
                onNext = vm::advanceTour,
                onSkip = vm::dismissTour,
            )
        }

        // Expanding Pure Black OLED Eclipse animation overlay
        OledEclipseOverlay(
            event = state.eclipseEvent,
            onFinished = vm::clearEclipseEvent,
        )

        // Optional in-app X / Twitter sign-in dialog
        if (state.showXLoginDialog) {
            XLoginDialog(
                onSignedIn = vm::onXSignedIn,
                onDismiss = vm::closeXLogin,
            )
        }
    }
}

@Composable
private fun TopBarIconBtn(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit,
) {
    val ez = EzTheme.colors
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(ez.surfaceSubtle)
            .border(1.dp, ez.border, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun BottomNavButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    badge: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val ez = EzTheme.colors
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) ez.surfaceSubtle else Color.Transparent)
            .border(
                width = 1.dp,
                color = if (selected) ez.borderStrong else Color.Transparent,
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = if (selected) ez.ink else ez.muted,
            )
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) ez.ink else ez.muted,
            )
            if (badge != null) {
                Spacer(Modifier.width(1.dp))
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (selected) ez.freshBg else ez.surfaceHover)
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = badge,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) ez.fresh else ez.muted,
                    )
                }
            }
        }
    }
}
