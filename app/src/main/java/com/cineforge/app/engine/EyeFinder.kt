package com.cineforge.app.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A picture as plain bytes, blue green red, first row on top. */
class EyePic(val w: Int, val h: Int, val b: ByteArray)

/** One eye in a picture (pixels of that picture). */
class EyeSpot(
    /** The corners: [ax],[ay] on the left of the picture, [bx],[by] on the right. */
    val ax: Float, val ay: Float, val bx: Float, val by: Float,
    /** The iris. */
    val cx: Float, val cy: Float, val r: Float,
    /** How far the lids are apart, as a share of the distance between the corners (closed = 0, normal = 0.3). */
    val open: Float,
    /** The edge of the lids, 16 points: 0 = one corner, 1–7 along the lower lid, 8 = the other corner, 9–15 along the upper lid. */
    val lid: FloatArray,
    /** How sharp the picture is there (a moving head is blurred); only good for comparing pictures of the same eye. */
    val crisp: Float = 0f,
) {
    val wide get() = hypot(bx - ax, by - ay)
    val angle get() = atan2(by - ay, bx - ax)
}

/** A face with both eyes: [left] is the one on the left of the picture. */
class EyeFace(val left: EyeSpot, val right: EyeSpot, val size: Float, val cx: Float, val cy: Float, val sure: Float, val angle: Float)

/**
 * Finds a face, its eyes, the edge of the lids and the iris. Nothing but arithmetic around four small models ([run]: name, input → outputs),
 * so the same code runs on a desk computer for tests. Keep one per clip: it follows the same face from picture to picture.
 */
class EyeFinder(private val run: (String, FloatArray) -> Array<FloatArray>) {
    private class Box(val cx: Float, val cy: Float, val size: Float, val angle: Float, val score: Float)
    private var last: Box? = null; private var since = 0
    fun forget() { last = null; since = 0 }
    /** The face is about here (pixels of the next picture). */
    fun hint(cx: Float, cy: Float, size: Float, angle: Float) { last = Box(cx, cy, size * 1.5f, angle, 1f); since = 0 }

    /** The main face of [p], or null. */
    fun look(p: EyePic): EyeFace? {
        // The face from the picture before is nearly where it was; every second or so look at the whole picture again, for a face that matters more.
        val was = last
        if (was != null && since < 40) { since++; val (f, b) = face(p, was); if (f != null && b != null) { last = b; return f } }
        since = 0
        val all = detect(p); last = null
        val pick = all.sortedByDescending { q -> val near = if (was == null) 0f else 1f - (hypot(q.cx - was.cx, q.cy - was.cy) / was.size).coerceIn(0f, 1f); q.size * (1f + 0.6f * near) * (1f - 0.35f * (hypot(q.cx / p.w - 0.5f, q.cy / p.h - 0.5f)).coerceAtMost(0.7f)) }
        for (b0 in pick.take(3)) {
            val (f0, b1) = face(p, b0); if (f0 == null || b1 == null) continue
            // Once more from its own points: the first box is only roughly right.
            val (f, b) = face(p, b1); if (f != null && b != null) { last = b; return f }
        }
        return null
    }

    // ---- where there are faces -------------------------------------------------------------------------------

    private fun detect(p: EyePic): List<Box> {
        val near = anchors(p, "eye_find.onnx", 128, NEAR, 0.55f)
        val far = anchors(p, "eye_find_far.onnx", 192, FAR, 0.6f)
        var all = merge(near + far)
        // Nothing in the whole picture: a small face in a large picture shows up in its parts.
        if (all.isEmpty()) {
            val s = min(p.w, p.h) * 0.62f; val out = ArrayList<Box>()
            val nx = max(1, ceil((p.w - s) / (s * 0.62f)).toInt() + 1); val ny = max(1, ceil((p.h - s) / (s * 0.62f)).toInt() + 1)
            for (j in 0 until ny) for (i in 0 until nx) out += anchors(p, "eye_find_far.onnx", 192, FAR, 0.66f, if (nx == 1) p.w / 2f else s / 2f + (p.w - s) * i / (nx - 1), if (ny == 1) p.h / 2f else s / 2f + (p.h - s) * j / (ny - 1), s)
            all = merge(out)
        }
        return all
    }

