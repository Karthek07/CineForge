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
        return synchronized(com.cineforge.app.audio.Waveform.ONE_AT_A_TIME) { analyzeNow(ctx, uri) }
    }

    private fun analyzeNow(ctx: Context, uri: String): FloatArray? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, Uri.parse(uri), null)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            val fmt = ex.getTrackFormat(track)
            ex.selectTrack(track)
            val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            val n = ((durUs / STEP_US) + 2).toInt().coerceIn(1, 200_000)
            val sum = DoubleArray(n); val cnt = IntArray(n)
            val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
            var alive = System.currentTimeMillis()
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
                // A decoder that got nothing out for this long is starved: let go of it, or it can hold up a running export.
                if (o >= 0) alive = System.currentTimeMillis() else check(System.currentTimeMillis() - alive < 5_000) { "the sound decoder stopped answering" }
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
            val out = FloatArray(n) { if (cnt[it] > 0) sqrt(sum[it] / cnt[it]).toFloat() else 0f }
            levels[uri] = out
            return out
        } catch (e: Exception) {
            com.cineforge.app.CrashLog.log("sound", e)
            return null
        } finally {
            runCatching { codec?.stop() }; runCatching { codec?.release() }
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
        /** Volume line: (µs from the start of the sound, dB), sorted. */
        line: List<Pair<Long, Float>> = emptyList(),
        /** The whole curve times this (loud curves are made ≤ 1 here and brought up by [BoostProcessor]). */
        private val scale: Float = 1f,
    ) : GainProcessor.GainProvider {
        private val lt = LongArray(line.size) { line[it].first }
        private val ld = FloatArray(line.size) { line[it].second }

        private fun lineGain(tUs: Long): Float {
            val n = lt.size
            if (n == 0) return 1f
            var i = 0; while (i < n && lt[i] <= tUs) i++
            val db = if (i == 0) ld[0] else if (i == n) ld[n - 1] else {
                val k = (tUs - lt[i - 1]).toFloat() / (lt[i] - lt[i - 1]).coerceAtLeast(1L); ld[i - 1] + (ld[i] - ld[i - 1]) * k
            }
            return if (db <= com.cineforge.app.model.VolPoint.MIN_DB + 0.5f) 0f else Math.pow(10.0, db / 20.0).toFloat()
        }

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
            var g = vol * scale * lineGain(tUs)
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
            // Exactly 1 makes the processor ask how long it stays 1; just under it never does (and sounds the same).
            return if (g == 1f) 0.9999999f else g
        }

        override fun isUnityUntil(samplePosition: Long, sampleRate: Int): Long = samplePosition + 1
    }

    // ---------------------------------------------------------------- beat detection

    class Beats(val bpm: Double, val timesSec: DoubleArray)
    private val beatCache = ConcurrentHashMap<String, Beats>()

    /** Mono samples of [uri] at ~11 kHz (first [maxSec] seconds). */
    fun decodeMono(ctx: Context, uri: String, maxSec: Int = 600): Pair<FloatArray, Int>? = synchronized(com.cineforge.app.audio.Waveform.ONE_AT_A_TIME) { decodeMonoNow(ctx, uri, maxSec) }

    private fun decodeMonoNow(ctx: Context, uri: String, maxSec: Int): Pair<FloatArray, Int>? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, Uri.parse(uri), null)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            val fmt = ex.getTrackFormat(track)
            ex.selectTrack(track)
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
            var alive = System.currentTimeMillis()
            dec.configure(fmt, null, null, 0); dec.start()
            val outRate = 11025
            var buf = FloatArray(outRate * 60); var n = 0
            var acc = 0f; var accN = 0; var phase = 0.0
            val info = MediaCodec.BufferInfo()
            var inDone = false; var outDone = false
            while (!outDone && n < outRate * maxSec) {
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
                // A decoder that got nothing out for this long is starved: let go of it, or it can hold up a running export.
                if (o >= 0) alive = System.currentTimeMillis() else check(System.currentTimeMillis() - alive < 5_000) { "the sound decoder stopped answering" }
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = dec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = dec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (o >= 0) {
                    val b = dec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                    b.position(info.offset); b.limit(info.offset + info.size)
                    val sh = b.asShortBuffer()
                    val frames = sh.remaining() / ch.coerceAtLeast(1)
                    val step = outRate.toDouble() / rate
                    for (f in 0 until frames) {
                        var v = 0f
                        for (c in 0 until ch) v += sh.get(f * ch + c) / 32768f
                        acc += v / ch; accN++
                        phase += step
                        if (phase >= 1.0) {
                            phase -= 1.0
                            if (n == buf.size) buf = buf.copyOf(buf.size * 2)
                            buf[n++] = acc / accN; acc = 0f; accN = 0
                        }
                    }
                    dec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                }
            }
            return buf.copyOf(n) to outRate
        } catch (e: Exception) {
            com.cineforge.app.CrashLog.log("beats", e)
            return null
        } finally {
            runCatching { codec?.stop() }; runCatching { codec?.release() }
            ex.release()
        }
    }

    /**
     * Beats of a song: onset strength (rises in low / mid / high band energy) → tempo by
     * autocorrelation (70–180 BPM) → the beat grid phase that lines up with the strongest onsets.
     */
    fun beats(ctx: Context, uri: String): Beats? {
        beatCache[uri]?.let { return it }
        val (x, rate) = decodeMono(ctx, uri) ?: return null
        val hop = 256
        val frames = x.size / hop
        if (frames < 64) return null
        val onset = FloatArray(frames)
        var lp = 0f; var hpPrev = 0f; var hpOut = 0f
        val aLp = 1f - exp(-2.0 * PI * 150.0 / rate).toFloat()
        val aHp = exp(-2.0 * PI * 2000.0 / rate).toFloat()
        var pL = 0f; var pM = 0f; var pH = 0f
        for (f in 0 until frames) {
            var eL = 0f; var eM = 0f; var eH = 0f
            for (k in 0 until hop) {
                val v = x[f * hop + k]
                lp += (v - lp) * aLp
                hpOut = aHp * (hpOut + v - hpPrev); hpPrev = v
                eL += lp * lp; eH += hpOut * hpOut; val m = v - lp - hpOut; eM += m * m
            }
            val l = log10(1e-7f + eL).toFloat(); val m = log10(1e-7f + eM).toFloat(); val h = log10(1e-7f + eH).toFloat()
            onset[f] = max(0f, l - pL) * 1.4f + max(0f, m - pM) + max(0f, h - pH) * 0.8f
            pL = l; pM = m; pH = h
        }
        // Remove the local average so steady loudness doesn't count.
        val sm = FloatArray(frames)
        var run = 0f
        for (f in 0 until frames) { run += onset[f]; if (f >= 16) run -= onset[f - 16]; sm[f] = max(0f, onset[f] - run / min(16, f + 1)) }
        val fps = rate.toDouble() / hop
        val minLag = (fps * 60 / 180).toInt(); val maxLag = (fps * 60 / 70).toInt()
        var bestLag = minLag; var best = -1.0
        for (lag in minLag..maxLag) {
            var a = 0.0
            for (f in lag until frames) a += sm[f] * sm[f - lag]
            // Gentle preference for ~120 BPM (avoids picking half / double tempo).
            val bpm = 60 * fps / lag
            a *= exp(-0.5 * Math.pow(log2(bpm / 120.0) / 0.9, 2.0))
            if (a > best) { best = a; bestLag = lag }
        }
        // Refine period with parabolic peak, then find the phase.
        val period = bestLag.toDouble()
        var bestPh = 0; var bestS = -1.0
        for (ph in 0 until bestLag) {
            var sc = 0.0; var t = ph.toDouble()
            while (t < frames) { sc += sm[t.toInt()]; t += period }
            if (sc > bestS) { bestS = sc; bestPh = ph }
        }
        val times = ArrayList<Double>()
        var t = bestPh.toDouble()
        while (t < frames) { times += t / fps; t += period }
        val r = Beats(60 * fps / period, times.toDoubleArray())
        beatCache[uri] = r
        return r
    }

    private fun log2(v: Double) = Math.log(v) / Math.log(2.0)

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
