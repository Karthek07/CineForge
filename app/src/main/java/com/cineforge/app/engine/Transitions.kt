@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import com.cineforge.app.safeIn
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import com.cineforge.app.model.Project
import com.cineforge.app.model.Transition
import com.cineforge.app.model.VideoClip
import kotlin.math.max
import kotlin.math.min

/**
 * Transitions. [shader] is the id the GPU program switches on. [cross] ones are true two-shot
 * blends (both shots on screen together, see CrossTransitionEffect) - the Hollywood set shown in
 * the app. The older single-shot looks are [hidden]: kept only so saved projects still play.
 */
enum class TransitionType(
    val id: String,
    val label: String,
    val category: String,
    val shader: Int,
    val variants: List<String>,
    val defaultMs: Long,
    val cross: Boolean = false,
    val hidden: Boolean = false,
) {
    // ---- the Hollywood set (two-shot)
    DISSOLVE("dissolve", "Film Dissolve", CAT_FILM, 21, listOf("Film", "Soft"), 1200, cross = true),
    DIP("dip", "Dip to Black", CAT_FILM, 22, listOf("Black", "White"), 1400, cross = true),
    LUMA_DISSOLVE("lumadis", "Luma Dissolve", CAT_FILM, 23, listOf("Highlights", "Shadows"), 1400, cross = true),
    FOCUS_DISSOLVE("focusdis", "Focus Dissolve", CAT_FILM, 24, emptyList(), 1400, cross = true),
    LIGHT_DISSOLVE("lightdis", "Light Dissolve", CAT_FILM, 25, listOf("Warm", "Neutral"), 1300, cross = true),
    FLARE_WIPE("flarewipe", "Flare Wipe", CAT_FILM, 26, listOf("Left", "Right"), 1100, cross = true),
    SEAMLESS_WHIP("swhip", "Seamless Whip", CAT_FILM, 27, DIRS, 600, cross = true),
    SEAMLESS_PUSH("spush", "Seamless Push", CAT_FILM, 28, listOf("In", "Out"), 800, cross = true),
    SOFT_WIPE("softwipe", "Soft Wipe", CAT_FILM, 29, DIRS, 1000, cross = true),
    /** Someone crossing the first shot wipes it away: the next shot appears behind them as they pass. */
    PASSING("passing", "Passing Person", CAT_FILM, 30, listOf("Auto", "To the right", "To the left"), 1200, cross = true),

    // ---- legacy single-shot looks (hidden)
    WHIP("whip", "Whip Pan", CAT_CAMERA, 1, DIRS, 450, hidden = true),
    ZOOM_PUNCH("zoom", "Zoom Punch", CAT_CAMERA, 2, listOf("In", "Out"), 500, hidden = true),
    PUSH("push", "Push Slide", CAT_CAMERA, 3, DIRS, 700, hidden = true),
    SHAKE("shake", "Shake Impact", CAT_CAMERA, 4, emptyList(), 600, hidden = true),
    SPEED_RAMP("ramp", "Speed Ramp", CAT_CAMERA, 5, emptyList(), 1200, hidden = true),
    LIGHT_LEAK("leak", "Light Leak", CAT_LIGHT, 6, DIRS, 1200, hidden = true),
    FILM_BURN("burn", "Film Burn", CAT_LIGHT, 7, emptyList(), 1000, hidden = true),
    FLARE("flare", "Anamorphic Flare", CAT_LIGHT, 8, DIRS, 900, hidden = true),
    FLASH("flash", "Exposure Flash", CAT_LIGHT, 9, listOf("White", "Warm"), 500, hidden = true),
    DEFOCUS("defocus", "Rack Focus", CAT_LIGHT, 10, emptyList(), 900, hidden = true),
    LUMA("luma", "Luma Fade", CAT_STYLE, 11, listOf("Black", "White"), 1000, hidden = true),
    CHROMA("chroma", "Chromatic Split", CAT_STYLE, 12, DIRS, 500, hidden = true),
    GLASS("glass", "Glass Refraction", CAT_STYLE, 13, listOf("Shards", "Liquid"), 800, hidden = true),
    INK("ink", "Ink Reveal", CAT_STYLE, 14, listOf("Ink", "Smoke"), 1300, hidden = true),
    IRIS("iris", "Iris Reveal", CAT_STYLE, 15, listOf("Circle", "Diamond", "Box", "Star"), 900, hidden = true);

    companion object {
        fun of(id: String?): TransitionType? = entries.firstOrNull { it.id == id }

        /** What the app offers. */
        val VISIBLE = entries.filter { !it.hidden }

        /** "Mix of cinematic" picks: the ones that read well on any cut, never gimmicky. */
        val RANDOM_POOL = listOf(DISSOLVE, LUMA_DISSOLVE, FOCUS_DISSOLVE, LIGHT_DISSOLVE, SOFT_WIPE, SEAMLESS_WHIP, DIP)
    }
}

