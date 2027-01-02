package com.artongx.ezwebp.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.artongx.ezwebp.BuildConfig
import com.artongx.ezwebp.core.ChangelogSection
import com.artongx.ezwebp.core.ConvertMath
import com.artongx.ezwebp.core.ConvertOptions
import com.artongx.ezwebp.core.ConvertProgress
import com.artongx.ezwebp.core.ConvertResult
import com.artongx.ezwebp.core.CropRect
import com.artongx.ezwebp.core.DiscordTier
import com.artongx.ezwebp.core.EffortLevel
import com.artongx.ezwebp.core.MediaClipOption
import com.artongx.ezwebp.core.MediaConverter
import com.artongx.ezwebp.core.MediaDownloader
import com.artongx.ezwebp.core.MediaInfo
import com.artongx.ezwebp.core.MediaKind
import com.artongx.ezwebp.core.MediaScrubSession
import com.artongx.ezwebp.core.OptimizePreset
import com.artongx.ezwebp.core.OutputFormat
import com.artongx.ezwebp.core.ResolveResult
import com.artongx.ezwebp.core.UpdateChecker
import com.artongx.ezwebp.core.UpdateInfo
import com.artongx.ezwebp.core.XAuthRequiredException
import com.artongx.ezwebp.core.XWebViewMediaExtractor
import com.artongx.ezwebp.data.AppSettings
import com.artongx.ezwebp.data.LibraryItem
import com.artongx.ezwebp.data.LibraryRepository
import com.artongx.ezwebp.data.LibrarySnapshot
import com.artongx.ezwebp.data.SettingsStore
import com.artongx.ezwebp.data.ThemeMode
import com.artongx.ezwebp.data.XAuthStore
import com.artongx.ezwebp.ui.components.OledEclipseEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

enum class AppTab { EDITOR, LIBRARY }
enum class PreviewPane { SOURCE, OUTPUT }
enum class LibrarySort(val label: String) {
    NEWEST("Newest"),
    NAME("Name"),
    SIZE("Size"),
}

sealed class LibraryFilter {
    data object All : LibraryFilter()
    data object Favorites : LibraryFilter()
    data object Unsorted : LibraryFilter()
    data class Folder(val name: String) : LibraryFilter()
}

data class MultiClipPickerState(
    val title: String,
    val clips: List<MediaClipOption>,
)

enum class FirstConvertPopout {
    AUTO_SAVED_LIBRARY,
    ASK_AUTO_COPY,
}

data class TrimSheetState(
    val item: LibraryItem,
    val frames: List<Bitmap>,
    val sourceIndices: List<Int>,
    val totalSourceFrames: Int,
    val isLoading: Boolean,
    val isSaving: Boolean,
    val startIdx: Int,
    val endIdx: Int,
    val statusText: String,
)

