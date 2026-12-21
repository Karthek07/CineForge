package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * AI masks that follow motion in videos. Each frame the grade pass hands over a small copy of the
 * picture; Subject / People / Sky are found in it and Object is tracked from frame to frame (the
 * subject that overlaps last frame's object most, seeded by the user's tap). Results are N×N
 * coverage maps in frame space, top row first, gently smoothed over time so edges don't shimmer.
 *
 * Live preview: work runs on a background thread and the newest result is used (a few updates per
 * second). Export: every frame is computed before it is graded.
 */
class LiveMasks(private val ctx: Context) {
    companion object {
        const val N = 256
        private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "live-masks").apply { priority = Thread.NORM_PRIORITY - 1 } }
        private val selfie by lazy {
            Segmentation.getClient(SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.STREAM_MODE).enableRawSizeMask().build())
        }

        /** Masks of [masks] (first 4) that are computed live: AI types without a stored raster. */
        fun liveSlots(masks: List<Mask>): BooleanArray = BooleanArray(4) { i ->
            val m = masks.getOrNull(i)
            m != null && m.raster == null && (m.kind == MaskType.SUBJECT || m.kind == MaskType.OBJECT || m.kind == MaskType.PEOPLE || m.kind == MaskType.AISKY)
        }
    }

    private val prev = arrayOfNulls<FloatArray>(4)
    private var prevKey = arrayOfNulls<String>(4)
    @Volatile private var job: Future<*>? = null
    @Volatile private var latest: Array<FloatArray?>? = null
    @Volatile var version = 0
        private set

    /**
     * Called on the GL thread for every frame that has live masks. [grab] reads the small picture.
     * Returns the coverage per slot to show now (null = nothing yet).
     */
    fun frame(masks: List<Mask>, grab: () -> Bitmap, realtime: Boolean, onReady: () -> Unit): Array<FloatArray?>? {
        if (!realtime) {
            latest = compute(masks, grab())
            version++
            return latest
        }
        val j = job
        if (j == null || j.isDone) {
            val bmp = grab()
            val snapshot = masks.toList()
            job = exec.submit {
                runCatching { compute(snapshot, bmp) }.onSuccess { latest = it; version++; onReady() }
                    .onFailure { com.cineforge.app.CrashLog.error("live-mask", it) }
                bmp.recycle()
            }
        }
        return latest
    }

    private fun compute(masks: List<Mask>, bmp: Bitmap): Array<FloatArray?> {
        val live = liveSlots(masks)
        val out = arrayOfNulls<FloatArray>(4)
        var subj: AiMasks.Subjects? = null
        fun subjects(): AiMasks.Subjects = subj ?: AiMasks.subjectsShared(ctx, bmp).also { subj = it }
        for (i in 0 until 4) {
            if (!live[i]) { prev[i] = null; continue }
            val m = masks[i]
            val key = "${m.id}:${m.type}"
            if (prevKey[i] != key) { prev[i] = null; prevKey[i] = key }
            val cov: AiMasks.Coverage? = when (m.kind) {
                MaskType.PEOPLE -> people(bmp)
                MaskType.AISKY -> AiMasks.sky(bmp, null)
                MaskType.SUBJECT -> subjects().all
                MaskType.OBJECT -> track(subjects(), prev[i], m)
                else -> null
            }
            cov ?: continue
            val a = AiMasks.resize(cov, N, N).v
            val p = prev[i]
            // Temporal smoothing: steadier edges, still follows fast motion.
            if (p != null) for (k in a.indices) a[k] = a[k] * 0.65f + p[k] * 0.35f
            prev[i] = a
            out[i] = a
        }
        return out
    }

    private fun people(bmp: Bitmap): AiMasks.Coverage {
        val r = Tasks.await(selfie.process(InputImage.fromBitmap(bmp, 0)), 10, TimeUnit.SECONDS)
        val v = FloatArray(r.width * r.height)
        r.buffer.rewind(); r.buffer.asFloatBuffer().get(v)
        return AiMasks.Coverage(r.width, r.height, v)
    }

    /** The subject that overlaps last frame's object most; first frame: the one under the user's tap. */
    private fun track(s: AiMasks.Subjects, last: FloatArray?, m: Mask): AiMasks.Coverage? {
        if (s.parts.isEmpty()) return null
        if (last == null) return AiMasks.objectAt(s, (m.cx * s.all.w).toInt(), (m.cy * s.all.h).toInt())
        var best: AiMasks.Coverage? = null
        var bestScore = 0f
        for (part in s.parts) {
            val one = AiMasks.Subjects(s.all, listOf(part))
            val c = AiMasks.objectAt(one, part.x + part.w / 2, part.y + part.h / 2) ?: continue
            val r = AiMasks.resize(c, N, N).v
            var inter = 0f; var uni = 0f
            for (k in r.indices) { inter += min(r[k], last[k]); uni += max(r[k], last[k]) }
            val score = if (uni > 0f) inter / uni else 0f
            if (score > bestScore) { bestScore = score; best = c }
        }
        // Lost it (cut, occlusion): keep the last shape rather than jumping to something else.
        return best ?: AiMasks.Coverage(N, N, last.copyOf())
    }
}
