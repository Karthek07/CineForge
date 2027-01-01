@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import com.cineforge.app.safeIn
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.SpeedParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.DefaultGainProvider
import androidx.media3.common.audio.GainProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import com.cineforge.app.model.AudioClip
import com.cineforge.app.model.Project
import com.cineforge.app.model.VideoClip
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns a [Project] into a Media3 [Composition]: sequence 0 is the main video track (with its own
 * audio), every audio layer is its own audio-only sequence placed with a leading gap. The same
 * function feeds the live preview and the final export, so what you see is what you get.
 */
object CompositionFactory {

    /** Canvas size for the project's aspect ratio, [shortSide] px on the short edge, even numbers. */
    fun canvasSize(aspect: String, shortSide: Int): Pair<Int, Int> {
        fun even(v: Float) = ((v / 2f).roundToInt() * 2).coerceAtLeast(2)
        val r = Project.aspectRatio(aspect)
        // The short edge gets [shortSide]; the long edge follows the ratio.
        return if (r >= 1f) even(shortSide * r) to shortSide else shortSide to even(shortSide / r)
    }

    /** [mix] = also keep HDR when standard clips or photos are in the film ([HdrMix]). */
    fun hdrMode(project: Project, keepHdr: Boolean, mix: Boolean = false): Int {
        val clips = project.clips.filter { !it.isImage }
        val allHdr = clips.isNotEmpty() && clips.all { it.isHdr } && project.clips.none { it.isImage }
        return if (keepHdr && (allHdr || mix && HdrMix.mixed(project))) Composition.HDR_MODE_KEEP_HDR
        else Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL
    }

    fun build(project: Project, holder: ParamsHolder, shortSide: Int, hdrMode: Int, preview: Boolean = false, targetFps: Int = 0, deep: Boolean = false, rate: Float = 0f, fill: Boolean = false, previewCap: Boolean = false, proxyOf: (VideoClip) -> String? = { null }): Composition? {
        com.cineforge.app.CrashLog.log("comp", "build ${if (preview) "preview" else "export"} ${project.clips.size} clips, ${project.overlays.size} overlays, short side $shortSide, hdr $hdrMode, powers ${project.clips.count { it.powers != null }}")
        if (project.clips.isEmpty()) return null
        runCatching { org.opencv.android.OpenCVLoader.initLocal() }
        val (w, h) = canvasSize(project.aspect, shortSide)
        val plan = TransitionPlanner.plan(project)
        // Two-shot transitions decode the other shot themselves: the proxy in the preview, the original in the export.
        val cross = TransitionPlanner.planCross(project) { c -> (if (preview) proxyOf(c) else null) ?: c.uri }
        val hasOverlays = project.overlays.isNotEmpty()
        // An HDR film takes the kind of HDR of its first HDR clip.
        val filmTransfer = project.clips.firstOrNull { it.isHdr }?.colorTransfer ?: 0
        val carry = HdrMix.testCarrier != null && !preview || hdrMode == Composition.HDR_MODE_KEEP_HDR && HdrMix.mixed(project)
        val items = project.clips.mapIndexed { i, c -> videoItem(c, plan[i], cross[i], holder, w, h, hasOverlays, preview, if (preview) proxyOf(c) else null, project.shutterDeg, project.cine24, deep, if (carry) HdrMix.carrier(project, c) else null, if (hdrMode == Composition.HDR_MODE_KEEP_HDR && c.isHdr && c.colorTransfer != filmTransfer) filmTransfer else 0, if (fill) rate else 0f, previewCap) }
        val main = EditedMediaItemSequence.withAudioAndVideoFrom(items)
        val total = project.totalMs()
        val sequences = mutableListOf(main)
        if (carry) carriedSound(project, plan, cross) { HdrMix.carrier(project, it) != null }?.let { sequences.add(it) }
        // Sound overlaps like the picture: the outgoing shot's sound runs on under the incoming one.
        CrossAudio.handleSequence(project, cross, total * 1000L) { c -> (if (preview) proxyOf(c) else null) ?: c.uri }?.let { sequences.add(it) }
        val act = if (project.duckMusic) SoundDesign.activity(project, total) else null
        val sound = ArrayList<Piece>()
        project.audio.forEach { a -> audioPiece(a, total, if (a.kind == AudioClip.KIND_MUSIC) act else null, project.duckDb)?.let { sound += it } }
        if (project.transitionSfx > 0) sfxSequence(project, total)?.let { sequences.add(it) }
        // Overlay videos keep their sound (an audio-only sequence placed at the overlay's start).
        project.overlays.filter { !it.clip.isImage && it.clip.hasAudio && it.clip.volume > 0.001f }.forEach { o ->
            val a = AudioClip(
                id = o.id, uri = o.clip.uri, sourceDurationMs = o.clip.sourceDurationMs,
                startMs = o.clip.startMs, endMs = o.clip.endMs, offsetMs = o.offsetMs, volume = o.clip.volume,
            )
            audioPiece(a, total)?.let { sound += it }
        }
        sequences += audioTracks(sound, total)
        val b = Composition.Builder(sequences).setHdrMode(hdrMode)
        // Export frame rate (e.g. 24 for film): frames are dropped evenly to the target rate.
        val fps = if (rate > 0f) 0 else if (targetFps > 0) targetFps else if (project.cine24 && !preview) 24 else 0
        // Cinema mastering on the final mix (make-up gain to the loudness target, dialogue EQ, limiter).
        val master = project.master?.takeIf { it.on }?.let { listOf<AudioProcessor>(MasterProcessor(it.gainDb, it.ceilingDb, it.dialogueEq)) } ?: emptyList()
        val vfx = if (fps > 0) listOf<androidx.media3.common.Effect>(androidx.media3.effect.FrameDropEffect.createDefaultFrameDropEffect(fps.toFloat()))
            // The export: every frame exactly on time, none missing.
            else if (rate > 0f && !preview) listOf<androidx.media3.common.Effect>(FrameRateEffect(rate, deep)) else emptyList()
        if (master.isNotEmpty() || vfx.isNotEmpty()) b.setEffects(Effects(master, vfx))
        return b.build()
    }

