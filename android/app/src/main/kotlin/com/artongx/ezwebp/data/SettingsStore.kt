package com.artongx.ezwebp.data

import android.content.Context
import com.artongx.ezwebp.core.DiscordTier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode(val key: String, val label: String) {
    DARK("dark", "Dark"),
    OLED("oled", "OLED"),
    LIGHT("light", "Light");

    companion object {
        fun fromKey(key: String?): ThemeMode =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DARK
    }
}

data class AppSettings(
    val theme: ThemeMode = ThemeMode.DARK,
    val defaultFolder: String = "",
    val autoSaveToLibrary: Boolean = true,
    val autoSaveToGallery: Boolean = false,
    val autoCopyOnConvert: Boolean = false,
    val hasPromptedFirstConvertAutoSave: Boolean = false,
    val hasPromptedFirstConvertAutoCopy: Boolean = false,
    val autoPlayLibrary: Boolean = true,
    val checkUpdatesOnStartup: Boolean = true,
    val tutorialCompleted: Boolean = false,
    val lastSeenVersion: String = "",
    val discordTier: DiscordTier = DiscordTier.NONE,
    val hasChosenDiscordTier: Boolean = false,
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("ezwebp_settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun load(): AppSettings = AppSettings(
        theme = ThemeMode.fromKey(prefs.getString("theme", ThemeMode.DARK.key)),
        defaultFolder = prefs.getString("default_folder", "").orEmpty(),
        autoSaveToLibrary = prefs.getBoolean("auto_save_library", true),
        autoSaveToGallery = prefs.getBoolean("auto_save_gallery", false),
        autoCopyOnConvert = prefs.getBoolean("auto_copy_on_convert", false),
        hasPromptedFirstConvertAutoSave = prefs.getBoolean("prompted_first_autosave", false),
        hasPromptedFirstConvertAutoCopy = prefs.getBoolean("prompted_first_autocopy", false),
        autoPlayLibrary = prefs.getBoolean("auto_play_library", true),
        checkUpdatesOnStartup = prefs.getBoolean("check_updates_startup", true),
        tutorialCompleted = prefs.getBoolean("tutorial_completed", false),
        lastSeenVersion = prefs.getString("last_seen_version", "").orEmpty(),
        discordTier = DiscordTier.fromKey(prefs.getString("discord_tier", DiscordTier.NONE.key)),
        hasChosenDiscordTier = prefs.getBoolean("has_chosen_discord_tier", false),
    )

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        prefs.edit()
            .putString("theme", next.theme.key)
            .putString("default_folder", next.defaultFolder)
            .putBoolean("auto_save_library", next.autoSaveToLibrary)
            .putBoolean("auto_save_gallery", next.autoSaveToGallery)
            .putBoolean("auto_copy_on_convert", next.autoCopyOnConvert)
            .putBoolean("prompted_first_autosave", next.hasPromptedFirstConvertAutoSave)
            .putBoolean("prompted_first_autocopy", next.hasPromptedFirstConvertAutoCopy)
            .putBoolean("auto_play_library", next.autoPlayLibrary)
            .putBoolean("check_updates_startup", next.checkUpdatesOnStartup)
            .putBoolean("tutorial_completed", next.tutorialCompleted)
            .putString("last_seen_version", next.lastSeenVersion)
            .putString("discord_tier", next.discordTier.key)
            .putBoolean("has_chosen_discord_tier", next.hasChosenDiscordTier)
            .apply()
    }
}