data class EzUiState(
    val activeTab: AppTab = AppTab.EDITOR,
    val settings: AppSettings = AppSettings(),
    val urlInput: String = "",
    val isFetching: Boolean = false,
    val fetchStatus: String = "",
    val fetchProgress: Float = 0f,
    val fetchError: String? = null,
    val fetchNeedsXSignIn: Boolean = false,
    val multiClipPicker: MultiClipPickerState? = null,

    // Editor state
    val sourceFiles: List<File> = emptyList(),
    val mediaInfo: MediaInfo? = null,
    val sourcePreviewBitmap: Bitmap? = null,
    val trimFilmstrip: List<Bitmap> = emptyList(),
    val playheadSec: Double = 0.0,
    val isPlayingPreview: Boolean = false,
    val isScrubbedFrame: Boolean = false,
    val options: ConvertOptions = ConvertOptions(),
    val activePreset: OptimizePreset? = OptimizePreset.BALANCED,
    val cropActive: Boolean = false,
    val cropAspect: Float? = null,
    val showCheckerboard: Boolean = false,
    val previewPane: PreviewPane = PreviewPane.SOURCE,
    val isConverting: Boolean = false,
    val convertProgress: ConvertProgress? = null,
    val convertResult: ConvertResult? = null,
    val convertError: String? = null,
    val outputFileName: String = "",
    val outputFolder: String = "",
    val savedLibraryItem: LibraryItem? = null,
    val sourceAddedToLibrary: Boolean = false,
    val copyReadyPulse: Int = 0,
    val moreOptionsExpanded: Boolean = false,
    val saveExtrasExpanded: Boolean = false,
    val editingLibraryItem: LibraryItem? = null,

    // Library state
    val library: LibrarySnapshot = LibrarySnapshot(emptyList(), emptyList(), 0, 0),
    val libraryFilter: LibraryFilter = LibraryFilter.All,
    val librarySearch: String = "",
    val librarySort: LibrarySort = LibrarySort.NEWEST,
    val selectMode: Boolean = false,
    val selectedRelPaths: Set<String> = emptySet(),
    val lightboxItem: LibraryItem? = null,
    val trimSheet: TrimSheetState? = null,

    // Chrome / overlays
    val showSettings: Boolean = false,
    val showDiscordTierPrompt: Boolean = false,
    val xSignedIn: Boolean = false,
    val showXLoginDialog: Boolean = false,
    val tourStep: Int? = null,
    val whatsNewSection: ChangelogSection? = null,
    val updateChecking: Boolean = false,
    val updateInfo: UpdateInfo? = null,
    val updateError: String? = null,
    val updateDownloading: Boolean = false,
    val updateDownloadProgress: Float = 0f,
    val updateBannerDismissed: Boolean = false,
    val eclipseEvent: OledEclipseEvent? = null,
    val activePopout: FirstConvertPopout? = null,
    val toastMessage: String? = null,
    val toastId: Long = 0L,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val settingsStore = SettingsStore(application)
    val libraryRepo = LibraryRepository(LibraryRepository.defaultRoot(application))
    private val importsDir = File(application.cacheDir, "imports").also { it.mkdirs() }
    private val exportsDir = File(application.cacheDir, "exports").also { it.mkdirs() }
    private val updatesDir = File(application.cacheDir, "updates").also { it.mkdirs() }
    private var pendingUpdateApk: File? = null
    private val pendingPopouts = ArrayDeque<FirstConvertPopout>()
    private var convertJob: Job? = null
    private var fetchJob: Job? = null
    private var scrubJob: Job? = null
    private var filmstripJob: Job? = null
    private var scrubSession: MediaScrubSession? = null
    private var pendingScrubRequest: Pair<Double, Boolean>? = null
    private var playPreviewJob: Job? = null
    private var activeConvertOutFile: File? = null
    private var retryFetchAfterXSignIn: Boolean = false

    private val _state = MutableStateFlow(
        EzUiState(
            settings = settingsStore.settings.value,
            xSignedIn = XAuthStore.isSignedIn(),
        ),
    )
    val state: StateFlow<EzUiState> = _state.asStateFlow()

    private val changelogMarkdown: String by lazy {
        runCatching {
            application.assets.open("CHANGELOG.md").bufferedReader().use { it.readText() }
        }.getOrDefault("")
    }

    init {
        viewModelScope.launch {
            settingsStore.settings.collect { s ->
                _state.update { it.copy(settings = s) }
            }
        }
        refreshLibrary()
        checkStartupFlow()
    }

    private fun checkStartupFlow() {
        val s = settingsStore.settings.value

        if (!s.hasChosenDiscordTier) {
            _state.update { it.copy(showDiscordTierPrompt = true) }
        } else {
            runPostTierStartupFlow()
        }

        if (s.checkUpdatesOnStartup) {
            checkForUpdates(silentIfCurrent = true)
        }
    }

    private fun runPostTierStartupFlow() {
        val current = BuildConfig.VERSION_NAME
        val s = settingsStore.settings.value

        var showingWhatsNew = false
        if (!s.tutorialCompleted) {
            _state.update { it.copy(tourStep = 0) }
        } else if (s.lastSeenVersion.isNotBlank()) {
            val section = UpdateChecker.getChangelogForVersion(changelogMarkdown, current)
            if (UpdateChecker.isFeatureRelease(s.lastSeenVersion, current, section) && section != null) {
                showingWhatsNew = true
                _state.update { it.copy(whatsNewSection = section) }
            }
        }

        if (!showingWhatsNew && s.lastSeenVersion != current) {
            settingsStore.update { it.copy(lastSeenVersion = current) }
        }
    }

    fun selectStartupDiscordTier(tier: DiscordTier) {
        settingsStore.update { it.copy(discordTier = tier, hasChosenDiscordTier = true) }
        _state.update { s ->
            val updatedOpts = if (s.options.targetSizeKb == null) {
                s.options.copy(discordTier = tier)
            } else {
                s.options
            }
            s.copy(showDiscordTierPrompt = false, options = updatedOpts)
        }
        runPostTierStartupFlow()
    }

    fun setDefaultDiscordTier(tier: DiscordTier) {
        settingsStore.update { it.copy(discordTier = tier, hasChosenDiscordTier = true) }
        _state.update { s ->
            if (s.mediaInfo != null && s.options.targetSizeKb == null) {
                s.copy(savedLibraryItem = null, options = s.options.copy(discordTier = tier))
            } else {
                s
            }
        }
    }

    fun setClipDiscordTier(tier: DiscordTier) {
        _state.update { s ->
            s.copy(
                savedLibraryItem = null,
                options = s.options.copy(discordTier = tier, targetSizeKb = null, targetLabel = ""),
            )
        }
    }

    fun toggleClipLimitBypass() {
        _state.update { s ->
            val nextOpts = if (s.options.effectiveTargetKb != null) {
                s.options.copy(discordTier = DiscordTier.NONE, targetSizeKb = null, targetLabel = "")
            } else {
                s.options.copy(discordTier = s.settings.discordTier, targetSizeKb = null, targetLabel = "")
            }
            s.copy(savedLibraryItem = null, options = nextOpts)
        }
    }

    fun showToast(message: String) {
        _state.update { it.copy(toastMessage = message, toastId = System.nanoTime()) }
    }

    fun clearToast() {
        _state.update { it.copy(toastMessage = null) }
    }

    fun setTab(tab: AppTab) {
        if (tab != AppTab.EDITOR) stopPreviewPlayback()
        _state.update { it.copy(activeTab = tab) }
        if (tab == AppTab.LIBRARY) refreshLibrary()
    }

    // ---- Theme & Pure Black OLED ----
    fun quickToggleTheme() {
        val current = _state.value.settings.theme
        val next = when (current) {
            ThemeMode.LIGHT -> ThemeMode.DARK
            ThemeMode.DARK -> ThemeMode.LIGHT
            ThemeMode.OLED -> ThemeMode.DARK
        }
        settingsStore.update { it.copy(theme = next) }
    }

    fun setThemeMode(mode: ThemeMode) {
        settingsStore.update { it.copy(theme = mode) }
    }

    fun triggerOledEclipse(origin: Offset, enteringOled: Boolean) {
        _state.update {
            it.copy(
                eclipseEvent = OledEclipseEvent(
                    id = System.nanoTime(),
                    origin = origin,
                    enteringOled = enteringOled,
                ),
            )
        }
        val next = if (enteringOled) ThemeMode.OLED else ThemeMode.DARK
        settingsStore.update { it.copy(theme = next) }
        showToast(if (enteringOled) "Pure Black OLED enabled" else "OLED mode off")
    }

    fun clearEclipseEvent() {
        _state.update { it.copy(eclipseEvent = null) }
    }

    // ---- Settings ----
    fun openSettings() {
        _state.update { it.copy(showSettings = true) }
    }

    fun closeSettings() {
        _state.update { it.copy(showSettings = false) }
    }

    fun openXLogin(retryCurrentUrl: Boolean = false) {
        retryFetchAfterXSignIn = retryCurrentUrl
        _state.update { it.copy(showSettings = false, showXLoginDialog = true) }
    }

    fun closeXLogin() {
        retryFetchAfterXSignIn = false
        _state.update { it.copy(showXLoginDialog = false, xSignedIn = XAuthStore.isSignedIn()) }
    }

    fun onXSignedIn() {
        val shouldRetry = retryFetchAfterXSignIn && _state.value.urlInput.isNotBlank()
        retryFetchAfterXSignIn = false
        _state.update {
            it.copy(
                showXLoginDialog = false,
                xSignedIn = true,
                fetchNeedsXSignIn = false,
                fetchError = if (shouldRetry) null else it.fetchError,
            )
        }
        showToast("Signed in to X")
        if (shouldRetry) {
            fetchUrl()
        }
    }

    fun signOutX() {
        XAuthStore.signOut {
            viewModelScope.launch {
                _state.update { it.copy(xSignedIn = false) }
                showToast("Signed out of X")
            }
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        settingsStore.update(transform)
    }

    fun openWhatsNew() {
        val section = UpdateChecker.getChangelogForVersion(changelogMarkdown, BuildConfig.VERSION_NAME)
            ?: UpdateChecker.parseChangelogSections(changelogMarkdown).firstOrNull()
        if (section != null) {
            _state.update { it.copy(whatsNewSection = section, showSettings = false) }
        }
    }

    fun dismissWhatsNew() {
        val current = BuildConfig.VERSION_NAME
        if (settingsStore.settings.value.lastSeenVersion != current) {
            settingsStore.update { it.copy(lastSeenVersion = current) }
        }
        _state.update { it.copy(whatsNewSection = null) }
    }

    // ---- Interactive Spotlight Tour ----
    fun startTour() {
        _state.update { it.copy(showSettings = false, activeTab = AppTab.EDITOR, tourStep = 0) }
    }

    fun advanceTour() {
        val current = _state.value.tourStep ?: return
        val next = current + 1
        if (next >= 5) {
            dismissTour()
            return
        }
        val targetTab = when (next) {
            2 -> AppTab.LIBRARY
            else -> AppTab.EDITOR
        }
        _state.update { it.copy(tourStep = next, activeTab = targetTab) }
    }

    fun dismissTour() {
        settingsStore.update { it.copy(tutorialCompleted = true) }
        _state.update { it.copy(tourStep = null) }
    }

    // ---- Updates ----
    fun checkForUpdates(silentIfCurrent: Boolean = false) {
        viewModelScope.launch {
            _state.update { it.copy(updateChecking = true, updateError = null) }
            val result = UpdateChecker.checkForUpdates(BuildConfig.GITHUB_REPO, BuildConfig.VERSION_NAME)
            result.onSuccess { info ->
                _state.update {
                    it.copy(
                        updateChecking = false,
                        updateInfo = info,
                        updateBannerDismissed = if (info.updateAvailable) false else it.updateBannerDismissed,
                    )
                }
                if (!silentIfCurrent) {
                    showToast(if (info.updateAvailable) "Update v${info.latestVersion} available" else "You're up to date")
                }
            }.onFailure { err ->
                _state.update { it.copy(updateChecking = false, updateError = err.message ?: "Update check failed") }
                if (!silentIfCurrent) {
                    showToast("Couldn't check updates")
                }
            }
        }
    }

    fun dismissUpdateBanner() {
        _state.update { it.copy(updateBannerDismissed = true) }
    }

    fun downloadAndInstallUpdate() {
        val info = _state.value.updateInfo ?: return
        if (_state.value.updateDownloading) return
        val app = getApplication<Application>()
        val apkUrl = info.apkDownloadUrl
        if (apkUrl.isNullOrBlank()) {
            runCatching {
                val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(info.releaseUrl))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(browserIntent)
            }
            return
        }

        viewModelScope.launch {
            _state.update {
                it.copy(
                    updateDownloading = true,
                    updateDownloadProgress = 0.02f,
                    updateError = null,
                )
            }
            val destApk = File(updatesDir, "EzWEBP-update.apk")
            val result = UpdateChecker.downloadApk(apkUrl, destApk) { prog ->
                _state.update { it.copy(updateDownloadProgress = prog) }
            }
            result.onSuccess { apk ->
                _state.update {
                    it.copy(
                        updateDownloading = false,
                        updateDownloadProgress = 1f,
                    )
                }
                launchApkInstaller(apk)
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        updateDownloading = false,
                        updateDownloadProgress = 0f,
                        updateError = err.message ?: "Update download failed",
                    )
                }
                showToast("Update download failed")
            }
        }
    }

    fun retryPendingInstallIfPermitted() {
        val apk = pendingUpdateApk ?: return
        if (!apk.exists()) {
            pendingUpdateApk = null
            return
        }
        val app = getApplication<Application>()
        if (app.packageManager.canRequestPackageInstalls()) {
            launchApkInstaller(apk)
        }
    }

    private fun launchApkInstaller(apk: File) {
        val app = getApplication<Application>()
        if (!app.packageManager.canRequestPackageInstalls()) {
            pendingUpdateApk = apk
            showToast("Enable install permission, then return to update")
            runCatching {
                val permIntent = Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${app.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(permIntent)
            }
            return
        }
        pendingUpdateApk = null
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                app,
                "${app.packageName}.fileprovider",
                apk,
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(installIntent)
        }.onFailure { err ->
            showToast(err.message ?: "Could not open installer")
        }
    }

    // ---- Incoming Android Share Intents ----
    fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val type = intent.type.orEmpty()
                if (type.startsWith("text/")) {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                    val url = MediaDownloader.extractFirstUrl(sharedText)
                    if (url != null) {
                        _state.update { it.copy(activeTab = AppTab.EDITOR, urlInput = url) }
                        fetchUrl(url)
                    }
                } else {
                    val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    }
                    if (uri != null) {
                        loadFromUris(listOf(uri))
                    }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (!uris.isNullOrEmpty()) {
                    loadFromUris(uris)
                }
            }
        }
    }

    // ---- URL Fetching ----
    fun setUrlInput(value: String) {
        _state.update { it.copy(urlInput = value, fetchError = null, fetchNeedsXSignIn = false) }
    }

    fun fetchUrl(overrideUrl: String? = null) {
        val raw = (overrideUrl ?: _state.value.urlInput).trim()
        if (raw.isEmpty()) {
            _state.update { it.copy(fetchError = "Paste a video, GIF, or image URL", fetchNeedsXSignIn = false) }
            return
        }
        fetchJob?.cancel()
        fetchJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    isFetching = true,
                    fetchError = null,
                    fetchNeedsXSignIn = false,
                    fetchStatus = "Connecting…",
                    fetchProgress = 0.05f,
                )
            }
            try {
                val signedIn = XAuthStore.isSignedIn()
                val app = getApplication<Application>()
                val authResolver: (suspend (String) -> com.artongx.ezwebp.core.XExtractResult)? =
                    if (signedIn) {
                        { tweetId -> XWebViewMediaExtractor.extractTweetMedia(app, tweetId) }
                    } else {
                        null
                    }
                val result = MediaDownloader.resolveAndDownload(
                    rawUrl = raw,
                    destDir = importsDir,
                    authenticatedXResolver = authResolver,
                ) { status, prog ->
                    _state.update { it.copy(fetchStatus = status, fetchProgress = prog) }
                }
                result.onSuccess { resolved ->
                    when (resolved) {
                        is ResolveResult.Ready -> {
                            _state.update { it.copy(isFetching = false, fetchStatus = "", fetchProgress = 0f, fetchNeedsXSignIn = false) }
                            loadSourceFiles(listOf(resolved.file), editingItem = null)
                        }
                        is ResolveResult.MultipleClips -> {
                            _state.update {
                                it.copy(
                                    isFetching = false,
                                    fetchStatus = "",
                                    fetchNeedsXSignIn = false,
                                    multiClipPicker = MultiClipPickerState(resolved.title, resolved.clips),
                                )
                            }
                        }
                    }
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    val needsSignIn = err is XAuthRequiredException
                    _state.update {
                        it.copy(
                            isFetching = false,
                            fetchStatus = "",
                            fetchProgress = 0f,
                            fetchError = err.message ?: "Failed to download media",
                            fetchNeedsXSignIn = needsSignIn,
                            xSignedIn = XAuthStore.isSignedIn(),
                        )
                    }
                }
            } catch (_: CancellationException) {
                _state.update { it.copy(isFetching = false, fetchStatus = "", fetchProgress = 0f) }
            } finally {
                fetchJob = null
            }
        }
    }

    fun cancelFetch() {
        val hadJob = fetchJob != null
        fetchJob?.cancel()
        fetchJob = null
        _state.update { it.copy(isFetching = false, fetchStatus = "", fetchProgress = 0f) }
        if (hadJob) showToast("Download cancelled")
    }

    fun pickClip(clip: MediaClipOption) {
        _state.update { it.copy(multiClipPicker = null, isFetching = true, fetchStatus = "Downloading clip…") }
        viewModelScope.launch {
            MediaDownloader.downloadClip(clip, importsDir) { status, prog ->
                _state.update { it.copy(fetchStatus = status, fetchProgress = prog) }
            }.onSuccess { file ->
                _state.update { it.copy(isFetching = false, fetchStatus = "") }
                loadSourceFiles(listOf(file), editingItem = null)
            }.onFailure { err ->
                _state.update { it.copy(isFetching = false, fetchStatus = "", fetchError = err.message) }
            }
        }
    }

    fun dismissClipPicker() {
        _state.update { it.copy(multiClipPicker = null) }
    }

    // ---- Media Loading ----
    fun loadFromUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(isFetching = true, fetchStatus = "Importing…", fetchError = null, activeTab = AppTab.EDITOR) }
            val files = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri -> copyUriToCache(uri) }
            }
            _state.update { it.copy(isFetching = false, fetchStatus = "") }
            if (files.isNotEmpty()) {
                loadSourceFiles(files, editingItem = null)
            } else {
                showToast("Couldn't read selected file")
            }
        }
    }

    fun openLibraryItemInEditor(item: LibraryItem) {
        val file = File(item.absolutePath)
        if (!file.exists()) {
            showToast("File no longer exists")
            refreshLibrary()
            return
        }
        _state.update { it.copy(activeTab = AppTab.EDITOR, lightboxItem = null) }
        loadSourceFiles(listOf(file), editingItem = item)
    }

    private fun loadSourceFiles(files: List<File>, editingItem: LibraryItem?) {
        viewModelScope.launch {
            runCatching {
                val info = if (files.size > 1) {
                    MediaConverter.inspectSequence(files)
                } else {
                    MediaConverter.inspect(files.first())
                }
                val thumb = MediaConverter.extractPreviewFrame(files.first(), 0L)
                Triple(info, thumb, files)
            }.onSuccess { (info, thumb, list) ->
                val defaultFmt = if (editingItem?.extension == "gif") OutputFormat.GIF else OutputFormat.WEBP
                val defaultStem = editingItem?.stem ?: list.first().nameWithoutExtension
                val defaultFolder = editingItem?.folder ?: _state.value.settings.defaultFolder
                filmstripJob?.cancel()
                scrubSession?.close()
                scrubSession = null
                val newSession = if (list.size == 1 && info.isAnimated && info.kind != MediaKind.IMAGE_SEQUENCE) {
                    MediaScrubSession(list.first(), info.kind)
                } else {
                    null
                }
                scrubSession = newSession
                _state.update {
                    it.copy(
                        sourceFiles = list,
                        mediaInfo = info,
                        sourcePreviewBitmap = thumb,
                        trimFilmstrip = emptyList(),
                        playheadSec = 0.0,
                        isPlayingPreview = info.kind == MediaKind.ANIMATED_WEBP || info.kind == MediaKind.ANIMATED_GIF,
                        isScrubbedFrame = false,
                        options = ConvertOptions(
                            outputFormat = defaultFmt,
                            quality = 75,
                            effort = EffortLevel.BALANCED,
                            scalePercent = 100,
                            trimStartSec = 0.0,
                            trimEndSec = if (info.isAnimated) info.durationSec else null,
                            discordTier = _state.value.settings.discordTier,
                            targetSizeKb = null,
                            crop = null,
                        ),
                        activePreset = if (editingItem != null) null else OptimizePreset.BALANCED,
                        cropActive = false,
                        cropAspect = null,
                        previewPane = PreviewPane.SOURCE,
                        convertResult = null,
                        convertError = null,
                        savedLibraryItem = null,
                        sourceAddedToLibrary = false,
                        outputFileName = defaultStem,
                        outputFolder = defaultFolder,
                        editingLibraryItem = editingItem,
                        saveExtrasExpanded = false,
                        urlInput = "",
                        fetchError = null,
                    )
                }
                if (newSession != null && info.durationSec > 0.25) {
                    filmstripJob = viewModelScope.launch {
                        val strip = newSession.extractFilmstrip(count = 10, durationSec = info.durationSec)
                        if (scrubSession === newSession && strip.isNotEmpty()) {
                            _state.update { it.copy(trimFilmstrip = strip) }
                        }
                    }
                }
            }.onFailure { err ->
                showToast(err.message ?: "Unsupported media file")
            }
        }
    }

    fun resetEditor() {
        stopPreviewPlayback()
        filmstripJob?.cancel()
        filmstripJob = null
        scrubSession?.close()
        scrubSession = null
        val editing = _state.value.editingLibraryItem
        _state.update {
            it.copy(
                sourceFiles = emptyList(),
                mediaInfo = null,
                sourcePreviewBitmap = null,
                trimFilmstrip = emptyList(),
                playheadSec = 0.0,
                isPlayingPreview = false,
                isScrubbedFrame = false,
                cropActive = false,
                convertResult = null,
                convertError = null,
                savedLibraryItem = null,
                sourceAddedToLibrary = false,
                editingLibraryItem = null,
                activeTab = if (editing != null) AppTab.LIBRARY else AppTab.EDITOR,
                previewPane = PreviewPane.SOURCE,
                urlInput = "",
                fetchError = null,
                fetchNeedsXSignIn = false,
            )
        }
    }

    // ---- Editor Controls ----
    fun setPreviewPane(pane: PreviewPane) {
        if (pane == PreviewPane.OUTPUT) {
            stopPreviewPlayback()
        }
        _state.update { it.copy(previewPane = pane) }
    }

    fun toggleCheckerboard() {
        _state.update { it.copy(showCheckerboard = !it.showCheckerboard) }
    }

    fun toggleCropMode() {
        val info = _state.value.mediaInfo ?: return
        stopPreviewPlayback()
        _state.update { s ->
            val nextActive = !s.cropActive
            val nextCrop = s.options.crop ?: CropRect(0, 0, info.width, info.height)
            s.copy(
                cropActive = nextActive,
                previewPane = PreviewPane.SOURCE,
                options = if (nextActive) s.options.copy(crop = nextCrop) else s.options,
            )
        }
    }

    fun setCropRect(rect: CropRect?) {
        _state.update { it.copy(savedLibraryItem = null, options = it.options.copy(crop = rect)) }
    }

    fun setCropAspect(aspect: Float?) {
        val info = _state.value.mediaInfo ?: return
        val current = _state.value.options.crop ?: CropRect(0, 0, info.width, info.height)
        val clamped = ConvertMath.clampCropToAspect(current, info.width, info.height, aspect)
        _state.update {
            it.copy(cropAspect = aspect, savedLibraryItem = null, options = it.options.copy(crop = clamped))
        }
    }

    fun resetCrop() {
        _state.update { it.copy(cropAspect = null, savedLibraryItem = null, options = it.options.copy(crop = null)) }
    }

    fun updateOptions(transform: (ConvertOptions) -> ConvertOptions) {
        _state.update { it.copy(savedLibraryItem = null, options = transform(it.options)) }
    }

    fun applyPreset(preset: OptimizePreset) {
        _state.update { s ->
            val info = s.mediaInfo
            val targetW = if (preset.maxWidth != null && info != null && info.width > preset.maxWidth) {
                preset.maxWidth
            } else {
                null
            }
            s.copy(
                activePreset = preset,
                savedLibraryItem = null,
                options = s.options.copy(
                    quality = preset.quality,
                    fps = preset.fps,
                    effort = preset.effort,
                    targetWidth = targetW,
                    targetHeight = null,
                    scalePercent = 100,
                    lossless = false,
                ),
            )
        }
    }

    fun setScalePercent(raw: Float) {
        val snapped = ConvertMath.snapScalePercent(raw)
        _state.update { s ->
            s.copy(
                activePreset = null,
                savedLibraryItem = null,
                options = s.options.copy(
                    scalePercent = snapped,
                    targetWidth = null,
                    targetHeight = null,
                ),
            )
        }
    }

    fun setWidthPreset(width: Int?) {
        _state.update { s ->
            s.copy(
                activePreset = null,
                savedLibraryItem = null,
                options = s.options.copy(
                    targetWidth = width,
                    targetHeight = null,
                    scalePercent = 100,
                ),
            )
        }
    }

    fun setCustomDimensions(width: Int?, height: Int?) {
        _state.update { s ->
            s.copy(
                activePreset = null,
                savedLibraryItem = null,
                options = s.options.copy(
                    targetWidth = width?.coerceIn(2, 4096),
                    targetHeight = height?.coerceIn(2, 4096),
                    scalePercent = 100,
                ),
            )
        }
    }

    fun toggleMoreOptions() {
        _state.update { it.copy(moreOptionsExpanded = !it.moreOptionsExpanded) }
    }

    fun toggleSaveExtras() {
        _state.update { it.copy(saveExtrasExpanded = !it.saveExtrasExpanded) }
    }

    fun setOutputFileName(name: String) {
        _state.update { it.copy(outputFileName = name) }
    }

    fun setOutputFolder(folder: String) {
        _state.update { it.copy(outputFolder = folder) }
    }

    fun scrubVideoPreview(sec: Double, exact: Boolean = true) {
        val info = _state.value.mediaInfo ?: return
        val file = _state.value.sourceFiles.firstOrNull() ?: return
        val safeSec = sec.coerceIn(0.0, info.durationSec.coerceAtLeast(0.1))
        playPreviewJob?.cancel()
        playPreviewJob = null
        _state.update {
            it.copy(
                previewPane = PreviewPane.SOURCE,
                playheadSec = safeSec,
                isPlayingPreview = false,
                isScrubbedFrame = true,
            )
        }
        if (info.kind == MediaKind.IMAGE_SEQUENCE) return
        // Conflated decode queue: never cancel in-flight decodes on every touch event,
        // just overwrite the pending target so frames stream live under the finger.
        pendingScrubRequest = safeSec to exact
        if (scrubJob?.isActive != true) {
            scrubJob = viewModelScope.launch {
                while (true) {
                    val req = pendingScrubRequest ?: break
                    pendingScrubRequest = null
                    val (reqSec, reqExact) = req
                    val ms = (reqSec * 1000.0).toLong()
                    val bmp = scrubSession?.getFrame(ms, reqExact)
                        ?: MediaConverter.extractPreviewFrame(file = file, timeMs = ms, exact = reqExact)
                    if (bmp != null) {
                        _state.update { it.copy(sourcePreviewBitmap = bmp) }
                    }
                }
            }
        }
    }

    fun setTrimRange(startSec: Double, endSec: Double, scrubbedSec: Double, exact: Boolean = true) {
        _state.update { s ->
            s.copy(
                previewPane = PreviewPane.SOURCE,
                savedLibraryItem = null,
                options = s.options.copy(trimStartSec = startSec, trimEndSec = endSec),
            )
        }
        scrubVideoPreview(scrubbedSec, exact = exact)
    }

    fun setTrimStartAtPlayhead() {
        val s = _state.value
        val info = s.mediaInfo ?: return
        val dur = info.durationSec.coerceAtLeast(0.1)
        val curEnd = (s.options.trimEndSec ?: dur).coerceIn(0.1, dur)
        val (newStart, newEnd) = ConvertMath.markTrimStart(s.playheadSec, curEnd, dur)
        _state.update {
            it.copy(
                previewPane = PreviewPane.SOURCE,
                savedLibraryItem = null,
                options = it.options.copy(trimStartSec = newStart, trimEndSec = newEnd),
            )
        }
        showToast("Start set to ${ConvertMath.formatTimelineTime(newStart, true)}")
    }

    fun setTrimEndAtPlayhead() {
        val s = _state.value
        val info = s.mediaInfo ?: return
        val dur = info.durationSec.coerceAtLeast(0.1)
        val curStart = s.options.trimStartSec.coerceIn(0.0, dur)
        val (newStart, newEnd) = ConvertMath.markTrimEnd(s.playheadSec, curStart, dur)
        _state.update {
            it.copy(
                previewPane = PreviewPane.SOURCE,
                savedLibraryItem = null,
                options = it.options.copy(trimStartSec = newStart, trimEndSec = newEnd),
            )
        }
        showToast("End set to ${ConvertMath.formatTimelineTime(newEnd, true)}")
    }

    fun resetTrim() {
        val info = _state.value.mediaInfo ?: return
        val dur = info.durationSec.coerceAtLeast(0.1)
        _state.update {
            it.copy(
                previewPane = PreviewPane.SOURCE,
                savedLibraryItem = null,
                options = it.options.copy(trimStartSec = 0.0, trimEndSec = dur),
            )
        }
    }

    fun togglePreviewPlayback() {
        val s = _state.value
        val info = s.mediaInfo ?: return
        if (!info.isAnimated || info.durationSec <= 0.25) return
        if (s.isPlayingPreview && s.previewPane == PreviewPane.SOURCE) {
            stopPreviewPlayback()
            if (info.kind == MediaKind.ANIMATED_WEBP || info.kind == MediaKind.ANIMATED_GIF) {
                scrubVideoPreview(s.playheadSec)
            }
            return
        }
        val file = s.sourceFiles.firstOrNull() ?: return
        val dur = info.durationSec
        val start = s.options.trimStartSec.coerceIn(0.0, dur)
        val end = (s.options.trimEndSec ?: dur).coerceIn(start + 0.1, dur)
        val initialPlayhead = if (s.playheadSec < start || s.playheadSec >= end - 0.05) start else s.playheadSec
        val isAnimImage = info.kind == MediaKind.ANIMATED_WEBP || info.kind == MediaKind.ANIMATED_GIF

        playPreviewJob?.cancel()
        scrubJob?.cancel()
        _state.update {
            it.copy(
                previewPane = PreviewPane.SOURCE,
                isPlayingPreview = true,
                isScrubbedFrame = if (info.kind == MediaKind.VIDEO || isAnimImage) true else it.isScrubbedFrame,
                playheadSec = initialPlayhead,
            )
        }
        playPreviewJob = viewModelScope.launch {
            if (isAnimImage) {
                val initBmp = scrubSession?.getFrame((initialPlayhead * 1000.0).toLong(), exact = false)
                if (initBmp != null) {
                    _state.update { it.copy(sourcePreviewBitmap = initBmp) }
                }
            }
            var lastNs = System.nanoTime()
            var lastFrameMs = System.currentTimeMillis()
            while (true) {
                val nowNs = System.nanoTime()
                val dt = ((nowNs - lastNs) / 1_000_000_000.0).coerceIn(0.0, 0.25)
                lastNs = nowNs
                val cur = _state.value
                val curStart = cur.options.trimStartSec.coerceIn(0.0, dur)
                val curEnd = (cur.options.trimEndSec ?: dur).coerceIn(curStart + 0.1, dur)
                var next = cur.playheadSec + dt
                if (next < curStart || next >= curEnd) next = curStart
                _state.update { it.copy(playheadSec = next) }

                if (info.kind == MediaKind.VIDEO) {
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastFrameMs >= 80L) {
                        lastFrameMs = nowMs
                        val ms = (next * 1000.0).toLong()
                        val bmp = scrubSession?.getFrame(ms, exact = false)
                            ?: MediaConverter.extractPreviewFrame(file, ms, exact = false)
                        if (bmp != null) {
                            _state.update { it.copy(sourcePreviewBitmap = bmp) }
                        }
                    }
                    kotlinx.coroutines.delay(40L)
                } else if (isAnimImage) {
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastFrameMs >= 42L) {
                        lastFrameMs = nowMs
                        val ms = (next * 1000.0).toLong()
                        val bmp = scrubSession?.getFrame(ms, exact = false)
                        if (bmp != null) {
                            _state.update { it.copy(sourcePreviewBitmap = bmp) }
                        }
                    }
                    kotlinx.coroutines.delay(24L)
                } else {
                    kotlinx.coroutines.delay(40L)
                }
            }
        }
    }

    fun stopPreviewPlayback() {
        playPreviewJob?.cancel()
        playPreviewJob = null
        pendingScrubRequest = null
        scrubJob?.cancel()
        scrubJob = null
        _state.update { it.copy(isPlayingPreview = false) }
    }

    override fun onCleared() {
        stopPreviewPlayback()
        filmstripJob?.cancel()
        scrubSession?.close()
        scrubSession = null
        super.onCleared()
    }

    // ---- Conversion & Saving ----
    fun convert(saveAsCopyInEditMode: Boolean = false) {
        stopPreviewPlayback()
        val s = _state.value
        val info = s.mediaInfo ?: return
        if (s.sourceFiles.isEmpty() || s.isConverting) return

        val stem = s.outputFileName.ifBlank { info.name.substringBeforeLast(".") }.ifBlank { "ezwebp" }
        val ext = s.options.outputFormat.ext
        val outFile = File(exportsDir, "${stem}_${System.currentTimeMillis()}.$ext")

        activeConvertOutFile = outFile
        convertJob?.cancel()
        convertJob = viewModelScope.launch {
            val startLabel = if (s.options.effectiveTargetKb != null) {
                "Optimizing for ${s.options.effectiveTargetLabel}…"
            } else {
                "Starting…"
            }
            _state.update {
                it.copy(
                    isConverting = true,
                    convertError = null,
                    convertProgress = ConvertProgress(startLabel, fraction = 0.02f),
                    cropActive = false,
                )
            }
            val result = try {
                Result.success(
                    MediaConverter.convert(s.sourceFiles, info, s.options, outFile) { progress ->
                        _state.update { it.copy(convertProgress = progress) }
                    },
                )
            } catch (ce: CancellationException) {
                if (outFile.exists()) outFile.delete()
                _state.update {
                    it.copy(
                        isConverting = false,
                        convertProgress = null,
                        convertError = null,
                    )
                }
                throw ce
            } catch (err: Throwable) {
                Result.failure(err)
            } finally {
                if (activeConvertOutFile == outFile) activeConvertOutFile = null
                convertJob = null
            }
            result.onSuccess { res ->
                var savedItem: LibraryItem? = null
                val editing = s.editingLibraryItem
                if (editing != null && !saveAsCopyInEditMode) {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            libraryRepo.overwriteItem(editing.relativePath, File(res.outputPath), res.outputFormat)
                        }
                    }.onSuccess {
                        savedItem = it
                        refreshLibrary()
                        showToast("Changes saved")
                    }.onFailure { err ->
                        showToast("Converted, but couldn't save changes: ${err.message ?: "storage error"}")
                    }
                } else if (editing != null && saveAsCopyInEditMode) {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            libraryRepo.saveToLibrary(File(res.outputPath), "${stem}_copy", editing.folder, ext)
                        }
                    }.onSuccess {
                        savedItem = it
                        refreshLibrary()
                        showToast("Saved as copy")
                    }.onFailure { err ->
                        showToast("Converted, but couldn't save copy: ${err.message ?: "storage error"}")
                    }
                } else if (s.settings.autoSaveToLibrary) {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            libraryRepo.saveToLibrary(File(res.outputPath), stem, s.outputFolder, ext)
                        }
                    }.onSuccess {
                        savedItem = it
                        refreshLibrary()
                    }.onFailure { err ->
                        showToast("Converted, but Library save failed: ${err.message ?: "storage error"}")
                    }
                }

                if (s.settings.autoSaveToGallery) {
                    withContext(Dispatchers.IO) {
                        LibraryRepository.exportToGallery(getApplication(), File(res.outputPath), s.outputFolder)
                    }
                }

                if (s.settings.autoCopyOnConvert) {
                    LibraryRepository.copyFileToClipboard(getApplication(), File(res.outputPath))
                    showToast("Converted & copied")
                }

                val nextPopout = if (res.outputFormat == OutputFormat.WEBP && editing == null) {
                    val curSettings = _state.value.settings
                    if (!curSettings.hasPromptedFirstConvertAutoSave && savedItem != null) {
                        if (!pendingPopouts.contains(FirstConvertPopout.AUTO_SAVED_LIBRARY)) {
                            pendingPopouts.addLast(FirstConvertPopout.AUTO_SAVED_LIBRARY)
                        }
                    }
                    if (!curSettings.hasPromptedFirstConvertAutoCopy && !curSettings.autoCopyOnConvert) {
                        if (!pendingPopouts.contains(FirstConvertPopout.ASK_AUTO_COPY)) {
                            pendingPopouts.addLast(FirstConvertPopout.ASK_AUTO_COPY)
                        }
                    }
                    _state.value.activePopout ?: pendingPopouts.removeFirstOrNull()
                } else {
                    _state.value.activePopout
                }

                _state.update {
                    it.copy(
                        isConverting = false,
                        convertProgress = null,
                        convertResult = res,
                        previewPane = PreviewPane.OUTPUT,
                        savedLibraryItem = savedItem,
                        editingLibraryItem = if (editing != null && !saveAsCopyInEditMode) savedItem else editing,
                        copyReadyPulse = it.copyReadyPulse + 1,
                        activePopout = nextPopout,
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isConverting = false,
                        convertProgress = null,
                        convertError = err.message ?: "Conversion failed",
                    )
                }
            }
        }
    }

    fun onPopoutKeepAutoSave() {
        updateSettings { it.copy(hasPromptedFirstConvertAutoSave = true) }
        advancePopout()
    }

    fun onPopoutDisableAutoSave() {
        updateSettings { it.copy(autoSaveToLibrary = false, hasPromptedFirstConvertAutoSave = true) }
        showToast("Auto-save turned off — change anytime in Settings")
        advancePopout()
    }

    fun onPopoutEnableAutoCopy() {
        updateSettings { it.copy(autoCopyOnConvert = true, hasPromptedFirstConvertAutoCopy = true) }
        val path = _state.value.convertResult?.outputPath
        if (path != null) {
            val ok = LibraryRepository.copyFileToClipboard(getApplication(), File(path))
            showToast(if (ok) "Auto-copy enabled & copied" else "Auto-copy enabled")
        } else {
            showToast("Auto-copy enabled")
        }
        advancePopout()
    }

    fun onPopoutDeclineAutoCopy() {
        updateSettings { it.copy(hasPromptedFirstConvertAutoCopy = true) }
        advancePopout()
    }

    fun dismissActivePopout() {
        when (_state.value.activePopout) {
            FirstConvertPopout.AUTO_SAVED_LIBRARY -> updateSettings { it.copy(hasPromptedFirstConvertAutoSave = true) }
            FirstConvertPopout.ASK_AUTO_COPY -> updateSettings { it.copy(hasPromptedFirstConvertAutoCopy = true) }
            null -> return
        }
        advancePopout()
    }

    private fun advancePopout() {
        val next = pendingPopouts.removeFirstOrNull()
        _state.update { it.copy(activePopout = next) }
    }

    fun cancelConvert() {
        val job = convertJob
        convertJob = null
        job?.cancel()
        activeConvertOutFile?.let { f ->
            if (f.exists()) f.delete()
        }
        activeConvertOutFile = null
        _state.update {
            it.copy(
                isConverting = false,
                convertProgress = null,
                convertError = null,
            )
        }
        if (job != null) showToast("Conversion cancelled")
    }

    fun saveResultToLibrary() {
        val s = _state.value
        val res = s.convertResult ?: return
        val stem = s.outputFileName.ifBlank { "ezwebp_${System.currentTimeMillis()}" }
        viewModelScope.launch(Dispatchers.IO) {
            val item = libraryRepo.saveToLibrary(File(res.outputPath), stem, s.outputFolder, res.outputFormat.ext)
            refreshLibrary()
            _state.update { it.copy(savedLibraryItem = item) }
            showToast(if (s.outputFolder.isBlank()) "Saved to Library" else "Saved to ${s.outputFolder}")
        }
    }

    fun saveResultToGallery() {
        val s = _state.value
        val res = s.convertResult ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val ok = LibraryRepository.exportToGallery(getApplication(), File(res.outputPath), s.outputFolder)
            showToast(if (ok) "Saved to Pictures/EzWEBP" else "Couldn't save to Gallery")
        }
    }

    fun addOriginalWebpToLibrary() {
        val s = _state.value
        val info = s.mediaInfo ?: return
        if (info.kind == MediaKind.IMAGE_SEQUENCE) return
        val file = s.sourceFiles.firstOrNull()?.takeIf { it.exists() } ?: return
        val isWebp = info.kind == MediaKind.ANIMATED_WEBP || file.extension.equals("webp", ignoreCase = true)
        if (!isWebp) return
        val stem = s.outputFileName.ifBlank { file.nameWithoutExtension }.ifBlank { "ezwebp_${System.currentTimeMillis()}" }
        viewModelScope.launch(Dispatchers.IO) {
            libraryRepo.saveToLibrary(file, stem, s.outputFolder, "webp")
            refreshLibrary()
            _state.update { it.copy(sourceAddedToLibrary = true) }
            showToast(if (s.outputFolder.isBlank()) "Added to Library" else "Added to ${s.outputFolder}")
        }
    }

    fun importFilesToLibrary(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val targetFolder = when (val f = _state.value.libraryFilter) {
            is LibraryFilter.Folder -> f.name
            else -> ""
        }
        viewModelScope.launch(Dispatchers.IO) {
            var added = 0
            var skipped = 0
            uris.forEach { uri ->
                val tmp = copyUriToCache(uri)
                if (tmp == null) {
                    skipped++
                    return@forEach
                }
                try {
                    val ext = tmp.extension.lowercase()
                    if (ext != "webp" && ext != "gif") {
                        skipped++
                        return@forEach
                    }
                    val stem = tmp.nameWithoutExtension.ifBlank { "imported_${System.currentTimeMillis()}" }
                    libraryRepo.saveToLibrary(tmp, stem, targetFolder, ext)
                    added++
                } finally {
                    runCatching { tmp.delete() }
                }
            }
            if (added > 0) {
                refreshLibrary()
                val dest = targetFolder.ifBlank { "Library" }
                val skipNote = if (skipped > 0) " ($skipped skipped)" else ""
                showToast("Added $added ${if (added == 1) "item" else "items"} to $dest$skipNote")
            } else {
                showToast("Only WebP and GIF files can be added directly to the Library")
            }
        }
    }

    fun saveOriginalSource() {
        val s = _state.value
        val info = s.mediaInfo ?: return
        if (info.kind == MediaKind.IMAGE_SEQUENCE) return
        val file = s.sourceFiles.firstOrNull()?.takeIf { it.exists() } ?: return
        val ext = file.extension.uppercase().ifBlank { "file" }
        viewModelScope.launch(Dispatchers.IO) {
            val dest = LibraryRepository.exportOriginalMedia(getApplication(), file)
            showToast(if (dest != null) "Saved $ext to $dest" else "Couldn't save original $ext")
        }
    }

    fun shareResult() {
        val path = _state.value.convertResult?.outputPath ?: return
        LibraryRepository.shareFile(getApplication(), File(path))
    }

    fun copyResult() {
        val path = _state.value.convertResult?.outputPath ?: return
        val ok = LibraryRepository.copyFileToClipboard(getApplication(), File(path))
        showToast(if (ok) "Copied to clipboard" else "Copy failed")
    }

    // ---- Library Operations ----
    fun refreshLibrary() {
        viewModelScope.launch(Dispatchers.IO) {
            val snap = libraryRepo.scan()
            _state.update { it.copy(library = snap) }
        }
    }

    fun setLibraryFilter(filter: LibraryFilter) {
        _state.update { it.copy(libraryFilter = filter, selectedRelPaths = emptySet()) }
    }

    fun setLibrarySearch(query: String) {
        _state.update { it.copy(librarySearch = query) }
    }

    fun setLibrarySort(sort: LibrarySort) {
        _state.update { it.copy(librarySort = sort) }
    }

    fun toggleSelectMode() {
        _state.update { s ->
            val next = !s.selectMode
            s.copy(selectMode = next, selectedRelPaths = if (next) s.selectedRelPaths else emptySet())
        }
    }

    fun toggleSelectItem(relPath: String) {
        _state.update { s ->
            val next = s.selectedRelPaths.toMutableSet()
            if (!next.add(relPath)) next.remove(relPath)
            s.copy(selectedRelPaths = next)
        }
    }

    fun selectAllVisible(visiblePaths: List<String>) {
        _state.update { s ->
            val allSelected = visiblePaths.isNotEmpty() && visiblePaths.all { it in s.selectedRelPaths }
            s.copy(selectedRelPaths = if (allSelected) emptySet() else visiblePaths.toSet())
        }
    }

    fun toggleFavorite(item: LibraryItem) {
        viewModelScope.launch(Dispatchers.IO) {
            val nowFav = libraryRepo.toggleFavorite(item.relativePath)
            refreshLibrary()
            showToast(if (nowFav) "Added to Favorites" else "Removed from Favorites")
        }
    }

    fun renameLibraryItem(item: LibraryItem, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { libraryRepo.renameItem(item.relativePath, newName) }
                .onSuccess {
                    refreshLibrary()
                    showToast("Renamed")
                }
                .onFailure { showToast(it.message ?: "Rename failed") }
        }
    }

    fun createFolder(name: String, alsoSelect: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { libraryRepo.createFolder(name) }
                .onSuccess { created ->
                    refreshLibrary()
                    if (alsoSelect) _state.update { it.copy(libraryFilter = LibraryFilter.Folder(created)) }
                    showToast("Created folder \"$created\"")
                }
                .onFailure { showToast(it.message ?: "Could not create folder") }
        }
    }

    fun renameFolder(oldName: String, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { libraryRepo.renameFolder(oldName, newName) }
                .onSuccess { renamed ->
                    refreshLibrary()
                    _state.update { s ->
                        val nextFilter = if (s.libraryFilter == LibraryFilter.Folder(oldName)) {
                            LibraryFilter.Folder(renamed)
                        } else s.libraryFilter
                        s.copy(libraryFilter = nextFilter)
                    }
                    if (_state.value.settings.defaultFolder == oldName) {
                        settingsStore.update { it.copy(defaultFolder = renamed) }
                    }
                    showToast("Renamed folder to \"$renamed\"")
                }
                .onFailure { showToast(it.message ?: "Could not rename folder") }
        }
    }

    fun deleteFolder(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { libraryRepo.deleteFolder(name, keepItemsInUnsorted = true) }
                .onSuccess {
                    refreshLibrary()
                    _state.update { s ->
                        val nextFilter = if (s.libraryFilter == LibraryFilter.Folder(name)) {
                            LibraryFilter.All
                        } else s.libraryFilter
                        s.copy(libraryFilter = nextFilter)
                    }
                    if (_state.value.settings.defaultFolder == name) {
                        settingsStore.update { it.copy(defaultFolder = "") }
                    }
                    showToast("Deleted folder (items moved to Unsorted)")
                }
                .onFailure { showToast(it.message ?: "Could not delete folder") }
        }
    }

    fun moveSingleItem(item: LibraryItem, targetFolder: String) {
        viewModelScope.launch(Dispatchers.IO) {
            libraryRepo.moveItems(listOf(item.relativePath), targetFolder)
            refreshLibrary()
            val destLabel = if (targetFolder.isBlank()) "Unsorted" else targetFolder
            showToast("Moved to $destLabel")
        }
    }

    fun moveSelectedItems(targetFolder: String) {
        val selected = _state.value.selectedRelPaths.toList()
        if (selected.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val moved = libraryRepo.moveItems(selected, targetFolder)
            refreshLibrary()
            _state.update { it.copy(selectMode = false, selectedRelPaths = emptySet()) }
            val destLabel = if (targetFolder.isBlank()) "Unsorted" else targetFolder
            showToast("Moved ${moved.size} to $destLabel")
        }
    }

    fun deleteSelectedItems() {
        val selected = _state.value.selectedRelPaths.toList()
        if (selected.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val count = libraryRepo.deleteItems(selected)
            refreshLibrary()
            _state.update { it.copy(selectMode = false, selectedRelPaths = emptySet()) }
            showToast("Deleted $count item${if (count == 1) "" else "s"}")
        }
    }

    fun deleteLibraryItem(item: LibraryItem) {
        viewModelScope.launch(Dispatchers.IO) {
            libraryRepo.deleteItems(listOf(item.relativePath))
            refreshLibrary()
            _state.update { it.copy(lightboxItem = null) }
            showToast("Deleted ${item.name}")
        }
    }

    fun shareLibraryItem(item: LibraryItem) {
        LibraryRepository.shareFile(getApplication(), File(item.absolutePath))
    }

    fun copyLibraryItem(item: LibraryItem) {
        val ok = LibraryRepository.copyFileToClipboard(getApplication(), File(item.absolutePath))
        showToast(if (ok) "Copied to clipboard" else "Copy failed")
    }

    fun saveLibraryItemToGallery(item: LibraryItem) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = LibraryRepository.exportToGallery(getApplication(), File(item.absolutePath), item.folder)
            showToast(if (ok) "Saved to Pictures/EzWEBP" else "Couldn't save to Gallery")
        }
    }

    fun openLightbox(item: LibraryItem) {
        _state.update { it.copy(lightboxItem = item) }
    }

    fun closeLightbox() {
        _state.update { it.copy(lightboxItem = null) }
    }

    // ---- Library Frame Trim Sheet ----
    fun openTrimSheet(item: LibraryItem) {
        val file = File(item.absolutePath)
        if (!file.exists()) return
        _state.update {
            it.copy(
                lightboxItem = null,
                trimSheet = TrimSheetState(
                    item = item,
                    frames = emptyList(),
                    sourceIndices = emptyList(),
                    totalSourceFrames = 0,
                    isLoading = true,
                    isSaving = false,
                    startIdx = 0,
                    endIdx = 0,
                    statusText = "Decoding frames…",
                ),
            )
        }
        viewModelScope.launch {
            runCatching { MediaConverter.decodeFramesForTrim(file) }
                .onSuccess { data ->
                    if (data.frames.size < 2) {
                        _state.update { it.copy(trimSheet = null) }
                        showToast("This file has only 1 frame")
                    } else {
                        _state.update {
                            it.copy(
                                trimSheet = it.trimSheet?.copy(
                                    frames = data.frames,
                                    sourceIndices = data.sourceIndices,
                                    totalSourceFrames = data.totalSourceFrames,
                                    isLoading = false,
                                    startIdx = 0,
                                    endIdx = data.frames.lastIndex,
                                    statusText = "",
                                ),
                            )
                        }
                    }
                }
                .onFailure {
                    _state.update { it.copy(trimSheet = null) }
                    showToast("Couldn't open trim editor")
                }
        }
    }

    fun updateTrimSheetRange(startIdx: Int, endIdx: Int) {
        _state.update { s ->
            val ts = s.trimSheet ?: return@update s
            s.copy(trimSheet = ts.copy(startIdx = startIdx, endIdx = endIdx))
        }
    }

    fun closeTrimSheet() {
        _state.value.trimSheet?.frames?.forEach { if (!it.isRecycled) it.recycle() }
        _state.update { it.copy(trimSheet = null) }
    }

    fun applyTrimSheet(saveAsCopy: Boolean) {
        val ts = _state.value.trimSheet ?: return
        val file = File(ts.item.absolutePath)
        val tmp = File(exportsDir, "trimmed_${System.currentTimeMillis()}.${ts.item.extension}")
        val realStart = ts.sourceIndices.getOrElse(ts.startIdx) { ts.startIdx }
        val realEnd = ts.sourceIndices.getOrElse(ts.endIdx) { ts.endIdx }
        viewModelScope.launch {
            _state.update { it.copy(trimSheet = ts.copy(isSaving = true, statusText = "Trimming…")) }
            runCatching {
                MediaConverter.trimAnimatedFile(file, realStart, realEnd, tmp) { p ->
                    _state.update { s -> s.copy(trimSheet = s.trimSheet?.copy(statusText = p.stage)) }
                }
            }.onSuccess {
                withContext(Dispatchers.IO) {
                    if (saveAsCopy) {
                        libraryRepo.saveToLibrary(tmp, "${ts.item.stem}_trim", ts.item.folder, ts.item.extension)
                    } else {
                        val fmt = if (ts.item.extension == "gif") OutputFormat.GIF else OutputFormat.WEBP
                        libraryRepo.overwriteItem(ts.item.relativePath, tmp, fmt)
                    }
                }
                refreshLibrary()
                closeTrimSheet()
                showToast(if (saveAsCopy) "Saved trimmed copy" else "Trim applied")
            }.onFailure { err ->
                _state.update { it.copy(trimSheet = it.trimSheet?.copy(isSaving = false, statusText = "")) }
                showToast(err.message ?: "Trim failed")
            }
        }
    }

    private fun copyUriToCache(uri: Uri): File? {
        return runCatching {
            val cr = getApplication<Application>().contentResolver
            var displayName = "import_${System.currentTimeMillis()}"
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                }
            }
            val safeName = displayName.replace(Regex("""[^a-zA-Z0-9._-]+"""), "_")
            val ext = safeName.substringAfterLast(".", "").lowercase()
            val finalName = if (ext.isNotBlank()) safeName else {
                val mime = cr.getType(uri).orEmpty()
                val inferred = when {
                    mime.contains("mp4") -> "mp4"
                    mime.contains("webm") -> "webm"
                    mime.contains("webp") -> "webp"
                    mime.contains("gif") -> "gif"
                    mime.contains("png") -> "png"
                    else -> "jpg"
                }
                "$safeName.$inferred"
            }
            val outFile = File(importsDir, "${System.currentTimeMillis()}_$finalName")
            cr.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output -> input.copyTo(output) }
            } ?: return null
            outFile
        }.getOrNull()
    }
}
