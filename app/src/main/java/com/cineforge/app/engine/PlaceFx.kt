@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.cineforge.app.engine

import com.cineforge.app.safeIn
import android.graphics.Bitmap
import android.opengl.GLES20
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import com.cineforge.app.model.NewPlace
import com.cineforge.app.model.OverlayClip
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * People taken out of their shot and put in another place: clean edges (the old place is taken out of every
 * half-covered pixel), the light of the new place on them (colour, strength, direction, blacks), light bending
 * around the edge, a lens focused on them, and their shadow on the ground.
 */
internal class PlaceFx(private val hdr: Boolean) {
    private val prog = GlProgram(VERTEX, PLACE).also { it.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE) }
    private var ambTex = 0; private var feetTex = 0

    /** Light of a picture: average brightness, colour of its light, its blacks. */
    private class Light(val mean: Float, val col: FloatArray, val black: FloatArray)
    private class State { var at = Long.MIN_VALUE; var old: Light? = null; var new: Light? = null; var amb: FloatArray? = null; var feet: FloatArray? = null; var n = 0 }
    private val states = HashMap<String, State>()

    private fun lum(r: Float, g: Float, b: Float) = r * 0.2126f + g * 0.7152f + b * 0.0722f
    private val toLin = FloatArray(256) { (it / 255f).pow(2.2f) }

    private fun light(px: IntArray): Light {
        val n = px.size; val r = FloatArray(n); val g = FloatArray(n); val b = FloatArray(n); val y = FloatArray(n)
        for (i in 0 until n) { val v = px[i]; r[i] = toLin[(v shr 16) and 255]; g[i] = toLin[(v shr 8) and 255]; b[i] = toLin[v and 255]; y[i] = lum(r[i], g[i], b[i]) }
        val s = y.copyOf().also { it.sort() }; val lo = s[n / 2]; val hi = s[(n * 0.97f).toInt().coerceAtMost(n - 1)]; val dark = s[(n * 0.04f).toInt()]
        fun mean(ok: (Float) -> Boolean): FloatArray { val m = FloatArray(3); var c = 0; for (i in 0 until n) if (ok(y[i])) { m[0] += r[i]; m[1] += g[i]; m[2] += b[i]; c++ }; for (k in 0..2) m[k] /= max(1, c); return m }
        val c = mean { it in lo..hi }; val l = max(1e-4f, lum(c[0], c[1], c[2]))
        return Light(y.average().toFloat(), FloatArray(3) { c[it] / l }, mean { it <= dark })
    }

    private fun mix(a: Light?, b: Light, k: Float) = if (a == null) b else Light(a.mean + (b.mean - a.mean) * k, mix(a.col, b.col, k), mix(a.black, b.black, k))
    private fun mix(a: FloatArray?, b: FloatArray, k: Float) = if (a == null || a.size != b.size) b else FloatArray(b.size) { a[it] + (b[it] - a[it]) * k }

    private fun blur(a: FloatArray, w: Int, h: Int, ch: Int, r: Int): FloatArray {
        var s = a
        repeat(2) {
            for (dir in 0..1) { val o = FloatArray(s.size); val src = s
                for (y in 0 until h) for (x in 0 until w) for (c in 0 until ch) { var v = 0f
                    for (d in -r..r) { val xx = if (dir == 0) (x + d).safeIn(0, w - 1) else x; val yy = if (dir == 1) (y + d).safeIn(0, h - 1) else y; v += src[(yy * w + xx) * ch + c] }
                    o[(y * w + x) * ch + c] = v / (2 * r + 1) }
                s = o }
        }
        return s
    }

    /** Lowest row of the people per column (0 top … 1 bottom), carried across the gaps between them. */
    private fun feet(m: FloatArray, n: Int): FloatArray {
        val k = 96; val low = FloatArray(k)
        for (x in 0 until k) { val sx = (x + 0.5f) * n / k; for (y in k - 1 downTo 0) if (m[((y + 0.5f) * n / k).toInt() * n + sx.toInt()] > 0.5f) { low[x] = (y + 1f) / k; break } }
        val wide = FloatArray(k) { x -> var v = 0f; for (d in -4..4) v = max(v, low[(x + d).safeIn(0, k - 1)]); v }
        if (wide.all { it == 0f }) return FloatArray(k) { 1f }
        val out = FloatArray(k)
        for (x in 0 until k) { if (wide[x] > 0f) { out[x] = wide[x]; continue }
            var a = x; while (a >= 0 && wide[a] == 0f) a--; var b = x; while (b < k && wide[b] == 0f) b++
            out[x] = if (a < 0) wide[b] else if (b >= k) wide[a] else wide[a] + (wide[b] - wide[a]) * (x - a) / (b - a) }
        return blur(out, k, 1, 1, 2)
    }

    private fun upload(id0: Int, w: Int, h: Int, px: ByteBuffer): Int {
        var id = id0
        if (id == 0) { val t = IntArray(1); GLES20.glGenTextures(1, t, 0); id = t[0] }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        for (p in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, p, GLES20.GL_LINEAR)
        for (p in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, p, GLES20.GL_CLAMP_TO_EDGE)
        px.rewind(); GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px)
        return id
    }

    private fun b(v: Float) = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()

    /** Measures both places now and then ([grab] = small copy of a texture), smoothed so the light never jumps. */
    fun measure(o: OverlayClip, t: Long, live: Boolean, scene: Int, bg: Int, mask: FloatArray, grab: (Int, Int) -> Bitmap) {
        val s = states.getOrPut(o.id) { State() }
        val jump = t < s.at || t - s.at > 400_000L
        if (jump) { s.old = null; s.new = null; s.amb = null; s.feet = null; s.n = 0 }
        s.at = t
        val every = if (live) 5 else 2
        if (s.n % every == 0) {
            val k = if (s.old == null) 1f else if (live) 0.25f else 0.1f
            fun px(tex: Int): Triple<IntArray, Int, Int> { val q = grab(tex, 96); val a = IntArray(q.width * q.height); q.getPixels(a, 0, q.width, 0, 0, q.width, q.height); val r = Triple(a, q.width, q.height); q.recycle(); return r }
            s.old = mix(s.old, light(px(scene).first), k)
            if (s.new == null || !o.clip.isImage || live) {
                val (a, w, h) = px(bg); s.new = mix(s.new, light(a), k)
                // How light falls over the new place, very soft: 1 = average.
                val gw = 32; val gh = 18; val g = FloatArray(gw * gh * 3); val c = IntArray(gw * gh)
                for (y in 0 until h) for (x in 0 until w) { val i = (y * gh / h) * gw + x * gw / w; val v = a[y * w + x]; g[i * 3] += toLin[(v shr 16) and 255]; g[i * 3 + 1] += toLin[(v shr 8) and 255]; g[i * 3 + 2] += toLin[v and 255]; c[i]++ }
                for (i in c.indices) for (d in 0..2) g[i * 3 + d] /= max(1, c[i]).toFloat()
                val f = blur(g, gw, gh, 3, 5); var m = 0f; for (i in c.indices) m += lum(f[i * 3], f[i * 3 + 1], f[i * 3 + 2]); m = max(1e-4f, m / c.size)
                for (i in f.indices) f[i] = (f[i] / m).coerceIn(0.02f, 4f).pow(0.55f)
                s.amb = mix(s.amb, f, k)
            }
        }
        s.n++
        s.feet = mix(s.feet, feet(mask, kotlin.math.sqrt(mask.size.toDouble()).toInt()), 0.35f)
    }

    fun draw(o: OverlayClip, scene: Int, bg: Int, ppl: Int, pplN: Int, w: Int, h: Int, alpha: Float, hdrWhite: Float) {
        val s = states[o.id] ?: return; val pl = o.place ?: NewPlace()
        val old = s.old ?: return; val new = s.new ?: return; val amb = s.amb ?: return; val ft = s.feet ?: return
        val ex = (new.mean / max(1e-4f, old.mean)).pow(0.42f * pl.match * 1.4f).coerceIn(0.35f, 1.7f)
        val gain = FloatArray(3) { ((0.45f + 0.55f * new.col[it]) / (0.45f + 0.55f * old.col[it])).pow(pl.match * 1.3f) * ex }
        val lift = FloatArray(3) { (new.black[it] - old.black[it] * gain[it]).coerceIn(0f, 0.05f) * pl.match }
        val ab = ByteBuffer.allocateDirect(32 * 18 * 4); for (i in 0 until 32 * 18) { for (d in 0..2) ab.put(b(amb[i * 3 + d] / 2f)); ab.put(-1) }
        ambTex = upload(ambTex, 32, 18, ab)
        val fb = ByteBuffer.allocateDirect(ft.size * 4); for (v in ft) { val q = b(v); fb.put(q); fb.put(q); fb.put(q); fb.put(-1) }
        feetTex = upload(feetTex, ft.size, 1, fb)
        val mid = ft.copyOf().also { it.sort() }[ft.size / 2]
        prog.use()
        prog.setSamplerTexIdUniform("uScene", scene, 0); prog.setSamplerTexIdUniform("uBg", bg, 1); prog.setSamplerTexIdUniform("uPpl", ppl, 2)
        prog.setSamplerTexIdUniform("uAmb", ambTex, 3); prog.setSamplerTexIdUniform("uFeet", feetTex, 4)
        fun f(n: String, vararg v: Float) { runCatching { if (v.size == 1) prog.setFloatUniform(n, v[0]) else prog.setFloatsUniform(n, v) } }
        f("uDst", w.toFloat(), h.toFloat()); f("uPplTx", 1f / pplN); f("uHdr", if (hdr) 1f else 0f); f("uHdrWhite", hdrWhite); f("uOpacity", alpha)
        f("uGain", gain[0], gain[1], gain[2]); f("uLift", lift[0], lift[1], lift[2]); f("uSoft", pl.soft * pl.soft * 0.05f); f("uWrap", pl.wrap); f("uAmbK", min(1f, pl.match * 0.75f))
        f("uShade", pl.shade, pl.shadeDir, if (mid < 0.95f) mid else 0f)
        prog.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun release() { runCatching { prog.delete() }; for (t in intArrayOf(ambTex, feetTex)) if (t != 0) runCatching { GlUtil.deleteTexture(t) } }

    companion object {
        const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vTexCoords;
void main() { gl_Position = aFramePosition; vTexCoords = aFramePosition.xy * 0.5 + 0.5; }
"""
        const val PLACE = """
precision highp float;
uniform sampler2D uScene;     // the shot
uniform sampler2D uBg;        // the new place, already framed (and graded)
uniform sampler2D uPpl;       // people (top row first)
uniform sampler2D uAmb;       // light of the new place, very soft (top row first), 0.5 = average
uniform vec2 uDst;
uniform float uPplTx;
uniform float uHdr;
uniform float uHdrWhite;
uniform float uOpacity;
uniform vec3 uGain;           // light of the old place -> light of the new one
uniform vec3 uLift;           // blacks of the new place
uniform float uSoft;          // lens blur of the new place, radius in frame heights
uniform float uWrap;
uniform float uAmbK;
uniform sampler2D uFeet;      // per column: where the people stand (0 top .. 1 bottom); 1 = out of the frame
uniform vec3 uShade;          // ground shadow: strength, direction, ground line of the picture (0 = not in it)
varying vec2 vTexCoords;

vec3 lin(vec3 c) { return uHdr > 0.5 ? max(c, 0.0) / uHdrWhite : pow(max(c, 0.0), vec3(2.2)); }
vec3 enc(vec3 l) { return uHdr > 0.5 ? max(l, 0.0) * uHdrWhite : pow(clamp(l, 0.0, 1.0), vec3(1.0 / 2.2)); }
vec3 guide(vec2 uv) { vec3 c = max(texture2D(uScene, uv).rgb, 0.0); return uHdr > 0.5 ? sqrt(c / uHdrWhite) : c; }
float ppl(vec2 uv) { return texture2D(uPpl, vec2(uv.x, 1.0 - uv.y)).r; }

// Coverage with its edge snapped to the full-size picture.
float people(vec2 uv) {
  float m = ppl(uv);
  if (m < 0.02 || m > 0.98) return m;
  vec3 c0 = guide(uv);
  float s = 0.0; float ws = 0.0;
  for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
    vec2 o = vec2(float(i), float(j)) * uPplTx * 0.7;
    vec3 d = guide(uv + o) - c0;
    float w = exp(-dot(d, d) * 70.0) * exp(-float(i * i + j * j) * 0.2);
    s += ppl(uv + o) * w; ws += w;
  }
  return s / max(ws, 1e-5);
}

void main() {
  vec2 uv = vTexCoords;
  float asp = uDst.x / uDst.y;
  float a = people(uv);
  // Solid inside, clean outside: matting leaves a thin veil on both.
  a = smoothstep(0.04, 0.94, a);
  vec3 sc = lin(texture2D(uScene, uv).rgb);

  float ft = texture2D(uFeet, vec2(uv.x, 0.5)).r;
  float dy = (1.0 - uv.y) - ft;
  // They stand on that ground: it is in focus where the feet are.
  float soft = uShade.z > 0.0 ? uSoft * smoothstep(0.0, 0.45, abs(1.0 - uv.y - uShade.z)) : uSoft;

  // The new place, through a lens focused on the person. Bright points open into discs.
  vec3 bg = vec3(0.0); float bw = 0.0;
  if (a < 0.995 || uWrap > 0.0) {
    if (soft > 0.0004) {
      for (int k = 0; k < 40; k++) {
        float f = (float(k) + 0.5) / 40.0; float an = float(k) * 2.39996;
        vec2 o = vec2(cos(an) / asp, sin(an)) * sqrt(f) * soft;
        vec3 c = lin(texture2D(uBg, clamp(uv + o, 0.001, 0.999)).rgb);
        float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
        float w = 1.0 + 5.0 * l * l;
        bg += c * w; bw += w;
      }
      bg /= bw;
    } else bg = lin(texture2D(uBg, uv).rgb);
  }

  // Ground shadow: their own silhouette laid down from the feet, softer with distance, and the dark contact line.
  if (uShade.x > 0.001 && a < 0.995) {
    float on = 1.0 - smoothstep(0.95, 0.975, ft);
    float h = -dy / 0.34;                       // height on the body that shades this point (falls away from the camera)
    float s = 0.0;
    if (h > -0.03 && h < 1.1) {
      float hh = max(h, 0.0); float r = 0.004 + 0.03 * hh; float ws = 0.0;
      for (int j = -1; j <= 1; j++) for (int i = -3; i <= 3; i++) {
        vec2 o = vec2(float(i) / 3.0, float(j)); float w = exp(-dot(o, o) * 1.2);
        vec2 q = vec2(uv.x + (-uShade.y * hh * 0.5 + o.x * r) / asp, 1.0 - (ft - max(hh, 0.012) + o.y * r));
        s += ppl(clamp(q, 0.001, 0.999)) * w; ws += w;
      }
      s = s / ws * exp(-1.3 * hh) * smoothstep(-0.03, 0.02, h);
    }
    float c0 = 0.0;
    for (int i = -4; i <= 4; i++) c0 += ppl(vec2(uv.x + float(i) * 0.005 / asp, 1.0 - (ft - 0.014)));
    float contact = c0 / 9.0 * exp(-(dy / 0.010) * (dy / 0.010));
    bg *= mix(vec3(1.0), vec3(0.10, 0.12, 0.16), clamp(max(s * 0.7, contact * 0.9) * uShade.x * on * step(0.01, uShade.z), 0.0, 0.95));
  }

  vec3 fg = sc;
  if (a > 0.003) {
    // Edge pixels still hold the old place: take it out (C = a F + (1 - a) B).
    if (a < 0.995) {
      vec3 f = vec3(0.0); vec3 b = vec3(0.0); float fw = 1e-4; float gw = 1e-4;
      for (int k = 0; k < 20; k++) {
        float r = sqrt((float(k) + 0.5) / 20.0) * uPplTx * 7.0; float an = float(k) * 2.39996;
        vec2 q = uv + vec2(cos(an), sin(an) * asp) * r;
        float m = ppl(q); vec3 c = lin(texture2D(uScene, q).rgb);
        float wf = m * m * m * m; float wb = (1.0 - m) * (1.0 - m) * (1.0 - m) * (1.0 - m);
        f += c * wf; fw += wf; b += c * wb; gw += wb;
      }
      f /= fw; b /= gw;
      vec3 d = (1.0 - a) * (f - b) * step(0.05, fw) * step(0.05, gw);
      fg = max(sc + d, 0.0);
      // Never brighter or darker than the person right there.
      fg = mix(fg, clamp(fg, f * 0.35, f * 2.2 + 0.02), step(0.05, fw));
    }
    // Light of the new place: its colour and strength, where it comes from, and its blacks.
    vec3 am = texture2D(uAmb, vec2(uv.x, 1.0 - uv.y)).rgb * 2.0;
    fg *= uGain * mix(vec3(1.0), am, uAmbK);
    fg = uLift + fg * (1.0 - uLift);
    // Light bending around the edge.
    if (uWrap > 0.001) {
      float ba = 0.0; vec3 bl = vec3(0.0); float ws = 1e-3;
      for (int k = 0; k < 16; k++) {
        float r = sqrt((float(k) + 0.5) / 16.0) * 0.02; float an = float(k) * 2.39996 + 0.7;
        vec2 q = clamp(uv + vec2(cos(an) / asp, sin(an)) * r, 0.001, 0.999);
        float m = ppl(q); ba += m; float w = 1.02 - m;
        bl += lin(texture2D(uBg, q).rgb) * w; ws += w;
      }
      float e = clamp((1.0 - ba / 16.0) * 1.8, 0.0, 1.0);
      fg += bl / ws * e * e * uWrap * 0.8 * (1.0 - clamp(fg, 0.0, 1.0) * 0.7);
    }
  }
  vec3 r = mix(bg, fg, a);
  gl_FragColor = vec4(enc(mix(sc, r, uOpacity)), 1.0);
}
"""
    }
}
