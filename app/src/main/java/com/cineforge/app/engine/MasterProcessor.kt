@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/**
 * Cinema mastering on the final mix: make-up gain to the loudness target, dialogue EQ (rumble cut,
 * a gentle presence lift where voices live, a touch of air) and a true-peak-safe limiter (instant
 * attack, smooth release, never above the ceiling).
 */
class MasterProcessor(private val gainDb: Float, private val ceilingDb: Float = -1f, private val dialogueEq: Boolean = true) : BaseAudioProcessor() {
    private var rate = 48000
    private var ch = 2
    private var float = false
    private var env = 1.0
    private lateinit var eq: Array<Array<Biquad>>

    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        fun run(x: Double): Double { val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2; x2 = x1; x1 = x; y2 = y1; y1 = y; return y }
    }

    private fun highpass(f: Double, q: Double): Biquad {
        val w = 2 * PI * f / rate; val al = sin(w) / (2 * q); val c = cos(w); val a0 = 1 + al
        return Biquad((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - al) / a0)
    }
    private fun peak(f: Double, q: Double, db: Double): Biquad {
        val a = 10.0.pow(db / 40); val w = 2 * PI * f / rate; val al = sin(w) / (2 * q); val c = cos(w); val a0 = 1 + al / a
        return Biquad((1 + al * a) / a0, -2 * c / a0, (1 - al * a) / a0, -2 * c / a0, (1 - al / a) / a0)
    }
    private fun highShelf(f: Double, db: Double): Biquad {
        val a = 10.0.pow(db / 40); val w = 2 * PI * f / rate; val c = cos(w); val s = sin(w); val al = s / 2 * sqrt(2.0)
        val a0 = (a + 1) - (a - 1) * c + 2 * sqrt(a) * al
        return Biquad(a * ((a + 1) + (a - 1) * c + 2 * sqrt(a) * al) / a0, -2 * a * ((a - 1) + (a + 1) * c) / a0, a * ((a + 1) + (a - 1) * c - 2 * sqrt(a) * al) / a0,
            2 * ((a - 1) - (a + 1) * c) / a0, ((a + 1) - (a - 1) * c - 2 * sqrt(a) * al) / a0)
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        rate = inputAudioFormat.sampleRate; ch = inputAudioFormat.channelCount; float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        eq = Array(ch) { if (dialogueEq) arrayOf(highpass(30.0, 0.7), peak(3000.0, 0.9, 2.0), highShelf(10000.0, 1.0)) else arrayOf(highpass(25.0, 0.7)) }
        env = 1.0
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val inb = inputBuffer.order(ByteOrder.nativeOrder())
        val bytes = inb.remaining()
        val out = replaceOutputBuffer(bytes).order(ByteOrder.nativeOrder())
        val g = 10.0.pow(gainDb / 20.0)
        val ceil = 10.0.pow(ceilingDb / 20.0)
        val rel = exp(-1.0 / (0.12 * rate))
        val frames = bytes / (if (float) 4 else 2) / ch
        val v = DoubleArray(ch)
        for (f in 0 until frames) {
            var pk = 0.0
            for (c in 0 until ch) {
                var x = if (float) inb.float.toDouble() else inb.short / 32768.0
                x *= g
                for (bq in eq[c]) x = bq.run(x)
                v[c] = x; pk = max(pk, abs(x))
            }
            // Gain the peak needs to stay under the ceiling; instant attack, smooth release.
            val need = if (pk > ceil) ceil / pk else 1.0
            env = if (need < env) need else need + (env - need) * rel
            for (c in 0 until ch) {
                var y = v[c] * env
                if (abs(y) > ceil) y = sign(y) * (ceil * tanh(abs(y) / ceil))   // final safety: soft clip
                if (float) out.putFloat(y.toFloat()) else out.putShort((y * 32767).roundToInt().coerceIn(-32768, 32767).toShort())
            }
        }
        inb.position(inb.limit())
        out.flip()
    }

    @Deprecated("") @Suppress("OVERRIDE_DEPRECATION")
    override fun onFlush() { env = 1.0; if (::eq.isInitialized) for (a in eq) for (b in a) { b.x1 = 0.0; b.x2 = 0.0; b.y1 = 0.0; b.y2 = 0.0 } }
}

/** Louder by [gain], with peaks rounded off softly instead of clipping. */
class BoostProcessor(private val gain: Float) : BaseAudioProcessor() {
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    private fun soft(x: Float): Float { val a = abs(x); return if (a <= 0.8f) x else sign(x) * (0.8f + 0.2f * tanh((a - 0.8f) / 0.2f)) }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val inb = inputBuffer.order(ByteOrder.nativeOrder())
        val out = replaceOutputBuffer(inb.remaining()).order(ByteOrder.nativeOrder())
        if (this.inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) while (inb.remaining() >= 4) out.putFloat(soft(inb.float * gain))
        else while (inb.remaining() >= 2) out.putShort((soft(inb.short / 32768f * gain) * 32767f).roundToInt().toShort())
        inb.position(inb.limit()); out.flip()
    }
}
