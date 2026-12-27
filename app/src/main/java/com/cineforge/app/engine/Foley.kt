package com.cineforge.app.engine

import android.content.Context
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Film sounds made by the app itself: weather, places, footsteps, doors. 48 kHz stereo, no download, no licence. */
object Foley {
    const val RATE = TrailerSounds.RATE
    /** Length of a place's sound; longer shots repeat it with a crossfade. */
    const val BED_SEC = 24

    val BEDS = listOf("wind", "rain", "ocean", "river", "city", "birds", "night", "fire", "room")

    private class Rnd(var s: Long) { fun u(): Double { s = s * 6364136223846793005L + 1442695040888963407L; return (s ushr 11).toDouble() / (1L shl 53) }; fun n() = u() * 2 - 1 }

    /** A band of noise around [f] (2-pole resonator), [q] high = whistling. */
    private class Band(var f: Double, val q: Double) {
        private var a = 0.0; private var b = 0.0
        fun next(x: Double): Double { val w = 2 * sin(PI * min(f, RATE * 0.22) / RATE); val hp = x - b - a / q; a += w * hp; b += w * a; return a / q }
    }
    private class Low(var f: Double) { private var y = 0.0; fun next(x: Double): Double { y += (1 - exp(-2 * PI * f / RATE)) * (x - y); return y } }

    /** Slow random movement 0..1 with about [sec] seconds between turns. */
    private class Drift(private val r: Rnd, sec: Double) {
        private val n = (sec * RATE).toInt(); private var a = r.u(); private var b = r.u(); private var i = 0
        fun next(): Double { if (++i >= n) { i = 0; a = b; b = r.u() }; val t = i.toDouble() / n; val s = t * t * (3 - 2 * t); return a + (b - a) * s }
    }

    fun bed(ctx: Context, kind: String): File {
        val f = File(File(ctx.filesDir, "foley").also { it.mkdirs() }, "$kind-v1.wav"); if (f.length() > 1000) return f
        val (l, r) = make(kind); TrailerSounds.write(f, l, r); return f
    }

