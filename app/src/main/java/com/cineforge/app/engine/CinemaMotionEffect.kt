@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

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
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.video.DISOpticalFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Film motion: real shutter blur ([shutterDeg], e.g. 180°) and optional true 24p ([outFps] > 0).
 *
 * Motion between each pair of real frames is measured (OpenCV DIS optical flow, both directions, on
 * a small grey copy). Every output frame is then the average of [SUB] motion-compensated sub-frames
 * across the shutter interval, drawn on the GPU from the full-resolution frames: the same light a film
 * camera's open shutter would have collected. With [outFps], output frames are placed on the 24p grid
 * (sampled between real frames by flow), not dropped, so 30/60 fps footage gets film cadence.
 */
class CinemaMotionEffect(private val shutterDeg: Int, private val outFps: Int, private val fine: Boolean = false) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = CinemaMotionProgram(useHdr, shutterDeg, outFps, fine)
}

private class CinemaMotionProgram(private val useHdr: Boolean, private val shutterDeg: Int, private val outFps: Int, private val fine: Boolean) : GlShaderProgram {
    private var inputListener: GlShaderProgram.InputListener = object : GlShaderProgram.InputListener {}
    private var outputListener: GlShaderProgram.OutputListener = object : GlShaderProgram.OutputListener {}
    private var errorListener: GlShaderProgram.ErrorListener = GlShaderProgram.ErrorListener { }
    private var errorExecutor: Executor = Executor { it.run() }

    private val copy: GlProgram
    private val gray: GlProgram
    private val blur: GlProgram
    private val dis: DISOpticalFlow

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
    private var packed: ByteBuffer? = null
    private var haveFlow = false

    private var cur: GlTextureInfo? = null
    private var curPts = 0L
    /** Output frames still to draw for the current pair: (t in 0..1 between prev and cur, pts). */
    private val pending = ArrayDeque<Pair<Float, Long>>()
    private var span = 0.5f
    private var endPending = false
    private var needReady = false
    private var broken = false
    private var nextGrid = C.TIME_UNSET

    init {
        try {
            check(OpenCVLoader.initLocal())
            check(org.opencv.android.OpenCVLoader.initLocal())
            dis = DISOpticalFlow.create(DISOpticalFlow.PRESET_FAST)
            copy = GlProgram(SmoothShaders.VERTEX, SmoothShaders.COPY)
            gray = GlProgram(SmoothShaders.VERTEX, SmoothShaders.GRAY)
            blur = GlProgram(SmoothShaders.VERTEX, BLUR)
        } catch (e: Exception) {
            throw VideoFrameProcessingException(e)
        }
        for (p in listOf(copy, gray, blur)) p.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
    }

    override fun setInputListener(inputListener: GlShaderProgram.InputListener) {
        this.inputListener = inputListener
        if (cur == null) inputListener.onReadyToAcceptInputFrame()
    }
    override fun setOutputListener(outputListener: GlShaderProgram.OutputListener) { this.outputListener = outputListener }
    override fun setErrorListener(executor: Executor, errorListener: GlShaderProgram.ErrorListener) { errorExecutor = executor; this.errorListener = errorListener }

    private fun tex(width: Int, height: Int, hp: Boolean): GlTextureInfo {
        val t = GlUtil.createTexture(width, height, hp)
        return GlTextureInfo(t, GlUtil.createFboForTexture(t), C.INDEX_UNSET, width, height)
    }
    private fun del(t: GlTextureInfo?) { t ?: return; runCatching { GlUtil.deleteFbo(t.fboId); GlUtil.deleteTexture(t.texId) } }

