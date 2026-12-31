@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import com.cineforge.app.safeIn
import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.video.DISOpticalFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Smooth slow motion: creates [factor] - 1 in-between frames between every two real frames, so a
 * slowed-down clip plays fluidly instead of showing each frame twice or four times.
 *
 * Motion is measured on the CPU (OpenCV DIS optical flow on a small grey copy, both directions) and
 * the in-between pictures are drawn on the GPU from the full-resolution frames (bidirectional warp,
 * linear flow approximation), so HDR and 4K/8K stay intact. Runs first in the clip's chain, so the
 * framing, grade and transitions downstream see every new frame like a real one.
 */
class SmoothMotionEffect(private val factor: Int, private val fine: Boolean = false) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = SmoothMotionProgram(useHdr, factor, fine)

    companion object {
        /** In-between factor for a clip: enough to reach ~60 fps playback, 1 = not needed. */
        fun factorFor(fps: Float, speed: Float): Int {
            if (speed >= 0.999f) return 1
            val playFps = max(1f, fps) * speed
            return kotlin.math.ceil(60f / playFps).toInt().coerceIn(1, 12)
        }
    }
}

private class SmoothMotionProgram(private val useHdr: Boolean, private val factor: Int, private val fine: Boolean) : GlShaderProgram {
    private var inputListener: GlShaderProgram.InputListener = object : GlShaderProgram.InputListener {}
    private var outputListener: GlShaderProgram.OutputListener = object : GlShaderProgram.OutputListener {}
    private var errorListener: GlShaderProgram.ErrorListener = GlShaderProgram.ErrorListener { }
    private var errorExecutor: Executor = Executor { it.run() }

    private val copy: GlProgram
    private val gray: GlProgram
    private val interp: GlProgram
    // Without the library loaded this throws an Error, which the video engine swallows: the export then hangs.
    private val dis: DISOpticalFlow = run { check(org.opencv.android.OpenCVLoader.initLocal()); DISOpticalFlow.create(DISOpticalFlow.PRESET_MEDIUM) }

    private var w = 0
    private var h = 0
    private val pool = ArrayList<GlTextureInfo>()
    private val free = ArrayList<Boolean>()
    private var prev: GlTextureInfo? = null
    private var prevPts = C.TIME_UNSET
    private var small: GlTextureInfo? = null
    private var flowTex = 0
    private var fw = 0
    private var fh = 0
    private var prevGray: Mat? = null
    private var f01: FloatArray? = null
    private var f10: FloatArray? = null

    /** The input being worked on and what is still to be output for it. */
    private var cur: GlTextureInfo? = null
    private var curPts = 0L
    private val pending = ArrayDeque<Int>() // 1..factor-1 = in-between j, 0 = the real frame
    private var endPending = false
    private var steps = 1
    /** Something failed: pass frames through unchanged from now on. */
    private var broken = false

