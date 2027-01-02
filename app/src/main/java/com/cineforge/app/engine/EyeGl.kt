package com.cineforge.app.engine

import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** What the flight into an eye shows in one frame. Lengths are in heights of the frame, places from its middle, y down. */
class EyeShot {
    /** The camera: looks at ([tx], [ty]), this much closer, turned. */
    @JvmField var tx = 0f; @JvmField var ty = 0f; @JvmField var s = 1f; @JvmField var roll = 0f
    /** The eye in the picture of now, as in [EyeAt]. */
    @JvmField var ex = 0f; @JvmField var ey = 0f; @JvmField var ax = 0.03f; @JvmField var ay = 0f; @JvmField var bx = 0f; @JvmField var by = 0.03f
    /** How much of the still is seen (0 = the film as it runs), and which still. */
    @JvmField var still = 0f; @JvmField var plate: EyePlate? = null; @JvmField var key = ""
    /** The pupil (share of the iris) and how much of the memory can be seen in it. */
    @JvmField var pupil = 0.36f; @JvmField var see = 0f
    /** How far the camera flies in during one frame (share): that much everything is drawn out. */
    @JvmField var rush = 0f
    /** Different for every film. */
    @JvmField var seed = 1f
    /** Radius of the iris on the screen. */
    val size get() = kotlin.math.sqrt(kotlin.math.abs(ax * by - ay * bx)) * s
}

/** The textures of one still: the whole picture, the close-up, where the lids are, the colours of the iris. */
class EyeTex(val whole: Int, val w: Int, val h: Int, val close: Int, val mask: Int, val iris: Int)

/** Draws an [EyeShot] with [MemoryGl]. */
internal class EyeGl(private val gl: MemoryGl) {
    private var fibres = 0; private var fine = IntArray(3)

