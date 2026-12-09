package com.cineforge.app.engine

import android.graphics.Bitmap
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ScopeMode(val label: String) {
    OFF("Off"), WAVEFORM("Waveform"), PARADE("RGB Parade"), HISTOGRAM("Histogram"), VECTORSCOPE("Vectorscope");

    fun next(): ScopeMode = entries[(ordinal + 1) % entries.size]
}

/**
 * Broadcast-style scopes computed on the CPU from a small readback of the graded preview frame.
 * Values are Rec.709 code values (what you see), 0 = black, 1 = white. Output is ARGB with alpha, so
 * it can float over the picture.
 */
object Scopes {
    const val W = 256
    const val H = 128
    const val VS = 176

    fun render(src: Bitmap, mode: ScopeMode): Bitmap? {
        val sw = src.width
        val sh = src.height
        if (sw < 2 || sh < 2) return null
        val px = IntArray(sw * sh)
        src.getPixels(px, 0, sw, 0, 0, sw, sh)
        return when (mode) {
            ScopeMode.OFF -> null
            ScopeMode.WAVEFORM -> waveform(px, sw, sh, parade = false)
            ScopeMode.PARADE -> waveform(px, sw, sh, parade = true)
            ScopeMode.HISTOGRAM -> histogram(px)
            ScopeMode.VECTORSCOPE -> vectorscope(px)
        }
    }

    private fun waveform(px: IntArray, sw: Int, sh: Int, parade: Boolean): Bitmap {
        val acc = Array(3) { FloatArray(W * H) }
        val cols = if (parade) W / 3 else W
        for (y in 0 until sh) {
            for (x in 0 until sw) {
                val c = px[y * sw + x]
                val r = (c shr 16 and 255) / 255f
                val g = (c shr 8 and 255) / 255f
                val b = (c and 255) / 255f
                val col = x * cols / sw
                if (parade) {
                    plot(acc[0], col, r)
                    plot(acc[1], col + cols, g)
                    plot(acc[2], col + cols * 2, b)
                } else {
                    plot(acc[0], col, 0.2126f * r + 0.7152f * g + 0.0722f * b)
                }
            }
        }
        // Exposure so the trace looks the same whatever the readback size.
        val k = 9f * W * H / (sw * sh).toFloat() / (if (parade) 1f else 3f)
        val out = IntArray(W * H)
        for (i in 0 until W * H) {
            if (parade) {
                val col = (i % W) / cols
                val v = 1f - exp(-acc[min(col, 2)][i] * k)
                val tint = when (col) { 0 -> 0xFF5050; 1 -> 0x50FF70; else -> 0x5090FF }
                out[i] = argb(v, tint)
            } else {
                out[i] = argb(1f - exp(-acc[0][i] * k), 0xF2F2F2)
            }
        }
        return Bitmap.createBitmap(out, W, H, Bitmap.Config.ARGB_8888)
    }

    private fun plot(a: FloatArray, col: Int, v: Float) {
        if (col < 0 || col >= W) return
        val row = ((1f - v.coerceIn(0f, 1f)) * (H - 1)).roundToInt()
        a[row * W + col] += 1f
    }

    private fun histogram(px: IntArray): Bitmap {
        val bins = Array(4) { FloatArray(W) }
        for (c in px) {
            val r = c shr 16 and 255
            val g = c shr 8 and 255
            val b = c and 255
            bins[0][r] += 1f; bins[1][g] += 1f; bins[2][b] += 1f
            bins[3][((0.2126f * r + 0.7152f * g + 0.0722f * b)).roundToInt().coerceIn(0, 255)] += 1f
        }
        // Normalise on the 98th-percentile bin so a clipped spike doesn't flatten everything else.
        val all = (0 until 3).flatMap { ch -> (2 until W - 2).map { bins[ch][it] } }.sorted()
        val ref = max(all[(all.size * 0.98).toInt().coerceAtMost(all.lastIndex)], 1f)
        val out = IntArray(W * H)
        for (x in 0 until W) {
            val hr = (bins[0][x] / ref).coerceAtMost(1f) * (H - 1)
            val hg = (bins[1][x] / ref).coerceAtMost(1f) * (H - 1)
            val hb = (bins[2][x] / ref).coerceAtMost(1f) * (H - 1)
            val hl = (bins[3][x] / ref).coerceAtMost(1f) * (H - 1)
            for (y in 0 until H) {
                val level = (H - 1 - y).toFloat()
                var rr = 0; var gg = 0; var bb = 0
                if (level < hr) rr = 200
                if (level < hg) gg = 200
                if (level < hb) bb = 200
                val lum = level < hl
                val a = if (rr + gg + bb > 0) 0.85f else if (lum) 0.35f else 0f
                if (lum && rr + gg + bb == 0) { rr = 220; gg = 220; bb = 220 }
                out[y * W + x] = ((a * 255).toInt() shl 24) or (min(rr + 40, 255) shl 16) or (min(gg + 40, 255) shl 8) or min(bb + 40, 255)
            }
        }
        return Bitmap.createBitmap(out, W, H, Bitmap.Config.ARGB_8888)
    }

    /** Rec.709 Cb/Cr plot. Up = red-ish (Cr+), right = blue (Cb+), standard orientation. */
    private fun vectorscope(px: IntArray): Bitmap {
        val acc = FloatArray(VS * VS)
        val col = IntArray(VS * VS)
        val half = VS / 2f
        for (c in px) {
            val r = (c shr 16 and 255) / 255f
            val g = (c shr 8 and 255) / 255f
            val b = (c and 255) / 255f
            val y = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val cb = (b - y) / 1.8556f
            val cr = (r - y) / 1.5748f
            val x = (half + cb * 2f * (half - 2)).roundToInt()
            val yy = (half - cr * 2f * (half - 2)).roundToInt()
            if (x in 0 until VS && yy in 0 until VS) {
                val i = yy * VS + x
                acc[i] += 1f
                col[i] = c
            }
        }
        val k = 22f * VS * VS / px.size.toFloat()
        val out = IntArray(VS * VS)
        for (i in out.indices) {
            val v = 1f - exp(-acc[i] * k)
            if (v <= 0.001f) continue
            // Trace takes a lightened version of the pixel's own colour.
            val c = col[i]
            val r = ((c shr 16 and 255) + 255) / 2
            val g = ((c shr 8 and 255) + 255) / 2
            val b = ((c and 255) + 255) / 2
            out[i] = ((v * 255).toInt() shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(out, VS, VS, Bitmap.Config.ARGB_8888)
    }

    private fun argb(v: Float, rgb: Int): Int {
        val a = (v.coerceIn(0f, 1f) * 255).toInt()
        return (a shl 24) or rgb
    }

    /** Vectorscope target positions (x, y in 0..1 of the scope) for 75% R, Mg, B, Cy, G, Yl. */
    val targets: List<Pair<String, Pair<Float, Float>>> by lazy {
        listOf(
            "R" to floatArrayOf(0.75f, 0f, 0f), "Mg" to floatArrayOf(0.75f, 0f, 0.75f), "B" to floatArrayOf(0f, 0f, 0.75f),
            "Cy" to floatArrayOf(0f, 0.75f, 0.75f), "G" to floatArrayOf(0f, 0.75f, 0f), "Yl" to floatArrayOf(0.75f, 0.75f, 0f),
        ).map { (n, c) ->
            val y = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
            val cb = (c[2] - y) / 1.8556f
            val cr = (c[0] - y) / 1.5748f
            n to ((0.5f + cb * 2f * 0.49f) to (0.5f - cr * 2f * 0.49f))
        }
    }
}
