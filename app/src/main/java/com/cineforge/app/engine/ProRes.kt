package com.cineforge.app.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * ProRes (422 Proxy / LT / 422 / HQ and 4444, progressive or interlaced) in plain Kotlin: Android has no decoder for it.
 * Every slice stands alone, so [decode] can be spread over threads row by row. Output: 10-bit planes.
 */
class ProRes {
    /** Planes with 10-bit values; chroma is half as wide in 4:2:2. */
    class Frame(val w: Int, val h: Int, val c444: Boolean) {
        val stride = (w + 15) / 16 * 16; val rows = (h + 31) / 32 * 32
        val cStride = if (c444) stride else stride / 2
        val y = ShortArray(stride * rows); val u = ShortArray(cStride * rows); val v = ShortArray(cStride * rows)
        var primaries = 2; var transfer = 2; var matrix = 2
    }

    private class Slice(val at: Int, val size: Int, val mbX: Int, val mbY: Int, val mbs: Int, val field: Int)

    /** Decodes the frame at [d]. [run] gets the pieces of work and must run them all (in parallel if it likes). */
    fun decode(d: ByteArray, reuse: Frame?, run: (List<() -> Unit>) -> Unit): Frame {
        fun u8(i: Int) = d[i].toInt() and 255
        fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
        fun u32(i: Int) = (u16(i) shl 16) or u16(i + 2)
        require(d.size > 28 && u32(4) == 0x69637066) { "not a ProRes frame" }
        val hs = u16(8); val w = u16(16); val h = u16(18); val fl = u8(20); val c444 = (fl shr 6) == 3; val inter = (fl shr 2) and 3
        val f = if (reuse != null && reuse.w == w && reuse.h == h && reuse.c444 == c444) reuse else Frame(w, h, c444)
        f.primaries = u8(22); f.transfer = u8(23); f.matrix = u8(24)
        var p = 28; val q = u8(27); val qy = IntArray(64) { 4 }; val qc = IntArray(64) { 4 }
        if (q and 2 != 0) { for (i in 0 until 64) qy[i] = u8(p + i); p += 64 }
        if (q and 1 != 0) { for (i in 0 until 64) qc[i] = u8(p + i) } else qy.copyInto(qc)
        var at = 8 + hs; val fields = if (inter == 0) 1 else 2; val slices = ArrayList<Slice>()
        val mbW = (w + 15) / 16
        for (n in 0 until fields) {
            val ph = u8(at) shr 3; val size = u32(at + 1); val lg = u8(at + 7) shr 4
            val fh = if (fields == 1) h else (h + 1) / 2; val mbH = (fh + 15) / 16
            var count = 0; for (y in 0 until mbH) { var x = 0; var k = 1 shl lg; while (x < mbW) { while (mbW - x < k) k = k shr 1; count++; x += k } }
            var data = at + ph + count * 2; var idx = at + ph
            for (y in 0 until mbH) { var x = 0; var k = 1 shl lg; while (x < mbW) { while (mbW - x < k) k = k shr 1; val s = u16(idx); idx += 2; slices += Slice(data, s, x, y, k, if (fields == 1) -1 else if (inter == 1) n else 1 - n); data += s; x += k } }
            at += size
        }
        run(slices.groupBy { it.field * 10000 + it.mbY }.values.map { row -> { val w0 = Work(); for (s in row) slice(d, s, f, qy, qc, if (inter == 0) SCAN else SCAN_I, w0) } })
        return f
    }

    private class Work { val coef = IntArray(64 * 32); val t = FloatArray(64); val o = FloatArray(64) }

