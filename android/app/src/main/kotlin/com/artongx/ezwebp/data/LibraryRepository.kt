package com.artongx.ezwebp.data

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.artongx.ezwebp.core.OutputFormat
import com.artongx.ezwebp.core.WebpInspector
import org.json.JSONArray
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

data class LibraryItem(
    val relativePath: String, // e.g. "clip.webp" or "memes/clip.webp"
    val name: String,         // filename with extension
    val stem: String,         // filename without extension
    val folder: String,       // "" for Unsorted
    val extension: String,    // "webp" or "gif"
    val absolutePath: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val width: Int,
    val height: Int,
    val isFavorite: Boolean,
    val isAnimated: Boolean,
)

data class LibrarySnapshot(
    val items: List<LibraryItem>,
    val folders: List<String>,
    val favoritesCount: Int,
    val unsortedCount: Int,
)

/**
 * Folder-based Library repository backed by real directories and a synced `.favorites.json` file.
 * Accepts any [rootDir] so it can be unit-tested cleanly on the JVM without Robolectric.
 */
class LibraryRepository(val rootDir: File) {

    private val favoritesFile = File(rootDir, ".favorites.json")
    private val supportedExtensions = setOf("webp", "gif")

    init {
        rootDir.mkdirs()
    }

    fun scan(): LibrarySnapshot {
        rootDir.mkdirs()
        val favorites = loadFavorites()
        val folders = mutableListOf<String>()
        val items = mutableListOf<LibraryItem>()

        rootDir.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { entry ->
            when {
                entry.isDirectory && !entry.name.startsWith(".") -> {
                    folders += entry.name
                    entry.listFiles()?.forEach { f ->
                        if (isMediaFile(f)) {
                            items += toLibraryItem(f, entry.name, favorites)
                        }
                    }
                }
                isMediaFile(entry) -> {
                    items += toLibraryItem(entry, "", favorites)
                }
            }
        }

        val sorted = items.sortedByDescending { it.modifiedMs }
        return LibrarySnapshot(
            items = sorted,
            folders = folders.sortedBy { it.lowercase() },
            favoritesCount = sorted.count { it.isFavorite },
            unsortedCount = sorted.count { it.folder.isEmpty() },
        )
    }

    fun saveToLibrary(sourceFile: File, stem: String, folder: String, ext: String): LibraryItem {
        val cleanFolder = sanitizeFolder(folder)
        val cleanExt = ext.trimStart('.').lowercase().ifBlank { "webp" }
        val cleanStem = sanitizeStem(stem).ifBlank { "ezwebp_${System.currentTimeMillis()}" }
        val targetDir = if (cleanFolder.isEmpty()) rootDir else File(rootDir, cleanFolder)
        targetDir.mkdirs()

        val dest = uniqueFile(targetDir, cleanStem, cleanExt)
        sourceFile.copyTo(dest, overwrite = true)
        return toLibraryItem(dest, cleanFolder, loadFavorites())
    }

    /**
     * Overwrites an existing Library item in place (safely handling format switches between
     * `.webp` and `.gif` and keeping `.favorites.json` synced).
     */
    fun overwriteItem(relativePath: String, newFile: File, newFormat: OutputFormat): LibraryItem {
        val oldFile = resolveRelative(relativePath)
        val folder = folderOf(relativePath)
        val stem = oldFile.nameWithoutExtension
        val targetDir = oldFile.parentFile ?: rootDir
        targetDir.mkdirs()

        val target = File(targetDir, "$stem.${newFormat.ext}")
        val newRel = makeRelative(folder, target.name)
        val oldNorm = normalizeRel(relativePath)
        val newNorm = normalizeRel(newRel)

        if (target.absolutePath != oldFile.absolutePath) {
            newFile.copyTo(target, overwrite = true)
            if (oldFile.exists()) oldFile.delete()
            val favs = loadFavorites()
            if (favs.remove(oldNorm)) {
                favs.add(newNorm)
                saveFavorites(favs)
            }
        } else {
            val tmp = File(targetDir, ".${stem}.tmp")
            newFile.copyTo(tmp, overwrite = true)
            if (oldFile.exists()) oldFile.delete()
            tmp.renameTo(target)
        }
        target.setLastModified(System.currentTimeMillis())
        return toLibraryItem(target, folder, loadFavorites())
    }

