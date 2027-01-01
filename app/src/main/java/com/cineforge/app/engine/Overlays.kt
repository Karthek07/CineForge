@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.opengl.EGL14
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.cineforge.app.model.OverlayClip
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** An overlay as the GPU thread sees it: settings + its tracked subject (if attached). */
class OverlayRuntime(val o: OverlayClip, val box: BoxTrack?)

/** Tracking + in / out animations of overlays, evaluated per frame. */
object OverlayMotion {

    private fun easeOut(u: Float) = 1f - (1f - u).pow(3)
    private fun backOut(u: Float): Float {
        val c1 = 1.70158f
        val c3 = c1 + 1f
        val v = u - 1f
        return 1f + c3 * v * v * v + c1 * v * v
    }

    /** (in progress, out progress), 1 = fully in. */
    private fun phases(o: OverlayClip, compUs: Long, a: ClipAnim): Pair<Float, Float> {
        val local = (compUs - a.timing.clipStartUs) / 1000f
        val len = a.timing.clipLengthUs / 1000f
        val pin = if (o.anim.inType == 0) 1f else (local / o.anim.inMs.coerceAtLeast(50L)).coerceIn(0f, 1f)
        val pout = if (o.anim.outType == 0) 1f else ((len - local) / o.anim.outMs.coerceAtLeast(50L)).coerceIn(0f, 1f)
        return pin to pout
    }

    fun fade(o: OverlayClip, compUs: Long, a: ClipAnim): Float {
        val (pin, pout) = phases(o, compUs, a)
        var f = 1f
        if (o.anim.inType == 1 || o.anim.inType == 3) f *= easeOut(pin)
        if (o.anim.inType == 4) f *= (pin * 3f).coerceAtMost(1f)
        if (o.anim.outType == 1 || o.anim.outType == 3) f *= easeOut(pout)
        if (o.anim.outType == 4) f *= (pout * 3f).coerceAtMost(1f)
        return f
    }

    fun apply(h: ParamsHolder, ov: OverlayRuntime, t0: ClipTransform, compUs: Long, a: ClipAnim): ClipTransform {
        var t = t0
        val fl = ov.o.follow
        val box = ov.box
        if (fl != null && box != null) {
            h.boxInFrame(fl.clipId, box, compUs)?.let { b ->
                val f = if (fl.followSize && fl.refH > 1e-4f) (b[2] / fl.refH).coerceIn(0.05f, 20f) else 1f
                t = t.copy(x = b[0] - 0.5f + fl.offX * f, y = b[1] - 0.5f + fl.offY * f, scale = t.scale * f)
            }
        }
        val (pin, pout) = phases(ov.o, compUs, a)
        fun slide(dir: Int, e: Float, tt: ClipTransform): ClipTransform {
            val d = 1.15f * (1f - e)
            return when (dir) {
                0 -> tt.copy(x = tt.x - d)
                1 -> tt.copy(x = tt.x + d)
                2 -> tt.copy(y = tt.y - d)
                else -> tt.copy(y = tt.y + d)
            }
        }
        when (ov.o.anim.inType) {
            2 -> t = slide(ov.o.anim.inDir, easeOut(pin), t)
            3 -> t = t.copy(scale = t.scale * (0.6f + 0.4f * easeOut(pin)))
            4 -> t = t.copy(scale = t.scale * backOut(pin).coerceAtLeast(0.01f))
        }
        when (ov.o.anim.outType) {
            2 -> t = slide(ov.o.anim.outDir, easeOut(pout), t)
            3 -> t = t.copy(scale = t.scale * (0.6f + 0.4f * easeOut(pout)))
            4 -> t = t.copy(scale = t.scale * backOut(pout).coerceAtLeast(0.01f))
        }
        return t
    }
}

// ================================================================== overlay media on the GL thread

/** A texture with an overlay's current picture (video frame or photo), owned by one GL context. */
internal interface OverlaySource {
    val texId: Int
    val oes: Boolean
    val width: Int
    val height: Int
    /** Maps quad texture coordinates (y up) to the texture. */
    val matrix: FloatArray
    var lastUsed: Long
    val glContext: Any
    /** Makes the texture show the frame for source time [srcUs]; false if nothing to show. */
    fun prepare(srcUs: Long): Boolean
    fun release(glCurrent: Boolean)
}

private class ImageSource(context: Context, uri: Uri) : OverlaySource {
    override val texId: Int
    override val oes = false
    override val width: Int
    override val height: Int
    override val matrix = FloatArray(16).also {
        // Bitmap rows go top → bottom; flip so the quad's y-up coordinates read it upright.
        Matrix.setIdentityM(it, 0); Matrix.translateM(it, 0, 0f, 1f, 0f); Matrix.scaleM(it, 0, 1f, -1f, 1f)
    }
    override var lastUsed = SystemClock.uptimeMillis()
    override val glContext: Any = OverlaySources.owner()

    init {
        val bmp = Pictures.decode(context, uri) { dec, info ->
            val s = 8192f / max(info.size.width, info.size.height)
            if (s < 1f) dec.setTargetSize((info.size.width * s).roundToInt().coerceAtLeast(1), (info.size.height * s).roundToInt().coerceAtLeast(1))
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }.let { if (it.config != Bitmap.Config.ARGB_8888) it.copy(Bitmap.Config.ARGB_8888, false) else it }
        width = bmp.width
        height = bmp.height
        texId = if (bmp.hasAlpha()) straightAlphaTexture(bmp) else GlUtil.createTexture(bmp)
        bmp.recycle()
    }

    override fun prepare(srcUs: Long) = true
    override fun release(glCurrent: Boolean) {
        if (glCurrent) runCatching { GlUtil.deleteTexture(texId) }
    }

    /** Android bitmaps are premultiplied; the compositor wants straight alpha (no dark fringes on soft edges). */
    private fun straightAlphaTexture(b: Bitmap): Int {
        val buf = java.nio.ByteBuffer.allocateDirect(b.byteCount).order(java.nio.ByteOrder.nativeOrder())
        b.copyPixelsToBuffer(buf)
        val n = b.width * b.height
        for (i in 0 until n) {
            val a = buf.get(i * 4 + 3).toInt() and 255
            if (a in 1..254) for (k in 0..2) {
                val v = buf.get(i * 4 + k).toInt() and 255
                buf.put(i * 4 + k, ((v * 255 + a / 2) / a).coerceAtMost(255).toByte())
            }
        }
        buf.rewind()
        val ids = IntArray(1)
        android.opengl.GLES20.glGenTextures(1, ids, 0)
        android.opengl.GLES20.glBindTexture(android.opengl.GLES20.GL_TEXTURE_2D, ids[0])
        android.opengl.GLES20.glTexParameteri(android.opengl.GLES20.GL_TEXTURE_2D, android.opengl.GLES20.GL_TEXTURE_MIN_FILTER, android.opengl.GLES20.GL_LINEAR)
        android.opengl.GLES20.glTexParameteri(android.opengl.GLES20.GL_TEXTURE_2D, android.opengl.GLES20.GL_TEXTURE_MAG_FILTER, android.opengl.GLES20.GL_LINEAR)
        android.opengl.GLES20.glTexParameteri(android.opengl.GLES20.GL_TEXTURE_2D, android.opengl.GLES20.GL_TEXTURE_WRAP_S, android.opengl.GLES20.GL_CLAMP_TO_EDGE)
        android.opengl.GLES20.glTexParameteri(android.opengl.GLES20.GL_TEXTURE_2D, android.opengl.GLES20.GL_TEXTURE_WRAP_T, android.opengl.GLES20.GL_CLAMP_TO_EDGE)
        android.opengl.GLES20.glTexImage2D(android.opengl.GLES20.GL_TEXTURE_2D, 0, android.opengl.GLES20.GL_RGBA, b.width, b.height, 0,
            android.opengl.GLES20.GL_RGBA, android.opengl.GLES20.GL_UNSIGNED_BYTE, buf)
        return ids[0]
    }
}