    /** The fibres of an iris, worked out once: round it × from the pupil to the edge. In three sizes, so a small eye doesn't flicker. */
    private fun fibres(seed: Float): IntArray {
        if (fine[0] != 0 && fibres == seed.toInt()) return fine
        val vp = IntArray(4); GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0); val was = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, was, 0)
        if (fine[0] != 0) GLES20.glDeleteTextures(3, fine, 0)
        val fb = IntArray(1); GLES20.glGenFramebuffers(1, fb, 0)
        for (i in 0 until 3) {
            val w = 4096 shr (i * 2 - (if (i == 2) 1 else 0)); val h = 512 shr i; val t = IntArray(1); GLES20.glGenTextures(1, t, 0); GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0]); MemoryGl.nice(); GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb[0]); GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, t[0], 0); GLES20.glViewport(0, 0, w, h)
            if (i == 0) { val p = gl.prog("iris", EyeShaders.IRIS); p.use(); p.f("uSeed", seed); gl.full(p) }
            else { val p = gl.prog("less", EyeShaders.LESS); p.use(); p.tex("uTex", 0, fine[i - 1]); val fw = 4096 shr (if (i == 1) 0 else 2); p.f("uStep", 1f / fw, 1f / (512 shr (i - 1))); p.f("uN", if (i == 1) 4f else 2f); gl.full(p) }
            fine[i] = t[0]
        }
        GLES20.glDeleteFramebuffers(1, fb, 0); GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, was[0]); GLES20.glViewport(vp[0], vp[1], vp[2], vp[3]); fibres = seed.toInt(); return fine
    }

    /**
     * Into [to]: the film [input], flown into. [mem] is the picture inside the pupil (0 = dark). [from], [into]: colours of the clip and of the
     * film as in [HdrColor].
     */
    fun draw(e: EyeShot, t: EyeTex?, input: Int, mem: Int, blank: Int, to: MemoryGl.Fbo, w: Int, h: Int, from: Float, into: Float, white: Float) {
        val asp = w.toFloat() / h; val p = gl.prog("eye", EyeShaders.EYE); val plate = e.plate; val rush = e.rush; val blur = rush > 0.0015f
        val a = if (blur) gl.fbo("ey0", w, h) else to
        val glow = if (mem != 0) gl.mean("eym", mem) else blank; val f = fibres(e.seed)
        gl.into(a); p.use(); gl.head(p); p.tex("uTex", 0, input); val on = t != null && plate != null
        val cr = cos(e.roll) / e.s; val sr = sin(e.roll) / e.s
        // Screen → the running film.
        p.f("uAsp", asp); p.f("uP", e.tx, e.ty); p.f("uM", cr, sr); p.f("uStill", if (on) e.still else 0f); p.f("uPx", 1f / h)
        p.tex("uWhole", 1, if (on) t!!.whole else blank); p.tex("uClose", 2, if (on) t!!.close else blank); p.tex("uMask", 3, if (on) t!!.mask else blank); p.tex("uIris", 4, if (on) t!!.iris else blank); p.tex("uMem", 5, if (mem != 0) mem else blank); p.tex("uGlow", 6, glow)
        val size = e.size
        // The fibres, in the size that fits what is seen of them.
        val round = 2f * PI.toFloat() * size * 0.62f * h; val lod = if (round > 2400f) 0 else if (round > 900f) 1 else 2; val next = min(2, lod + 1); val k = when (lod) { 0 -> ((round - 2400f) / 1400f).coerceIn(0f, 1f); 1 -> ((round - 900f) / 700f).coerceIn(0f, 1f); else -> 1f }
        p.tex("uFine", 7, f[lod]); p.tex("uFine2", 8, f[next]); p.f("uLod", k)
        if (on) {
            // Screen → eye units: from the middle of the iris, along the line of the corners.
            val det = (e.ax * e.by - e.ay * e.bx).let { if (kotlin.math.abs(it) < 1e-12f) 1e-12f else it }; val i0 = e.by / det; val i1 = -e.bx / det; val i2 = -e.ay / det; val i3 = e.ax / det; val dx = e.tx - e.ex; val dy = e.ty - e.ey
            p.f("uL", i0 * dx + i1 * dy, i2 * dx + i3 * dy); p.f("uN", i0 * cr + i1 * sr, -i0 * sr + i1 * cr, i2 * cr + i3 * sr, -i2 * sr + i3 * cr)
            // Eye units → the whole still (its width = 1).
            val pa = plate!!; p.f("uW", pa.cx, pa.cy); p.f("uV", cos(pa.angle) * pa.r, sin(pa.angle) * pa.r); p.f("uShape", t!!.w.toFloat() / t.h)
            fun ss(a: Float, b: Float, x: Float): Float { val v = ((x - a) / (b - a)).coerceIn(0f, 1f); return v * v * (3 - 2 * v) }
            val px = size * h; val native = pa.r * t.w; val near = ss(0.06f, 0.36f, size); p.f("uRound", 1f + (pa.rx - 1f) * (1f - ss(0.16f, 0.5f, size)), 1f + (pa.ry - 1f) * (1f - ss(0.16f, 0.5f, size))); p.f("uEll", pa.rx, pa.ry)
            // The close-up comes in where the whole picture runs out of detail.
            p.f("uNear", ss(native * 0.75f, native * 1.5f, px)); p.f("uOwn", ss(native * 1.1f, native * 2.4f, max(px, native * 2.4f * ss(0.05f, 0.13f, size)))); p.f("uTexel", 2f * EyePlate.REACH / pa.n)
            // Dark pictures get more light the closer we come; a dark iris even more, so its fibres can be seen.
            val all = (0.40f / pa.around.coerceIn(0.02f, 1f)).coerceIn(1f, 4f); val lit = 1f + (all - 1f) * near; val dark = ss(0.50f, 0.22f, pa.light / pa.around.coerceAtLeast(0.03f)) * ss(0.10f, 0.30f, pa.warm) * ss(0.03f, 0.09f, pa.colour); val iris = ((0.27f - 0.11f * dark) / (pa.light * all).coerceIn(0.01f, 1f)).coerceIn(0.9f, 3.4f); p.f("uLight", lit, 1f + (iris - 1f) * near)
            p.f("uBrown", dark * near); p.f("uWarm", ss(0.02f, 0.08f, pa.colour))
            p.f("uPupil", e.pupil); p.f("uSee", e.see); p.f("uSize", size); p.f("uSoft", ss(0.10f, 0.45f, size)); p.f("uGlint", (1f - ss(0.32f, 0.56f, size)) * (1f - ss(0.05f, 0.7f, e.see)))
        } else { p.f("uNear", 0f); p.f("uOwn", 0f) }
        p.f("uFrom", from); p.f("uTo", into); p.f("uFilmWhite", white); gl.full(p)
        if (blur) {
            // Everything flies past: drawn out away from the middle, in two passes so it stays smooth.
            val b = gl.fbo("ey1", w, h); val z = gl.prog("rush", EyeShaders.RUSH); gl.into(b); z.use(); z.tex("uTex", 0, a.tex); z.f("uK", rush); z.f("uAsp", asp); gl.full(z); gl.into(to); z.tex("uTex", 0, b.tex); z.f("uK", rush / 12f); gl.full(z)
        }
    }

    fun release() { if (fine[0] != 0) GLES20.glDeleteTextures(3, fine, 0); fine = IntArray(3); fibres = 0 }

    companion object {
        /** A picture from plain bytes (red green blue, first row on top). Unit 7 is used for the upload: nothing that is bound gets lost. */
        fun upload(b: ByteArray, w: Int, h: Int, turn: Boolean = false): Int {
            val d = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()); val row = ByteArray(w * 4); for (y in 0 until h) { for (x in 0 until w) { val i = (y * w + x) * 3; row[x * 4] = b[i]; row[x * 4 + 1] = b[i + 1]; row[x * 4 + 2] = b[i + 2]; row[x * 4 + 3] = -1 }; d.put(row) }; d.flip()
            val t = IntArray(1); GLES20.glGenTextures(1, t, 0); GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 7); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0]); MemoryGl.nice(); if (turn) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, d); return t[0]
        }
    }
}

