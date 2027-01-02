package com.artongx.ezwebp.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.artongx.ezwebp.core.ConvertMath
import com.artongx.ezwebp.data.LibraryItem
import com.artongx.ezwebp.ui.EzUiState
import com.artongx.ezwebp.ui.LibraryFilter
import com.artongx.ezwebp.ui.LibrarySort
import com.artongx.ezwebp.ui.theme.EzTheme
import java.io.File

@Composable
fun LibraryScreen(
    state: EzUiState,
    onFilterChange: (LibraryFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onSortChange: (LibrarySort) -> Unit,
    onToggleSelectMode: () -> Unit,
    onToggleSelectItem: (String) -> Unit,
    onSelectAll: (List<String>) -> Unit,
    onMoveSelected: (String) -> Unit,
    onDeleteSelected: () -> Unit,
    onCreateFolder: (String) -> Unit,
    onRenameFolder: (String, String) -> Unit,
    onDeleteFolder: (String) -> Unit,
    onMoveItem: (LibraryItem, String) -> Unit,
    onToggleFavorite: (LibraryItem) -> Unit,
    onRenameItem: (LibraryItem, String) -> Unit,
    onDeleteItem: (LibraryItem) -> Unit,
    onEditItem: (LibraryItem) -> Unit,
    onTrimItem: (LibraryItem) -> Unit,
    onShareItem: (LibraryItem) -> Unit,
    onCopyItem: (LibraryItem) -> Unit,
    onSaveToGallery: (LibraryItem) -> Unit,
    onOpenLightbox: (LibraryItem) -> Unit,
    onCloseLightbox: () -> Unit,
    onImportFiles: () -> Unit,
) {
    val ez = EzTheme.colors
    var sortExpanded by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showMoveDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<LibraryItem?>(null) }
    var moveSingleTarget by remember { mutableStateOf<LibraryItem?>(null) }
    var manageFolderTarget by remember { mutableStateOf<String?>(null) }
    var confirmBulkDelete by remember { mutableStateOf(false) }

    val visibleItems = remember(state.library.items, state.libraryFilter, state.librarySearch, state.librarySort) {
        val filtered = state.library.items.filter { item ->
            val matchFilter = when (val f = state.libraryFilter) {
                LibraryFilter.All -> true
                LibraryFilter.Favorites -> item.isFavorite
                LibraryFilter.Unsorted -> item.folder.isEmpty()
                is LibraryFilter.Folder -> item.folder == f.name
            }
            val q = state.librarySearch.trim()
            val matchSearch = q.isEmpty() || item.name.contains(q, ignoreCase = true) || item.folder.contains(q, ignoreCase = true)
            matchFilter && matchSearch
        }
        when (state.librarySort) {
            LibrarySort.NEWEST -> filtered.sortedByDescending { it.modifiedMs }
            LibrarySort.NAME -> filtered.sortedBy { it.name.lowercase() }
            LibrarySort.SIZE -> filtered.sortedByDescending { it.sizeBytes }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Search + Sort + Select toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = state.librarySearch,
                onValueChange = onSearchChange,
                placeholder = { Text("Search Library…", fontSize = 13.sp, color = ez.muted) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = ez.muted, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (state.librarySearch.isNotEmpty()) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Clear",
                            tint = ez.muted,
                            modifier = Modifier
                                .clickable { onSearchChange("") }
                                .padding(4.dp)
                                .size(16.dp),
                        )
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ez.borderStrong,
                    unfocusedBorderColor = ez.border,
                    focusedContainerColor = ez.surface,
                    unfocusedContainerColor = ez.surface,
                    focusedTextColor = ez.ink,
                    unfocusedTextColor = ez.ink,
                ),
                modifier = Modifier.weight(1f),
            )

            Box {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(ez.surface)
                        .border(1.dp, ez.border, RoundedCornerShape(10.dp))
                        .clickable { sortExpanded = true }
                        .padding(horizontal = 10.dp, vertical = 12.dp),
                ) {
                    Text(state.librarySort.label, fontSize = 12.sp, color = ez.inkSecondary)
                }
                DropdownMenu(
                    expanded = sortExpanded,
                    onDismissRequest = { sortExpanded = false },
                    containerColor = ez.surface,
                ) {
                    LibrarySort.entries.forEach { sort ->
                        DropdownMenuItem(
                            text = { Text(sort.label, color = ez.ink) },
                            onClick = { sortExpanded = false; onSortChange(sort) },
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(ez.freshBg)
                    .border(1.dp, ez.freshBorder, RoundedCornerShape(10.dp))
                    .clickable(onClick = onImportFiles),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.LibraryAdd,
                    contentDescription = "Add WebP or GIF to Library",
                    tint = ez.fresh,
                    modifier = Modifier.size(20.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (state.selectMode) ez.infoBg else ez.surface)
                    .border(1.dp, if (state.selectMode) ez.infoBorder else ez.border, RoundedCornerShape(10.dp))
                    .clickable {
                        confirmBulkDelete = false
                        onToggleSelectMode()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Checklist,
                    contentDescription = "Select multiple",
                    tint = if (state.selectMode) ez.info else ez.inkSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        // Folder & Favorites horizontal rail
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                FolderRailChip(
                    label = "All (${state.library.items.size})",
                    selected = state.libraryFilter == LibraryFilter.All,
                    onClick = { onFilterChange(LibraryFilter.All) },
                )
            }
            item {
                FolderRailChip(
                    label = "Favorites (${state.library.favoritesCount})",
                    selected = state.libraryFilter == LibraryFilter.Favorites,
                    leadingStar = true,
                    onClick = { onFilterChange(LibraryFilter.Favorites) },
                )
            }
            item {
                FolderRailChip(
                    label = "Unsorted (${state.library.unsortedCount})",
                    selected = state.libraryFilter == LibraryFilter.Unsorted,
                    onClick = { onFilterChange(LibraryFilter.Unsorted) },
                )
            }
            items(state.library.folders) { folder ->
                FolderRailChip(
                    label = folder,
                    selected = state.libraryFilter == LibraryFilter.Folder(folder),
                    onClick = { onFilterChange(LibraryFilter.Folder(folder)) },
                    onLongClick = { manageFolderTarget = folder },
                )
            }
            item {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(ez.freshBg)
                        .border(1.dp, ez.freshBorder, RoundedCornerShape(9.dp))
                        .clickable { showNewFolderDialog = true }
                        .padding(horizontal = 11.dp, vertical = 7.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(14.dp), tint = ez.fresh)
                        Text("New", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ez.fresh)
                    }
                }
            }
        }

        // Multi-select bulk action bar
        AnimatedVisibility(visible = state.selectMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(ez.surface)
                    .border(1.dp, ez.borderStrong, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "${state.selectedRelPaths.size} selected",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ez.ink,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "All",
                    fontSize = 12.sp,
                    color = ez.info,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSelectAll(visibleItems.map { it.relativePath }) }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(ez.surfaceSubtle)
                        .border(1.dp, ez.border, RoundedCornerShape(7.dp))
                        .clickable(enabled = state.selectedRelPaths.isNotEmpty()) { showMoveDialog = true }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.DriveFileMove, contentDescription = null, modifier = Modifier.size(14.dp), tint = ez.ink)
                        Text("Move", fontSize = 12.sp, color = ez.ink)
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (confirmBulkDelete) ez.danger else ez.dangerBg)
                        .border(1.dp, ez.dangerBorder, RoundedCornerShape(7.dp))
                        .clickable(enabled = state.selectedRelPaths.isNotEmpty()) {
                            if (confirmBulkDelete) {
                                confirmBulkDelete = false
                                onDeleteSelected()
                            } else {
                                confirmBulkDelete = true
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = if (confirmBulkDelete) "Confirm?" else "Delete",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (confirmBulkDelete) Color.White else ez.danger,
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        if (visibleItems.isEmpty()) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(28.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = when (state.libraryFilter) {
                            LibraryFilter.Favorites -> "No favorites yet"
                            else -> "Nothing here yet"
                        },
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ez.ink,
                    )
                    Text(
                        text = when (state.libraryFilter) {
                            LibraryFilter.Favorites -> "Tap the star on any item to pin it here."
                            else -> "Convert a video or GIF to save it to your Library."
                        },
                        fontSize = 13.sp,
                        color = ez.muted,
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(visibleItems, key = { it.relativePath }) { item ->
                    LibraryCard(
                        item = item,
                        autoPlay = state.settings.autoPlayLibrary,
                        selectMode = state.selectMode,
                        selected = item.relativePath in state.selectedRelPaths,
                        onCardClick = {
                            if (state.selectMode) onToggleSelectItem(item.relativePath)
                            else onOpenLightbox(item)
                        },
                        onToggleFavorite = { onToggleFavorite(item) },
                        onShare = { onShareItem(item) },
                        onCopy = { onCopyItem(item) },
                        onEdit = { onEditItem(item) },
                        onTrim = { onTrimItem(item) },
                        onRename = { renameTarget = item },
                        onMoveToFolder = { moveSingleTarget = item },
                        onSaveToGallery = { onSaveToGallery(item) },
                        onDelete = { onDeleteItem(item) },
                    )
                }
            }
        }
    }

    // New folder dialog
    if (showNewFolderDialog) {
        FolderNameDialog(
            title = "New folder",
            confirmLabel = "Create",
            onDismiss = { showNewFolderDialog = false },
            onConfirm = { name ->
                showNewFolderDialog = false
                onCreateFolder(name)
            },
        )
    }

    // Bulk move dialog (with inline new folder creation)
    if (showMoveDialog) {
        MoveItemsDialog(
            folders = state.library.folders,
            count = state.selectedRelPaths.size,
            onDismiss = { showMoveDialog = false },
            onMoveTo = { folder ->
                showMoveDialog = false
                onMoveSelected(folder)
            },
            onCreateAndMove = { newName ->
                showMoveDialog = false
                onCreateFolder(newName)
                onMoveSelected(newName)
            },
        )
    }

    // Single-item move dialog
    moveSingleTarget?.let { target ->
        MoveItemsDialog(
            folders = state.library.folders,
            count = 1,
            onDismiss = { moveSingleTarget = null },
            onMoveTo = { folder ->
                moveSingleTarget = null
                onMoveItem(target, folder)
            },
            onCreateAndMove = { newName ->
                moveSingleTarget = null
                onCreateFolder(newName)
                onMoveItem(target, newName)
            },
        )
    }

    // Manage folder dialog (long-press custom folder chip)
    manageFolderTarget?.let { folder ->
        ManageFolderDialog(
            folderName = folder,
            onDismiss = { manageFolderTarget = null },
            onRename = { newName ->
                manageFolderTarget = null
                onRenameFolder(folder, newName)
            },
            onDelete = {
                manageFolderTarget = null
                onDeleteFolder(folder)
            },
        )
    }

    // Rename dialog
    renameTarget?.let { target ->
        RenameItemDialog(
            initialName = target.stem,
            extension = target.extension,
            onDismiss = { renameTarget = null },
            onConfirm = { newStem ->
                renameTarget = null
                onRenameItem(target, newStem)
            },
        )
    }

    // Fullscreen Lightbox Preview Dialog
    state.lightboxItem?.let { item ->
        Dialog(onDismissRequest = onCloseLightbox) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(ez.surface)
                    .border(1.dp, ez.borderStrong, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ez.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${item.width}×${item.height} · ${ConvertMath.formatFileSize(item.sizeBytes)}",
                            fontSize = 11.5.sp,
                            color = ez.muted,
                        )
                    }
                    IconButton(onClick = onCloseLightbox) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close", tint = ez.muted)
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(ez.bg),
                    contentAlignment = Alignment.Center,
                ) {
                    AsyncImage(
                        model = File(item.absolutePath),
                        contentDescription = item.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(6.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ActionBtn("Share", ez.info, ez.infoBg, ez.infoBorder, Modifier.weight(1f)) { onShareItem(item) }
                    ActionBtn("Copy", ez.ink, ez.surfaceSubtle, ez.borderStrong, Modifier.weight(1f)) { onCopyItem(item) }
                    ActionBtn("Edit", ez.fresh, ez.freshBg, ez.freshBorder, Modifier.weight(1f)) { onEditItem(item) }
                }
            }
        }
    }
}

