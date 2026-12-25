package com.artongx.ezwebp.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.max

data class MediaClipOption(
    val title: String,
    val url: String,
    val extension: String,
    val thumbnailUrl: String? = null,
    val isGif: Boolean = false,
)

sealed class ResolveResult {
    data class Ready(val file: File, val title: String) : ResolveResult()
    data class MultipleClips(val title: String, val clips: List<MediaClipOption>) : ResolveResult()
}

/**
 * Downloads videos, GIFs, and images from X / Twitter (via fxtwitter API), Reddit,
 * OpenGraph-enabled sites (Giphy, Tenor, etc.), and direct media URLs.
 */
object MediaDownloader {
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private val tweetIdRegex = Regex("""(?:x\.com|twitter\.com|fxtwitter\.com|vxtwitter\.com|fixupx\.com|fixvx\.com)/(?:[^/]+/)?status/(\d+)""", RegexOption.IGNORE_CASE)
    private val redditRegex = Regex("""(?:reddit\.com|redd\.it)""", RegexOption.IGNORE_CASE)
    private val ogVideoRegex = Regex("""<meta[^>]+property=["']og:video(?::url|:secure_url)?["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val ogImageRegex = Regex("""<meta[^>]+property=["']og:image(?::url|:secure_url)?["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    fun extractFirstUrl(text: String): String? {
        val urlRegex = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
        return urlRegex.find(text)?.value?.trimEnd('.', ',', ')', ']', '"', '\'')
    }

    suspend fun resolveAndDownload(
        rawUrl: String,
        destDir: File,
        onProgress: (String, Float) -> Unit = { _, _ -> },
    ): Result<ResolveResult> = withContext(Dispatchers.IO) {
        runCatching {
            destDir.mkdirs()
            val url = extractFirstUrl(rawUrl.trim())
                ?: error("Paste a valid http:// or https:// link")

            val tweetMatch = tweetIdRegex.find(url)
            if (tweetMatch != null) {
                return@runCatching resolveXPost(tweetMatch.groupValues[1], destDir, onProgress)
            }

            if (redditRegex.containsMatchIn(url)) {
                return@runCatching resolveReddit(url, destDir, onProgress)
            }

            resolveDirectOrOpenGraph(url, destDir, onProgress)
        }
    }

    suspend fun downloadClip(
        clip: MediaClipOption,
        destDir: File,
        onProgress: (String, Float) -> Unit = { _, _ -> },
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            destDir.mkdirs()
            val stem = sanitizeName(clip.title).ifBlank { "ezwebp_${System.currentTimeMillis()}" }
            val outFile = File(destDir, "${stem}_${System.currentTimeMillis()}.${clip.extension}")
            streamToFile(clip.url, outFile, onProgress)
            outFile
        }
    }

    private fun resolveXPost(
        tweetId: String,
        destDir: File,
        onProgress: (String, Float) -> Unit,
    ): ResolveResult {
        onProgress("Fetching X / Twitter post…", 0.1f)
        val req = Request.Builder()
            .url("https://api.fxtwitter.com/status/$tweetId")
            .header("User-Agent", "EzWEBP-Android/1.2")
            .header("Accept", "application/json")
            .build()

        val body = client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) error("Could not fetch post (HTTP ${res.code})")
            res.body?.string().orEmpty()
        }

        val json = JSONObject(body)
        val tweet = json.optJSONObject("tweet") ?: error("Post contained no accessible media")
        val mediaObj = tweet.optJSONObject("media") ?: error("No video, GIF, or image found in this post")
        val author = tweet.optJSONObject("author")?.optString("screen_name").orEmpty()
        val baseTitle = if (author.isNotBlank()) "${author}_$tweetId" else "x_$tweetId"

