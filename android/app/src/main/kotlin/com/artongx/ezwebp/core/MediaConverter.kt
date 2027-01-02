package com.artongx.ezwebp.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Android media inspection, frame decoding, cropping, resizing, optimization, and
 * animated WebP / GIF encoding engine.
 */
object MediaConverter {

    data class TrimPreviewData(
        val frames: List<Bitmap>,
        val sourceIndices: List<Int>,
        val totalSourceFrames: Int,
    )

    private data class DecodedBitmapFrame(
        val bitmap: Bitmap,
        val durationMs: Int,
    )

    private val clearPaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    /** Draws an extracted WebP ANMF frame onto [canvas], clearing its sub-rect first when non-blending. */
    private fun drawWebpFrame(canvas: Canvas, decoded: Bitmap, frame: WebpInspector.ExtractedFrame) {
        if (!frame.blendAlpha) {
            canvas.drawRect(
                frame.x.toFloat(),
                frame.y.toFloat(),
                (frame.x + frame.width).toFloat(),
                (frame.y + frame.height).toFloat(),
                clearPaint,
            )
        }
        canvas.drawBitmap(decoded, frame.x.toFloat(), frame.y.toFloat(), null)
    }

    /** Disposes the sub-rect AFTER the composited frame has been captured/compressed. */
    private fun disposeWebpFrame(canvas: Canvas, frame: WebpInspector.ExtractedFrame) {
        if (frame.disposeToBackground) {
            canvas.drawRect(
                frame.x.toFloat(),
                frame.y.toFloat(),
                (frame.x + frame.width).toFloat(),
                (frame.y + frame.height).toFloat(),
                clearPaint,
            )
        }
    }