    internal fun make(kind: String): Pair<DoubleArray, DoubleArray> {
        val n = BED_SEC * RATE; val l = DoubleArray(n); val r = DoubleArray(n); val q = Rnd(kind.hashCode() * 7919L + 13)
        fun both(f: (DoubleArray, Rnd) -> Unit) { f(l, Rnd(q.s + 1)); f(r, Rnd(q.s + 999983)) }
        when (kind) {
            "wind" -> { val g = Drift(Rnd(5), 2.6); val g2 = Drift(Rnd(9), 0.7); val gust = DoubleArray(n) { 0.25 + 0.75 * (g.next() * 0.8 + g2.next() * 0.2).pow(1.6) }
                both { x, w -> val a = Low(300.0); val b = Band(420.0, 3.0); val c = Band(900.0, 7.0); for (t in 0 until n) { val e = gust[t]; val z = w.n(); a.f = 140 + 520 * e; b.f = 260 + 420 * e; c.f = 620 + 700 * e; x[t] = (a.next(z) * 1.6 + b.next(z) * 0.8 + c.next(z) * 0.22 * e) * e } } }
            "rain" -> { both { x, w -> val a = Band(5200.0, 0.6); val b = Low(420.0); for (t in 0 until n) { val z = w.n(); x[t] = a.next(z) * 0.55 + b.next(z) * 0.5 } }
                repeat(5200) { val at = (q.u() * n).toInt(); val f = 900 + 4200 * q.u(); val g = 0.03 + 0.12 * q.u().pow(3.0); val pan = q.u(); val d = 0.002 + 0.006 * q.u(); for (k in 0 until (d * 5 * RATE).toInt()) { val t = (at + k) % n; val v = sin(2 * PI * f * k / RATE) * exp(-k / (d * RATE)) * g; l[t] += v * sqrt(1 - pan); r[t] += v * sqrt(pan) } } }
            "ocean" -> { val per = 8.0
                both { x, w -> val a = Low(300.0); val b = Band(1600.0, 0.5); val c = Band(5200.0, 0.6); val off = w.u() * 0.5
                    for (t in 0 until n) { val s = ((t.toDouble() / RATE + off) % per) / per; val rise = if (s < 0.45) (s / 0.45).pow(2.2) else exp(-(s - 0.45) * 6.5); val wash = if (s > 0.4) exp(-(s - 0.4) * 4.2) * min(1.0, (s - 0.4) / 0.04) else 0.0; val z = w.n()
                        a.f = 160 + 420 * rise; x[t] = a.next(z) * (0.35 + 1.5 * rise) + b.next(z) * rise * 0.45 + c.next(z) * wash * 0.28 } } }
            "river" -> { both { x, w -> val a = Band(700.0, 0.7); val b = Low(260.0); val c = Band(3000.0, 0.7); val d = Drift(w, 0.5); for (t in 0 until n) { val z = w.n(); val e = 0.75 + 0.25 * d.next(); x[t] = (a.next(z) * 0.5 + b.next(z) * 0.35 + c.next(z) * 0.18) * e } }
                repeat(2600) { val at = (q.u() * n).toInt(); val f0 = 320 + 1100 * q.u(); val d = 0.012 + 0.05 * q.u(); val g = 0.05 + 0.13 * q.u() * q.u(); val pan = q.u(); var ph = 0.0
                    for (k in 0 until (d * 4 * RATE).toInt()) { val t = (at + k) % n; ph += (f0 * (1 + 0.35 * k / (d * RATE * 4))) / RATE; val v = sin(2 * PI * ph) * exp(-k / (d * RATE)) * min(1.0, k / 60.0) * g; l[t] += v * sqrt(1 - pan); r[t] += v * sqrt(pan) } } }
            "city" -> { both { x, w -> val a = Low(110.0); val b = Band(420.0, 0.6); val d = Drift(w, 3.0); for (t in 0 until n) { val z = w.n(); x[t] = a.next(z) * 2.2 + b.next(z) * (0.10 + 0.08 * d.next()) } }
                repeat(9) { i -> val mid = ((i + 0.3 + 0.5 * q.u()) / 9.0) * n; val wd = (1.1 + 1.4 * q.u()) * RATE; val dir = if (q.u() < 0.5) 1 else -1; val g = 0.25 + 0.4 * q.u(); val a = Band(700.0, 0.7); val b = Low(180.0); val w = Rnd(q.s + 77)
                    for (t in max(0, (mid - 3 * wd).toInt()) until min(n, (mid + 3 * wd).toInt())) { val u = (t - mid) / wd; val e = exp(-u * u) * g; a.f = 760 - 160 * u.coerceIn(-1.5, 1.5); val z = w.n(); val v = (a.next(z) * 0.6 + b.next(z) * 1.6) * e; val p = (0.5 + 0.4 * dir * (u / 2).coerceIn(-1.0, 1.0)); l[t] += v * sqrt(1 - p); r[t] += v * sqrt(p) } } }
            "birds" -> { both { x, w -> val a = Band(900.0, 0.4); val b = Low(300.0); val d = Drift(w, 2.5); for (t in 0 until n) { val z = w.n(); x[t] = (a.next(z) * 0.035 + b.next(z) * 0.10) * (0.6 + 0.4 * d.next()) } }
                repeat(6) { bird -> val base = 2400 + 3000 * q.u(); val pan = 0.1 + 0.8 * q.u(); val far = 0.25 + 0.75 * q.u(); val shape = (q.u() * 4).toInt(); var at = q.u() * 3.0
                    while (at < BED_SEC - 1.5) { val notes = 2 + (q.u() * 6).toInt(); var s = at
                        repeat(notes) { j -> val d = 0.05 + 0.09 * q.u(); var ph = 0.0; val f0 = base * (1 + 0.12 * q.n()); val i0 = (s * RATE).toInt()
                            for (k in 0 until (d * RATE).toInt()) { val u = k / (d * RATE); val f = f0 * when (shape) { 0 -> 1 + 0.25 * u; 1 -> 1.25 - 0.3 * u; 2 -> 1 + 0.12 * sin(2 * PI * u * 3); else -> 1 + 0.2 * sin(PI * u) }; ph += f / RATE; val v = (sin(2 * PI * ph) + 0.15 * sin(4 * PI * ph)) * sin(PI * u).pow(1.4) * 0.16 * far; val t = i0 + k; if (t < n) { l[t] += v * sqrt(1 - pan); r[t] += v * sqrt(pan) } }
                            s += d + 0.03 + 0.06 * q.u() + if (j == notes / 2) 0.05 else 0.0 }
                        at = s + 1.0 + 4.5 * q.u() } }
                TrailerSounds.reverb(l, r, 0.22, 1.5) }
            "night" -> { both { x, w -> val b = Low(240.0); for (t in 0 until n) x[t] = b.next(w.n()) * 0.13 }
                repeat(5) { val f = 3900 + 1100 * q.u(); val rate = 13 + 5 * q.u(); val chirp = 0.6 + 0.5 * q.u(); val pan = q.u(); val g = 0.02 + 0.05 * q.u(); val off = q.u()
                    for (t in 0 until n) { val s = t.toDouble() / RATE + off; val on = if ((s / chirp) % 1.0 < 0.55) 1.0 else 0.0; val e = max(0.0, sin(2 * PI * rate * s)).pow(1.5) * on; val v = sin(2 * PI * f * s) * e * g; l[t] += v * sqrt(1 - pan); r[t] += v * sqrt(pan) } }
                TrailerSounds.reverb(l, r, 0.15, 1.2) }
            "fire" -> { both { x, w -> val a = Low(220.0); val b = Band(700.0, 0.6); val d = Drift(w, 0.35); for (t in 0 until n) { val e = 0.5 + 0.5 * d.next(); val z = w.n(); x[t] = a.next(z) * 1.1 * e + b.next(z) * 0.12 * e } }
                repeat(620) { val at = (q.u() * n).toInt(); val g = 0.08 + 0.9 * q.u().pow(5.0); val pan = 0.25 + 0.5 * q.u(); val b = Band(1200 + 4200 * q.u(), 1.2); val d = 0.0012 + 0.006 * q.u() * g; for (k in 0 until (d * 8 * RATE).toInt()) { val t = at + k; if (t < n) { val v = b.next(q.n()) * exp(-k / (d * RATE)) * g * 1.6; l[t] += v * sqrt(1 - pan); r[t] += v * sqrt(pan) } } } }
            else -> both { x, w -> val a = Low(140.0); val b = Band(500.0, 0.5); for (t in 0 until n) { val z = w.n(); x[t] = a.next(z) + b.next(z) * 0.06 } }
        }
        return l to r
    }