        val clips = mutableListOf<MediaClipOption>()
        val videos = mediaObj.optJSONArray("videos")
        if (videos != null) {
            for (i in 0 until videos.length()) {
                val v = videos.optJSONObject(i) ?: continue
                var mediaUrl = v.optString("url", "")
                val variants = v.optJSONArray("variants")
                if (variants != null) {
                    var bestBitrate = -1L
                    for (vi in 0 until variants.length()) {
                        val variant = variants.optJSONObject(vi) ?: continue
                        val ct = variant.optString("content_type", "").lowercase()
                        val vUrl = variant.optString("url", "")
                        val br = variant.optLong("bitrate", 0L)
                        if (ct.contains("mp4") && vUrl.startsWith("https://") && br >= bestBitrate) {
                            bestBitrate = br
                            mediaUrl = vUrl
                        }
                    }
                }
                if (mediaUrl.isBlank()) continue
                val isGif = v.optString("type", "").equals("gif", ignoreCase = true)
                val thumb = v.optString("thumbnail_url", "").ifBlank { null }
                val suffix = if (videos.length() > 1) "_${i + 1}" else ""
                clips += MediaClipOption(
                    title = "$baseTitle$suffix",
                    url = mediaUrl,
                    extension = "mp4",
                    thumbnailUrl = thumb,
                    isGif = isGif,
                )
            }
        }

        if (clips.isEmpty()) {
            val all = mediaObj.optJSONArray("all")
            if (all != null) {
                for (i in 0 until all.length()) {
                    val m = all.optJSONObject(i) ?: continue
                    val mediaUrl = m.optString("url", "").ifBlank { continue }
                    val type = m.optString("type", "photo").lowercase()
                    val ext = when {
                        type.contains("video") || type.contains("gif") -> "mp4"
                        mediaUrl.contains(".png", true) -> "png"
                        mediaUrl.contains(".webp", true) -> "webp"
                        else -> "jpg"
                    }
                    clips += MediaClipOption(
                        title = if (all.length() > 1) "${baseTitle}_${i + 1}" else baseTitle,
                        url = mediaUrl,
                        extension = ext,
                        thumbnailUrl = m.optString("thumbnail_url", "").ifBlank { null },
                        isGif = type.contains("gif"),
                    )
                }
            }
        }

        if (clips.isEmpty()) {
            error("No downloadable video or GIF found in this post")
        }

        if (clips.size > 1) {
            return ResolveResult.MultipleClips(baseTitle, clips)
        }

