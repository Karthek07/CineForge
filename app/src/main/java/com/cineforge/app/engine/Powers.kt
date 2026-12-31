@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import com.cineforge.app.safeIn
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.opengl.GLES20
import android.opengl.GLUtils
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.cineforge.app.model.ClipPowers
import com.cineforge.app.model.PlaneTrack
import com.cineforge.app.model.PowerEvent
import com.cineforge.app.model.VideoClip
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import org.opencv.video.Video
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Loaded data for a clip's powers (what the GPU effect needs on every frame). */
class PowerRuntime(val p: ClipPowers, val box: BoxTrack?, val cam: PlaneTrack?) {
    val needsPlate: Boolean get() = p.events.any { PowerEvent.needsPlate(it.kind) }
}

/**
 * Superpowers: the target (people, or one tapped person / object) is found again in every frame by AI,
 * and a clean plate of the scene without it is built from the clip itself: frames are aligned to the
 * first one (camera track), the target is masked out of each, and the per-pixel median of what's left
 * is the background. Holes nobody ever saw are filled by AI (MI-GAN).
 */
object Powers {
    class Cancelled : Exception()

    val COLORS = arrayOf(
        floatArrayOf(0.55f, 0.8f, 1f), floatArrayOf(1f, 0.72f, 0.25f), floatArrayOf(1f, 0.22f, 0.12f),
        floatArrayOf(0.35f, 1f, 0.45f), floatArrayOf(0.75f, 0.4f, 1f),
    )
    val COLOR_NAMES = listOf("Blue", "Gold", "Red", "Green", "Violet")

