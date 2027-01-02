package com.cineforge.app.engine

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The eye in the film's frame at one moment: its middle (heights of the frame, from the middle), and where one iris radius along the line of its
 * corners ([ax], [ay]) and across it ([bx], [by]) ends up. A mirrored or stretched clip is in there too.
 */
class EyeAt(val x: Float, val y: Float, val ax: Float, val ay: Float, val bx: Float, val by: Float) {
    val r get() = kotlin.math.sqrt(kotlin.math.abs(ax * by - ay * bx))
    companion object {
        fun of(x: Float, y: Float, r: Float, a: Float) = EyeAt(x, y, cos(a) * r, sin(a) * r, -sin(a) * r, cos(a) * r)

        /** [s] (a place in the clip's own picture, which is [shape] wide for every 1 high) seen in the film through [map] (film → clip, see MemoryGl.draw). */
        fun of(s: EyeTrack.Spot, shape: Float, map: FloatArray, asp: Float): EyeAt? {
            val m = map; val d = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6]); if (kotlin.math.abs(d) < 1e-12f) return null
            val n = floatArrayOf(m[4] * m[8] - m[5] * m[7], m[2] * m[7] - m[1] * m[8], m[1] * m[5] - m[2] * m[4], m[5] * m[6] - m[3] * m[8], m[0] * m[8] - m[2] * m[6], m[2] * m[3] - m[0] * m[5], m[3] * m[7] - m[4] * m[6], m[1] * m[6] - m[0] * m[7], m[0] * m[4] - m[1] * m[3])
            fun go(x: Float, y: Float): FloatArray { val v = y * shape; val z = n[6] * x + n[7] * v + n[8]; return floatArrayOf(((n[0] * x + n[1] * v + n[2]) / z - 0.5f) * asp, (n[3] * x + n[4] * v + n[5]) / z - 0.5f) }
            val c = go(s.x, s.y); val ca = cos(s.a) * s.r; val sa = sin(s.a) * s.r; val p = go(s.x + ca, s.y + sa); val q = go(s.x - sa, s.y + ca); val e = EyeAt(c[0], c[1], p[0] - c[0], p[1] - c[1], q[0] - c[0], q[1] - c[1])
            return if (e.r.isFinite() && e.r > 1e-5f && c[0].isFinite() && c[1].isFinite()) e else null
        }
    }
}

/**
 * The story of "Into the eye": the shot runs, the camera flies into the eye ([t0]–[t1]), the memories fill the picture, it flies back out
 * ([t2]–[t3]) and the shot goes on. Seconds from the start of the clip; only the settings and the length decide, so every part of the app agrees.
 */
class EyeTimes(m: Memories, n: Int, dur: Float) {
    val t0: Float; val t1: Float; val t2: Float; val t3: Float
    /** The pictures of the clip used for the close-ups: in the middle of the change from the running film to the still, and back. */
    val in_: Float; val out: Float
    init {
        val v = (0.45f + 1.1f * m.speed.coerceIn(0f, 1f)).coerceIn(0.55f, 1.7f); var a = 2.7f / v; var b = 2.2f / v; val tail = min(0.7f, dur * 0.07f)
        val head = if (m.eyeAt >= 0f) min(m.eyeAt.coerceIn(0f, 1f) * dur, dur * 0.72f) else min(0.9f, dur * 0.1f); val left = dur - head - tail
        // In a short clip the flight gets quicker, so there is time for the memories.
        val least = min(max(1.2f, n * 0.9f), left * 0.40f); val k = min(1f, (left - least) / (a + b)); a *= k; b *= k
        val want = max(least, n * mix(0.9f, 3.5f, m.many.coerceIn(0f, 1f)))
        t0 = head; t1 = t0 + a; t2 = min(t1 + want, t1 + left - a - b); t3 = t2 + b; in_ = t0 + a * CROSS_IN; out = t2 + b * CROSS_OUT
    }
    private fun mix(p: Float, q: Float, x: Float) = p + (q - p) * x

    /** While the camera is here the running film is still sharp enough, and it's fast enough to hide a change. */
    val inFrom get() = t0 + (t1 - t0) * 0.25f; val inTo get() = t0 + (t1 - t0) * 0.43f; val outFrom get() = t2 + (t3 - t2) * 0.60f; val outTo get() = t2 + (t3 - t2) * 0.80f

    companion object { const val CROSS_IN = 0.36f; const val CROSS_OUT = 0.70f }
}

/** Where the camera is at every moment. */
object EyeCamera {
    private fun ss(a: Float, b: Float, x: Float): Float { val v = ((x - a) / (b - a)).coerceIn(0f, 1f); return v * v * (3 - 2 * v) }