    private fun constantSpeed(speed: Float) = object : SpeedProvider {
        override fun getSpeed(timeUs: Long): Float = speed
        override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
    }

    /** A clip's own sound: volume, click-free ends, or the sound overlap of a two-shot transition. */
    private fun clipSound(c: VideoClip, cross: CrossPlan): MutableList<AudioProcessor> {
        val audio = mutableListOf<AudioProcessor>()
        val env = CrossAudio.mainEnvelope(c, cross)
        if (env != null) audio.add(GainProcessor(env))
        else if (!c.isImage && c.hasAudio) {
            // Click-free cuts: 12 ms fades at both ends of every clip.
            val vol = c.volume.coerceIn(0f, 1f)
            val lenUs = c.lengthMs * 1000L
            val f = 12_000L.coerceAtMost(lenUs / 4)
            audio.add(GainProcessor(DefaultGainProvider.Builder(vol)
                .addFadeAt(0L, f, DefaultGainProvider.FadeProvider { i, d -> vol * i.toFloat() / d.toFloat() })
                .addFadeAt(lenUs - f, f, DefaultGainProvider.FadeProvider { i, d -> vol * (1f - i.toFloat() / d.toFloat()) })
                .build()))
        }
        return audio
    }

    /** Only the film's sound, mixed as in the film (for an audio file). Null when there is none. */
    fun buildSound(project: Project): Composition? {
        if (project.clips.isEmpty()) return null
        val plan = TransitionPlanner.plan(project); val cross = TransitionPlanner.planCross(project) { it.uri }
        val total = project.totalMs()
        val sequences = ArrayList<EditedMediaItemSequence>()
        carriedSound(project, plan, cross) { true }?.let { sequences += it }
        CrossAudio.handleSequence(project, cross, total * 1000L) { it.uri }?.let { sequences += it }
        val act = if (project.duckMusic) SoundDesign.activity(project, total) else null
        val sound = ArrayList<Piece>()
        project.audio.forEach { a -> audioPiece(a, total, if (a.kind == AudioClip.KIND_MUSIC) act else null, project.duckDb)?.let { sound += it } }
        if (project.transitionSfx > 0) sfxSequence(project, total)?.let { sequences += it }
        project.overlays.filter { !it.clip.isImage && it.clip.hasAudio && it.clip.volume > 0.001f }.forEach { o ->
            audioPiece(AudioClip(id = o.id, uri = o.clip.uri, sourceDurationMs = o.clip.sourceDurationMs, startMs = o.clip.startMs, endMs = o.clip.endMs, offsetMs = o.offsetMs, volume = o.clip.volume), total)?.let { sound += it }
        }
        sequences += audioTracks(sound, total)
        if (sequences.isEmpty()) return null
        val b = Composition.Builder(sequences)
        project.master?.takeIf { it.on }?.let { b.setEffects(Effects(listOf<AudioProcessor>(MasterProcessor(it.gainDb, it.ceilingDb, it.dialogueEq)), emptyList())) }
        return b.build()
    }