    private val selfieStream by lazy {
        Segmentation.getClient(SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.STREAM_MODE).enableRawSizeMask().build())
    }
    private val selfieImage by lazy {
        Segmentation.getClient(SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).enableRawSizeMask().build())
    }

    // ------------------------------------------------------------------ files
    fun saveCam(t: PlaneTrack, f: File) {
        f.parentFile?.mkdirs()
        DataOutputStream(f.outputStream().buffered()).use { o ->
            o.writeInt(0x43414D31); o.writeInt(t.times.size)
            for (i in t.times.indices) { o.writeLong(t.times[i]); for (k in 0 until 9) o.writeFloat(t.h[i * 9 + k]) }
        }
    }

    fun loadCam(f: File): PlaneTrack? = runCatching {
        DataInputStream(f.inputStream().buffered()).use { i ->
            if (i.readInt() != 0x43414D31) return null
            val n = i.readInt()
            val t = ArrayList<Long>(n); val h = ArrayList<Float>(n * 9)
            repeat(n) { t.add(i.readLong()); repeat(9) { h.add(i.readFloat()) } }
            PlaneTrack(t, h)
        }
    }.getOrNull()

    fun runtime(p: ClipPowers?): PowerRuntime? {
        if (p == null || (p.events.isEmpty() && !p.lock)) return null
        val box = p.track?.let { BoxTrack.load(File(it)) }
        val cam = p.cam?.let { loadCam(File(it)) }
        return PowerRuntime(p, box, cam)
    }

    // ------------------------------------------------------------------ the target in a picture
    /** Box of the target at source time [us] (cx, cy, w, h, 0..1), grown a little; null = whole frame. */
    fun boxAt(box: BoxTrack?, us: Long): FloatArray? {
        box ?: return null
        val i = box.indexAt(us); if (i < 0) return null
        return floatArrayOf(box.cx[i], box.cy[i], box.w[i] * 1.35f + 0.04f, box.h[i] * 1.2f + 0.04f)
    }

    /**
     * Coverage (0..1, bmp size, top row first) of the target in [bmp]. [stream] = video preview
     * (faster people model). [target]: 0 everyone, 1 the person in [box], 2 the object in [box].
     */
    fun maskFor(ctx: Context, bmp: Bitmap, target: Int, box: FloatArray?, stream: Boolean, matting: Matting? = null): FloatArray {
        val w = bmp.width; val h = bmp.height
        val v: FloatArray = if (target == 2 && Sam.available(ctx)) {
            // Segment anything, prompted with the tracked box.
            val b = box ?: floatArrayOf(0.5f, 0.5f, 1f, 1f)
            val e = Sam.encode(ctx, bmp)
            Sam.mask(ctx, e, floatArrayOf((b[0] - b[2] / 2.4f).coerceIn(0f, 1f), (b[1] - b[3] / 2.4f).coerceIn(0f, 1f),
                (b[0] + b[2] / 2.4f).coerceIn(0f, 1f), (b[1] + b[3] / 2.4f).coerceIn(0f, 1f)), null, w, h)
        } else if (target != 2 && matting != null && Matting.available(ctx)) {
            // Video matting: real alpha with hair and motion blur, steady from frame to frame.
            matting.alpha(bmp, Matting.ratioFor(bmp))
        } else if (target == 2) {
            val s = AiMasks.subjects(ctx, bmp)
            val out = FloatArray(w * h)
            val b = box ?: floatArrayOf(0.5f, 0.5f, 1f, 1f)
            val bx0 = (b[0] - b[2] / 2) * w; val bx1 = (b[0] + b[2] / 2) * w; val by0 = (b[1] - b[3] / 2) * h; val by1 = (b[1] + b[3] / 2) * h
            for (part in s.parts) {
                // The parts mostly inside the box are the object.
                val ix = max(0f, min(bx1, (part.x + part.w).toFloat()) - max(bx0, part.x.toFloat()))
                val iy = max(0f, min(by1, (part.y + part.h).toFloat()) - max(by0, part.y.toFloat()))
                if (ix * iy < 0.35f * part.w * part.h) continue
                for (y in 0 until part.h) for (x in 0 until part.w) {
                    val gx = part.x + x; val gy = part.y + y
                    if (gx in 0 until w && gy in 0 until h) { val k = gy * w + gx; out[k] = max(out[k], part.v[y * part.w + x]) }
                }
            }
            out
        } else {
            val seg = if (stream) selfieStream else selfieImage
            val r = Tasks.await(seg.process(InputImage.fromBitmap(bmp, 0)), 20, TimeUnit.SECONDS)
            val raw = FloatArray(r.width * r.height)
            r.buffer.rewind(); r.buffer.asFloatBuffer().get(raw)
            if (r.width == w && r.height == h) raw else AiMasks.resize(AiMasks.Coverage(r.width, r.height, raw), w, h).v
        }
        // Only what's in the target's box (soft edges), so other people stay.
        if (target != 0 && box != null) {
            val ex = 0.06f
            for (y in 0 until h) for (x in 0 until w) {
                val u = x.toFloat() / w; val q = y.toFloat() / h
                val dx = abs(u - box[0]) - box[2] / 2; val dy = abs(q - box[1]) - box[3] / 2
                val d = max(dx, dy)
                if (d > 0f) v[y * w + x] *= (1f - d / ex).coerceIn(0f, 1f)
            }
        }
        return v
    }

    /** The box (cx, cy, w, h) of the person / object under the tap (u, v, source 0..1), or null. */
    fun boxUnderTap(ctx: Context, bmp: Bitmap, target: Int, u: Float, v: Float): FloatArray? {
        val w = bmp.width; val h = bmp.height
        val cov = if (target == 2 && Sam.available(ctx)) {
            Sam.mask(ctx, Sam.encode(ctx, bmp), null, floatArrayOf(u, v), w, h)
        } else if (target == 2) {
            val s = AiMasks.subjects(ctx, bmp)
            AiMasks.objectAt(s, (u * w).toInt(), (v * h).toInt())?.let { AiMasks.resize(it, w, h).v } ?: return null
        } else maskFor(ctx, bmp, 0, null, false, if (Matting.available(ctx)) Matting(ctx) else null)
        // Connected region under (or nearest to) the tap.
        check(OpenCVLoader.initLocal())
        val m = Mat(h, w, CvType.CV_8UC1)
        m.put(0, 0, ByteArray(w * h) { if (cov[it] > 0.4f) -1 else 0 })
        val lab = Mat(); val stats = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(m, lab, stats, cen, 8, CvType.CV_32S)
        var best = -1; var bestD = Double.MAX_VALUE
        val px = (u * w).toInt().safeIn(0, w - 1); val py = (v * h).toInt().safeIn(0, h - 1)
        val hit = lab.get(py, px)[0].toInt()
        if (hit > 0) best = hit else for (i in 1 until n) {
            val area = stats.get(i, Imgproc.CC_STAT_AREA)[0]; if (area < w * h * 0.002) continue
            val d = hypot(cen.get(i, 0)[0] - px, cen.get(i, 1)[0] - py)
            if (d < bestD) { bestD = d; best = i }
        }
        val r = if (best > 0) floatArrayOf(
            ((stats.get(best, 0)[0] + stats.get(best, 2)[0] / 2) / w).toFloat(), ((stats.get(best, 1)[0] + stats.get(best, 3)[0] / 2) / h).toFloat(),
            (stats.get(best, 2)[0] / w).toFloat(), (stats.get(best, 3)[0] / h).toFloat()) else null
        listOf(m, lab, stats, cen).forEach { it.release() }
        return r
    }

    // ------------------------------------------------------------------ analysis: track + clean plate
    class Plate(val plate: File, val cam: File?, val box: List<Float>)

    /**
     * Builds the clean plate for [c] (source range), the target masked out with [box] (target track).
     * Frames are read once: grey copies for the camera track, colour copies (about 24) for the plate.
     */
    fun buildPlate(ctx: Context, c: VideoClip, target: Int, box: BoxTrack?, dir: File,
                   progress: (String) -> Unit, cancelled: () -> Boolean, cinema: Boolean = false): Plate {
        check(OpenCVLoader.initLocal())
        val uri = Uri.parse(c.uri)
        val fromUs = c.startMs * 1000L; val toUs = c.endMs * 1000L
        // Cinema quality: the camera's own resolution (up to 4K) and fewer, sharper samples.
        val srcLong = max(c.width, c.height).coerceAtLeast(1280)
        val long = if (cinema) min(srcLong, 3840) else min(srcLong, 1920)
        val want = if (cinema) 16 else 24
        val est = ((toUs - fromUs) / 1e6 * c.fps.coerceAtLeast(10f)).toInt().coerceAtLeast(1)
        val every = max(1, est / want)
        class Kept(val t: Long, val jpg: MatOfByte, val hm: DoubleArray, var clean: Mat? = null)
        val keep = ArrayList<Kept>()
        val times = ArrayList<Long>(); val hs = ArrayList<DoubleArray>()
        var prev: Mat? = null
        var acc = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        var gw = 1.0; var gh = 1.0
        var fw = 1; var fh = 1
        var n = 0
        val matting = if (target != 2 && Matting.available(ctx)) Matting(ctx) else null
        fun cleanMask(bgr: Mat, t: Long): Mat {
            // The target's mask at 640 px (255 = clean background), grown away from its edge.
            val sw = 640.0; val shh = 640.0 * bgr.rows() / bgr.cols()
            val small = Mat(); Imgproc.resize(bgr, small, org.opencv.core.Size(sw, shh), 0.0, 0.0, Imgproc.INTER_AREA)
            val rgba = Mat(); Imgproc.cvtColor(small, rgba, Imgproc.COLOR_BGR2RGBA); small.release()
            val bmp = Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888); Utils.matToBitmap(rgba, bmp); rgba.release()
            matting?.reset()
            val cov = runCatching {
                if (matting != null) matting.alpha(bmp, 0.5f, passes = 3).let { a ->
                    // Only the tapped person (box), like in the effect.
                    if (target == 1) { val bx = boxAt(box, t); if (bx != null) gate(a, bmp.width, bmp.height, bx) }; a
                } else maskFor(ctx, bmp, target, boxAt(box, t), false)
            }.getOrElse { FloatArray(bmp.width * bmp.height) }
            val mw = bmp.width; val mh = bmp.height; bmp.recycle()
            val m8 = Mat(mh, mw, CvType.CV_8UC1); m8.put(0, 0, ByteArray(mw * mh) { if (cov[it] > 0.1f) 0 else -1 })
            val er = Mat(); Imgproc.erode(m8, er, Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, org.opencv.core.Size(13.0, 13.0))); m8.release()
            return er
        }
        try {
            VideoFrames.decode(ctx, uri, fromUs, toUs, long, color = true, isCancelled = cancelled) { t, bgr ->
                fw = bgr.cols(); fh = bgr.rows()
                val g0 = Mat(); Imgproc.cvtColor(bgr, g0, Imgproc.COLOR_BGR2GRAY)
                val gray = Mat(); Imgproc.resize(g0, gray, org.opencv.core.Size(640.0, 640.0 * fh / fw), 0.0, 0.0, Imgproc.INTER_AREA); g0.release()
                gw = gray.cols().toDouble(); gh = gray.rows().toDouble()
                prev?.let { p ->
                    step(p, gray, boxAt(box, t))?.let { acc = Geometry.mul(it, acc) }
                    p.release()
                }
                prev = gray
                val nm = doubleArrayOf(acc[0], acc[1] * gh / gw, acc[2] / gw, acc[3] * gw / gh, acc[4], acc[5] / gh, acc[6] * gw, acc[7] * gh, acc[8])
                val norm = DoubleArray(9) { nm[it] / nm[8] }
                times.add(t); hs.add(norm)
                if (n % every == 0) {
                    // Kept frames are stored compressed (16 × 4K raw would not fit comfortably).
                    val jpg = MatOfByte(); org.opencv.imgcodecs.Imgcodecs.imencode(".jpg", bgr, jpg, MatOfInt(org.opencv.imgcodecs.Imgcodecs.IMWRITE_JPEG_QUALITY, 96))
                    val k = Kept(t, jpg, norm)
                    k.clean = cleanMask(bgr, t)
                    keep.add(k)
                }
                bgr.release()
                n++
                if (n % 10 == 0) progress("Following the camera and the target… ${(100f * (t - fromUs) / max(1L, toUs - fromUs)).toInt()}%")
            }
        } catch (e: VideoFrames.Cancelled) { keep.forEach { it.jpg.release(); it.clean?.release() }; throw Cancelled() } finally { prev?.release() }
        if (keep.isEmpty()) error("couldn't read the clip")
        val order = times.indices.sortedBy { times[it] }
        val track = PlaneTrack(order.map { times[it] }, order.flatMap { i -> hs[i].map { it.toFloat() } })
        val moving = hs.any { hm -> listOf(0.0 to 0.0, 1.0 to 0.0, 0.0 to 1.0, 1.0 to 1.0).any { (x, y) ->
            val q = Geometry.apply(hm, x, y); hypot(q[0] - x, q[1] - y) > 0.005 } }
        var x0 = 0.0; var y0 = 0.0; var x1 = 1.0; var y1 = 1.0
        if (moving) for (k in keep) {
            val inv = Geometry.inv(k.hm)
            for ((x, y) in listOf(0.0 to 0.0, 1.0 to 0.0, 0.0 to 1.0, 1.0 to 1.0)) {
                val q = Geometry.apply(inv, x, y)
                x0 = min(x0, q[0]); y0 = min(y0, q[1]); x1 = max(x1, q[0]); y1 = max(y1, q[1])
            }
        }
        x0 = x0.coerceAtLeast(-0.6); y0 = y0.coerceAtLeast(-0.6); x1 = x1.coerceAtMost(1.6); y1 = y1.coerceAtMost(1.6)
        var cw = ((x1 - x0) * fw).roundToInt(); var ch = ((y1 - y0) * fh).roundToInt()
        val cap = if (cinema) 6000.0 else 3000.0
        val lim = cap / max(cw, ch); if (lim < 1) { cw = (cw * lim).roundToInt(); ch = (ch * lim).roundToInt() }
        val canvasToF0 = doubleArrayOf((x1 - x0) / cw, 0.0, x0, 0.0, (y1 - y0) / ch, y0, 0.0, 0.0, 1.0)
        val out = Mat(ch, cw, CvType.CV_8UC3)
        val hole = Mat(ch, cw, CvType.CV_8UC1)
        val kN = keep.size
        // Bands of the canvas: each kept frame is decoded and warped into the band, then the per-pixel median.
        val band = if (cinema) 384 else 512
        val vals = IntArray(kN)
        var y = 0
        while (y < ch) {
            if (cancelled()) { keep.forEach { it.jpg.release(); it.clean?.release() }; out.release(); hole.release(); throw Cancelled() }
            progress("Building the clean background… ${100 * y / ch}%")
            val bh = min(band, ch - y)
            val cols = ArrayList<ByteArray>(kN); val ms = ArrayList<ByteArray>(kN)
            for (k in keep) {
                val bgr = org.opencv.imgcodecs.Imgcodecs.imdecode(k.jpg, org.opencv.imgcodecs.Imgcodecs.IMREAD_COLOR)
                val sf = doubleArrayOf(fw.toDouble(), 0.0, 0.0, 0.0, fh.toDouble(), 0.0, 0.0, 0.0, 1.0)
                val shift = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, y.toDouble(), 0.0, 0.0, 1.0)
                val mm = Geometry.mul(sf, Geometry.mul(k.hm, Geometry.mul(canvasToF0, shift)))
                val m = Mat(3, 3, CvType.CV_64F); m.put(0, 0, *mm)
                val cm = k.clean!!
                val ks = cm.cols().toDouble() / fw
                val mmM = Geometry.mul(doubleArrayOf(ks, 0.0, 0.0, 0.0, ks, 0.0, 0.0, 0.0, 1.0), mm)
                val m2 = Mat(3, 3, CvType.CV_64F); m2.put(0, 0, *mmM)
                val wb = Mat(); val wm = Mat()
                Imgproc.warpPerspective(bgr, wb, m, org.opencv.core.Size(cw.toDouble(), bh.toDouble()), Imgproc.INTER_CUBIC or Imgproc.WARP_INVERSE_MAP, Core.BORDER_CONSTANT, Scalar(0.0))
                Imgproc.warpPerspective(cm, wm, m2, org.opencv.core.Size(cw.toDouble(), bh.toDouble()), Imgproc.INTER_NEAREST or Imgproc.WARP_INVERSE_MAP, Core.BORDER_CONSTANT, Scalar(0.0))
                val a = ByteArray(bh * cw * 3); wb.get(0, 0, a); cols.add(a)
                val bb = ByteArray(bh * cw); wm.get(0, 0, bb); ms.add(bb)
                listOf(bgr, m, m2, wb, wm).forEach { it.release() }
            }
            val o = ByteArray(bh * cw * 3); val ho = ByteArray(bh * cw)
            val tmp = IntArray(kN)
            for (i in 0 until bh * cw) {
                var cnt = 0
                for (f in 0 until kN) if (ms[f][i] != 0.toByte()) vals[cnt++] = f
                if (cnt == 0) { ho[i] = -1; continue }
                for (chn in 0 until 3) {
                    for (j in 0 until cnt) tmp[j] = cols[vals[j]][i * 3 + chn].toInt() and 255
                    java.util.Arrays.sort(tmp, 0, cnt)
                    o[i * 3 + chn] = tmp[cnt / 2].toByte()
                }
            }
            out.submat(y, y + bh, 0, cw).put(0, 0, o); hole.submat(y, y + bh, 0, cw).put(0, 0, ho)
            y += bh
        }
        keep.forEach { it.jpg.release(); it.clean?.release() }
        // Holes inside the first frame (never seen clean): AI fill around them; the rest by diffusion.
        if (Core.countNonZero(hole) > 0) {
            progress("Filling what was never seen…")
            val fx0 = ((0 - x0) / (x1 - x0) * cw).toInt().safeIn(0, cw - 1); val fx1 = ((1 - x0) / (x1 - x0) * cw).toInt().safeIn(fx0 + 1, cw)
            val fy0 = ((0 - y0) / (y1 - y0) * ch).toInt().safeIn(0, ch - 1); val fy1 = ((1 - y0) / (y1 - y0) * ch).toInt().safeIn(fy0 + 1, ch)
            val inner = hole.submat(fy0, fy1, fx0, fx1)
            val r: Rect = Imgproc.boundingRect(inner)
            if (r.width > 0 && r.height > 0) runCatching {
                val pad = (max(r.width, r.height) * 0.6).toInt().coerceAtLeast(24)
                val rx0 = (fx0 + r.x - pad).coerceAtLeast(0); val ry0 = (fy0 + r.y - pad).coerceAtLeast(0)
                val rx1 = (fx0 + r.x + r.width + pad).coerceAtMost(cw); val ry1 = (fy0 + r.y + r.height + pad).coerceAtMost(ch)
                val roi = out.submat(ry0, ry1, rx0, rx1); val rh = hole.submat(ry0, ry1, rx0, rx1)
                val rgba = Mat(); Imgproc.cvtColor(roi, rgba, Imgproc.COLOR_BGR2RGBA)
                val bmp = Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888); Utils.matToBitmap(rgba, bmp)
                val hb = ByteArray(rgba.cols() * rgba.rows()); rh.get(0, 0, hb)
                val keepPx = BooleanArray(hb.size) { hb[it] == 0.toByte() }
                val filled = if (Lama.ready(ctx)) Lama.inpaint(ctx, bmp, keepPx) else AiImage.inpaint(ctx, bmp, keepPx)
                Utils.bitmapToMat(filled, rgba); bmp.recycle(); filled.recycle()
                val bgr = Mat(); Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
                bgr.copyTo(roi, rh); rh.setTo(Scalar(0.0))
                rgba.release(); bgr.release()
            }.onFailure { com.cineforge.app.CrashLog.error("powers-fill", it) }
            inner.release()
            if (Core.countNonZero(hole) > 0) {
                val sm = Mat(); val shole = Mat()
                Imgproc.resize(out, sm, org.opencv.core.Size(cw / 4.0, ch / 4.0), 0.0, 0.0, Imgproc.INTER_AREA)
                Imgproc.resize(hole, shole, org.opencv.core.Size(cw / 4.0, ch / 4.0), 0.0, 0.0, Imgproc.INTER_NEAREST)
                Imgproc.dilate(shole, shole, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, org.opencv.core.Size(3.0, 3.0)))
                val fill = Mat(); Photo.inpaint(sm, shole, fill, 4.0, Photo.INPAINT_TELEA)
                val big = Mat(); Imgproc.resize(fill, big, org.opencv.core.Size(cw.toDouble(), ch.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
                big.copyTo(out, hole)
                listOf(sm, shole, fill, big).forEach { it.release() }
            }
        }
        hole.release()
        dir.mkdirs()
        val stamp = System.currentTimeMillis()
        val pf = File(dir, "plate_$stamp.png")
        org.opencv.imgcodecs.Imgcodecs.imwrite(pf.absolutePath, out)
        out.release()
        val cf = if (moving) File(dir, "cam_$stamp.bin").also { saveCam(track, it) } else null
        return Plate(pf, cf, listOf(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat()))
    }

    /** Keeps only what's inside [box] (cx, cy, w, h) with soft edges. */
    fun gate(v: FloatArray, w: Int, h: Int, box: FloatArray) {
        val ex = 0.06f
        for (y in 0 until h) for (x in 0 until w) {
            val dx = abs(x.toFloat() / w - box[0]) - box[2] / 2; val dy = abs(y.toFloat() / h - box[1]) - box[3] / 2
            val d = max(dx, dy)
            if (d > 0f) v[y * w + x] *= (1f - d / ex).coerceIn(0f, 1f)
        }
    }

    /** The camera's movement through [c] (first frame → each frame), for effects locked to the scene. */
    fun trackCamera(ctx: Context, c: VideoClip, box: BoxTrack?, progress: (String) -> Unit, cancelled: () -> Boolean): PlaneTrack {
        check(OpenCVLoader.initLocal())
        val fromUs = c.startMs * 1000L; val toUs = c.endMs * 1000L
        val times = ArrayList<Long>(); val hs = ArrayList<DoubleArray>()
        var prev: Mat? = null
        var acc = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        try {
            VideoFrames.decode(ctx, Uri.parse(c.uri), fromUs, toUs, 640, color = false, isCancelled = cancelled) { t, gray ->
                val gw = gray.cols().toDouble(); val gh = gray.rows().toDouble()
                prev?.let { p -> step(p, gray, boxAt(box, t))?.let { acc = Geometry.mul(it, acc) }; p.release() }
                prev = gray
                val nm = doubleArrayOf(acc[0], acc[1] * gh / gw, acc[2] / gw, acc[3] * gw / gh, acc[4], acc[5] / gh, acc[6] * gw, acc[7] * gh, acc[8])
                times.add(t); hs.add(DoubleArray(9) { nm[it] / nm[8] })
                if (times.size % 10 == 0) progress("Following the camera… ${(100f * (t - fromUs) / max(1L, toUs - fromUs)).toInt()}%")
            }
        } catch (e: VideoFrames.Cancelled) { throw Cancelled() } finally { prev?.release() }
        val order = times.indices.sortedBy { times[it] }
        return PlaneTrack(order.map { times[it] }, order.flatMap { i -> hs[i].map { it.toFloat() } })
    }

    /** First frame → frame at [us] (normalised), or null (locked-off / no track). */
    fun camAt(cam: PlaneTrack?, us: Long): DoubleArray? = cam?.let { PlaneTracker.at(it, us) }

    /** Paints the touch-ups active at [s] into [m] (w × h, top row first). */
    fun applyFixes(m: FloatArray, w: Int, h: Int, fixes: List<com.cineforge.app.model.MaskFix>, s: Long, box: BoxTrack?, cam: PlaneTrack?) {
        for (f in fixes) {
            val d = abs(s - f.atUs)
            if (d > f.holdUs) continue
            val fade = if (f.holdUs <= 0L) 1f else (1f - ((d.toFloat() / f.holdUs) - 0.7f).coerceAtLeast(0f) / 0.3f).coerceIn(0f, 1f)
            val b = if (f.rel) box?.let { bt -> bt.indexAt(s).takeIf { it >= 0 }?.let { i -> floatArrayOf(bt.cx[i], bt.cy[i], bt.h[i]) } } else null
            val hm = if (f.f0) camAt(cam, s) else null
            var k = 0
            while (k + 2 < f.strokes.size) {
                var x = f.strokes[k]; var y = f.strokes[k + 1]; var r = f.strokes[k + 2]; k += 3
                if (f.rel && b != null) { x = b[0] + x * b[2]; y = b[1] + y * b[2]; r *= b[2] }
                else if (hm != null) { val q = Geometry.apply(hm, x.toDouble(), y.toDouble()); x = q[0].toFloat(); y = q[1].toFloat() }
                val cx = x * w; val cy = y * h; val rr = r * h; val fr = rr * 1.25f
                val x0 = (cx - fr).toInt().coerceAtLeast(0); val x1 = (cx + fr).toInt().coerceAtMost(w - 1)
                val y0 = (cy - fr).toInt().coerceAtLeast(0); val y1 = (cy + fr).toInt().coerceAtMost(h - 1)
                for (yy in y0..y1) for (xx in x0..x1) {
                    val dd = hypot(xx - cx, yy - cy)
                    val a = (if (dd <= rr) 1f else (1f - (dd - rr) / (fr - rr)).coerceIn(0f, 1f)) * fade
                    if (a <= 0f) continue
                    val i = yy * w + xx
                    m[i] = if (f.add) max(m[i], a) else m[i] * (1f - a)
                }
            }
        }
    }

    /** prev → cur homography (px) of the background (the target's box left out). */
    private fun step(prev: Mat, cur: Mat, box: FloatArray?): DoubleArray? {
        val w = prev.cols(); val h = prev.rows()
        val mask = Mat(h, w, CvType.CV_8UC1, Scalar(255.0))
        box?.let { b ->
            Imgproc.rectangle(mask, Point(((b[0] - b[2] / 2) * w).toDouble(), ((b[1] - b[3] / 2) * h).toDouble()),
                Point(((b[0] + b[2] / 2) * w).toDouble(), ((b[1] + b[3] / 2) * h).toDouble()), Scalar(0.0), -1)
        }
        val corners = MatOfPoint()
        Imgproc.goodFeaturesToTrack(prev, corners, 400, 0.01, 8.0, mask)
        mask.release()
        if (corners.rows() < 12) { corners.release(); return null }
        val p0 = MatOfPoint2f(*corners.toArray().map { Point(it.x, it.y) }.toTypedArray()); corners.release()
        val p1 = MatOfPoint2f(); val st = MatOfByte(); val err = MatOfFloat()
        try {
            Video.calcOpticalFlowPyrLK(prev, cur, p0, p1, st, err, org.opencv.core.Size(21.0, 21.0), 3)
            val a = p0.toArray(); val b = p1.toArray(); val s = st.toArray()
            val fa = ArrayList<Point>(); val fb = ArrayList<Point>()
            for (i in a.indices) if (s[i].toInt() == 1) { fa.add(a[i]); fb.add(b[i]) }
            if (fa.size < 12) return null
            val from = MatOfPoint2f(*fa.toTypedArray()); val to = MatOfPoint2f(*fb.toTypedArray())
            val hm = Calib3d.findHomography(from, to, Calib3d.RANSAC, 2.0)
            from.release(); to.release()
            if (hm == null || hm.empty()) return null
            val m = DoubleArray(9) { hm.get(it / 3, it % 3)[0] }; hm.release()
            return m
        } finally { p0.release(); p1.release(); st.release(); err.release() }
    }

    // ------------------------------------------------------------------ the timeline of powers
    /** What the shader does at source time [s] (µs). */
    class State {
        var hide = 0f; var dissolve = false; var shimmer = 0f; var charge = 0f; var flash = 0f; var flashAge = 9f
        var trail = 0f; var trailStyle = 0; var col = COLORS[0]; var trailCol = COLORS[0]
        var portal = 0f; var portalX = 0.5f; var portalY = 0.5f; var portalR = 0.3f; var portalImg: String? = null; var portalCol = COLORS[1]; var portalF0 = false
        var freeze = 0f; var freezeAge = 0f; var freezeImg: String? = null; var freezeMask: String? = null; var freezeAt = 0L
        var dust = 0f; var dustDir = 0
        var clones = 0f; var cloneCount = 0
        val needsMask get() = hide > 0.001f || shimmer > 0.001f || charge > 0.001f || flash > 0.001f || trail > 0.001f || portal > 0.001f ||
            freeze > 0.001f || dust > 0.001f || clones > 0.001f
    }

    private fun ease(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3 - 2 * t) }

    fun stateAt(events: List<PowerEvent>, s: Long): State {
        val st = State()
        for (e in events) {
            val dt = (s - e.atUs) / 1e6f
            val dur = (e.durUs / 1e6f).coerceAtLeast(0.05f)
            when (e.kind) {
                PowerEvent.REMOVE -> st.hide = 1f
                PowerEvent.CLOAK -> {
                    val p = ease(dt / dur)
                    when (e.style) {
                        1 -> if (dt >= 0) { st.shimmer = max(st.shimmer, p * e.strength); st.col = COLORS[e.color % 5] }
                        2 -> if (dt < dur) { val v = if (dt < 0) 1f else 1f - p; if (v > st.hide) { st.hide = v; st.dissolve = true; st.col = COLORS[e.color % 5] } }
                        else -> if (dt >= 0 && p > st.hide) { st.hide = p; st.dissolve = p < 1f; st.col = COLORS[e.color % 5] }
                    }
                }
                PowerEvent.TELEPORT -> {
                    val out = e.style == 0
                    if (out) {
                        if (dt >= 0) st.hide = 1f
                        if (dt in -0.8f..0f) st.charge = max(st.charge, ease((dt + 0.8f) / 0.8f))
                    } else {
                        if (dt < 0) st.hide = 1f
                        if (dt in 0f..0.9f) st.charge = max(st.charge, 1f - ease(dt / 0.9f))
                    }
                    if (dt in -0.05f..0.5f) {
                        val f = if (dt < 0) (dt + 0.05f) / 0.05f else exp(-dt * 7f)
                        if (f > st.flash) { st.flash = f * e.strength; st.flashAge = max(0f, dt) }
                    }
                    if (dt in -0.8f..0.9f) st.col = COLORS[e.color % 5]
                }
                PowerEvent.TRAILS -> if (dt >= 0 && dt <= dur) {
                    val a = min(1f, min(dt / 0.15f, (dur - dt) / 0.3f)).coerceIn(0f, 1f)
                    if (a * e.strength > st.trail) { st.trail = a * e.strength; st.trailStyle = e.style; st.trailCol = COLORS[e.color % 5] }
                }
                PowerEvent.PORTAL -> if (dt >= 0 && dt <= dur) {
                    val a = min(ease(dt / 0.9f), ease((dur - dt) / 0.6f))
                    if (a > st.portal) { st.portal = a; st.portalX = e.x; st.portalY = e.y; st.portalR = e.size; st.portalImg = e.image; st.portalCol = COLORS[e.color % 5]; st.portalF0 = e.f0 }
                }
                PowerEvent.FREEZE -> if (dt >= 0 && dt <= dur && e.image != null) {
                    st.freeze = 1f; st.freezeAge = dt; st.freezeImg = e.image; st.freezeMask = e.image2; st.freezeAt = e.atUs
                }
                PowerEvent.DUST -> if (dt >= 0) {
                    val p = (dt / dur).coerceIn(0f, 1f)
                    if (p > st.dust) { st.dust = p; st.dustDir = e.style }
                    if (p >= 1f) st.hide = 1f
                }
                PowerEvent.CLONES -> if (dt >= 0 && dt <= dur) {
                    val a = min(ease(dt / 0.6f), ease((dur - dt) / 0.4f))
                    if (a > st.clones) { st.clones = a; st.cloneCount = e.size.roundToInt().coerceIn(2, 8) }
                }
            }
        }
        return st
    }
}