const val CAT_FILM = "Film"
const val CAT_CAMERA = "Camera"
const val CAT_LIGHT = "Lens & light"
const val CAT_STYLE = "Stylized"
private val DIRS = listOf("Left", "Right", "Up", "Down")

val EASINGS = listOf("Linear", "Smooth", "Expo", "Sine")

const val TRANSITION_MIN_MS = 200L
const val TRANSITION_MAX_MS = 2000L

/** One half of a transition, as seen by one clip, in that clip's timeline time (µs). */
data class TransitionHalf(
    val shader: Int,
    /** -1 = outgoing (end of the clip), +1 = incoming (start of the clip). */
    val side: Int,
    val halfUs: Long,
    val direction: Int,
    val intensity: Float,
    val easing: Int,
    val seed: Float,
)

/** The other shot of a two-shot transition: what to decode and where its cut point is. */
data class CrossOther(
    val clipId: String,
    val uri: String,
    val isImage: Boolean,
    val fps: Float,
    /** Source time (µs) of the other shot at the cut: its in-point (incoming) or out-point (outgoing). */
    val srcAtCutUs: Long,
    val speed: Double,
    val sourceDurationUs: Long,
    /** The other shot (the previous one, seen from the incoming side) has sound after its out-point to overlap with. */
    val hasAudioTail: Boolean = false,
)

/** One side of a two-shot transition as one clip sees it. [other] null = blend with black. */
data class CrossSide(
    val shader: Int,
    /** -1 = outgoing (end of this clip), +1 = incoming (start of this clip). */
    val side: Int,
    val halfUs: Long,
    val variant: Int,
    val intensity: Float,
    val easing: Int,
    val seed: Float,
    val other: CrossOther?,
    /** Opening / ending: the whole window is on this clip and blends with black. */
    val edge: Boolean = false,
)

data class CrossPlan(
    val clipId: String,
    val clipStartUs: Long,
    val clipLengthUs: Long,
    val selfSrcStartUs: Long,
    val selfSrcEndUs: Long,
    val selfUri: String,
    val selfIsImage: Boolean,
    val selfFps: Float,
    val incoming: CrossSide?,
    val outgoing: CrossSide?,
) {
    val isEmpty: Boolean get() = incoming == null && outgoing == null
}

/** Everything the transition GPU pass needs for one clip. */
data class ClipTransitions(
    val clipStartUs: Long,
    val clipLengthUs: Long,
    val incoming: TransitionHalf?,
    val outgoing: TransitionHalf?,
) {
    val isEmpty: Boolean get() = incoming == null && outgoing == null
}

object TransitionPlanner {

    /** Exact timeline length of a clip in µs (what Media3 will actually play). */
    fun clipLengthUs(c: VideoClip): Long =
        if (c.isImage) (c.endMs - c.startMs).coerceAtLeast(100L) * 1000L
        else ((c.endMs - c.startMs) * 1000.0 / c.speed).toLong().coerceAtLeast(1000L)

    private fun seedOf(id: String): Float = ((id.hashCode().toLong() and 0xFFFF) / 65535f) * 91.7f + 3.1f

    /**
     * The half-duration actually used for the cut before clip [i]. Never more than 45% of either
     * neighbouring clip, so a short clip can still carry transitions on both ends.
     */
    private fun halfUs(p: Project, i: Int, t: Transition): Long {
        val a = clipLengthUs(p.clips[i - 1])
        val b = clipLengthUs(p.clips[i])
        val want = t.durationMs.coerceIn(TRANSITION_MIN_MS, TRANSITION_MAX_MS) * 1000L / 2L
        return min(want, (min(a, b) * 0.45).toLong()).coerceAtLeast(20_000L)
    }

    fun plan(p: Project): List<ClipTransitions> {
        val byClip = p.prunedTransitions().associateBy { it.clipId }
        var start = 0L
        return p.clips.mapIndexed { i, c ->
            val len = clipLengthUs(c)
            val inT = if (i > 0) byClip[c.id] else null
            val outT = p.clips.getOrNull(i + 1)?.let { byClip[it.id] }
            // Opening / closing transitions use the whole duration on one clip.
            fun edgeUs(t: Transition) = min(t.durationMs.coerceIn(TRANSITION_MIN_MS, TRANSITION_MAX_MS) * 1000L, (len * 0.45).toLong())
                .coerceAtLeast(20_000L)
            fun half(t: Transition, side: Int, cutIndex: Int): TransitionHalf? {
                val type = TransitionType.of(t.type)?.takeIf { !it.cross } ?: return null
                return TransitionHalf(
                    shader = type.shader, side = side,
                    halfUs = if (cutIndex < 0) edgeUs(t) else halfUs(p, cutIndex, t),
                    direction = t.direction, intensity = t.intensity.coerceIn(0f, 1.5f),
                    easing = t.easing, seed = seedOf(t.clipId),
                )
            }
            val ct = ClipTransitions(
                clipStartUs = start, clipLengthUs = len,
                incoming = inT?.let { half(it, +1, i) } ?: if (i == 0) p.intro?.let { half(it, +1, -1) } else null,
                outgoing = outT?.let { half(it, -1, i + 1) } ?: if (i == p.clips.lastIndex) p.outro?.let { half(it, -1, -1) } else null,
            )
            start += len
            ct
        }
    }

