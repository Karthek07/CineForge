@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import com.cineforge.app.model.Project
import com.cineforge.app.model.Transition
import com.cineforge.app.model.VideoClip
import kotlin.math.max
import kotlin.math.min

/** The 15 cinematic transitions. [shader] is the id the GPU program switches on. */
enum class TransitionType(
    val id: String,
    val label: String,
    val category: String,
    val shader: Int,
    val variants: List<String>,
    val defaultMs: Long,
) {
    WHIP("whip", "Whip Pan", CAT_CAMERA, 1, DIRS, 450),
    ZOOM_PUNCH("zoom", "Zoom Punch", CAT_CAMERA, 2, listOf("In", "Out"), 500),
    PUSH("push", "Push Slide", CAT_CAMERA, 3, DIRS, 700),
    SHAKE("shake", "Shake Impact", CAT_CAMERA, 4, emptyList(), 600),
    SPEED_RAMP("ramp", "Speed Ramp", CAT_CAMERA, 5, emptyList(), 1200),
    LIGHT_LEAK("leak", "Light Leak", CAT_LIGHT, 6, DIRS, 1200),
    FILM_BURN("burn", "Film Burn", CAT_LIGHT, 7, emptyList(), 1000),
    FLARE("flare", "Anamorphic Flare", CAT_LIGHT, 8, DIRS, 900),
    FLASH("flash", "Exposure Flash", CAT_LIGHT, 9, listOf("White", "Warm"), 500),
    DEFOCUS("defocus", "Rack Focus", CAT_LIGHT, 10, emptyList(), 900),
    LUMA("luma", "Luma Fade", CAT_STYLE, 11, listOf("Black", "White"), 1000),
    CHROMA("chroma", "Chromatic Split", CAT_STYLE, 12, DIRS, 500),
    GLASS("glass", "Glass Refraction", CAT_STYLE, 13, listOf("Shards", "Liquid"), 800),
    INK("ink", "Ink Reveal", CAT_STYLE, 14, listOf("Ink", "Smoke"), 1300),
    IRIS("iris", "Iris Reveal", CAT_STYLE, 15, listOf("Circle", "Diamond", "Box", "Star"), 900);

    companion object {
        fun of(id: String?): TransitionType? = entries.firstOrNull { it.id == id }

        /** Picks that suit "Random cinematic" (all of them read well on any cut). */
        val RANDOM_POOL = listOf(WHIP, ZOOM_PUNCH, PUSH, SHAKE, LIGHT_LEAK, FILM_BURN, FLARE, FLASH, DEFOCUS, CHROMA, GLASS, INK)
    }
}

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
                val type = TransitionType.of(t.type) ?: return null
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
    fun rampSegments(c: VideoClip, ct: ClipTransitions): Pair<LongArray, FloatArray>? {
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
