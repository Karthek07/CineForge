package com.cineforge.app.model

import com.cineforge.app.safeIn
import com.cineforge.app.engine.ClipTransform
import com.cineforge.app.engine.GradeParams
import com.cineforge.app.engine.KeyTrack
import com.cineforge.app.engine.MaskTrackLink
import com.cineforge.app.engine.StabSettings
import kotlinx.serialization.Serializable
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(10)

@Serializable
data class ClipBefore(val grade: GradeParams? = null, val transform: ClipTransform = ClipTransform(), val keyframes: List<KeyTrack> = emptyList(), val speed: Float = 1f)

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
    /** False when the file has no sound (overlays then get no audio layer). */
    val hasAudio: Boolean = true,
    /** Slow motion gets generated in-between frames (optical flow) so it plays fluidly. */
    val smoothSlowMo: Boolean = true,
    /** Hollywood speed ramp preset (1-based index in TransitionPlanner.RAMP_PRESETS), 0 = none. */
    val rampPreset: Int = 0,
    /** Your own speed ramp: speed points (×, before balancing) evenly across the clip; overrides the preset. */
    val rampCurve: List<Float>? = null,
    /** Night denoise (motion-compensated temporal), 0 = off. */
    val denoise: Float = 0f,
    /** Colour match to a reference clip: OKLab mul L,a,b then add L,a,b (6 values), null = none. */
    val match: List<Float>? = null,
    val matchAmount: Float = 1f,
    /** Superpower VFX on this clip (cloak, teleport, speed trails, portal, remove), null = none. */
    val powers: ClipPowers? = null,
    /** Empty space on the main track (black), made when the magnet is off. */
    val gap: Boolean = false,
    /** Compound clip: id of the sequence inside it ([Project.nested]); [uri] is that sequence, rendered. */
    val nest: String? = null,
    /** 3D camera move (photos). */
    val cam3d: Cam3D? = null,
    /** Memories (photos and videos) around, behind or inside the person of this clip. */
    val memories: com.cineforge.app.engine.Memories? = null,
    /** How the clip was before a template or shot changed it (Reset in Templates goes back to it). */
    val before: ClipBefore? = null,
) {
    /** Source time (µs) for a position [localMs] on the timeline inside this clip. */
    /** True when a preset or custom speed ramp is on. */
    val hasRamp: Boolean get() = !isImage && (rampPreset > 0 || rampCurve != null)

    fun sourceUsAt(localMs: Long): Long =
        startMs * 1000L + (localMs.safeIn(0L, lengthMs) * 1000.0 * (if (isImage) 1f else speed)).toLong()

    /** Timeline position inside this clip (ms) of source time [srcUs]. */
    fun localMsOf(srcUs: Long): Long =
        ((srcUs - startMs * 1000L) / 1000.0 / (if (isImage) 1f else speed)).toLong()

    fun track(id: String): KeyTrack? = keyframes.firstOrNull { it.id == id && it.keys.isNotEmpty() }

    /** Length on the timeline (after speed). */
    val lengthMs: Long get() = ((endMs - startMs) / speed).toLong().coerceAtLeast(1L)
    val isHdr: Boolean get() = colorTransfer == 6 || colorTransfer == 7
}

/** A point of a volume line: [t] ms in the source file, [db] louder / quieter than the layer's volume. */
@Serializable
data class VolPoint(val t: Long, val db: Float) {
    companion object { const val MIN_DB = -40f; const val MAX_DB = 12f }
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
    /** The untouched original, when this layer is a processed copy (dialogue cleanup, room, music fit). */
    val original: String? = null,
    /** Track it was put on (0 = first under the video); [Project.audioLanes] resolves overlaps. */
    val lane: Int = 0,
    /** Volume line: points at source times (ms), sorted. Empty = flat. */
    val env: List<VolPoint> = emptyList(),
    /** Sound detached from this main clip: it stays in sync with that clip's picture. */
    val link: String? = null,
    /** Detached by a J or L cut (goes back into its clip when the cut is made straight). */
    val split: Boolean = false,
) {
    /** The volume line at source time [t] ms. */
    fun dbAt(t: Long): Float {
        if (env.isEmpty()) return 0f
        val i = env.indexOfFirst { it.t > t }
        if (i == 0) return env[0].db
        if (i < 0) return env.last().db
        val a = env[i - 1]; val b = env[i]
        return a.db + (b.db - a.db) * (t - a.t) / (b.t - a.t).coerceAtLeast(1L)
    }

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
) {
    companion object { const val INTRO = "@intro"; const val OUTRO = "@outro" }
}

