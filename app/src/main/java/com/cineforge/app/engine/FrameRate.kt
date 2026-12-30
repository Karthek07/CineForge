@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import android.content.Context
import android.media.metrics.LogSessionId
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.transformer.Codec
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

object FrameRate {
    private val USUAL = floatArrayOf(24f, 25f, 30f, 48f, 50f, 60f, 120f)
    /** The broadcast rates; only when the footage is exactly that (a "30" that measures 29.92 is a 30). */
    private val BROADCAST = floatArrayOf(23.976f, 29.97f, 47.952f, 59.94f, 119.88f)

    /** Phones record "30" as 29.87 or 30.02; the film gets the real 30 (or 29.97 when that is what it was). */
    fun usual(fps: Float): Float = BROADCAST.firstOrNull { abs(it - fps) < 0.004f } ?: USUAL.minBy { abs(it - fps) }.let { if (abs(it - fps) < 1.2f) it else fps.roundToInt().toFloat() }

    /** Going from [from] to [to] frames a second needs frames that were never filmed (30 to 60, 30 to 24, 60 to 24 …). */
    fun needsNew(from: Float, to: Float): Boolean {
        val r = usual(from) / to
        return r < 0.98f || abs(r - r.roundToInt()) > 0.02f
    }
}

/**
 * Last step of the export: a constant frame rate. Frames sit exactly on the grid of [fps]; where the footage has none
 * for a place (a phone that skipped one, a 30 fps clip in a 60 fps film) the nearest one is shown again, and only
 * frames beyond the rate are left out. Media3's own effect only leaves frames out.
 */
class FrameRateEffect(private val fps: Float, private val deep: Boolean) : GlEffect {
    /** The last place filled; shared by the film's clips, which each get their own program. */
    internal var last = -1L
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = FrameRateProgram(this, 1_000_000.0 / fps, useHdr || deep)
}

private class FrameRateProgram(private val film: FrameRateEffect, private val step: Double, private val fine: Boolean) : GlShaderProgram {
    private var inputListener: GlShaderProgram.InputListener = object : GlShaderProgram.InputListener {}
    private var outputListener: GlShaderProgram.OutputListener = object : GlShaderProgram.OutputListener {}
    private var errorListener: GlShaderProgram.ErrorListener = GlShaderProgram.ErrorListener { }
    private var errorExecutor: Executor = Executor { it.run() }
    private val copy: GlProgram = try { Programs.get("rate", SmoothShaders.VERTEX, SmoothShaders.COPY) } catch (e: Exception) { throw VideoFrameProcessingException(e) }
    private val pool = ArrayList<GlTextureInfo>()
    private val free = ArrayList<Boolean>()
    /** The last frame that was written. */
    private var held: GlTextureInfo? = null
    private var holds = false
    private var cur: GlTextureInfo? = null
    private var curAt = 0L
    private var before = C.TIME_UNSET
    /** Places still to fill from this frame: (from the held one?, place). */
    private val todo = ArrayDeque<Pair<Boolean, Long>>()
    private var ending = false