    /**
     * Two-shot (cross) transitions per clip. The blend runs over the whole window around the cut:
     * the outgoing clip's tail shows the incoming shot's frames from *before* its in-point (its
     * handle) and the incoming clip's head shows the outgoing shot's frames after its out-point,
     * like a film editor's overlap - nothing is repeated and the timeline length never changes.
     * With no handle the picture holds on the edge frame. Opening / ending blend with black.
     */
    fun planCross(p: Project, uriOf: (VideoClip) -> String): List<CrossPlan> {
        val byClip = p.prunedTransitions().associateBy { it.clipId }
        var start = 0L
        return p.clips.mapIndexed { i, c ->
            val len = clipLengthUs(c)
            fun other(o: VideoClip?, srcAtCutUs: Long): CrossOther? = o?.let {
                CrossOther(it.id, uriOf(it), it.isImage, it.fps, srcAtCutUs, it.speed.toDouble(), it.sourceDurationMs * 1000L)
            }
            fun side(t: Transition?, side: Int, cutIndex: Int, o: VideoClip?, srcAtCutUs: Long): CrossSide? {
                t ?: return null
                val type = TransitionType.of(t.type)?.takeIf { it.cross } ?: return null
                val h = if (cutIndex < 0) min(t.durationMs.coerceIn(TRANSITION_MIN_MS, TRANSITION_MAX_MS) * 1000L, (len * 0.45).toLong()).coerceAtLeast(20_000L)
                else halfUs(p, cutIndex, t)
                return CrossSide(type.shader, side, h, t.direction, t.intensity.coerceIn(0.1f, 1.5f), t.easing, seedOf(t.clipId),
                    other(o, srcAtCutUs)?.copy(hasAudioTail = side > 0 && o != null && CrossAudio.hasTail(o, h)), edge = cutIndex < 0)
            }
            val prev = p.clips.getOrNull(i - 1)
            val next = p.clips.getOrNull(i + 1)
            val inT = if (i > 0) byClip[c.id] else p.intro
            val outT = if (next != null) byClip[next.id] else p.outro
            val cp = CrossPlan(
                clipId = c.id, clipStartUs = start, clipLengthUs = len,
                selfSrcStartUs = c.startMs * 1000L, selfSrcEndUs = c.endMs * 1000L,
                selfUri = uriOf(c), selfIsImage = c.isImage, selfFps = c.fps,
                incoming = side(inT, +1, if (i > 0) i else -1, prev, (prev?.endMs ?: 0L) * 1000L),
                outgoing = side(outT, -1, if (next != null) i + 1 else -1, next, (next?.startMs ?: 0L) * 1000L),
            )
            start += len
            cp
        }
    }

    /**
     * Speed-ramp speed curve for a clip, or null when no ramp touches it. Each ramp window keeps an
     * average speed of 1× (slow build-up, then a fast whip into the cut and back out), so the clip
     * still plays for exactly the same time and the timeline stays in sync.
     */
    fun rampSpeedProvider(c: VideoClip, ct: ClipTransitions): SpeedProvider? {
        val (s, v) = rampSegments(c, ct) ?: return null
        return object : SpeedProvider {
            override fun getSpeed(timeUs: Long): Float {
                var idx = 0
                for (i in s.indices) if (s[i] <= timeUs) idx = i else break
                return v[idx]
            }

            override fun getNextSpeedChangeTimeUs(timeUs: Long): Long {
                for (t in s) if (t > timeUs) return t
                return C.TIME_UNSET
            }
        }
    }

    /** Ramp segments of a clip: source offsets (µs from the clip's start) and their speeds, or null. */
    /** Hollywood speed-ramp presets: speed over equal slices of the clip's timeline time (average 1, so the length never changes). */
    val RAMP_PRESETS = listOf(
        "Hero" to doubleArrayOf(1.6, 1.6, 0.3, 0.3, 0.3, 1.6, 1.6),
        "Impact" to doubleArrayOf(2.0, 2.0, 2.0, 0.25, 0.25, 1.0, 1.0),
        "Dramatic" to doubleArrayOf(1.0, 0.5, 0.25, 0.25, 0.5, 1.0, 2.0),
        "Bullet time" to doubleArrayOf(2.5, 2.5, 0.2, 0.2, 0.2, 0.2, 2.5),
        "Slow finish" to doubleArrayOf(1.6, 1.6, 1.6, 1.2, 0.6, 0.3, 0.25),
    )

