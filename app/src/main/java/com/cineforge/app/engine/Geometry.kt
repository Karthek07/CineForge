package com.cineforge.app.engine

import com.cineforge.app.safeIn
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Picture geometry of the crop editor: orientation (quarter turns + mirror), straighten and
 * keystone as one projective warp, and the auto-filling crop box. Shared by the GPU effect (which
 * folds everything into one 3×3 homography from output pixels to source pixels, so the picture is
 * still resampled once, straight from the decoded frame) and by the on-preview editor.
 *
 * Spaces (all in pixels, y down):
 *  - source: the decoded frame, origin top-left;
 *  - oriented: source centred, turned and mirrored (oW × oH);
 *  - warped (u): oriented after straighten + keystone. The crop box lives here; its fractions are
 *    relative to the oriented frame box [−oW/2, oW/2] × [−oH/2, oH/2];
 *  - picture: the crop box, origin at its top-left (picW × picH). This is what gets placed in the
 *    movie frame by position / scale / rotation.
 */
object Geometry {

    /** How much of the preview the whole picture uses while the crop editor is open. */
    const val EDIT_ZOOM = 0.84f
    const val MAX_STRAIGHTEN = 45f
    const val MAX_PERSP = 30f

    fun quarter(t: ClipTransform) = ((t.quarter % 4) + 4) % 4

    fun orientedSize(t: ClipTransform, w: Float, h: Float): Pair<Float, Float> =
        if (quarter(t) % 2 == 1) h to w else w to h

    // ------------------------------------------------------------ 3×3 helpers (row-major)

