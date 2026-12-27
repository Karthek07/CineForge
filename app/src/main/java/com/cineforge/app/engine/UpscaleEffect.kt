@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLES30
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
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
 * AI video upscale. Real-ESRGAN rebuilds fine detail on every [every]th frame; that detail (what the AI added over a plain
 * enlargement) is then carried along the movement to the frames in between, and new detail is blended into the old, so it
 * neither flickers nor swims. Where the movement can't be followed the plain enlargement shows until the next AI frame.
 */
class UpscaleEffect(private val ctx: Context, private val scale: Int, private val every: Int, private val onKey: (ptsUs: Long, ms: Long) -> Unit, private val cancelled: () -> Boolean) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = UpscaleProgram(ctx, scale, every, onKey, cancelled)

    companion object {
        /** Enlargement for a source of this size: 4× for small ones, 2× else, never past 4K; 0 = big enough already. */
        fun scaleFor(w: Int, h: Int): Int { val l = max(w, h); return if (l <= 960) 4 else if (l < 3000) 2 else 0 }
        fun outSize(w: Int, h: Int, scale: Int): Pair<Int, Int> { val k = minOf(scale.toFloat(), 3840f / max(w, h)); return ((w * k / 2).roundToInt() * 2) to ((h * k / 2).roundToInt() * 2) }
    }
}

