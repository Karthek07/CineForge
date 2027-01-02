package com.cineforge.app.engine

import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Where both eyes of the main person are in every picture of a clip. Everything is a share of the picture's width (also what goes down). */
class EyeTrack(private val at: LongArray, private val v: FloatArray) {
    /** The eye at a moment: the iris and its radius, how it's turned. */
    class Spot(val x: Float, val y: Float, val r: Float, val a: Float)
    val count get() = at.size
    private fun g(i: Int, eye: Int, k: Int) = v[i * N + 4 + eye * E + k]
    private fun there(i: Int) = v[i * N + 2] > 0f

    init { steady() }

    /**
     * While somebody blinks the iris can't be seen and the model guesses: there it stays where it was between the corners. Its size is a fixed share of
     * the eye's width, so it is taken from the clear pictures around.
     */
    private fun steady() {
        for (e in 0..1) {
            val n = at.size; val ok = BooleanArray(n) { there(it) && g(it, e, OPEN) > 0.17f }; val u = FloatArray(n); val w = FloatArray(n); val q = FloatArray(n)
            for (i in 0 until n) if (there(i)) { val c = cos(g(i, e, TURN)); val s = sin(g(i, e, TURN)); val l = g(i, e, WIDE); val dx = g(i, e, X) - g(i, e, MX); val dy = g(i, e, Y) - g(i, e, MY); u[i] = (dx * c + dy * s) / l; w[i] = (-dx * s + dy * c) / l; q[i] = g(i, e, R) / l }
            for (i in 0 until n) { if (!there(i)) continue
                var k = 0f; var a = 0f; var b = 0f; var d = 0f; var kr = 0f
                for (j in max(0, i - 12)..min(n - 1, i + 12)) { if (!ok[j]) continue; val dt = abs(at[j] - at[i]) / 1e6f; val near = if (ok[i]) 0.035f else 0.16f; val g1 = exp(-(dt / near) * (dt / near)) + (if (ok[i]) 0f else 1e-5f); val g2 = exp(-(dt / 0.22f) * (dt / 0.22f)) + 1e-5f; k += g1; a += u[j] * g1; b += w[j] * g1; kr += g2; d += q[j] * g2 }
                if (k <= 0f) continue; a /= k; b /= k; d /= kr; val c = cos(g(i, e, TURN)); val s = sin(g(i, e, TURN)); val l = g(i, e, WIDE); val o = i * N + 4 + e * E; v[o + X] = g(i, e, MX) + (a * c - b * s) * l; v[o + Y] = g(i, e, MY) + (a * s + b * c) * l; v[o + R] = d * l }
        }
    }

    private fun near(us: Long): Int { val k = java.util.Arrays.binarySearch(at, us); if (k >= 0) return k; val j = -k - 1; return if (j <= 0) 0 else if (j >= at.size) at.size - 1 else if (us - at[j - 1] <= at[j] - us) j - 1 else j }

