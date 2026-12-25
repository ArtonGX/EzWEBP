package com.artongx.ezwebp.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.max

data class ChangelogSection(
    val version: String,
    val title: String,
    val bullets: List<String>,
    val isFeatureRelease: Boolean,
)

data class UpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val releaseName: String,
    val releaseUrl: String,
    val apkDownloadUrl: String?,
    val notes: String,
    val updateAvailable: Boolean,
)

object UpdateChecker {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun compareSemver(a: String, b: String): Int {
        val pa = parseParts(a)
        val pb = parseParts(b)
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    private fun parseParts(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        return cleaned.split(".")
            .map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
    }

    fun parseChangelogSections(markdown: String): List<ChangelogSection> {
        val headerRegex = Regex("""^##\s+v?([0-9]+(?:\.[0-9]+)*)[^\n]*$""", RegexOption.MULTILINE)
        val matches = headerRegex.findAll(markdown).toList()
        if (matches.isEmpty()) return emptyList()

        return matches.mapIndexed { idx, match ->
            val version = match.groupValues[1]
            val start = match.range.last + 1
            val end = if (idx + 1 < matches.size) matches[idx + 1].range.first else markdown.length
            val body = markdown.substring(start, end).trim()
            val bullets = body.lines()
                .map { it.trim() }
                .filter { it.startsWith("- ") || it.startsWith("* ") }
                .map { it.removePrefix("- ").removePrefix("* ").trim() }
            val hasFeature = body.contains("What's New", ignoreCase = true) ||
                body.contains("Initial Release", ignoreCase = true) ||
                body.contains("feat", ignoreCase = true)
            val title = when {
                body.contains("What's New", ignoreCase = true) -> "What's New"
                body.contains("Initial Release", ignoreCase = true) -> "Initial Release"
                else -> "Fixes & Polish"
            }
            ChangelogSection(
                version = version,
                title = title,
                bullets = bullets,
                isFeatureRelease = hasFeature,
            )
        }
    }

    fun getChangelogForVersion(markdown: String, version: String): ChangelogSection? {
        val target = version.trim().removePrefix("v").removePrefix("V")
        return parseChangelogSections(markdown).firstOrNull {
            compareSemver(it.version, target) == 0
        }
    }

    fun isFeatureRelease(previousVersion: String, currentVersion: String, section: ChangelogSection?): Boolean {
        if (previousVersion.isBlank()) return false
        if (compareSemver(currentVersion, previousVersion) <= 0) return false
        val prevParts = parseParts(previousVersion)
        val currParts = parseParts(currentVersion)
        val majorMinorBumped = (currParts.getOrElse(0) { 0 } > prevParts.getOrElse(0) { 0 }) ||
            (currParts.getOrElse(1) { 0 } > prevParts.getOrElse(1) { 0 })
        return majorMinorBumped || (section?.isFeatureRelease == true)
    }

    fun pickLatestAndroidRelease(
        rawJson: String,
        currentVersion: String,
        repo: String,
    ): UpdateInfo {
        val trimmed = rawJson.trim()
        val list = mutableListOf<JSONObject>()
        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { list.add(it) }
            }
        } else if (trimmed.startsWith("{")) {
            list.add(JSONObject(trimmed))
        }

        var bestInfo: UpdateInfo? = null
        var bestVersion = ""
        for (json in list) {
            if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) continue
            val tag = json.optString("tag_name", "").trim()
            val latest = tag.removePrefix("v").removePrefix("V")
            if (latest.isBlank()) continue

            var apkUrl: String? = null
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url", "").ifBlank { null }
                        break
                    }
                }
            }
            if (apkUrl.isNullOrBlank()) continue

            if (bestInfo == null || compareSemver(latest, bestVersion) > 0) {
                bestVersion = latest
                bestInfo = UpdateInfo(
                    currentVersion = currentVersion,
                    latestVersion = latest,
                    releaseName = json.optString("name", tag.ifBlank { "Latest" }),
                    releaseUrl = json.optString("html_url", "https://github.com/$repo/releases"),
                    apkDownloadUrl = apkUrl,
                    notes = json.optString("body", "").trim(),
                    updateAvailable = compareSemver(latest, currentVersion) > 0,
                )
            }
        }

        return bestInfo ?: UpdateInfo(
            currentVersion = currentVersion,
            latestVersion = currentVersion,
            releaseName = "",
            releaseUrl = "https://github.com/$repo/releases",
            apkDownloadUrl = null,
            notes = "",
            updateAvailable = false,
        )
    }

    suspend fun checkForUpdates(
        repo: String,
        currentVersion: String,
    ): Result<UpdateInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://api.github.com/repos/$repo/releases?per_page=15"
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "EzWEBP-Android/$currentVersion")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("GitHub returned HTTP ${response.code}")
                }
                val raw = response.body?.string().orEmpty()
                pickLatestAndroidRelease(raw, currentVersion, repo)
            }
        }
    }

    suspend fun downloadApk(
        url: String,
        destFile: File,
        onProgress: (Float) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            destFile.parentFile?.mkdirs()
            val tmpFile = File(destFile.parentFile, "${destFile.name}.part")
            val downloadClient = httpClient.newBuilder()
                .followRedirects(true)
                .followSslRedirects(true)
                .readTimeout(90, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "EzWEBP-Android")
                .build()
            downloadClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) error("Download failed (HTTP ${res.code})")
                val body = res.body ?: error("Empty APK response")
                val total = max(1L, body.contentLength())
                val hasLength = body.contentLength() > 0L
                body.byteStream().use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        var copied = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            copied += read
                            val frac = if (hasLength) (copied.toFloat() / total).coerceIn(0f, 1f) else 0.5f
                            onProgress(frac)
                        }
                    }
                }
            }
            if (destFile.exists()) destFile.delete()
            check(tmpFile.renameTo(destFile)) { "Could not finalize update APK" }
            destFile
        }
    }
}
