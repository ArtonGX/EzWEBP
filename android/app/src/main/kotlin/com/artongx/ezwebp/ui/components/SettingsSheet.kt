package com.artongx.ezwebp.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.artongx.ezwebp.BuildConfig
import com.artongx.ezwebp.core.DiscordTier
import com.artongx.ezwebp.core.UpdateInfo
import com.artongx.ezwebp.data.AppSettings
import com.artongx.ezwebp.data.ThemeMode
import com.artongx.ezwebp.ui.theme.EzTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    settings: AppSettings,
    folders: List<String>,
    xSignedIn: Boolean,
    updateChecking: Boolean,
    updateInfo: UpdateInfo?,
    updateError: String?,
    updateDownloading: Boolean,
    updateDownloadProgress: Float,
    onDismiss: () -> Unit,
    onSelectTheme: (ThemeMode) -> Unit,
    onSelectDiscordTier: (DiscordTier) -> Unit,
    onSignInX: () -> Unit,
    onSignOutX: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onCheckUpdates: () -> Unit,
    onInstallUpdate: () -> Unit,
    onStartTour: () -> Unit,
    onOpenWhatsNew: () -> Unit,
) {
    val ez = EzTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var defaultFolderExpanded by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                .navigationBarsPadding(),
        ) {
            // Pinned header so title & close button never clip or scroll off-screen
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 2.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Settings", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = ez.ink)
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = ez.muted)
                }
            }
            HorizontalDivider(thickness = 1.dp, color = ez.border)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Appearance (OLED stays hidden — hold theme icon)
                SettingSection("Appearance") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(ThemeMode.DARK, ThemeMode.LIGHT).forEach { mode ->
                            val active = settings.theme == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) ez.primary else ez.surfaceSubtle)
                                    .border(
                                        width = 1.dp,
                                        color = if (active) ez.primary else ez.border,
                                        shape = RoundedCornerShape(10.dp),
                                    )
                                    .clickable { onSelectTheme(mode) }
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = mode.label,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (active) ez.primaryInk else ez.inkSecondary,
                                )
                            }
                        }
                    }
                }

                // Discord Upload Limit
                SettingSection("Discord upload limit") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            DiscordTier.NONE to "Off",
                            DiscordTier.FREE to "Free 20M",
                            DiscordTier.NITRO_BASIC to "Basic 50M",
                            DiscordTier.NITRO to "Nitro 1G",
                        ).forEach { (tier, chipLabel) ->
                            val active = settings.discordTier == tier
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (active) ez.primary else ez.surfaceSubtle)
                                    .border(
                                        width = 1.dp,
                                        color = if (active) ez.primary else ez.border,
                                        shape = RoundedCornerShape(9.dp),
                                    )
                                    .clickable { onSelectDiscordTier(tier) }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = chipLabel,
                                    fontSize = 11.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (active) ez.primaryInk else ez.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    Text(
                        text = "Auto-optimizes quality, size, and frame rate to stay under your Discord limit. You can turn it off for any clip.",
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        color = ez.muted,
                    )
                }

                // Saving & Library
                SettingSection("Saving & Library") {
                    ToggleRow(
                        title = "Auto-save to Library",
                        subtitle = "Automatically add conversions to your EzWEBP Library",
                        checked = settings.autoSaveToLibrary,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(autoSaveToLibrary = v) } },
                    )
                    ToggleRow(
                        title = "Auto-save to Gallery",
                        subtitle = "Also copy outputs to Pictures/EzWEBP in your Photos app",
                        checked = settings.autoSaveToGallery,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(autoSaveToGallery = v) } },
                    )
                    ToggleRow(
                        title = "Auto-copy after convert",
                        subtitle = "Copy finished output to clipboard automatically",
                        checked = settings.autoCopyOnConvert,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(autoCopyOnConvert = v) } },
                    )
                    ToggleRow(
                        title = "Animate Library cards",
                        subtitle = "Play animated WebP and GIF previews in Library grid",
                        checked = settings.autoPlayLibrary,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(autoPlayLibrary = v) } },
                    )
                    // Default save folder dropdown
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ez.surfaceSubtle)
                            .border(1.dp, ez.border, RoundedCornerShape(10.dp))
                            .clickable { defaultFolderExpanded = true }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Default save folder", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = ez.ink)
                            Text("Where new conversions auto-save in Library", fontSize = 11.5.sp, color = ez.muted)
                        }
                        Box {
                            Text(
                                text = settings.defaultFolder.ifBlank { "Unsorted" },
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ez.fresh,
                            )
                            DropdownMenu(
                                expanded = defaultFolderExpanded,
                                onDismissRequest = { defaultFolderExpanded = false },
                                containerColor = ez.surface,
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Unsorted", color = ez.ink) },
                                    onClick = {
                                        defaultFolderExpanded = false
                                        onUpdateSettings { it.copy(defaultFolder = "") }
                                    },
                                )
                                folders.forEach { folder ->
                                    DropdownMenuItem(
                                        text = { Text(folder, color = ez.ink) },
                                        onClick = {
                                            defaultFolderExpanded = false
                                            onUpdateSettings { it.copy(defaultFolder = folder) }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // X / Twitter Account (local-only WebView session)
                SettingSection("X / Twitter account") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ez.surfaceSubtle)
                            .border(1.dp, ez.border, RoundedCornerShape(10.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = if (xSignedIn) "Signed in" else "Not signed in",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (xSignedIn) ez.success else ez.ink,
                            )
                            Text(
                                text = if (xSignedIn) {
                                    "Used only for private or age-restricted posts"
                                } else {
                                    "Optional for age-restricted posts"
                                },
                                fontSize = 11.5.sp,
                                color = ez.muted,
                            )
                        }
                        if (xSignedIn) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(ez.dangerBg)
                                    .border(1.dp, ez.dangerBorder, RoundedCornerShape(9.dp))
                                    .clickable(onClick = onSignOutX)
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                            ) {
                                Text(
                                    text = "Sign out",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ez.danger,
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(ez.freshBg)
                                    .border(1.dp, ez.freshBorder, RoundedCornerShape(9.dp))
                                    .clickable(onClick = onSignInX)
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                            ) {
                                Text(
                                    text = "Sign in",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ez.fresh,
                                )
                            }
                        }
                    }
                    Text(
                        text = "Cookies stay strictly on this device. Public posts still fetch without using your account.",
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        color = ez.muted,
                    )
                }

                // Updates
                SettingSection("Updates") {
                    ToggleRow(
                        title = "Check on startup",
                        subtitle = "Notify when a new EzWEBP release is available",
                        checked = settings.checkUpdatesOnStartup,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(checkUpdatesOnStartup = v) } },
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(ez.surfaceSubtle)
                                .border(1.dp, ez.border, RoundedCornerShape(10.dp))
                                .clickable(enabled = !updateChecking, onClick = onCheckUpdates)
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (updateChecking) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = ez.ink,
                                    )
                                } else {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp), tint = ez.ink)
                                }
                                Text("Check for updates", fontSize = 13.sp, color = ez.ink)
                            }
                        }

                        if (updateInfo?.updateAvailable == true) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(ez.successBg)
                                    .border(1.dp, ez.successBorder, RoundedCornerShape(10.dp))
                                    .clickable(enabled = !updateDownloading, onClick = onInstallUpdate)
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (updateDownloading) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = ez.success,
                                        )
                                        Text(
                                            "Downloading ${(updateDownloadProgress * 100).toInt()}%",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = ez.success,
                                        )
                                    } else {
                                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp), tint = ez.success)
                                        Text("Update v${updateInfo.latestVersion}", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ez.success)
                                    }
                                }
                            }
                        }
                    }
                    if (updateDownloading) {
                        LinearProgressIndicator(
                            progress = { updateDownloadProgress.coerceIn(0.02f, 1f) },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(4.dp).clip(RoundedCornerShape(99.dp)),
                            color = ez.success,
                            trackColor = ez.surfaceHover,
                        )
                    }
                    if (updateError != null) {
                        Text(updateError, fontSize = 12.sp, color = ez.danger, modifier = Modifier.padding(top = 2.dp))
                    } else if (updateInfo != null && !updateInfo.updateAvailable) {
                        Text("You're on the latest version (v${updateInfo.currentVersion}).", fontSize = 12.sp, color = ez.success, modifier = Modifier.padding(top = 2.dp))
                    }
                }

                // Footer: Tour & clickable version badge
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(ez.infoBg)
                            .border(1.dp, ez.infoBorder, RoundedCornerShape(9.dp))
                            .clickable(onClick = onStartTour)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp), tint = ez.info)
                            Text("Replay tour", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = ez.info)
                        }
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(ez.surfaceSubtle)
                            .border(1.dp, ez.border, RoundedCornerShape(9.dp))
                            .clickable(onClick = onOpenWhatsNew)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = ez.muted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingSection(title: String, content: @Composable () -> Unit) {
    val ez = EzTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title.uppercase(),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
            color = ez.muted,
        )
        content()
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val ez = EzTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(ez.surfaceSubtle)
            .border(1.dp, ez.border, RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = ez.ink)
            Text(subtitle, fontSize = 11.5.sp, color = ez.muted, lineHeight = 14.5.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ez.primaryInk,
                checkedTrackColor = ez.success,
                uncheckedThumbColor = ez.muted,
                uncheckedTrackColor = ez.surfaceHover,
                uncheckedBorderColor = ez.borderStrong,
            ),
        )
    }
}