    /** Eye [eye] (0 = left in the picture) at [us], calm: what the model is unsure about by a hair doesn't shake the camera. Null when nobody is there. */
    fun at(us: Long, eye: Int): Spot? {
        if (at.isEmpty()) return null; val m = near(us); if (at.size == 1) return if (there(0)) Spot(g(0, eye, X), g(0, eye, Y), g(0, eye, R), g(0, eye, TURN)) else null
        // A straight line through the pictures around, weighted by how near they are (so nothing lags behind a moving head).
        val wide = 0.075f; var s0 = 0f; var s1 = 0f; var s2 = 0f; val a = FloatArray(4); val b = FloatArray(4); var last = -1; var turn = 0f
        for (i in max(0, m - 10)..min(at.size - 1, m + 10)) {
            if (!there(i)) continue; val t = (at[i] - us) / 1e6f; if (abs(t) > 0.5f) continue
            // (A cut in the clip: the eye jumps, nothing may be mixed across it.)
            if (hypot(g(i, eye, X) - g(m, eye, X), g(i, eye, Y) - g(m, eye, Y)) > 1.2f * g(m, eye, WIDE) && there(m)) continue
            val k = exp(-(t / wide) * (t / wide)) + 1e-6f; if (last < 0) turn = g(i, eye, TURN); last = i; var d = g(i, eye, TURN) - turn; if (d > PI) d -= 2 * PI.toFloat(); if (d < -PI) d += 2 * PI.toFloat()
            val x = floatArrayOf(g(i, eye, X), g(i, eye, Y), g(i, eye, R), turn + d); s0 += k; s1 += k * t; s2 += k * t * t; for (q in 0..3) { a[q] += k * x[q]; b[q] += k * t * x[q] }
        }
        if (s0 <= 0f) return null; val det = s0 * s2 - s1 * s1; fun f(q: Int): Float { return if (det > 1e-4f * s0 * s0 * 0.01f) (s2 * a[q] - s1 * b[q]) / det else a[q] / s0 }
        val r = a[2] / s0; if (r <= 0f) return null; return Spot(f(0), f(1), r, a[3] / s0)
    }

    /** How far this person's eyes are usually open (narrow eyes are open too). */
    private val usual: FloatArray by lazy { FloatArray(2) { e -> val l = at.indices.filter { there(it) }.map { g(it, e, OPEN) }.sorted(); if (l.isEmpty()) 0.3f else l[l.size * 8 / 10].coerceIn(0.20f, 0.42f) } }
    private fun worth(i: Int, e: Int): Float {
        if (!there(i)) return 0f; val open = ((g(i, e, OPEN) / usual[e] - 0.52f) / 0.33f).coerceIn(0f, 1f); val a = g(i, e, WIDE); val b = g(i, 1 - e, WIDE); val round = ((a / max(1e-6f, max(a, b)) - 0.35f) / 0.5f).coerceIn(0f, 1f); val h = v[i * N + 3]
        val x = g(i, e, X); val y = g(i, e, Y); val l = a * 0.6f; val side = abs((x - g(i, e, MX)) * cos(g(i, e, TURN)) + (y - g(i, e, MY)) * sin(g(i, e, TURN))) / max(1e-6f, a); val front = 1f - 0.9f * ((side - 0.11f) / 0.15f).coerceIn(0f, 1f)   // (looking at us, not to the side)
        val inside = if (x > l && x < 1f - l && y > l && y < h - l) 1f else 0.1f
        return open * open * front * (0.25f + 0.75f * round) * inside * v[i * N + 2]
    }

    /** The picture to fly into near [us]: eye open, sharp, and not far away in time. -1 when there is none. */
    fun best(us: Long, eye: Int, from: Long = us, to: Long = us): Long {
        fun look(lo: Long, hi: Long, reach: Long, least: Float, far: Float): Long {
            var top = least; var pick = -1L; var crisp = 1e-4f; for (i in at.indices) if (there(i) && at[i] in lo..hi) crisp = max(crisp, g(i, eye, CRISP))
            for (i in at.indices) { if (at[i] !in lo..hi) continue; val q = g(i, eye, CRISP) / crisp; val s = worth(i, eye) * (0.15f + 0.85f * q * q); if (s <= least) continue; val t = s * (1f - far * (abs(at[i] - us).toFloat() / reach).coerceAtMost(1f)); if (t > top * (if (pick < 0L) 0f else 1f)) { top = t; pick = at[i] } }
            return pick
        }
        // Best of all a picture the film shows while the camera sets off ([from]–[to]): there the still takes over without anybody seeing it. Else a good
        // one from around, and only if there's none anywhere, one with half-closed eyes.
        for (least in floatArrayOf(0.34f, 0.07f)) {
            if (to > from) look(from, to, to - from, least, 0.35f).let { if (it >= 0L) return it }
            for (reach in longArrayOf(420_000L, 1_200_000L, 3_000_000L, Long.MAX_VALUE / 4)) look(us - reach, us + reach, min(reach, 20_000_000L), least, 0.55f).let { if (it >= 0L) return it }
        }
        return -1L
    }