    init {
        try {
            copy = GlProgram(VERTEX, COPY)
            gray = GlProgram(VERTEX, GRAY)
            interp = GlProgram(VERTEX, INTERP)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        for (p in listOf(copy, gray, interp)) {
            p.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
    }

    override fun setInputListener(inputListener: GlShaderProgram.InputListener) {
        this.inputListener = inputListener
        if (cur == null) inputListener.onReadyToAcceptInputFrame()
    }

    override fun setOutputListener(outputListener: GlShaderProgram.OutputListener) {
        this.outputListener = outputListener
    }

    override fun setErrorListener(executor: Executor, errorListener: GlShaderProgram.ErrorListener) {
        errorExecutor = executor
        this.errorListener = errorListener
    }

    private fun tex(width: Int, height: Int, hp: Boolean): GlTextureInfo {
        val t = GlUtil.createTexture(width, height, hp)
        val f = GlUtil.createFboForTexture(t)
        return GlTextureInfo(t, f, C.INDEX_UNSET, width, height)
    }

    private fun del(t: GlTextureInfo?) {
        t ?: return
        runCatching { GlUtil.deleteFbo(t.fboId); GlUtil.deleteTexture(t.texId) }
    }

    private fun ensure(width: Int, height: Int) {
        if (width == w && height == h && pool.isNotEmpty()) return
        pool.forEach { del(it) }; pool.clear(); free.clear()
        del(prev); prev = null; del(small); small = null
        prevGray?.release(); prevGray = null
        w = width; h = height
        repeat(2) { pool.add(tex(w, h, useHdr)); free.add(true) }
        prev = tex(w, h, useHdr)
        val sc = (if (fine) 960f else 640f) / max(w, h).coerceAtLeast(1)
        fw = (w * sc).roundToInt().coerceAtLeast(16)
        fh = (h * sc).roundToInt().coerceAtLeast(16)
        small = tex(fw, fh, false)
        if (flowTex == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            flowTex = ids[0]
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, flowTex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        // Packed flow: 2 vectors × (x, y) × 16 bit = 2 RGBA8 texels per pixel, side by side.
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, fw * 2, fh, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        packed = ByteBuffer.allocateDirect(fw * 2 * fh * 4).order(ByteOrder.nativeOrder())
    }

    private var packed: ByteBuffer? = null

    private fun draw(p: GlProgram, target: GlTextureInfo) {
        GlUtil.focusFramebufferUsingCurrentContext(target.fboId, target.width, target.height)
        p.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun grayOf(texId: Int): Mat {
        val s = small!!
        gray.use()
        gray.setSamplerTexIdUniform("uTex", texId, 0)
        gray.setFloatUniform("uHdr", if (useHdr) 1f else 0f)
        draw(gray, s)
        val buf = ByteBuffer.allocateDirect(fw * fh * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, fw, fh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        val px = ByteArray(fw * fh)
        for (i in 0 until fw * fh) px[i] = buf.get(i * 4)
        val m = Mat(fh, fw, CvType.CV_8UC1)
        m.put(0, 0, px)
        return m
    }

    override fun queueInputFrame(glObjectsProvider: GlObjectsProvider, inputTexture: GlTextureInfo, presentationTimeUs: Long) {
        try {
            ensure(inputTexture.width, inputTexture.height)
            cur = inputTexture
            curPts = presentationTimeUs
            pending.clear()
            if (broken) { pending.add(0); pump(); return }
            val g = try { grayOf(inputTexture.texId) } catch (e: Exception) { broken = true; com.cineforge.app.CrashLog.log("smooth", e); pending.add(0); pump(); return }
            val pg = prevGray
            val gap = presentationTimeUs - prevPts
            if (pg != null && prevPts != C.TIME_UNSET && gap in 1_000L..400_000L && factor > 1) try {
                val a = Mat(); val b = Mat()
                dis.calc(pg, g, a)
                dis.calc(g, pg, b)
                val n = fw * fh * 2
                f01 = (f01?.takeIf { it.size == n } ?: FloatArray(n)).also { a.get(0, 0, it) }
                f10 = (f10?.takeIf { it.size == n } ?: FloatArray(n)).also { b.get(0, 0, it) }
                a.release(); b.release()
                // Enough in-betweens to reach ~60 fps for this gap (none where a ramp runs fast).
                steps = kotlin.math.ceil(gap / 16_667.0).toInt().safeIn(1, factor)
                for (j in 1 until steps) pending.add(j)
            } catch (e: Exception) {
                // Motion estimation failed on this clip: keep playing without in-between frames.
                broken = true
                pending.clear()
                com.cineforge.app.CrashLog.log("smooth", e)
            }
            pending.add(0)
            pg?.release()
            prevGray = g
            pump()
        } catch (e: Exception) {
            fail(e, presentationTimeUs)
        }
    }

    private fun fail(e: Exception, pts: Long) {
        errorExecutor.execute { errorListener.onError(VideoFrameProcessingException.from(e, pts)) }
    }

    /** Uploads the flows from "time t" to the previous and current frame (linear approximation). */
    private fun uploadFlowAt(t: Float) {
        val a = f01 ?: return
        val b = f10 ?: return
        val buf = packed ?: return
        val c00 = -(1f - t) * t; val c01 = t * t          // Ft0 = -(1-t)t·F01 + t²·F10
        val c10 = (1f - t) * (1f - t); val c11 = -t * (1f - t) // Ft1 = (1-t)²·F01 - t(1-t)·F10
        buf.clear()
        for (y in 0 until fh) {
            for (x in 0 until fw) {
                val i = (y * fw + x) * 2
                put16(buf, c00 * a[i] + c01 * b[i]); put16(buf, c00 * a[i + 1] + c01 * b[i + 1])
            }
            for (x in 0 until fw) {
                val i = (y * fw + x) * 2
                put16(buf, c10 * a[i] + c11 * b[i]); put16(buf, c10 * a[i + 1] + c11 * b[i + 1])
            }
        }
        buf.flip()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, flowTex)
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, fw * 2, fh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
    }

    /** 16-bit fixed point, 1/256 px, range ±128 px (at the flow resolution). */
    private fun put16(buf: ByteBuffer, v: Float) {
        val q = ((v + 128f) * 256f).roundToInt().coerceIn(0, 65535)
        buf.put((q shr 8).toByte()); buf.put((q and 255).toByte())
    }

    private fun pump() {
        try {
            while (pending.isNotEmpty()) {
                val slot = free.indexOf(true)
                if (slot < 0) return
                val out = pool[slot]
                val j = pending.removeFirst()
                val input = cur ?: return
                if (j == 0) {
                    copy.use(); copy.setSamplerTexIdUniform("uTex", input.texId, 0)
                    draw(copy, out)
                    draw(copy, prev!!)   // keep a copy: the input goes back upstream now
                    prevPts = curPts
                    cur = null
                    needReady = true
                    inputListener.onInputFrameProcessed(input)
                    free[slot] = false
                    outputListener.onOutputFrameAvailable(out, curPts)
                } else if (broken) {
                    continue
                } else {
                    val t = j.toFloat() / steps
                    uploadFlowAt(t)
                    interp.use()
                    interp.setSamplerTexIdUniform("uPrev", prev!!.texId, 0)
                    interp.setSamplerTexIdUniform("uCur", input.texId, 1)
                    interp.setSamplerTexIdUniform("uFlow", flowTex, 2)
                    interp.setFloatUniform("uT", t)
                    interp.setFloatsUniform("uFlowSize", floatArrayOf(fw.toFloat(), fh.toFloat()))
                    draw(interp, out)
                    val pts = prevPts + ((curPts - prevPts) * t).toLong()
                    free[slot] = false
                    outputListener.onOutputFrameAvailable(out, pts)
                }
            }
            if (cur == null) {
                if (endPending) {
                    endPending = false
                    outputListener.onCurrentOutputStreamEnded()
                } else if (needReady) {
                    needReady = false
                    inputListener.onReadyToAcceptInputFrame()
                }
            }
        } catch (e: Exception) {
            fail(e, curPts)
        }
    }

    /** Ask upstream for the next frame once per finished input (one input in flight at a time). */
    private var needReady = false

    override fun releaseOutputFrame(outputTexture: GlTextureInfo) {
        val i = pool.indexOfFirst { it.texId == outputTexture.texId }
        if (i >= 0) free[i] = true
        pump()
    }

    override fun signalEndOfCurrentInputStream() {
        if (cur == null && pending.isEmpty()) outputListener.onCurrentOutputStreamEnded() else endPending = true
    }

    override fun flush() {
        pending.clear()
        cur = null
        prevPts = C.TIME_UNSET
        prevGray?.release(); prevGray = null
        for (i in free.indices) free[i] = true
        endPending = false
        needReady = false
        inputListener.onFlush()
        inputListener.onReadyToAcceptInputFrame()
    }

    override fun release() {
        try {
            copy.delete(); gray.delete(); interp.delete()
        } catch (e: GlUtil.GlException) {
            // ignore
        }
        pool.forEach { del(it) }; pool.clear(); free.clear()
        del(prev); prev = null; del(small); small = null
        if (flowTex != 0) runCatching { GlUtil.deleteTexture(flowTex) }
        flowTex = 0
        prevGray?.release(); prevGray = null
    }

    companion object {
        const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vTexCoords;
void main() {
  gl_Position = aFramePosition;
  vTexCoords = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""
        const val COPY = """
precision highp float;
uniform sampler2D uTex;
varying vec2 vTexCoords;
void main() { gl_FragColor = texture2D(uTex, vTexCoords); }
"""
        // Perceptual grey for the motion search (HDR is linear: compress it first).
        const val GRAY = """
precision highp float;
uniform sampler2D uTex;
uniform float uHdr;
varying vec2 vTexCoords;
void main() {
  vec3 c = max(texture2D(uTex, vTexCoords).rgb, 0.0);
  float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
  if (uHdr > 0.5) l = pow(clamp(l * 3.0, 0.0, 1.0), 0.4545);
  gl_FragColor = vec4(vec3(clamp(l, 0.0, 1.0)), 1.0);
}
"""
        const val INTERP = """
precision highp float;
uniform sampler2D uPrev;
uniform sampler2D uCur;
uniform sampler2D uFlow;
uniform float uT;
uniform vec2 uFlowSize;
varying vec2 vTexCoords;

float dec(vec2 b) { return (floor(b.x * 255.0 + 0.5) * 256.0 + floor(b.y * 255.0 + 0.5)) / 256.0 - 128.0; }
// One flow pixel: k = 0 → (Ft0), k = 1 → (Ft1); low-res pixel units.
vec2 texel(vec2 p, float k) {
  vec2 q = clamp(p, vec2(0.0), uFlowSize - 1.0);
  vec2 uv = vec2((q.x + k * uFlowSize.x + 0.5) / (2.0 * uFlowSize.x), (q.y + 0.5) / uFlowSize.y);
  vec4 c = texture2D(uFlow, uv);
  return vec2(dec(c.rg), dec(c.ba));
}
vec2 flowAt(vec2 uv, float k) {
  vec2 p = uv * uFlowSize - 0.5;
  vec2 f = floor(p);
  vec2 a = p - f;
  vec2 v00 = texel(f, k), v10 = texel(f + vec2(1.0, 0.0), k);
  vec2 v01 = texel(f + vec2(0.0, 1.0), k), v11 = texel(f + vec2(1.0, 1.0), k);
  return mix(mix(v00, v10, a.x), mix(v01, v11, a.x), a.y);
}
void main() {
  vec2 uv = vTexCoords;
  vec2 ft0 = flowAt(uv, 0.0) / uFlowSize;
  vec2 ft1 = flowAt(uv, 1.0) / uFlowSize;
  vec4 a = texture2D(uPrev, clamp(uv + ft0, 0.0, 1.0));
  vec4 b = texture2D(uCur, clamp(uv + ft1, 0.0, 1.0));
  // Where the two warped pictures disagree (occlusion), lean on the nearer real frame.
  float d = length(a.rgb - b.rgb) / (length(a.rgb + b.rgb) * 0.5 + 0.02);
  float w = mix(uT, step(0.5, uT), smoothstep(0.25, 0.8, d));
  gl_FragColor = vec4(mix(a.rgb, b.rgb, w), 1.0);
}
"""
    }
}