    private fun anchors(p: EyePic, model: String, n: Int, at: FloatArray, least: Float, cx: Float = p.w / 2f, cy: Float = p.h / 2f, size: Float = max(p.w, p.h).toFloat()): List<Box> {
        val o = run(model, crop(p, cx, cy, size, 0f, n, false, 2f, -1f)); val box = o[0]; val sc = o[1]; val out = ArrayList<Box>()
        for (i in sc.indices) {
            if (sc[i] < 0f) continue; val s = 1f / (1f + exp(-sc[i].coerceIn(-80f, 80f))); if (s < least) continue
            fun X(k: Int) = (box[i * 16 + k] / n + at[i * 2] - 0.5f) * size + cx
            fun Y(k: Int) = (box[i * 16 + k] / n + at[i * 2 + 1] - 0.5f) * size + cy
            val w = box[i * 16 + 2] / n * size; val h = box[i * 16 + 3] / n * size; if (w < 8f || h < 8f) continue
            out += Box(X(0), Y(1), max(w, h) * 1.5f, atan2(Y(7) - Y(5), X(6) - X(4)), s)
        }
        return merge(out)
    }

    /** Several boxes on one face become one. */
    private fun merge(l: List<Box>): List<Box> {
        val rest = l.sortedByDescending { it.score }.toMutableList(); val out = ArrayList<Box>()
        while (rest.isNotEmpty()) {
            val b = rest.removeAt(0); val same = rest.filter { hypot(it.cx - b.cx, it.cy - b.cy) < 0.3f * max(it.size, b.size) && it.size < b.size * 2f && b.size < it.size * 2f } + b; rest.removeAll(same.toSet())
            var k = 0f; var x = 0f; var y = 0f; var s = 0f; var c = 0f; var d = 0f; for (q in same) { k += q.score; x += q.cx * q.score; y += q.cy * q.score; s += q.size * q.score; c += cos(q.angle) * q.score; d += sin(q.angle) * q.score }
            out += Box(x / k, y / k, s / k, atan2(d, c), b.score)
        }
        return out
    }

    // ---- the face and its eyes -------------------------------------------------------------------------------

    private fun face(p: EyePic, b: Box): Pair<EyeFace?, Box?> {
        val o = run("eye_face.onnx", crop(p, b.cx, b.cy, b.size, b.angle, 192, false, 1f, 0f)); val m = o[0]; val sure = 1f / (1f + exp(-o[1][0])); if (sure < 0.5f) return null to null
        val ca = cos(b.angle); val sa = sin(b.angle); val x = FloatArray(468); val y = FloatArray(468)
        for (i in 0 until 468) { val u = (m[i * 3] / 192f - 0.5f) * b.size; val v = (m[i * 3 + 1] / 192f - 0.5f) * b.size; x[i] = b.cx + u * ca - v * sa; y[i] = b.cy + u * sa + v * ca }
        // The next box: straight along the eyes, around all points.
        val an = atan2(y[263] - y[33], x[263] - x[33]); val c = cos(-an); val s = sin(-an); var x0 = 1e9f; var x1 = -1e9f; var y0 = 1e9f; var y1 = -1e9f
        for (i in 0 until 468) { val u = x[i] * c - y[i] * s; val v = x[i] * s + y[i] * c; x0 = min(x0, u); x1 = max(x1, u); y0 = min(y0, v); y1 = max(y1, v) }
        val mx = (x0 + x1) / 2f; val my = (y0 + y1) / 2f; val side = max(x1 - x0, y1 - y0); val cc = cos(an); val ss = sin(an); val next = Box(mx * cc - my * ss, mx * ss + my * cc, side * 1.5f, an, sure)
        if (side < 12f || !side.isFinite()) return null to null
        val l = eye(p, x[33], y[33], x[133], y[133], false); val r = eye(p, x[362], y[362], x[263], y[263], true)
        return EyeFace(l, r, side, next.cx, next.cy, sure, an) to next
    }

