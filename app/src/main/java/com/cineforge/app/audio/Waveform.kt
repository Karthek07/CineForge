package com.cineforge.app.audio

import com.cineforge.app.safeIn
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.nio.ByteOrder
import com.cineforge.app.engine.Pcm as P
import kotlin.math.abs
import kotlin.math.max

/**
 * Decodes an audio track and returns peak levels (0..1), [PER_SECOND] buckets per second of the
 * source. Cached on disk so each file is decoded only once.
 */
object Waveform {
    const val PER_SECOND = 20

    fun load(context: Context, uri: Uri, key: String): FloatArray? {
        val cache = File(File(context.cacheDir, "waves").apply { mkdirs() }, "${key.hashCode()}.wf")
        if (cache.exists()) {
            runCatching {
                val bytes = cache.readBytes()
                val bb = java.nio.ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                return FloatArray(bytes.size / 4) { bb.getFloat() }
            }
        }
        val peaks = decode(context, uri) ?: return null
        runCatching {
            val bb = java.nio.ByteBuffer.allocate(peaks.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            peaks.forEach { bb.putFloat(it) }
            cache.writeBytes(bb.array())
        }
        return peaks
    }

    /** Background sound reading takes turns: phones only have so many decoders, and playback and exports need them. */
    val ONE_AT_A_TIME = Any()

    private fun decode(context: Context, uri: Uri): FloatArray? = synchronized(ONE_AT_A_TIME) { decodeNow(context, uri) }

    private fun decodeNow(context: Context, uri: Uri): FloatArray? {
        val extractor = MediaExtractor()
        var codec: P.Decoder? = null
        try {
            extractor.setDataSource(context, uri, null)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i; format = f; break
                }
            }
            if (track < 0 || format == null) return null
            extractor.selectTrack(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            val bucketCount = ((durationUs / 1_000_000.0) * PER_SECOND).toInt().safeIn(1, 20 * 60 * PER_SECOND)
            val peaks = FloatArray(bucketCount)
            val samplesPerBucket = max(1, sampleRate / PER_SECOND)

            codec = P.Decoder(format)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            val rd = com.cineforge.app.engine.SampleReader()
            var frameIndex = 0L
            val deadline = System.currentTimeMillis() + 60_000
            var alive = System.currentTimeMillis(); var whole = false
            while (System.currentTimeMillis() < deadline && System.currentTimeMillis() - alive < 5_000) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val size = rd.read(extractor)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            rd.put(codec.getInputBuffer(inIdx)!!)
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 5_000)
                if (outIdx >= 0) {
                    alive = System.currentTimeMillis()
                    val out = codec.getOutputBuffer(outIdx)
                    if (out != null && info.size > 0) {
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        out.order(ByteOrder.LITTLE_ENDIAN); val enc = P.encoding(codec.outputFormat)
                        val frames = info.size / P.bytes(enc) / channels
                        for (f in 0 until frames) {
                            val v = abs(P.at(out, info.offset, f * channels, enc))
                            val b = (frameIndex / samplesPerBucket).toInt()
                            if (b < bucketCount && v > peaks[b]) peaks[b] = v
                            frameIndex++
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { whole = true; break }
                }
            }
            if (!whole) return null   // cut short: never keep half a waveform, try again next time
            // Normalise so quiet tracks still show shape.
            val maxPeak = peaks.maxOrNull()?.coerceAtLeast(0.05f) ?: 1f
            for (i in peaks.indices) peaks[i] = (peaks[i] / maxPeak).coerceIn(0f, 1f)
            return peaks
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }
}
