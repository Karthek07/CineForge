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

/**
 * Preview only: the viewer's zoom (pinch on the preview), applied as the very last step so it never
 * changes the edit or the export. Sharp Catmull-Rom upscaling of the 1080p preview frame.
 */
class ViewZoomEffect(private val holder: ParamsHolder, private val outW: Int, private val outH: Int) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = ViewZoomProgram(useHdr, holder, outW, outH)
}

private class ViewZoomProgram(useHdr: Boolean, private val holder: ParamsHolder, private val outW: Int, private val outH: Int) :
    BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 1) {

    private val program: GlProgram = try {
        Programs.get("zoom", VERTEX, FRAGMENT)
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }
    private var w = 1
    private var h = 1

    init {
        program.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        w = inputWidth; h = inputHeight
        // Always the same size, also when the effects work smaller during play: the player never sees a change.
        return Size(outW, outH)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val v = holder.viewZoom
            program.use()
            program.setSamplerTexIdUniform("uTex", inputTexId, 0)
            program.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
            // view zoom z, pan (frame fractions, y down)
            program.setFloatsUniform("uView", floatArrayOf(v[0], v[1], v[2]))
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        runCatching { Programs.drop(program) }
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
        const val FRAGMENT = """
precision highp float;
uniform sampler2D uTex;
uniform vec2 uSize;
uniform vec3 uView;
varying vec2 vTexCoords;
vec4 bicubic(vec2 uv) {
  vec2 sp = uv * uSize;
  vec2 p1 = floor(sp - 0.5) + 0.5;
  vec2 f = sp - p1;
  vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
  vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
  vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
  vec2 w3 = f * f * (-0.5 + 0.5 * f);
  vec2 w12 = w1 + w2;
  vec2 t0 = (p1 - 1.0) / uSize;
  vec2 t3 = (p1 + 2.0) / uSize;
  vec2 t12 = (p1 + w2 / w12) / uSize;
  vec4 r = texture2D(uTex, vec2(t0.x, t0.y)) * (w0.x * w0.y);
  r += texture2D(uTex, vec2(t12.x, t0.y)) * (w12.x * w0.y);
  r += texture2D(uTex, vec2(t3.x, t0.y)) * (w3.x * w0.y);
  r += texture2D(uTex, vec2(t0.x, t12.y)) * (w0.x * w12.y);
  r += texture2D(uTex, vec2(t12.x, t12.y)) * (w12.x * w12.y);
  r += texture2D(uTex, vec2(t3.x, t12.y)) * (w3.x * w12.y);
  r += texture2D(uTex, vec2(t0.x, t3.y)) * (w0.x * w3.y);
  r += texture2D(uTex, vec2(t12.x, t3.y)) * (w12.x * w3.y);
  r += texture2D(uTex, vec2(t3.x, t3.y)) * (w3.x * w3.y);
  return max(r, vec4(0.0));
}
void main() {
  float z = max(uView.x, 1.0);
  if (z < 1.0001) { gl_FragColor = texture2D(uTex, vTexCoords); return; }
  // frame fractions, y down: f = 0.5 + pan + (s - 0.5) / z
  vec2 s = vec2(vTexCoords.x, 1.0 - vTexCoords.y);
  vec2 f = vec2(0.5) + uView.yz + (s - 0.5) / z;
  if (f.x < 0.0 || f.y < 0.0 || f.x > 1.0 || f.y > 1.0) { gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0); return; }
  gl_FragColor = vec4(bicubic(vec2(f.x, 1.0 - f.y)).rgb, 1.0);
}
"""
    }
}
