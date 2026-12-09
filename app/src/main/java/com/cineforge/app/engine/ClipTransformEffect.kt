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
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Places a clip in the movie frame: fit + position + scale + rotation + flip + crop, keyframed
 * (Ken Burns). It replaces Media3's Presentation so the picture is resampled ONCE, straight from
 * the decoded source frame:
 *  - zooming in uses a 9-tap Catmull-Rom bicubic filter (sharp, no bilinear softness), so a slow
 *    push-in on 4K/8K footage stays crisp in the export;
 *  - zooming out / downscaling (8K into a 4K or 1080p frame) supersamples the pixel footprint along
 *    the rotated axes, so fine detail doesn't shimmer or alias while it moves;
 *  - the clip's edges and crop lines are anti-aliased analytically (no jaggies when rotated).
 * Values are read from [ParamsHolder] on every frame at the frame's composition time, so the
 * preview reacts live and preview == export.
 */
class ClipTransformEffect(
    private val holder: ParamsHolder,
    private val clipId: String,
    private val outWidth: Int,
    private val outHeight: Int,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        ClipTransformProgram(useHdr, holder, clipId, outWidth, outHeight)
}

/** Inverse mapping output pixel → source pixel, as used by the shader (and by the UI overlay). */
data class TransformMapping(
    /** s = (a·px + b·py + tx, c·px + d·py + ty), pixels, y down. */
    val a: Float, val b: Float, val c: Float, val d: Float, val tx: Float, val ty: Float,
    /** Source pixels per output pixel. */
    val footprint: Float,
    /** Visible source rectangle (after crop), pixels, y down. */
    val x0: Float, val y0: Float, val x1: Float, val y1: Float,
) {
    companion object {
        /**
         * Adds a stabilization correction in front of [m]. The correction maps the source frame to
         * the steady frame: C(s) = Cc + Z·(e^cs·R(ca)·(s − Cc) + d), so a sample at s' is read from
         * s = Cc + R(−ca)·e^−cs·((s' − Cc)/Z − d).
         */
        fun withStab(m: TransformMapping, st: StabTrack, i: Int, srcW: Float, srcH: Float): TransformMapping {
            val z = st.zoom
            val k = exp(-st.cs[i]) / z
            val c = cos(st.ca[i]) * k
            val s = sin(st.ca[i]) * k
            // K = [[c, s], [-s, c]] (already scaled); s = K·s' + (Cc − K·Cc − K·d·Z)
            val ka = c; val kb = s; val kc = -s; val kd = c
            val ccx = srcW / 2f
            val ccy = srcH / 2f
            val dx = st.cx[i] * srcH * z
            val dy = st.cy[i] * srcH * z
            val ox = ccx - (ka * (ccx + dx) + kb * (ccy + dy))
            val oy = ccy - (kc * (ccx + dx) + kd * (ccy + dy))
            return m.copy(
                a = ka * m.a + kb * m.c, b = ka * m.b + kb * m.d,
                c = kc * m.a + kd * m.c, d = kc * m.b + kd * m.d,
                tx = ka * m.tx + kb * m.ty + ox, ty = kc * m.tx + kd * m.ty + oy,
                footprint = m.footprint * k,
            )
        }

        fun of(t: ClipTransform, srcW: Float, srcH: Float, dstW: Float, dstH: Float): TransformMapping {
            val fit = min(dstW / srcW, dstH / srcH)
            val k = t.scale.coerceIn(0.01f, 100f)
            val g = 1f / (fit * k)
            val th = Math.toRadians(t.rotation.toDouble())
            val cs = cos(th).toFloat()
            val sn = sin(th).toFloat()
            val fx = if (t.flipH) -1f else 1f
            val fy = if (t.flipV) -1f else 1f
            // Forward: p = Cd + T + R(θ)·F·(k·fit)·(s − Cs)  →  inverse M = g·F·R(−θ).
            val a = g * fx * cs
            val b = g * fx * sn
            val c = -g * fy * sn
            val d = g * fy * cs
            val ox = dstW / 2f + t.x * dstW
            val oy = dstH / 2f + t.y * dstH
            val tx = srcW / 2f - (a * ox + b * oy)
            val ty = srcH / 2f - (c * ox + d * oy)
            val l = t.cropL.coerceIn(0f, 0.95f)
            val r = t.cropR.coerceIn(0f, 0.95f - l)
            val tp = t.cropT.coerceIn(0f, 0.95f)
            val bt = t.cropB.coerceIn(0f, 0.95f - tp)
            return TransformMapping(
                a, b, c, d, tx, ty, g,
                l * srcW, tp * srcH, srcW * (1f - r), srcH * (1f - bt),
            )
        }
    }
}