    /** Footsteps at [times] (ms) in a file of [lenMs]; [ground]: "hard", "grass", "sand" or "snow". */
    fun steps(ctx: Context, times: List<Long>, lenMs: Long, ground: String): File {
        val key = (times.joinToString(",") + "|$lenMs|$ground").hashCode().toUInt().toString(16)
        val f = File(File(ctx.filesDir, "foley").also { it.mkdirs() }, "steps_$key.wav"); if (f.length() > 1000) return f
        val n = ((lenMs + 400) * RATE / 1000).toInt(); val l = DoubleArray(n); val r = DoubleArray(n); val q = Rnd(4242)
        times.forEachIndexed { i, ms ->
            val foot = if (i % 2 == 0) 0.44 else 0.56; val g = 0.8 + 0.25 * q.u(); val p = 1 + 0.10 * q.n()
            fun hit(at: Double, dur: Double, f0: Double, q0: Double, gain: Double, att: Double = 0.001) { val b = Band(f0 * p, q0); val i0 = (at * RATE).toInt(); for (k in 0 until (dur * 6 * RATE).toInt()) { val t = i0 + k; if (t in 0 until n) { val v = b.next(q.n()) * min(1.0, k / (att * RATE)) * exp(-k / (dur * RATE)) * gain * g; l[t] += v * sqrt(1 - foot) * 1.4; r[t] += v * sqrt(foot) * 1.4 } } }
            fun thud(at: Double, f0: Double, dur: Double, gain: Double) { var ph = 0.0; val i0 = (at * RATE).toInt(); for (k in 0 until (dur * 6 * RATE).toInt()) { val t = i0 + k; if (t in 0 until n) { ph += f0 * p * (1 + 0.6 * exp(-k / (0.008 * RATE))) / RATE; val v = sin(2 * PI * ph) * exp(-k / (dur * RATE)) * min(1.0, k / 40.0) * gain * g; l[t] += v; r[t] += v } } }
            val s = ms / 1000.0; val toe = 0.07 + 0.03 * q.u()
            when (ground) {
                "grass" -> { thud(s, 70.0, 0.03, 0.35); hit(s, 0.035, 1400.0, 0.7, 0.8, 0.008); hit(s + toe, 0.05, 2600.0, 0.6, 0.6, 0.015) }
                "sand" -> { thud(s, 60.0, 0.035, 0.35); hit(s, 0.06, 900.0, 0.5, 0.9, 0.02); hit(s + toe, 0.07, 1800.0, 0.5, 0.5, 0.03) }
                "snow" -> { thud(s, 65.0, 0.03, 0.3); for (k in 0 until 14) hit(s + k * 0.011 + 0.004 * q.u(), 0.004, 1100 + 1500 * q.u(), 1.6, 0.9 * (1 - k / 18.0)) }
                else -> { thud(s, 105.0, 0.022, 0.75); hit(s, 0.007, 2300.0, 0.9, 1.1); hit(s, 0.03, 480.0, 1.4, 0.9); hit(s + toe, 0.012, 1500.0, 0.8, 0.45, 0.003); hit(s + toe + 0.02, 0.05, 3400.0, 0.6, 0.12, 0.02) }
            }
        }
        if (ground == "hard") TrailerSounds.reverb(l, r, 0.10, 0.7)
        TrailerSounds.write(f, l, r); return f
    }

