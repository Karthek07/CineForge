@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import android.util.Half
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The whole CineForge grade as one GPU pass: runs at the clip's full resolution, in 16-bit float
 * when the video is HDR, used both for the live preview and for the final export.
 */
class CineGradeEffect(
    private val holder: ParamsHolder,
    private val clipId: String? = null,
    /** false when the overlay compositor draws the bars (above the overlays). */
    private val drawBars: Boolean = true,
    /** Output pixels, to choose 16-bit float output up to 4K (see ClipTransformEffect). */
    private val outPixels: Long = 0L,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        CineGradeShaderProgram(useHdr, holder, clipId, drawBars, highPrecision = useHdr)
}

/** Also used directly by the overlay compositor to grade an overlay into its own framebuffer. */
internal class CineGradeShaderProgram(
    private val useHdr: Boolean,
    private val holder: ParamsHolder,
    private val clipId: String?,
    private val drawBars: Boolean = true,
    highPrecision: Boolean = useHdr,
) : BaseGlShaderProgram(/* useHighPrecisionColorComponents= */ highPrecision, /* texturePoolCapacity= */ 1) {

    private val program: GlProgram
    private val downProgram: GlProgram
    private val blurProgram: GlProgram
    private var width = 1
    private var height = 1
    private var lutTex = 0
    private var lutKey: String? = null
    private var lutSize = 2
    private var inLutTex = 0
    private var inLutKey: String? = null
    private var inLutSize = 2
    private var curveTex = 0
    private var curveFor: CurveSet? = null

    // Lens-blur pyramid: level i is (width >> i) x (height >> i), RGBA16F, linear light.
    private val pyrTex = IntArray(MAX_LEVEL + 1)
    private val pyrFbo = IntArray(MAX_LEVEL + 1)
    private val pyrW = IntArray(MAX_LEVEL + 1)
    private val pyrH = IntArray(MAX_LEVEL + 1)
    private var tmpTex = 0
    private var tmpFbo = 0
    private var tmpW = 0
    private var tmpH = 0

    init {
        try {
            program = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            downProgram = GlProgram(VERTEX_SHADER, DOWN_SHADER)
            blurProgram = GlProgram(VERTEX_SHADER, BLUR_SHADER)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        for (pr in listOf(program, downProgram, blurProgram)) {
            pr.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        if (inputWidth != width || inputHeight != height) releasePyramid()
        width = inputWidth
        height = inputHeight
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val p = holder.paramsAt(clipId, presentationTimeUs)
            val hasLut = ensureLut(p.lutId)
            val hasIn = ensureInLut(p.inputLut)
            ensureCurves(p.curves)
            val masks = p.masks.filter { it.active }.take(MAX_MASKS)
            val maxBlur = masks.maxOfOrNull { (-it.sharpness).coerceAtLeast(0f) } ?: 0f
            val blurTex = if (maxBlur > 0.002f) renderBlur(inputTexId, maxBlur) else 0

            program.use()
            program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            program.setSamplerTexIdUniform("uLut", lutTex, 1)
            program.setSamplerTexIdUniform("uCurve", curveTex, 2)
            program.setSamplerTexIdUniform("uBlur", if (blurTex != 0) blurTex else curveTex, 3)
            program.setSamplerTexIdUniform("uInLut", if (hasIn) inLutTex else lutTex, 4)
            f("uInOn", if (hasIn) 1f else 0f)
            f("uInLutSize", inLutSize.toFloat())
            // How to get the camera's code values back from what the decoder handed over.
            val tr = clipId?.let { holder.clipTransfer[it] } ?: 3
            f("uInMode", if (!useHdr) 0f else when (tr) { 7 -> 1f; 6 -> 2f; else -> 3f })
            f("uCurveOn", if (p.curves.isIdentity) 0f else 1f)
            f("uBlurOn", if (blurTex != 0) 1f else 0f)
            f("uAspect", width.toFloat() / height)
            f("uMaskN", masks.size.toFloat())
            f("uOverlay", masks.indexOfFirst { it.id == holder.overlayMaskId }.toFloat())
            val sharp = FloatArray(4)
            val blur = FloatArray(4)
            for (i in 0 until MAX_MASKS) {
                val m = masks.getOrNull(i)
                if (m == null) {
                    vec("uMC$i", 0f, 0f, 0f, 1f)
                    continue
                }
                // Shader works in GL texture space (y up): flip the centre's y.
                vec("uMA$i", m.cx, 1f - m.cy, m.rx, m.ry)
                vec("uMB$i", Math.toRadians(m.rotation.toDouble()).toFloat(), m.feather, m.roundness, if (m.invert) 1f else 0f)
                vec("uMC$i", m.type.toFloat(), m.opacity, m.lumaLo, m.lumaHi)
                vec("uMD$i", m.exposure, m.contrast, m.temperature, m.tint)
                vec("uME$i", m.saturation, m.highlights, m.shadows, 0f)
                sharp[i] = m.sharpness.coerceAtLeast(0f)
                blur[i] = if (maxBlur > 0.002f) (-m.sharpness).coerceAtLeast(0f) / maxBlur else 0f
            }
            vec("uMSharp", sharp[0], sharp[1], sharp[2], sharp[3])
            vec("uMBlur", blur[0], blur[1], blur[2], blur[3])

            f("uBypass", if (holder.bypass) 1f else 0f)
            f("uHdr", if (useHdr) 1f else 0f)
            f("uHdrWhite", holder.hdrWhite)
            f("uExposure", p.exposure)
            f("uContrast", p.contrast)
            f("uHighlights", p.highlights)
            f("uShadows", p.shadows)
            f("uWhites", p.whites)
            f("uBlacks", p.blacks)
            f("uTemp", p.temperature)
            f("uTint", p.tint)
            f("uSat", p.saturation)
            f("uVibrance", p.vibrance)
            f("uShHue", p.shadowHue); f("uShAmt", p.shadowAmt)
            f("uMidHue", p.midHue); f("uMidAmt", p.midAmt)
            f("uHiHue", p.highHue); f("uHiAmt", p.highAmt)
            f("uLook", p.look.toFloat())
            f("uLookAmt", if (p.look == 0) 0f else p.lookAmount)
            f("uLutAmt", if (!hasLut) 0f else p.lutAmount)
            f("uLutSize", lutSize.toFloat())
            f("uGrain", p.grain)
            f("uGrainSize", p.grainSize)
            f("uHalation", p.halation)
            f("uBloom", p.bloom)
            f("uMist", p.mist)
            f("uFade", p.fade)
            f("uVignette", p.vignette)
            f("uSharpen", p.sharpen)
            f("uClarity", p.clarity)
            f("uCA", p.chromatic)
            f("uBars", if (drawBars) p.bars else 0f)
            f("uSeed", ((presentationTimeUs / 1000L) % 9973L).toFloat() * 0.0137f % 97f)
            f("uTexelX", 1f / width)
            f("uTexelY", 1f / height)
            val hslOn = p.hslHue.any { it != 0f } || p.hslSat.any { it != 0f } || p.hslLum.any { it != 0f }
            f("uHslOn", if (hslOn) 1f else 0f)
            v4("uHslH0", p.hslHue, 0); v4("uHslH1", p.hslHue, 4)
            v4("uHslS0", p.hslSat, 0); v4("uHslS1", p.hslSat, 4)
            v4("uHslL0", p.hslLum, 0); v4("uHslL1", p.hslLum, 4)

            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    private fun vec(name: String, a: Float, b: Float, c: Float, d: Float, pr: GlProgram = program) {
        try {
            pr.setFloatsUniform(name, floatArrayOf(a, b, c, d))
        } catch (e: NullPointerException) {
            // uniform not present
        }
    }

    /** Sets a float uniform, ignoring it if the GPU driver optimised it away. */
    private fun v4(name: String, list: List<Float>, offset: Int) {
        try {
            program.setFloatsUniform(
                name, floatArrayOf(list[offset], list[offset + 1], list[offset + 2], list[offset + 3]),
            )
        } catch (e: NullPointerException) {
            // uniform not present
        }
    }

    private fun f(name: String, value: Float, pr: GlProgram = program) {
        try {
            pr.setFloatUniform(name, value)
        } catch (e: NullPointerException) {
            // uniform not present
        }
    }

    /** Bakes Master/R/G/B curves into a 1024x1 RGBA16F lookup texture (10-bit+ precision). */
    private fun ensureCurves(curves: CurveSet) {
        if (curveTex != 0 && curves == curveFor) return
        if (curveTex == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            curveTex = ids[0]
        }
        val n = CURVE_LUT_SIZE
        val lut = curves.bake(n)
        val buffer = ByteBuffer.allocateDirect(n * 4 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        val one = Half.toHalf(1f)
        for (i in 0 until n) {
            buffer.put(Half.toHalf(lut[i * 3])); buffer.put(Half.toHalf(lut[i * 3 + 1]))
            buffer.put(Half.toHalf(lut[i * 3 + 2])); buffer.put(one)
        }
        buffer.position(0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, curveTex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 2)
        GLES30.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, n, 1, 0,
            GLES20.GL_RGBA, GLES30.GL_HALF_FLOAT, buffer,
        )
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        curveFor = curves
    }

    private fun ensureLevel(i: Int) {
        val w = (width shr i).coerceAtLeast(1)
        val h = (height shr i).coerceAtLeast(1)
        if (pyrTex[i] != 0 && pyrW[i] == w && pyrH[i] == h) return
        if (pyrTex[i] != 0) { GlUtil.deleteFbo(pyrFbo[i]); GlUtil.deleteTexture(pyrTex[i]) }
        // Float render targets only in HDR (SDR runs on a context where rendering to RGBA16F fails);
        // SDR stores the blur gamma-encoded in 8-bit instead (see uEnc / uBlurEnc).
        pyrTex[i] = GlUtil.createTexture(w, h, /* useHighPrecisionColorComponents= */ useHdr)
        pyrFbo[i] = GlUtil.createFboForTexture(pyrTex[i])
        pyrW[i] = w
        pyrH[i] = h
    }

    private fun ensureTmp(w: Int, h: Int) {
        if (tmpTex != 0 && tmpW == w && tmpH == h) return
        if (tmpTex != 0) { GlUtil.deleteFbo(tmpFbo); GlUtil.deleteTexture(tmpTex) }
        tmpTex = GlUtil.createTexture(w, h, useHdr)
        tmpFbo = GlUtil.createFboForTexture(tmpTex)
        tmpW = w
        tmpH = h
    }

    private fun quad(pr: GlProgram) {
        pr.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    /**
     * Lens blur for masks: an anti-aliased downsample pyramid in linear light, then a separable
     * Gaussian at the level where sigma is 2-4 texels. Sigma scales with the frame, so the blur looks
     * identical in the 1080p preview and the 4K/8K export, and is smooth when upsampled.
     * Returns the blurred texture (linear light) or 0.
     */
    private fun renderBlur(inputTexId: Int, amount: Float): Int {
        val saved = IntArray(1)
        val vp = IntArray(4)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)

        val sigmaFull = amount * 0.022f * height
        var k = 2
        while (k < MAX_LEVEL && sigmaFull / (1 shl k) > 4f) k++
        val sigma = (sigmaFull / (1 shl k)).coerceAtLeast(0.6f)

        // Level 2 straight from the input with an exact 4x4 box, then 2x tent steps.
        var srcTex = inputTexId
        var srcW = width
        var srcH = height
        var level = 2
        while (level <= k) {
            ensureLevel(level)
            GlUtil.focusFramebufferUsingCurrentContext(pyrFbo[level], pyrW[level], pyrH[level])
            downProgram.use()
            downProgram.setSamplerTexIdUniform("uTex", srcTex, 0)
            downProgram.setFloatsUniform("uTexel", floatArrayOf(1f / srcW, 1f / srcH))
            f("uLin", if (level == 2) 1f else 0f, downProgram)
            f("uEnc", if (level == 2 && !useHdr) 1f else 0f, downProgram)
            f("uHdr", if (useHdr) 1f else 0f, downProgram)
            f("uHdrWhite", holder.hdrWhite, downProgram)
            quad(downProgram)
            srcTex = pyrTex[level]; srcW = pyrW[level]; srcH = pyrH[level]
            level++
        }
        ensureTmp(pyrW[k], pyrH[k])
        // Horizontal: level k -> tmp
        GlUtil.focusFramebufferUsingCurrentContext(tmpFbo, tmpW, tmpH)
        blurProgram.use()
        blurProgram.setSamplerTexIdUniform("uTex", pyrTex[k], 0)
        blurProgram.setFloatsUniform("uStep", floatArrayOf(1f / pyrW[k], 0f))
        f("uSigma", sigma, blurProgram)
        quad(blurProgram)
        // Vertical: tmp -> level k
        GlUtil.focusFramebufferUsingCurrentContext(pyrFbo[k], pyrW[k], pyrH[k])
        blurProgram.setSamplerTexIdUniform("uTex", tmpTex, 0)
        blurProgram.setFloatsUniform("uStep", floatArrayOf(0f, 1f / pyrH[k]))
        quad(blurProgram)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0])
        GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
        return pyrTex[k]
    }

    private fun releasePyramid() {
        try {
            for (i in pyrTex.indices) {
                if (pyrTex[i] != 0) { GlUtil.deleteFbo(pyrFbo[i]); GlUtil.deleteTexture(pyrTex[i]) }
                pyrTex[i] = 0; pyrFbo[i] = 0; pyrW[i] = 0; pyrH[i] = 0
            }
            if (tmpTex != 0) { GlUtil.deleteFbo(tmpFbo); GlUtil.deleteTexture(tmpTex) }
            tmpTex = 0; tmpFbo = 0; tmpW = 0; tmpH = 0
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    /** Uploads the current .cube LUT as a 16-bit float 2D atlas (width = N*N, height = N). */
    /** Uploads [lut] into [tex] (an n²×n RGBA16F atlas) on texture unit [unit]. */
    private fun uploadLut(tex: Int, lut: CubeLut, unit: Int) {
        val n = lut.size
        val buffer = ByteBuffer.allocateDirect(n * n * n * 4 * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
        val one = Half.toHalf(1f)
        for (g in 0 until n) {
            for (b in 0 until n) {
                for (r in 0 until n) {
                    val i = (r + g * n + b * n * n) * 3
                    buffer.put(Half.toHalf(lut.data[i]))
                    buffer.put(Half.toHalf(lut.data[i + 1]))
                    buffer.put(Half.toHalf(lut.data[i + 2]))
                    buffer.put(one)
                }
            }
        }
        buffer.position(0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 2)
        GLES30.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, n * n, n, 0,
            GLES20.GL_RGBA, GLES30.GL_HALF_FLOAT, buffer,
        )
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    private fun newTex(): Int { val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); return ids[0] }

    /** Creative LUT: the grade's own (built-in / imported) or else the project LUT. */
    /** Live preview never waits for a LUT to bake; the export bakes it on the spot. */
    private fun lutFor(id: String?): CubeLut? = if (holder.realtime) LutLibrary.getReady(id) else LutLibrary.get(id)

    private fun ensureLut(id: String?): Boolean {
        val own = lutFor(id)
        val lut = own ?: if (id == null) holder.lut else null
        val key = if (own != null) "id:$id" else if (id == null) "project:${holder.lutVersion}" else "none"
        if (lutTex == 0) lutTex = newTex()
        if (key != lutKey) {
            uploadLut(lutTex, lut ?: CubeLut.identity(), 1)
            lutSize = (lut ?: CubeLut.identity()).size
            lutKey = key
        }
        return lut != null
    }

    private fun ensureInLut(id: String?): Boolean {
        val lut = lutFor(id) ?: return false
        if (inLutTex == 0) inLutTex = newTex()
        if (id != inLutKey) {
            uploadLut(inLutTex, lut, 4)
            inLutSize = lut.size
            inLutKey = id
        }
        return true
    }

    override fun release() {
        super.release()
        try {
            program.delete()
            downProgram.delete()
            blurProgram.delete()
            if (lutTex != 0) GlUtil.deleteTexture(lutTex)
            if (inLutTex != 0) GlUtil.deleteTexture(inLutTex)
            if (curveTex != 0) GlUtil.deleteTexture(curveTex)
            releasePyramid()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    companion object {
        private const val MAX_LEVEL = 7

        private const val DOWN_SHADER = """
precision highp float;
uniform sampler2D uTex;
uniform vec2 uTexel;
uniform float uLin;
uniform float uEnc;
uniform float uHdr;
uniform float uHdrWhite;
varying vec2 vTexCoords;
vec3 lin(vec3 c) { return uHdr > 0.5 ? max(c, 0.0) / uHdrWhite : pow(max(c, 0.0), vec3(2.2)); }
void main() {
  vec3 a = texture2D(uTex, vTexCoords + vec2(-uTexel.x, -uTexel.y)).rgb;
  vec3 b = texture2D(uTex, vTexCoords + vec2( uTexel.x, -uTexel.y)).rgb;
  vec3 c = texture2D(uTex, vTexCoords + vec2(-uTexel.x,  uTexel.y)).rgb;
  vec3 d = texture2D(uTex, vTexCoords + vec2( uTexel.x,  uTexel.y)).rgb;
  if (uLin > 0.5) { a = lin(a); b = lin(b); c = lin(c); d = lin(d); }
  vec3 o = (a + b + c + d) * 0.25;
  if (uEnc > 0.5) o = pow(max(o, 0.0), vec3(1.0 / 2.2));
  gl_FragColor = vec4(o, 1.0);
}
"""

        private const val BLUR_SHADER = """
precision highp float;
uniform sampler2D uTex;
uniform vec2 uStep;
uniform float uSigma;
varying vec2 vTexCoords;
void main() {
  vec3 acc = vec3(0.0);
  float ws = 0.0;
  float k = 1.0 / (2.0 * uSigma * uSigma);
  for (int i = -12; i <= 12; i++) {
    float x = float(i);
    float w = exp(-x * x * k);
    acc += texture2D(uTex, vTexCoords + uStep * x).rgb * w;
    ws += w;
  }
  gl_FragColor = vec4(acc / ws, 1.0);
}
"""

        private const val VERTEX_SHADER = """
attribute vec4 aFramePosition;
varying vec2 vTexCoords;
void main() {
  gl_Position = aFramePosition;
  vTexCoords = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""

        private const val FRAGMENT_SHADER = """
precision highp float;
uniform sampler2D uTexSampler;
uniform sampler2D uLut;
uniform sampler2D uInLut;
uniform float uInOn;
uniform float uInLutSize;
uniform float uInMode;
varying vec2 vTexCoords;

uniform float uBypass;
uniform float uHdr;
uniform float uHdrWhite;
uniform float uExposure;
uniform float uContrast;
uniform float uHighlights;
uniform float uShadows;
uniform float uWhites;
uniform float uBlacks;
uniform float uTemp;
uniform float uTint;
uniform float uSat;
uniform float uVibrance;
uniform float uShHue;
uniform float uShAmt;
uniform float uMidHue;
uniform float uMidAmt;
uniform float uHiHue;
uniform float uHiAmt;
uniform float uLook;
uniform float uLookAmt;
uniform float uLutAmt;
uniform float uLutSize;
uniform float uGrain;
uniform float uGrainSize;
uniform float uHalation;
uniform float uBloom;
uniform float uMist;
uniform float uFade;
uniform float uVignette;
uniform float uSharpen;
uniform float uClarity;
uniform float uCA;
uniform float uBars;
uniform float uSeed;
uniform float uTexelX;
uniform float uTexelY;
uniform float uHslOn;
uniform vec4 uHslH0;
uniform vec4 uHslH1;
uniform vec4 uHslS0;
uniform vec4 uHslS1;
uniform vec4 uHslL0;
uniform vec4 uHslL1;
uniform sampler2D uCurve;
uniform float uCurveOn;
uniform sampler2D uBlur;
uniform float uBlurOn;
uniform float uAspect;
uniform float uMaskN;
uniform float uOverlay;
uniform vec4 uMA0; uniform vec4 uMB0; uniform vec4 uMC0; uniform vec4 uMD0; uniform vec4 uME0;
uniform vec4 uMA1; uniform vec4 uMB1; uniform vec4 uMC1; uniform vec4 uMD1; uniform vec4 uME1;
uniform vec4 uMA2; uniform vec4 uMB2; uniform vec4 uMC2; uniform vec4 uMD2; uniform vec4 uME2;
uniform vec4 uMA3; uniform vec4 uMB3; uniform vec4 uMC3; uniform vec4 uMD3; uniform vec4 uME3;
uniform vec4 uMSharp;
uniform vec4 uMBlur;

const vec3 LW = vec3(0.2126, 0.7152, 0.0722);

float luma(vec3 c) { return dot(c, LW); }

float hash12(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * 0.1031);
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}

float vnoise(vec2 p) {
  vec2 i = floor(p);
  vec2 f = fract(p);
  f = f * f * (3.0 - 2.0 * f);
  float a = hash12(i);
  float b = hash12(i + vec2(1.0, 0.0));
  float c = hash12(i + vec2(0.0, 1.0));
  float d = hash12(i + vec2(1.0, 1.0));
  return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

vec3 hue2rgb(float h) {
  vec3 k = abs(fract(vec3(h) + vec3(0.0, 2.0 / 3.0, 1.0 / 3.0)) * 6.0 - 3.0) - 1.0;
  return clamp(k, 0.0, 1.0);
}

vec3 wheelTint(float h) {
  vec3 c = hue2rgb(h);
  return c - vec3(luma(c));
}

// Raw sample -> display-referred value with exposure and white balance applied in linear light.
vec3 toDisp(vec3 c, vec3 gain) {
  vec3 lin = uHdr > 0.5 ? max(c, 0.0) / uHdrWhite : pow(max(c, 0.0), vec3(2.2));
  return pow(max(lin * gain, 0.0), vec3(1.0 / 2.2));
}

// HDR: values above SDR white (bright sky, sun) would clip in looks / LUTs built for 0..1.
// Compress the brightest channel smoothly into 0..1 (hue kept), grade, then expand back,
// so the look's colour applies to HDR highlights without washing them to white.
float hdrKnee(float v) { return v <= 0.75 ? v : 0.75 + 0.25 * (1.0 - exp(-(v - 0.75) / 0.25)); }
vec3 hdrIn(vec3 c, out float back) {
  float v = max(c.r, max(c.g, c.b));
  if (uHdr < 0.5 || v <= 0.75) { back = 1.0; return c; }
  float k = hdrKnee(v);
  back = v / k;
  return c * (k / v);
}

vec3 toLin(vec3 c) {
  return uHdr > 0.5 ? max(c, 0.0) / uHdrWhite : pow(max(c, 0.0), vec3(2.2));
}

vec3 rgb2hsv(vec3 c) {
  vec4 K = vec4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
  vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
  vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r));
  float d = q.x - min(q.w, q.y);
  float e = 1.0e-6;
  return vec3(abs(q.z + (q.w - q.y) / (6.0 * d + e)), d / (q.x + e), q.x);
}

vec3 hsv2rgb(vec3 c) {
  vec3 p = abs(fract(c.xxx + vec3(1.0, 2.0 / 3.0, 1.0 / 3.0)) * 6.0 - 3.0);
  return c.z * mix(vec3(1.0), clamp(p - 1.0, 0.0, 1.0), c.y);
}

float bandW(float h, float c) {
  float d = abs(h - c);
  d = min(d, 1.0 - d);
  return exp(-(d * d) / 0.0049);
}

// Lightroom-style HSL mixer over 8 color ranges.
vec3 hslMix(vec3 d) {
  vec3 hsv = rgb2hsv(max(d, 0.0));
  float h = hsv.x;
  vec4 wA = vec4(bandW(h, 0.0), bandW(h, 0.0833), bandW(h, 0.1667), bandW(h, 0.3333));
  vec4 wB = vec4(bandW(h, 0.5), bandW(h, 0.6667), bandW(h, 0.75), bandW(h, 0.8333));
  float norm = 1.0 / max(dot(wA, vec4(1.0)) + dot(wB, vec4(1.0)), 1.0);
  float amt = smoothstep(0.02, 0.15, hsv.y);
  float hs = (dot(wA, uHslH0) + dot(wB, uHslH1)) * norm * amt;
  float ss = (dot(wA, uHslS0) + dot(wB, uHslS1)) * norm * amt;
  float ls = (dot(wA, uHslL0) + dot(wB, uHslL1)) * norm * amt;
  hsv.x = fract(hsv.x + hs * 0.0833);
  hsv.y = clamp(hsv.y * (1.0 + ss), 0.0, 1.0);
  hsv.z = hsv.z * (1.0 + ls * 0.5);
  return hsv2rgb(hsv);
}

// ---- curves (baked Master/R/G/B lookup, 1024 entries)
vec3 curves(vec3 d) {
  vec3 x = clamp(d, 0.0, 1.0);
  const float SC = 1023.0 / 1024.0;
  const float OF = 0.5 / 1024.0;
  vec3 y = vec3(texture2D(uCurve, vec2(x.r * SC + OF, 0.5)).r,
                texture2D(uCurve, vec2(x.g * SC + OF, 0.5)).g,
                texture2D(uCurve, vec2(x.b * SC + OF, 0.5)).b);
  return y + (d - x); // values outside 0..1 (HDR highlights) keep their excess
}

// ---- masks
vec2 rotv(vec2 p, float a) {
  float c = cos(a);
  float s = sin(a);
  return vec2(c * p.x - s * p.y, s * p.x + c * p.y);
}

float hueNear(float h, float c, float w) {
  float d = abs(h - c);
  d = min(d, 1.0 - d);
  return exp(-(d * d) / w);
}

// A = (cx, cy, rx, ry)  B = (rotation, feather, roundness, invert)  C = (type, opacity, lumaLo, lumaHi)
// Geometry is measured in frame heights, so shapes keep their size at any resolution.
float maskW(vec4 A, vec4 B, vec4 C, vec2 uv, vec3 d) {
  if (C.y <= 0.0) return 0.0;
  float aa = uTexelY * 1.5;
  vec2 q = rotv((uv - A.xy) * vec2(uAspect, 1.0), B.x);
  float f = B.y;
  float t = C.x;
  float w = 1.0;
  if (t < 0.5) { // radial (ellipse)
    vec2 r = max(A.zw, vec2(0.002));
    float e = aa / min(r.x, r.y);
    w = 1.0 - smoothstep(1.0 - f * 0.98 - e, 1.0 + e, length(q / r));
  } else if (t < 1.5) { // linear (graduated): full on the top side of the line
    float len = max(f * 0.5, aa);
    w = smoothstep(-len, len, q.y);
  } else if (t < 2.5) { // mirror: band around the line
    float len = max(f * 0.5, aa);
    w = 1.0 - smoothstep(A.w, A.w + len, abs(q.y));
  } else if (t < 3.5) { // rounded rectangle (signed distance)
    vec2 r = max(A.zw, vec2(0.002));
    float rad = clamp(B.z, 0.0, 1.0) * min(r.x, r.y);
    vec2 k = abs(q) - r + rad;
    float sd = length(max(k, 0.0)) + min(max(k.x, k.y), 0.0) - rad;
    w = 1.0 - smoothstep(-f * min(r.x, r.y) - aa, aa, sd);
  } else if (t < 4.5) { // luma range: whole frame, the qualifier below shapes it
    w = 1.0;
  } else { // sky: above the horizon line, keyed on blue sky or bright overcast
    float len = max(f * 0.5, aa);
    vec3 hsv = rgb2hsv(clamp(d, 0.0, 1.0));
    float blue = hueNear(hsv.x, 0.585, 0.010) * smoothstep(0.05, 0.22, hsv.y) * smoothstep(0.12, 0.40, hsv.z);
    float grey = smoothstep(0.50, 0.82, hsv.z) * (1.0 - smoothstep(0.12, 0.32, hsv.y));
    w = smoothstep(-len, len, q.y) * max(blue, grey);
  }
  if (C.z > 0.001 || C.w < 0.999) {
    float l = clamp(luma(d), 0.0, 1.0);
    float s = t > 3.5 && t < 4.5 ? 0.02 + f * 0.15 : 0.05;
    if (C.z > 0.001) w *= smoothstep(C.z - s, C.z + s, l);
    if (C.w < 0.999) w *= 1.0 - smoothstep(C.w - s, C.w + s, l);
  }
  if (B.w > 0.5) w = 1.0 - w;
  return clamp(w * C.y, 0.0, 1.0);
}

// D = (exposure, contrast, temperature, tint)  E = (saturation, highlights, shadows, -)
vec3 applyMask(vec3 d, float w, vec4 D, vec4 E) {
  if (w < 0.0005) return d;
  vec3 wb = vec3(1.0 + D.z * 0.2, 1.0 - D.w * 0.15, 1.0 - D.z * 0.2);
  vec3 lin = pow(max(d, 0.0), vec3(2.2)) * (wb / dot(wb, LW)) * exp2(D.x);
  vec3 m = pow(lin, vec3(1.0 / 2.2));
  float l = luma(m);
  float shM = 1.0 - smoothstep(0.0, 0.55, l);
  float hiM = smoothstep(0.45, 1.0, l);
  m *= 1.0 + E.z * 0.9 * shM * shM;
  m *= 1.0 + E.y * 0.4 * hiM;
  m = (m - 0.42) * (1.0 + D.y) + 0.42;
  m = mix(vec3(luma(m)), m, max(1.0 + E.x, 0.0));
  return mix(d, m, w);
}

vec3 sCurve(vec3 x, float k) {
  vec3 y = clamp(x, 0.0, 1.0);
  return mix(x, y * y * (3.0 - 2.0 * y), k);
}

vec3 satv(vec3 c, float s) { return mix(vec3(luma(c)), c, s); }

vec3 tone(vec3 c, vec3 sh, vec3 hi) {
  float l = clamp(luma(c), 0.0, 1.0);
  return c + sh * (1.0 - l) * (1.0 - l) + hi * l * l;
}

vec3 liftc(vec3 c, float a) { return c * (1.0 - a) + a; }

vec3 applyLook(vec3 c, float id) {
  if (id < 0.5) return c;
  if (id < 1.5) { // Teal & Orange
    c = tone(c, vec3(-0.07, 0.03, 0.10), vec3(0.09, 0.03, -0.07));
    return satv(sCurve(c, 0.25), 1.1);
  }
  if (id < 2.5) { // Blockbuster
    c = tone(c, vec3(-0.08, 0.04, 0.12), vec3(0.12, 0.03, -0.09));
    return satv(sCurve(c, 0.45), 1.15);
  }
  if (id < 3.5) { // Warm Film
    c = tone(c, vec3(0.02, 0.0, -0.03), vec3(0.06, 0.03, -0.04));
    return satv(sCurve(liftc(c, 0.03), 0.25), 0.92);
  }
  if (id < 4.5) { // Cool Film
    c = tone(c, vec3(-0.03, 0.01, 0.05), vec3(-0.01, 0.01, 0.03));
    return satv(sCurve(liftc(c, 0.025), 0.25), 0.9);
  }
  if (id < 5.5) { // Bleach Bypass
    vec3 g = vec3(luma(c));
    vec3 ov = mix(2.0 * c * g, 1.0 - 2.0 * (1.0 - c) * (1.0 - g), step(0.5, g));
    return satv(mix(c, ov, 0.7), 0.55);
  }
  if (id < 6.5) { // Noir
    return sCurve(vec3(luma(c)), 0.7);
  }
  if (id < 7.5) { // Neo Noir
    c = tone(c, vec3(-0.04, 0.05, 0.08), vec3(0.08, -0.02, 0.06));
    return satv(sCurve(c, 0.5), 0.85);
  }
  if (id < 8.5) { // Moody Forest
    c = tone(c, vec3(-0.03, 0.03, 0.02), vec3(0.03, 0.04, -0.02));
    return satv(sCurve(c, 0.35) * 0.94, 0.75);
  }
  if (id < 9.5) { // Vintage 70s
    c = tone(c, vec3(0.04, 0.02, -0.02), vec3(0.07, 0.05, -0.06));
    return satv(liftc(c, 0.07) * vec3(1.0, 0.97, 0.88), 0.85);
  }
  if (id < 10.5) { // Night Blue
    c = tone(c * vec3(0.85, 0.95, 1.12), vec3(-0.02, 0.0, 0.05), vec3(0.0));
    return satv(sCurve(c, 0.4), 0.8) * 0.92;
  }
  if (id < 11.5) { // Desert Gold
    c = tone(c * vec3(1.1, 1.0, 0.8), vec3(0.02, 0.0, -0.02), vec3(0.06, 0.03, -0.05));
    return satv(sCurve(c, 0.3), 1.05);
  }
  if (id < 12.5) { // Pastel Dream
    c = tone(liftc(c, 0.08), vec3(0.02, 0.0, 0.04), vec3(0.03, 0.02, 0.02));
    return satv(sCurve(c, -0.2), 0.8);
  }
  if (id < 13.5) { // Matte Fade
    return satv(sCurve(liftc(c, 0.09) * 0.97, -0.1), 0.88);
  }
  if (id < 14.5) { // Cyber Neon
    c = tone(c, vec3(0.10, -0.05, 0.16), vec3(-0.06, 0.05, 0.10));
    return satv(sCurve(c, 0.5), 1.4);
  }
  if (id < 15.5) { // Silver Mono
    vec3 m = vec3(luma(c)) * vec3(1.0, 1.0, 1.02);
    return liftc(sCurve(m, 0.2), 0.03);
  }
  if (id < 16.5) { // Arctic
    return satv(sCurve(c * vec3(0.94, 1.0, 1.08), 0.15), 0.7);
  }
  if (id < 17.5) { // Golden Hour
    c = tone(c, vec3(0.03, 0.01, -0.02), vec3(0.1, 0.05, -0.06));
    return satv(sCurve(c, 0.2), 1.15);
  }
  // Thriller
  c = tone(c, vec3(-0.02, 0.04, 0.0), vec3(0.04, 0.05, -0.05));
  return satv(sCurve(c, 0.55), 0.7);
}

// Camera Log input: decoder value -> camera code value -> technical LUT -> display (gamma 2.2).
vec3 hlgOetf(vec3 e) {
  e = max(e, 0.0);
  vec3 lo = sqrt(3.0 * e);
  vec3 hi = 0.17883277 * log(max(12.0 * e - 0.28466892, vec3(1e-6))) + 0.55991073;
  return mix(lo, hi, step(1.0 / 12.0, e));
}
vec3 pqInv(vec3 y) {
  vec3 p = pow(max(y, 0.0), vec3(0.1593017578125));
  return pow((0.8359375 + 18.8515625 * p) / (1.0 + 18.6875 * p), vec3(78.84375));
}
vec3 inLut(vec3 c) {
  float n = uInLutSize;
  c = clamp(c, 0.0, 1.0);
  float b = c.b * (n - 1.0);
  float b0 = floor(b);
  float b1 = min(b0 + 1.0, n - 1.0);
  float fb = b - b0;
  float x = (c.r * (n - 1.0) + 0.5) / (n * n);
  float y = (c.g * (n - 1.0) + 0.5) / n;
  return mix(texture2D(uInLut, vec2(x + b0 / n, y)).rgb, texture2D(uInLut, vec2(x + b1 / n, y)).rgb, fb);
}
vec3 fromLog(vec3 c) {
  vec3 code = c;
  if (uInMode > 2.5) code = pow(max(c, 0.0) / uHdrWhite, vec3(1.0 / 2.2));
  else if (uInMode > 1.5) code = pqInv(c);
  else if (uInMode > 0.5) code = hlgOetf(c);
  vec3 d = inLut(code);
  return uHdr > 0.5 ? pow(d, vec3(2.2)) * uHdrWhite : d;
}

// Raw sample with the camera Log conversion applied (neighbour taps for sharpen / clarity / glow).
vec3 samp(vec2 p) {
  vec3 c = texture2D(uTexSampler, p).rgb;
  if (uInOn > 0.5) c = fromLog(c);
  return c;
}

vec3 lut3d(vec3 c) {
  float n = uLutSize;
  c = clamp(c, 0.0, 1.0);
  float b = c.b * (n - 1.0);
  float b0 = floor(b);
  float b1 = min(b0 + 1.0, n - 1.0);
  float fb = b - b0;
  float x = (c.r * (n - 1.0) + 0.5) / (n * n);
  float y = (c.g * (n - 1.0) + 0.5) / n;
  vec3 s0 = texture2D(uLut, vec2(x + b0 / n, y)).rgb;
  vec3 s1 = texture2D(uLut, vec2(x + b1 / n, y)).rgb;
  return mix(s0, s1, fb);
}

void main() {
  vec2 uv = vTexCoords;
  if (uBypass > 0.5) {
    gl_FragColor = vec4(texture2D(uTexSampler, uv).rgb, 1.0);
    return;
  }

  vec3 wb = vec3(1.0 + uTemp * 0.2, 1.0 - uTint * 0.15, 1.0 - uTemp * 0.2);
  vec3 gain = wb / dot(wb, LW) * exp2(uExposure);

  // Sample (with optional lens chromatic aberration)
  vec3 c;
  if (uCA > 0.001) {
    vec2 dir = (uv - 0.5) * uCA * 0.012;
    c = vec3(texture2D(uTexSampler, uv + dir).r,
             texture2D(uTexSampler, uv).g,
             texture2D(uTexSampler, uv - dir).b);
  } else {
    c = texture2D(uTexSampler, uv).rgb;
  }
  if (uInOn > 0.5) c = fromLog(c);
  vec3 lin = toLin(c);
  vec3 d = pow(max(lin * gain, 0.0), vec3(1.0 / 2.2));

  // Mask weights (shape x luma qualifier), measured on the exposed, white-balanced image
  vec4 W = vec4(0.0);
  if (uMaskN > 0.5) {
    W.x = maskW(uMA0, uMB0, uMC0, uv, d);
    if (uMaskN > 1.5) W.y = maskW(uMA1, uMB1, uMC1, uv, d);
    if (uMaskN > 2.5) W.z = maskW(uMA2, uMB2, uMC2, uv, d);
    if (uMaskN > 3.5) W.w = maskW(uMA3, uMB3, uMC3, uv, d);
  }

  // Masked lens blur (blended in linear light, like a real defocus)
  float bw = 0.0;
  if (uBlurOn > 0.5) {
    bw = clamp(dot(W, uMBlur), 0.0, 1.0);
    if (bw > 0.001) {
      vec3 bl = texture2D(uBlur, uv).rgb;
      if (uHdr < 0.5) bl = pow(max(bl, 0.0), vec3(2.2));  // SDR blur is stored gamma-encoded (8-bit)
      d = pow(max(mix(lin, bl, bw) * gain, 0.0), vec3(1.0 / 2.2));
    }
  }

  // Sharpening (unsharp mask), global + masked
  float sharpAmt = (uSharpen + dot(W, uMSharp)) * (1.0 - bw);
  if (sharpAmt > 0.001) {
    vec3 n4 = toDisp(samp(uv + vec2(uTexelX, 0.0)), gain)
            + toDisp(samp(uv - vec2(uTexelX, 0.0)), gain)
            + toDisp(samp(uv + vec2(0.0, uTexelY)), gain)
            + toDisp(samp(uv - vec2(0.0, uTexelY)), gain);
    d += (d - n4 * 0.25) * sharpAmt * 1.4;
  }

  // Clarity: local (mid-frequency) contrast. Local mean of luma from two rings of taps
  // (≈0.5 % and 1.1 % of the frame height), detail = luma − mean, boosted in the midtones only
  // and applied as a luma ratio so colour stays put. Brings texture back without halos.
  if (abs(uClarity) > 0.001) {
    float axc = uTexelX / uTexelY;
    float mean = 0.0;
    for (int i = 0; i < 8; i++) {
      float a = float(i) * 0.785398 + 0.2;
      vec2 o1 = vec2(cos(a) * axc, sin(a)) * 0.0048;
      vec2 o2 = vec2(cos(a + 0.3927) * axc, sin(a + 0.3927)) * 0.011;
      mean += luma(toDisp(samp(uv + o1), gain)) * 0.55 + luma(toDisp(samp(uv + o2), gain)) * 0.45;
    }
    mean *= 0.125;
    float l0 = luma(d);
    float mid = smoothstep(0.015, 0.22, l0) * (1.0 - smoothstep(0.78, 0.99, l0));
    float nl = max(l0 + (l0 - mean) * uClarity * 1.1 * mid * (1.0 - bw), 0.0);
    d *= nl / max(l0, 1e-4);
  }

  // Highlight glow sampling for bloom, halation and mist
  vec3 glow = vec3(0.0);
  vec3 avg = d;
  if (uHalation + uBloom + uMist > 0.001) {
    float ax = uTexelX / uTexelY;
    avg = vec3(0.0);
    for (int i = 0; i < 8; i++) {
      float a = float(i) * 0.785398;
      vec2 d1 = vec2(cos(a) * ax, sin(a));
      vec2 d2 = vec2(cos(a + 0.3927) * ax, sin(a + 0.3927));
      float b1; float b2;
      // HDR highlights are many times SDR white: compressed first, or everything bright blooms.
      vec3 s1 = hdrIn(toDisp(samp(uv + d1 * 0.009), gain), b1);
      vec3 s2 = hdrIn(toDisp(samp(uv + d2 * 0.024), gain), b2);
      avg += s1 + s2;
      // Light sources and bright skies/skin glow; mid-greys don't.
      float l1 = luma(s1); float l2 = luma(s2);
      glow += s1 * smoothstep(0.22, 0.9, l1) * l1 * 0.55
            + s2 * smoothstep(0.22, 0.9, l2) * l2 * 0.45;
    }
    avg /= 16.0;
    glow /= 8.0;
  }

  // Tone
  float l = luma(d);
  float shM = 1.0 - smoothstep(0.0, 0.55, l);
  float hiM = smoothstep(0.45, 1.0, l);
  d *= 1.0 + uShadows * 0.9 * shM * shM;
  d *= 1.0 + uHighlights * 0.4 * hiM;
  d *= 1.0 + uWhites * 0.25 * smoothstep(0.55, 1.0, l);
  d += uBlacks * 0.06 * (1.0 - smoothstep(0.0, 0.35, l));
  d = (d - 0.42) * (1.0 + uContrast) + 0.42;

  // Color wheels (shadows / midtones / highlights)
  l = clamp(luma(d), 0.0, 1.0);
  float sw = 1.0 - smoothstep(0.0, 0.5, l);
  float hw = smoothstep(0.5, 1.0, l);
  float mw = max(1.0 - sw - hw, 0.0);
  d += wheelTint(uShHue) * uShAmt * 0.22 * sw
     + wheelTint(uMidHue) * uMidAmt * 0.18 * mw
     + wheelTint(uHiHue) * uHiAmt * 0.18 * hw;

  // Saturation and vibrance
  l = luma(d);
  float chroma = max(d.r, max(d.g, d.b)) - min(d.r, min(d.g, d.b));
  float satF = (1.0 + uSat) * (1.0 + uVibrance * (1.0 - clamp(chroma * 2.0, 0.0, 1.0)));
  d = mix(vec3(l), d, max(satF, 0.0));

  if (uHslOn > 0.5) d = hslMix(d);
  if (uCurveOn > 0.5) { float bc; d = curves(hdrIn(max(d, 0.0), bc)) * bc; }

  // Local adjustments (secondaries), before the look so the look sits on top
  if (uMaskN > 0.5) {
    d = applyMask(d, W.x, uMD0, uME0);
    d = applyMask(d, W.y, uMD1, uME1);
    d = applyMask(d, W.z, uMD2, uME2);
    d = applyMask(d, W.w, uMD3, uME3);
  }

  // Cinematic look and custom LUT
  if (uLookAmt + uLutAmt > 0.001) {
    float back;
    vec3 e = hdrIn(max(d, 0.0), back);
    if (uLookAmt > 0.001) e = mix(e, applyLook(e, uLook), uLookAmt);
    if (uLutAmt > 0.001) e = mix(e, lut3d(e), uLutAmt);
    d = e * back;
  }

  // Bloom, film halation (red-orange edge glow) and Pro-Mist diffusion
  // Bloom: screen-blended so it lifts toward white without clipping hard.
  vec3 bl = glow * uBloom * 2.6;
  d = d + bl * (1.0 - clamp(d, 0.0, 1.0) * 0.6);
  // Halation: warm red-orange glow that bleeds most where bright meets dark (film's edge glow).
  float edge = max(luma(glow) - luma(d) * 0.25, 0.0);
  d += vec3(1.0, 0.36, 0.14) * edge * uHalation * 4.0;
  d += uMist * (glow * 0.9 + max(avg - d, 0.0) * 0.18);
  d = mix(d, d * 0.94 + 0.03, uMist * 0.5); // softer contrast, lifted blacks

  // Matte fade
  d = d * (1.0 - uFade * 0.12) + uFade * 0.07;

  // Vignette
  float vig = 1.0 - smoothstep(0.2, 0.8, length(uv - 0.5) * 1.15);
  d *= mix(1.0, vig, uVignette);

  // Organic film grain (luminance weighted, animated per frame)
  vec2 px = uv / vec2(uTexelX, uTexelY);
  if (uGrain > 0.001) {
    float gscale = max(min(1.0 / uTexelX, 1.0 / uTexelY) / 1080.0, 0.5); // same grain look at 1080p, 4K, 8K
    vec2 gp = px / (max(uGrainSize, 0.5) * gscale);
    float gn = vnoise(gp + uSeed * 17.0) + vnoise(gp * 1.93 + uSeed * 31.0 + 7.3) - 1.0;
    float gl = clamp(luma(d), 0.0, 1.0);
    d += gn * uGrain * 0.16 * (0.25 + 3.0 * gl * (1.0 - gl));
  }

  // Cinema bars
  if (uBars > 0.5) {
    float frameAspect = uTexelY / uTexelX;
    if (frameAspect < uBars) {
      float bar = (1.0 - frameAspect / uBars) * 0.5;
      if (uv.y < bar || uv.y > 1.0 - bar) d = vec3(0.0);
    } else {
      float bar = (1.0 - uBars / frameAspect) * 0.5;
      if (uv.x < bar || uv.x > 1.0 - bar) d = vec3(0.0);
    }
  }

  // Preview only: show the mask being edited as a red overlay
  if (uOverlay > -0.5) {
    float ow = uOverlay < 0.5 ? W.x : (uOverlay < 1.5 ? W.y : (uOverlay < 2.5 ? W.z : W.w));
    d = mix(d, vec3(1.0, 0.12, 0.12) * (0.35 + 0.65 * luma(clamp(d, 0.0, 1.0))), ow * 0.6);
  }

  if (uHdr > 0.5) {
    gl_FragColor = vec4(pow(max(d, 0.0), vec3(2.2)) * uHdrWhite, 1.0);
  } else {
    d += (hash12(px + uSeed * 3.1) - 0.5) / 255.0; // dither: no banding in skies
    gl_FragColor = vec4(clamp(d, 0.0, 1.0), 1.0);
  }
}
"""
    }
}
