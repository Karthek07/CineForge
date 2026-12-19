package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.media.FaceDetector
import android.net.Uri
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max

/**
 * Finds the subject of a frame for auto-reframing: faces first (Android's face detector), else a
 * spectral-residual saliency map (Hou & Zhang): the parts of the image that stand out from its
 * own average spectrum, which is where the eye goes. Returns the subject centre and an approximate
 * height, as fractions of the display-oriented source frame.
 */
object SubjectFinder {

    data class Subject(val x: Float, val y: Float, val h: Float, val kind: String)

    fun find(context: Context, uri: Uri, isImage: Boolean, srcUs: Long): Subject? {
        check(OpenCVLoader.initLocal()) { "OpenCV failed to load" }
        val bgr = grabColor(context, uri, isImage, srcUs) ?: return null
        try {
            faces(bgr)?.let { return it }
            // No face (filmed from behind or the side, or too small): find the body instead.
            people(bgr)?.let { return it }
            return saliency(bgr)
        } finally {
            bgr.release()
        }
    }

    private fun grabColor(context: Context, uri: Uri, isImage: Boolean, srcUs: Long): Mat? {
        if (isImage) {
            val src = android.graphics.ImageDecoder.createSource(context.contentResolver, uri)
            val bmp = runCatching {
                android.graphics.ImageDecoder.decodeBitmap(src) { dec, info, _ ->
                    val s = 960f / max(info.size.width, info.size.height)
                    if (s < 1f) dec.setTargetSize((info.size.width * s).toInt().coerceAtLeast(2), (info.size.height * s).toInt().coerceAtLeast(2))
                    dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                }.copy(Bitmap.Config.ARGB_8888, false)
            }.getOrNull() ?: return null
            val rgba = Mat(); Utils.bitmapToMat(bmp, rgba)
            val out = Mat(); Imgproc.cvtColor(rgba, out, Imgproc.COLOR_RGBA2BGR); rgba.release()
            return out
        }
        var out: Mat? = null
        try {
            VideoFrames.decode(context, uri, srcUs, srcUs + 60_000, 960, color = true, isCancelled = { out != null }) { _, f ->
                if (out == null) out = f else f.release()
            }
        } catch (e: VideoFrames.Cancelled) {
            // expected
        }
        return out
    }