/** Green / blue screen key. Colour is 0xRRGGBB of the screen. */
@Serializable
data class ChromaKey(
    val enabled: Boolean = true,
    val color: Int = 0x00B140,
    /** How much of the screen colour range is removed (0..1). */
    val strength: Float = 0.5f,
    /** Edge softness: blur of the matte (0..1). */
    val softness: Float = 0.15f,
    /** Spill suppression: removes the screen colour cast on the subject (0..1). */
    val spill: Float = 0.6f,
    /** Choke: + shrinks the matte edge, − grows it (−1..1). */
    val choke: Float = 0f,
)

/** PiP frame: shape mask, border and drop shadow (sizes in fractions of the picture's short side). */
@Serializable
data class OverlayShape(
    /** 0 = full picture (rectangle), 1 = rounded rectangle, 2 = circle / ellipse. */
    val kind: Int = 0,
    val corner: Float = 0.12f,
    val feather: Float = 0f,
    val borderWidth: Float = 0f,
    val borderColor: Int = 0xFFFFFF,
    val shadow: Float = 0f,
    val shadowBlur: Float = 0.08f,
    val shadowX: Float = 0.02f,
    val shadowY: Float = 0.03f,
)

/** In / out animation of an overlay. Types: 0 none, 1 fade, 2 slide, 3 zoom, 4 pop. */
@Serializable
data class OverlayAnim(
    val inType: Int = 0,
    val inMs: Long = 500L,
    val outType: Int = 0,
    val outMs: Long = 500L,
    /** Slide direction: 0 left, 1 right, 2 up, 3 down (where it comes from / goes to). */
    val inDir: Int = 0,
    val outDir: Int = 1,
)

/** Overlay attached to a subject tracked in a main-track clip. */
@Serializable
data class OverlayFollow(
    val clipId: String,
    /** Box track sidecar (filesDir/tracks). */
    val data: String,
    val offX: Float = 0f,
    val offY: Float = 0f,
    /** Subject height in frame heights when attached (for follow size). */
    val refH: Float = 0f,
    val followSize: Boolean = true,
    val scale0: Float = 1f,
)

/**
 * A video or photo on an overlay track above the main video. [clip] carries the media, trim,
 * transform (crop / position / scale / rotation), keyframes and grade exactly like a main clip, so
 * every clip tool works on it; [offsetMs] is where it starts on the timeline.
 */
@Serializable
data class OverlayClip(
    val clip: VideoClip,
    val offsetMs: Long = 0L,
    /** 0 = just above the main video, 1 = above layer 0. */
    val layer: Int = 0,
    val blend: Int = BLEND_NORMAL,
    val key: ChromaKey? = null,
    val shape: OverlayShape = OverlayShape(),
    val anim: OverlayAnim = OverlayAnim(),
    val follow: OverlayFollow? = null,
    /** Graded exactly like this main clip (object-removal patches), live. */
    val gradeLike: String? = null,
    /** Greyscale mask image (white = show), in the overlay picture's own coordinates (Clone / twins). */
    val mask: String? = null,
    /** Surface track (3D titles): the overlay sticks to the scene with its perspective. */
    val plane: PlaneTrack? = null,
    /** Where it stands in the shot: 0 in front, 1 behind the people in it, 2 only inside their silhouette. */
    val people: Int = PEOPLE_FRONT,
    /** Inside a silhouette: the rest of the shot fades to black (−1) … white (+1). */
    val backdrop: Float = 0f,
    /** Background light bending around the edges, 0..1. */
    val wrap: Float = 0f,
    /** Shadow cast on the ground, 0..1; [castLen] < 0 falls away from the camera, > 0 towards it; [castDir] −1 left … 1 right. */
    val cast: Float = 0f,
    val castLen: Float = -0.35f,
    val castDir: Float = 0.5f,
    /** Adjustment layer: no picture of its own; its grade is applied to everything below it. */
    val adjust: Boolean = false,
    /** Title animation (index in TitleFx.NAMES), how long it takes to come in, and where each letter stands in the picture
     *  (x0, x1, y0, y1 for every letter, 0..1, y down, in reading order). */
    val titleFx: Int = 0,
    val titleMs: Long = 1500L,
    val letters: List<Float> = emptyList(),
    /** Word-by-word caption: when each word starts (ms into the overlay), [letters] then holds one cell per word; look and accent colour. */
    val words: List<Long> = emptyList(),
    val wordFx: Int = 0,
    val accent: Int = 0xFFD54A,
    /** A new place for the people in the shot: this picture stands behind them and lights them. */
    val place: NewPlace? = null,
) {
    val id: String get() = clip.id
    val endMs: Long get() = offsetMs + clip.lengthMs

    companion object {
        const val PEOPLE_FRONT = 0
        const val PEOPLE_BEHIND = 1
        const val PEOPLE_INSIDE = 2
        const val BLEND_NORMAL = 0
        val BLEND_NAMES = listOf("Normal", "Screen", "Multiply", "Overlay", "Soft light", "Add", "Lighten", "Darken", "Difference")
    }
}

