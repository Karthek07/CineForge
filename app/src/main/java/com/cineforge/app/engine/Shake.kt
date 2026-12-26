package com.cineforge.app.engine

import kotlin.math.PI
import kotlin.math.sin

/** Procedural camera shake: smooth multi-frequency motion per style; offsets in frame heights, rotation in radians. */
object Shake {
    data class Off(val dx: Float, val dy: Float, val rot: Float, val zoom: Float)

    private fun wave(t: Double, vararg f: Double): Double {
        var v = 0.0; var a = 1.0; var s = 0.0
        for ((i, fq) in f.withIndex()) { v += a * sin(2 * PI * fq * t + i * 1.7 + fq * 3.1); s += a; a *= 0.62 }
        return v / s
    }

    fun at(tSec: Float, type: Int, amt: Float): Off {
        if (amt <= 0.0005f) return Off(0f, 0f, 0f, 1f)
        val t = tSec.toDouble()
        // amplitude x, y (frame heights), rotation (degrees), frequency set
        val (ax, ay, ar) = when (type) {
            1 -> Triple(0.006, 0.01, 0.5)
            2 -> Triple(0.02, 0.022, 1.2)
            3 -> Triple(0.014, 0.01, 0.6)
            4 -> Triple(0.005, 0.007, 0.3)
            else -> Triple(0.006, 0.005, 0.3)
        }
        val x: Double; val y: Double; val r: Double
        when (type) {
            1 -> { val step = sin(2 * PI * 1.8 * t); x = wave(t, 0.9, 0.37, 2.3); y = step * step * 0.8 + wave(t, 0.5, 3.1) * 0.3 - 0.4; r = wave(t + 3, 0.9, 0.31) }
            2 -> { x = wave(t, 11.0, 17.3, 6.1, 23.0); y = wave(t + 5, 13.0, 8.7, 19.1); r = wave(t + 9, 9.0, 15.0) }
            3 -> { x = wave(t, 4.3, 6.9, 1.1, 9.7); y = wave(t + 4, 5.1, 2.3, 7.9); r = wave(t + 7, 3.7, 1.3) }
            4 -> { x = wave(t, 0.45, 7.3, 11.0) ; y = wave(t + 2, 8.1, 0.6, 13.7); r = wave(t + 6, 0.35, 6.0) }
            else -> { x = wave(t, 0.31, 0.83, 1.9, 4.1); y = wave(t + 11, 0.27, 0.71, 2.2, 3.7); r = wave(t + 23, 0.19, 0.6, 1.4) }
        }
        val k = amt.coerceIn(0f, 2f).toDouble()
        val dx = (x * ax * k).toFloat(); val dy = (y * ay * k).toFloat(); val rot = (r * ar * k * PI / 180).toFloat()
        // Push in just enough that no edge ever shows.
        val zoom = (1.0 + (ax + ay) * k * 2.2 + ar * k * 0.012).toFloat()
        return Off(dx, dy, rot, zoom)
    }
}
