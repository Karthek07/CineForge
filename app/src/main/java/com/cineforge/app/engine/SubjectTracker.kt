package com.cineforge.app.engine

import com.cineforge.app.safeIn
import android.content.Context
import android.net.Uri
import kotlinx.serialization.Serializable
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.video.Tracker
import org.opencv.video.TrackerMIL
import org.opencv.video.TrackerVit
import org.opencv.video.TrackerVit_Params
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A mask that follows a tracked subject. [offX]/[offY] = mask centre minus tracked box centre in
 * the movie frame (fractions of width / height, at the anchor frame, scaled with the subject when
 * [followSize]); [refH] = the subject's height in frame heights at the anchor frame.
 */
@Serializable
data class MaskTrackLink(
    val maskId: String,
    val data: String,
    val offX: Float = 0f,
    val offY: Float = 0f,
    val refH: Float = 0f,
    val followSize: Boolean = true,
)

/**
 * The subject's box in every frame, in display-oriented source coordinates (fractions of the
 * source width / height), plus the tracker's confidence.
 */
class BoxTrack(
    val timesUs: LongArray,
    val cx: FloatArray,
    val cy: FloatArray,
    val w: FloatArray,
    val h: FloatArray,
    val score: FloatArray,
) {
    val size: Int get() = timesUs.size

    fun indexAt(tUs: Long): Int {
        val t = timesUs
        if (t.isEmpty()) return -1
        if (tUs <= t[0]) return 0
        var lo = 0
        var hi = t.size - 1
        if (tUs >= t[hi]) return hi
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (t[mid] <= tUs) lo = mid else hi = mid
        }
        return if (tUs - t[lo] <= t[hi] - tUs) lo else hi
    }

    fun save(f: File) {
        f.parentFile?.mkdirs()
        DataOutputStream(f.outputStream().buffered()).use { o ->
            o.writeInt(MAGIC); o.writeInt(1); o.writeInt(size)
            for (i in 0 until size) {
                o.writeLong(timesUs[i]); o.writeFloat(cx[i]); o.writeFloat(cy[i]); o.writeFloat(w[i]); o.writeFloat(h[i]); o.writeFloat(score[i])
            }
        }
    }

    /**
     * Ready-to-use copy: frames where the tracker lost the subject are bridged from the nearest
     * confident frames, then a zero-phase Gaussian removes box jitter (position lightly, size more,
     * because a breathing box size reads as a pumping mask).
     */
    fun refined(minScore: Float = 0.2f): BoxTrack {
        val n = size
        if (n == 0) return this
        val good = BooleanArray(n) { score[it] >= minScore }
        if (good.none { it }) return this
        fun bridge(src: FloatArray): FloatArray {
            val out = src.copyOf()
            var last = -1
            for (i in 0 until n) {
                if (!good[i]) continue
                if (last == -1) for (j in 0 until i) out[j] = src[i]
                else if (i - last > 1) for (j in last + 1 until i) {
                    val f = (j - last).toFloat() / (i - last)
                    out[j] = src[last] + (src[i] - src[last]) * f
                }
                last = i
            }
            for (j in last + 1 until n) out[j] = src[last]
            return out
        }
        return BoxTrack(
            timesUs,
            gauss(bridge(cx), 1.3f), gauss(bridge(cy), 1.3f),
            gauss(bridge(w), 3.5f), gauss(bridge(h), 3.5f),
            score,
        )
    }

    companion object {
        private const val MAGIC = 0x54524B31 // "TRK1"

        fun load(f: File): BoxTrack? = runCatching {
            DataInputStream(f.inputStream().buffered()).use { i ->
                if (i.readInt() != MAGIC) return null
                i.readInt()
                val n = i.readInt()
                val t = LongArray(n); val x = FloatArray(n); val y = FloatArray(n)
                val w = FloatArray(n); val h = FloatArray(n); val s = FloatArray(n)
                for (k in 0 until n) {
                    t[k] = i.readLong(); x[k] = i.readFloat(); y[k] = i.readFloat(); w[k] = i.readFloat(); h[k] = i.readFloat(); s[k] = i.readFloat()
                }
                BoxTrack(t, x, y, w, h, s)
            }
        }.getOrNull()

        private fun gauss(v: FloatArray, sigma: Float): FloatArray {
            val r = (sigma * 3).roundToInt().coerceAtLeast(1)
            val k = FloatArray(2 * r + 1) { val d = (it - r).toFloat(); exp(-d * d / (2 * sigma * sigma)) }
            val out = FloatArray(v.size)
            for (i in v.indices) {
                var s = 0f
                var ws = 0f
                for (j in -r..r) {
                    val idx = i + j
                    if (idx < 0 || idx >= v.size) continue
                    s += v[idx] * k[j + r]; ws += k[j + r]
                }
                out[i] = s / ws
            }
            return out
        }
    }
}

