package com.cineforge.app

/**
 * Like coerceIn, but a range that is turned inside out (a very short clip, a tiny window, a rounding error) gives its lower
 * end instead of closing the app.
 */
fun Long.safeIn(lo: Long, hi: Long): Long = if (hi <= lo) lo else coerceIn(lo, hi)
fun Int.safeIn(lo: Int, hi: Int): Int = if (hi <= lo) lo else coerceIn(lo, hi)
fun Float.safeIn(lo: Float, hi: Float): Float = if (!(hi > lo)) lo else coerceIn(lo, hi)
fun Double.safeIn(lo: Double, hi: Double): Double = if (!(hi > lo)) lo else coerceIn(lo, hi)
