package com.cineforge.app.engine

import android.media.AudioFormat
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Uncompressed sound as decoders hand it over: 8, 16, 24 or 32 bit, or float. */
object Pcm {
    fun encoding(f: MediaFormat): Int = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT

    fun bytes(enc: Int) = when (enc) { AudioFormat.ENCODING_PCM_8BIT -> 1; AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3; AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4; else -> 2 }

    /** Sample [i] (all channels counted) after [base] in the little-endian buffer [b], −1..1. */
    fun at(b: ByteBuffer, base: Int, i: Int, enc: Int): Float = when (enc) {
        AudioFormat.ENCODING_PCM_8BIT -> ((b.get(base + i).toInt() and 255) - 128) / 128f
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> { val p = base + i * 3; (((b.get(p + 2).toInt() shl 16) or ((b.get(p + 1).toInt() and 255) shl 8) or (b.get(p).toInt() and 255))) / 8388608f }
        AudioFormat.ENCODING_PCM_32BIT -> b.getInt(base + i * 4) / 2147483648f
        AudioFormat.ENCODING_PCM_FLOAT -> b.getFloat(base + i * 4)
        else -> b.getShort(base + i * 2) / 32768f
    }

    /** The first sound track this phone can play (some files carry an extra one it can't), or null. */
    fun track(ex: MediaExtractor): Int? {
        val all = (0 until ex.trackCount).filter { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        if (all.size < 2) return all.firstOrNull()
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        return all.firstOrNull { t -> val f = ex.getTrackFormat(t); f.getString(MediaFormat.KEY_MIME) == "audio/raw" || runCatching { list.findDecoderForFormat(f) }.getOrNull() != null } ?: all.first()
    }

    /**
     * A sound decoder with MediaCodec's own calls. Uncompressed sound needs no decoding and phones refuse some of its
     * kinds (24 bit), so it is passed straight through.
     */
    class Decoder(private val fmt: MediaFormat) {
        private val c: MediaCodec? = if (fmt.getString(MediaFormat.KEY_MIME) == "audio/raw") null else MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        private val big = c == null && fmt.containsKey("pcm-big-endian") && fmt.getInteger("pcm-big-endian") == 1
        private var buf = ByteBuffer.allocateDirect(if (c != null) 0 else 1 shl 20).order(ByteOrder.LITTLE_ENDIAN); private var full = false; private var size = 0; private var t = 0L; private var fl = 0
        val outputFormat: MediaFormat get() = c?.outputFormat ?: fmt
        fun start() { c?.configure(fmt, null, null, 0); c?.start() }
        fun dequeueInputBuffer(us: Long): Int = c?.dequeueInputBuffer(us) ?: if (full) -1 else 0
        fun getInputBuffer(i: Int): ByteBuffer? = if (c != null) c.getInputBuffer(i) else buf.also { it.clear() }
        fun queueInputBuffer(i: Int, off: Int, n: Int, us: Long, flags: Int) { if (c != null) c.queueInputBuffer(i, off, n, us, flags) else { full = true; size = n; t = us; fl = flags; if (big) swap(n) } }
        fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, us: Long): Int { if (c != null) return c.dequeueOutputBuffer(info, us); if (!full) return MediaCodec.INFO_TRY_AGAIN_LATER; info.set(0, size, t, fl); return 0 }
        fun getOutputBuffer(i: Int): ByteBuffer? = if (c != null) c.getOutputBuffer(i) else buf.also { it.clear() }
        fun releaseOutputBuffer(i: Int, show: Boolean) { if (c != null) c.releaseOutputBuffer(i, show) else full = false }
        fun stop() { c?.stop() }
        fun release() { c?.release() }
        private fun swap(n: Int) { val k = bytes(encoding(fmt)); if (k < 2) return; var p = 0; while (p + k <= n) { for (j in 0 until k / 2) { val a = buf.get(p + j); buf.put(p + j, buf.get(p + k - 1 - j)); buf.put(p + k - 1 - j, a) }; p += k } }
    }
}
