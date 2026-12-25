package com.cineforge.app.engine

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.ln
import kotlin.math.min

/**
 * Colourist scopes from a small graded frame (RGBA ints, top-down):
 * 1 = luma waveform, 2 = RGB parade, 3 = vectorscope (Rec.709 Cb/Cr).
 * Density is log-scaled so faint traces still show, like a hardware scope.
 */
object Scopes {
    const val WAVE_W = 256
    const val WAVE_H = 128
    const val VEC = 180

    fun render(mode: Int, px: IntArray, w: Int, h: Int): ImageBitmap? = when (mode) {
        1 -> wave(px, w, h, false)
        2 -> wave(px, w, h, true)
        3 -> vector(px, w, h)
        else -> null
    }

    private fun wave(px: IntArray, w: Int, h: Int, parade: Boolean): ImageBitmap {
        val ow = if (parade) WAVE_W * 3 / 2 else WAVE_W
        val oh = WAVE_H
        val n = if (parade) 3 else 1
        val bins = Array(n) { IntArray(ow * oh) }
        val pw = ow / n
        for (y in 0 until h) for (x in 0 until w) {
            val v = px[y * w + x]
            val r = (v shr 16) and 255; val g = (v shr 8) and 255; val b = v and 255
            if (parade) {
                val cx = x * pw / w
                bins[0][(oh - 1 - r * (oh - 1) / 255) * ow + cx]++
                bins[1][(oh - 1 - g * (oh - 1) / 255) * ow + pw + cx]++
                bins[2][(oh - 1 - b * (oh - 1) / 255) * ow + 2 * pw + cx]++
            } else {
                val l = (0.2126f * r + 0.7152f * g + 0.0722f * b).toInt().coerceIn(0, 255)
                bins[0][(oh - 1 - l * (oh - 1) / 255) * ow + x * ow / w]++
            }
        }
        val ref = ln(1f + h * 0.35f)
        val out = IntArray(ow * oh)
        for (i in out.indices) {
            if (parade) {
                val col = (i % ow) / pw
                val c = bins[col][i]
                if (c == 0) continue
                val k = min(1f, 0.25f + ln(1f + c) / ref)
                val a = (k * 255).toInt()
                val rgb = when (col) { 0 -> 0xFF5A4A; 1 -> 0x5AFF6A; else -> 0x5A8CFF }
                out[i] = (a shl 24) or rgb
            } else {
                val c = bins[0][i]
                if (c == 0) continue
                val k = min(1f, 0.25f + ln(1f + c) / ref)
                out[i] = ((k * 255).toInt() shl 24) or 0xFFFFFF
            }
        }
        return Bitmap.createBitmap(out, ow, oh, Bitmap.Config.ARGB_8888).asImageBitmap()
    }

    private fun vector(px: IntArray, w: Int, h: Int): ImageBitmap {
        val s = VEC
        val bins = IntArray(s * s)
        val c0 = s / 2f
        val scale = s * 0.45f / 0.5f   // Cb/Cr ±0.5 → 90 % of the radius
        for (v in px) {
            val r = ((v shr 16) and 255) / 255f; val g = ((v shr 8) and 255) / 255f; val b = (v and 255) / 255f
            val cb = -0.1146f * r - 0.3854f * g + 0.5f * b
            val cr = 0.5f * r - 0.4542f * g - 0.0458f * b
            val x = (c0 + cb * scale).toInt(); val y = (c0 - cr * scale).toInt()
            if (x in 0 until s && y in 0 until s) bins[y * s + x]++
        }
        val ref = ln(1f + px.size * 0.02f)
        val out = IntArray(s * s)
        for (i in out.indices) {
            val c = bins[i]
            if (c == 0) continue
            val k = min(1f, 0.3f + ln(1f + c) / ref)
            out[i] = ((k * 255).toInt() shl 24) or 0xFFFFFF
        }
        return Bitmap.createBitmap(out, s, s, Bitmap.Config.ARGB_8888).asImageBitmap()
    }

    /** Where a colour lands on the vectorscope (fractions of the square), for the targets. */
    fun vecPos(r: Float, g: Float, b: Float): Pair<Float, Float> {
        val cb = -0.1146f * r - 0.3854f * g + 0.5f * b
        val cr = 0.5f * r - 0.4542f * g - 0.0458f * b
        return (0.5f + cb * 0.9f) to (0.5f - cr * 0.9f)
    }
}
