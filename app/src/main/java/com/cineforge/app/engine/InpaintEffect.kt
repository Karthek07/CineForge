@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import com.cineforge.app.safeIn
import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * AI generative fill on every frame (MI-GAN): the painted region (circles x, y, r as fractions of the
 * frame width / height / height) is filled from its surroundings. With [track] the region follows the
 * tracked object (box at [anchorUs] = the painted moment). Used through Transformer to render a new clip.
 */
class InpaintEffect(
    private val ctx: Context,
    private val strokes: List<FloatArray>,
    private val track: BoxTrack?,
    private val anchorUs: Long,
    private val clipStartUs: Long,
    private val onFrame: (Long) -> Unit,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        InpaintProgram(ctx, strokes, track, anchorUs, clipStartUs, onFrame)
}

private class InpaintProgram(
    private val ctx: Context,
    private val strokes: List<FloatArray>,
    private val track: BoxTrack?,
    private val anchorUs: Long,
    private val clipStartUs: Long,
    private val onFrame: (Long) -> Unit,
) : BaseGlShaderProgram(false, 1) {
    private val prog = GlProgram(VS, FS)
    private var w = 1; private var h = 1
    private var roiTex = 0; private var roiFbo = 0; private var rw = 0; private var rh = 0
    private var patchTex = 0
    private val bx0 = strokes.minOf { it[0] - it[2] * 0.6f }; private val bx1 = strokes.maxOf { it[0] + it[2] * 0.6f }
    private val by0 = strokes.minOf { it[1] - it[2] }; private val by1 = strokes.maxOf { it[1] + it[2] }
    private val a0 = track?.let { t -> t.indexAt(anchorUs).takeIf { it >= 0 } }

    init { prog.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE) }

    override fun configure(inputWidth: Int, inputHeight: Int): Size { w = inputWidth; h = inputHeight; return Size(w, h) }

    private fun draw(tex: Int, off: FloatArray, sc: FloatArray) {
        prog.use()
        prog.setSamplerTexIdUniform("uTex", tex, 0)
        prog.setFloatsUniform("uOff", off); prog.setFloatsUniform("uSc", sc)
        prog.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val saved = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
            // Where the region is now (follows the tracked object, if any).
            var dx = 0f; var dy = 0f; var k = 1f
            val srcUs = clipStartUs + presentationTimeUs
            if (track != null && a0 != null) {
                val i = track.indexAt(srcUs)
                if (i >= 0) { dx = track.cx[i] - track.cx[a0]; dy = track.cy[i] - track.cy[a0]; k = (track.h[i] / track.h[a0].coerceAtLeast(1e-4f)).coerceIn(0.4f, 2.5f) }
            }
            val cxs = (bx0 + bx1) / 2f + dx; val cys = (by0 + by1) / 2f + dy
            val hwN = (bx1 - bx0) / 2f * k; val hhN = (by1 - by0) / 2f * k
            // Region of interest: the painted area with generous context around it (MI-GAN needs it).
            val ctxPx = max(max(hwN * w, hhN * h) * 1.4f, min(w, h) * 0.12f)
            val rx0 = ((cxs * w) - hwN * w - ctxPx).roundToInt().safeIn(0, w - 2); val rx1 = ((cxs * w) + hwN * w + ctxPx).roundToInt().safeIn(rx0 + 2, w)
            val ry0 = ((cys * h) - hhN * h - ctxPx).roundToInt().safeIn(0, h - 2); val ry1 = ((cys * h) + hhN * h + ctxPx).roundToInt().safeIn(ry0 + 2, h)
            val nw = rx1 - rx0; val nh = ry1 - ry0
            if (roiTex == 0 || nw != rw || nh != rh) {
                if (roiTex != 0) { GlUtil.deleteFbo(roiFbo); GlUtil.deleteTexture(roiTex) }
                roiTex = GlUtil.createTexture(nw, nh, false); roiFbo = GlUtil.createFboForTexture(roiTex); rw = nw; rh = nh
            }
            // GL frames are bottom-up: the ROI's GL rows start at h − ry1.
            val gy0 = h - ry1
            GlUtil.focusFramebufferUsingCurrentContext(roiFbo, rw, rh)
            draw(inputTexId, floatArrayOf(rx0.toFloat() / w, gy0.toFloat() / h), floatArrayOf(rw.toFloat() / w, rh.toFloat() / h))
            val buf = ByteBuffer.allocateDirect(rw * rh * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, rw, rh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            val px = IntArray(rw * rh)
            for (y in 0 until rh) { val sy = rh - 1 - y; for (x in 0 until rw) { val o = (sy * rw + x) * 4
                px[y * rw + x] = (0xFF shl 24) or ((buf.get(o).toInt() and 255) shl 16) or ((buf.get(o + 1).toInt() and 255) shl 8) or (buf.get(o + 2).toInt() and 255) } }
            val roi = Bitmap.createBitmap(px, rw, rh, Bitmap.Config.ARGB_8888)
            // Hole (moved / scaled with the object), slightly grown, and a feathered edge for blending.
            val keep = BooleanArray(rw * rh) { true }
            val alpha = FloatArray(rw * rh)
            for (s in strokes) {
                val sx = (cxs + (s[0] - (bx0 + bx1) / 2f) * k) * w - rx0
                val sy = (cys + (s[1] - (by0 + by1) / 2f) * k) * h - ry0
                val r = s[2] * h * k * 1.12f; val fr = r * 1.25f
                val xa = (sx - fr).toInt().coerceAtLeast(0); val xb = (sx + fr).toInt().coerceAtMost(rw - 1)
                val ya = (sy - fr).toInt().coerceAtLeast(0); val yb = (sy + fr).toInt().coerceAtMost(rh - 1)
                for (y in ya..yb) for (x in xa..xb) {
                    val d = kotlin.math.hypot(x - sx, y - sy)
                    val i = y * rw + x
                    if (d <= r) keep[i] = false
                    val a = if (d <= r) 1f else (1f - (d - r) / (fr - r)).coerceIn(0f, 1f)
                    if (a > alpha[i]) alpha[i] = a
                }
            }
            val filled = AiImage.inpaint(ctx, roi, keep)
            roi.recycle()
            val fp = IntArray(rw * rh); filled.getPixels(fp, 0, rw, 0, 0, rw, rh); filled.recycle()
            // Patch texture (GL orientation, straight alpha).
            val pb = ByteBuffer.allocateDirect(rw * rh * 4).order(ByteOrder.nativeOrder())
            for (y in 0 until rh) { val sy = rh - 1 - y; for (x in 0 until rw) { val v = fp[sy * rw + x]; val a = (alpha[sy * rw + x] * 255f).toInt()
                pb.put(((v shr 16) and 255).toByte()); pb.put(((v shr 8) and 255).toByte()); pb.put((v and 255).toByte()); pb.put(a.toByte()) } }
            pb.rewind()
            if (patchTex == 0) { val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); patchTex = ids[0] }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, patchTex)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, rw, rh, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pb)
            // Output: the frame, then the patch blended over its region.
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0])
            GLES20.glViewport(0, 0, w, h)
            draw(inputTexId, floatArrayOf(0f, 0f), floatArrayOf(1f, 1f))
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glViewport(rx0, gy0, rw, rh)
            draw(patchTex, floatArrayOf(0f, 0f), floatArrayOf(1f, 1f))
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glViewport(0, 0, w, h)
            onFrame(presentationTimeUs)
        } catch (e: Exception) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        runCatching { prog.delete() }
        runCatching { if (roiTex != 0) { GlUtil.deleteFbo(roiFbo); GlUtil.deleteTexture(roiTex) }; if (patchTex != 0) GlUtil.deleteTexture(patchTex) }
    }

    companion object {
        const val VS = """
attribute vec4 aFramePosition;
uniform vec2 uOff;
uniform vec2 uSc;
varying vec2 vTexCoords;
void main() {
  gl_Position = aFramePosition;
  vTexCoords = uOff + vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5) * uSc;
}
"""
        const val FS = """
precision highp float;
uniform sampler2D uTex;
varying vec2 vTexCoords;
void main() { gl_FragColor = texture2D(uTex, vTexCoords); }
"""
    }
}
