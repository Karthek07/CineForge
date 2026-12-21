@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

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

    fun hdrMode(project: Project, keepHdr: Boolean): Int {
        val clips = project.clips.filter { !it.isImage }
        val allHdr = clips.isNotEmpty() && clips.all { it.isHdr } && project.clips.none { it.isImage }
        return if (allHdr && keepHdr) Composition.HDR_MODE_KEEP_HDR
        else Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL
    }

    fun build(project: Project, holder: ParamsHolder, shortSide: Int, hdrMode: Int, preview: Boolean = false, proxyOf: (VideoClip) -> String? = { null }): Composition? {
        if (project.clips.isEmpty()) return null
        val (w, h) = canvasSize(project.aspect, shortSide)
        val plan = TransitionPlanner.plan(project)
        // Two-shot transitions decode the other shot themselves: the proxy in the preview, the original in the export.
        val cross = TransitionPlanner.planCross(project) { c -> (if (preview) proxyOf(c) else null) ?: c.uri }
        val hasOverlays = project.overlays.isNotEmpty()
        val items = project.clips.mapIndexed { i, c -> videoItem(c, plan[i], cross[i], holder, w, h, hasOverlays, preview, if (preview) proxyOf(c) else null) }
        val main = EditedMediaItemSequence.withAudioAndVideoFrom(items)
        val total = project.totalMs()
        val sequences = mutableListOf(main)
        // Sound overlaps like the picture: the outgoing shot's sound runs on under the incoming one.
        CrossAudio.handleSequence(project, cross, total * 1000L) { c -> (if (preview) proxyOf(c) else null) ?: c.uri }?.let { sequences.add(it) }
        project.audio.forEach { a -> audioSequence(a, total)?.let { sequences.add(it) } }
        // Overlay videos keep their sound (an audio-only sequence placed at the overlay's start).
        project.overlays.filter { !it.clip.isImage && it.clip.hasAudio && it.clip.volume > 0.001f }.forEach { o ->
            val a = AudioClip(
                id = o.id, uri = o.clip.uri, sourceDurationMs = o.clip.sourceDurationMs,
                startMs = o.clip.startMs, endMs = o.clip.endMs, offsetMs = o.offsetMs, volume = o.clip.volume,
            )
            audioSequence(a, total)?.let { sequences.add(it) }
        }
        return Composition.Builder(sequences).setHdrMode(hdrMode).build()
    }

    private fun constantSpeed(speed: Float) = object : SpeedProvider {
        override fun getSpeed(timeUs: Long): Float = speed
        override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
    }

    private fun videoItem(c: VideoClip, tr: ClipTransitions, cross: CrossPlan, holder: ParamsHolder, w: Int, h: Int, overlays: Boolean, preview: Boolean, proxy: String? = null): EditedMediaItem {
        // Place every clip in the movie frame first (fit + keyframed transform, one bicubic resample
        // from the source pixels), run its transitions, then grade at the frame's resolution (so
        // bars, grain and vignette stay steady through camera moves and transitions).
        val ramp0 = TransitionPlanner.rampSpeedProvider(c, tr)
        val minSpeed = TransitionPlanner.rampSegments(c, tr)?.second?.minOrNull() ?: c.speed
        val smooth = if (c.isImage || !c.smoothSlowMo) 1 else SmoothMotionEffect.factorFor(c.fps, minSpeed)
        val video = buildList<Effect> {
            // Smooth slow motion first, so everything downstream sees the new frames like real ones.
            if (smooth > 1) add(SmoothMotionEffect(smooth))
            add(ClipTransformEffect(holder, c.id, w, h))
            if (!tr.isEmpty) add(CineTransitionEffect(tr, holder))
            add(CineGradeEffect(holder, c.id, drawBars = !overlays, outPixels = w.toLong() * h))
            // Hollywood transitions: both shots on screen, each with its own framing and grade.
            if (!cross.isEmpty) add(CrossTransitionEffect(cross, holder, drawBars = !overlays))
            // Overlay tracks over this clip (blend modes, keys, grades), then the cinema bars.
            if (overlays) add(OverlayCompositeEffect(holder, c.id, w, h))
            // Preview only: the viewer's pinch zoom (never in the export).
            if (preview) add(ViewZoomEffect(holder))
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
        val audio = mutableListOf<AudioProcessor>()
        val env = CrossAudio.mainEnvelope(c, cross)
        if (env != null) audio.add(GainProcessor(env))
        else if (c.volume < 0.999f) {
            audio.add(GainProcessor(DefaultGainProvider.Builder(c.volume.coerceIn(0f, 1f)).build()))
        }
        val b = EditedMediaItem.Builder(mi)
            .setDurationUs(c.sourceDurationMs * 1000L)
            .setEffects(Effects(audio, video))
        val ramp = TransitionPlanner.rampSpeedProvider(c, tr)
        if (ramp != null) b.setSpeed(SpeedParameters(ramp, /* shouldMaintainPitch= */ true))
        else if (c.speed != 1f) b.setSpeed(SpeedParameters(constantSpeed(c.speed), /* shouldMaintainPitch= */ true))
        return b.build()
    }

    private fun audioSequence(a: AudioClip, totalMs: Long): EditedMediaItemSequence? {
        val offset = a.offsetMs.coerceIn(0L, totalMs)
        val available = totalMs - offset
        if (available < 100L) return null
        val len = min(a.lengthMs, available)
        val end = a.startMs + len
        val vol = a.volume.coerceIn(0f, 1f)

        val gain = DefaultGainProvider.Builder(vol)
        val fadeIn = min(a.fadeInMs, len / 2)
        val fadeOut = min(a.fadeOutMs, len / 2)
        if (fadeIn > 50L) {
            gain.addFadeAt(0L, fadeIn * 1000L, DefaultGainProvider.FadeProvider { i, d -> vol * i.toFloat() / d.toFloat() })
        }
        if (fadeOut > 50L) {
            gain.addFadeAt(
                (len - fadeOut) * 1000L, fadeOut * 1000L,
                DefaultGainProvider.FadeProvider { i, d -> vol * (1f - i.toFloat() / d.toFloat()) },
            )
        }
        val clip = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(a.startMs)
            .setEndPositionMs(end)
            .build()
        val item = EditedMediaItem.Builder(MediaItem.Builder().setUri(a.uri).setClippingConfiguration(clip).build())
            .setDurationUs(a.sourceDurationMs * 1000L)
            .setEffects(Effects(listOf<AudioProcessor>(GainProcessor(gain.build())), emptyList()))
            .build()

        val seq = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
        if (offset > 0L) seq.addGap(offset * 1000L)
        seq.addItem(item)
        val tail = totalMs - offset - len
        if (tail > 50L) seq.addGap(tail * 1000L)
        return seq.build()
    }
}