/**
 * Frame-accurate overlay video decoding straight into an external texture: hardware decoder →
 * SurfaceTexture, frames before the wanted time are skipped without rendering, the wanted frame is
 * rendered and latched. Sequential playback costs one decode per frame; jumps seek to the previous
 * sync frame. Works the same in the live preview and in the (non-realtime) export.
 */
private class VideoSource(context: Context, uri: Uri, fps: Float) : OverlaySource {
    /** The decoder's texture. Some drivers show nothing when it is drawn twice without a new frame, so each frame is copied once. */
    private val ext: Int = GlUtil.createExternalTexture()
    override val oes = false
    override val texId: Int get() = pic
    private var pic = 0; private var fbo = 0; private var ten = false; private var copy: GlProgram? = null
    override val width: Int
    override val height: Int
    override val matrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val stm = FloatArray(16)
    override var lastUsed = SystemClock.uptimeMillis()
    override val glContext: Any = OverlaySources.owner()

    private val thread = HandlerThread("overlay-dec").apply { start() }
    private val st = SurfaceTexture(ext)
    private val surface: Surface
    private val ex = MediaExtractor()
    private val codec: MediaCodec
    private val lock = Object()
    private var available = false
    private val halfUs = (500_000f / fps.coerceIn(1f, 240f)).toLong().coerceAtLeast(2_000L)
    private var shownPts = Long.MIN_VALUE
    private var pendIdx = -1
    private var pendPts = 0L
    private var fed = false
    private var spoke = false
    private val csd = ArrayList<java.nio.ByteBuffer>()
    private var config = mutableListOf<java.nio.ByteBuffer>()
    private var inputEos = false
    private var outputEos = false
    private val info = MediaCodec.BufferInfo()

    init {
        st.setOnFrameAvailableListener({ synchronized(lock) { available = true; lock.notifyAll() } }, Handler(thread.looper))
        surface = Surface(st)
        ex.setDataSource(context, uri, null)
        val track = (0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: error("No video track")
        ex.selectTrack(track)
        val format = ex.getTrackFormat(track)
        val rot = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else {
            val r = com.cineforge.app.engine.SafeRetriever()
            try { r.setDataSource(context, uri); r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0 }
            catch (e: Exception) { 0 } finally { r.release() }
        }
        val w = format.getInteger(MediaFormat.KEY_WIDTH)
        val h = format.getInteger(MediaFormat.KEY_HEIGHT)
        if (rot % 180 != 0) { width = h; height = w } else { width = w; height = h }
        format.setInteger(MediaFormat.KEY_ROTATION, rot) // the decoder rotates into the surface
        for (k in listOf("csd-0", "csd-1", "csd-2")) if (format.containsKey(k)) format.getByteBuffer(k)?.let { csd += it.duplicate() }
        ten = format.containsKey(MediaFormat.KEY_COLOR_TRANSFER) && format.getInteger(MediaFormat.KEY_COLOR_TRANSFER).let { it == 6 || it == 7 } ||
            format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_HEVC && format.containsKey(MediaFormat.KEY_PROFILE) && format.getInteger(MediaFormat.KEY_PROFILE) != android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
        codec = VideoFrames.openDecoder(format, surface)
        if (ten) com.cineforge.app.CrashLog.log("second-picture", "10-bit video with ${codec.name}")
    }

    private var lastIdx = -1
    private var lastPts = 0L
    private fun dropLast() { if (lastIdx >= 0) { runCatching { codec.releaseOutputBuffer(lastIdx, false) }; lastIdx = -1 } }

    private fun seek(tUs: Long) {
        if (pendIdx >= 0) { runCatching { codec.releaseOutputBuffer(pendIdx, false) }; pendIdx = -1 }
        dropLast()
        ex.seekTo(tUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        // Flushing a decoder that was only just started throws away its set-up data (SPS / PPS), and some then never
        // give a picture. Nothing fed yet: nothing to flush. Fed but silent so far: hand it the set-up data again.
        if (fed) { codec.flush(); if (!spoke) config = csd.toMutableList() }
        inputEos = false
        outputEos = false
    }

    private val rd = SampleReader()

    private fun feed() {
        if (inputEos) return
        val i = codec.dequeueInputBuffer(0)
        if (i < 0) return
        val buf = codec.getInputBuffer(i) ?: return
        fed = true
        config.removeFirstOrNull()?.let { c -> buf.clear(); buf.put(c.duplicate()); codec.queueInputBuffer(i, 0, c.remaining(), 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG); return }
        val n = rd.read(ex)
        if (n < 0) {
            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            inputEos = true
        } else {
            rd.put(codec.getInputBuffer(i) ?: return)
            codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
            ex.advance()
        }
    }

    private fun latch(idx: Int, pts: Long) {
        synchronized(lock) { available = false }
        codec.releaseOutputBuffer(idx, true)
        val until = SystemClock.uptimeMillis() + 600
        synchronized(lock) {
            while (!available && SystemClock.uptimeMillis() < until) lock.wait(20)
            if (!available) com.cineforge.app.CrashLog.log("second-picture", "latch: no picture arrived for $pts")
            available = false
        }
        st.updateTexImage()
        st.getTransformMatrix(stm)
        keep()
        shownPts = pts
    }

    /** Copies the decoder's frame into [pic] (10 bits per colour for 10-bit video). */
    private fun keep() {
        val was = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, was, 0); val vp = IntArray(4); GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
        if (pic == 0) {
            val t = IntArray(1); GLES20.glGenTextures(1, t, 0); pic = t[0]
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pic)
            for (p in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, p, GLES20.GL_LINEAR)
            for (p in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, p, GLES20.GL_CLAMP_TO_EDGE)
            if (ten) GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, android.opengl.GLES30.GL_RGB10_A2, width, height, 0, GLES20.GL_RGBA, android.opengl.GLES30.GL_UNSIGNED_INT_2_10_10_10_REV, null)
            else GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            fbo = runCatching { GlUtil.createFboForTexture(pic) }.getOrElse {
                // No 10-bit pictures to draw into: half floats keep them just as well.
                ten = false; GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pic)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, android.opengl.GLES30.GL_RGBA16F, width, height, 0, GLES20.GL_RGBA, android.opengl.GLES30.GL_HALF_FLOAT, null); GlUtil.createFboForTexture(pic)
            }
        }
        val p = copy ?: GlProgram(PlaceFx.VERTEX, "#extension GL_OES_EGL_image_external : require\nprecision highp float;\nuniform samplerExternalOES uTex; uniform mat4 uM; varying vec2 vTexCoords;\nvoid main() { gl_FragColor = vec4(texture2D(uTex, (uM * vec4(vTexCoords, 0.0, 1.0)).xy).rgb, 1.0); }")
            .also { it.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE); copy = it }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo); GLES20.glViewport(0, 0, width, height); GLES20.glDisable(GLES20.GL_BLEND)
        p.use(); p.setSamplerTexIdUniform("uTex", ext, 0); p.setFloatsUniform("uM", stm); p.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, was[0]); GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
    }

    override fun prepare(srcUs: Long): Boolean {
        val far = shownPts == Long.MIN_VALUE || srcUs < shownPts - halfUs || srcUs > shownPts + 2_000_000L
        if (far && !(pendIdx >= 0 && srcUs >= pendPts - halfUs && srcUs <= pendPts + 2_000_000L)) seek(srcUs)
        val deadline = SystemClock.uptimeMillis() + 2_500
        while (SystemClock.uptimeMillis() < deadline) {
            if (pendIdx >= 0) {
                if (pendPts < srcUs - halfUs) {
                    // Too early, but maybe the last one there is: kept until a later one arrives.
                    dropLast(); lastIdx = pendIdx; lastPts = pendPts; pendIdx = -1; continue
                }
                dropLast()
                if (pendPts <= srcUs + halfUs) {
                    val i = pendIdx; pendIdx = -1
                    latch(i, pendPts)
                    return true
                }
                return shownPts != Long.MIN_VALUE // the next frame is still ahead: keep showing this one
            }
            if (outputEos) {
                // Asked for a moment after the last frame: hold the last frame.
                if (lastIdx >= 0) { val i = lastIdx; lastIdx = -1; latch(i, lastPts) }
                return shownPts != Long.MIN_VALUE
            }
            feed()
            val o = codec.dequeueOutputBuffer(info, 4_000)
            if (o >= 0 || o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) spoke = true
            if (o >= 0) {
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputEos = true
                if (info.size > 0 || !outputEos) { pendIdx = o; pendPts = info.presentationTimeUs }
                else codec.releaseOutputBuffer(o, false)
            }
        }
        if (shownPts == Long.MIN_VALUE) com.cineforge.app.CrashLog.log("second-picture", "${runCatching { codec.name }.getOrNull()} gives no picture")
        return shownPts != Long.MIN_VALUE
    }

    override fun release(glCurrent: Boolean) {
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { ex.release() }
        runCatching { surface.release() }
        runCatching { st.release() }
        thread.quitSafely()
        if (glCurrent) { runCatching { GlUtil.deleteTexture(ext) }; runCatching { copy?.delete() }; if (pic != 0) { runCatching { GlUtil.deleteFbo(fbo) }; runCatching { GlUtil.deleteTexture(pic) } } }
    }
}

