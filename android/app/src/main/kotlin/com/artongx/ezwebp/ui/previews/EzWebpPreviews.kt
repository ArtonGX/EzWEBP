package com.artongx.ezwebp.ui.previews

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.artongx.ezwebp.data.AppSettings
import com.artongx.ezwebp.data.LibraryItem
import com.artongx.ezwebp.data.LibrarySnapshot
import com.artongx.ezwebp.data.ThemeMode
import com.artongx.ezwebp.ui.EzUiState
import com.artongx.ezwebp.ui.screens.EditorScreen
import com.artongx.ezwebp.ui.screens.LibraryScreen
import com.artongx.ezwebp.ui.theme.EzTheme
import com.artongx.ezwebp.ui.theme.EzWebpTheme

@Preview(name = "Editor Landing · Dark", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
fun EditorLandingDarkPreview() {
    EzWebpTheme(ThemeMode.DARK) {
        Box(modifier = Modifier.fillMaxSize().background(EzTheme.colors.bg)) {
            EditorScreen(
                state = EzUiState(),
                onRegisterBounds = { _, _ -> },
                onUrlChange = {},
                onFetch = {},
                onCancelFetch = {},
                onSignInXFromError = {},
                onOpenDevicePicker = {},
                onResetEditor = {},
                onSetPreviewPane = {},
                onToggleCrop = {},
                onCropChange = {},
                onSelectCropAspect = {},
                onResetCrop = {},
                onToggleCheckerboard = {},
                onUpdateOptions = {},
                onSelectClipDiscordTier = {},
                onToggleClipLimitBypass = {},
                onApplyPreset = {},
                onSetScalePercent = {},
                onSetWidthPreset = {},
                onSetCustomDimensions = { _, _ -> },
                onScrubVideo = { _, _ -> },
                onTrimRangeChange = { _, _, _, _ -> },
                onTogglePreviewPlay = {},
                onSetTrimStartAtPlayhead = {},
                onSetTrimEndAtPlayhead = {},
                onResetTrim = {},
                onToggleMoreOptions = {},
                onToggleSaveExtras = {},
                onOutputNameChange = {},
                onOutputFolderChange = {},
                onConvert = {},
                onCancelConvert = {},
                onShareResult = {},
                onCopyResult = {},
                onSaveToLibrary = {},
                onAddSourceToLibrary = {},
                onSaveToGallery = {},
                onSaveOriginal = {},
                onViewInLibrary = {},
            )
        }
    }
}

@Preview(name = "Editor Landing · Pure Black OLED", widthDp = 360, heightDp = 760, showBackground = true)
@Composable
fun EditorLandingOledNarrowPreview() {
    EzWebpTheme(ThemeMode.OLED) {
        Box(modifier = Modifier.fillMaxSize().background(EzTheme.colors.bg)) {
            EditorScreen(
                state = EzUiState(settings = AppSettings(theme = ThemeMode.OLED)),
                onRegisterBounds = { _, _ -> },
                onUrlChange = {},
                onFetch = {},
                onCancelFetch = {},
                onSignInXFromError = {},
                onOpenDevicePicker = {},
                onResetEditor = {},
                onSetPreviewPane = {},
                onToggleCrop = {},
                onCropChange = {},
                onSelectCropAspect = {},
                onResetCrop = {},
                onToggleCheckerboard = {},
                onUpdateOptions = {},
                onSelectClipDiscordTier = {},
                onToggleClipLimitBypass = {},
                onApplyPreset = {},
                onSetScalePercent = {},
                onSetWidthPreset = {},
                onSetCustomDimensions = { _, _ -> },
                onScrubVideo = { _, _ -> },
                onTrimRangeChange = { _, _, _, _ -> },
                onTogglePreviewPlay = {},
                onSetTrimStartAtPlayhead = {},
                onSetTrimEndAtPlayhead = {},
                onResetTrim = {},
                onToggleMoreOptions = {},
                onToggleSaveExtras = {},
                onOutputNameChange = {},
                onOutputFolderChange = {},
                onConvert = {},
                onCancelConvert = {},
                onShareResult = {},
                onCopyResult = {},
                onSaveToLibrary = {},
                onAddSourceToLibrary = {},
                onSaveToGallery = {},
                onSaveOriginal = {},
                onViewInLibrary = {},
            )
        }
    }
}

@Preview(name = "Library · Dark Select Mode", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
fun LibrarySelectModePreview() {
    val items = listOf(
        LibraryItem("reaction.webp", "reaction.webp", "reaction", "", "webp", "", 420_000, 100L, 480, 360, true, true),
        LibraryItem("memes/cat.gif", "cat.gif", "cat", "memes", "gif", "", 1_240_000, 90L, 320, 320, false, true),
    )
    EzWebpTheme(ThemeMode.DARK) {
        Box(modifier = Modifier.fillMaxSize().background(EzTheme.colors.bg)) {
            LibraryScreen(
                state = EzUiState(
                    library = LibrarySnapshot(items, listOf("memes", "reactions"), favoritesCount = 1, unsortedCount = 1),
                    selectMode = true,
                    selectedRelPaths = setOf("reaction.webp"),
                ),
                onFilterChange = {},
                onSearchChange = {},
                onSortChange = {},
                onToggleSelectMode = {},
                onToggleSelectItem = {},
                onSelectAll = {},
                onMoveSelected = {},
                onDeleteSelected = {},
                onCreateFolder = {},
                onRenameFolder = { _, _ -> },
                onDeleteFolder = {},
                onMoveItem = { _, _ -> },
                onToggleFavorite = {},
                onRenameItem = { _, _ -> },
                onDeleteItem = {},
                onEditItem = {},
                onTrimItem = {},
                onShareItem = {},
                onCopyItem = {},
                onSaveToGallery = {},
                onOpenLightbox = {},
                onCloseLightbox = {},
                onImportFiles = {},
            )
        }
    }
}