/** How people sit in their new place, all 0..1: light matched, lens blur of the place, light around the edges, ground shadow ([shadeDir] −1 left … 1 right). */
@Serializable
data class NewPlace(val match: Float = 0.7f, val soft: Float = 0.35f, val wrap: Float = 0.45f, val shade: Float = 0.7f, val shadeDir: Float = 0.4f)

/** 3D camera move on a photo: kind, how far, and the folder with its depth. */
@Serializable
data class Cam3D(val move: Int = 0, val amount: Float = 0.6f, val data: String = "")

/** Per frame (composition µs): homography from the first frame's surface to this frame's, normalised 0..1 coords, 9 floats each. */
@Serializable
data class PlaneTrack(val times: List<Long>, val h: List<Float>)

/**
 * Superpowers for one clip. Everything works on one target (a person or an object, found again in every
 * frame by AI), and on a clean background plate (the scene without the target, built from the clip
 * itself, following the camera).
 */
@Serializable
data class ClipPowers(
    /** 0 = everyone in the shot, 1 = the tapped person, 2 = the tapped object. */
    val target: Int = 0,
    /** Box track of the tapped person / object (file), null = whole frame. */
    val track: String? = null,
    /** Clean background (PNG) and the camera track that keeps it in place (file, null = locked-off). */
    val plate: String? = null,
    val cam: String? = null,
    /** Plate canvas in first-frame coordinates (x0, y0, x1, y1; the frame is 0..1). */
    val plateBox: List<Float> = listOf(0f, 0f, 1f, 1f),
    val events: List<PowerEvent> = emptyList(),
    /** Hand touch-ups of the AI selection. */
    val fixes: List<MaskFix> = emptyList(),
    /** Effects stay locked to the scene (camera track [cam]); [lockAtUs] = when the grade effects were placed. */
    val lock: Boolean = false,
    val lockAtUs: Long = 0L,
)

/**
 * A brush touch-up of the selection around [atUs] (± [holdUs]). Strokes are x, y, r triples: relative to the
 * target's box (follow it) when [rel], else first-frame coordinates (follow the camera) or source coordinates.
 */
@Serializable
data class MaskFix(val atUs: Long, val holdUs: Long, val add: Boolean, val strokes: List<Float>, val rel: Boolean = false, val f0: Boolean = false)

/** One power at a source time [atUs] (µs) lasting [durUs]. */
@Serializable
data class PowerEvent(
    val kind: Int,
    val atUs: Long,
    val durUs: Long = 1_000_000L,
    /** Cloak: 0 dissolve away, 1 glass shimmer. Teleport: 0 out, 1 in. Trails: 0 echo, 1 lightning. */
    val style: Int = 0,
    /** 0 white-blue, 1 gold, 2 red, 3 green, 4 violet. */
    val color: Int = 0,
    val strength: Float = 1f,
    val x: Float = 0.5f,
    val y: Float = 0.55f,
    val size: Float = 0.32f,
    /** Portal: what's on the other side (image uri). Freeze: the still frame. */
    val image: String? = null,
    /** Freeze: the target's mask in the still frame. */
    val image2: String? = null,
    /** Position (x, y) is in first-frame coordinates: it stays put in the scene as the camera moves. */
    val f0: Boolean = false,
) {
    companion object {
        const val REMOVE = 1; const val CLOAK = 2; const val TELEPORT = 3; const val TRAILS = 4; const val PORTAL = 5
        const val FREEZE = 6; const val DUST = 7; const val CLONES = 8
        /** Powers that take the target away (need the clean background). */
        fun needsPlate(k: Int) = k == REMOVE || k == CLOAK || k == TELEPORT || k == FREEZE || k == DUST
    }
}

/** Mastering: target loudness (LUFS), measured make-up gain, peak ceiling (dBTP), dialogue EQ. */
@Serializable
data class MasterSettings(
    val on: Boolean = true,
    val targetLufs: Float = -14f,
    val gainDb: Float = 0f,
    val ceilingDb: Float = -1f,
    val dialogueEq: Boolean = true,
    val measuredLufs: Float = 0f,
)

/** One camera angle of a multicam edit; [offsetMs] = where its first frame sits on the timeline. */
@Serializable
data class McAngle(
    val uri: String,
    val name: String,
    val durationMs: Long,
    val offsetMs: Long,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Float = 30f,
    val colorTransfer: Int = 0,
    val hasAudio: Boolean = true,
)