    /** The own sound of clips whose picture is drawn onto an HDR carrier ([HdrMix]), as a track of its own. */
    private fun carriedSound(p: Project, plan: List<ClipTransitions>, cross: List<CrossPlan>, carried: (VideoClip) -> Boolean): EditedMediaItemSequence? {
        fun heard(c: VideoClip) = carried(c) && !c.isImage && c.hasAudio && c.volume > 0.001f && HdrMix.hasSound(c.uri)
        if (p.clips.none { heard(it) }) return null
        val seq = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
        p.clips.forEachIndexed { i, c ->
            if (!heard(c)) { seq.addGap(c.lengthMs * 1000L); return@forEachIndexed }
            val mi = MediaItem.Builder().setUri(c.uri).setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.startMs).setEndPositionMs(c.endMs).build()).build()
            val b = EditedMediaItem.Builder(mi).setRemoveVideo(true).setDurationUs(c.sourceDurationMs * 1000L).setEffects(Effects(clipSound(c, cross[i]), emptyList()))
            val ramp = TransitionPlanner.rampSpeedProvider(c, plan[i])
            if (ramp != null) b.setSpeed(SpeedParameters(ramp, true)) else if (c.speed != 1f) b.setSpeed(SpeedParameters(constantSpeed(c.speed), true))
            seq.addItem(b.build())
        }
        return seq.build()
    }

    private fun videoItem(c: VideoClip, tr: ClipTransitions, cross: CrossPlan, holder: ParamsHolder, w: Int, h: Int, overlays: Boolean, preview: Boolean, proxy: String? = null, shutterDeg: Int = 0, cine24: Boolean = false, deep: Boolean = false, carrier: String? = null, match: Int = 0, fillTo: Float = 0f, cap: Boolean = false): EditedMediaItem {
        // Place every clip in the movie frame first (fit + keyframed transform, one bicubic resample
        // from the source pixels), run its transitions, then grade at the frame's resolution (so
        // bars, grain and vignette stay steady through camera moves and transitions).
        val ramp0 = TransitionPlanner.rampSpeedProvider(c, tr)
        val minSpeed = TransitionPlanner.rampSegments(c, tr)?.second?.minOrNull() ?: c.speed
        val smooth = if (c.isImage || !c.smoothSlowMo || carrier != null) 1 else SmoothMotionEffect.factorFor(c.fps, minSpeed)
        val video = buildList<Effect> {
            if (carrier != null) add(PictureEffect(holder, c))
            else if (match != 0) add(HdrMatch(match == 7))
            // Smooth slow motion first, so everything downstream sees the new frames like real ones.
            if (smooth > 1) add(SmoothMotionEffect(smooth, fine = !preview))
            // Night denoise on the camera frames, before anything else touches them.
            if (c.denoise > 0.001f && !c.isImage) add(DenoiseEffect(c.denoise, fine = !preview, deep = deep))
            // Film motion: shutter blur and / or true 24p, on clips at normal speed.
            val out24 = if (cine24 && c.fps > 26f) 24 else 0
            if ((shutterDeg > 0 || out24 > 0) && smooth <= 1 && carrier == null && !c.isImage && !c.hasRamp && kotlin.math.abs(c.speed - 1f) < 0.01f) add(CinemaMotionEffect(shutterDeg, out24, fine = !preview))
            // Another frame rate than the clip's: the frames in between are really made, not repeated or skipped.
            else if (fillTo > 0f && smooth <= 1 && carrier == null && !c.isImage && !c.hasRamp && kotlin.math.abs(c.speed - 1f) < 0.01f && FrameRate.needsNew(c.fps, fillTo)) add(CinemaMotionEffect(0, fillTo.roundToInt(), fine = !preview))
            // Superpowers on the camera frames (they need the picture as shot).
            if (!c.isImage && c.powers?.events?.isNotEmpty() == true) add(PowerFxEffect(holder, c.id))
            // A photo with depth: the camera really moves through it.
            if (c.isImage && c.cam3d != null) add(Photo3DEffect(holder, c.id, c.cam3d, fine = !preview))
            add(ClipTransformEffect(holder, c.id, w, h, deep = deep))
            // Memories around the person, in the finished framing.
            if (c.memories?.items?.isNotEmpty() == true) add(MemoriesEffect(holder, c.id, deep))
            if (!tr.isEmpty) add(CineTransitionEffect(tr, holder, deep))
            add(CineGradeEffect(holder, c.id, drawBars = !overlays, outPixels = w.toLong() * h, deep = deep))
            // Hollywood transitions: both shots on screen, each with its own framing and grade.
            if (!cross.isEmpty) add(CrossTransitionEffect(cross, holder, drawBars = !overlays, deep = deep))
            // Overlay tracks over this clip (blend modes, keys, grades), then the cinema bars.
            if (overlays) add(OverlayCompositeEffect(holder, c.id, w, h, deep))
            // Preview only: the viewer's pinch zoom (never in the export).
            if (preview) add(ViewZoomEffect(holder, w, h))
        }
        if (carrier != null) {
            val mi = MediaItem.Builder().setUri(carrier).setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(c.lengthMs).build()).build()
            return EditedMediaItem.Builder(mi).setRemoveAudio(true).setDurationUs(HdrMix.carrierMs() * 1000L).setEffects(Effects(emptyList(), video)).build()
        }
        if (c.isImage) {
            val len = (c.endMs - c.startMs).coerceAtLeast(100L)
            val mi = MediaItem.Builder().setUri(c.uri).setImageDurationMs(len).build()
            return EditedMediaItem.Builder(mi)
                .setDurationUs(len * 1000L)
                .setFrameRate(30)
                .setEffects(Effects(emptyList(), video))
                .build()
        }
        val clip = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(c.startMs)
            .setEndPositionMs(c.endMs)
            .build()
        // Preview plays the light editing proxy when there is one; export always reads the original.
        val mi = MediaItem.Builder().setUri(proxy ?: c.uri).setClippingConfiguration(clip).build()
        val audio = clipSound(c, cross)
        val b = EditedMediaItem.Builder(mi)
            .setDurationUs(c.sourceDurationMs * 1000L)
            .setEffects(Effects(audio, video))
        // A phone that can't play 60 fps with these effects plays an even 30 instead of a stuttering 60 (preview only).
        if (cap && preview && c.fps > 32f && !c.hasRamp && smooth <= 1 && kotlin.math.abs(c.speed - 1f) < 0.01f) b.setFrameRate(30)
        val ramp = TransitionPlanner.rampSpeedProvider(c, tr)
        if (ramp != null) b.setSpeed(SpeedParameters(ramp, /* shouldMaintainPitch= */ true))
        else if (c.speed != 1f) b.setSpeed(SpeedParameters(constantSpeed(c.speed), /* shouldMaintainPitch= */ true))
        return b.build()
    }

    /** Synthesised whoosh (and low hit) centred on every transition's cut. */
    private fun sfxSequence(p: Project, totalMs: Long): EditedMediaItemSequence? {
        val ctx = appContext ?: return null
        val byClip = p.prunedTransitions().associateBy { it.clipId }
        val cuts = mutableListOf<Pair<Long, Boolean>>()
        var start = 0L
        p.clips.forEachIndexed { i, c ->
            if (i > 0) byClip[c.id]?.let { t ->
                val ty = TransitionType.of(t.type)
                val heavy = ty == TransitionType.DIP || ty == TransitionType.SEAMLESS_PUSH || ty == TransitionType.FLARE_WIPE
                cuts += (start * 1000L) to heavy
            }
            start += c.lengthMs
        }
        if (cuts.isEmpty()) return null
        val whoosh = SoundDesign.sfx(ctx, "whoosh")
        val hit = SoundDesign.sfx(ctx, "hit")
        val seq = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
        var at = 0L
        val totalUs = totalMs * 1000L
        for ((cut, heavy) in cuts) {
            val s0 = cut - SoundDesign.SFX_PEAK_US
            if (s0 < at || s0 + SoundDesign.SFX_LEN_US > totalUs) continue
            if (s0 - at > 1_000L) seq.addGap(s0 - at)
            val f = if (p.transitionSfx >= 2 && heavy) hit else whoosh
            seq.addItem(
                EditedMediaItem.Builder(MediaItem.fromUri(android.net.Uri.fromFile(f)))
                    .setDurationUs(SoundDesign.SFX_LEN_US)
                    .setEffects(Effects(listOf<AudioProcessor>(GainProcessor(DefaultGainProvider.Builder(0.55f).build())), emptyList()))
                    .build(),
            )
            at = s0 + SoundDesign.SFX_LEN_US
        }
        if (at == 0L) return null
        if (totalUs - at > 1_000L) seq.addGap(totalUs - at)
        return seq.build()
    }

    /** Set once by the app (synthesised sounds live in its cache). */
    @Volatile var appContext: android.content.Context? = null

    /** A sound on the timeline: [at] and [len] in ms. */
    private class Piece(val at: Long, val len: Long, val item: EditedMediaItem)

    /** Sounds that don't overlap share one track, so any number of clips needs only as many decoders as sound at once. */
    private fun audioTracks(pieces: List<Piece>, totalMs: Long): List<EditedMediaItemSequence> {
        val tracks = ArrayList<ArrayList<Piece>>()
        for (p in pieces.sortedBy { it.at }) {
            (tracks.firstOrNull { it.last().at + it.last().len <= p.at } ?: ArrayList<Piece>().also { tracks += it }) += p
        }
        return tracks.map { tr ->
            val seq = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
            var at = 0L
            for (p in tr) { if (p.at > at) seq.addGap((p.at - at) * 1000L); seq.addItem(p.item); at = p.at + p.len }
            if (totalMs - at > 50L) seq.addGap((totalMs - at) * 1000L)
            seq.build()
        }
    }

    private fun audioPiece(a: AudioClip, totalMs: Long, act: BooleanArray? = null, duckDb: Float = -12f): Piece? {
        val offset = a.offsetMs.safeIn(0L, totalMs)
        val available = totalMs - offset
        if (available < 100L) return null
        val len = min(a.lengthMs, available)
        val vol = a.volume.coerceIn(0f, 1f)
        val boost = (vol * Math.pow(10.0, (a.env.maxOfOrNull { it.db } ?: 0f).coerceAtLeast(0f) / 20.0).toFloat()).coerceAtLeast(1f)
        // Never a hard start or stop: at least a few ms of fade, so cuts don't click.
        val fadeIn = min(a.fadeInMs, len / 2).coerceAtLeast(6L)
        val fadeOut = min(a.fadeOutMs, len / 2).coerceAtLeast(6L)
        val clip = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(a.startMs).setEndPositionMs(a.startMs + len).build()
        val gain = SoundDesign.DuckGain(vol, len * 1000L, fadeIn * 1000L, fadeOut * 1000L, act, offset, duckDb, a.env.map { (it.t - a.startMs) * 1000L to it.db }, 1f / boost)
        val item = EditedMediaItem.Builder(MediaItem.Builder().setUri(a.uri).setClippingConfiguration(clip).build())
            .setDurationUs(a.sourceDurationMs * 1000L)
            .setEffects(Effects(listOfNotNull<AudioProcessor>(GainProcessor(gain), if (boost > 1.001f) BoostProcessor(boost) else null), emptyList()))
            .build()
        return Piece(offset, len, item)
    }
}
