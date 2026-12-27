package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * AI masks that follow motion in videos. Each frame the grade pass hands over a small copy of the
 * picture. People come from video matting (hair, motion blur), the sky and a tapped object from Segment
 * Anything (the object's box is tracked through the clip beforehand), the main subject from whichever
 * fits. Edges are refined against the picture. Results are [size]×[size] coverage maps in frame space,
 * top row first.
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
    @Volatile private var job: Future<*>? = null
    @Volatile private var latest: Array<FloatArray?>? = null
    @Volatile var version = 0
        private set
    /** Side of the maps returned by the last [frame]. */
    @Volatile var size = N_LIVE
        private set

    /** Frees the matting model's memory of the clip. */
    fun close() { runCatching { exec.submit { matting?.reset(); matting = null } } }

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
            version++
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
        val live = liveSlots(masks)
        val out = arrayOfNulls<FloatArray>(8)
        // A seek or a cut: forget the last frame (its shape would ghost into this one).
        val jumped = lastPts == Long.MIN_VALUE || ptsUs < lastPts || ptsUs - lastPts > (if (export) 250_000L else 1_500_000L)
        lastPts = ptsUs
        if (jumped) { matting?.reset(); prev.fill(null); lostFor.fill(0); isPerson = false }
        val w = bmp.width; val h = bmp.height
        val person by lazy {
            if (!Matting.available(ctx)) AiMasks.people(bmp)
            else AiMasks.Coverage(w, h, (matting ?: Matting(ctx).also { matting = it }).alpha(bmp, Matting.ratioFor(bmp), passes = if (jumped) 3 else 1))
        }
        val emb by lazy { Sam.encode(ctx, bmp) }
        val sky by lazy { val last = prev.indices.firstOrNull { k -> prev[k] != null && prevKey[k]?.contains(":${MaskType.AISKY.id}:") == true }
            Select.sky(ctx, bmp, last?.let { AiMasks.Coverage(sideOf(prev[it]!!), sideOf(prev[it]!!), prev[it]!!) }) }
        for (k in 0 until 8) {
            if (!live[k]) { prev[k] = null; prevKey[k] = null; continue }
            val m = masks[k % 4]
            val type = if (k < 4) m.kind else MaskType.of(m.partType)
            val key = "${m.id}:${type.id}:$k"
            if (prevKey[k] != key || prev[k]?.size != n * n) { prev[k] = null; prevKey[k] = key }
            // How much of the last frame stays: matting has its own memory, the others get a little.
            var keep = 0f
            val cov: AiMasks.Coverage? = when (type) {
                MaskType.PEOPLE -> person
                MaskType.AISKY -> { keep = 0.25f; sky }
                MaskType.SUBJECT -> subject(bmp, person).also { keep = if (isPerson) 0f else 0.2f }
                MaskType.OBJECT -> { keep = 0.15f; objectMask(bmp, m, boxes.getOrNull(k), prev[k], n, k) { emb } }
                else -> null
            }
            cov ?: continue
            val a = AiMasks.resize(cov, n, n).v
            val p = prev[k]
            if (p != null && keep > 0f) for (i in a.indices) a[i] = a[i] * (1f - keep) + p[i] * keep
            prev[k] = a
            out[k] = a
        }
        return out
    }

    private fun sideOf(v: FloatArray) = kotlin.math.sqrt(v.size.toDouble()).toInt()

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
        val c = Select.inBox(ctx, bmp, emb(), b)
        // A sudden change of shape is usually a bad frame: hold the last outline for a moment.
        if (last != null && lostFor[slot] < 5 && Select.overlap(AiMasks.resize(c, n, n).v, last) < 0.3f) { lostFor[slot]++; return lastCov }
        lostFor[slot] = 0
        return c
    }
}
