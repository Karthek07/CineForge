package com.cineforge.app.engine

import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.transformer.AudioMixer
import androidx.media3.transformer.DefaultAudioMixer
import com.cineforge.app.CrashLog
import java.nio.ByteBuffer

/**
 * Media3 1.11.1 bug workaround: AudioGraph.feedMixer() keeps feeding an audio input after its mixer
 * source was removed (input ended but not yet released, e.g. a clip whose audio ends before its
 * video, typical with speed changes), and DefaultAudioMixer then throws
 * "IllegalStateException: Source not found", killing playback. Input for a source that no longer
 * exists is simply dropped (there's nothing left to mix it into).
 */
class SafeAudioMixer(private val d: AudioMixer) : AudioMixer by d {

    override fun queueInput(sourceId: Int, sourceBuffer: ByteBuffer) {
        if (!d.hasSource(sourceId)) {
            if (sourceBuffer.hasRemaining()) sourceBuffer.position(sourceBuffer.limit())
            return
        }
        d.queueInput(sourceId, sourceBuffer)
    }

    override fun removeSource(sourceId: Int) {
        if (d.hasSource(sourceId)) d.removeSource(sourceId)
    }

    override fun setSourceVolume(sourceId: Int, volume: Float) {
        if (d.hasSource(sourceId)) d.setSourceVolume(sourceId, volume)
    }

    class Factory : AudioMixer.Factory {
        override fun create(): AudioMixer = SafeAudioMixer(DefaultAudioMixer.Factory().create())
    }

    companion object {
        init { CrashLog.log("audio", "SafeAudioMixer active") }
    }
}
