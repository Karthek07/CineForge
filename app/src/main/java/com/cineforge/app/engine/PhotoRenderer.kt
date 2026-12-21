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
    private var flip: GlProgram? = null
    private var maxTex = 4096

    class Decoded(val bitmap: Bitmap, val gainmap: Any?, val fullW: Int, val fullH: Int, val mime: String?)

    /** Decodes [uri] with its longest side at most [maxSide] (keeps 10-bit sources in half float). */
    fun decode(ctx: Context, uri: Uri, maxSide: Int): Decoded {
        var w0 = 0; var h0 = 0; var mime: String? = null
        val src = ImageDecoder.createSource(ctx.contentResolver, uri)
        val bmp = ImageDecoder.decodeBitmap(src) { dec, info, _ ->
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
        if (context != null) return
        val d = GlUtil.getDefaultEglDisplay()
        val c = GlUtil.createEglContext(EGL14.EGL_NO_CONTEXT, d, 3, GlUtil.EGL_CONFIG_ATTRIBUTES_RGBA_8888)
        GlUtil.createFocusedPlaceholderEglSurface(c, d)
        display = d; context = c
        val v = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, v, 0)
        maxTex = v[0].coerceAtLeast(2048)
        flip = GlProgram(FLIP_VS, FLIP_FS).also {
            it.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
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

    suspend fun render(holder: ParamsHolder, clipId: String, src: Bitmap, maxSide: Int): Bitmap =
        withContext(dispatcher) { renderBlocking(holder, clipId, src, maxSide) }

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
                Format.WEBP -> bmp.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, os)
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
    private const val FLIP_FS = """
precision highp float;
uniform sampler2D uTex;
varying vec2 vTexCoords;
void main() { gl_FragColor = texture2D(uTex, vTexCoords); }
"""
}
