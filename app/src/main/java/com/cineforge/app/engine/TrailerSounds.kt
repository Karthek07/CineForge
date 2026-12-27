package com.cineforge.app.engine

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Trailer sound design, synthesised in the app (no downloads, no licences): braams, booms,
 * risers, impacts, sub drops, reverse swells, a ticking clock and a drone bed. 48 kHz stereo WAV.
 * [peakAtEnd] sounds build up to a moment at their end (place them so they finish on the cut).
 */
object TrailerSounds {
    enum class Kind(val label: String, val file: String, val sec: Double, val peakAtEnd: Boolean, val note: String) {
        BRAAM("Braam", "braam", 4.0, false, "Huge low brass blast for the title or a big reveal."),
        BOOM("Boom", "boom", 3.5, false, "Deep cinematic hit with a long tail, for cuts to black."),
        IMPACT("Impact", "impact", 3.0, false, "Punchy metallic hit, for fast cuts and card slams."),
        SUBDROP("Sub drop", "subdrop", 3.0, false, "Pitch-falling sub bass that shakes the room."),
        RISER("Riser", "riser", 6.0, true, "Tension build that ends on the playhead."),
        SWELL("Reverse swell", "swell", 3.0, true, "Sucks in to the cut at the playhead."),
        WHOOSH("Whoosh", "whoosh", 1.6, false, "Air past the lens for a fast move or cut."),
        TICK("Ticking clock", "tick", 12.0, false, "Countdown pulse under a montage."),
        DRONE("Drone bed", "drone", 40.0, false, "Dark atmosphere to sit under the whole trailer."),
        THUNDER("Thunder", "thunder", 7.0, false, "A close crack and a long rolling rumble, for lightning."),
        EXPLOSION("Explosion", "explosion", 6.0, false, "A big blast: the crack, the boom and debris raining down."),
        GUNSHOT("Gunshot", "gunshot", 2.0, false, "A sharp gunshot with its echo."),
    }

    internal const val RATE = 48_000

    fun file(ctx: Context, k: Kind): File {
        val f = File(File(ctx.filesDir, "trailer").also { it.mkdirs() }, "${k.file}-v2.wav")
        if (f.exists() && f.length() > 1000) return f
        val n = (k.sec * RATE).toInt()
        val l = DoubleArray(n); val r = DoubleArray(n)
        when (k) {
            Kind.BRAAM -> braam(l, r)
            Kind.BOOM -> boom(l, r)
            Kind.IMPACT -> impact(l, r)
            Kind.SUBDROP -> subdrop(l, r)
            Kind.RISER -> riser(l, r)
            Kind.SWELL -> swell(l, r)
            Kind.WHOOSH -> whoosh(l, r)
            Kind.TICK -> tick(l, r)
            Kind.DRONE -> drone(l, r)
            Kind.THUNDER -> thunder(l, r)
            Kind.EXPLOSION -> explosion(l, r)
            Kind.GUNSHOT -> gunshot(l, r)
        }
        write(f, l, r)
        return f
    }

    // ---------------------------------------------------------------- building blocks
    private var seed = 0x2545F4914F6CDD1DL
    private fun noise(): Double { seed = seed * 6364136223846793005L + 1442695040888963407L; return ((seed ushr 11).toDouble() / (1L shl 53)) * 2 - 1 }
    private fun saw(ph: Double) = 2.0 * (ph - Math.floor(ph + 0.5))

    /** Simple stereo reverb (Schroeder: 4 combs + 2 allpasses per side), wet mix [mix]. */
    internal fun reverb(l: DoubleArray, r: DoubleArray, mix: Double, size: Double = 1.0) {
        fun side(x: DoubleArray, spread: Int): DoubleArray {
            val combs = intArrayOf(1557, 1617, 1491, 1422).map { ((it + spread) * size * RATE / 44100.0).toInt() }
            val out = DoubleArray(x.size)
            for (d in combs) {
                val buf = DoubleArray(d); var i = 0; var lp = 0.0
                for (t in x.indices) { val y = buf[i]; lp = y * 0.75 + lp * 0.25; buf[i] = x[t] + lp * 0.84; out[t] += y * 0.25; i = (i + 1) % d }
            }
            for (d0 in intArrayOf(556, 441)) {
                val d = (d0 * RATE / 44100.0).toInt(); val buf = DoubleArray(d); var i = 0
                for (t in out.indices) { val b = buf[i]; val y = -out[t] + b; buf[i] = out[t] + b * 0.5; out[t] = y; i = (i + 1) % d }
            }
            return out
        }
        val wl = side(l, 0); val wr = side(r, 23)
        for (t in l.indices) { l[t] = l[t] * (1 - mix) + wl[t] * mix; r[t] = r[t] * (1 - mix) + wr[t] * mix }
    }

