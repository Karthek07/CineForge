@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.opengl.GLES20
import android.opengl.GLES30
import android.util.Half
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.cineforge.app.CrashLog
import com.cineforge.app.model.Cam3D
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Names and notes of the 3D camera moves; index = [Cam3D.move]. */
val CAM3D_NAMES = listOf("Orbit", "Push in", "Pull back", "Rise", "Float", "Vertigo", "Handheld")
val CAM3D_NOTES = listOf("The camera slides around the subject.", "The camera moves in; near things grow faster than far ones.", "Starts close and draws back.",
    "The camera rises past the near things.", "A slow circle, like a drone hovering.", "The subject keeps its size while the background rushes towards it.", "A camera held by hand, breathing.")

/**
 * A photo turned into a scene with depth: how near every part is (AI), outlines snapped to the picture, and the
 * parts hidden behind near things painted in by AI. A real camera move can then look past the edges.
 */
object Photo3D {
    private const val LONG = 1280
    const val DEPTH_MODEL = "depth_anything_s.onnx"

    fun dir(ctx: Context, uri: String) = File(File(ctx.filesDir, "photo3d"), uri.hashCode().toUInt().toString(16))
    fun ready(d: File) = File(d, "depth.gz").length() > 1000 && File(d, "behind.jpg").length() > 1000

