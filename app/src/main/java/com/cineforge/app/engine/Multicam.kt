package com.cineforge.app.engine

import android.content.Context
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Multicam sync by sound: every camera hears the same claps, voices and noises. Each recording is
 * turned into an onset envelope (rises in loudness, 200 per second) and cross-correlated (FFT) with
 * the reference; the peak lag is the offset. 5 ms resolution, works across phones, DJI and cinema cameras.
 */
object Multicam {
    private const val ENV_RATE = 200

    class Result(val offsetMs: Long, val confidence: Float)

    fun envelope(ctx: Context, uri: String, maxSec: Int = 900): FloatArray? {
        val (x, rate) = SoundDesign.decodeMono(ctx, uri, maxSec) ?: return null
        val hop = rate / ENV_RATE
        val n = x.size / hop
        if (n < ENV_RATE * 2) return null
        val e = FloatArray(n)
        for (i in 0 until n) {
            var s = 0.0
            // First difference = a gentle high-pass, so rumble and hum don't dominate.
            for (j in 1 until hop) { val d = x[i * hop + j] - x[i * hop + j - 1]; s += d * d }
            e[i] = ln(1e-7 + s / hop).toFloat()
        }
        val on = FloatArray(n)
        for (i in 1 until n) on[i] = max(0f, e[i] - e[i - 1])
        var mean = 0.0; for (v in on) mean += v; mean /= n
        var sd = 0.0; for (v in on) sd += (v - mean) * (v - mean); sd = sqrt(sd / n).coerceAtLeast(1e-6)
        for (i in on.indices) on[i] = ((on[i] - mean) / sd).toFloat()
        return on
    }

    /** Where [b] starts relative to [a] (ms; positive = b started later). */
    fun offset(a: FloatArray, b: FloatArray): Result {
        var n = 1
        while (n < a.size + b.size) n = n shl 1
        val ar = DoubleArray(n); val ai = DoubleArray(n)
        val br = DoubleArray(n); val bi = DoubleArray(n)
        for (i in a.indices) ar[i] = a[i].toDouble()
        for (i in b.indices) br[i] = b[i].toDouble()
        fft(ar, ai, false); fft(br, bi, false)
        // corr = IFFT(A · conj(B)); index k = lag of a relative to b.
        for (i in 0 until n) {
            val r = ar[i] * br[i] + ai[i] * bi[i]
            val im = ai[i] * br[i] - ar[i] * bi[i]
            ar[i] = r; ai[i] = im
        }
        fft(ar, ai, true)
        var best = 0; var bv = Double.NEGATIVE_INFINITY
        for (k in 0 until n) if (ar[k] > bv) { bv = ar[k]; best = k }
        // Second-best peak at least 1 s away → confidence.
        var second = Double.NEGATIVE_INFINITY
        for (k in 0 until n) {
            val d = minOf(kotlin.math.abs(k - best), n - kotlin.math.abs(k - best))
            if (d > ENV_RATE && ar[k] > second) second = ar[k]
        }
        val lag = if (best > n / 2) best - n else best   // a[t] ≈ b[t - lag]  → b started lag samples later
        val conf = if (second <= 0) 1f else ((bv / second - 1.0) / 1.0).coerceIn(0.0, 1.0).toFloat()
        return Result(lag * 1000L / ENV_RATE, conf)
    }

    /** In-place radix-2 FFT. */
    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = 2 * PI / len * (if (inverse) 1 else -1)
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) for (i in 0 until n) { re[i] /= n; im[i] /= n }
    }
}
