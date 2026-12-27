@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import android.content.Context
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
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.video.DISOpticalFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Night denoise: motion-compensated temporal noise reduction. The previous CLEAN frame is warped onto
 * the current one by optical flow and blended in wherever the two agree (noise averages out over many
 * frames, real detail and motion stay sharp); chroma noise is also smoothed spatially.
 */
class DenoiseEffect(private val amount: Float, private val fine: Boolean = false, private val deep: Boolean = false) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = DenoiseProgram(useHdr, amount, fine, deep)
}

private class DenoiseProgram(private val useHdr: Boolean, private val amount: Float, private val fine: Boolean, private val deep: Boolean) : BaseGlShaderProgram(useHdr || deep, 1) {
    private val gray = GlProgram(SmoothShaders.VERTEX, SmoothShaders.GRAY)
    private val copy = GlProgram(SmoothShaders.VERTEX, SmoothShaders.COPY)
    private val dn = GlProgram(SmoothShaders.VERTEX, DN)
    private val dis: DISOpticalFlow
    private var w = 0; private var h = 0
    private var fw = 0; private var fh = 0
    private var smallTex = 0; private var smallFbo = 0
    private val acc = IntArray(2); private val accFbo = IntArray(2)
    private var cur = 0
    private var have = false
    private var flowTex = 0
    private var prevGray: Mat? = null
    private var lastPts = Long.MIN_VALUE
    private var broken = false