    private fun slice(d: ByteArray, s: Slice, f: Frame, qy: IntArray, qc: IntArray, scan: IntArray, w: Work) {
        if (s.size < 6 || s.at + s.size > d.size) return
        val hs = (d[s.at].toInt() and 255) shr 3; var q = (d[s.at + 1].toInt() and 255).coerceIn(1, 224); if (q > 128) q = (q - 96) shl 2
        fun u16(i: Int) = ((d[i].toInt() and 255) shl 8) or (d[i + 1].toInt() and 255)
        val ys = u16(s.at + 2); val us = u16(s.at + 4); val vs = if (hs > 7) u16(s.at + 6) else s.size - ys - us - hs
        val mul = if (s.field < 0) 1 else 2; val off = max(0, s.field)
        val o0 = s.at + hs
        plane(d, o0, ys, s.mbs * 4, qy, q, scan, w) { i, b -> val mb = i shr 2; put(b, f.y, ((s.mbY * 16 + (if (i and 2 != 0) 8 else 0)) * mul + off) * f.stride + (s.mbX + mb) * 16 + (if (i and 1 != 0) 8 else 0), f.stride * mul) }
        val per = if (f.c444) 4 else 2; val cw = if (f.c444) 16 else 8
        fun chroma(at: Int, size: Int, out: ShortArray) = plane(d, at, size, s.mbs * per, qc, q, scan, w) { i, b -> val mb = i / per; val k = i % per
            put(b, out, ((s.mbY * 16 + (if (k and 1 != 0) 8 else 0)) * mul + off) * f.cStride + (s.mbX + mb) * cw + (if (k and 2 != 0) 8 else 0), f.cStride * mul) }
        chroma(o0 + ys, us, f.u); chroma(o0 + ys + us, vs, f.v)
    }

    /** Bits, most significant first. */
    private class Bits(val d: ByteArray, at: Int, size: Int) {
        var pos = at * 8L; val end = (at + size) * 8L
        fun show(): Int { val i = (pos shr 3).toInt(); val s = (pos and 7).toInt(); var v = 0L; for (k in 0..4) v = (v shl 8) or (if (i + k < d.size && (i + k) * 8L < end) (d[i + k].toLong() and 255) else 0L); return ((v shl (24 + s)) ushr 32).toInt() }
        fun left() = end - pos
    }

    private fun word(b: Bits, book: Int): Int {
        val v = b.show(); val sw = book and 3; val rice = book shr 5; val exp = (book shr 2) and 7
        val q = Integer.numberOfLeadingZeros(v)
        if (q > sw) { val n = exp - sw + (q shl 1); if (n > 31) { b.pos = b.end; return 0 }; b.pos += n; return (v ushr (32 - n)) - (1 shl exp) + ((sw + 1) shl rice) }
        if (rice > 0) { val r = ((v shl (q + 1)) ushr (32 - rice)); b.pos += q + 1 + rice; return (q shl rice) + r }
        b.pos += q + 1; return q
    }

    private inline fun plane(d: ByteArray, at: Int, size: Int, blocks: Int, mat: IntArray, qs: Int, scan: IntArray, w: Work, out: (Int, FloatArray) -> Unit) {
        val c = w.coef; java.util.Arrays.fill(c, 0, blocks * 64, 0)
        if (size > 0) {
            val b = Bits(d, at, size)
            var code = word(b, 0xB8); var dc = (code shr 1) xor -(code and 1); c[0] = dc; code = 5; var sign = 0
            for (i in 1 until blocks) { code = word(b, DC[min(code, 6)]); sign = if (code != 0) sign xor -(code and 1) else 0; dc += (((code + 1) shr 1) xor sign) - sign; c[i * 64] = dc }
            val lg = 31 - Integer.numberOfLeadingZeros(blocks); val mask = blocks - 1; val all = 64 shl lg; var run = 4; var lev = 2; var pos = mask
            while (true) {
                val left = b.left(); if (left <= 0 || left < 32 && (b.show() ushr (32 - left).toInt()) == 0) break
                run = word(b, RUN[min(run, 15)]); pos += run + 1; if (pos >= all) break
                lev = word(b, LEV[min(lev, 9)]) + 1
                val neg = b.show() < 0; b.pos++
                c[((pos and mask) shl 6) + scan[pos shr lg]] = if (neg) -lev else lev
            }
        }
        for (i in 0 until blocks) { idct(c, i * 64, mat, qs, w.t, w.o); out(i, w.o) }
    }