/** The superpower pass: runs on the camera frames (source space), before framing and the grade. */
class PowerFxEffect(private val holder: ParamsHolder, private val clipId: String) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = PowerFxProgram(useHdr, holder, clipId)
}

private class PowerFxProgram(private val useHdr: Boolean, private val holder: ParamsHolder, private val clipId: String) :
    BaseGlShaderProgram(useHdr, 1) {
    private val main = GlProgram(PowerShaders.VS, PowerShaders.MAIN)
    private val copy = GlProgram(PowerShaders.VS, PowerShaders.COPY)
    private val trailProg = GlProgram(PowerShaders.VS, PowerShaders.TRAIL)
    private var w = 1; private var h = 1
    private var maskTex = 0; private var plateTex = 0; private var plateFile: String? = null; private var plateSmall: Bitmap? = null
    private var worldTex = 0; private var worldUri: String? = null; private var blankTex = 0
    private var thumbTex = 0; private var thumbFbo = 0; private var tw = 0; private var th = 0
    private val accTex = IntArray(2); private val accFbo = IntArray(2); private var aw = 0; private var ah = 0; private var accCur = 0
    private var lastUs = Long.MIN_VALUE; private var frameNo = 0
    private var prevMask: FloatArray? = null
    @Volatile private var latest: FloatArray? = null
    @Volatile private var job: Future<*>? = null
    private var gain = floatArrayOf(1f, 1f, 1f)
    private var centroid = floatArrayOf(0.5f, 0.5f, 0f)
    private var mw = 1; private var mh = 1
    private var frozenTex = 0; private var frozenMaskTex = 0; private var frozenFile: String? = null
    private val histTex = IntArray(4); private val histFbo = IntArray(4); private var hw = 0; private var hh = 0; private var histCur = 0
    @Volatile private var latestW = 0; @Volatile private var latestH = 0
    private var matting: Matting? = null
    private var mattingTried = false
    /** Cinema quality export: big masks from the full-size models; preview: light and fast. */
    private val cinema get() = !holder.realtime && holder.cinemaFx

    init {
        com.cineforge.app.CrashLog.log("powers", "effect ready for clip $clipId (hdr $useHdr)")
        for (pr in listOf(main, copy, trailProg)) pr.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size { w = inputWidth; h = inputHeight; return Size(w, h) }

    private fun tex(): Int {
        val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun upload(texId: Int, bmp: Bitmap) { GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId); GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0) }

    private fun loadBitmap(path: String, longSide: Int): Bitmap? = runCatching {
        val ctx = holder.appContext
        val open = { if (path.startsWith("content:") || path.startsWith("file:")) ctx!!.contentResolver.openInputStream(Uri.parse(path))!! else File(path).inputStream() }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; open().use { BitmapFactory.decodeStream(it, null, o) }
        var ss = 1; while (max(o.outWidth, o.outHeight) / (ss * 2) >= longSide) ss *= 2
        open().use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = ss; inPreferredConfig = Bitmap.Config.ARGB_8888 }) }
    }.getOrNull()

    /** A small display-referred copy of the frame (top row first), for the AI. */
    private fun grab(inputTexId: Int, ww0: Int = 320): Bitmap {
        // [ww0] = long side. The shape is kept, so upright videos aren't squashed for the AI.
        val k = min(1f, ww0.toFloat() / max(max(w, h), 1))
        val ww = Math.round(w * k).coerceAtLeast(16); val hh = Math.round(h * k).coerceAtLeast(16)
        val saved = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
        val vp = IntArray(4); GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
        if (thumbTex == 0 || tw != ww || th != hh) {
            if (thumbTex != 0) { GlUtil.deleteFbo(thumbFbo); GlUtil.deleteTexture(thumbTex) }
            thumbTex = GlUtil.createTexture(ww, hh, false); thumbFbo = GlUtil.createFboForTexture(thumbTex); tw = ww; th = hh
        }
        GlUtil.focusFramebufferUsingCurrentContext(thumbFbo, tw, th)
        copy.use(); copy.setSamplerTexIdUniform("uTex", inputTexId, 0)
        copy.setFloatUniform("uHdr", if (useHdr) 1f else 0f); copy.setFloatUniform("uWhite", holder.hdrWhite)
        copy.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        val buf = ByteBuffer.allocateDirect(tw * th * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, tw, th, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0]); GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
        val px = IntArray(tw * th)
        for (y in 0 until th) { val src = (th - 1 - y) * tw; for (x in 0 until tw) { val o = (src + x) * 4
            px[y * tw + x] = (0xFF shl 24) or ((buf.get(o).toInt() and 255) shl 16) or ((buf.get(o + 1).toInt() and 255) shl 8) or (buf.get(o + 2).toInt() and 255) } }
        return Bitmap.createBitmap(px, tw, th, Bitmap.Config.ARGB_8888)
    }

    private fun computeMask(rt: PowerRuntime, bmp: Bitmap, s: Long, stream: Boolean): FloatArray {
        val ctx = holder.appContext ?: return FloatArray(bmp.width * bmp.height)
        if (!mattingTried) { mattingTried = true; matting = runCatching { if (Matting.available(ctx)) Matting(ctx) else null }.getOrNull() }
        val m = Powers.maskFor(ctx, bmp, rt.p.target, Powers.boxAt(rt.box, s), stream, matting)
        if (rt.p.fixes.isNotEmpty()) Powers.applyFixes(m, bmp.width, bmp.height, rt.p.fixes, s, rt.box, rt.cam)
        return m
    }

    /** Plate colour vs the frame around the target (auto exposure drifts): a per-channel gain. */
    private fun matchGain(bmp: Bitmap, m: FloatArray, hInv: DoubleArray?, box: List<Float>) {
        val ps = plateSmall ?: return
        var sr = 0.0; var sg = 0.0; var sb = 0.0; var pr = 0.0; var pg = 0.0; var pb = 0.0; var cnt = 0
        for (gy in 1 until 24) for (gx in 1 until 40) {
            val u = gx / 40f; val v = gy / 24f
            if (m[(v * mh).toInt().safeIn(0, mh - 1) * mw + (u * mw).toInt().safeIn(0, mw - 1)] > 0.05f) continue
            val q = if (hInv != null) Geometry.apply(hInv, u.toDouble(), v.toDouble()) else doubleArrayOf(u.toDouble(), v.toDouble())
            val pu = ((q[0] - box[0]) / (box[2] - box[0])); val pv = ((q[1] - box[1]) / (box[3] - box[1]))
            if (pu !in 0.0..1.0 || pv !in 0.0..1.0) continue
            val a = bmp.getPixel((u * bmp.width).toInt().safeIn(0, bmp.width - 1), (v * bmp.height).toInt().safeIn(0, bmp.height - 1))
            val b = ps.getPixel((pu * ps.width).toInt().safeIn(0, ps.width - 1), (pv * ps.height).toInt().safeIn(0, ps.height - 1))
            sr += (a shr 16) and 255; sg += (a shr 8) and 255; sb += a and 255
            pr += (b shr 16) and 255; pg += (b shr 8) and 255; pb += b and 255; cnt++
        }
        if (cnt < 40) return
        val g = floatArrayOf((sr / pr.coerceAtLeast(1.0)).toFloat(), (sg / pg.coerceAtLeast(1.0)).toFloat(), (sb / pb.coerceAtLeast(1.0)).toFloat())
        for (i in 0..2) gain[i] = gain[i] * 0.7f + g[i].coerceIn(0.6f, 1.6f) * 0.3f
    }

    private fun uploadMask(m: FloatArray, w0: Int, h0: Int) {
        if (maskTex == 0) maskTex = tex()
        mw = w0; mh = h0
        val buf = ByteBuffer.allocateDirect(mw * mh * 4)
        for (k in 0 until mw * mh) { val b = (m[k].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte(); buf.put(b); buf.put(b); buf.put(b); buf.put(-1) }
        buf.rewind()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, mw, mh, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        // Centroid and height (teleport beam / shockwave).
        var sx = 0.0; var sy = 0.0; var sw = 0.0; var top = 1f
        val st = max(1, mw / 192)
        var y = 0
        while (y < mh) { var x = 0; while (x < mw) { val v = m[y * mw + x]; if (v > 0.3f) { sx += x * v; sy += y * v; sw += v; top = min(top, y.toFloat() / mh) }; x += st }; y += st }
        if (sw > 4) centroid = floatArrayOf((sx / sw / mw).toFloat(), (sy / sw / mh).toFloat(), top)
    }

    private fun ensureAcc() {
        val d = if (cinema) 1 else 2
        val ww = max(16, w / d); val hh = max(16, h / d)
        if (accTex[0] != 0 && aw == ww && ah == hh) return
        for (i in 0..1) if (accTex[i] != 0) { GlUtil.deleteFbo(accFbo[i]); GlUtil.deleteTexture(accTex[i]) }
        for (i in 0..1) { accTex[i] = GlUtil.createTexture(ww, hh, useHdr); accFbo[i] = GlUtil.createFboForTexture(accTex[i]) }
        aw = ww; ah = hh
        val saved = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
        for (i in 0..1) { GlUtil.focusFramebufferUsingCurrentContext(accFbo[i], aw, ah); GlUtil.clearFocusedBuffers() }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0])
    }

    private fun ensureHist() {
        val d = if (cinema) 1 else 2
        val ww = max(16, w / d); val h2 = max(16, h / d)
        if (histTex[0] != 0 && hw == ww && hh == h2) return
        for (i in 0..3) if (histTex[i] != 0) { GlUtil.deleteFbo(histFbo[i]); GlUtil.deleteTexture(histTex[i]) }
        for (i in 0..3) { histTex[i] = GlUtil.createTexture(ww, h2, useHdr); histFbo[i] = GlUtil.createFboForTexture(histTex[i]) }
        hw = ww; hh = h2
        val saved = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
        for (i in 0..3) { GlUtil.focusFramebufferUsingCurrentContext(histFbo[i], hw, hh); GlUtil.clearFocusedBuffers() }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0])
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val a = holder.anim[clipId]
            val rt = a?.powers
            val s = a?.timing?.sourceUs(presentationTimeUs) ?: presentationTimeUs
            val st = if (rt != null) Powers.stateAt(rt.p.events, s) else Powers.State()
            val saved = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, saved, 0)
            val vp = IntArray(4); GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
            // Seeking / looping restarts the trails.
            val jumped = lastUs == Long.MIN_VALUE || presentationTimeUs < lastUs || presentationTimeUs - lastUs > 250_000L
            val dt = if (jumped) 0.033f else ((presentationTimeUs - lastUs) / 1e6f).coerceIn(0.001f, 0.1f)
            lastUs = presentationTimeUs; frameNo++
            if (blankTex == 0) { blankTex = tex(); GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.allocateDirect(4)) }
            var hInv: DoubleArray? = null
            val plateOn = rt != null && rt.p.plate != null && (st.hide > 0.001f || st.shimmer > 0.001f || st.freeze > 0.001f || st.dust > 0.001f)
            if (rt != null && rt.p.plate != null && plateFile != rt.p.plate) {
                com.cineforge.app.CrashLog.log("powers", "loading the clean background")
                loadBitmap(rt.p.plate, 8192)?.let { b ->
                    com.cineforge.app.CrashLog.log("powers", "background ${b.width}x${b.height}")
                    if (plateTex == 0) plateTex = tex(); upload(plateTex, b)
                    plateSmall = Bitmap.createScaledBitmap(b, 320, max(8, 320 * b.height / b.width), true).also { if (it !== b) b.recycle() }   // the old small one is not recycled: the mask thread may still read it
                    plateFile = rt.p.plate
                }
            }
            rt?.cam?.let { cam -> PlaneTracker.at(cam, s)?.let { hInv = Geometry.inv(it) } }
            if (rt != null && st.needsMask) {
                val stream = holder.realtime
                if (jumped) matting?.reset()
                if (!stream) {
                    // Export: every frame, at 1280 px in cinema quality (the matting model keeps hair), else 512.
                    val bmp = grab(inputTexId, if (cinema) 1280 else 640)
                    val m = runCatching { computeMask(rt, bmp, s, false) }.getOrElse { com.cineforge.app.CrashLog.error("powers-mask", it); FloatArray(bmp.width * bmp.height) }
                    // Matting already has memory; the old models get a little smoothing.
                    val smooth = matting == null || rt.p.target == 2
                    prevMask?.let { p -> if (smooth && !jumped && p.size == m.size) for (i in m.indices) m[i] = m[i] * 0.7f + p[i] * 0.3f }
                    prevMask = m
                    if (plateOn) matchGain(bmp, m, hInv, rt.p.plateBox)
                    uploadMask(m, bmp.width, bmp.height)
                    bmp.recycle()
                } else {
                    val j = job
                    if (j == null || j.isDone) {
                        val bmp = grab(inputTexId, 512)
                        val hi = hInv; val box = rt.p.plateBox; val po = plateOn
                        job = EXEC.submit {
                            runCatching {
                                val m = computeMask(rt, bmp, s, true)
                                val smooth = matting == null || rt.p.target == 2
                                prevMask?.let { p -> if (smooth && p.size == m.size) for (i in m.indices) m[i] = m[i] * 0.7f + p[i] * 0.3f }
                                prevMask = m
                                if (po) matchGain(bmp, m, hi, box)
                                latestW = bmp.width; latestH = bmp.height
                                latest = m
                            }.onFailure { com.cineforge.app.CrashLog.error("powers-mask", it) }
                            bmp.recycle()
                        }
                    }
                    latest?.let { if (it.size == latestW * latestH) uploadMask(it, latestW, latestH); latest = null }
                }
            }
            // Speed trails: accumulate the target into a ghost buffer (half size).
            var accRead = blankTex
            if (st.trail > 0.001f && maskTex != 0) {
                ensureAcc()
                if (jumped) for (i in 0..1) { GlUtil.focusFramebufferUsingCurrentContext(accFbo[i], aw, ah); GlUtil.clearFocusedBuffers() }
                val write = 1 - accCur
                val echo = st.trailStyle == 0
                val stamp = !echo || frameNo % 4 == 0
                GlUtil.focusFramebufferUsingCurrentContext(accFbo[write], aw, ah)
                trailProg.use()
                trailProg.setSamplerTexIdUniform("uTex", inputTexId, 0)
                trailProg.setSamplerTexIdUniform("uAcc", accTex[accCur], 1)
                trailProg.setSamplerTexIdUniform("uMask", maskTex, 2)
                trailProg.setFloatUniform("uDecay", exp(-dt / if (echo) 0.45f else 0.22f))
                trailProg.setFloatUniform("uStamp", if (stamp) 1f else 0f)
                trailProg.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                accCur = write; accRead = accTex[accCur]
            }
            // Clone army: a ring of 4 past frames of the target (half size, alpha = target).
            if (st.clones > 0.001f && maskTex != 0) {
                ensureHist()
                if (jumped) for (i in 0..3) { GlUtil.focusFramebufferUsingCurrentContext(histFbo[i], hw, hh); GlUtil.clearFocusedBuffers() }
                if (jumped || frameNo % 6 == 0) {
                    histCur = (histCur + 1) % 4
                    GlUtil.focusFramebufferUsingCurrentContext(histFbo[histCur], hw, hh)
                    trailProg.use()
                    trailProg.setSamplerTexIdUniform("uTex", inputTexId, 0)
                    trailProg.setSamplerTexIdUniform("uAcc", blankTex, 1)
                    trailProg.setSamplerTexIdUniform("uMask", maskTex, 2)
                    trailProg.setFloatUniform("uDecay", 0f); trailProg.setFloatUniform("uStamp", 1f)
                    trailProg.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                    // Fill the ring at the start so every clone has someone.
                    if (jumped) for (i in 0..3) if (i != histCur) {
                        GlUtil.focusFramebufferUsingCurrentContext(histFbo[i], hw, hh)
                        trailProg.bindAttributesAndUniforms(); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                    }
                }
            }
            // Freeze: the still frame and where the target was in it.
            if (st.freeze > 0.001f && st.freezeImg != null && frozenFile != st.freezeImg) {
                loadBitmap(st.freezeImg!!, 4096)?.let { b -> if (frozenTex == 0) frozenTex = tex(); upload(frozenTex, b); b.recycle() }
                st.freezeMask?.let { mf -> loadBitmap(mf, 2048)?.let { b -> if (frozenMaskTex == 0) frozenMaskTex = tex(); upload(frozenMaskTex, b); b.recycle() } }
                frozenFile = st.freezeImg
            }
            // Portal world.
            if (st.portal > 0.001f && st.portalImg != null && worldUri != st.portalImg) {
                loadBitmap(st.portalImg!!, if (holder.realtime) 1920 else 4096)?.let { b -> if (worldTex == 0) worldTex = tex(); upload(worldTex, b); b.recycle(); worldUri = st.portalImg }
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, saved[0]); GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
            main.use()
            main.setSamplerTexIdUniform("uTex", inputTexId, 0)
            main.setSamplerTexIdUniform("uMask", if (maskTex != 0 && rt != null && st.needsMask) maskTex else blankTex, 1)
            main.setSamplerTexIdUniform("uPlate", if (plateOn && plateTex != 0) plateTex else blankTex, 2)
            main.setSamplerTexIdUniform("uAcc", accRead, 3)
            main.setSamplerTexIdUniform("uWorld", if (worldTex != 0 && st.portalImg != null) worldTex else blankTex, 4)
            val hi = hInv ?: doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
            main.setFloatsUniform("uH0", floatArrayOf(hi[0].toFloat(), hi[1].toFloat(), hi[2].toFloat()))
            main.setFloatsUniform("uH1", floatArrayOf(hi[3].toFloat(), hi[4].toFloat(), hi[5].toFloat()))
            main.setFloatsUniform("uH2", floatArrayOf(hi[6].toFloat(), hi[7].toFloat(), hi[8].toFloat()))
            val pb = rt?.p?.plateBox ?: listOf(0f, 0f, 1f, 1f)
            main.setFloatsUniform("uBox", floatArrayOf(pb[0], pb[1], pb[2], pb[3]))
            main.setFloatUniform("uHasPlate", if (plateOn && plateTex != 0) 1f else 0f)
            main.setFloatsUniform("uGain", gain)
            main.setFloatUniform("uHdr", if (useHdr) 1f else 0f); main.setFloatUniform("uWhite", holder.hdrWhite)
            main.setFloatUniform("uAspect", w.toFloat() / h.coerceAtLeast(1))
            main.setFloatsUniform("uMaskTexel", floatArrayOf(1f / mw.coerceAtLeast(1), 1f / mh.coerceAtLeast(1)))
            main.setFloatUniform("uTime", (s / 1e6).toFloat() % 1000f)
            main.setFloatUniform("uHide", st.hide); main.setFloatUniform("uDissolve", if (st.dissolve) 1f else 0f)
            main.setFloatUniform("uShimmer", st.shimmer); main.setFloatUniform("uCharge", st.charge)
            main.setFloatUniform("uFlash", st.flash); main.setFloatUniform("uFlashAge", st.flashAge)
            main.setFloatsUniform("uCol", st.col)
            main.setFloatsUniform("uCentroid", centroid)
            main.setFloatUniform("uTrail", st.trail); main.setFloatUniform("uTrailStyle", st.trailStyle.toFloat()); main.setFloatsUniform("uTrailCol", st.trailCol)
            main.setFloatUniform("uPortal", st.portal)
            main.setFloatsUniform("uPortalP", floatArrayOf(st.portalX, st.portalY, st.portalR))
            main.setFloatsUniform("uPortalCol", st.portalCol)
            main.setFloatUniform("uHasWorld", if (worldTex != 0 && st.portalImg != null) 1f else 0f)
            main.setFloatUniform("uFront", if (rt != null && rt.p.target != 2 && st.portal > 0f) 1f else 0f)
            main.setFloatUniform("uPortalF0", if (st.portalF0) 1f else 0f)
            main.setFloatUniform("uShow", if (holder.realtime && holder.showPowerMask && maskTex != 0) 1f else 0f)
            // Freeze
            val fOn = st.freeze > 0.001f && frozenTex != 0
            main.setSamplerTexIdUniform("uFrozen", if (fOn) frozenTex else blankTex, 5)
            main.setSamplerTexIdUniform("uFrozenMask", if (fOn && frozenMaskTex != 0) frozenMaskTex else blankTex, 6)
            main.setFloatUniform("uFreeze", if (fOn) 1f else 0f); main.setFloatUniform("uFreezeAge", st.freezeAge)
            val ht = (if (fOn) rt?.cam?.let { Powers.camAt(it, st.freezeAt) }?.let { Geometry.inv(it) } else null) ?: doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
            main.setFloatsUniform("uHT0", floatArrayOf(ht[0].toFloat(), ht[1].toFloat(), ht[2].toFloat()))
            main.setFloatsUniform("uHT1", floatArrayOf(ht[3].toFloat(), ht[4].toFloat(), ht[5].toFloat()))
            main.setFloatsUniform("uHT2", floatArrayOf(ht[6].toFloat(), ht[7].toFloat(), ht[8].toFloat()))
            // Dust
            main.setFloatUniform("uDust", st.dust)
            main.setFloatsUniform("uDustDir", when (st.dustDir) { 1 -> floatArrayOf(-1f, -0.35f); 2 -> floatArrayOf(0.15f, -1f); else -> floatArrayOf(1f, -0.35f) })
            // Clones: back row first, then the front row (dx, dy, scale, ring slot).
            val cOn = st.clones > 0.001f && histTex[0] != 0
            main.setFloatUniform("uClones", if (cOn) st.clones else 0f)
            val lay = listOf(floatArrayOf(-0.1f, -0.045f, 0.8f), floatArrayOf(0.1f, -0.045f, 0.8f), floatArrayOf(-0.27f, -0.045f, 0.8f), floatArrayOf(0.27f, -0.045f, 0.8f),
                floatArrayOf(-0.19f, 0f, 1f), floatArrayOf(0.19f, 0f, 1f), floatArrayOf(-0.37f, 0f, 1f), floatArrayOf(0.37f, 0f, 1f))
            val n = if (cOn) st.cloneCount else 0
            // The front row is used first; extra clones go to the back row.
            val used = (4 until 8).take(min(4, n)) + (0 until 4).take(max(0, n - 4))
            for (i in 0 until 8) {
                val k = used.sorted().getOrNull(i)
                val v = if (k == null) floatArrayOf(0f, 0f, 0f, 0f) else floatArrayOf(lay[k][0], lay[k][1], lay[k][2], ((histCur + 1 + i) % 4).toFloat())
                main.setFloatsUniform("uC$i", v)
            }
            for (i in 0..3) main.setSamplerTexIdUniform("uHist$i", if (cOn) histTex[i] else blankTex, 7 + i)
            main.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: Exception) {
            com.cineforge.app.CrashLog.error("powers", e)
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        runCatching {
            for (t in intArrayOf(maskTex, plateTex, worldTex, blankTex, frozenTex, frozenMaskTex)) if (t != 0) GlUtil.deleteTexture(t)
            for (i in 0..3) if (histTex[i] != 0) { GlUtil.deleteFbo(histFbo[i]); GlUtil.deleteTexture(histTex[i]) }
            if (thumbTex != 0) { GlUtil.deleteFbo(thumbFbo); GlUtil.deleteTexture(thumbTex) }
            for (i in 0..1) if (accTex[i] != 0) { GlUtil.deleteFbo(accFbo[i]); GlUtil.deleteTexture(accTex[i]) }
            plateSmall = null
            matting?.reset()
            main.delete(); copy.delete(); trailProg.delete()
        }
    }

    companion object {
        private val EXEC = Executors.newSingleThreadExecutor { r -> Thread(r, "powers-mask").apply { priority = Thread.NORM_PRIORITY - 1 } }
    }
}

