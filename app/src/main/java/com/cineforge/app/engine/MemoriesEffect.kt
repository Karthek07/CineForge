@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.cineforge.app.CrashLog
import com.cineforge.app.safeIn

/** Memories around the person: runs on the framed picture, before transitions, colours and bars, so those cover everything. */
class MemoriesEffect(private val holder: ParamsHolder, private val clipId: String, private val deep: Boolean) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = MemoriesProgram(context, useHdr, holder, clipId, deep)
}

private class MemoriesProgram(ctx: Context, hdr: Boolean, private val holder: ParamsHolder, private val clipId: String, deep: Boolean) : BaseGlShaderProgram(hdr || deep, 1) {
    private val copy = GlProgram(PowerShaders.VS, COPY).apply { setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE) }
    private val painter = MemoriesPainter(ctx, hdr, holder, clipId)
    private var w = 1; private var h = 1; private var broken = false

    override fun configure(inputWidth: Int, inputHeight: Int): Size { w = inputWidth; h = inputHeight; return Size(w, h) }

    private fun pass(tex: Int) { copy.use(); copy.setSamplerTexIdUniform("uTex", tex, 0); copy.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4) }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            if (broken || !painter.draw(inputTexId, presentationTimeUs, w, h)) pass(inputTexId)
        } catch (e: Exception) {
            CrashLog.error("memories", e)
            // The film goes on without them; an export says so instead of leaving them out silently.
            if (!holder.realtime) throw VideoFrameProcessingException(e, presentationTimeUs)
            broken = true; runCatching { GLES20.glDisable(GLES20.GL_BLEND); pass(inputTexId) }
        }
    }

    override fun release() { super.release(); runCatching { painter.release(); copy.delete() } }

    private companion object {
        const val COPY = "precision highp float;\nuniform sampler2D uTex;\nvarying vec2 vTexCoords;\nvoid main() { gl_FragColor = vec4(texture2D(uTex, vTexCoords).rgb, 1.0); }\n"
    }
}

/** Draws clip [clipId] with its memories into the frame that is bound. Made and used on the GL thread. */
class MemoriesPainter(private val ctx: Context, private val hdr: Boolean, private val holder: ParamsHolder, private val clipId: String) {
    private val gl = MemoryGl { w, h -> GlUtil.createTexture(w, h, hdr) }
    private var w = 1; private var h = 1
    private var rt: MemoriesRuntime? = null; private var player: MemoryPlayer? = null
    private var director: MemoryDirector? = null; private var directorFor = ""
    private var lastUs = Long.MIN_VALUE

    /** False when there is nothing to draw: the picture goes on as it is. [srcUs] = the moment of the file in the picture, when it isn't the one the clip has at [us]. */
    fun draw(inputTexId: Int, us: Long, width: Int, height: Int, srcUs: Long = -1L): Boolean {
        val a = holder.anim[clipId]; val now = a?.memories
        if (a == null || now == null || holder.cropEditClipId == clipId || now.files.isEmpty()) return false
        w = width; h = height
        if (now !== rt) {
            val old = rt; val pl = player ?: MemoryPlayer(holder.realtime) { holder.onLiveMask?.invoke() }.also { player = it }
            pl.rt = now; if (old == null || old.m.line1 != now.m.line1 || old.m.line2 != now.m.line2 || (old.m.look == MemoryStyle.YEAR) != (now.m.look == MemoryStyle.YEAR)) pl.letters = MemoryLetters(ctx, now.m)
            rt = now; director = null
        }
        val p = player ?: return false; val l = p.letters ?: return false
        val jumped = lastUs == Long.MIN_VALUE || us < lastUs || us - lastUs > 250_000L; lastUs = us; p.patience = if (jumped) 260 else 0
        val m = map(us, a); val person = p.person; val key = "$w $h ${person != null}"
        if (director == null || directorFor != key) { directorFor = key; director = MemoryDirector(now.m, now.files.size, w.toFloat() / h, now.totalS, person != null, now.beats, free(person, m)) { l.text(it) } }
        val d = director ?: return false; val t = now.fromS + (us - a.timing.clipStartUs).coerceAtLeast(0L) / 1e6f
        if (person != null) p.matteFor(if (srcUs >= 0L) srcUs else a.timing.sourceUs(us))
        gl.draw(d.at(t), p, inputTexId, w, h, m, hdr, holder.hdrWhite)
        if (holder.realtime) for (ahead in AHEAD) gl.announce(d.at(t + ahead), p, w, h)
        val e = GLES20.glGetError(); if (e != GLES20.GL_NO_ERROR) CrashLog.log("memories", "GL error $e in style ${now.m.style}")
        return true
    }

    /** Film frame (0..1, y down) → the clip's own picture (0..1, y down) at this moment: framing, keyframes and stabilising included. */
    private fun map(us: Long, a: ClipAnim): FloatArray {
        val t = holder.transformAt(clipId, us); val sw = a.srcW * t.squeeze.coerceIn(1f, 2.5f); val sh = a.srcH
        var m = TransformMapping.of(t, sw, sh, w.toFloat(), h.toFloat()); holder.stabAt(clipId, us)?.let { (st, i) -> m = TransformMapping.withStab(m, st, i, sw, sh) }
        val k = m.h; return floatArrayOf((k[0] * w / sw).toFloat(), (k[1] * h / sw).toFloat(), (k[2] / sw).toFloat(), (k[3] * w / sh).toFloat(), (k[4] * h / sh).toFloat(), (k[5] / sh).toFloat(), (k[6] * w).toFloat(), (k[7] * h).toFloat(), k[8].toFloat())
    }

    /** The free place beside the head, as it's framed in the film. */
    private fun free(b: MemoriesStore.MatteBook?, m: FloatArray): Float {
        if (b == null) return 0.38f
        val c = FloatArray(64)
        for (i in c.indices) for (y in 0 until 14) {
            val u = (i + 0.5f) / c.size; val v = 0.05f + 0.42f * y / 14; val z = m[6] * u + m[7] * v + m[8]; val x = (m[0] * u + m[1] * v + m[2]) / z; val q = (m[3] * u + m[4] * v + m[5]) / z
            if (x in 0f..1f && q in 0f..1f) c[i] += b.grid[(q * MemoriesStore.GH).toInt().safeIn(0, MemoriesStore.GH - 1) * MemoriesStore.GW + (x * MemoriesStore.GW).toInt().safeIn(0, MemoriesStore.GW - 1)]
        }
        return MemoryDirector.free(c)
    }

    fun release() { runCatching { player?.release() }; player = null; rt = null; director = null; runCatching { gl.release() } }

    private companion object { val AHEAD = floatArrayOf(0.05f, 0.1f, 0.16f) }
}
