@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import com.cineforge.app.safeIn
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import android.util.Half
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The whole CineForge grade as one GPU pass: runs at the clip's full resolution, in 16-bit float
 * when the video is HDR, used both for the live preview and for the final export.
 */
class CineGradeEffect(
    private val holder: ParamsHolder,
    private val clipId: String? = null,
    /** false when the overlay compositor draws the bars (above the overlays). */
    private val drawBars: Boolean = true,
    /** Output pixels, to choose 16-bit float output up to 4K (see ClipTransformEffect). */
    private val outPixels: Long = 0L,
    private val deep: Boolean = false,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        CineGradeShaderProgram(useHdr, holder, clipId, drawBars, highPrecision = useHdr || deep, scopes = true)
}

/** Also used directly by the overlay compositor to grade an overlay into its own framebuffer. */
internal class CineGradeShaderProgram(
    private val useHdr: Boolean,
    private val holder: ParamsHolder,
    private val clipId: String?,
    private val drawBars: Boolean = true,
    private val highPrecision: Boolean = useHdr,
    /** Main picture: feeds the preview scopes, split view and stills. */
    private val scopes: Boolean = false,
) : BaseGlShaderProgram(/* useHighPrecisionColorComponents= */ highPrecision, /* texturePoolCapacity= */ 1) {

    /** The full grade (every effect compiled in): only built if a smaller variant fails. */
    private val programLazy = lazy {
        Programs.get("grade", VERTEX_SHADER, ALL_DEFINES + FRAGMENT_SHADER).also { it.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE) }
    }
    private val program: GlProgram by programLazy
    private val downProgram: GlProgram
    private val blurProgram: GlProgram
    private val extractProgram: GlProgram
    private val streakProgram: GlProgram
    private val thumbProgram: GlProgram
    private val raysExtract: GlProgram
    private val raysRadial: GlProgram
    private val raysCopy: GlProgram
    // Anamorphic streak buffers (quarter size), separate from the lens-blur pyramid.
    private val stTex = IntArray(2)
    private val stFbo = IntArray(2)
    private var stW = 0
    private var stH = 0
    private var width = 1
    private var height = 1
    private var lutTex = 0
    private var lutKey: String? = null
    private var lutSize = 2
    private var inLutTex = 0
    private var inLutKey: String? = null
    private var inLutSize = 2
    private var curveTex = 0
    private var curveFor: CurveSet? = null

    // Lens-blur pyramid: level i is (width >> i) x (height >> i), RGBA16F, linear light.
    private val pyrTex = IntArray(MAX_LEVEL + 1)
    private val pyrFbo = IntArray(MAX_LEVEL + 1)
    private val pyrW = IntArray(MAX_LEVEL + 1)
    private val pyrH = IntArray(MAX_LEVEL + 1)
    private var tmpTex = 0
    private var tmpFbo = 0
    private var tmpW = 0
    private var tmpH = 0

    init {
        try {
            downProgram = Programs.get("grade", VERTEX_SHADER, DOWN_SHADER)
            blurProgram = Programs.get("grade", VERTEX_SHADER, BLUR_SHADER)
            extractProgram = Programs.get("grade", VERTEX_SHADER, EXTRACT_SHADER)
            streakProgram = Programs.get("grade", VERTEX_SHADER, STREAK_SHADER)
            thumbProgram = Programs.get("grade", VERTEX_SHADER, THUMB_SHADER)
            raysExtract = Programs.get("grade", VERTEX_SHADER, RAYS_EXTRACT)
            raysRadial = Programs.get("grade", VERTEX_SHADER, RAYS_RADIAL)
            raysCopy = Programs.get("grade", VERTEX_SHADER, SmoothShaders.COPY)
        } catch (e: Exception) {
            com.cineforge.app.CrashLog.error("grade-compile", e)
            throw VideoFrameProcessingException(e)
        }
        for (pr in listOf(downProgram, blurProgram, extractProgram, streakProgram, thumbProgram, raysExtract, raysRadial, raysCopy)) {
            pr.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        if (inputWidth != width || inputHeight != height) releasePyramid()
        width = inputWidth
        height = inputHeight
        return Size(inputWidth, inputHeight)
    }

    // ---- depth + sky replacement maps (AI, per frame)
    private var depth: LiveDepth? = null
    private var depthTex = 0
    private var depthUploaded = -1
    /** The smoothed depth map on the CPU (N×N, top row first, 1 = near), for rack focus / vertigo. */
    private var depthCpu: FloatArray? = null
    private fun depthAt(x: Float, y: Float): Float {
        val d = depthCpu ?: return 0.5f
        val n = LiveDepth.N
        val ix = (x.coerceIn(0f, 1f) * (n - 1)).toInt(); val iy = (y.coerceIn(0f, 1f) * (n - 1)).toInt()
        // Median-ish: average a small patch so a tap on an edge still finds the subject.
        var acc = 0f; var cnt = 0
        for (dy in -3..3) for (dx in -3..3) {
            val xx = (ix + dx).safeIn(0, n - 1); val yy = (iy + dy).safeIn(0, n - 1)
            acc += d[yy * n + xx]; cnt++
        }
        return acc / cnt
    }
    private var skyLive: LiveMasks? = null
    private var skyTex = 0
    private var skyUploaded = -1
    private var skyImgTex = 0
    private var skyImgKey: String? = null
    private val skyMasks = listOf(Mask(id = "sky-replace", type = MaskType.AISKY.id))

    /** Box blur ×2 (≈ Gaussian) of an n×n map, radius [r]. */
    private fun smooth(src: FloatArray, n: Int, r: Int): FloatArray {
        var a = src.copyOf(); val b = FloatArray(n * n)
        repeat(2) {
            for (y in 0 until n) { var acc = 0f; for (x in -r..r) acc += a[y * n + x.safeIn(0, n - 1)]
                for (x in 0 until n) { b[y * n + x] = acc / (2 * r + 1); acc += a[y * n + (x + r + 1).coerceAtMost(n - 1)] - a[y * n + (x - r).coerceAtLeast(0)] } }
            for (x in 0 until n) { var acc = 0f; for (y in -r..r) acc += b[y.safeIn(0, n - 1) * n + x]
                for (y in 0 until n) { a[y * n + x] = acc / (2 * r + 1); acc += b[(y + r + 1).coerceAtMost(n - 1) * n + x] - b[(y - r).coerceAtLeast(0) * n + x] } }
        }
        return a
    }

    private fun greyTex(old: Int, data: FloatArray, n: Int, green: FloatArray? = null): Int {
        val bytes = ByteArray(n * n * 4)
        for (k in 0 until n * n) {
            val b = (data[k].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
            val g = if (green == null) b else (green[k].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
            val o = k * 4
            bytes[o] = b; bytes[o + 1] = g; bytes[o + 2] = b; bytes[o + 3] = -1
        }
        val buf = ByteBuffer.allocateDirect(bytes.size); buf.put(bytes); buf.rewind()
        var tex = old
        if (tex == 0) {
            tex = newTex()
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, n, n, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        return tex
    }

    /**
     * Runs an AI step (depth, sky / people masks) without letting it disturb the grade's GL state:
     * the EGL context and surfaces, framebuffer, viewport, active texture unit and program are put
     * back afterwards (AI libraries may use the GPU on the calling thread). Logged if anything moved.
     */
    private var aiGuardLogged = false
    private inline fun <T> aiGuard(what: String, block: () -> T): T {
        val dpy = android.opengl.EGL14.eglGetCurrentDisplay()
        val ctx = android.opengl.EGL14.eglGetCurrentContext()
        val draw = android.opengl.EGL14.eglGetCurrentSurface(android.opengl.EGL14.EGL_DRAW)
        val read = android.opengl.EGL14.eglGetCurrentSurface(android.opengl.EGL14.EGL_READ)
        val ints = IntArray(1); val vp = IntArray(4); val unit = IntArray(1); val prog = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, ints, 0)
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
        GLES20.glGetIntegerv(GLES20.GL_ACTIVE_TEXTURE, unit, 0)
        GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, prog, 0)
        try { return block() } finally {
            val ctx2 = android.opengl.EGL14.eglGetCurrentContext()
            if (ctx2 != ctx || android.opengl.EGL14.eglGetCurrentSurface(android.opengl.EGL14.EGL_DRAW) != draw) {
                android.opengl.EGL14.eglMakeCurrent(dpy, draw, read, ctx)
                if (!aiGuardLogged) { aiGuardLogged = true; com.cineforge.app.CrashLog.log("grade-ai", "$what switched the GL context; restored") }
            }
            val fb2 = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, fb2, 0)
            if (fb2[0] != ints[0] && !aiGuardLogged) { aiGuardLogged = true; com.cineforge.app.CrashLog.log("grade-ai", "$what changed the framebuffer ${ints[0]}→${fb2[0]}; restored") }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, ints[0])
            GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
            GLES20.glActiveTexture(unit[0])
            GLES20.glUseProgram(prog[0])
            while (GLES20.glGetError() != GLES20.GL_NO_ERROR) { /* clear */ }
        }
    }

    private fun ensureDepth(inputTexId: Int): Int {
        val ctx = holder.appContext ?: return 0
        if (!LiveDepth.available(ctx)) return 0
        val d = depth ?: LiveDepth(ctx).also { depth = it }
        var pic: android.graphics.Bitmap? = null
        val res = runCatching { d.frame({ grabThumb(inputTexId, if (holder.realtime) 384 else 512).also { if (!holder.realtime) pic = it } }, holder.realtime) { holder.onLiveMask?.invoke() } }
            .onFailure { com.cineforge.app.CrashLog.error("depth", it) }.getOrNull() ?: return if (depthTex != 0 && depthUploaded >= 0) depthTex else 0
        if (depthUploaded != d.version || depthTex == 0) {
            val sm = smooth(res, LiveDepth.N, 10)
            val b = pic
            if (b != null) {
                // Export: the depth map's edges follow the picture (relight, fog and blur stop exactly at the subject).
                val n = 512
                val fine = runCatching { AiMasks.resize(Select.refine(b, AiMasks.Coverage(LiveDepth.N, LiveDepth.N, res), 10, 4e-4f, stretch = false), n, n).v }.getOrElse { AiMasks.resize(AiMasks.Coverage(LiveDepth.N, LiveDepth.N, res), n, n).v }
                depthTex = greyTex(depthTex, fine, n, AiMasks.resize(AiMasks.Coverage(LiveDepth.N, LiveDepth.N, sm), n, n).v)
            } else depthTex = greyTex(depthTex, res, LiveDepth.N, sm)
            depthUploaded = d.version
            depthCpu = sm
        }
        return depthTex
    }

    private fun ensureSky(inputTexId: Int, ptsUs: Long): Int {
        val ctx = holder.appContext ?: return 0
        val l = skyLive ?: LiveMasks(ctx).also { skyLive = it }
        val res = runCatching { l.frame(skyMasks, ptsUs, emptyList(), { grabThumb(inputTexId, it) }, holder.realtime) { holder.onLiveMask?.invoke() } }
            .onFailure { com.cineforge.app.CrashLog.error("sky", it) }.getOrNull()
        val m = res?.getOrNull(0) ?: return if (skyUploaded >= 0) skyTex else 0
        if (skyUploaded != l.version || skyTex == 0) { skyTex = greyTex(skyTex, m, l.size); skyUploaded = l.version }
        return skyTex
    }

    // The people in the shot, for skin correction that leaves skin-coloured things alone.
    private var skinLive: LiveMasks? = null
    private var skinTex = 0
    private var skinUploaded = -1
    private val skinMasks = listOf(Mask(id = "skin-people", type = MaskType.PEOPLE.id))
    private fun ensureSkinPeople(inputTexId: Int, ptsUs: Long): Int {
        val ctx = holder.appContext ?: return 0
        val l = skinLive ?: LiveMasks(ctx).also { skinLive = it }
        val m = runCatching { l.frame(skinMasks, ptsUs, emptyList(), { grabThumb(inputTexId, it) }, holder.realtime) { holder.onLiveMask?.invoke() } }
            .onFailure { com.cineforge.app.CrashLog.error("skin", it) }.getOrNull()?.getOrNull(0) ?: return if (skinUploaded >= 0) skinTex else 0
        if (skinUploaded != l.version || skinTex == 0) { skinTex = greyTex(skinTex, m, l.size); skinUploaded = l.version }
        return skinTex
    }

    private fun ensureSkyImage(uri: String?): Int {
        if (uri == null) return 0
        if (skyImgTex != 0 && skyImgKey == uri) return skyImgTex
        val ctx = holder.appContext ?: return 0
        val bmp = runCatching {
            Pictures.decode(ctx, android.net.Uri.parse(uri)) { dec, info ->
                val s = 2048f / maxOf(info.size.width, info.size.height)
                if (s < 1f) dec.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
                dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull() ?: return 0
        val m = android.graphics.Matrix().apply { postScale(1f, -1f) }
        val f = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (skyImgTex == 0) skyImgTex = newTex()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, skyImgTex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, f, 0)
        f.recycle(); bmp.recycle()
        skyImgKey = uri
        return skyImgTex
    }

    // ---- preview scopes, split view and stills
    private var refTex = 0
    private var refUploaded = -1
    private var scFbo = 0
    private var scTex = 0
    private var scW = 0
    private var scH = 0

    private fun ensureRef(): Boolean {
        val b = holder.refStill ?: return false
        if (refTex != 0 && refUploaded == holder.refVersion) return true
        if (refTex == 0) refTex = newTex()
        // Stills are kept top-down; frames here are GL bottom-up.
        val m = android.graphics.Matrix().apply { postScale(1f, -1f) }
        val f = android.graphics.Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, refTex)
        android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, f, 0)
        f.recycle()
        refUploaded = holder.refVersion
        return true
    }

    /** Copies the graded frame once, full size (≤1920 wide), for Grab still. */
    private fun feedScopes() {
        val still = holder.stillSink ?: return
        val saved = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
        val tw = minOf(width, 1920)
        val th = (tw.toLong() * height / width.coerceAtLeast(1)).toInt().coerceAtLeast(8)
        if (scTex == 0 || scW != tw || scH != th) {
            if (scTex != 0) { GlUtil.deleteFbo(scFbo); GlUtil.deleteTexture(scTex) }
            scTex = GlUtil.createTexture(tw, th, false)
            scFbo = GlUtil.createFboForTexture(scTex)
            scW = tw; scH = th
        }
        val vp = IntArray(4)
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
        try {
            android.opengl.GLES30.glBindFramebuffer(android.opengl.GLES30.GL_READ_FRAMEBUFFER, saved[0])
            android.opengl.GLES30.glBindFramebuffer(android.opengl.GLES30.GL_DRAW_FRAMEBUFFER, scFbo)
            android.opengl.GLES30.glBlitFramebuffer(0, 0, width, height, 0, 0, tw, th, GLES20.GL_COLOR_BUFFER_BIT,
                if (useHdr) GLES20.GL_NEAREST else GLES20.GL_LINEAR)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, scFbo)
            val buf = ByteBuffer.allocateDirect(tw * th * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, tw, th, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            val px = IntArray(tw * th)
            for (y in 0 until th) {
                val src = (th - 1 - y) * tw
                for (x in 0 until tw) {
                    val o = (src + x) * 4
                    px[y * tw + x] = (0xFF shl 24) or ((buf.get(o).toInt() and 255) shl 16) or ((buf.get(o + 1).toInt() and 255) shl 8) or (buf.get(o + 2).toInt() and 255)
                }
            }
            holder.stillSink = null
            still(android.graphics.Bitmap.createBitmap(px, tw, th, android.graphics.Bitmap.Config.ARGB_8888))
        } finally {
            while (GLES20.glGetError() != GLES20.GL_NO_ERROR) { /* a blit the driver refused: skip this frame */ }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0])
            GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
        }
    }

    // ---- live AI masks in videos (Subject / Object / People / Sky follow motion)
    private var live: LiveMasks? = null
    private var liveTex = 0
    private var liveTex2 = 0
    private var liveN = LiveMasks.N_LIVE
    private var liveUploaded = -1
    private var thumbTex = 0
    private var thumbFbo = 0
    private var thumbW = 0
    private var thumbH = 0

    /** A small sRGB copy of the frame (top row first) for the AI. Runs on the GL thread. */
    private fun grabThumb(inputTexId: Int, longSide: Int): android.graphics.Bitmap {
        val k = minOf(1f, longSide.toFloat() / maxOf(width, height, 1))
        val tw = Math.round(width * k).coerceAtLeast(16)
        val th = Math.round(height * k).coerceAtLeast(16)
        // Where the grade draws must be read BEFORE making the thumbnail's framebuffer (creating one binds it).
        val saved0 = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved0, 0)
        if (thumbTex == 0 || thumbW != tw || thumbH != th) {
            if (thumbTex != 0) { GlUtil.deleteFbo(thumbFbo); GlUtil.deleteTexture(thumbTex) }
            thumbTex = GlUtil.createTexture(tw, th, false)
            thumbFbo = GlUtil.createFboForTexture(thumbTex)
            thumbW = tw; thumbH = th
        }
        val saved = saved0
        val vp = IntArray(4)
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
        GlUtil.focusFramebufferUsingCurrentContext(thumbFbo, tw, th)
        thumbProgram.use()
        thumbProgram.setSamplerTexIdUniform("uTex", inputTexId, 0)
        thumbProgram.setFloatUniform("uHdr", if (useHdr) 1f else 0f)
        thumbProgram.setFloatUniform("uHdrWhite", holder.hdrWhite)
        thumbProgram.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        val buf = java.nio.ByteBuffer.allocateDirect(tw * th * 4).order(java.nio.ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, tw, th, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0])
        GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
        val px = IntArray(tw * th)
        for (y in 0 until th) {
            val src = (th - 1 - y) * tw   // GL rows are bottom-up
            for (x in 0 until tw) {
                val o = (src + x) * 4
                px[y * tw + x] = (0xFF shl 24) or ((buf.get(o).toInt() and 255) shl 16) or ((buf.get(o + 1).toInt() and 255) shl 8) or (buf.get(o + 2).toInt() and 255)
            }
        }
        return android.graphics.Bitmap.createBitmap(px, tw, th, android.graphics.Bitmap.Config.ARGB_8888)
    }

    /** Runs / collects the live AI masks; returns which slots use the live texture. */
    private fun ensureLive(masks: List<Mask>, inputTexId: Int, ptsUs: Long): BooleanArray {
        val slots = LiveMasks.liveSlots(masks)
        if (slots.none { it }) return slots
        val ctx = holder.appContext ?: return BooleanArray(8)
        val l = live ?: LiveMasks(ctx).also { live = it }
        val res = runCatching {
            val boxes = masks.map { m -> m.track?.let { holder.objTracks[it] }?.let { t -> clipId?.let { c -> holder.rectInFrame(c, t, ptsUs) } } }
            l.frame(masks, ptsUs, boxes, { grabThumb(inputTexId, it) }, holder.realtime) { holder.onLiveMask?.invoke() }
        }.onFailure { com.cineforge.app.CrashLog.error("live-mask", it) }.getOrNull()
        if (res == null) return BooleanArray(8)
        if (liveUploaded != l.version || liveTex == 0) {
            liveUploaded = l.version
            val n = res.firstNotNullOfOrNull { it?.size }?.let { kotlin.math.sqrt(it.toDouble()).toInt() } ?: l.size
            liveN = n
            for (layer in 0..1) {
                val bytes = ByteArray(n * n * 4)
                for (c in 0..3) res.getOrNull(layer * 4 + c)?.let { a -> if (a.size == n * n) for (k in a.indices) bytes[k * 4 + c] = (a[k].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte() }
                val buf = java.nio.ByteBuffer.allocateDirect(bytes.size); buf.put(bytes); buf.rewind()
                var tex = if (layer == 0) liveTex else liveTex2
                if (tex == 0) {
                    val ids = IntArray(1)
                    GLES20.glGenTextures(1, ids, 0)
                    tex = ids[0]
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                    if (layer == 0) liveTex = tex else liveTex2 = tex
                }
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, n, n, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            }
        }
        return slots
    }

    // ---- raster masks (AI subject / object / people / sky, brush): one RGBA texture per layer,
    // one channel per mask slot, 1024² in frame space.
    private val rasterTex = intArrayOf(0, 0)
    private var rasterKey = ""

    private fun loadGrey(path: String?, n: Int): ByteArray? {
        path ?: return null
        val b = runCatching { android.graphics.BitmapFactory.decodeFile(path) }.getOrNull() ?: return null
        val sc = if (b.width != n || b.height != n) android.graphics.Bitmap.createScaledBitmap(b, n, n, true) else b
        val px = IntArray(n * n)
        sc.getPixels(px, 0, n, 0, 0, n, n)
        if (sc !== b) sc.recycle()
        b.recycle()
        return ByteArray(n * n) { i -> ((px[i] shr 16) and 255).toByte() }
    }

    /** Uploads the rasters of [masks] when they changed. True if any mask uses one. */
    private fun ensureRasters(masks: List<Mask>): Boolean {
        val uses = masks.any { (it.kind.isRaster && it.raster != null) || (it.partMode != 0 && MaskType.of(it.partType).isRaster && it.partRaster != null) }
        if (!uses) return false
        val key = masks.joinToString("|") { "${it.raster}:${it.rasterVer}/${it.partRaster}:${it.partRasterVer}" }
        if (key == rasterKey && rasterTex[0] != 0) return true
        rasterKey = key
        val n = RASTER_SIZE
        for (layer in 0..1) {
            val buf = java.nio.ByteBuffer.allocateDirect(n * n * 4)
            val ch = Array(4) { i ->
                val m = masks.getOrNull(i)
                if (layer == 0) m?.takeIf { it.kind.isRaster }?.let { loadGrey(it.raster, n) }
                else m?.takeIf { it.partMode != 0 && MaskType.of(it.partType).isRaster }?.let { loadGrey(it.partRaster, n) }
            }
            for (i in 0 until n * n) for (c in 0..3) buf.put(ch[c]?.get(i) ?: 0)
            buf.rewind()
            if (rasterTex[layer] == 0) {
                val ids = IntArray(1)
                GLES20.glGenTextures(1, ids, 0)
                rasterTex[layer] = ids[0]
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, rasterTex[layer])
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, n, n, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        }
        return true
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val raw = holder.paramsAt(clipId, presentationTimeUs)
            val lens = Lenses.of(raw.lensType, raw.lensAmt)
            val p0 = Lenses.apply(raw, lens)
            // Tilt-shift: miniatures read as toys partly through punchy colour.
            val p = if (p0.tilt > 0.001f) p0.copy(saturation = (p0.saturation + 0.3f * p0.tilt).coerceAtMost(1f), contrast = (p0.contrast + 0.15f * p0.tilt).coerceAtMost(1f)) else p0
            val hasLut = ensureLut(p.lutId)
            val hasIn = ensureInLut(p.inputLut)
            ensureCurves(p.curves)
            val masks = p.masks.filter { it.active }.take(MAX_MASKS)
            val maxBlur = masks.maxOfOrNull { (-it.sharpness).coerceAtLeast(0f) } ?: 0f
            val liveSlots = aiGuard("masks") { ensureLive(masks, inputTexId, presentationTimeUs) }
            val raster = ensureRasters(masks)
            // A blurred-outside AI mask (Cinematic focus): blur only the background, so the sharp
            // subject never bleeds into it as a halo.
            val pmSlot = if (maxBlur > 0.002f) masks.indices.firstOrNull { i ->
                val m = masks[i]
                m.sharpness < -0.002f && m.kind.isRaster && ((liveSlots[i] && liveTex != 0) || (m.raster != null && raster))
            } else null
            val pm = pmSlot?.let { i -> Triple(if (liveSlots[i]) liveTex else rasterTex[0], i, masks[i].invert) }
            // Depth (AI) and sky replacement maps for this frame.
            val racking = p.rackAx >= 0f && p.rackBx >= 0f
            val wantDepth = p.depthFog > 0.001f || p.depthBlur > 0.001f || p.parX != 0f || p.parY != 0f || p.dolly != 0f || p.relight > 0.001f || p.rimLight > 0.001f ||
                racking || kotlin.math.abs(p.vertigo) > 0.001f || p.night > 0.001f || p.haze > 0.001f || p.pov == 2
            val depthTex = if (wantDepth) aiGuard("depth") { ensureDepth(inputTexId) } else 0
            // Rack focus: the focus depth follows the depth under point A, then point B.
            val diop = p.diopter && racking && depthCpu != null
            val focusDepth = if (diop) depthAt(p.rackAx, p.rackAy) else if (racking && depthCpu != null) {
                val t = p.rackT.coerceIn(0f, 1f)
                val e = t * t * (3f - 2f * t)   // a focus puller eases in and out
                depthAt(p.rackAx, p.rackAy) * (1f - e) + depthAt(p.rackBx, p.rackBy) * e
            } else p.depthFocus
            val rackBlur = if (racking) maxOf(p.depthBlur, 0.45f) else p.depthBlur
            val skyTex = if (p.skyType > 0 || p.night > 0.001f || p.storm > 0.001f || p.lightning > 0.001f) aiGuard("sky") { ensureSky(inputTexId, presentationTimeUs) } else 0
            val skinOn = p.skinSmooth + p.skinEven + p.skinLine > 0.001f || p.skinHue != 0f || p.skinSat != 0f || p.skinLum != 0f
            val skinPpl = if (skinOn && p.skinPeople) aiGuard("skin") { ensureSkinPeople(inputTexId, presentationTimeUs) } else 0
            val skyImg = if (p.skyType == 6) ensureSkyImage(p.skyImage) else 0
            val dBlur = if (depthTex != 0) rackBlur.coerceIn(0f, 1f) else 0f
            val soft = lens.soft * 0.3f
            val tiltLvl = p.tilt.coerceIn(0f, 1f) * 0.55f
            val blurAmt = maxOf(maxBlur, dBlur).let { if (it < 0.002f) maxOf(soft, tiltLvl) else it }
            val blurTex = if (blurAmt > 0.002f) renderBlur(inputTexId, blurAmt, if (dBlur > 0f) null else pm, lens.oval) else 0
            val raysTex = if (p.rays > 0.001f) renderRays(inputTexId, p) else 0
            if (p.flareFollow && p.anamorphic > 0.001f && (raysTex == 0 || p.rayX >= 0f)) trackLight(inputTexId)
            val streakTex = if (p.lightStreaks > 0.001f) renderStreak(inputTexId) else 0

            samp("uTexSampler", inputTexId, 0)
            samp("uLut", lutTex, 1)
            samp("uCurve", curveTex, 2)
            samp("uBlur", if (blurTex != 0) blurTex else curveTex, 3)
            samp("uInLut", if (hasIn) inLutTex else lutTex, 4)
            samp("uStreak", if (streakTex != 0) streakTex else curveTex, 5)
            f("uAnaGain", STREAK_GAIN)
            f("uInOn", if (hasIn) 1f else 0f)
            f("uInLutSize", inLutSize.toFloat())
            // How to get the camera's code values back from what the decoder handed over.
            val tr = clipId?.let { holder.clipTransfer[it] } ?: 3
            f("uInMode", if (!useHdr) 0f else when (tr) { 7 -> 1f; 6 -> 2f; else -> 3f })
            f("uCurveOn", if (p.curves.isIdentity) 0f else 1f)
            f("uBlurOn", if (blurTex != 0) 1f else 0f)
            f("uAspect", width.toFloat() / height)
            f("uMaskN", masks.size.toFloat())
            val anyLive = liveSlots.any { it } && liveTex != 0
            f("uBlurPm", if (pm != null && blurTex != 0) 1f else 0f)
            f("uRasterOn", if (raster || anyLive) 1f else 0f)
            f("uRasterTx", 1f / (if (anyLive) liveN else RASTER_SIZE))
            samp("uMaskTex", if (raster) rasterTex[0] else curveTex, 6)
            samp("uMaskTex2", if (raster) rasterTex[1] else curveTex, 7)
            samp("uLiveTex", if (anyLive) liveTex else curveTex, 8)
            samp("uLiveTex2", if (anyLive && liveTex2 != 0) liveTex2 else curveTex, 9)
            fun sel(i: Int) = if (anyLive && liveSlots[i]) 1f else 0f
            vec("uLiveSel", sel(0), sel(1), sel(2), sel(3))
            vec("uLiveSel2", if (liveTex2 != 0) sel(4) else 0f, if (liveTex2 != 0) sel(5) else 0f, if (liveTex2 != 0) sel(6) else 0f, if (liveTex2 != 0) sel(7) else 0f)
            f("uOverlay", masks.indexOfFirst { it.id == holder.overlayMaskId }.toFloat())
            val sharp = FloatArray(4)
            val blur = FloatArray(4)
            for (i in 0 until MAX_MASKS) {
                val m = masks.getOrNull(i)
                if (m == null) {
                    vec("uMC$i", 0f, 0f, 0f, 1f)
                    vec("uMF$i", 0f, 0f, 0f, 0f)
                    vec("uMPC$i", 0f, 0f, 0f, 0f)
                    continue
                }
                // Shader works in GL texture space (y up): flip the centre's y.
                vec("uMA$i", m.cx, 1f - m.cy, m.rx, m.ry)
                vec("uMB$i", Math.toRadians(m.rotation.toDouble()).toFloat(), m.feather, m.roundness, if (m.invert) 1f else 0f)
                vec("uMC$i", m.type.toFloat(), m.opacity, m.lumaLo, m.lumaHi)
                vec("uMD$i", m.exposure, m.contrast, m.temperature, m.tint)
                vec("uME$i", m.saturation, m.highlights, m.shadows, 0f)
                vec("uMF$i", if (m.type == MaskType.COLOR.id) m.colorTol.coerceAtLeast(0.02f) else m.colorTol, m.colorHue, m.colorSat, 0f)
                vec("uMPA$i", m.partCx, 1f - m.partCy, m.partRx, m.partRy)
                vec("uMPB$i", Math.toRadians(m.partRotation.toDouble()).toFloat(), m.partFeather, m.partType.toFloat(), if (m.partInvert) 1f else 0f)
                vec("uMPC$i", m.partMode.toFloat(), 0f, 0f, 0f)
                sharp[i] = m.sharpness.coerceAtLeast(0f)
                blur[i] = if (blurAmt > 0.002f) (-m.sharpness).coerceAtLeast(0f) / blurAmt else 0f
            }
            vec("uMSharp", sharp[0], sharp[1], sharp[2], sharp[3])
            vec("uMBlur", blur[0], blur[1], blur[2], blur[3])

            f("uBypass", if (holder.bypass) 1f else 0f)
            f("uHdr", if (useHdr) 1f else 0f)
            f("uHdrWhite", holder.hdrWhite)
            f("uExposure", p.exposure)
            f("uContrast", p.contrast)
            f("uHighlights", p.highlights)
            f("uShadows", p.shadows)
            f("uWhites", p.whites)
            f("uBlacks", p.blacks)
            f("uTemp", p.temperature)
            f("uTint", p.tint)
            f("uSat", p.saturation)
            f("uVibrance", p.vibrance)
            f("uShHue", p.shadowHue); f("uShAmt", p.shadowAmt)
            f("uMidHue", p.midHue); f("uMidAmt", p.midAmt)
            f("uHiHue", p.highHue); f("uHiAmt", p.highAmt)
            f("uLook", p.look.toFloat())
            f("uLookAmt", if (p.look == 0) 0f else p.lookAmount)
            f("uLutAmt", if (!hasLut) 0f else p.lutAmount)
            f("uLutSize", lutSize.toFloat())
            f("uGrain", p.grain)
            val mt = clipId?.let { holder.clipMatch[it] }
            if (mt != null && mt.size >= 7) {
                fl("uMatchMul", floatArrayOf(mt[0], mt[1], mt[2]))
                fl("uMatchAdd", floatArrayOf(mt[3], mt[4], mt[5]))
                f("uMatchAmt", mt[6])
            } else f("uMatchAmt", 0f)
            // Film projection: smooth, never-repeating drift and flicker from layered sines of the frame time.
            val ts = presentationTimeUs / 1_000_000.0
            fun wob(a: Double, b: Double, c: Double) = (kotlin.math.sin(ts * a) * 0.5 + kotlin.math.sin(ts * b + 1.7) * 0.3 + kotlin.math.sin(ts * c + 4.1) * 0.2).toFloat()
            val wv = p.weave.coerceIn(0f, 1f)
            vec2("uWeave", wv * 0.0016f * wob(5.1, 13.7, 31.3), wv * 0.0024f * wob(4.3, 11.9, 27.1))
            f("uFlicker", 1f + p.flicker.coerceIn(0f, 1f) * 0.06f * wob(17.0, 23.3, 41.9))
            f("uGrainSize", p.grainSize)
            f("uHalation", p.halation)
            f("uBloom", p.bloom)
            f("uAna", p.anamorphic)
            f("uAnaTint", p.anaTint)
            f("uStreakAmt", p.lightStreaks)
            // A flare can follow the brightest light (found the same way as for god rays).
            if (p.flareFollow && p.anamorphic > 0.001f) {
                fl("uFlarePos", floatArrayOf(lightX, lightY))
            } else fl("uFlarePos", floatArrayOf(p.flareX, 1f - p.flareY))
            f("uFlareType", p.flareType.toFloat())
            f("uMist", p.mist)
            f("uFade", p.fade)
            f("uVignette", p.vignette)
            f("uSharpen", p.sharpen)
            f("uClarity", p.clarity)
            f("uCA", p.chromatic)
            f("uBars", if (drawBars) p.bars else 0f)
            f("uSeed", ((presentationTimeUs / 1000L) % 9973L).toFloat() * 0.0137f % 97f)
            f("uTexelX", 1f / width)
            f("uTexelY", 1f / height)
            val hslOn = p.hslHue.any { it != 0f } || p.hslSat.any { it != 0f } || p.hslLum.any { it != 0f }
            f("uHslOn", if (hslOn) 1f else 0f)
            v4("uHslH0", p.hslHue, 0); v4("uHslH1", p.hslHue, 4)
            v4("uHslS0", p.hslSat, 0); v4("uHslS1", p.hslSat, 4)
            v4("uHslL0", p.hslLum, 0); v4("uHslL1", p.hslLum, 4)

            f("uDepthOn", if (depthTex != 0) 1f else 0f)
            samp("uDepthTex", if (depthTex != 0) depthTex else curveTex, 11)
            vec("uDepthP", p.depthFog, if (blurAmt > 0.002f) dBlur / blurAmt else 0f, focusDepth, p.dolly)
            // Vertigo: c, subject inverse depth, subject point (GL y-up).
            val vc = p.vertigo.coerceIn(-1f, 1f).let { if (it < 0f) it * 0.8f else it * 0.45f }
            val ws = 0.15f + 0.85f * (if (depthCpu != null) depthAt(p.vertX, p.vertY) else 0.8f)
            vec("uVertigo", if (depthTex != 0) vc else 0f, ws, p.vertX, 1f - p.vertY)
            fun cropFor(c: Float): Float {
                val m0 = (1f - c * ws) / (1f - c * 0.15f); val m1 = (1f - c * ws) / (1f - c)
                return maxOf(1f, 1f / maxOf(minOf(m0, m1), 0.2f))
            }
            val vmx = p.vertMax.coerceIn(-1f, 1f).let { if (it < 0f) it * 0.8f else it * 0.45f }
            f("uVertZ", maxOf(cropFor(vc), cropFor(vmx)))
            // Lens: distortion k1, k2, focus breathing scale, edge softness weight.
            val breath = if (racking) 1f + lens.breath * (focusDepth - 0.5f) else 1f
            vec("uLensA", lens.k1, lens.k2, breath, if (blurTex != 0 && soft > 0.002f) (soft / blurAmt).coerceIn(0f, 1f) * lens.soft.coerceAtMost(1f) else 0f)
            vec("uNight", p.night.coerceIn(0f, 1f), p.nightMoon, if (skyTex != 0) 1f else 0f, 0f)
            vec("uRays", if (raysTex != 0) p.rays else 0f, p.rayWarm, 0f, 0f)
            samp("uRaysTex", if (raysTex != 0) raysTex else curveTex, 14)
            // Split diopter: seam halfway between A and B; A's side keeps A's focus.
            if (diop) {
                val sx = (p.rackAx + p.rackBx) / 2f; val sy = (p.rackAy + p.rackBy) / 2f
                var ang = Math.toRadians(p.diopterAngle.toDouble()).toFloat()
                val ax = (p.rackAx - sx); val ay = -(p.rackAy - sy)   // GL y-up
                if (ax * kotlin.math.cos(ang) + ay * kotlin.math.sin(ang) > 0f) ang += Math.PI.toFloat()
                vec("uDiopter", sx, 1f - sy, ang, depthAt(p.rackBx, p.rackBy))
            } else vec("uDiopter", 0.5f, 0.5f, 0f, -1f)
            val fl = Lightning.flash(presentationTimeUs / 1_000_000f, p.lightning, p.stormSeed)
            vec("uStorm", p.storm.coerceIn(0f, 1f), fl.light, fl.bolt, fl.x)
            f("uStormSeed", fl.seed)
            vec("uHaze", p.haze, p.neon, p.hazeTint, 0f)
            f("uLensRain", p.lensRain)
            // Locked to the scene: the points move with the camera (track from the clip's superpowers).
            val lockPw = clipId?.let { holder.anim[it] }?.let { an -> an.powers?.takeIf { it.p.lock && it.cam != null }?.let { an to it } }
            fun locked(x: Float, y: Float): FloatArray {
                val (an, rt) = lockPw ?: return floatArrayOf(x, y)
                val s0 = an.timing.sourceUs(presentationTimeUs)
                val h0 = Powers.camAt(rt.cam, rt.p.lockAtUs) ?: return floatArrayOf(x, y)
                val h1 = Powers.camAt(rt.cam, s0) ?: return floatArrayOf(x, y)
                // frame → source (fitted) → first frame → now → frame
                val fa = an.canvasW / an.canvasH; val sa = an.srcW / an.srcH
                val dw: Float; val dh: Float
                if (sa > fa) { dw = 1f; dh = fa / sa } else { dh = 1f; dw = sa / fa }
                val sx = (x - (1f - dw) / 2f) / dw; val sy = (y - (1f - dh) / 2f) / dh
                val f0 = Geometry.apply(Geometry.inv(h0), sx.toDouble(), sy.toDouble())
                val q = Geometry.apply(h1, f0[0], f0[1])
                return floatArrayOf((q[0] * dw + (1f - dw) / 2f).toFloat(), (q[1] * dh + (1f - dh) / 2f).toFloat())
            }
            val va = locked(p.vfxX, p.vfxY); val vb = locked(p.vfx2X, p.vfx2Y)
            vec("uVfxA", p.vfxType.toFloat(), va[0], 1f - va[1], p.vfxSize)
            vec("uVfxB", p.vfx2Type.toFloat(), vb[0], 1f - vb[1], p.vfx2Size)
            vec("uVfxAmt", if (p.vfxType > 0) p.vfxAmt else 0f, if (p.vfx2Type > 0) p.vfx2Amt else 0f, 0f, 0f)
            val sh = Shake.at(presentationTimeUs / 1_000_000f, p.shakeType, p.shake)
            vec("uShake", sh.dx, sh.dy, sh.rot, sh.zoom)
            vec("uFilm", p.filmGate.toFloat(), p.filmDamage, p.filmBurn, (clipId?.hashCode() ?: 0).and(1023).toFloat())
            f("uBarsAmt", p.barsAmt.coerceIn(0f, 1f))
            vec("uPov", p.pov.toFloat(), p.povAmt, 0f, 0f)
            vec("uTilt", if (blurTex != 0 && tiltLvl > 0.002f) (tiltLvl / blurAmt).coerceIn(0f, 1f) else 0f, p.tiltY, p.tiltWidth, 0f)
            vec2("uParallax", p.parX, p.parY)
            f("uSkyOn", if (skyTex != 0) p.skyType.toFloat() else 0f)
            samp("uSkyMask", if (skyTex != 0) skyTex else curveTex, 12)
            samp("uSkyImg", if (skyImg != 0) skyImg else curveTex, 13)
            vec2("uSkyP", p.skyAmt, p.skyRelight)
            f("uToneMap", p.toneMap.toFloat())
            vec("uRelight", p.relight, p.relightAz * (Math.PI.toFloat() / 180f), p.relightEl, p.rimLight)
            f("uRelightWarm", p.relightWarm)
            vec2("uSkin", p.skinSmooth, p.skinEven)
            vec("uSkinA", p.skinLine, p.skinHue, p.skinSat, p.skinLum)
            vec("uSkinK", p.skinKey.getOrElse(0) { 0f }, p.skinKey.getOrElse(1) { 0f }, if (p.skinKey.size >= 2) 0.15f + 0.85f * p.skinRange.coerceIn(0f, 1f) else 0f, if (skinPpl != 0) 1f else 0f)
            samp("uSkinPpl", if (skinPpl != 0) skinPpl else curveTex, 15)
            val zoneOn = (p.zoneExp + p.zoneSat + p.zoneWarm).any { it != 0f }
            f("uZoneOn", if (zoneOn) 1f else 0f)
            if (zoneOn) { val ze = Zones.safe(p.zoneExp); for (i in 0 until 5) vec("uZ$i", ze[i], p.zoneSat.getOrElse(i) { 0f }, p.zoneWarm.getOrElse(i) { 0f }, Zones.AT[i]) }
            val lm = p.lookMatch
            if (lm != null && lm.size >= 6 && p.lookMatchAmt > 0.001f) {
                fl("uLmMul", floatArrayOf(lm[0], lm[1], lm[2]))
                fl("uLmAdd", floatArrayOf(lm[3], lm[4], lm[5]))
                f("uLmAmt", p.lookMatchAmt)
            } else f("uLmAmt", 0f)
            vec("uAtmo", p.rain, p.snow, p.dust, p.embers)
            vec2("uAtmo2", p.fog, p.leak)
            f("uTime", ((presentationTimeUs / 1000L) % 600_000L) / 1000f)
            // Primaries, printer lights, luma-vs-saturation
            val primOn = (p.lift + p.gamma + p.gain + p.offset).any { it != 0f }
            f("uPrimOn", if (primOn) 1f else 0f)
            v4("uLift", p.lift, 0); v4("uGammaW", p.gamma, 0); v4("uGainW", p.gain, 0); v4("uOffsetW", p.offset, 0)
            fl("uPrinter", floatArrayOf(p.printer[0] / 12f, p.printer[1] / 12f, p.printer[2] / 12f))
            val lsOn = p.lumSat.any { it != 0f }
            f("uLumSatOn", if (lsOn) 1f else 0f)
            v4("uLumSat", p.lumSat, 0); f("uLumSat4", p.lumSat[4])
            // Preview-only views
            val prev = scopes && holder.realtime
            val split = if (prev) holder.splitX else 0f
            val useRef = split > 0f && holder.splitSrc == 1 && holder.refStill != null && ensureRef()
            f("uSplit", split)
            f("uSplitSrc", if (useRef) 1f else 0f)
            samp("uRefTex", if (useRef) refTex else curveTex, 10)
            f("uFalse", if (prev && holder.falseColor) 1f else 0f)

            Pulse.count.incrementAndGet()
            drawWith(variant(featureMask()))
            GlUtil.checkGlError()
            if (prev) runCatching { feedScopes() }
        } catch (e: Exception) {
            // Never lose the picture: log once, then draw the frame with whatever was set.
            if (!loggedDrawError) { loggedDrawError = true; com.cineforge.app.CrashLog.error("grade-draw", e) }
            try { drawWith(program) }
            catch (e2: Exception) { throw VideoFrameProcessingException(e2, presentationTimeUs) }
        }
    }

    private var loggedDrawError = false

    // ---- Uniforms of the main grade are collected for the frame, then the shader variant with only
    // the effects in use is picked (compiled once, cached) and they're applied to it: unused effects
    // cost nothing per pixel, and the GPU compiles a much smaller program.
    private val pendF = HashMap<String, FloatArray>()
    private val pendS = HashMap<String, IntArray>()
    private val variants = LinkedHashMap<Long, GlProgram>(16, 0.75f, true)
    private val badVariants = HashSet<Long>()

    private fun samp(name: String, tex: Int, unit: Int) { pendS[name] = intArrayOf(tex, unit) }
    private fun fl(name: String, v: FloatArray) { pendF[name] = v }
    private fun vec2(name: String, a: Float, b: Float) { pendF[name] = floatArrayOf(a, b) }
    private fun vec(name: String, a: Float, b: Float, c: Float, d: Float, pr: GlProgram? = null) {
        if (pr == null) { pendF[name] = floatArrayOf(a, b, c, d); return }
        try { pr.setFloatsUniform(name, floatArrayOf(a, b, c, d)) } catch (e: Exception) { /* optimised away */ }
    }
    private fun v4(name: String, list: List<Float>, offset: Int) { pendF[name] = floatArrayOf(list[offset], list[offset + 1], list[offset + 2], list[offset + 3]) }
    private fun f(name: String, value: Float, pr: GlProgram? = null) {
        if (pr == null) { pendF[name] = floatArrayOf(value); return }
        try { pr.setFloatUniform(name, value) } catch (e: Exception) { /* optimised away */ }
    }

    private fun u(name: String, i: Int = 0, def: Float = 0f): Float = pendF[name]?.getOrNull(i) ?: def

    /** Which effect blocks this frame needs (the same tests the shader makes). */
    private fun featureMask(): Long {
        val on = BooleanArray(FLAGS.size)
        fun set(n: String, v: Boolean) { if (v) on[FLAGS.indexOf(n)] = true }
        val depth = u("uDepthOn") > 0.5f
        set("F_SHAKE", u("uShake", 3) > 1.0001f)
        set("F_LENS", u("uLensA", 2) > 0.01f && (kotlin.math.abs(u("uLensA", 0)) + kotlin.math.abs(u("uLensA", 1)) > 1e-5f || kotlin.math.abs(u("uLensA", 2) - 1f) > 1e-5f))
        set("F_RAIN", u("uLensRain") > 0.001f)
        set("F_DEPTH", depth)
        set("F_NIGHT", u("uNight") > 0.001f)
        set("F_STORM", u("uStorm", 0) + u("uStorm", 1) > 0.001f || u("uStorm", 2) > 0.01f)
        set("F_MATCH", u("uMatchAmt") > 0.001f)
        set("F_MASK", u("uMaskN") > 0.5f)
        set("F_BLUR", u("uBlurOn") > 0.5f)
        set("F_CLARITY", kotlin.math.abs(u("uClarity")) > 0.001f)
        set("F_GLOW", u("uHalation") + u("uBloom") + u("uMist") > 0.001f)
        set("F_STREAK", u("uStreakAmt") > 0.001f)
        set("F_SKIN", u("uSkin", 0) + u("uSkin", 1) + (0..3).sumOf { kotlin.math.abs(u("uSkinA", it)).toDouble() } > 0.001)
        set("F_ZONE", u("uZoneOn") > 0.5f)
        set("F_SKY", u("uSkyOn") > 0.5f)
        set("F_RELIGHT", depth && u("uRelight", 0) + u("uRelight", 3) > 0.001f)
        set("F_FOG", depth && u("uDepthP", 0) > 0.001f)
        set("F_ATMO", (0..3).sumOf { u("uAtmo", it).toDouble() } + u("uAtmo2", 0) + u("uAtmo2", 1) > 0.001)
        set("F_PRIM", u("uPrimOn") > 0.5f)
        set("F_LUMSAT", u("uLumSatOn") > 0.5f)
        set("F_HSL", u("uHslOn") > 0.5f)
        set("F_CURVE", u("uCurveOn") > 0.5f)
        set("F_LOOK", u("uLookAmt") + u("uLutAmt") > 0.001f)
        set("F_LM", u("uLmAmt") > 0.001f)
        set("F_RAYS", u("uRays") > 0.001f)
        set("F_HAZE", u("uHaze", 0) + u("uHaze", 1) > 0.001f)
        set("F_FLARE", u("uAna") > 0.001f)
        set("F_GRAIN", u("uGrain") > 0.001f)
        set("F_POV", u("uPov", 0) > 0.5f && u("uPov", 1) > 0.001f)
        set("F_FILM", u("uFilm", 1) > 0.001f || u("uFilm", 2) > 0.001f || u("uFilm", 0) > 0.5f)
        set("F_VFX", u("uVfxAmt", 0) + u("uVfxAmt", 1) > 0.001f)
        set("F_PREVIEW", u("uFalse") > 0.5f || u("uSplit") > 0.001f || u("uOverlay", 0, -1f) > -0.5f)
        var m = 0L
        for (i in on.indices) if (on[i]) m = m or (1L shl i)
        return m
    }

    private fun variant(mask: Long): GlProgram {
        if (mask in badVariants) return program
        variants[mask]?.let { return it }
        val defs = FLAGS.indices.filter { mask and (1L shl it) != 0L }.joinToString("") { "#define ${FLAGS[it]} 1\n" }
        val t0 = android.os.SystemClock.uptimeMillis()
        com.cineforge.app.CrashLog.log("grade", "compiling look ${java.lang.Long.toHexString(mask)} (${variants.size} cached)")
        val pr = try {
            Programs.get("grade", VERTEX_SHADER, defs + FRAGMENT_SHADER).also {
                com.cineforge.app.CrashLog.log("grade", "compiled in ${android.os.SystemClock.uptimeMillis() - t0} ms")
                it.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
            }
        } catch (e: Exception) {
            badVariants.add(mask); com.cineforge.app.CrashLog.error("grade-variant", e); return program
        }
        variants[mask] = pr
        if (variants.size > 10) {
            val oldest = variants.keys.first()
            variants.remove(oldest)?.let { absent.remove(it); runCatching { Programs.drop(it) } }
        }
        return pr
    }

    /** Applies the collected uniforms to [pr] and draws. */
    private val absent = java.util.IdentityHashMap<GlProgram, HashSet<String>>()
    private fun drawWith(pr: GlProgram) {
        pr.use()
        // Uniforms a variant doesn't have (compiled out) are remembered, so they aren't retried every frame.
        val miss = absent.getOrPut(pr) { HashSet() }
        for ((k, v) in pendF) if (k !in miss) try { if (v.size == 1) pr.setFloatUniform(k, v[0]) else pr.setFloatsUniform(k, v) } catch (e: Exception) { miss.add(k) }
        for ((k, v) in pendS) if (k !in miss) try { pr.setSamplerTexIdUniform(k, v[0], v[1]) } catch (e: Exception) { miss.add(k) }
        pr.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** Bakes Master/R/G/B curves into a 1024x1 RGBA16F lookup texture (10-bit+ precision). */
    private fun ensureCurves(curves: CurveSet) {
        if (curveTex != 0 && curves == curveFor) return
        if (curveTex == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            curveTex = ids[0]
        }
        val n = CURVE_LUT_SIZE
        val lut = curves.bake(n)
        val buffer = ByteBuffer.allocateDirect(n * 4 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        val one = Half.toHalf(1f)
        for (i in 0 until n) {
            buffer.put(Half.toHalf(lut[i * 3])); buffer.put(Half.toHalf(lut[i * 3 + 1]))
            buffer.put(Half.toHalf(lut[i * 3 + 2])); buffer.put(one)
        }
        buffer.position(0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, curveTex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 2)
        GLES30.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, n, 1, 0,
            GLES20.GL_RGBA, GLES30.GL_HALF_FLOAT, buffer,
        )
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        curveFor = curves
    }

    private fun ensureLevel(i: Int) {
        val w = (width shr i).coerceAtLeast(1)
        val h = (height shr i).coerceAtLeast(1)
        if (pyrTex[i] != 0 && pyrW[i] == w && pyrH[i] == h) return
        if (pyrTex[i] != 0) { GlUtil.deleteFbo(pyrFbo[i]); GlUtil.deleteTexture(pyrTex[i]) }
        // Float render targets in HDR and in the 16-bit export; the SDR preview stores the blur gamma-encoded
        // in 8-bit instead (see uEnc / uBlurEnc), and the 16-bit export keeps that encoding.
        pyrTex[i] = GlUtil.createTexture(w, h, /* useHighPrecisionColorComponents= */ highPrecision)
        pyrFbo[i] = GlUtil.createFboForTexture(pyrTex[i])
        pyrW[i] = w
        pyrH[i] = h
    }

    private fun ensureTmp(w: Int, h: Int) {
        if (tmpTex != 0 && tmpW == w && tmpH == h) return
        if (tmpTex != 0) { GlUtil.deleteFbo(tmpFbo); GlUtil.deleteTexture(tmpTex) }
        tmpTex = GlUtil.createTexture(w, h, highPrecision)
        tmpFbo = GlUtil.createFboForTexture(tmpTex)
        tmpW = w
        tmpH = h
    }

    // ---- God rays: bright light at quarter size, smeared towards the light in two radial passes
    // (16 taps each, 256 steps together), like light scattering in haze.
    private val rayTex = IntArray(3)
    private val rayFbo = IntArray(3)
    private var rayW = 0
    private var rayH = 0
    private var rayFrame = 0
    private var lightX = 0.5f
    private var lightY = 0.8f
    private var lightSeen = false

    private fun renderRays(inputTexId: Int, p: GradeParams): Int {
        val saved = IntArray(1); val vp = IntArray(4)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
        val w = (width / 4).coerceAtLeast(8); val h = (height / 4).coerceAtLeast(8)
        ensureRayTex(w, h)
        val lp = lightPass(inputTexId, p.rayX, p.rayY, w, h)
        val len = p.rayLen.coerceIn(0.05f, 1f)
        var src = 0
        for ((i, rd) in listOf(len / 16f to 1f, len to 0.93f).withIndex()) {
            val (reach, decay) = rd
            val dst = 1 - src
            GlUtil.focusFramebufferUsingCurrentContext(rayFbo[dst], w, h)
            raysRadial.use()
            raysRadial.setSamplerTexIdUniform("uTex", rayTex[src], 0)
            raysRadial.setFloatsUniform("uLight", lp)
            f("uLen", reach, raysRadial)
            f("uDecay", decay, raysRadial)
            f("uGain", if (i == 0) 1f else 5f, raysRadial)
            quad(raysRadial)
            src = dst
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0])
        GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
        return rayTex[src]
    }

    /** Only finds the light (for a flare that follows it). */
    private fun trackLight(inputTexId: Int) {
        val saved = IntArray(1); val vp = IntArray(4)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
        val w = (width / 4).coerceAtLeast(8); val h = (height / 4).coerceAtLeast(8)
        ensureRayTex(w, h)
        lightPass(inputTexId, -1f, 0f, w, h)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0])
        GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
    }

    private fun ensureRayTex(w: Int, h: Int) {
        if (rayTex[0] == 0 || rayW != w || rayH != h) {
            for (i in 0..2) if (rayTex[i] != 0) { runCatching { GlUtil.deleteFbo(rayFbo[i]); GlUtil.deleteTexture(rayTex[i]) } }
            for (i in 0..1) { rayTex[i] = GlUtil.createTexture(w, h, false); rayFbo[i] = GlUtil.createFboForTexture(rayTex[i]) }
            rayTex[2] = GlUtil.createTexture(32, 18, false); rayFbo[2] = GlUtil.createFboForTexture(rayTex[2])
            rayW = w; rayH = h
        }
    }

    /** Bright light at quarter size into rayTex[0]; the light position: placed ([mx] ≥ 0) or the brightest spot (re-measured every few frames). */
    private fun lightPass(inputTexId: Int, mx: Float, my: Float, w: Int, h: Int): FloatArray {
        GlUtil.focusFramebufferUsingCurrentContext(rayFbo[0], w, h)
        raysExtract.use()
        raysExtract.setSamplerTexIdUniform("uTex", inputTexId, 0)
        raysExtract.setFloatsUniform("uTexel", floatArrayOf(1f / width, 1f / height))
        f("uHdr", if (useHdr) 1f else 0f, raysExtract)
        f("uHdrWhite", holder.hdrWhite, raysExtract)
        quad(raysExtract)
        if (mx >= 0f) return floatArrayOf(mx, 1f - my)
        if (rayFrame++ % 6 == 0 || !lightSeen) {
            GlUtil.focusFramebufferUsingCurrentContext(rayFbo[2], 32, 18)
            raysCopy.use(); raysCopy.setSamplerTexIdUniform("uTex", rayTex[0], 0); quad(raysCopy)
            val buf = ByteBuffer.allocateDirect(32 * 18 * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, 32, 18, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            var sx = 0.0; var sy = 0.0; var sw = 0.0
            for (j in 0 until 18) for (i in 0 until 32) {
                val o = (j * 32 + i) * 4
                val v = maxOf(buf.get(o).toInt() and 255, buf.get(o + 1).toInt() and 255, buf.get(o + 2).toInt() and 255) / 255.0
                val wgt = v * v * v * v
                sx += wgt * (i + 0.5) / 32.0; sy += wgt * (j + 0.5) / 18.0; sw += wgt
            }
            if (sw > 0.02) {
                val nx = (sx / sw).toFloat(); val ny = (sy / sw).toFloat()
                val k = if (lightSeen) 0.35f else 1f
                lightX += (nx - lightX) * k; lightY += (ny - lightY) * k; lightSeen = true
            }
        }
        return floatArrayOf(lightX, lightY)
    }

    private fun quad(pr: GlProgram) {
        pr.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    /**
     * Lens blur for masks: an anti-aliased downsample pyramid in linear light, then a separable
     * Gaussian at the level where sigma is 2-4 texels. Sigma scales with the frame, so the blur looks
     * identical in the 1080p preview and the 4K/8K export, and is smooth when upsampled.
     * Returns the blurred texture (linear light) or 0.
     */
    /** [pm] = (texture, slot, invert) of the mask whose outside is blurred background-only, or null. */
    private fun renderBlur(inputTexId: Int, amount: Float, pm: Triple<Int, Int, Boolean>? = null, oval: Float = 1f): Int {
        val saved = IntArray(1)
        val vp = IntArray(4)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)

        val sigmaFull = amount * 0.022f * height
        var k = 2
        while (k < MAX_LEVEL && sigmaFull / (1 shl k) > 4f) k++
        val sigma = (sigmaFull / (1 shl k)).coerceAtLeast(0.6f)

        // Level 2 straight from the input with an exact 4x4 box, then 2x tent steps.
        var srcTex = inputTexId
        var srcW = width
        var srcH = height
        var level = 2
        while (level <= k) {
            ensureLevel(level)
            GlUtil.focusFramebufferUsingCurrentContext(pyrFbo[level], pyrW[level], pyrH[level])
            downProgram.use()
            downProgram.setSamplerTexIdUniform("uTex", srcTex, 0)
            downProgram.setFloatsUniform("uTexel", floatArrayOf(1f / srcW, 1f / srcH))
            f("uLin", if (level == 2) 1f else 0f, downProgram)
            f("uEnc", if (level == 2 && !useHdr) 1f else 0f, downProgram)
            f("uHdr", if (useHdr) 1f else 0f, downProgram)
            f("uHdrWhite", holder.hdrWhite, downProgram)
            val usePm = pm != null && level == 2
            f("uPm", if (usePm) 1f else 0f, downProgram)
            downProgram.setSamplerTexIdUniform("uPmTex", if (pm != null) pm.first else srcTex, 1)
            downProgram.setFloatsUniform("uPmSel", FloatArray(4) { if (pm != null && it == pm.second) 1f else 0f })
            f("uPmInv", if (pm?.third == true) 1f else 0f, downProgram)
            quad(downProgram)
            srcTex = pyrTex[level]; srcW = pyrW[level]; srcH = pyrH[level]
            level++
        }
        ensureTmp(pyrW[k], pyrH[k])
        // Horizontal: level k -> tmp
        GlUtil.focusFramebufferUsingCurrentContext(tmpFbo, tmpW, tmpH)
        blurProgram.use()
        blurProgram.setSamplerTexIdUniform("uTex", pyrTex[k], 0)
        val ov = kotlin.math.sqrt(oval.coerceIn(0.5f, 2.5f))
        blurProgram.setFloatsUniform("uStep", floatArrayOf(1f / pyrW[k] / ov, 0f))
        f("uSigma", sigma, blurProgram)
        quad(blurProgram)
        // Vertical: tmp -> level k
        GlUtil.focusFramebufferUsingCurrentContext(pyrFbo[k], pyrW[k], pyrH[k])
        blurProgram.setSamplerTexIdUniform("uTex", tmpTex, 0)
        blurProgram.setFloatsUniform("uStep", floatArrayOf(0f, ov / pyrH[k]))
        quad(blurProgram)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0])
        GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
        return pyrTex[k]
    }

    /**
     * Anamorphic streaks: extract the brightest points at quarter size (4x4 box, so a light is never
     * stepped over), then three horizontal passes with growing reach (1, 5 and 24 texels per tap)
     * build a thin line with a bright core and a long soft tail, like a cylindrical lens element.
     * Horizontal only, so the line stays one row thin. Returns the streak texture (R channel / 4).
     */
    private fun renderStreak(inputTexId: Int): Int {
        val saved = IntArray(1)
        val vp = IntArray(4)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
        val w = (width / 4).coerceAtLeast(1)
        val h = (height / 4).coerceAtLeast(1)
        if (stTex[0] == 0 || stW != w || stH != h) {
            releaseStreak()
            for (i in 0..1) {
                // Float targets only in HDR (see ensureLevel); SDR keeps the streak in 8-bit, scaled by 1/4.
                stTex[i] = GlUtil.createTexture(w, h, useHdr)
                stFbo[i] = GlUtil.createFboForTexture(stTex[i])
            }
            stW = w; stH = h
        }
        GlUtil.focusFramebufferUsingCurrentContext(stFbo[0], w, h)
        extractProgram.use()
        extractProgram.setSamplerTexIdUniform("uTex", inputTexId, 0)
        extractProgram.setFloatsUniform("uTexel", floatArrayOf(1f / width, 1f / height))
        f("uHdr", if (useHdr) 1f else 0f, extractProgram)
        f("uHdrWhite", holder.hdrWhite, extractProgram)
        f("uRing", 0.014f, extractProgram)
        quad(extractProgram)
        var src = 0
        for (reach in floatArrayOf(1f, 5f, 24f)) {
            val dst = 1 - src
            GlUtil.focusFramebufferUsingCurrentContext(stFbo[dst], w, h)
            streakProgram.use()
            streakProgram.setSamplerTexIdUniform("uTex", stTex[src], 0)
            streakProgram.setFloatsUniform("uStep", floatArrayOf(reach / w, 0f))
            f("uFall", STREAK_FALL, streakProgram)
            quad(streakProgram)
            src = dst
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0])
        GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
        return stTex[src]
    }

    private fun releaseStreak() {
        for (i in 0..1) {
            if (stTex[i] != 0) { runCatching { GlUtil.deleteFbo(stFbo[i]) }; runCatching { GlUtil.deleteTexture(stTex[i]) } }
            stTex[i] = 0; stFbo[i] = 0
        }
        stW = 0; stH = 0
    }

    private fun releasePyramid() {
        try {
            for (i in pyrTex.indices) {
                if (pyrTex[i] != 0) { GlUtil.deleteFbo(pyrFbo[i]); GlUtil.deleteTexture(pyrTex[i]) }
                pyrTex[i] = 0; pyrFbo[i] = 0; pyrW[i] = 0; pyrH[i] = 0
            }
            if (tmpTex != 0) { GlUtil.deleteFbo(tmpFbo); GlUtil.deleteTexture(tmpTex) }
            tmpTex = 0; tmpFbo = 0; tmpW = 0; tmpH = 0
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    /** Uploads the current .cube LUT as a 16-bit float 2D atlas (width = N*N, height = N). */
    /** Uploads [lut] into [tex] (an n²×n RGBA16F atlas) on texture unit [unit]. */
    private fun uploadLut(tex: Int, lut: CubeLut, unit: Int) {
        val n = lut.size
        val buffer = ByteBuffer.allocateDirect(n * n * n * 4 * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
        val one = Half.toHalf(1f)
        for (g in 0 until n) {
            for (b in 0 until n) {
                for (r in 0 until n) {
                    val i = (r + g * n + b * n * n) * 3
                    buffer.put(Half.toHalf(lut.data[i]))
                    buffer.put(Half.toHalf(lut.data[i + 1]))
                    buffer.put(Half.toHalf(lut.data[i + 2]))
                    buffer.put(one)
                }
            }
        }
        buffer.position(0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 2)
        GLES30.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, n * n, n, 0,
            GLES20.GL_RGBA, GLES30.GL_HALF_FLOAT, buffer,
        )
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    private fun newTex(): Int { val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); return ids[0] }

    /** Creative LUT: the grade's own (built-in / imported) or else the project LUT. */
    /** Live preview never waits for a LUT to bake; the export bakes it on the spot. */
    private fun lutFor(id: String?): CubeLut? = if (holder.realtime) LutLibrary.getReady(id) else LutLibrary.get(id)

    private fun ensureLut(id: String?): Boolean {
        val own = lutFor(id)
        val lut = own ?: if (id == null) holder.lut else null
        val key = if (own != null) "id:$id" else if (id == null) "project:${holder.lutVersion}" else "none"
        if (lutTex == 0) lutTex = newTex()
        if (key != lutKey) {
            uploadLut(lutTex, lut ?: CubeLut.identity(), 1)
            lutSize = (lut ?: CubeLut.identity()).size
            lutKey = key
        }
        return lut != null
    }

    private fun ensureInLut(id: String?): Boolean {
        val lut = lutFor(id) ?: return false
        if (inLutTex == 0) inLutTex = newTex()
        if (id != inLutKey) {
            uploadLut(inLutTex, lut, 4)
            inLutSize = lut.size
            inLutKey = id
        }
        return true
    }

    override fun release() {
        super.release()
        live?.close(); skyLive?.close(); skinLive?.close()
        runCatching { for (t in rasterTex) if (t != 0) GlUtil.deleteTexture(t) }
        runCatching { if (liveTex2 != 0) GlUtil.deleteTexture(liveTex2) }
        runCatching { for (t in intArrayOf(depthTex, skyTex, skyImgTex, skinTex)) if (t != 0) GlUtil.deleteTexture(t) }
        runCatching { if (refTex != 0) GlUtil.deleteTexture(refTex); if (scTex != 0) { GlUtil.deleteFbo(scFbo); GlUtil.deleteTexture(scTex) } }
        runCatching { Programs.drop(raysExtract); Programs.drop(raysRadial); Programs.drop(raysCopy); for (i in 0..2) if (rayTex[i] != 0) { GlUtil.deleteFbo(rayFbo[i]); GlUtil.deleteTexture(rayTex[i]) } }
        runCatching { if (liveTex != 0) GlUtil.deleteTexture(liveTex); if (thumbTex != 0) { GlUtil.deleteFbo(thumbFbo); GlUtil.deleteTexture(thumbTex) }; Programs.drop(thumbProgram) }
        try {
            if (programLazy.isInitialized()) Programs.drop(program)
            variants.values.forEach { runCatching { Programs.drop(it) } }; variants.clear()
            Programs.drop(downProgram)
            Programs.drop(blurProgram)
            Programs.drop(extractProgram)
            Programs.drop(streakProgram)
            releaseStreak()
            if (lutTex != 0) GlUtil.deleteTexture(lutTex)
            if (inLutTex != 0) GlUtil.deleteTexture(inLutTex)
            if (curveTex != 0) GlUtil.deleteTexture(curveTex)
            releasePyramid()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    companion object {
        private const val MAX_LEVEL = 7
        // Tuned on real frames (see HANDOFF: anamorphic test harness).
        const val STREAK_FALL = 0.14f
        const val STREAK_GAIN = 40f

        private const val DOWN_SHADER = """
precision highp float;
uniform sampler2D uTex;
uniform vec2 uTexel;
uniform float uLin;
uniform float uEnc;
uniform float uHdr;
uniform float uHdrWhite;
// Background-only blur (no halo around a kept-sharp subject): each tap weighted by the mask.
uniform float uPm;
uniform sampler2D uPmTex;
uniform vec4 uPmSel;
uniform float uPmInv;
varying vec2 vTexCoords;
vec3 lin(vec3 c) { return uHdr > 0.5 ? max(c, 0.0) / uHdrWhite : pow(max(c, 0.0), vec3(2.2)); }
float pmW(vec2 uv) {
  float r = smoothstep(0.35, 0.65, dot(texture2D(uPmTex, vec2(uv.x, 1.0 - uv.y)), uPmSel));
  return uPmInv > 0.5 ? 1.0 - r : r;
}
vec4 tap(vec2 uv) {
  vec4 c = texture2D(uTex, uv);
  if (uLin > 0.5) {
    c.rgb = lin(c.rgb);
    c.a = 1.0;
    if (uPm > 0.5) { float w = pmW(uv); c = vec4(c.rgb * w, w); }
  }
  return c;
}
void main() {
  vec4 o = (tap(vTexCoords + vec2(-uTexel.x, -uTexel.y)) + tap(vTexCoords + vec2(uTexel.x, -uTexel.y))
          + tap(vTexCoords + vec2(-uTexel.x, uTexel.y)) + tap(vTexCoords + vec2(uTexel.x, uTexel.y))) * 0.25;
  if (uEnc > 0.5) o.rgb = pow(max(o.rgb, 0.0), vec3(1.0 / 2.2));
  gl_FragColor = o;
}
"""

        private const val BLUR_SHADER = """
precision highp float;
uniform sampler2D uTex;
uniform vec2 uStep;
uniform float uSigma;
varying vec2 vTexCoords;
void main() {
  vec4 acc = vec4(0.0);
  float ws = 0.0;
  float k = 1.0 / (2.0 * uSigma * uSigma);
  for (int i = -12; i <= 12; i++) {
    float x = float(i);
    float w = exp(-x * x * k);
    acc += texture2D(uTex, vTexCoords + uStep * x) * w;
    ws += w;
  }
  gl_FragColor = acc / ws;
}
"""

        /** God rays seed: bright light (the sun, a window, sky through leaves) at quarter size, sqrt-encoded colour. */
        private const val RAYS_EXTRACT = """
precision highp float;
uniform sampler2D uTex;
uniform vec2 uTexel;
uniform float uHdr;
uniform float uHdrWhite;
varying vec2 vTexCoords;
void main() {
  vec3 a = vec3(0.0);
  for (int y = 0; y < 4; y++)
    for (int x = 0; x < 4; x++) {
      vec3 c = texture2D(uTex, vTexCoords + uTexel * vec2(float(x) - 1.5, float(y) - 1.5)).rgb;
      a += uHdr > 0.5 ? max(c, 0.0) / uHdrWhite : pow(max(c, 0.0), vec3(2.2));
    }
  a /= 16.0;
  float v = max(a.r, max(a.g, a.b));
  float k = smoothstep(0.5, 0.95, v);
  gl_FragColor = vec4(sqrt(clamp(a * k, 0.0, 1.0)), 1.0);
}
"""

        /** One radial pass towards uLight: 16 taps over uLen of the way, weights decaying with distance. */
        private const val RAYS_RADIAL = """
precision highp float;
uniform sampler2D uTex;
uniform vec2 uLight;
uniform float uLen;
uniform float uDecay;
uniform float uGain;
varying vec2 vTexCoords;
void main() {
  vec2 step = (uLight - vTexCoords) * uLen / 16.0;
  vec3 acc = vec3(0.0);
  float ws = 0.0;
  float w = 1.0;
  for (int i = 0; i < 16; i++) {
    vec3 c = texture2D(uTex, clamp(vTexCoords + step * float(i), 0.0, 1.0)).rgb;
    acc += c * c * w;
    ws += w;
    w *= uDecay;
  }
  gl_FragColor = vec4(sqrt(min(acc / ws * uGain, vec3(1.0))), 1.0);
}
"""

        /** Bright points at quarter size: 4x4 box (no light is skipped), only near-clipped highlights. */
        private const val EXTRACT_SHADER = """
precision highp float;
uniform sampler2D uTex;
uniform vec2 uTexel;
uniform float uHdr;
uniform float uHdrWhite;
varying vec2 vTexCoords;
float hi(vec3 c) {
  vec3 lin = uHdr > 0.5 ? max(c, 0.0) / uHdrWhite : pow(max(c, 0.0), vec3(2.2));
  float v = max(lin.r, max(lin.g, lin.b));
  // SDR: only what is (almost) clipped; HDR: brighter lights throw stronger lines (capped).
  return smoothstep(0.965, 1.0, v) * min(max(v, 1.0), 4.0);
}
uniform float uRing;   // ring radius as a fraction of the frame height
void main() {
  float a = 0.0;
  for (int y = 0; y < 4; y++)
    for (int x = 0; x < 4; x++)
      a += hi(texture2D(uTex, vTexCoords + uTexel * vec2(float(x) - 1.5, float(y) - 1.5)).rgb);
  a /= 16.0;
  // A light is a point much brighter than the ring around it: lamps, the sun, glints pass; the
  // inside or edge of a bright sky / wall doesn't (its ring is bright too).
  float ring = 0.0;
  float ax = uTexel.y / uTexel.x;
  for (int i = 0; i < 12; i++) {
    float t = float(i) * 0.5236;
    vec2 d = vec2(cos(t) / ax, sin(t));
    ring += hi(texture2D(uTex, vTexCoords + d * uRing).rgb) + hi(texture2D(uTex, vTexCoords + d * uRing * 2.2).rgb);
  }
  ring /= 24.0;
  a = max(a - ring * 2.6, 0.0) * 8.0;
  // R = streak seed, G = row-coverage seed (same value; the passes treat them differently).
  // Stored as sqrt for precision in the faint tails (8-bit in SDR).
  float v = sqrt(clamp(a / 16.0 * 0.25, 0.0, 1.0));
  gl_FragColor = vec4(v, v, 0.0, 1.0);
}
"""

        /** One horizontal pass: 33 taps, exponential falloff; reach (uStep) grows each pass. */
        private const val STREAK_SHADER = """
precision highp float;
uniform sampler2D uTex;
uniform vec2 uStep;
uniform float uFall;
varying vec2 vTexCoords;
void main() {
  float acc = 0.0;
  float ws = 0.0;
  float cov = 0.0;
  for (int i = -16; i <= 16; i++) {
    float x = float(i);
    float w = exp(-abs(x) * uFall);
    vec2 t = texture2D(uTex, vTexCoords + uStep * x).rg;
    t *= t;                     // decode sqrt
    acc += t.r * w;
    ws += w;
    cov += t.g;
  }
  // R: the streak (normalised sideways smear; the core is kept so the light itself stays bright).
  // G: plain average of how much of the row is bright — after three passes, the row's coverage.
  // The main pass shows R - G: a uniformly bright row (clipped sky, glittering water) cancels out,
  // a light that stands out from its row throws a line.
  // Smooth smear only (keeping a sharp core each pass makes later, wider passes copy it in beads).
  float rOut = acc / ws * 1.9;
  float gOut = cov / 33.0;
  gl_FragColor = vec4(sqrt(clamp(rOut, 0.0, 1.0)), sqrt(clamp(gOut, 0.0, 1.0)), 0.0, 1.0);
}
"""

        private const val THUMB_SHADER = """
precision highp float;
uniform sampler2D uTex;
uniform float uHdr;
uniform float uHdrWhite;
varying vec2 vTexCoords;
void main() {
  vec3 c = max(texture2D(uTex, vTexCoords).rgb, 0.0);
  if (uHdr > 0.5) c = pow(clamp(c / uHdrWhite, 0.0, 1.0), vec3(1.0 / 2.2));
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""

        private const val VERTEX_SHADER = """
attribute vec4 aFramePosition;
varying vec2 vTexCoords;
void main() {
  gl_Position = aFramePosition;
  vTexCoords = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""

        /** Effect blocks of the grade shader that are compiled in only when used. */
        private val FLAGS = listOf(
            "F_SHAKE", "F_LENS", "F_RAIN", "F_DEPTH", "F_NIGHT", "F_STORM", "F_MATCH", "F_MASK", "F_BLUR", "F_CLARITY", "F_GLOW",
            "F_STREAK", "F_SKIN", "F_SKY", "F_RELIGHT", "F_FOG", "F_ATMO", "F_PRIM", "F_LUMSAT", "F_HSL", "F_CURVE", "F_LOOK", "F_LM",
            "F_RAYS", "F_HAZE", "F_FLARE", "F_GRAIN", "F_POV", "F_FILM", "F_VFX", "F_PREVIEW", "F_ZONE",
        )
        private val ALL_DEFINES get() = FLAGS.joinToString("") { "#define $it 1\n" }
        // Split in two: one JVM string constant can hold at most 64 KB.
        private val FRAGMENT_SHADER get() = FRAGMENT_SHADER_A + FRAGMENT_SHADER_B
        private const val FRAGMENT_SHADER_A = """
precision highp float;
uniform sampler2D uTexSampler;
uniform sampler2D uLut;
uniform sampler2D uInLut;
uniform float uInOn;
uniform float uInLutSize;
uniform float uInMode;
varying vec2 vTexCoords;

uniform float uBypass;
uniform float uHdr;
uniform float uHdrWhite;
uniform float uExposure;
uniform float uContrast;
uniform float uHighlights;
uniform float uShadows;
uniform float uWhites;
uniform float uBlacks;
uniform float uTemp;
uniform float uTint;
uniform float uSat;
uniform float uVibrance;
uniform float uShHue;
uniform float uShAmt;
uniform float uMidHue;
uniform float uMidAmt;
uniform float uHiHue;
uniform float uHiAmt;
uniform float uLook;
uniform float uLookAmt;
uniform float uLutAmt;
uniform float uLutSize;
uniform float uGrain;
uniform float uGrainSize;
uniform float uHalation;
uniform float uBloom;
uniform float uMist;
uniform float uFade;
uniform float uVignette;
uniform float uSharpen;
uniform float uClarity;
uniform float uCA;
uniform float uBars;
uniform float uSeed;
uniform float uTexelX;
uniform float uTexelY;
uniform float uHslOn;
uniform vec4 uHslH0;
uniform vec4 uHslH1;
uniform vec4 uHslS0;
uniform vec4 uHslS1;
uniform vec4 uHslL0;
uniform vec4 uHslL1;
uniform sampler2D uCurve;
uniform float uCurveOn;
uniform sampler2D uBlur;
uniform float uAna;
uniform sampler2D uStreak;
uniform float uAnaGain;
uniform float uStreakAmt;
uniform vec2 uFlarePos;
uniform float uAnaTint;
uniform float uBlurOn;
uniform float uAspect;
uniform float uMaskN;
uniform float uOverlay;
uniform vec4 uMA0; uniform vec4 uMB0; uniform vec4 uMC0; uniform vec4 uMD0; uniform vec4 uME0;
uniform vec4 uMA1; uniform vec4 uMB1; uniform vec4 uMC1; uniform vec4 uMD1; uniform vec4 uME1;
uniform vec4 uMA2; uniform vec4 uMB2; uniform vec4 uMC2; uniform vec4 uMD2; uniform vec4 uME2;
uniform vec4 uMA3; uniform vec4 uMB3; uniform vec4 uMC3; uniform vec4 uMD3; uniform vec4 uME3;
uniform vec4 uMF0; uniform vec4 uMF1; uniform vec4 uMF2; uniform vec4 uMF3;
uniform vec4 uMPA0; uniform vec4 uMPB0; uniform vec4 uMPC0;
uniform vec4 uMPA1; uniform vec4 uMPB1; uniform vec4 uMPC1;
uniform vec4 uMPA2; uniform vec4 uMPB2; uniform vec4 uMPC2;
uniform vec4 uMPA3; uniform vec4 uMPB3; uniform vec4 uMPC3;
uniform sampler2D uMaskTex;   // raster masks, one channel per mask slot (frame space, top row first)
uniform sampler2D uMaskTex2;  // rasters of the second parts
uniform float uRasterOn;
uniform sampler2D uLiveTex;   // live AI masks in videos (one channel per slot)
uniform vec4 uLiveSel;
uniform float uPrimOn;
uniform vec4 uAtmo;    // rain, snow, dust, embers
uniform float uDepthOn;
uniform sampler2D uDepthTex;  // AI depth, 1 = near (top-down rows)
uniform vec4 uDepthP;         // fog, blur weight scale, focus depth, dolly
uniform vec2 uParallax;
uniform vec4 uVertigo;        // c, subject inverse depth, subject point (GL)
uniform float uVertZ;         // crop so no edge shows
uniform vec4 uLensA;          // distortion k1, k2, breathing scale, edge softness
uniform vec4 uNight;          // amount, moon colour, sky mask on
uniform vec4 uRays;           // amount, warmth
uniform sampler2D uRaysTex;
uniform vec4 uDiopter;        // seam point (GL), angle, B focus depth (< 0 = off)
uniform vec4 uStorm;          // storm, flash light, bolt, bolt x
uniform float uStormSeed;
uniform vec4 uHaze;           // haze, neon, tint
uniform float uLensRain;
uniform vec4 uShake;          // dx, dy (frame heights), rotation, zoom
uniform vec4 uFilm;           // gate, damage, burn, seed
uniform float uBarsAmt;
uniform vec4 uPov;            // type, amount
uniform vec4 uTilt;           // blur weight, focus line (top-down), half-width
uniform float uFlareType;
uniform vec4 uVfxA;           // type, x, y (GL), size (frame heights)
uniform vec4 uVfxB;
uniform vec4 uVfxAmt;
uniform float uSkyOn;         // sky type (0 off)
uniform sampler2D uSkyMask;   // AI sky coverage (top-down rows)
uniform sampler2D uSkyImg;    // your sky photo
uniform vec2 uSkyP;           // amount, relight
uniform float uToneMap;
uniform vec4 uRelight;      // key strength, azimuth (rad), height, rim strength
uniform float uRelightWarm;
uniform vec2 uSkin;         // smoothing, evening
uniform vec4 uSkinA;        // toward the skin line, hue, saturation, brightness
uniform vec4 uSkinK;        // tapped skin colour (Cb, Cr), range (0 = any skin), only on people
uniform sampler2D uSkinPpl; // people (top-down rows)
uniform float uZoneOn;
uniform vec4 uZ0;           // per zone: stops, saturation, warmth, where it sits (stops from mid grey)
uniform vec4 uZ1;
uniform vec4 uZ2;
uniform vec4 uZ3;
uniform vec4 uZ4;
uniform vec3 uLmMul;   // look from a movie still (OKLab gain / offset after the look)
uniform vec3 uLmAdd;
uniform float uLmAmt;
uniform vec2 uAtmo2;   // fog, light leak
uniform float uTime;
uniform vec4 uLift;
uniform vec4 uGammaW;
uniform vec4 uGainW;
uniform vec4 uOffsetW;
uniform vec3 uPrinter;
uniform float uLumSatOn;
uniform vec4 uLumSat;
uniform float uLumSat4;
uniform float uSplit;
uniform float uSplitSrc;
uniform sampler2D uRefTex;
uniform float uFalse;
uniform sampler2D uLiveTex2;  // live AI second parts
uniform vec4 uLiveSel2;
uniform vec4 uMSharp;
uniform vec4 uMBlur;
uniform float uBlurPm;
uniform float uRasterTx;       // one mask texel
uniform vec3 uMatchMul;   // colour match (OKLab gain / offset) and its strength
uniform vec3 uMatchAdd;
uniform float uMatchAmt;
uniform vec2 uWeave;      // gate weave offset this frame
uniform float uFlicker;   // exposure gain this frame (1 = none)

const vec3 LW = vec3(0.2126, 0.7152, 0.0722);

float luma(vec3 c) { return dot(c, LW); }

float hash12(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * 0.1031);
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}

// ---- atmosphere (procedural, animated by uTime; aspect-correct, frame-size independent)
float vnoiseA(vec2 p) {
  vec2 i = floor(p); vec2 f = fract(p);
  f = f * f * (3.0 - 2.0 * f);
  return mix(mix(hash12(i), hash12(i + vec2(1.0, 0.0)), f.x), mix(hash12(i + vec2(0.0, 1.0)), hash12(i + vec2(1.0, 1.0)), f.x), f.y);
}
float fbmA(vec2 p) {
  float v = 0.0; float a = 0.5;
  for (int i = 0; i < 4; i++) { v += a * vnoiseA(p); p = p * 2.03 + vec2(1.7, 9.2); a *= 0.5; }
  return v;
}
// One layer of rain streaks: cells of falling drops, slanted, motion-blurred.
float rainLayer(vec2 q, float t, float scale, float speed, float dens) {
  vec2 p = vec2(q.x * scale, q.y * scale * 0.16);
  p.x += p.y * 0.9;
  p.y += t * speed;
  vec2 id = floor(p); vec2 f = fract(p);
  float h = hash12(id);
  float on = step(1.0 - dens, fract(h * 17.31));
  float x = 0.2 + 0.6 * fract(h * 7.7);
  float w = 0.035 + 0.02 * fract(h * 3.1);
  float d = abs(f.x - x);
  float len = 0.45 + 0.4 * fract(h * 5.3);
  float y = fract(f.y + h);
  float s = smoothstep(w, 0.0, d) * smoothstep(0.0, 0.08, y) * (1.0 - smoothstep(len * 0.6, len, y));
  return s * on;
}
// Round particles in cells (snow, dust, embers); returns soft dot intensity.
float flakeLayer(vec2 q, float t, float scale, vec2 vel, float sway, float size, float dens, float seed) {
  vec2 p = q * scale + vel * t;
  vec2 id = floor(p); vec2 f = fract(p);
  float h = hash12(id + seed);
  float on = step(1.0 - dens, fract(h * 23.17));
  vec2 c = vec2(0.2 + 0.6 * fract(h * 7.31), 0.2 + 0.6 * fract(h * 3.97));
  c.x += sway * sin(t * (0.6 + h) + h * 6.28) * 0.2;
  float r = size * (0.5 + fract(h * 11.3));
  float d = length(f - c);
  return on * smoothstep(r, r * 0.25, d);
}
// Scene-linear → display (gamma 2.2), with the chosen display transform (SDR only).
vec3 toDisp(vec3 x) {
  vec3 sl = max(x, 0.0);
  if (uToneMap > 0.5 && uHdr < 0.5) {
    if (uToneMap < 1.5) {
      // ACES filmic (RRT + ODT fit, S. Hill), exposure-matched so mid grey stays put.
      vec3 v = sl * 1.8;
      vec3 a = v * (v + 0.0245786) - 0.000090537;
      vec3 b = v * (0.983729 * v + 0.4329510) + 0.238081;
      sl = clamp(a / b, 0.0, 1.0);
    } else {
      // Film shoulder: untouched below 0.6, highlights roll off smoothly instead of clipping.
      vec3 k = max(sl - 0.6, 0.0);
      sl = min(sl, 0.6) + k / (1.0 + k / 0.55);
    }
  }
  return pow(sl, vec3(1.0 / 2.2));
}

// ---- procedural skies (display-referred), uv y up
vec3 skyGen(vec2 uv, float t, float type) {
  float asp = uTexelY / uTexelX;
  float hgt = clamp((uv.y - 0.3) / 0.7, 0.0, 1.0);
  vec2 q = vec2(uv.x * asp, uv.y);
  vec3 c;
  if (type < 1.5) {          // golden hour
    c = mix(vec3(1.0, 0.62, 0.32), vec3(0.28, 0.42, 0.68), pow(hgt, 0.7));
    vec2 sp = vec2(0.72 * asp, 0.42);
    float sd = length(q - sp);
    c += vec3(1.0, 0.75, 0.45) * (exp(-sd * 9.0) * 1.4 + exp(-sd * 2.5) * 0.35);
    float cl = smoothstep(0.55, 0.85, fbmA(vec2(q.x * 2.0 + t * 0.01, q.y * 6.0)));
    c = mix(c, vec3(1.0, 0.7, 0.5) * (0.75 + 0.4 * exp(-sd * 2.0)), cl * 0.55 * (1.0 - hgt * 0.4));
  } else if (type < 2.5) {   // clear blue with a few high clouds
    c = mix(vec3(0.78, 0.86, 0.95), vec3(0.2, 0.45, 0.86), pow(hgt, 0.6));
    float cl = smoothstep(0.6, 0.9, fbmA(vec2(q.x * 1.5 + t * 0.008, q.y * 5.0)));
    c = mix(c, vec3(0.97), cl * 0.6);
  } else if (type < 3.5) {   // storm: heavy rolling cloud
    float n = fbmA(q * 3.0 + vec2(t * 0.03, 0.0));
    float n2 = fbmA(q * 7.0 - vec2(t * 0.05, t * 0.01));
    c = mix(vec3(0.16, 0.17, 0.2), vec3(0.5, 0.52, 0.56), smoothstep(0.3, 0.8, n * 0.75 + n2 * 0.35));
    c *= 0.85 + 0.3 * (1.0 - hgt);
  } else if (type < 4.5) {   // night: stars and a moon glow
    c = mix(vec3(0.05, 0.07, 0.15), vec3(0.008, 0.012, 0.04), pow(hgt, 0.5));
    vec2 g = floor(q * 260.0);
    float s = step(0.996, hash12(g)) * (0.5 + 0.5 * sin(t * 2.0 + hash12(g + 3.1) * 40.0));
    c += vec3(s) * 0.9 * smoothstep(0.0, 0.3, hgt);
    vec2 mp = vec2(0.25 * asp, 0.78);
    float md = length(q - mp);
    c += vec3(0.85, 0.9, 1.0) * (smoothstep(0.035, 0.03, md) * 0.9 + exp(-md * 8.0) * 0.25);
  } else if (type < 5.5) {   // pink dusk
    c = mix(vec3(1.0, 0.58, 0.55), vec3(0.58, 0.45, 0.75), smoothstep(0.0, 0.5, hgt));
    c = mix(c, vec3(0.15, 0.16, 0.36), smoothstep(0.45, 1.0, hgt));
    float cl = smoothstep(0.55, 0.85, fbmA(vec2(q.x * 2.2 + t * 0.01, q.y * 6.0)));
    c = mix(c, vec3(1.0, 0.62, 0.7), cl * 0.45);
  } else {                   // your photo: its top part fills the sky
    c = texture2D(uSkyImg, vec2(uv.x, 0.35 + uv.y * 0.65)).rgb;
  }
  return c;
}
vec3 skyTint(float type) {
  if (type < 1.5) return vec3(1.12, 0.98, 0.85);
  if (type < 2.5) return vec3(0.96, 1.0, 1.06);
  if (type < 3.5) return vec3(0.92, 0.95, 1.0);
  if (type < 4.5) return vec3(0.75, 0.85, 1.2);
  if (type < 5.5) return vec3(1.1, 0.94, 1.02);
  return vec3(1.0);
}

vec3 atmosphere(vec3 d, vec2 uv, float t) {
  float asp = uTexelY / uTexelX;
  vec2 q = vec2(uv.x * asp, uv.y);           // y up (GL)
  if (uAtmo2.x > 0.001) {                     // fog: drifting low-frequency banks, heavier low in frame
    float n = fbmA(q * 2.2 + vec2(t * 0.025, t * 0.008));
    float n2 = fbmA(q * 5.0 - vec2(t * 0.04, 0.0));
    float m = clamp(0.25 + n * 0.9 + n2 * 0.25 - uv.y * 0.35, 0.0, 1.0) * uAtmo2.x;
    vec3 fogC = vec3(0.78, 0.8, 0.82) * (0.55 + 0.45 * luma(clamp(d, 0.0, 1.0)));
    d = mix(d, fogC, m * 0.75);
    d = d * (1.0 - 0.18 * m) + 0.06 * m;       // contrast drop of haze
  }
  if (uAtmo.x > 0.001) {                      // rain: three depth layers, far ones finer and dimmer
    float r = rainLayer(q, t, 90.0, 3.2, 0.35) * 0.35 + rainLayer(q + 0.37, t, 45.0, 2.4, 0.3) * 0.6 + rainLayer(q + 0.71, t, 22.0, 1.7, 0.22);
    d = d * (1.0 - 0.12 * uAtmo.x) + vec3(0.78, 0.82, 0.88) * r * uAtmo.x * 0.55;
  }
  if (uAtmo.y > 0.001) {                      // snow
    float s = flakeLayer(q, t, 26.0, vec2(0.3, 1.1), 1.0, 0.07, 0.6, 1.0) * 0.5
            + flakeLayer(q, t, 13.0, vec2(0.2, 0.75), 1.0, 0.085, 0.5, 2.0) * 0.8
            + flakeLayer(q, t, 6.5, vec2(0.15, 0.45), 1.0, 0.09, 0.35, 3.0);
    d = mix(d, vec3(0.95), clamp(s, 0.0, 1.0) * uAtmo.y * 0.9);
  }
  if (uAtmo.z > 0.001) {                      // dust motes catching light: tiny, slow, twinkling
    float s = flakeLayer(q, t, 14.0, vec2(0.05, 0.03), 2.0, 0.05, 0.18, 4.0)
            + flakeLayer(q, t, 7.0, vec2(-0.04, 0.02), 2.0, 0.06, 0.12, 5.0) * 1.2;
    float tw = 0.6 + 0.4 * sin(t * 2.3 + q.x * 31.0);
    d += vec3(1.0, 0.95, 0.85) * s * tw * uAtmo.z * 0.35 * (0.4 + 0.6 * (1.0 - luma(clamp(d, 0.0, 1.0))));
  }
  if (uAtmo.w > 0.001) {                      // embers: rising, swaying, flickering orange sparks with glow
    float e = flakeLayer(q, t, 12.0, vec2(0.05, -0.35), 2.5, 0.06, 0.4, 6.0)
            + flakeLayer(q, t, 6.0, vec2(-0.03, -0.25), 2.5, 0.07, 0.3, 7.0) * 1.3;
    float g = flakeLayer(q, t, 6.0, vec2(-0.03, -0.25), 2.5, 0.24, 0.3, 7.0) * 0.4;
    float fl = 0.65 + 0.35 * sin(t * 9.0 + q.y * 40.0);
    d += vec3(1.0, 0.45, 0.12) * (e * fl + g) * uAtmo.w * 0.9 * (0.5 + 0.5 * uv.y + 0.3);
  }
  if (uAtmo2.y > 0.001) {                     // light leaks: warm blobs sliding along the frame edges
    vec2 a = vec2(0.5 + 0.6 * sin(t * 0.21), 0.7 + 0.35 * sin(t * 0.13 + 1.0));
    vec2 b = vec2(0.5 + 0.7 * sin(t * 0.17 + 2.5), 0.25 + 0.3 * sin(t * 0.11 + 4.0));
    float la = exp(-dot((uv - a) * vec2(1.0, 1.6), (uv - a) * vec2(1.0, 1.6)) * 3.0);
    float lb = exp(-dot((uv - b) * vec2(1.4, 1.0), (uv - b) * vec2(1.4, 1.0)) * 4.0);
    float edge = smoothstep(0.15, 0.6, max(abs(uv.x - 0.5), abs(uv.y - 0.5)) * 2.0 * 0.5 + 0.25);
    vec3 leak = (vec3(1.0, 0.45, 0.15) * la + vec3(1.0, 0.2, 0.35) * lb) * (0.6 + 0.4 * edge);
    leak *= uAtmo2.y * (0.75 + 0.25 * sin(t * 1.3));
    d = 1.0 - (1.0 - clamp(d, 0.0, 1.0)) * (1.0 - clamp(leak, 0.0, 1.0));   // screen
  }
  return d;
}

float vnoise(vec2 p) {
  vec2 i = floor(p);
  vec2 f = fract(p);
  f = f * f * (3.0 - 2.0 * f);
  float a = hash12(i);
  float b = hash12(i + vec2(1.0, 0.0));
  float c = hash12(i + vec2(0.0, 1.0));
  float d = hash12(i + vec2(1.0, 1.0));
  return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

vec3 hue2rgb(float h) {
  vec3 k = abs(fract(vec3(h) + vec3(0.0, 2.0 / 3.0, 1.0 / 3.0)) * 6.0 - 3.0) - 1.0;
  return clamp(k, 0.0, 1.0);
}

vec3 wheelTint(float h) {
  vec3 c = hue2rgb(h);
  return c - vec3(luma(c));
}

// Raw sample -> display-referred value with exposure and white balance applied in linear light.
vec3 toDisp(vec3 c, vec3 gain) {
  vec3 lin = uHdr > 0.5 ? max(c, 0.0) / uHdrWhite : pow(max(c, 0.0), vec3(2.2));
  return pow(max(lin * gain, 0.0), vec3(1.0 / 2.2));
}

// HDR: values above SDR white (bright sky, sun) would clip in looks / LUTs built for 0..1.
// Compress the brightest channel smoothly into 0..1 (hue kept), grade, then expand back,
// so the look's colour applies to HDR highlights without washing them to white.
float hdrKnee(float v) { return v <= 0.75 ? v : 0.75 + 0.25 * (1.0 - exp(-(v - 0.75) / 0.25)); }
vec3 hdrIn(vec3 c, out float back) {
  float v = max(c.r, max(c.g, c.b));
  if (uHdr < 0.5 || v <= 0.75) { back = 1.0; return c; }
  float k = hdrKnee(v);
  back = v / k;
  return c * (k / v);
}

vec3 toLin(vec3 c) {
  return uHdr > 0.5 ? max(c, 0.0) / uHdrWhite : pow(max(c, 0.0), vec3(2.2));
}

// Colour match (statistics transfer in OKLab): L,a,b → L·mul + add.
vec3 toOk(vec3 c) {
  float l = 0.4122214708 * c.r + 0.5363325363 * c.g + 0.0514459929 * c.b;
  float m = 0.2119034982 * c.r + 0.6806995451 * c.g + 0.1073969566 * c.b;
  float s = 0.0883024619 * c.r + 0.2817188376 * c.g + 0.6299787005 * c.b;
  l = pow(max(l, 0.0), 1.0 / 3.0); m = pow(max(m, 0.0), 1.0 / 3.0); s = pow(max(s, 0.0), 1.0 / 3.0);
  return vec3(0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
              1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
              0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s);
}
vec3 fromOk(vec3 o) {
  float l = o.x + 0.3963377774 * o.y + 0.2158037573 * o.z;
  float m = o.x - 0.1055613458 * o.y - 0.0638541728 * o.z;
  float s = o.x - 0.0894841775 * o.y - 1.2914855480 * o.z;
  l = l * l * l; m = m * m * m; s = s * s * s;
  return vec3(4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
             -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
             -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s);
}

vec3 rgb2hsv(vec3 c) {
  vec4 K = vec4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
  vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
  vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r));
  float d = q.x - min(q.w, q.y);
  float e = 1.0e-6;
  return vec3(abs(q.z + (q.w - q.y) / (6.0 * d + e)), d / (q.x + e), q.x);
}

vec3 hsv2rgb(vec3 c) {
  vec3 p = abs(fract(c.xxx + vec3(1.0, 2.0 / 3.0, 1.0 / 3.0)) * 6.0 - 3.0);
  return c.z * mix(vec3(1.0), clamp(p - 1.0, 0.0, 1.0), c.y);
}

float bandW(float h, float c) {
  float d = abs(h - c);
  d = min(d, 1.0 - d);
  return exp(-(d * d) / 0.0049);
}

// Lightroom-style HSL mixer over 8 color ranges.
vec3 hslMix(vec3 d) {
  vec3 hsv = rgb2hsv(max(d, 0.0));
  float h = hsv.x;
  vec4 wA = vec4(bandW(h, 0.0), bandW(h, 0.0833), bandW(h, 0.1667), bandW(h, 0.3333));
  vec4 wB = vec4(bandW(h, 0.5), bandW(h, 0.6667), bandW(h, 0.75), bandW(h, 0.8333));
  float norm = 1.0 / max(dot(wA, vec4(1.0)) + dot(wB, vec4(1.0)), 1.0);
  float amt = smoothstep(0.02, 0.15, hsv.y);
  float hs = (dot(wA, uHslH0) + dot(wB, uHslH1)) * norm * amt;
  float ss = (dot(wA, uHslS0) + dot(wB, uHslS1)) * norm * amt;
  float ls = (dot(wA, uHslL0) + dot(wB, uHslL1)) * norm * amt;
  hsv.x = fract(hsv.x + hs * 0.0833);
  hsv.y = clamp(hsv.y * (1.0 + ss), 0.0, 1.0);
  hsv.z = hsv.z * (1.0 + ls * 0.5);
  return hsv2rgb(hsv);
}

// ---- curves (baked Master/R/G/B lookup, 1024 entries)
vec3 curves(vec3 d) {
  vec3 x = clamp(d, 0.0, 1.0);
  const float SC = 1023.0 / 1024.0;
  const float OF = 0.5 / 1024.0;
  vec3 y = vec3(texture2D(uCurve, vec2(x.r * SC + OF, 0.5)).r,
                texture2D(uCurve, vec2(x.g * SC + OF, 0.5)).g,
                texture2D(uCurve, vec2(x.b * SC + OF, 0.5)).b);
  return y + (d - x); // values outside 0..1 (HDR highlights) keep their excess
}

// ---- masks
vec2 rotv(vec2 p, float a) {
  float c = cos(a);
  float s = sin(a);
  return vec2(c * p.x - s * p.y, s * p.x + c * p.y);
}

float hueNear(float h, float c, float w) {
  float d = abs(h - c);
  d = min(d, 1.0 - d);
  return exp(-(d * d) / w);
}

// One shape's coverage (0..1) before invert / qualifiers. Geometry in frame heights.
// [r] = this shape's raster value (AI / brush masks), already sampled.
float shapeW(vec4 A, float rot, float f, float round, float t, vec2 uv, vec3 d, float r) {
  float aa = uTexelY * 1.5;
  vec2 q = rotv((uv - A.xy) * vec2(uAspect, 1.0), rot);
  float w = 1.0;
  if (t < 0.5) { // radial (ellipse)
    vec2 rr = max(A.zw, vec2(0.002));
    float e = aa / min(rr.x, rr.y);
    w = 1.0 - smoothstep(1.0 - f * 0.98 - e, 1.0 + e, length(q / rr));
  } else if (t < 1.5) { // linear (graduated): full on the top side of the line
    float len = max(f * 0.5, aa);
    w = smoothstep(-len, len, q.y);
  } else if (t < 2.5) { // mirror: band around the line
    float len = max(f * 0.5, aa);
    w = 1.0 - smoothstep(A.w, A.w + len, abs(q.y));
  } else if (t < 3.5) { // rounded rectangle (signed distance)
    vec2 rr = max(A.zw, vec2(0.002));
    float rad = clamp(round, 0.0, 1.0) * min(rr.x, rr.y);
    vec2 k = abs(q) - rr + rad;
    float sd = length(max(k, 0.0)) + min(max(k.x, k.y), 0.0) - rad;
    w = 1.0 - smoothstep(-f * min(rr.x, rr.y) - aa, aa, sd);
  } else if (t < 4.5 || (t > 5.5 && t < 6.5)) { // luma / colour range: whole frame, the qualifier shapes it
    w = 1.0;
  } else if (t < 5.5) { // sky: above the horizon line, keyed on blue sky or bright overcast
    float len = max(f * 0.5, aa);
    vec3 hsv = rgb2hsv(clamp(d, 0.0, 1.0));
    float blue = hueNear(hsv.x, 0.585, 0.010) * smoothstep(0.05, 0.22, hsv.y) * smoothstep(0.12, 0.40, hsv.z);
    float grey = smoothstep(0.50, 0.82, hsv.z) * (1.0 - smoothstep(0.12, 0.32, hsv.y));
    w = smoothstep(-len, len, q.y) * max(blue, grey);
  } else { // raster (AI subject / object / people / sky, brush): feather widens the soft edge
    // Near-linear at feather 0, so hair and motion blur keep their real transparency.
    float k = 0.5 - f * 0.4;
    float hw = 0.4 + f * 0.1;
    w = smoothstep(max(k - hw, 0.0), min(k + hw, 1.0), r);
  }
  return w;
}

vec4 rasterAt(vec2 st) {
  vec4 r = texture2D(uMaskTex, st);
  if (dot(uLiveSel, uLiveSel) > 0.0) r = mix(r, texture2D(uLiveTex, st), uLiveSel);
  return r;
}
vec3 guideAt(vec2 uv) { vec3 c = max(texture2D(uTexSampler, uv).rgb, 0.0); return uHdr > 0.5 ? sqrt(c / uHdrWhite) : c; }
// Mask edges at full picture resolution: around an edge, neighbours of the same colour vote (4K / 200 MP safe).
vec4 rasterFine(vec2 uv, vec2 st) {
  vec4 r0 = rasterAt(st);
  vec4 e = step(vec4(0.03), r0) * step(r0, vec4(0.97));
  if (dot(e, vec4(1.0)) < 0.5) return r0;
  vec3 c0 = guideAt(uv);
  vec4 s = vec4(0.0);
  float ws = 0.0;
  for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
    vec2 o = vec2(float(i), float(j)) * uRasterTx * 0.7;
    vec3 d = guideAt(uv + vec2(o.x, -o.y)) - c0;
    float w = exp(-dot(d, d) * 70.0) * exp(-float(i * i + j * j) * 0.2);
    s += rasterAt(st + o) * w;
    ws += w;
  }
  return mix(r0, s / max(ws, 1e-5), e);
}

// Colour range: F = (tolerance (0 = off), hue, saturation, -)
float colorQ(vec4 F, vec3 d, float f) {
  vec3 hsv = rgb2hsv(clamp(d, 0.0, 1.0));
  float dh = abs(hsv.x - F.y); dh = min(dh, 1.0 - dh);
  float tol = F.x * 0.25 + 0.02;
  float soft = 0.02 + f * 0.12;
  float hw = 1.0 - smoothstep(tol, tol + soft, dh);
  // Grey pixels have no reliable hue: fade them out, more so the more saturated the picked colour.
  float sw = smoothstep(F.z * 0.35 - 0.05, F.z * 0.35 + 0.08, hsv.y);
  return hw * mix(1.0, sw, smoothstep(0.08, 0.3, F.z));
}

// A = (cx, cy, rx, ry)  B = (rotation, feather, roundness, invert)  C = (type, opacity, lumaLo, lumaHi)
// F = colour range  r = raster value.  Part: PA geometry, PB = (rotation, feather, type, invert), PC = (mode 1 add / 2 sub, -, -, -), pr = its raster.
float maskW(vec4 A, vec4 B, vec4 C, vec4 F, float r, vec4 PA, vec4 PB, vec4 PC, float pr, vec2 uv, vec3 d) {
  if (C.y <= 0.0) return 0.0;
  float f = B.y;
  float t = C.x;
  float w = shapeW(A, B.x, f, B.z, t, uv, d, r);
  if (C.z > 0.001 || C.w < 0.999) {
    float l = clamp(luma(d), 0.0, 1.0);
    float s = t > 3.5 && t < 4.5 ? 0.02 + f * 0.15 : 0.05;
    if (C.z > 0.001) w *= smoothstep(C.z - s, C.z + s, l);
    if (C.w < 0.999) w *= 1.0 - smoothstep(C.w - s, C.w + s, l);
  }
  if (F.x > 0.001) w *= colorQ(F, d, f);
  if (B.w > 0.5) w = 1.0 - w;
  if (PC.x > 0.5) {
    float pw = shapeW(PA, PB.x, PB.y, 0.2, PB.z, uv, d, pr);
    if (PB.w > 0.5) pw = 1.0 - pw;
    w = PC.x < 1.5 ? max(w, pw) : w * (1.0 - pw);
  }
  return clamp(w * C.y, 0.0, 1.0);
}

// D = (exposure, contrast, temperature, tint)  E = (saturation, highlights, shadows, -)
vec3 applyMask(vec3 d, float w, vec4 D, vec4 E) {
  if (w < 0.0005) return d;
  vec3 wb = vec3(1.0 + D.z * 0.2, 1.0 - D.w * 0.15, 1.0 - D.z * 0.2);
  vec3 lin = pow(max(d, 0.0), vec3(2.2)) * (wb / dot(wb, LW)) * exp2(D.x);
  vec3 m = pow(lin, vec3(1.0 / 2.2));
  float l = luma(m);
  float shM = 1.0 - smoothstep(0.0, 0.55, l);
  float hiM = smoothstep(0.45, 1.0, l);
  m *= 1.0 + E.z * 0.9 * shM * shM;
  m *= 1.0 + E.y * 0.4 * hiM;
  m = (m - 0.42) * (1.0 + D.y) + 0.42;
  m = mix(vec3(luma(m)), m, max(1.0 + E.x, 0.0));
  return mix(d, m, w);
}

vec3 sCurve(vec3 x, float k) {
  vec3 y = clamp(x, 0.0, 1.0);
  return mix(x, y * y * (3.0 - 2.0 * y), k);
}

vec3 satv(vec3 c, float s) { return mix(vec3(luma(c)), c, s); }

vec3 tone(vec3 c, vec3 sh, vec3 hi) {
  float l = clamp(luma(c), 0.0, 1.0);
  return c + sh * (1.0 - l) * (1.0 - l) + hi * l * l;
}

vec3 liftc(vec3 c, float a) { return c * (1.0 - a) + a; }

vec3 applyLook(vec3 c, float id) {
  if (id < 0.5) return c;
  if (id < 1.5) { // Teal & Orange
    c = tone(c, vec3(-0.07, 0.03, 0.10), vec3(0.09, 0.03, -0.07));
    return satv(sCurve(c, 0.25), 1.1);
  }
  if (id < 2.5) { // Blockbuster
    c = tone(c, vec3(-0.08, 0.04, 0.12), vec3(0.12, 0.03, -0.09));
    return satv(sCurve(c, 0.45), 1.15);
  }
  if (id < 3.5) { // Warm Film
    c = tone(c, vec3(0.02, 0.0, -0.03), vec3(0.06, 0.03, -0.04));
    return satv(sCurve(liftc(c, 0.03), 0.25), 0.92);
  }
  if (id < 4.5) { // Cool Film
    c = tone(c, vec3(-0.03, 0.01, 0.05), vec3(-0.01, 0.01, 0.03));
    return satv(sCurve(liftc(c, 0.025), 0.25), 0.9);
  }
  if (id < 5.5) { // Bleach Bypass
    vec3 g = vec3(luma(c));
    vec3 ov = mix(2.0 * c * g, 1.0 - 2.0 * (1.0 - c) * (1.0 - g), step(0.5, g));
    return satv(mix(c, ov, 0.7), 0.55);
  }
  if (id < 6.5) { // Noir
    return sCurve(vec3(luma(c)), 0.7);
  }
  if (id < 7.5) { // Neo Noir
    c = tone(c, vec3(-0.04, 0.05, 0.08), vec3(0.08, -0.02, 0.06));
    return satv(sCurve(c, 0.5), 0.85);
  }
  if (id < 8.5) { // Moody Forest
    c = tone(c, vec3(-0.03, 0.03, 0.02), vec3(0.03, 0.04, -0.02));
    return satv(sCurve(c, 0.35) * 0.94, 0.75);
  }
  if (id < 9.5) { // Vintage 70s
    c = tone(c, vec3(0.04, 0.02, -0.02), vec3(0.07, 0.05, -0.06));
    return satv(liftc(c, 0.07) * vec3(1.0, 0.97, 0.88), 0.85);
  }
  if (id < 10.5) { // Night Blue
    c = tone(c * vec3(0.85, 0.95, 1.12), vec3(-0.02, 0.0, 0.05), vec3(0.0));
    return satv(sCurve(c, 0.4), 0.8) * 0.92;
  }
  if (id < 11.5) { // Desert Gold
    c = tone(c * vec3(1.1, 1.0, 0.8), vec3(0.02, 0.0, -0.02), vec3(0.06, 0.03, -0.05));
    return satv(sCurve(c, 0.3), 1.05);
  }
  if (id < 12.5) { // Pastel Dream
    c = tone(liftc(c, 0.08), vec3(0.02, 0.0, 0.04), vec3(0.03, 0.02, 0.02));
    return satv(sCurve(c, -0.2), 0.8);
  }
  if (id < 13.5) { // Matte Fade
    return satv(sCurve(liftc(c, 0.09) * 0.97, -0.1), 0.88);
  }
  if (id < 14.5) { // Cyber Neon
    c = tone(c, vec3(0.10, -0.05, 0.16), vec3(-0.06, 0.05, 0.10));
    return satv(sCurve(c, 0.5), 1.4);
  }
  if (id < 15.5) { // Silver Mono
    vec3 m = vec3(luma(c)) * vec3(1.0, 1.0, 1.02);
    return liftc(sCurve(m, 0.2), 0.03);
  }
  if (id < 16.5) { // Arctic
    return satv(sCurve(c * vec3(0.94, 1.0, 1.08), 0.15), 0.7);
  }
  if (id < 17.5) { // Golden Hour
    c = tone(c, vec3(0.03, 0.01, -0.02), vec3(0.1, 0.05, -0.06));
    return satv(sCurve(c, 0.2), 1.15);
  }
  // Thriller
  c = tone(c, vec3(-0.02, 0.04, 0.0), vec3(0.04, 0.05, -0.05));
  return satv(sCurve(c, 0.55), 0.7);
}

// Camera Log input: decoder value -> camera code value -> technical LUT -> display (gamma 2.2).
vec3 hlgOetf(vec3 e) {
  e = max(e, 0.0);
  vec3 lo = sqrt(3.0 * e);
  vec3 hi = 0.17883277 * log(max(12.0 * e - 0.28466892, vec3(1e-6))) + 0.55991073;
  return mix(lo, hi, step(1.0 / 12.0, e));
}
vec3 pqInv(vec3 y) {
  vec3 p = pow(max(y, 0.0), vec3(0.1593017578125));
  return pow((0.8359375 + 18.8515625 * p) / (1.0 + 18.6875 * p), vec3(78.84375));
}
vec3 inLut(vec3 c) {
  float n = uInLutSize;
  c = clamp(c, 0.0, 1.0);
  float b = c.b * (n - 1.0);
  float b0 = floor(b);
  float b1 = min(b0 + 1.0, n - 1.0);
  float fb = b - b0;
  float x = (c.r * (n - 1.0) + 0.5) / (n * n);
  float y = (c.g * (n - 1.0) + 0.5) / n;
  return mix(texture2D(uInLut, vec2(x + b0 / n, y)).rgb, texture2D(uInLut, vec2(x + b1 / n, y)).rgb, fb);
}
vec3 fromLog(vec3 c) {
  vec3 code = c;
  // The engine hands over light in Rec.2020, 1.0 = 1000 nits.
  if (uInMode > 2.5) { vec3 k = max(c, 0.0) / uHdrWhite; code = pow(max(vec3(dot(k, vec3(1.660491, -0.587641, -0.072850)), dot(k, vec3(-0.124550, 1.132900, -0.008349)), dot(k, vec3(-0.018151, -0.100579, 1.118730))), 0.0), vec3(1.0 / 2.2)); }
  else if (uInMode > 1.5) code = pqInv(c * 0.1);
  else if (uInMode > 0.5) code = hlgOetf(c);
  vec3 d = inLut(code);
  if (uHdr < 0.5) return d;
  d = pow(max(d, 0.0), vec3(2.2)) * uHdrWhite;
  return vec3(dot(d, vec3(0.6274, 0.3293, 0.0433)), dot(d, vec3(0.0691, 0.9195, 0.0114)), dot(d, vec3(0.0164, 0.0880, 0.8956)));
}

// Raw sample with the camera Log conversion applied (neighbour taps for sharpen / clarity / glow).
vec3 samp(vec2 p) {
  vec3 c = texture2D(uTexSampler, p).rgb;
  if (uInOn > 0.5) c = fromLog(c);
  return c;
}

vec3 lut3d(vec3 c) {
  float n = uLutSize;
  c = clamp(c, 0.0, 1.0);
  float b = c.b * (n - 1.0);
  float b0 = floor(b);
  float b1 = min(b0 + 1.0, n - 1.0);
  float fb = b - b0;
  float x = (c.r * (n - 1.0) + 0.5) / (n * n);
  float y = (c.g * (n - 1.0) + 0.5) / n;
  vec3 s0 = texture2D(uLut, vec2(x + b0 / n, y)).rgb;
  vec3 s1 = texture2D(uLut, vec2(x + b1 / n, y)).rgb;
  return mix(s0, s1, fb);
}

float lensR2(vec2 uv) {
  float asp = uTexelY / uTexelX;
  vec2 q = (uv - 0.5) * vec2(asp, 1.0);
  return dot(q, q) / (0.25 * (asp * asp + 1.0));   // 1 at the corners
}

"""
        private const val FRAGMENT_SHADER_B = """float vh1(float n) { return fract(sin(n * 12.9898) * 43758.5453); }

// VFX elements drawn into the shot: fire, sparks, smoke, muzzle flash (frame-height units, y up).
vec3 vfxElem(vec3 d, vec4 P, float amt, vec2 uv) {
  if (P.x < 0.5 || amt < 0.001) return d;
  float asp = uTexelY / uTexelX;
  vec2 q = vec2((uv.x - P.y) * asp, uv.y - P.z) / max(P.w, 0.01);
  float t = uTime;
  if (P.x < 1.5) {
    // Fire: turbulent tongues rising from the base, hot core, flickering light thrown on the scene.
    q.y *= 0.55;
    float n = vnoise(vec2(q.x * 4.0, q.y * 3.0 - t * 3.2)) * 0.6 + vnoise(vec2(q.x * 9.0, q.y * 7.0 - t * 5.0)) * 0.4;
    float yy = clamp(q.y, 0.0, 1.5);
    float w = 0.3 * (1.0 - clamp(yy, 0.0, 1.0)) + 0.03;
    float body = 1.0 - smoothstep(w * 0.45, w, abs(q.x + (n - 0.5) * 0.3 * yy));
    float h = q.y + (n - 0.5) * 0.45;
    float I = body * smoothstep(-0.06, 0.05, q.y) * (1.0 - smoothstep(0.25, 1.0, h)) * amt;
    vec3 col = mix(vec3(0.55, 0.04, 0.0), vec3(1.0, 0.42, 0.04), smoothstep(0.05, 0.45, I));
    col = mix(col, vec3(1.0, 0.88, 0.55), smoothstep(0.55, 0.95, I));
    float fl = 0.85 + 0.15 * sin(t * 23.0) * sin(t * 7.3 + 1.0);
    d += d * vec3(1.0, 0.55, 0.22) * amt * fl * 0.7 * exp(-dot(q - vec2(0.0, 0.3), q - vec2(0.0, 0.3)) * 0.6);
    d = 1.0 - (1.0 - clamp(d, 0.0, 1.0)) * (1.0 - clamp(col * I * 1.5, 0.0, 1.0));
  } else if (P.x < 2.5) {
    // Sparks: glowing bits thrown up and out, falling under gravity, each a short motion streak.
    vec3 acc = vec3(0.0);
    for (int i = 0; i < 36; i++) {
      float fi = float(i);
      float per = 0.7 + 0.9 * vh1(fi + 1.0);
      float ph = fract(t / per + vh1(fi + 7.0));
      float vx = (vh1(fi + 3.0) - 0.5) * 1.6;
      float vy = 1.0 + 1.2 * vh1(fi + 5.0);
      vec2 pos = vec2(vx * ph, vy * ph - 2.2 * ph * ph) * 0.8;
      vec2 vel = vec2(vx, vy - 4.4 * ph) * 0.8;
      vec2 a0 = pos - vel * 0.07;
      vec2 pa = q - a0; vec2 ba = pos - a0;
      float hh = clamp(dot(pa, ba) / max(dot(ba, ba), 1e-6), 0.0, 1.0);
      float dl = length(pa - ba * hh);
      float life = 1.0 - ph;
      acc += mix(vec3(1.0, 0.35, 0.05), vec3(1.0, 0.85, 0.5), life) * (exp(-dl * 160.0) * 1.6 + exp(-dl * 35.0) * 0.25) * life;
    }
    d = 1.0 - (1.0 - clamp(d, 0.0, 1.0)) * (1.0 - clamp(acc * amt, 0.0, 1.0));
  } else if (P.x < 3.5) {
    // Smoke: a rising, widening, slowly churning plume, lit by the scene.
    float yy = clamp(q.y, 0.0, 3.0);
    float w = 0.12 + 0.45 * yy;
    float n = vnoise(vec2(q.x * 2.5, q.y * 2.0 - t * 0.45)) * 0.65 + vnoise(q * 5.0 - vec2(0.0, t * 0.9)) * 0.35;
    float shape = 1.0 - smoothstep(w * 0.4, w, abs(q.x + (n - 0.5) * 0.4 * yy));
    float dens = smoothstep(0.2, 0.6, n * 0.8 + shape * 0.5) * shape * smoothstep(-0.05, 0.15, q.y) * (1.0 - smoothstep(1.4, 2.6, q.y)) * amt;
    vec3 sc = vec3(0.32 + 0.35 * n) * (0.6 + 0.6 * luma(clamp(d, 0.0, 1.0)));
    d = mix(d, sc, clamp(dens * 1.1, 0.0, 0.92));
  } else if (P.x > 4.5) {
    // Explosion (amt = phase 0..1 over ~2.5 s): a flash, a fireball that swells and rolls up into
    // black smoke, a bright shockwave ring, and debris thrown out on arcs.
    float e = amt;
    if (e > 0.995) return d;
    float r = length(q * vec2(1.0, 1.15) - vec2(0.0, 0.25 * e));
    float grow = smoothstep(0.0, 0.22, e) * (0.9 + 0.2 * e);
    float n = vnoise(q * 4.0 + vec2(0.0, -e * 3.0)) * 0.6 + vnoise(q * 9.0 - e * 5.0) * 0.4;
    float ball = 1.0 - smoothstep(grow * (0.55 + 0.25 * n), grow * (0.75 + 0.25 * n), r);
    float heat = clamp(1.0 - e * 2.4, 0.0, 1.0);
    vec3 fire = mix(vec3(0.7, 0.12, 0.0), vec3(1.0, 0.75, 0.3), smoothstep(0.3, 0.9, n * heat + heat * 0.4));
    vec3 smoke = vec3(0.05 + 0.1 * n) * (0.5 + 0.4 * luma(clamp(d, 0.0, 1.0)));
    vec3 col = mix(smoke, fire, heat);
    float alpha = ball * (1.0 - smoothstep(0.75, 1.0, e));
    d = mix(d, col, clamp(alpha * (0.6 + 0.4 * heat), 0.0, 1.0));
    d += col * ball * heat * 0.8;
    // Light from the blast on everything around it.
    float flash = exp(-e * 9.0) * 2.0 + heat * 0.4;
    d += d * vec3(1.0, 0.65, 0.3) * flash * exp(-dot(q, q) * 0.3);
    // Shockwave ring.
    float ring = exp(-pow((r - e * 2.2) / (0.03 + 0.05 * e), 2.0)) * (1.0 - smoothstep(0.1, 0.45, e));
    d += vec3(1.0, 0.85, 0.6) * ring * 0.6;
    // Debris.
    vec3 acc = vec3(0.0);
    for (int i = 0; i < 24; i++) {
      float fi = float(i);
      float a = vh1(fi + 11.0) * 6.2831;
      float sp = 1.2 + 1.8 * vh1(fi + 17.0);
      vec2 pos = vec2(cos(a), abs(sin(a)) * 1.3 + 0.2) * sp * e - vec2(0.0, 2.5 * e * e);
      float dl = length(q - pos);
      float glow = step(0.5, vh1(fi + 23.0));
      acc += mix(vec3(-0.6), vec3(1.0, 0.55, 0.15) * 2.0, glow) * exp(-dl * 90.0) * (1.0 - e);
    }
    d = max(d + acc, vec3(0.0));
  } else {
    // Muzzle flash: a hot star burst with rays and a flash of light over the scene.
    float r = length(q);
    float ang = atan(q.y, q.x);
    float rays = pow(abs(cos(ang * 3.0 + 0.4)), 10.0) * exp(-r * 6.0) + pow(abs(cos(ang * 5.0)), 30.0) * exp(-r * 4.0) * 0.6;
    float core = exp(-r * 22.0) * 2.5 + exp(-r * 7.0) * 0.6;
    vec3 col = mix(vec3(1.0, 0.55, 0.15), vec3(1.0, 0.95, 0.8), clamp(core, 0.0, 1.0));
    d += d * vec3(1.0, 0.75, 0.45) * amt * 0.9 * exp(-r * 0.8);
    d = 1.0 - (1.0 - clamp(d, 0.0, 1.0)) * (1.0 - clamp(col * (rays + core) * amt * 1.6, 0.0, 1.0));
  }
  return d;
}

void main() {
  vec2 uv = clamp(vTexCoords + uWeave, vec2(0.0), vec2(1.0));
#ifdef F_SHAKE
  if (uShake.w > 1.0001) {
    // Camera shake: rotate / move the picture around the centre, pushed in so no edge shows.
    float asp = uTexelY / uTexelX;
    vec2 q = (uv - 0.5) * vec2(asp, 1.0);
    float cs = cos(uShake.z), sn = sin(uShake.z);
    q = vec2(cs * q.x - sn * q.y, sn * q.x + cs * q.y) / uShake.w + vec2(uShake.x, -uShake.y);
    uv = clamp(0.5 + q / vec2(asp, 1.0), vec2(0.0), vec2(1.0));
  }
#endif
#ifdef F_LENS
  if (uLensA.z > 0.01 && (abs(uLensA.x) + abs(uLensA.y) > 1e-5 || abs(uLensA.z - 1.0) > 1e-5)) {
    // Lens geometry: barrel / mustache distortion (scaled so the corners stay filled) and focus breathing.
    float r2 = lensR2(uv);
    float k = (1.0 + uLensA.x * r2 + uLensA.y * r2 * r2) / max(1.0 + max(uLensA.x + uLensA.y, 0.0), 0.5);
    uv = clamp(0.5 + (uv - 0.5) * k / uLensA.z, vec2(0.0), vec2(1.0));
  }
#endif
  float wet = 0.0;
#ifdef F_RAIN
  if (uLensRain > 0.001) {
    // Drops on the glass: two layers of beads (big slow, small dense), each a tiny lens that
    // refracts the scene behind it upside-down; drops come and go slowly.
    vec2 off = vec2(0.0);
    float asp = uTexelY / uTexelX;
    for (int L = 0; L < 2; L++) {
      float sc = L == 0 ? 7.0 : 16.0;
      vec2 g = vec2(uv.x * asp, uv.y) * sc;
      g.y += uTime * (L == 0 ? 0.06 : 0.02);
      vec2 id = floor(g);
      vec2 f = fract(g) - 0.5;
      vec3 n = fract(sin(vec3(dot(id, vec2(127.1, 311.7)), dot(id, vec2(269.5, 183.3)), dot(id, vec2(419.2, 371.9)))) * 43758.5453);
      float life = fract(n.z * 3.7 + uTime * (0.02 + 0.03 * n.x));
      float on = step(1.0 - uLensRain * (L == 0 ? 0.85 : 0.45), n.z) * smoothstep(0.0, 0.08, life) * (1.0 - smoothstep(0.75, 1.0, life));
      vec2 q = f - (n.xy - 0.5) * 0.5;
      q.y *= 1.25;
      float r = (L == 0 ? 0.16 : 0.22) + 0.14 * n.y;
      float dd = length(q) / r;
      float m = (1.0 - smoothstep(0.85, 1.0, dd)) * on;
      off += q / r * m * (L == 0 ? 0.05 : 0.02) * sqrt(max(1.0 - dd * dd, 0.0));
      wet = max(wet, m);
    }
    uv = clamp(uv - off * vec2(1.0 / asp, 1.0) * 1.6, vec2(0.0), vec2(1.0));
  }
#endif
  float dep = 0.5;
#ifdef F_DEPTH
  if (uDepthOn > 0.5) {
    vec2 y0 = uv;
    dep = texture2D(uDepthTex, vec2(y0.x, 1.0 - y0.y)).r;
    if (dot(uParallax, uParallax) > 1e-6 || abs(uDepthP.w) > 0.001 || abs(uVertigo.x) > 0.001) {
      // Vertigo: magnification of a point at inverse depth w for a camera moved c while the zoom keeps
      // the subject (inverse depth ws) the same size: M = (1 - c·ws) / (1 - c·w). Cropped in so no edge shows.
      float vc = uVertigo.x;
      float vz = max(uVertZ, 1.0);
      // Inverse warp by fixed-point iteration: find the source point x whose own depth moves it
      // here. Using the depth at x (not here) keeps near subjects from ghosting into the background.
      // Inverse warp by fixed-point iteration on a smoothed depth (green channel): the warp stays
      // continuous, so edges stretch softly instead of ghosting or tearing.
      vec2 x = y0;
      for (int it = 0; it < 5; it++) {
        float dx = texture2D(uDepthTex, vec2(x.x, 1.0 - x.y)).g;
        vec2 z = y0 - uParallax * (dx - 0.5) * 0.035;                 // 2.5D parallax: near moves more
        x = clamp(0.5 + (z - 0.5) / (1.0 + uDepthP.w * 0.4 * (1.0 - dx)), vec2(0.0), vec2(1.0));  // dolly zoom
      }
      if (abs(vc) > 0.001) {
        // Two layers. The subject (at its own depth) stays rigid at the crop scale; if this pixel is
        // subject, take it. Otherwise solve where the background point comes from with the dolly-zoom
        // magnification, and if that lands behind the subject (revealed background), step outwards
        // until it's background again: the edge extends instead of the subject smearing.
        vec2 sp = uVertigo.zw;
        vec2 xs = clamp(sp + (x - sp) / vz, vec2(0.0), vec2(1.0));
        float fgS = smoothstep(uVertigo.y - 0.24, uVertigo.y - 0.16, 0.15 + 0.85 * texture2D(uDepthTex, vec2(xs.x, 1.0 - xs.y)).r);
        vec2 xb = xs;
        for (int it = 0; it < 4; it++) {
          float wv = 0.15 + 0.85 * texture2D(uDepthTex, vec2(xb.x, 1.0 - xb.y)).g;
          float m = (1.0 - vc * uVertigo.y) / (1.0 - vc * wv);
          xb = clamp(sp + (x - sp) / (m * vz), vec2(0.0), vec2(1.0));
        }
        vec2 outDir = (xb - sp) / max(length(xb - sp), 1e-4) * 0.012;
        for (int it = 0; it < 8; it++) {
          float fb = 0.15 + 0.85 * texture2D(uDepthTex, vec2(xb.x, 1.0 - xb.y)).r;
          if (abs(fb - uVertigo.y) < 0.2) xb = clamp(xb + outDir, vec2(0.0), vec2(1.0));
        }
        x = mix(xb, xs, fgS);
      }
      uv = x;
      dep = texture2D(uDepthTex, vec2(x.x, 1.0 - x.y)).r;
    }
  }
#endif
  if (uBypass > 0.5) {
    gl_FragColor = vec4(texture2D(uTexSampler, uv).rgb, 1.0);
    return;
  }

  vec3 wb = vec3(1.0 + uTemp * 0.2, 1.0 - uTint * 0.15, 1.0 - uTemp * 0.2);
  vec3 gain = wb / dot(wb, LW) * exp2(uExposure) * uFlicker * exp2(uPrinter);

  // Sample (with optional lens chromatic aberration)
  vec3 c;
  if (uCA > 0.001) {
    vec2 dir = (uv - 0.5) * uCA * 0.012;
    c = vec3(texture2D(uTexSampler, uv + dir).r,
             texture2D(uTexSampler, uv).g,
             texture2D(uTexSampler, uv - dir).b);
  } else {
    c = texture2D(uTexSampler, uv).rgb;
  }
  if (uInOn > 0.5) c = fromLog(c);
  vec3 lin = toLin(c);
#ifdef F_NIGHT
  if (uNight.x > 0.001) {
    // Day for night (the Hollywood trick): ~2.5 stops under, moonlight blue, the eye's night
    // desaturation, the sky darker than the land, far things sink into the dark, lamps stay warm.
    float n = uNight.x;
    float Y = dot(lin, LW);
    vec3 moon = mix(vec3(0.95, 1.0, 1.08), vec3(0.42, 0.72, 1.55), uNight.y);
    vec3 nl = mix(lin, vec3(Y), 0.55) * moon * exp2(-1.9);
    nl = nl * nl / (nl + 0.004) ;                                   // deeper shadows
    // The sky goes darker than the land (AI sky mask, or bright areas in the top of the frame).
    float sky = uNight.z > 0.5 ? smoothstep(0.35, 0.75, texture2D(uSkyMask, vec2(uv.x, 1.0 - uv.y)).r)
                               : smoothstep(0.35, 0.8, Y) * smoothstep(0.35, 0.7, uv.y);
    nl *= mix(1.0, 0.3, sky);
    nl = nl / (1.0 + nl * 3.0);                                     // no daylight-bright highlights at night
    if (uDepthOn > 0.5) nl *= mix(0.55, 1.0, smoothstep(0.1, 0.6, dep));
    lin = mix(lin, nl, n);
  }
#endif
  float skyS = 0.0;
#ifdef F_STORM
  if (uStorm.x + uStorm.y > 0.001) {
    // Storm: heavy, cold, low-contrast light and a dark sky; lightning floods the scene in
    // blue-white (brightest on the sky and what faces it) for a few frames.
    float Y = dot(lin, LW);
    skyS = uNight.z > 0.5 ? smoothstep(0.35, 0.75, texture2D(uSkyMask, vec2(uv.x, 1.0 - uv.y)).r)
                          : smoothstep(0.3, 0.75, Y) * smoothstep(0.35, 0.7, uv.y);
    vec3 st = mix(lin, vec3(Y), 0.4) * vec3(0.82, 0.92, 1.08) * 0.5;
    st *= mix(1.0, 0.45, skyS);
    lin = mix(lin, st, uStorm.x);
    vec3 fc = vec3(0.82, 0.9, 1.0) * uStorm.y;
    lin += lin * fc * 1.4 + fc * (0.02 + skyS * 0.3);
  }
#endif
#ifdef F_MATCH
  if (uMatchAmt > 0.001) {
    vec3 o = toOk(lin);
    lin = max(mix(lin, fromOk(o * uMatchMul + uMatchAdd), uMatchAmt), 0.0);
  }
#endif
  vec3 d = toDisp(lin * gain);



  // Mask weights (shape x luma qualifier), measured on the exposed, white-balanced image
  vec4 W = vec4(0.0);
#ifdef F_MASK
  if (uMaskN > 0.5) {
    vec4 R = vec4(0.0);
    vec4 R2 = vec4(0.0);
    if (uRasterOn > 0.5) {
      vec2 st = vec2(uv.x, 1.0 - uv.y);
      R = rasterFine(uv, st);
      R2 = texture2D(uMaskTex2, st);
      if (dot(uLiveSel2, uLiveSel2) > 0.0) R2 = mix(R2, texture2D(uLiveTex2, st), uLiveSel2);
    }
    W.x = maskW(uMA0, uMB0, uMC0, uMF0, R.x, uMPA0, uMPB0, uMPC0, R2.x, uv, d);
    if (uMaskN > 1.5) W.y = maskW(uMA1, uMB1, uMC1, uMF1, R.y, uMPA1, uMPB1, uMPC1, R2.y, uv, d);
    if (uMaskN > 2.5) W.z = maskW(uMA2, uMB2, uMC2, uMF2, R.z, uMPA2, uMPB2, uMPC2, R2.z, uv, d);
    if (uMaskN > 3.5) W.w = maskW(uMA3, uMB3, uMC3, uMF3, R.w, uMPA3, uMPB3, uMPC3, R2.w, uv, d);
  }
#endif

  // Masked lens blur (blended in linear light, like a real defocus)
  float bw = 0.0;
#ifdef F_BLUR
  if (uBlurOn > 0.5) {
    bw = clamp(dot(W, uMBlur), 0.0, 1.0);
    if (uDepthOn > 0.5 && uDepthP.y > 0.001) {
      float fz = uDepthP.z;
      if (uDiopter.w >= 0.0) {
        // Split diopter: the half-lens focuses closer; a soft seam where the glass edge sits.
        float side = dot(vec2((uv.x - uDiopter.x) * uTexelY / uTexelX, uv.y - uDiopter.y), vec2(cos(uDiopter.z), sin(uDiopter.z)));
        fz = mix(uDepthP.z, uDiopter.w, smoothstep(-0.03, 0.03, side));
        bw = max(bw, (1.0 - smoothstep(0.0, 0.025, abs(side))) * 0.35 * uDepthP.y);
      }
      bw = max(bw, smoothstep(0.04, 0.3, abs(dep - fz)) * uDepthP.y);
    }
    if (uLensA.w > 0.001) bw = max(bw, smoothstep(0.3, 1.0, lensR2(uv)) * uLensA.w);   // soft lens edges
    if (uTilt.x > 0.001) bw = max(bw, smoothstep(uTilt.z, uTilt.z + 0.28, abs((1.0 - uv.y) - uTilt.y)) * uTilt.x);   // tilt-shift band
    if (bw > 0.001) {
      vec4 b4 = texture2D(uBlur, uv);
      vec3 bl = b4.rgb;
      if (uHdr < 0.5) bl = pow(max(bl, 0.0), vec3(2.2));  // SDR blur is stored gamma-encoded (8-bit)
      if (uBlurPm > 0.5) bl = bl / max(b4.a, 0.03);         // background-only (premultiplied) blur
      d = toDisp(mix(lin, bl, bw) * gain);
    }
  }
#endif

  // Sharpening (unsharp mask), global + masked
  float sharpAmt = (uSharpen + dot(W, uMSharp)) * (1.0 - bw);
  if (sharpAmt > 0.001) {
    vec3 n4 = toDisp(samp(uv + vec2(uTexelX, 0.0)), gain)
            + toDisp(samp(uv - vec2(uTexelX, 0.0)), gain)
            + toDisp(samp(uv + vec2(0.0, uTexelY)), gain)
            + toDisp(samp(uv - vec2(0.0, uTexelY)), gain);
    d += (d - n4 * 0.25) * sharpAmt * 1.4;
  }

  // Clarity: local (mid-frequency) contrast. Local mean of luma from two rings of taps
  // (≈0.5 % and 1.1 % of the frame height), detail = luma − mean, boosted in the midtones only
  // and applied as a luma ratio so colour stays put. Brings texture back without halos.
#ifdef F_CLARITY
  if (abs(uClarity) > 0.001) {
    float axc = uTexelX / uTexelY;
    float mean = 0.0;
    for (int i = 0; i < 8; i++) {
      float a = float(i) * 0.785398 + 0.2;
      vec2 o1 = vec2(cos(a) * axc, sin(a)) * 0.0048;
      vec2 o2 = vec2(cos(a + 0.3927) * axc, sin(a + 0.3927)) * 0.011;
      mean += luma(toDisp(samp(uv + o1), gain)) * 0.55 + luma(toDisp(samp(uv + o2), gain)) * 0.45;
    }
    mean *= 0.125;
    float l0 = luma(d);
    float mid = smoothstep(0.015, 0.22, l0) * (1.0 - smoothstep(0.78, 0.99, l0));
    float nl = max(l0 + (l0 - mean) * uClarity * 1.1 * mid * (1.0 - bw), 0.0);
    d *= nl / max(l0, 1e-4);
  }
#endif

  // Highlight glow sampling for bloom, halation and mist
  vec3 glow = vec3(0.0);
  vec3 avg = d;
#ifdef F_GLOW
  if (uHalation + uBloom + uMist > 0.001) {
    float ax = uTexelX / uTexelY;
    avg = vec3(0.0);
    for (int i = 0; i < 8; i++) {
      float a = float(i) * 0.785398;
      vec2 d1 = vec2(cos(a) * ax, sin(a));
      vec2 d2 = vec2(cos(a + 0.3927) * ax, sin(a + 0.3927));
      float b1; float b2;
      // HDR highlights are many times SDR white: compressed first, or everything bright blooms.
      vec3 s1 = hdrIn(toDisp(samp(uv + d1 * 0.009), gain), b1);
      vec3 s2 = hdrIn(toDisp(samp(uv + d2 * 0.024), gain), b2);
      avg += s1 + s2;
      // Light sources and bright skies/skin glow; mid-greys don't.
      float l1 = luma(s1); float l2 = luma(s2);
      glow += s1 * smoothstep(0.22, 0.9, l1) * l1 * 0.55
            + s2 * smoothstep(0.22, 0.9, l2) * l2 * 0.45;
    }
    avg /= 16.0;
    glow /= 8.0;
  }
#endif

  // Anamorphic lens streaks: every very bright point (sun, lamps, speculars) smears into a thin
  // horizontal line, the way an anamorphic lens's cylindrical elements spread light sideways.
  // 28 taps each way, denser near the pixel; rows alternate ±1 texel for a soft line edge.
  // Anamorphic streaks: rendered beforehand at quarter size (bright points smeared sideways in
  // three passes, see renderStreak), so every light, however small, throws its line.
  float streak = 0.0;
#ifdef F_STREAK
  if (uStreakAmt > 0.001) {
    float b0;
    float self = smoothstep(0.85, 1.0, luma(hdrIn(d, b0)));
    vec2 sg = texture2D(uStreak, uv).rg;
    sg *= sg;   // decode sqrt
    streak = max(sg.r - sg.g * 7.5, 0.0) * uAnaGain * (1.0 - self * 0.85);
  }
#endif

  // Skin: edge-aware smoothing of blemishes / texture and evening of blotchy tone, only on skin colours.
#ifdef F_SKIN
  if (uSkin.x + uSkin.y + dot(abs(uSkinA), vec4(1.0)) > 0.001) {
    float Y = luma(d);
    float cb = (d.b - Y) * 0.564; float cr = (d.r - Y) * 0.713;
    float skin = smoothstep(0.012, 0.04, cr) * (1.0 - smoothstep(0.13, 0.2, cr))
               * smoothstep(-0.17, -0.08, cb) * (1.0 - smoothstep(-0.01, 0.03, cb)) * smoothstep(0.06, 0.2, Y);
    if (uSkinK.z > 0.0) {
      // Around the tapped tone, read from the footage before the grade: hue within a few degrees, saturation loosely.
      vec3 k = toDisp(samp(uv), vec3(1.0));
      float ky = luma(k);
      vec2 kc = vec2((k.b - ky) * 0.564, (k.r - ky) * 0.713);
      float km = length(kc); float sm0 = length(uSkinK.xy);
      float ca = dot(kc, uSkinK.xy) / max(km * sm0, 1e-6);
      float da = acos(clamp(ca, -1.0, 1.0)) / (0.6 * uSkinK.z);
      float dm = abs(log2(max(km, 1e-4) / max(sm0, 1e-4))) / (2.4 * uSkinK.z);
      skin = (1.0 - smoothstep(0.55, 1.0, da)) * (1.0 - smoothstep(0.55, 1.0, dm)) * smoothstep(0.03, 0.12, ky);
    }
    if (uSkinK.w > 0.5) skin *= smoothstep(0.25, 0.7, texture2D(uSkinPpl, vec2(uv.x, 1.0 - uv.y)).r);
    if (skin > 0.01) {
      if (uSkin.x > 0.001) {
        vec3 c0 = toDisp(samp(uv), gain);
        vec3 sm = c0; float ws = 1.0;
        for (int i = 0; i < 12; i++) {
          float a = float(i) * 0.5236;
          vec2 o = vec2(cos(a) * uTexelX / uTexelY, sin(a)) * (i < 6 ? 0.0028 : 0.0055);
          vec3 t = toDisp(samp(uv + o), gain);
          float dl = luma(t) - luma(c0);
          float wt = exp(-dl * dl / 0.0035);
          sm += t * wt; ws += wt;
        }
        sm /= ws;
        d -= (c0 - sm) * skin * uSkin.x * 0.9;
      }
      if (uSkin.y > 0.001) {
        Y = luma(d); cb = (d.b - Y) * 0.564; cr = (d.r - Y) * 0.713;
        vec2 ch = vec2(cb, cr); float mag = length(ch);
        vec2 dir = mag > 1e-5 ? ch / mag : vec2(0.0);
        vec2 tgt = normalize(vec2(-0.55, 0.83));     // the skin-tone line
        dir = normalize(mix(dir, tgt, uSkin.y * skin * 0.7) + 1e-6);
        ch = dir * mag;
        float rr = Y + ch.y / 0.713; float bb = Y + ch.x / 0.564;
        d = vec3(rr, (Y - 0.2126 * rr - 0.0722 * bb) / 0.7152, bb);
      }
      if (dot(abs(uSkinA), vec4(1.0)) > 0.001) {
        // Correction on the vectorscope: turn toward the skin line, turn by hand, more or less colour, then light.
        Y = luma(d); vec2 ch = vec2((d.b - Y) * 0.564, (d.r - Y) * 0.713);
        float mag = length(ch);
        if (mag > 1e-5) {
          vec2 dir = ch / mag; vec2 tgt = normalize(vec2(-0.55, 0.83));
          dir = normalize(mix(dir, tgt, uSkinA.x * skin * 0.95) + 1e-6);
          float a = uSkinA.y * 0.45 * skin; float ca = cos(a); float sa = sin(a);
          dir = vec2(dir.x * ca - dir.y * sa, dir.x * sa + dir.y * ca);
          ch = dir * mag * (1.0 + uSkinA.z * (uSkinA.z > 0.0 ? 0.8 : 1.0) * skin);
        }
        float yk = exp2(uSkinA.w * 0.45 * skin);
        float rr = Y + ch.y / 0.713; float bb = Y + ch.x / 0.564;
        d = vec3(rr, (Y - 0.2126 * rr - 0.0722 * bb) / 0.7152, bb) * yk;
      }
    }
  }
#endif

  // Scene: new sky, depth fog, weather (the grade below sits on top)
#ifdef F_SKY
  if (uSkyOn > 0.5) {
    float mr = texture2D(uSkyMask, vec2(uv.x, 1.0 - uv.y)).r;
    // Crisp edge, and the old sky's bright rim around trees / hair near the mask edge becomes sky too.
    float m = max(smoothstep(0.35, 0.75, mr), smoothstep(0.08, 0.45, mr) * smoothstep(0.5, 0.8, luma(clamp(d, 0.0, 1.0))));
    m *= uSkyP.x;
    vec3 sky = skyGen(uv, uTime, uSkyOn);
    // The scene under the new sky takes a little of its light.
    d *= mix(vec3(1.0), skyTint(uSkyOn), (1.0 - m) * uSkyP.y);
    d = mix(d, sky, m);
  }
#endif
  // AI relight: normals from the (smoothed) depth, a virtual key light and a rim light on near subjects.
#ifdef F_RELIGHT
  if (uDepthOn > 0.5 && uRelight.x + uRelight.w > 0.001) {
    vec2 st = vec2(uv.x, 1.0 - uv.y);
    float e = 2.0 / 256.0;
    float dl = texture2D(uDepthTex, st - vec2(e, 0.0)).g, dr = texture2D(uDepthTex, st + vec2(e, 0.0)).g;
    float du = texture2D(uDepthTex, st - vec2(0.0, e)).g, dd = texture2D(uDepthTex, st + vec2(0.0, e)).g;
    vec3 n = normalize(vec3((dl - dr) * 22.0, (dd - du) * 22.0, 1.0));
    vec3 L = normalize(vec3(cos(uRelight.y), sin(uRelight.y), 0.2 + uRelight.z * 1.6));
    float lam = max(dot(n, L), 0.0);
    float subj = smoothstep(0.35, 0.75, dep);
    vec3 col = uRelightWarm > 0.0 ? mix(vec3(1.0), vec3(1.0, 0.8, 0.58), uRelightWarm) : mix(vec3(1.0), vec3(0.72, 0.86, 1.15), -uRelightWarm);
    // Key: shape (brighter facing the light, darker away) plus a soft fill that lifts the lit side's shadows.
    d *= 1.0 + uRelight.x * subj * (col * lam * 1.1 - 0.45);
    d += uRelight.x * subj * col * lam * 0.12;
    // Rim: a thin edge of light on the subject's outline, on the side the light comes from.
    float edgeS = smoothstep(0.6, 0.85, dep);
    float rim = pow(clamp(1.0 - n.z, 0.0, 1.0), 1.5) * max(dot(normalize(n.xy + vec2(1e-5)), normalize(L.xy + vec2(1e-5))), 0.0);
    d += uRelight.w * edgeS * rim * col * 0.7;
  }
#endif
#ifdef F_FOG
  if (uDepthOn > 0.5 && uDepthP.x > 0.001) {
    float far = pow(1.0 - dep, 1.5);
    vec3 fogC = vec3(0.74, 0.77, 0.8);
    d = mix(d, fogC, far * uDepthP.x * 0.85);
  }
#endif
#ifdef F_ATMO
  if (dot(uAtmo, vec4(1.0)) + uAtmo2.x + uAtmo2.y > 0.001) d = atmosphere(d, uv, uTime);
#endif

  // HDR zones: each works on its own range of light (stops from mid grey), blending smoothly into the next.
#ifdef F_ZONE
  if (uZoneOn > 0.5) {
    float s = clamp(2.2 * log2(max(luma(d), 1e-3)) + 2.474, -12.0, 8.0);
    vec3 z = uZ0.xyz;
    z = mix(z, uZ1.xyz, smoothstep(uZ0.w, uZ1.w, s));
    z = mix(z, uZ2.xyz, smoothstep(uZ1.w, uZ2.w, s));
    z = mix(z, uZ3.xyz, smoothstep(uZ2.w, uZ3.w, s));
    z = mix(z, uZ4.xyz, smoothstep(uZ3.w, uZ4.w, s));
    d = max(d, 0.0) * exp2(z.x / 2.2);
    float zl = luma(d);
    d = mix(vec3(zl), d, max(1.0 + z.y, 0.0));
    vec3 wm = vec3(1.0 + 0.16 * z.z, 1.0, 1.0 - 0.2 * z.z);
    d *= wm; d *= zl / max(luma(d), 1e-4);
  }
#endif

  // Tone
  float l = luma(d);
  float shM = 1.0 - smoothstep(0.0, 0.55, l);
  float hiM = smoothstep(0.45, 1.0, l);
  d *= 1.0 + uShadows * 0.9 * shM * shM;
  d *= 1.0 + uHighlights * 0.4 * hiM;
  d *= 1.0 + uWhites * 0.25 * smoothstep(0.55, 1.0, l);
  d += uBlacks * 0.06 * (1.0 - smoothstep(0.0, 0.35, l));
  d = (d - 0.42) * (1.0 + uContrast) + 0.42;

  // Primaries: offset, then lift / gain, then gamma (per channel + master)
#ifdef F_PRIM
  if (uPrimOn > 0.5) {
    d += (uOffsetW.rgb + uOffsetW.a) * 0.25;
    vec3 lf = (uLift.rgb + uLift.a) * 0.25;
    vec3 gn = max(1.0 + (uGainW.rgb + uGainW.a) * 0.6, 0.0);
    d = (d + lf * (1.0 - clamp(d, 0.0, 1.0))) * gn;
    vec3 gm = max(1.0 + (uGammaW.rgb + uGammaW.a) * 0.6, 0.05);
    d = sign(d) * pow(abs(d), 1.0 / gm);
  }
#endif

  // Color wheels (shadows / midtones / highlights)
  l = clamp(luma(d), 0.0, 1.0);
  float sw = 1.0 - smoothstep(0.0, 0.5, l);
  float hw = smoothstep(0.5, 1.0, l);
  float mw = max(1.0 - sw - hw, 0.0);
  d += wheelTint(uShHue) * uShAmt * 0.22 * sw
     + wheelTint(uMidHue) * uMidAmt * 0.18 * mw
     + wheelTint(uHiHue) * uHiAmt * 0.18 * hw;

  // Saturation and vibrance
  l = luma(d);
  float chroma = max(d.r, max(d.g, d.b)) - min(d.r, min(d.g, d.b));
  float satF = (1.0 + uSat) * (1.0 + uVibrance * (1.0 - clamp(chroma * 2.0, 0.0, 1.0)));
  d = mix(vec3(l), d, max(satF, 0.0));
#ifdef F_LUMSAT
  if (uLumSatOn > 0.5) {
    float q = clamp(luma(d), 0.0, 1.0) * 4.0;
    float s0 = q < 1.0 ? mix(uLumSat.x, uLumSat.y, q) : (q < 2.0 ? mix(uLumSat.y, uLumSat.z, q - 1.0)
             : (q < 3.0 ? mix(uLumSat.z, uLumSat.w, q - 2.0) : mix(uLumSat.w, uLumSat4, q - 3.0)));
    float ll = luma(d);
    d = mix(vec3(ll), d, max(1.0 + s0, 0.0));
  }
#endif

#ifdef F_HSL
  if (uHslOn > 0.5) d = hslMix(d);
#endif
#ifdef F_CURVE
  if (uCurveOn > 0.5) { float bc; d = curves(hdrIn(max(d, 0.0), bc)) * bc; }
#endif

  // Local adjustments (secondaries), before the look so the look sits on top
#ifdef F_MASK
  if (uMaskN > 0.5) {
    d = applyMask(d, W.x, uMD0, uME0);
    d = applyMask(d, W.y, uMD1, uME1);
    d = applyMask(d, W.z, uMD2, uME2);
    d = applyMask(d, W.w, uMD3, uME3);
  }
#endif

  // Cinematic look and custom LUT
#ifdef F_LOOK
  if (uLookAmt + uLutAmt > 0.001) {
    float back;
    vec3 e = hdrIn(max(d, 0.0), back);
    if (uLookAmt > 0.001) e = mix(e, applyLook(e, uLook), uLookAmt);
    if (uLutAmt > 0.001) e = mix(e, lut3d(e), uLutAmt);
    d = e * back;
  }
#endif
#ifdef F_LM
  if (uLmAmt > 0.001) {
    vec3 ll = pow(max(d, 0.0), vec3(2.2));
    vec3 o = toOk(ll);
    d = mix(d, pow(max(fromOk(o * uLmMul + uLmAdd), 0.0), vec3(1.0 / 2.2)), uLmAmt);
  }
#endif

  // Bloom, film halation (red-orange edge glow) and Pro-Mist diffusion
  // Bloom: screen-blended so it lifts toward white without clipping hard.
  vec3 bl = glow * uBloom * 2.6;
  d = d + bl * (1.0 - clamp(d, 0.0, 1.0) * 0.6);
  // Halation: warm red-orange glow that bleeds most where bright meets dark (film's edge glow).
  float edge = max(luma(glow) - luma(d) * 0.25, 0.0);
  d += vec3(1.0, 0.36, 0.14) * edge * uHalation * 4.0;
  d += uMist * (glow * 0.9 + max(avg - d, 0.0) * 0.18);
  d = mix(d, d * 0.94 + 0.03, uMist * 0.5); // softer contrast, lifted blacks
  vec3 tint = uAnaTint < 0.5 ? mix(vec3(0.22, 0.52, 1.0), vec3(0.9, 0.93, 1.0), uAnaTint * 2.0)
                             : mix(vec3(0.9, 0.93, 1.0), vec3(1.0, 0.58, 0.22), uAnaTint * 2.0 - 1.0);
#ifdef F_STREAK
  if (uStreakAmt > 0.001) {
    vec3 s = tint * streak * uStreakAmt;
    d = d + s * (1.0 - clamp(d, 0.0, 1.0) * 0.5);
  }
#endif
#ifdef F_RAYS
  if (uRays.x > 0.001) {
    vec3 r = texture2D(uRaysTex, uv).rgb;
    r *= r;
    vec3 rt = mix(vec3(0.8, 0.9, 1.0), vec3(1.0, 0.8, 0.52), uRays.y);
    d = 1.0 - (1.0 - clamp(d, 0.0, 1.0)) * (1.0 - clamp(r * rt * uRays.x, 0.0, 1.0));   // screen: light in haze
  }
#endif
#ifdef F_STORM
  if (uStorm.z > 0.01) {
    // The bolt: a jagged channel from the top of the frame, with a hot core and a wide glow.
    float asp = uTexelY / uTexelX;
    float yy = 1.0 - uv.y;                                   // 0 at the top
    float path = uStorm.w;
    float amp = 0.09;
    for (int i = 0; i < 5; i++) {
      // Piecewise-linear noise: straight segments with sharp kinks, like a real channel.
      float fq = 4.0 * pow(2.1, float(i));
      float y = yy * fq + uStormSeed * (1.3 + float(i));
      float a0 = fract(sin(floor(y) * 91.7 + float(i) * 13.1) * 43758.5);
      float a1 = fract(sin((floor(y) + 1.0) * 91.7 + float(i) * 13.1) * 43758.5);
      path += (mix(a0, a1, fract(y)) - 0.5) * amp;
      amp *= 0.5;
    }
    float bottom = 0.35 + 0.3 * fract(uStormSeed * 0.37);
    float reach = 1.0 - smoothstep(bottom - 0.05, bottom, yy);
    float dx = abs(uv.x - path) * asp;
    float bolt = (exp(-dx * 260.0) + exp(-dx * 22.0) * 0.3) * reach * uStorm.z;
    d += vec3(0.85, 0.9, 1.0) * bolt * 1.6 * smoothstep(0.15, 0.6, skyS);   // behind everything but the sky
  }
#endif
#ifdef F_HAZE
  if (uHaze.x + uHaze.y > 0.001) {
    // Blade Runner haze: coloured light bleeding wide through smoky air (neon glow), and the
    // air itself lit by it (lifted, tinted shadows), thicker with distance.
    float ax = uTexelX / uTexelY;
    vec3 wide = vec3(0.0);
    vec3 neonG = vec3(0.0);
    for (int i = 0; i < 12; i++) {
      float a = float(i) * 0.5236;
      vec2 o1 = vec2(cos(a) * ax, sin(a)) * 0.045;
      vec2 o2 = vec2(cos(a + 0.26) * ax, sin(a + 0.26)) * 0.11;
      float b1; float b2;
      vec3 s1 = hdrIn(toDisp(samp(uv + o1), gain), b1);
      vec3 s2 = hdrIn(toDisp(samp(uv + o2), gain), b2);
      wide += s1 + s2;
      float c1 = max(s1.r, max(s1.g, s1.b)) - min(s1.r, min(s1.g, s1.b));
      float c2 = max(s2.r, max(s2.g, s2.b)) - min(s2.r, min(s2.g, s2.b));
      neonG += s1 * smoothstep(0.3, 0.85, luma(s1)) * (0.1 + c1 * 2.0) + s2 * smoothstep(0.3, 0.85, luma(s2)) * (0.1 + c2 * 2.0) * 0.7;
    }
    wide /= 24.0;
    neonG /= 12.0;
    vec3 hz = uHaze.z < 0.5 ? mix(vec3(0.35, 0.62, 0.7), vec3(0.9, 0.62, 0.35), uHaze.z * 2.0)
                            : mix(vec3(0.9, 0.62, 0.35), vec3(0.75, 0.35, 0.85), uHaze.z * 2.0 - 1.0);
    float far = uDepthOn > 0.5 ? 1.0 - smoothstep(0.15, 0.85, dep) : 0.6;
    d += neonG * uHaze.y;
    float h = uHaze.x * (0.45 + 0.55 * far);
    d = mix(d, d * 0.8 + wide * 0.22 + hz * 0.06, h);
  }
#endif
#ifdef F_FLARE
  if (uAna > 0.001) {
    // Placed anamorphic flare: a thin horizontal streak through the light (sharp core line and a
    // softer wide one), a hot core, a warm halo and three ghosts on the line through the centre —
    // what a cylindrical anamorphic element does to a strong light. In frame pixels, so it's the
    // same shape at any resolution and aspect.
    float hPx = 1.0 / uTexelY;
    vec2 px = vec2((uv.x - uFlarePos.x) / uTexelX, (uv.y - uFlarePos.y) / uTexelY) / hPx; // in frame heights
    float wFr = uTexelY / uTexelX;                                                          // width in heights
    float ax = abs(px.x) / wFr;
    // Line thickness scales with the frame (2.2 / 9 px at 1080p), so preview and 4K export match.
    vec3 add = vec3(0.0);
    vec2 c = vec2(0.5);
    float rr = length(px);
    if (uFlareType < 0.5) {
      float line = exp(-pow(px.y * 1080.0 / 2.2, 2.0)) * exp(-ax / 0.33);
      float wide = exp(-pow(px.y * 1080.0 / 9.0, 2.0)) * exp(-ax / 0.17) * 0.5;
      float core = exp(-dot(px, px) / (2.0 * 0.02 * 0.02));
      float halo = exp(-dot(px, px) / (2.0 * 0.11 * 0.11)) * 0.35;
      add = tint * (line * 2.0 + wide * 1.2) + vec3(1.0, 0.95, 0.85) * core + vec3(1.0, 0.6, 0.25) * halo * 1.4;
      // Ghosts mirror the light through the frame centre.
      for (int g = 0; g < 3; g++) {
        float k = g == 0 ? 0.62 : (g == 1 ? 0.8 : 1.15);
        float sz = g == 0 ? 0.028 : (g == 1 ? 0.013 : 0.046);
        vec3 col = g == 0 ? vec3(0.4, 0.7, 1.0) : (g == 1 ? vec3(1.0, 0.6, 0.3) : vec3(0.3, 0.5, 1.0));
        vec2 gp = c + (c - uFlarePos) * k;
        vec2 dg = vec2((uv.x - gp.x) * wFr, uv.y - gp.y);
        add += col * exp(-dot(dg, dg) / (2.0 * sz * sz)) * 0.18;
      }
    } else if (uFlareType < 1.5) {
      // 80s star: 6 sharp spikes from a hot core, a faint rainbow ring.
      float ang = atan(px.y, px.x);
      float spikes = pow(abs(cos(ang * 3.0)), 60.0) * exp(-rr / 0.25) + pow(abs(cos(ang * 3.0 + 0.5236)), 200.0) * exp(-rr / 0.12) * 0.5;
      float core = exp(-rr * rr / (2.0 * 0.025 * 0.025)) + exp(-rr / 0.08) * 0.3;
      float ring = exp(-pow((rr - 0.16) / 0.012, 2.0)) * 0.25;
      vec3 rb = 0.5 + 0.5 * cos(6.2831 * (rr * 6.0 + vec3(0.0, 0.33, 0.67)));
      add = vec3(1.0, 0.96, 0.9) * (spikes * 1.4 + core) + rb * ring;
    } else if (uFlareType < 2.5) {
      // Sun ring: a big soft halo ring around the sun and a wide glow (shooting into the sun).
      float glow = exp(-rr / 0.22) * 0.6 + exp(-rr * rr / (2.0 * 0.03 * 0.03));
      float ring = exp(-pow((rr - 0.32) / 0.04, 2.0)) * 0.22;
      vec3 rb = 0.5 + 0.5 * cos(6.2831 * ((rr - 0.32) * 12.0 + vec3(0.0, 0.33, 0.67)));
      add = vec3(1.0, 0.85, 0.6) * glow + mix(vec3(1.0, 0.9, 0.7), rb, 0.6) * ring;
    } else if (uFlareType < 3.5) {
      // Ghost chain: coloured polygon ghosts strung along the line through the centre.
      add = vec3(1.0, 0.9, 0.75) * (exp(-rr * rr / (2.0 * 0.03 * 0.03)) + exp(-rr / 0.1) * 0.25);
      for (int g = 0; g < 6; g++) {
        float fg = float(g);
        float k = -0.35 + fg * 0.42;
        float sz = 0.018 + 0.035 * fract(fg * 0.618 + 0.2);
        vec3 col = 0.55 + 0.45 * cos(6.2831 * (fg * 0.17 + vec3(0.0, 0.33, 0.67)));
        vec2 gp = c + (c - uFlarePos) * k;
        vec2 dg = vec2((uv.x - gp.x) * wFr, uv.y - gp.y);
        float hexd = max(abs(dg.x) * 0.866 + abs(dg.y) * 0.5, abs(dg.y));
        add += col * (1.0 - smoothstep(sz * 0.8, sz, hexd)) * 0.28;
      }
    } else if (uFlareType < 4.5) {
      // Blue streak (sci-fi blockbuster): a very long, very thin blue line edge to edge.
      float line = exp(-pow(px.y * 1080.0 / 1.6, 2.0)) * exp(-ax / 0.9);
      float wide = exp(-pow(px.y * 1080.0 / 14.0, 2.0)) * exp(-ax / 0.4) * 0.35;
      float core = exp(-rr * rr / (2.0 * 0.018 * 0.018));
      add = vec3(0.25, 0.55, 1.0) * (line * 2.5 + wide) + vec3(0.85, 0.92, 1.0) * core;
    } else {
      // Vintage warm: amber veil and soft round ghosts, low contrast glow (old uncoated glass).
      add = vec3(1.0, 0.7, 0.35) * (exp(-rr / 0.3) * 0.45 + exp(-rr * rr / (2.0 * 0.04 * 0.04)));
      for (int g = 0; g < 3; g++) {
        float k = 0.5 + float(g) * 0.4;
        vec2 gp = c + (c - uFlarePos) * k;
        vec2 dg = vec2((uv.x - gp.x) * wFr, uv.y - gp.y);
        add += vec3(1.0, 0.6, 0.3) * exp(-dot(dg, dg) / (2.0 * 0.06 * 0.06)) * 0.12;
      }
      add += vec3(1.0, 0.75, 0.45) * 0.05;   // veiling glare
    }
    add *= uAna * 1.25;
    d = 1.0 - (1.0 - clamp(d, 0.0, 1.0)) * (1.0 - clamp(add, 0.0, 1.0)) + max(d - 1.0, 0.0);
  }
#endif

#ifdef F_VFX
  d = vfxElem(d, uVfxA, uVfxAmt.x, uv);
  d = vfxElem(d, uVfxB, uVfxAmt.y, uv);
#endif

  // Matte fade
  d = d * (1.0 - uFade * 0.12) + uFade * 0.07;

  // Vignette
  float vig = 1.0 - smoothstep(0.2, 0.8, length(uv - 0.5) * 1.15);
  d *= mix(1.0, vig, uVignette);

  // Organic film grain (luminance weighted, animated per frame)
  vec2 px = uv / vec2(uTexelX, uTexelY);
#ifdef F_GRAIN
  if (uGrain > 0.001) {
    float gscale = max(min(1.0 / uTexelX, 1.0 / uTexelY) / 1080.0, 0.5); // same grain look at 1080p, 4K, 8K
    vec2 gp = px / (max(uGrainSize, 0.5) * gscale);
    float gn = vnoise(gp + uSeed * 17.0) + vnoise(gp * 1.93 + uSeed * 31.0 + 7.3) - 1.0;
    float gl = clamp(luma(d), 0.0, 1.0);
    d += gn * uGrain * 0.16 * (0.25 + 3.0 * gl * (1.0 - gl));
  }
#endif

#ifdef F_POV
  if (uPov.x > 0.5 && uPov.y > 0.001) {
    float asp = uTexelY / uTexelX;
    float fr = floor(uTime * 24.0);
    float nz = fract(sin(dot(floor(vTexCoords / vec2(uTexelX, uTexelY)), vec2(12.9898, 78.233)) + fr * 0.618) * 43758.5453) - 0.5;
    vec3 pv = d;
    float Y = luma(clamp(d, 0.0, 1.0));
    if (uPov.x < 1.5) {
      // Night vision: amplified light on a green phosphor, sparkling noise, round eyepiece.
      float a = Y * 1.8; a = a / (1.0 + a * 0.6);
      pv = vec3(0.1, 1.0, 0.25) * a + nz * 0.12 * vec3(0.3, 1.0, 0.4);
      float r = length((vTexCoords - 0.5) * vec2(asp, 1.0));
      pv *= smoothstep(0.56, 0.48, r) * (1.0 - 0.25 * r);
    } else if (uPov.x < 2.5) {
      // Thermal: heat from brightness, skin and nearness, on an iron palette.
      float cb = (d.b - Y) * 0.564; float cr = (d.r - Y) * 0.713;
      float skin = smoothstep(0.012, 0.04, cr) * (1.0 - smoothstep(0.13, 0.2, cr)) * (1.0 - smoothstep(-0.02, 0.06, cb));
      float coldSky = smoothstep(0.4, 0.75, uv.y) * smoothstep(0.35, 0.8, Y) * (1.0 - skin);
      float hT = clamp(Y * 0.4 + skin * 0.45 + (uDepthOn > 0.5 ? smoothstep(0.55, 0.9, dep) * 0.45 : 0.1) - coldSky * 0.5 + nz * 0.03, 0.0, 1.0);
      vec3 c0 = vec3(0.02, 0.0, 0.08), c1 = vec3(0.35, 0.0, 0.55), c2 = vec3(0.85, 0.1, 0.25), c3 = vec3(1.0, 0.6, 0.0), c4 = vec3(1.0, 1.0, 0.85);
      pv = hT < 0.25 ? mix(c0, c1, hT * 4.0) : hT < 0.5 ? mix(c1, c2, hT * 4.0 - 1.0) : hT < 0.75 ? mix(c2, c3, hT * 4.0 - 2.0) : mix(c3, c4, hT * 4.0 - 3.0);
    } else if (uPov.x < 3.5) {
      // CCTV: low-res, grey, harsh, noisy, scan lines.
      vec2 blk = vec2((1.0 / 360.0) / asp, 1.0 / 360.0);   // a 360p camera
      vec2 qv = (floor(uv / blk) + 0.5) * blk;
      float g = luma(clamp(toDisp(samp(qv), gain), 0.0, 1.0));
      g = clamp((g - 0.5) * 1.35 + 0.5, 0.0, 1.0);
      pv = vec3(g) * vec3(0.92, 1.0, 0.95) + nz * 0.1;
      pv *= 0.85 + 0.15 * step(0.5, fract(vTexCoords.y / uTexelY / 3.0));
    } else if (uPov.x < 4.5) {
      // VHS: colour smeared sideways, a rolling tracking band, washed warm colour, soft.
      float band = fract(uTime * 0.07);
      float inB = 1.0 - smoothstep(0.0, 0.04, abs((1.0 - vTexCoords.y) - band));
      vec2 j = vec2((nz * 0.01 + sin(vTexCoords.y * 300.0 + uTime * 20.0) * 0.0015) * (0.3 + inB * 3.0), 0.0);
      vec3 cl = toDisp(samp(uv + j + vec2(0.005, 0.0)), gain);
      vec3 cr2 = toDisp(samp(uv + j - vec2(0.005, 0.0)), gain);
      vec3 cm = toDisp(samp(uv + j), gain);
      pv = vec3(cl.r, cm.g, cr2.b);
      float yy = luma(clamp(pv, 0.0, 1.0));
      pv = mix(vec3(yy), pv, 0.7) * vec3(1.04, 1.0, 0.92) * 0.95 + 0.04;
      pv += inB * (nz + 0.5) * 0.2;
      pv += nz * 0.05;
    } else {
      // Flashback / dream: soft glowing memory, faded warm colour, edges dissolving to light.
      vec3 sft = vec3(0.0);
      for (int i = 0; i < 8; i++) {
        float a = float(i) * 0.785398;
        sft += toDisp(samp(uv + vec2(cos(a) / asp, sin(a)) * 0.012), gain);
      }
      sft /= 8.0;
      pv = mix(d, sft, 0.55) + max(sft - 0.5, 0.0) * 0.6;
      float yy = luma(clamp(pv, 0.0, 1.0));
      pv = mix(vec3(yy) * vec3(1.08, 1.0, 0.85), pv, 0.45) * 0.92 + 0.06;
      float r = length((vTexCoords - 0.5) * vec2(asp, 1.0));
      pv = mix(pv, vec3(1.0, 0.96, 0.9) * (0.6 + 0.4 * yy), smoothstep(0.35, 0.8, r) * 0.6);
    }
    d = mix(d, pv, clamp(uPov.y, 0.0, 1.0));
  }
#endif

#ifdef F_FILM
  if (uFilm.y > 0.001 || uFilm.z > 0.001 || uFilm.x > 0.5) {
    float asp = uTexelY / uTexelX;
    vec2 fc = vTexCoords;
    float fr = floor(uTime * 24.0);
    if (uFilm.y > 0.001) {
      // Dust: specks that live one frame (mostly dark dirt, some white holes).
      for (int L = 0; L < 2; L++) {
        float sc = L == 0 ? 28.0 : 70.0;
        vec2 g = fc * vec2(asp, 1.0) * sc;
        vec2 id = floor(g);
        vec3 hh = fract(sin(vec3(dot(id, vec2(127.1, 311.7)), dot(id, vec2(269.5, 183.3)), dot(id, vec2(419.2, 371.9))) + fr * 1.37) * 43758.5453);
        if (hh.z > 1.0 - uFilm.y * (L == 0 ? 0.012 : 0.02)) {
          vec2 pp = fract(g) - hh.xy;
          float rr = (L == 0 ? 0.18 : 0.3) * (0.4 + hh.x);
          float m = 1.0 - smoothstep(rr * 0.6, rr, length(pp * vec2(1.0, 0.6 + hh.y)));
          d = mix(d, hh.y > 0.75 ? vec3(0.95) : vec3(0.03), m * 0.85);
        }
      }
      // Scratches: thin vertical lines that hang around for a few frames and flicker.
      for (int k = 0; k < 2; k++) {
        float life = floor(fr / (6.0 + float(k) * 9.0));
        float hs = fract(sin(life * 78.233 + float(k) * 12.9 + uFilm.w) * 43758.5453);
        if (hs > 1.0 - uFilm.y * 0.7) {
          float xs = fract(hs * 91.7) + sin(fc.y * 3.0 + life) * 0.004;
          float px = abs(fc.x - xs) / uTexelX;
          float m = (1.0 - smoothstep(0.6, 1.8, px)) * (0.5 + 0.5 * fract(sin(fr * 3.1 + float(k)) * 437.5));
          d = mix(d, hs > 0.5 * (2.0 - uFilm.y) ? vec3(0.9) : vec3(0.08), m * 0.6);
        }
      }
      // A hair caught in the gate now and then.
      float hl = floor(fr / 14.0);
      float hh2 = fract(sin(hl * 43.17 + uFilm.w) * 43758.5453);
      if (hh2 > 1.0 - uFilm.y * 0.35) {
        vec2 c0 = vec2(hh2 > 0.5 ? 0.08 : 0.92, fract(hh2 * 17.0));
        vec2 q = (fc - c0) * vec2(asp, 1.0);
        float curve = q.y - 0.12 * sin(q.x * 18.0 + hh2 * 6.0);
        float m = (1.0 - smoothstep(0.0012, 0.0028, abs(curve))) * (1.0 - smoothstep(0.08, 0.12, abs(q.x)));
        d = mix(d, vec3(0.02), m * 0.8);
      }
    }
    if (uFilm.z > 0.001) {
      // Film burn: the frame overexposes from one edge in orange, then yellow-white heat.
      float side = fract(uFilm.w * 0.618);
      float e = side < 0.25 ? fc.x : side < 0.5 ? 1.0 - fc.x : side < 0.75 ? fc.y : 1.0 - fc.y;
      float n = vnoise(fc * 5.0 + uTime * 0.6) * 0.35 + vnoise(fc * 13.0 - uTime) * 0.15;
      float b = smoothstep(uFilm.z * 1.3 - 0.35, uFilm.z * 1.3 + 0.05, 1.0 - e + n - 0.25);
      vec3 hot = mix(vec3(0.95, 0.35, 0.05), vec3(1.0, 0.95, 0.75), smoothstep(0.4, 1.0, b));
      d = mix(d, d * 0.6 + hot * 1.2, b);
    }
    if (uFilm.x > 0.5) {
      // The camera gate: rounded corners (smaller gauges = rounder), soft edge, falloff.
      float rad = uFilm.x < 1.5 ? 0.015 : uFilm.x < 2.5 ? 0.045 : 0.11;
      float soft = uFilm.x < 2.5 ? 0.004 : 0.012;
      vec2 hsz = vec2(asp, 1.0) * 0.5 - (uFilm.x > 2.5 ? 0.025 : 0.008);
      vec2 q = abs((fc - 0.5) * vec2(asp, 1.0)) - hsz + rad;
      float sd = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - rad;
      d *= 1.0 - smoothstep(-soft, soft, sd);
      if (uFilm.x > 2.5) d *= 1.0 - 0.35 * smoothstep(0.2, 0.75, length((fc - 0.5) * vec2(asp, 1.0)));
    }
  }
#endif

  // Cinema bars
  if (uBars > 0.5 && uBarsAmt > 0.001) {
    // On the frame itself (not the shaken / distorted picture); uBarsAmt slides them in.
    vec2 fc = vTexCoords;
    float frameAspect = uTexelY / uTexelX;
    if (frameAspect < uBars) {
      float bar = (1.0 - frameAspect / uBars) * 0.5 * uBarsAmt;
      if (fc.y < bar || fc.y > 1.0 - bar) d = vec3(0.0);
    } else {
      float bar = (1.0 - uBars / frameAspect) * 0.5 * uBarsAmt;
      if (fc.x < bar || fc.x > 1.0 - bar) d = vec3(0.0);
    }
  }

  // Preview only: false colour (exposure zones, IRE)
#ifdef F_PREVIEW
  if (uFalse > 0.5) {
    float y = luma(clamp(d, 0.0, 1.0));
    vec3 g = vec3(y * 0.75);
    if (y < 0.025) g = vec3(0.45, 0.1, 0.6);            // crushed
    else if (y < 0.05) g = vec3(0.1, 0.3, 0.95);        // near black
    else if (y > 0.38 && y < 0.43) g = vec3(0.2, 0.8, 0.25);   // 18 % grey
    else if (y > 0.52 && y < 0.58) g = vec3(0.95, 0.55, 0.7);  // skin
    else if (y > 0.97 && y < 0.995) g = vec3(1.0, 0.9, 0.1);   // near clip
    else if (y >= 0.995) g = vec3(1.0, 0.1, 0.1);              // clipped
    d = g;
  }
#endif
  // Preview only: before / after or reference-still split
#ifdef F_PREVIEW
  if (uSplit > 0.001) {
    if (vTexCoords.x < uSplit) {
      d = uSplitSrc > 0.5 ? texture2D(uRefTex, vTexCoords).rgb
                          : pow(max(toLin(texture2D(uTexSampler, vTexCoords).rgb), 0.0), vec3(1.0 / 2.2));
    }
    if (abs(vTexCoords.x - uSplit) < uTexelX * 1.5) d = vec3(1.0);
  }
#endif

  // Preview only: show the mask being edited as a red overlay
#ifdef F_PREVIEW
  if (uOverlay > -0.5) {
    float ow = uOverlay < 0.5 ? W.x : (uOverlay < 1.5 ? W.y : (uOverlay < 2.5 ? W.z : W.w));
    d = mix(d, vec3(1.0, 0.12, 0.12) * (0.35 + 0.65 * luma(clamp(d, 0.0, 1.0))), ow * 0.6);
  }
#endif

  if (uHdr > 0.5) {
    gl_FragColor = vec4(pow(max(d, 0.0), vec3(2.2)) * uHdrWhite, 1.0);
  } else {
    d += (hash12(px + uSeed * 3.1) - 0.5) / 255.0; // dither: no banding in skies
    gl_FragColor = vec4(clamp(d, 0.0, 1.0), 1.0);
  }
}
"""
    }
}
