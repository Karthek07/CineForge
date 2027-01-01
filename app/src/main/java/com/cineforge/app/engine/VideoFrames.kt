package com.cineforge.app.engine

import android.content.Context
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hardware decode of a source range into small OpenCV frames in DISPLAY orientation, shared by
 * stabilization (grey) and subject tracking (colour). Every frame is decoded at full quality
 * (non-realtime priority) and box-filtered down, 8-bit and 10-bit (P010) alike.
 */
object VideoFrames {

    /**
     * Creates, configures and starts a decoder for [format]. Dolby Vision tracks (iPhone HDR is
     * profile 8.4) fall back to their backwards-compatible base layer — HEVC (profiles 4/5/7/8),
     * AVC (9) or AV1 (10) — when the phone has no usable "video/dolby-vision" decoder, which is the
     * usual case for apps; the picture is the same HDR10/HLG base layer the gallery shows.
     */
    fun openDecoder(format: MediaFormat, surface: android.view.Surface?): MediaCodec {
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        // The system's default decoder for the type may not know this profile (10 bit): ask for one that does.
        val fits = runCatching { android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).findDecoderForFormat(MediaFormat(format).apply { removeKey(MediaFormat.KEY_FRAME_RATE); removeKey(MediaFormat.KEY_ROTATION) }) }.getOrNull()
        fun open(make: () -> MediaCodec) = make().also { c -> try { c.configure(format, surface, null, 0); c.start(); healthy(c) } catch (e: Exception) { c.release(); throw e } }
        val first = (if (fits != null) runCatching { open { MediaCodec.createByCodecName(fits) } } else null)?.takeIf { it.isSuccess } ?: runCatching { open { MediaCodec.createDecoderByType(mime) } }
        first.getOrNull()?.let { return it }
        if (mime != MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION) throw first.exceptionOrNull()!!
        val profile = if (format.containsKey(MediaFormat.KEY_PROFILE)) format.getInteger(MediaFormat.KEY_PROFILE) else 0
        val P = MediaCodecInfo.CodecProfileLevel::class.java
        fun pv(name: String) = runCatching { P.getField(name).getInt(null) }.getOrDefault(-1)
        val base = when (profile) {
            pv("DolbyVisionProfileDvavSe"), pv("DolbyVisionProfileDvavPer"), pv("DolbyVisionProfileDvavPen") -> MediaFormat.MIMETYPE_VIDEO_AVC
            pv("DolbyVisionProfileDvav110") -> MediaFormat.MIMETYPE_VIDEO_AV1
            else -> MediaFormat.MIMETYPE_VIDEO_HEVC
        }
        val f2 = MediaFormat(format)
        f2.setString(MediaFormat.KEY_MIME, base)
        f2.removeKey(MediaFormat.KEY_PROFILE)
        f2.removeKey(MediaFormat.KEY_LEVEL)
        val c = MediaCodec.createDecoderByType(base)
        try { c.configure(f2, surface, null, 0); c.start(); healthy(c) } catch (e: Exception) { c.release(); throw e }
        return c
    }

    /**
     * A decoder that can't handle the video breaks a moment after it was started, and takes the memory it handed out with
     * it. Asking it for a picture first brings that out as an ordinary error (then another decoder is tried).
     */
    private fun healthy(c: MediaCodec) { c.dequeueOutputBuffer(MediaCodec.BufferInfo(), 20_000) }

    class Cancelled : Exception()

    /**
     * Calls [onFrame] for every frame with startUs ≤ pts ≤ endUs, in decode order. The callback
     * owns the Mat (release it or keep it).
     */
    /** One frame near [timeUs] (top row first, ARGB), from the app's own decoder; null if it can't be read. */
    fun frameAt(context: Context, uri: Uri, timeUs: Long, longSide: Int): android.graphics.Bitmap? {
        if (!runCatching { org.opencv.android.OpenCVLoader.initLocal() }.getOrDefault(false)) return null
        var got: android.graphics.Bitmap? = null
        runCatching {
            decode(context, uri, timeUs, timeUs + 150_000L, longSide.coerceIn(16, 3840), color = true, isCancelled = { got != null }) { _, m ->
                if (got == null) {
                    val rgba = Mat(); org.opencv.imgproc.Imgproc.cvtColor(m, rgba, org.opencv.imgproc.Imgproc.COLOR_BGR2RGBA)
                    got = android.graphics.Bitmap.createBitmap(rgba.cols(), rgba.rows(), android.graphics.Bitmap.Config.ARGB_8888).also { org.opencv.android.Utils.matToBitmap(rgba, it) }
                    rgba.release()
                }
                m.release()
            }
        }
        if (got == null && timeUs > 0) return frameAt(context, uri, (timeUs - 500_000L).coerceAtLeast(0L), longSide).takeIf { timeUs > 500_000L }
        return got
    }

    fun decode(
        context: Context,
        uri: Uri,
        startUs: Long,
        endUs: Long,
        longSide: Int,
        color: Boolean,
        isCancelled: () -> Boolean,
        /** Frames this says no to are decoded but not converted (much faster when only some are needed). */
        want: (ptsUs: Long) -> Boolean = { true },
        onFrame: (ptsUs: Long, frame: Mat) -> Unit,
    ) {
        val ex = MediaExtractor()
        ex.setDataSource(context, uri, null)
        val track = (0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: run { ex.release(); error("No video track") }
        ex.selectTrack(track)
        val format = ex.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val rotation = rotationOf(context, uri, format)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        format.setInteger(MediaFormat.KEY_PRIORITY, 1)
        val codec = try { openDecoder(format, null) } catch (e: Exception) { ex.release(); throw e }
        ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        val rd = SampleReader()
        try {
            while (!outputDone) {
                if (isCancelled()) throw Cancelled()
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val n = rd.read(ex)
                        if (n < 0 || ex.sampleTime > endUs + 200_000) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            rd.put(codec.getInputBuffer(inIdx)!!)
                            codec.queueInputBuffer(inIdx, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 5_000)
                if (outIdx < 0) continue
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                val pts = info.presentationTimeUs
                if (info.size > 0 && pts >= startUs - 1_000 && pts <= endUs + 1_000 && want(pts)) {
                    val frame = codec.getOutputImage(outIdx)?.use { img ->
                        runCatching { convertNative(img, rotation, longSide, color) }.getOrElse { convert(img, rotation, longSide, color) }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (frame != null) onFrame(pts, frame)
                } else {
                    codec.releaseOutputBuffer(outIdx, false)
                }
                if (pts > endUs) outputDone = true
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            ex.release()
        }
    }

    private fun rotationOf(context: Context, uri: Uri, format: MediaFormat): Int {
        if (format.containsKey(MediaFormat.KEY_ROTATION)) return format.getInteger(MediaFormat.KEY_ROTATION)
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        } catch (e: Exception) {
            0
        } finally {
            runCatching { r.release() }
        }
    }

    /**
     * Fast path: wraps the decoder's planes as Mats without copying, downsizes with INTER_AREA
     * (exact pixel-area averaging, NEON-optimised), converts colour at the small size.
     */
    private fun convertNative(img: Image, rotation: Int, longSide: Int, color: Boolean): Mat {
        val crop = img.cropRect
        val cw = crop.width() and 1.inv()
        val ch = crop.height() and 1.inv()
        val scale = longSide.toFloat() / max(cw, ch)
        val sw = max(16, ((cw * scale) / 2f).roundToInt() * 2)
        val sh = max(16, ((ch * scale) / 2f).roundToInt() * 2)
        val ten = img.format == ImageFormat.YCBCR_P010
        val y = img.planes[0]
        val depth = if (ten) CvType.CV_16UC1 else CvType.CV_8UC1
        require(y.pixelStride == (if (ten) 2 else 1))
        val yFull = Mat(img.height, img.width, depth, y.buffer, y.rowStride.toLong())
        val yRoi = yFull.submat(crop.top, crop.top + ch, crop.left, crop.left + cw)
        val ySmall = Mat()
        Imgproc.resize(yRoi, ySmall, Size(sw.toDouble(), sh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        yRoi.release(); yFull.release()
        val y8 = if (ten) Mat().also { ySmall.convertTo(it, CvType.CV_8U, 1.0 / 256.0); ySmall.release() } else ySmall
        var out = y8
        if (color) {
            val u = img.planes[1]
            val v = img.planes[2]
            val cwh = cw / 2
            val chh = ch / 2
            val uvSmall = Mat()
            val interleaved = u.pixelStride == (if (ten) 4 else 2)
            if (interleaved) {
                // Read from the U view as UV pairs: exact for NV12; for NV21 the V sample comes from the
                // neighbouring chroma pixel, which is invisible at tracking resolution.
                val nv12 = true
                val base = u
                val type = if (ten) CvType.CV_16UC2 else CvType.CV_8UC2
                val full = Mat(img.height / 2, img.width / 2, type, base.buffer, base.rowStride.toLong())
                val roi = full.submat(crop.top / 2, crop.top / 2 + chh, crop.left / 2, crop.left / 2 + cwh)
                Imgproc.resize(roi, uvSmall, Size(sw / 2.0, sh / 2.0), 0.0, 0.0, Imgproc.INTER_AREA)
                roi.release(); full.release()
                if (ten) { val t = Mat(); uvSmall.convertTo(t, CvType.CV_8U, 1.0 / 256.0); uvSmall.release(); t.copyTo(uvSmall); t.release() }
                val bgr = Mat()
                Imgproc.cvtColorTwoPlane(y8, uvSmall, bgr, if (nv12) Imgproc.COLOR_YUV2BGR_NV12 else Imgproc.COLOR_YUV2BGR_NV21)
                uvSmall.release(); y8.release()
                out = bgr
            } else {
                // Planar I420: resize U and V separately, interleave, convert.
                val type = if (ten) CvType.CV_16UC1 else CvType.CV_8UC1
                fun plane(pl: Image.Plane): Mat {
                    val full = Mat(img.height / 2, img.width / 2, type, pl.buffer, pl.rowStride.toLong())
                    val roi = full.submat(crop.top / 2, crop.top / 2 + chh, crop.left / 2, crop.left / 2 + cwh)
                    val small = Mat()
                    Imgproc.resize(roi, small, Size(sw / 2.0, sh / 2.0), 0.0, 0.0, Imgproc.INTER_AREA)
                    roi.release(); full.release()
                    if (ten) { val t = Mat(); small.convertTo(t, CvType.CV_8U, 1.0 / 256.0); small.release(); return t }
                    return small
                }
                val us = plane(u)
                val vs = plane(v)
                val merged = Mat()
                Core.merge(listOf(us, vs), merged)
                us.release(); vs.release()
                val bgr = Mat()
                Imgproc.cvtColorTwoPlane(y8, merged, bgr, Imgproc.COLOR_YUV2BGR_NV12)
                merged.release(); y8.release()
                out = bgr
            }
        }
        return rotate(out, rotation)
    }

    private fun rotate(m: Mat, rotation: Int): Mat {
        val code = when ((rotation % 360 + 360) % 360) {
            90 -> Core.ROTATE_90_CLOCKWISE
            180 -> Core.ROTATE_180
            270 -> Core.ROTATE_90_COUNTERCLOCKWISE
            else -> -1
        }
        if (code < 0) return m
        val r = Mat()
        Core.rotate(m, r, code)
        m.release()
        return r
    }

    private fun convert(img: Image, rotation: Int, longSide: Int, color: Boolean): Mat {
        val crop = img.cropRect
        val cw = crop.width()
        val ch = crop.height()
        val scale = longSide.toFloat() / max(cw, ch)
        val sw = max(16, (cw * scale).roundToInt())
        val sh = max(16, (ch * scale).roundToInt())
        val stepX = cw.toFloat() / sw
        val stepY = ch.toFloat() / sh
        val ten = img.format == ImageFormat.YCBCR_P010
        val yp = img.planes[0]
        val yb = yp.buffer
        val yrs = yp.rowStride
        val yps = yp.pixelStride
        val yHigh = if (ten || yps == 2) 1 else 0
        val ylim = yb.limit()
        fun luma(x: Int, y: Int): Int {
            val i = y * yrs + x * yps + yHigh
            return if (i < ylim) yb.get(i).toInt() and 0xFF else 0
        }
        val m: Mat
        if (!color) {
            val out = ByteArray(sw * sh)
            for (y in 0 until sh) {
                val y0 = crop.top + ((y + 0.25f) * stepY).toInt()
                val y1 = crop.top + min(ch - 1, ((y + 0.75f) * stepY).toInt())
                for (x in 0 until sw) {
                    val x0 = crop.left + ((x + 0.25f) * stepX).toInt()
                    val x1 = crop.left + min(cw - 1, ((x + 0.75f) * stepX).toInt())
                    out[y * sw + x] = ((luma(x0, y0) + luma(x1, y0) + luma(x0, y1) + luma(x1, y1)) shr 2).toByte()
                }
            }
            m = Mat(sh, sw, CvType.CV_8UC1)
            m.put(0, 0, out)
        } else {
            val up = img.planes[1]
            val vp = img.planes[2]
            val ub = up.buffer
            val vb = vp.buffer
            val crs = up.rowStride
            val cps = up.pixelStride
            val cHigh = if (ten) 1 else 0
            val ulim = ub.limit()
            val vlim = vb.limit()
            val out = ByteArray(sw * sh * 3)
            for (y in 0 until sh) {
                val yy = crop.top + ((y + 0.5f) * stepY).toInt()
                val y0 = crop.top + ((y + 0.25f) * stepY).toInt()
                val y1 = crop.top + min(ch - 1, ((y + 0.75f) * stepY).toInt())
                for (x in 0 until sw) {
                    val xx = crop.left + ((x + 0.5f) * stepX).toInt()
                    val x0 = crop.left + ((x + 0.25f) * stepX).toInt()
                    val x1 = crop.left + min(cw - 1, ((x + 0.75f) * stepX).toInt())
                    val l = (luma(x0, y0) + luma(x1, y0) + luma(x0, y1) + luma(x1, y1)) * 0.25f
                    val ci = (yy / 2) * crs + (xx / 2) * cps + cHigh
                    val u = (if (ci < ulim) ub.get(ci).toInt() and 0xFF else 128) - 128f
                    val v = (if (ci < vlim) vb.get(ci).toInt() and 0xFF else 128) - 128f
                    // BT.709 limited range → full-range BGR (what OpenCV models expect)
                    val yl = (l - 16f) * 1.164f
                    val r = yl + 1.793f * v
                    val g = yl - 0.213f * u - 0.533f * v
                    val b = yl + 2.112f * u
                    val o = (y * sw + x) * 3
                    out[o] = b.coerceIn(0f, 255f).toInt().toByte()
                    out[o + 1] = g.coerceIn(0f, 255f).toInt().toByte()
                    out[o + 2] = r.coerceIn(0f, 255f).toInt().toByte()
                }
            }
            m = Mat(sh, sw, CvType.CV_8UC3)
            m.put(0, 0, out)
        }
        val code = when ((rotation % 360 + 360) % 360) {
            90 -> Core.ROTATE_90_CLOCKWISE
            180 -> Core.ROTATE_180
            270 -> Core.ROTATE_90_COUNTERCLOCKWISE
            else -> -1
        }
        if (code < 0) return m
        val r = Mat()
        Core.rotate(m, r, code)
        m.release()
        return r
    }
}
