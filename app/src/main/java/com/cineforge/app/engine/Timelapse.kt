@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import android.content.Context
import android.net.Uri
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.GlEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.common.SpeedParameters
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.cineforge.app.CrashLog
import com.cineforge.app.model.VideoClip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.math.exp

/**
 * Hyperlapse / time-lapse: the clip played [speed]× faster, every real frame used — the last [blend]
 * frames averaged into each (a long "dragged shutter", so motion streaks smoothly instead of jumping)
 * and exposure flicker evened out — then dropped to 30 fps. Baked into a new file.
 */
object Timelapse {

    suspend fun bake(ctx: Context, c: VideoClip, speed: Float, blend: Int, deflicker: Boolean, onProgress: (Int) -> Unit): File? = coroutineScope {
        val out = File(File(ctx.filesDir, "timelapse").also { it.mkdirs() }, "tl_${System.currentTimeMillis()}.mp4")
        val clip = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.startMs).setEndPositionMs(c.endMs).build()
        val mi = MediaItem.Builder().setUri(c.uri).setClippingConfiguration(clip).build()
        val sp = object : SpeedProvider {
            override fun getSpeed(timeUs: Long): Float = speed
            override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
        }
        val item = EditedMediaItem.Builder(mi)
            .setRemoveAudio(true)
            .setSpeed(SpeedParameters(sp, false))
            .setEffects(Effects(emptyList(), listOf(TimelapseEffect(blend, deflicker, speed))))
            .build()
        val comp = Composition.Builder(EditedMediaItemSequence.withAudioAndVideoFrom(listOf(item)))
            .setHdrMode(if (c.isHdr) Composition.HDR_MODE_KEEP_HDR else Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .setEffects(Effects(emptyList(), listOf(FrameDropEffect.createDefaultFrameDropEffect(30f))))
            .build()
        val ok = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val enc = DefaultEncoderFactory.Builder(ctx)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(120_000_000).build())
                    .setEnableFallback(true).build()
                val t = Transformer.Builder(ctx)
                    .setVideoMimeType(MimeTypes.VIDEO_H265)
                    .setEncoderFactory(enc)
            // Heavy effects (AI depth, first shader build) can take a while per frame: don't abort the export.
            .setMaxDelayBetweenMuxerSamplesMs(180_000L)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) { if (cont.isActive) cont.resume(true) }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            CrashLog.error("timelapse", exportException); if (cont.isActive) cont.resume(false)
                        }
                    }).build()
                t.start(comp, out.path)
                launch {
                    val ph = ProgressHolder()
                    while (cont.isActive) { delay(400); if (cont.isActive && t.getProgress(ph) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(ph.progress) }
                }
                cont.invokeOnCancellation { runCatching { t.cancel() } }
            }
        }
        if (ok && out.length() > 1024) out else { out.delete(); null }
    }
}

class TimelapseEffect(private val blend: Int, private val deflicker: Boolean, private val speed: Float) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean) = TimelapseProgram(useHdr, blend.coerceIn(1, 8), deflicker, speed)
}

