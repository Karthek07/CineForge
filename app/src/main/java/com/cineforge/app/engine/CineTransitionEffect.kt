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
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * Cut-centred cinematic transitions for one clip. Frames arrive with composition timestamps, so
 * the effect knows where it sits relative to the cut before it ([ClipTransitions.incoming]) and
 * the cut after it ([ClipTransitions.outgoing]). Every look is computed per pixel in linear light
 * at the frame's own resolution, so it stays sharp in 4K/8K export.
 */
class CineTransitionEffect(
    private val plan: ClipTransitions,
    private val holder: ParamsHolder,
    private val deep: Boolean = false,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        CineTransitionShaderProgram(useHdr, plan, holder, deep)
}

/** Envelope easing: r is 0 far from the cut and 1 at the cut. */
fun transitionEase(r: Float, easing: Int): Float {
    val x = r.coerceIn(0f, 1f)
    return when (easing) {
        0 -> x
        2 -> if (x <= 0f) 0f else (2f.pow(10f * x) - 1f) / 1023f
        3 -> sin(x * PI.toFloat() / 2f)
        else -> x * x * (3f - 2f * x)
    }
}

private class CineTransitionShaderProgram(
    private val useHdr: Boolean,
    private val plan: ClipTransitions,
    private val holder: ParamsHolder,
    deep: Boolean = false,
) : BaseGlShaderProgram(/* useHighPrecisionColorComponents= */ useHdr || deep, /* texturePoolCapacity= */ 1) {

    private val program: GlProgram = try {
        Programs.get("cut", VERTEX_SHADER, FRAGMENT_SHADER)
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }
    private var width = 1
    private var height = 1

    init {
        program.setBufferAttribute(
            "aFramePosition",
            GlUtil.getNormalizedCoordinateBounds(),
            GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
        )
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        width = inputWidth
        height = inputHeight
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val local = presentationTimeUs - plan.clipStartUs
            val inc = plan.incoming
            val out = plan.outgoing
            var half: TransitionHalf? = null
            var r = 0f
            if (inc != null && local < inc.halfUs) {
                half = inc
                r = 1f - local.toFloat() / inc.halfUs
            } else if (out != null && local > plan.clipLengthUs - out.halfUs) {
                half = out
                r = 1f - (plan.clipLengthUs - local).toFloat() / out.halfUs
            }
            program.use()
            program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            if (half == null) {
                f("uType", 0f)
            } else {
                val e = transitionEase(r, half.easing)
                val g = if (half.side < 0) 0.5f * e else 1f - 0.5f * e
                val (dx, dy) = when (half.direction) {
                    1 -> 1f to 0f
                    2 -> 0f to 1f
                    3 -> 0f to -1f
                    else -> -1f to 0f
                }
                f("uType", half.shader.toFloat())
                f("uSide", half.side.toFloat())
                f("uE", e)
                f("uG", g)
                f("uVariant", half.direction.toFloat())
                f("uAmt", half.intensity)
                f("uSeed", half.seed)
                v2("uDir", dx, dy)
            }
            f("uTime", ((presentationTimeUs / 1000L) % 600_000L) / 1000f)
            f("uAspect", width.toFloat() / height.toFloat())
            v2("uTexel", 1f / width, 1f / height)
            f("uHdr", if (useHdr) 1f else 0f)
            f("uWhite", holder.hdrWhite)
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    private fun f(name: String, value: Float) {
        try {
            program.setFloatUniform(name, value)
        } catch (e: NullPointerException) {
            // uniform optimised away by the driver
        }
    }

    private fun v2(name: String, x: Float, y: Float) {
        try {
            program.setFloatsUniform(name, floatArrayOf(x, y))
        } catch (e: NullPointerException) {
            // uniform optimised away by the driver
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
        private const val VERTEX_SHADER = """
attribute vec4 aFramePosition;
varying vec2 vTexCoords;
void main() {
  gl_Position = aFramePosition;
  vTexCoords = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""

        const val FRAGMENT_SHADER = """
precision highp float;
uniform sampler2D uTexSampler;
varying vec2 vTexCoords;

uniform float uType;
uniform float uSide;
uniform float uE;
uniform float uG;
uniform float uVariant;
uniform float uAmt;
uniform float uSeed;
uniform float uTime;
uniform float uAspect;
uniform float uHdr;
uniform float uWhite;
uniform vec2 uDir;
uniform vec2 uTexel;

// ------------------------------------------------------------ helpers
vec2 mirrorUv(vec2 uv) { return 1.0 - abs(1.0 - mod(uv, 2.0)); }
vec3 toLin(vec3 c) { return uHdr > 0.5 ? max(c, 0.0) / uWhite : pow(max(c, 0.0), vec3(2.2)); }
vec3 tapL(vec2 uv) { return toLin(texture2D(uTexSampler, mirrorUv(uv)).rgb); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

float hash12(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * 0.1031);
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}
vec2 hash22(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.xx + p3.yz) * p3.zy);
}
float vnoise(vec2 p) {
  vec2 i = floor(p);
  vec2 f = fract(p);
  vec2 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
  float a = hash12(i);
  float b = hash12(i + vec2(1.0, 0.0));
  float c = hash12(i + vec2(0.0, 1.0));
  float d = hash12(i + vec2(1.0, 1.0));
  return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}
float fbm(vec2 p) {
  float s = 0.0;
  float a = 0.5;
  mat2 m = mat2(1.6, 1.2, -1.2, 1.6);
  for (int i = 0; i < 6; i++) {
    s += a * vnoise(p);
    p = m * p + 17.13;
    a *= 0.5;
  }
  return s / 0.984;
}
vec2 rot2(vec2 p, float a) { float c = cos(a); float s = sin(a); return vec2(c * p.x - s * p.y, s * p.x + c * p.y); }

// Aspect-correct centred coordinates: x in [-aspect/2, aspect/2], y in [-0.5, 0.5].
vec2 cq(vec2 uv) { return (uv - 0.5) * vec2(uAspect, 1.0); }
float jitter() { return hash12(gl_FragCoord.xy + fract(uTime * 7.31) * 113.0); }

// Gaussian-weighted line blur centred on p along vector v (uv units), 40 jittered taps.
vec3 lineBlur(vec2 p, vec2 v) {
  if (dot(v, v) < 1e-10) return tapL(p);
  vec3 acc = vec3(0.0);
  float ws = 0.0;
  float j = jitter();
  for (int i = 0; i < 40; i++) {
    float t = (float(i) + j) / 40.0 - 0.5;
    float w = exp(-t * t * 7.0);
    acc += tapL(p + v * t) * w;
    ws += w;
  }
  return acc / ws;
}

// Radial (zoom) blur towards c, strength k (fraction of distance), 40 jittered taps.
vec3 radialBlur(vec2 p, vec2 c, float k) {
  if (k < 1e-4) return tapL(p);
  vec3 acc = vec3(0.0);
  float ws = 0.0;
  float j = jitter();
  for (int i = 0; i < 40; i++) {
    float t = (float(i) + j) / 40.0;
    float w = 1.0 - t * 0.6;
    acc += tapL(c + (p - c) * (1.0 - k * t)) * w;
    ws += w;
  }
  return acc / ws;
}

vec3 softClip(vec3 x) {
  vec3 hi = 0.8 + 0.2 * (1.0 - exp(-(x - 0.8) * 5.0));
  return mix(x, hi, step(0.8, x));
}

// ------------------------------------------------------------ camera moves
vec3 fxWhip(vec2 uv) {
  float e = uE;
  vec2 off = uDir * (e * e * 0.85 * uAmt) * (uSide < 0.0 ? 1.0 : -1.0);
  float len = (0.04 + 0.34 * uAmt) * smoothstep(0.0, 1.0, e);
  return lineBlur(uv - off, uDir * len);
}

vec3 fxZoom(vec2 uv) {
  float e = uE;
  float k = e * e;
  float s = uVariant < 0.5 ? 1.0 + k * 1.5 * uAmt : 1.0 / (1.0 + k * 0.7 * uAmt);
  vec2 c = vec2(0.5);
  vec2 p = c + (uv - c) / s;
  return radialBlur(p, c, 0.45 * uAmt * smoothstep(0.0, 1.0, e));
}

vec3 fxPush(vec2 uv) {
  float e = uE;
  vec2 off = uDir * 0.5 * e * (uSide < 0.0 ? 1.0 : -1.0);
  vec2 c = vec2(0.5) + off;
  float sc = 1.0 - 0.03 * e * uAmt;            // panel recedes slightly: parallax depth
  vec2 p = c + (uv - c) / sc - off;
  float along = dot(p - 0.5, uDir) + 0.5;      // 0..1 across the panel along the move
  float blurLen = 0.16 * uAmt * sin(e * 1.5708);
  vec3 col = lineBlur(p, uDir * blurLen);
  // Area outside the panel: the trailing smear, pushed into depth (darker, softer).
  float inside = smoothstep(-0.002, 0.002, along) * (1.0 - smoothstep(0.998, 1.002, along));
  float perp = abs(dot(p - 0.5, vec2(-uDir.y, uDir.x)));
  inside *= 1.0 - smoothstep(0.498, 0.502, perp);
  vec3 depth = lineBlur(p, uDir * (blurLen * 2.0 + 0.05)) * 0.22;
  float edgeDist = min(abs(along), abs(along - 1.0));
  float shadow = 1.0 - 0.55 * exp(-edgeDist * 40.0) * e;
  return mix(depth * shadow, col, inside);
}

vec2 shakeAt(float t) {
  return vec2(vnoise(vec2(t * 21.0, uSeed)), vnoise(vec2(uSeed + 7.3, t * 23.0))) * 2.0 - 1.0;
}
vec3 fxShake(vec2 uv) {
  float e = uE;
  float amp = 0.04 * uAmt * pow(e, 1.5);
  vec2 o = shakeAt(uTime) * amp;
  vec2 o2 = shakeAt(uTime - 0.016) * amp;
  float rot = (vnoise(vec2(uTime * 17.0, uSeed + 3.1)) * 2.0 - 1.0) * 0.045 * uAmt * e;
  float zoom = 1.0 + amp * 2.4 + 0.03 * e * uAmt;
  vec2 asp = vec2(uAspect, 1.0);
  vec2 p = 0.5 + rot2((uv - 0.5) * asp, rot) / asp / zoom + o;
  vec3 col = lineBlur(p, (o - o2) * 3.0 + vec2(0.0, 1e-5));
  return col * (1.0 + pow(e, 6.0) * 0.8 * uAmt);
}

vec3 fxRamp(vec2 uv) {
  float e = uE;
  float k = e * e * e;
  vec2 c = vec2(0.5);
  vec2 p = c + (uv - c) / (1.0 + 0.07 * k * uAmt);
  return radialBlur(p, c, 0.14 * uAmt * k);
}

// ------------------------------------------------------------ lens & light
vec3 fxLeak(vec2 uv, vec3 col) {
  float e = uE;
  vec2 q = cq(uv);
  vec2 p = q * 1.15 + uSeed - uDir * (uG - 0.5) * 1.4;
  vec2 w = vec2(fbm(p * 0.9 + uTime * 0.11), fbm(p * 0.9 + vec2(5.2, 1.3) - uTime * 0.09));
  float n = fbm(p * 0.75 + w * 1.7);
  float s = dot(q, uDir) * 0.75 - (uG - 0.5) * 2.2;
  float band = exp(-s * s * 2.5);
  float m = smoothstep(0.38, 0.85, n) * (0.3 + 0.7 * band) + band * 0.18;
  vec3 warm = mix(vec3(1.0, 0.28, 0.05), vec3(1.0, 0.74, 0.38), smoothstep(0.5, 0.95, n));
  warm = mix(warm, vec3(1.0, 0.22, 0.32), smoothstep(0.45, 0.75, w.x) * 0.45);
  float strength = e * e * (1.1 + 3.6 * pow(e, 4.0)) * uAmt;
  return col * (1.0 + e * e * 0.4 * uAmt) + warm * (m * strength + pow(e, 5.0) * 1.1 * uAmt);
}

vec3 fxBurn(vec2 uv, vec3 col) {
  float e = uE;
  vec2 q = cq(uv);
  vec2 p = q * 2.1 + uSeed;
  float n = fbm(p + vec2(fbm(p * 1.7 + uTime * 0.35), fbm(p * 1.7 - uTime * 0.28)) * 0.9);
  n += (vnoise(q * 40.0 + uSeed) - 0.5) * 0.05;           // crisp micro-edge detail
  vec2 hot = (hash22(vec2(uSeed, 2.7)) - 0.5) * vec2(uAspect, 1.0) * 0.7;
  float field = n * 0.85 + (1.0 - length(q - hot)) * 0.55;
  float th = 1.35 - pow(e, 2.6) * (1.0 + 0.3 * uAmt);
  float burnt = smoothstep(th, th + 0.05, field);
  float rim = smoothstep(th - 0.14, th, field);
  float scorch = smoothstep(th - 0.32, th - 0.1, field);
  float flicker = 0.85 + 0.3 * hash12(vec2(floor(uTime * 24.0), uSeed));
  vec3 c = col * (1.0 - 0.65 * scorch) * (1.0 + 0.6 * e);
  c += vec3(1.0, 0.3, 0.04) * 3.5 * flicker * clamp(rim - burnt, 0.0, 1.0);
  c = mix(c, vec3(1.0, 0.86, 0.62) * 6.0 * flicker, burnt);
  c += vec3(1.0, 0.45, 0.12) * pow(e, 6.0) * 1.3 * flicker * uAmt;
  return c;
}

vec3 fxFlare(vec2 uv, vec3 col) {
  float e = uE;
  vec2 q = cq(uv);
  vec2 ext = vec2(uAspect * 0.62, 0.62);
  vec2 perpOff = vec2(-uDir.y, uDir.x) * 0.06;
  vec2 c = uDir * (uG - 0.5) * 2.0 * ext + perpOff;
  vec2 d = q - c;
  float streak = exp(-abs(d.y) * 110.0) / (1.0 + abs(d.x) * 1.2);
  float streak2 = exp(-abs(d.y) * 26.0) / (1.0 + abs(d.x) * 3.0) * 0.35;
  float core = exp(-length(d) * 9.0) + 0.35 * exp(-length(d) * 2.5);
  vec3 light = vec3(0.25, 0.55, 1.0) * (streak + streak2) * 2.2 + vec3(1.0, 0.94, 0.88) * core * 1.6;
  for (int k = 1; k <= 3; k++) {
    vec2 gp = -c * (0.35 * float(k));
    float r = 0.035 * float(k) + 0.02;
    float gd = length(q - gp);
    float disc = smoothstep(r, r - 0.012, gd) * 0.08 + exp(-abs(gd - r) * 140.0) * 0.06;
    light += vec3(0.4, 0.75, 1.0) * disc;
  }
  // Real anamorphic streaks out of the frame's own highlights, along this row.
  vec3 hs = vec3(0.0);
  float j = jitter();
  for (int i = 0; i < 24; i++) {
    float t = ((float(i) + j) / 24.0 - 0.5) * 0.6;
    vec3 s = tapL(uv + vec2(t, 0.0));
    hs += max(s - 0.7, 0.0) * exp(-abs(t) * 6.0);
  }
  light += vec3(0.3, 0.55, 1.0) * luma(hs) * 0.5;
  float a = e * (0.45 + 1.4 * e * e) * uAmt;
  return col + light * a + vec3(0.65, 0.8, 1.0) * pow(e, 6.0) * 1.0 * uAmt;
}

vec3 fxFlash(vec2 uv, vec3 col) {
  float e = uE;
  vec3 glow = vec3(0.0);
  float r = 0.012 * e;
  for (int i = 0; i < 8; i++) {
    float a = float(i) * 0.785398;
    glow += tapL(uv + vec2(cos(a) / uAspect, sin(a)) * r);
  }
  glow /= 8.0;
  vec3 c = mix(col, glow, e * 0.5) * exp2(pow(e, 2.5) * 4.5 * uAmt);
  vec3 tint = uVariant < 0.5 ? vec3(1.0) : vec3(1.0, 0.78, 0.5);
  return c + tint * pow(e, 4.0) * 2.2 * uAmt;
}

vec3 fxDefocus(vec2 uv) {
  float e = uE;
  vec2 p = 0.5 + (uv - 0.5) / (1.0 + 0.035 * e * uAmt);   // focus breathing
  float R = 0.045 * pow(e, 1.4) * uAmt;
  if (R < 0.0004) return tapL(p);
  vec3 acc = vec3(0.0);
  float ws = 0.0;
  float rot = jitter() * 6.2831853;
  for (int i = 0; i < 72; i++) {
    float fi = float(i) + 0.5;
    float rad = sqrt(fi / 72.0) * R;
    float a = fi * 2.3999632 + rot;
    vec3 s = tapL(p + vec2(cos(a) / uAspect, sin(a)) * rad);
    float b = smoothstep(0.55, 1.4, luma(s));
    float w = 1.0 + 7.0 * b * b;                              // bright points bloom into bokeh discs
    acc += s * w;
    ws += w;
  }
  return acc / ws;
}

// ------------------------------------------------------------ stylized
vec3 fxLuma(vec2 uv, vec3 col) {
  float e = uE;
  float soft = mix(0.35, 0.06, clamp(uAmt, 0.0, 1.0));
  float l = pow(clamp(luma(col), 0.0, 1.0), 0.4545);
  float key = uVariant < 0.5 ? l : 1.0 - l;
  float th = e * (1.0 + soft) - soft;
  float vis = smoothstep(th, th + soft, key);
  vec3 fill = uVariant < 0.5 ? vec3(0.0) : vec3(1.0);
  float edge = vis * (1.0 - vis) * 4.0;
  vec3 c = mix(fill, col, vis);
  return c + (uVariant < 0.5 ? vec3(0.18) : vec3(-0.12)) * edge * e;
}

vec3 spectrum(float t) {
  return clamp(vec3(1.5 - abs(t - 0.66) * 2.2, 1.5 - abs(t) * 2.2, 1.5 - abs(t + 0.66) * 2.2), 0.0, 1.0);
}
vec3 fxChroma(vec2 uv) {
  float e = uE;
  float k = e * e * uAmt;
  vec2 c = vec2(0.5);
  vec2 d = uv - c;
  vec2 da = d * vec2(uAspect, 1.0);
  float r2 = dot(da, da);
  vec2 warped = c + d * (1.0 + 0.4 * k * r2) / (1.0 + 0.1 * k);
  warped -= uDir * 0.06 * k * (uSide < 0.0 ? 1.0 : -1.0);
  vec2 split = uDir * 0.045 * k + d * 0.035 * k;
  vec3 acc = vec3(0.0);
  vec3 ws = vec3(0.0);
  float j = jitter();
  for (int i = 0; i < 16; i++) {
    float t = ((float(i) + j) / 16.0) * 2.0 - 1.0;
    vec3 w = spectrum(t);
    acc += tapL(warped + split * t) * w;
    ws += w;
  }
  return acc / max(ws, vec3(1e-4));
}

vec3 fxGlass(vec2 uv) {
  float e = uE;
  float k = e * e * uAmt;
  vec2 q = cq(uv);
  vec2 disp = vec2(0.0);
  float spec = 0.0;
  if (uVariant < 0.5) {
    // Shattered glass: Voronoi facets, each tilted its own way.
    vec2 g = q * 5.0 + uSeed;
    vec2 ip = floor(g);
    vec2 fp = fract(g);
    float f1 = 8.0;
    float f2 = 8.0;
    vec2 id = vec2(0.0);
    for (int y = -1; y <= 1; y++) {
      for (int x = -1; x <= 1; x++) {
        vec2 o = vec2(float(x), float(y));
        vec2 h = hash22(ip + o);
        float dd = length(o + h - fp);
        if (dd < f1) { f2 = f1; f1 = dd; id = ip + o; } else if (dd < f2) { f2 = dd; }
      }
    }
    vec2 n = (hash22(id * 1.37 + 4.1) - 0.5) * 2.0;
    disp = n * 0.09 * k + normalize(q + 1e-4) * 0.04 * k * (uSide < 0.0 ? 1.0 : -1.0);
    spec = (1.0 - smoothstep(0.0, 0.018, f2 - f1)) * e * e;
  } else {
    // Liquid glass: smooth refraction from a flowing height field.
    vec2 p = q * 3.0 + uSeed + uTime * 0.15;
    float h0 = fbm(p);
    float hx = fbm(p + vec2(0.01, 0.0));
    float hy = fbm(p + vec2(0.0, 0.01));
    vec2 grad = vec2(hx - h0, hy - h0) / 0.01;
    disp = grad * 0.035 * k;
    spec = smoothstep(0.6, 0.8, h0) * 0.6 * e;
  }
  disp /= vec2(uAspect, 1.0);
  vec3 c = vec3(tapL(uv + disp).r, tapL(uv + disp * 1.06).g, tapL(uv + disp * 1.12).b);
  return c + vec3(spec * 0.35 * uAmt);
}

vec3 fxInk(vec2 uv, vec3 col) {
  float e = uE;
  vec2 q = cq(uv);
  vec2 p = q * 1.7 + uSeed;
  vec2 w = vec2(fbm(p * 1.3 + uTime * 0.07), fbm(p * 1.3 + vec2(3.1, 7.7) - uTime * 0.05));
  float n = fbm(p + w * 1.8);
  n += (fbm(q * 14.0 + uSeed * 2.0) - 0.5) * 0.08;        // fine tendrils, sharp at 8K
  vec2 o = (hash22(vec2(uSeed, 1.7)) - 0.5) * vec2(uAspect, 1.0) * 0.5;
  float field = n * 0.75 + (1.0 - length(q - o)) * 0.55;
  float th = 1.35 - pow(e, 1.7) * 1.45;
  bool smoke = uVariant > 0.5;
  float soft = smoke ? 0.1 : 0.018;
  float cover = smoothstep(th - soft, th + soft, field);
  float bleed = smoothstep(th - 0.16, th, field) * (1.0 - cover);
  vec3 inkCol;
  if (smoke) {
    float dens = fbm(q * 4.0 - uTime * 0.2 + uSeed);
    inkCol = vec3(0.78, 0.79, 0.81) * (0.75 + 0.35 * dens);
    col = mix(col, inkCol, bleed * 0.5);
  } else {
    float dens = smoothstep(th, th + 0.3, field);
    inkCol = vec3(0.0012 + 0.004 * (1.0 - dens));
    col *= 1.0 - 0.7 * bleed;
  }
  return mix(col, inkCol, cover);
}

float sdStar5(vec2 p, float r, float rf) {
  vec2 k1 = vec2(0.809016994375, -0.587785252292);
  vec2 k2 = vec2(-k1.x, k1.y);
  p.x = abs(p.x);
  p -= 2.0 * max(dot(k1, p), 0.0) * k1;
  p -= 2.0 * max(dot(k2, p), 0.0) * k2;
  p.x = abs(p.x);
  p.y -= r;
  vec2 ba = rf * vec2(-k1.y, k1.x) - vec2(0.0, 1.0);
  float h = clamp(dot(p, ba) / dot(ba, ba), 0.0, r);
  return length(p - ba * h) * sign(p.y * ba.x - p.x * ba.y);
}
vec3 fxIris(vec2 uv) {
  float e = uE;
  vec2 q = cq(uv);
  float open = 1.0 - e;
  vec2 corner = vec2(uAspect * 0.5, 0.5);
  float d;
  if (uVariant < 0.5) {
    d = length(q) - open * (length(corner) + 0.02);
  } else if (uVariant < 1.5) {
    d = (abs(q.x) + abs(q.y)) * 0.7071 - open * ((corner.x + corner.y) * 0.7071 + 0.02);
  } else if (uVariant < 2.5) {
    vec2 b = vec2(corner.x, corner.y) * open + 0.01;
    vec2 dq = abs(q) - b + 0.02 * open;
    d = length(max(dq, 0.0)) + min(max(dq.x, dq.y), 0.0) - 0.02 * open;
  } else {
    d = sdStar5(rot2(q, e * 0.6), open * (length(corner) * 2.3 + 0.05), 0.5);
  }
  float soft = 0.002 + 0.03 * (1.0 - clamp(uAmt, 0.0, 1.0));
  float m = 1.0 - smoothstep(-soft, soft, d);
  vec2 p = 0.5 + (uv - 0.5) / (1.0 + 0.06 * e);
  vec3 c = tapL(p) * (1.0 - 0.35 * e * smoothstep(-0.25, 0.0, d));
  return c * m + vec3(0.9) * exp(-abs(d) * 220.0) * 0.18 * e * step(0.02, open);
}

void main() {
  vec2 uv = vTexCoords;
  vec4 src = texture2D(uTexSampler, uv);
  if (uType < 0.5) {
    gl_FragColor = vec4(src.rgb, 1.0);
    return;
  }
  vec3 col = toLin(src.rgb);
  vec3 o = col;
  bool light = false;
  if (uType < 1.5) o = fxWhip(uv);
  else if (uType < 2.5) o = fxZoom(uv);
  else if (uType < 3.5) o = fxPush(uv);
  else if (uType < 4.5) o = fxShake(uv);
  else if (uType < 5.5) o = fxRamp(uv);
  else if (uType < 6.5) { o = fxLeak(uv, col); light = true; }
  else if (uType < 7.5) { o = fxBurn(uv, col); light = true; }
  else if (uType < 8.5) { o = fxFlare(uv, col); light = true; }
  else if (uType < 9.5) { o = fxFlash(uv, col); light = true; }
  else if (uType < 10.5) o = fxDefocus(uv);
  else if (uType < 11.5) o = fxLuma(uv, col);
  else if (uType < 12.5) o = fxChroma(uv);
  else if (uType < 13.5) o = fxGlass(uv);
  else if (uType < 14.5) o = fxInk(uv, col);
  else o = fxIris(uv);

  if (uHdr > 0.5) {
    gl_FragColor = vec4(max(o, 0.0) * uWhite, 1.0);
  } else {
    if (light) o = mix(o, softClip(o), smoothstep(0.0, 0.35, uE));
    vec3 d = pow(clamp(o, 0.0, 1.0), vec3(1.0 / 2.2));
    d += (hash12(gl_FragCoord.xy + uSeed) - 0.5) / 255.0;
    gl_FragColor = vec4(clamp(d, 0.0, 1.0), 1.0);
  }
}
"""
    }
}