    private fun lowpass(x: DoubleArray, hz: (Int) -> Double) {
        var y = 0.0
        for (t in x.indices) { val a = 1 - exp(-2 * PI * hz(t) / RATE); y += a * (x[t] - y); x[t] = y }
    }

    // ---------------------------------------------------------------- sounds
    private fun braam(l: DoubleArray, r: DoubleArray) {
        val freqs = doubleArrayOf(49.0, 49.35, 48.7, 98.1, 146.9, 73.5)
        val ph = DoubleArray(freqs.size)
        val x = DoubleArray(l.size)
        for (t in x.indices) {
            val s = t.toDouble() / RATE
            var v = 0.0
            for (i in freqs.indices) { ph[i] += freqs[i] / RATE; v += saw(ph[i]) * (if (i < 3) 0.5 else 0.3) }
            val env = min(1.0, s / 0.035) * exp(-s / 1.4)
            x[t] = tanh(v * 1.8) * env + sin(2 * PI * 41.0 * s) * 0.5 * exp(-s / 1.8)
        }
        lowpass(x) { t -> val s = t.toDouble() / RATE; 180.0 + 1400.0 * exp(-s / 0.5) * min(1.0, s / 0.08) }
        for (t in x.indices) { l[t] = x[t]; r[t] = x[t] }
        reverb(l, r, 0.28, 1.3)
    }

    /** Explosion: a broadband crack, a huge low boom with pitch falling, and gravel / debris rattling down. */
    private fun explosion(l: DoubleArray, r: DoubleArray) {
        val n = l.size
        val crack = DoubleArray(n); val boom = DoubleArray(n); val deb = DoubleArray(n)
        var ph = 0.0
        for (t in 0 until n) {
            val s = t.toDouble() / RATE
            crack[t] = noise() * (if (s < 0.005) s / 0.005 else exp(-(s - 0.005) / 0.09))
            val f = 30.0 + 55.0 * exp(-s / 0.35)
            ph += f / RATE
            boom[t] = (sin(2 * PI * ph) * 0.8 + noise() * 0.6) * min(1.0, s / 0.01) * exp(-s / 1.1)
            // Debris: sparse random ticks thinning out.
            deb[t] = if (s > 0.3 && Math.random() < 0.004 * exp(-(s - 0.3) / 1.5)) noise() * 0.8 else 0.0
        }
        lowpass(boom) { t -> 90.0 + 600.0 * exp(-t.toDouble() / RATE / 0.15) }; lowpass(boom) { 220.0 }
        lowpass(crack) { 7000.0 }
        lowpass(deb) { 3000.0 }
        for (t in 0 until n) { val v = crack[t] * 0.6 + boom[t] * 2.2 + deb[t] * 0.5; l[t] = tanh(v * 1.4); r[t] = tanh((v + deb[(t + 37) % n] * 0.2) * 1.4) }
        reverb(l, r, 0.3, 1.5)
    }

    /** Gunshot: a very fast crack with a body thump, then the space answering. */
    private fun gunshot(l: DoubleArray, r: DoubleArray) {
        val n = l.size
        val x = DoubleArray(n)
        for (t in 0 until n) {
            val s = t.toDouble() / RATE
            x[t] = noise() * exp(-s / 0.018) + sin(2 * PI * 120.0 * s) * exp(-s / 0.05) * 0.8
        }
        lowpass(x) { 9000.0 }
        for (t in 0 until n) { l[t] = tanh(x[t] * 2.5); r[t] = l[t] }
        reverb(l, r, 0.35, 1.2)
    }

