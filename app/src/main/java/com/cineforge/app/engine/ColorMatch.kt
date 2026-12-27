package com.cineforge.app.engine

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.cineforge.app.model.VideoClip
import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Colour match: makes clips look like one camera. Each clip's colour statistics (mean and spread
 * of OKLab lightness and the two colour axes, from a few frames) are mapped onto the reference
 * clip's — a statistics transfer, applied per pixel in the grade shader.
 */
object ColorMatch {
    /** Mean L,a,b and spread L,a,b of [c] (5 frames across its trimmed range). Off the main thread. */
    fun stats(ctx: Context, c: VideoClip): FloatArray? {
        val acc = DoubleArray(6); var n = 0L
        val sum = DoubleArray(3); val sq = DoubleArray(3)
        if (c.isImage) return null
        val r = com.cineforge.app.engine.SafeRetriever()
        try {
            r.setDataSource(ctx, Uri.parse(c.uri))
            for (k in 0 until 5) {
                val t = c.startMs + (c.endMs - c.startMs) * (k + 0.5) / 5
                val b = runCatching { r.getScaledFrameAtTime((t * 1000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST, 192, 108) }.getOrNull() ?: continue
                val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height); b.recycle()
                for (v in px) {
                    val o = ok(lin((v shr 16) and 255), lin((v shr 8) and 255), lin(v and 255))
                    for (i in 0..2) { sum[i] += o[i]; sq[i] += o[i] * o[i] }
                    n++
                }
            }
        } catch (e: Exception) {
            com.cineforge.app.CrashLog.log("match", e); return null
        } finally { runCatching { r.release() } }
        if (n == 0L) return null
        for (i in 0..2) { val m = sum[i] / n; acc[i] = m; acc[i + 3] = sqrt((sq[i] / n - m * m).coerceAtLeast(1e-6)) }
        return FloatArray(6) { acc[it].toFloat() }
    }

    /** Mean / spread (OKLab) of ARGB pixels. */
    fun statsOf(px: IntArray): FloatArray {
        val sum = DoubleArray(3); val sq = DoubleArray(3)
        for (v in px) {
            val o = ok(lin((v shr 16) and 255), lin((v shr 8) and 255), lin(v and 255))
            for (i in 0..2) { sum[i] += o[i]; sq[i] += o[i] * o[i] }
        }
        val n = px.size.coerceAtLeast(1)
        return FloatArray(6) { i -> if (i < 3) (sum[i] / n).toFloat() else { val m = sum[i - 3] / n; sqrt((sq[i - 3] / n - m * m).coerceAtLeast(1e-6)).toFloat() } }
    }

    /** Like [transfer] with wider limits: a film look may change contrast and colour a lot. */
    fun lookTransfer(src: FloatArray, ref: FloatArray): List<Float> {
        val mul = FloatArray(3) { i ->
            val k = ref[i + 3] / src[i + 3].coerceAtLeast(1e-4f)
            if (i == 0) k.coerceIn(0.6f, 1.6f) else k.coerceIn(0.3f, 2.2f)
        }
        val add = FloatArray(3) { i -> ref[i] - src[i] * mul[i] }
        return listOf(mul[0], mul[1], mul[2], add[0], add[1], add[2])
    }

    /** mul (3) + add (3) that map [src] statistics onto [ref]. */
    fun transfer(src: FloatArray, ref: FloatArray): List<Float> {
        val mul = FloatArray(3) { i ->
            val k = ref[i + 3] / src[i + 3].coerceAtLeast(1e-4f)
            if (i == 0) k.coerceIn(0.7f, 1.4f) else k.coerceIn(0.5f, 1.8f)
        }
        val add = FloatArray(3) { i -> ref[i] - src[i] * mul[i] }
        return listOf(mul[0], mul[1], mul[2], add[0], add[1], add[2])
    }

    private fun lin(v: Int): Double { val c = v / 255.0; return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4) }

    private fun ok(r: Double, g: Double, b: Double): DoubleArray {
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return doubleArrayOf(
            0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
        )
    }
}