private class UpscaleProgram(private val ctx: Context, private val scale: Int, private val every: Int, private val onKey: (Long, Long) -> Unit, private val cancelled: () -> Boolean) : BaseGlShaderProgram(false, 1) {
    private val dis = run { check(OpenCVLoader.initLocal()); DISOpticalFlow.create(DISOpticalFlow.PRESET_MEDIUM) }
    private fun pr(fs: String) = GlProgram(PlaceFx.VERTEX, "precision highp float;\nvarying vec2 vTexCoords;\n$fs").also { it.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE) }
    private val copy = pr("uniform sampler2D uTex; void main() { gl_FragColor = vec4(texture2D(uTex, vTexCoords).rgb, 1.0); }")
    private val carry = pr(CARRY); private val add = pr(ADD); private val show = pr(SHOW)
    private var w = 1; private var h = 1; private var ow = 1; private var oh = 1; private var fw = 1; private var fh = 1
    private val small = Tex(); private val full = Tex(); private val last = Tex(); private val hist = arrayOf(Tex(), Tex()); private var cur = 0
    private var flowTex = 0; private var srTex = 0; private var prev: Mat? = null; private var n = 0

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        w = inputWidth; h = inputHeight; val o = UpscaleEffect.outSize(w, h, scale); ow = o.first; oh = o.second
        val k = 512f / max(w, h); fw = (w * minOf(k, 1f)).roundToInt().coerceAtLeast(16); fh = (h * minOf(k, 1f)).roundToInt().coerceAtLeast(16)
        return Size(ow, oh)
    }

    private fun GlProgram.f(n: String, vararg v: Float) { runCatching { if (v.size == 1) setFloatUniform(n, v[0]) else setFloatsUniform(n, v) } }
    private fun draw(p: GlProgram) { p.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4) }

    private fun read(t: Tex): ByteBuffer { val b = ByteBuffer.allocateDirect(t.w * t.h * 4).order(ByteOrder.nativeOrder()); GLES20.glReadPixels(0, 0, t.w, t.h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, b); return b }

    private fun tex(old: Int): Int {
        var id = old; if (id == 0) { val a = IntArray(1); GLES20.glGenTextures(1, a, 0); id = a[0] }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        for (p in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, p, GLES20.GL_LINEAR)
        for (p in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, p, GLES20.GL_CLAMP_TO_EDGE)
        return id
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            if (cancelled()) error("cancelled")
            val saved = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
            // Movement from this frame back to the one before (all pictures bottom row first, like the textures).
            small.ensure(fw, fh, false); small.focus(); copy.use(); copy.setSamplerTexIdUniform("uTex", inputTexId, 0); draw(copy)
            val sb = read(small); val g = ByteArray(fw * fh); var cut = false
            for (i in g.indices) g[i] = ((sb.get(i * 4).toInt() and 255) * 77 + (sb.get(i * 4 + 1).toInt() and 255) * 150 + (sb.get(i * 4 + 2).toInt() and 255) * 29 shr 8).toByte()
            val gray = Mat(fh, fw, CvType.CV_8U); gray.put(0, 0, g)
            val old = prev; var moved = false
            if (old != null) {
                val d = Mat(); org.opencv.core.Core.absdiff(gray, old, d); cut = org.opencv.core.Core.mean(d).`val`[0] > 38; d.release()
                if (!cut) {
                    val fl = Mat(); dis.calc(gray, old, fl); val a = FloatArray(fw * fh * 2); fl.get(0, 0, a); fl.release()
                    val b = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()); b.asFloatBuffer().put(a)
                    // Half-float texture from floats: smooth between its points on every phone.
                    flowTex = tex(flowTex); GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RG16F, fw, fh, 0, GLES30.GL_RG, GLES20.GL_FLOAT, b); moved = true
                }
                old.release()
            }
            prev = gray
            val from = hist[cur]; val to = hist[1 - cur]; to.ensure(ow, oh, true)
            if (moved && from.tex != 0) {
                to.focus(); carry.use(); carry.setSamplerTexIdUniform("uHist", from.tex, 0); carry.setSamplerTexIdUniform("uFlow", flowTex, 1); carry.setSamplerTexIdUniform("uNow", inputTexId, 2); carry.setSamplerTexIdUniform("uLast", last.tex, 3)
                carry.f("uFs", 1f / fw, 1f / fh); carry.f("uPx", 1f / w, 1f / h); draw(carry)
            } else { to.focus(); GLES20.glClearColor(0f, 0f, 0f, 0f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT) }
            cur = 1 - cur
            if (n % every == 0 || cut) {
                val t0 = System.currentTimeMillis()
                full.ensure(w, h, false); full.focus(); copy.use(); copy.setSamplerTexIdUniform("uTex", inputTexId, 0); draw(copy)
                val fb = read(full); val lr = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); lr.copyPixelsFromBuffer(fb)
                val sr = AiImage.upscale(ctx, lr, scale) { if (cancelled()) error("cancelled") }; lr.recycle()
                srTex = tex(srTex); android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, sr, 0); sr.recycle()
                val a = hist[cur]; val b = hist[1 - cur]; b.ensure(ow, oh, true); b.focus()
                add.use(); add.setSamplerTexIdUniform("uHist", a.tex, 0); add.setSamplerTexIdUniform("uSr", srTex, 1); add.setSamplerTexIdUniform("uNow", inputTexId, 2)
                add.f("uPx", 1f / w, 1f / h); draw(add)
                cur = 1 - cur; if (cut) n = 0
                onKey(presentationTimeUs, System.currentTimeMillis() - t0)
            }
            n++
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0]); GLES20.glViewport(0, 0, ow, oh)
            show.use(); show.setSamplerTexIdUniform("uHist", hist[cur].tex, 0); show.setSamplerTexIdUniform("uNow", inputTexId, 1); show.f("uPx", 1f / w, 1f / h); draw(show)
            last.ensure(w, h, false); last.focus(); copy.use(); copy.setSamplerTexIdUniform("uTex", inputTexId, 0); draw(copy)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0]); GLES20.glViewport(0, 0, ow, oh)
            GlUtil.checkGlError(); Pulse.count.incrementAndGet()
        } catch (e: Throwable) { throw VideoFrameProcessingException(if (e is Exception) e else RuntimeException(e), presentationTimeUs) }
    }

    override fun release() {
        super.release()
        for (p in listOf(copy, carry, add, show)) runCatching { p.delete() }
        small.free(); full.free(); last.free(); hist.forEach { it.free() }; for (t in intArrayOf(flowTex, srTex)) if (t != 0) runCatching { GlUtil.deleteTexture(t) }
        prev?.release(); prev = null
    }

    companion object {
        /** Catmull-Rom enlargement in 9 reads. */
        const val BIG = """
uniform sampler2D uNow; uniform vec2 uPx;
vec3 big(vec2 uv) {
  vec2 p = uv / uPx; vec2 c = floor(p - 0.5) + 0.5; vec2 f = p - c;
  vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f)); vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f); vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f)); vec2 w3 = f * f * (-0.5 + 0.5 * f);
  vec2 w12 = w1 + w2; vec2 t0 = (c - 1.0) * uPx; vec2 t3 = (c + 2.0) * uPx; vec2 t12 = (c + w2 / w12) * uPx;
  vec3 r = texture2D(uNow, vec2(t0.x, t0.y)).rgb * w0.x * w0.y + texture2D(uNow, vec2(t12.x, t0.y)).rgb * w12.x * w0.y + texture2D(uNow, vec2(t3.x, t0.y)).rgb * w3.x * w0.y
         + texture2D(uNow, vec2(t0.x, t12.y)).rgb * w0.x * w12.y + texture2D(uNow, vec2(t12.x, t12.y)).rgb * w12.x * w12.y + texture2D(uNow, vec2(t3.x, t12.y)).rgb * w3.x * w12.y
         + texture2D(uNow, vec2(t0.x, t3.y)).rgb * w0.x * w3.y + texture2D(uNow, vec2(t12.x, t3.y)).rgb * w12.x * w3.y + texture2D(uNow, vec2(t3.x, t3.y)).rgb * w3.x * w3.y;
  return clamp(r, 0.0, 1.0);
}
"""
        /** Detail so far, moved along with the picture; a = how much it can be trusted. */
        const val CARRY = """
uniform sampler2D uHist; uniform sampler2D uFlow; uniform sampler2D uNow; uniform sampler2D uLast; uniform vec2 uFs; uniform vec2 uPx;
void main() {
  vec2 q = vTexCoords + texture2D(uFlow, vTexCoords).rg * uFs;
  vec4 d = texture2D(uHist, q);
  float e = 0.0;
  for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++) { vec2 o = (vec2(float(i), float(j)) - 0.5) * uPx * 1.6; vec3 k = abs(texture2D(uNow, vTexCoords + o).rgb - texture2D(uLast, q + o).rgb); e += dot(k, vec3(0.333)); }
  float ok = 1.0 - smoothstep(0.035, 0.11, e * 0.25);
  if (q.x < 0.0 || q.x > 1.0 || q.y < 0.0 || q.y > 1.0) ok = 0.0;
  gl_FragColor = vec4(d.rgb * ok, d.a * ok);
}
"""
        /** What the AI adds over the plain enlargement, blended into the detail already there. */
        const val ADD = BIG + """
uniform sampler2D uHist; uniform sampler2D uSr;
void main() {
  vec3 n = clamp(texture2D(uSr, vTexCoords).rgb - big(vTexCoords), -0.35, 0.35);
  vec4 h = texture2D(uHist, vTexCoords);
  vec3 o = h.a > 0.05 ? h.rgb / h.a : n;
  float k = mix(1.0, 0.55, clamp(h.a, 0.0, 1.0));
  gl_FragColor = vec4(mix(o, n, k), 1.0);
}
"""
        const val SHOW = BIG + """
uniform sampler2D uHist;
void main() { gl_FragColor = vec4(clamp(big(vTexCoords) + texture2D(uHist, vTexCoords).rgb * 0.92, 0.0, 1.0), 1.0); }
"""
    }
}