    /** The eye between these corners. The model knows the eye on the left of the picture; the other one is shown to it in a mirror. */
    private fun eye(p: EyePic, ax: Float, ay: Float, bx: Float, by: Float, flip: Boolean): EyeSpot {
        var x0 = ax; var y0 = ay; var x1 = bx; var y1 = by; var out: EyeSpot? = null
        // Twice: the second look is centred on what the first one found.
        repeat(2) {
            val cx = (x0 + x1) / 2f; val cy = (y0 + y1) / 2f; val an = atan2(y1 - y0, x1 - x0); val size = hypot(x1 - x0, y1 - y0) * 2.3f
            val pic = crop(p, cx, cy, size, an, 64, flip, 1f, 0f); val o = run("eye_iris.onnx", pic); val e = o[0]; val i = o[1]; val ca = cos(an); val sa = sin(an)
            fun at(a: FloatArray, k: Int): FloatArray { var u = a[k * 3] / 64f - 0.5f; if (flip) u = -u; val v = a[k * 3 + 1] / 64f - 0.5f; return floatArrayOf(cx + (u * ca - v * sa) * size, cy + (u * sa + v * ca) * size) }
            val lid = FloatArray(32); for (k in 0 until 16) { val q = at(e, k); lid[k * 2] = q[0]; lid[k * 2 + 1] = q[1] }
            seek(pic, e, i); val c = at(i, 0); var r = 0f; for (k in 1..4) { val q = at(i, k); r += hypot(q[0] - c[0], q[1] - c[1]) / 4f }
            var gap = 0f; for (k in 3..5) { val lo = k; val up = k + 8; gap += hypot(lid[lo * 2] - lid[up * 2], lid[lo * 2 + 1] - lid[up * 2 + 1]) / 3f }
            val p0 = if (flip) 8 else 0; val p1 = if (flip) 0 else 8; val w = hypot(lid[16] - lid[0], lid[17] - lid[1])
            out = EyeSpot(lid[p0 * 2], lid[p0 * 2 + 1], lid[p1 * 2], lid[p1 * 2 + 1], c[0], c[1], r, if (w > 1e-3f) gap / w else 0f, lid, crisp(pic))
            val s = out!!; if (s.wide > 0.5f * hypot(bx - ax, by - ay) && s.wide < 1.6f * hypot(bx - ax, by - ay)) { x0 = s.ax; y0 = s.ay; x1 = s.bx; y1 = s.by }
        }
        return out!!
    }

    /**
     * Whoever looks far to the side hides half of the iris in the corner, and the model then puts it on the white. But the iris is the darkest round
     * thing between the lids: if there is a much darker place along the line of the eye, [iris] is moved there (all in the 64 points of [c]).
     */
    private fun seek(c: FloatArray, lid: FloatArray, iris: FloatArray) {
        var r = 0f; for (k in 1..4) r += hypot(iris[k * 3] - iris[0], iris[k * 3 + 1] - iris[1]) / 4f; if (r < 2f) return
        /** How light the disc at [x] is, as far as it lies between the lids. */
        fun lit(x: Float, y: Float): Float {
            var s = 0f; var n = 0; val q = r * 0.75f
            for (j in floor(y - q).toInt()..ceil(y + q).toInt()) for (i in floor(x - q).toInt()..ceil(x + q).toInt()) {
                if (i !in 0..63 || j !in 0..63 || hypot(i + 0.5f - x, j + 0.5f - y) > q) continue
                // Between the lids at this place: the lower one runs through 0–8, the upper one through 0, 9–15, 8.
                fun edge(up: Boolean): Float? { for (k in 0 until 8) { val a = if (!up) k else if (k == 0) 0 else k + 8; val b = if (!up) k + 1 else if (k == 7) 8 else k + 9; val x0 = lid[a * 3]; val x1 = lid[b * 3]; if (i + 0.5f in min(x0, x1)..max(x0, x1)) return lid[a * 3 + 1] + (lid[b * 3 + 1] - lid[a * 3 + 1]) * (if (abs(x1 - x0) < 1e-3f) 0f else (i + 0.5f - x0) / (x1 - x0)) }; return null }
                val lo = edge(false) ?: continue; val hi = edge(true) ?: continue; if (j + 0.5f < hi + 0.8f || j + 0.5f > lo - 0.6f) continue
                val o = (j * 64 + i) * 3; s += c[o] * 0.3f + c[o + 1] * 0.59f + c[o + 2] * 0.11f; n++
            }
            return if (n >= 9) s / n else 9f
        }
        val x0 = lid[0]; val y0 = lid[1]; val x1 = lid[24]; val y1 = lid[25]; val w = hypot(x1 - x0, y1 - y0); if (w < 8f) return; val here = lit(iris[0], iris[1]); if (here > 8f) return
        // (The middle between the lids, all along the eye.)
        val mid = lid[4 * 3 + 1] * 0.5f + lid[12 * 3 + 1] * 0.5f - (y0 + y1) / 2f; var best = here; var top = 0f; var bx = 0f; var by = 0f
        for (k in 0..16) { val f = 0.14f + 0.72f * k / 16f; val x = x0 + (x1 - x0) * f; val y = y0 + (y1 - y0) * f + mid * 0.7f; val v = lit(x, y); if (v > 8f) continue; top = max(top, v); if (v < best) { best = v; bx = x; by = y } }
        if (here - best < 0.38f * (max(top, here) - best) || here - best < 0.06f || here < best * 1.45f || hypot(bx - iris[0], by - iris[1]) < 0.8f * r) return
        val dx = bx - iris[0]; val dy = by - iris[1]; for (k in 0 until 5) { iris[k * 3] += dx; iris[k * 3 + 1] += dy }
    }

