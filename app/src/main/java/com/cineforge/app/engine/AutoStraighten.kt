package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * One-tap level + upright. Finds straight edges with OpenCV's Line Segment Detector (sub-pixel,
 * no thresholds to tune), then:
 *  1. roll: a length-weighted kernel density of how far near-horizontal lines (horizon, tables,
 *     windows) and near-vertical lines (walls, poles, centre-weighted because perspective tilts the
 *     ones at the sides) lean; the peak is the tilt;
 *  2. vertical keystone: searches the camera pitch that makes the vertical lines parallel, using the
 *     very warp the renderer uses, and only keeps it when the verticals clearly converge.
 * Works on the frame under the playhead in the clip's current orientation.
 */
object AutoStraighten {

    data class Result(val straighten: Float, val perspV: Float?, val lines: Int)

    private class Seg(val x0: Double, val y0: Double, val x1: Double, val y1: Double, val w: Double, var vertical: Boolean = false)

    /** Grey frame of a video at [srcUs] or of a photo, display orientation, long side ≈ 1280. */
    fun grabFrame(context: Context, uri: Uri, isImage: Boolean, srcUs: Long): Mat? {
        if (isImage) {
            val src = ImageDecoder.createSource(context.contentResolver, uri)
            val bmp = ImageDecoder.decodeBitmap(src) { dec, info, _ ->
                val s = 1280f / max(info.size.width, info.size.height)
                if (s < 1f) dec.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }.copy(Bitmap.Config.ARGB_8888, false)
            val rgba = Mat()
            Utils.bitmapToMat(bmp, rgba)
            val g = Mat()
            Imgproc.cvtColor(rgba, g, Imgproc.COLOR_RGBA2GRAY)
            rgba.release()
            return g
        }
        var out: Mat? = null
        try {
            // Stop as soon as the first frame at / after the playhead arrives.
            VideoFrames.decode(context, uri, srcUs, srcUs + 60_000, 1280, color = false, isCancelled = { out != null }) { _, f ->
                if (out == null) out = f else f.release()
            }
        } catch (e: VideoFrames.Cancelled) {
            // expected
        }
        return out
    }

    fun analyze(context: Context, uri: Uri, isImage: Boolean, srcUs: Long, t: ClipTransform): Result? {
        check(OpenCVLoader.initLocal()) { "OpenCV failed to load" }
        val raw = runCatching { grabFrame(context, uri, isImage, srcUs) }.getOrNull() ?: return null
        val g = orient(raw, t)
        try {
            return analyzeGrey(g)
        } finally {
            g.release()
        }
    }

    /** Applies the clip's quarter turns and mirror, like [Geometry.orient]. */
    private fun orient(m: Mat, t: ClipTransform): Mat {
        var cur = m
        repeat(Geometry.quarter(t)) {
            val n = Mat()
            Core.rotate(cur, n, Core.ROTATE_90_CLOCKWISE)
            cur.release()
            cur = n
        }
        if (t.mirrorH) { val n = Mat(); Core.flip(cur, n, 1); cur.release(); cur = n }
        if (t.mirrorV) { val n = Mat(); Core.flip(cur, n, 0); cur.release(); cur = n }
        return cur
    }

