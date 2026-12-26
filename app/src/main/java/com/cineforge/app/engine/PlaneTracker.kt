package com.cineforge.app.engine

import android.content.Context
import android.net.Uri
import com.cineforge.app.model.PlaneTrack
import org.opencv.android.OpenCVLoader
import org.opencv.calib3d.Calib3d
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import kotlin.math.hypot
import kotlin.math.max

/**
 * Planar (surface) tracking for 3D titles: corners on the dominant surface (wall, ground, the
 * landscape of a drone shot) tracked frame to frame with Lucas-Kanade, a RANSAC homography per step,
 * chained. Result: per frame, where each point of the first frame's surface has moved (normalised
 * 0..1 frame coordinates), so a title placed on it sticks with real perspective.
 */
object PlaneTracker {
    class Cancelled : Exception()

    /** [compOf] turns a source timestamp into composition µs. Region (x0, y0, x1, y1, 0..1) = where to look for the surface. */
    fun track(ctx: Context, uri: Uri, fromUs: Long, toUs: Long, region: FloatArray, compOf: (Long) -> Long,
              onProgress: (Float) -> Unit, isCancelled: () -> Boolean): PlaneTrack {
        check(OpenCVLoader.initLocal())
        val times = ArrayList<Long>()
        val hs = ArrayList<DoubleArray>()
        var prev: Mat? = null
        var pts: MatOfPoint2f? = null
        var acc = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)   // frame0 px → frame t px
        var w = 1.0; var h = 1.0
        val span = max(1L, toUs - fromUs).toFloat()
        try {
            VideoFrames.decode(ctx, uri, fromUs, toUs, 960, color = false, isCancelled = isCancelled) { t, gray ->
                w = gray.cols().toDouble(); h = gray.rows().toDouble()
                val p = prev
                if (p != null) {
                    val step = homography(p, gray, pts, region, acc, w, h)
                    if (step != null) acc = Geometry.mul(step.first, acc)
                    pts?.release(); pts = step?.second
                }
                // Normalised: N · acc · N⁻¹ with N = diag(1/w, 1/h, 1).
                val n = doubleArrayOf(acc[0], acc[1] * h / w, acc[2] / w, acc[3] * w / h, acc[4], acc[5] / h, acc[6] * w, acc[7] * h, acc[8])
                times.add(compOf(t)); hs.add(n)
                p?.release()
                prev = gray
                onProgress(((t - fromUs) / span).coerceIn(0f, 1f))
            }
        } catch (e: VideoFrames.Cancelled) {
            throw Cancelled()
        } finally { prev?.release(); pts?.release() }
        val order = times.indices.sortedBy { times[it] }
        return PlaneTrack(order.map { times[it] }, order.flatMap { i -> hs[i].map { (it / hs[i][8]).toFloat() } })
    }

    /** prev → cur homography (px), using the surface points carried over (re-detected when they run low). */
    private fun homography(prev: Mat, cur: Mat, carried: MatOfPoint2f?, region: FloatArray, acc: DoubleArray, w: Double, h: Double): Pair<DoubleArray, MatOfPoint2f>? {
        var p0 = carried
        if (p0 == null || p0.rows() < 60) {
            // Look for corners inside the region as it is now (the first frame's region carried by acc).
            val mask = Mat.zeros(prev.size(), org.opencv.core.CvType.CV_8UC1)
            val q = listOf(region[0] to region[1], region[2] to region[1], region[2] to region[3], region[0] to region[3]).map { (x, y) ->
                val v = Geometry.apply(acc, x * w, y * h); Point(v[0], v[1])
            }
            Imgproc.fillConvexPoly(mask, MatOfPoint(*q.toTypedArray()), org.opencv.core.Scalar(255.0))
            val corners = MatOfPoint()
            Imgproc.goodFeaturesToTrack(prev, corners, 500, 0.01, 8.0, mask)
            mask.release()
            if (corners.rows() < 12) { corners.release(); return null }
            p0?.release()
            p0 = MatOfPoint2f(*corners.toArray().map { Point(it.x, it.y) }.toTypedArray())
            corners.release()
        }
        val p1 = MatOfPoint2f(); val back = MatOfPoint2f()
        val st = MatOfByte(); val st2 = MatOfByte(); val err = MatOfFloat(); val err2 = MatOfFloat()
        val win = org.opencv.core.Size(21.0, 21.0)
        try {
            Video.calcOpticalFlowPyrLK(prev, cur, p0, p1, st, err, win, 3)
            Video.calcOpticalFlowPyrLK(cur, prev, p1, back, st2, err2, win, 3)
            val a = p0.toArray(); val b = p1.toArray(); val c = back.toArray()
            val s1 = st.toArray(); val s2 = st2.toArray()
            val fa = ArrayList<Point>(); val fb = ArrayList<Point>()
            for (i in a.indices) if (s1[i].toInt() == 1 && s2[i].toInt() == 1 && hypot(a[i].x - c[i].x, a[i].y - c[i].y) < 0.8) { fa.add(a[i]); fb.add(b[i]) }
            if (fa.size < 12) return null
            val from = MatOfPoint2f(*fa.toTypedArray()); val to = MatOfPoint2f(*fb.toTypedArray())
            val inl = Mat()
            val hm = Calib3d.findHomography(from, to, Calib3d.RANSAC, 2.0, inl)
            from.release(); to.release()
            if (hm == null || hm.empty()) { inl.release(); return null }
            val m = DoubleArray(9) { hm.get(it / 3, it % 3)[0] }
            hm.release()
            // Keep only the inliers as next frame's points (they're on the surface).
            val keep = ArrayList<Point>()
            for (i in fb.indices) if (inl.get(i, 0)[0] != 0.0) keep.add(fb[i])
            inl.release()
            if (keep.size < 10) return null
            return m to MatOfPoint2f(*keep.toTypedArray())
        } finally {
            listOf(p1, back, st, st2, err, err2).forEach { it.release() }
            if (p0 !== carried) p0?.release()
        }
    }

    /** Frame0 → frame-at-[compUs] homography (normalised coords), interpolated between frames; null outside the track. */
    fun at(pl: PlaneTrack, compUs: Long): DoubleArray? {
        val t = pl.times
        if (t.isEmpty() || pl.h.size < t.size * 9) return null
        if (compUs <= t.first()) return DoubleArray(9) { pl.h[it].toDouble() }
        if (compUs >= t.last()) return DoubleArray(9) { pl.h[(t.size - 1) * 9 + it].toDouble() }
        var lo = 0; var hi = t.size - 1
        while (hi - lo > 1) { val mid = (lo + hi) / 2; if (t[mid] <= compUs) lo = mid else hi = mid }
        val k = ((compUs - t[lo]).toDouble() / max(1L, t[hi] - t[lo])).coerceIn(0.0, 1.0)
        return DoubleArray(9) { pl.h[lo * 9 + it] * (1 - k) + pl.h[hi * 9 + it] * k }
    }
}
