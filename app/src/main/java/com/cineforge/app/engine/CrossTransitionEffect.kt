@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import com.cineforge.app.safeIn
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Two-shot (Hollywood) transitions. Runs after the clip's grade. Inside a transition window the
 * other shot is decoded on this GL context (the overlay decoder), placed with ITS OWN framing and
 * graded with ITS OWN grade - exactly as it looks when it plays - and the two pictures are blended
 * per pixel in linear light. Same code in the preview and the 4K/8K export.
 */
class CrossTransitionEffect(
    private val plan: CrossPlan,
    private val holder: ParamsHolder,
    private val drawBars: Boolean,
    private val deep: Boolean = false,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        CrossTransitionProgram(context, useHdr, plan, holder, drawBars, deep)
}

/** Symmetric S-curves (continuous through the cut at 0.5). */
fun crossEase(p: Float, easing: Int): Float {
    val x = p.coerceIn(0f, 1f)
    return when (easing) {
        0 -> x
        2 -> if (x < 0.5f) 2f.pow(20f * x - 10f) / 2f else (2f - 2f.pow(-20f * x + 10f)) / 2f
        3 -> -(cos(PI.toFloat() * x) - 1f) / 2f
        else -> x * x * (3f - 2f * x)
    }
}

internal class CrossTransitionProgram(
    private val context: Context,
    private val useHdr: Boolean,
    private val plan: CrossPlan,
    private val holder: ParamsHolder,
    private val drawBars: Boolean,
    deep: Boolean = false,
) : BaseGlShaderProgram(/* useHighPrecisionColorComponents= */ useHdr || deep, /* texturePoolCapacity= */ 1) {

    private val prepOes: GlProgram
    private val prep2d: GlProgram
    private val place: GlProgram
    private val blend: GlProgram
    private val srcT = Tex()
    private val placed = Tex()
    private val graded = Tex()
    private var grade: CineGradeShaderProgram? = null
    private var gradeFor: String? = null
    private var w = 1
    private var h = 1
    private var warmedOther = false
    private var warmedSelf = false
    private var otherBroken = false
    private var told = false

    init {
        try {
            prepOes = Programs.get("cross", VERTEX, "#extension GL_OES_EGL_image_external : require\n" + PREP.replace("uniform sampler2D uTex;", "uniform samplerExternalOES uTex;")) // written out, not #ifdef'd: see Overlays prepSource
            prep2d = Programs.get("cross", VERTEX, PREP)
            place = Programs.get("cross", ClipTransformProgram.VERTEX, ClipTransformProgram.FRAGMENT)
            blend = Programs.get("cross", VERTEX, BLEND)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        for (pr in listOf(prepOes, prep2d, place, blend)) {
            pr.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        w = max(1, inputWidth)
        h = max(1, inputHeight)
        return Size(w, h)
    }

    private fun GlProgram.f(name: String, vararg v: Float) {
        try {
            if (v.size == 1) setFloatUniform(name, v[0]) else setFloatsUniform(name, v)
        } catch (e: Exception) {
            // optimised away
        }
    }

    private fun draw(pr: GlProgram) {
        pr.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** Opens (and seeks) a decoder ahead of time so the transition itself never waits for it. */
    private fun warm(id: String, uri: String, isImage: Boolean, fps: Float, srcUs: Long) {
        runCatching { OverlaySources.getMedia(context, "x|$id", uri, isImage, fps)?.prepare(max(0L, srcUs)) }
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val saved = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
            val t = presentationTimeUs
            val local = t - plan.clipStartUs
            val len = plan.clipLengthUs
            val inc = plan.incoming
            val out = plan.outgoing
            var s: CrossSide? = null
            var p = 0f
            if (inc != null && local < inc.halfUs) {
                s = inc
                val r = (local.toFloat() / inc.halfUs).coerceIn(0f, 1f)
                p = if (inc.edge) r else 0.5f + 0.5f * r
            } else if (out != null && local > len - out.halfUs) {
                s = out
                val r = (1f - (len - local).toFloat() / out.halfUs).coerceIn(0f, 1f)
                p = if (out.edge) r else 0.5f * r
            }
            // Warm the decoders: the incoming shot ~1.2 s before the window, and this clip's own
            // source at its out-point (the next clip shows it after the cut) as the window starts.
            if (out?.other != null && !warmedOther && local > len - out.halfUs - 1_200_000L) {
                warmedOther = true
                val o = out.other
                warm(o.clipId, o.uri, o.isImage, o.fps, o.srcAtCutUs - (out.halfUs * o.speed).toLong())
            }
            if (out?.other != null && !warmedSelf && local > len - out.halfUs) {
                warmedSelf = true
                warm(plan.clipId, plan.selfUri, plan.selfIsImage, plan.selfFps, plan.selfSrcEndUs - 100_000L)
            }

            var otherTex = -1
            if (s != null && s.other != null) {
                val o = s.other
                val srcUs = if (s.side > 0) (o.srcAtCutUs + (local * o.speed).toLong()).safeIn(0L, max(0L, o.sourceDurationUs - 1_000L))
                else max(0L, o.srcAtCutUs - ((len - local) * o.speed).toLong())
                otherTex = if (otherBroken) -1 else try { renderOther(o, srcUs, t) } catch (e: Exception) {
                    // The other shot can't be decoded here: blend with this shot instead of failing playback.
                    otherBroken = true
                    com.cineforge.app.CrashLog.log("cross", e)
                    -1
                }
                if (otherTex < 0 && !told) { told = true; com.cineforge.app.CrashLog.log("cross", "the other shot (${o.clipId}) gave no picture at ${srcUs / 1000} ms") }
                if (otherTex < 0) otherTex = inputTexId // no frame: hold this shot rather than flash black
            }

            var pass: FloatArray? = null
            if (s != null && s.shader == TransitionType.PASSING.shader) {
                val from = if (s.side < 0) inputTexId else if (otherTex >= 0) otherTex else inputTexId
                pass = runCatching { passing(from, t, p, s.variant) }.onFailure { com.cineforge.app.CrashLog.error("passing", it) }.getOrNull()
            }

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0])
            GLES20.glViewport(0, 0, w, h)
            blend.use()
            blend.setSamplerTexIdUniform("uPpl", if (pass != null && pplTex != 0) pplTex else inputTexId, 2)
            blend.f("uPass", pass?.get(0) ?: p, pass?.get(1) ?: 1f, if (pass != null && pplTex != 0) pass[2] else 0f)
            if (s == null) {
                blend.setSamplerTexIdUniform("uFrom", inputTexId, 0)
                blend.setSamplerTexIdUniform("uTo", inputTexId, 1)
                blend.f("uType", 0f)
                blend.f("uFromOn", 1f)
                blend.f("uToOn", 1f)
            } else {
                // From = the earlier shot, To = the later one.
                val selfIsFrom = s.side < 0
                val other = if (otherTex >= 0) otherTex else inputTexId
                blend.setSamplerTexIdUniform("uFrom", if (selfIsFrom) inputTexId else other, 0)
                blend.setSamplerTexIdUniform("uTo", if (selfIsFrom) other else inputTexId, 1)
                val black = s.other == null
                blend.f("uFromOn", if (!selfIsFrom && black) 0f else 1f)
                blend.f("uToOn", if (selfIsFrom && black) 0f else 1f)
                val (dx, dy) = when (s.variant) {
                    1 -> 1f to 0f
                    2 -> 0f to 1f
                    3 -> 0f to -1f
                    else -> -1f to 0f
                }
                blend.f("uType", s.shader.toFloat())
                blend.f("uP", p)
                blend.f("uE", crossEase(p, s.easing))
                blend.f("uAmt", s.intensity)
                blend.f("uVariant", s.variant.toFloat())
                blend.f("uSeed", s.seed)
                blend.f("uDir", dx, dy)
            }
            blend.f("uTime", ((t / 1000L) % 600_000L) / 1000f)
            blend.f("uAspect", w.toFloat() / h.toFloat())
            blend.f("uHdr", if (useHdr) 1f else 0f)
            blend.f("uWhite", holder.hdrWhite)
            blend.f("uN", if (holder.realtime) 14f else 40f)
            draw(blend)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    /** The other shot at source time [srcUs], framed and graded as it plays. Returns its texture or -1. */
    private fun renderOther(o: CrossOther, srcUs: Long, t: Long): Int {
        val src = OverlaySources.getMedia(context, "x|${o.clipId}", o.uri, o.isImage, o.fps) ?: return -1
        if (runCatching { src.prepare(srcUs) }.onFailure { if (!told) com.cineforge.app.CrashLog.log("cross", it) }.getOrDefault(false) != true) return -1

        // 1. source → 2D texture in the working space (≤ 4096, ≤ 1920 in the live preview)
        val cap = if (holder.realtime) 1920f else 4096f
        val sc = min(1f, cap / max(src.width, src.height))
        val sw = (src.width * sc).roundToInt().coerceAtLeast(2)
        val sh = (src.height * sc).roundToInt().coerceAtLeast(2)
        srcT.ensure(sw, sh, useHdr)
        srcT.focus()
        val pr = if (src.oes) prepOes else prep2d
        pr.use()
        pr.setSamplerTexIdUniform("uTex", src.texId, 0)
        pr.setFloatsUniform("uTexMatrix", src.matrix)
        pr.f("uFrom", if (o.isImage) 0f else HdrColor.from(holder.clipTransfer[o.clipId] ?: 3)); pr.f("uTo", if (useHdr) 1f else 0f); pr.f("uFilmWhite", holder.hdrWhite)
        draw(pr)

        // 2. its own framing (fit, crop, keyframed transform, stabilization)
        placed.ensure(w, h, useHdr)
        placed.focus()
        val tr = holder.transformAt(o.clipId, t)
        val sqW = sw * tr.squeeze.coerceIn(1f, 2.5f)
        var m = TransformMapping.of(tr, sqW, sh.toFloat(), w.toFloat(), h.toFloat(), false)
        holder.stabAt(o.clipId, t)?.let { (st, i) -> m = TransformMapping.withStab(m, st, i, sqW, sh.toFloat()) }
        place.use()
        place.setSamplerTexIdUniform("uTex", srcT.tex, 0)
        val hm = m.h
        place.f("uSrc", sqW, sh.toFloat())
        place.f("uDst", w.toFloat(), h.toFloat())
        place.f("uH0", hm[0].toFloat(), hm[1].toFloat(), hm[2].toFloat())
        place.f("uH1", hm[3].toFloat(), hm[4].toFloat(), hm[5].toFloat())
        place.f("uH2", hm[6].toFloat(), hm[7].toFloat(), hm[8].toFloat())
        val q = m.pic
        place.f("uP", q[0].toFloat(), q[1].toFloat(), q[3].toFloat(), q[4].toFloat())
        place.f("uPT", q[2].toFloat(), q[5].toFloat())
        place.f("uCrop", m.crop[0], m.crop[1], m.crop[2], m.crop[3])
        place.f("uPicFoot", m.picFoot)
        place.f("uAlpha", 0f)
        place.f("uFast", if (holder.realtime) 1f else 0f)
        draw(place)

        // Memories around its person.
        var shot = placed.tex
        if (holder.anim[o.clipId]?.memories != null) {
            if (memoriesFor != o.clipId) { memories?.release(); memories = MemoriesPainter(context, useHdr, holder, o.clipId, !holder.realtime); memoriesFor = o.clipId }
            remembered.ensure(w, h, useHdr); remembered.focus()
            if (memories?.draw(placed.tex, t, w, h, srcUs) == true) shot = remembered.tex
        }

        // 3. its own grade
        if (gradeFor != o.clipId) {
            grade?.let { runCatching { it.release() } }
            grade = CineGradeShaderProgram(useHdr, holder, o.clipId, drawBars = drawBars)
            gradeFor = o.clipId
        }
        val g = grade ?: return shot
        g.configure(w, h)
        graded.ensure(w, h, useHdr)
        graded.focus()
        g.drawFrame(shot, t)
        return graded.tex
    }

    private var memories: MemoriesPainter? = null
    private var memoriesFor = ""
    private val remembered = Tex()

    // ---- Passing Person: who crosses the first shot, and where they are
    private var ppl: LiveMasks? = null
    private var pplTex = 0
    private var pplSeen = -1
    private var way = 0f
    private var seen: FloatArray? = null
    private val small = Tex()
    private val who = listOf(Mask(id = "passing", type = MaskType.PEOPLE.id))
    private var thumbs: GlProgram? = null

    private fun grab(tex: Int, longSide: Int): android.graphics.Bitmap {
        val k = min(1f, longSide.toFloat() / max(w, h)); val gw = (w * k).roundToInt().coerceAtLeast(16); val gh = (h * k).roundToInt().coerceAtLeast(16)
        val pr = thumbs ?: GlProgram(VERTEX, THUMB).also { it.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE); thumbs = it }
        small.ensure(gw, gh, false); small.focus()
        pr.use(); pr.setSamplerTexIdUniform("uTex", tex, 0); pr.f("uHdr", if (useHdr) 1f else 0f); pr.f("uWhite", holder.hdrWhite); draw(pr)
        val buf = java.nio.ByteBuffer.allocateDirect(gw * gh * 4).order(java.nio.ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, gw, gh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        val b = ByteArray(gw * gh * 4); buf.get(b); val px = IntArray(gw * gh)
        for (y in 0 until gh) { val src = (gh - 1 - y) * gw; for (x in 0 until gw) { val o = (src + x) * 4
            px[y * gw + x] = (0xFF shl 24) or ((b[o].toInt() and 255) shl 16) or ((b[o + 1].toInt() and 255) shl 8) or (b[o + 2].toInt() and 255) } }
        return android.graphics.Bitmap.createBitmap(px, gw, gh, android.graphics.Bitmap.Config.ARGB_8888)
    }

    /** Seam position (0..1), which way it moves (±1), how much of a person there is (0..1). */
    private fun passing(from: Int, t: Long, p: Float, variant: Int): FloatArray {
        val l = ppl ?: LiveMasks(context).also { ppl = it }
        l.frame(who, t, emptyList(), { grab(from, it) }, holder.realtime) { holder.onLiveMask?.invoke() }?.getOrNull(0)?.let { m ->
            if (pplSeen != l.version || pplTex == 0) {
                pplSeen = l.version
                val n = kotlin.math.sqrt(m.size.toDouble()).toInt(); val b = ByteArray(n * n * 4); var sx = 0.0; var sum = 0.0
                for (i in m.indices) { val v = m[i].coerceIn(0f, 1f); val q = (v * 255f + 0.5f).toInt().toByte(); b[i * 4] = q; b[i * 4 + 1] = q; b[i * 4 + 2] = q; b[i * 4 + 3] = -1; if (v > 0.5f) { sum += 1.0; sx += (i % n + 0.5) / n } }
                val buf = java.nio.ByteBuffer.allocateDirect(b.size); buf.put(b); buf.rewind()
                if (pplTex == 0) { val id = IntArray(1); GLES20.glGenTextures(1, id, 0); pplTex = id[0] }
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pplTex)
                for (k in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, GLES20.GL_LINEAR)
                for (k in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, n, n, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                seen = floatArrayOf(if (sum > 0) (sx / sum).toFloat() else 0.5f, ((sum / m.size - 0.004) / 0.02).coerceIn(0.0, 1.0).toFloat())
            }
        }
        val c = seen ?: floatArrayOf(0.5f, 0f)
        if (variant == 1) way = 1f else if (variant == 2) way = -1f
        // On its own: someone near the side they come from before the middle, near the side they leave by after it.
        else if (way == 0f && c[1] > 0.5f) way = if ((c[0] - 0.5f) * (p - 0.5f) >= 0f) 1f else -1f
        val d = if (way == 0f) 1f else way
        fun ease(a: Float, b: Float, x: Float): Float { val u = ((x - a) / (b - a)).coerceIn(0f, 1f); return u * u * (3 - 2 * u) }
        val start = if (d > 0) -0.15f else 1.15f; val end = if (d > 0) 1.15f else -0.15f
        val run = start + (end - start) * ease(0f, 1f, p)
        var x = run + (c[0] - run) * c[1]
        // Whatever the person does, it begins with the whole first shot and ends with the whole next one.
        x = start + (x - start) * ease(0f, 0.22f, p); x += (end - x) * ease(0.78f, 1f, p)
        return floatArrayOf(x, d, 1f - ease(0.8f, 0.98f, p))
    }

    override fun release() {
        super.release()
        memories?.release(); memories = null; remembered.free()
        ppl?.close(); ppl = null; small.free(); runCatching { thumbs?.delete() }; thumbs = null
        runCatching { if (pplTex != 0) GlUtil.deleteTexture(pplTex) }; pplTex = 0
        try {
            for (pr in listOf(prepOes, prep2d, place, blend)) Programs.drop(pr)
        } catch (e: GlUtil.GlException) {
            // ignore
        }
        srcT.free(); placed.free(); graded.free()
        grade?.let { runCatching { it.release() } }
        grade = null
    }

    companion object {
        const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vTexCoords;
void main() {
  gl_Position = aFramePosition;
  vTexCoords = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""

        const val PREP = """
precision highp float;
uniform sampler2D uTex;
uniform mat4 uTexMatrix;
varying vec2 vTexCoords;
""" + HdrColor.GLSL + """
void main() {
  vec2 uv = (uTexMatrix * vec4(vTexCoords, 0.0, 1.0)).xy;
  gl_FragColor = vec4(intoFilm(clamp(texture2D(uTex, uv).rgb, 0.0, 1.0)), 1.0);
}
"""

        /** What the eye sees, for the AI. */
        const val THUMB = """
precision highp float;
uniform sampler2D uTex;
uniform float uHdr;
uniform float uWhite;
varying vec2 vTexCoords;
void main() {
  vec3 c = max(texture2D(uTex, vTexCoords).rgb, 0.0);
  if (uHdr > 0.5) c = pow(clamp(c / uWhite, 0.0, 1.0), vec3(1.0 / 2.2));
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""

        /** The nine Hollywood blends. E = eased progress 0 (all From) → 1 (all To), 0.5 at the cut. */
        const val BLEND = """
precision highp float;
uniform sampler2D uFrom;
uniform sampler2D uTo;
uniform float uFromOn;
uniform float uToOn;
uniform float uType;
uniform float uP;
uniform float uE;
uniform float uAmt;
uniform float uVariant;
uniform float uSeed;
uniform float uTime;
uniform float uAspect;
uniform float uHdr;
uniform float uWhite;
uniform float uN;
uniform vec2 uDir;
uniform sampler2D uPpl;     // the person crossing the first shot (top-down rows)
uniform vec3 uPass;         // where the seam is, which way it moves, how much the person still covers
varying vec2 vTexCoords;

const float PI = 3.14159265;
vec2 mirrorUv(vec2 uv) { return 1.0 - abs(1.0 - mod(uv, 2.0)); }
vec3 lin(vec3 c) { return uHdr > 0.5 ? max(c, 0.0) / uWhite : pow(max(c, 0.0), vec3(2.2)); }
vec3 enc(vec3 l) { return uHdr > 0.5 ? max(l, 0.0) * uWhite : pow(clamp(l, 0.0, 1.0), vec3(1.0 / 2.2)); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

// Layer tap: w < 0.5 = From, else To. A missing shot (opening / ending) is black.
vec3 tapX(float w, vec2 uv) {
  vec2 m = mirrorUv(uv);
  if (w < 0.5) return uFromOn > 0.5 ? lin(texture2D(uFrom, m).rgb) : vec3(0.0);
  return uToOn > 0.5 ? lin(texture2D(uTo, m).rgb) : vec3(0.0);
}

float hash12(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * 0.1031);
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}
float jitter() { return hash12(gl_FragCoord.xy + fract(uTime * 7.31) * 113.0); }

// Soft highlight shoulder: leaves everything below ~0.7 alone, rolls brighter values toward 1.
vec3 shoulder(vec3 c) {
  vec3 hi = 0.7 + 0.3 * (1.0 - exp(-(c - 0.7) / 0.3));
  return mix(c, hi, step(0.7, c));
}

vec3 ring(float w, vec2 uv, float r) {
  vec3 acc = vec3(0.0);
  for (int i = 0; i < 12; i++) {
    float a = float(i) * 0.5236 + 0.26;
    acc += tapX(w, uv + vec2(cos(a) / uAspect, sin(a)) * r);
  }
  return acc / 12.0;
}

vec3 lineBlurX(float w, vec2 p, vec2 v) {
  if (dot(v, v) < 1e-9) return tapX(w, p);
  vec3 acc = vec3(0.0);
  float ws = 0.0;
  float j = jitter();
  for (int i = 0; i < 40; i++) {
    if (float(i) >= uN) break;
    float t = (float(i) + j) / uN - 0.5;
    float g = exp(-t * t * 6.0);
    acc += tapX(w, p + v * t) * g;
    ws += g;
  }
  return acc / ws;
}

vec3 radialBlurX(float w, vec2 p, float k) {
  if (k < 1e-4) return tapX(w, p);
  vec3 acc = vec3(0.0);
  float ws = 0.0;
  float j = jitter();
  for (int i = 0; i < 40; i++) {
    if (float(i) >= uN) break;
    float t = (float(i) + j) / uN;
    float g = 1.0 - t * 0.5;
    acc += tapX(w, 0.5 + (p - 0.5) * (1.0 - k * t)) * g;
    ws += g;
  }
  return acc / ws;
}

// Lens bokeh: golden-angle disc, highlights weigh more (round, bright out-of-focus lights).
vec3 bokehX(float w, vec2 p, float R) {
  if (R < 0.0006) return tapX(w, p);
  vec3 acc = vec3(0.0);
  float ws = 0.0;
  float j = jitter() * 6.2832;
  float n = uN + 8.0;
  for (int i = 0; i < 48; i++) {
    if (float(i) >= n) break;
    float fi = float(i) + 0.5;
    float r = sqrt(fi / n) * R;
    float a = fi * 2.39996 + j;
    vec3 s = tapX(w, p + vec2(cos(a) / uAspect, sin(a)) * r);
    float g = 1.0 + 3.0 * smoothstep(0.45, 1.5, luma(s));
    acc += s * g;
    ws += g;
  }
  return acc / ws;
}

vec3 toWhite(float w, vec2 uv, float k) {
  vec3 c = tapX(w, uv);
  if (k < 0.001) return c;
  c = mix(c, ring(w, uv, 0.025 * k), 0.55 * k);
  c *= exp2(3.5 * k * uAmt);
  c = mix(c, 1.0 - exp(-c * 1.1), k);
  return mix(c, vec3(1.0), smoothstep(0.55, 1.0, k));
}

vec3 fadeDark(vec3 c, float k) {
  // Display-linear fade with the highlights lingering a touch longer (printer-light feel).
  vec3 d = pow(max(c, 0.0), vec3(1.0 / 2.2));
  vec3 f = d * (1.0 - k) + d * d * d * d * k * (1.0 - k) * 0.5;
  return pow(max(f, 0.0), vec3(2.2));
}

vec3 lightLayer(float w, vec2 uv, float g, vec3 tint) {
  vec3 c = tapX(w, uv);
  if (g < 0.001) return c;
  vec3 gl = ring(w, uv, 0.03 + 0.03 * g);
  vec3 bright = max(gl - 0.45, 0.0);
  c = c * exp2(0.8 * g) + bright * tint * 1.8 * g;
  return c;
}

void main() {
  vec2 uv = vTexCoords;
  int type = int(uType + 0.5);
  float E = uE;
  vec3 c;
  if (type == 0) {
    c = tapX(0.0, uv);
  } else if (type == 21) {                                        // Film Dissolve
    vec3 a = tapX(0.0, uv);
    vec3 b = tapX(1.0, uv);
    if (uVariant < 0.5) {
      c = mix(a, b, E);
      float g = sin(PI * E);
      g = g * g * 0.35 * uAmt;
      if (g > 0.002) {
        vec3 gl = mix(ring(0.0, uv, 0.012), ring(1.0, uv, 0.012), E);
        c += max(gl - 0.55, 0.0) * g;                             // gentle optical-printer bloom
      }
    } else {
      c = lin(mix(enc(a), enc(b), E));
    }
  } else if (type == 22) {                                        // Dip to Black / White
    float hold = 0.07 * uAmt;
    float ka = smoothstep(0.0, 0.5 - hold, E);
    float kb = 1.0 - smoothstep(0.5 + hold, 1.0, E);
    if (uVariant < 0.5) {
      c = E < 0.5 ? fadeDark(tapX(0.0, uv), ka) : fadeDark(tapX(1.0, uv), kb);
    } else {
      c = E < 0.5 ? toWhite(0.0, uv, ka) : toWhite(1.0, uv, kb);
    }
  } else if (type == 23) {                                        // Luma Dissolve
    vec3 a = tapX(0.0, uv);
    vec3 b = tapX(1.0, uv);
    float wl = uVariant < 0.5 ? 1.0 : 0.0;
    // The key is a soft (blurred) luminance, so the matte flows like light, never posterises.
    float l = luma(tapX(wl, uv)) * 0.2;
    for (int i = 0; i < 8; i++) {
      float an = float(i) * 0.7854;
      l += luma(tapX(wl, uv + vec2(cos(an) / uAspect, sin(an)) * 0.018)) * 0.1;
    }
    float key = pow(clamp(l, 0.0, 1.0), 0.4545);
    if (uVariant > 0.5) key = 1.0 - key;
    float soft = mix(0.42, 0.16, clamp(uAmt / 1.5, 0.0, 1.0));
    float th = mix(1.0 + soft, -soft, E);
    float m = smoothstep(th - soft, th + soft, key);
    c = mix(a, b, mix(m, E, 0.3));
  } else if (type == 24) {                                        // Focus Dissolve
    float R = 0.028 * uAmt;
    float fa = smoothstep(0.0, 0.55, E);
    float fb = 1.0 - smoothstep(0.45, 1.0, E);
    float m = smoothstep(0.3, 0.7, E);
    vec2 pa = 0.5 + (uv - 0.5) / (1.0 + 0.03 * fa * uAmt);        // focus breathing
    vec2 pb = 0.5 + (uv - 0.5) / (1.0 + 0.03 * fb * uAmt);
    vec3 a = m < 0.999 ? bokehX(0.0, pa, R * fa) : vec3(0.0);
    vec3 b = m > 0.001 ? bokehX(1.0, pb, R * fb) : vec3(0.0);
    c = mix(a, b, m);
  } else if (type == 25) {                                        // Light Dissolve
    float g = pow(sin(PI * E), 1.5) * uAmt;
    vec3 tint = uVariant < 0.5 ? vec3(1.0, 0.76, 0.5) : vec3(1.0, 0.95, 0.88);
    float m = smoothstep(0.35, 0.65, E);
    vec3 a = m < 0.999 ? lightLayer(0.0, uv, g, tint) : vec3(0.0);
    vec3 b = m > 0.001 ? lightLayer(1.0, uv, g, tint) : vec3(0.0);
    c = mix(a, b, m);
    // A soft source of light washing in from one corner, as if the lens caught the sun.
    vec2 q = (uv - 0.5) * vec2(uAspect, 1.0);
    vec2 src = vec2(fract(uSeed * 0.37) > 0.5 ? 0.7 : -0.7, 0.45) * vec2(uAspect * 0.6, 1.0);
    c += tint * exp(-length(q - src) * 1.8) * 0.6 * g;
    c = mix(c, shoulder(c), clamp(g * 1.5, 0.0, 1.0));
  } else if (type == 26) {                                        // Flare Wipe
    float s = uVariant < 0.5 ? 1.0 : -1.0;
    float cx = mix(-0.3, 1.3, E);
    if (s < 0.0) cx = 1.0 - cx;
    vec2 core = vec2(cx, 0.44 + 0.05 * sin(uSeed));
    float m = s > 0.0 ? smoothstep(cx + 0.22, cx - 0.22, uv.x) : smoothstep(cx - 0.22, cx + 0.22, uv.x);
    c = mix(tapX(0.0, uv), tapX(1.0, uv), m);
    float f = pow(sin(PI * clamp(uP * 1.0, 0.0, 1.0)), 0.7) * uAmt;
    vec2 d = (uv - core) * vec2(uAspect, 1.0);
    float streak = exp(-abs(d.y) * 95.0) / (1.0 + abs(d.x) * 1.3) + 0.3 * exp(-abs(d.y) * 22.0) / (1.0 + abs(d.x) * 3.0);
    float glow = exp(-length(d) * 7.0) + 0.4 * exp(-length(d) * 2.2);
    vec3 light = vec3(0.35, 0.6, 1.0) * streak * 1.8 + vec3(1.0, 0.95, 0.88) * glow * 1.4;
    for (int k = 1; k <= 3; k++) {                                // lens ghosts opposite the source
      vec2 gp = -(core - 0.5) * vec2(uAspect, 1.0) * (0.45 * float(k));
      float r = 0.03 * float(k) + 0.015;
      float gd = length((uv - 0.5) * vec2(uAspect, 1.0) - gp);
      light += vec3(0.45, 0.75, 1.0) * (smoothstep(r, r - 0.01, gd) * 0.06 + exp(-abs(gd - r) * 160.0) * 0.05);
    }
    c *= 1.0 + 0.8 * f * exp(-length(d) * 2.5);
    c += light * f;
    c = mix(c, shoulder(c), clamp(f, 0.0, 1.0));
  } else if (type == 27) {                                        // Seamless Whip
    float sa = clamp(E * 2.0, 0.0, 1.0);
    float sb = clamp((1.0 - E) * 2.0, 0.0, 1.0);
    vec2 offA = uDir * pow(sa, 3.0) * 0.55 * uAmt;
    vec2 offB = -uDir * pow(sb, 3.0) * 0.55 * uAmt;
    float m = smoothstep(0.42, 0.58, E);
    vec3 a = m < 0.999 ? lineBlurX(0.0, uv - offA, uDir * 0.6 * uAmt * sa * sa) : vec3(0.0);
    vec3 b = m > 0.001 ? lineBlurX(1.0, uv - offB, uDir * 0.6 * uAmt * sb * sb) : vec3(0.0);
    c = mix(a, b, m);
  } else if (type == 28) {                                        // Seamless Push
    float sa = clamp(E * 2.0, 0.0, 1.0);
    float sb = clamp((1.0 - E) * 2.0, 0.0, 1.0);
    float za = 1.0 + 1.4 * uAmt * pow(sa, 3.0);
    float zb = 1.0 + 1.4 * uAmt * pow(sb, 3.0);
    if (uVariant > 0.5) { za = 1.0 / (1.0 + 0.5 * uAmt * pow(sa, 3.0)); zb = 1.0 / (1.0 + 0.5 * uAmt * pow(sb, 3.0)); }
    float m = smoothstep(0.4, 0.6, E);
    vec3 a = m < 0.999 ? radialBlurX(0.0, 0.5 + (uv - 0.5) / za, 0.5 * uAmt * sa * sa) : vec3(0.0);
    vec3 b = m > 0.001 ? radialBlurX(1.0, 0.5 + (uv - 0.5) / zb, 0.5 * uAmt * sb * sb) : vec3(0.0);
    c = mix(a, b, m);
  } else if (type == 29) {                                        // Soft Wipe
    vec2 q = (uv - 0.5) * vec2(uAspect, 1.0);
    float an = 0.1;
    vec2 d = normalize(vec2(uDir.x * cos(an) - uDir.y * sin(an), uDir.x * sin(an) + uDir.y * cos(an)));
    float ext = 0.5 * (abs(d.x) * uAspect + abs(d.y));
    float fe = 0.04 + 0.12 * uAmt;
    float pos = mix(-ext - fe, ext + fe, E);
    float sd = dot(q, d);
    float m = smoothstep(pos + fe, pos - fe, sd);
    c = mix(tapX(0.0, uv), tapX(1.0, uv), m);
    c += vec3(1.0, 0.96, 0.9) * exp(-abs(sd - pos) / fe * 3.0) * 0.05 * uAmt;
  } else if (type == 30) {                                        // Passing Person
    // The seam hides behind the person; above their head it is a wide, soft edge, like something out of focus going by.
    float body = 0.0;
    for (int i = -3; i <= 3; i++) body = max(body, texture2D(uPpl, vec2(clamp(uPass.x + float(i) * 0.02, 0.0, 1.0), 1.0 - uv.y)).r);
    float fe = mix(0.05 + 0.09 * uAmt, 0.02, smoothstep(0.3, 0.8, body) * uPass.z);
    float side = (uPass.x - uv.x) * uPass.y;
    float m = smoothstep(-fe, fe, side);
    float me = smoothstep(0.35, 0.65, texture2D(uPpl, vec2(uv.x, 1.0 - uv.y)).r) * uPass.z;
    vec3 a = tapX(0.0, uv);
    vec3 b = tapX(1.0, uv) * (1.0 - 0.35 * uAmt * exp(-abs(side) / 0.05) * uPass.z);
    c = mix(mix(a, b, m), a, me);
  } else {
    c = mix(tapX(0.0, uv), tapX(1.0, uv), E);
  }
  gl_FragColor = vec4(enc(c), 1.0);
}
"""
    }
}
