package com.cineforge.app.engine

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Full-resolution photo export (up to the camera's 200 MP), beyond what one GPU texture can hold.
 *
 * The grade is split in two exact parts:
 *  1. Colour (exposure, white balance, curves, wheels, HSL, looks, LUTs, primaries…) is per-pixel, so it
 *     is baked into a 65-point 3D LUT by the real grading shader and applied to every full-res pixel.
 *  2. Everything that depends on WHERE a pixel is (vignette, masks, glow, halation, sky, depth, relight…)
 *     is measured as the difference between the GPU grade and the LUT on a 2048 px copy and added back,
 *     smoothly upscaled. Grain is regenerated at full resolution and cinema bars are cut exactly.
 * The picture is processed in strips on every CPU core; memory is checked first and the size is reduced
 * only if the phone can't hold it.
 */
object PhotoExport {
    private const val L = 65
    private const val SMALL = 2048

    class Result(val bitmap: Bitmap, val reduced: Boolean)

    suspend fun render(ctx: Context, snap: ParamsHolder, clipId: String, uri: Uri, t: ClipTransform, progress: (String) -> Unit): Result {
        // ---- memory budget: decoded source + output (transform) + small working copies
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo(); am.getMemoryInfo(mi)
        val needsCopy = !PhotoGeometry.isIdentity(t)
        val budgetPx = (mi.availMem * 0.45 / (4.0 * (if (needsCopy) 2.1 else 1.1))).toLong().coerceAtLeast(12_000_000L)
        progress("Opening the photo at full size…")
        var reduced = false
        val src = withContext(Dispatchers.IO) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { dec, info, _ ->
                val px = info.size.width.toLong() * info.size.height
                if (px > budgetPx) {
                    val s = sqrt(budgetPx.toDouble() / px)
                    dec.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
                    reduced = true
                }
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                dec.isMutableRequired = true
                dec.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            }
        }
        val img = if (needsCopy) {
            progress("Cropping…")
            withContext(Dispatchers.Default) { PhotoGeometry.apply(src, t).also { if (it !== src) src.recycle() } }
        } else src
        val out = if (img.config == Bitmap.Config.ARGB_8888 && img.isMutable) img else img.copy(Bitmap.Config.ARGB_8888, true).also { if (it !== img) img.recycle() }
        val w = out.width; val h = out.height
        val g = snap.paramsFor(clipId)

        // ---- 1. colour LUT from the real shader (no spatial effects)
        progress("Measuring the colour grade…")
        val colour = g.copy(
            skinPeople = false, skinLine = if (g.skinPeople) 0f else g.skinLine, skinHue = if (g.skinPeople) 0f else g.skinHue, skinSat = if (g.skinPeople) 0f else g.skinSat, skinLum = if (g.skinPeople) 0f else g.skinLum,
            grain = 0f, halation = 0f, bloom = 0f, anamorphic = 0f, lightStreaks = 0f, weave = 0f, flicker = 0f, mist = 0f, vignette = 0f,
            sharpen = 0f, clarity = 0f, chromatic = 0f, bars = 0f, masks = emptyList(), rain = 0f, snow = 0f, dust = 0f, embers = 0f, fog = 0f,
            leak = 0f, skyType = 0, depthFog = 0f, depthBlur = 0f, parX = 0f, parY = 0f, dolly = 0f, relight = 0f, rimLight = 0f, skinSmooth = 0f,
            night = 0f, rays = 0f, rackAx = -1f, vertigo = 0f, lensType = 0, storm = 0f, lightning = 0f, haze = 0f, neon = 0f, lensRain = 0f, diopter = false, shake = 0f, filmGate = 0, filmDamage = 0f, filmBurn = 0f, pov = 0, tilt = 0f, vfxType = 0, vfx2Type = 0,
        )
        val lut = withContext(Dispatchers.Default) { latticeOf(snap, clipId, colour) }

        // ---- 2. spatial residual on a small copy: GPU grade (no grain / sharpening / bars) − LUT
        progress("Measuring the local effects…")
        val sc = min(1f, SMALL.toFloat() / max(w, h))
        val sw = (w * sc).roundToInt().coerceAtLeast(2); val sh = (h * sc).roundToInt().coerceAtLeast(2)
        val small = Bitmap.createScaledBitmap(out, sw, sh, true)
        val spatialG = g.copy(grain = 0f, sharpen = 0f, clarity = 0f, bars = 0f)
        val hs = holderWith(snap, clipId, spatialG)
        val graded = PhotoRenderer.render(hs, clipId, small, SMALL)
        val res = withContext(Dispatchers.Default) {
            val a = IntArray(sw * sh); small.getPixels(a, 0, sw, 0, 0, sw, sh)
            val b = IntArray(sw * sh); val gw = graded.width; val gh = graded.height
            val gb = if (gw == sw && gh == sh) graded else Bitmap.createScaledBitmap(graded, sw, sh, true)
            gb.getPixels(b, 0, sw, 0, 0, sw, sh)
            val r = FloatArray(sw * sh * 3)
            val tmp = FloatArray(3)
            for (i in 0 until sw * sh) {
                applyLut(lut, a[i], tmp)
                r[i * 3] = ((b[i] shr 16) and 255) / 255f - tmp[0]
                r[i * 3 + 1] = ((b[i] shr 8) and 255) / 255f - tmp[1]
                r[i * 3 + 2] = (b[i] and 255) / 255f - tmp[2]
            }
            r
        }
        small.recycle(); graded.recycle()

        // ---- 3. full resolution, in strips on every core
        val bars = g.bars
        val barTop: Int; val barLeft: Int
        val fa = w.toFloat() / h
        if (bars > 0.5f && fa < bars) { barTop = ((1f - fa / bars) * 0.5f * h).roundToInt(); barLeft = 0 }
        else if (bars > 0.5f && fa > bars) { barLeft = ((1f - bars / fa) * 0.5f * w).roundToInt(); barTop = 0 }
        else { barTop = 0; barLeft = 0 }
        val grain = g.grain.coerceIn(0f, 1f)
        val gscale = max(min(w, h) / 1080f, 0.5f)
        val gsz = max(g.grainSize, 0.5f) * gscale
        val strip = 256
        val strips = (h + strip - 1) / strip
        var done = 0
        withContext(Dispatchers.Default) {
            coroutineScope {
                (0 until strips).map { k ->
                    async {
                        val y0 = k * strip; val y1 = min(h, y0 + strip); val n = (y1 - y0) * w
                        val px = IntArray(n)
                        synchronized(out) { out.getPixels(px, 0, w, 0, y0, w, y1 - y0) }
                        val c = FloatArray(3)
                        for (yy in y0 until y1) {
                            val inBarY = yy < barTop || yy >= h - barTop
                            val fy = (yy + 0.5f) / h * sh - 0.5f
                            for (x in 0 until w) {
                                val i = (yy - y0) * w + x
                                if (inBarY || x < barLeft || x >= w - barLeft) { px[i] = -0x1000000; continue }
                                applyLut(lut, px[i], c)
                                val fx = (x + 0.5f) / w * sw - 0.5f
                                bilinear(res, sw, sh, fx, fy, c)
                                if (grain > 0.001f) {
                                    val gx = x / gsz; val gy = yy / gsz
                                    val gn = vnoise(gx, gy) + vnoise(gx * 1.93f + 7.3f, gy * 1.93f + 7.3f) - 1f
                                    val gl = (0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]).coerceIn(0f, 1f)
                                    val add = gn * grain * 0.16f * (0.25f + 3f * gl * (1f - gl))
                                    c[0] += add; c[1] += add; c[2] += add
                                }
                                px[i] = (0xFF shl 24) or (q(c[0]) shl 16) or (q(c[1]) shl 8) or q(c[2])
                            }
                        }
                        synchronized(out) { out.setPixels(px, 0, w, 0, y0, w, y1 - y0); done++; if (done % 8 == 0) progress("Grading at full resolution… ${done * 100 / strips}%") }
                    }
                }.awaitAll()
            }
        }
        return Result(out, reduced)
    }

    private fun q(v: Float): Int = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()

    private fun holderWith(snap: ParamsHolder, clipId: String, g: GradeParams): ParamsHolder = snap.snapshot().also {
        it.params = g; it.clipParams = mapOf(clipId to g); it.anim = emptyMap(); it.overlays = emptyList()
    }

    /** 65³ LUT (R fastest), rendered through the grading shader. */
    private suspend fun latticeOf(snap: ParamsHolder, clipId: String, g: GradeParams): FloatArray {
        val bmp = Bitmap.createBitmap(L * L, L, Bitmap.Config.ARGB_8888)
        val px = IntArray(L * L * L)
        fun c(v: Int) = (v * 255f / (L - 1) + 0.5f).toInt()
        for (b in 0 until L) for (gg in 0 until L) for (r in 0 until L) px[gg * L * L + b * L + r] = (0xFF shl 24) or (c(r) shl 16) or (c(gg) shl 8) or c(b)
        bmp.setPixels(px, 0, L * L, 0, 0, L * L, L)
        val o = PhotoRenderer.render(holderWith(snap, clipId, g), clipId, bmp, L * L)
        val op = IntArray(L * L * L); o.getPixels(op, 0, L * L, 0, 0, L * L, L)
        bmp.recycle(); o.recycle()
        val lut = FloatArray(L * L * L * 3)
        for (b in 0 until L) for (gg in 0 until L) for (r in 0 until L) {
            val v = op[gg * L * L + b * L + r]
            val i = ((b * L + gg) * L + r) * 3
            lut[i] = ((v shr 16) and 255) / 255f; lut[i + 1] = ((v shr 8) and 255) / 255f; lut[i + 2] = (v and 255) / 255f
        }
        return lut
    }

    private fun applyLut(lut: FloatArray, v: Int, out: FloatArray) {
        val s = (L - 1) / 255f
        val fr = ((v shr 16) and 255) * s; val fg = ((v shr 8) and 255) * s; val fb = (v and 255) * s
        val r0 = min(fr.toInt(), L - 2); val g0 = min(fg.toInt(), L - 2); val b0 = min(fb.toInt(), L - 2)
        val dr = fr - r0; val dg = fg - g0; val db = fb - b0
        for (ch in 0..2) {
            fun at(r: Int, g: Int, b: Int) = lut[((b * L + g) * L + r) * 3 + ch]
            val c00 = at(r0, g0, b0) + (at(r0 + 1, g0, b0) - at(r0, g0, b0)) * dr
            val c10 = at(r0, g0 + 1, b0) + (at(r0 + 1, g0 + 1, b0) - at(r0, g0 + 1, b0)) * dr
            val c01 = at(r0, g0, b0 + 1) + (at(r0 + 1, g0, b0 + 1) - at(r0, g0, b0 + 1)) * dr
            val c11 = at(r0, g0 + 1, b0 + 1) + (at(r0 + 1, g0 + 1, b0 + 1) - at(r0, g0 + 1, b0 + 1)) * dr
            val c0 = c00 + (c10 - c00) * dg; val c1 = c01 + (c11 - c01) * dg
            out[ch] = c0 + (c1 - c0) * db
        }
    }

    private fun bilinear(r: FloatArray, w: Int, h: Int, fx: Float, fy: Float, c: FloatArray) {
        val x = fx.coerceIn(0f, w - 1f); val y = fy.coerceIn(0f, h - 1f)
        val x0 = min(x.toInt(), w - 2).coerceAtLeast(0); val y0 = min(y.toInt(), h - 2).coerceAtLeast(0)
        val ax = x - x0; val ay = y - y0
        for (ch in 0..2) {
            val a = r[(y0 * w + x0) * 3 + ch]; val b = r[(y0 * w + x0 + 1) * 3 + ch]
            val cc = r[((y0 + 1) * w + x0) * 3 + ch]; val d = r[((y0 + 1) * w + x0 + 1) * 3 + ch]
            c[ch] += (a + (b - a) * ax) * (1 - ay) + (cc + (d - cc) * ax) * ay
        }
    }

    // Value noise, the same as the shader's (hash12), for identical-looking grain.
    private fun fract(v: Float) = v - floor(v)
    private fun hash12(x: Float, y: Float): Float {
        var a = fract(x * 0.1031f); var b = fract(y * 0.1031f); var c = fract(x * 0.1031f)
        val d = a * (b + 33.33f) + b * (c + 33.33f) + c * (a + 33.33f)
        a += d; b += d; c += d
        return fract((a + b) * c)
    }
    private fun vnoise(x: Float, y: Float): Float {
        val ix = floor(x); val iy = floor(y); var fx = x - ix; var fy = y - iy
        fx = fx * fx * (3 - 2 * fx); fy = fy * fy * (3 - 2 * fy)
        val a = hash12(ix, iy); val b = hash12(ix + 1, iy); val c = hash12(ix, iy + 1); val d = hash12(ix + 1, iy + 1)
        return (a + (b - a) * fx) * (1 - fy) + (c + (d - c) * fx) * fy
    }
}
