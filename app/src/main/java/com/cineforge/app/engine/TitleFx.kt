@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.cineforge.app.engine

import android.opengl.GLES20
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import com.cineforge.app.model.OverlayClip
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Title animations, drawn on the title's own picture (4K wide) before it is placed in the frame: some move
 * every letter by itself, some work on the light and edges of the whole title.
 */
/** Names, one-line descriptions and default lengths (ms) of the title animations; index = [OverlayClip.titleFx]. */
val TITLE_FX_NAMES = listOf("Fade", "Slow spread", "Blur in", "Light sweep", "Glow up", "Letter by letter", "Tracking fade", "Trailer hit", "Ink reveal")
val TITLE_FX_NOTES = listOf(
    "Fades in and out.", "The letters drift apart very slowly for as long as the title stands.", "Comes into focus like a lens being pulled.",
    "A band of light passes over it and leaves it lit.", "Lights up from inside, with a glow that settles.", "One letter after the other, each rising into focus.",
    "Wide apart, then drawn together as it fades in.", "Slams in with a flash, then keeps pushing slowly.", "Soaks through like ink on paper.",
)
val TITLE_FX_TIME = longArrayOf(900, 1600, 1500, 1900, 1800, 1900, 1800, 900, 2200)

/** Looks of word-by-word captions; index = [OverlayClip.wordFx]. */
val WORD_FX_NAMES = listOf("Highlight", "Pop", "Box", "Glow", "One word")
val WORD_FX_NOTES = listOf("The whole line is there; each word takes the colour as it is said.", "Words jump in as they are said.", "A coloured box runs from word to word.",
    "Each word lights up from inside.", "One big word at a time, in the middle.")