    private fun ell(r: Int) = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, org.opencv.core.Size(2.0 * r + 1, 2.0 * r + 1))
    private fun Mat.er(r: Int): Mat { val o = Mat(); Core.copyMakeBorder(this, o, r, r, r, r, Core.BORDER_REPLICATE); val e = Mat(); Imgproc.erode(o, e, ell(r)); return e.submat(r, r + rows(), r, r + cols()).clone().also { o.release(); e.release() } }
    private fun Mat.di(r: Int): Mat { val o = Mat(); Core.copyMakeBorder(this, o, r, r, r, r, Core.BORDER_REPLICATE); val e = Mat(); Imgproc.dilate(o, e, ell(r)); return e.submat(r, r + rows(), r, r + cols()).clone().also { o.release(); e.release() } }
    private fun Mat.box(k: Int): Mat { val o = Mat(); Imgproc.blur(this, o, org.opencv.core.Size(k.toDouble(), k.toDouble())); return o }
    private fun Mat.floats(): FloatArray { val a = FloatArray((total() * channels()).toInt()); get(0, 0, a); return a }
    private fun mat(a: FloatArray, w: Int, h: Int, type: Int = CvType.CV_32F) = Mat(h, w, type).also { it.put(0, 0, a) }

    /** Nearness 0..1 of [b], from Depth Anything V2 (sharper outlines) or MiDaS. */
    private fun nearness(ctx: Context, b: Bitmap): Mat {
        val raw: FloatArray; val w: Int; val h: Int
        val da = if (Ort.has(ctx, DEPTH_MODEL)) runCatching {
            val k = 560.0 / sqrt(b.width.toDouble() * b.height)
            val iw = max(14, (b.width * k / 14).roundToInt() * 14); val ih = max(14, (b.height * k / 14).roundToInt() * 14)
            val s = Bitmap.createScaledBitmap(b, iw, ih, true)
            val x = Ort.chw(s); if (s !== b) s.recycle()
            val m = floatArrayOf(0.485f, 0.456f, 0.406f); val d = floatArrayOf(0.229f, 0.224f, 0.225f); val n = iw * ih
            for (c in 0..2) for (i in 0 until n) x[c * n + i] = (x[c * n + i] - m[c]) / d[c]
            val ses = Ort.asset(ctx, DEPTH_MODEL)
            Ort.tensor(x, 1, 3, ih.toLong(), iw.toLong()).use { t -> ses.run(mapOf(ses.inputNames.first() to t)).use { r ->
                val o = r.get(0) as ai.onnxruntime.OnnxTensor; val sh = o.info.shape; val fb = o.floatBuffer; val a = FloatArray(fb.remaining()); fb.get(a)
                Triple(a, sh[sh.size - 1].toInt(), sh[sh.size - 2].toInt())
            } }
        }.onFailure { CrashLog.error("depth-anything", it) }.getOrNull() else null
        if (da != null && da.first.size == da.second * da.third && da.first.any { it > 0f }) { raw = da.first; w = da.second; h = da.third; CrashLog.log("photo3d", "depth anything $w x $h") }
        else { raw = LiveDepth(ctx).frame({ b.copy(Bitmap.Config.ARGB_8888, false) }, false) {} ?: error("the depth model didn't answer"); w = LiveDepth.N; h = LiveDepth.N; CrashLog.log("photo3d", "midas") }
        val s = raw.copyOf().also { it.sort() }; val lo = s[(s.size * 0.01f).toInt()]; val hi = s[(s.size * 0.995f).toInt().coerceAtMost(s.size - 1)]
        return mat(FloatArray(raw.size) { ((raw[it] - lo) / max(1e-6f, hi - lo)).coerceIn(0f, 1f) }, w, h)
    }

    /** Builds the scene of the photo [uri] into [dir]. Slow (seconds); once per photo. */
    fun prepare(ctx: Context, uri: String, progress: (String) -> Unit): File {
        val d0 = dir(ctx, uri); if (ready(d0)) return d0
        check(OpenCVLoader.initLocal()); d0.mkdirs()
        progress("Looking at the photo…")
        val src = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(ctx.contentResolver, Uri.parse(uri))) { dec, info, _ ->
            val k = LONG.toFloat() / max(info.size.width, info.size.height)
            dec.setTargetSize((info.size.width * k).roundToInt().coerceAtLeast(16), (info.size.height * k).roundToInt().coerceAtLeast(16)); dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            dec.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
        }.copy(Bitmap.Config.ARGB_8888, false)
        val w = src.width; val h = src.height; val n = w * h; val sz = org.opencv.core.Size(w.toDouble(), h.toDouble())
        progress("Measuring how near everything is…")
        val small = nearness(ctx, src)
        var dm = Mat(); Imgproc.resize(small, dm, sz, 0.0, 0.0, Imgproc.INTER_LINEAR); small.release()
        progress("Finding the outlines…")
        val rgba = Mat(); Utils.bitmapToMat(src, rgba); val rgb = Mat(); Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB); rgba.release(); rgb.convertTo(rgb, CvType.CV_32FC3, 1.0 / 255)
        val img = rgb.floats(); rgb.release()
        // Soft ramps at outlines become clean steps, on the side their colour belongs to.
        for ((r, sharp) in listOf(14 to 4f, 9 to 7f)) {
            val lo = dm.er(r).box(5).floats(); val hi = dm.di(r).box(5).floats(); val d = dm.floats()
            val q = Mat(); Imgproc.resize(dm, q, org.opencv.core.Size(w / 4.0, h / 4.0), 0.0, 0.0, Imgproc.INTER_AREA)
            val wide = Mat(); Core.subtract(q.di(3 * r / 4), q.er(3 * r / 4), wide); val wb = Mat(); Imgproc.resize(wide, wb, sz); val sp3 = wb.floats(); q.release(); wide.release(); wb.release()
            val t = FloatArray(n) { ((d[it] - lo[it]) / max(1e-4f, hi[it] - lo[it])).coerceIn(0f, 1f) }
            fun side(sel: (Float) -> Boolean): FloatArray {
                val a = FloatArray(n * 4); for (i in 0 until n) { val g = if (sel(t[i])) 1.0001f else 1e-4f; a[i * 4] = img[i * 3] * g; a[i * 4 + 1] = img[i * 3 + 1] * g; a[i * 4 + 2] = img[i * 3 + 2] * g; a[i * 4 + 3] = g }
                val m = mat(a, w, h, CvType.CV_32FC4); val o = m.box(4 * r + 1); m.release(); return o.floats().also { o.release() }
            }
            val nr = side { it > 0.75f }; val fr = side { it < 0.25f }
            val bin = ByteArray(n)
            for (i in 0 until n) {
                var dn = 0f; var df = 0f; var sep = 0.02f
                for (c in 0..2) { val a = nr[i * 4 + c] / nr[i * 4 + 3]; val b = fr[i * 4 + c] / fr[i * 4 + 3]; val v = img[i * 3 + c]; dn += (v - a) * (v - a); df += (v - b) * (v - b); sep += (a - b) * (a - b) }
                if ((t[i] - 0.5f) * sharp + 1.6f * (df - dn) / sep > 0f) bin[i] = -1
            }
            val bm = Mat(h, w, CvType.CV_8U); bm.put(0, 0, bin); val md = Mat(); Imgproc.medianBlur(bm, md, 2 * (r / 2) + 1); bm.release(); md.convertTo(md, CvType.CV_32F, 1.0 / 255); Imgproc.GaussianBlur(md, md, org.opencv.core.Size(0.0, 0.0), 1.6)
            val s = md.floats(); md.release()
            for (i in 0 until n) { val sp = hi[i] - lo[i]; val k = ((sp - 0.05f) / 0.05f).coerceIn(0f, 1f) * ((sp / max(1e-3f, sp3[i]) - 0.5f) / 0.2f).coerceIn(0f, 1f); d[i] = d[i] * (1 - k) + (lo[i] + sp * ((s[i] - 0.5f) * 2.2f + 0.5f).coerceIn(0f, 1f)) * k }
            dm.release(); dm = mat(d, w, h)
        }
        val d = dm.floats()
        // Outlines: near side (jump) and the far side right next to them, whose pixels still hold a bit of the near thing.
        val lo3 = dm.er(3).floats(); val hi2 = dm.di(2).floats(); val hi5 = dm.di(5).floats(); val lo1 = dm.er(1).floats()
        val far = mat(FloatArray(n) { if (hi5[it] - d[it] > 0.14f || hi2[it] - lo1[it] > 0.14f) 1f else 0f }, w, h).box(3).floats()
        var f = mat(FloatArray(n) { if (d[it] - lo3[it] > 0.14f) lo3[it] else 2f }, w, h)
        // The further from the edge, the bigger the jump must be: only that much can ever come into view.
        val hs = ByteArray(n)
        for (k in 0..3) { f = f.er((LONG * 0.02f).toInt()); val fa = f.floats(); val need = max(0.07f, k * 0.25f); for (i in 0 until n) if (fa[i] < 1.5f && d[i] - fa[i] > need) hs[i] = -1 }
        val hole = Mat(h, w, CvType.CV_8U); hole.put(0, 0, hs)
        val hb = ByteArray(n); hole.di(7).get(0, 0, hb)
        // Depth of what is behind: carried in from around the holes.
        val behind = fill(d, hb, w, h)
        for (i in 0 until n) if (hb[i].toInt() != 0) behind[i] = minOf(behind[i], d[i]) else behind[i] = d[i]
        val soft = mat(behind, w, h); Imgproc.GaussianBlur(soft, soft, org.opencv.core.Size(0.0, 0.0), 6.0); val sb = soft.floats()
        progress("Painting what is hidden…")
        val plate = if (hb.any { it.toInt() != 0 }) AiImage.inpaint(ctx, src, BooleanArray(n) { hb[it].toInt() == 0 }) else src
        File(d0, "behind.jpg").outputStream().use { plate.compress(Bitmap.CompressFormat.JPEG, 97, it) }
        // The part of the depth in the middle of the picture stands still in a slide.
        val mid = ArrayList<Float>(); for (y in h / 4 until h * 4 / 5 step 4) for (x in w / 4 until w * 3 / 4 step 4) mid += d[y * w + x]; mid.sort(); val focus = mid[(mid.size * 0.7f).toInt()]
        val tmp = File(d0, "depth.tmp")
        DataOutputStream(GZIPOutputStream(tmp.outputStream().buffered(1 shl 16))).use { o ->
            o.writeInt(w); o.writeInt(h); o.writeFloat(focus)
            val bb = ByteBuffer.allocate(n * 8).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until n) { bb.putShort(Half.toHalf(d[i])); bb.putShort(Half.toHalf(if (hb[i].toInt() != 0) sb[i] else d[i])); bb.putShort(Half.toHalf(1f - far[i])); bb.putShort(Half.toHalf(1f)) }
            o.write(bb.array())
        }
        check(tmp.renameTo(File(d0, "depth.gz")))
        return d0
    }

    /** Fills the holes of [v] from their surroundings, coarse to fine. */
    private fun fill(v: FloatArray, hole: ByteArray, w: Int, h: Int): FloatArray {
        val a = ArrayList<Mat>(); val k = ArrayList<Mat>()
        a += mat(FloatArray(v.size) { if (hole[it].toInt() != 0) 0f else v[it] }, w, h); k += mat(FloatArray(v.size) { if (hole[it].toInt() != 0) 0f else 1f }, w, h)
        while (minOf(a.last().rows(), a.last().cols()) > 4) { val x = Mat(); val y = Mat(); Imgproc.pyrDown(a.last(), x); Imgproc.pyrDown(k.last(), y); a += x; k += y }
        var cur = FloatArray(0); var cw = 0; var ch = 0
        for (l in a.indices.reversed()) {
            val av = a[l].floats(); val kv = k[l].floats(); val lw = a[l].cols(); val lh = a[l].rows()
            val up = if (cur.isEmpty()) FloatArray(av.size) { 0.3f } else { val m = Mat(); Imgproc.resize(mat(cur, cw, ch), m, org.opencv.core.Size(lw.toDouble(), lh.toDouble())); m.floats() }
            cur = FloatArray(av.size) { val q = kv[it].coerceIn(0f, 1f); (if (kv[it] > 1e-3f) av[it] / kv[it] else up[it]) * q + up[it] * (1 - q) }; cw = lw; ch = lh
        }
        a.forEach { it.release() }; k.forEach { it.release() }
        return cur
    }

    /** What the camera does at [u] (0..1 through the clip, [sec] seconds in): sideways, up, forward, depth that keeps its size. */
    fun pose(c: Cam3D, u: Float, sec: Float): FloatArray {
        val e = (0.5 - 0.5 * cos(PI * u.coerceIn(0f, 1f))).toFloat(); val m = e * 2f - 1f; val a = c.amount
        return when (c.move) {
            1 -> floatArrayOf(0f, 0f, 0.34f * a * e, 0f)
            2 -> floatArrayOf(0f, 0f, 0.34f * a * (1f - e), 0f)
            3 -> floatArrayOf(0f, 0.045f * a * m, 0.04f * a, 0f)
            4 -> { val w = (u * 2 * PI).toFloat(); floatArrayOf(0.032f * a * cos(w), 0.022f * a * sin(w), 0.03f * a, 0f) }
            5 -> floatArrayOf(0f, 0f, 0.5f * a * e, -1f)
            6 -> { val s = sec.toDouble(); floatArrayOf((0.011 * sin(s * 1.7) + 0.006 * sin(s * 3.9 + 1) + 0.003 * sin(s * 8.3)).toFloat() * a, (0.008 * sin(s * 1.3 + 2) + 0.005 * sin(s * 3.1) + 0.003 * sin(s * 7.1 + 1)).toFloat() * a, (0.05 + 0.03 * sin(s * 0.7)).toFloat() * a, 0f) }
            else -> floatArrayOf(-0.045f * a * m, 0f, 0.05f * a * (1f - m * m), 0f)
        }
    }

    const val FS = """
precision highp float;
uniform sampler2D uTex;       // the photo
uniform sampler2D uPlate;     // what is behind the near things (top row first)
uniform sampler2D uDepth;     // r: nearness of the photo, g: nearness behind, b: near things' coverage (top row first)
uniform vec2 uDst;
uniform vec2 uMove;           // sideways / up, in picture widths
uniform float uIn;            // camera moved forward (or back)
uniform float uHold;          // depth that keeps its size
uniform float uZoom;          // overscan
uniform float uFocus;         // depth that stands still
uniform float uSteps;
uniform float uFine;           // 4 samples per pixel
varying vec2 vTexCoords;

const vec2 C = vec2(0.5);
vec3 dm(vec2 p) { return texture2D(uDepth, clamp(p, 0.0, 1.0)).rgb; }

// Where the ray through p meets depth z in the photo (y down).
vec2 at(vec2 p, float z) {
  float asp = uDst.x / uDst.y;
  return C + (p - C) * (uZoom - uIn * (z - uHold)) - vec2(uMove.x, uMove.y * asp) * (z - uFocus);
}

vec3 look(vec2 p) {
  // Behind: smooth, found by walking along the ray.
  float zb = 0.5;
  for (int i = 0; i < 8; i++) zb = mix(zb, dm(at(p, zb)).g, 0.8);
  vec2 cb = clamp(at(p, zb), 0.0005, 0.9995);
  vec3 col = texture2D(uPlate, cb).rgb;
  // The photo itself, from near to far: the first place where the ray goes into it. Where depth jumps there is
  // an edge, not a wall, so the ray goes past it and sees what is behind.
  float st = 1.0 / uSteps; float last = 1.0;
  for (int i = 1; i <= 64; i++) {
    float z = 1.0 - float(i) * st;
    if (z < -st) break;
    vec3 d = dm(at(p, z));
    if (d.r >= z && d.r - z < st * 1.5 + 0.06) {
      float a = z; float b = last;
      for (int k = 0; k < 5; k++) { float m = 0.5 * (a + b); if (dm(at(p, m)).r >= m) a = m; else b = m; }
      vec2 q = at(p, a);
      float e = smoothstep(0.25, 0.85, dm(q).b);
      if (e > 0.02) {
        vec2 c = clamp(q, 0.0005, 0.9995);
        // Under a soft edge lies what is behind, so go on only when nothing of it is needed.
        return mix(col, texture2D(uTex, vec2(c.x, 1.0 - c.y)).rgb, e);
      }
    }
    last = z;
  }
  return col;
}

void main() {
  vec2 p = vec2(vTexCoords.x, 1.0 - vTexCoords.y);
  vec2 o = 0.25 / uDst;
  if (uFine < 0.5) { gl_FragColor = vec4(look(p), 1.0); return; }
  vec3 c = look(p + vec2(o.x, o.y * 0.5)) + look(p + vec2(-o.x * 0.5, o.y)) + look(p - vec2(o.x, o.y * 0.5)) + look(p - vec2(-o.x * 0.5, o.y));
  gl_FragColor = vec4(c * 0.25, 1.0);
}
"""
}