    /** Thunder: a bright tearing crack, then a low rumble that rolls (slow random swells) and fades. */
    private fun thunder(l: DoubleArray, r: DoubleArray) {
        val n = l.size
        val crack = DoubleArray(n); val rum = DoubleArray(n); val rum2 = DoubleArray(n)
        // Slow random envelope for the roll: a few swells at random moments.
        val swells = DoubleArray(9) { 0.3 + it * 0.62 + noise() * 0.2 }
        for (t in 0 until n) {
            val s = t.toDouble() / RATE
            val ce = if (s < 0.02) s / 0.02 else exp(-(s - 0.02) / 0.18)
            crack[t] = noise() * ce * (0.7 + 0.3 * noise())
            var roll = 0.0
            for ((i, c) in swells.withIndex()) { val d = (s - c) / (0.35 + 0.05 * i); roll += exp(-d * d) * (1.0 - i * 0.08) }
            val env = min(1.0, s / 0.12) * exp(-s / 2.6) * (0.35 + roll)
            rum[t] = noise() * env
            rum2[t] = noise() * env
        }
        lowpass(crack) { 5000.0 }
        lowpass(rum) { 140.0 }; lowpass(rum) { 160.0 }
        lowpass(rum2) { 150.0 }; lowpass(rum2) { 170.0 }
        for (t in 0 until n) { l[t] = crack[t] * 0.35 + rum[t] * 9.0; r[t] = crack[t] * 0.3 + rum2[t] * 9.0 }
        reverb(l, r, 0.35, 1.6)
    }

    private fun boom(l: DoubleArray, r: DoubleArray) {
        for (t in l.indices) {
            val s = t.toDouble() / RATE
            val f = 32.0 + 60.0 * exp(-s / 0.12)
            val ph = 2 * PI * (32.0 * s + 60.0 * 0.12 * (1 - exp(-s / 0.12)))
            val v = sin(ph) * exp(-s / 1.1) + noise() * exp(-s / 0.025) * 0.6
            l[t] = v; r[t] = v
            if (f < 0) break
        }
        lowpass(l) { 2200.0 }; lowpass(r) { 2200.0 }
        reverb(l, r, 0.35, 1.6)
    }

    private fun impact(l: DoubleArray, r: DoubleArray) {
        val parts = doubleArrayOf(220.0, 563.0, 891.0, 1347.0)
        for (t in l.indices) {
            val s = t.toDouble() / RATE
            var v = sin(2 * PI * 55.0 * s) * exp(-s / 0.5) * 0.9 + noise() * exp(-s / 0.015) * 0.8
            for ((i, p) in parts.withIndex()) v += sin(2 * PI * p * s) * exp(-s / (0.6 - i * 0.1)) * 0.12
            val y = tanh(v * 1.5)
            l[t] = y; r[t] = y
        }
        reverb(l, r, 0.3, 1.2)
    }

    private fun subdrop(l: DoubleArray, r: DoubleArray) {
        var ph = 0.0
        for (t in l.indices) {
            val s = t.toDouble() / RATE
            val f = 25.0 + 55.0 * exp(-s / 0.6)
            ph += f / RATE
            val v = sin(2 * PI * ph) * min(1.0, s / 0.01) * exp(-s / 1.4)
            l[t] = tanh(v * 1.4); r[t] = l[t]
        }
    }

    private fun riser(l: DoubleArray, r: DoubleArray) {
        val n = l.size
        var ph1 = 0.0; var ph2 = 0.0
        var lp = 0.0; var bp = 0.0
        for (t in 0 until n) {
            val u = t.toDouble() / n
            val f = 110.0 * 2.0.pow(u * 3.0)
            ph1 += f / RATE; ph2 += f * 1.007 / RATE
            val fc = 2 * sin(PI * min(0.45, (300.0 + 6000.0 * u * u) / RATE))
            val nz = noise(); lp += fc * bp; val hp = nz - lp - 0.4 * bp; bp += fc * hp
            val amp = u.pow(2.2)
            l[t] = (saw(ph1) * 0.35 + bp * 0.9) * amp
            r[t] = (saw(ph2) * 0.35 + bp * 0.9) * amp
        }
        reverb(l, r, 0.25, 1.0)
        // Hard stop at the end (the moment), with a 5 ms declick.
        for (t in n - 240 until n) { val k = (n - t) / 240.0; l[t] *= k; r[t] *= k }
    }

    private fun swell(l: DoubleArray, r: DoubleArray) {
        // A hit with a long reverb, played backwards: it inhales into the cut.
        val n = l.size
        for (t in 0 until min(n, RATE / 5)) { val s = t.toDouble() / RATE; val v = noise() * exp(-s / 0.03) + sin(2 * PI * 80.0 * s) * exp(-s / 0.1); l[t] = v; r[t] = v }
        reverb(l, r, 0.85, 2.2)
        l.reverse(); r.reverse()
        for (t in n - 240 until n) { val k = (n - t) / 240.0; l[t] *= k; r[t] *= k }
    }