    private fun faces(bgr: Mat): Subject? {
        val w = bgr.cols() and 1.inv()
        val h = bgr.rows()
        if (w < 16 || h < 16) return null
        val rgba = Mat(); Imgproc.cvtColor(bgr, rgba, Imgproc.COLOR_BGR2RGBA)
        val argb = Bitmap.createBitmap(bgr.cols(), h, Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(rgba, argb); rgba.release()
        val bmp565 = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        android.graphics.Canvas(bmp565).drawBitmap(argb, 0f, 0f, null)
        argb.recycle()
        val found = arrayOfNulls<FaceDetector.Face>(6)
        val n = runCatching { FaceDetector(w, h, found.size).findFaces(bmp565, found) }.getOrDefault(0)
        bmp565.recycle()
        val best = found.take(n).filterNotNull().filter { it.confidence() >= 0.3f }.maxByOrNull { it.eyesDistance() } ?: return null
        val p = PointF(); best.getMidPoint(p)
        val eyes = best.eyesDistance()
        // Eyes mid-point; the head is ~3 eye-distances tall, centred a little below the eyes.
        return Subject(p.x / w, (p.y + eyes * 0.35f) / h, (eyes * 3f / h).coerceIn(0.05f, 1f), "face")
    }

    /**
     * People from any side — back shots included — with OpenCV's HOG person detector (Dalal &
     * Triggs, the standard pedestrian SVM). Upscaled to 1280 px wide so a person down to ~18 % of
     * the frame height is found. Returns the head (top of the body box) as the subject point and
     * the head height, so angles frame head-and-shoulders even when the face isn't visible.
     */
    private fun people(bgr: Mat): Subject? = runCatching {
        val scale = 1280.0 / bgr.cols()
        val img = Mat(); Imgproc.resize(bgr, img, Size(1280.0, bgr.rows() * scale), 0.0, 0.0, Imgproc.INTER_LINEAR)
        val hog = org.opencv.objdetect.HOGDescriptor()
        hog.setSVMDetector(org.opencv.objdetect.HOGDescriptor.getDefaultPeopleDetector())
        val rects = org.opencv.core.MatOfRect(); val weights = org.opencv.core.MatOfDouble()
        hog.detectMultiScale(img, rects, weights, 0.0, Size(8.0, 8.0), Size(16.0, 16.0), 1.05, 2.0, false)
        val rs = rects.toArray(); val ws = weights.toArray()
        val W = img.cols().toFloat(); val H = img.rows().toFloat()
        img.release(); rects.release(); weights.release()
        // Strongest confident detection, preferring larger (nearer) people.
        val best = rs.indices.filter { (ws.getOrNull(it) ?: 0.0) > 0.35 }.maxByOrNull { (ws[it] + 0.5) * rs[it].height } ?: return@runCatching null
        val r = rs[best]
        // The detector's box has ~10 % padding; the head is about the top 1/7 of the body.
        val bodyTop = r.y + r.height * 0.1f
        val bodyH = r.height * 0.8f
        Subject((r.x + r.width / 2f) / W, (bodyTop + bodyH * 0.07f) / H, (bodyH / 7f / H).coerceIn(0.03f, 1f), "person")
    }.getOrNull()

    /** Spectral-residual saliency on a 64-px image; centroid of the strongest 8 % of it. */
    private fun saliency(bgr: Mat): Subject? {
        val g = Mat(); Imgproc.cvtColor(bgr, g, Imgproc.COLOR_BGR2GRAY)
        val small = Mat(); Imgproc.resize(g, small, Size(64.0, 64.0), 0.0, 0.0, Imgproc.INTER_AREA); g.release()
        val f = Mat(); small.convertTo(f, CvType.CV_32F, 1.0 / 255); small.release()
        val planes = listOf(f, Mat.zeros(f.size(), CvType.CV_32F))
        val complex = Mat(); Core.merge(planes, complex)
        Core.dft(complex, complex)
        val parts = ArrayList<Mat>(); Core.split(complex, parts)
        val mag = Mat(); val phase = Mat()
        Core.cartToPolar(parts[0], parts[1], mag, phase)
        val logAmp = Mat(); Core.add(mag, org.opencv.core.Scalar(1e-6), mag); Core.log(mag, logAmp)
        val avg = Mat(); Imgproc.blur(logAmp, avg, Size(3.0, 3.0))
        val residual = Mat(); Core.subtract(logAmp, avg, residual)
        val expRes = Mat(); Core.exp(residual, expRes)
        val reN = Mat(); val imN = Mat()
        Core.polarToCart(expRes, phase, reN, imN)
        val back = Mat(); Core.merge(listOf(reN, imN), back)
        Core.idft(back, back, Core.DFT_SCALE)
        val outParts = ArrayList<Mat>(); Core.split(back, outParts)
        val sal = Mat(); Core.magnitude(outParts[0], outParts[1], sal)
        Core.multiply(sal, sal, sal)
        Imgproc.GaussianBlur(sal, sal, Size(0.0, 0.0), 2.5)
        // Mild centre prior: subjects are rarely glued to the edges.
        val data = FloatArray(64 * 64); sal.get(0, 0, data)
        for (y in 0 until 64) for (x in 0 until 64) {
            val dx = (x - 31.5f) / 32f; val dy = (y - 31.5f) / 32f
            data[y * 64 + x] *= (1.0f - 0.35f * (dx * dx + dy * dy)).coerceAtLeast(0.2f)
        }
        listOf(f, planes[1], complex, mag, phase, logAmp, avg, residual, expRes, reN, imN, back, sal).forEach { it.release() }
        parts.forEach { it.release() }; outParts.forEach { it.release() }
        val sorted = data.sortedArray()
        val thr = sorted[(sorted.size * 0.92).toInt()]
        var sx = 0.0; var sy = 0.0; var sw = 0.0; var minY = 64; var maxY = 0
        for (y in 0 until 64) for (x in 0 until 64) {
            val v = data[y * 64 + x]
            if (v >= thr) { sx += x * v.toDouble(); sy += y * v.toDouble(); sw += v; minY = minOf(minY, y); maxY = maxOf(maxY, y) }
        }
        if (sw <= 0) return null
        return Subject(((sx / sw + 0.5) / 64).toFloat(), ((sy / sw + 0.5) / 64).toFloat(), ((maxY - minY + 1) / 64f).coerceIn(0.1f, 1f), "saliency")
    }
}
