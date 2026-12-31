@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Photo editing: decodes any image the phone can read (JPEG, HEIC/HEIF, PNG, WebP, AVIF, GIF, BMP,
 * RAW DNG) with its EXIF rotation, grades it with the same CineGrade shader as the videos on an
 * offscreen GL context, and saves it to the gallery (JPEG / PNG / lossless WebP). Ultra HDR photos
 * keep their gain map, so they stay HDR in the gallery.
 */
object PhotoRenderer {
    /** Longest side the photo is graded at (50 MP class: 8160 × 6120). */
    const val MAX_SIDE = 8192

    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "photo-gl").apply { priority = Thread.NORM_PRIORITY + 1 } }
    val dispatcher = thread.asCoroutineDispatcher()

    private var display: EGLDisplay? = null
    private var context: EGLContext? = null
    private var config: android.opengl.EGLConfig? = null
    private var pbuffer: android.opengl.EGLSurface? = null
    private var flip: GlProgram? = null
    private var copy: GlProgram? = null
    private var maxTex = 4096

    class Decoded(val bitmap: Bitmap, val gainmap: Any?, val fullW: Int, val fullH: Int, val mime: String?)

    /** Decodes [uri] with its longest side at most [maxSide] (keeps 10-bit sources in half float). */
    fun decode(ctx: Context, uri: Uri, maxSide: Int): Decoded {
        var w0 = 0; var h0 = 0; var mime: String? = null
        val bmp = Pictures.decode(ctx, uri) { dec, info ->
            w0 = info.size.width; h0 = info.size.height; mime = info.mimeType
            val sc = min(1f, maxSide.toFloat() / max(w0, h0).coerceAtLeast(1))
            if (sc < 1f) dec.setTargetSize((w0 * sc).roundToInt().coerceAtLeast(1), (h0 * sc).roundToInt().coerceAtLeast(1))
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            dec.isMutableRequired = false
            // The grade works in sRGB / Rec.709 (like the videos): wide-gamut photos are converted.
            dec.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
        val gm: Any? = if (Build.VERSION.SDK_INT >= 34) bmp.gainmap else null
        return Decoded(bmp, gm, w0, h0, mime)
    }

    private fun ensureGl() {
        if (context != null) { makeOffscreenCurrent(); return }
        val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        EGL14.eglInitialize(d, ver, 0, ver, 1)
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
        )
        val cfgs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(d, attrs, 0, cfgs, 0, 1, n, 0)
        val cfg = cfgs[0] ?: error("No GL config")
        val c = EGL14.eglCreateContext(d, cfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        val pb = EGL14.eglCreatePbufferSurface(d, cfg, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        display = d; context = c; config = cfg; pbuffer = pb
        makeOffscreenCurrent()
        val v = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, v, 0)
        maxTex = v[0].coerceAtLeast(2048)
        flip = GlProgram(FLIP_VS, FLIP_FS).also {
            it.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
        copy = GlProgram(COPY_VS, FLIP_FS).also {
            it.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
    }

    private fun makeOffscreenCurrent() {
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
    }

    private fun texFrom(b: Bitmap): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
        return ids[0]
    }

    private fun drawFlip(srcTex: Int, fbo: Int, w: Int, h: Int) {
        val p = flip!!
        GlUtil.focusFramebufferUsingCurrentContext(fbo, w, h)
        p.use()
        p.setSamplerTexIdUniform("uTex", srcTex, 0)
        p.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    /**
     * Grades [src] (scaled so its longest side is at most [maxSide]) and returns a new ARGB_8888
     * bitmap. Must run on [dispatcher]. The picture is flipped into GL orientation (bottom-up, like
     * video frames) so masks, flares and bars land exactly where the editor shows them.
     */
    fun renderBlocking(holder: ParamsHolder, clipId: String, src: Bitmap, maxSide: Int): Bitmap {
        ensureGl()
        val sc = min(1f, min(maxSide, maxTex).toFloat() / max(src.width, src.height))
        val w = (src.width * sc).roundToInt().coerceAtLeast(2)
        val h = (src.height * sc).roundToInt().coerceAtLeast(2)
        val scaled = if (sc < 1f) Bitmap.createScaledBitmap(src, w, h, true) else src
        val inTex = texFrom(scaled)
        if (scaled !== src) scaled.recycle()
        val hp = src.config == Bitmap.Config.RGBA_F16
        val glTex = GlUtil.createTexture(w, h, false)
        val glFbo = GlUtil.createFboForTexture(glTex)
        val outTex = GlUtil.createTexture(w, h, false)
        val outFbo = GlUtil.createFboForTexture(outTex)
        val upTex = GlUtil.createTexture(w, h, false)
        val upFbo = GlUtil.createFboForTexture(upTex)
        var prog: CineGradeShaderProgram? = null
        try {
            drawFlip(inTex, glFbo, w, h)                    // bitmap (top-down) → GL orientation
            prog = CineGradeShaderProgram(false, holder, clipId, drawBars = true)
            prog.configure(w, h)
            GlUtil.focusFramebufferUsingCurrentContext(outFbo, w, h)
            prog.drawFrame(glTex, 0L)
            drawFlip(outTex, upFbo, w, h)                    // back to top-down for the bitmap
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GlUtil.focusFramebufferUsingCurrentContext(upFbo, w, h)
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            GlUtil.checkGlError()
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            buf.rewind()
            out.copyPixelsFromBuffer(buf)
            if (hp) { /* 10-bit source: graded from half-float texels, delivered as 8-bit */ }
            return out
        } finally {
            runCatching { prog?.release() }
            runCatching {
                GlUtil.deleteTexture(inTex)
                GlUtil.deleteFbo(glFbo); GlUtil.deleteTexture(glTex)
                GlUtil.deleteFbo(outFbo); GlUtil.deleteTexture(outTex)
                GlUtil.deleteFbo(upFbo); GlUtil.deleteTexture(upTex)
            }
        }
    }

    /**
     * Effects self-test: renders a test picture through the real grade engine with a set of effects
     * and checks each one changed the picture; reports the GPU and its limits. Runs on the photo GL thread, one short job per
     * effect, so an open photo is not kept waiting. [ai] = also the effects that load the big AI models (sky, depth).
     */
    suspend fun selfTest(ctx: Context, ai: Boolean = true): String {
        val sb = StringBuilder()
        try {
            withContext(dispatcher) { ensureGl() }
            fun gs(e: Int) = runCatching { GLES20.glGetString(e) }.getOrNull() ?: "?"
            fun gi(e: Int): Int { val v = IntArray(1); GLES20.glGetIntegerv(e, v, 0); return v[0] }
            withContext(dispatcher) { sb.append("GPU: ${gs(GLES20.GL_RENDERER)} | ${gs(GLES20.GL_VERSION)} | GLSL ${gs(GLES20.GL_SHADING_LANGUAGE_VERSION)}\n")
            sb.append("Limits: texture units ${gi(GLES20.GL_MAX_TEXTURE_IMAGE_UNITS)}, fragment uniform vectors ${gi(GLES20.GL_MAX_FRAGMENT_UNIFORM_VECTORS)}, max texture ${gi(GLES20.GL_MAX_TEXTURE_SIZE)}\n") }
            val w = 320; val h = 180
            val px = IntArray(w * h) { i -> val x = i % w; val y = i / w
                val r = (x * 255 / w); val g = (y * 255 / h); val b = ((x + y) * 128 / (w + h)) + 60
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b.coerceAtMost(255) }
            val src = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            val tests = listOf(
                "Exposure +1" to GradeParams(exposure = 1f),
                "Black & white" to GradeParams(saturation = -1f),
                "Teal-orange look" to GradeParams(look = 1),
                "Contrast + wheels" to GradeParams(contrast = 0.5f, shadowAmt = 0.6f, highAmt = 0.6f),
                "Vignette + grain" to GradeParams(vignette = 1f, grain = 1f),
                "Clarity + bloom + halation" to GradeParams(clarity = 0.8f, bloom = 0.8f, halation = 0.8f),
                "Day for night" to GradeParams(night = 1f),
                "Haze + neon" to GradeParams(haze = 1f, neon = 1f),
                "Film gate + dust" to GradeParams(filmGate = 3, filmDamage = 1f),
                "POV thermal" to GradeParams(pov = 2),
                "Fire" to GradeParams(vfxType = 1, vfxX = 0.5f, vfxY = 0.8f, vfxSize = 0.6f),
                "Everything at once" to GradeParams(exposure = 0.3f, contrast = 0.3f, saturation = 0.2f, look = 2, vignette = 0.5f, grain = 0.3f,
                    clarity = 0.3f, bloom = 0.3f, halation = 0.3f, mist = 0.2f, haze = if (ai) 0.3f else 0f, filmGate = 1, filmDamage = 0.3f, shake = 0.5f, lensType = 1),
            ).filter { ai || (it.second.night == 0f && it.second.haze == 0f) }
            var pass = 0
            for ((name, g) in tests) {
                val t0 = System.nanoTime()
                val res = runCatching { withContext(dispatcher) {
                    val holder = ParamsHolder().also { it.params = g; it.appContext = ctx.applicationContext; it.realtime = false }
                    val out = renderBlocking(holder, "selftest", src, 320)
                    val o = IntArray(out.width * out.height); out.getPixels(o, 0, out.width, 0, 0, out.width, out.height); out.recycle()
                    var d = 0.0
                    val n = minOf(o.size, px.size)
                    for (i in 0 until n) { val a = px[i]; val b = o[i]
                        d += kotlin.math.abs(((a shr 16) and 255) - ((b shr 16) and 255)) + kotlin.math.abs(((a shr 8) and 255) - ((b shr 8) and 255)) + kotlin.math.abs((a and 255) - (b and 255)) }
                    d / (n * 3.0)
                } }
                val ms = (System.nanoTime() - t0) / 1_000_000
                res.onSuccess { d -> val ok = d > 1.5; if (ok) pass++; sb.append("${if (ok) "OK  " else "FAIL"} $name: change ${"%.1f".format(d)} (${ms} ms)\n") }
                    .onFailure { e -> sb.append("ERR  $name: ${e.javaClass.simpleName}: ${e.message?.take(300)}\n") }
            }
            src.recycle()
            sb.insert(0, "Effects self-test: $pass / ${tests.size} passed\n")
        } catch (e: Throwable) {
            sb.append("Self-test could not start: ${e.javaClass.simpleName}: ${e.message}\n")
        }
        val r = sb.toString()
        com.cineforge.app.CrashLog.log("selftest", r)
        return r
    }

    suspend fun render(holder: ParamsHolder, clipId: String, src: Bitmap, maxSide: Int): Bitmap =
        withContext(dispatcher) { renderBlocking(holder, clipId, src, maxSide) }

    // ---------------------------------------------------------------- live preview (straight to the screen)

    /**
     * The editor's live preview: the photo is uploaded once, the grading program stays alive (LUTs,
     * blur pyramids kept), and each change draws the latest grade straight into a TextureView -
     * no read-back, no bitmaps. Requests are coalesced: while one frame renders, newer edits
     * replace older ones, so dragging a slider stays fluid.
     */
    object Live {
        private var window: android.opengl.EGLSurface? = null
        private var vw = 1
        private var vh = 1
        private var holder: ParamsHolder? = null
        private var clipId: String? = null
        private var prog: CineGradeShaderProgram? = null
        private var glTex = 0
        private var glFbo = 0
        private var outTex = 0
        private var outFbo = 0
        private var sw = 0
        private var sh = 0
        @Volatile var showOriginal = false
        private val pending = java.util.concurrent.atomic.AtomicBoolean(false)

        fun attach(surface: android.graphics.SurfaceTexture, w: Int, h: Int) = thread.execute {
            runCatching {
                ensureGl()
                window?.let { EGL14.eglDestroySurface(display, it) }
                window = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
                vw = w; vh = h
                drawNow()
            }.onFailure { com.cineforge.app.CrashLog.error("photo-live", it) }
        }

        fun resize(w: Int, h: Int) = thread.execute { vw = w; vh = h; runCatching { drawNow() } }

        fun detach(st: android.graphics.SurfaceTexture) = thread.execute {
            runCatching {
                window?.let { makeOffscreenCurrent(); EGL14.eglDestroySurface(display, it) }
                window = null
            }
            runCatching { st.release() }
        }

        /** New photo (already decoded at preview size). */
        fun setSource(bmp: Bitmap, h: ParamsHolder, id: String) = thread.execute {
            runCatching {
                ensureGl()
                freeSource()
                val inTex = texFrom(bmp)
                sw = bmp.width; sh = bmp.height
                glTex = GlUtil.createTexture(sw, sh, false); glFbo = GlUtil.createFboForTexture(glTex)
                outTex = GlUtil.createTexture(sw, sh, false); outFbo = GlUtil.createFboForTexture(outTex)
                drawFlip(inTex, glFbo, sw, sh)
                GlUtil.deleteTexture(inTex)
                if (prog == null || holder !== h || clipId != id) {
                    runCatching { prog?.release() }
                    prog = CineGradeShaderProgram(false, h, id, drawBars = true)
                    holder = h; clipId = id
                }
                prog!!.configure(sw, sh)
                drawNow()
            }.onFailure { com.cineforge.app.CrashLog.error("photo-live", it) }
        }

        fun requestRender() {
            if (pending.compareAndSet(false, true)) thread.execute {
                pending.set(false)
                runCatching { drawNow() }.onFailure { com.cineforge.app.CrashLog.error("photo-live", it) }
            }
        }

        private fun drawNow() {
            val win = window ?: return
            val p = prog
            if (glTex == 0 || p == null) return
            EGL14.eglMakeCurrent(display, win, win, context)
            val show = if (showOriginal) glTex else {
                GlUtil.focusFramebufferUsingCurrentContext(outFbo, sw, sh)
                p.drawFrame(glTex, 0L)
                outTex
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, vw, vh)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            // Fit the photo in the view.
            val sc = min(vw.toFloat() / sw, vh.toFloat() / sh)
            val dw = (sw * sc).roundToInt(); val dh = (sh * sc).roundToInt()
            GLES20.glViewport((vw - dw) / 2, (vh - dh) / 2, dw, dh)
            val c = copy!!
            c.use()
            c.setSamplerTexIdUniform("uTex", show, 0)
            c.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGL14.eglSwapBuffers(display, win)
        }

        private fun freeSource() {
            runCatching {
                if (glFbo != 0) GlUtil.deleteFbo(glFbo)
                if (glTex != 0) GlUtil.deleteTexture(glTex)
                if (outFbo != 0) GlUtil.deleteFbo(outFbo)
                if (outTex != 0) GlUtil.deleteTexture(outTex)
            }
            glTex = 0; glFbo = 0; outTex = 0; outFbo = 0
        }

        /** Leaving the photo editor. */
        fun close() = thread.execute {
            runCatching { makeOffscreenCurrent(); freeSource(); prog?.release() }
            prog = null; holder = null; clipId = null
        }
    }

    enum class Format(val label: String, val mime: String, val ext: String) {
        JPEG("JPEG", "image/jpeg", "jpg"), PNG("PNG (lossless)", "image/png", "png"), WEBP("WebP (lossless)", "image/webp", "webp")
    }

    /** Saves to Pictures/Amarudu. Ultra HDR photos keep their gain map (JPEG, Android 14+). */
    fun save(ctx: Context, bmp: Bitmap, name: String, format: Format, gainmap: Any?): Uri {
        if (Build.VERSION.SDK_INT >= 34 && gainmap is android.graphics.Gainmap && format == Format.JPEG) bmp.gainmap = gainmap
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$name.${format.ext}")
            put(MediaStore.Images.Media.MIME_TYPE, format.mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Amarudu")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Couldn't create the photo in the gallery")
        cr.openOutputStream(uri)?.use { os ->
            val ok = when (format) {
                Format.JPEG -> bmp.compress(Bitmap.CompressFormat.JPEG, 98, os)
                Format.PNG -> bmp.compress(Bitmap.CompressFormat.PNG, 100, os)
                Format.WEBP -> bmp.compress(if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSLESS else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP, 100, os)
            }
            if (!ok) error("Couldn't write the photo")
        }
        values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0)
        cr.update(uri, values, null, null)
        return uri
    }

    private const val FLIP_VS = """
attribute vec4 aFramePosition;
varying vec2 vTexCoords;
void main() {
  gl_Position = aFramePosition;
  vTexCoords = vec2(aFramePosition.x * 0.5 + 0.5, 0.5 - aFramePosition.y * 0.5);
}
"""
    private const val COPY_VS = """
attribute vec4 aFramePosition;
varying vec2 vTexCoords;
void main() {
  gl_Position = aFramePosition;
  vTexCoords = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""
    private const val FLIP_FS = """
precision highp float;
uniform sampler2D uTex;
varying vec2 vTexCoords;
void main() { gl_FragColor = texture2D(uTex, vTexCoords); }
"""
}