    /** Which eye is seen better around these moments (0 = left in the picture). */
    fun better(vararg us: Long): Int {
        val s = FloatArray(2); for (t in us) for (i in at.indices) { val d = abs(at[i] - t) / 600_000f; if (d < 1f) for (e in 0..1) s[e] += worth(i, e) * g(i, e, WIDE) * (1f - d) }
        return if (s[1] > s[0] * 1.02f) 1 else 0
    }

    /** The face (middle, size, turn) in the picture nearest to [us]. */
    fun face(us: Long): FloatArray? { if (at.isEmpty()) return null; val i = near(us); if (!there(i)) return null; val a = g(i, 0, TURN); return floatArrayOf(v[i * N], v[i * N + 1], FACE * hypot(g(i, 0, MX) - g(i, 1, MX), g(i, 0, MY) - g(i, 1, MY)), a) }

    /** Share of the pictures with a face in them. */
    val seen: Float get() = if (at.isEmpty()) 0f else at.indices.count { there(it) } / at.size.toFloat()
    /** Somewhere there's an open eye. */
    fun any(eye: Int) = at.indices.any { worth(it, eye) > 0.05f }

    /** The middle of the face around [us] (share of the width and of the height), calm. */
    fun middle(us: Long, about: Long): Pair<Float, Float>? {
        var w = 0f; var x = 0f; var y = 0f; for (i in at.indices) { val d = abs(at[i] - us).toFloat() / about; if (d >= 1f && at.size > 1 || !there(i)) continue; val k = if (at.size == 1) 1f else (1f - d * d).let { it * it }; w += k; x += k * v[i * N]; y += k * v[i * N + 1] / v[i * N + 3] }
        return if (w > 0f) x / w to y / w else null
    }

    fun write(o: DataOutputStream) { o.writeInt(MAGIC); o.writeInt(at.size); at.forEach { o.writeLong(it) }; v.forEach { o.writeFloat(it) } }

    /** Collects the pictures of a clip. */
    class Maker { private val t = ArrayList<Long>(); private val l = ArrayList<FloatArray>()
        fun add(us: Long, w: Int, h: Int, f: EyeFace?) {
            val o = FloatArray(N); val k = 1f / w; o[3] = h * k
            if (f != null) { o[0] = f.cx * k; o[1] = f.cy * k; o[2] = f.sure; for ((e, s) in listOf(f.left, f.right).withIndex()) { val q = 4 + e * E; o[q + X] = s.cx * k; o[q + Y] = s.cy * k; o[q + R] = s.r * k; o[q + TURN] = s.angle; o[q + MX] = (s.ax + s.bx) / 2f * k; o[q + MY] = (s.ay + s.by) / 2f * k; o[q + WIDE] = max(1e-5f, s.wide * k); o[q + OPEN] = s.open; o[q + CRISP] = s.crisp } }
            t += us; l += o
        }
        fun done(): EyeTrack { val i = t.indices.sortedBy { t[it] }; return EyeTrack(LongArray(i.size) { t[i[it]] }, FloatArray(i.size * N) { l[i[it / N]][it % N] }) }
        val size get() = t.size
    }

    companion object {
        private const val MAGIC = 0x45594531; private const val E = 9; private const val N = 4 + 2 * E; private const val FACE = 2.35f
        private const val X = 0; private const val Y = 1; private const val R = 2; private const val TURN = 3; private const val MX = 4; private const val MY = 5; private const val WIDE = 6; private const val OPEN = 7; private const val CRISP = 8
        fun read(i: DataInputStream): EyeTrack { check(i.readInt() == MAGIC); val n = i.readInt(); check(n in 0..500_000); return EyeTrack(LongArray(n) { i.readLong() }, FloatArray(n * N) { i.readFloat() }) }
    }
}
