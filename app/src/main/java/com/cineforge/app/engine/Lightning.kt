package com.cineforge.app.engine

import kotlin.math.exp
import kotlin.math.floor

/** Lightning strikes: deterministic in time (the picture and the thunder use the same strikes). */
object Lightning {
    private fun hash(k: Int, seed: Int): Float {
        var h = k * 374761393 + seed * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        return ((h xor (h ushr 16)) and 0xFFFFFF) / 16777216f
    }

    fun period(rate: Float) = 10f - 7f * rate.coerceIn(0f, 1f)

    /** Time (s) of strike [k] (each period has one strike at a random moment). */
    fun strikeAt(k: Int, rate: Float, seed: Int): Float {
        val per = period(rate)
        return k * per + (0.15f + 0.7f * hash(k, seed)) * per
    }

    data class Flash(val light: Float, val bolt: Float, val x: Float, val seed: Float, val power: Float)

    fun flash(t: Float, rate: Float, seed: Int): Flash {
        if (rate <= 0.001f) return Flash(0f, 0f, 0.5f, 0f, 0f)
        val per = period(rate)
        val k0 = floor(t / per).toInt()
        var best = Flash(0f, 0f, 0.5f, 0f, 0f)
        for (k in k0 - 1..k0) {
            val dt = t - strikeAt(k, rate, seed)
            if (dt < 0f || dt > 1.2f) continue
            val power = 0.55f + 0.45f * hash(k * 7 + 3, seed)
            fun pulse(x: Float) = if (x < 0f) 0f else exp(-x * 22f)
            // A real strike flickers: a main flash and two or three re-strikes down the same channel.
            val light = (pulse(dt) + 0.75f * pulse(dt - 0.11f) + 0.45f * pulse(dt - 0.27f) + 0.2f * pulse(dt - 0.5f)).coerceAtMost(1.2f) * power
            val bolt = if (dt < 0.35f) light else 0f
            if (light > best.light) best = Flash(light, bolt, 0.15f + 0.7f * hash(k * 13 + 5, seed), hash(k * 31 + 11, seed) * 100f, power)
        }
        return best
    }
}
