package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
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
 * AI masks, all on the phone and free (Google ML Kit + OpenCV): the main subject(s), one object
 * you tap, people, and the sky. Results are coverage maps (0..1) the size of the input picture.
 * Call off the main thread.
 */
object AiMasks {
    class Coverage(val w: Int, val h: Int, val v: FloatArray)

    class Subjects(val all: Coverage, val parts: List<Part>)
    class Part(val x: Int, val y: Int, val w: Int, val h: Int, val v: FloatArray) {
        fun at(px: Int, py: Int): Float = if (px < x || py < y || px >= x + w || py >= y + h) 0f else v[(py - y) * w + (px - x)]
    }

    private fun subjectClient() = SubjectSegmentation.getClient(
        SubjectSegmenterOptions.Builder()
            .enableForegroundConfidenceMask()
            .enableMultipleSubjects(SubjectSegmenterOptions.SubjectResultOptions.Builder().enableConfidenceMask().build())
            .build(),
    )

    /** Every subject in the picture: their union, and each one on its own (for "tap an object"). */
    fun subjects(ctx: Context, bmp: Bitmap): Subjects {
        if (com.cineforge.app.NativeGuard.disabled("subject")) return Subjects(Coverage(bmp.width, bmp.height, FloatArray(bmp.width * bmp.height)), emptyList())
        return com.cineforge.app.NativeGuard.run("subject") { subjectsStill(ctx, bmp) }
    }

    private fun subjectsStill(ctx: Context, bmp: Bitmap): Subjects {
        val seg = subjectClient()
        try {
            // The model comes with Google Play services: make sure it's on the phone (first use downloads it once).
            runCatching {
                Tasks.await(ModuleInstall.getClient(ctx).installModules(ModuleInstallRequest.newBuilder().addApi(seg).build()), 120, TimeUnit.SECONDS)
            }
            val r = Tasks.await(seg.process(InputImage.fromBitmap(bmp, 0)), 60, TimeUnit.SECONDS)
            val w = bmp.width; val h = bmp.height
            val fg = FloatArray(w * h)
            r.foregroundConfidenceMask?.let { b -> b.rewind(); b.get(fg, 0, min(fg.size, b.remaining())) }
            val parts = r.subjects.mapNotNull { s ->
                val m = s.confidenceMask ?: return@mapNotNull null
                val v = FloatArray(s.width * s.height)
                m.rewind(); m.get(v, 0, min(v.size, m.remaining()))
                Part(s.startX, s.startY, s.width, s.height, v)
            }
            return Subjects(Coverage(w, h, fg), parts)
        } finally {
            seg.close()
        }
    }

    private val shared by lazy { subjectClient() }
    @Volatile private var installed = false

    /** Same as [subjects] with a client kept open (videos call this every frame). */
    fun subjectsShared(ctx: Context, bmp: Bitmap): Subjects {
        // ML Kit subject segmentation crashed natively on this phone before: use the people model instead.
        if (com.cineforge.app.NativeGuard.disabled("subject")) return subjectsFallback(bmp)
        return com.cineforge.app.NativeGuard.run("subject") { subjectsMlKit(ctx, bmp) }
    }

    private fun subjectsFallback(bmp: Bitmap): Subjects {
        val cov = people(bmp)
        val w = cov.w; val h = cov.h
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (y in 0 until h) for (x in 0 until w) if (cov.v[y * w + x] > 0.3f) { if (x < x0) x0 = x; if (y < y0) y0 = y; if (x > x1) x1 = x; if (y > y1) y1 = y }
        val parts = if (x1 < 0) emptyList() else {
            val pw = x1 - x0 + 1; val ph = y1 - y0 + 1
            listOf(Part(x0, y0, pw, ph, FloatArray(pw * ph) { i -> cov.v[(y0 + i / pw) * w + x0 + i % pw] }))
        }
        return Subjects(cov, parts)
    }

    private fun subjectsMlKit(ctx: Context, bmp: Bitmap): Subjects {
        val seg = shared
        if (!installed) {
            runCatching { Tasks.await(ModuleInstall.getClient(ctx).installModules(ModuleInstallRequest.newBuilder().addApi(seg).build()), 120, TimeUnit.SECONDS) }
            installed = true
        }
        val r = Tasks.await(seg.process(InputImage.fromBitmap(bmp, 0)), 20, TimeUnit.SECONDS)
        val w = bmp.width; val h = bmp.height
        val fg = FloatArray(w * h)
        r.foregroundConfidenceMask?.let { b -> b.rewind(); b.get(fg, 0, min(fg.size, b.remaining())) }
        val parts = r.subjects.mapNotNull { s ->
            val m = s.confidenceMask ?: return@mapNotNull null
            val v = FloatArray(s.width * s.height)
            m.rewind(); m.get(v, 0, min(v.size, m.remaining()))
            Part(s.startX, s.startY, s.width, s.height, v)
        }
        return Subjects(Coverage(w, h, fg), parts)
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