    private fun analyzeGrey(grey: Mat): Result? {
        val longSide = max(grey.cols(), grey.rows())
        val g = if (longSide > 1024) {
            val s = 1024.0 / longSide
            Mat().also { Imgproc.resize(grey, it, Size(grey.cols() * s, grey.rows() * s), 0.0, 0.0, Imgproc.INTER_AREA) }
        } else grey
        val w = g.cols().toDouble()
        val h = g.rows().toDouble()
        val lsd = Imgproc.createLineSegmentDetector(Imgproc.LSD_REFINE_STD)
        val lines = Mat()
        lsd.detect(g, lines)
        if (g !== grey) g.release()
        val diag = hypot(w, h)
        val minLen = 0.035 * diag
        val segs = ArrayList<Seg>()
        val v = FloatArray(4)
        for (i in 0 until lines.rows()) {
            lines.get(i, 0, v)
            val len = hypot((v[2] - v[0]).toDouble(), (v[3] - v[1]).toDouble())
            if (len < minLen) continue
            // Centred coordinates, like the warp.
            segs.add(Seg(v[0] - w / 2, v[1] - h / 2, v[2] - w / 2, v[3] - h / 2, len))
        }
        lines.release()
        if (segs.size < 3) return null

        // ---- 1. roll from a kernel density of lean angles
        val cands = ArrayList<Pair<Double, Double>>() // (correction°, weight)
        for (s in segs) {
            var th = Math.toDegrees(atan2(s.y1 - s.y0, s.x1 - s.x0))
            while (th > 90) th -= 180
            while (th <= -90) th += 180
            if (abs(th) < 25) {
                cands.add(-th to s.w)
            } else if (abs(th) > 65) {
                val dev = th - 90 * Math.signum(th)
                val xm = (s.x0 + s.x1) / 2
                val centre = exp(-(xm * xm) / (2 * (0.3 * w) * (0.3 * w)))
                cands.add(-dev to s.w * (0.35 + 0.65 * centre))
            }
        }
        if (cands.size < 3) return null
        var best = 0.0
        var bestScore = -1.0
        var total = 0.0
        cands.forEach { total += it.second }
        var r = -25.0
        while (r <= 25.0) {
            var sc = 0.0
            for ((c, wt) in cands) { val d = r - c; sc += wt * exp(-d * d / (2 * 0.35 * 0.35)) }
            if (sc > bestScore) { bestScore = sc; best = r }
            r += 0.05
        }
        if (bestScore < 0.12 * total * 0.35) return null // no dominant direction (organic scene)

        // ---- 2. vertical keystone: make the vertical lines parallel
        fun leanAfterRoll(s: Seg, roll: Double): Double {
            val t = Math.toRadians(roll)
            val c = kotlin.math.cos(t); val sn = kotlin.math.sin(t)
            val dx = s.x1 - s.x0; val dy = s.y1 - s.y0
            return Math.toDegrees(atan2(sn * dx + c * dy, c * dx - sn * dy))
        }
        for (s in segs) {
            var th = leanAfterRoll(s, best)
            while (th > 90) th -= 180
            while (th <= -90) th += 180
            s.vertical = abs(th) > 60
        }
        val verts = segs.filter { it.vertical }
        val ow = w.toFloat(); val oh = h.toFloat()
        fun cost(roll: Double, pv: Double): Double {
            val hm = Geometry.warp(ClipTransform(straighten = roll.toFloat(), perspV = pv.toFloat()), ow, oh)
            var sum = 0.0
            for (s in segs) {
                val a = Geometry.apply(hm, s.x0, s.y0)
                val b = Geometry.apply(hm, s.x1, s.y1)
                var th = Math.toDegrees(atan2(b[1] - a[1], b[0] - a[0]))
                while (th > 90) th -= 180
                while (th <= -90) th += 180
                val dev = if (s.vertical) th - 90 * Math.signum(th) else th
                sum += s.w * min(dev * dev, 9.0)
            }
            return sum
        }
        var pvBest: Double? = null
        val leftSide = verts.count { (it.x0 + it.x1) / 2 < -0.15 * w }
        val rightSide = verts.count { (it.x0 + it.x1) / 2 > 0.15 * w }
        if (verts.size >= 6 && leftSide >= 2 && rightSide >= 2) {
            val base = cost(best, 0.0)
            var bp = 0.0; var bc = base
            var p = -25.0
            while (p <= 25.0) { val cc = cost(best, p); if (cc < bc) { bc = cc; bp = p }; p += 0.5 }
            p = bp - 0.5
            val hi = bp + 0.5
            while (p <= hi) { val cc = cost(best, p); if (cc < bc) { bc = cc; bp = p }; p += 0.05 }
            if (abs(bp) >= 1.5 && bc < 0.6 * base) {
                // Re-level with the keystone in place.
                var br = best; var brc = bc
                var rr = best - 2.0
                while (rr <= best + 2.0) { val cc = cost(rr, bp); if (cc < brc) { brc = cc; br = rr }; rr += 0.05 }
                best = br
                pvBest = bp
            }
        }
        val roll = (Math.round(best * 10.0) / 10.0).toFloat().coerceIn(-Geometry.MAX_STRAIGHTEN, Geometry.MAX_STRAIGHTEN)
        val pv = pvBest?.let { (Math.round(it * 10.0) / 10.0).toFloat().coerceIn(-Geometry.MAX_PERSP, Geometry.MAX_PERSP) }
        return Result(roll, pv, segs.size)
    }
}