internal class TitleFx(private val hp: Boolean, private val hdrWhite: Float = 0f) {
    companion object {

        const val LETTER_VERTEX = """
attribute vec4 aFramePosition;
uniform vec4 uSrc;
uniform vec4 uDst;
varying vec2 vTexCoords;
void main() {
  vec2 q = aFramePosition.xy * 0.5 + 0.5;
  vTexCoords = mix(uSrc.xy, uSrc.zw, q);
  gl_Position = vec4(mix(uDst.xy, uDst.zw, q) * 2.0 - 1.0, 0.0, 1.0);
}
"""
        /** One cut-out of the title, optionally out of focus; never reads its neighbour. */
        const val LETTER = """
precision highp float;
uniform sampler2D uTex;
uniform vec4 uSrc;
uniform float uAlpha;
uniform vec2 uBlur;
uniform vec4 uTint;      // colour of the letters and how much of it
uniform vec4 uBox;       // half size (px), corner (px), 1 = draw a filled box instead of the picture
varying vec2 vTexCoords;
vec4 at(vec2 p) { return (p.x < uSrc.x || p.x > uSrc.z || p.y < uSrc.y || p.y > uSrc.w) ? vec4(0.0) : texture2D(uTex, p); }
void main() {
  if (uBox.w > 0.5) {
    vec2 q = abs((vTexCoords - uSrc.xy) / (uSrc.zw - uSrc.xy) - 0.5) * 2.0 * uBox.xy - uBox.xy + uBox.z;
    float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uBox.z;
    float a = clamp(0.5 - d, 0.0, 1.0) * uAlpha;
    gl_FragColor = vec4(uTint.rgb * a, a);
    return;
  }
  vec4 c = at(vTexCoords);
  if (uBlur.x > 1e-5) {
    float ws = 1.0;
    for (int i = 0; i < 24; i++) {
      float r = sqrt((float(i) + 0.5) / 24.0); float a = float(i) * 2.399963;
      float w = 1.0 - 0.5 * r * r;
      c += at(vTexCoords + vec2(cos(a), sin(a)) * r * uBlur) * w; ws += w;
    }
    c /= ws;
  }
  c.rgb *= mix(vec3(1.0), uTint.rgb, uTint.a);
  gl_FragColor = c * uAlpha;
}
"""
        const val SOFT = """
precision highp float;
uniform sampler2D uTex;
uniform vec2 uStep;
uniform float uSigma;
varying vec2 vTexCoords;
void main() {
  vec4 c = texture2D(uTex, vTexCoords); float sum = 1.0; float k = -0.5 / max(uSigma * uSigma, 0.01);
  for (int i = 1; i <= 30; i++) {
    float f = float(i); if (f > uSigma * 2.8 + 0.5) break;
    float w = exp(f * f * k);
    c += w * (texture2D(uTex, vTexCoords + uStep * f) + texture2D(uTex, vTexCoords - uStep * f)); sum += 2.0 * w;
  }
  gl_FragColor = c / sum;
}
"""
        /** Whole-title looks. uT = 0..1 through the entrance, uS = seconds, uSoft = the title out of focus. */
        const val LOOK = """
precision highp float;
uniform sampler2D uTex;
uniform sampler2D uSoft;
uniform float uType;
uniform float uT;
uniform float uS;
uniform float uAspect;
uniform vec4 uBox;
varying vec2 vTexCoords;
float hash(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
float noise(vec2 p) {
  vec2 i = floor(p); vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
  return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
}
float fbm(vec2 p) { float v = 0.0; float a = 0.5; for (int i = 0; i < 5; i++) { v += a * noise(p); p = p * 2.03 + 17.1; a *= 0.5; } return v / 0.97; }
vec4 over(vec4 c, vec4 g) { return vec4(c.rgb + g.rgb, clamp(c.a + g.a * (1.0 - c.a), 0.0, 1.0)); }
void main() {
  vec2 uv = vTexCoords;
  vec4 c = texture2D(uTex, uv); vec4 s = texture2D(uSoft, uv);
  int m = int(uType + 0.5);
  if (m == 2) {                         // Blur in: a lens finding focus
    float e = smoothstep(0.0, 1.0, uT);
    gl_FragColor = mix(min(s * (1.2 + 2.6 * (1.0 - e)), vec4(1.0)), c, smoothstep(0.6, 1.0, e)) * smoothstep(0.0, 0.4, uT);
  } else if (m == 3) {                  // Light sweep
    float x = (uv.x - uBox.x) / max(uBox.z - uBox.x, 0.01) - (uv.y - 0.5) * 0.35 / uAspect;
    float h = mix(-0.35, 1.45, uT * uT * (3.0 - 2.0 * uT));
    float lit = 1.0 - smoothstep(h - 0.16, h + 0.02, x);
    float band = exp(-pow((x - h + 0.05) / 0.09, 2.0));
    vec4 b = c * mix(0.16, 1.0, lit) * smoothstep(0.0, 0.25, uT);
    gl_FragColor = over(b + c * band * 0.5, s * (band * 5.0 + 0.45 * lit * (1.0 - smoothstep(0.75, 1.0, uT))));
  } else if (m == 4) {                  // Glow up
    float e = smoothstep(0.1, 0.75, uT);
    float g = 5.5 * sin(3.14159 * pow(uT, 0.7)) * smoothstep(0.0, 0.2, uT) + 0.7 * uT;
    gl_FragColor = over(c * e, s * g);
  } else if (m == 7) {                  // Trailer hit: the flash
    float f = exp(-max(uS - 0.16, 0.0) * 5.0) * step(0.12, uS);
    gl_FragColor = over(c * smoothstep(0.0, 0.12, uS), s * f * 5.0 + vec4(c.a) * f * 0.6);
  } else if (m == 8) {                  // Ink reveal: soaks through paper from a few spots
    vec2 q = vec2(uv.x * uAspect, uv.y);
    float n = fbm(q * 5.0) * 0.72 + fbm(q * 34.0) * 0.2 + abs(uv.x - 0.5) * 0.12;
    n = clamp((n - 0.28) / 0.5, 0.0, 1.0);
    float t = uT * 1.14;
    float dry = smoothstep(n - 0.02, n + 0.06, t);
    float wet = smoothstep(n - 0.12, n + 0.05, t) * (1.0 - smoothstep(0.75, 1.0, uT));
    gl_FragColor = max(c * dry, min(s * 2.2, vec4(1.0)) * wet * 0.6);
  } else gl_FragColor = c;
}
"""
    }

    private val bounds = GlUtil.getNormalizedCoordinateBounds()
    private fun prog(v: String, f: String) = GlProgram(v, f).also { it.setBufferAttribute("aFramePosition", bounds, GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE) }
    private val letter = prog(LETTER_VERTEX, LETTER)
    private val soft = prog(OverlayCompositeEffectShaders.VERTEX, SOFT)
    private val look = prog(OverlayCompositeEffectShaders.VERTEX, LOOK)
    private val out = Tex(); private val mid = Tex(); private val q1 = Tex(); private val q2 = Tex()

