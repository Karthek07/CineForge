package com.cineforge.app.engine

import com.cineforge.app.safeIn
import android.content.Context
import android.graphics.ImageFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.serialization.Serializable
import org.opencv.android.OpenCVLoader
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// ================================================================== settings (stored on the clip)

/**
 * Stabilization of one clip. [data] is the sidecar file with the analysed camera motion
 * (filesDir/stab), [rangeStartMs]..[rangeEndMs] the source range it covers.
 */
@Serializable
data class StabSettings(
    val mode: Int = MODE_SMOOTH,
    /** Smooth mode: 0 = light, 1 = gimbal-like glide. */
    val strength: Float = 0.6f,
    /** Fraction of the frame given up as a safety margin (the picture is zoomed by 1/(1-crop)). */
    val crop: Float = 0.08f,
    val data: String? = null,
    val rangeStartMs: Long = 0L,
    val rangeEndMs: Long = 0L,
    /** Horizon lock: cancel all camera roll so the horizon stays level (zooms in as much as the roll needs). */
    val horizonLock: Boolean = false,
) {
    val active: Boolean get() = mode != MODE_OFF && data != null

    companion object {
        const val MODE_OFF = 0
        const val MODE_SMOOTH = 1
        const val MODE_LOCKED = 2
        const val CROP_MIN = 0.02f
        const val CROP_MAX = 0.25f
    }
}

// ================================================================== analysed motion

/**
 * Frame-to-frame camera motion of a clip in display orientation. For frame i (i ≥ 1): the motion
 * of the frame centre [dx]/[dy] (in frame heights), rotation [da] (radians, clockwise on screen)
 * and log-scale [ds], from frame i-1 to frame i. Frame 0 has zeros.
 */
class StabData(
    val timesUs: LongArray,
    val dx: FloatArray,
    val dy: FloatArray,
    val da: FloatArray,
    val ds: FloatArray,
    /** Display width / height of the analysed video. */
    val aspect: Float,
) {
    val size: Int get() = timesUs.size
    val fps: Float
        get() = if (size < 2) 30f else ((size - 1) * 1_000_000.0 / max(1L, timesUs.last() - timesUs.first())).toFloat()

    fun save(f: File) {
        f.parentFile?.mkdirs()
        DataOutputStream(f.outputStream().buffered()).use { o ->
            o.writeInt(MAGIC); o.writeInt(1); o.writeInt(size); o.writeFloat(aspect)
            for (i in 0 until size) {
                o.writeLong(timesUs[i]); o.writeFloat(dx[i]); o.writeFloat(dy[i]); o.writeFloat(da[i]); o.writeFloat(ds[i])
            }
        }
    }

    companion object {
        private const val MAGIC = 0x53544142 // "STAB"

        fun load(f: File): StabData? = runCatching {
            DataInputStream(f.inputStream().buffered()).use { i ->
                if (i.readInt() != MAGIC) return null
                i.readInt()
                val n = i.readInt()
                val aspect = i.readFloat()
                val t = LongArray(n); val x = FloatArray(n); val y = FloatArray(n); val a = FloatArray(n); val s = FloatArray(n)
                for (k in 0 until n) { t[k] = i.readLong(); x[k] = i.readFloat(); y[k] = i.readFloat(); a[k] = i.readFloat(); s[k] = i.readFloat() }
                StabData(t, x, y, a, s, aspect)
            }
        }.getOrNull()
    }
}

/** Per-frame correction, ready for the GPU: shift (frame heights), rotation, log-scale, zoom. */
class StabTrack(
    val timesUs: LongArray,
    val cx: FloatArray,
    val cy: FloatArray,
    val ca: FloatArray,
    val cs: FloatArray,
    val zoom: Float,
) {
    /** Index of the analysed frame nearest to source time [tUs] (frames are matched exactly, never blended). */
    fun indexAt(tUs: Long): Int {
        val t = timesUs
        if (t.isEmpty()) return -1
        var lo = 0
        var hi = t.size - 1
        if (tUs <= t[0]) return 0
        if (tUs >= t[hi]) return hi
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (t[mid] <= tUs) lo = mid else hi = mid
        }
        return if (tUs - t[lo] <= t[hi] - tUs) lo else hi
    }
}

// ================================================================== analysis

