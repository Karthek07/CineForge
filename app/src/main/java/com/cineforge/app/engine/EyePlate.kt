package com.cineforge.app.engine

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Everything the flight into an eye needs from one still of the clip. Places in the eye are counted in iris radii from its middle, along
 * the line between the corners: x to the right, y down ("eye units"). Pictures are red green blue bytes, first row on top.
 */
class EyePlate(
    /** The iris in the still: its middle (share of the width and of the height), its radius (share of the width), how the eye is turned. */
    val cx: Float, val cy: Float, val r: Float, val angle: Float,
    /** The iris seen from the side is narrower than high (or lower than wide): its size along x and y, in eye units. */
    val rx: Float, val ry: Float,
    /** Radius of the pupil, as a share of the iris. */
    val pupil: Float,
    /** The close-up: [n] × [n] pixels, from -[REACH] to [REACH] eye units. */
    val n: Int, val close: ByteArray,
    /** [m] × [m]: red = the eye can be seen here (not the lids), green = reflections, blue = nothing yet. Same reach. */
    val m: Int, val mask: ByteArray,
    /** Colours of the iris without its reflections: [IW] round × [IH] from the pupil to the edge. */
    val iris: ByteArray,
    /** How bright the iris is (0..1), how colourful the picture is, how much noise there was. */
    val light: Float, val colour: Float, val noise: Float,
    /** How bright the skin around it is (0..1); how warm the colour of the iris is (brown above 0.1, blue below 0). */
    val around: Float, val warm: Float,
) {
    companion object {
        const val REACH = 6f; const val IW = 64; const val IH = 16

        /**
         * Makes the plate from a still [p] and the eye [e] found in it. [up] makes a 256 × 256 picture (planar RGB, 0..1) four times as large.
         * [most] = the largest radius of the iris in the close-up. Null when this isn't an eye one can fly into.
         */
        fun make(p: EyePic, e0: EyeSpot, up: ((FloatArray) -> FloatArray)?, most: Float = 160f): EyePlate? {
            if (e0.r < 1.6f || e0.wide < 6f) return null
            val e = fit(p, e0); val noise = noise(p, e)
            // 1. The close-up, as large as makes sense.
            val rOut = (if (e.r >= 64f) e.r else e.r * 4f).coerceIn(48f, most); val n = (rOut * 2f * REACH / 16f).roundToInt() * 16
            var c = sample(p, e, n, REACH); if (noise > 0.012f) c = calm(c, n, n, noise, rOut / e.r)
            if (up != null && e.r < 64f) {
                // The part around the eye is worked out finer; further out the picture is out of focus anyway.
                val side = min(ceil(2f * REACH * e.r).toInt(), 448); val half = side / 2f / e.r; var s = sample(p, e, side, half); if (noise > 0.008f) s = calm(s, side, side, noise, 1f); s = bigger(s, side, up); val k = side * 4
                lay(c, n, s, k, half)
            }
            // In the dark a camera sees coloured blotches that aren't there: the darker, the calmer the colours. What is light and dark stays.
            var li = 0f; for (i in 0 until n * n) li += c[i * 3] * 0.299f + c[i * 3 + 1] * 0.587f + c[i * 3 + 2] * 0.114f; val gloom = ((0.34f - li / (n * n)) / 0.20f).coerceIn(0f, 1f)
            if (gloom > 0.02f) { val y0 = FloatArray(n * n) { c[it * 3] * 0.299f + c[it * 3 + 1] * 0.587f + c[it * 3 + 2] * 0.114f }; for (k in intArrayOf(0, 2)) { val d = soften(FloatArray(n * n) { c[it * 3 + k] - y0[it] }, n, n, (0.05f + 0.50f * gloom) * n / (2f * REACH)); for (i in d.indices) c[i * 3 + k] = (y0[i] + d[i] * (1f - 0.25f * gloom)).coerceIn(0f, 1f) }; for (i in y0.indices) c[i * 3 + 1] = ((y0[i] - 0.299f * c[i * 3] - 0.114f * c[i * 3 + 2]) / 0.587f).coerceIn(0f, 1f) }
            // 2. Where the lids are.
            val m = min(n / 2, 640) / 8 * 8; val small = shrink(c, n, m); val lid = lids(e, small, m)
            // 3. Reflections, and the iris as if they weren't there.
            val per = m / (2f * REACH); val lum = FloatArray(m * m) { i -> 0.299f * small[i * 3] + 0.587f * small[i * 3 + 1] + 0.114f * small[i * 3 + 2] }
            val ring = FloatArray(IH); val seen = Array(IH) { ArrayList<Float>() }
            fun at(k: Int, a: Float): IntArray { val q = 0.36f + 0.60f * (k + 0.5f) / IH; val x = (REACH + cos(a) * q * e.rx) * per; val y = (REACH + sin(a) * q * e.ry) * per; return intArrayOf(x.toInt().coerceIn(0, m - 1), y.toInt().coerceIn(0, m - 1)) }
            for (k in 0 until IH) { for (i in 0 until 180) { val (x, y) = at(k, i * 0.0349066f); if (lid[y * m + x] > 0.7f) seen[k] += lum[y * m + x] }; seen[k].sort(); ring[k] = if (seen[k].size > 12) seen[k][seen[k].size * 45 / 100] else -1f }
            val known = ring.filter { it >= 0f }; if (known.size < 5) return null; val mid = known.sorted()[known.size / 2]; for (k in 0 until IH) if (ring[k] < 0f) ring[k] = mid
            val high = FloatArray(IH) { k -> if (seen[k].size > 12) seen[k][seen[k].size * 68 / 100] else -1f }; val top = high.filter { it >= 0f }.sorted().let { it[it.size / 2] }
            val shine = FloatArray(m * m)
            for (y in 0 until m) for (x in 0 until m) { val u = ((x + 0.5f) / per - REACH) / e.rx; val v = ((y + 0.5f) / per - REACH) / e.ry; val q = hypot(u, v); if (q > 1.05f) continue; val k = ((q - 0.36f) / 0.60f * IH).toInt().coerceIn(0, IH - 1); val base = max(high[k], top); val over = 0.04f + 0.55f * base; val t = lum[y * m + x] - base; shine[y * m + x] = ((t - over * 0.5f) / (over * 0.9f)).coerceIn(0f, 1f) * lid[y * m + x] * ((0.90f - q) / 0.16f).coerceIn(0f, 1f) }
            soften(shine, m, m, 0.045f * per).copyInto(shine)
            // 4. Its colours, ring by ring and round it: the light that falls on it stays, holes are filled from around.
            val col = Array(IH) { FloatArray(IW * 4) }
            for (k in 0 until IH) for (j in 0 until IW) for (s in 0 until 5) { val a = (j + 0.5f + (s - 2) * 0.35f) / IW * EyeFinder.TURN; val (x, y) = at(k, a); val i = y * m + x; var w = ((lid[i] - 0.6f) / 0.35f).coerceIn(0f, 1f); var sh = 0f; for (dy in -2..2) for (dx in -2..2) sh = max(sh, shine[(y + dy).coerceIn(0, m - 1) * m + (x + dx).coerceIn(0, m - 1)]); w *= (1f - sh * 4f).coerceIn(0f, 1f); col[k][j * 4] += small[i * 3] * w; col[k][j * 4 + 1] += small[i * 3 + 1] * w; col[k][j * 4 + 2] += small[i * 3 + 2] * w; col[k][j * 4 + 3] += w }
            val iris = natural(ring(col), mid / skin0(small, lid, lum, m)); val pupil = pupil(ring, lum, lid, shine, m, per, e)
            val skin = skin0(small, lid, lum, m)
            var s0 = 0f; var k0 = 0f; for (y in 0 until m step 4) for (x in 0 until m step 4) { val i = (y * m + x) * 3; val a = max(small[i], max(small[i + 1], small[i + 2])); val b = min(small[i], min(small[i + 1], small[i + 2])); s0 += a - b; k0 += a + 0.02f }
            var wr = 0f; var wb = 0f; var wm = 0f; for (i in 0 until IW * IH) { wr += iris[i * 3]; wb += iris[i * 3 + 2]; wm += max(iris[i * 3], max(iris[i * 3 + 1], iris[i * 3 + 2])) }; val warm = (wr - wb) / max(1e-3f, wm)
            val mk = ByteArray(m * m * 3); for (i in 0 until m * m) { mk[i * 3] = q(lid[i]); mk[i * 3 + 1] = q(shine[i]) }
            return EyePlate(e.cx / p.w, e.cy / p.h, e.r / p.w, e.angle, e.rx, e.ry, pupil, n, ByteArray(n * n * 3) { q(c[it]) }, m, mk, ByteArray(iris.size) { q(iris[it]) }, mid, s0 / k0, noise, skin, warm)
        }

        private fun q(v: Float) = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()

        // ---- the exact iris ----------------------------------------------------------------------------------

        private class Fit(val cx: Float, val cy: Float, val r: Float, val angle: Float, val rx: Float, val ry: Float, val spot: EyeSpot)

        /** The model knows the iris to a few hundredths; the ring where dark turns to light gives the rest, and how much it is turned away. */
        private fun fit(p: EyePic, e: EyeSpot): Fit {
            val an = e.angle; val n = 160; val half = 2f; val per = n / (2f * half); val g0 = Fit(e.cx, e.cy, e.r, an, 1f, 1f, e); val s = sample(p, g0, n, half); var g = FloatArray(n * n) { i -> 0.299f * s[i * 3] + 0.587f * s[i * 3 + 1] + 0.114f * s[i * 3 + 2] }; g = soften(g, n, n, 1.6f)
            val lid = poly(e, n, half, 0.10f); val cs = Array(72) { k -> val a = k * 0.0872665f; floatArrayOf(cos(a), sin(a)) }
            var lo = 1f; var hi = 0f; for (i in g.indices) if (lid[i] > 0.5f) { lo = min(lo, g[i]); hi = max(hi, g[i]) }; val range = max(0.06f, hi - lo)
            fun v(x: Float, y: Float): Float { val px = ((x + half) * per - 0.5f).coerceIn(0f, n - 1.01f); val py = ((y + half) * per - 0.5f).coerceIn(0f, n - 1.01f); val ix = px.toInt(); val iy = py.toInt(); val fx = px - ix; val fy = py - iy; val i = iy * n + ix; return (g[i] * (1 - fx) + g[i + 1] * fx) * (1 - fy) + (g[i + n] * (1 - fx) + g[i + n + 1] * fx) * fy }
            fun open(x: Float, y: Float): Boolean { val px = ((x + half) * per).toInt(); val py = ((y + half) * per).toInt(); return px in 0 until n && py in 0 until n && lid[py * n + px] > 0.5f }
            var ox = 0f; var oy = 0f
            fun score(x: Float, y: Float, a: Float, b: Float): Float {
                var t = 0f; var k = 0; var left = 0; var right = 0
                for (c in cs) { val u = x + c[0] * a; val w = y + c[1] * b; if (!open(u, w)) continue; val d = v(x + c[0] * (a + 0.07f), y + c[1] * (b + 0.07f)) - v(x + c[0] * (a - 0.07f), y + c[1] * (b - 0.07f)); t += (d / range).coerceIn(-0.25f, 0.45f); k++; if (c[0] > 0.3f) right++; if (c[0] < -0.3f) left++ }
                if (k < 12 || left + right < 6) return -1f
                // (An eye that looks into its corner shows only one side of the ring: that says less.)
                return t / k * (0.7f + 0.3f * min(1f, k / 40f)) * (if (left < 3 || right < 3) 0.8f else 1f) - 0.10f * (hypot(x - ox, y - oy) / 0.3f).let { it * it } - 0.11f * abs(a - 1f) - 0.11f * abs(b - 1f) - 0.22f * abs(a - b)
            }
            /** How light it is inside the ring: the iris is never lighter than what is around it. */
            fun inside(x: Float, y: Float, r: Float): Float { var t = 0f; var k = 0; for (c in cs) for (q in floatArrayOf(0.5f, 0.75f)) { val u = x + c[0] * r * q; val w = y + c[1] * r * q; if (open(u, w)) { t += v(u, w); k++ } }; return if (k > 0) t / k else 1f }
            // Eyes that look far into a corner fool the model: then the darkest place between the lids is the iris.
            run { val here = inside(0f, 0f, 1f); var best = here - 0.42f * range; for (i in -8..8) for (j in -3..3) { val x = i * 0.15f; val y = j * 0.12f; val q = inside(x, y, 1f) + 0.03f * range * hypot(x, y); if (q < best) { best = q; ox = x; oy = y } } }
            var b = floatArrayOf(ox, oy, 1f, 1f); var top = score(ox, oy, 1f, 1f); if (top < -0.9f) top = -0.9f
            for (r in floatArrayOf(0.84f, 0.88f, 0.92f, 0.96f, 1f, 1.04f, 1.08f, 1.12f, 1.16f, 1.2f, 1.24f)) for (i in -6..6) for (j in -5..5) { val x = ox + i * 0.045f; val y = oy + j * 0.045f; val t = score(x, y, r, r); if (t > top) { top = t; b = floatArrayOf(x, y, r, r) } }
            var step = 0.03f
            repeat(6) { var better = true; while (better) { better = false; for (k in 0 until 4) for (d in floatArrayOf(-step, step)) { val c = b.copyOf(); c[k] += d; if (abs(c[0] - ox) > 0.30f || abs(c[1] - oy) > 0.26f || c[2] !in 0.62f..1.3f || c[3] !in 0.75f..1.3f) continue; val t = score(c[0], c[1], c[2], c[3]); if (t > top + 1e-5f) { top = t; b = c; better = true } } }; step *= 0.6f }
            // Not clear enough (dark, blurred): the model's word counts.
            val worse = inside(b[0], b[1], (b[2] + b[3]) / 2f) > inside(ox, oy, 1f) + 0.12f * range
            val sure = if (worse || top < 0f) 0f else ((top - 0.04f) / 0.08f).coerceIn(0f, 1f); for (k in 0 until 4) b[k] = (if (k == 0) ox else if (k == 1) oy else 1f).let { it + (b[k] - it) * sure }
            val ca = cos(an); val sa = sin(an); val big = max(b[2], b[3])
            return Fit(e.cx + (b[0] * ca - b[1] * sa) * e.r, e.cy + (b[0] * sa + b[1] * ca) * e.r, e.r * big, an, b[2] / big, b[3] / big, e)
        }

        /** The opening between the lids, [n] × [n] from -[half] to [half] eye units (around the iris the model found); [grow] = this much smaller. */
        private fun poly(e: EyeSpot, n: Int, half: Float, grow: Float, f: Fit? = null): FloatArray {
            val x0 = f?.cx ?: e.cx; val y0 = f?.cy ?: e.cy; val r = f?.r ?: e.r; val ca = cos(e.angle); val sa = sin(e.angle)
            // Around: one corner, the lower lid, the other corner, the upper lid back; a soft curve through them.
            val order = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 15, 14, 13, 12, 11, 10, 9); val px = FloatArray(16); val py = FloatArray(16)
            for (k in 0 until 16) { val u = e.lid[order[k] * 2] - x0; val v = e.lid[order[k] * 2 + 1] - y0; px[k] = (u * ca + v * sa) / r; py[k] = (-u * sa + v * ca) / r }
            val sub = 6; val cx = FloatArray(16 * sub); val cy = FloatArray(16 * sub)
            for (k in 0 until 16) for (s in 0 until sub) {
                val t = s / sub.toFloat(); val corner = k == 0 || k == 8; val end = (k + 1) % 16 == 0 || (k + 1) % 16 == 8
                fun h(a: FloatArray): Float { val p1 = a[k]; val p2 = a[(k + 1) % 16]; val p0 = if (corner) p1 * 2 - p2 else a[(k + 15) % 16]; val p3 = if (end) p2 * 2 - p1 else a[(k + 2) % 16]; return 0.5f * (2 * p1 + (p2 - p0) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t * t + (3 * p1 - p0 - 3 * p2 + p3) * t * t * t) }
                cx[k * sub + s] = h(px); cy[k * sub + s] = h(py)
            }
            val out = FloatArray(n * n); val per = 2f * half / n; val c = cx.size; val soft = max(per, 0.05f)
            for (y in 0 until n) { val v = (y + 0.5f) * per - half; for (x in 0 until n) { val u = (x + 0.5f) * per - half
                var d = 1e9f; var inside = false; var j = c - 1
                for (i in 0 until c) { val ex = cx[j] - cx[i]; val ey = cy[j] - cy[i]; val wx = u - cx[i]; val wy = v - cy[i]; val t = ((wx * ex + wy * ey) / (ex * ex + ey * ey + 1e-9f)).coerceIn(0f, 1f); val qx = wx - ex * t; val qy = wy - ey * t; d = min(d, qx * qx + qy * qy); if ((cy[i] > v) != (cy[j] > v) && u < (cx[j] - cx[i]) * (v - cy[i]) / (cy[j] - cy[i]) + cx[i]) inside = !inside; j = i }
                val s = (if (inside) sqrt(d) else -sqrt(d)) - grow; out[y * n + x] = (s / soft * 0.5f + 0.5f).coerceIn(0f, 1f) } }
            return out
        }

        /** The opening between the lids, drawn to the true edges in the picture (a guided filter: the mask follows the colours). */
        private fun lids(f: Fit, c: FloatArray, m: Int): FloatArray {
            val a = poly(f.spot, m, REACH, 0f, f); val per = m / (2f * REACH); val r = max(2, (0.16f * per).roundToInt())
            val g = FloatArray(m * m) { i -> 0.45f * c[i * 3] + 0.45f * c[i * 3 + 1] + 0.1f * c[i * 3 + 2] }
            fun box(s: FloatArray) = soften(s, m, m, r * 0.7f)
            val mg = box(g); val ma = box(a); val gg = box(FloatArray(m * m) { g[it] * g[it] }); val ga = box(FloatArray(m * m) { g[it] * a[it] }); val k = FloatArray(m * m); val b = FloatArray(m * m)
            for (i in k.indices) { val v = gg[i] - mg[i] * mg[i]; k[i] = (ga[i] - mg[i] * ma[i]) / (v + 0.0012f); b[i] = ma[i] - k[i] * mg[i] }
            val mk = box(k); val mb = box(b); val wide = soften(a, m, m, 0.10f * per)
            // Only right at the edge: far from it the lids stay lids.
            return FloatArray(m * m) { i -> val q = (mk[i] * g[i] + mb[i]).coerceIn(0f, 1f); val edge = 1f - abs(wide[i] - 0.5f) * 2f; val w = (edge * 1.6f).coerceIn(0f, 1f); val v = a[i] + (q - a[i]) * w * 0.6f; ((v - 0.12f) / 0.76f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) } }
        }

        /** Fills the holes of the colour rings from both sides and from the other rings, and calms them. Gives IH rows of IW colours. */
        private fun ring(col: Array<FloatArray>): FloatArray {
            val out = FloatArray(IW * IH * 3); val mean = Array(IH) { k -> val s = FloatArray(4); for (j in 0 until IW) for (q in 0..3) s[q] += col[k][j * 4 + q]; s }
            // A ring nobody sees takes the colour of its neighbours.
            val all = FloatArray(4); for (s in mean) for (q in 0..3) all[q] += s[q]
            for (k in 0 until IH) {
                val s = FloatArray(4) { q -> var t = 0f; for (d in -2..2) { val o = mean.getOrNull(k + d) ?: continue; t += o[q] * (3 - abs(d)) }; t + all[q] * 0.02f }
                for (j in 0 until IW) {
                    val t = FloatArray(4); for (d in -12..12) { val o = ((j + d) % IW + IW) % IW; val g = exp(-d * d / 14f); for (e in -1..1) { val row = col.getOrNull(k + e) ?: continue; val w = g * (if (e == 0) 1f else 0.5f); for (q in 0..3) t[q] += row[o * 4 + q] * w } }
                    val a = (t[3] / 6f).coerceIn(0f, 1f); for (q in 0..2) { val far = s[q] / max(1e-4f, s[3]); val near = if (t[3] > 1e-3f) t[q] / t[3] else far; out[(k * IW + j) * 3 + q] = far + (near - far) * a }
                    // (A pale reflection or the shadow of the lashes isn't a colour of the iris.)
                    val o = (k * IW + j) * 3; val l = out[o] * 0.299f + out[o + 1] * 0.587f + out[o + 2] * 0.114f; val m = (s[0] * 0.299f + s[1] * 0.587f + s[2] * 0.114f) / max(1e-4f, s[3]); val g = if (l > m * 1.3f) m * 1.3f / l else if (l < m * 0.55f) m * 0.55f / max(l, 1e-4f) else 1f
                    val near = ((1f - abs(g - 1f) * 1.5f)).coerceIn(0f, 1f); for (q in 0..2) { val far = s[q] / max(1e-4f, s[3]); out[o + q] = (out[o + q] * g) * near + far * (1f - near) }
                }
            }
            return out
        }

        /** How bright the skin around the eye is. */
        private fun skin0(c: FloatArray, lid: FloatArray, lum: FloatArray, m: Int): Float { val l = ArrayList<Float>(); for (y in 0 until m step 5) for (x in 0 until m step 5) if (lid[y * m + x] < 0.05f) l += lum[y * m + x]; l.sort(); return if (l.isEmpty()) 0.5f else max(0.01f, l[l.size * 6 / 10]) }

        /**
         * No eye is violet or pink: that is the coating of glasses, a screen or a coloured lamp. Green lies between red and blue in every iris (or above
         * both), and an eye that is much darker than the skin is brown unless it is clearly blue. Round the iris the colour changes only a little.
         */
        private fun natural(c: FloatArray, dark: Float): FloatArray {
            val n = c.size / 3; val a = FloatArray(3); for (i in 0 until n) for (q in 0..2) a[q] += c[i * 3 + q] / n
            fun sort(v: FloatArray) { if (v[1] < v[0] && v[1] < v[2]) { if (v[0] >= v[2]) { val t = v[1]; v[1] = v[2]; v[2] = t } else { val t = v[1]; v[1] = v[0]; v[0] = t } } }
            val was = (a[0] - a[2]) / max(1e-3f, max(a[0], max(a[1], a[2]))); val strange = ((min(a[0], a[2]) - a[1]) / max(1e-3f, max(a[0], a[2])) / 0.06f).coerceIn(0f, 1f); sort(a)
            val la = max(1e-3f, a[0] * 0.299f + a[1] * 0.587f + a[2] * 0.114f); val k = floatArrayOf(a[0] / la, a[1] / la, a[2] / la); val brown = strange * ((0.52f - dark) / 0.14f).coerceIn(0f, 1f) * ((was + 0.45f) / 0.15f).coerceIn(0f, 1f); val b = floatArrayOf(1.42f, 0.93f, 0.60f); for (q in 0..2) k[q] += (b[q] - k[q]) * brown
            val v = FloatArray(3); val own = 0.35f * (1f - strange)
            for (i in 0 until n) { for (q in 0..2) v[q] = c[i * 3 + q]; val l = v[0] * 0.299f + v[1] * 0.587f + v[2] * 0.114f; sort(v); val lv = max(1e-4f, v[0] * 0.299f + v[1] * 0.587f + v[2] * 0.114f); for (q in 0..2) c[i * 3 + q] = l * (k[q] + (v[q] / lv - k[q]) * own) }
            return c
        }

        /** The pupil's radius where it can be seen (light eyes): the step from dark to light nearest to the middle. Dark eyes get an ordinary one. */
        private fun pupil(ring: FloatArray, lum: FloatArray, lid: FloatArray, shine: FloatArray, m: Int, per: Float, e: Fit): Float {
            val v = FloatArray(40); for (k in v.indices) { val q = 0.10f + 0.70f * k / 39f; val l = ArrayList<Float>(); for (i in 0 until 60) { val a = i * 0.10472f; val x = ((REACH + cos(a) * q * e.rx) * per).toInt().coerceIn(0, m - 1); val y = ((REACH + sin(a) * q * e.ry) * per).toInt().coerceIn(0, m - 1); val j = y * m + x; if (lid[j] > 0.6f && shine[j] < 0.2f) l += lum[j] }; l.sort(); v[k] = if (l.size > 8) l[l.size / 2] else -1f }
            var best = 0f; var at = 0.36f; for (k in 4 until 34) { if (v[k - 3] < 0f || v[k + 3] < 0f) continue; val d = v[k + 3] - v[k - 3]; if (d > best) { best = d; at = 0.10f + 0.70f * k / 39f } }
            val sure = ((best - 0.05f) / 0.10f).coerceIn(0f, 1f) * (if (e.r > 9f) 1f else 0f); return (0.36f + (at.coerceIn(0.22f, 0.55f) - 0.36f) * sure).coerceIn(0.26f, 0.48f)
        }

        // ---- pictures ------------------------------------------------------------------------------------------

        /** [n] × [n] pixels from -[half] to [half] eye units, as RGB floats; fine cubic sampling, averaged when it gets smaller. */
        private fun sample(p: EyePic, f: Fit, n: Int, half: Float): FloatArray {
            val out = FloatArray(n * n * 3); val step = 2f * half * f.r / n; val k = ceil(step / 1.2f).toInt().coerceIn(1, 6); val ca = cos(f.angle); val sa = sin(f.angle); val w = p.w; val h = p.h; val b = p.b; val wx = FloatArray(4); val wy = FloatArray(4)
            fun cub(t: Float, o: FloatArray) { val t2 = t * t; val t3 = t2 * t; o[0] = -0.5f * t3 + t2 - 0.5f * t; o[1] = 1.5f * t3 - 2.5f * t2 + 1f; o[2] = -1.5f * t3 + 2f * t2 + 0.5f * t; o[3] = 0.5f * t3 - 0.5f * t2 }
            for (y in 0 until n) for (x in 0 until n) {
                var r = 0f; var g = 0f; var l = 0f
                for (j in 0 until k) for (i in 0 until k) {
                    val u = (x + (i + 0.5f) / k) * step - half * f.r; val v = (y + (j + 0.5f) / k) * step - half * f.r; val px = (f.cx + u * ca - v * sa - 0.5f).coerceIn(-2f, w + 1f); val py = (f.cy + u * sa + v * ca - 0.5f).coerceIn(-2f, h + 1f); val ix = floor(px).toInt(); val iy = floor(py).toInt(); cub(px - ix, wx); cub(py - iy, wy)
                    for (a in 0..3) { val yy = (iy + a - 1).coerceIn(0, h - 1) * w; for (c in 0..3) { val o = (yy + (ix + c - 1).coerceIn(0, w - 1)) * 3; val q = wx[c] * wy[a]; l += q * (b[o].toInt() and 255); g += q * (b[o + 1].toInt() and 255); r += q * (b[o + 2].toInt() and 255) } }
                }
                val s = 1f / (k * k * 255f); val o = (y * n + x) * 3; out[o] = (r * s).coerceIn(0f, 1f); out[o + 1] = (g * s).coerceIn(0f, 1f); out[o + 2] = (l * s).coerceIn(0f, 1f)
            }
            return out
        }

        /** How much the picture crackles around the eye (0..1, one standard deviation). */
        private fun noise(p: EyePic, f: Fit): Float {
            val l = ArrayList<Float>(); val s = (4f * f.r).toInt().coerceIn(12, 160); val w = p.w; fun v(x: Int, y: Int): Float { val o = (y * w + x) * 3; return ((p.b[o].toInt() and 255) * 0.114f + (p.b[o + 1].toInt() and 255) * 0.587f + (p.b[o + 2].toInt() and 255) * 0.299f) / 255f }
            for (y in (f.cy.toInt() - s)..(f.cy.toInt() + s) step 2) for (x in (f.cx.toInt() - s)..(f.cx.toInt() + s) step 2) { if (x < 1 || y < 1 || x >= w - 1 || y >= p.h - 1) continue; l += abs(v(x - 1, y - 1) - 2 * v(x, y - 1) + v(x + 1, y - 1) - 2 * v(x - 1, y) + 4 * v(x, y) - 2 * v(x + 1, y) + v(x - 1, y + 1) - 2 * v(x, y + 1) + v(x + 1, y + 1)) }
            if (l.size < 50) return 0f; l.sort(); return l[l.size * 35 / 100] / 0.4538f / 6f   // (the quiet third of the picture: detail isn't noise)
        }

        /** Takes the crackle out and leaves the edges: every pixel becomes the average of the ones around it that look alike. */
        private fun calm(s: FloatArray, w: Int, h: Int, noise: Float, big: Float): FloatArray {
            val out = FloatArray(s.size); val r = (2.2f * big).roundToInt().coerceIn(2, 5); val hh = 1f / (2f * (noise * 2.4f) * (noise * 2.4f)); val soft = FloatArray(s.size); for (c in 0..2) { val one = FloatArray(w * h) { s[it * 3 + c] }; val q = soften(one, w, h, 0.9f * big); for (i in q.indices) soft[i * 3 + c] = q[i] }
            for (y in 0 until h) for (x in 0 until w) {
                val i = (y * w + x) * 3; var k = 0f; var a = 0f; var b = 0f; var c = 0f
                for (dy in -r..r) { val yy = y + dy; if (yy < 0 || yy >= h) continue; for (dx in -r..r) { val xx = x + dx; if (xx < 0 || xx >= w) continue; val j = (yy * w + xx) * 3; val d0 = soft[j] - soft[i]; val d1 = soft[j + 1] - soft[i + 1]; val d2 = soft[j + 2] - soft[i + 2]; val d = (d0 * d0 + d1 * d1 + d2 * d2) * hh + (dx * dx + dy * dy) / (r * r * 1.4f); if (d > 6f) continue; val q = exp(-d); k += q; a += s[j] * q; b += s[j + 1] * q; c += s[j + 2] * q } }
                out[i] = a / k; out[i + 1] = b / k; out[i + 2] = c / k
            }
            return out
        }

        /** Four times as large, tile by tile. */
        private fun bigger(s: FloatArray, n: Int, up: (FloatArray) -> FloatArray): FloatArray {
            val t = 256; val pad = 16; val step = t - 2 * pad; val out = FloatArray(n * 4 * n * 4 * 3); val k = (n + step - 1) / step; val inp = FloatArray(3 * t * t); val o4 = t * 4; val pl = o4 * o4
            for (ty in 0 until k) for (tx in 0 until k) {
                val x0 = tx * step - pad; val y0 = ty * step - pad
                for (y in 0 until t) { val yy = mirror(y0 + y, n); for (x in 0 until t) { val i = (yy * n + mirror(x0 + x, n)) * 3; val q = y * t + x; inp[q] = s[i]; inp[t * t + q] = s[i + 1]; inp[2 * t * t + q] = s[i + 2] } }
                val r = up(inp); val cw = min(step, n - tx * step) * 4; val ch = min(step, n - ty * step) * 4
                for (y in 0 until ch) for (x in 0 until cw) { val a = (pad * 4 + y) * o4 + pad * 4 + x; val b = ((ty * step * 4 + y) * n * 4 + tx * step * 4 + x) * 3; out[b] = r[a].coerceIn(0f, 1f); out[b + 1] = r[pl + a].coerceIn(0f, 1f); out[b + 2] = r[2 * pl + a].coerceIn(0f, 1f) }
            }
            return out
        }
        private fun mirror(i: Int, n: Int): Int { var k = i; if (k < 0) k = -k - 1; if (k >= n) k = 2 * n - 1 - k; return k.coerceIn(0, n - 1) }

        /** Lays the finer middle [s] ([k] × [k], up to [half] eye units) into the close-up [c]. */
        private fun lay(c: FloatArray, n: Int, s: FloatArray, k: Int, half: Float) {
            val per = n / (2f * REACH); val q = k / (2f * half); val big = q / per; val d = ceil(big / 1.2f).toInt().coerceIn(1, 5); val rim = if (half > REACH * 0.98f) 0f else half * 0.22f
            for (y in 0 until n) for (x in 0 until n) {
                val u = (x + 0.5f) / per - REACH; val v = (y + 0.5f) / per - REACH; val away = half - max(abs(u), abs(v)); if (away <= 0f) continue; val a = if (rim <= 0f) 1f else (away / rim).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
                var r = 0f; var g = 0f; var b = 0f
                for (j in 0 until d) for (i in 0 until d) { val px = ((u + ((i + 0.5f) / d - 0.5f) / per + half) * q - 0.5f).coerceIn(0f, k - 1.001f); val py = ((v + ((j + 0.5f) / d - 0.5f) / per + half) * q - 0.5f).coerceIn(0f, k - 1.001f); val ix = px.toInt(); val iy = py.toInt(); val fx = px - ix; val fy = py - iy; val o = (iy * k + ix) * 3; val w = k * 3
                    val e = (1 - fx) * (1 - fy); val f = fx * (1 - fy); val t = (1 - fx) * fy; val z = fx * fy; val o1 = o + 3; val o2 = o + w; val o3 = o + w + 3
                    r += e * s[o] + f * s[o1] + t * s[o2] + z * s[o3]; g += e * s[o + 1] + f * s[o1 + 1] + t * s[o2 + 1] + z * s[o3 + 1]; b += e * s[o + 2] + f * s[o1 + 2] + t * s[o2 + 2] + z * s[o3 + 2] }
                val m = a / (d * d); val o = (y * n + x) * 3; c[o] = c[o] * (1 - a) + r * m; c[o + 1] = c[o + 1] * (1 - a) + g * m; c[o + 2] = c[o + 2] * (1 - a) + b * m
            }
        }

        private fun shrink(c: FloatArray, n: Int, m: Int): FloatArray {
            val out = FloatArray(m * m * 3); val k = n / m.toFloat()
            for (y in 0 until m) { val y0 = (y * k).toInt(); val y1 = min(n, ceil((y + 1) * k).toInt()); for (x in 0 until m) { val x0 = (x * k).toInt(); val x1 = min(n, ceil((x + 1) * k).toInt()); var r = 0f; var g = 0f; var b = 0f; for (yy in y0 until y1) for (xx in x0 until x1) { val o = (yy * n + xx) * 3; r += c[o]; g += c[o + 1]; b += c[o + 2] }; val s = 1f / ((y1 - y0) * (x1 - x0)); val o = (y * m + x) * 3; out[o] = r * s; out[o + 1] = g * s; out[o + 2] = b * s } }
            return out
        }

        /** Blurred (three boxes, as good as a bell curve of [sigma]). */
        private fun soften(s: FloatArray, w: Int, h: Int, sigma: Float): FloatArray {
            val r = max(1, (sqrt(4f * sigma * sigma + 1f) / 2f).roundToInt()); var a = s.copyOf(); val t = FloatArray(s.size)
            repeat(if (sigma < 0.5f) 0 else 3) {
                for (y in 0 until h) { var v = 0f; val o = y * w; for (i in -r..r) v += a[o + i.coerceIn(0, w - 1)]; for (x in 0 until w) { t[o + x] = v; v += a[o + min(w - 1, x + r + 1)] - a[o + max(0, x - r)] } }
                val k = 1f / ((2 * r + 1) * (2 * r + 1)); val b = FloatArray(s.size); val col = FloatArray(w)
                for (i in -r..r) { val o = i.coerceIn(0, h - 1) * w; for (x in 0 until w) col[x] += t[o + x] }
                for (y in 0 until h) { val o = y * w; val p = min(h - 1, y + r + 1) * w; val q = max(0, y - r) * w; for (x in 0 until w) { b[o + x] = col[x] * k; col[x] += t[p + x] - t[q + x] } }
                a = b
            }
            return a
        }
    }
}