    fun mul(a: DoubleArray, b: DoubleArray): DoubleArray {
        val r = DoubleArray(9)
        for (i in 0 until 3) for (j in 0 until 3) {
            r[i * 3 + j] = a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j]
        }
        return r
    }

    fun inv(m: DoubleArray): DoubleArray {
        val a = m[0]; val b = m[1]; val c = m[2]
        val d = m[3]; val e = m[4]; val f = m[5]
        val g = m[6]; val h = m[7]; val i = m[8]
        val A = e * i - f * h; val B = -(d * i - f * g); val C = d * h - e * g
        val det = a * A + b * B + c * C
        val k = if (abs(det) < 1e-300) 0.0 else 1.0 / det
        return doubleArrayOf(
            A * k, -(b * i - c * h) * k, (b * f - c * e) * k,
            B * k, (a * i - c * g) * k, -(a * f - c * d) * k,
            C * k, -(a * h - b * g) * k, (a * e - b * d) * k,
        )
    }

    fun apply(m: DoubleArray, x: Double, y: Double): DoubleArray {
        val w = m[6] * x + m[7] * y + m[8]
        return doubleArrayOf((m[0] * x + m[1] * y + m[2]) / w, (m[3] * x + m[4] * y + m[5]) / w)
    }

    fun affine(a: Double, b: Double, c: Double, d: Double, tx: Double, ty: Double) =
        doubleArrayOf(a, b, tx, c, d, ty, 0.0, 0.0, 1.0)

    // ------------------------------------------------------------ the warp

    /** Centred source → oriented: quarter turns clockwise, then mirror (on screen axes). */
    fun orient(t: ClipTransform): DoubleArray {
        // One clockwise quarter turn (y down): (x, y) → (−y, x).
        var a = 1.0; var b = 0.0; var c = 0.0; var d = 1.0
        repeat(quarter(t)) {
            val na = -c; val nb = -d; val nc = a; val nd = b
            a = na; b = nb; c = nc; d = nd
        }
        if (t.mirrorH) { a = -a; b = -b }
        if (t.mirrorV) { c = -c; d = -d }
        return affine(a, b, c, d, 0.0, 0.0)
    }

    /**
     * Oriented → warped. A virtual camera turn: the picture is levelled (roll), then turned about
     * the vertical axis (horizontal keystone) and the horizontal axis (vertical keystone) and
     * re-projected with a ~72° field of view (phone main camera), with the centre kept in place.
     * Straight lines stay straight, so a leaning building becomes upright, not bent.
     */
    fun warp(t: ClipTransform, oW: Float, oH: Float): DoubleArray {
        val f = 0.6 * hypot(oW.toDouble(), oH.toDouble())
        val r = Math.toRadians(t.straighten.toDouble())
        val cr = cos(r); val sr = sin(r)
        val al = Math.toRadians(t.perspH.toDouble())
        val be = Math.toRadians(t.perspV.toDouble())
        val ry = doubleArrayOf(cos(al), 0.0, sin(al), 0.0, 1.0, 0.0, -sin(al), 0.0, cos(al))
        val rx = doubleArrayOf(1.0, 0.0, 0.0, 0.0, cos(be), -sin(be), 0.0, sin(be), cos(be))
        val p = mul(rx, ry)
        val d = doubleArrayOf(cr, -sr, 0.0, sr, cr, 0.0, 0.0, 0.0, f)
        val u0x = f * p[2] / p[8]
        val u0y = f * p[5] / p[8]
        val tk = doubleArrayOf(f, 0.0, -u0x, 0.0, f, -u0y, 0.0, 0.0, 1.0) // translate ∘ diag(f, f, 1)
        return mul(tk, mul(p, d))
    }

    /** Corners of the warped picture (TL, TR, BR, BL) as x, y pairs, warped pixels. */
    fun quad(t: ClipTransform, oW: Float, oH: Float): DoubleArray {
        val h = warp(t, oW, oH)
        val out = DoubleArray(8)
        val xs = doubleArrayOf(-0.5, 0.5, 0.5, -0.5)
        val ys = doubleArrayOf(-0.5, -0.5, 0.5, 0.5)
        for (k in 0 until 4) {
            val p = apply(h, xs[k] * oW, ys[k] * oH)
            out[k * 2] = p[0]; out[k * 2 + 1] = p[1]
        }
        return out
    }

    /** The user's crop box in warped pixels: x0, y0, x1, y1. */
    fun userRect(t: ClipTransform, oW: Float, oH: Float): DoubleArray {
        val x0 = min(t.cropX0, t.cropX1 - 0.01f).toDouble()
        val y0 = min(t.cropY0, t.cropY1 - 0.01f).toDouble()
        return doubleArrayOf((x0 - 0.5) * oW, (y0 - 0.5) * oH, (t.cropX1 - 0.5) * oW, (t.cropY1 - 0.5) * oH)
    }

    // ------------------------------------------------------------ fitting the box in the picture

    /** Signed distance-like test: ≥ 0 when (x, y) is inside the convex quad (pixels, any winding). */
    private fun insideMargin(q: DoubleArray, x: Double, y: Double): Double {
        var cx = 0.0; var cy = 0.0
        for (k in 0 until 4) { cx += q[k * 2]; cy += q[k * 2 + 1] }
        cx /= 4; cy /= 4
        var m = Double.MAX_VALUE
        for (k in 0 until 4) {
            val ax = q[k * 2]; val ay = q[k * 2 + 1]
            val bx = q[(k + 1) % 4 * 2]; val by = q[(k + 1) % 4 * 2 + 1]
            var nx = -(by - ay); var ny = bx - ax
            val len = hypot(nx, ny).coerceAtLeast(1e-9)
            nx /= len; ny /= len
            if (nx * (cx - ax) + ny * (cy - ay) < 0) { nx = -nx; ny = -ny }
            m = min(m, nx * (x - ax) + ny * (y - ay))
        }
        return m
    }

    fun rectInside(q: DoubleArray, r: DoubleArray, tol: Double = 0.75): Boolean =
        insideMargin(q, r[0], r[1]) >= -tol && insideMargin(q, r[2], r[1]) >= -tol &&
            insideMargin(q, r[2], r[3]) >= -tol && insideMargin(q, r[0], r[3]) >= -tol

    /** Largest s ≤ 1 so the box scaled by s about its centre fits in the quad. */
    private fun maxScale(q: DoubleArray, cx: Double, cy: Double, hw: Double, hh: Double): Double {
        var qx = 0.0; var qy = 0.0
        for (k in 0 until 4) { qx += q[k * 2]; qy += q[k * 2 + 1] }
        qx /= 4; qy /= 4
        var s = 1.0
        val vx = doubleArrayOf(-hw, hw, hw, -hw)
        val vy = doubleArrayOf(-hh, -hh, hh, hh)
        for (k in 0 until 4) {
            val ax = q[k * 2]; val ay = q[k * 2 + 1]
            val bx = q[(k + 1) % 4 * 2]; val by = q[(k + 1) % 4 * 2 + 1]
            var nx = -(by - ay); var ny = bx - ax
            if (nx * (qx - ax) + ny * (qy - ay) < 0) { nx = -nx; ny = -ny }
            val base = nx * (cx - ax) + ny * (cy - ay)
            for (j in 0 until 4) {
                val dn = nx * vx[j] + ny * vy[j]
                if (dn < 0) s = min(s, base / -dn)
            }
        }
        return s.coerceIn(0.0, 1.0)
    }

    /**
     * The crop box actually used for a frame. With auto-fill the user's box is shrunk about its
     * centre (shape kept) until it fits in the warped picture, and moved inwards if its centre
     * left the picture, so the corners never show empty space, even mid-keyframe.
     */
    fun effectiveRect(t: ClipTransform, oW: Float, oH: Float): DoubleArray {
        val r = userRect(t, oW, oH)
        if (!t.autoFill) return r
        val noWarp = t.straighten == 0f && t.perspH == 0f && t.perspV == 0f
        if (noWarp) return r
        val q = quad(t, oW, oH)
        var cx = (r[0] + r[2]) / 2
        var cy = (r[1] + r[3]) / 2
        val hw = (r[2] - r[0]) / 2
        val hh = (r[3] - r[1]) / 2
        if (insideMargin(q, cx, cy) < 1.0) {
            var qx = 0.0; var qy = 0.0
            for (k in 0 until 4) { qx += q[k * 2]; qy += q[k * 2 + 1] }
            qx /= 4; qy /= 4
            var lo = 0.0; var hi = 1.0
            repeat(24) {
                val m = (lo + hi) / 2
                if (insideMargin(q, cx + (qx - cx) * m, cy + (qy - cy) * m) >= 1.0) hi = m else lo = m
            }
            cx += (qx - cx) * hi; cy += (qy - cy) * hi
        }
        val s = maxScale(q, cx, cy, hw, hh).coerceAtLeast(0.02)
        return doubleArrayOf(cx - hw * s, cy - hh * s, cx + hw * s, cy + hh * s)
    }

    /**
     * Moves a crop box from [from] (valid) towards [to] as far as it stays inside the picture
     * (used while dragging a corner or edge, so the box stops at the picture's edge).
     */
    fun constrainMove(t: ClipTransform, oW: Float, oH: Float, from: DoubleArray, to: DoubleArray): DoubleArray {
        val q = quad(t, oW, oH)
        if (rectInside(q, to)) return to
        var lo = 0.0; var hi = 1.0
        fun at(m: Double) = DoubleArray(4) { from[it] + (to[it] - from[it]) * m }
        if (!rectInside(q, from)) return to
        repeat(22) {
            val m = (lo + hi) / 2
            if (rectInside(q, at(m))) lo = m else hi = m
        }
        return at(lo)
    }

    /** Warped-pixel box → stored fractions. */
    fun toFractions(r: DoubleArray, oW: Float, oH: Float): FloatArray = floatArrayOf(
        (r[0] / oW + 0.5).toFloat(), (r[1] / oH + 0.5).toFloat(), (r[2] / oW + 0.5).toFloat(), (r[3] / oH + 0.5).toFloat(),
    )

    /**
     * Picture pixels (origin at the crop box's top-left) → source pixels, through the inverse warp
     * and orientation. [rect] is the crop box in warped pixels.
     */
    fun pictureToSource(t: ClipTransform, srcW: Float, srcH: Float, rect: DoubleArray): DoubleArray {
        val (oW, oH) = orientedSize(t, srcW, srcH)
        val hInv = inv(warp(t, oW, oH))
        val oInv = inv(orient(t))
        val toCentre = affine(1.0, 0.0, 0.0, 1.0, srcW / 2.0, srcH / 2.0)
        val pic = affine(1.0, 0.0, 0.0, 1.0, rect[0], rect[1])
        return mul(toCentre, mul(oInv, mul(hInv, pic)))
    }

    // ------------------------------------------------------------ editor operations

    /** Turns the picture 90° clockwise, carrying the crop box and keystone with it. */
    fun rotateCw(t: ClipTransform): ClipTransform = t.copy(
        quarter = (quarter(t) + 1) % 4,
        perspH = t.perspV, perspV = -t.perspH,
        cropX0 = 1f - t.cropY1, cropX1 = 1f - t.cropY0, cropY0 = t.cropX0, cropY1 = t.cropX1,
        cropAspect = if (t.cropAspect > 0f) 1f / t.cropAspect else 0f,
    )

    /** Mirrors the finished picture left↔right (the warp is mirrored too, so it looks identical, flipped). */
    fun mirrorX(t: ClipTransform): ClipTransform = t.copy(
        mirrorH = !t.mirrorH, straighten = -t.straighten, perspH = -t.perspH,
        cropX0 = 1f - t.cropX1, cropX1 = 1f - t.cropX0,
    )

    fun mirrorY(t: ClipTransform): ClipTransform = t.copy(
        mirrorV = !t.mirrorV, straighten = -t.straighten, perspV = -t.perspV,
        cropY0 = 1f - t.cropY1, cropY1 = 1f - t.cropY0,
    )

    /**
     * The biggest box of shape [aspect] (picture width / height, 0 = free → whole picture) centred
     * on the current box's centre, as fractions.
     */
    fun boxForAspect(t: ClipTransform, oW: Float, oH: Float, aspect: Float): FloatArray {
        if (aspect <= 0f) return floatArrayOf(0f, 0f, 1f, 1f)
        val frameAspect = oW / oH
        val (fw, fh) = if (aspect > frameAspect) 1f to frameAspect / aspect else aspect / frameAspect to 1f
        val cx = ((t.cropX0 + t.cropX1) / 2f).safeIn(fw / 2f, 1f - fw / 2f)
        val cy = ((t.cropY0 + t.cropY1) / 2f).safeIn(fh / 2f, 1f - fh / 2f)
        return floatArrayOf(cx - fw / 2f, cy - fh / 2f, cx + fw / 2f, cy + fh / 2f)
    }

    /** Picture size (pixels) of the crop box used for a frame. */
    fun pictureSize(t: ClipTransform, srcW: Float, srcH: Float): Pair<Float, Float> {
        val (oW, oH) = orientedSize(t, srcW, srcH)
        val r = effectiveRect(t, oW, oH)
        return max(1.0, r[2] - r[0]).toFloat() to max(1.0, r[3] - r[1]).toFloat()
    }
}
