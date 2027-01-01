@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One moment of a clip kept as a still, framed as the film shows it: for the person who stands still while the memories go on.
 * Playing into that moment, the picture that is on its way is kept as it is ([keep]); anywhere else it's read from the file in
 * full size and colour ([read]), the same way transitions show their second clip.
 */
internal class FreezeShot(private val ctx: Context, private val hdr: Boolean, private val deep: Boolean, private val holder: ParamsHolder, private val clipId: String) {
    private class Tex { var tex = 0; var fbo = 0; private var w = 0; private var h = 0
        fun ensure(nw: Int, nh: Int, high: Boolean) { if (tex != 0 && w == nw && h == nh) return; release(); tex = GlUtil.createTexture(nw, nh, high); fbo = GlUtil.createFboForTexture(tex); w = nw; h = nh }
        fun focus() { GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo); GLES20.glViewport(0, 0, w, h) }
        fun release() { if (tex != 0) runCatching { GlUtil.deleteTexture(tex); GlUtil.deleteFbo(fbo) }; tex = 0; fbo = 0; w = 0; h = 0 } }
    private val src = Tex(); private val shot = Tex()
    private var prep: GlProgram? = null; private var place: GlProgram? = null; private var copy: GlProgram? = null
    /** What the still shows now; the source time and the framing of it. */
    var key = ""; private set
    var srcUs = 0L; private set
    var map: FloatArray = MemoryGl.IDENTITY; private set
    val tex get() = shot.tex
    private var triedAt = 0L; private var triedKey = ""

    private fun GlProgram.f(n: String, vararg v: Float) { runCatching { if (v.size == 1) setFloatUniform(n, v[0]) else setFloatsUniform(n, v) } }
    private fun GlProgram.draw() { bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4) }
    private fun make(v: String, f: String) = GlProgram(v, f).apply { setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE) }
    private inline fun <T> aside(block: () -> T): T {
        val was = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, was, 0); val vp = IntArray(4); GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0); GLES20.glDisable(GLES20.GL_BLEND)
        try { return block() } finally { GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, was[0]); GLES20.glViewport(vp[0], vp[1], vp[2], vp[3]) }
    }

    /** Keeps the picture [input] that is being drawn. */
    fun keep(k: String, input: Int, w: Int, h: Int, at: Long, m: FloatArray) = aside {
        val p = copy ?: make(CrossTransitionProgram.VERTEX, "precision highp float;\nuniform sampler2D uTex;\nvarying vec2 vTexCoords;\nvoid main() { gl_FragColor = vec4(texture2D(uTex, vTexCoords).rgb, 1.0); }\n").also { copy = it }
        shot.ensure(w, h, hdr || deep); shot.focus(); p.use(); p.setSamplerTexIdUniform("uTex", input, 0); p.draw(); key = k; srcUs = at; map = m
    }

    /** Reads the moment [at] of the file, framed as at [us] of the film. False = not there (yet). */
    fun read(k: String, uri: String, fps: Float, at: Long, us: Long, w: Int, h: Int, m: FloatArray): Boolean {
        val now = android.os.SystemClock.uptimeMillis(); if (k == triedKey && now - triedAt < 1_500) return false
        triedKey = k; triedAt = now; val id = "f|$clipId"
        val ok = runCatching { aside {
            val s = OverlaySources.getMedia(ctx, id, uri, false, fps) ?: return@aside false
            if (!s.prepare(at)) return@aside false
            val sc = min(1f, (if (holder.realtime) 1920f else 4096f) / max(s.width, s.height)); val sw = (s.width * sc).roundToInt().coerceAtLeast(2); val sh = (s.height * sc).roundToInt().coerceAtLeast(2)
            src.ensure(sw, sh, hdr || deep); src.focus(); val pr = prep ?: make(CrossTransitionProgram.VERTEX, CrossTransitionProgram.PREP).also { prep = it }
            pr.use(); pr.setSamplerTexIdUniform("uTex", s.texId, 0); pr.setFloatsUniform("uTexMatrix", s.matrix); pr.f("uFrom", HdrColor.from(holder.clipTransfer[clipId] ?: 3)); pr.f("uTo", if (hdr) 1f else 0f); pr.f("uFilmWhite", holder.hdrWhite); pr.draw()
            shot.ensure(w, h, hdr || deep); shot.focus(); val tr = holder.transformAt(clipId, us); val sq = sw * tr.squeeze.coerceIn(1f, 2.5f)
            var t = TransformMapping.of(tr, sq, sh.toFloat(), w.toFloat(), h.toFloat(), false); holder.stabAt(clipId, us)?.let { (st, i) -> t = TransformMapping.withStab(t, st, i, sq, sh.toFloat()) }
            val p = place ?: make(ClipTransformProgram.VERTEX, ClipTransformProgram.FRAGMENT).also { place = it }; p.use(); p.setSamplerTexIdUniform("uTex", src.tex, 0); val n = t.h; val q = t.pic
            p.f("uSrc", sq, sh.toFloat()); p.f("uDst", w.toFloat(), h.toFloat()); p.f("uH0", n[0].toFloat(), n[1].toFloat(), n[2].toFloat()); p.f("uH1", n[3].toFloat(), n[4].toFloat(), n[5].toFloat()); p.f("uH2", n[6].toFloat(), n[7].toFloat(), n[8].toFloat())
            p.f("uP", q[0].toFloat(), q[1].toFloat(), q[3].toFloat(), q[4].toFloat()); p.f("uPT", q[2].toFloat(), q[5].toFloat()); p.f("uCrop", t.crop[0], t.crop[1], t.crop[2], t.crop[3]); p.f("uPicFoot", t.picFoot); p.f("uAlpha", 0f); p.f("uFast", if (holder.realtime) 1f else 0f); p.draw()
            true
        } }.onFailure { com.cineforge.app.CrashLog.log("memories", "still: $it") }.getOrDefault(false)
        OverlaySources.close(id); src.release()
        if (ok) { key = k; srcUs = at; map = m }
        return ok
    }

    fun release() { src.release(); shot.release(); listOf(prep, place, copy).forEach { p -> runCatching { p?.delete() } }; prep = null; place = null; copy = null; key = "" }
}