internal object EyeShaders {
    /**
     * The fibres: across = round the iris, down = pupil to edge. Red: light and dark of the fibres (0.5 = the eye's own colour), green: the warm
     * colour around the pupil, blue: gaps between the fibres, alpha: always 1.
     */
    const val IRIS = """
precision highp float;
varying vec2 vP;
uniform float uSeed;
float h1(vec2 p) { vec3 q = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973)); q += dot(q, q.yzx + 33.33); return fract((q.x + q.y) * q.z); }
// Smooth noise that closes after [n] steps round the iris.
float nz(float x, float y, float n, float s) {
  x = x * n; vec2 i = floor(vec2(x, y)); vec2 f = vec2(x, y) - i; f = f * f * f * (f * (f * 6.0 - 15.0) + 10.0); float a = mod(i.x, n); float b = mod(i.x + 1.0, n); float o = s * 17.0 + uSeed * 31.0;
  return mix(mix(h1(vec2(a, i.y + o)), h1(vec2(b, i.y + o)), f.x), mix(h1(vec2(a, i.y + 1.0 + o)), h1(vec2(b, i.y + 1.0 + o)), f.x), f.y);
}
// Strands: thin light lines with dark between them.
float strand(float x, float y, float n, float s) { float v = nz(x, y, n, s); return 1.0 - abs(2.0 * v - 1.0); }
void main() {
  float u = vP.x; float q = vP.y;
  float ring = 0.235 + 0.075 * (nz(u, 0.5, 26.0, 1.0) - 0.5) + 0.045 * (nz(u, 0.5, 61.0, 2.0) - 0.5) + 0.03 * (nz(u, 0.5, 7.0, 3.0) - 0.5);   // where the inner and the outer part meet: a zigzag
  float out_ = smoothstep(ring - 0.02, ring + 0.05, q);
  // The fibres wander, and two layers of them cross.
  float w = (nz(u, q * 3.0, 18.0, 4.0) - 0.5) * 0.020 + (nz(u, q * 6.0, 47.0, 5.0) - 0.5) * 0.0075; float a = u + w * (0.35 + q); float b = u - w * (0.6 + q) + 0.0035 * sin(q * 7.0 + 31.4159265 * u);
  float s1 = strand(a, q * 1.5, 150.0, 6.0); float s2 = strand(b, q * 1.9 + 3.0, 190.0, 7.0); float s3 = strand(a, q * 3.1, 410.0, 8.0); float s4 = strand(b, q * 4.0, 760.0, 9.0); float big = nz(a, q * 1.2, 44.0, 10.0); float big2 = nz(b, q * 1.6, 17.0, 11.0);
  s1 = pow(s1, 2.2); s2 = pow(s2, 2.6); s3 = pow(s3, 1.6);
  float fib = 0.40 * max(s1, s2 * 0.85) + 0.24 * s3 + 0.12 * s4 + 0.26 * (big - 0.5) + 0.22 * (big2 - 0.5);
  // Gaps: where the strands part, long and uneven, most of them near the zigzag.
  float gap = 0.0; float rim = 0.0;
  for (int j = 0; j < 2; j++) { float n = j == 0 ? 27.0 : 41.0; float jf = float(j) * 40.0 + uSeed; float gx = (j == 0 ? a : b) * n; float gi = floor(gx);
    for (int k = -1; k <= 1; k++) { float id = mod(gi + float(k), n); float r1 = h1(vec2(id, 3.0 + jf)); float r2 = h1(vec2(id, 8.0 + jf)); float r3 = h1(vec2(id, 13.0 + jf)); float cy = ring + 0.09 + 0.36 * r2 * r2; vec2 d = vec2((gx - (gi + float(k) + 0.15 + 0.7 * r1)) / (0.10 + 0.20 * r3), (q - cy) / (0.07 + 0.15 * r1)); d.x += 0.5 * d.y * (r2 - 0.5) + 1.1 * (nz(u, q * 14.0, 90.0, 12.0) - 0.5);
      float l = pow(abs(d.x), 1.35) + pow(abs(d.y), 1.35) + 0.45 * (nz(u, q * 22.0, 240.0, 13.0) - 0.5); float on = step(0.50, r3) * (0.45 + 0.55 * r2); gap = max(gap, on * smoothstep(1.0, 0.25, l)); rim = max(rim, on * exp(-pow((l - 1.05) / 0.28, 2.0))); } }
  // Inside the zigzag: finer, straighter, denser.
  float in1 = pow(strand(u + w * 0.25, q * 2.5, 300.0, 14.0), 1.5); float in2 = strand(u, q * 4.0, 640.0, 15.0); float in3 = nz(u + w * 0.3, q * 7.0, 120.0, 17.0); float inner = 0.34 * in1 + 0.26 * in2 + 0.30 * (big - 0.5) + 0.34 * (in3 - 0.5);
  float v = mix(inner - 0.06, fib + 0.05, out_);
  v += 0.30 * exp(-pow((q - ring) / 0.024, 2.0)) * (0.35 + 0.9 * nz(u, 1.5, 90.0, 16.0));
  v += rim * 0.09 - gap * 0.26 * (0.65 + 0.6 * (1.0 - s3));
  // Folds running round it.
  float fo = 0.0; for (int k = 0; k < 4; k++) { float f = float(k); float c = 0.50 + 0.125 * f + 0.03 * (nz(u, f, 9.0, 20.0) - 0.5); fo += exp(-pow((q - c) / 0.012, 2.0)) * smoothstep(0.42, 0.66, nz(u, f + 0.5, 6.0, 21.0)); } v -= 0.10 * fo;
  // The dark edge outside, soft and uneven.
  float ed = smoothstep(0.66 + 0.10 * (nz(u, 0.5, 52.0, 22.0) - 0.5) + 0.05 * (nz(u, 0.5, 190.0, 23.0) - 0.5), 1.02, q); v = mix(v, v * 0.5 - 0.20, ed * 0.9);
  // The frill of the pupil.
  float fr = smoothstep(0.030 + 0.018 * (nz(u, 0.5, 88.0, 24.0) - 0.5), 0.008, q); v = mix(v, 0.02 + 0.22 * nz(u, 0.5, 130.0, 25.0), fr * 0.85);
  float warm = (1.0 - smoothstep(ring * 0.55, ring + 0.10 + 0.10 * (nz(u, 0.5, 40.0, 26.0) - 0.5), q)) * (0.55 + 0.45 * big) + 0.35 * smoothstep(0.66, 0.80, nz(u, q * 2.0, 23.0, 27.0)) * out_ * (1.0 - ed);
  gl_FragColor = vec4(clamp(0.5 + (v - 0.27) * 0.72, 0.0, 1.0), clamp(warm + fr * 0.6, 0.0, 1.0), clamp(gap * 0.55 * (1.0 - 0.6 * s3) + fr * 0.5, 0.0, 1.0), 1.0);
}
"""
    /** The same, smaller. */
    const val LESS = """
precision highp float;
varying vec2 vP;
uniform sampler2D uTex; uniform vec2 uStep; uniform float uN;
void main() { vec4 c = vec4(0.0); vec2 q = vec2(vP.x, 1.0 - vP.y); for (int j = 0; j < 2; j++) for (int i = 0; i < 4; i++) c += texture2D(uTex, q + uStep * vec2((float(i) - 1.5) * uN * 0.25, float(j) - 0.5)); gl_FragColor = c / 8.0; }
"""
    /** Drawn out towards and away from the middle. */
    const val RUSH = """
precision highp float;
varying vec2 vP;
uniform sampler2D uTex; uniform float uK; uniform float uAsp;
void main() { vec2 q = vec2(vP.x, 1.0 - vP.y); vec2 d = q - 0.5; vec4 c = vec4(0.0); for (int i = 0; i < 12; i++) c += texture2D(uTex, 0.5 + d * (1.0 + uK * ((float(i) + 0.5) / 12.0 - 0.5))); gl_FragColor = c / 12.0; }
"""
    const val EYE = MemShaders.HEAD + HdrColor.GLSL + """
uniform sampler2D uTex; uniform sampler2D uWhole; uniform sampler2D uClose; uniform sampler2D uMask; uniform sampler2D uIris; uniform sampler2D uMem; uniform sampler2D uGlow; uniform sampler2D uFine; uniform sampler2D uFine2;
uniform float uAsp; uniform float uPx; uniform vec2 uP; uniform vec2 uM; uniform float uStill; uniform vec2 uL; uniform vec4 uN; uniform vec2 uW; uniform vec2 uV; uniform float uShape; uniform vec2 uRound; uniform vec2 uEll; uniform float uNear; uniform float uOwn; uniform float uTexel; uniform float uLod;
uniform vec2 uLight; uniform float uBrown; uniform float uPupil; uniform float uSee; uniform float uSize; uniform float uSoft; uniform float uGlint; uniform float uWarm;
const float REACH = 6.0;
// The still's pictures hold what the decoder gave; the film gets them the same way as the running clip.
vec3 conv(vec3 c) { return uFrom < 0.5 ? c : toD(intoFilm(c)); }
vec3 whole(vec2 l) { vec2 q = uW + vec2(uV.x * l.x - uV.y * l.y, (uV.y * l.x + uV.x * l.y) * uShape); return conv(texture2D(uWhole, clamp(q, 0.0, 1.0)).rgb); }
vec3 tap(vec2 l) { return texture2D(uClose, clamp(l / (2.0 * REACH) + 0.5, 0.001, 0.999)).rgb; }
// The close-up; [r] = how far out of focus (eye units).
vec3 closeUp(vec2 l, float r) {
  vec3 c = vec3(0.0); float foot = uPx / uSize; float R = max(r, foot * 0.5);
  if (R < uTexel * 0.6) return conv(tap(l));
  float an = hash(gl_FragCoord.xy) * 6.2831853 * smoothstep(0.02, 0.10, r);
  for (int i = 0; i < 14; i++) { float k = float(i) + 0.5; float q = sqrt(k / 14.0) * R; float a = k * 2.3999632 + an; c += tap(l + q * vec2(cos(a), sin(a))); }
  return conv(c / 14.0);
}
vec4 mask(vec2 l) { return texture2D(uMask, clamp(l / (2.0 * REACH) + 0.5, 0.001, 0.999)); }
void main() {
  vec2 d = vec2((vP.x - 0.5) * uAsp, vP.y - 0.5); vec2 p = uP + vec2(uM.x * d.x - uM.y * d.y, uM.y * d.x + uM.x * d.y); vec2 q = vec2(p.x / uAsp, p.y) + 0.5;
  vec3 c = vec3(0.0); if (uStill < 0.999) c = up(uTex, clamp(q, vec2(0.0005), vec2(0.9995)));
  if (uStill < 0.001) { gl_FragColor = vec4(c, 1.0); return; }
  vec2 l0 = uL + vec2(dot(uN.xy, d), dot(uN.zw, d)); vec2 l = l0 * uRound; vec2 e = l / uEll; float r = length(e); float foot = uPx / uSize;
  float far = length(l * vec2(0.72, 1.0)); vec3 s = vec3(0.0); float inClose = uNear * (1.0 - smoothstep(REACH * 0.50, REACH * 0.97, max(length(l), max(abs(l.x), abs(l.y)))));
  if (inClose < 0.999) { s = whole(l); vec2 wq = uW + vec2(uV.x * l.x - uV.y * l.y, (uV.y * l.x + uV.x * l.y) * uShape); vec2 in_ = smoothstep(vec2(-0.004), vec2(0.004), wq) * smoothstep(vec2(-0.004), vec2(0.004), 1.0 - wq); if (in_.x * in_.y < 0.999) s = mix(up(uTex, clamp(q, vec2(0.0005), vec2(0.9995))), s, in_.x * in_.y); }
  vec4 mk = mask(l); float eye = mk.r;
  if (inClose > 0.001) {
    // A lens this close is only sharp where the eye is.
    float soft = uSoft * 0.34 * smoothstep(0.98, 2.9, far); vec3 k = closeUp(l, soft);
    // What no camera saw any more: the grain of the skin.
    float g = (noise(l * 23.0) - 0.5) * 0.55 + (noise(l * 51.0 + 7.0) - 0.5) * 0.35 + (noise(l * 117.0 + 3.0) - 0.5) * 0.25; k *= 1.0 + g * 0.13 * uOwn * (1.0 - eye) * (1.0 - smoothstep(0.05, 0.22, soft)) * smoothstep(0.05, 0.16, luma(k)); s = mix(s, k, inClose);
  }
  s *= uLight.x; s = mix(s, 1.0 - 0.35 * exp(-(s - 0.65) / 0.35), step(0.65, s));
  // The iris.
  float soften = max(foot * 1.2, 0.012); float inIris = eye * (1.0 - smoothstep(1.045 - soften, 1.045 + soften, r)) * uOwn;
  if (inIris > 0.002) {
    float an = atan(e.y, e.x) / 6.2831853; float v = clamp((r - uPupil) / (1.0 - uPupil), 0.0, 1.0); vec3 f = mix(texture2D(uFine2, vec2(an, 1.0 - v)).rgb, texture2D(uFine, vec2(an, 1.0 - v)).rgb, uLod);
    vec3 b = conv(texture2D(uIris, vec2(an, clamp((max(r, 0.40) - 0.36) / 0.60, 0.03, 0.97))).rgb) * uLight.x * uLight.y; float lb = luma(b);
    b = mix(b, lb * vec3(1.52, 0.92, 0.55), uBrown * 0.7); lb = luma(b); b = mix(vec3(lb), b, 1.0 + 0.16 * uSoft * uWarm);
    float k = (f.r - 0.5) * 2.0; vec3 i = b * (1.0 + 1.15 * k + 0.35 * max(k, 0.0) * k); vec3 wm = lb * mix(vec3(1.50, 0.98, 0.52), vec3(1.75, 0.93, 0.42), uBrown); i = mix(i, wm * (1.0 + 1.15 * k), f.g * 0.52 * uWarm); i *= 1.0 - 0.62 * f.b; i = max(i, 0.0);
    // Hollow like a bowl: light from above lands on its lower half; the lid throws a shadow on top.
    i *= 1.0 + 0.16 * e.y * uSoft; float above = mask(l + vec2(0.0, -0.20)).r; i *= mix(0.70, 1.0, smoothstep(0.1, 0.95, above)); i *= 1.0 - 0.55 * smoothstep(0.90, 1.04, r);
    vec3 me = texture2D(uGlow, vec2(0.5)).rgb; float rim = exp(-max(r - uPupil, 0.0) / (uPupil * 0.42 + 0.03)); i += (me * 0.9 + 0.1) * (0.35 + 0.65 * f.r) * rim * uSee * 0.55;
    // The pupil, and what is in it.
    float hole = 1.0 - smoothstep(uPupil - max(foot, 0.006), uPupil + max(foot, 0.006), r + 0.010 * (f.r - 0.5)); vec3 deep = vec3(0.010, 0.010, 0.012);
    if (uSee > 0.001 && hole > 0.001) {
      float rs = uPupil * uSize; float z = min(1.0, 2.0 * rs / min(1.0, uAsp) * 1.02); float pr = clamp(r / uPupil, 0.0, 1.0); float bend = 1.0 - 0.20 * (1.0 - smoothstep(0.5, 1.0, z)) * pr * pr; vec2 m = (vP - 0.5) / z * bend + 0.5; m = 1.0 - abs(1.0 - abs(m));
      float ft = 0.5 * uPx / z; vec3 w = (up4(uMem, m + vec2(ft, ft * 0.4)).rgb + up4(uMem, m + vec2(-ft * 0.4, ft)).rgb + up4(uMem, m - vec2(ft, ft * 0.4)).rgb + up4(uMem, m - vec2(-ft * 0.4, ft)).rgb) * 0.25;
      deep = mix(deep, w * (1.0 - 0.85 * smoothstep(0.62, 1.0, pr) * (1.0 - smoothstep(0.85, 1.0, z))), uSee);
    }
    i = mix(i, deep, hole);
    // Wet: the window or lamp that stood in front of the eye, sharp again.
    float wet = mk.g; wet = smoothstep(0.26, 0.66, wet) * uGlint * 0.9; i = 1.0 - (1.0 - min(i, 1.0)) * (1.0 - vec3(0.98, 0.99, 1.0) * wet);
    vec2 bx = (e - vec2(-0.30, -0.36)) * mat2(0.985, 0.17, -0.17, 0.985); bx.y += 0.35 * bx.x * bx.x; vec2 bq = abs(bx) - vec2(0.105, 0.135) + 0.03; float bd = length(max(bq, 0.0)) + min(max(bq.x, bq.y), 0.0) - 0.03; float pane = smoothstep(0.012, -0.012, bd) * (1.0 - 0.75 * smoothstep(0.011, 0.005, min(abs(bx.x), abs(bx.y + 0.01)))); i += vec3(0.86, 0.93, 1.0) * pane * 0.30 * uSoft * uGlint * smoothstep(0.35, 0.95, above) * (1.0 - wet);
    s = mix(s, i, inIris);
  }
  gl_FragColor = vec4(mix(c, s, uStill), 1.0);
}
"""
}
