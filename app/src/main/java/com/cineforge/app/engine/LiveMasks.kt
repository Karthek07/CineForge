package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.video.DISOpticalFlow
import kotlin.math.max
import kotlin.math.min
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * AI masks that follow motion in videos. Each frame the grade pass hands over a small copy of the
 * picture. People come from video matting (hair, motion blur), the sky and a tapped object from Segment
 * Anything (the object's box is tracked through the clip beforehand), the main subject from whichever
 * fits. Edges are refined against the picture. Results are [size]×[size] coverage maps in frame space,
 * top row first. The heavy models run about 5 times a second; optical flow carries the shape in between and
 * every frame gets its own exact edges.
 *
 * Live preview: work runs on a background thread and the newest result is used (a few updates per
 * second). Export: every frame is computed before it is graded.
 */
class LiveMasks(private val ctx: Context) {
    companion object {
        /** Side of the coverage maps: the live preview stays light, the export is sharp enough for 4K. */
        const val N_LIVE = 512
        const val N_EXPORT = 1024
        private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "live-masks").apply { priority = Thread.NORM_PRIORITY - 1 } }
        private fun ai(t: MaskType) = t == MaskType.SUBJECT || t == MaskType.OBJECT || t == MaskType.PEOPLE || t == MaskType.AISKY

        /**
         * Live slots: 0..3 = the masks (AI types without a stored raster), 4..7 = their second parts
         * (Add / Subtract an AI subject, people or sky).
         */
        /** Frames analysed by exports so far (progress for slow phones and tests). */
        @Volatile var exported = 0L

        fun liveSlots(masks: List<Mask>): BooleanArray = BooleanArray(8) { k ->
            val m = masks.getOrNull(k % 4)
            if (m == null) false
            else if (k < 4) m.raster == null && ai(m.kind)
            else m.partMode != 0 && m.partRaster == null && ai(MaskType.of(m.partType)) && MaskType.of(m.partType) != MaskType.OBJECT
        }
    }

    private val prev = arrayOfNulls<FloatArray>(8)
    private var prevKey = arrayOfNulls<String>(8)
    private var lostFor = IntArray(8)
    private var matting: Matting? = null
    private var isPerson = false
    private var lastPts = Long.MIN_VALUE
    private var lastSig = 0L
    /** When the full model last ran per slot; in between, the shape is carried along by optical flow. */
    private val fullAt = LongArray(8) { Long.MIN_VALUE }
    private var prevGray: Mat? = null
    private val dis by lazy { DISOpticalFlow.create(DISOpticalFlow.PRESET_FAST) }
    @Volatile private var job: Future<*>? = null
    @Volatile private var latest: Array<FloatArray?>? = null
    @Volatile var version = 0
        private set
    /** Side of the maps returned by the last [frame]. */
    @Volatile var size = N_LIVE
        private set

    /** Frees the matting model's memory of the clip. */
    fun close() { runCatching { exec.submit { matting?.reset(); matting = null; prevGray?.release(); prevGray = null } } }

    /**
     * Called on the GL thread for every frame that has live masks. [grab] reads the small picture (long side
     * in pixels). [boxes] = where each Object mask's tracked object is now (x0, y0, x1, y1 in 0..1).
     * Returns the coverage per slot to show now (null = nothing yet).
     */
    fun frame(masks: List<Mask>, ptsUs: Long, boxes: List<FloatArray?>, grab: (Int) -> Bitmap, realtime: Boolean, onReady: () -> Unit): Array<FloatArray?>? {
        if (!realtime) {
            val bmp = grab(1024)
            size = N_EXPORT
            latest = compute(masks, bmp, boxes, ptsUs, N_EXPORT, true)
            bmp.recycle()
            version++; exported++
            return latest
        }
        val j = job
        if (j == null || j.isDone) {
            val bmp = grab(512)
            // The same paused frame with the same masks: nothing new to find (saves battery).
            val sig = signature(bmp) * 31 + masks.sumOf { "${it.id}${it.type}${it.partType}${it.partMode}${it.cx}${it.cy}${it.track}${it.raster}".hashCode().toLong() }
            if (sig == lastSig && latest != null) { bmp.recycle(); return latest }
            lastSig = sig
            val snapshot = masks.toList()
            job = exec.submit {
                runCatching { compute(snapshot, bmp, boxes, ptsUs, N_LIVE, false) }.onSuccess { size = N_LIVE; latest = it; version++; onReady() }
                    .onFailure { com.cineforge.app.CrashLog.error("live-mask", it) }
                bmp.recycle()
            }
        }
        return latest
    }

    private fun signature(b: Bitmap): Long {
        var s = b.width * 31L + b.height
        val row = IntArray(b.width)
        for (y in 0 until b.height step 9) { b.getPixels(row, 0, b.width, 0, y, b.width, 1); for (x in row.indices step 5) s = s * 1000003L + row[x] }
        return s
    }

    private fun compute(masks: List<Mask>, bmp: Bitmap, boxes: List<FloatArray?>, ptsUs: Long, n: Int, export: Boolean): Array<FloatArray?> {
        check(OpenCVLoader.initLocal()) { "OpenCV failed to load" }
        val live = liveSlots(masks)
        val out = arrayOfNulls<FloatArray>(8)
        // A seek or a cut: forget the last frame (its shape would ghost into this one).
        val jumped = lastPts == Long.MIN_VALUE || ptsUs < lastPts || ptsUs - lastPts > (if (export) 250_000L else 1_500_000L)
        lastPts = ptsUs
        if (jumped) { matting?.reset(); prev.fill(null); lostFor.fill(0); isPerson = false; prevGray?.release(); prevGray = null }
        val t0 = System.nanoTime()
        val needFlow = (0 until 8).any { live[it] && (if (it < 4) masks[it % 4].kind else MaskType.of(masks[it % 4].partType)) != MaskType.PEOPLE }
        val warp = if (needFlow) flow(bmp, n) else null
        // The full model runs a few times a second, and at once when the motion can't be followed.
        val every = if (export) 200_000L else 600_000L
        val w = bmp.width; val h = bmp.height
        val person by lazy {
            if (!Matting.available(ctx)) AiMasks.people(bmp)
            else AiMasks.Coverage(w, h, (matting ?: Matting(ctx).also { matting = it }).alpha(bmp, Matting.ratioFor(bmp), passes = if (jumped) 3 else 1))
        }
        val emb by lazy { Sam.encode(ctx, bmp) }
        for (k in 0 until 8) {
            if (!live[k]) { prev[k] = null; prevKey[k] = null; continue }
            val m = masks[k % 4]
            val type = if (k < 4) m.kind else MaskType.of(m.partType)
            val key = "${m.id}:${type.id}:$k"
            if (prevKey[k] != key || prev[k]?.size != n * n) { prev[k] = null; prevKey[k] = key }
            // The last shape, moved to where the picture is now.
            val moved = prev[k]?.let { p -> warp?.apply(p, n) }
            val cheap = moved != null && ptsUs - fullAt[k] in 0 until every
            fun shape(c: AiMasks.Coverage): FloatArray {
                fullAt[k] = ptsUs; fulls++
                val v = if (c.w == n && c.h == n) c.v else AiMasks.resize(c, n, n).v
                // Ease from the carried shape to the new one, so a refresh never pops.
                if (moved != null) for (i in v.indices) v[i] = v[i] * 0.65f + moved[i] * 0.35f
                return v
            }
            val fine = max(4, max(w, h) / 170)
            // [st] = the shape that is carried on, [show] = the same with this frame's exact edges.
            val st: FloatArray; val show: AiMasks.Coverage
            when (type) {
                MaskType.PEOPLE -> { show = person; st = FloatArray(0) }
                MaskType.AISKY -> {
                    if (!Sam.available(ctx)) { show = AiMasks.skyLikelihood(bmp); st = FloatArray(0) } else {
                        st = if (cheap) moved!! else shape(Select.skyShape(ctx, bmp, emb, moved?.let { AiMasks.Coverage(n, n, it) }))
                        show = Select.skyFinish(bmp, AiMasks.Coverage(n, n, st))
                    }
                }
                MaskType.SUBJECT -> {
                    if (cheap && !isPerson) { st = moved!!; show = Select.refine(bmp, AiMasks.Coverage(n, n, st), fine) }
                    else { val c = subject(bmp, person); show = c; st = if (isPerson) FloatArray(0) else shape(c) }
                }
                MaskType.OBJECT -> {
                    if (cheap) st = moved!! else st = shape(objectMask(bmp, m, boxes.getOrNull(k), moved ?: prev[k], n, k) { emb } ?: continue)
                    show = Select.refine(bmp, AiMasks.Coverage(n, n, st), fine)
                }
                else -> continue
            }
            val a = AiMasks.resize(show, n, n).v
            prev[k] = st.takeIf { it.isNotEmpty() }
            out[k] = a
        }
        warp?.release()
        spentMs += (System.nanoTime() - t0) / 1_000_000; frames++
        if (export && (frames == 30L || frames % 100 == 0L)) com.cineforge.app.CrashLog.log("live-mask", "export masks: frame $frames, ${spentMs / frames} ms per frame, $fulls full passes")
        return out
    }

    private var spentMs = 0L
    var frames = 0L
        private set
    private var fulls = 0

    /** Moves a map from the last frame's positions to this frame's. */
    private class Warp(private val mx: Mat, private val my: Mat) {
        fun apply(v: FloatArray, n: Int): FloatArray {
            val m = Mat(n, n, CvType.CV_32FC1); m.put(0, 0, v)
            val o = Mat(); Imgproc.remap(m, o, mx, my, Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
            val r = FloatArray(n * n); o.get(0, 0, r)
            m.release(); o.release()
            return r
        }
        fun release() { mx.release(); my.release() }
    }

    /** Dense motion from the last analysed frame to [bmp], or null when it can't be followed (cut, flash, very fast move). */
    private fun flow(bmp: Bitmap, n: Int): Warp? {
        check(OpenCVLoader.initLocal())
        val k = min(1.0, 384.0 / max(bmp.width, bmp.height))
        val sz = Size((bmp.width * k).toInt().coerceAtLeast(16).toDouble(), (bmp.height * k).toInt().coerceAtLeast(16).toDouble())
        val rgba = Mat(); Utils.bitmapToMat(bmp, rgba)
        val g0 = Mat(); Imgproc.cvtColor(rgba, g0, Imgproc.COLOR_RGBA2GRAY)
        val g = Mat(); Imgproc.resize(g0, g, sz, 0.0, 0.0, Imgproc.INTER_AREA)
        rgba.release(); g0.release()
        val p = prevGray; prevGray = g
        if (p == null || p.size() != g.size()) { p?.release(); return null }
        val f = Mat(); dis.calc(g, p, f)   // this frame → last frame
        val w = f.cols(); val h = f.rows()
        val fv = FloatArray(w * h * 2); f.get(0, 0, fv)
        // Does the moved last frame really look like this one?
        val sx = Mat(h, w, CvType.CV_32FC1); val sy = Mat(h, w, CvType.CV_32FC1)
        val ax = FloatArray(w * h); val ay = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) { val i = y * w + x; ax[i] = x + fv[i * 2]; ay[i] = y + fv[i * 2 + 1] }
        sx.put(0, 0, ax); sy.put(0, 0, ay)
        val back = Mat(); Imgproc.remap(p, back, sx, sy, Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
        val d = Mat(); Core.absdiff(back, g, d); val err = Core.mean(d).`val`[0]
        // The same motion for the n×n maps.
        val nn = Size(n.toDouble(), n.toDouble())
        val mx = Mat(); val my = Mat()
        Core.multiply(sx, Scalar(n.toDouble() / w), sx); Core.multiply(sy, Scalar(n.toDouble() / h), sy)
        Imgproc.resize(sx, mx, nn, 0.0, 0.0, Imgproc.INTER_LINEAR); Imgproc.resize(sy, my, nn, 0.0, 0.0, Imgproc.INTER_LINEAR)
        // A pixel centre at i in the small map is at (i + 0.5)·s − 0.5 in the big one.
        Core.add(mx, Scalar(0.5 * n / w - 0.5), mx); Core.add(my, Scalar(0.5 * n / h - 0.5), my)
        listOf(p, f, sx, sy, back, d).forEach { it.release() }
        if (err > 9.0) return null
        return Warp(mx, my)
    }

    /** A person keeps the matting edge for as long as the shot runs, so the mask never flips between models. */
    private fun subject(bmp: Bitmap, person: AiMasks.Coverage): AiMasks.Coverage {
        val area = person.v.average()
        if (isPerson && area > 0.003) return person
        val coarse = if (com.cineforge.app.NativeGuard.disabled("subject")) null else runCatching { AiMasks.subjectsShared(ctx, bmp).all }.getOrNull()
        val r = Select.subject(ctx, bmp, coarse, person)
        isPerson = r === person
        return r
    }

    /** The tapped object: inside its tracked box, or (no track) inside last frame's outline, or at the tap. */
    private fun objectMask(bmp: Bitmap, m: Mask, box: FloatArray?, last: FloatArray?, n: Int, slot: Int, emb: () -> Sam.Embedding): AiMasks.Coverage? {
        if (!Sam.available(ctx)) return AiMasks.objectAt(AiMasks.subjectsShared(ctx, bmp), (m.cx * bmp.width).toInt(), (m.cy * bmp.height).toInt())
        val lastCov = last?.let { AiMasks.Coverage(n, n, it) }
        val b0 = box ?: lastCov?.let { Select.boxOf(it) }
        if (b0 == null) return Select.tap(ctx, bmp, m.cx, m.cy)
        val gx = (b0[2] - b0[0]) * 0.05f + 0.004f; val gy = (b0[3] - b0[1]) * 0.05f + 0.004f
        val b = floatArrayOf((b0[0] - gx).coerceIn(0f, 1f), (b0[1] - gy).coerceIn(0f, 1f), (b0[2] + gx).coerceIn(0f, 1f), (b0[3] + gy).coerceIn(0f, 1f))
        if (b[2] - b[0] < 0.004f || b[3] - b[1] < 0.004f) return AiMasks.Coverage(2, 2, FloatArray(4))   // it left the picture
        val c = AiMasks.Coverage(bmp.width, bmp.height, Sam.mask(ctx, emb(), b, null, bmp.width, bmp.height))
        // A sudden change of shape is usually a bad frame: hold the last outline for a moment.
        if (last != null && lostFor[slot] < 5 && Select.overlap(AiMasks.resize(c, n, n).v, last) < 0.3f) { lostFor[slot]++; return lastCov }
        lostFor[slot] = 0
        return c
    }
}
