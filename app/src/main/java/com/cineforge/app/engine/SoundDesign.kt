@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.GainProcessor
import androidx.media3.common.util.UnstableApi
import com.cineforge.app.model.Project
import com.cineforge.app.model.VideoClip
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sound design: music that ducks under the video's own sound (voices), transition sounds the app
 * synthesises itself (whoosh, low hit — nothing downloaded), and click-free cuts.
 */
object SoundDesign {
    /** Loudness of a clip's own sound: RMS (0..1) per 50 ms of SOURCE time, by clip uri. */
    val levels = ConcurrentHashMap<String, FloatArray>()
    private const val STEP_US = 50_000L

    /** Decodes [uri]'s audio once and measures it (call off the main thread). */
    fun analyze(ctx: Context, uri: String): FloatArray? {
        levels[uri]?.let { return it }
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, Uri.parse(uri), null)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            val fmt = ex.getTrackFormat(track)
            ex.selectTrack(track)
            val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            val n = ((durUs / STEP_US) + 2).toInt().coerceIn(1, 200_000)
            val sum = DoubleArray(n); val cnt = IntArray(n)
            val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            dec.configure(fmt, null, null, 0)
            dec.start()
            val info = MediaCodec.BufferInfo()
            var inDone = false; var outDone = false
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            while (!outDone) {
                if (!inDone) {
                    val i = dec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val b = dec.getInputBuffer(i)!!
                        val sz = ex.readSampleData(b, 0)
                        if (sz < 0) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { dec.queueInputBuffer(i, 0, sz, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = dec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = dec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (o >= 0) {
                    val b = dec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                    b.position(info.offset); b.limit(info.offset + info.size)
                    val sh = b.asShortBuffer()
                    val frames = sh.remaining() / ch.coerceAtLeast(1)
                    for (f in 0 until frames) {
                        var v = 0f
                        for (c in 0 until ch) v += sh.get(f * ch + c) / 32768f
                        v /= ch
                        val t = info.presentationTimeUs + f * 1_000_000L / rate.coerceAtLeast(1)
                        val k = (t / STEP_US).toInt()
                        if (k in 0 until n) { sum[k] += (v * v).toDouble(); cnt[k]++ }
                    }
                    dec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                }
            }
            dec.stop(); dec.release()
            val out = FloatArray(n) { if (cnt[it] > 0) sqrt(sum[it] / cnt[it]).toFloat() else 0f }
            levels[uri] = out
            return out
        } catch (e: Exception) {
            com.cineforge.app.CrashLog.log("sound", e)
            return null
        } finally {
            ex.release()
        }
    }

    /**
     * Where the video's own sound is "active" (a voice or a loud moment), on the timeline: a
     * boolean per 50 ms. Active = above −38 dBFS and 6 dB over the clip's quiet floor.
     */
    fun activity(p: Project, totalMs: Long): BooleanArray {
        val n = (totalMs * 1000 / STEP_US).toInt() + 1
        val act = BooleanArray(n)
        var start = 0L
        for (c in p.clips) {
            val len = c.lengthMs
            val lv = if (!c.isImage && c.hasAudio && c.volume > 0.05f) levels[c.uri] else null
            if (lv != null) {
                val sorted = lv.filter { it > 0f }.sorted()
                val floor = if (sorted.isEmpty()) 0f else sorted[(sorted.size * 0.3).toInt().coerceIn(0, sorted.size - 1)]
                val thr = max(10f.pow(-38f / 20f), floor * 2f)
                var t = 0L
                while (t < len) {
                    val src = c.sourceUsAt(t)
                    val k = (src / STEP_US).toInt()
                    if (k in lv.indices && lv[k] * c.volume > thr) {
                        val i = ((start + t) * 1000 / STEP_US).toInt()
                        if (i in act.indices) act[i] = true
                    }
                    t += 50
                }
            }
            start += len
        }
        // Bridge short gaps between words so the music doesn't pump.
        var i = 0
        while (i < n) {
            if (!act[i]) { var j = i; while (j < n && !act[j]) j++; if (j < n && i > 0 && j - i <= 10) for (k in i until j) act[k] = true; i = j } else i++
        }
        return act
    }

    private fun Float.pow(e: Float) = Math.pow(this.toDouble(), e.toDouble()).toFloat()

    /**
     * Music gain: volume × fade in/out × ducking (to [duckDb] while the video's own sound is active,
     * 250 ms down, 600 ms back up). Positions are microseconds into the music item; [offsetMs] =
     * where the item starts on the timeline.
     */
    class DuckGain(
        private val vol: Float, private val lenUs: Long, private val fadeInUs: Long, private val fadeOutUs: Long,
        private val act: BooleanArray?, private val offsetMs: Long, duckDb: Float,
    ) : GainProcessor.GainProvider {
        private val low = Math.pow(10.0, duckDb / 20.0).toFloat()
        private val env: FloatArray? = act?.let { a ->
            // Smoothed duck envelope per 50 ms (attack 5 steps, release 12 steps).
            val e = FloatArray(a.size)
            var g = 1f
            // look-ahead: start lowering ~250 ms before speech
            for (i in a.indices) {
                val soon = (i until min(a.size, i + 5)).any { a[it] }
                val target = if (soon || a[i]) low else 1f
                g += (target - g) * if (target < g) 0.35f else 0.12f
                e[i] = g
            }
            e
        }

        override fun getGainFactorAtSamplePosition(samplePosition: Long, sampleRate: Int): Float {
            val tUs = samplePosition * 1_000_000L / sampleRate.coerceAtLeast(1)
            var g = vol
            if (fadeInUs > 0 && tUs < fadeInUs) g *= tUs.toFloat() / fadeInUs
            if (fadeOutUs > 0 && tUs > lenUs - fadeOutUs) g *= ((lenUs - tUs).toFloat() / fadeOutUs).coerceIn(0f, 1f)
            val e = env
            if (e != null) {
                val pos = (offsetMs * 1000 + tUs).toDouble() / STEP_US
                val i = pos.toInt().coerceIn(0, e.size - 1)
                val j = (i + 1).coerceAtMost(e.size - 1)
                val f = (pos - i).toFloat().coerceIn(0f, 1f)
                g *= e[i] + (e[j] - e[i]) * f
            }
            return g
        }

        override fun isUnityUntil(samplePosition: Long, sampleRate: Int): Long = C.TIME_UNSET.let { samplePosition }
    }

    // ---------------------------------------------------------------- synthesised transition sounds

    /** A transition sound as a WAV in the cache (made once): "whoosh" or "hit". */
    fun sfx(ctx: Context, kind: String): File {
        val f = File(ctx.cacheDir, "sfx/$kind-v1.wav")
        if (f.exists() && f.length() > 1000) return f
        f.parentFile?.mkdirs()
        val rate = 48_000
        val pcm = when (kind) {
            "hit" -> hit(rate)
            else -> whoosh(rate)
        }
        writeWav(f, pcm, rate)
        return f
    }

    const val SFX_LEN_US = 1_000_000L
    /** Where the "moment" (the cut) sits inside the sound. */
    const val SFX_PEAK_US = 560_000L

    private fun whoosh(rate: Int): ShortArray {
        val n = (rate * SFX_LEN_US / 1_000_000L).toInt()
        val out = ShortArray(n)
        var seed = 12345L
        var lp = 0.0; var bp = 0.0
        for (i in 0 until n) {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            val noise = ((seed ushr 33).toDouble() / (1L shl 31)) - 1.0
            val t = i.toDouble() / n
            // Band-pass sweeping up to the cut then down: air rushing past.
            val f = 250.0 + 2600.0 * sin(PI * min(1.0, t / 0.56 * 0.5 + if (t > 0.56) (t - 0.56) / 0.44 * 0.5 else 0.0))
            val fc = 2.0 * sin(PI * f / rate)
            val q = 0.35
            lp += fc * bp
            val hp = noise - lp - q * bp
            bp += fc * hp
            val env = if (t < 0.56) Math.pow(t / 0.56, 2.2) else Math.pow(1.0 - (t - 0.56) / 0.44, 1.6)
            out[i] = (bp * env * 0.55 * 32767).toInt().coerceIn(-32767, 32767).toShort()
        }
        return out
    }

    private fun hit(rate: Int): ShortArray {
        val n = (rate * SFX_LEN_US / 1_000_000L).toInt()
        val out = ShortArray(n)
        val at = (rate * SFX_PEAK_US / 1_000_000L).toInt()
        var seed = 777L
        var lp = 0.0
        var ph = 0.0
        for (i in at until n) {
            val t = (i - at).toDouble() / rate
            val f = 38.0 + 52.0 * exp(-t * 9.0)       // deep boom falling in pitch
            ph += 2 * PI * f / rate
            seed = seed * 6364136223846793005L + 1442695040888963407L
            val noise = ((seed ushr 33).toDouble() / (1L shl 31)) - 1.0
            lp += (noise - lp) * 0.08
            val v = sin(ph) * exp(-t * 4.5) * 0.9 + lp * exp(-t * 40.0) * 1.2
            out[i] = (v * 0.8 * 32767).toInt().coerceIn(-32767, 32767).toShort()
        }
        // Soft riser into the hit.
        for (i in 0 until at) {
            val t = i.toDouble() / at
            seed = seed * 6364136223846793005L + 1442695040888963407L
            val noise = ((seed ushr 33).toDouble() / (1L shl 31)) - 1.0
            lp += (noise - lp) * (0.02 + 0.2 * t)
            out[i] = (lp * Math.pow(t, 3.0) * 0.35 * 32767).toInt().coerceIn(-32767, 32767).toShort()
        }
        return out
    }

    private fun writeWav(f: File, pcm: ShortArray, rate: Int) {
        val data = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        pcm.forEach { data.putShort(it) }
        RandomAccessFile(f, "rw").use { r ->
            r.setLength(0)
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt(36 + pcm.size * 2); h.put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1); h.putInt(rate); h.putInt(rate * 2); h.putShort(2); h.putShort(16)
            h.put("data".toByteArray()); h.putInt(pcm.size * 2)
            r.write(h.array()); r.write(data.array())
        }
    }

    @Suppress("unused") private fun unused(c: VideoClip) = abs(log10(1.0))
}
