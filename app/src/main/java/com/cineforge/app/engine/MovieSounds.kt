package com.cineforge.app.engine

import android.content.Context
import android.net.Uri
import com.cineforge.app.model.Project
import com.cineforge.app.model.newId
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Watches the film and suggests its sounds: the place of every shot, footsteps in time with the walk, whooshes and hits on fast moves. */
object MovieSounds {
    enum class Kind { BED, STEPS, HIT }

    /** One suggested sound: [query] for the sound library, [synth] made by the app when there is no library key. */
    data class Cue(val id: String = newId(), val kind: Kind, val name: String, val query: String, val synth: String, val atMs: Long, val lenMs: Long, val volume: Float,
                   val times: List<Long> = emptyList(), val on: Boolean = true, val pick: Int = 0)

    /** What a picture shows → what the place sounds like: words in its labels, name, search, own sound, loudness. */
    private class Place(val words: List<String>, val name: String, val query: String, val synth: String, val vol: Float, val weight: Float = 1f)
    private val PLACES = listOf(
        Place(listOf("beach", "sea", "ocean", "wave", "surf", "coast", "shore"), "Waves", "ocean waves beach ambience", "ocean", 0.5f, 1.4f),
        Place(listOf("waterfall", "river", "stream", "rafting", "creek"), "River", "river stream water ambience", "river", 0.45f, 1.4f),
        Place(listOf("lake", "boat", "pond", "sailing"), "Water", "lake water lapping ambience", "river", 0.3f),
        Place(listOf("forest", "jungle", "park", "garden", "tree", "plant", "flower", "bird", "grass", "farm", "wood"), "Birds", "forest birds ambience", "birds", 0.4f),
        Place(listOf("mountain", "desert", "canyon", "cliff", "sky", "field", "ice", "snow", "ski", "winter", "sand", "dune", "horizon", "himalaya"), "Wind", "wind outdoor ambience", "wind", 0.4f, 0.9f),
        Place(listOf("rain", "umbrella", "storm"), "Rain", "rain ambience", "rain", 0.5f, 1.5f),
        Place(listOf("city", "street", "road", "building", "skyscraper", "car", "vehicle", "bus", "traffic", "taxi", "urban", "tower", "bridge", "motorcycle", "van", "truck"), "City", "city traffic street ambience", "city", 0.38f, 1.1f),
        Place(listOf("night", "star", "moon"), "Night", "night crickets ambience", "night", 0.35f, 1.1f),
        Place(listOf("fire", "bonfire", "campfire", "flame", "candle"), "Fire", "campfire crackling", "fire", 0.5f, 1.5f),
        Place(listOf("crowd", "stadium", "concert", "party", "festival", "nightclub", "market"), "Crowd", "crowd people ambience", "", 0.4f, 1.3f),
        Place(listOf("restaurant", "cafe", "coffee", "bar", "dining"), "Café", "cafe restaurant ambience", "room", 0.35f, 1.1f),
        Place(listOf("train", "subway", "railway"), "Train", "train interior ambience", "city", 0.4f, 1.3f),
        Place(listOf("airplane", "aircraft", "airliner", "cockpit"), "Airplane", "airplane cabin ambience", "wind", 0.4f, 1.3f),
        Place(listOf("room", "furniture", "couch", "bed", "curtain", "desk", "chair", "office", "kitchen", "cabinet", "wall", "floor", "window", "computer", "interior", "bathroom", "television"), "Room", "quiet room tone", "room", 0.25f, 0.9f),
    )

    /** What was measured in one shot. */
    class Shot(val at: Long, val len: Long, val labels: Map<String, Float>, val bob: FloatArray, val pan: FloatArray, val diff: FloatArray, val stepMs: Float, val people: Boolean)