    init { copy.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE) }

    override fun setInputListener(inputListener: GlShaderProgram.InputListener) { this.inputListener = inputListener; if (cur == null) inputListener.onReadyToAcceptInputFrame() }
    override fun setOutputListener(outputListener: GlShaderProgram.OutputListener) { this.outputListener = outputListener }
    override fun setErrorListener(executor: Executor, errorListener: GlShaderProgram.ErrorListener) { errorExecutor = executor; this.errorListener = errorListener }

    private fun tex(w: Int, h: Int): GlTextureInfo { val t = GlUtil.createTexture(w, h, fine); return GlTextureInfo(t, GlUtil.createFboForTexture(t), C.INDEX_UNSET, w, h) }
    private fun del(t: GlTextureInfo?) { t ?: return; runCatching { GlUtil.deleteFbo(t.fboId); GlUtil.deleteTexture(t.texId) } }
    private fun ensure(w: Int, h: Int) {
        if (pool.isNotEmpty() && pool[0].width == w && pool[0].height == h) return
        pool.forEach { del(it) }; pool.clear(); free.clear(); del(held); holds = false
        repeat(2) { pool += tex(w, h); free += true }
        held = tex(w, h)
    }
    private fun blit(from: Int, to: GlTextureInfo) {
        GlUtil.focusFramebufferUsingCurrentContext(to.fboId, to.width, to.height)
        copy.use(); copy.setSamplerTexIdUniform("uTex", from, 0); copy.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    override fun queueInputFrame(glObjectsProvider: GlObjectsProvider, inputTexture: GlTextureInfo, presentationTimeUs: Long) {
        try {
            ensure(inputTexture.width, inputTexture.height)
            cur = inputTexture; curAt = presentationTimeUs
            val x = presentationTimeUs / step
            // A frame that comes one step after the last takes the next place even when it is a little early or late;
            // otherwise the small wobble of phone footage would repeat one frame and lose the next.
            var k = x.roundToLong()
            val steady = before == C.TIME_UNSET || abs((presentationTimeUs - before) / step - 1.0) < 0.3
            if (steady && film.last >= 0 && abs(film.last + 1 - x) <= 0.8) k = film.last + 1
            todo.clear()
            if (k > film.last) {
                for (j in film.last + 1 until k) {
                    val b = before
                    val old = holds && b != C.TIME_UNSET && (j * step - b) / max(1L, presentationTimeUs - b) < 0.5
                    todo.add(old to j)
                }
                todo.add(false to k)
                film.last = k
            }
            before = presentationTimeUs
            pump()
        } catch (e: Exception) { errorExecutor.execute { errorListener.onError(VideoFrameProcessingException.from(e, presentationTimeUs)) } }
    }

    private fun pump() {
        try {
            val input = cur
            if (input != null) {
                while (todo.isNotEmpty()) {
                    val slot = free.indexOf(true)
                    if (slot < 0) return
                    val (old, k) = todo.removeFirst()
                    blit(if (old) held!!.texId else input.texId, pool[slot])
                    free[slot] = false
                    if (todo.isEmpty()) { blit(input.texId, held!!); holds = true }
                    outputListener.onOutputFrameAvailable(pool[slot], (k * step).roundToLong())
                }
                cur = null
                inputListener.onInputFrameProcessed(input)
                if (ending) { ending = false; outputListener.onCurrentOutputStreamEnded() } else inputListener.onReadyToAcceptInputFrame()
            }
        } catch (e: Exception) { errorExecutor.execute { errorListener.onError(VideoFrameProcessingException.from(e, curAt)) } }
    }

    override fun releaseOutputFrame(outputTexture: GlTextureInfo) {
        val i = pool.indexOfFirst { it.texId == outputTexture.texId }
        if (i >= 0) free[i] = true
        pump()
    }
    override fun signalEndOfCurrentInputStream() { if (cur == null) outputListener.onCurrentOutputStreamEnded() else ending = true }
    override fun flush() {
        todo.clear(); cur = null; ending = false; before = C.TIME_UNSET; holds = false
        for (i in free.indices) free[i] = true
        inputListener.onFlush(); inputListener.onReadyToAcceptInputFrame()
    }
    override fun release() { runCatching { Programs.drop(copy) }; pool.forEach { del(it) }; pool.clear(); free.clear(); del(held); held = null }
}

/** Tells the encoder the film's real frame rate (Media3 passes on the first clip's), so the bitrate is what was asked for. */
class RatedEncoders(private val real: Codec.EncoderFactory, private val fps: Float) : Codec.EncoderFactory {
    override fun createForAudioEncoding(format: Format, logSessionId: LogSessionId?): Codec = real.createForAudioEncoding(format, logSessionId)
    override fun createForVideoEncoding(format: Format, logSessionId: LogSessionId?): Codec =
        real.createForVideoEncoding(if (fps > 0f) format.buildUpon().setFrameRate(fps).build() else format, logSessionId)
    override fun isVideoFormatSupported(format: Format): Boolean = real.isVideoFormatSupported(format)
    override fun audioNeedsEncoding(): Boolean = real.audioNeedsEncoding()
    override fun videoNeedsEncoding(): Boolean = real.videoNeedsEncoding()
}