    private fun ensure(width: Int, height: Int) {
        if (width == w && height == h && pool.isNotEmpty()) return
        pool.forEach { del(it) }; pool.clear(); free.clear()
        del(prev); del(small); prevGray?.release(); prevGray = null
        w = width; h = height
        repeat(2) { pool.add(tex(w, h, useHdr)); free.add(true) }
        prev = tex(w, h, useHdr)
        val sc = (if (fine) 800f else 512f) / max(w, h).coerceAtLeast(1)
        fw = (w * sc).roundToInt().coerceAtLeast(16); fh = (h * sc).roundToInt().coerceAtLeast(16)
        small = tex(fw, fh, false)
        if (flowTex == 0) { val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); flowTex = ids[0] }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, flowTex)
        for (pn in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, pn, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, fw * 2, fh, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        packed = ByteBuffer.allocateDirect(fw * 2 * fh * 4).order(ByteOrder.nativeOrder())
    }

    private fun draw(p: GlProgram, target: GlTextureInfo) {
        GlUtil.focusFramebufferUsingCurrentContext(target.fboId, target.width, target.height)
        p.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun grayOf(texId: Int): Mat {
        val s = small!!
        gray.use(); gray.setSamplerTexIdUniform("uTex", texId, 0); gray.setFloatUniform("uHdr", if (useHdr) 1f else 0f)
        draw(gray, s)
        val buf = ByteBuffer.allocateDirect(fw * fh * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, fw, fh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        val px = ByteArray(fw * fh); for (i in 0 until fw * fh) px[i] = buf.get(i * 4)
        return Mat(fh, fw, CvType.CV_8UC1).also { it.put(0, 0, px) }
    }

    private fun put16(buf: ByteBuffer, v: Float) {
        val q = ((v + 128f) * 256f).roundToInt().coerceIn(0, 65535)
        buf.put((q shr 8).toByte()); buf.put((q and 255).toByte())
    }

    /** Raw flows: F01 (prev → cur) on the left half, F10 (cur → prev) on the right half. */
    private fun upload(a: FloatArray, b: FloatArray) {
        val buf = packed ?: return
        buf.clear()
        for (y in 0 until fh) {
            for (x in 0 until fw) { val i = (y * fw + x) * 2; put16(buf, a[i]); put16(buf, a[i + 1]) }
            for (x in 0 until fw) { val i = (y * fw + x) * 2; put16(buf, b[i]); put16(buf, b[i + 1]) }
        }
        buf.flip()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, flowTex)
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, fw * 2, fh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
    }

    override fun queueInputFrame(glObjectsProvider: GlObjectsProvider, inputTexture: GlTextureInfo, presentationTimeUs: Long) {
        try {
            ensure(inputTexture.width, inputTexture.height)
            cur = inputTexture; curPts = presentationTimeUs
            pending.clear(); haveFlow = false
            val gap = presentationTimeUs - prevPts
            val pg = prevGray
            val g = if (broken) null else runCatching { grayOf(inputTexture.texId) }.onFailure { broken = true; com.cineforge.app.CrashLog.log("cinemotion", it) }.getOrNull()
            if (!broken && g != null && pg != null && prevPts != C.TIME_UNSET && gap in 1_000L..200_000L) {
                runCatching {
                    val a = Mat(); val b = Mat()
                    dis.calc(pg, g, a); dis.calc(g, pg, b)
                    val n = fw * fh * 2
                    val fa = FloatArray(n); val fb = FloatArray(n)
                    a.get(0, 0, fa); b.get(0, 0, fb); a.release(); b.release()
                    upload(fa, fb); haveFlow = true
                }.onFailure { broken = true; com.cineforge.app.CrashLog.log("cinemotion", it) }
            }
            // Shutter interval in units of this frame pair.
            val blurUs = shutterDeg / 360.0 * 1_000_000.0 / (if (outFps > 0) outFps.toDouble() else 1_000_000.0 / gap.coerceAtLeast(1))
            span = (blurUs / gap.coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
            if (outFps > 0 && prevPts != C.TIME_UNSET && gap > 0) {
                // Film cadence: output frames on the 24p grid, each sampled between the real frames around it.
                val step = 1_000_000.0 / outFps
                if (nextGrid == C.TIME_UNSET || nextGrid <= prevPts - step) nextGrid = (Math.ceil(prevPts / step) * step).toLong()
                while (nextGrid <= presentationTimeUs) {
                    if (nextGrid > prevPts) pending.add(((nextGrid - prevPts).toFloat() / gap) to nextGrid)
                    nextGrid = (Math.round(nextGrid / step + 1.0) * step).toLong()
                }
            } else {
                pending.add(1f to presentationTimeUs)
            }
            pg?.release()
            prevGray = g
            if (pending.isEmpty()) finishInput() else pump()
        } catch (e: Exception) { fail(e, presentationTimeUs) }
    }

    private fun fail(e: Exception, pts: Long) { errorExecutor.execute { errorListener.onError(VideoFrameProcessingException.from(e, pts)) } }

    /** Keeps the current frame as "previous" and hands the input back. */
    private fun finishInput() {
        val input = cur ?: return
        copy.use(); copy.setSamplerTexIdUniform("uTex", input.texId, 0)
        draw(copy, prev!!)
        prevPts = curPts
        cur = null
        needReady = true
        inputListener.onInputFrameProcessed(input)
        pump()
    }

    private fun pump() {
        try {
            while (pending.isNotEmpty()) {
                val slot = free.indexOf(true)
                if (slot < 0) return
                val out = pool[slot]
                val input = cur ?: return
                val (t, pts) = pending.removeFirst()
                if (!haveFlow || broken) {
                    copy.use(); copy.setSamplerTexIdUniform("uTex", if (t < 0.5f && prevPts != C.TIME_UNSET) prev!!.texId else input.texId, 0)
                    draw(copy, out)
                } else {
                    blur.use()
                    blur.setSamplerTexIdUniform("uPrev", prev!!.texId, 0)
                    blur.setSamplerTexIdUniform("uCur", input.texId, 1)
                    blur.setSamplerTexIdUniform("uFlow", flowTex, 2)
                    // Trailing shutter window [t − span, t], inside this pair.
                    val t1 = t.coerceIn(0f, 1f); val t0 = (t1 - span).coerceAtLeast(0f)
                    blur.setFloatsUniform("uWin", floatArrayOf(t0, t1))
                    blur.setFloatsUniform("uFlowSize", floatArrayOf(fw.toFloat(), fh.toFloat()))
                    draw(blur, out)
                }
                free[slot] = false
                outputListener.onOutputFrameAvailable(out, pts)
            }
            if (cur != null && pending.isEmpty()) { finishInput(); return }
            if (cur == null) {
                if (endPending) { endPending = false; outputListener.onCurrentOutputStreamEnded() }
                else if (needReady) { needReady = false; inputListener.onReadyToAcceptInputFrame() }
            }
        } catch (e: Exception) { fail(e, curPts) }
    }

    override fun releaseOutputFrame(outputTexture: GlTextureInfo) {
        val i = pool.indexOfFirst { it.texId == outputTexture.texId }
        if (i >= 0) free[i] = true
        pump()
    }

    override fun signalEndOfCurrentInputStream() {
        if (cur == null && pending.isEmpty()) outputListener.onCurrentOutputStreamEnded() else endPending = true
    }

    override fun flush() {
        pending.clear(); cur = null; prevPts = C.TIME_UNSET; nextGrid = C.TIME_UNSET
        prevGray?.release(); prevGray = null
        for (i in free.indices) free[i] = true
        endPending = false; needReady = false
        inputListener.onFlush(); inputListener.onReadyToAcceptInputFrame()
    }

    override fun release() {
        runCatching { copy.delete(); gray.delete(); blur.delete() }
        pool.forEach { del(it) }; pool.clear(); free.clear()
        del(prev); prev = null; del(small); small = null
        if (flowTex != 0) runCatching { GlUtil.deleteTexture(flowTex) }
        flowTex = 0
        prevGray?.release(); prevGray = null
    }

    companion object {
        const val SUB = 10
        // Average of SUB motion-compensated sub-frames over [uWin.x, uWin.y] between prev (t=0) and cur (t=1).
        // Sub-frame at t: bidirectional warp with linear-motion flows Ft0 = -(1-t)t·F01 + t²·F10,
        // Ft1 = (1-t)²·F01 - t(1-t)·F10, occlusion-aware blend (same model as smooth slow motion).
        const val BLUR = """
precision highp float;
uniform sampler2D uPrev;
uniform sampler2D uCur;
uniform sampler2D uFlow;
uniform vec2 uWin;
uniform vec2 uFlowSize;
varying vec2 vTexCoords;
float dec(vec2 b) { return (floor(b.x * 255.0 + 0.5) * 256.0 + floor(b.y * 255.0 + 0.5)) / 256.0 - 128.0; }
vec2 texel(vec2 p, float k) {
  vec2 q = clamp(p, vec2(0.0), uFlowSize - 1.0);
  vec2 uv = vec2((q.x + k * uFlowSize.x + 0.5) / (2.0 * uFlowSize.x), (q.y + 0.5) / uFlowSize.y);
  vec4 c = texture2D(uFlow, uv);
  return vec2(dec(c.rg), dec(c.ba));
}
vec2 flowAt(vec2 uv, float k) {
  vec2 p = uv * uFlowSize - 0.5;
  vec2 f = floor(p); vec2 a = p - f;
  return mix(mix(texel(f, k), texel(f + vec2(1.0, 0.0), k), a.x), mix(texel(f + vec2(0.0, 1.0), k), texel(f + vec2(1.0, 1.0), k), a.x), a.y);
}
void main() {
  vec2 uv = vTexCoords;
  vec2 f01 = flowAt(uv, 0.0) / uFlowSize;
  vec2 f10 = flowAt(uv, 1.0) / uFlowSize;
  vec3 acc = vec3(0.0);
  for (int i = 0; i < 10; i++) {
    float t = mix(uWin.x, uWin.y, (float(i) + 0.5) / 10.0);
    vec2 ft0 = -(1.0 - t) * t * f01 + t * t * f10;
    vec2 ft1 = (1.0 - t) * (1.0 - t) * f01 - t * (1.0 - t) * f10;
    vec3 a = texture2D(uPrev, clamp(uv + ft0, 0.0, 1.0)).rgb;
    vec3 b = texture2D(uCur, clamp(uv + ft1, 0.0, 1.0)).rgb;
    float d = length(a - b) / (length(a + b) * 0.5 + 0.02);
    float w = mix(t, step(0.5, t), smoothstep(0.25, 0.8, d));
    acc += mix(a, b, w);
  }
  gl_FragColor = vec4(acc / 10.0, 1.0);
}
"""
    }
}

/** Shared tiny shaders (same as the smooth slow-motion ones). */
internal object SmoothShaders {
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
}
