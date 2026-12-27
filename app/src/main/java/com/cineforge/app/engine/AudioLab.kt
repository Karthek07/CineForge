package com.cineforge.app.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/**
 * Offline sound tools (all on the phone, free): decode / write, FFT, dialogue cleanup (spectral noise
 * reduction), room & space (convolution with generated rooms), music fit (re-cut on the beat so a song
 * ends with the film), loudness measurement (ITU BS.1770 / EBU R128 style, gated).
 */
object AudioLab {
    const val RATE = 48_000

    class Stereo(val l: FloatArray, val r: FloatArray) { val size get() = l.size }

    // ---------------------------------------------------------------- decode / write
    /** Decodes [uri] between [fromUs] and [toUs] (source time) to 48 kHz stereo floats. */
    fun decode(ctx: Context, uri: String, fromUs: Long = 0L, toUs: Long = Long.MAX_VALUE, maxSec: Int = 900): Stereo? {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, Uri.parse(uri), null)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            val fmt = ex.getTrackFormat(track)
            ex.selectTrack(track)
            if (fromUs > 0) ex.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmFloat = false
            val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            dec.configure(fmt, null, null, 0); dec.start()
            val cap = RATE * maxSec
            var l = FloatArray(RATE * 30); var r = FloatArray(RATE * 30); var n = 0
            var pos = 0.0          // output position in input-sample units
            var prevL = 0f; var prevR = 0f; var inIdx = 0L
            val info = MediaCodec.BufferInfo()
            var inDone = false; var outDone = false
            while (!outDone && n < cap) {
                if (!inDone) {
                    val i = dec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val b = dec.getInputBuffer(i)!!
                        val sz = ex.readSampleData(b, 0)
                        if (sz < 0 || ex.sampleTime - 100_000 > toUs) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { dec.queueInputBuffer(i, 0, sz, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = dec.outputFormat
                    rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    pcmFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) && of.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    val b = dec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                    b.position(info.offset); b.limit(info.offset + info.size)
                    val c = ch.coerceAtLeast(1)
                    val frames = if (pcmFloat) b.remaining() / 4 / c else b.remaining() / 2 / c
                    val fb = if (pcmFloat) b.asFloatBuffer() else null
                    val sb = if (pcmFloat) null else b.asShortBuffer()
                    val t0 = info.presentationTimeUs
                    val step = rate.toDouble() / RATE
                    for (f in 0 until frames) {
                        val tUs = t0 + f * 1_000_000L / rate
                        val vl = if (fb != null) fb.get(f * c) else sb!!.get(f * c) / 32768f
                        val vr = if (c > 1) (if (fb != null) fb.get(f * c + 1) else sb!!.get(f * c + 1) / 32768f) else vl
                        if (tUs >= fromUs && tUs <= toUs) {
                            // Linear resample to 48 kHz.
                            while (pos <= inIdx && n < cap) {
                                val k = (1.0 - (inIdx - pos)).toFloat().coerceIn(0f, 1f)
                                if (n == l.size) { l = l.copyOf(l.size * 2); r = r.copyOf(r.size * 2) }
                                l[n] = prevL + (vl - prevL) * k; r[n] = prevR + (vr - prevR) * k; n++
                                pos += step
                            }
                            inIdx++
                        }
                        prevL = vl; prevR = vr
                    }
                    dec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                }
            }
            dec.stop(); dec.release()
            return Stereo(l.copyOf(n), r.copyOf(n))
        } catch (e: Exception) {
            com.cineforge.app.CrashLog.log("audiolab", e)
            return null
        } finally { ex.release() }
    }

    /** 16-bit 48 kHz stereo WAV; [ceil] = peak normalisation target (0 = keep level, only clip-protect). */
    fun write(f: File, s: Stereo, ceil: Float = 0f) {
        var peak = 1e-9f
        for (i in 0 until s.size) peak = max(peak, max(abs(s.l[i]), abs(s.r[i])))
        val g = if (ceil > 0f) ceil / peak else if (peak > 0.99f) 0.99f / peak else 1f
        val n = s.size
        RandomAccessFile(f, "rw").use { raf ->
            raf.setLength(0)
            val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            hdr.put("RIFF".toByteArray()); hdr.putInt(36 + n * 4); hdr.put("WAVE".toByteArray())
            hdr.put("fmt ".toByteArray()); hdr.putInt(16); hdr.putShort(1); hdr.putShort(2); hdr.putInt(RATE); hdr.putInt(RATE * 4); hdr.putShort(4); hdr.putShort(16)
            hdr.put("data".toByteArray()); hdr.putInt(n * 4)
            raf.write(hdr.array())
            val chunk = 16384
            val bb = ByteBuffer.allocate(chunk * 4).order(ByteOrder.LITTLE_ENDIAN)
            var i = 0
            while (i < n) {
                bb.clear()
                val e = min(n, i + chunk)
                for (k in i until e) {
                    bb.putShort((s.l[k] * g * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
                    bb.putShort((s.r[k] * g * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
                }
                raf.write(bb.array(), 0, (e - i) * 4)
                i = e
            }
        }
    }

    // ---------------------------------------------------------------- FFT (in place, radix 2)
    fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean = false) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = 2 * PI / len * (if (inverse) 1 else -1)
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k + len / 2] = re[i + k] - ar; im[i + k + len / 2] = im[i + k] - ai
                    re[i + k] += ar; im[i + k] += ai
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) for (i in 0 until n) { re[i] /= n; im[i] /= n }
    }

    // ---------------------------------------------------------------- dialogue cleanup
    /**
     * Spectral noise reduction: the noise print is learnt from the quietest moments (per frequency),
     * then each moment keeps what rises above it (Wiener-style gain, smoothed in time and frequency so it
     * doesn't "chirp"); a high-pass removes rumble and wind; [amount] 0..1.
     */
    fun cleanDialogue(x: Stereo, amount: Float, wind: Boolean, progress: (Float) -> Unit = {}): Stereo {
        val nfft = 2048; val hop = 512
        val win = DoubleArray(nfft) { 0.5 - 0.5 * cos(2 * PI * it / nfft) }
        fun proc(sig: FloatArray, noise: DoubleArray?): Pair<FloatArray, DoubleArray> {
            val frames = max(1, (sig.size - nfft) / hop + 2)
            val mags = Array(frames) { DoubleArray(nfft / 2 + 1) }
            val res = Array(frames) { DoubleArray(nfft) }; val ims = Array(frames) { DoubleArray(nfft) }
            for (f in 0 until frames) {
                val re = res[f]; val im = ims[f]
                val o = f * hop - nfft / 2
                for (i in 0 until nfft) { val k = o + i; re[i] = (if (k in sig.indices) sig[k].toDouble() else 0.0) * win[i] }
                fft(re, im)
                for (b in 0..nfft / 2) mags[f][b] = hypot(re[b], im[b])
            }
            // Noise print: average power of each bin over the quietest 15 % of moments (pauses between words).
            val np = noise ?: run {
                val energy = DoubleArray(frames) { f -> mags[f].sumOf { it * it } }
                val order = energy.indices.sortedBy { energy[it] }.take(max(1, (frames * 0.15).toInt()))
                DoubleArray(nfft / 2 + 1) { b -> sqrt(order.sumOf { mags[it][b] * mags[it][b] } / order.size) }
            }
            val over = 1.0 + 2.0 * amount; val floor = 0.1 - 0.07 * amount
            val out = DoubleArray(sig.size + nfft)
            var prevG = DoubleArray(nfft / 2 + 1) { 1.0 }
            for (f in 0 until frames) {
                val g = DoubleArray(nfft / 2 + 1)
                for (b in 0..nfft / 2) {
                    val m = mags[f][b]
                    // Power subtraction (what is left above the noise), as a gain.
                    g[b] = max(floor, sqrt(max(0.0, 1.0 - over * np[b] * np[b] / (m * m + 1e-12))))
                }
                // Smooth across frequency (3 bins) and time (fast attack, slower release).
                val gs = DoubleArray(nfft / 2 + 1) { b -> (g[max(0, b - 1)] + 2 * g[b] + g[min(nfft / 2, b + 1)]) / 4 }
                for (b in 0..nfft / 2) { gs[b] = if (gs[b] > prevG[b]) gs[b] else prevG[b] * 0.6 + gs[b] * 0.4 }
                prevG = gs
                val re = res[f]; val im = ims[f]
                for (b in 0..nfft / 2) {
                    var gg = gs[b]
                    val hz = b * RATE.toDouble() / nfft
                    val hp = if (wind) 140.0 else 75.0
                    if (hz < hp) gg *= (hz / hp).pow(3)
                    re[b] *= gg; im[b] *= gg
                    if (b in 1 until nfft / 2) { re[nfft - b] *= gg; im[nfft - b] *= gg }
                }
                fft(re, im, inverse = true)
                val o = f * hop - nfft / 2
                for (i in 0 until nfft) { val k = o + i; if (k >= 0 && k < out.size) out[k] += re[i] * win[i] }
                if (f % 200 == 0) progress(f.toFloat() / frames)
            }
            // Hann² overlap-add at 75 % overlap sums to 1.5.
            return FloatArray(sig.size) { (out[it] / 1.5).toFloat() } to np
        }
        val (l, np) = proc(x.l, null)
        val r = if (x.r === x.l || x.r.contentEquals(x.l)) l else proc(x.r, np).first
        return Stereo(l, r)
    }

    // ---------------------------------------------------------------- room & space
    enum class Space(val label: String, val rt60: Double, val preDelayMs: Double, val bright: Double, val wet: Double, val note: String) {
        ROOM("Room", 0.45, 6.0, 0.6, 0.22, "A furnished room: close and natural."),
        HALL("Hall", 2.2, 22.0, 0.45, 0.32, "A big hall or church: long, airy tail."),
        STREET("Street", 0.9, 35.0, 0.7, 0.18, "Outdoors between buildings: a slap back off the walls, little tail."),
        CAR("Car", 0.12, 1.5, 0.35, 0.35, "Inside a car: tight, boxy, muffled."),
        BATHROOM("Bathroom", 0.9, 3.0, 0.85, 0.35, "Tiles: bright and ringing."),
        CAVE("Cave / tunnel", 3.5, 40.0, 0.3, 0.4, "Huge stone space: dark, long echoes."),
        PHONE("Phone call", 0.0, 0.0, 0.0, 0.0, "Squeezed into a phone line."),
        RADIO("Radio / walkie", 0.0, 0.0, 0.0, 0.0, "A crackly two-way radio."),
    }

    private fun impulse(s: Space, seed: Int): Stereo {
        val n = max(256, (s.rt60 * 1.2 * RATE).toInt() + (s.preDelayMs * RATE / 1000).toInt())
        val l = FloatArray(n); val r = FloatArray(n)
        val rnd = java.util.Random(seed.toLong())
        val pre = (s.preDelayMs * RATE / 1000).toInt()
        val decay = ln(1000.0) / (s.rt60 * RATE).coerceAtLeast(1.0)
        // Early reflections: a handful of discrete echoes; street gets a strong slap.
        val er = if (s == Space.STREET) intArrayOf(pre, pre + 2900, pre + 6100) else IntArray(8) { pre + (it + 1) * (rnd.nextInt(380) + 140) }
        for ((i, d) in er.withIndex()) if (d < n) { val a = (if (s == Space.STREET) 0.55 else 0.5) * 0.8.pow(i); l[d] += (a * (0.7 + 0.3 * rnd.nextDouble())).toFloat(); r[min(n - 1, d + rnd.nextInt(60))] += (a * (0.7 + 0.3 * rnd.nextDouble())).toFloat() }
        // Diffuse tail: decaying noise, darker over time (air absorbs highs).
        var lpL = 0.0; var lpR = 0.0
        for (t in pre until n) {
            val e = exp(-decay * (t - pre)) * 0.35
            val k = (s.bright * exp(-(t - pre) / (s.rt60 * RATE * 0.5))).coerceIn(0.05, 0.95)
            lpL += k * (rnd.nextGaussian() - lpL); lpR += k * (rnd.nextGaussian() - lpR)
            l[t] += (lpL * e).toFloat(); r[t] += (lpR * e).toFloat()
        }
        // Unit energy, so the wet level means the same in every space.
        var e = 0.0; for (i in 0 until n) e += (l[i] * l[i] + r[i] * r[i]) * 0.5
        val g = (1.0 / sqrt(e + 1e-12)).toFloat()
        for (i in 0 until n) { l[i] *= g; r[i] *= g }
        return Stereo(l, r)
    }

    /** FFT convolution (overlap-add) of [x] with [h]. */
    private fun convolve(x: FloatArray, h: FloatArray): FloatArray {
        var nfft = 1; while (nfft < h.size * 2) nfft = nfft shl 1
        val block = nfft - h.size + 1
        val hr = DoubleArray(nfft); val hi = DoubleArray(nfft)
        for (i in h.indices) hr[i] = h[i].toDouble()
        fft(hr, hi)
        val out = FloatArray(x.size + h.size)
        var p = 0
        while (p < x.size) {
            val re = DoubleArray(nfft); val im = DoubleArray(nfft)
            for (i in 0 until min(block, x.size - p)) re[i] = x[p + i].toDouble()
            fft(re, im)
            for (i in 0 until nfft) { val a = re[i] * hr[i] - im[i] * hi[i]; val b = re[i] * hi[i] + im[i] * hr[i]; re[i] = a; im[i] = b }
            fft(re, im, true)
            for (i in 0 until nfft) { val k = p + i; if (k < out.size) out[k] += re[i].toFloat() }
            p += block
        }
        return out
    }

    private fun biquadBand(x: FloatArray, lowHz: Double, highHz: Double): FloatArray {
        // Two one-pole high-passes + two one-pole low-passes: a telephone / radio band.
        val y = x.copyOf()
        val ah = exp(-2 * PI * lowHz / RATE); val al = 1 - exp(-2 * PI * highHz / RATE)
        repeat(2) { var px = 0f; var py = 0f; for (i in y.indices) { val v = y[i]; val o = (ah * (py + v - px)).toFloat(); px = v; py = o; y[i] = o } }
        repeat(2) { var s = 0f; for (i in y.indices) { s += (al * (y[i] - s)).toFloat(); y[i] = s } }
        return y
    }

    fun space(x: Stereo, s: Space, amount: Float): Stereo {
        val mono = FloatArray(x.size) { (x.l[it] + x.r[it]) * 0.5f }
        if (s == Space.PHONE || s == Space.RADIO) {
            var y = biquadBand(mono, if (s == Space.PHONE) 320.0 else 450.0, if (s == Space.PHONE) 3400.0 else 2600.0)
            val drive = if (s == Space.RADIO) 4f else 2f
            val rnd = java.util.Random(3)
            y = FloatArray(y.size) { i -> tanh(y[i] * drive) / tanh(drive) * 0.9f + (if (s == Space.RADIO) (rnd.nextGaussian() * 0.012).toFloat() else 0f) }
            val a = amount.coerceIn(0f, 1f)
            return Stereo(FloatArray(x.size) { x.l[it] * (1 - a) + y[it] * a }, FloatArray(x.size) { x.r[it] * (1 - a) + y[it] * a })
        }
        val ir = impulse(s, 11)
        val wl = convolve(mono, ir.l); val wr = convolve(mono, ir.r)
        // Car: the dry sound itself is boxy and muffled.
        val dry = if (s == Space.CAR) biquadBand(mono, 120.0, 3500.0) else mono
        val wet = (s.wet * 1.6 * amount).toFloat().coerceIn(0f, 1f)
        val dryG = 1f - 0.35f * amount
        val n = x.size + (s.rt60 * RATE).toInt()
        return Stereo(
            FloatArray(n) { i -> (if (i < x.size) (if (s == Space.CAR) dry[i] else x.l[i]) * dryG else 0f) + (if (i < wl.size) wl[i] * wet else 0f) },
            FloatArray(n) { i -> (if (i < x.size) (if (s == Space.CAR) dry[i] else x.r[i]) * dryG else 0f) + (if (i < wr.size) wr[i] * wet else 0f) },
        )
    }

    // ---------------------------------------------------------------- music fit
    /**
     * Re-cuts a song to exactly [targetSec]: keeps the opening and the real ending, and removes (or
     * repeats) a stretch of whole bars in the middle, choosing the cut where the music sounds most alike
     * on both sides, joined with a short equal-power crossfade. Returns null if it can't.
     */
    fun fitMusic(x: Stereo, beatsSec: DoubleArray, targetSec: Double): Stereo? {
        val total = x.size.toDouble() / RATE
        val delta = total - targetSec           // > 0: cut this much; < 0: add this much
        if (abs(delta) < 0.05) return x
        if (beatsSec.size < 16) return null
        val feats = beatsSec.map { featureAt(x, it) }
        val n = beatsSec.size
        var best: Triple<Int, Double, Double>? = null   // beat index a, b time, score
        // Keep the song's opening and its real ending; when the film is much shorter than the song
        // the kept parts shrink so a cut always fits (opening + ending ≤ 85 % of the film).
        val keepEnd = min(max(8.0, total * 0.15), targetSec * 0.5)
        val keepOpen = min(min(8.0, total * 0.15), targetSec * 0.35)
        for (a in 1 until n - 2) {
            val ta = beatsSec[a]
            // Shorter: skip exactly delta. Longer: repeat a section (several times if the film needs it).
            val span = if (delta > 0) delta else min(-delta, max(2.0, (total - keepEnd - keepOpen) * 0.8))
            val tb = ta + span
            if (tb > total - keepEnd) break                          // keep the ending
            if (ta < keepOpen) continue                              // keep the opening
            // nearest beat to the other side of the cut
            var j = a + 1; while (j < n - 1 && beatsSec[j] < tb) j++
            val jb = if (j > 0 && abs(beatsSec[j - 1] - tb) < abs(beatsSec[j] - tb)) j - 1 else j
            val off = abs(beatsSec[jb] - tb)
            val barOk = (jb - a) % 4 == 0
            val sim = cosine(feats[a], feats[jb])
            val score = sim - off * 2.0 + (if (barOk) 0.15 else 0.0) - abs(ta / total - 0.5) * 0.2
            if (best == null || score > best.third) best = Triple(a, tb, score)
        }
        val (ai, tb, _) = best ?: return null
        val ta = beatsSec[ai]
        val sa = (ta * RATE).toInt(); val sb = (tb * RATE).toInt()
        val xf = (0.12 * RATE).toInt()
        return if (delta > 0) splice(x, sa, sb, xf) else {
            // Longer: play [ta, tb) twice (repeat whole bars), as many times as needed.
            var y = x
            var need = -delta
            while (need > 0.05) {
                val seg = min(need, tb - ta)
                val s2 = sa + (seg * RATE).toInt()
                y = splice(y, s2, sa, xf)          // jump back from s2 to sa
                need -= seg
            }
            y
        }
    }

    /** Output = x[0, a) then x[b, end), with an equal-power crossfade at the join (b may be < a: a repeat). */
    private fun splice(x: Stereo, a: Int, b: Int, xf: Int): Stereo {
        val n = a + (x.size - b)
        val l = FloatArray(n); val r = FloatArray(n)
        for (i in 0 until n) {
            val k = i - a
            if (i < a - xf / 2) { l[i] = x.l[i]; r[i] = x.r[i] }
            else if (k >= xf / 2) { val s = b + k; l[i] = x.l.getOrElse(s) { 0f }; r[i] = x.r.getOrElse(s) { 0f } }
            else {
                val t = (k + xf / 2).toFloat() / xf
                val go = cos(t * PI.toFloat() / 2); val gi = sin(t * PI.toFloat() / 2)
                val s = b + k
                l[i] = x.l.getOrElse(i) { 0f } * go + x.l.getOrElse(s) { 0f } * gi
                r[i] = x.r.getOrElse(i) { 0f } * go + x.r.getOrElse(s) { 0f } * gi
            }
        }
        return Stereo(l, r)
    }

    /** A beat's sound: energy in 16 log bands over 4096 samples. */
    private fun featureAt(x: Stereo, tSec: Double): DoubleArray {
        val n = 4096
        val re = DoubleArray(n); val im = DoubleArray(n)
        val s0 = (tSec * RATE).toInt()
        for (i in 0 until n) { val k = s0 + i; re[i] = (if (k in 0 until x.size) (x.l[k] + x.r[k]) * 0.5 else 0.0) * (0.5 - 0.5 * cos(2 * PI * i / n)) }
        fft(re, im)
        val f = DoubleArray(16)
        for (b in 1 until n / 2) {
            val hz = b * RATE.toDouble() / n
            val band = (ln(hz / 40.0) / ln(16000.0 / 40.0) * 16).toInt().coerceIn(0, 15)
            f[band] += hypot(re[b], im[b])
        }
        for (i in f.indices) f[i] = ln(1e-6 + f[i])
        return f
    }

    private fun cosine(a: DoubleArray, b: DoubleArray): Double {
        val ma = a.average(); val mb = b.average()
        var d = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { val x = a[i] - ma; val y = b[i] - mb; d += x * y; na += x * x; nb += y * y }
        return d / sqrt(na * nb + 1e-12)
    }

    // ---------------------------------------------------------------- loudness
    /** Integrated loudness (LUFS) of a mono signal at [rate] Hz: K-weighting, 400 ms blocks, absolute + relative gates. */
    fun lufs(x: FloatArray, rate: Int): Double {
        if (x.isEmpty()) return -70.0
        // K-weighting: high-shelf (+4 dB above ~1.5 kHz) and high-pass (~38 Hz), RBJ biquads.
        fun biquad(sig: DoubleArray, b0: Double, b1: Double, b2: Double, a1: Double, a2: Double) {
            var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
            for (i in sig.indices) { val v = sig[i]; val y = b0 * v + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2; x2 = x1; x1 = v; y2 = y1; y1 = y; sig[i] = y }
        }
        val s = DoubleArray(x.size) { x[it].toDouble() }
        run {
            val f0 = 1681.97; val g = 3.9998; val q = 0.7072
            val k = tan(PI * f0 / rate); val vh = 10.0.pow(g / 20); val vb = vh.pow(0.4996)
            val a0 = 1 + k / q + k * k
            biquad(s, (vh + vb * k / q + k * k) / a0, 2 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
        }
        run {
            val f0 = 38.135; val q = 0.5003
            val k = tan(PI * f0 / rate); val a0 = 1 + k / q + k * k
            biquad(s, 1 / a0, -2 / a0, 1 / a0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
        }
        val blk = (0.4 * rate).toInt(); val hop = blk / 4
        val ms = ArrayList<Double>()
        var i = 0
        while (i + blk <= s.size) { var a = 0.0; for (k in i until i + blk) a += s[k] * s[k]; ms.add(a / blk); i += hop }
        if (ms.isEmpty()) return -70.0
        fun lk(m: Double) = -0.691 + 10 * log10(m + 1e-12)
        val abs = ms.filter { lk(it) > -70 }
        if (abs.isEmpty()) return -70.0
        val rel = lk(abs.average()) - 10
        val gated = abs.filter { lk(it) > rel }
        return lk((if (gated.isEmpty()) abs else gated).average())
    }
}