/**
 * AI subject tracking. Uses OpenCV's ViT tracker (a vision-transformer, OSTrack-style, ~0.7 MB,
 * Apache-2.0, bundled in assets) on every frame, forwards from the anchor frame to the clip's end
 * and backwards to its start, so one box placed anywhere covers the whole clip. Falls back to the
 * classic MIL tracker if the model can't be loaded.
 */
object SubjectTracker {

    /**
     * Brings a lost tracker back. Keeps the subject's look at the anchor (grey, normalised) and,
     * after a few low-confidence frames, searches the whole frame for it at several sizes around
     * the last confident box (normalised cross-correlation on a half-size frame). A strong match
     * re-initialises the tracker there; otherwise the frames stay marked as lost and are bridged.
     */
    private class Reacquirer(anchor: Mat, r: Rect) {
        private val template: Mat = Mat().also { g ->
            val grey = Mat()
            Imgproc.cvtColor(anchor.submat(r), grey, Imgproc.COLOR_BGR2GRAY)
            grey.copyTo(g)
            grey.release()
        }
        var lastGood: Rect = r.clone()
        var lowRun = 0

        fun observe(score: Float, r: Rect) {
            if (score >= 0.35f) { lowRun = 0; lastGood = r.clone() } else lowRun++
        }

        /** Returns a new box when the subject is found again with confidence. */
        fun search(frame: Mat): Rect? {
            val grey = Mat()
            Imgproc.cvtColor(frame, grey, Imgproc.COLOR_BGR2GRAY)
            val small = Mat()
            Imgproc.resize(grey, small, Size(grey.cols() / 2.0, grey.rows() / 2.0), 0.0, 0.0, Imgproc.INTER_AREA)
            grey.release()
            var best: Rect? = null
            var bestVal = 0.58
            for (k in doubleArrayOf(0.75, 0.9, 1.0, 1.12, 1.3)) {
                val tw = (lastGood.width * k / 2).roundToInt()
                val th = (lastGood.height * k / 2).roundToInt()
                if (tw < 8 || th < 8 || tw >= small.cols() || th >= small.rows()) continue
                val t = Mat()
                Imgproc.resize(template, t, Size(tw.toDouble(), th.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
                val res = Mat()
                Imgproc.matchTemplate(small, t, res, Imgproc.TM_CCOEFF_NORMED)
                val mm = Core.minMaxLoc(res)
                if (mm.maxVal > bestVal) {
                    bestVal = mm.maxVal
                    best = Rect((mm.maxLoc.x * 2).roundToInt(), (mm.maxLoc.y * 2).roundToInt(), tw * 2, th * 2)
                }
                t.release(); res.release()
            }
            small.release()
            return best
        }

        fun release() = template.release()
    }

    /** Wraps a tracker with loss detection + re-acquisition. */
    private class Follower(private val context: Context, frame: Mat, r: Rect) {
        var tracker: Tracker = newTracker(context).first.also { it.init(frame, r) }
        private val re = Reacquirer(frame, r)

        fun update(f: Mat): Pair<Rect, Float> {
            val r = Rect()
            val ok = tracker.update(f, r)
            var score = scoreOf(tracker, ok)
            re.observe(score, r)
            if (re.lowRun >= 4) {
                re.search(f)?.let { found ->
                    val t = newTracker(context).first
                    t.init(f, found)
                    tracker = t
                    re.lowRun = 0
                    re.lastGood = found
                    return found to 0.5f
                }
                if (re.lowRun > 6) re.lowRun = 2 // search again every few frames, not every frame
            }
            if (score < 0.35f) score = min(score, 0.15f)
            return r to score
        }

        fun release() = re.release()
    }

    private const val TRACK_SIZE = 640
    private const val MODEL_ASSET = "models/vittrack.onnx"
    private const val CHUNK_US = 1_500_000L

    /** Copies the bundled model to private storage (DNN loads from a file path). */
    private fun modelPath(context: Context): String? {
        val f = File(context.filesDir, "models/vittrack.onnx")
        if (f.exists() && f.length() > 0) return f.absolutePath
        return runCatching {
            f.parentFile?.mkdirs()
            context.assets.open(MODEL_ASSET).use { input -> f.outputStream().use { input.copyTo(it) } }
            f.absolutePath
        }.getOrNull()
    }

    /** True when the AI model is available (otherwise the classic tracker is used). */
    fun hasAiModel(context: Context): Boolean = runCatching { context.assets.open(MODEL_ASSET).close(); true }.getOrDefault(false)

    private fun newTracker(context: Context): Pair<Tracker, Boolean> {
        val path = modelPath(context)
        if (path != null) {
            runCatching {
                val p = TrackerVit_Params()
                p.set_net(path)
                return TrackerVit.create(p) to true
            }
        }
        return TrackerMIL.create() to false
    }

    private fun scoreOf(t: Tracker, ok: Boolean): Float = when {
        !ok -> 0f
        t is TrackerVit -> t.getTrackingScore()
        else -> 1f
    }

    /**
     * Tracks the subject in box ([cx], [cy], [w], [h] as fractions of the display-oriented frame)
     * at source time [anchorUs] across [startUs]..[endUs].
     */
    fun track(
        context: Context,
        uri: Uri,
        startUs: Long,
        endUs: Long,
        anchorUs: Long,
        cx: Float, cy: Float, w: Float, h: Float,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ): BoxTrack {
        check(OpenCVLoader.initLocal()) { "OpenCV failed to load" }
        val times = ArrayList<Long>(); val bx = ArrayList<Float>(); val by = ArrayList<Float>()
        val bw = ArrayList<Float>(); val bh = ArrayList<Float>(); val bs = ArrayList<Float>()
        val total = max(1L, endUs - startUs).toFloat()
        var fwdDone = 0L
        var backDone = 0L
        fun progress() = onProgress(((fwdDone + backDone) / total).coerceIn(0f, 0.99f))
        fun record(pts: Long, r: Rect, fw: Int, fh: Int, score: Float) {
            times.add(pts)
            bx.add(((r.x + r.width / 2.0) / fw).toFloat()); by.add(((r.y + r.height / 2.0) / fh).toFloat())
            bw.add((r.width.toDouble() / fw).toFloat()); bh.add((r.height.toDouble() / fh).toFloat())
            bs.add(score)
        }
        fun initRect(f: Mat): Rect {
            val fw = f.cols(); val fh = f.rows()
            val rw = (w * fw).roundToInt().safeIn(8, fw)
            val rh = (h * fh).roundToInt().safeIn(8, fh)
            val x = ((cx * fw) - rw / 2f).roundToInt().safeIn(0, fw - rw)
            val y = ((cy * fh) - rh / 2f).roundToInt().safeIn(0, fh - rh)
            return Rect(x, y, rw, rh)
        }

        // Forward: anchor → end. The first decoded frame at/after the anchor initialises the tracker.
        var anchorFrame: Mat? = null
        var anchorPts = anchorUs
        try {
            var fwd: Follower? = null
            VideoFrames.decode(context, uri, anchorUs, endUs, TRACK_SIZE, color = true, isCancelled = isCancelled) { pts, f ->
                try {
                    if (pts < anchorUs - 40_000) return@decode
                    val r: Rect
                    val score: Float
                    if (fwd == null) {
                        r = initRect(f)
                        fwd = Follower(context, f, r)
                        score = 1f
                        anchorFrame = f.clone()
                        anchorPts = pts
                    } else {
                        val (rr, sc) = fwd!!.update(f)
                        r = rr; score = sc
                    }
                    record(pts, r, f.cols(), f.rows(), score)
                    fwdDone = pts - anchorUs
                    progress()
                } finally {
                    f.release()
                }
            }
            fwd?.release()

            // Backward: decode chunks before the anchor and track them in reverse.
            val a = anchorFrame
            if (a != null && anchorPts > startUs + 1_000) {
                val back = Follower(context, a, initRect(a))
                var chunkEnd = anchorPts
                while (chunkEnd > startUs + 1_000) {
                    if (isCancelled()) throw VideoFrames.Cancelled()
                    val chunkStart = max(startUs, chunkEnd - CHUNK_US)
                    val frames = ArrayList<Pair<Long, Mat>>()
                    try {
                        VideoFrames.decode(context, uri, chunkStart, chunkEnd, TRACK_SIZE, color = true, isCancelled = isCancelled) { pts, f ->
                            if (pts < chunkEnd - 500) frames.add(pts to f) else f.release()
                        }
                        frames.sortByDescending { it.first }
                        for ((pts, f) in frames) {
                            val (r, sc) = back.update(f)
                            record(pts, r, f.cols(), f.rows(), sc)
                            backDone = anchorPts - pts
                            progress()
                        }
                    } finally {
                        frames.forEach { it.second.release() }
                    }
                    chunkEnd = chunkStart
                }
                back.release()
            }
        } finally {
            anchorFrame?.release()
        }
        val order = times.indices.sortedBy { times[it] }.distinctBy { times[it] }
        return BoxTrack(
            LongArray(order.size) { times[order[it]] },
            FloatArray(order.size) { bx[order[it]] }, FloatArray(order.size) { by[order[it]] },
            FloatArray(order.size) { bw[order[it]] }, FloatArray(order.size) { bh[order[it]] },
            FloatArray(order.size) { min(1f, bs[order[it]]) },
        )
    }
}
