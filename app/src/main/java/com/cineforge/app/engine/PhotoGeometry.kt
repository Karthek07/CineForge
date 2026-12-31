package com.cineforge.app.engine

import com.cineforge.app.safeIn
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Photo crop / rotate / flip / straighten, from the photo clip's [ClipTransform]:
 * quarter turns + flipH (orientation), straighten (degrees, auto-zoom so no empty corners), then the
 * crop rectangle cropX0..cropX1 × cropY0..cropY1 (0..1 of the oriented, straightened picture).
 */
object PhotoGeometry {
    fun isIdentity(t: ClipTransform, crop: Boolean = true): Boolean =
        t.quarter % 4 == 0 && !t.flipH && abs(t.straighten) < 0.01f &&
            (!crop || (t.cropX0 <= 0.0001f && t.cropY0 <= 0.0001f && t.cropX1 >= 0.9999f && t.cropY1 >= 0.9999f))

    /** Size of the oriented picture (before the crop). */
    fun orientedSize(t: ClipTransform, w: Int, h: Int): Pair<Int, Int> = if ((t.quarter % 4 + 4) % 2 == 1) h to w else w to h

    /** Output size and the matrix that draws the source into it. */
    fun plan(t: ClipTransform, w: Int, h: Int, crop: Boolean = true): Triple<Int, Int, Matrix> {
        val (ow, oh) = orientedSize(t, w, h)
        val m = Matrix()
        if (t.flipH) m.postScale(-1f, 1f, w / 2f, h / 2f)
        m.postRotate(90f * ((t.quarter % 4 + 4) % 4))
        val r = RectF(0f, 0f, w.toFloat(), h.toFloat()); m.mapRect(r)
        m.postTranslate(-r.left, -r.top)
        val th = Math.toRadians(t.straighten.toDouble())
        if (abs(t.straighten) > 0.01f) {
            val c = abs(cos(th)); val s = abs(sin(th))
            val z = max((ow * c + oh * s) / ow, (ow * s + oh * c) / oh).toFloat()
            m.postScale(z, z, ow / 2f, oh / 2f)
            m.postRotate(t.straighten, ow / 2f, oh / 2f)
        }
        if (!crop) return Triple(ow, oh, m)
        val x0 = t.cropX0.coerceIn(0f, 0.98f); val y0 = t.cropY0.coerceIn(0f, 0.98f)
        val x1 = t.cropX1.safeIn(x0 + 0.01f, 1f); val y1 = t.cropY1.safeIn(y0 + 0.01f, 1f)
        m.postTranslate(-x0 * ow, -y0 * oh)
        return Triple(((x1 - x0) * ow).roundToInt().coerceAtLeast(1), ((y1 - y0) * oh).roundToInt().coerceAtLeast(1), m)
    }

    /** The transformed picture (a new bitmap), or [src] itself when nothing changes. */
    fun apply(src: Bitmap, t: ClipTransform, crop: Boolean = true): Bitmap {
        if (isIdentity(t, crop)) return src
        val (w, h, m) = plan(t, src.width, src.height, crop)
        val out = Bitmap.createBitmap(w, h, if (src.config == Bitmap.Config.RGBA_F16) Bitmap.Config.RGBA_F16 else Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return out
    }
}