    fun renameItem(relativePath: String, newStem: String): LibraryItem {
        val oldFile = resolveRelative(relativePath)
        require(oldFile.exists()) { "File not found" }
        val folder = folderOf(relativePath)
        val ext = oldFile.extension.lowercase()
        val cleanStem = sanitizeStem(newStem)
        require(cleanStem.isNotEmpty()) { "Name cannot be empty" }

        val targetDir = oldFile.parentFile ?: rootDir
        val candidate = File(targetDir, "$cleanStem.$ext")
        if (candidate.absolutePath.equals(oldFile.absolutePath, ignoreCase = false)) {
            return toLibraryItem(oldFile, folder, loadFavorites())
        }
        val dest = if (candidate.exists()) uniqueFile(targetDir, cleanStem, ext) else candidate
        check(oldFile.renameTo(dest)) { "Could not rename file" }

        val favs = loadFavorites()
        val oldNorm = normalizeRel(relativePath)
        val newNorm = normalizeRel(makeRelative(folder, dest.name))
        if (favs.remove(oldNorm)) {
            favs.add(newNorm)
            saveFavorites(favs)
        }
        return toLibraryItem(dest, folder, favs)
    }

    fun moveItems(relativePaths: List<String>, targetFolder: String): List<String> {
        val cleanFolder = sanitizeFolder(targetFolder)
        val targetDir = if (cleanFolder.isEmpty()) rootDir else File(rootDir, cleanFolder)
        targetDir.mkdirs()

        val favs = loadFavorites()
        var favsChanged = false
        val newPaths = mutableListOf<String>()

        for (rel in relativePaths) {
            val oldFile = resolveRelative(rel)
            if (!oldFile.exists()) continue
            if (folderOf(rel) == cleanFolder) {
                newPaths += normalizeRel(rel)
                continue
            }
            val dest = uniqueFile(targetDir, oldFile.nameWithoutExtension, oldFile.extension.lowercase())
            if (oldFile.renameTo(dest)) {
                val oldNorm = normalizeRel(rel)
                val newNorm = normalizeRel(makeRelative(cleanFolder, dest.name))
                newPaths += newNorm
                if (favs.remove(oldNorm)) {
                    favs.add(newNorm)
                    favsChanged = true
                }
            }
        }
        if (favsChanged) saveFavorites(favs)
        return newPaths
    }

    fun deleteItems(relativePaths: List<String>): Int {
        val favs = loadFavorites()
        var favsChanged = false
        var deleted = 0
        for (rel in relativePaths) {
            val file = resolveRelative(rel)
            if (file.exists() && file.delete()) {
                deleted++
                if (favs.remove(normalizeRel(rel))) {
                    favsChanged = true
                }
            }
        }
        if (favsChanged) saveFavorites(favs)
        return deleted
    }

    fun createFolder(name: String): String {
        val clean = sanitizeFolder(name)
        require(clean.isNotEmpty()) { "Folder name cannot be empty" }
        val dir = File(rootDir, clean)
        dir.mkdirs()
        return clean
    }

    fun renameFolder(oldName: String, newName: String): String {
        val cleanOld = sanitizeFolder(oldName)
        val cleanNew = sanitizeFolder(newName)
        require(cleanOld.isNotEmpty() && cleanNew.isNotEmpty()) { "Folder name cannot be empty" }
        val oldDir = File(rootDir, cleanOld)
        require(oldDir.isDirectory) { "Folder not found" }
        val newDir = File(rootDir, cleanNew)
        require(!newDir.exists() || cleanOld == cleanNew) { "A folder with that name already exists" }
        if (cleanOld != cleanNew) {
            check(oldDir.renameTo(newDir)) { "Could not rename folder" }
            val favs = loadFavorites()
            val updated = favs.map { path ->
                if (path.startsWith("$cleanOld/")) "$cleanNew/${path.removePrefix("$cleanOld/")}" else path
            }.toMutableSet()
            if (updated != favs) saveFavorites(updated)
        }
        return cleanNew
    }