    init {
        check(OpenCVLoader.initLocal())
        dis = DISOpticalFlow.create(DISOpticalFlow.PRESET_FAST)
        for (p in listOf(gray, copy, dn)) p.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        if (inputWidth != w || inputHeight != h) {
            freeTex()
            w = inputWidth; h = inputHeight
            val sc = (if (fine) 800f else 480f) / max(w, h).coerceAtLeast(1)
            fw = (w * sc).roundToInt().coerceAtLeast(16); fh = (h * sc).roundToInt().coerceAtLeast(16)
            smallTex = GlUtil.createTexture(fw, fh, false); smallFbo = GlUtil.createFboForTexture(smallTex)
            for (i in 0..1) { acc[i] = GlUtil.createTexture(w, h, useHdr || deep); accFbo[i] = GlUtil.createFboForTexture(acc[i]) }
            val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); flowTex = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, flowTex)
            for (pn in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, pn, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, fw, fh, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            have = false; prevGray?.release(); prevGray = null
        }
        return Size(inputWidth, inputHeight)
    }

    private fun freeTex() {
        runCatching {
            if (smallTex != 0) { GlUtil.deleteFbo(smallFbo); GlUtil.deleteTexture(smallTex) }
            for (i in 0..1) if (acc[i] != 0) { GlUtil.deleteFbo(accFbo[i]); GlUtil.deleteTexture(acc[i]) }
            if (flowTex != 0) GlUtil.deleteTexture(flowTex)
        }
        smallTex = 0; acc.fill(0); flowTex = 0
    }

    private fun quad(p: GlProgram) { p.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4) }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val saved = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
            val gap = presentationTimeUs - lastPts
            if (lastPts == Long.MIN_VALUE || gap <= 0 || gap > 200_000) { have = false; prevGray?.release(); prevGray = null }
            lastPts = presentationTimeUs
            var flowOk = false
            if (!broken) runCatching {
                GlUtil.focusFramebufferUsingCurrentContext(smallFbo, fw, fh)
                gray.use(); gray.setSamplerTexIdUniform("uTex", inputTexId, 0); gray.setFloatUniform("uHdr", if (useHdr) 1f else 0f); quad(gray)
                val buf = ByteBuffer.allocateDirect(fw * fh * 4).order(ByteOrder.nativeOrder())
                GLES20.glReadPixels(0, 0, fw, fh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                val px = ByteArray(fw * fh); for (i in 0 until fw * fh) px[i] = buf.get(i * 4)
                val g = Mat(fh, fw, CvType.CV_8UC1); g.put(0, 0, px)
                val pg = prevGray
                if (have && pg != null) {
                    val f = Mat(); dis.calc(g, pg, f)       // current → previous
                    val fl = FloatArray(fw * fh * 2); f.get(0, 0, fl); f.release()
                    val pk = ByteBuffer.allocateDirect(fw * fh * 4).order(ByteOrder.nativeOrder())
                    for (i in 0 until fw * fh) { put16(pk, fl[i * 2]); put16(pk, fl[i * 2 + 1]) }
                    pk.flip()
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, flowTex)
                    GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, fw, fh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pk)
                    flowOk = true
                }
                pg?.release(); prevGray = g
            }.onFailure { broken = true; com.cineforge.app.CrashLog.log("denoise", it) }
            // Clean frame into acc[next] from the input and the warped previous clean frame.
            val nxt = 1 - cur
            GlUtil.focusFramebufferUsingCurrentContext(accFbo[nxt], w, h)
            dn.use()
            dn.setSamplerTexIdUniform("uCur", inputTexId, 0)
            dn.setSamplerTexIdUniform("uPrev", acc[cur], 1)
            dn.setSamplerTexIdUniform("uFlow", flowTex, 2)
            dn.setFloatsUniform("uFlowSize", floatArrayOf(fw.toFloat(), fh.toFloat()))
            dn.setFloatsUniform("uTexel", floatArrayOf(1f / w, 1f / h))
            dn.setFloatUniform("uAmt", amount.coerceIn(0f, 1f))
            dn.setFloatUniform("uHave", if (have && flowOk) 1f else 0f)
            dn.setFloatUniform("uHdr", if (useHdr) 1f else 0f)
            quad(dn)
            cur = nxt; have = true
            // Out.
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0])
            GLES20.glViewport(0, 0, w, h)
            copy.use(); copy.setSamplerTexIdUniform("uTex", acc[cur], 0); quad(copy)
        } catch (e: Exception) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    private fun put16(buf: ByteBuffer, v: Float) {
        val q = ((v + 128f) * 256f).roundToInt().coerceIn(0, 65535)
        buf.put((q shr 8).toByte()); buf.put((q and 255).toByte())
    }

    override fun release() {
        super.release()
        runCatching { gray.delete(); copy.delete(); dn.delete() }
        freeTex()
        prevGray?.release(); prevGray = null
    }

    companion object {
        const val DN = """
precision highp float;
uniform sampler2D uCur;
uniform sampler2D uPrev;
uniform sampler2D uFlow;
uniform vec2 uFlowSize;
uniform vec2 uTexel;
uniform float uAmt;
uniform float uHave;
uniform float uHdr;
varying vec2 vTexCoords;
float dec(vec2 b) { return (floor(b.x * 255.0 + 0.5) * 256.0 + floor(b.y * 255.0 + 0.5)) / 256.0 - 128.0; }
vec2 flowAt(vec2 uv) {
  vec2 p = clamp(uv * uFlowSize - 0.5, vec2(0.0), uFlowSize - 1.0);
  vec2 f = floor(p); vec2 a = p - f;
  vec4 c00 = texture2D(uFlow, (f + 0.5) / uFlowSize), c10 = texture2D(uFlow, (f + vec2(1.5, 0.5)) / uFlowSize);
  vec4 c01 = texture2D(uFlow, (f + vec2(0.5, 1.5)) / uFlowSize), c11 = texture2D(uFlow, (f + 1.5) / uFlowSize);
  vec2 v00 = vec2(dec(c00.rg), dec(c00.ba)), v10 = vec2(dec(c10.rg), dec(c10.ba));
  vec2 v01 = vec2(dec(c01.rg), dec(c01.ba)), v11 = vec2(dec(c11.rg), dec(c11.ba));
  return mix(mix(v00, v10, a.x), mix(v01, v11, a.x), a.y);
}
vec3 enc(vec3 c) { return uHdr > 0.5 ? pow(clamp(c * 3.0, 0.0, 1.0), vec3(0.4545)) : c; }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
void main() {
  vec2 uv = vTexCoords;
  vec3 c = texture2D(uCur, uv).rgb;
  // Spatial chroma smoothing (colour noise is the ugliest part of night footage).
  vec3 s = vec3(0.0);
  for (int y = -2; y <= 2; y++) for (int x = -2; x <= 2; x++) s += texture2D(uCur, uv + vec2(float(x), float(y)) * uTexel * 1.5).rgb;
  s /= 25.0;
  float lc = luma(c);
  vec3 cs = lc + mix(c - lc, s - luma(s), uAmt * 0.7);
  c = cs;
  if (uHave > 0.5) {
    vec2 f = flowAt(uv) / uFlowSize;
    vec3 p = texture2D(uPrev, clamp(uv + f, 0.0, 1.0)).rgb;
    // Blend where they agree: noise-sized differences average out, real changes (motion, occlusion) don't.
    float diff = length(enc(c) - enc(p));
    float sig = 0.02 + 0.07 * uAmt;
    float w = uAmt * 0.88 * exp(-(diff * diff) / (sig * sig));
    c = mix(c, p, w);
  }
  gl_FragColor = vec4(c, 1.0);
}
"""
    }
}