@Serializable
data class Project(
    val id: String = newId(),
    val name: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val aspect: String = ASPECT_16_9,
    /** The user picked the frame himself; otherwise it follows the first clip ("Original"). */
    val frameSet: Boolean = false,
    val clips: List<VideoClip> = emptyList(),
    val audio: List<AudioClip> = emptyList(),
    val grade: GradeParams = GradeParams(),
    val lutUri: String? = null,
    val lutName: String? = null,
    val transitions: List<Transition> = emptyList(),
    val overlays: List<OverlayClip> = emptyList(),
    /** Opening transition into the first clip (from black / flash / blur …). */
    val intro: Transition? = null,
    /** Closing transition out of the last clip. */
    val outro: Transition? = null,
    /** A photo edit (one still, graded and saved as a photo) instead of a video. */
    val isPhoto: Boolean = false,
    /** Music ducks (gets quieter) while the video's own sound — voices — plays. */
    val duckMusic: Boolean = false,
    val duckDb: Float = -12f,
    /** Cinema mastering of the final mix (null = off). */
    val master: MasterSettings? = null,
    /** Superpowers export in cinema quality (full-size AI masks and backgrounds; slower). */
    val cinemaFx: Boolean = false,
    /** 1 = already moved to the high-quality defaults. */
    val quality: Int = 0,
    /** Synthesised transition sounds: 0 off, 1 whoosh, 2 whoosh + low hit. */
    val transitionSfx: Int = 0,
    /** Multicam: the synced camera angles (offsets on this project's timeline). Empty = not a multicam edit. */
    val multicam: List<McAngle> = emptyList(),
    /** Film motion blur: shutter angle (0 off, 90..360; 180 = classic film). */
    val shutterDeg: Int = 0,
    /** True 24p: 30/60 fps clips are resampled onto film cadence by motion, not dropped frames. */
    val cine24: Boolean = false,
    /** Auto Grade settings last used (genre name, strength, bars, film finish). */
    val autoGenre: String? = null,
    val autoStrength: Float = 0.8f,
    val autoBars: Boolean = false,
    val autoFinish: Boolean = true,
    /** Timeline markers (ms). */
    val markers: List<Long> = emptyList(),
    /** Main track closes up by itself. Off = clips can stand anywhere, with empty space between them. */
    val magnetic: Boolean = true,
    /** Track switches: "v" main video, "o0", "o1" … overlay tracks, "a0", "a1" … audio tracks. */
    val trackOff: List<String> = emptyList(),
    val trackLock: List<String> = emptyList(),
    val trackSolo: List<String> = emptyList(),
    /** The sequences inside compound clips. */
    val nested: List<Project> = emptyList(),
    /** Text read out while recording a voice-over. */
    val script: String = "",
    /** The film's own grade before a template went on the whole video. */
    val gradeBefore: GradeParams? = null,
) {
    fun overlay(id: String): OverlayClip? = overlays.firstOrNull { it.id == id }

    /** A main clip or an overlay's clip by id. */
    fun findClip(id: String): VideoClip? = clips.firstOrNull { it.id == id } ?: overlay(id)?.clip

    fun isOverlay(id: String): Boolean = overlays.any { it.id == id }

    /** Timeline start (ms) of a main clip or overlay, or null. */
    fun startMsOf(id: String): Long? {
        val i = clips.indexOfFirst { it.id == id }
        if (i >= 0) return clipStartMs(i)
        return overlay(id)?.offsetMs
    }

    /** Replaces the clip [id] (main track or overlay) with [f] of it. */
    fun mapClip(id: String, f: (VideoClip) -> VideoClip): Project =
        if (clips.any { it.id == id }) copy(clips = clips.map { if (it.id == id) f(it) else it })
        else copy(overlays = overlays.map { if (it.id == id) it.copy(clip = f(it.clip)) else it })

    fun mapOverlay(id: String, f: (OverlayClip) -> OverlayClip): Project =
        copy(overlays = overlays.map { if (it.id == id) f(it) else it })

    /** The transition on the cut before clip [clipId], if any. */
    fun transitionBefore(clipId: String): Transition? = when (clipId) {
        Transition.INTRO -> intro
        Transition.OUTRO -> outro
        else -> transitions.firstOrNull { it.clipId == clipId }
    }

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
            ASPECT_16_9 -> 16f / 9f
            else -> aspect.split(":").mapNotNull { it.toFloatOrNull() }.let { if (it.size == 2 && it[0] > 0f && it[1] > 0f) it[0] / it[1] else 16f / 9f }
        }

        /** The frame of the footage itself: a usual shape when it is one, else its own numbers. */
        fun original(w: Int, h: Int): String {
            if (w <= 0 || h <= 0) return ASPECT_16_9
            val r = w.toFloat() / h
            listOf(ASPECT_16_9, ASPECT_9_16, ASPECT_4_3, ASPECT_3_4, ASPECT_1_1, ASPECT_239, ASPECT_4_5).firstOrNull { kotlin.math.abs(aspectRatio(it) / r - 1f) < 0.02f }?.let { return it }
            return if (r >= 1f) "%.2f:1".format(java.util.Locale.US, r) else "1:%.2f".format(java.util.Locale.US, 1f / r)
        }
    }
}
