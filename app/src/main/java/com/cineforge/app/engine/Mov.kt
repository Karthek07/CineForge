package com.cineforge.app.engine

import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** The video track of a MOV / MP4 file, read directly: for codecs the phone doesn't list at all. */
class Mov(private val ch: FileChannel) {
    var codec = ""; private set
    var width = 0; private set
    var height = 0; private set
    var rotation = 0; private set
    /** Per frame: place in the file, size, time (µs). */
    var offsets = LongArray(0); private set
    var sizes = IntArray(0); private set
    var times = LongArray(0); private set
    var durationUs = 0L; private set

    private fun read(at: Long, n: Int): ByteBuffer { val b = ByteBuffer.allocate(n); var p = at; while (b.hasRemaining()) { val r = ch.read(b, p); if (r <= 0) break; p += r }; b.flip(); return b }
    private fun name(b: ByteBuffer, at: Int) = String(CharArray(4) { (b.get(at + it).toInt() and 255).toChar() })

    private inline fun boxes(b: ByteBuffer, from: Int, to: Int, f: (String, Int, Int) -> Unit) {
        var p = from
        while (p + 8 <= to) { var s = b.getInt(p).toLong() and 0xFFFFFFFFL; var h = 8; if (s == 1L && p + 16 <= to) { s = b.getLong(p + 8); h = 16 } else if (s == 0L) s = (to - p).toLong(); if (s < h || p + s > to) return; f(name(b, p + 4), p + h, (p + s).toInt()); p += s.toInt() }
    }

    /** Reads the index; false when there is no video track. */
    fun open(): Boolean {
        var p = 0L; val end = ch.size(); var moov: ByteBuffer? = null
        while (p + 8 <= end) {
            val h = read(p, 16); if (h.remaining() < 8) break
            var s = h.getInt(0).toLong() and 0xFFFFFFFFL; var hs = 8; if (s == 1L) { s = h.getLong(8); hs = 16 } else if (s == 0L) s = end - p
            if (s < hs) break
            if (name(h, 4) == "moov") { if (s > 400_000_000L) return false; moov = read(p + hs, (s - hs).toInt()); break }
            p += s
        }
        val m = moov ?: return false; var ok = false
        boxes(m, 0, m.limit()) { t, a, b -> if (t == "trak" && !ok) ok = trak(m, a, b) }
        return ok
    }

    private fun trak(m: ByteBuffer, a: Int, b: Int): Boolean {
        var video = false; var scale = 1000L; var st = -1 to -1; var rot = 0
        boxes(m, a, b) { t, x, y ->
            if (t == "tkhd") { val o = x + if (m.get(x).toInt() == 1) 52 else 40; if (o + 36 <= y) { val c = m.getInt(o); val s = m.getInt(o + 4); rot = when { c > 0 -> 0; c < 0 -> 180; s > 0 -> 90; else -> 270 } } }
            if (t == "mdia") boxes(m, x, y) { u, i, j ->
                if (u == "mdhd") scale = (if (m.get(i).toInt() == 1) m.getInt(i + 20) else m.getInt(i + 12)).toLong().coerceAtLeast(1)
                if (u == "hdlr" && name(m, i + 8) == "vide") video = true
                if (u == "minf") boxes(m, i, j) { v, k, l -> if (v == "stbl") st = k to l }
            }
        }
        if (!video || st.first < 0) return false
        rotation = rot; var fixed = 0; var n = 0; var stsc = 0; var chunks = LongArray(0); var dur = LongArray(0); var ctts: IntArray? = null
        boxes(m, st.first, st.second) { t, x, y -> when (t) {
            "stsd" -> { codec = name(m, x + 12); width = m.getShort(x + 8 + 32).toInt() and 0xFFFF; height = m.getShort(x + 8 + 34).toInt() and 0xFFFF }
            "stsz" -> { fixed = m.getInt(x + 4); n = m.getInt(x + 8).coerceIn(0, 50_000_000); sizes = if (fixed != 0) IntArray(n) { fixed } else { n = minOf(n, (y - x - 12) / 4); IntArray(n) { m.getInt(x + 12 + it * 4) } } }
            "stco" -> { val c = minOf(m.getInt(x + 4), (y - x - 8) / 4); chunks = LongArray(c) { m.getInt(x + 8 + it * 4).toLong() and 0xFFFFFFFFL } }
            "co64" -> { val c = minOf(m.getInt(x + 4), (y - x - 8) / 8); chunks = LongArray(c) { m.getLong(x + 8 + it * 8) } }
            "stsc" -> stsc = x
            "stts" -> { val c = m.getInt(x + 4); val l = ArrayList<Long>(); var at = 0L; for (i in 0 until c) { val k = m.getInt(x + 8 + i * 8); val d = m.getInt(x + 12 + i * 8).toLong() and 0xFFFFFFFFL; if (l.size + k > 50_000_000) break; repeat(k) { l += at; at += d } }; l += at; dur = l.toLongArray() }
        } }
        if (n == 0 || stsc == 0 || chunks.isEmpty()) return false
        offsets = LongArray(n); var s = 0; val c = m.getInt(stsc + 4)
        for (e in 0 until c) {
            val first = m.getInt(stsc + 8 + e * 12) - 1; val per = m.getInt(stsc + 12 + e * 12); val until = if (e + 1 < c) m.getInt(stsc + 8 + (e + 1) * 12) - 1 else chunks.size
            for (k in first until minOf(until, chunks.size)) { var o = chunks[k]; repeat(per) { if (s < n) { offsets[s] = o; o += sizes[s]; s++ } } }
        }
        times = LongArray(n) { (dur.getOrElse(it) { _ -> it.toLong() * scale / 30 }) * 1_000_000L / scale }
        durationUs = (dur.lastOrNull() ?: 0L) * 1_000_000L / scale
        return true
    }

    fun frame(i: Int, into: ByteArray?): ByteArray { val b = read(offsets[i], sizes[i]); val a = if (into != null && into.size == b.remaining()) into else ByteArray(b.remaining()); b.get(a); return a }
}
