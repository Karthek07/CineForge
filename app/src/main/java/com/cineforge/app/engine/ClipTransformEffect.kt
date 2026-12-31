@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import com.cineforge.app.safeIn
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
    /** Overlays: transparent (premultiplied alpha) outside the picture instead of black. */
    private val alphaOut: Boolean = false,
    /** 16-bit float frames for SDR too (4K exports): no banding through heavy grades. */
    private val deep: Boolean = false,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        ClipTransformProgram(useHdr, holder, clipId, outWidth, outHeight, alphaOut, deep)
}

/**
 * Output pixel → source pixel, as used by the shader (and by the UI / tracking). Everything — crop
 * editor warp, fit, Ken Burns, stabilization — is folded into ONE 3×3 homography [h], so the
 * picture is resampled once, straight from the decoded frame.
 */
class TransformMapping(
    /** Output px → source px (projective, row-major, y down). */
    val h: DoubleArray,
    /** Output px → picture px (affine part only, row-major), for the picture's anti-aliased edges. */
    val pic: DoubleArray,
    /** Visible part of the picture (old crop sliders), picture px: x0, y0, x1, y1. */
    val crop: FloatArray,
    /** Picture pixels per output pixel. */
    val picFoot: Float,
    /** Picture (crop box) size in pixels. */
    val picW: Float = 1f,
    val picH: Float = 1f,
) {
    private val hInv: DoubleArray by lazy { Geometry.inv(h) }

    fun toSource(px: Double, py: Double): DoubleArray = Geometry.apply(h, px, py)
    fun toOutput(sx: Double, sy: Double): DoubleArray = Geometry.apply(hInv, sx, sy)

    /** Source pixels per output pixel around output point (px, py) (√|det J|). */
    fun scaleAt(px: Double, py: Double): Double {
        val w = h[6] * px + h[7] * py + h[8]
        val s = toSource(px, py)
        val exx = (h[0] - s[0] * h[6]) / w; val exy = (h[3] - s[1] * h[6]) / w
        val eyx = (h[1] - s[0] * h[7]) / w; val eyy = (h[4] - s[1] * h[7]) / w
        return kotlin.math.sqrt(kotlin.math.abs(exx * eyy - exy * eyx))
    }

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
            val ka = c; val kb = s; val kc = -s; val kd = c
            val ccx = srcW / 2f
            val ccy = srcH / 2f
            val dx = st.cx[i] * srcH * z
            val dy = st.cy[i] * srcH * z
            val ox = ccx - (ka * (ccx + dx) + kb * (ccy + dy))
            val oy = ccy - (kc * (ccx + dx) + kd * (ccy + dy))
            val sm = Geometry.affine(ka.toDouble(), kb.toDouble(), kc.toDouble(), kd.toDouble(), ox.toDouble(), oy.toDouble())
            return TransformMapping(Geometry.mul(sm, m.h), m.pic, m.crop, m.picFoot, m.picW, m.picH)
        }

        /**
         * [edit] = the crop editor's view: the whole oriented, warped picture fitted at
         * [Geometry.EDIT_ZOOM] with nothing cropped, so the box can be dragged over it.
         */
        fun of(t: ClipTransform, srcW: Float, srcH: Float, dstW: Float, dstH: Float, edit: Boolean = false): TransformMapping {
            val (oW, oH) = Geometry.orientedSize(t, srcW, srcH)
            val rect = if (edit) doubleArrayOf(-oW / 2.0, -oH / 2.0, oW / 2.0, oH / 2.0)
            else Geometry.effectiveRect(t, oW, oH)
            val picW = max(1.0, rect[2] - rect[0]).toFloat()
            val picH = max(1.0, rect[3] - rect[1]).toFloat()
            val g0 = Geometry.pictureToSource(t, srcW, srcH, rect)
            val tt = if (edit) ClipTransform(scale = Geometry.EDIT_ZOOM) else t
            val fit = min(dstW / picW, dstH / picH)
            val k = tt.scale.coerceIn(0.01f, 100f)
            val g = 1f / (fit * k)
            val th = Math.toRadians(tt.rotation.toDouble())
            val cs = cos(th).toFloat()
            val sn = sin(th).toFloat()
            val fx = if (tt.flipH) -1f else 1f
            val fy = if (tt.flipV) -1f else 1f
            // Forward: p = Cd + T + R(θ)·F·(k·fit)·(c − Cpic)  →  inverse M = g·F·R(−θ).
            val a = g * fx * cs
            val b = g * fx * sn
            val c = -g * fy * sn
            val d = g * fy * cs
            val ox = dstW / 2f + tt.x * dstW
            val oy = dstH / 2f + tt.y * dstH
            val tx = picW / 2f - (a * ox + b * oy)
            val ty = picH / 2f - (c * ox + d * oy)
            val pic = Geometry.affine(a.toDouble(), b.toDouble(), c.toDouble(), d.toDouble(), tx.toDouble(), ty.toDouble())
            var h = Geometry.mul(g0, pic)
            val n = h[8]
            if (kotlin.math.abs(n) > 1e-12) h = DoubleArray(9) { h[it] / n }
            val crop = if (edit) floatArrayOf(-1e7f, -1e7f, 1e7f, 1e7f) else {
                val l = tt.cropL.coerceIn(0f, 0.95f)
                val r = tt.cropR.safeIn(0f, 0.95f - l)
                val tp = tt.cropT.coerceIn(0f, 0.95f)
                val bt = tt.cropB.safeIn(0f, 0.95f - tp)
                floatArrayOf(l * picW, tp * picH, picW * (1f - r), picH * (1f - bt))
            }
            return TransformMapping(h, pic, crop, g, picW, picH)
        }
    }
}