object StabAnalyzer {

    /** Long side of the tracking image. 640 px keeps sub-pixel LK accurate and is fast. */
    private const val TRACK_SIZE = 640

    class Cancelled : Exception()

    /**
     * Decodes every frame of [uri] between [startUs] and [endUs] with the hardware decoder, tracks
     * corners frame to frame (Shi–Tomasi + pyramidal Lucas–Kanade with a forward–backward check)
     * and fits a RANSAC similarity per frame, so moving subjects don't drag the estimate.
     */
    fun analyze(
        context: Context,
        uri: Uri,
        startUs: Long,
        endUs: Long,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ): StabData {
        check(OpenCVLoader.initLocal()) { "OpenCV failed to load" }
        val times = ArrayList<Long>()
        val mx = ArrayList<Float>(); val my = ArrayList<Float>(); val ma = ArrayList<Float>(); val ms = ArrayList<Float>()
        var prev: Mat? = null
        var aspect = 16f / 9f
        val span = max(1L, endUs - startUs).toFloat()
        try {
            VideoFrames.decode(context, uri, startUs, endUs, TRACK_SIZE, color = false, isCancelled = isCancelled) { pts, gray ->
                aspect = gray.cols().toFloat() / gray.rows()
                val p = prev
                val m = if (p == null) floatArrayOf(0f, 0f, 0f, 0f) else estimate(p, gray)
                times.add(pts); mx.add(m[0]); my.add(m[1]); ma.add(m[2]); ms.add(m[3])
                p?.release()
                prev = gray
                onProgress(((pts - startUs) / span).coerceIn(0f, 1f))
            }
        } catch (e: VideoFrames.Cancelled) {
            throw Cancelled()
        } finally {
            prev?.release()
        }
        // Decoders can emit frames slightly out of order around B-frames: sort by time.
        val order = times.indices.sortedBy { times[it] }
        return StabData(
            LongArray(order.size) { times[order[it]] },
            FloatArray(order.size) { mx[order[it]] },
            FloatArray(order.size) { my[order[it]] },
            FloatArray(order.size) { ma[order[it]] },
            FloatArray(order.size) { ms[order[it]] },
            aspect,
        )
    }

    /** Similarity motion prev → cur as centre motion (dx, dy in frame heights), rotation, log-scale. */
    private fun estimate(prev: Mat, cur: Mat): FloatArray {
        val none = floatArrayOf(0f, 0f, 0f, 0f)
        val h = prev.rows().toDouble()
        val corners = MatOfPoint()
        val p0 = MatOfPoint2f(); val p1 = MatOfPoint2f(); val back = MatOfPoint2f()
        val st = MatOfByte(); val st2 = MatOfByte(); val err = MatOfFloat(); val err2 = MatOfFloat()
        val from = MatOfPoint2f(); val to = MatOfPoint2f(); val inliers = Mat()
        var model: Mat? = null
        try {
            Imgproc.goodFeaturesToTrack(prev, corners, 400, 0.01, 10.0)
            if (corners.rows() < 12) return none
            p0.fromArray(*corners.toArray().map { Point(it.x, it.y) }.toTypedArray())
            val win = org.opencv.core.Size(21.0, 21.0)
            Video.calcOpticalFlowPyrLK(prev, cur, p0, p1, st, err, win, 3)
            Video.calcOpticalFlowPyrLK(cur, prev, p1, back, st2, err2, win, 3)
            val a = p0.toArray(); val b = p1.toArray(); val c = back.toArray()
            val s1 = st.toArray(); val s2 = st2.toArray()
            val fa = ArrayList<Point>(); val fb = ArrayList<Point>()
            for (i in a.indices) {
                // Forward–backward consistency: the point must track back to where it started.
                if (s1[i].toInt() == 1 && s2[i].toInt() == 1 && hypot(a[i].x - c[i].x, a[i].y - c[i].y) < 0.7) {
                    fa.add(a[i]); fb.add(b[i])
                }
            }
            if (fa.size < 10) return none
            from.fromList(fa); to.fromList(fb)
            model = Calib3d.estimateAffinePartial2D(from, to, inliers, Calib3d.RANSAC, 1.5)
            if (model == null || model.empty() || Core.countNonZero(inliers) < 8) return none
            val m00 = model.get(0, 0)[0]; val m01 = model.get(0, 1)[0]; val m02 = model.get(0, 2)[0]
            val m10 = model.get(1, 0)[0]; val m11 = model.get(1, 1)[0]; val m12 = model.get(1, 2)[0]
            val cx = prev.cols() / 2.0
            val cy = prev.rows() / 2.0
            val dx = (m00 * cx + m01 * cy + m02 - cx) / h
            val dy = (m10 * cx + m11 * cy + m12 - cy) / h
            val da = atan2(m10, m00)
            val ds = ln(hypot(m00, m10))
            // A scene cut or a whip pan: don't let one bad frame throw the path off.
            if (abs(dx) > 0.3 || abs(dy) > 0.3 || abs(da) > 0.35 || abs(ds) > 0.2) return none
            return floatArrayOf(dx.toFloat(), dy.toFloat(), da.toFloat(), ds.toFloat())
        } finally {
            listOf(corners, p0, p1, back, st, st2, err, err2, from, to, inliers).forEach { it.release() }
            model?.release()
        }
    }
}

