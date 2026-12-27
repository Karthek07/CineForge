package com.cineforge.app.engine

import android.media.AudioFormat
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import java.nio.ByteBuffer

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
}
