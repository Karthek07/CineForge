package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * AI masks, all on the phone and free: the main subject(s), one object
 * you tap, people, and the sky. Results are coverage maps (0..1) the size of the input picture.
 * Call off the main thread.
 */
object AiMasks {
    class Coverage(val w: Int, val h: Int, val v: FloatArray)

    class Subjects(val all: Coverage, val parts: List<Part>)
    class Part(val x: Int, val y: Int, val w: Int, val h: Int, val v: FloatArray) {
        fun at(px: Int, py: Int): Float = if (px < x || py < y || px >= x + w || py >= y + h) 0f else v[(py - y) * w + (px - x)]
    }

    /** The main subject(s) of the picture: their union, and each separate piece on its own (for "tap an object"). */
    fun subjects(ctx: Context, bmp: Bitmap): Subjects {
        val cov = if (Salient.available(ctx)) Salient.find(ctx, bmp) else people(bmp)
        org.opencv.android.OpenCVLoader.initLocal()
        val w = cov.w; val h = cov.h
        val bin = Mat(h, w, CvType.CV_8UC1); bin.put(0, 0, ByteArray(w * h) { if (cov.v[it] > 0.4f) 1 else 0 })
        val lab = Mat(); val stats = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(bin, lab, stats, cen, 8, CvType.CV_32S)
        val labels = IntArray(w * h); lab.get(0, 0, labels)
        val st = IntArray(n * 5); stats.get(0, 0, st)
        val parts = (1 until n).filter { st[it * 5 + 4] > w * h / 500 }.sortedByDescending { st[it * 5 + 4] }.take(12).map { k ->
            val x0 = st[k * 5]; val y0 = st[k * 5 + 1]; val pw = st[k * 5 + 2]; val ph = st[k * 5 + 3]
            Part(x0, y0, pw, ph, FloatArray(pw * ph) { i -> val p = (y0 + i / pw) * w + x0 + i % pw; if (labels[p] == k) cov.v[p] else 0f })
        }
        listOf(bin, lab, stats, cen).forEach { it.release() }
        return Subjects(cov, parts)
    }

    /** The subject under (px, py) in picture pixels, or the nearest one. */
    fun objectAt(s: Subjects, px: Int, py: Int): Coverage? {
        if (s.parts.isEmpty()) return null
        val best = s.parts.maxByOrNull { it.at(px, py) }?.takeIf { it.at(px, py) > 0.3f }
            ?: s.parts.minByOrNull { p ->
                val cx = p.x + p.w / 2f; val cy = p.y + p.h / 2f
                (cx - px) * (cx - px) + (cy - py) * (cy - py)
            } ?: return null
        val w = s.all.w; val h = s.all.h
        val v = FloatArray(w * h)
        for (y in 0 until best.h) for (x in 0 until best.w) {
            val gx = best.x + x; val gy = best.y + y
            if (gx in 0 until w && gy in 0 until h) v[gy * w + gx] = best.v[y * best.w + x]
        }
        return Coverage(w, h, v)
    }

    /** People (bodies, hair, clothes). */
    fun people(bmp: Bitmap): Coverage {
        val seg = Segmentation.getClient(
            SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).enableRawSizeMask().build(),
        )
        try {
            val r = Tasks.await(seg.process(InputImage.fromBitmap(bmp, 0)), 60, TimeUnit.SECONDS)
            val mw = r.width; val mh = r.height
            val v = FloatArray(mw * mh)
            r.buffer.rewind(); r.buffer.asFloatBuffer().get(v)
            return if (mw == bmp.width && mh == bmp.height) Coverage(mw, mh, v) else resize(Coverage(mw, mh, v), bmp.width, bmp.height)
        } finally {
            seg.close()
        }
    }

    /**
     * Sky-coloured pixels (blue, bright overcast, sunset) connected to the top of the picture. Only a hint of
     * where the sky may be: [Select.sky] finds the real shape.
     */
    fun skyLikelihood(bmp: Bitmap, subject: Coverage? = null): Coverage {
        org.opencv.android.OpenCVLoader.initLocal()
        val w = bmp.width; val h = bmp.height
        val rgba = Mat(); org.opencv.android.Utils.bitmapToMat(bmp, rgba)
        val rgb = Mat(); Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
        val hsv = Mat(); Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV_FULL)
        val px = ByteArray(w * h * 3); hsv.get(0, 0, px)
        val like = FloatArray(w * h)
        for (i in 0 until w * h) {
            val hu = (px[i * 3].toInt() and 255) / 255f
            val s = (px[i * 3 + 1].toInt() and 255) / 255f
            val v = (px[i * 3 + 2].toInt() and 255) / 255f
            var dh = kotlin.math.abs(hu - 0.585f); dh = min(dh, 1f - dh)
            val blue = (1f - smooth(0.06f, 0.14f, dh)) * smooth(0.08f, 0.25f, s) * smooth(0.25f, 0.5f, v)
            val bright = smooth(0.62f, 0.85f, v) * (1f - smooth(0.25f, 0.45f, s))
            // Sunset skies: warm, bright, smooth
            val warm = smooth(0.55f, 0.8f, v) * (1f - smooth(0.15f, 0.22f, min(hu, 1f - hu) * 2f))
            like[i] = max(max(blue, bright), warm * 0.8f)
        }
        // Keep only what is connected to the top edge.
        val bin = Mat(h, w, CvType.CV_8UC1)
        bin.put(0, 0, ByteArray(w * h) { if (like[it] > 0.45f) 1 else 0 })
        val lab = Mat(); val n = Imgproc.connectedComponents(bin, lab, 8, CvType.CV_32S)
        val labels = IntArray(w * h); lab.get(0, 0, labels)
        val top = BooleanArray(n)
        for (x in 0 until w) for (y in 0 until max(1, h / 40)) top[labels[y * w + x]] = true
        top[0] = false
        val v = FloatArray(w * h) { i -> if (top[labels[i]]) like[i] else 0f }
        // Edge-aware smoothing (joint bilateral on the picture's luminance keeps the horizon crisp).
        val m = Mat(h, w, CvType.CV_32FC1); m.put(0, 0, v)
        val sm = Mat(); Imgproc.GaussianBlur(m, sm, Size(0.0, 0.0), max(1.0, w / 400.0))
        val out = FloatArray(w * h); sm.get(0, 0, out)
        for (i in out.indices) out[i] = max(out[i], v[i]).coerceIn(0f, 1f)
        if (subject != null && subject.w == w && subject.h == h) for (i in out.indices) out[i] *= 1f - subject.v[i]
        listOf(rgba, rgb, hsv, bin, lab, m, sm).forEach { it.release() }
        return Coverage(w, h, out)
    }

    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun resize(c: Coverage, w: Int, h: Int): Coverage {
        org.opencv.android.OpenCVLoader.initLocal()
        val m = Mat(c.h, c.w, CvType.CV_32FC1); m.put(0, 0, c.v)
        val r = Mat(); Imgproc.resize(m, r, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
        val v = FloatArray(w * h); r.get(0, 0, v)
        m.release(); r.release()
        return Coverage(w, h, v)
    }

    /** Writes a coverage as the mask's raster (RASTER_SIZE², grey PNG, frame space). */
    fun save(c: Coverage, file: File) {
        val n = RASTER_SIZE
        val r = resize(c, n, n)
        val px = IntArray(n * n) { i -> val g = (r.v[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt(); (0xFF shl 24) or (g shl 16) or (g shl 8) or g }
        val b = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
        file.parentFile?.mkdirs()
        file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        b.recycle()
    }

    @Suppress("unused")
    private fun touch() = Core.VERSION
}