// ================================================================== smoothing

object StabSmoother {

    /**
     * Builds the per-frame correction. The camera path is smoothed by minimising
     *   Σ wᵢ(pᵢ − cᵢ)² + λ₁ Σ (Δp)² + λ₂ Σ (Δ²p)²
     * (a quadratic version of the L1-optimal path of Grundmann et al.: λ₁ favours a still camera,
     * λ₂ a constant-velocity glide) under the hard constraint that the correction never leaves the
     * crop margin, enforced by iterative reweighting and a final per-frame corner check, so the
     * picture never shows black edges.
     */
    fun build(d: StabData, s: StabSettings): StabTrack {
        val n = d.size
        val crop = s.crop.coerceIn(StabSettings.CROP_MIN, StabSettings.CROP_MAX)
        val zoom = 1f / (1f - crop)
        if (n < 3) return StabTrack(d.timesUs, FloatArray(n), FloatArray(n), FloatArray(n), FloatArray(n), zoom)
        val aspect = d.aspect.toDouble()
        val fps = d.fps.toDouble().coerceIn(1.0, 240.0)

        fun cum(v: FloatArray) = DoubleArray(n).also { c -> for (i in 1 until n) c[i] = c[i - 1] + v[i] }
        val cx = cum(d.dx); val cy = cum(d.dy); val ca = cum(d.da); val cs = cum(d.ds)

        val (l1, l2) = when (s.mode) {
            StabSettings.MODE_LOCKED -> 1e8 to 0.0
            else -> {
                // Cut-off period from 0.25 s (light) to 3.25 s (gimbal glide).
                val period = (0.25 + 3.0 * s.strength.coerceIn(0f, 1f)) * fps
                val k = period / (2 * Math.PI)
                0.05 * k * k to k * k * k * k
            }
        }
        val halfDiag = sqrt(aspect * aspect + 1.0) / 2.0
        val bx = 0.8 * aspect * crop / 2.0
        val by = 0.8 * crop / 2.0
        val ba = 0.45 * (crop / 2.0) / halfDiag
        val bs = ln(1.0 + crop * 0.3)

        val px = solve(cx, l1, l2, bx)
        val py = solve(cy, l1, l2, by)
        val pa = solve(ca, l1, l2, ba)
        val ps = solve(cs, l1, l2, bs)

        // Horizon lock: the roll is cancelled completely (relative to the first frame) and the zoom
        // grows to whatever the largest roll needs, so no corner ever shows.
        val lock = s.horizonLock
        var z = zoom.toDouble()
        if (lock) {
            val maxA = ca.maxOf { kotlin.math.abs(it) }.coerceAtMost(0.35)
            z = maxOf(z, (kotlin.math.cos(maxA) + aspect.coerceAtLeast(1.0 / aspect) * kotlin.math.sin(maxA)) / (1.0 - crop)).coerceAtMost(1.8)
        }
        val ox = FloatArray(n); val oy = FloatArray(n); val oa = FloatArray(n); val os = FloatArray(n)
        for (i in 0 until n) {
            var f = 1.0
            fun fits(k: Double) = cornersInside(
                (px[i] - cx[i]) * k, (py[i] - cy[i]) * k, if (lock) -ca[i] else (pa[i] - ca[i]) * k, (ps[i] - cs[i]) * k, aspect, z,
            )
            if (!fits(1.0)) {
                var lo = 0.0
                var hi = 1.0
                repeat(12) { val mid = (lo + hi) / 2; if (fits(mid)) lo = mid else hi = mid }
                f = lo
            }
            ox[i] = ((px[i] - cx[i]) * f).toFloat()
            oy[i] = ((py[i] - cy[i]) * f).toFloat()
            oa[i] = if (lock) (-ca[i]).toFloat() else ((pa[i] - ca[i]) * f).toFloat()
            os[i] = ((ps[i] - cs[i]) * f).toFloat()
        }
        return StabTrack(d.timesUs, ox, oy, oa, os, z.toFloat())
    }

