package com.cineforge.app.engine

import com.cineforge.app.safeIn
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Gainmap
import androidx.annotation.RequiresApi
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * AI HDR for photos: builds an Ultra HDR gain map for an edited (SDR) photo, so the sun, lights, bright
 * sky and reflections really glow on an HDR screen (S25) while the photo looks the same everywhere else.
 * Highlights and point lights get the most extra light, the sky (AI sky mask) a moderate lift, and faces
 * (ML Kit) are protected so skin never glows.
 */
object UltraHdr {
    /** Extra headroom at full strength: 2.3 stops (≈5× brighter whites on an HDR display). */
    private const val MAX_STOPS = 2.3f

    private fun smooth(e0: Float, e1: Float, x: Float): Float { val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f); return t * t * (3 - 2 * t) }

    @RequiresApi(34)
    fun make(ctx: Context, sdr: Bitmap, strength: Float = 1f): Gainmap {
        val stopsMax = MAX_STOPS * strength.coerceIn(0.2f, 1.5f)
        val ratio = 2f.pow(stopsMax)
        val sc = min(1f, 2048f / max(sdr.width, sdr.height))
        val gw = (sdr.width * sc / 2f).toInt().coerceAtLeast(16); val gh = (sdr.height * sc / 2f).toInt().coerceAtLeast(16)
        val small = Bitmap.createScaledBitmap(if (sdr.config == Bitmap.Config.ARGB_8888) sdr else sdr.copy(Bitmap.Config.ARGB_8888, false), gw, gh, true)
        val px = IntArray(gw * gh); small.getPixels(px, 0, gw, 0, 0, gw, gh)
        val sky = runCatching { AiMasks.skyLikelihood(small) }.getOrNull()
        val faces = runCatching { AiVision.faces(small) }.getOrDefault(emptyList())
        if (small !== sdr) small.recycle()
        val st = FloatArray(gw * gh)
        for (y in 0 until gh) for (x in 0 until gw) {
            val v = px[y * gw + x]
            val r = ((v shr 16) and 255) / 255f; val g = ((v shr 8) and 255) / 255f; val b = (v and 255) / 255f
            val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val mx = max(r, max(g, b))
            val hl = smooth(0.55f, 1f, l).pow(1.5f)
            val spec = smooth(0.86f, 1f, mx)
            var s = 0.75f * hl + 0.35f * spec
            if (sky != null) {
                val sv = sky.v[(y * sky.h / gh).safeIn(0, sky.h - 1) * sky.w + (x * sky.w / gw).safeIn(0, sky.w - 1)]
                s += sv * 0.45f * smooth(0.35f, 0.8f, l)
            }
            st[y * gw + x] = s.coerceIn(0f, 1f)
        }
        // Faces: keep skin at normal brightness.
        for (f in faces) {
            val cx = f.cx * gw; val cy = f.cy * gh; val rad = f.size * gh * 0.9f
            val x0 = (cx - rad).toInt().coerceAtLeast(0); val x1 = (cx + rad).toInt().coerceAtMost(gw - 1)
            val y0 = (cy - rad * 1.2f).toInt().coerceAtLeast(0); val y1 = (cy + rad * 1.4f).toInt().coerceAtMost(gh - 1)
            for (y in y0..y1) for (x in x0..x1) st[y * gw + x] *= 0.3f
        }
        // Soften (no halos at the gain map's lower resolution).
        val bl = FloatArray(gw * gh)
        for (y in 0 until gh) for (x in 0 until gw) {
            var a = 0f; var n = 0
            for (dy in -1..1) for (dx in -1..1) { val xx = x + dx; val yy = y + dy; if (xx in 0 until gw && yy in 0 until gh) { a += st[yy * gw + xx]; n++ } }
            bl[y * gw + x] = a / n
        }
        val out = IntArray(gw * gh) { i -> val q = (bl[i] * 255f + 0.5f).toInt().coerceIn(0, 255); (0xFF shl 24) or (q shl 16) or (q shl 8) or q }
        val contents = Bitmap.createBitmap(out, gw, gh, Bitmap.Config.ARGB_8888)
        return Gainmap(contents).apply {
            setRatioMin(1f, 1f, 1f)
            setRatioMax(ratio, ratio, ratio)
            setGamma(1f, 1f, 1f)
            setEpsilonSdr(1f / 64f, 1f / 64f, 1f / 64f)
            setEpsilonHdr(1f / 64f, 1f / 64f, 1f / 64f)
            setMinDisplayRatioForHdrTransition(1f)
            setDisplayRatioForFullHdr(ratio)
        }
    }
}