    /** A curve through these points that never turns back (Fritsch–Carlson). */
    private fun curve(x: FloatArray, y: FloatArray, at: Float): Float {
        val n = x.size; if (at <= x[0]) return y[0]; if (at >= x[n - 1]) return y[n - 1]; val d = FloatArray(n - 1) { (y[it + 1] - y[it]) / (x[it + 1] - x[it]) }
        fun m(i: Int): Float = if (i == 0) 0f else if (i == n - 1) d[n - 2] else if (d[i - 1] * d[i] <= 0f) 0f else { val a = x[i + 1] - x[i]; val b = x[i] - x[i - 1]; val w1 = 2 * a + b; val w2 = a + 2 * b; (w1 + w2) / (w1 / d[i - 1] + w2 / d[i]) }
        var i = 0; while (i < n - 2 && at > x[i + 1]) i++; val h = x[i + 1] - x[i]; val t = (at - x[i]) / h; val t2 = t * t; val t3 = t2 * t
        return y[i] * (2 * t3 - 3 * t2 + 1) + h * m(i) * (t3 - 2 * t2 + t) + y[i + 1] * (-2 * t3 + 3 * t2) + h * m(i + 1) * (t3 - t2)
    }

    /** Radius of the iris when the pupil has left the frame. */
    private fun end(asp: Float) = hypot(asp, 1f) / 2f * 1.06f / OPEN
    private const val OPEN = 0.50f

    /** How much closer the camera is, as a logarithm, [x] of the way in (0..1) towards an eye of radius [r]. */
    private fun inward(x: Float, r: Float, asp: Float): Float {
        val s = min(1f, asp) ; val l0 = ln(r); val m1 = ln(max(0.30f * s, r * 1.25f)); val m2 = ln(max(0.62f * s, r * 1.7f)); val l1 = max(ln(end(asp)), m2 + 0.4f)
        return curve(floatArrayOf(0f, 0.12f, EyeTimes.CROSS_IN, 0.60f, 0.80f, 1f), floatArrayOf(0f, 0.03f, (m1 - l0) * 0.26f + 0.06f, m1 - l0, m2 - l0, l1 - l0), x)
    }
    private fun outward(x: Float, r: Float, asp: Float): Float {
        val s = min(1f, asp); val l0 = ln(r); val m1 = ln(max(0.26f * s, r * 1.25f)); val m2 = ln(max(0.60f * s, r * 1.7f)); val l1 = max(ln(end(asp)), m2 + 0.4f)
        // (Backwards in time: it starts slowly at the person.)
        return curve(floatArrayOf(0f, 0.12f, 1f - EyeTimes.CROSS_OUT, 0.58f, 0.78f, 1f), floatArrayOf(0f, 0.025f, (m1 - l0) * 0.26f + 0.04f, m1 - l0, m2 - l0, l1 - l0), 1f - x)
    }

    /**
     * The shot at [t], or null when the film (or a whole memory) is simply shown. [now] = the eye in the picture of this moment, [held] = the eye at the
     * moment the still takes over. [plate] = the still that is flown into, [cut] = when it takes over (or lets go).
     */
    fun shot(w: EyeTimes, t: Float, now: EyeAt?, held: EyeAt?, plate: EyePlate?, key: String, asp: Float, seed: Int, cut: Float): EyeShot? {
        val into = t > w.t0 && t < w.t1; val back = t > w.t2 && t < w.t3; if (!into && !back || plate == null) return null; val e0 = held ?: return null
        val len = if (into) w.t1 - w.t0 else w.t3 - w.t2; val x = if (into) (t - w.t0) / len else (t - w.t2) / len; fun log(q: Float) = if (into) inward(q, e0.r, asp) else outward(q, e0.r, asp)
        val l = log(x); val s = exp(l); val o = EyeShot(); o.plate = plate; o.key = key; o.seed = seed.toFloat()
        // While the still comes in (that moment of the film is the same picture), the eye is where it is in the film; from then on it holds still.
        val still = ss(cut - 0.055f, cut + 0.055f, t).let { if (into) it else 1f - it }; val keep = still; val e = now ?: e0; fun mix(a: Float, b: Float) = a + (b - a) * keep
        o.ex = mix(e.x, e0.x); o.ey = mix(e.y, e0.y); o.ax = mix(e.ax, e0.ax); o.ay = mix(e.ay, e0.ay); o.bx = mix(e.bx, e0.bx); o.by = mix(e.by, e0.by); o.s = s; o.still = still
        // The eye moves to the middle of the frame while it grows, only as far as the picture reaches around it.
        fun place(v: Float, half: Float): Float { val k = (kotlin.math.abs(v) / half).coerceIn(0f, 0.999f); val most = if (k < 1e-4f) 1f else 1f - (1f - s * (1f - k)) / k; return v - v * (1f - min(ss(0.05f, 1.5f, l), most).coerceIn(0f, 1f)) / s }
        o.tx = place(o.ex, asp / 2f); o.ty = place(o.ey, 0.5f)
        val size = o.size; val far = ss(0.05f, 1f, size); o.roll = (if (into) 0.16f else -0.13f) * far * min(1f, l / 1.2f)
        // The pupil closes a little as the light falls in, then opens and lets us through.
        val p0 = plate.pupil; o.pupil = p0 + (0.33f - p0) * ss(0.08f, 0.30f, size) + (OPEN - 0.33f) * ss(0.34f, 1.15f * min(1f, max(asp, 0.56f)), size)
        o.see = ss(0.10f, 0.34f, size * min(1f, 0.4f + 0.6f / max(0.56f, min(1f, asp)) * 0.6f + 0.1f))
        val h = 1f / 24f / len; o.rush = ((log(min(1f, x + h / 2)) - log(max(0f, x - h / 2))).let { kotlin.math.abs(it) } * 0.62f).coerceIn(0f, 0.34f)
        return o
    }
}
