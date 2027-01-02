package com.cineforge.app.engine

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The eye in the film's frame at one moment: its middle (heights of the frame, from the middle), radius of the iris, turn. */
class EyeAt(val x: Float, val y: Float, val r: Float, val a: Float)

/**
 * The story of "Into the eye": the shot runs, the camera flies into the eye ([t0]–[t1]), the memories fill the picture, it flies back out
 * ([t2]–[t3]) and the shot goes on. Seconds from the start of the clip; only the settings and the length decide, so every part of the app agrees.
 */
class EyeTimes(m: Memories, n: Int, dur: Float) {
    val t0: Float; val t1: Float; val t2: Float; val t3: Float
    /** The pictures of the clip used for the close-ups: in the middle of the change from the running film to the still, and back. */
    val in_: Float; val out: Float
    init {
        val v = 0.45f + 1.1f * m.speed.coerceIn(0f, 1f); var a = 2.7f / v.coerceIn(0.55f, 1.7f); var b = 2.2f / v.coerceIn(0.55f, 1.7f); var head = min(0.9f, dur * 0.1f); var tail = min(0.7f, dur * 0.07f)
        // A short clip gets a quicker flight rather than no memories.
        val least = min(1.2f, dur * 0.25f); val k = min(1f, (dur - head - tail - least) / (a + b)).coerceAtLeast(0.15f); a *= k; b *= k
        val want = max(least, n * mix(0.9f, 3.5f, m.many.coerceIn(0f, 1f))); val room = (dur - a - b - tail).coerceAtLeast(0f)
        if (m.eyeAt >= 0f) head = (m.eyeAt.coerceIn(0f, 1f) * dur).coerceIn(0f, max(0f, room - min(least, room)))
        t0 = head; t1 = t0 + a; t2 = min(t1 + want, max(t1 + 0.05f, dur - b - tail)); t3 = t2 + b; in_ = t0 + a * CROSS_IN; out = t2 + b * CROSS_OUT
    }
    private fun mix(p: Float, q: Float, x: Float) = p + (q - p) * x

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
     * moment the still takes over. [plate] = the still that is flown into.
     */
    fun shot(w: EyeTimes, t: Float, now: EyeAt?, held: EyeAt?, plate: EyePlate?, key: String, asp: Float, seed: Int): EyeShot? {
        val into = t > w.t0 && t < w.t1; val back = t > w.t2 && t < w.t3; if (!into && !back || plate == null) return null; val e0 = held ?: return null
        val len = if (into) w.t1 - w.t0 else w.t3 - w.t2; val x = if (into) (t - w.t0) / len else (t - w.t2) / len; fun log(q: Float) = if (into) inward(q, e0.r, asp) else outward(q, e0.r, asp)
        val l = log(x); val s = exp(l); val o = EyeShot(); o.plate = plate; o.key = key; o.seed = seed.toFloat()
        // While the still comes in, the eye is where it is in the film; from then on it holds still.
        val still = ss(0.18f, 0.66f, l); val keep = ss(0.35f, 1f, still); val e = now ?: e0; fun mix(a: Float, b: Float) = a + (b - a) * keep
        o.ex = mix(e.x, e0.x); o.ey = mix(e.y, e0.y); o.er = mix(e.r, e0.r); var d = (e0.a - e.a) % EyeFinder.TURN; if (d > EyeFinder.TURN / 2) d -= EyeFinder.TURN; if (d < -EyeFinder.TURN / 2) d += EyeFinder.TURN; o.ea = e.a + d * keep
        o.s = s; o.still = still; o.tx = o.ex * (1f - 1f / s); o.ty = o.ey * (1f - 1f / s)
        val size = o.size; val far = ss(0.05f, 1f, size); o.roll = (if (into) 0.16f else -0.13f) * far * min(1f, l / 1.2f)
        // The pupil closes a little as the light falls in, then opens and lets us through.
        val p0 = plate.pupil; o.pupil = p0 + (0.33f - p0) * ss(0.08f, 0.30f, size) + (OPEN - 0.33f) * ss(0.34f, 1.15f * min(1f, max(asp, 0.56f)), size)
        o.see = ss(0.10f, 0.34f, size * min(1f, 0.4f + 0.6f / max(0.56f, min(1f, asp)) * 0.6f + 0.1f))
        val h = 1f / 24f / len; o.rush = ((log(min(1f, x + h / 2)) - log(max(0f, x - h / 2))).let { kotlin.math.abs(it) } * 0.62f).coerceIn(0f, 0.34f)
        return o
    }
}