private class ClipTransformProgram(
    useHdr: Boolean,
    private val holder: ParamsHolder,
    private val clipId: String,
    private val outW: Int,
    private val outH: Int,
) : BaseGlShaderProgram(/* useHighPrecisionColorComponents= */ useHdr, /* texturePoolCapacity= */ 1) {

    private val program: GlProgram
    private var srcW = 1
    private var srcH = 1

    init {
        try {
            program = GlProgram(VERTEX, FRAGMENT)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        program.setBufferAttribute(
            "aFramePosition",
            GlUtil.getNormalizedCoordinateBounds(),
            GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
        )
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        srcW = max(1, inputWidth)
        srcH = max(1, inputHeight)
        return Size(outW, outH)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val t = holder.transformAt(clipId, presentationTimeUs)
            var m = TransformMapping.of(t, srcW.toFloat(), srcH.toFloat(), outW.toFloat(), outH.toFloat())
            holder.stabAt(clipId, presentationTimeUs)?.let { (st, i) ->
                m = TransformMapping.withStab(m, st, i, srcW.toFloat(), srcH.toFloat())
            }
            program.use()
            program.setSamplerTexIdUniform("uTex", inputTexId, 0)
            set("uSrc", srcW.toFloat(), srcH.toFloat())
            set("uDst", outW.toFloat(), outH.toFloat())
            set("uM", m.a, m.b, m.c, m.d)
            set("uT", m.tx, m.ty)
            set("uCrop", m.x0, m.y0, m.x1, m.y1)
            set("uFoot", m.footprint)
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    private fun set(name: String, vararg v: Float) {
        try {
            if (v.size == 1) program.setFloatUniform(name, v[0]) else program.setFloatsUniform(name, v)
        } catch (e: NullPointerException) {
            // optimised away by the driver
        }
    }

    override fun release() {
        super.release()
        try {
            program.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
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

        const val FRAGMENT = """
precision highp float;
uniform sampler2D uTex;
uniform vec2 uSrc;
uniform vec2 uDst;
uniform vec4 uM;
uniform vec2 uT;
uniform vec4 uCrop;
uniform float uFoot;
varying vec2 vTexCoords;

// source pixel (y down) -> texture coordinate (y up)
vec2 toUv(vec2 s) { return vec2(s.x / uSrc.x, 1.0 - s.y / uSrc.y); }

// 9-tap Catmull-Rom bicubic using bilinear taps (Jimenez / Pettineo).
vec4 bicubic(vec2 uv) {
  vec2 sp = uv * uSrc;
  vec2 p1 = floor(sp - 0.5) + 0.5;
  vec2 f = sp - p1;
  vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
  vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
  vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
  vec2 w3 = f * f * (-0.5 + 0.5 * f);
  vec2 w12 = w1 + w2;
  vec2 t0 = (p1 - 1.0) / uSrc;
  vec2 t3 = (p1 + 2.0) / uSrc;
  vec2 t12 = (p1 + w2 / w12) / uSrc;
  vec4 r = texture2D(uTex, vec2(t0.x, t0.y)) * (w0.x * w0.y);
  r += texture2D(uTex, vec2(t12.x, t0.y)) * (w12.x * w0.y);
  r += texture2D(uTex, vec2(t3.x, t0.y)) * (w3.x * w0.y);
  r += texture2D(uTex, vec2(t0.x, t12.y)) * (w0.x * w12.y);
  r += texture2D(uTex, vec2(t12.x, t12.y)) * (w12.x * w12.y);
  r += texture2D(uTex, vec2(t3.x, t12.y)) * (w3.x * w12.y);
  r += texture2D(uTex, vec2(t0.x, t3.y)) * (w0.x * w3.y);
  r += texture2D(uTex, vec2(t12.x, t3.y)) * (w12.x * w3.y);
  r += texture2D(uTex, vec2(t3.x, t3.y)) * (w3.x * w3.y);
  return max(r, vec4(0.0));
}

void main() {
  vec2 p = vec2(vTexCoords.x * uDst.x, (1.0 - vTexCoords.y) * uDst.y);
  vec2 s = vec2(uM.x * p.x + uM.y * p.y, uM.z * p.x + uM.w * p.y) + uT;

  // Analytic edge coverage in output pixels (anti-aliased borders and crop lines).
  vec2 dist = min(s - uCrop.xy, uCrop.zw - s) / uFoot;
  float cov = clamp(dist.x + 0.5, 0.0, 1.0) * clamp(dist.y + 0.5, 0.0, 1.0);
  if (cov <= 0.0) { gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0); return; }

  vec4 c;
  if (uFoot <= 1.0001) {
    c = bicubic(toUv(s));
  } else {
    // Footprint axes in source pixels: columns of the inverse matrix.
    vec2 ex = vec2(uM.x, uM.z);
    vec2 ey = vec2(uM.y, uM.w);
    c = vec4(0.0);
    if (uFoot <= 2.0) {
      for (int j = 0; j < 2; j++) {
        for (int i = 0; i < 2; i++) {
          vec2 o = (float(i) - 0.5) * 0.5 * ex + (float(j) - 0.5) * 0.5 * ey;
          c += texture2D(uTex, toUv(s + o));
        }
      }
      c *= 0.25;
    } else {
      for (int j = 0; j < 4; j++) {
        for (int i = 0; i < 4; i++) {
          vec2 o = ((float(i) + 0.5) * 0.25 - 0.5) * ex + ((float(j) + 0.5) * 0.25 - 0.5) * ey;
          c += texture2D(uTex, toUv(s + o));
        }
      }
      c *= 0.0625;
    }
  }
  gl_FragColor = vec4(c.rgb * cov, 1.0);
}
"""
    }
}