class Photo3DEffect(private val holder: ParamsHolder, private val clipId: String, private val cam: Cam3D, private val fine: Boolean) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = Photo3DProgram(useHdr, holder, clipId, cam, fine)
}

private class Photo3DProgram(hdr: Boolean, private val holder: ParamsHolder, private val clipId: String, private val cam: Cam3D, private val fine: Boolean) : BaseGlShaderProgram(hdr, 1) {
    private val prog = GlProgram(PlaceFx.VERTEX, Photo3D.FS).also { it.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE) }
    private val copy = GlProgram(PlaceFx.VERTEX, "precision highp float; uniform sampler2D uTex; varying vec2 vTexCoords; void main() { gl_FragColor = texture2D(uTex, vTexCoords); }")
        .also { it.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE) }
    private var w = 1; private var h = 1; private var depth = 0; private var plate = 0; private var focus = 0.5f; private var tried = false

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val k = minOf(1f, (if (fine) 4096f else 1600f) / max(inputWidth, inputHeight)); w = (inputWidth * k).roundToInt().coerceAtLeast(2); h = (inputHeight * k).roundToInt().coerceAtLeast(2); return Size(w, h)
    }

    private fun load() {
        tried = true
        val d = File(cam.data); if (!Photo3D.ready(d)) { CrashLog.log("photo3d", "no scene for $clipId"); return }
        runCatching {
            DataInputStream(GZIPInputStream(File(d, "depth.gz").inputStream().buffered(1 shl 16))).use { i ->
                val dw = i.readInt(); val dh = i.readInt(); focus = i.readFloat(); val a = ByteArray(dw * dh * 8); i.readFully(a)
                val bb = ByteBuffer.allocateDirect(a.size).order(ByteOrder.nativeOrder()); bb.put(a); bb.rewind()
                depth = tex(); GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, dw, dh, 0, GLES20.GL_RGBA, GLES30.GL_HALF_FLOAT, bb)
            }
            val b = android.graphics.BitmapFactory.decodeFile(File(d, "behind.jpg").path); plate = tex(); android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0); b.recycle()
            GlUtil.checkGlError()
        }.onFailure { CrashLog.error("photo3d-load", it); depth = 0 }
    }

    private fun tex(): Int {
        val t = IntArray(1); GLES20.glGenTextures(1, t, 0); GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        for (p in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, p, GLES20.GL_LINEAR)
        for (p in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, p, GLES20.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            if (!tried) { val fb = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, fb, 0); load(); GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb[0]) }
            val p = if (depth == 0) copy else prog
            p.use(); p.setSamplerTexIdUniform("uTex", inputTexId, 0)
            if (depth != 0) {
                val tm = holder.anim[clipId]?.timing
                val t = if (tm != null) presentationTimeUs - tm.clipStartUs else presentationTimeUs
                val q = Photo3D.pose(cam, if (tm != null) t.toFloat() / tm.clipLengthUs.coerceAtLeast(1L) else 0f, t / 1e6f)
                p.setSamplerTexIdUniform("uPlate", plate, 1); p.setSamplerTexIdUniform("uDepth", depth, 2)
                p.setFloatsUniform("uDst", floatArrayOf(w.toFloat(), h.toFloat())); p.setFloatsUniform("uMove", floatArrayOf(q[0], q[1])); p.setFloatUniform("uIn", q[2])
                p.setFloatUniform("uHold", if (q[3] < 0f) focus else 0f); p.setFloatUniform("uZoom", 1f - 0.055f * cam.amount - (if (cam.move == 5) 0.5f * cam.amount * focus else 0f)); p.setFloatUniform("uFocus", focus)
                p.setFloatUniform("uSteps", if (fine) 48f else 26f); p.setFloatUniform("uFine", if (fine) 1f else 0f)
            }
            p.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4); GlUtil.checkGlError()
        } catch (e: Exception) { throw VideoFrameProcessingException(e, presentationTimeUs) }
    }

    override fun release() { super.release(); runCatching { prog.delete() }; runCatching { copy.delete() }; for (t in intArrayOf(depth, plate)) if (t != 0) runCatching { GlUtil.deleteTexture(t) } }
}