internal class ClipTransformProgram(
    useHdr: Boolean,
    private val holder: ParamsHolder,
    private val clipId: String,
    private val fullW: Int,
    private val fullH: Int,
    private val alphaOut: Boolean,
    deep: Boolean = false,
) : androidx.media3.effect.SmoothPreview.Sized(/* useHighPrecisionColorComponents= */ useHdr || deep) {

    private val program: GlProgram
    private var outW = fullW
    private var outH = fullH
    private var scale = 1f
    private var srcW = 1
    private var srcH = 1

    init {
        try {
            program = Programs.get("place", VERTEX, FRAGMENT)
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
        outW = ((fullW * scale / 2f).toInt() * 2).coerceAtLeast(16); outH = ((fullH * scale / 2f).toInt() * 2).coerceAtLeast(16)
        return Size(outW, outH)
    }

    /** While the preview plays, all effects work on as many pixels as the screen shows; a paused picture is full size. */
    override fun resized(): Boolean {
        val k = if (holder.realtime && !alphaOut) holder.playScale else 1f
        if (k == scale) return false
        scale = k
        return true
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val t = holder.transformAt(clipId, presentationTimeUs)
            val edit = holder.cropEditClipId == clipId
            val sqW = srcW * t.squeeze.coerceIn(1f, 2.5f)   // anamorphic: the picture is wider than the recorded frame
            var m = TransformMapping.of(t, sqW, srcH.toFloat(), outW.toFloat(), outH.toFloat(), edit)
            holder.stabAt(clipId, presentationTimeUs)?.let { (st, i) ->
                m = TransformMapping.withStab(m, st, i, sqW, srcH.toFloat())
            }
            program.use()
            program.setSamplerTexIdUniform("uTex", inputTexId, 0)
            set("uSrc", sqW, srcH.toFloat())
            set("uDst", outW.toFloat(), outH.toFloat())
            val h = m.h
            set("uH0", h[0].toFloat(), h[1].toFloat(), h[2].toFloat())
            set("uH1", h[3].toFloat(), h[4].toFloat(), h[5].toFloat())
            set("uH2", h[6].toFloat(), h[7].toFloat(), h[8].toFloat())
            val q = m.pic
            set("uP", q[0].toFloat(), q[1].toFloat(), q[3].toFloat(), q[4].toFloat())
            set("uPT", q[2].toFloat(), q[5].toFloat())
            set("uCrop", m.crop[0], m.crop[1], m.crop[2], m.crop[3])
            set("uPicFoot", m.picFoot)
            set("uAlpha", if (alphaOut) 1f else 0f)
            set("uFast", if (holder.realtime) 1f else 0f)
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
            Programs.drop(program)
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
uniform vec3 uH0;
uniform vec3 uH1;
uniform vec3 uH2;
uniform vec4 uP;
uniform vec2 uPT;
uniform vec4 uCrop;
uniform float uPicFoot;
uniform float uAlpha;
uniform float uFast; // live preview: 4 taps max when shrinking 4K/8K (export keeps 16)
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
  vec4 none = vec4(0.0, 0.0, 0.0, 1.0 - uAlpha);

  // Picture space (affine): anti-aliased crop box / old crop lines.
  vec2 c = vec2(uP.x * p.x + uP.y * p.y, uP.z * p.x + uP.w * p.y) + uPT;
  vec2 dc = min(c - uCrop.xy, uCrop.zw - c) / uPicFoot;
  float cov = clamp(dc.x + 0.5, 0.0, 1.0) * clamp(dc.y + 0.5, 0.0, 1.0);

  // Source space (projective): warp + fit + Ken Burns + stabilization in one homography.
  vec3 q = vec3(p, 1.0);
  vec3 hs = vec3(dot(uH0, q), dot(uH1, q), dot(uH2, q));
  if (cov <= 0.0 || hs.z <= 1e-6) { gl_FragColor = none; return; }
  float iz = 1.0 / hs.z;
  vec2 s = hs.xy * iz;
  // Per-pixel footprint (Jacobian columns): keystone squeezes one side and stretches the other.
  vec2 ex = (vec2(uH0.x, uH1.x) - s * uH2.x) * iz;
  vec2 ey = (vec2(uH0.y, uH1.y) - s * uH2.y) * iz;
  vec2 grad = vec2(length(vec2(ex.x, ey.x)), length(vec2(ex.y, ey.y)));
  vec2 ds = min(s, uSrc - s) / max(grad, vec2(1e-6));
  cov *= clamp(ds.x + 0.5, 0.0, 1.0) * clamp(ds.y + 0.5, 0.0, 1.0);
  if (cov <= 0.0) { gl_FragColor = none; return; }

  float foot = max(length(ex), length(ey));
  vec4 col;
  if (foot <= 1.0001) {
    col = bicubic(toUv(s));
  } else if (foot <= 2.0 || uFast > 0.5) {
    col = vec4(0.0);
    for (int j = 0; j < 2; j++) {
      for (int i = 0; i < 2; i++) {
        vec2 o = (float(i) - 0.5) * 0.5 * ex + (float(j) - 0.5) * 0.5 * ey;
        col += texture2D(uTex, toUv(s + o));
      }
    }
    col *= 0.25;
  } else {
    col = vec4(0.0);
    for (int j = 0; j < 4; j++) {
      for (int i = 0; i < 4; i++) {
        vec2 o = ((float(i) + 0.5) * 0.25 - 0.5) * ex + ((float(j) + 0.5) * 0.25 - 0.5) * ey;
        col += texture2D(uTex, toUv(s + o));
      }
    }
    col *= 0.0625;
  }
  // Premultiplied: opaque black outside the picture on the main track, transparent on overlays.
  gl_FragColor = vec4(col.rgb * cov, mix(1.0, cov * col.a, uAlpha));
}
"""
    }
}