    /** Number of timeline slices a custom ramp is drawn with (smooth enough, few speed changes). */
    const val CUSTOM_SLICES = 16

    /** A custom ramp's control points, smoothly resampled (Catmull-Rom, in log speed) to [CUSTOM_SLICES]. */
    fun customCurve(points: List<Float>): DoubleArray {
        val l = points.map { kotlin.math.ln(it.coerceIn(0.1f, 8f).toDouble()) }
        val n = l.size
        return DoubleArray(CUSTOM_SLICES) { k ->
            val x = (k + 0.5) / CUSTOM_SLICES * (n - 1)
            val i = x.toInt().safeIn(0, n - 2); val t = x - i
            val p0 = l[(i - 1).coerceAtLeast(0)]; val p1 = l[i]; val p2 = l[i + 1]; val p3 = l[(i + 2).coerceAtMost(n - 1)]
            val v = 0.5 * (2 * p1 + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t * t + (-p0 + 3 * p1 - 3 * p2 + p3) * t * t * t)
            kotlin.math.exp(v)
        }
    }

    /** Speed points balanced so they average 1× (the clip keeps its length), as the graph shows them. */
    fun balanced(points: List<Float>): List<Float> {
        val m = customCurve(points).average()
        return points.map { (it / m).toFloat().coerceIn(0.1f, 8f) }
    }

    private fun presetSegments(c: VideoClip): Pair<LongArray, FloatArray>? {
        val curve = c.rampCurve?.takeIf { it.size >= 2 }?.let { customCurve(it) }
            ?: RAMP_PRESETS.getOrNull(c.rampPreset - 1)?.second ?: return null
        val mean = curve.average()
        val f = DoubleArray(curve.size) { curve[it] / mean }
        val base = c.speed.toDouble()
        val sliceTl = c.lengthMs * 1000.0 / f.size
        val starts = LongArray(f.size); val speeds = FloatArray(f.size)
        var src = 0.0
        for (i in f.indices) {
            starts[i] = src.toLong(); speeds[i] = (base * f[i]).coerceIn(0.1, 8.0).toFloat()
            src += sliceTl * base * f[i]
        }
        return starts to speeds
    }

    fun rampSegments(c: VideoClip, ct: ClipTransitions): Pair<LongArray, FloatArray>? {
        if (c.hasRamp) presetSegments(c)?.let { return it }
        val rampIn = ct.incoming?.takeIf { it.shader == TransitionType.SPEED_RAMP.shader }
        val rampOut = ct.outgoing?.takeIf { it.shader == TransitionType.SPEED_RAMP.shader }
        if (rampIn == null && rampOut == null) return null
        val base = c.speed.toDouble()
        val srcLenUs = (c.endMs - c.startMs) * 1000L
        // Speed factors over equal slices of timeline time; each list averages exactly 1.
        // Eases from normal speed into slow motion, then whips up to 2.5× at the cut.
        val curve = doubleArrayOf(0.85, 0.6, 0.5, 0.5, 0.6, 0.95, 1.5, 2.5)
        fun factors(intensity: Float): DoubleArray {
            val k = intensity.coerceIn(0f, 1.5f).toDouble()
            val m = if (k <= 1.0) k else 1.0 + (k - 1.0) * 0.4
            return DoubleArray(curve.size) { 1.0 + (curve[it] - 1.0) * m }
        }
        val starts = ArrayList<Long>()
        val speeds = ArrayList<Float>()
        fun add(at: Long, s: Double) {
            starts.add(at); speeds.add(s.coerceIn(0.1, 8.0).toFloat())
        }
        var src = 0L
        var headEnd = 0L
        if (rampIn != null) {
            val f = factors(rampIn.intensity).reversedArray() // fast out of the cut, settling to slow
            val slice = rampIn.halfUs.toDouble() / f.size
            for (x in f) {
                add(src, base * x)
                src += (slice * base * x).toLong()
            }
            headEnd = src
        }
        add(headEnd, base)
        if (rampOut != null) {
            val f = factors(rampOut.intensity)
            var at = max(headEnd, srcLenUs - (rampOut.halfUs * base).toLong())
            val slice = rampOut.halfUs.toDouble() / f.size
            for (x in f) {
                add(at, base * x)
                at += (slice * base * x).toLong()
            }
        }
        return starts.toLongArray() to speeds.toFloatArray()
    }
}
