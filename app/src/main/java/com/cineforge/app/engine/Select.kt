package com.cineforge.app.engine

import com.cineforge.app.safeIn
import android.content.Context
import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Precise selections: Segment Anything finds the shape (a tapped object, the sky), video matting finds
 * people (hair included), and every edge is then pulled onto the picture itself with a colour guided
 * filter. Coverage maps are 0..1, the size of the input picture, top row first. Call off the main thread.
 */
object Select {
    private fun cv() = check(OpenCVLoader.initLocal()) { "OpenCV failed to load" }

    private fun mat(v: FloatArray, w: Int, h: Int) = Mat(h, w, CvType.CV_32FC1).also { it.put(0, 0, v) }
    private fun arr(m: Mat) = FloatArray(m.rows() * m.cols() * m.channels()).also { m.get(0, 0, it) }

    /** RGB 0..1 float picture. */
    private fun rgb(bmp: Bitmap): Mat {
        val b = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)
        val rgba = Mat(); Utils.bitmapToMat(b, rgba)
        val c = Mat(); Imgproc.cvtColor(rgba, c, Imgproc.COLOR_RGBA2RGB)
        val f = Mat(); c.convertTo(f, CvType.CV_32FC3, 1.0 / 255.0)
        rgba.release(); c.release()
        return f
    }

    /**
     * Pulls the soft edge of [cov] onto the edges of [bmp] (colour guided filter, solved at half size and
     * applied at full size). Solid inside and outside stay untouched. Result has the size of [bmp].
     */
    fun refine(bmp: Bitmap, cov: AiMasks.Coverage, radius: Int = 6, eps: Float = 1e-4f, stretch: Boolean = true): AiMasks.Coverage {
        cv()
        val w = bmp.width; val h = bmp.height
        val full = rgb(bmp)
        val p0 = if (cov.w == w && cov.h == h) cov.v else AiMasks.resize(cov, w, h).v
        val hw = max(8, w / 2); val hh = max(8, h / 2); val n = hw * hh
        val half = Size(hw.toDouble(), hh.toDouble())
        val r = max(1, radius / 2); val k = Size((2 * r + 1).toDouble(), (2 * r + 1).toDouble())
        val i = Mat(); Imgproc.resize(full, i, half, 0.0, 0.0, Imgproc.INTER_AREA)
        val pm = mat(p0, w, h); val ps = Mat(); Imgproc.resize(pm, ps, half, 0.0, 0.0, Imgproc.INTER_AREA)
        val iv = arr(i); val pv = arr(ps)
        // Box means of I, p, I·p (3) and I·Iᵀ (6), packed in 3-channel maps.
        fun box(v: FloatArray, ch: Int): FloatArray {
            val m = Mat(hh, hw, CvType.makeType(CvType.CV_32F, ch)); m.put(0, 0, v)
            val o = Mat(); Imgproc.boxFilter(m, o, -1, k); m.release()
            return arr(o).also { o.release() }
        }
        val mi = box(iv, 3); val mp = box(pv, 1)
        val ip = FloatArray(n * 3); val ii = FloatArray(n * 3); val ij = FloatArray(n * 3)
        for (q in 0 until n) {
            val a = iv[q * 3]; val b = iv[q * 3 + 1]; val c = iv[q * 3 + 2]; val p = pv[q]
            ip[q * 3] = a * p; ip[q * 3 + 1] = b * p; ip[q * 3 + 2] = c * p
            ii[q * 3] = a * a; ii[q * 3 + 1] = b * b; ii[q * 3 + 2] = c * c
            ij[q * 3] = a * b; ij[q * 3 + 1] = a * c; ij[q * 3 + 2] = b * c
        }
        val mip = box(ip, 3); val mii = box(ii, 3); val mij = box(ij, 3)
        val av = FloatArray(n * 3); val bv = FloatArray(n)
        for (q in 0 until n) {
            val o = q * 3
            val m0 = mi[o]; val m1 = mi[o + 1]; val m2 = mi[o + 2]; val p = mp[q]
            val c0 = mip[o] - m0 * p; val c1 = mip[o + 1] - m1 * p; val c2 = mip[o + 2] - m2 * p
            val s00 = mii[o] - m0 * m0 + eps; val s11 = mii[o + 1] - m1 * m1 + eps; val s22 = mii[o + 2] - m2 * m2 + eps
            val s01 = mij[o] - m0 * m1; val s02 = mij[o + 1] - m0 * m2; val s12 = mij[o + 2] - m1 * m2
            val i00 = s11 * s22 - s12 * s12; val i01 = s02 * s12 - s01 * s22; val i02 = s01 * s12 - s02 * s11
            val i11 = s00 * s22 - s02 * s02; val i12 = s01 * s02 - s00 * s12; val i22 = s00 * s11 - s01 * s01
            val det = s00 * i00 + s01 * i01 + s02 * i02
            if (det > 1e-18f) {
                av[o] = (i00 * c0 + i01 * c1 + i02 * c2) / det
                av[o + 1] = (i01 * c0 + i11 * c1 + i12 * c2) / det
                av[o + 2] = (i02 * c0 + i12 * c1 + i22 * c2) / det
            }
            bv[q] = p - av[o] * m0 - av[o + 1] * m1 - av[o + 2] * m2
        }
        fun up(v: FloatArray, ch: Int): FloatArray {
            val m = Mat(hh, hw, CvType.makeType(CvType.CV_32F, ch)); m.put(0, 0, v)
            val o = Mat(); Imgproc.resize(m, o, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR); m.release()
            return arr(o).also { o.release() }
        }
        val ua = up(box(av, 3), 3); val ub = up(box(bv, 1), 1); val um = up(mp, 1)
        val fv = arr(full)
        val out = FloatArray(w * h) { q ->
            var v = ua[q * 3] * fv[q * 3] + ua[q * 3 + 1] * fv[q * 3 + 1] + ua[q * 3 + 2] * fv[q * 3 + 2] + ub[q]
            if (stretch) v = (v - 0.1f) / 0.8f
            val t = (min(um[q], 1f - um[q]) / 0.06f).coerceIn(0f, 1f)
            (p0[q] * (1f - t) + v.coerceIn(0f, 1f) * t).coerceIn(0f, 1f)
        }
        listOf(full, i, pm, ps).forEach { it.release() }
        return AiMasks.Coverage(w, h, out)
    }

    private fun bounds(v: FloatArray, w: Int, h: Int): FloatArray? {
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (y in 0 until h) for (x in 0 until w) if (v[y * w + x] > 0.5f) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
        return if (x1 < 0) null else floatArrayOf(x0.toFloat() / w, y0.toFloat() / h, (x1 + 1f) / w, (y1 + 1f) / h)
    }

    /** Box (x0, y0, x1, y1 in 0..1) around a coverage, or null when it's empty. */
    fun boxOf(c: AiMasks.Coverage): FloatArray? = bounds(c.v, c.w, c.h)

    /** Whatever is under the tap ([x], [y] in 0..1): found by the tap, then confirmed with its own box. */
    fun tap(ctx: Context, bmp: Bitmap, x: Float, y: Float): AiMasks.Coverage? {
        if (!Sam.available(ctx)) return null
        val w = bmp.width; val h = bmp.height
        val e = Sam.encode(ctx, bmp)
        val first = Sam.mask(ctx, e, null, floatArrayOf(x, y), w, h)
        val b = bounds(first, w, h) ?: return null
        val second = Sam.mask(ctx, e, b, floatArrayOf(x, y), w, h)
        val v = if (bounds(second, w, h) != null) second else first
        return refine(bmp, AiMasks.Coverage(w, h, v), max(4, max(w, h) / 170))
    }

    /** The object inside [box] (x0, y0, x1, y1), with [point] on it when known. */
    fun inBox(ctx: Context, bmp: Bitmap, e: Sam.Embedding, box: FloatArray, point: FloatArray? = null): AiMasks.Coverage {
        val w = bmp.width; val h = bmp.height
        val v = Sam.mask(ctx, e, box, point, w, h)
        return refine(bmp, AiMasks.Coverage(w, h, v), max(4, max(w, h) / 170))
    }

    // ------------------------------------------------------------------ sky

    /** Colour likelihood of sky connected to the top edge (only used to find where to look). */
    private fun skyHint(bmp: Bitmap): AiMasks.Coverage {
        val k = 512f / max(bmp.width, bmp.height)
        val s = if (k < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * k).roundToInt().coerceAtLeast(8), (bmp.height * k).roundToInt().coerceAtLeast(8), true) else bmp
        return AiMasks.skyLikelihood(s).also { if (s !== bmp) s.recycle() }
    }

    /**
     * The sky: Segment Anything is asked at points along the top and inside sky-coloured areas, segments that
     * look like sky are kept, then a colour matte resolves branches, masts and birds against the local sky.
     * [seed] = the last frame's sky (videos): the same areas are asked again, which keeps it steady.
     */
    fun sky(ctx: Context, bmp: Bitmap, seed: AiMasks.Coverage? = null): AiMasks.Coverage {
        cv()
        val w = bmp.width; val h = bmp.height
        if (!Sam.available(ctx)) return AiMasks.skyLikelihood(bmp)
        return skyFinish(bmp, skyShape(ctx, bmp, Sam.encode(ctx, bmp), seed))
    }

    /** Edges of a sky [shape] judged against the picture (branches, masts, birds). */
    fun skyFinish(bmp: Bitmap, shape: AiMasks.Coverage): AiMasks.Coverage {
        cv()
        val w = bmp.width; val h = bmp.height
        val s = if (shape.w == w && shape.h == h) shape.v else AiMasks.resize(shape, w, h).v
        if (s.none { it > 0.5f }) return AiMasks.Coverage(w, h, s)
        val img = rgb(bmp)
        val m = skyMatte(img, s, w, h)
        img.release()
        return refine(bmp, AiMasks.Coverage(w, h, m), 4)
    }

    /** The sky's shape before its edges are worked out ([e] = the encoded picture). */
    fun skyShape(ctx: Context, bmp: Bitmap, e: Sam.Embedding, seed: AiMasks.Coverage? = null): AiMasks.Coverage {
        cv()
        val w = bmp.width; val h = bmp.height
        // Work the choice out on a small grid; the masks themselves come at full size.
        val sw = min(256, w); val sh = max(8, sw * h / w)
        val hint = AiMasks.resize(skyHint(bmp), sw, sh).v
        val rgbF = rgb(bmp)
        val lap = Mat().let { g ->
            Imgproc.cvtColor(rgbF, g, Imgproc.COLOR_RGB2GRAY)
            val gs = Mat(); val fit = 1024.0 / max(w, h)
            Imgproc.resize(g, gs, Size(w * fit, h * fit), 0.0, 0.0, if (fit < 1) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR)
            Imgproc.GaussianBlur(gs, gs, Size(0.0, 0.0), 2.0)
            val l = Mat(); Imgproc.Laplacian(gs, l, CvType.CV_32F); Core.absdiff(l, Scalar(0.0), l)
            val s = Mat(); Imgproc.resize(l, s, Size(sw.toDouble(), sh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            arr(s).also { listOf(g, gs, l, s).forEach { m -> m.release() } }
        }
        val pts = ArrayList<FloatArray>()
        fun peaks(v: FloatArray, thr: Float, n: Int) {
            val b = Mat(sh, sw, CvType.CV_8UC1); b.put(0, 0, ByteArray(sw * sh) { if (v[it] > thr) 1 else 0 })
            val d = Mat()
            for (q in 0 until n) {
                Imgproc.distanceTransform(b, d, Imgproc.DIST_L2, 5)
                val mm = Core.minMaxLoc(d)
                if (mm.maxVal < sw * 0.012) break
                pts += floatArrayOf((mm.maxLoc.x.toFloat() + 0.5f) / sw, (mm.maxLoc.y.toFloat() + 0.5f) / sh)
                // Everything is "sky": OpenCV then gives an endless distance, and twice that was a negative circle.
                Imgproc.circle(b, Point(mm.maxLoc.x, mm.maxLoc.y), min(mm.maxVal * 2, (sw + sh).toDouble()).toInt() + 1, Scalar(0.0), -1)
            }
            b.release(); d.release()
        }
        if (seed != null) peaks(AiMasks.resize(seed, sw, sh).v, 0.7f, 3)
        for (fy in floatArrayOf(0.03f, 0.12f)) for (q in 0 until 7) pts += floatArrayOf(0.06f + 0.88f * q / 6f, fy)
        peaks(hint, 0.6f, 4)
        val acc = FloatArray(w * h); val accS = FloatArray(sw * sh)
        for (p in pts) {
            val gi = (p[1] * sh).toInt().safeIn(0, sh - 1) * sw + (p[0] * sw).toInt().safeIn(0, sw - 1)
            if (accS[gi] > 0.5f) continue
            val m = Sam.mask(ctx, e, null, p, w, h)
            val s = AiMasks.resize(AiMasks.Coverage(w, h, m), sw, sh).v
            var area = 0; var like = 0f; var tex = 0f; var cy = 0f
            for (y in 0 until sh) for (x in 0 until sw) { val i = y * sw + x; if (s[i] > 0.5f) { area++; like += hint[i]; tex += lap[i]; cy += y } }
            if (area < sw * sh * 0.002f) continue
            like /= area; tex = tex / area * 255f; cy /= area * sh
            var touch = 0
            for (x in 0 until sw) if (s[x] > 0.5f || s[sw + x] > 0.5f || s[2 * sw + x] > 0.5f) touch++
            val top = touch.toFloat() / sw
            val isSky = cy < 0.6f && ((like > 0.45f && tex < 0.65f) || (tex < 0.35f && top > 0.3f))
            if (isSky) { for (i in acc.indices) if (m[i] > acc[i]) acc[i] = m[i]; for (i in accS.indices) if (s[i] > accS[i]) accS[i] = s[i] }
        }
        rgbF.release()
        return AiMasks.Coverage(w, h, acc)
    }

    /** Near the edge of the sky, each pixel is judged by how close it is to the sky colour right there. */
    private fun skyMatte(img: Mat, s: FloatArray, w: Int, h: Int): FloatArray {
        val qw = max(8, w / 4); val qh = max(8, h / 4); val n = qw * qh; val qs = Size(qw.toDouble(), qh.toDouble())
        val sg = qw / 28.0
        val iq = Mat(); Imgproc.resize(img, iq, qs, 0.0, 0.0, Imgproc.INTER_AREA)
        val sm = mat(s, w, h); val sq = Mat(); Imgproc.resize(sm, sq, qs, 0.0, 0.0, Imgproc.INTER_AREA)
        val iv = arr(iq); val sv = arr(sq)
        val core = Mat(); val bin = mat(FloatArray(n) { if (sv[it] > 0.9f) 1f else 0f }, qw, qh)
        Imgproc.erode(bin, core, Mat.ones(3, 3, CvType.CV_8U)); val cv = arr(core)
        fun blur(v: FloatArray, ch: Int, sigma: Double): FloatArray {
            val m = Mat(qh, qw, CvType.makeType(CvType.CV_32F, ch)); m.put(0, 0, v)
            Imgproc.GaussianBlur(m, m, Size(0.0, 0.0), sigma)
            return arr(m).also { m.release() }
        }
        val cw = blur(cv, 1, sg)
        val col = blur(FloatArray(n * 3) { iv[it] * cv[it / 3] }, 3, sg)
        for (i in 0 until n * 3) col[i] /= max(cw[i / 3], 1e-4f)
        val vr = blur(FloatArray(n) { i -> val a = iv[i * 3] - col[i * 3]; val b = iv[i * 3 + 1] - col[i * 3 + 1]; val c = iv[i * 3 + 2] - col[i * 3 + 2]; (a * a + b * b + c * c) * cv[i] }, 1, sg)
        for (i in 0 until n) vr[i] /= max(cw[i], 1e-4f)
        val near = blur(FloatArray(n) { if (sv[it] > 0.5f) 1f else 0f }, 1, sg * 0.8)
        fun up(v: FloatArray, ch: Int): FloatArray {
            val m = Mat(qh, qw, CvType.makeType(CvType.CV_32F, ch)); m.put(0, 0, v)
            val o = Mat(); Imgproc.resize(m, o, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
            m.release(); return arr(o).also { o.release() }
        }
        val c = up(col, 3); val v = up(vr, 1); val nr = up(near, 1); val f = arr(img)
        fun ss(a: Float, b: Float, x: Float): Float { val t = ((x - a) / (b - a)).coerceIn(0f, 1f); return t * t * (3f - 2f * t) }
        listOf(iq, sm, sq, core, bin).forEach { it.release() }
        return FloatArray(w * h) { i ->
            val band = ss(0.02f, 0.10f, nr[i]) * (1f - ss(0.93f, 0.995f, nr[i]))
            if (band <= 0f) s[i] else {
                val a = f[i * 3] - c[i * 3]; val b = f[i * 3 + 1] - c[i * 3 + 1]; val g = f[i * 3 + 2] - c[i * 3 + 2]
                val t = min(sqrt(max(v[i], 0f)) * 2f + 0.04f, 0.145f)
                val near1 = 1f - ss(0f, 1f, (sqrt(a * a + b * b + g * g) - t) / (t * 1.2f + 0.05f))
                s[i] * (1f - band) + near1 * band
            }
        }
    }

    // ------------------------------------------------------------------ people and main subject

    /** People in a still: video matting (real alpha, hair), warmed up on the same picture. */
    fun people(ctx: Context, bmp: Bitmap): AiMasks.Coverage {
        if (!Matting.available(ctx)) return AiMasks.people(bmp)
        val m = Matting(ctx)
        try { return AiMasks.Coverage(bmp.width, bmp.height, m.alpha(bmp, Matting.ratioFor(bmp), passes = 4)) } finally { m.reset() }
    }

    fun overlap(a: FloatArray, b: FloatArray): Float {
        var i = 0f; var u = 0f
        for (k in a.indices) { i += min(a[k], b[k]); u += max(a[k], b[k]) }
        return if (u > 0f) i / u else 0f
    }

    /**
     * Main subject from the subject finder's coarse result: a person gets the matting edge, anything else is
     * outlined by Segment Anything inside the found box when both agree, and otherwise just edge-refined.
     */
    fun subject(ctx: Context, bmp: Bitmap, coarse: AiMasks.Coverage?, person: AiMasks.Coverage?): AiMasks.Coverage {
        val w = bmp.width; val h = bmp.height
        val c = coarse?.let { if (it.w == w && it.h == h) it else AiMasks.resize(it, w, h) }
        val p = person?.let { if (it.w == w && it.h == h) it else AiMasks.resize(it, w, h) }
        val pArea = p?.v?.average()?.toFloat() ?: 0f
        val cArea = c?.v?.average()?.toFloat() ?: 0f
        if (p != null && pArea > 0.01f && (c == null || cArea < 0.004f || overlap(c.v, p.v) > 0.5f)) return p
        // A band from side to side (houses, hills) behind somebody is the background, not the subject.
        if (p != null && c != null && pArea > 0.005f && cArea < 0.4f && boxOf(c)?.let { it[0] < 0.07f && it[2] > 0.93f } == true) return p
        if (c != null && cArea >= 0.004f) {
            if (Sam.available(ctx)) boxOf(c)?.let { b ->
                val s = inBox(ctx, bmp, Sam.encode(ctx, bmp), b)
                if (overlap(s.v, c.v) > 0.6f) return s
            }
            return refine(bmp, c, max(6, max(w, h) / 100))
        }
        // Nothing found: whatever stands in the middle of the picture.
        return tap(ctx, bmp, 0.5f, 0.5f) ?: c ?: AiMasks.Coverage(w, h, FloatArray(w * h))
    }
}