    /** Decodes a static image honoring EXIF orientation (returns software ARGB_8888 bitmap). */
    private fun decodeStaticBitmap(file: File): Bitmap {
        return runCatching {
            val source = ImageDecoder.createSource(file)
            ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
            }
        }.getOrElse {
            BitmapFactory.decodeFile(file.absolutePath)
                ?: error("Could not decode image")
        }
    }

    suspend fun inspect(file: File): MediaInfo = withContext(Dispatchers.IO) {
        val ext = file.extension.lowercase()
        val sizeBytes = file.length()
        when (ext) {
            "mp4", "webm", "mov", "mkv", "m4v", "3gp", "avi" -> inspectVideo(file, sizeBytes)
            "webp" -> inspectWebp(file, sizeBytes)
            "gif" -> inspectGif(file, sizeBytes)
            else -> inspectStaticImage(file, sizeBytes)
        }
    }

    suspend fun inspectSequence(files: List<File>): MediaInfo = withContext(Dispatchers.IO) {
        require(files.isNotEmpty()) { "No images selected" }
        if (files.size == 1) return@withContext inspect(files.first())
        val first = inspectStaticImage(files.first(), files.sumOf { it.length() })
        first.copy(
            name = "${files.size} images",
            kind = MediaKind.IMAGE_SEQUENCE,
            fps = 4.0,
            durationSec = files.size / 4.0,
            frameCount = files.size,
            isAnimated = true,
        )
    }

    internal fun setRetrieverSource(retriever: MediaMetadataRetriever, file: File) {
        val ok = runCatching {
            FileInputStream(file).use { retriever.setDataSource(it.fd) }
        }.isSuccess
        if (!ok) {
            retriever.setDataSource(file.absolutePath)
        }
    }

    private fun inspectVideo(file: File, sizeBytes: Long): MediaInfo {
        val retriever = MediaMetadataRetriever()
        var rawW: Int? = null
        var rawH: Int? = null
        var rot: Int? = null
        var durationMs: Long? = null
        var frameCountMeta = 0
        var captureFps: Double? = null
        try {
            runCatching {
                setRetrieverSource(retriever, file)
                rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                frameCountMeta = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: 0
                captureFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull()
            }
        } finally {
            runCatching { retriever.release() }
        }

        if ((rawW ?: 0) <= 0 || (rawH ?: 0) <= 0 || (durationMs ?: 0L) <= 0L) {
            val extractor = MediaExtractor()
            try {
                val fdOk = runCatching {
                    FileInputStream(file).use { extractor.setDataSource(it.fd) }
                }.isSuccess
                if (!fdOk) extractor.setDataSource(file.absolutePath)
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("video/")) {
                        if ((rawW ?: 0) <= 0 && fmt.containsKey(MediaFormat.KEY_WIDTH)) {
                            rawW = fmt.getInteger(MediaFormat.KEY_WIDTH)
                        }
                        if ((rawH ?: 0) <= 0 && fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                            rawH = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                        }
                        if (rot == null && fmt.containsKey(MediaFormat.KEY_ROTATION)) {
                            rot = fmt.getInteger(MediaFormat.KEY_ROTATION)
                        }
                        if ((durationMs ?: 0L) <= 0L && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                            durationMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                        }
                        if (captureFps == null && fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                            captureFps = fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble()
                        }
                        break
                    }
                }
            } catch (_: Throwable) {
                // Fall through to pure-Kotlin Mp4Demuxer below
            } finally {
                runCatching { extractor.release() }
            }
        }

        if ((rawW ?: 0) <= 0 || (rawH ?: 0) <= 0 || (durationMs ?: 0L) <= 0L) {
            val parsed = Mp4Demuxer.parse(file)
            if (parsed != null) {
                if ((rawW ?: 0) <= 0) rawW = parsed.width
                if ((rawH ?: 0) <= 0) rawH = parsed.height
                if (rot == null) rot = parsed.rotationDegrees
                if ((durationMs ?: 0L) <= 0L) durationMs = (parsed.durationSec * 1000.0).toLong()
                if (frameCountMeta <= 0) frameCountMeta = parsed.samples.size
                if (captureFps == null) captureFps = parsed.fps
            }
        }

        val resolvedW = rawW?.takeIf { it > 0 } ?: 640
        val resolvedH = rawH?.takeIf { it > 0 } ?: 360
        val resolvedRot = rot ?: 0
        val w = if (resolvedRot == 90 || resolvedRot == 270) resolvedH else resolvedW
        val h = if (resolvedRot == 90 || resolvedRot == 270) resolvedW else resolvedH
        val durationSec = max(0.1, (durationMs?.takeIf { it > 0L } ?: 1000L) / 1000.0)
        val fps = if (frameCountMeta > 0 && durationSec > 0.05) {
            (frameCountMeta / durationSec).coerceIn(1.0, 120.0)
        } else {
            captureFps?.takeIf { it in 1.0..120.0 } ?: 30.0
        }
        val estFrames = if (frameCountMeta > 0) frameCountMeta else max(1, (durationSec * fps).roundToInt())
        return MediaInfo(
            path = file.absolutePath,
            name = file.name,
            kind = MediaKind.VIDEO,
            width = max(1, w),
            height = max(1, h),
            fps = fps,
            durationSec = durationSec,
            frameCount = estFrames,
            fileSizeBytes = sizeBytes,
            isAnimated = true,
        )
    }

    private fun inspectWebp(file: File, sizeBytes: Long): MediaInfo {
        val bytes = file.readBytes()
        val info = WebpInspector.inspect(bytes)
        return MediaInfo(
            path = file.absolutePath,
            name = file.name,
            kind = if (info.isAnimated) MediaKind.ANIMATED_WEBP else MediaKind.STATIC_IMAGE,
            width = info.width,
            height = info.height,
            fps = if (info.isAnimated) info.fps else 0.0,
            durationSec = if (info.isAnimated) info.totalDurationSec else 0.0,
            frameCount = info.frameCount,
            fileSizeBytes = sizeBytes,
            isAnimated = info.isAnimated,
        )
    }

    private fun inspectGif(file: File, sizeBytes: Long): MediaInfo {
        val decoded = GifFrameDecoder.decode(file.readBytes(), maxFrames = 600)
        val isAnim = decoded.frames.size > 1
        return MediaInfo(
            path = file.absolutePath,
            name = file.name,
            kind = if (isAnim) MediaKind.ANIMATED_GIF else MediaKind.STATIC_IMAGE,
            width = max(1, decoded.width),
            height = max(1, decoded.height),
            fps = if (isAnim) decoded.fps else 0.0,
            durationSec = if (isAnim) decoded.totalDurationSec else 0.0,
            frameCount = max(1, decoded.frames.size),
            fileSizeBytes = sizeBytes,
            isAnimated = isAnim,
        )
    }

    private fun inspectStaticImage(file: File, sizeBytes: Long): MediaInfo {
        var width = 0
        var height = 0
        runCatching {
            val bmp = decodeStaticBitmap(file)
            width = bmp.width
            height = bmp.height
            bmp.recycle()
        }
        if (width <= 0 || height <= 0) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            width = bounds.outWidth
            height = bounds.outHeight
        }
        return MediaInfo(
            path = file.absolutePath,
            name = file.name,
            kind = MediaKind.STATIC_IMAGE,
            width = max(1, width),
            height = max(1, height),
            fps = 0.0,
            durationSec = 0.0,
            frameCount = 1,
            fileSizeBytes = sizeBytes,
            isAnimated = false,
        )
    }

    suspend fun extractPreviewFrame(
        file: File,
        timeMs: Long = 0L,
        exact: Boolean = true,
    ): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val ext = file.extension.lowercase()
            when (ext) {
                "mp4", "webm", "mov", "mkv", "m4v", "3gp", "avi" -> {
                    val retriever = MediaMetadataRetriever()
                    val fromRetriever = try {
                        setRetrieverSource(retriever, file)
                        val us = max(0L, timeMs) * 1000L
                        val primaryOpt = if (exact) {
                            MediaMetadataRetriever.OPTION_CLOSEST
                        } else {
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                        }
                        runCatching {
                            retriever.getScaledFrameAtTime(us, primaryOpt, 720, 720)
                        }.getOrNull()
                            ?: runCatching {
                                retriever.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 720, 720)
                            }.getOrNull()
                            ?: runCatching {
                                retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            }.getOrNull()
                            ?: runCatching {
                                retriever.getFrameAtIndex(0)
                            }.getOrNull()
                    } finally {
                        runCatching { retriever.release() }
                    }
                    fromRetriever ?: HardwareVideoDecoder.decodeFirstFrame(file)
                }
                "webp" -> {
                    val (_, frames) = WebpInspector.extractFrames(file.readBytes())
                    if (frames.isEmpty()) return@runCatching null
                    val target = if (timeMs <= 0L) {
                        frames.first()
                    } else {
                        var elapsed = 0L
                        frames.firstOrNull { f ->
                            elapsed += max(20, f.durationMs).toLong()
                            elapsed > timeMs
                        } ?: frames.last()
                    }
                    BitmapFactory.decodeByteArray(target.singleFrameWebp, 0, target.singleFrameWebp.size)
                }
                "gif" -> {
                    val decoded = GifFrameDecoder.decode(file.readBytes(), maxFrames = if (timeMs <= 0L) 1 else 600)
                    if (decoded.frames.isEmpty()) return@runCatching null
                    val target = if (timeMs <= 0L) {
                        decoded.frames.first()
                    } else {
                        var elapsed = 0L
                        decoded.frames.firstOrNull { f ->
                            elapsed += max(20, f.delayMs).toLong()
                            elapsed > timeMs
                        } ?: decoded.frames.last()
                    }
                    Bitmap.createBitmap(target.argb, decoded.width, decoded.height, Bitmap.Config.ARGB_8888)
                }
                else -> decodeStaticBitmap(file)
            }
        }.getOrNull()
    }

    /**
     * Decodes a list of frame bitmaps for the Library frame-by-frame Trim sheet (capped for memory
     * safety) along with exact source frame indices so trimming long animations maps accurately.
     */
    suspend fun decodeFramesForTrim(file: File, maxFrames: Int = 180): TrimPreviewData = withContext(Dispatchers.IO) {
        val ext = file.extension.lowercase()
        when (ext) {
            "webp" -> {
                val (info, extracted) = WebpInspector.extractFrames(file.readBytes())
                val canvasBmp = Bitmap.createBitmap(info.width, info.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(canvasBmp)
                val result = mutableListOf<Bitmap>()
                val indices = mutableListOf<Int>()
                val step = max(1, (extracted.size + maxFrames - 1) / maxFrames)
                for ((i, f) in extracted.withIndex()) {
                    val decoded = BitmapFactory.decodeByteArray(f.singleFrameWebp, 0, f.singleFrameWebp.size)
                        ?: continue
                    drawWebpFrame(canvas, decoded, f)
                    decoded.recycle()
                    if (i % step == 0 || i == extracted.lastIndex) {
                        result += scaleForThumb(canvasBmp, 360)
                        indices += i
                    }
                    disposeWebpFrame(canvas, f)
                }
                canvasBmp.recycle()
                TrimPreviewData(result, indices, extracted.size)
            }
            "gif" -> {
                val decoded = GifFrameDecoder.decode(file.readBytes(), maxFrames = 600)
                val step = max(1, (decoded.frames.size + maxFrames - 1) / maxFrames)
                val result = mutableListOf<Bitmap>()
                val indices = mutableListOf<Int>()
                for ((i, frame) in decoded.frames.withIndex()) {
                    if (i % step == 0 || i == decoded.frames.lastIndex) {
                        val bmp = Bitmap.createBitmap(frame.argb, decoded.width, decoded.height, Bitmap.Config.ARGB_8888)
                        val scaled = scaleForThumb(bmp, 360)
                        if (scaled !== bmp) bmp.recycle()
                        result += scaled
                        indices += i
                    }
                }
                TrimPreviewData(result, indices, decoded.frames.size)
            }
            else -> TrimPreviewData(emptyList(), emptyList(), 0)
        }
    }

    suspend fun trimAnimatedFile(
        sourceFile: File,
        startFrame: Int,
        endFrame: Int,
        outputFile: File,
        onProgress: (ConvertProgress) -> Unit = {},
    ): ConvertResult = withContext(Dispatchers.IO) {
        val origSize = sourceFile.length()
        val ext = sourceFile.extension.lowercase()
        onProgress(ConvertProgress("Reading frames…", fraction = 0.1f))

        if (ext == "webp") {
            val (info, extracted) = WebpInspector.extractFrames(sourceFile.readBytes())
            val start = startFrame.coerceIn(0, max(0, extracted.size - 1))
            val end = endFrame.coerceIn(start, max(0, extracted.size - 1))
            val slice = extracted.subList(start, end + 1)

            // Fast path: lossless zero-decode RIFF WebP slicing when frames are independent full-canvas
            val allIndependent = slice.isNotEmpty() && slice.all { f ->
                !f.blendAlpha && f.x == 0 && f.y == 0 && f.width == info.width && f.height == info.height
            }
            if (allIndependent) {
                val inputs = slice.map { f ->
                    WebpMuxer.FrameInput(
                        singleFrameWebp = f.singleFrameWebp,
                        durationMs = max(10, f.durationMs),
                        width = info.width,
                        height = info.height,
                    )
                }
                val muxed = WebpMuxer.muxAnimatedWebp(info.width, info.height, inputs, loopCount = info.loopCount)
                outputFile.parentFile?.mkdirs()
                outputFile.writeBytes(muxed)
                val totalMs = inputs.sumOf { it.durationMs }
                val fps = if (totalMs > 0) (inputs.size * 1000.0) / totalMs else 0.0
                onProgress(ConvertProgress("Done (lossless)", inputs.size, inputs.size, 1f))
                return@withContext ConvertResult(
                    outputPath = outputFile.absolutePath,
                    outputFormat = OutputFormat.WEBP,
                    width = info.width,
                    height = info.height,
                    frameCount = inputs.size,
                    fps = fps,
                    durationSec = totalMs / 1000.0,
                    fileSizeBytes = outputFile.length(),
                    originalSizeBytes = origSize,
                    usedQuality = 100,
                    targetMet = true,
                )
            }

            // Fallback for delta-blended third-party WebPs: composite onto canvas, then encode in parallel
            val canvasBmp = Bitmap.createBitmap(info.width, info.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(canvasBmp)
            val composited = mutableListOf<Pair<Bitmap, Int>>()
            for (i in 0..end) {
                val f = extracted[i]
                val decoded = BitmapFactory.decodeByteArray(f.singleFrameWebp, 0, f.singleFrameWebp.size)
                    ?: continue
                drawWebpFrame(canvas, decoded, f)
                decoded.recycle()
                if (i >= start) {
                    composited += canvasBmp.copy(Bitmap.Config.ARGB_8888, false) to max(10, f.durationMs)
                }
                disposeWebpFrame(canvas, f)
            }
            canvasBmp.recycle()

            val workers = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
            val sem = Semaphore(workers)
            val inputs = try {
                coroutineScope {
                    composited.mapIndexed { idx, (bmp, dur) ->
                        async(Dispatchers.Default) {
                            sem.withPermit {
                                val compressed = compressSingleWebp(bmp, quality = 90, lossless = false)
                                val done = idx + 1
                                onProgress(ConvertProgress("Trimming frames…", done, composited.size, 0.2f + 0.7f * done / composited.size))
                                WebpMuxer.FrameInput(
                                    singleFrameWebp = compressed,
                                    durationMs = dur,
                                    width = info.width,
                                    height = info.height,
                                )
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                composited.forEach { (bmp, _) -> if (!bmp.isRecycled) bmp.recycle() }
            }

            val muxed = WebpMuxer.muxAnimatedWebp(info.width, info.height, inputs, loopCount = info.loopCount)
            outputFile.parentFile?.mkdirs()
            outputFile.writeBytes(muxed)
            val totalMs = inputs.sumOf { it.durationMs }
            val fps = if (totalMs > 0) (inputs.size * 1000.0) / totalMs else 0.0
            onProgress(ConvertProgress("Done", inputs.size, inputs.size, 1f))
            ConvertResult(
                outputPath = outputFile.absolutePath,
                outputFormat = OutputFormat.WEBP,
                width = info.width,
                height = info.height,
                frameCount = inputs.size,
                fps = fps,
                durationSec = totalMs / 1000.0,
                fileSizeBytes = outputFile.length(),
                originalSizeBytes = origSize,
                usedQuality = 90,
                targetMet = true,
            )
        } else {
            val decoded = GifFrameDecoder.decode(sourceFile.readBytes(), maxFrames = 600)
            val start = startFrame.coerceIn(0, max(0, decoded.frames.size - 1))
            val end = endFrame.coerceIn(start, max(0, decoded.frames.size - 1))
            val sliced = decoded.frames.subList(start, end + 1).map {
                GifEncoder.Frame(it.argb, it.delayMs)
            }
            onProgress(ConvertProgress("Encoding trimmed GIF…", 0, sliced.size, 0.5f))
            val bytes = GifEncoder.encode(decoded.width, decoded.height, sliced, decoded.loopCount, maxColors = 192)
            outputFile.parentFile?.mkdirs()
            outputFile.writeBytes(bytes)
            val totalMs = sliced.sumOf { it.delayMs }
            val fps = if (totalMs > 0) (sliced.size * 1000.0) / totalMs else 0.0
            onProgress(ConvertProgress("Done", sliced.size, sliced.size, 1f))
            ConvertResult(
                outputPath = outputFile.absolutePath,
                outputFormat = OutputFormat.GIF,
                width = decoded.width,
                height = decoded.height,
                frameCount = sliced.size,
                fps = fps,
                durationSec = totalMs / 1000.0,
                fileSizeBytes = outputFile.length(),
                originalSizeBytes = origSize,
                usedQuality = 90,
                targetMet = true,
            )
        }
    }

    suspend fun convert(
        sources: List<File>,
        info: MediaInfo,
        options: ConvertOptions,
        outputFile: File,
        onProgress: (ConvertProgress) -> Unit = {},
    ): ConvertResult = withContext(Dispatchers.IO) {
        require(sources.isNotEmpty()) { "No input media" }
        val origSize = sources.sumOf { it.length() }

        onProgress(ConvertProgress("Decoding frames…", fraction = 0.05f))
        val rawFrames = decodeFrames(sources, info, options, onProgress)
        require(rawFrames.isNotEmpty()) { "Could not decode any frames from source" }

        // Apply crop before resize (matches Windows EzWEBP)
        val crop = ConvertMath.normalizeCrop(
            options.crop?.x,
            options.crop?.y,
            options.crop?.width,
            options.crop?.height,
            rawFrames.first().bitmap.width,
            rawFrames.first().bitmap.height,
        )

        val baseW = crop?.width ?: rawFrames.first().bitmap.width
        val baseH = crop?.height ?: rawFrames.first().bitmap.height
        var (targetW, targetH) = ConvertMath.computeTargetDimensions(
            srcW = baseW,
            srcH = baseH,
            reqW = options.targetWidth,
            reqH = options.targetHeight,
            keepAspect = options.keepAspect,
            scalePercent = options.scalePercent,
        )

        // Apply frame skip, reverse, and boomerang ordering
        val orderedIndices = ConvertMath.buildFrameIndices(
            totalFrames = rawFrames.size,
            trimStartIdx = 0,
            trimEndIdx = rawFrames.size - 1,
            dropEvery = options.dropEvery,
            reverse = options.reverse,
            boomerang = options.boomerang,
        )

        val speed = options.speed.coerceIn(0.25, 4.0)
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
        val prepared = mutableListOf<DecodedBitmapFrame>()
        try {
            if (orderedIndices.size >= 4) {
                val sem = Semaphore(workers)
                val slots = arrayOfNulls<DecodedBitmapFrame>(orderedIndices.size)
                coroutineScope {
                    orderedIndices.mapIndexed { outIdx, srcIdx ->
                        async(Dispatchers.Default) {
                            sem.withPermit {
                                coroutineContext.ensureActive()
                                val src = rawFrames[srcIdx]
                                val cropped = if (crop != null) {
                                    Bitmap.createBitmap(
                                        src.bitmap,
                                        crop.x.coerceIn(0, src.bitmap.width - 1),
                                        crop.y.coerceIn(0, src.bitmap.height - 1),
                                        crop.width.coerceIn(1, src.bitmap.width - crop.x.coerceIn(0, src.bitmap.width - 1)),
                                        crop.height.coerceIn(1, src.bitmap.height - crop.y.coerceIn(0, src.bitmap.height - 1)),
                                    )
                                } else {
                                    src.bitmap
                                }
                                val scaled = if (cropped.width != targetW || cropped.height != targetH) {
                                    Bitmap.createScaledBitmap(cropped, targetW, targetH, true).also {
                                        if (cropped !== src.bitmap) cropped.recycle()
                                    }
                                } else {
                                    cropped
                                }
                                val dur = max(20, (src.durationMs / speed).roundToInt())
                                slots[outIdx] = DecodedBitmapFrame(scaled, dur)
                            }
                        }
                    }.awaitAll()
                }
                for (slot in slots) {
                    if (slot != null) prepared += slot
                }
            } else {
                for (idx in orderedIndices) {
                    coroutineContext.ensureActive()
                    val src = rawFrames[idx]
                    val cropped = if (crop != null) {
                        Bitmap.createBitmap(
                            src.bitmap,
                            crop.x.coerceIn(0, src.bitmap.width - 1),
                            crop.y.coerceIn(0, src.bitmap.height - 1),
                            crop.width.coerceIn(1, src.bitmap.width - crop.x.coerceIn(0, src.bitmap.width - 1)),
                            crop.height.coerceIn(1, src.bitmap.height - crop.y.coerceIn(0, src.bitmap.height - 1)),
                        )
                    } else {
                        src.bitmap
                    }
                    val scaled = if (cropped.width != targetW || cropped.height != targetH) {
                        Bitmap.createScaledBitmap(cropped, targetW, targetH, true).also {
                            if (cropped !== src.bitmap) cropped.recycle()
                        }
                    } else {
                        cropped
                    }
                    val dur = max(20, (src.durationMs / speed).roundToInt())
                    prepared += DecodedBitmapFrame(scaled, dur)
                }
            }
        } catch (t: Throwable) {
            rawFrames.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
            prepared.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
            throw t
        }

        // Recycle any unused raw bitmaps
        val keptSet = prepared.map { it.bitmap }.toHashSet()
        for (rf in rawFrames) {
            if (rf.bitmap !in keptSet && !rf.bitmap.isRecycled) {
                rf.bitmap.recycle()
            }
        }

        var usedQuality = (options.quality + options.effort.qualityBias).coerceIn(10, 100)
        var encodedBytes: ByteArray
        var finalW = targetW
        var finalH = targetH
        var finalFrameCount = prepared.size
        var targetMet = true

        val targetKb = options.effectiveTargetKb
        val targetBytes = targetKb?.toLong()?.times(1024L)
        val limitDesc = options.effectiveTargetLabel.ifBlank {
            targetBytes?.let { ConvertMath.formatFileSize(it) }.orEmpty()
        }

        try {
            if (targetBytes == null) {
                encodedBytes = encodeFrames(prepared, options, usedQuality, onProgress)
            } else {
                // Fast Pass 1: encode at requested settings (keeps lossless if it fits under budget)
                var bestBytes = encodeFrames(prepared, options, usedQuality, onProgress)
                var bestQuality = usedQuality
                var foundUnder = bestBytes.size.toLong() <= targetBytes
                val lossyOpts = if (options.lossless) options.copy(lossless = false) else options

                if (!foundUnder) {
                    val ratio = targetBytes.toDouble() / max(1, bestBytes.size).toDouble()
                    val skipFullResSearch = ratio < 0.35

                    // Stage 1: Analytical-seed full-resolution quality search (floor 36)
                    if (!skipFullResSearch) {
                        var lo = 36
                        var hi = usedQuality - 1
                        var steps = 0
                        val seedQ = (usedQuality * Math.pow(ratio.coerceIn(0.05, 1.0), 0.85)).roundToInt().coerceIn(lo, max(lo, hi))
                        while (lo <= hi && steps < 4) {
                            coroutineContext.ensureActive()
                            steps++
                            val mid = if (steps == 1) seedQ else (lo + hi) / 2
                            onProgress(ConvertProgress("Optimizing for $limitDesc (q$mid)…", fraction = 0.60f + steps * 0.04f))
                            val candidate = encodeFrames(prepared, lossyOpts, mid, onProgress = {})
                            if (candidate.size.toLong() <= targetBytes) {
                                bestBytes = candidate
                                bestQuality = mid
                                foundUnder = true
                                lo = mid + 1
                            } else {
                                if (candidate.size < bestBytes.size) {
                                    bestBytes = candidate
                                    bestQuality = mid
                                }
                                hi = mid - 1
                            }
                        }
                    }

                    // Stage 2: Physics-seeded progressive downscale + parallel resize
                    val baseScales = floatArrayOf(0.85f, 0.70f, 0.55f, 0.42f, 0.30f)
                    val scaleFactors = if (ratio < 0.35) {
                        val estScale = Math.pow((ratio / 0.45).coerceIn(0.05, 1.0), 0.55).toFloat().coerceIn(0.30f, 0.85f)
                        baseScales.filter { it <= estScale + 0.08f }.ifEmpty { listOf(0.30f) }.toFloatArray()
                    } else {
                        baseScales
                    }
                    val seenDims = HashSet<Pair<Int, Int>>()
                    seenDims += targetW to targetH
                    var lastScale = 1f
                    var lastW = targetW
                    var lastH = targetH

                    suspend fun scaleBatchParallel(srcList: List<DecodedBitmapFrame>, newW: Int, newH: Int): List<DecodedBitmapFrame> {
                        if (srcList.size < 4) {
                            return srcList.map { f ->
                                DecodedBitmapFrame(Bitmap.createScaledBitmap(f.bitmap, newW, newH, true), f.durationMs)
                            }
                        }
                        val semScale = Semaphore(workers)
                        return coroutineScope {
                            srcList.map { f ->
                                async(Dispatchers.Default) {
                                    semScale.withPermit {
                                        DecodedBitmapFrame(Bitmap.createScaledBitmap(f.bitmap, newW, newH, true), f.durationMs)
                                    }
                                }
                            }.awaitAll()
                        }
                    }

                    if (!foundUnder) {
                        for ((idx, scale) in scaleFactors.withIndex()) {
                            coroutineContext.ensureActive()
                            val newW = max(64, (targetW * scale).roundToInt() and 0xFFFE)
                            val newH = max(64, (targetH * scale).roundToInt() and 0xFFFE)
                            if (!seenDims.add(newW to newH)) continue
                            lastScale = scale
                            lastW = newW
                            lastH = newH
                            onProgress(ConvertProgress("Optimizing for $limitDesc (${(scale * 100).roundToInt()}%)…", fraction = 0.78f + idx * 0.03f))
                            val shrunk = scaleBatchParallel(prepared, newW, newH)
                            try {
                                val cand64 = encodeFrames(shrunk, lossyOpts, 64, onProgress = {})
                                if (cand64.size.toLong() <= targetBytes) {
                                    bestBytes = cand64
                                    bestQuality = 64
                                    finalW = newW
                                    finalH = newH
                                    foundUnder = true
                                    if (usedQuality >= 74) {
                                        val cand76 = encodeFrames(shrunk, lossyOpts, 76, onProgress = {})
                                        if (cand76.size.toLong() <= targetBytes) {
                                            bestBytes = cand76
                                            bestQuality = 76
                                        }
                                    }
                                    break
                                } else if (cand64.size < bestBytes.size) {
                                    bestBytes = cand64
                                    bestQuality = 64
                                    finalW = newW
                                    finalH = newH
                                }

                                val cand42 = encodeFrames(shrunk, lossyOpts, 42, onProgress = {})
                                if (cand42.size.toLong() <= targetBytes) {
                                    bestBytes = cand42
                                    bestQuality = 42
                                    finalW = newW
                                    finalH = newH
                                    foundUnder = true
                                    break
                                } else if (cand42.size < bestBytes.size) {
                                    bestBytes = cand42
                                    bestQuality = 42
                                    finalW = newW
                                    finalH = newH
                                }
                            } finally {
                                shrunk.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
                            }
                        }
                    }

                    // Stage 3: Animated frame decimation fallback for long/high-FPS clips
                    if (!foundUnder && prepared.size > 20) {
                        val decimatedSrc = mutableListOf<DecodedBitmapFrame>()
                        var i = 0
                        while (i < prepared.size) {
                            val first = prepared[i]
                            val extra = if (i + 1 < prepared.size) prepared[i + 1].durationMs else 0
                            decimatedSrc += DecodedBitmapFrame(first.bitmap, first.durationMs + extra)
                            i += 2
                        }
                        for (fScale in floatArrayOf(0.55f, 0.40f)) {
                            if (foundUnder) break
                            coroutineContext.ensureActive()
                            val newW = max(64, (targetW * fScale).roundToInt() and 0xFFFE)
                            val newH = max(64, (targetH * fScale).roundToInt() and 0xFFFE)
                            onProgress(ConvertProgress("Optimizing frames for $limitDesc…", fraction = 0.93f))
                            val shrunkDec = decimatedSrc.map { f ->
                                DecodedBitmapFrame(Bitmap.createScaledBitmap(f.bitmap, newW, newH, true), f.durationMs)
                            }
                            try {
                                for (fq in intArrayOf(48, 36)) {
                                    val cand = encodeFrames(shrunkDec, lossyOpts, fq, onProgress = {})
                                    if (cand.size < bestBytes.size) {
                                        bestBytes = cand
                                        bestQuality = fq
                                        finalW = newW
                                        finalH = newH
                                        finalFrameCount = decimatedSrc.size
                                    }
                                    if (cand.size.toLong() <= targetBytes) {
                                        foundUnder = true
                                        break
                                    }
                                }
                            } finally {
                                shrunkDec.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
                            }
                        }
                    }

                    // Stage 4: Final low-quality fallback at smallest scale
                    if (!foundUnder && bestBytes.size.toLong() > targetBytes) {
                        coroutineContext.ensureActive()
                        onProgress(ConvertProgress("Finalizing for $limitDesc…", fraction = 0.96f))
                        val shrunk = if (lastScale < 1f) {
                            prepared.map { f ->
                                DecodedBitmapFrame(Bitmap.createScaledBitmap(f.bitmap, lastW, lastH, true), f.durationMs)
                            }
                        } else {
                            prepared
                        }
                        try {
                            val cand20 = encodeFrames(shrunk, lossyOpts, 20, onProgress = {})
                            if (cand20.size < bestBytes.size) {
                                bestBytes = cand20
                                bestQuality = 20
                                finalW = lastW
                                finalH = lastH
                                finalFrameCount = prepared.size
                            }
                            if (cand20.size.toLong() <= targetBytes) {
                                foundUnder = true
                            }
                        } finally {
                            if (shrunk !== prepared) {
                                shrunk.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
                            }
                        }
                    }

                    targetMet = foundUnder || bestBytes.size.toLong() <= targetBytes
                }
                encodedBytes = bestBytes
                usedQuality = bestQuality
            }
        } finally {
            prepared.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
        }

        outputFile.parentFile?.mkdirs()
        outputFile.writeBytes(encodedBytes)

        val totalMs = prepared.sumOf { it.durationMs }
        val outFps = if (finalFrameCount > 1 && totalMs > 0) (finalFrameCount * 1000.0) / totalMs else 0.0
        onProgress(ConvertProgress("Done", finalFrameCount, finalFrameCount, 1f))

        ConvertResult(
            outputPath = outputFile.absolutePath,
            outputFormat = options.outputFormat,
            width = finalW,
            height = finalH,
            frameCount = finalFrameCount,
            fps = outFps,
            durationSec = if (prepared.size > 1) totalMs / 1000.0 else 0.0,
            fileSizeBytes = outputFile.length(),
            originalSizeBytes = origSize,
            usedQuality = usedQuality,
            targetMet = targetMet,
        )
    }

    private suspend fun decodeFrames(
        sources: List<File>,
        info: MediaInfo,
        options: ConvertOptions,
        onProgress: (ConvertProgress) -> Unit,
    ): List<DecodedBitmapFrame> {
        return when (info.kind) {
            MediaKind.IMAGE_SEQUENCE -> {
                val targetFps = (options.fps ?: 4).coerceIn(1, 60)
                val durMs = max(20, (1000.0 / targetFps).roundToInt())
                sources.mapIndexedNotNull { idx, f ->
                    val bmp = runCatching { decodeStaticBitmap(f) }.getOrNull() ?: return@mapIndexedNotNull null
                    onProgress(ConvertProgress("Loading images…", idx + 1, sources.size, 0.05f + 0.35f * (idx + 1) / sources.size))
                    DecodedBitmapFrame(bmp, durMs)
                }
            }
            MediaKind.VIDEO -> decodeVideoFrames(sources.first(), info, options, onProgress)
            MediaKind.ANIMATED_WEBP -> decodeAnimatedWebpFrames(sources.first(), options, onProgress)
            MediaKind.ANIMATED_GIF -> decodeAnimatedGifFrames(sources.first(), options, onProgress)
            MediaKind.STATIC_IMAGE -> {
                listOf(DecodedBitmapFrame(decodeStaticBitmap(sources.first()), 100))
            }
        }
    }

    private suspend fun decodeVideoFrames(
        file: File,
        info: MediaInfo,
        options: ConvertOptions,
        onProgress: (ConvertProgress) -> Unit,
    ): List<DecodedBitmapFrame> {
        val startSec = options.trimStartSec.coerceIn(0.0, max(0.0, info.durationSec - 0.1))
        val endSec = (options.trimEndSec ?: info.durationSec).coerceIn(startSec + 0.1, max(startSec + 0.1, info.durationSec))
        val desiredFps = (options.fps?.toDouble() ?: info.fps).coerceIn(1.0, 30.0)
        val maxAllowedFrames = 180

        val diagnostics = mutableListOf<String>()

        // Tier 1: Hardware-accelerated single-pass MediaCodec streaming decoder
        try {
            val hwFrames = HardwareVideoDecoder.decodeFramesStreaming(
                file = file,
                startSec = startSec,
                endSec = endSec,
                desiredFps = desiredFps,
                maxFrames = maxAllowedFrames,
                onProgress = onProgress,
                preferSoftware = false,
            )
            if (hwFrames.isNotEmpty()) {
                return hwFrames.map { (bmp, durMs) -> DecodedBitmapFrame(bmp, durMs) }
            }
            diagnostics += "HW:0f"
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            diagnostics += "HW:${t.javaClass.simpleName}:${t.message?.take(36)}"
        }

        // Tier 2: Google software MediaCodec streaming decoder
        try {
            val swFrames = HardwareVideoDecoder.decodeFramesStreaming(
                file = file,
                startSec = startSec,
                endSec = endSec,
                desiredFps = desiredFps,
                maxFrames = maxAllowedFrames,
                onProgress = onProgress,
                preferSoftware = true,
            )
            if (swFrames.isNotEmpty()) {
                return swFrames.map { (bmp, durMs) -> DecodedBitmapFrame(bmp, durMs) }
            }
            diagnostics += "SW:0f"
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            diagnostics += "SW:${t.javaClass.simpleName}:${t.message?.take(36)}"
        }

        // Tier 3: Pure-Kotlin Mp4Demuxer -> MediaCodec (bypasses Android MPEG4Extractor completely)
        for (preferSw in listOf(true, false)) {
            val tag = if (preferSw) "MP4/SW" else "MP4/HW"
            try {
                val mp4Frames = HardwareVideoDecoder.decodeFramesViaMp4Demuxer(
                    file = file,
                    startSec = startSec,
                    endSec = endSec,
                    desiredFps = desiredFps,
                    maxFrames = maxAllowedFrames,
                    onProgress = onProgress,
                    preferSoftware = preferSw,
                )
                if (mp4Frames.isNotEmpty()) {
                    return mp4Frames.map { (bmp, durMs) -> DecodedBitmapFrame(bmp, durMs) }
                }
                diagnostics += "$tag:0f"
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                diagnostics += "$tag:${t.javaClass.simpleName}:${t.message?.take(36)}"
            }
        }

        // Tier 4a & 4b: MediaMetadataRetriever timestamp seeking + getFrameAtIndex fallback
        val retriever = MediaMetadataRetriever()
        val frames = mutableListOf<DecodedBitmapFrame>()
        try {
            setRetrieverSource(retriever, file)
            val clipSec = endSec - startSec
            val effectiveFps = min(desiredFps, maxAllowedFrames / max(0.5, clipSec))
            val count = max(1, (clipSec * effectiveFps).roundToInt().coerceAtMost(maxAllowedFrames))
            val stepUs = ((clipSec * 1_000_000.0) / count).toLong().coerceAtLeast(16_666L)
            val frameDurMs = max(20, (1000.0 / effectiveFps).roundToInt())

            for (i in 0 until count) {
                coroutineContext.ensureActive()
                val timeUs = (startSec * 1_000_000.0).toLong() + i * stepUs
                val bmp = runCatching {
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                }.getOrNull()
                    ?: runCatching {
                        retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }.getOrNull()
                if (bmp != null) {
                    frames += DecodedBitmapFrame(bmp, frameDurMs)
                }
                onProgress(ConvertProgress("Extracting video frames…", i + 1, count, 0.05f + 0.45f * (i + 1) / count))
            }

            if (frames.isEmpty()) {
                val totalMeta = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                    ?.toIntOrNull()?.takeIf { it > 0 } ?: info.frameCount.coerceAtLeast(1)
                val safeDur = max(0.1, info.durationSec)
                val startIdx = ((startSec / safeDur) * totalMeta).toInt().coerceIn(0, (totalMeta - 1).coerceAtLeast(0))
                val endIdx = ((endSec / safeDur) * totalMeta).toInt().coerceIn(startIdx, (totalMeta - 1).coerceAtLeast(0))
                val span = (endIdx - startIdx + 1).coerceAtLeast(1)
                val stepIdx = max(1, (span + count - 1) / count)
                var sampled = 0
                var idx = startIdx
                while (idx <= endIdx && frames.size < count) {
                    coroutineContext.ensureActive()
                    val bmp = runCatching { retriever.getFrameAtIndex(idx) }.getOrNull()
                    if (bmp != null) {
                        frames += DecodedBitmapFrame(bmp, frameDurMs)
                    }
                    sampled++
                    onProgress(
                        ConvertProgress(
                            "Extracting video frames…",
                            sampled,
                            count,
                            0.05f + 0.45f * sampled.coerceAtMost(count) / count,
                        ),
                    )
                    idx += stepIdx
                }
            }

            if (frames.isEmpty()) {
                val fallback = runCatching { retriever.getFrameAtTime(-1L) }.getOrNull()
                if (fallback != null) {
                    frames += DecodedBitmapFrame(fallback, frameDurMs)
                }
            }
        } catch (t: Throwable) {
            diagnostics += "MMR:${t.javaClass.simpleName}:${t.message?.take(36)}"
            frames.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
            throw t
        } finally {
            runCatching { retriever.release() }
        }
        if (frames.isEmpty()) {
            error("Could not decode any frames from source (${diagnostics.joinToString("; ").take(180)})")
        }
        return frames
    }

    private suspend fun decodeAnimatedWebpFrames(
        file: File,
        options: ConvertOptions,
        onProgress: (ConvertProgress) -> Unit,
    ): List<DecodedBitmapFrame> {
        val (info, extracted) = WebpInspector.extractFrames(file.readBytes())
        val totalMs = extracted.sumOf { it.durationMs }.coerceAtLeast(1)
        val startMs = (options.trimStartSec * 1000.0).toInt().coerceIn(0, totalMs)
        val endMs = if (options.trimEndSec != null) {
            (options.trimEndSec * 1000.0).toInt().coerceIn(startMs + 10, totalMs)
        } else totalMs

        val canvasBmp = Bitmap.createBitmap(info.width, info.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBmp)
        val out = mutableListOf<DecodedBitmapFrame>()
        var elapsed = 0
        var lastKeptElapsed = -10_000
        val minSpacingMs = options.fps?.let { (1000.0 / it).roundToInt() } ?: 0

        try {
            for ((i, f) in extracted.withIndex()) {
                coroutineContext.ensureActive()
                val decoded = BitmapFactory.decodeByteArray(f.singleFrameWebp, 0, f.singleFrameWebp.size)
                if (decoded != null) {
                    drawWebpFrame(canvas, decoded, f)
                    decoded.recycle()
                }
                val frameEnd = elapsed + f.durationMs
                val inTrim = frameEnd >= startMs && elapsed <= endMs
                if (inTrim) {
                    if (minSpacingMs > 0 && out.isNotEmpty() && (elapsed - lastKeptElapsed) < minSpacingMs) {
                        val prev = out.removeAt(out.lastIndex)
                        out += prev.copy(durationMs = prev.durationMs + f.durationMs)
                    } else {
                        out += DecodedBitmapFrame(canvasBmp.copy(Bitmap.Config.ARGB_8888, false), f.durationMs)
                        lastKeptElapsed = elapsed
                    }
                }
                disposeWebpFrame(canvas, f)
                elapsed = frameEnd
                onProgress(ConvertProgress("Reading WebP frames…", i + 1, extracted.size, 0.05f + 0.4f * (i + 1) / extracted.size))
            }
        } catch (t: Throwable) {
            out.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
            throw t
        } finally {
            canvasBmp.recycle()
        }
        return out
    }

    private suspend fun decodeAnimatedGifFrames(
        file: File,
        options: ConvertOptions,
        onProgress: (ConvertProgress) -> Unit,
    ): List<DecodedBitmapFrame> {
        val decoded = GifFrameDecoder.decode(file.readBytes(), maxFrames = 300)
        val totalMs = decoded.frames.sumOf { it.delayMs }.coerceAtLeast(1)
        val startMs = (options.trimStartSec * 1000.0).toInt().coerceIn(0, totalMs)
        val endMs = if (options.trimEndSec != null) {
            (options.trimEndSec * 1000.0).toInt().coerceIn(startMs + 10, totalMs)
        } else totalMs

        val out = mutableListOf<DecodedBitmapFrame>()
        var elapsed = 0
        var lastKeptElapsed = -10_000
        val minSpacingMs = options.fps?.let { (1000.0 / it).roundToInt() } ?: 0

        try {
            for ((i, f) in decoded.frames.withIndex()) {
                coroutineContext.ensureActive()
                val frameEnd = elapsed + f.delayMs
                val inTrim = frameEnd >= startMs && elapsed <= endMs
                if (inTrim) {
                    if (minSpacingMs > 0 && out.isNotEmpty() && (elapsed - lastKeptElapsed) < minSpacingMs) {
                        val prev = out.removeAt(out.lastIndex)
                        out += prev.copy(durationMs = prev.durationMs + f.delayMs)
                    } else {
                        val bmp = Bitmap.createBitmap(f.argb, decoded.width, decoded.height, Bitmap.Config.ARGB_8888)
                        out += DecodedBitmapFrame(bmp, f.delayMs)
                        lastKeptElapsed = elapsed
                    }
                }
                elapsed = frameEnd
                onProgress(ConvertProgress("Reading GIF frames…", i + 1, decoded.frames.size, 0.05f + 0.4f * (i + 1) / decoded.frames.size))
            }
        } catch (t: Throwable) {
            out.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
            throw t
        }
        return out
    }

    private suspend fun encodeFrames(
        frames: List<DecodedBitmapFrame>,
        options: ConvertOptions,
        quality: Int,
        onProgress: (ConvertProgress) -> Unit,
    ): ByteArray {
        val w = frames.first().bitmap.width
        val h = frames.first().bitmap.height
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
        return when (options.outputFormat) {
            OutputFormat.WEBP -> {
                val total = frames.size
                val done = AtomicInteger(0)
                val inputs = arrayOfNulls<WebpMuxer.FrameInput>(total)
                if (total >= 4) {
                    val sem = Semaphore(workers)
                    coroutineScope {
                        frames.mapIndexed { idx, f ->
                            async(Dispatchers.Default) {
                                sem.withPermit {
                                    coroutineContext.ensureActive()
                                    val bytes = compressSingleWebp(f.bitmap, quality, options.lossless)
                                    val cur = done.incrementAndGet()
                                    onProgress(
                                        ConvertProgress(
                                            "Encoding WebP…",
                                            cur,
                                            total,
                                            0.5f + 0.48f * cur / total,
                                        ),
                                    )
                                    inputs[idx] = WebpMuxer.FrameInput(bytes, f.durationMs, f.bitmap.width, f.bitmap.height)
                                }
                            }
                        }.awaitAll()
                    }
                } else {
                    for ((idx, f) in frames.withIndex()) {
                        coroutineContext.ensureActive()
                        val bytes = compressSingleWebp(f.bitmap, quality, options.lossless)
                        val cur = idx + 1
                        onProgress(ConvertProgress("Encoding WebP…", cur, total, 0.5f + 0.48f * cur / total))
                        inputs[idx] = WebpMuxer.FrameInput(bytes, f.durationMs, f.bitmap.width, f.bitmap.height)
                    }
                }
                coroutineContext.ensureActive()
                WebpMuxer.muxAnimatedWebp(w, h, inputs.filterNotNull(), loopCount = options.loopCount)
            }
            OutputFormat.GIF -> {
                val total = frames.size
                val done = AtomicInteger(0)
                val gifSlots = arrayOfNulls<GifEncoder.Frame>(total)
                val sem = Semaphore(workers)
                coroutineScope {
                    frames.mapIndexed { idx, f ->
                        async(Dispatchers.Default) {
                            sem.withPermit {
                                coroutineContext.ensureActive()
                                val pixels = IntArray(w * h)
                                f.bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                                val cur = done.incrementAndGet()
                                onProgress(
                                    ConvertProgress(
                                        "Encoding GIF…",
                                        cur,
                                        total,
                                        0.5f + 0.25f * cur / total,
                                    ),
                                )
                                gifSlots[idx] = GifEncoder.Frame(pixels, f.durationMs)
                            }
                        }
                    }.awaitAll()
                }
                coroutineContext.ensureActive()
                val colorBudget = when {
                    quality >= 85 -> 255
                    quality >= 65 -> 160
                    quality >= 45 -> 96
                    else -> 64
                }
                onProgress(ConvertProgress("Compressing GIF palette…", total, total, 0.85f))
                GifEncoder.encode(w, h, gifSlots.filterNotNull(), loopCount = options.loopCount, maxColors = colorBudget)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun compressSingleWebp(bitmap: Bitmap, quality: Int, lossless: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (lossless) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }
        val q = if (lossless) 100 else quality.coerceIn(1, 100)
        bitmap.compress(format, q, out)
        return out.toByteArray()
    }

    private fun scaleForThumb(src: Bitmap, maxEdge: Int): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= maxEdge) return src.copy(Bitmap.Config.ARGB_8888, false)
        val scale = maxEdge.toFloat() / longest
        val nw = max(1, (src.width * scale).roundToInt())
        val nh = max(1, (src.height * scale).roundToInt())
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }
}

/**
 * Keeps a single persistent [MediaMetadataRetriever] open for video scrubbing or a
 * pre-sampled in-memory bitmap cache for animated GIF/WebP scrubbing, plus generates
 * lightweight filmstrip thumbnails for the timeline background.
 */
class MediaScrubSession(
    private val file: File,
    private val kind: MediaKind,
) {
    private val mutex = Mutex()
    private var retriever: MediaMetadataRetriever? = null
    private var retrieverFailed = false

    private var cachedFrames: List<Bitmap> = emptyList()
    private var cachedEndTimesMs: LongArray = LongArray(0)
    private var cacheLoaded = false

    @Volatile
    private var closed = false

    private fun ensureRetriever(): MediaMetadataRetriever? {
        if (closed || retrieverFailed || kind != MediaKind.VIDEO) return null
        retriever?.let { return it }
        return runCatching {
            MediaMetadataRetriever().also { r ->
                MediaConverter.setRetrieverSource(r, file)
                retriever = r
            }
        }.onFailure {
            retrieverFailed = true
        }.getOrNull()
    }

    private fun ensureAnimCache() {
        if (closed || cacheLoaded || (kind != MediaKind.ANIMATED_WEBP && kind != MediaKind.ANIMATED_GIF)) return
        cacheLoaded = true
        runCatching {
            val maxSamples = 48
            val maxDim = 480
            val framesOut = mutableListOf<Bitmap>()
            val endTimes = mutableListOf<Long>()
            if (kind == MediaKind.ANIMATED_WEBP) {
                val (_, frames) = WebpInspector.extractFrames(file.readBytes())
                if (frames.isEmpty()) return@runCatching
                val total = frames.size
                val targetIndices = if (total <= maxSamples) {
                    (0 until total).toList()
                } else {
                    val step = (total - 1).toDouble() / (maxSamples - 1)
                    (0 until maxSamples).map { (it * step).roundToInt().coerceIn(0, total - 1) }.distinct()
                }
                val targetSet = targetIndices.toHashSet()
                var elapsed = 0L
                for (i in frames.indices) {
                    val f = frames[i]
                    elapsed += max(20, f.durationMs).toLong()
                    if (i in targetSet) {
                        val raw = BitmapFactory.decodeByteArray(f.singleFrameWebp, 0, f.singleFrameWebp.size)
                        if (raw != null) {
                            framesOut += scaleDown(raw, maxDim)
                            endTimes += elapsed
                        }
                    }
                }
            } else {
                val decoded = GifFrameDecoder.decode(file.readBytes(), maxFrames = 600)
                if (decoded.frames.isEmpty()) return@runCatching
                val total = decoded.frames.size
                val targetIndices = if (total <= maxSamples) {
                    (0 until total).toList()
                } else {
                    val step = (total - 1).toDouble() / (maxSamples - 1)
                    (0 until maxSamples).map { (it * step).roundToInt().coerceIn(0, total - 1) }.distinct()
                }
                val targetSet = targetIndices.toHashSet()
                var elapsed = 0L
                for (i in decoded.frames.indices) {
                    val f = decoded.frames[i]
                    elapsed += max(20, f.delayMs).toLong()
                    if (i in targetSet) {
                        val raw = Bitmap.createBitmap(f.argb, decoded.width, decoded.height, Bitmap.Config.ARGB_8888)
                        framesOut += scaleDown(raw, maxDim)
                        endTimes += elapsed
                    }
                }
            }
            if (!closed && framesOut.isNotEmpty()) {
                cachedFrames = framesOut
                cachedEndTimesMs = endTimes.toLongArray()
            }
        }
    }

    private fun scaleDown(src: Bitmap, maxDim: Int): Bitmap {
        val largest = max(src.width, src.height)
        if (largest <= maxDim || maxDim <= 0) return src
        val ratio = maxDim.toFloat() / largest.toFloat()
        val w = max(2, (src.width * ratio).roundToInt())
        val h = max(2, (src.height * ratio).roundToInt())
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    suspend fun getFrame(timeMs: Long, exact: Boolean): Bitmap? = withContext(Dispatchers.IO) {
        if (closed) return@withContext null
        mutex.withLock {
            if (closed) return@withLock null
            when (kind) {
                MediaKind.VIDEO -> {
                    val r = ensureRetriever() ?: return@withLock HardwareVideoDecoder.decodeFirstFrame(file)
                    val us = max(0L, timeMs) * 1000L
                    val opt = if (exact) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    val size = if (exact) 720 else 360
                    runCatching { r.getScaledFrameAtTime(us, opt, size, size) }.getOrNull()
                        ?: runCatching { r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size, size) }.getOrNull()
                        ?: runCatching { r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) }.getOrNull()
                        ?: runCatching { r.getFrameAtIndex(0) }.getOrNull()
                }
                MediaKind.ANIMATED_WEBP, MediaKind.ANIMATED_GIF -> {
                    ensureAnimCache()
                    val frames = cachedFrames
                    if (frames.isEmpty()) return@withLock null
                    if (timeMs <= 0L) return@withLock frames.first()
                    val ends = cachedEndTimesMs
                    var lo = 0
                    var hi = ends.size - 1
                    while (lo < hi) {
                        val mid = (lo + hi) ushr 1
                        if (ends[mid] <= timeMs) lo = mid + 1 else hi = mid
                    }
                    frames[lo.coerceIn(0, frames.lastIndex)]
                }
                else -> null
            }
        }
    }

    suspend fun extractFilmstrip(count: Int = 10, durationSec: Double): List<Bitmap> = withContext(Dispatchers.IO) {
        if (closed) return@withContext emptyList()
        val safeCount = count.coerceIn(2, 14)
        mutex.withLock {
            if (closed) return@withLock emptyList()
            when (kind) {
                MediaKind.VIDEO -> {
                    val r = ensureRetriever() ?: return@withLock emptyList()
                    val totalMs = (max(0.2, durationSec) * 1000.0).toLong()
                    val out = mutableListOf<Bitmap>()
                    for (i in 0 until safeCount) {
                        if (closed) break
                        val frac = i.toDouble() / max(1, safeCount - 1)
                        val us = (totalMs * frac).toLong() * 1000L
                        val bmp = runCatching {
                            r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 144, 90)
                        }.getOrNull() ?: runCatching {
                            r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        }.getOrNull()?.let { scaleDown(it, 144) }
                        if (bmp != null) out += bmp
                    }
                    out
                }
                MediaKind.ANIMATED_WEBP, MediaKind.ANIMATED_GIF -> {
                    ensureAnimCache()
                    val frames = cachedFrames
                    if (frames.isEmpty()) return@withLock emptyList()
                    if (frames.size <= safeCount) {
                        frames.map { scaleDown(it, 144) }
                    } else {
                        val step = (frames.size - 1).toDouble() / (safeCount - 1)
                        (0 until safeCount).map {
                            val idx = (it * step).roundToInt().coerceIn(0, frames.lastIndex)
                            scaleDown(frames[idx], 144)
                        }
                    }
                }
                else -> emptyList()
            }
        }
    }

    fun close() {
        closed = true
        val r = retriever
        retriever = null
        if (r != null) {
            runCatching { r.release() }
        }
        // Clear references without forcing recycle() so any Bitmap still painted by Compose stays safe.
        cachedFrames = emptyList()
        cachedEndTimesMs = LongArray(0)
    }
}