/** Overlay sources per GL context (preview and export each have their own), released when unused. */
internal object OverlaySources {
    private val map = HashMap<String, OverlaySource>()
    private val failed = HashSet<String>()   // reported once per file
    private val failedAt = HashMap<String, Long>()

    /**
     * Who owns the textures made now: the GL thread together with its context. The context's address alone is
     * not enough: a new context (after an export, or an HDR switch) can get the address of a destroyed one, and a
     * kept texture number then meant some other picture. Every video pipeline has its own thread.
     */
    fun owner(): String = "${Thread.currentThread().id}:${EGL14.eglGetCurrentContext().nativeHandle}"

    @Synchronized
    fun get(context: Context, o: OverlayClip): OverlaySource? =
        getMedia(context, o.id, o.clip.uri, o.clip.isImage, o.clip.fps)

    /** Any clip's picture as a texture on the current GL context (overlays, two-shot transitions). */
    @Synchronized
    fun getMedia(context: Context, id: String, uri: String, isImage: Boolean, fps: Float): OverlaySource? {
        val ctx = owner()
        val key = "$ctx|$id|$uri"
        val now = SystemClock.uptimeMillis()
        // Drop sources nobody asked for in a while (other contexts: decoder only).
        val it = map.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key != key && now - e.value.lastUsed > 4_000) {
                e.value.release(glCurrent = e.value.glContext == ctx)
                it.remove()
            }
        }
        map[key]?.let { it.lastUsed = now; return it }
        failedAt[key]?.let { if (now - it < 2_000) return null }   // not again for every frame
        val src = runCatching {
            if (isImage) ImageSource(context, Uri.parse(uri)) else VideoSource(context, Uri.parse(uri), fps)
        }.onFailure { if (failed.add(uri)) com.cineforge.app.CrashLog.error("second-picture", it) }.getOrNull() ?: run { if (failedAt.size > 50) failedAt.clear(); failedAt[key] = now; return null }
        failedAt.remove(key); map[key] = src
        return src
    }

    /** Closes one again that isn't needed any more (its decoder is free for others). */
    @Synchronized
    fun close(id: String) {
        val ctx = owner(); val it = map.entries.iterator()
        while (it.hasNext()) { val e = it.next(); if (e.key.startsWith("$ctx|$id|")) { e.value.release(true); it.remove() } }
    }

    @Synchronized
    fun releaseContext() {
        val ctx = owner()
        val it = map.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.value.glContext == ctx) { e.value.release(true); it.remove() }
        }
    }
}

// ================================================================== the compositor

/**
 * Draws the overlay tracks over a main-track clip, last in its effect chain. Per overlay: key +
 * spill (source resolution) → matte choke / softness → ONE resample into the frame (the clip
 * transform shader: crop / keystone / Ken Burns / tracking / animation) → its own grade → shape,
 * border, shadow and blend mode in LINEAR light → onto the frame. Then cinema bars on top.
 * Media3's multi-input compositor only does straight-alpha "over" with the primary input on top
 * (and its compositor can't be replaced in Transformer), so blend modes, keying and grading are
 * done here, identically in preview and 4K/8K export.
 */
class OverlayCompositeEffect(
    private val holder: ParamsHolder,
    private val mainClipId: String,
    private val outWidth: Int,
    private val outHeight: Int,
    private val deep: Boolean = false,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        OverlayCompositeProgram(context.applicationContext, useHdr, holder, mainClipId, outWidth, outHeight, deep)
}

internal class Tex(var w: Int = 0, var h: Int = 0, var tex: Int = 0, var fbo: Int = 0) {
    fun ensure(nw: Int, nh: Int, hp: Boolean) {
        if (nw == w && nh == h && tex != 0) return
        free()
        w = nw; h = nh
        tex = GlUtil.createTexture(w, h, hp)
        fbo = GlUtil.createFboForTexture(tex)
    }
    fun focus() = GlUtil.focusFramebufferUsingCurrentContext(fbo, w, h)
    fun free() {
        if (tex != 0) { runCatching { GlUtil.deleteFbo(fbo) }; runCatching { GlUtil.deleteTexture(tex) } }
        tex = 0; fbo = 0; w = 0; h = 0
    }
}

