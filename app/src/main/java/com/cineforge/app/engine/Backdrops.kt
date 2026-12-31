package com.cineforge.app.engine

import com.cineforge.app.safeIn
import android.content.Context
import android.graphics.Bitmap
import java.io.File
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** Studio backdrops drawn by the app: lit walls with a floor, with fine grain so nothing bands. */
object Backdrops {
    val NAMES = listOf("Dark studio", "White studio", "Warm wall", "Blue night")
    // wall lit, wall dark, floor (0..1 rgb)
    private val COL = listOf(
        Triple(floatArrayOf(0.30f, 0.31f, 0.33f), floatArrayOf(0.035f, 0.037f, 0.042f), 0.55f), Triple(floatArrayOf(0.97f, 0.97f, 0.96f), floatArrayOf(0.70f, 0.71f, 0.73f), 0.93f),
        Triple(floatArrayOf(0.86f, 0.62f, 0.40f), floatArrayOf(0.24f, 0.13f, 0.08f), 0.7f), Triple(floatArrayOf(0.20f, 0.36f, 0.62f), floatArrayOf(0.015f, 0.03f, 0.08f), 0.5f))

    fun make(ctx: Context, kind: Int, aspect: Float): File {
        val f = File(File(ctx.filesDir, "backdrops").apply { mkdirs() }, "b_${kind}_${(aspect * 100).roundToInt()}.png")
        if (f.length() > 1000) return f
        val (hi, lo, fl) = COL[kind.safeIn(0, COL.lastIndex)]
        val w = if (aspect >= 1f) 2560 else (2560 * aspect).roundToInt(); val h = if (aspect >= 1f) (2560 / aspect).roundToInt() else 2560
        val rnd = java.util.Random(7); val row = IntArray(w); val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) {
            val v = y.toFloat() / h
            for (x in 0 until w) {
                val u = (x.toFloat() / w - 0.42f) * max(1f, aspect); val vv = (v - 0.36f) * max(1f, 1f / aspect)
                val d = hypot(u, vv * 1.1f); var k = exp(-d * d * 3.2f)
                val floor = ((v - 0.80f) / 0.05f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
                k *= 1f - floor * (1f - fl * exp(-u * u * 1.5f))
                val g = (rnd.nextGaussian() * 0.0045).toFloat()
                fun c(i: Int) = ((lo[i] + (hi[i] - lo[i]) * k + g).coerceIn(0f, 1f) * 255f + rnd.nextFloat()).toInt().coerceAtMost(255)
                row[x] = (0xFF shl 24) or (c(0) shl 16) or (c(1) shl 8) or c(2)
            }
            b.setPixels(row, 0, w, 0, y, w, 1)
        }
        val t = File(f.path + ".tmp"); val ok = t.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; b.recycle()
        if (!ok || !t.renameTo(f)) { t.delete(); error("The phone's storage is full.") }
        return f
    }
}