internal object PowerShaders {
    const val VS = """
attribute vec4 aFramePosition;
varying vec2 vTexCoords;
void main() {
  gl_Position = aFramePosition;
  vTexCoords = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""

    const val COPY = """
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

    /** Ghost buffer: the target stamped in, everything fading. rgb = colour, a = presence. */
    const val TRAIL = """
precision highp float;
uniform sampler2D uTex;
uniform sampler2D uAcc;
uniform sampler2D uMask;
uniform float uDecay;
uniform float uStamp;
varying vec2 vTexCoords;
void main() {
  vec4 a = texture2D(uAcc, vTexCoords);
  float m = texture2D(uMask, vec2(vTexCoords.x, 1.0 - vTexCoords.y)).r * uStamp;
  vec3 c = texture2D(uTex, vTexCoords).rgb;
  float pa = a.a * uDecay;
  vec3 rgb = mix(a.rgb, c, m);
  gl_FragColor = vec4(rgb, max(pa, m));
}
"""

    const val MAIN = """
precision highp float;
uniform sampler2D uTex;
uniform sampler2D uMask;
uniform sampler2D uPlate;
uniform sampler2D uAcc;
uniform sampler2D uWorld;
uniform vec3 uH0; uniform vec3 uH1; uniform vec3 uH2;
uniform vec4 uBox;
uniform float uHasPlate;
uniform vec3 uGain;
uniform float uHdr; uniform float uWhite;
uniform float uAspect; uniform float uTime;
uniform vec2 uMaskTexel;
uniform float uHide; uniform float uDissolve; uniform float uShimmer; uniform float uCharge;
uniform float uFlash; uniform float uFlashAge;
uniform vec3 uCol; uniform vec3 uCentroid;
uniform float uTrail; uniform float uTrailStyle; uniform vec3 uTrailCol;
uniform float uPortal; uniform vec3 uPortalP; uniform vec3 uPortalCol; uniform float uHasWorld; uniform float uFront; uniform float uPortalF0;
uniform float uShow;
uniform sampler2D uFrozen; uniform sampler2D uFrozenMask; uniform float uFreeze; uniform float uFreezeAge;
uniform vec3 uHT0; uniform vec3 uHT1; uniform vec3 uHT2;
uniform float uDust; uniform vec2 uDustDir;
uniform float uClones;
uniform vec4 uC0; uniform vec4 uC1; uniform vec4 uC2; uniform vec4 uC3; uniform vec4 uC4; uniform vec4 uC5; uniform vec4 uC6; uniform vec4 uC7;
uniform sampler2D uHist0; uniform sampler2D uHist1; uniform sampler2D uHist2; uniform sampler2D uHist3;
varying vec2 vTexCoords;

vec3 toD(vec3 c) { return uHdr > 0.5 ? pow(clamp(max(c, 0.0) / uWhite, 0.0, 1.0), vec3(1.0 / 2.2)) : c; }
vec3 fromD(vec3 c) { return uHdr > 0.5 ? pow(max(c, 0.0), vec3(2.2)) * uWhite : c; }
float hash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }
float noise(vec2 p) {
  vec2 i = floor(p); vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
  return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
}
float fbm(vec2 p) { return noise(p) * 0.55 + noise(p * 2.1 + 3.1) * 0.3 + noise(p * 4.3 + 7.7) * 0.15; }
float mask(vec2 q) { return texture2D(uMask, q).r; }
vec3 src(vec2 uv) { return toD(texture2D(uTex, uv).rgb); }
// The mask sharpened against the full-size picture: neighbours of similar colour vote (edges snap to the image).
float maskR(vec2 q, vec2 uv) {
  vec3 c0 = src(uv);
  float s = 0.0; float ws = 0.0;
  for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
    vec2 o = vec2(float(i), float(j)) * uMaskTexel * 0.75;
    vec3 ci = src(uv + vec2(o.x, -o.y));
    vec3 d = ci - c0;
    float w = exp(-dot(d, d) * 60.0) * exp(-float(i * i + j * j) * 0.18);
    s += texture2D(uMask, q + o).r * w; ws += w;
  }
  float r = s / max(ws, 1e-5);
  float m0 = texture2D(uMask, q).r;
  // Only refine the edge band; solid inside / outside stay as they are.
  return mix(m0, r, smoothstep(0.02, 0.2, m0) * (1.0 - smoothstep(0.8, 0.98, m0)));
}
vec2 toF0(vec2 q) { vec3 f = vec3(dot(uH0, vec3(q, 1.0)), dot(uH1, vec3(q, 1.0)), dot(uH2, vec3(q, 1.0))); return f.xy / f.z; }
vec3 plateF0(vec2 p0) {
  vec2 pc = (p0 - uBox.xy) / (uBox.zw - uBox.xy);
  return texture2D(uPlate, clamp(pc, 0.0, 1.0)).rgb * uGain;
}
vec3 plate(vec2 q) { return plateF0(toF0(q)); }
vec4 histAt(float k, vec2 uv) {
  if (k < 0.5) return texture2D(uHist0, uv);
  if (k < 1.5) return texture2D(uHist1, uv);
  if (k < 2.5) return texture2D(uHist2, uv);
  return texture2D(uHist3, uv);
}
vec3 cloneLayer(vec3 col, vec4 C, vec2 q, vec2 F) {
  if (C.z <= 0.0) return col;
  vec2 p = F + (q - (F + C.xy)) / C.z;
  if (p.x < 0.0 || p.x > 1.0 || p.y < 0.0 || p.y > 1.0) return col;
  vec4 v = histAt(C.w, vec2(p.x, 1.0 - p.y));
  float a = clamp(v.a * uClones, 0.0, 1.0);
  vec3 rgb = toD(v.rgb / max(v.a, 0.004));
  rgb *= 0.9 + 0.1 * C.z;                     // the back row a touch darker (depth)
  return mix(col, rgb, a);
}

void main() {
  vec2 uv = vTexCoords;
  vec2 q = vec2(uv.x, 1.0 - uv.y);           // picture coordinates (top row first)
  vec2 asp = vec2(uAspect, 1.0);
  float e = 1.5 / 192.0;
  float m = (uHide > 0.001 || uFront > 0.5 || uShimmer > 0.001 || uFreeze > 0.5 || uClones > 0.001 || uDust > 0.001 || uShow > 0.5) ? maskR(q, uv) : mask(q);
  float mg = length(vec2(mask(q + vec2(e, 0.0)) - mask(q - vec2(e, 0.0)), mask(q + vec2(0.0, e)) - mask(q - vec2(0.0, e))));
  vec2 grad = vec2(mask(q + vec2(e, 0.0)) - mask(q - vec2(e, 0.0)), mask(q + vec2(0.0, e)) - mask(q - vec2(0.0, e)));

  // Teleport shockwave: a ring of refraction racing out from the target.
  vec2 cen = uCentroid.xy;
  if (uFlash > 0.001 && uFlashAge < 0.6) {
    float r = uFlashAge * 1.6;
    vec2 d = (q - cen) * asp;
    float dl = length(d);
    float ring = exp(-pow((dl - r) * 22.0, 2.0)) * (1.0 - uFlashAge / 0.6);
    vec2 off = normalize(d + 1e-5) / asp * ring * 0.025;
    uv -= vec2(off.x, -off.y); q -= off;
  }
  vec3 c = src(uv);
  vec3 bg = uHasPlate > 0.5 ? plate(q) : c;
  // Freeze the world: the still frame (target replaced by the clean background), the live target on top.
  vec3 base = c;
  if (uFreeze > 0.5) {
    vec3 fz = toD(texture2D(uFrozen, q).rgb);
    float fm = texture2D(uFrozenMask, q).r;
    if (uHasPlate > 0.5) {
      vec3 f = vec3(dot(uHT0, vec3(q, 1.0)), dot(uHT1, vec3(q, 1.0)), dot(uHT2, vec3(q, 1.0)));
      fz = mix(fz, plateF0(f.xy / f.z), smoothstep(0.15, 0.55, fm));
    }
    float dl = length((q - uCentroid.xy) * asp);
    float front = uFreezeAge * 2.2;
    float wave = smoothstep(front + 0.03, front - 0.03, dl);
    vec3 drained = mix(fz, vec3(dot(fz, vec3(0.299, 0.587, 0.114))) * vec3(0.9, 0.97, 1.08), 0.35);
    fz = mix(fz, drained, wave);
    fz += vec3(0.6, 0.8, 1.0) * exp(-pow((dl - front) * 30.0, 2.0)) * 0.35 * step(uFreezeAge, 1.2);
    base = mix(fz, c, smoothstep(0.1, 0.6, m));
  }
  vec3 col = base;

  // Vanish: dissolve (glowing burning edge + embers) or straight replacement.
  float hide = uHide;
  float edgeGlow = 0.0;
  if (uDissolve > 0.5) {
    float n = fbm(q * asp * 9.0 + vec2(0.0, uTime * 0.4)) * 0.8 + noise(q * asp * 60.0) * 0.2;
    float t = uHide * 1.25 - 0.12;
    hide = smoothstep(n - 0.02, n + 0.02, t);
    edgeGlow = (1.0 - smoothstep(0.0, 0.035, abs(t - n))) * step(0.001, uHide) * step(uHide, 0.999);
  }
  float h = hide * m;
  col = mix(base, bg, h);
  col = mix(col, uCol * 1.6 + 0.15, clamp(edgeGlow * m, 0.0, 1.0));
  // Embers drifting up off the dissolving edge.
  if (uDissolve > 0.5 && uHide > 0.01 && uHide < 0.99) {
    vec2 g = vec2(q.x * 140.0 * uAspect, q.y * 90.0 + uTime * 40.0);
    float sp = step(0.985, hash(floor(g))) * smoothstep(0.2, 0.9, mask(q + vec2(0.0, 0.03 + 0.04 * hash(floor(g) + 1.0))));
    col += uCol * sp * 1.6 * (1.0 - uHide);
  }

  // Disintegrate: the target crumbles into ash that drifts away.
  if (uDust > 0.001) {
    vec2 dir = normalize(uDustDir);
    float field = fbm(q * asp * 12.0) * 0.55 + noise(q * asp * 45.0) * 0.15 + dot(q - cen, -dir) * 1.1 + 0.15;
    float t = uDust * 1.9 - 0.2;
    float gone = smoothstep(field - 0.015, field + 0.015, t) * m;
    col = mix(col, bg, gone);
    float edge = (1.0 - smoothstep(0.0, 0.04, abs(t - field))) * m * step(uDust, 0.995);
    col = mix(col, col * 0.35 + vec3(0.12, 0.09, 0.07), edge * 0.8);
    for (int k = 1; k <= 4; k++) {
      float fk = float(k);
      vec2 wob = vec2(noise(q * 30.0 + fk) - 0.5, noise(q * 30.0 - fk) - 0.5) * 0.02 * fk;
      vec2 p = q - (dir * 0.035 * fk + wob) * (0.6 + uDust * 1.4);
      float mp = mask(p);
      float fp = fbm(p * asp * 12.0) * 0.55 + noise(p * asp * 45.0) * 0.15 + dot(p - cen, -dir) * 1.1 + 0.15;
      float dissolved = step(fp, t - 0.06 * fk);
      float grain = step(0.86 + 0.02 * fk, hash(floor(p * vec2(300.0 * uAspect, 300.0)) + fk * 7.0));
      float a = mp * dissolved * grain * (1.0 - fk / 5.0) * (1.0 - smoothstep(0.85, 1.0, uDust));
      vec3 pc = src(vec2(p.x, 1.0 - p.y)) * 0.65 + vec3(0.05);
      col = mix(col, pc, clamp(a, 0.0, 1.0));
    }
  }

  // Clone army: copies of the target from a moment ago, back row first, the real one in front.
  if (uClones > 0.001) {
    vec2 F = vec2(cen.x, min(0.99, cen.y + (cen.y - uCentroid.z)));
    col = cloneLayer(col, uC0, q, F); col = cloneLayer(col, uC1, q, F); col = cloneLayer(col, uC2, q, F); col = cloneLayer(col, uC3, q, F);
    col = cloneLayer(col, uC4, q, F); col = cloneLayer(col, uC5, q, F); col = cloneLayer(col, uC6, q, F); col = cloneLayer(col, uC7, q, F);
    col = mix(col, base, smoothstep(0.15, 0.6, m));
  }

  // Glass shimmer (the cloak that bends light).
  if (uShimmer > 0.001) {
    vec2 w = vec2(fbm(q * asp * 7.0 + uTime * 0.6), fbm(q * asp * 7.0 - uTime * 0.5 + 5.0)) - 0.5;
    vec2 rq = q + grad * 0.9 + w * 0.012;
    vec3 seen = uHasPlate > 0.5 ? plate(rq) : src(vec2(rq.x, 1.0 - rq.y));
    seen = mix(seen, seen * (0.92 + uCol * 0.12), 0.6);
    float s = m * uShimmer;
    col = mix(col, seen, s);
    col += uCol * smoothstep(0.05, 0.6, mg) * 0.45 * uShimmer * (0.5 + 0.5 * noise(q * 40.0 + uTime * 3.0));
  }

  // Teleport: energy charging over the body, then the flash and a light column.
  if (uCharge > 0.001) {
    float crackle = 0.55 + 0.45 * noise(q * asp * 50.0 + uTime * 12.0);
    col += uCol * (smoothstep(0.05, 0.6, mg) * 0.9 + m * 0.25) * uCharge * crackle * (1.0 - h);
    col = mix(col, col * (1.0 + uCol * 0.6), m * uCharge * 0.5);
  }
  if (uFlash > 0.001) {
    float body = smoothstep(0.1, 0.6, m);
    col = mix(col, vec3(1.0) * 0.6 + uCol * 0.8, body * uFlash * 0.85);
    float beam = exp(-abs((q.x - cen.x) * uAspect) * 30.0) * smoothstep(uCentroid.z - 0.25, uCentroid.z + 0.1, q.y);
    col += (uCol * 0.8 + 0.4) * beam * uFlash * 1.3;
    float halo = exp(-length((q - cen) * asp) * 4.0);
    col += uCol * halo * uFlash * 0.6;
  }

  // Speed trails: the ghosts left behind, outside the body.
  if (uTrail > 0.001) {
    vec4 a = texture2D(uAcc, uv);
    float ga = a.a * (1.0 - smoothstep(0.2, 0.6, m)) * uTrail;
    vec3 ghost = toD(a.rgb);
    if (uTrailStyle < 0.5) {
      col = mix(col, mix(ghost, ghost * uTrailCol * 1.4, 0.35), ga * 0.75);
    } else {
      col = mix(col, ghost * (0.6 + uTrailCol * 0.6), ga * 0.55);
      float ae = 0.006;
      float eg = abs(texture2D(uAcc, uv + vec2(ae, 0.0)).a - texture2D(uAcc, uv - vec2(ae, 0.0)).a) + abs(texture2D(uAcc, uv + vec2(0.0, ae)).a - texture2D(uAcc, uv - vec2(0.0, ae)).a);
      float bolt = smoothstep(0.6, 0.95, noise(q * asp * 70.0 + uTime * 25.0)) * clamp(eg * 2.0, 0.0, 1.0);
      col += uTrailCol * (bolt + ga * 0.25) * uTrail * 1.4;
      col += uTrailCol * smoothstep(0.05, 0.6, mg) * 0.5 * uTrail;
    }
  }

  // Portal: a ring of sparks opening onto another world.
  if (uPortal > 0.001) {
    vec2 pq = uPortalF0 > 0.5 ? toF0(q) : q;
    vec2 d = (pq - uPortalP.xy) * vec2(uAspect * 1.25, 1.0);
    float r = uPortalP.z * uPortal;
    float dl = length(d);
    float ang = atan(d.y, d.x);
    vec3 pc = col;
    if (dl < r) {
      float k = dl / max(r, 1e-4);
      float sw = (1.0 - k) * 2.6 + uTime * 0.5;
      vec2 rd = vec2(cos(ang + sw), sin(ang + sw)) * k * 0.5;
      vec3 world = uHasWorld > 0.5 ? texture2D(uWorld, vec2(0.5) + rd * vec2(1.0, -1.0)).rgb
                                   : mix(vec3(0.02, 0.03, 0.06), uPortalCol * 0.5, fbm(rd * 6.0 + uTime * 0.3));
      world *= 1.0 - 0.45 * smoothstep(0.6, 1.0, k);
      pc = world;
    } else {
      vec2 off = normalize(d + 1e-5) * exp(-(dl - r) * 14.0) * 0.02 * uPortal;
      pc = src(uv - vec2(off.x, -off.y) / vec2(uAspect * 1.25, 1.0));
    }
    float ringW = 0.012 + 0.01 * noise(vec2(ang * 8.0, uTime * 4.0));
    float ring = exp(-pow((dl - r) / ringW, 2.0));
    float sparks = step(0.93, hash(vec2(floor(ang * 90.0 / 6.2832 * 4.0), floor(uTime * 24.0)))) * exp(-max(0.0, dl - r) * 30.0) * step(r * 0.96, dl);
    pc += uPortalCol * (ring * 2.4 + sparks * 1.8) * uPortal;
    pc += uPortalCol * exp(-abs(dl - r) * 12.0) * 0.35 * uPortal;
    float front = uFront * smoothstep(0.3, 0.7, m);
    col = mix(pc, col, front);
  }

  // Preview: show what the AI (and your touch-ups) selected.
  if (uShow > 0.5) col = mix(col, vec3(0.25, 0.6, 1.0), 0.45 * m);
  gl_FragColor = vec4(fromD(clamp(col, 0.0, 4.0)), 1.0);
}
"""
}