    private fun whoosh(l: DoubleArray, r: DoubleArray) {
        val n = l.size
        var lp = 0.0; var bp = 0.0
        for (t in 0 until n) {
            val u = t.toDouble() / n
            val shape = sin(PI * u).pow(2.0)
            val fc = 2 * sin(PI * (300.0 + 2500.0 * shape) / RATE)
            lp += fc * bp; val hp = noise() - lp - 0.5 * bp; bp += fc * hp
            val pan = u
            l[t] = bp * shape * (1.1 - pan * 0.6); r[t] = bp * shape * (0.5 + pan * 0.6)
        }
    }

    private fun tick(l: DoubleArray, r: DoubleArray) {
        val period = RATE / 2           // 120 BPM
        var k = 0
        while (k * period < l.size) {
            val start = k * period
            val f = if (k % 2 == 0) 2200.0 else 1700.0
            for (i in 0 until min(RATE / 25, l.size - start)) {
                val s = i.toDouble() / RATE
                val v = (sin(2 * PI * f * s) * 0.6 + noise() * 0.4) * exp(-s / 0.006) * 0.8 + sin(2 * PI * 60.0 * s) * exp(-s / 0.05) * 0.5
                l[start + i] += v; r[start + i] += v
            }
            k++
        }
        reverb(l, r, 0.2, 0.8)
    }

    private fun drone(l: DoubleArray, r: DoubleArray) {
        val n = l.size
        val f = doubleArrayOf(55.0, 55.3, 82.4, 110.2, 164.6)
        val ph = DoubleArray(f.size)
        val x = DoubleArray(n); val y = DoubleArray(n)
        for (t in 0 until n) {
            val s = t.toDouble() / RATE
            var a = 0.0; var b = 0.0
            for (i in f.indices) { ph[i] += f[i] / RATE; val v = saw(ph[i]) * (0.4 - i * 0.05); if (i % 2 == 0) a += v else b += v; a += v * 0.3; b += v * 0.3 }
            val nz = noise() * 0.08
            val fade = min(1.0, s / 3.0) * min(1.0, (n - t).toDouble() / (3.0 * RATE))
            x[t] = (a + nz) * fade; y[t] = (b + nz) * fade
        }
        // Two passes = 12 dB/octave: dark and warm, no buzz.
        repeat(2) {
            lowpass(x) { t -> 240.0 + 160.0 * sin(2 * PI * t / RATE / 9.0) }
            lowpass(y) { t -> 240.0 + 160.0 * sin(2 * PI * t / RATE / 11.0 + 1.0) }
        }
        for (t in 0 until n) { l[t] = x[t] * 1.6; r[t] = y[t] * 1.6 }
        reverb(l, r, 0.3, 1.4)
    }

    // ---------------------------------------------------------------- output
    internal fun write(f: File, l: DoubleArray, r: DoubleArray) {
        var peak = 1e-9
        for (t in l.indices) peak = max(peak, max(kotlin.math.abs(l[t]), kotlin.math.abs(r[t])))
        val g = 0.89 / peak   // -1 dBFS
        val n = l.size
        val data = ByteArray(n * 4)
        for (t in 0 until n) {
            val a = (l[t] * g * 32767).toInt().coerceIn(-32768, 32767); val b = (r[t] * g * 32767).toInt().coerceIn(-32768, 32767)
            data[t * 4] = a.toByte(); data[t * 4 + 1] = (a shr 8).toByte(); data[t * 4 + 2] = b.toByte(); data[t * 4 + 3] = (b shr 8).toByte()
        }
        val tmp = File(f.path + ".tmp")
        RandomAccessFile(tmp, "rw").use { o ->
            o.setLength(0)
            fun i32(v: Int) { o.write(v and 255); o.write((v shr 8) and 255); o.write((v shr 16) and 255); o.write((v shr 24) and 255) }
            fun i16(v: Int) { o.write(v and 255); o.write((v shr 8) and 255) }
            o.writeBytes("RIFF"); i32(36 + data.size); o.writeBytes("WAVE"); o.writeBytes("fmt "); i32(16); i16(1); i16(2); i32(RATE); i32(RATE * 4); i16(4); i16(16)
            o.writeBytes("data"); i32(data.size); o.write(data)
        }
        tmp.renameTo(f)
    }
}