    fun watch(ctx: Context, p: Project, progress: (Float) -> Unit): List<Shot> {
        val out = ArrayList<Shot>(); val reader = Bake.FrameReader(ctx)
        try {
            p.clips.forEachIndexed { i, c ->
                progress(i.toFloat() / p.clips.size)
                if (c.gap) return@forEachIndexed
                val at = p.clipStartMs(i); val lab = HashMap<String, Float>(); var faces = 0
                val n = if (c.isImage) 1 else (c.lengthMs / 2500).toInt().coerceIn(1, 5)
                for (k in 0 until n) reader.at(c.uri, c.isImage, c.sourceUsAt(c.lengthMs * (2 * k + 1) / (2 * n)) / 1000, 480)?.let { b -> for ((t, v) in AiVision.labels(b)) lab[t.lowercase()] = max(lab[t.lowercase()] ?: 0f, v); faces += AiVision.faces(b).size }
                val bob = ArrayList<Float>(); val pan = ArrayList<Float>(); val diff = ArrayList<Float>(); val step = 1000f / 12
                // Movement, 12 times a second of film time (up to 40 s of a shot).
                if (!c.isImage) runCatching {
                    var last: Mat? = null; var next = 0f; val win = Mat()
                    VideoFrames.decode(ctx, Uri.parse(c.uri), c.startMs * 1000L, min(c.endMs * 1000L, c.sourceUsAt(min(c.lengthMs, 40_000L))), 96, false, { false }) { us, m ->
                        val t = c.localMsOf(us).toFloat()
                        if (t >= next - 2f) {
                            next = max(next + step, t + step * 0.5f)
                            val g = Mat(); (if (m.channels() > 1) Mat().also { x -> Imgproc.cvtColor(m, x, Imgproc.COLOR_BGR2GRAY) } else m).convertTo(g, CvType.CV_32F, 1.0 / 255)
                            last?.takeIf { it.size() == g.size() }?.let { l ->
                                if (win.empty()) Imgproc.createHanningWindow(win, g.size(), CvType.CV_32F)
                                val s = Imgproc.phaseCorrelate(l, g, win); val d = Mat(); Core.absdiff(l, g, d)
                                bob += (s.y / g.rows()).toFloat(); pan += (s.x / g.cols()).toFloat(); diff += Core.mean(d).`val`[0].toFloat(); d.release()
                            }
                            last?.release(); last = g
                        }
                        m.release()
                    }
                }.onFailure { com.cineforge.app.CrashLog.error("movie-sounds", it) }
                out += Shot(at, c.lengthMs, lab, bob.toFloatArray(), pan.toFloatArray(), diff.toFloatArray(), step, faces > 0 || lab.keys.any { it in setOf("person", "running", "walking", "leg", "jeans", "shoe", "standing", "jogging", "crew", "dress", "jacket", "sitting") })
            }
        } finally { reader.close() }
        return out
    }