@Composable
private fun LibraryCard(
    item: LibraryItem,
    autoPlay: Boolean,
    selectMode: Boolean,
    selected: Boolean,
    onCardClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onTrim: () -> Unit,
    onRename: () -> Unit,
    onMoveToFolder: () -> Unit,
    onSaveToGallery: () -> Unit,
    onDelete: () -> Unit,
) {
    val ez = EzTheme.colors
    val context = LocalContext.current
    var menuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ez.surface)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) ez.info else ez.border,
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onCardClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1.1f)
                .background(ez.bg),
        ) {
            val req = remember(item.absolutePath, item.modifiedMs, autoPlay) {
                ImageRequest.Builder(context)
                    .data(File(item.absolutePath))
                    .crossfade(false)
                    .apply { if (!autoPlay) setParameter("coil#repeat_count", 0) }
                    .build()
            }
            AsyncImage(
                model = req,
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )

            // Format badge
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color.Black.copy(alpha = 0.68f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(item.extension.uppercase(), fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }

            // Star or Select checkbox
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.56f))
                    .clickable {
                        if (selectMode) onCardClick() else onToggleFavorite()
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (selectMode) {
                    Icon(
                        if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = "Select",
                        modifier = Modifier.size(18.dp),
                        tint = if (selected) ez.info else Color.White,
                    )
                } else {
                    Icon(
                        if (item.isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        contentDescription = "Favorite",
                        modifier = Modifier.size(16.dp),
                        tint = if (item.isFavorite) ez.warning else Color.White,
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 9.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = item.stem,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = ez.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    if (item.width > 0 && item.height > 0) append("${item.width}×${item.height} · ")
                    append(ConvertMath.formatFileSize(item.sizeBytes))
                },
                fontSize = 10.5.sp,
                color = ez.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            // Compact non-overlapping icon action bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 3.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SmallCardIcon(Icons.Rounded.Share, "Share", ez.info, onShare)
                SmallCardIcon(Icons.Rounded.ContentCopy, "Copy", ez.inkSecondary, onCopy)
                SmallCardIcon(Icons.Rounded.Edit, "Open in Editor", ez.fresh, onEdit)
                if (item.isAnimated) {
                    SmallCardIcon(Icons.Rounded.ContentCut, "Trim", ez.fresh, onTrim)
                }
                Box {
                    SmallCardIcon(Icons.Rounded.MoreVert, "More", ez.muted) { menuExpanded = true }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = ez.surface,
                    ) {
                        DropdownMenuItem(
                            text = { Text("Rename", color = ez.ink) },
                            onClick = { menuExpanded = false; onRename() },
                        )
                        DropdownMenuItem(
                            text = { Text("Move to folder…", color = ez.ink) },
                            onClick = { menuExpanded = false; onMoveToFolder() },
                        )
                        DropdownMenuItem(
                            text = { Text("Save to Gallery", color = ez.ink) },
                            onClick = { menuExpanded = false; onSaveToGallery() },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete", color = ez.danger) },
                            leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, tint = ez.danger, modifier = Modifier.size(18.dp)) },
                            onClick = { menuExpanded = false; onDelete() },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallCardIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(RoundedCornerShape(7.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(15.dp), tint = tint)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderRailChip(
    label: String,
    selected: Boolean,
    leadingStar: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val ez = EzTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(
                when {
                    selected && leadingStar -> ez.warningBg
                    selected -> ez.primary
                    else -> ez.surface
                },
            )
            .border(
                1.dp,
                when {
                    selected && leadingStar -> ez.warningBorder
                    selected -> ez.primary
                    else -> ez.border
                },
                RoundedCornerShape(9.dp),
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (leadingStar) {
                Icon(
                    Icons.Rounded.Star,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = ez.warning,
                )
            }
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = when {
                    selected && leadingStar -> ez.warning
                    selected -> ez.primaryInk
                    else -> ez.inkSecondary
                },
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ActionBtn(
    label: String,
    color: Color,
    bg: Color,
    border: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}

@Composable
private fun ManageFolderDialog(
    folderName: String,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val ez = EzTheme.colors
    var name by remember { mutableStateOf(folderName) }
    var confirmDelete by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ez.surface,
        title = { Text("Manage \"$folderName\"", color = ez.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Folder name", fontSize = 12.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ez.fresh,
                        unfocusedBorderColor = ez.borderStrong,
                        focusedTextColor = ez.ink,
                        unfocusedTextColor = ez.ink,
                    ),
                )
                Text(
                    text = if (confirmDelete) {
                        "Tap Confirm Delete to remove this folder (clips stay in Unsorted)."
                    } else {
                        "Deleting a folder moves its clips safely into Unsorted."
                    },
                    fontSize = 11.5.sp,
                    color = if (confirmDelete) ez.danger else ez.muted,
                )
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = {
                        if (confirmDelete) onDelete() else confirmDelete = true
                    },
                ) {
                    Text(if (confirmDelete) "Confirm Delete" else "Delete", color = ez.danger)
                }
                TextButton(
                    enabled = name.isNotBlank() && name.trim() != folderName,
                    onClick = { onRename(name.trim()) },
                ) {
                    Text("Rename", color = ez.fresh, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = ez.muted) }
        },
    )
}

@Composable
private fun FolderNameDialog(
    title: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val ez = EzTheme.colors
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ez.surface,
        title = { Text(title, color = ez.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = { Text("Folder name", color = ez.muted) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ez.fresh,
                    unfocusedBorderColor = ez.borderStrong,
                    focusedTextColor = ez.ink,
                    unfocusedTextColor = ez.ink,
                ),
            )
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onConfirm(name.trim()) }) {
                Text(confirmLabel, color = ez.fresh, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = ez.muted)
            }
        },
    )
}

