@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.cineforge.app.engine

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.cineforge.app.model.Project
import com.cineforge.app.model.VideoClip
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * HDR films with standard clips or photos in them. The video engine refuses standard pictures in an HDR film, so for
 * those shots a black HDR clip runs on the main track and [PictureEffect] draws the real picture onto it, lifted into
 * HDR at normal white, before any of the clip's own effects.
 */
object HdrMix {
    private const val CARRIER_MS = 599_000L

    /** Tests: a carrier the emulator can decode (standard black), used even without HDR. */
    @Volatile var testCarrier: String? = null

    /** An HDR film with something in it that isn't HDR. */
    fun mixed(p: Project): Boolean = p.clips.any { it.isHdr } && p.clips.any { !it.isHdr } && p.clips.all { it.isHdr || it.lengthMs < CARRIER_MS }

    /** The black clip that stands in for [c], or null when [c] can go into the film as it is. */
    fun carrier(p: Project, c: VideoClip): String? {
        testCarrier?.let { return it }
        if (c.isHdr) return null
        val kind = if (p.clips.first { it.isHdr }.colorTransfer == 6) "pq" else "hlg"
        val f = if (c.isImage) (p.clips.first { it.isHdr }.fps) else c.fps * c.speed.coerceIn(0.5f, 2f)
        return "asset:///hdr/black_${kind}_${if (f < 26f) 24 else if (f < 40f) 30 else 60}.mp4"
    }
    private val sound = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    /** Clips say they have sound without having been asked; a sound-only item of a silent file stops the export. */
    fun hasSound(uri: String): Boolean = sound.getOrPut(uri) {
        val ex = android.media.MediaExtractor()
        try { ex.setDataSource(CompositionFactory.appContext ?: return false, android.net.Uri.parse(uri), null); (0 until ex.trackCount).any { ex.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true } }
        catch (e: Exception) { false } finally { ex.release() }
    }

    fun carrierMs(): Long = if (testCarrier != null) 60_000L else 600_000L
}

/** An HLG clip in an HDR10 film, or the other way round: HLG counts the light of the scene, HDR10 that of the screen. */
class HdrMatch(private val toHlg: Boolean) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = object : BaseGlShaderProgram(useHdr, 1) {
        private val prog = GlProgram(PlaceFx.VERTEX, """
precision highp float;
uniform sampler2D uTex; uniform float uPow;
varying vec2 vTexCoords;
void main() { vec3 c = max(texture2D(uTex, vTexCoords).rgb, 0.0); float y = max(dot(c, vec3(0.2627, 0.6780, 0.0593)), 1e-6); gl_FragColor = vec4(c * pow(y, uPow), 1.0); }
""").also { it.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE) }
        override fun configure(inputWidth: Int, inputHeight: Int) = Size(inputWidth, inputHeight)
        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) { prog.use(); prog.setSamplerTexIdUniform("uTex", inputTexId, 0); prog.setFloatUniform("uPow", if (toHlg) 1f / 1.2f - 1f else 0.2f); prog.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4) }
        override fun release() { super.release(); runCatching { prog.delete() } }
    }
}

/** Replaces the frame by [clip]'s own picture at that moment, at the picture's size. */
class PictureEffect(private val holder: ParamsHolder, private val clip: VideoClip) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = PictureProgram(context.applicationContext, useHdr, holder, clip)
}

private class PictureProgram(private val ctx: Context, private val hdr: Boolean, private val holder: ParamsHolder, private val clip: VideoClip) : BaseGlShaderProgram(hdr, 1) {
    private fun pr(oes: Boolean) = GlProgram(PlaceFx.VERTEX, (if (oes) "#extension GL_OES_EGL_image_external : require\n" else "") + FS.replace("sampler2D uTex", if (oes) "samplerExternalOES uTex" else "sampler2D uTex"))
        .also { it.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE) }
    private var prog: GlProgram? = null; private var oes = false; private var w = 2; private var h = 2; private var shown = false; private var seen = false; private var missed = 0

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val sw = if (clip.width > 0) clip.width else 1920; val sh = if (clip.height > 0) clip.height else 1080; val k = minOf(1f, 4096f / max(sw, sh))
        w = (sw * k).roundToInt().coerceAtLeast(2); h = (sh * k).roundToInt().coerceAtLeast(2); return Size(w, h)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val fb = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, fb, 0)
            val at = holder.anim[clip.id]?.timing?.sourceUs(presentationTimeUs) ?: (clip.startMs * 1000L + presentationTimeUs)
            val s = OverlaySources.getMedia(ctx, "main-${clip.id}", clip.uri, clip.isImage, clip.fps)
            val ok = s != null && runCatching { s.prepare(at) }.onFailure { if (missed < 2) com.cineforge.app.CrashLog.log("hdr-mix", "${it.javaClass.simpleName}: ${it.message} ${it.stackTrace.take(3)}") }.getOrDefault(false)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb[0]); GLES20.glViewport(0, 0, w, h)
            // A shot that never shows anything must not end up black in the film: stop, the export then goes on as standard video.
            if (ok) seen = true else if (!seen && ++missed > 5) error("no picture from ${clip.name}")
            if (!ok) { if (!shown) com.cineforge.app.CrashLog.log("hdr-mix", "no picture for ${clip.name} at $at"); shown = true; GLES20.glClearColor(0f, 0f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT); return }
            if (prog == null || oes != s!!.oes) { prog?.delete(); oes = s!!.oes; prog = pr(oes) }
            val p = prog!!; p.use(); p.setSamplerTexIdUniform("uTex", s.texId, 0); p.setFloatsUniform("uTexMatrix", s.matrix)
            p.setFloatUniform("uFrom", if (clip.isImage) 0f else HdrColor.from(clip.colorTransfer)); p.setFloatUniform("uTo", if (hdr) 1f else 0f); p.setFloatUniform("uFilmWhite", holder.hdrWhite)
            p.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4); GlUtil.checkGlError()
        } catch (e: Exception) { throw VideoFrameProcessingException(e, presentationTimeUs) }
    }

    override fun release() { super.release(); runCatching { prog?.delete() } }

    companion object {
        const val FS = """
precision highp float;
uniform sampler2D uTex; uniform mat4 uTexMatrix;
varying vec2 vTexCoords;
""" + HdrColor.GLSL + """
void main() { gl_FragColor = vec4(intoFilm(clamp(texture2D(uTex, (uTexMatrix * vec4(vTexCoords, 0.0, 1.0)).xy).rgb, 0.0, 1.0)), 1.0); }
"""
    }
}
