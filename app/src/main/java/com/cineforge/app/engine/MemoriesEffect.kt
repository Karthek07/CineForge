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
    private val painter = MemoriesPainter(ctx, hdr, holder, clipId, deep)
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
/** [deep]: 16 bits a colour on the way, also in a standard film (exports), so nothing is lost between the steps. */
class MemoriesPainter(private val ctx: Context, private val hdr: Boolean, private val holder: ParamsHolder, private val clipId: String, private val deep: Boolean = false) {
    private val gl = MemoryGl { w, h -> GlUtil.createTexture(w, h, hdr || deep) }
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
            val pl = player ?: MemoryPlayer(holder.realtime) { holder.onLiveMask?.invoke() }.also { player = it }
            pl.rt = now
            rt = now; director = null
        }
        val p = player ?: return false
        val jumped = lastUs == Long.MIN_VALUE || us < lastUs || us - lastUs > 250_000L; val moved = us != lastUs; lastUs = us; p.patience = if (jumped) 260 else 0; p.hurry = !jumped && moved
        val m = map(us, a); val person = p.person; val run = now.eye; val flight = run?.inPlate != null && run.outPlate != null; val key = "$w $h ${person != null} $flight"
        if (director == null || directorFor != key) { directorFor = key; val at = place(person, m); director = MemoryDirector(now.m, now.files.size, w.toFloat() / h, now.totalS, person != null, now.beats, at[0], at[1], at[2], at[3], flight) }
        // The shot before and after the flight is left exactly as it is.
        if (now.m.look == MemoryStyle.EYE && !away(now, run, flight, a, p, us)) return false
        lastMap = m; val d = director ?: return false; val t = now.fromS + (us - a.timing.clipStartUs).coerceAtLeast(0L) / 1e6f
        val own = if (srcUs >= 0L) srcUs else a.timing.sourceUs(us); val still = frozen(now, a, p, inputTexId, us, t, own, m, jumped)
        if (person != null) if (still != null) p.matteFor(still.srcUs, now.stillMatte) else p.matteFor(own)
        val scene = d.at(t); if (run != null && flight) scene.eye = eye(run, now, a, p, t, still?.srcUs ?: own, still?.map ?: m, us)
        gl.draw(scene, p, still?.tex ?: inputTexId, w, h, still?.map ?: m, hdr, holder.hdrWhite); lastT = t
        if (holder.realtime) for (ahead in AHEAD) gl.announce(d.at(t + ahead), p, w, h)
        val e = GLES20.glGetError(); if (e != GLES20.GL_NO_ERROR) CrashLog.log("memories", "GL error $e in style ${now.m.style}")
        return true
    }

    /** The camera on its way into the eye or out of it at [t], or null when it stands still. */
    private fun eye(r: EyeRun, now: MemoriesRuntime, a: ClipAnim, p: MemoryPlayer, t: Float, own: Long, m: FloatArray, us: Long): EyeShot? {
        val w0 = r.times; val back = t > (w0.t1 + w0.t2) / 2f; val f = (if (back) r.outPlate else r.inPlate) ?: return null
        // Everything is at hand a moment before the camera moves.
        if (t > w0.t0 - 1.5f && !back || t > w0.t2 - 1.5f && t < w0.t3) p.eyeSoon(f)
        if (!(t > w0.t0 && t < w0.t1 || t > w0.t2 && t < w0.t3)) return null
        val plate = EyeStore.head(f) ?: return null; gl.clipFrom = if (EyeStore.isCode(f)) HdrColor.from(holder.clipTransfer[clipId] ?: 3) else 0f
        val asp = w.toFloat() / h; val shape = a.srcW / a.srcH.coerceAtLeast(1f); val src = if (back) r.outUs else r.inUs; val from = a.timing.clipStartUs
        val film = (from + (((if (back) r.outCut else r.inCut) - now.fromS) * 1e6f).toLong()).coerceIn(from, from + a.timing.clipLengthUs - 1_000L)
        // (A still that stands for the running film is framed as it was at its own moment.)
        val frozen = m !== lastMap; val held = r.track.at(src, r.eye)?.let { EyeAt.of(it, shape, if (frozen) m else map(film, a), asp) }; val here = r.track.at(own, r.eye)?.let { EyeAt.of(it, shape, m, asp) }
        return EyeCamera.shot(w0, t, here, held, plate, f.path, asp, now.m.seed, if (back) r.outCut else r.inCut)
    }
    private var lastMap: FloatArray? = null
    /** Something of the eye or the memories is in the picture at [us] (or the picture needs the rest: it stands still, or has empty sides). */
    private fun away(now: MemoriesRuntime, r: EyeRun?, flight: Boolean, a: ClipAnim, p: MemoryPlayer, us: Long): Boolean {
        val w0 = r?.times ?: return false; val t = now.fromS + (us - a.timing.clipStartUs).coerceAtLeast(0L) / 1e6f; if (t > w0.t0 && t < w0.t3 + (if (flight) 0f else 0.5f) || now.m.freeze != 0) return true
        (if (t <= w0.t0 && t > w0.t0 - 1.5f) r.inPlate else null)?.let { p.eyeSoon(it) }; return gl.offFrame(map(us, a))
    }

    private var shot: FreezeShot? = null; private var lastT = -1f
    /** The still to draw instead of the video, or null while the person moves. */
    private fun frozen(now: MemoriesRuntime, a: ClipAnim, p: MemoryPlayer, input: Int, us: Long, t: Float, own: Long, m: FloatArray, jumped: Boolean): FreezeShot? {
        if (now.m.freeze == 0 || now.uri.isEmpty()) return null
        val at = (now.m.freezeAt.coerceIn(0f, 1f) * now.totalS).coerceAtMost(now.totalS - 0.05f); val from = a.timing.clipStartUs
        val film = (from + ((at - now.fromS) * 1e6f).toLong()).coerceIn(from, from + a.timing.clipLengthUs - 20_000L); val f = shot ?: FreezeShot(ctx, hdr, deep, holder, clipId).also { shot = it }
        val key = "$film ${now.stillUs} $w $h ${now.uri} ${holder.transformAt(clipId, film)}"; val whole = now.m.freeze == 2; val other = now.stillUs >= 0L; val on = whole || if (other) at < now.fromS else us >= film
        if (f.key != key) {
            // Playing into it: the very picture that is here now stays. Otherwise it comes from the file, ahead of time so nothing waits at the moment itself.
            if (!whole && !other && us >= film && us - film < 60_000L && (!jumped || us - film < 9_000L)) f.keep(key, input, w, h, own, m)
            else if (on) {
                val book = now.stillMatte?.let { MemoriesStore.matte(it) } ?: p.person; val src = (if (other) now.stillUs else a.timing.sourceUs(film)).let { s -> book?.moment(s) ?: s }; f.read(key, now.uri, now.fps, src, film, w, h, map(film, a))
            }
        }
        return if (f.key == key && on) f else null
    }

    /** Film frame (0..1, y down) → the clip's own picture (0..1, y down) at this moment: framing, keyframes and stabilising included. */
    private fun map(us: Long, a: ClipAnim): FloatArray {
        val t = holder.transformAt(clipId, us); val sw = a.srcW * t.squeeze.coerceIn(1f, 2.5f); val sh = a.srcH
        var m = TransformMapping.of(t, sw, sh, w.toFloat(), h.toFloat()); holder.stabAt(clipId, us)?.let { (st, i) -> m = TransformMapping.withStab(m, st, i, sw, sh) }
        val k = m.h; return floatArrayOf((k[0] * w / sw).toFloat(), (k[1] * h / sw).toFloat(), (k[2] / sw).toFloat(), (k[3] * w / sh).toFloat(), (k[4] * h / sh).toFloat(), (k[5] / sh).toFloat(), (k[6] * w).toFloat(), (k[7] * h).toFloat(), k[8].toFloat())
    }

    /** Where the sky is free and where the head is, as the clip is framed in the film. */
    private fun place(b: MemoriesStore.MatteBook?, m: FloatArray): FloatArray {
        if (b == null) return floatArrayOf(0.38f, 0.5f, 0.2f, 0.12f)
        val gw = MemoriesStore.GW; val gh = MemoriesStore.GH; val c = FloatArray(gw * gh)
        for (y in 0 until gh) for (x in 0 until gw) {
            val u = (x + 0.5f) / gw; val v = (y + 0.5f) / gh; val z = m[6] * u + m[7] * v + m[8]; val p = (m[0] * u + m[1] * v + m[2]) / z; val q = (m[3] * u + m[4] * v + m[5]) / z
            if (p in 0f..1f && q in 0f..1f) c[y * gw + x] = b.grid[(q * gh).toInt().safeIn(0, gh - 1) * gw + (p * gw).toInt().safeIn(0, gw - 1)]
        }
        return MemoryDirector.place(c, gw, gh)
    }

    fun release() { runCatching { player?.release() }; runCatching { shot?.release() }; shot = null; player = null; rt = null; director = null; runCatching { gl.release() } }

    private companion object { val AHEAD = floatArrayOf(0.05f, 0.1f, 0.16f) }
}
