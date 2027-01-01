package com.cineforge.app.model

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns

data class MediaInfo(
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val colorTransfer: Int,
    val fps: Float,
    val name: String,
    val isImage: Boolean,
    val hasAudio: Boolean,
    val hasVideo: Boolean,
)

object MediaProbe {
    const val IMAGE_DEFAULT_MS = 3000L
    const val IMAGE_MAX_MS = 10 * 60 * 1000L

    fun displayName(context: Context, uri: Uri): String {
        if (uri.scheme == "file") return uri.lastPathSegment?.let { n -> if ('~' in n && "/imports/" in (uri.path ?: "")) n.substringBefore('~') + "." + n.substringAfterLast('.') else n } ?: "file"
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: "media"
    }

    fun probe(context: Context, uri: Uri): MediaInfo? {
        val name = displayName(context, uri).substringBeforeLast('.')
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: ""
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // Files without a type (restored backups, the app's own pictures) are recognised by their content.
        if (mime.startsWith("image/") || (mime.isEmpty() && uri.scheme == "file"))
            runCatching { context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } }
        if (mime.startsWith("image/") || opts.outWidth > 0) {
            return MediaInfo(IMAGE_MAX_MS, opts.outWidth, opts.outHeight, 0, 30f, name, isImage = true, hasAudio = false, hasVideo = true)
        }
        val r = com.cineforge.app.engine.SafeRetriever()
        return try {
            r.setDataSource(context, uri)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
            val hasVideo = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            val hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            val transfer = if (Build.VERSION.SDK_INT >= 30) {
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)?.toIntOrNull() ?: 0
            } else 0
            // Some files say it only in the track itself.
            val kind = if (transfer > 0) transfer else runCatching { val ex = android.media.MediaExtractor(); try { ex.setDataSource(context, uri, null); (0 until ex.trackCount).map { ex.getTrackFormat(it) }.firstOrNull { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true }?.let { if (it.containsKey(android.media.MediaFormat.KEY_COLOR_TRANSFER)) it.getInteger(android.media.MediaFormat.KEY_COLOR_TRANSFER) else 0 } ?: 0 } finally { ex.release() } }.getOrDefault(0)
            val frames = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull() ?: 0L
            val fps = if (frames > 0 && dur > 0) (frames * 1000f / dur) else 30f
            MediaInfo(dur, w, h, kind, fps.coerceIn(1f, 240f), name, isImage = false, hasAudio = hasAudio, hasVideo = hasVideo)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    /** [count] evenly spaced frames across the file (one for a photo). */
    fun frames(context: Context, uri: Uri, isImage: Boolean, durationMs: Long, count: Int, size: Int): List<Bitmap> {
        if (isImage) {
            val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
            val bmp = runCatching {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            }.getOrNull()
            return listOfNotNull(bmp)
        }
        // The system's thumbnail reader crashed natively on this phone before: decode with the app's own decoder.
        if (com.cineforge.app.NativeGuard.disabled("thumbs")) return framesOwn(context, uri, durationMs, count, size)
        return com.cineforge.app.NativeGuard.run("thumbs") { framesSystem(context, uri, durationMs, count, size) }
    }

    private fun framesOwn(context: Context, uri: Uri, durationMs: Long, count: Int, size: Int): List<Bitmap> {
        val out = ArrayList<Bitmap>()
        if (!runCatching { org.opencv.android.OpenCVLoader.initLocal() }.getOrDefault(false)) return out
        for (i in 0 until count) {
            val tUs = durationMs * 1000L * (2 * i + 1) / (2 * count)
            var got: Bitmap? = null
            runCatching {
                com.cineforge.app.engine.VideoFrames.decode(context, uri, tUs, tUs + 150_000L, size, color = true, isCancelled = { got != null }) { _, m ->
                    if (got == null) {
                        val rgba = org.opencv.core.Mat(); org.opencv.imgproc.Imgproc.cvtColor(m, rgba, org.opencv.imgproc.Imgproc.COLOR_BGR2RGBA)
                        got = Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888).also { org.opencv.android.Utils.matToBitmap(rgba, it) }
                        rgba.release()
                    }
                    m.release()
                }
            }
            got?.let { out += it }
        }
        return out
    }

    private fun framesSystem(context: Context, uri: Uri, durationMs: Long, count: Int, size: Int): List<Bitmap> {
        val r = com.cineforge.app.engine.SafeRetriever()
        return try {
            r.setDataSource(context, uri)
            (0 until count).mapNotNull { i ->
                val tUs = durationMs * 1000L * (2 * i + 1) / (2 * count)
                if (Build.VERSION.SDK_INT >= 27) {
                    r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size, size)
                } else {
                    r.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            }
        } catch (e: Exception) {
            emptyList()
        } finally {
            runCatching { r.release() }
        }
    }
}