@Composable
private fun RenameItemDialog(
    initialName: String,
    extension: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val ez = EzTheme.colors
    var name by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ez.surface,
        title = { Text("Rename", color = ez.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                suffix = { Text(".$extension", color = ez.muted) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ez.fresh,
                    unfocusedBorderColor = ez.borderStrong,
                    focusedTextColor = ez.ink,
                    unfocusedTextColor = ez.ink,
                ),
            )
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onConfirm(name.trim()) }) {
                Text("Save", color = ez.fresh, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = ez.muted)
            }
        },
    )
}

@Composable
private fun MoveItemsDialog(
    folders: List<String>,
    count: Int,
    onDismiss: () -> Unit,
    onMoveTo: (String) -> Unit,
    onCreateAndMove: (String) -> Unit,
) {
    val ez = EzTheme.colors
    var newFolder by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ez.surface,
        title = { Text("Move $count item${if (count == 1) "" else "s"}", color = ez.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(9.dp))
                        .background(ez.surfaceSubtle)
                        .border(1.dp, ez.border, RoundedCornerShape(9.dp))
                        .clickable { onMoveTo("") }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text("Unsorted", fontSize = 13.5.sp, color = ez.ink)
                }
                folders.forEach { folder ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(9.dp))
                            .background(ez.surfaceSubtle)
                            .border(1.dp, ez.border, RoundedCornerShape(9.dp))
                            .clickable { onMoveTo(folder) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(folder, fontSize = 13.5.sp, color = ez.ink)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newFolder,
                        onValueChange = { newFolder = it },
                        placeholder = { Text("New folder…", fontSize = 12.5.sp, color = ez.muted) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ez.fresh,
                            unfocusedBorderColor = ez.borderStrong,
                            focusedTextColor = ez.ink,
                            unfocusedTextColor = ez.ink,
                        ),
                    )
                    TextButton(enabled = newFolder.isNotBlank(), onClick = { onCreateAndMove(newFolder.trim()) }) {
                        Text("Create", color = ez.fresh, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = ez.muted) }
        },
    )
}