    /** The sounds for what was seen (pure, so it can be tested). */
    fun suggest(shots: List<Shot>): List<Cue> {
        val beds = ArrayList<Cue>(); val more = ArrayList<Cue>()
        for (s in shots) {
            val best = PLACES.map { pl -> pl to s.labels.entries.sumOf { (l, v) -> if (l.split(' ', '-').any { w -> pl.words.any { it == w || w == it + "s" || w == it + "ing" } }) (v * pl.weight).toDouble() else 0.0 } }.filter { it.second > 0.5 }.maxByOrNull { it.second }?.first
            if (best != null) {
                val l = beds.lastOrNull()
                if (l != null && l.name == best.name && s.at - (l.atMs + l.lenMs) in -50..50) beds[beds.lastIndex] = l.copy(lenMs = s.at + s.len - l.atMs)
                else beds += Cue(kind = Kind.BED, name = best.name, query = best.query, synth = best.synth, atMs = s.at, lenMs = s.len, volume = best.vol)
            }
            walk(s.bob, s.stepMs)?.let { (times, sure) ->
                val ground = when { s.labels.keys.any { it.contains("snow") || it.contains("ice") } -> "snow"; best?.synth == "ocean" || s.labels.keys.any { it.contains("sand") || it.contains("desert") } -> "sand"; best?.synth == "birds" -> "grass"; else -> "hard" }
                more += Cue(kind = Kind.STEPS, name = "Footsteps", query = "footsteps", synth = ground, atMs = s.at, lenMs = s.len, volume = 0.5f, times = times.filter { it < s.len - 60 }, on = s.people && sure > 0.5f)
            }
            fast(s.pan, s.diff, s.stepMs).forEach { (t, whoosh) ->
                more += if (whoosh) Cue(kind = Kind.HIT, name = "Whoosh", query = "whoosh fast movement", synth = "whoosh", atMs = s.at + t, lenMs = 1600L, volume = 0.45f)
                else Cue(kind = Kind.HIT, name = "Hit", query = "impact hit thud", synth = "impact", atMs = s.at + t, lenMs = 3000L, volume = 0.5f, on = false)
            }
            if (s.labels.keys.any { it == "door" }) more += Cue(kind = Kind.HIT, name = "Door", query = "door close", synth = "door", atMs = s.at + s.len / 3, lenMs = 1500L, volume = 0.6f, on = false)
        }
        return (beds + more).sortedBy { it.atMs }
    }

    /** Steps of a walk in the up and down of the picture: their times (ms) and how sure (0..1); null = no walk. */
    fun walk(bob: FloatArray, stepMs: Float): Pair<List<Long>, Float>? {
        val n = bob.size; if (n * stepMs < 1500f) return null
        // The slow drift of the camera taken out.
        val w = (600f / stepMs).toInt().coerceAtLeast(3); val x = FloatArray(n) { i -> val a = max(0, i - w); val b = min(n - 1, i + w); var s = 0f; for (k in a..b) s += bob[k]; bob[i] - s / (b - a + 1) }
        val e = x.sumOf { (it * it).toDouble() }; if (sqrt(e / n) < 0.0012) return null
        var best = 0.0; var lag = 0f
        for (l in (300f / stepMs).toInt()..(780f / stepMs).toInt()) { if (l < 2 || l * 3 > n) continue; var s = 0.0; for (i in 0 until n - l) s += x[i] * x[i + l]; val r = s / e * n / (n - l); if (r > best) { best = r; lag = l.toFloat() } }
        if (best < 0.35) return null
        // A step lands where the picture stops falling: the sign changes from down to up, one per period.
        val out = ArrayList<Long>(); var last = -1e9f
        for (i in 1 until n) if (x[i - 1] > 0f && x[i] <= 0f) { val t = (i - 1 + x[i - 1] / (x[i - 1] - x[i])) * stepMs; if (t - last > lag * stepMs * 0.6f) { out += t.toLong(); last = t } }
        return if (out.size >= 3) out to min(1.0, best).toFloat() else null
    }

    /** Whip pans (true) and sudden hits (false) at ms into the shot, at most three. */
    fun fast(pan: FloatArray, diff: FloatArray, stepMs: Float): List<Pair<Long, Boolean>> {
        val out = ArrayList<Pair<Long, Boolean>>(); if (diff.size < 6) return out
        val med = diff.copyOf().also { it.sort() }[diff.size / 2]
        var i = 1
        while (i < diff.size - 1 && out.size < 3) {
            if (i < pan.size - 1 && abs(pan[i]) > 0.055f && abs(pan[i + 1]) > 0.055f && pan[i] * pan[i + 1] > 0) { out += max(0L, ((i - 2) * stepMs).toLong()) to true; i += 12; continue }
            if (diff[i] > 0.10f && diff[i] > med * 5f && diff[i] >= diff[i - 1] && diff[i] > diff[i + 1] * 1.8f) { out += (i * stepMs).toLong() to false; i += 10; continue }
            i++
        }
        return out
    }
}
