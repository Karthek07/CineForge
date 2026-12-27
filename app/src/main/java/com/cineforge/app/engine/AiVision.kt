package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.cineforge.app.model.VideoClip
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** On-device vision (ML Kit, bundled models): faces, labels, shot boundaries, subject paths. Call off the main thread. */
object AiVision {
    // ---------------------------------------------------------------- faces
    class Face(val cx: Float, val cy: Float, val size: Float, val smile: Float, val eyesOpen: Float, val edge: Boolean)

    private val faceDetector by lazy {
        FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setMinFaceSize(0.08f).build())
    }

    fun faces(b: Bitmap): List<Face> = runCatching {
        val r = Tasks.await(faceDetector.process(InputImage.fromBitmap(b, 0)), 5, TimeUnit.SECONDS)
        r.map { f ->
            val bb = f.boundingBox
            val e = listOfNotNull(f.leftEyeOpenProbability, f.rightEyeOpenProbability)
            Face(bb.exactCenterX() / b.width, bb.exactCenterY() / b.height, bb.height().toFloat() / b.height,
                f.smilingProbability ?: 0.3f, if (e.isEmpty()) 0.7f else e.average().toFloat(),
                bb.left < b.width * 0.02f || bb.right > b.width * 0.98f || bb.top < b.height * 0.02f)
        }
    }.getOrDefault(emptyList())

    /** 0..1 bonus for a moment with people: smiles and open eyes up, closed eyes / cut-off faces down. 0.5 = no face. */
    fun faceScore(fs: List<Face>): Float {
        if (fs.isEmpty()) return 0.5f
        val main = fs.maxBy { it.size }
        var s = 0.55f + main.smile * 0.25f + (main.eyesOpen - 0.5f) * 0.4f + min(main.size, 0.4f) * 0.4f
        if (main.eyesOpen < 0.25f) s -= 0.3f
        if (main.edge) s -= 0.15f
        return s.coerceIn(0f, 1f)
    }

    // ---------------------------------------------------------------- labels (shot finder)
    private val labeler by lazy { ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.55f).build()) }

    fun labels(b: Bitmap): List<Pair<String, Float>> = runCatching {
        Tasks.await(labeler.process(InputImage.fromBitmap(b, 0)), 5, TimeUnit.SECONDS).map { it.text to it.confidence }
    }.getOrDefault(emptyList())

    /** One indexed moment: source time, labels (lower case) with confidence, and whether people are in it. */
    class Moment(val ms: Long, val labels: Map<String, Float>, val faces: Int)

    /** Indexes a video (one moment every 1.5 s), cached on disk by uri. */
    fun index(ctx: Context, c: VideoClip, progress: (Float) -> Unit): List<Moment> {
        val f = File(File(ctx.filesDir, "index").also { it.mkdirs() }, "i_" + c.uri.hashCode().toUInt().toString(16) + ".txt")
        if (f.exists()) runCatching { return parse(f.readText()) }
        val out = ArrayList<Moment>()
        if (c.isImage) return out
        val r = com.cineforge.app.engine.SafeRetriever()
        try {
            r.setDataSource(ctx, Uri.parse(c.uri))
            val step = 1500L
            val n = (c.sourceDurationMs / step).toInt().coerceIn(1, 800)
            for (i in 0 until n) {
                progress(i.toFloat() / n)
                val t = i * step + step / 2
                val b = runCatching { r.getScaledFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270) }.getOrNull() ?: continue
                val ls = labels(b).associate { it.first.lowercase() to it.second }
                val fc = faces(b).size
                b.recycle()
                out += Moment(t, ls, fc)
            }
        } catch (e: Exception) { com.cineforge.app.CrashLog.log("index", e) } finally { runCatching { r.release() } }
        runCatching { f.writeText(out.joinToString("\n") { m -> m.ms.toString() + "|" + m.faces + "|" + m.labels.entries.joinToString(";") { "${it.key}=${"%.2f".format(java.util.Locale.US, it.value)}" } }) }
        return out
    }

    private fun parse(s: String): List<Moment> = s.lines().filter { it.isNotBlank() }.map { l ->
        val p = l.split("|")
        Moment(p[0].toLong(), if (p.size > 2 && p[2].isNotEmpty()) p[2].split(";").associate { kv -> kv.substringBefore('=') to kv.substringAfter('=').toFloat() } else emptyMap(), p.getOrNull(1)?.toIntOrNull() ?: 0)
    }

    // ---------------------------------------------------------------- scene split
    /** Times (source ms) where the shot changes: colour-histogram jumps, refined to ~1/16 s. */
    fun sceneCuts(ctx: Context, c: VideoClip, progress: (Float) -> Unit): List<Long> {
        if (c.isImage) return emptyList()
        val r = com.cineforge.app.engine.SafeRetriever()
        val cuts = ArrayList<Long>()
        try {
            r.setDataSource(ctx, Uri.parse(c.uri))
            fun hist(t: Long): FloatArray? {
                val b = runCatching { r.getScaledFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 96, 54) }.getOrNull() ?: return null
                val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height); b.recycle()
                val h = FloatArray(64)
                for (v in px) { val i = (((v shr 22) and 3) shl 4) or (((v shr 14) and 3) shl 2) or ((v shr 6) and 3); h[i] += 1f }
                for (i in h.indices) h[i] /= px.size
                return h
            }
            fun dist(a: FloatArray, b: FloatArray): Float { var d = 0f; for (i in a.indices) { val s = a[i] + b[i]; if (s > 0f) d += (a[i] - b[i]) * (a[i] - b[i]) / s }; return d / 2f }
            val step = 500L
            val t0 = c.startMs; val t1 = c.endMs
            val times = ArrayList<Long>(); val hs = ArrayList<FloatArray>()
            var t = t0
            while (t <= t1) { hist(t)?.let { times += t; hs += it }; progress(((t - t0).toFloat() / (t1 - t0).coerceAtLeast(1)) * 0.9f); t += step }
            if (hs.size < 3) return emptyList()
            val d = FloatArray(hs.size) { i -> if (i == 0) 0f else dist(hs[i - 1], hs[i]) }
            val mean = d.average().toFloat(); val sd = sqrt(d.map { (it - mean) * (it - mean) }.average()).toFloat()
            val thr = max(0.28f, mean + 3f * sd)
            var last = -10_000L
            for (i in 1 until d.size) {
                // A real cut: a big jump, bigger than its neighbours, at least 1.5 s after the previous one.
                if (d[i] > thr && d[i] >= d.getOrElse(i - 1) { 0f } && d[i] >= d.getOrElse(i + 1) { 0f } && times[i] - last > 1500) {
                    var lo = times[i - 1]; var hi = times[i]; val ha = hs[i - 1]
                    repeat(3) { val mid = (lo + hi) / 2; val hm = hist(mid) ?: return@repeat; if (dist(ha, hm) > dist(hm, hs[i])) hi = mid else lo = mid }
                    cuts += hi; last = hi
                }
            }
        } catch (e: Exception) { com.cineforge.app.CrashLog.log("scenes", e) } finally { runCatching { r.release() } }
        return cuts.filter { it - c.startMs > 700 && c.endMs - it > 700 }
    }

    // ---------------------------------------------------------------- smart reframe
    /** Subject path over the clip: (source ms, x, y) in 0..1, smoothed like a camera operator would follow. */
    fun subjectPath(ctx: Context, c: VideoClip, progress: (Float) -> Unit): List<Triple<Long, Float, Float>> {
        val raw = ArrayList<Triple<Long, Float, Float>>()
        if (c.isImage) return raw
        val r = com.cineforge.app.engine.SafeRetriever()
        try {
            r.setDataSource(ctx, Uri.parse(c.uri))
            val step = 500L
            var t = c.startMs
            var lx = 0.5f; var ly = 0.45f
            while (t <= c.endMs) {
                progress((t - c.startMs).toFloat() / (c.endMs - c.startMs).coerceAtLeast(1))
                val b = runCatching { r.getScaledFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 480, 270) }.getOrNull()
                if (b != null) {
                    val fs = faces(b)
                    if (fs.isNotEmpty()) {
                        val f = fs.maxBy { it.size }; lx = f.cx; ly = (f.cy + f.size * 0.25f).coerceIn(0f, 1f)
                    } else {
                        runCatching {
                            val s = AiMasks.subjectsShared(ctx, b).all
                            var sx = 0.0; var sy = 0.0; var sw = 0.0
                            for (y in 0 until s.h) for (x in 0 until s.w) { val v = s.v[y * s.w + x]; if (v > 0.5f) { sx += x * v; sy += y * v; sw += v } }
                            if (sw > s.w * s.h * 0.01) { lx = (sx / sw / s.w).toFloat(); ly = (sy / sw / s.h).toFloat() }
                        }
                    }
                    b.recycle()
                }
                raw += Triple(t, lx, ly)
                t += step
            }
        } catch (e: Exception) { com.cineforge.app.CrashLog.log("reframe", e) } finally { runCatching { r.release() } }
        if (raw.size < 2) return raw
        // Smooth: a 5-sample moving average, then a dead zone so small moves don't make the frame wobble.
        val sm = raw.indices.map { i ->
            val a = max(0, i - 2); val b = min(raw.lastIndex, i + 2)
            val xs = (a..b).map { raw[it].second }.average().toFloat(); val ys = (a..b).map { raw[it].third }.average().toFloat()
            Triple(raw[i].first, xs, ys)
        }
        val out = ArrayList<Triple<Long, Float, Float>>()
        var cx = sm[0].second; var cy = sm[0].third
        for (p in sm) {
            if (abs(p.second - cx) > 0.06f) cx += (p.second - cx) * 0.7f
            if (abs(p.third - cy) > 0.06f) cy += (p.third - cy) * 0.7f
            out += Triple(p.first, cx, cy)
        }
        return out
    }
}