class TimelapseProgram(private val useHdr: Boolean, private val blend: Int, private val deflicker: Boolean, speed: Float) :
    BaseGlShaderProgram(/* useHighPrecisionColorComponents= */ useHdr, /* texturePoolCapacity= */ 1) {

    private val copy: GlProgram
    private val avg: GlProgram
    private val ring = IntArray(blend); private val ringFbo = IntArray(blend)
    private var filled = 0; private var head = 0
    private var w = 0; private var h = 0
    private var smallTex = 0; private var smallFbo = 0
    private var target = -1.0
    private val alpha = 1.0 - exp(-1.0 / (8.0 * speed.coerceAtLeast(1f)))   // ~8 output frames of memory

    init {
        try {
            copy = GlProgram(SmoothShaders.VERTEX, SmoothShaders.COPY)
            avg = GlProgram(SmoothShaders.VERTEX, AVG)
        } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e) }
        for (p in listOf(copy, avg)) p.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        if (inputWidth != w || inputHeight != h) {
            freeTex()
            w = inputWidth; h = inputHeight
            for (i in 0 until blend) { ring[i] = GlUtil.createTexture(w, h, useHdr); ringFbo[i] = GlUtil.createFboForTexture(ring[i]) }
            smallTex = GlUtil.createTexture(32, 18, false); smallFbo = GlUtil.createFboForTexture(smallTex)
            filled = 0; head = 0
        }
        return Size(inputWidth, inputHeight)
    }

    private fun quad(p: GlProgram) { p.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4) }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val saved = IntArray(1); val vp = IntArray(4)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0); GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
            // Keep this frame in the ring.
            GlUtil.focusFramebufferUsingCurrentContext(ringFbo[head], w, h)
            copy.use(); copy.setSamplerTexIdUniform("uTex", inputTexId, 0); quad(copy)
            head = (head + 1) % blend; filled = minOf(filled + 1, blend)
            // Exposure flicker: this frame's mean brightness against a slow running average.
            var gain = 1f
            if (deflicker) {
                GlUtil.focusFramebufferUsingCurrentContext(smallFbo, 32, 18)
                copy.setSamplerTexIdUniform("uTex", inputTexId, 0); quad(copy)
                val buf = ByteBuffer.allocateDirect(32 * 18 * 4).order(ByteOrder.nativeOrder())
                GLES20.glReadPixels(0, 0, 32, 18, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                var s = 0.0
                for (i in 0 until 32 * 18) s += 0.2126 * (buf.get(i * 4).toInt() and 255) + 0.7152 * (buf.get(i * 4 + 1).toInt() and 255) + 0.0722 * (buf.get(i * 4 + 2).toInt() and 255)
                val m = s / (32 * 18) / 255.0 + 1e-3
                target = if (target < 0) m else target + (m - target) * alpha
                gain = (target / m).toFloat().coerceIn(0.75f, 1.35f)
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0]); GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
            avg.use()
            for (i in 0 until 8) avg.setSamplerTexIdUniform("uT$i", ring[if (i < filled) (head - 1 - i + blend * 2) % blend else (head - 1 + blend) % blend], i)
            avg.setFloatUniform("uN", filled.toFloat())
            avg.setFloatUniform("uGain", gain)
            quad(avg)
        } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e, presentationTimeUs) }
    }

    private fun freeTex() {
        runCatching { for (i in 0 until blend) if (ring[i] != 0) { GlUtil.deleteFbo(ringFbo[i]); GlUtil.deleteTexture(ring[i]); ring[i] = 0 } }
        runCatching { if (smallTex != 0) { GlUtil.deleteFbo(smallFbo); GlUtil.deleteTexture(smallTex); smallTex = 0 } }
    }

    override fun release() {
        super.release()
        freeTex()
        runCatching { copy.delete(); avg.delete() }
    }

    companion object {
        // gain is applied in light (squared), the average in display values (close enough for 8-bit SDR / HLG).
        const val AVG = """
precision highp float;
uniform sampler2D uT0; uniform sampler2D uT1; uniform sampler2D uT2; uniform sampler2D uT3;
uniform sampler2D uT4; uniform sampler2D uT5; uniform sampler2D uT6; uniform sampler2D uT7;
uniform float uN;
uniform float uGain;
varying vec2 vTexCoords;
void main() {
  vec3 a = texture2D(uT0, vTexCoords).rgb;
  if (uN > 1.5) a += texture2D(uT1, vTexCoords).rgb;
  if (uN > 2.5) a += texture2D(uT2, vTexCoords).rgb;
  if (uN > 3.5) a += texture2D(uT3, vTexCoords).rgb;
  if (uN > 4.5) a += texture2D(uT4, vTexCoords).rgb;
  if (uN > 5.5) a += texture2D(uT5, vTexCoords).rgb;
  if (uN > 6.5) a += texture2D(uT6, vTexCoords).rgb;
  if (uN > 7.5) a += texture2D(uT7, vTexCoords).rgb;
  a /= uN;
  gl_FragColor = vec4(a * sqrt(uGain), 1.0);
}
"""
    }
}