    /** True when the zoomed, corrected viewport still lies inside the source frame. */
    private fun cornersInside(dx: Double, dy: Double, da: Double, ds: Double, aspect: Double, zoom: Double): Boolean {
        // Inverse of C(s) = Cc + Z·(e^ds·R(da)·(s − Cc) + d), in frame-height units centred on Cc.
        val c = cos(da); val sn = sin(da); val k = exp(-ds)
        val hw = aspect / 2.0
        for (sx in doubleArrayOf(-hw, hw)) for (sy in doubleArrayOf(-0.5, 0.5)) {
            val ux = sx / zoom - dx
            val uy = sy / zoom - dy
            val x = k * (c * ux + sn * uy)
            val y = k * (-sn * ux + c * uy)
            if (abs(x) > hw + 1e-6 || abs(y) > 0.5 + 1e-6) return false
        }
        return true
    }

    /** Constrained smoothing of one channel: banded Cholesky solves with reweighting at violations. */
    private fun solve(c: DoubleArray, l1: Double, l2: Double, bound: Double): DoubleArray {
        val n = c.size
        val w = DoubleArray(n) { 1.0 }
        var p = c.copyOf()
        for (iter in 0 until 16) {
            p = solveBanded(c, w, l1, l2)
            var violated = false
            for (i in 0 until n) {
                if (abs(p[i] - c[i]) > bound) { w[i] = min(w[i] * 8.0, 1e12); violated = true }
            }
            if (!violated) break
        }
        for (i in 0 until n) p[i] = p[i].safeIn(c[i] - bound, c[i] + bound)
        return p
    }

    /** Solves (W + λ₁D₁ᵀD₁ + λ₂D₂ᵀD₂) p = W c with a pentadiagonal Cholesky factorisation. */
    private fun solveBanded(c: DoubleArray, w: DoubleArray, l1: Double, l2: Double): DoubleArray {
        val n = c.size
        val a0 = DoubleArray(n) { w[it] }
        val a1 = DoubleArray(n)
        val a2 = DoubleArray(n)
        for (i in 0 until n - 1) { a0[i] += l1; a0[i + 1] += l1; a1[i] -= l1 }
        for (i in 0 until n - 2) {
            a0[i] += l2; a0[i + 1] += 4 * l2; a0[i + 2] += l2
            a1[i] -= 2 * l2; a1[i + 1] -= 2 * l2
            a2[i] += l2
        }
        val d0 = DoubleArray(n); val d1 = DoubleArray(n); val d2 = DoubleArray(n)
        for (i in 0 until n) {
            d2[i] = if (i >= 2) a2[i - 2] / d0[i - 2] else 0.0
            d1[i] = if (i >= 1) (a1[i - 1] - d2[i] * d1[i - 1]) / d0[i - 1] else 0.0
            d0[i] = sqrt(max(1e-12, a0[i] - d1[i] * d1[i] - d2[i] * d2[i]))
        }
        val y = DoubleArray(n)
        for (i in 0 until n) {
            var v = w[i] * c[i]
            if (i >= 1) v -= d1[i] * y[i - 1]
            if (i >= 2) v -= d2[i] * y[i - 2]
            y[i] = v / d0[i]
        }
        val x = DoubleArray(n)
        for (i in n - 1 downTo 0) {
            var v = y[i]
            if (i + 1 < n) v -= d1[i + 1] * x[i + 1]
            if (i + 2 < n) v -= d2[i + 2] * x[i + 2]
            x[i] = v / d0[i]
        }
        return x
    }
}