    /** Fine steps against coarse ones, in the middle of an eye picture. */
    private fun crisp(c: FloatArray): Float {
        var a = 0f; var b = 0f; fun g(x: Int, y: Int): Float { val i = (y * 64 + x) * 3; return c[i] + c[i + 1] + c[i + 2] }
        for (y in 20 until 44) for (x in 14 until 50) { val v = g(x, y); a += abs(v - g(x + 1, y)) + abs(v - g(x, y + 1)); b += abs(v - g(x + 5, y)) + abs(v - g(x, y + 5)) }
        return if (b > 1e-4f) a / b else 0f
    }

    companion object {
        /** Middles of the boxes the two face models think in (0..1). */
        private val NEAR: FloatArray = run { val l = ArrayList<Float>(); for (y in 0 until 16) for (x in 0 until 16) repeat(2) { l += (x + 0.5f) / 16f; l += (y + 0.5f) / 16f }; for (y in 0 until 8) for (x in 0 until 8) repeat(6) { l += (x + 0.5f) / 8f; l += (y + 0.5f) / 8f }; l.toFloatArray() }
        private val FAR: FloatArray = FloatArray(48 * 48 * 2) { i -> val k = i / 2; if (i % 2 == 0) (k % 48 + 0.5f) / 48f else (k / 48 + 0.5f) / 48f }

        /** A turned square of [p], [size] wide around ([cx], [cy]), as [n] × [n] × RGB floats (0..1 × [mul] + [add]). Black outside. */
        fun crop(p: EyePic, cx: Float, cy: Float, size: Float, angle: Float, n: Int, flip: Boolean, mul: Float, add: Float): FloatArray {
            val out = FloatArray(n * n * 3); val step = size / n; val k = ceil(step / 1.4f).toInt().coerceIn(1, 8); val ca = cos(angle); val sa = sin(angle); val q = 1f / (k * k); val w = p.w; val h = p.h; val b = p.b
            for (y in 0 until n) for (x in 0 until n) {
                var r = 0f; var g = 0f; var l = 0f
                for (j in 0 until k) for (i in 0 until k) {
                    var u = (x + (i + 0.5f) / k) * step - size / 2f; if (flip) u = -u; val v = (y + (j + 0.5f) / k) * step - size / 2f
                    val px = cx + u * ca - v * sa - 0.5f; val py = cy + u * sa + v * ca - 0.5f; val ix = floor(px).toInt(); val iy = floor(py).toInt(); if (ix < -1 || iy < -1 || ix >= w || iy >= h) continue
                    val fx = px - ix; val fy = py - iy; val xa = max(ix, 0); val xb = min(ix + 1, w - 1); val ya = max(iy, 0) * w; val yb = min(iy + 1, h - 1) * w
                    val a = (1 - fx) * (1 - fy); val c = fx * (1 - fy); val d = (1 - fx) * fy; val e = fx * fy; val i0 = (ya + xa) * 3; val i1 = (ya + xb) * 3; val i2 = (yb + xa) * 3; val i3 = (yb + xb) * 3
                    l += a * (b[i0].toInt() and 255) + c * (b[i1].toInt() and 255) + d * (b[i2].toInt() and 255) + e * (b[i3].toInt() and 255)
                    g += a * (b[i0 + 1].toInt() and 255) + c * (b[i1 + 1].toInt() and 255) + d * (b[i2 + 1].toInt() and 255) + e * (b[i3 + 1].toInt() and 255)
                    r += a * (b[i0 + 2].toInt() and 255) + c * (b[i1 + 2].toInt() and 255) + d * (b[i2 + 2].toInt() and 255) + e * (b[i3 + 2].toInt() and 255)
                }
                val o = (y * n + x) * 3; out[o] = r * q / 255f * mul + add; out[o + 1] = g * q / 255f * mul + add; out[o + 2] = l * q / 255f * mul + add
            }
            return out
        }
        const val TURN = (2 * PI).toFloat()
        internal fun near(a: Float, b: Float): Float { var d = (a - b) % TURN; if (d > TURN / 2) d -= TURN; if (d < -TURN / 2) d += TURN; return abs(d) }
    }
}
