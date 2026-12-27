package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.cineforge.app.model.VideoClip
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Auto-edit: finds the best moments in the clips (sharp, steady, well exposed, colourful) and lays
 * them on the beat of the song with a cinematic rhythm.
 */
object AutoEdit {
    const val STEP_MS = 500L
    /** Quality per 0.5 s of source time (0..1), by clip uri. */
    private val scores = ConcurrentHashMap<String, FloatArray>()

    /** Scores [c] (call off the main thread). [progress] gets 0..1 within this clip. */
    fun score(ctx: Context, c: VideoClip, progress: (Float) -> Unit = {}): FloatArray {
        scores[c.uri]?.let { return it }
        val n = (c.sourceDurationMs / STEP_MS).toInt().coerceIn(1, 1200)
        val out = FloatArray(n)
        if (c.isImage) { out.fill(0.6f); scores[c.uri] = out; return out }
        val r = com.cineforge.app.engine.SafeRetriever()
        try {
            r.setDataSource(ctx, Uri.parse(c.uri))
            var prev: IntArray? = null
            val sharp = FloatArray(n); val steady = FloatArray(n); val expo = FloatArray(n); val col = FloatArray(n)
            // Best takes: faces every second (smiles, open eyes, not cut off). 0.5 = no one in frame.
            val face = FloatArray(n) { 0.5f }
            for (i in 0 until n step 2) {
                val fb = runCatching { r.getScaledFrameAtTime((i * STEP_MS + STEP_MS / 2) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270) }.getOrNull() ?: continue
                val fsc = AiVision.faceScore(AiVision.faces(fb)); fb.recycle()
                face[i] = fsc; if (i + 1 < n) face[i + 1] = fsc
            }
            for (i in 0 until n) {
                progress(i.toFloat() / n)
                val b = runCatching {
                    r.getScaledFrameAtTime((i * STEP_MS + STEP_MS / 2) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 160, 90)
                }.getOrNull() ?: continue
                val w = b.width; val h = b.height
                val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h); b.recycle()
                val g = IntArray(w * h)
                var sum = 0.0; var rg = 0.0; var yb = 0.0; var rg2 = 0.0; var yb2 = 0.0
                for (k in px.indices) {
                    val rr = (px[k] shr 16) and 255; val gg = (px[k] shr 8) and 255; val bb = px[k] and 255
                    val y = (rr * 54 + gg * 183 + bb * 19) shr 8
                    g[k] = y; sum += y
                    val a = (rr - gg).toDouble(); val c2 = (0.5 * (rr + gg) - bb)
                    rg += a; yb += c2; rg2 += a * a; yb2 += c2 * c2
                }
                val m = sum / g.size
                // Sharpness: variance of the Laplacian.
                var lv = 0.0; var ln = 0
                for (y in 1 until h - 1) for (x in 1 until w - 1) {
                    val k = y * w + x
                    val l = 4 * g[k] - g[k - 1] - g[k + 1] - g[k - w] - g[k + w]
                    lv += (l * l).toDouble(); ln++
                }
                sharp[i] = sqrt(lv / ln.coerceAtLeast(1)).toFloat()
                // Steadiness: small change from the previous sample.
                prev?.let { p -> var d = 0L; for (k in g.indices) d += abs(g[k] - p[k]); steady[i] = (d.toFloat() / g.size) }
                prev = g
                expo[i] = (1f - min(1f, abs((m / 255.0 - 0.45).toFloat()) * 2.2f))
                val nn = g.size.toDouble()
                val sdRg = sqrt(max(0.0, rg2 / nn - (rg / nn) * (rg / nn))); val sdYb = sqrt(max(0.0, yb2 / nn - (yb / nn) * (yb / nn)))
                col[i] = (sqrt(sdRg * sdRg + sdYb * sdYb) / 80.0).toFloat().coerceAtMost(1f)
            }
            val sMax = sharp.maxOrNull()?.takeIf { it > 0f } ?: 1f
            for (i in 0 until n) {
                val st = 1f - min(1f, steady[i] / 40f)
                out[i] = ((sharp[i] / sMax) * 0.4f + st * 0.3f + expo[i] * 0.15f + col[i] * 0.15f) * (0.6f + 0.8f * face[i])
            }
        } catch (e: Exception) {
            com.cineforge.app.CrashLog.log("autoedit", e)
            out.fill(0.5f)
        } finally {
            runCatching { r.release() }
        }
        scores[c.uri] = out
        return out
    }

    class Pick(val clip: VideoClip, val startMs: Long, val lenMs: Long)

    /**
     * Fills [slots] (durations in ms) with the best windows: each window is scored by its average
     * quality; a clip just used is penalised so the edit keeps changing shots, and a moment is
     * never used twice.
     */
    fun pick(clips: List<VideoClip>, sc: Map<String, FloatArray>, slots: List<Long>): List<Pick> {
        val used = clips.associate { it.id to BooleanArray(((it.sourceDurationMs / STEP_MS) + 1).toInt()) }
        val out = ArrayList<Pick>()
        var last: String? = null
        for (d in slots) {
            var best: Pick? = null; var bestS = -1f
            for (c in clips) {
                val s = sc[c.uri] ?: continue
                val need = ((d / STEP_MS) + 1).toInt().coerceAtLeast(1)
                val u = used[c.id]!!
                val first = (c.startMs / STEP_MS).toInt(); val lastI = ((c.endMs - d) / STEP_MS).toInt()
                if (lastI < first) continue
                for (i in first..lastI) {
                    var ok = true; var acc = 0f
                    for (k in i until min(s.size, i + need)) { if (u.getOrElse(k) { false }) { ok = false; break }; acc += s[k] }
                    if (!ok) continue
                    var v = acc / need
                    if (c.id == last) v *= 0.6f
                    if (v > bestS) { bestS = v; best = Pick(c, i * STEP_MS, d) }
                }
            }
            val b = best ?: break
            val u = used[b.clip.id]!!
            for (k in (b.startMs / STEP_MS).toInt() until ((b.startMs + b.lenMs) / STEP_MS).toInt() + 1) if (k in u.indices) u[k] = true
            out += b
            last = b.clip.id
        }
        return out
    }

    @Suppress("unused") private fun keep(b: Bitmap) = b
}