    private fun idct(c: IntArray, o: Int, m: IntArray, q: Int, t: FloatArray, r: FloatArray) {
        for (y in 0 until 8) {
            val i = o + y * 8; val k = y * 8
            val a0 = c[i]; if (c[i + 1] or c[i + 2] or c[i + 3] or c[i + 4] or c[i + 5] or c[i + 6] or c[i + 7] == 0) { val v = a0 * m[k] * q * K0; for (x in 0 until 8) t[k + x] = v; continue }
            line((a0 * m[k] * q).toFloat(), (c[i + 1] * m[k + 1] * q).toFloat(), (c[i + 2] * m[k + 2] * q).toFloat(), (c[i + 3] * m[k + 3] * q).toFloat(), (c[i + 4] * m[k + 4] * q).toFloat(), (c[i + 5] * m[k + 5] * q).toFloat(), (c[i + 6] * m[k + 6] * q).toFloat(), (c[i + 7] * m[k + 7] * q).toFloat(), t, k, 1)
        }
        for (x in 0 until 8) line(t[x], t[x + 8], t[x + 16], t[x + 24], t[x + 32], t[x + 40], t[x + 48], t[x + 56], r, x, 8)
    }

    private fun line(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float, g: Float, h: Float, o: FloatArray, at: Int, st: Int) {
        val s0 = (a + e) * K0; val s1 = (a - e) * K0; val s2 = c * K2 + g * K6; val s3 = c * K6 - g * K2
        val e0 = s0 + s2; val e3 = s0 - s2; val e1 = s1 + s3; val e2 = s1 - s3
        val o0 = b * K1 + d * K3 + f * K5 + h * K7; val o1 = b * K3 - d * K7 - f * K1 - h * K5; val o2 = b * K5 - d * K1 + f * K7 + h * K3; val o3 = b * K7 - d * K5 + f * K3 - h * K1
        o[at] = e0 + o0; o[at + st] = e1 + o1; o[at + 2 * st] = e2 + o2; o[at + 3 * st] = e3 + o3; o[at + 4 * st] = e3 - o3; o[at + 5 * st] = e2 - o2; o[at + 6 * st] = e1 - o1; o[at + 7 * st] = e0 - o0
    }

    private fun put(b: FloatArray, out: ShortArray, at: Int, stride: Int) {
        for (y in 0 until 8) { val p = at + y * stride; if (p + 8 > out.size) return; for (x in 0 until 8) { val v = (b[y * 8 + x] * SCALE + 512.5f).toInt(); out[p + x] = (if (v < 4) 4 else if (v > 1019) 1019 else v).toShort() } }
    }

    companion object {
        /** Quantised coefficients → 10-bit samples. */
        private const val SCALE = 0.25f
        private fun k(n: Int) = (cos(n * PI / 16) / 2).toFloat()
        private val K0 = (sqrt(0.125)).toFloat(); private val K1 = k(1); private val K2 = k(2); private val K3 = k(3); private val K5 = k(5); private val K6 = k(6); private val K7 = k(7)
        private val DC = intArrayOf(0x04, 0x28, 0x28, 0x4D, 0x4D, 0x70, 0x70)
        private val RUN = intArrayOf(0x06, 0x06, 0x05, 0x05, 0x04, 0x29, 0x29, 0x29, 0x29, 0x28, 0x28, 0x28, 0x28, 0x28, 0x28, 0x4C)
        private val LEV = intArrayOf(0x04, 0x0A, 0x05, 0x06, 0x04, 0x28, 0x28, 0x28, 0x28, 0x4C)
        private val SCAN_I = intArrayOf(0, 8, 1, 9, 16, 24, 17, 25, 2, 10, 3, 11, 18, 26, 19, 27, 32, 40, 33, 34, 41, 48, 56, 49, 42, 35, 43, 50, 57, 58, 51, 59, 4, 12, 5, 6, 13, 20, 28, 21, 14, 7, 15, 22, 29, 36, 44, 37, 30, 23, 31, 38, 45, 52, 60, 53, 46, 39, 47, 54, 61, 62, 55, 63)
        private val SCAN = intArrayOf(0, 1, 8, 9, 2, 3, 10, 11, 16, 17, 24, 25, 18, 19, 26, 27, 4, 5, 12, 20, 13, 6, 7, 14, 21, 28, 29, 22, 15, 23, 30, 31, 32, 33, 40, 48, 41, 34, 35, 42, 49, 56, 57, 50, 43, 36, 37, 44, 51, 58, 59, 52, 45, 38, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63)
    }
}