        val single = clips.first()
        val outFile = File(destDir, "${sanitizeName(single.title)}.${single.extension}")
        streamToFile(single.url, outFile, onProgress)
        return ResolveResult.Ready(outFile, single.title)
    }

    private fun resolveReddit(
        url: String,
        destDir: File,
        onProgress: (String, Float) -> Unit,
    ): ResolveResult {
        onProgress("Fetching Reddit post…", 0.1f)
        val cleanUrl = url.substringBefore("?").trimEnd('/')
        val jsonUrl = if (cleanUrl.endsWith(".json")) cleanUrl else "$cleanUrl.json"
        val req = Request.Builder()
            .url(jsonUrl)
            .header("User-Agent", "EzWEBP-Android/1.2")
            .build()

        val raw = client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                return resolveDirectOrOpenGraph(url, destDir, onProgress)
            }
            res.body?.string().orEmpty()
        }

        val arr = org.json.JSONArray(raw)
        val postData = arr.optJSONObject(0)
            ?.optJSONObject("data")
            ?.optJSONArray("children")
            ?.optJSONObject(0)
            ?.optJSONObject("data")
            ?: return resolveDirectOrOpenGraph(url, destDir, onProgress)

        val title = sanitizeName(postData.optString("title", "reddit_clip")).take(48).ifBlank { "reddit_clip" }
        val fallbackUrl = postData.optJSONObject("secure_media")
            ?.optJSONObject("reddit_video")
            ?.optString("fallback_url", "")
            ?.takeIf { it.isNotBlank() }
            ?: postData.optJSONObject("preview")
                ?.optJSONObject("reddit_video_preview")
                ?.optString("fallback_url", "")
                ?.takeIf { it.isNotBlank() }
            ?: postData.optString("url_overridden_by_dest", "").takeIf {
                it.endsWith(".gif", true) || it.endsWith(".mp4", true) || it.endsWith(".webp", true)
            }

        if (fallbackUrl == null) {
            return resolveDirectOrOpenGraph(url, destDir, onProgress)
        }

        val cleanMediaUrl = fallbackUrl.replace("&amp;", "&")
        val ext = guessExt(cleanMediaUrl, "mp4")
        val outFile = File(destDir, "${title}_${System.currentTimeMillis()}.$ext")
        streamToFile(cleanMediaUrl, outFile, onProgress)
        return ResolveResult.Ready(outFile, title)
    }

    private fun resolveDirectOrOpenGraph(
        url: String,
        destDir: File,
        onProgress: (String, Float) -> Unit,
    ): ResolveResult {
        onProgress("Connecting…", 0.1f)
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()

        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) error("Server returned HTTP ${res.code}")
            val contentType = res.header("Content-Type").orEmpty().lowercase()
            val body = res.body ?: error("Empty response")

            if (contentType.startsWith("video/") || contentType.startsWith("image/")) {
                val ext = extensionFromMimeOrUrl(contentType, url)
                val stem = sanitizeName(url.substringAfterLast("/").substringBefore("?").substringBeforeLast("."))
                    .ifBlank { "ezwebp_${System.currentTimeMillis()}" }
                val outFile = File(destDir, "${stem}_${System.currentTimeMillis()}.$ext")
                writeBodyWithProgress(body, outFile, onProgress)
                return ResolveResult.Ready(outFile, stem)
            }

            // Parse OpenGraph meta tags for HTML pages (Giphy, Tenor, generic pages)
            val html = body.string()
            val mediaUrl = ogVideoRegex.find(html)?.groupValues?.get(1)
                ?: ogImageRegex.find(html)?.groupValues?.get(1)
                ?: error("No direct video or GIF found at this link. Try copying the direct media URL.")
            val unescaped = mediaUrl.replace("&amp;", "&")
            val ext = guessExt(unescaped, if (ogVideoRegex.containsMatchIn(html)) "mp4" else "gif")
            val outFile = File(destDir, "clip_${System.currentTimeMillis()}.$ext")
            streamToFile(unescaped, outFile, onProgress)
            return ResolveResult.Ready(outFile, outFile.nameWithoutExtension)
        }
    }

    private fun streamToFile(url: String, outFile: File, onProgress: (String, Float) -> Unit) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) error("Download failed (HTTP ${res.code})")
            val body = res.body ?: error("Empty media response")
            writeBodyWithProgress(body, outFile, onProgress)
        }
    }

    private fun writeBodyWithProgress(
        body: okhttp3.ResponseBody,
        outFile: File,
        onProgress: (String, Float) -> Unit,
    ) {
        val total = max(1L, body.contentLength())
        val hasLength = body.contentLength() > 0L
        body.byteStream().use { input ->
            FileOutputStream(outFile).use { output ->
                val buf = ByteArray(16 * 1024)
                var copied = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    copied += read
                    val frac = if (hasLength) (copied.toFloat() / total).coerceIn(0.1f, 0.99f) else 0.5f
                    onProgress("Downloading… ${ConvertMath.formatFileSize(copied)}", frac)
                }
            }
        }
    }

    private fun extensionFromMimeOrUrl(mime: String, url: String): String = when {
        mime.contains("webp") -> "webp"
        mime.contains("gif") -> "gif"
        mime.contains("png") -> "png"
        mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
        mime.contains("webm") -> "webm"
        mime.contains("mp4") -> "mp4"
        else -> guessExt(url, "mp4")
    }

    private fun guessExt(url: String, fallback: String): String {
        val clean = url.substringBefore("?").lowercase()
        return when {
            clean.endsWith(".webp") -> "webp"
            clean.endsWith(".gif") -> "gif"
            clean.endsWith(".webm") -> "webm"
            clean.endsWith(".mp4") -> "mp4"
            clean.endsWith(".mov") -> "mov"
            clean.endsWith(".png") -> "png"
            clean.endsWith(".jpg") || clean.endsWith(".jpeg") -> "jpg"
            else -> fallback
        }
    }

    private fun sanitizeName(raw: String): String {
        return raw.replace(Regex("""[^a-zA-Z0-9._-]+"""), "_")
            .trim('_', '.', '-')
            .take(48)
    }
}