    private fun GlProgram.f(n: String, vararg v: Float) { try { if (v.size == 1) setFloatUniform(n, v[0]) else setFloatsUniform(n, v) } catch (e: Exception) { /* optimised away */ } }
    private fun quad(p: GlProgram) { p.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4) }

    private fun outCubic(u: Float) = 1f - (1f - u.coerceIn(0f, 1f)).pow(3)

    /** The title [tex] ([w] × [h], premultiplied) as it looks [ms] into its [len] ms. */
    fun draw(o: OverlayClip, tex: Int, w: Int, h: Int, ms: Float, len: Float): Int {
        val time = min(o.titleMs.toFloat(), len * 0.7f).coerceAtLeast(120f)
        val t = (ms / time).coerceIn(0f, 1f)
        val s = ms / 1000f
        return when (o.titleFx) {
            1, 5, 6 -> letters(o, tex, w, h, ms, len, time)
            7 -> {
                // In from close to the camera, slowing down hard, then a slow push for as long as it stands.
                val hit = 1f - exp(-ms / (time * 0.13f))
                val k = (1f + 0.75f * (1f - hit)) * (1f + 0.035f * (ms / len))
                val jolt = exp(-max(0f, s - 0.12f) * 9f) * (if (s > 0.12f) 1f else 0f) * 0.006f
                val dx = sin(s * 91f) * jolt; val dy = sin(s * 73f + 1f) * jolt
                mid.ensure(w, h, hp); mid.focus(); clear()
                piece(tex, floatArrayOf(0f, 0f, 1f, 1f), k, dx, dy, 1f, (1f - hit) * 0.02f, w, h)
                if (s > 1.4f) mid.tex else look(o, mid.tex, w, h, t, s, 9f)
            }
            2 -> if (t >= 1f) tex else look(o, tex, w, h, t, s, 15f * (1f - t).pow(1.4f) + 0.4f)
            3 -> if (t >= 1f && s * 1000f > time * 1.02f) tex else look(o, tex, w, h, t, s, 7f)
            4 -> look(o, tex, w, h, t, s, 6f + 8f * sin(PI.toFloat() * t.pow(0.7f)))
            8 -> if (t >= 1f) tex else look(o, tex, w, h, t, s, 2.2f)
            else -> tex
        }
    }

    private fun clear() { GLES20.glClearColor(0f, 0f, 0f, 0f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT) }

    private fun look(o: OverlayClip, tex: Int, w: Int, h: Int, t: Float, s: Float, sigma: Float): Int {
        // The soft copy at a quarter of the size: down in one step of four clean samples, then a real Gaussian.
        val qw = max(2, w / 4); val qh = max(2, h / 4)
        q1.ensure(qw, qh, hp); q2.ensure(qw, qh, hp)
        fun pass(from: Int, to: Tex, dx: Float, dy: Float, sg: Float) { to.focus(); soft.use(); soft.setSamplerTexIdUniform("uTex", from, 0); soft.f("uStep", dx, dy); soft.f("uSigma", sg); quad(soft) }
        pass(tex, q1, 1.3f / w, 0f, 1.2f); pass(q1.tex, q2, 1f / qw, 0f, sigma); pass(q2.tex, q1, 0f, 1f / qh, sigma)
        out.ensure(w, h, hp); out.focus(); clear()
        look.use()
        look.setSamplerTexIdUniform("uTex", tex, 0); look.setSamplerTexIdUniform("uSoft", q1.tex, 1)
        look.f("uType", o.titleFx.toFloat()); look.f("uT", t); look.f("uS", s); look.f("uAspect", w.toFloat() / h)
        val b = box(o); look.f("uBox", b[0], b[1], b[2], b[3])
        quad(look)
        return out.tex
    }

    private fun box(o: OverlayClip): FloatArray {
        val l = o.letters; if (l.size < 4) return floatArrayOf(0f, 0f, 1f, 1f)
        val n = l.size / 4
        return floatArrayOf((0 until n).minOf { l[it * 4] }, (0 until n).minOf { l[it * 4 + 2] }, (0 until n).maxOf { l[it * 4 + 1] }, (0 until n).maxOf { l[it * 4 + 3] })
    }

    /** Draws the part [r] (x0, y0, x1, y1; y up) of [tex], scaled by [k] around the middle and moved. */
    private fun piece(tex: Int, r: FloatArray, k: Float, dx: Float, dy: Float, alpha: Float, blur: Float, w: Int, h: Int) {
        if (alpha < 0.002f || r[2] <= r[0] || r[3] <= r[1]) return
        letter.use()
        letter.setSamplerTexIdUniform("uTex", tex, 0)
        letter.f("uSrc", r[0], r[1], r[2], r[3])
        fun sx(x: Float) = 0.5f + (x - 0.5f) * k + dx
        fun sy(y: Float) = 0.5f + (y - 0.5f) * k + dy
        letter.f("uDst", sx(r[0]), sy(r[1]), sx(r[2]), sy(r[3]))
        letter.f("uAlpha", alpha); letter.f("uBlur", blur, blur * w / h)
        letter.f("uTint", tint[0], tint[1], tint[2], tint[3])
        letter.f("uBox", box[0], box[1], box[2], box[3])
        quad(letter)
    }

    private var tint = floatArrayOf(1f, 1f, 1f, 0f)
    private var box = floatArrayOf(0f, 0f, 0f, 0f)

    /** Word-by-word caption [ms] into its time. */
    fun words(o: OverlayClip, tex: Int, w: Int, h: Int, ms: Float): Int {
        val l = o.letters; val n = min(l.size / 4, o.words.size)
        if (n == 0) return tex
        fun lin(v: Int) = (v and 255) / 255f
        val c = floatArrayOf(lin(o.accent shr 16), lin(o.accent shr 8), lin(o.accent))
        // The picture's own white is the working white; colours only take light away from it.
        if (hdrWhite > 0f) for (i in 0..2) c[i] = c[i].pow(2.2f)
        val now = (0 until n).lastOrNull { o.words[it] <= ms + 30 } ?: -1
        out.ensure(w, h, hp); out.focus(); clear()
        GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        try {
            fun src(i: Int) = floatArrayOf(l[i * 4], 1f - l[i * 4 + 3], l[i * 4 + 1], 1f - l[i * 4 + 2])
            fun since(i: Int) = ((ms - o.words[i]) / 160f).coerceIn(0f, 1f)
            // Scaling a word around its own middle: the shared scale works around the frame's, so shift it back.
            fun word(i: Int, k: Float, a: Float, blur: Float = 0f, dy: Float = 0f) { val s = src(i); val mx = (s[0] + s[2]) / 2; val my = (s[1] + s[3]) / 2
                piece(tex, s, k, (mx - 0.5f) * (1f - k), (my - 0.5f) * (1f - k) + dy, a, blur, w, h) }
            fun spring(u: Float) = 1f + 0.16f * sin(u * PI.toFloat()) * (1f - u * 0.4f)
            if (o.wordFx == 2 && now >= 0) {
                // The box slides from the last word to this one.
                val u = outCubic(since(now)); val a = src(max(0, now - 1)); val b = src(now)
                val same = now > 0 && kotlin.math.abs(a[1] - b[1]) < 0.001f
                val r = if (same) FloatArray(4) { a[it] + (b[it] - a[it]) * u } else b
                val px = (r[2] - r[0]) * w / 2; val py = (r[3] - r[1]) * h / 2
                tint = floatArrayOf(c[0] * white(), c[1] * white(), c[2] * white(), 1f); box = floatArrayOf(px, py, py * 0.32f, 1f)
                piece(tex, r, 1f, 0f, 0f, if (same || now == 0) 1f else u, 0f, w, h)
                box = floatArrayOf(0f, 0f, 0f, 0f)
            }
            for (i in 0 until n) {
                val u = if (i <= now) since(i) else 0f; val on = i == now
                val fade = if (now > i) 1f - since(i + 1) else 0f     // colour leaving the word before
                fun colour(k: Float) { tint = floatArrayOf(c[0], c[1], c[2], k) }
                when (o.wordFx) {
                    0 -> { colour(if (on) u else fade); word(i, if (on) 1f + 0.05f * sin(u * PI.toFloat()) else 1f, if (i <= now) 1f else 0.62f) }
                    1, 4 -> if (i <= now && (o.wordFx == 1 || on)) { colour(if (on) 1f else fade); word(i, (0.6f + 0.4f * outCubic(u)) * spring(u), outCubic(u * 1.6f)) }
                    2 -> { tint = floatArrayOf(0f, 0f, 0f, if (on) outCubic(u) else fade); word(i, 1f, 1f) }
                    else -> {
                        val g = if (on) outCubic(u) else fade
                        if (g > 0.01f) { colour(1f); for (r in floatArrayOf(0.012f, 0.005f)) word(i, 1.02f, g * 0.85f, r) }
                        colour(g * 0.55f); word(i, 1f, if (i <= now) 1f else 0.5f)
                    }
                }
            }
        } finally { GLES20.glDisable(GLES20.GL_BLEND); tint = floatArrayOf(1f, 1f, 1f, 0f); box = floatArrayOf(0f, 0f, 0f, 0f) }
        return out.tex
    }

    /** What white is in the working picture (HDR keeps it below 1). */
    private fun white() = if (hdrWhite > 0f) hdrWhite else 1f

    private fun letters(o: OverlayClip, tex: Int, w: Int, h: Int, ms: Float, len: Float, time: Float): Int {
        val l = o.letters; val n = l.size / 4
        val e = outCubic(ms / time)
        out.ensure(w, h, hp); out.focus(); clear()
        GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        try {
            if (n == 0) { piece(tex, floatArrayOf(0f, 0f, 1f, 1f), 1f, 0f, 0f, e, 0f, w, h); return out.tex }
            // Lines of text, top to bottom.
            val rows = (0 until n).groupBy { (l[it * 4 + 2] * 1000).roundToInt() }.toSortedMap().values.toList()
            // Everything that isn't a letter (rules, bars) just fades in.
            var y = 0f
            for (r in rows) {
                val y0 = l[r[0] * 4 + 2]; val y1 = l[r[0] * 4 + 3]; val x0 = r.minOf { l[it * 4] }; val x1 = r.maxOf { l[it * 4 + 1] }
                piece(tex, floatArrayOf(0f, 1f - y0, 1f, 1f - y), 1f, 0f, 0f, e, 0f, w, h)
                piece(tex, floatArrayOf(0f, 1f - y1, x0, 1f - y0), 1f, 0f, 0f, e, 0f, w, h)
                piece(tex, floatArrayOf(x1, 1f - y1, 1f, 1f - y0), 1f, 0f, 0f, e, 0f, w, h)
                y = y1
            }
            piece(tex, floatArrayOf(0f, 0f, 1f, 1f - y), 1f, 0f, 0f, e, 0f, w, h)
            var k = 0
            for ((ri, r) in rows.withIndex()) {
                val mid = (r.minOf { l[it * 4] } + r.maxOf { l[it * 4 + 1] }) / 2
                val left = r.minOf { l[it * 4] } < 0.12f && r.maxOf { l[it * 4 + 1] } < 0.75f   // text set from the left spreads to the right
                for (i in r) {
                    val x0 = l[i * 4]; val x1 = l[i * 4 + 1]
                    val from = if (left) r.minOf { l[it * 4] } else mid
                    val off = (x0 + x1) / 2 - from
                    val src = floatArrayOf(x0, 1f - l[i * 4 + 3], x1, 1f - l[i * 4 + 2])
                    when (o.titleFx) {
                        1 -> piece(tex, src, 1f, off * (-0.06f + 0.14f * (ms / len)), 0f, e, 0.0016f * (1f - e), w, h)
                        6 -> { val c = outCubic((ms - ri * time * 0.12f) / time); piece(tex, src, 1f, off * 0.38f * (1f - c), 0f, c * c, 0.004f * (1f - c), w, h) }
                        else -> {
                            // Starts spread over the first 70 % of the time; each letter takes the rest.
                            val u = ((ms - time * 0.65f * k / max(1, n - 1)) / (time * 0.35f)).coerceIn(0f, 1f); val c = outCubic(u)
                            piece(tex, src, 1f, 0f, -0.018f * (1f - c), c, 0.006f * (1f - c), w, h)
                        }
                    }
                    k++
                }
            }
        } finally { GLES20.glDisable(GLES20.GL_BLEND) }
        return out.tex
    }

    fun release() { for (p in listOf(letter, soft, look)) runCatching { p.delete() }; for (x in listOf(out, mid, q1, q2)) x.free() }
}

/** The plain full-frame vertex shader, shared. */
internal object OverlayCompositeEffectShaders {
    const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vTexCoords;
void main() {
  gl_Position = aFramePosition;
  vTexCoords = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""
}
