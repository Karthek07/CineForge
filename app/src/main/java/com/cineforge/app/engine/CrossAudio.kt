@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.SpeedParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.DefaultGainProvider
import androidx.media3.common.audio.GainProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import com.cineforge.app.model.Project
import com.cineforge.app.model.VideoClip
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Audio for the Hollywood (two-shot) transitions: an equal-power crossfade over the whole window,
 * using the same handles as the picture. Outgoing shot: its own sound 1 → 0.71 up to the cut, then
 * its sound from after the out-point 0.71 → 0. Incoming shot: its sound from before the in-point
 * 0 → 0.71 up to the cut, then its own 0.71 → 1. Without a handle that side fades fully on its own
 * clip. Opening / ending fade from / to silence.
 */
object CrossAudio {
    private const val HALF_PI = (PI / 2).toFloat()

    /** Has [c] got [hUs] of source after its out-point (tail) / before its in-point (pre-roll)? */
    fun hasTail(c: VideoClip, hUs: Long) = audible(c) && c.endMs * 1000L + (hUs * c.speed).toLong() <= c.sourceDurationMs * 1000L - 20_000L
    fun hasPreroll(c: VideoClip, hUs: Long) = audible(c) && c.startMs * 1000L - (hUs * c.speed).toLong() >= 0L

    private fun audible(c: VideoClip) = !c.isImage && c.hasAudio && c.volume > 0.001f

    /** The main clip's gain over its own length, or null when it has no two-shot transition. */
    fun mainEnvelope(c: VideoClip, cp: CrossPlan): DefaultGainProvider? {
        if (!audible(c)) return null
        val inc = cp.incoming
        val out = cp.outgoing
        if (inc == null && out == null) return null
        val vol = c.volume.coerceIn(0f, 1f)
        val lenUs = cp.clipLengthUs
        val g = DefaultGainProvider.Builder(vol)
        if (inc != null) {
            val h = inc.halfUs.coerceAtMost(lenUs / 2)
            // Overlap only if the previous shot really supplies its tail under this one.
            val overlap = !inc.edge && inc.other != null && inc.other.hasAudioTail
            g.addFadeAt(0L, h, DefaultGainProvider.FadeProvider { i, d ->
                val r = i.toFloat() / d.toFloat()
                vol * if (overlap) sin((0.5f + 0.5f * r) * HALF_PI) else sin(r * HALF_PI)
            })
        }
        if (out != null) {
            val h = out.halfUs.coerceAtMost(lenUs / 2)
            val overlap = !out.edge && hasTail(c, h)
            g.addFadeAt(lenUs - h, h, DefaultGainProvider.FadeProvider { i, d ->
                val r = i.toFloat() / d.toFloat()
                vol * if (overlap) cos(0.5f * r * HALF_PI) else cos(r * HALF_PI)
            })
        }
        return g.build()
    }

    private data class Seg(val startUs: Long, val lenUs: Long, val clip: VideoClip, val srcFromUs: Long, val fadeOut: Boolean)

    /** One audio-only sequence holding every tail / pre-roll, with silence between them. */
    fun handleSequence(p: Project, cross: List<CrossPlan>, totalUs: Long, uriOf: (VideoClip) -> String): EditedMediaItemSequence? {
        val segs = mutableListOf<Seg>()
        p.clips.forEachIndexed { i, c ->
            val cp = cross.getOrNull(i) ?: return@forEachIndexed
            val out = cp.outgoing
            if (out != null && !out.edge && out.other != null && hasTail(c, out.halfUs)) {
                // This shot's sound after its out-point, under the start of the next shot.
                segs += Seg(cp.clipStartUs + cp.clipLengthUs, out.halfUs, c, c.endMs * 1000L, fadeOut = true)
            }
            val inc = cp.incoming
            if (inc != null && !inc.edge && inc.other != null && hasPreroll(c, inc.halfUs)) {
                // This shot's sound before its in-point, under the end of the previous shot.
                segs += Seg(cp.clipStartUs - inc.halfUs, inc.halfUs, c, c.startMs * 1000L - (inc.halfUs * c.speed).toLong(), fadeOut = false)
            }
        }
        if (segs.isEmpty()) return null
        segs.sortBy { it.startUs }
        val seq = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
        var at = 0L
        for (s in segs) {
            val start = max(s.startUs, at)
            val len = s.lenUs - (start - s.startUs)
            if (len < 40_000L || start + len > totalUs) continue
            if (start - at > 1_000L) seq.addGap(start - at)
            val c = s.clip
            val vol = c.volume.coerceIn(0f, 1f)
            val srcFrom = s.srcFromUs + ((start - s.startUs) * c.speed).toLong()
            val clip = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionUs(srcFrom)
                .setEndPositionUs(srcFrom + (len * c.speed).toLong())
                .build()
            val gain = DefaultGainProvider.Builder(vol).addFadeAt(0L, len, DefaultGainProvider.FadeProvider { i, d ->
                val r = i.toFloat() / d.toFloat()
                vol * if (s.fadeOut) cos((0.5f + 0.5f * r) * HALF_PI) else sin(0.5f * r * HALF_PI)
            }).build()
            val b = EditedMediaItem.Builder(MediaItem.Builder().setUri(uriOf(c)).setClippingConfiguration(clip).build())
                .setDurationUs(c.sourceDurationMs * 1000L)
                .setRemoveVideo(true)
                .setEffects(Effects(listOf<AudioProcessor>(GainProcessor(gain)), emptyList()))
            if (c.speed != 1f) b.setSpeed(SpeedParameters(object : SpeedProvider {
                override fun getSpeed(timeUs: Long) = c.speed
                override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
            }, /* shouldMaintainPitch= */ true))
            seq.addItem(b.build())
            at = start + len
        }
        if (at == 0L) return null
        if (totalUs - at > 1_000L) seq.addGap(totalUs - at)
        return seq.build()
    }
}