    fun deleteFolder(name: String, keepItemsInUnsorted: Boolean = true) {
        val clean = sanitizeFolder(name)
        if (clean.isEmpty()) return
        val dir = File(rootDir, clean)
        if (!dir.isDirectory) return

        val favs = loadFavorites()
        var favsChanged = false

        if (keepItemsInUnsorted) {
            dir.listFiles()?.forEach { f ->
                if (f.isFile) {
                    val dest = uniqueFile(rootDir, f.nameWithoutExtension, f.extension.lowercase())
                    val oldNorm = normalizeRel("$clean/${f.name}")
                    if (f.renameTo(dest)) {
                        if (favs.remove(oldNorm)) {
                            favs.add(normalizeRel(dest.name))
                            favsChanged = true
                        }
                    }
                }
            }
            dir.delete()
        } else {
            val iterator = favs.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().startsWith("$clean/")) {
                    iterator.remove()
                    favsChanged = true
                }
            }
            dir.deleteRecursively()
        }
        if (favsChanged) saveFavorites(favs)
    }

    fun toggleFavorite(relativePath: String): Boolean {
        val norm = normalizeRel(relativePath)
        val favs = loadFavorites()
        val nowFav = if (favs.contains(norm)) {
            favs.remove(norm)
            false
        } else {
            favs.add(norm)
            true
        }
        saveFavorites(favs)
        return nowFav
    }

    fun resolveRelative(relativePath: String): File {
        val norm = normalizeRel(relativePath)
        val f = File(rootDir, norm).canonicalFile
        val rootCanonical = rootDir.canonicalFile
        require(f.path.startsWith(rootCanonical.path)) { "Invalid library path" }
        return f
    }

    private fun toLibraryItem(file: File, folder: String, favorites: Set<String>): LibraryItem {
        val rel = makeRelative(folder, file.name)
        val ext = file.extension.lowercase()
        var w = 0
        var h = 0
        var anim = false
        try {
            if (ext == "webp") {
                val info = WebpInspector.inspect(file.readBytes())
                w = info.width
                h = info.height
                anim = info.isAnimated
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                w = bounds.outWidth.coerceAtLeast(0)
                h = bounds.outHeight.coerceAtLeast(0)
                anim = ext == "gif"
            }
        } catch (_: Throwable) {
            // Keep safe defaults on corrupt or unreadable header
        }
        return LibraryItem(
            relativePath = rel,
            name = file.name,
            stem = file.nameWithoutExtension,
            folder = folder,
            extension = ext,
            absolutePath = file.absolutePath,
            sizeBytes = file.length(),
            modifiedMs = file.lastModified(),
            width = w,
            height = h,
            isFavorite = favorites.contains(normalizeRel(rel)),
            isAnimated = anim,
        )
    }

    private fun loadFavorites(): MutableSet<String> {
        if (!favoritesFile.exists()) return mutableSetOf()
        return runCatching {
            val arr = JSONArray(favoritesFile.readText())
            val set = mutableSetOf<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotBlank()) set += normalizeRel(s)
            }
            set
        }.getOrDefault(mutableSetOf())
    }

    private fun saveFavorites(favs: Set<String>) {
        val arr = JSONArray()
        favs.sorted().forEach { arr.put(it) }
        favoritesFile.writeText(arr.toString(2))
    }

    private fun isMediaFile(file: File): Boolean =
        file.isFile && !file.name.startsWith(".") && file.extension.lowercase() in supportedExtensions

    private fun folderOf(relativePath: String): String {
        val norm = normalizeRel(relativePath)
        val idx = norm.lastIndexOf('/')
        return if (idx <= 0) "" else norm.substring(0, idx)
    }

    private fun makeRelative(folder: String, fileName: String): String =
        if (folder.isEmpty()) fileName else "$folder/$fileName"

    private fun normalizeRel(path: String): String =
        path.replace('\\', '/').trim('/').replace(Regex("/+"), "/")

    private fun sanitizeFolder(raw: String): String =
        raw.trim().replace(Regex("""[\\/:*?"<>|]+"""), "_").trim('.', ' ')

    private fun sanitizeStem(raw: String): String =
        raw.trim().replace(Regex("""[\\/:*?"<>|]+"""), "_").trim('.', ' ').take(80)

    private fun uniqueFile(dir: File, stem: String, ext: String): File {
        var candidate = File(dir, "$stem.$ext")
        var n = 2
        while (candidate.exists()) {
            candidate = File(dir, "${stem}_$n.$ext")
            n++
        }
        return candidate
    }

    enum class MediaExportBucket { VIDEO, IMAGE, DOWNLOAD }

    companion object {
        fun detectOriginalMimeAndBucket(extension: String): Pair<String, MediaExportBucket> =
            when (extension.lowercase().trimStart('.')) {
                "mp4", "m4v" -> "video/mp4" to MediaExportBucket.VIDEO
                "webm" -> "video/webm" to MediaExportBucket.VIDEO
                "mov" -> "video/quicktime" to MediaExportBucket.VIDEO
                "mkv" -> "video/x-matroska" to MediaExportBucket.VIDEO
                "3gp" -> "video/3gpp" to MediaExportBucket.VIDEO
                "avi" -> "video/x-msvideo" to MediaExportBucket.VIDEO
                "gif" -> "image/gif" to MediaExportBucket.IMAGE
                "webp" -> "image/webp" to MediaExportBucket.IMAGE
                "png" -> "image/png" to MediaExportBucket.IMAGE
                "jpg", "jpeg" -> "image/jpeg" to MediaExportBucket.IMAGE
                "bmp" -> "image/bmp" to MediaExportBucket.IMAGE
                else -> "application/octet-stream" to MediaExportBucket.DOWNLOAD
            }

        /**
         * Exports the original loaded source file (e.g. MP4, GIF, PNG, WebP) without converting.
         * Returns the destination folder label on success, or null on failure.
         */
        fun exportOriginalMedia(context: Context, file: File): String? {
            if (!file.exists()) return null
            val (mime, bucket) = detectOriginalMimeAndBucket(file.extension)
            return runCatching {
                val resolver = context.contentResolver
                val (collectionUri, relDir) = when (bucket) {
                    MediaExportBucket.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies/EzWEBP"
                    MediaExportBucket.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "Pictures/EzWEBP"
                    MediaExportBucket.DOWNLOAD -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI to "Download/EzWEBP"
                        } else {
                            return@runCatching null
                        }
                    }
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                }
                val uri = resolver.insert(collectionUri, values) ?: return@runCatching null
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(file).use { input -> input.copyTo(out) }
                } ?: return@runCatching null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
                relDir
            }.getOrNull()
        }

        fun defaultRoot(context: Context): File {
            val externalBase = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
            if (externalBase != null) {
                val candidate = File(externalBase, "EzWEBP")
                val writable = runCatching {
                    candidate.mkdirs()
                    val probe = File(candidate, ".write_probe")
                    probe.writeText("ok")
                    val ok = probe.exists()
                    probe.delete()
                    ok
                }.getOrDefault(false)
                if (writable) return candidate
            }
            return File(context.filesDir, "EzWEBP").also { it.mkdirs() }
        }

        fun exportToGallery(context: Context, file: File, folder: String): Boolean {
            return runCatching {
                val ext = file.extension.lowercase()
                val mime = if (ext == "gif") "image/gif" else "image/webp"
                val relDir = if (folder.isBlank()) "Pictures/EzWEBP" else "Pictures/EzWEBP/$folder"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, relDir)
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return@runCatching false
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(file).use { input -> input.copyTo(out) }
                } ?: return@runCatching false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
                true
            }.getOrDefault(false)
        }

        private fun stageShareFile(context: Context, file: File): File {
            val exportsDir = File(context.cacheDir, "exports").also { it.mkdirs() }
            val staged = File(exportsDir, file.name)
            if (staged.absolutePath != file.absolutePath) {
                FileInputStream(file).use { input ->
                    FileOutputStream(staged).use { output -> input.copyTo(output) }
                }
            }
            return staged
        }

        fun shareFile(context: Context, file: File) {
            val staged = stageShareFile(context, file)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", staged)
            val mime = if (file.extension.equals("gif", true)) "image/gif" else "image/webp"
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(intent, "Share ${file.extension.uppercase()}")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }

        fun copyFileToClipboard(context: Context, file: File): Boolean {
            return runCatching {
                val staged = stageShareFile(context, file)
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", staged)
                val clip = ClipData.newUri(context.contentResolver, file.name, uri)
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(clip)
                true
            }.getOrDefault(false)
        }
    }
}