    /** A door closing: the latch, the frame, the room answering. */
    fun door(ctx: Context): File {
        val f = File(File(ctx.filesDir, "foley").also { it.mkdirs() }, "door-v1.wav"); if (f.length() > 1000) return f
        val n = (1.6 * RATE).toInt(); val l = DoubleArray(n); val r = DoubleArray(n); val q = Rnd(77)
        fun hit(at: Double, f0: Double, q0: Double, dur: Double, g: Double) { val b = Band(f0, q0); val i0 = (at * RATE).toInt(); for (k in 0 until (dur * 6 * RATE).toInt()) if (i0 + k < n) { val v = b.next(q.n()) * exp(-k / (dur * RATE)) * g; l[i0 + k] += v; r[i0 + k] += v * 0.92 } }
        hit(0.05, 95.0, 2.5, 0.09, 3.2); hit(0.05, 260.0, 1.6, 0.04, 1.8); hit(0.05, 1400.0, 0.8, 0.008, 1.2); hit(0.085, 2700.0, 4.0, 0.010, 0.8); hit(0.12, 3300.0, 5.0, 0.012, 0.6)
        TrailerSounds.reverb(l, r, 0.25, 0.9); TrailerSounds.write(f, l, r); return f
    }

    internal fun rms(x: DoubleArray) = sqrt(x.sumOf { it * it } / x.size) / max(1e-9, x.maxOf { abs(it) })
}
