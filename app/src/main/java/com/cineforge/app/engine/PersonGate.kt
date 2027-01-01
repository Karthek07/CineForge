package com.cineforge.app.engine

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The cut-out model finds everybody. This keeps the main person (and people about as big and as sharp, like friends side by side)
 * and leaves out strangers further back, the same ones through the whole clip. Works on a small copy; one per clip, frames in order.
 */
class PersonGate {
    private var keep: Mat? = null; private var drop: Mat? = null

    /** [a] = the cut-out (8 bit, one channel, changed in place), [gray] = the picture in grey, any size. */
    fun apply(a: Mat, gray: Mat) {
        val k = 240.0 / max(a.cols(), a.rows()); val w = (a.cols() * k).roundToInt().coerceAtLeast(8); val h = (a.rows() * k).roundToInt().coerceAtLeast(8); val size = Size(w.toDouble(), h.toDouble())
        val bin = Mat(); val q = Mat(); Imgproc.resize(a, q, size, 0.0, 0.0, Imgproc.INTER_AREA); Imgproc.threshold(q, bin, 127.0, 1.0, Imgproc.THRESH_BINARY)
        val lab = Mat(); val st = Mat(); val ce = Mat(); val n = Imgproc.connectedComponentsWithStats(bin, lab, st, ce, 8, CvType.CV_32S)
        val l = IntArray(w * h); lab.get(0, 0, l); val area = IntArray(n) { st.get(it, 4)[0].toInt() }; val mid = DoubleArray(n) { ce.get(it, 0)[0] / w }
        q.release(); bin.release(); lab.release(); st.release(); ce.release()
        val ok = (1 until n).filter { area[it] > 12 }; if (ok.isEmpty()) return
        // How sharp each of them is: people out of focus are background.
        val g2 = Mat(); Imgproc.resize(gray, g2, Size(w * 2.0, h * 2.0), 0.0, 0.0, Imgproc.INTER_AREA); val e = Mat(); Imgproc.Laplacian(g2, e, CvType.CV_32F); Core.absdiff(e, Scalar(0.0), e); val e2 = Mat(); Imgproc.resize(e, e2, size, 0.0, 0.0, Imgproc.INTER_AREA)
        val ed = FloatArray(w * h); e2.get(0, 0, ed); g2.release(); e.release(); e2.release()
        fun sharp(i: Int): Float { val v = FloatArray(area[i]); var c = 0; for (p in l.indices) if (l[p] == i) v[c++] = ed[p]; v.sort(); return v[(v.size * 0.8f).toInt().coerceAtMost(v.size - 1)] }
        fun bytes(m: Mat?) = m?.takeIf { it.cols() == w && it.rows() == h }?.let { ByteArray(w * h).also { b -> it.get(0, 0, b) } }
        val k0 = bytes(keep); val d0 = bytes(drop); val kk = IntArray(n); val dd = IntArray(n); for (p in l.indices) { if (k0 != null && k0[p].toInt() != 0) kk[l[p]]++; if (d0 != null && d0[p].toInt() != 0) dd[l[p]]++ }
        val top = ok.maxByOrNull { area[it] * (1.0 - 1.2 * abs(mid[it] - 0.5)) * (if (kk[it] > 0.3 * area[it]) 3 else 1) }!!; val ts = sharp(top)
        val nk = ByteArray(w * h); val nd = ByteArray(w * h); var any = false
        // A hand, a foot, a hat: pieces close to the main person belong to them, however small.
        val near by lazy { val one = ByteArray(w * h) { if (l[it] == top) 1 else 0 }; val m = Mat(h, w, CvType.CV_8U); m.put(0, 0, one); away(m).also { m.release() } }
        fun close(i: Int): Boolean { if (area[i] > 0.3 * area[top]) return false; var d = Float.MAX_VALUE; for (p in l.indices) if (l[p] == i && near[p] < d) d = near[p]; return d < w * 0.06f && sharp(i) > 0.6f * ts }
        for (i in ok) {
            val both = kk[i] > 0.15 * area[i] && dd[i] > 0.15 * area[i]
            if (both) {
                // Two that touch now: everybody keeps the part that was nearer before.
                val dk = away(keep!!); val dr = away(drop!!); for (p in l.indices) if (l[p] == i) { if (dk[p] <= dr[p]) nk[p] = 1 else { nd[p] = 1; any = true } }; continue
            }
            val stay = i == top || kk[i] > 0.2 * area[i] || dd[i] == 0 && close(i) || !(dd[i] > 0.2 * area[i] && area[i] < 0.8 * area[top]) && (area[i] > 0.5 * area[top] && sharp(i) > 0.45f * ts || area[i] > 0.28 * area[top] && sharp(i) > 0.8f * ts)
            for (p in l.indices) if (l[p] == i) { if (stay) nk[p] = 1 else { nd[p] = 1; any = true } }
        }
        fun mat(b: ByteArray) = Mat(h, w, CvType.CV_8U).also { it.put(0, 0, b) }
        keep?.release(); drop?.release(); keep = mat(nk); drop = mat(nd)
        // Everything near the ones who stay is theirs (hair, a hand), as long as it isn't nearer to somebody else.
        val dk = away(keep!!); val dr = if (any) away(drop!!) else null; val reach = w * 0.05f
        val gate = Mat(h, w, CvType.CV_32F); gate.put(0, 0, FloatArray(w * h) { if (dk[it] < reach && (dr == null || dk[it] <= dr[it])) 1f else 0f })
        Imgproc.GaussianBlur(gate, gate, Size(0.0, 0.0), 1.2); val big = Mat(); Imgproc.resize(gate, big, a.size(), 0.0, 0.0, Imgproc.INTER_LINEAR); gate.release()
        val f = Mat(); a.convertTo(f, CvType.CV_32F); Core.multiply(f, big, f); f.convertTo(a, CvType.CV_8U); f.release(); big.release()
    }

    /** Distance of every pixel to the nearest marked one. */
    private fun away(m: Mat): FloatArray { val i = Mat(); Core.subtract(Mat.ones(m.size(), CvType.CV_8U), m, i); val d = Mat(); Imgproc.distanceTransform(i, d, Imgproc.DIST_L2, 5); val o = FloatArray(m.rows() * m.cols()); d.get(0, 0, o); i.release(); d.release(); return o }

    fun release() { keep?.release(); drop?.release(); keep = null; drop = null }
}
