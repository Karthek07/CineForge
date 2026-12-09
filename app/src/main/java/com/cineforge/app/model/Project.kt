package com.cineforge.app.model

import com.cineforge.app.engine.ClipTransform
import com.cineforge.app.engine.GradeParams
import com.cineforge.app.engine.KeyTrack
import com.cineforge.app.engine.MaskTrackLink
import com.cineforge.app.engine.StabSettings
import kotlinx.serialization.Serializable
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(10)

/** A video or photo on the main track. Times are in milliseconds of the SOURCE file. */
@Serializable
data class VideoClip(
    val id: String = newId(),
    val uri: String,
    val name: String = "",
    val sourceDurationMs: Long,
    val startMs: Long = 0L,
    val endMs: Long = sourceDurationMs,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val width: Int = 0,
    val height: Int = 0,
    val colorTransfer: Int = 0,
    val fps: Float = 30f,
    val isImage: Boolean = false,
    /** This clip's own grade. null = follows the project grade. */
    val grade: GradeParams? = null,
    /** Position / scale / rotation / crop in the movie frame (static values; keyframes override). */
    val transform: ClipTransform = ClipTransform(),
    /** Keyframe tracks for grade values ("exposure", "hslHue.3" …) and transform ("tx.scale" …). */
    val keyframes: List<KeyTrack> = emptyList(),
    /** Video stabilization (null = never analysed). */
    val stab: StabSettings? = null,
    /** Masks of this clip's grade that follow a tracked subject. */
    val maskTracks: List<MaskTrackLink> = emptyList(),
) {
    /** Source time (µs) for a position [localMs] on the timeline inside this clip. */
    fun sourceUsAt(localMs: Long): Long =
        startMs * 1000L + (localMs.coerceIn(0L, lengthMs) * 1000.0 * (if (isImage) 1f else speed)).toLong()

    /** Timeline position inside this clip (ms) of source time [srcUs]. */
    fun localMsOf(srcUs: Long): Long =
        ((srcUs - startMs * 1000L) / 1000.0 / (if (isImage) 1f else speed)).toLong()

    fun track(id: String): KeyTrack? = keyframes.firstOrNull { it.id == id && it.keys.isNotEmpty() }

    /** Length on the timeline (after speed). */
    val lengthMs: Long get() = ((endMs - startMs) / speed).toLong().coerceAtLeast(1L)
    val isHdr: Boolean get() = colorTransfer == 6 || colorTransfer == 7
}

/** One audio layer: music, voice-over, a sound effect or audio taken from a video. */
@Serializable
data class AudioClip(
    val id: String = newId(),
    val uri: String,
    val name: String = "",
    val kind: String = KIND_MUSIC,
    val sourceDurationMs: Long,
    val startMs: Long = 0L,
    val endMs: Long = sourceDurationMs,
    val offsetMs: Long = 0L,
    val volume: Float = 1f,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
) {
    val lengthMs: Long get() = (endMs - startMs).coerceAtLeast(1L)

    companion object {
        const val KIND_MUSIC = "music"
        const val KIND_VOICE = "voice"
        const val KIND_SFX = "sfx"
        const val KIND_VIDEO = "video"
    }
}

/**
 * A transition on the cut that sits just BEFORE the clip [clipId] (so the first clip never has one).
 * Cut-centred: the effect runs on the last half of the outgoing clip and the first half of the
 * incoming clip, so the timeline length never changes.
 */
@Serializable
data class Transition(
    val clipId: String,
    val type: String,
    val durationMs: Long = 600L,
    /** Meaning depends on the type: 0..3 = left/right/up/down, or a variant (black/white, shape). */
    val direction: Int = 0,
    val intensity: Float = 1f,
    val easing: Int = 1,
)

@Serializable
data class Project(
    val id: String = newId(),
    val name: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val aspect: String = ASPECT_16_9,
    val clips: List<VideoClip> = emptyList(),
    val audio: List<AudioClip> = emptyList(),
    val grade: GradeParams = GradeParams(),
    val lutUri: String? = null,
    val lutName: String? = null,
    val transitions: List<Transition> = emptyList(),
) {
    /** The transition on the cut before clip [clipId], if any. */
    fun transitionBefore(clipId: String): Transition? = transitions.firstOrNull { it.clipId == clipId }

    /** Drops transitions whose cut no longer exists (clip deleted or moved to the front). */
    fun prunedTransitions(): List<Transition> {
        if (transitions.isEmpty()) return transitions
        val valid = clips.drop(1).map { it.id }.toSet()
        return transitions.filter { it.clipId in valid }.distinctBy { it.clipId }
    }

    fun totalMs(): Long = clips.sumOf { it.lengthMs }

    /** Where clip [index] starts on the timeline. */
    fun clipStartMs(index: Int): Long = clips.take(index).sumOf { it.lengthMs }

    /** Index of the clip under timeline position [ms], or -1. */
    fun clipIndexAt(ms: Long): Int {
        var t = 0L
        clips.forEachIndexed { i, c ->
            if (ms >= t && ms < t + c.lengthMs) return i
            t += c.lengthMs
        }
        return if (clips.isNotEmpty() && ms >= t) clips.lastIndex else -1
    }

    companion object {
        const val ASPECT_16_9 = "16:9"
        const val ASPECT_9_16 = "9:16"
        const val ASPECT_1_1 = "1:1"
        const val ASPECT_239 = "2.39:1"
        const val ASPECT_4_3 = "4:3"
        const val ASPECT_3_4 = "3:4"
        const val ASPECT_4_5 = "4:5"

        /** Movie frame width / height. */
        fun aspectRatio(aspect: String): Float = when (aspect) {
            ASPECT_9_16 -> 9f / 16f
            ASPECT_1_1 -> 1f
            ASPECT_239 -> 2.39f
            ASPECT_4_3 -> 4f / 3f
            ASPECT_3_4 -> 3f / 4f
            ASPECT_4_5 -> 4f / 5f
            else -> 16f / 9f
        }
    }
}