private class OverlayCompositeProgram(
    private val context: Context,
    private val useHdr: Boolean,
    private val holder: ParamsHolder,
    private val mainClipId: String,
    private var outW: Int,
    private var outH: Int,
    deep: Boolean = false,
) : BaseGlShaderProgram(/* useHighPrecisionColorComponents= */ useHdr || deep, /* texturePoolCapacity= */ 1) {

    /** 16-bit working pictures (HDR, or the deep export): overlays keep the smoothness of the rest. */
    private val hp = useHdr || deep
    private val prepOes: GlProgram
    private val prep2d: GlProgram
    private val morph: GlProgram
    private val blur: GlProgram
    private val place: GlProgram
    private val unpremul: GlProgram
    private val comp: GlProgram
    private val copy: GlProgram
    private val adj: GlProgram
    private val thumb: GlProgram
    private val srcA = Tex()
    private val srcB = Tex()
    private val placed = Tex()
    private val unp = Tex()
    private val graded = Tex()
    private val acc = arrayOf(Tex(), Tex())
    private val grades = HashMap<String, CineGradeShaderProgram>()

    init {
        try {
            prepOes = Programs.get("over", VERTEX, prepSource(oes = true))
            prep2d = Programs.get("over", VERTEX, prepSource(oes = false))
            morph = Programs.get("over", VERTEX, MORPH)
            blur = Programs.get("over", VERTEX, BLUR)
            place = Programs.get("over", ClipTransformProgram.VERTEX, ClipTransformProgram.FRAGMENT)
            unpremul = Programs.get("over", VERTEX, UNPREMUL)
            comp = Programs.get("over", VERTEX, COMP)
            copy = Programs.get("over", VERTEX, COPY)
            adj = Programs.get("over", VERTEX, ADJUST)
            thumb = Programs.get("over", VERTEX, THUMB)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        for (pr in listOf(prepOes, prep2d, morph, blur, place, unpremul, comp, copy, adj, thumb)) {
            pr.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size { outW = inputWidth; outH = inputHeight; return Size(inputWidth, inputHeight) }

    private fun GlProgram.f(name: String, vararg v: Float) {
        try {
            if (v.size == 1) setFloatUniform(name, v[0]) else setFloatsUniform(name, v)
        } catch (e: Exception) {
            // optimised away
        }
    }

    private fun draw(pr: GlProgram) {
        pr.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun rgb(c: Int) = floatArrayOf(((c shr 16) and 255) / 255f, ((c shr 8) and 255) / 255f, (c and 255) / 255f)

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val saved = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
            val t = presentationTimeUs
            val active = holder.overlays.filter { ov ->
                val a = holder.anim[ov.o.id] ?: return@filter false
                t >= a.timing.clipStartUs && t < a.timing.clipStartUs + a.timing.clipLengthUs
            }
            val matteId = holder.matteOverlayId
            val bars = holder.paramsAt(mainClipId, t).bars
            scene = inputTexId
            val pplOn = active.any { it.o.people != OverlayClip.PEOPLE_FRONT || it.o.place != null } && peopleMask(inputTexId, t)
            var bg = inputTexId
            var accI = 0
            var showMatte = false
            for (ov in active) {
                if (ov.o.adjust) {
                    val target = acc[accI]
                    if (!adjustLayer(ov, bg, target, t, pplOn)) continue
                    bg = target.tex; accI = 1 - accI
                    continue
                }
                renderOverlay(ov, t) ?: continue
                if (ov.o.place != null && matteId != ov.o.id) {
                    // The people of the shot in a new place. Until they are found, the shot stays as it is.
                    val mk = pplNow; if (!pplOn || mk == null) continue
                    val target = acc[accI].also { it.ensure(outW, outH, hp) }
                    val fx = placeFx ?: PlaceFx(useHdr).also { placeFx = it }
                    val pic = if (lastGraded) graded.tex else placed.tex
                    fx.measure(ov.o, t, holder.realtime, inputTexId, pic, mk) { x, n -> grab(x, n) }
                    target.focus()
                    fx.draw(ov.o, inputTexId, pic, pplTex, pplN, outW, outH, holder.overlayAlphaAt(ov, t), holder.hdrWhite)
                    bg = target.tex; accI = 1 - accI
                    continue
                }
                val target = acc[accI].also { it.ensure(outW, outH, hp) }
                target.focus()
                val matte = matteId == ov.o.id
                val feet = if (ov.o.cast > 0.001f && !matte) { val f = feetOf(ov, bg, t); target.focus(); f } else 1f
                composite(ov, bg, t, matte, pplOn, feet)
                bg = target.tex
                accI = 1 - accI
                if (matte) { showMatte = true; break }
            }
            // Final: to the effect's output, cinema bars on top of everything.
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0])
            GLES20.glViewport(0, 0, outW, outH)
            copy.use()
            copy.setSamplerTexIdUniform("uBg", bg, 0)
            copy.f("uBars", if (showMatte) 0f else bars)
            copy.f("uDst", outW.toFloat(), outH.toFloat())
            draw(copy)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    // ---- the people in the shot (titles behind them, double exposure)
    private var scene = 0
    private var ppl: LiveMasks? = null
    private var pplTex = 0
    private var pplN = LiveMasks.N_LIVE
    private var pplSeen = -1
    private var pplNow: FloatArray? = null
    private var placeFx: PlaceFx? = null
    private val small = Tex()
    private val pplMask = listOf(Mask(id = "scene-people", type = MaskType.PEOPLE.id))

    /** A small display-referred copy of the shot, top row first. Keeps the framebuffer that was bound. */
    private fun grab(inputTexId: Int, longSide: Int): android.graphics.Bitmap {
        val k = min(1f, longSide.toFloat() / max(outW, outH))
        val w = (outW * k).roundToInt().coerceAtLeast(16); val h = (outH * k).roundToInt().coerceAtLeast(16)
        val saved = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
        val vp = IntArray(4); GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
        small.ensure(w, h, false); small.focus()
        thumb.use()
        thumb.setSamplerTexIdUniform("uTex", inputTexId, 0)
        thumb.f("uHdr", if (useHdr) 1f else 0f); thumb.f("uWhite", holder.hdrWhite)
        draw(thumb)
        val buf = java.nio.ByteBuffer.allocateDirect(w * h * 4).order(java.nio.ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0]); GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
        val b = ByteArray(w * h * 4); buf.get(b)
        val px = IntArray(w * h)
        for (y in 0 until h) { val src = (h - 1 - y) * w; for (x in 0 until w) { val o = (src + x) * 4
            px[y * w + x] = (0xFF shl 24) or ((b[o].toInt() and 255) shl 16) or ((b[o + 1].toInt() and 255) shl 8) or (b[o + 2].toInt() and 255) } }
        return android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
    }

    private fun peopleMask(inputTexId: Int, t: Long): Boolean {
        val l = ppl ?: LiveMasks(context).also { ppl = it }
        val m = runCatching { l.frame(pplMask, t, emptyList(), { grab(inputTexId, it) }, holder.realtime) { holder.onLiveMask?.invoke() } }
            .onFailure { com.cineforge.app.CrashLog.error("overlay-people", it) }.getOrNull()?.getOrNull(0) ?: return pplTex != 0
        if (pplSeen == l.version && pplTex != 0) return true
        pplSeen = l.version; pplNow = m
        val n = kotlin.math.sqrt(m.size.toDouble()).toInt(); pplN = n
        val b = ByteArray(n * n * 4)
        for (i in m.indices) { val v = (m[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte(); b[i * 4] = v; b[i * 4 + 1] = v; b[i * 4 + 2] = v; b[i * 4 + 3] = -1 }
        val buf = java.nio.ByteBuffer.allocateDirect(b.size); buf.put(b); buf.rewind()
        if (pplTex == 0) { val id = IntArray(1); GLES20.glGenTextures(1, id, 0); pplTex = id[0] }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pplTex)
        for (p in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, p, GLES20.GL_LINEAR)
        for (p in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, p, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, n, n, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        return true
    }

    // ---- where the overlay's subject touches the ground (its lowest visible row), steadied over time
    private val feetTex = Tex()
    private val feetY = HashMap<String, Pair<Float, Long>>()
    private fun feetOf(ov: OverlayRuntime, bg: Int, t: Long): Float {
        val n = 96
        feetTex.ensure(n, n, false); feetTex.focus()
        composite(ov, bg, t, matte = true, pplOn = false, feet = 1f)
        val buf = java.nio.ByteBuffer.allocateDirect(n * n * 4).order(java.nio.ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, n, n, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        var y = 1f
        for (row in 0 until n) {   // bottom row of the frame first
            var c = 0
            for (x in 0 until n) if ((buf.get((row * n + x) * 4).toInt() and 255) > 128) c++
            if (c >= 2) { y = 1f - row.toFloat() / n; break }
        }
        val old = feetY[ov.o.id]
        val v = if (old != null && t >= old.second && t - old.second < 200_000L) old.first * 0.75f + y * 0.25f else y
        feetY[ov.o.id] = v to t
        return v
    }

    private var titleFx: TitleFx? = null
    private var lastMapping: TransformMapping? = null
    private var lastGraded = false

    /** Key + refine + place (+ grade) one overlay. Returns null when it has nothing to show. */
    private fun renderOverlay(ov: OverlayRuntime, t: Long): Boolean? {
        val o = ov.o
        val a = holder.anim[o.id] ?: return null
        val src = OverlaySources.get(context, o) ?: return null
        // A decoder problem skips this overlay for the frame instead of stopping the whole video.
        if (runCatching { src.prepare(a.timing.sourceUs(t)) }.getOrDefault(false) != true) return null

        // ---- 1. key + spill at source resolution (≤ 4096 on the long side)
        val sc = min(1f, 4096f / max(src.width, src.height))
        val sw = (src.width * sc).roundToInt().coerceAtLeast(2)
        val sh = (src.height * sc).roundToInt().coerceAtLeast(2)
        srcA.ensure(sw, sh, hp) // float in HDR and in the 16-bit export
        srcB.ensure(sw, sh, hp)
        val key = o.key?.takeIf { it.enabled }
        val refine = key != null && (key.choke != 0f || key.softness > 0.001f)
        srcA.focus()
        val pr = if (src.oes) prepOes else prep2d
        pr.use()
        pr.setSamplerTexIdUniform("uTex", src.texId, 0)
        pr.setFloatsUniform("uTexMatrix", src.matrix)
        pr.f("uKeyOn", if (key != null) 1f else 0f)
        key?.let { k ->
            val c = rgb(k.color)
            pr.f("uKey", c[0], c[1], c[2])
            pr.f("uStrength", k.strength)
            pr.f("uSpill", k.spill)
        }
        pr.f("uPremul", if (refine) 0f else 1f)
        pr.f("uFrom", if (o.clip.isImage) 0f else HdrColor.from(o.clip.colorTransfer)); pr.f("uTo", if (useHdr) 1f else 0f); pr.f("uFilmWhite", holder.hdrWhite)
        draw(pr)
        var srcTex = srcA.tex
        if (refine && key != null) {
            val short = min(sw, sh).toFloat()
            val r = (kotlin.math.abs(key.choke) * short * 0.012f).coerceAtMost(12f)
            val sigma = (key.softness * short * 0.004f).coerceAtMost(6f)
            fun pass(p: GlProgram, from: Tex, to: Tex, dx: Float, dy: Float, premul: Boolean) {
                to.focus()
                p.use()
                p.setSamplerTexIdUniform("uTex", from.tex, 0)
                p.f("uStep", dx / sw, dy / sh)
                p.f("uR", r)
                p.f("uMode", if (key.choke > 0f) 1f else -1f)
                p.f("uSigma", sigma)
                p.f("uPremul", if (premul) 1f else 0f)
                draw(p)
            }
            var cur = srcA; var oth = srcB
            if (r >= 0.5f) {
                pass(morph, cur, oth, 1f, 0f, false); cur = oth.also { oth = cur }
                pass(morph, cur, oth, 0f, 1f, sigma < 0.3f); cur = oth.also { oth = cur }
            }
            if (sigma >= 0.3f || r < 0.5f) {
                pass(blur, cur, oth, 1f, 0f, false); cur = oth.also { oth = cur }
                pass(blur, cur, oth, 0f, 1f, true); cur = oth.also { oth = cur }
            }
            srcTex = cur.tex
        }

        // ---- the title's own animation
        if (o.words.isNotEmpty()) srcTex = runCatching { (titleFx ?: TitleFx(hp, if (useHdr) holder.hdrWhite else 0f).also { titleFx = it }).words(o, srcTex, sw, sh, (t - a.timing.clipStartUs) / 1000f) }
            .onFailure { com.cineforge.app.CrashLog.error("word-fx", it) }.getOrDefault(srcTex)
        else if (o.titleFx > 0) srcTex = runCatching { (titleFx ?: TitleFx(hp, if (useHdr) holder.hdrWhite else 0f).also { titleFx = it }).draw(o, srcTex, sw, sh, (t - a.timing.clipStartUs) / 1000f, a.timing.clipLengthUs / 1000f) }
            .onFailure { com.cineforge.app.CrashLog.error("title-fx", it) }.getOrDefault(srcTex)

        // ---- 2. one resample into the frame
        placed.ensure(outW, outH, hp)
        placed.focus()
        val tr = holder.transformAt(o.id, t)
        val edit = holder.cropEditClipId == o.id
        var m = TransformMapping.of(tr, sw.toFloat(), sh.toFloat(), outW.toFloat(), outH.toFloat(), edit)
        holder.stabAt(o.id, t)?.let { (st, i) -> m = TransformMapping.withStab(m, st, i, sw.toFloat(), sh.toFloat()) }
        // 3D title: follow the tracked surface (output px at t → output px when it was placed).
        o.plane?.let { pl ->
            PlaneTracker.at(pl, t)?.let { hn ->
                val s = doubleArrayOf(outW.toDouble(), 0.0, 0.0, 0.0, outH.toDouble(), 0.0, 0.0, 0.0, 1.0)
                val si = doubleArrayOf(1.0 / outW, 0.0, 0.0, 0.0, 1.0 / outH, 0.0, 0.0, 0.0, 1.0)
                val g = Geometry.mul(s, Geometry.mul(Geometry.inv(hn), si))
                // The picture-edge mapping is affine: linearise the surface warp at the frame centre.
                val cx = outW / 2.0; val cy = outH / 2.0
                val p0 = Geometry.apply(g, cx, cy); val px = Geometry.apply(g, cx + 1, cy); val py = Geometry.apply(g, cx, cy + 1)
                val a = px[0] - p0[0]; val b = py[0] - p0[0]; val c = px[1] - p0[1]; val d = py[1] - p0[1]
                val lin = doubleArrayOf(a, b, p0[0] - a * cx - b * cy, c, d, p0[1] - c * cx - d * cy)
                val q = m.pic
                val pic = doubleArrayOf(
                    q[0] * lin[0] + q[1] * lin[3], q[0] * lin[1] + q[1] * lin[4], q[0] * lin[2] + q[1] * lin[5] + q[2],
                    q[3] * lin[0] + q[4] * lin[3], q[3] * lin[1] + q[4] * lin[4], q[3] * lin[2] + q[4] * lin[5] + q[5],
                )
                m = TransformMapping(Geometry.mul(m.h, g), pic, m.crop, m.picFoot, m.picW, m.picH)
            }
        }
        lastMapping = m
        place.use()
        place.setSamplerTexIdUniform("uTex", srcTex, 0)
        val h = m.h
        place.f("uSrc", sw.toFloat(), sh.toFloat())
        place.f("uDst", outW.toFloat(), outH.toFloat())
        place.f("uH0", h[0].toFloat(), h[1].toFloat(), h[2].toFloat())
        place.f("uH1", h[3].toFloat(), h[4].toFloat(), h[5].toFloat())
        place.f("uH2", h[6].toFloat(), h[7].toFloat(), h[8].toFloat())
        val q = m.pic
        place.f("uP", q[0].toFloat(), q[1].toFloat(), q[3].toFloat(), q[4].toFloat())
        place.f("uPT", q[2].toFloat(), q[5].toFloat())
        place.f("uCrop", m.crop[0], m.crop[1], m.crop[2], m.crop[3])
        place.f("uPicFoot", m.picFoot)
        place.f("uAlpha", 1f)
        place.f("uFast", if (holder.realtime) 1f else 0f)
        draw(place)

        // ---- 3. the overlay's own grade (on straight colour)
        lastGraded = false
        if (holder.clipParams.containsKey(o.id) && holder.matteOverlayId != o.id) {
            unp.ensure(outW, outH, hp)
            graded.ensure(outW, outH, hp)
            unp.focus()
            unpremul.use()
            unpremul.setSamplerTexIdUniform("uTex", placed.tex, 0)
            draw(unpremul)
            val g = grades.getOrPut(o.id) { CineGradeShaderProgram(useHdr, holder, o.id, drawBars = false, highPrecision = hp) }
            g.configure(outW, outH)
            graded.focus()
            g.drawFrame(unp.tex, t)
            lastGraded = true
        }
        return true
    }

    /** Adjustment layer: grades everything below it ([bg]) and mixes it in. False when it changes nothing. */
    private fun adjustLayer(ov: OverlayRuntime, bg: Int, target: Tex, t: Long, pplOn: Boolean): Boolean {
        val o = ov.o
        val alpha = holder.overlayAlphaAt(ov, t)
        if (!holder.clipParams.containsKey(o.id) || alpha < 0.002f) return false
        graded.ensure(outW, outH, hp)
        val g = grades.getOrPut(o.id) { CineGradeShaderProgram(useHdr, holder, o.id, drawBars = false, highPrecision = hp) }
        g.configure(outW, outH)
        graded.focus()
        g.drawFrame(bg, t)
        target.ensure(outW, outH, hp); target.focus()
        adj.use()
        adj.setSamplerTexIdUniform("uBg", bg, 0)
        adj.setSamplerTexIdUniform("uOv", graded.tex, 1)
        adj.setSamplerTexIdUniform("uPpl", if (pplOn) pplTex else bg, 2)
        adj.setSamplerTexIdUniform("uScene", if (scene != 0) scene else bg, 3)
        adj.f("uOpacity", alpha)
        adj.f("uPplMode", if (pplOn) o.people.toFloat() else 0f)
        adj.f("uPplTx", 1f / pplN)
        adj.f("uHdr", if (useHdr) 1f else 0f)
        adj.f("uHdrWhite", holder.hdrWhite)
        draw(adj)
        return true
    }

    private fun composite(ov: OverlayRuntime, bg: Int, t: Long, matte: Boolean, pplOn: Boolean, feet: Float) {
        val o = ov.o
        val m = lastMapping ?: return
        comp.use()
        comp.setSamplerTexIdUniform("uBg", bg, 0)
        comp.setSamplerTexIdUniform("uOv", if (lastGraded) graded.tex else placed.tex, 1)
        comp.setSamplerTexIdUniform("uOvA", placed.tex, 2)
        comp.f("uGraded", if (lastGraded) 1f else 0f)
        comp.f("uDst", outW.toFloat(), outH.toFloat())
        comp.f("uOpacity", holder.overlayAlphaAt(ov, t))
        comp.f("uBlend", o.blend.toFloat())
        val q = m.pic
        comp.f("uP", q[0].toFloat(), q[1].toFloat(), q[3].toFloat(), q[4].toFloat())
        comp.f("uPT", q[2].toFloat(), q[5].toFloat())
        comp.f("uPic", m.picW, m.picH)
        comp.f("uPicFoot", m.picFoot)
        val s = o.shape
        val short = min(m.picW, m.picH)
        val edit = holder.cropEditClipId == o.id
        comp.f("uShape", if (edit) 0f else s.kind.toFloat(), s.corner * short, s.feather * short, if (edit) 0f else s.borderWidth * short)
        val bc = rgb(s.borderColor)
        comp.f("uBorderCol", bc[0], bc[1], bc[2])
        val frameShort = min(outW, outH).toFloat()
        val shadowOn = if (o.key?.enabled == true || edit) 0f else s.shadow
        comp.f("uShadow", shadowOn, max(1f, s.shadowBlur * short), s.shadowX * frameShort, s.shadowY * frameShort)
        comp.f("uHdr", if (useHdr) 1f else 0f)
        comp.f("uHdrWhite", holder.hdrWhite)
        comp.f("uMatte", if (matte) 1f else 0f)
        val mt = o.mask?.let { maskTex(it) } ?: 0
        comp.f("uMaskOn", if (mt != 0) 1f else 0f)
        comp.setSamplerTexIdUniform("uMaskImg", if (mt != 0) mt else placed.tex, 3)
        // Standing in the scene: people in front, wrapped light, a shadow on the ground.
        comp.setSamplerTexIdUniform("uPpl", if (pplOn) pplTex else placed.tex, 4)
        comp.setSamplerTexIdUniform("uScene", if (scene != 0) scene else bg, 5)
        comp.f("uPplMode", if (pplOn) o.people.toFloat() else 0f)
        comp.f("uPplTx", 1f / pplN)
        comp.f("uBackdrop", if (o.people == OverlayClip.PEOPLE_INSIDE) o.backdrop else 0f)
        comp.f("uWrap", o.wrap)
        comp.f("uCast", o.cast, o.castLen, o.castDir, feet)
        draw(comp)
    }

    private val masks = HashMap<String, Int>()
    /** A mask image as a single-channel texture (cached per file). */
    private fun maskTex(path: String): Int = masks.getOrPut(path) {
        runCatching {
            val b = android.graphics.BitmapFactory.decodeFile(path) ?: return@runCatching 0
            val t = GlUtil.createTexture(b)
            b.recycle(); t
        }.getOrDefault(0)
    }

    override fun release() {
        super.release()
        runCatching { masks.values.forEach { if (it != 0) GlUtil.deleteTexture(it) } }
        try {
            for (pr in listOf(prepOes, prep2d, morph, blur, place, unpremul, comp, copy, adj, thumb)) Programs.drop(pr)
        } catch (e: GlUtil.GlException) {
            // ignore
        }
        titleFx?.release(); titleFx = null
        placeFx?.release(); placeFx = null
        ppl?.close(); runCatching { if (pplTex != 0) GlUtil.deleteTexture(pplTex) }; small.free(); feetTex.free()
        srcA.free(); srcB.free(); placed.free(); unp.free(); graded.free(); acc.forEach { it.free() }
        grades.values.forEach { runCatching { it.release() } }
        grades.clear()
    }

    companion object {
        /** Adjustment layer: the graded picture over the one below, everywhere, or only behind / on people. */
        val ADJUST: String get() = """
precision highp float;
uniform sampler2D uBg; uniform sampler2D uOv; uniform sampler2D uPpl; uniform sampler2D uScene;
uniform float uOpacity; uniform float uPplMode; uniform float uPplTx; uniform float uHdr; uniform float uHdrWhite;
varying vec2 vTexCoords;
""" + COMP.substring(COMP.indexOf("vec3 guide("), COMP.indexOf("\n}\n", COMP.indexOf("float people(")) + 3) + """
void main() {
  float a = uOpacity;
  if (uPplMode > 0.5) { float who = people(vTexCoords); a *= uPplMode > 1.5 ? who : 1.0 - who; }
  vec4 b = texture2D(uBg, vTexCoords);
  gl_FragColor = vec4(mix(b.rgb, texture2D(uOv, vTexCoords).rgb, a), b.a);
}
"""

        const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vTexCoords;
void main() {
  gl_Position = aFramePosition;
  vTexCoords = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""

        /**
         * [PREP] for a video texture ([oes]) or a picture. Written out rather than #ifdef'd: some drivers (the
         * Android emulator's) look for "samplerExternalOES" in the text, even where it's compiled out, and then
         * sample the video bound to that unit instead of the picture.
         */
        fun prepSource(oes: Boolean): String =
            if (oes) "#extension GL_OES_EGL_image_external : require\n" + PREP.replace("uniform sampler2D uTex;", "uniform samplerExternalOES uTex;") else PREP

        /** Source → straight or premultiplied RGBA with the key matte in alpha and spill removed. */
        const val PREP = """
precision highp float;
uniform sampler2D uTex;
uniform mat4 uTexMatrix;
uniform float uKeyOn;
uniform vec3 uKey;
uniform float uStrength;
uniform float uSpill;
uniform float uPremul;
varying vec2 vTexCoords;
""" + HdrColor.GLSL + """

const vec3 LW = vec3(0.2126, 0.7152, 0.0722);
vec3 toYcc(vec3 c) { float y = dot(c, LW); return vec3(y, (c.b - y) / 1.8556, (c.r - y) / 1.5748); }
vec3 toRgb(vec3 p) {
  float r = p.x + 1.5748 * p.z;
  float b = p.x + 1.8556 * p.y;
  float g = (p.x - 0.2126 * r - 0.0722 * b) / 0.7152;
  return vec3(r, g, b);
}

void main() {
  vec2 uv = (uTexMatrix * vec4(vTexCoords, 0.0, 1.0)).xy;
  vec4 s = texture2D(uTex, uv);
  vec3 c = clamp(s.rgb, 0.0, 1.0);
  float a = s.a;
  if (uKeyOn > 0.5) {
    // Chroma-angle keyer: rotate the chroma plane so the screen colour lies on +x. Screen-ness =
    // chroma along the screen hue minus off-hue chroma (so yellows / cyans survive a green key),
    // normalised by the screen's own saturation, so it works for any screen colour and exposure.
    vec3 k = toYcc(uKey);
    float kmag = max(length(k.yz), 1e-3);
    vec2 kd = k.yz / kmag;
    vec2 kp = vec2(-kd.y, kd.x);
    vec3 p = toYcc(c);
    float x = dot(p.yz, kd);
    float y = dot(p.yz, kp);
    float hue = 1.2;
    float sn = (x - abs(y) * hue) / kmag;
    float hi = mix(0.95, 0.22, uStrength);
    float lo = hi * 0.3;
    a *= 1.0 - smoothstep(lo, hi, sn);
    // Spill: pull chroma along the screen hue back to the off-hue level (luma kept).
    float x2 = x - uSpill * max(x - abs(y) * hue, 0.0);
    c = clamp(toRgb(vec3(p.x, x2 * kd + y * kp)), 0.0, 1.0);
  }
  c = intoFilm(c);
  gl_FragColor = uPremul > 0.5 ? vec4(c * a, a) : vec4(c, a);
}
"""

        /** Separable erode (uMode +1) / dilate (−1) of the matte, radius uR texels. */
        const val MORPH = """
precision highp float;
uniform sampler2D uTex;
uniform vec2 uStep;
uniform float uR;
uniform float uMode;
uniform float uPremul;
varying vec2 vTexCoords;
void main() {
  vec4 c = texture2D(uTex, vTexCoords);
  float a = c.a;
  for (int i = 1; i <= 12; i++) {
    if (float(i) > uR + 0.5) break;
    float w = clamp(uR + 1.0 - float(i), 0.0, 1.0);
    float a1 = texture2D(uTex, vTexCoords + uStep * float(i)).a;
    float a2 = texture2D(uTex, vTexCoords - uStep * float(i)).a;
    float m = uMode > 0.0 ? min(a1, a2) : max(a1, a2);
    a = uMode > 0.0 ? min(a, mix(a, m, w)) : max(a, mix(a, m, w));
  }
  gl_FragColor = uPremul > 0.5 ? vec4(c.rgb * a, a) : vec4(c.rgb, a);
}
"""

        /** Separable Gaussian of the matte (edge softness); colour from the centre. */
        const val BLUR = """
precision highp float;
uniform sampler2D uTex;
uniform vec2 uStep;
uniform float uSigma;
uniform float uPremul;
varying vec2 vTexCoords;
void main() {
  vec4 c = texture2D(uTex, vTexCoords);
  float a = c.a;
  if (uSigma > 0.05) {
    float sum = 1.0;
    float k = -0.5 / (uSigma * uSigma);
    for (int i = 1; i <= 18; i++) {
      float fi = float(i);
      if (fi > uSigma * 3.0 + 0.5) break;
      float w = exp(fi * fi * k);
      a += w * (texture2D(uTex, vTexCoords + uStep * fi).a + texture2D(uTex, vTexCoords - uStep * fi).a);
      sum += 2.0 * w;
    }
    a /= sum;
  }
  gl_FragColor = uPremul > 0.5 ? vec4(c.rgb * a, a) : vec4(c.rgb, a);
}
"""

        const val UNPREMUL = """
precision highp float;
uniform sampler2D uTex;
varying vec2 vTexCoords;
void main() {
  vec4 c = texture2D(uTex, vTexCoords);
  gl_FragColor = vec4(c.a > 1e-4 ? c.rgb / c.a : vec3(0.0), 1.0);
}
"""

        /** Display-referred copy for the AI. */
        const val THUMB = """
precision highp float;
uniform sampler2D uTex;
uniform float uHdr;
uniform float uWhite;
varying vec2 vTexCoords;
void main() {
  vec3 c = max(texture2D(uTex, vTexCoords).rgb, 0.0);
  if (uHdr > 0.5) c = pow(clamp(c / uWhite, 0.0, 1.0), vec3(1.0 / 2.2));
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""

        const val COPY = """
precision highp float;
uniform sampler2D uBg;
uniform float uBars;
uniform vec2 uDst;
varying vec2 vTexCoords;
void main() {
  vec3 d = texture2D(uBg, vTexCoords).rgb;
  if (uBars > 0.5) {
    float fa = uDst.x / uDst.y;
    if (fa < uBars) { float b = (1.0 - fa / uBars) * 0.5; if (vTexCoords.y < b || vTexCoords.y > 1.0 - b) d = vec3(0.0); }
    else { float b = (1.0 - uBars / fa) * 0.5; if (vTexCoords.x < b || vTexCoords.x > 1.0 - b) d = vec3(0.0); }
  }
  gl_FragColor = vec4(d, 1.0);
}
"""

        /** Shape / border / shadow + blend mode in linear light. */
        const val COMP = """
precision highp float;
uniform sampler2D uBg;
uniform sampler2D uOv;
uniform sampler2D uOvA;
uniform float uGraded;
uniform vec2 uDst;
uniform float uOpacity;
uniform float uBlend;
uniform vec4 uP;
uniform vec2 uPT;
uniform vec2 uPic;
uniform float uPicFoot;
uniform vec4 uShape;
uniform vec3 uBorderCol;
uniform vec4 uShadow;
uniform float uHdr;
uniform float uHdrWhite;
uniform float uMaskOn;
uniform sampler2D uMaskImg;
uniform float uMatte;
uniform sampler2D uPpl;       // people in the shot (top row first)
uniform sampler2D uScene;     // the shot itself (guide for their edges)
uniform float uPplMode;       // 0 in front, 1 behind people, 2 inside people
uniform float uPplTx;
uniform float uBackdrop;
uniform float uWrap;
uniform vec4 uCast;           // strength, length (< 0 away from the camera), direction, ground line (0 top .. 1 bottom)
varying vec2 vTexCoords;

vec3 lin(vec3 c) { return uHdr > 0.5 ? max(c, 0.0) / uHdrWhite : pow(max(c, 0.0), vec3(2.2)); }
vec3 enc(vec3 l) { return uHdr > 0.5 ? max(l, 0.0) * uHdrWhite : pow(clamp(l, 0.0, 1.0), vec3(1.0 / 2.2)); }

// Signed distance (picture px) to the overlay's shape; < 0 inside.
float sdShape(vec2 c) {
  vec2 h = uPic * 0.5;
  vec2 q = c - h;
  if (uShape.x > 1.5) {
    return (length(q / h) - 1.0) * min(h.x, h.y);
  }
  float r = uShape.x > 0.5 ? min(uShape.y, min(h.x, h.y)) : 0.0;
  vec2 d = abs(q) - h + r;
  return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - r;
}

float softLight(float b, float s) {
  if (s <= 0.5) return b - (1.0 - 2.0 * s) * b * (1.0 - b);
  float d = b <= 0.25 ? ((16.0 * b - 12.0) * b + 4.0) * b : sqrt(b);
  return b + (2.0 * s - 1.0) * (d - b);
}

vec3 blend(vec3 b, vec3 s) {
  int m = int(uBlend + 0.5);
  if (m == 1) return b + s - b * s;                                   // Screen
  if (m == 2) return b * s;                                           // Multiply
  if (m == 3) {                                                       // Overlay
    vec3 lo = 2.0 * b * s;
    vec3 hi = 1.0 - 2.0 * (1.0 - b) * (1.0 - s);
    return mix(lo, hi, step(0.5, b));
  }
  if (m == 4) return vec3(softLight(b.r, s.r), softLight(b.g, s.g), softLight(b.b, s.b));
  if (m == 5) return b + s;                                           // Add
  if (m == 6) return max(b, s);                                       // Lighten
  if (m == 7) return min(b, s);                                       // Darken
  if (m == 8) return abs(b - s);                                      // Difference
  return s;
}

// The overlay's coverage anywhere in the frame.
float ovA(vec2 uv) {
  if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) return 0.0;
  float a = texture2D(uOvA, uv).a;
  if (uMaskOn > 0.5) {
    vec2 p = vec2(uv.x * uDst.x, (1.0 - uv.y) * uDst.y);
    vec2 c = vec2(uP.x * p.x + uP.y * p.y, uP.z * p.x + uP.w * p.y) + uPT;
    a *= texture2D(uMaskImg, clamp(c / uPic, 0.0, 1.0)).r;
  }
  return a;
}

vec3 guide(vec2 uv) { vec3 c = max(texture2D(uScene, uv).rgb, 0.0); return uHdr > 0.5 ? sqrt(c / uHdrWhite) : c; }

// People's coverage with its edge snapped to the full-size picture.
float people(vec2 uv) {
  vec2 st = vec2(uv.x, 1.0 - uv.y);
  float m = texture2D(uPpl, st).r;
  if (m < 0.03 || m > 0.97) return m;
  vec3 c0 = guide(uv);
  float s = 0.0; float ws = 0.0;
  for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
    vec2 o = vec2(float(i), float(j)) * uPplTx * 0.7;
    vec3 d = guide(uv + vec2(o.x, -o.y)) - c0;
    float w = exp(-dot(d, d) * 70.0) * exp(-float(i * i + j * j) * 0.2);
    s += texture2D(uPpl, st + o).r * w; ws += w;
  }
  return s / max(ws, 1e-5);
}

void main() {
  vec2 p = vec2(vTexCoords.x * uDst.x, (1.0 - vTexCoords.y) * uDst.y);
  vec2 c = vec2(uP.x * p.x + uP.y * p.y, uP.z * p.x + uP.w * p.y) + uPT;
  vec3 bg = lin(texture2D(uBg, vTexCoords).rgb);

  vec4 ovp = texture2D(uOv, vTexCoords);
  float a = uGraded > 0.5 ? texture2D(uOvA, vTexCoords).a : ovp.a;
  vec3 ou = uGraded > 0.5 ? ovp.rgb : (ovp.a > 1e-4 ? ovp.rgb / ovp.a : vec3(0.0));

  float aa = max(uPicFoot, 1e-3);
  if (uMaskOn > 0.5) a *= texture2D(uMaskImg, clamp(c / uPic, 0.0, 1.0)).r;
  float d = sdShape(c);
  if (uShape.x > 0.5) {
    float fw = uShape.z;
    a *= 1.0 - smoothstep(-fw - 0.5 * aa, 0.5 * aa, d);
  }
  vec3 ol = lin(ou);
  if (uShape.w > 0.0) {
    float inside = 1.0 - smoothstep(-0.5 * aa, 0.5 * aa, d);
    float band = inside * smoothstep(-uShape.w - 0.5 * aa, -uShape.w + 0.5 * aa, d);
    ol = mix(ol, lin(uBorderCol), band);
    a = max(a, band);
  }
  if (uMatte > 0.5) {
    gl_FragColor = vec4(vec3(a), 1.0);
    return;
  }
  float asp = uDst.x / uDst.y;
  // Double exposure: only the silhouette stays, slightly drained of colour so the second picture reads.
  float who = uPplMode > 0.5 ? people(vTexCoords) : 0.0;
  if (abs(uBackdrop) > 0.001) {
    float k = abs(uBackdrop) * uOpacity;
    bg = mix(bg, mix(vec3(dot(bg, vec3(0.2126, 0.7152, 0.0722))), bg, 0.35), k);
    bg = mix(bg, vec3(uBackdrop > 0.0 ? 0.92 : 0.004), k * (1.0 - who));
  }
  // Ground shadow: the subject's own silhouette laid down from its feet, softer and lighter with distance,
  // plus the dark contact line right where it stands.
  if (uCast.x > 0.001) {
    float y = 1.0 - vTexCoords.y;                       // 0 top .. 1 bottom, in frame heights
    float dy = y - uCast.w;
    float len = abs(uCast.y) < 0.05 ? 0.05 : uCast.y;
    float h = dy / len;                                 // height on the body that shades this point
    float s = 0.0;
    if (h > -0.01 && h < 1.2) {
      float blur = 0.0015 + 0.022 * max(h, 0.0);
      float ws = 0.0;
      for (int j = -2; j <= 2; j++) for (int i = -3; i <= 3; i++) {
        vec2 o = vec2(float(i) / 3.0, float(j) / 2.0);
        float w = exp(-dot(o, o) * 1.4);
        vec2 q = vec2(vTexCoords.x + (-uCast.z * max(h, 0.0) * 0.7 + o.x * blur) / asp, 1.0 - (uCast.w - max(h, 0.004) + o.y * blur));
        s += ovA(q) * w; ws += w;
      }
      s = s / ws * exp(-1.1 * max(h, 0.0)) * smoothstep(-0.01, 0.0, h);
    }
    float c0 = 0.0;
    for (int i = -4; i <= 4; i++) c0 += ovA(vec2(vTexCoords.x + float(i) * 0.004 / asp, 1.0 - (uCast.w - 0.012)));
    float contact = c0 / 9.0 * exp(-(dy / 0.007) * (dy / 0.007));
    float k = clamp(max(s * 0.75, contact * 0.9) * uCast.x * uOpacity, 0.0, 0.95);
    bg *= mix(vec3(1.0), vec3(0.10, 0.12, 0.16), k);    // sky light still reaches the shade
  }
  // Light wrap: the blurred background glows over the subject's edge like real lens flare and bounce.
  if (uWrap > 0.001 && a > 0.003) {
    float ba = 0.0; vec3 bl = vec3(0.0); float wsum = 0.0;
    for (int k = 0; k < 24; k++) {
      float f = (float(k) + 0.5) / 24.0;
      float an = float(k) * 2.39996;
      vec2 o = vec2(cos(an) / asp, sin(an)) * sqrt(f) * 0.022;
      float aa2 = ovA(clamp(vTexCoords + o, 0.001, 0.999));   // no glow along the frame's own border
      ba += aa2;
      float w = 1.0 - aa2 * 0.9;
      bl += lin(texture2D(uBg, clamp(vTexCoords + o, 0.0, 1.0)).rgb) * w; wsum += w;
    }
    ba /= 24.0; bl /= max(wsum, 1e-3);
    float e = clamp((1.0 - ba) * 2.0, 0.0, 1.0);
    vec3 w = bl * e * uWrap * 0.8;
    ol = ol + w * (1.0 - clamp(ol, 0.0, 1.0) * 0.7);
  }
  if (uPplMode > 1.5) a *= who; else if (uPplMode > 0.5) a *= 1.0 - who;
  // Drop shadow: analytic, from the shape, offset in frame pixels.
  if (uShadow.x > 0.0) {
    vec2 cs = c - vec2(uP.x * uShadow.z + uP.y * uShadow.w, uP.z * uShadow.z + uP.w * uShadow.w);
    float ds = sdShape(cs);
    float sh = (1.0 - smoothstep(-uShadow.y, uShadow.y, ds)) * uShadow.x * uOpacity;
    bg *= 1.0 - sh;
  }
  a *= uOpacity;
  vec3 b = blend(uHdr > 0.5 ? bg : clamp(bg, 0.0, 1.0), uHdr > 0.5 ? ol : clamp(ol, 0.0, 1.0));
  vec3 r = mix(bg, b, clamp(a, 0.0, 1.0));
  gl_FragColor = vec4(enc(r), 1.0);
}
"""
    }
}
