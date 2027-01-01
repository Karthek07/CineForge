package com.cineforge.app.engine

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** One memory: a photo, or a few seconds of a video starting at [startMs]. */
@Serializable
data class MemoryItem(val uri: String, val image: Boolean = false, val startMs: Long = 0L, val lenMs: Long = 0L, val w: Int = 0, val h: Int = 0)

/** Memories on a main clip: the shot of the person, and around / behind / inside them their photos and videos. */
@Serializable
data class Memories(
    val style: Int = 0,
    val items: List<MemoryItem> = emptyList(),
    val line1: String = "THANK YOU",
    val line2: String = "2026",
    val title: Boolean = true,
    /** What's behind everything: 0 = as the style wants it, else see [BACKS]. */
    val back: Int = 0,
    /** The person stands in front of the memories (they're cut out of the clip for it). */
    val front: Boolean = false,
    val many: Float = 0.6f,
    val size: Float = 0.5f,
    val speed: Float = 0.5f,
    /** Flashes, shake, glow, film dust. */
    val punch: Float = 0.6f,
    val seed: Int = 1,
    /** New memories come on the beat of the music. */
    val beat: Boolean = false,
    /** The shot stays whole when its shape isn't the film's; otherwise it's zoomed to fill the frame, with the person in it. */
    val whole: Boolean = false,
) {
    val look get() = MemoryStyle.of(style)
    /** Something in this look needs the person cut out of the shot. */
    val needsCut get() = front || look.needsPerson || look == MemoryStyle.WALL || back == 2 || back == 3

    companion object {
        /** "2026" in the first months of 2027: memories are about the year that was. */
        fun year(): String { val c = java.util.Calendar.getInstance(); return (c.get(java.util.Calendar.YEAR) - if (c.get(java.util.Calendar.MONTH) < 3) 1 else 0).toString() }
        val BACKS = listOf("Style's own", "My video", "Sunset", "Night", "Black & white", "Dark", "White")
        const val MAX = 40
    }
}

/** The styles, in the order of the panel. [big] = memories fill (most of) the picture, so they're kept in a larger size too. */
enum class MemoryStyle(val title: String, val about: String, val big: Boolean, val front: Boolean, val needsPerson: Boolean, val line1: String = "THANK YOU", val line2: String = "2026") {
    WALL("Memory wall", "Small clips appear around you one by one", false, false, false),
    FLASHBACK("Flashback", "You stay, your memories play behind you", true, true, true),
    HIT("Memory hit", "Photos and videos slam in, faster and faster", true, false, false),
    FLOAT("Floating behind", "Memories drift behind you, with a big title", false, true, true, "MEMORIES"),
    INSIDE("Inside me", "Memories play inside your silhouette", true, true, true),
    RING("Ring", "Memories circle around you", false, true, true),
    TUNNEL("Time tunnel", "You fly through your memories", false, true, false),
    FILM("Film strip", "Rolls of film run past you", false, true, false),
    POLAROID("Polaroids", "Instant photos drop on the table and develop", false, false, false),
    YEAR("Big year", "Memories play inside the numbers, then you fly through", true, false, false),
    PROJECTOR("Old projector", "An old film of your memories on the wall behind you", true, true, true),
    GLASS("Broken glass", "Memories float around you in pieces of glass", false, true, false);

    companion object { fun of(i: Int) = entries.getOrElse(i) { WALL } }
}

/** A written line as the painter measured it: width / height of its picture, where each letter is (x0, x1 in 0..1), and a letter with a hole in it (−1 = none). */
class MemText(val aspect: Float, val cells: FloatArray, val hole: Int = -1) { val count get() = cells.size / 2 }

/** One picture, letter or shape in space. Units: the frame is 1 high, the middle is 0,0, y goes down, z comes towards you. */
class MemSprite(
    /** Index of the memory, [HERO] = the clip itself, [NONE] = no picture. */
    @JvmField var mem: Int = NONE,
    /** Seconds into that memory. */
    @JvmField var tm: Float = 0f,
    @JvmField var x: Float = 0f, @JvmField var y: Float = 0f, @JvmField var z: Float = 0f,
    @JvmField var w: Float = 1f, @JvmField var h: Float = 1f,
) {
    @JvmField var kind = PLAIN
    @JvmField var big = false
    @JvmField var rx = 0f; @JvmField var ry = 0f; @JvmField var rz = 0f
    @JvmField var alpha = 1f
    /** Corner radius, border width (frame heights) and the border's grey. */
    @JvmField var round = 0f; @JvmField var border = 0f; @JvmField var borderCol = 1f
    /** Drop shadow: strength, softness, offset down. */
    @JvmField var shadow = 0f; @JvmField var shadowSoft = 0.03f; @JvmField var shadowY = 0.012f
    /** Look of the picture: colour, brightness, tint, lifted blacks, added light. */
    @JvmField var sat = 1f; @JvmField var gain = 1f; @JvmField var tr = 1f; @JvmField var tg = 1f; @JvmField var tb = 1f
    @JvmField var fade = 0f; @JvmField var light = 0f
    /** Blur (frame heights), motion blur (frame heights, along x and y of the picture). */
    @JvmField var blur = 0f; @JvmField var mx = 0f; @JvmField var my = 0f
    @JvmField var zoom = 1f; @JvmField var panX = 0f; @JvmField var panY = 0f
    /** Text: line and part of it. */
    @JvmField var line = -1; @JvmField var u0 = 0f; @JvmField var u1 = 1f
    /** Instant photo: 0 = just out of the camera, 1 = developed. */
    @JvmField var dev = 1f
    /** Glass: 5 corners (x, y in sprite units, clockwise), and how the light falls. */
    @JvmField var poly: FloatArray? = null; @JvmField var glare = 0f
    /** Soft edge (frame heights), for projected light. */
    @JvmField var soft = 0f

    companion object {
        const val HERO = -2; const val NONE = -1
        const val PLAIN = 0; const val POLAROID = 1; const val FILM = 2; const val GLASS = 3; const val TEXT = 4; const val GLYPH = 5
    }
}

/** Everything one frame shows, back to front. */
class MemScene {
    /** Background: see [VIDEO] …; its look when it's the clip itself. */
    var bg = VIDEO; var bgBlur = 0f; var bgSat = 1f; var bgGain = 1f; var bgR = 1f; var bgG = 1f; var bgB = 1f; var bgFade = 0f
    /** Sun / moon place (0..1, y down) and strength. */
    var sunX = 0.5f; var sunY = 0.3f; var sun = 1f
    val back = ArrayList<MemSprite>(64)
    /** The person, drawn again over [back]: 0 = not. [dark] = silhouette, [rim] = light around the edge, [wrap] = light from behind, [cast] = soft shadow on what's behind. */
    var person = 0f; var dark = 0f; var rim = 0f; var wrap = 0f; var cast = 0f; var pSat = 1f; var pGain = 1f
    /** Memories inside the person: two big ones and the mix between them. */
    var inA: MemSprite? = null; var inB: MemSprite? = null; var inMix = 0f; var inside = 0f
    /** Projected light falling on the person (the last [back] picture). */
    var spill = 0f
    val front = ArrayList<MemSprite>(64)
    /** Camera: how far away (1 = a picture at z 0 has its own size), where, and its roll. */
    var camD = 1f; var camX = 0f; var camY = 0f; var camZ = 0f; var roll = 0f
    /** Additive light: beam with dust, flying dust, each 0..1. */
    var beam = 0f; var dust = 0f; var stars = 0f; var starT = 0f
    /** The finished picture. */
    var zoom = 1f; var dx = 0f; var dy = 0f; var rot = 0f
    var flash = 0f; var black = 0f; var radial = 0f; var chroma = 0f; var vignette = 0.25f; var grain = 0.25f; var glow = 0f
    var leak = 0f; var leakT = 0f; var flicker = 1f; var scratch = 0f; var time = 0f
    /** Edge glow of the light the person walks into. */
    val sunsetLike get() = bg == SUNSET || bg == NIGHT

    companion object { const val VIDEO = 0; const val SUNSET = 1; const val NIGHT = 2; const val DARK = 3; const val WHITE = 4; const val ROOM = 5; const val TABLE = 6 }
}

/**
 * Decides what every frame looks like: pure maths of time, so the preview, a seek and the export always show the same.
 * [n] = memories there are, [aspect] = width / height of the film, [dur] = length of the clip in seconds,
 * [person] = a cut-out of the person exists, [beats] = beats of the music inside the clip (seconds).
 */
class MemoryDirector(
    private val m: Memories, private val n: Int, private val aspect: Float, private val dur: Float,
    private val person: Boolean, private val beats: FloatArray = FloatArray(0),
    /** Where the sky beside the person's head is free (0..1 of the width): the sun stands there. */
    private val freeX: Float = 0.3f,
    private val text: (Int) -> MemText?,
) {
    private val style = MemoryStyle.of(m.style)
    private val a = aspect
    /** Upright films: pictures keep their share of the width. */
    private val k = if (a >= 1f) 1f else (a / 1f).pow(0.62f)
    private val sizeK = 0.62f + 0.76f * m.size.coerceIn(0f, 1f)
    private val v = 0.45f + 1.1f * m.speed.coerceIn(0f, 1f)
    private val many = m.many.coerceIn(0f, 1f)
    private val punch = m.punch.coerceIn(0f, 1f)
    private val front = m.front && person

    fun at(t0: Float): MemScene {
        val t = t0.coerceIn(0f, dur)
        val s = MemScene(); s.time = t
        if (n == 0) return s
        when (style) {
            MemoryStyle.WALL -> wall(s, t); MemoryStyle.FLASHBACK -> flashback(s, t); MemoryStyle.HIT -> hit(s, t)
            MemoryStyle.FLOAT -> float(s, t); MemoryStyle.INSIDE -> inside(s, t); MemoryStyle.RING -> ring(s, t)
            MemoryStyle.TUNNEL -> tunnel(s, t); MemoryStyle.FILM -> film(s, t); MemoryStyle.POLAROID -> polaroid(s, t)
            MemoryStyle.YEAR -> year(s, t); MemoryStyle.PROJECTOR -> projector(s, t); MemoryStyle.GLASS -> glass(s, t)
        }
        if (m.back != 0) background(s, m.back)
        s.grain *= 0.4f + punch; s.scratch *= 0.3f + punch * 1.1f
        return s
    }

    private fun background(s: MemScene, b: Int) {
        when (b) {
            1 -> { s.bg = MemScene.VIDEO; s.bgBlur = 0f; s.bgSat = 1f; s.bgGain = 1f; s.bgR = 1f; s.bgG = 1f; s.bgB = 1f; s.bgFade = 0f; s.dark = 0f }
            2 -> sunset(s); 3 -> { sunset(s); s.bg = MemScene.NIGHT }
            4 -> { s.bg = MemScene.VIDEO; s.bgSat = 0f; s.bgGain = 0.8f; s.bgR = 1f; s.bgG = 1f; s.bgB = 1f }
            5 -> { s.bg = MemScene.DARK; s.rim = max(s.rim, 0.35f) }
            6 -> { s.bg = MemScene.WHITE; s.vignette = 0.08f; s.rim = 0f }
        }
    }

    /** An evening sky with the sun low: the person stands dark in front of it. Without a cut-out the shot itself is toned. */
    private fun sunset(s: MemScene) {
        s.bg = MemScene.SUNSET; s.person = if (person) 1f else 0f; s.dark = 0.86f; s.rim = 0.9f; s.wrap = 0.35f
        s.sunX = freeX.coerceIn(0.1f, 0.9f); s.sunY = if (a >= 1f) 0.27f else 0.2f
    }

    // ---- small helpers ----------------------------------------------------------------------------------------

    private fun rnd(i: Int, j: Int): Float {
        var h = (i * 374761393 + j * 668265263 + m.seed * 144665521)
        h = (h xor (h ushr 13)) * 1274126177; h = h xor (h ushr 16)
        return (h and 0xFFFFFF) / 16777216f
    }
    private fun rr(i: Int, j: Int, lo: Float, hi: Float) = lo + (hi - lo) * rnd(i, j)
    private fun c01(x: Float) = x.coerceIn(0f, 1f)
    private fun smooth(x: Float): Float { val q = c01(x); return q * q * (3f - 2f * q) }
    private fun outCubic(x: Float): Float { val q = 1f - c01(x); return 1f - q * q * q }
    private fun outBack(x: Float): Float { val q = c01(x) - 1f; return 1f + 2.4f * q * q * q + 1.4f * q * q }
    private fun mix(p: Float, q: Float, x: Float) = p + (q - p) * x
    private fun fract(x: Float) = x - floor(x)

    /** The order memories come in: the picked order, each once before any comes again. */
    private fun mem(i: Int) = ((i % n) + n) % n
    private val order: IntArray by lazy { val l = (0 until n).toMutableList(); for (i in n - 1 downTo 1) { val j = (rnd(i, 977) * (i + 1)).toInt().coerceIn(0, i); val q = l[i]; l[i] = l[j]; l[j] = q }; l.toIntArray() }
    private fun shuffled(i: Int) = order[mem(i)]

    /** Times something new comes: on the beats when there are any, else every [first] s getting shorter to [last] s. */
    private fun cuts(from: Float, to: Float, first: Float, last: Float): FloatArray {
        val r = ArrayList<Float>()
        if (m.beat && beats.size > 2) {
            val gap = min(first, last) * 0.8f
            for (b in beats) if (b >= from && b < to && (r.isEmpty() || b - r.last() >= gap)) r += b
            if (r.size >= 2) return r.toFloatArray()
            r.clear()
        }
        var t = from
        while (t < to - 0.05f && r.size < 400) { r += t; t += mix(first, last, smooth((t - from) / max(0.1f, to - from))) }
        return r.toFloatArray()
    }
    private fun lastAt(c: FloatArray, t: Float): Int { var i = -1; for (q in c) { if (q <= t) i++ else break }; return i }

    /** A line of letters. [spread] pulls them apart at the start, [lift] lets them rise. */
    private fun write(out: MutableList<MemSprite>, line: Int, x: Float, y: Float, h: Float, t: Float, maxW: Float, z: Float = 0f, grey: Float = 1f, spread: Float = 0f, lift: Float = 0.35f, step: Float = 0.045f, len: Float = 0.5f, alpha: Float = 1f): Float {
        val q = text(line) ?: return 0f
        if (q.count == 0) return 0f
        val hh = min(h, maxW / q.aspect); val w = hh * q.aspect
        if (t <= 0f || alpha <= 0f) return w
        // White letters get a soft shade behind them, dark ones a soft glow, so they're readable on anything.
        out += MemSprite(MemSprite.NONE, 0f, x, y + hh * 0.05f, z, w, hh).apply { kind = MemSprite.TEXT; this.line = line; gain = if (grey > 0.5f) 0f else 1f; blur = hh * 0.3f; this.alpha = (if (grey > 0.5f) 0.64f else 0.85f) * alpha * smooth((t - 0.1f) / (len + step * q.count)) }
        for (i in 0 until q.count) {
            val u0 = q.cells[i * 2]; val u1 = q.cells[i * 2 + 1]
            if (u1 - u0 < 1e-5f) continue
            val p = outCubic((t - i * step) / len); if (p <= 0f) continue
            val cx = (u0 + u1) / 2f - 0.5f
            out += MemSprite(MemSprite.NONE, 0f, x + cx * w * (1f + spread * (1f - p)), y + lift * hh * (1f - p), z, (u1 - u0) * w, hh).apply {
                kind = MemSprite.TEXT; this.line = line; this.u0 = u0; this.u1 = u1; this.alpha = p * alpha; gain = if (grey > 0.9f) 1.14f else grey; blur = (1f - p) * 0.006f
            }
        }
        return w
    }

    /** The title of the reel: small line, big line, "++" and a blinking "rec ●". */
    private fun title(s: MemScene, t: Float, y: Float, t2: Float, t1: Float, big: Float = 0.085f, rec: Boolean = true, grey: Float = 1f, out: Float = Float.MAX_VALUE, side: Boolean = false, plate: Float = 0f) {
        if (!m.title) return
        val fade = 1f - smooth((t - out) / 0.4f)
        // Wide films: on the free side of the person, so neither covers the other.
        val off = side && person && a >= 1.2f; val x = if (off) (if (freeX >= 0.5f) 1f else -1f) * a * 0.245f else 0f
        val maxW = if (off) a * 0.4f else a * 0.86f; val h0 = big * (if (off) 1.15f else 1f) * max(k, 0.72f); val hb = text(1)?.let { q -> min(h0, maxW / q.aspect) } ?: h0; val hs = min(h0 * 0.52f, hb * 0.78f)
        // Over a picture that fills the frame (it can be white): a soft dark patch under the words.
        if (plate > 0f && t > t2) { val pw = max((text(1)?.aspect ?: 0f) * hb, min(maxW, (text(0)?.aspect ?: 0f) * hs)); s.front += MemSprite(MemSprite.NONE, 0f, x, y - hb * 0.42f, 0f, pw + hb * 5.2f, hb * 7f).apply { round = hb * 3.2f; soft = hb * 3.2f; tr = 0.02f; tg = 0.018f; tb = 0.016f; this.alpha = plate * fade * smooth((t - t2) / 0.5f) } }
        val w = write(s.front, 1, x, y, hb, t - t2, maxW, grey = grey, alpha = fade)
        if (m.line1.isNotBlank()) write(s.front, 0, x, y - hb * 0.5f - max(hb * 0.18f, hs * 0.32f) - hs * 0.5f, hs, t - t1, maxW, grey = grey, spread = 0.9f, lift = 0f, alpha = fade)
        if (rec && m.line2.isNotBlank() && w > 0f) {
            val hr = hb * 0.34f; val yr = y + hb * 0.86f
            val a0 = c01((t - t2 - 0.35f) / 0.4f) * fade
            text(2)?.let { q -> write(s.front, 2, x - w / 2f + hr * q.aspect / 2f, yr, hr, t - t2 - 0.3f, maxW, grey = grey, lift = 0f, alpha = fade) }
            text(3)?.let { q -> write(s.front, 3, x + w / 2f - hr * q.aspect / 2f - hr * 0.95f, yr, hr, t - t2 - 0.3f, maxW, grey = grey, lift = 0f, step = 0f, alpha = fade) }
            val on = if (fract((t - t2) * 0.9f) < 0.62f) 1f else 0.25f
            s.front += MemSprite(MemSprite.NONE, 0f, x + w / 2f - hr * 0.3f, yr + hr * 0.04f, 0f, hr * 0.46f, hr * 0.46f).apply { round = hr * 0.23f; tr = 0.93f; tg = 0.1f; tb = 0.16f; alpha = a0 * on }
        }
    }

    /** A picture that appears small among others: shape and crop differ a little from one to the next. */
    private fun shapeOf(i: Int, j: Int): Float { val r = rnd(i, j); return if (r < 0.66f) 1.78f else if (r < 0.8f) 1.33f else if (r < 0.92f) 0.8f else 3.6f }

    // ---- the styles -------------------------------------------------------------------------------------------

    /** The reel: small clips fade in all around, the camera slowly moves in, a title in the middle. */
    private fun wall(s: MemScene, t: Float) {
        sunset(s); s.glow = 0.35f; s.leak = 0.25f * punch; s.leakT = t * 0.12f; s.vignette = 0.3f
        if (front) s.person = 1f
        val rows = if (a >= 1f) 5 else 7; val cols = max(3, (a * rows * 0.56f).roundToInt())
        val cells = rows * cols; val want = (cells * (0.35f + 0.6f * many)).roundToInt().coerceIn(6, cells)
        val cw = a * 1.06f / cols; val ch = 1.04f / rows
        val tileW = min(cw * 0.98f, 0.315f) * (0.72f + 0.56f * m.size)
        val appear = min(dur * 0.42f, 4.2f) / v
        val list = if (front) s.back else s.front
        // A shuffled grid keeps them apart; the middle stays free for the title.
        val cellsOrder = (0 until cells).sortedBy { rnd(it, 11) }.filter { c ->
            val cx = ((c % cols) + 0.5f) * cw - a * 0.53f; val cy = ((c / cols) + 0.5f) * ch - 0.52f
            !(m.title && abs(cy) < ch * 0.45f && abs(cx) < cw * 0.55f)
        }.take(want)
        cellsOrder.forEachIndexed { slot, c ->
            val life = rr(slot, 21, 4.5f, 8f) / v; val first = 0.3f + appear * (slot + rnd(slot, 22)) / want
            if (t < first) return@forEachIndexed
            val gap = rr(slot, 23, 0.15f, 0.9f)
            val gen = floor((t - first) / (life + gap)).toInt(); val born = first + gen * (life + gap); val dt = t - born
            if (dt > life) return@forEachIndexed
            // Later ones come in a neighbouring spot.
            val jx = rr(slot + gen * 131, 24, -0.22f, 0.22f); val jy = rr(slot + gen * 131, 25, -0.24f, 0.24f)
            val px = ((c % cols) + 0.5f + jx) * cw - a * 0.53f; val py = ((c / cols) + 0.5f + jy) * ch - 0.52f
            val shape = shapeOf(slot + gen * 17, 26); val sc = rr(slot + gen * 7, 27, 0.82f, 1.14f)
            val w0 = tileW * sc * (if (shape < 1f) 0.52f else if (shape < 1.5f) 0.86f else if (shape > 3f) 1.05f else 1f); val h0 = w0 / shape
            // Towards the camera: everything grows and drifts outwards, near ones more.
            val near = rr(slot, 28, 0.7f, 1.5f); val grow = 1f / (1f - 0.034f * v * near * min(dt, 9f)).coerceAtLeast(0.4f)
            val p = smooth(dt / (0.55f / v)); val q = smooth((life - dt) / 0.45f)
            list += MemSprite(shuffled(slot + gen * want), dt + rnd(slot, 29) * 1.5f, px * grow, py * grow, 0f, w0 * grow, h0 * grow).apply { alpha = p * q; gain = 0.98f; zoom = 1.03f; blur = (1f - p) * 0.004f; shadow = 0.16f * p * q; shadowSoft = 0.02f; shadowY = 0.004f }
        }
        title(s, t, 0f, t2 = min(dur * 0.26f, 1.9f), t1 = min(dur * 0.55f, 4.2f))
        // It starts with a flash.
        s.flash = exp(-t * 6.5f) * (0.25f + 0.75f * punch); s.zoom = 1f + 0.06f * exp(-t * 4f) + 0.012f * t / max(1f, dur) * v
        s.radial = 0.5f * exp(-t * 6f) * punch
    }

    /** The person stays as they are; behind them the place turns into one memory after another. */
    private fun flashback(s: MemScene, t: Float) {
        val from = min(dur * 0.16f, 1.1f); val to = max(from + 0.6f, dur - min(dur * 0.12f, 0.8f))
        val c = cuts(from, to, 1.15f / v, 0.62f / v); val j = lastAt(c, t); val inside = j >= 0 && t < to
        s.vignette = 0.38f; s.grain = 0.35f
        val dtc = if (j >= 0) t - c[j] else 99f
        if (inside) {
            fun shot(i: Int, al: Float) {
                val d = t - c[i]; val len = (if (i + 1 < c.size) c[i + 1] else to) - c[i]; val p = d / max(0.2f, len)
                val dir = if (i % 2 == 0) 1f else -1f
                s.back += MemSprite(mem(i), d, 0f, 0f, 0f, a * 1.002f, 1.002f).apply { big = true; zoom = 1.07f + 0.09f * (if (i % 3 == 1) 1f - p else p); panX = dir * 0.02f * (p - 0.5f); sat = 0.82f; tr = 1.05f; tg = 1f; tb = 0.92f; fade = 0.05f; gain = 0.96f; blur = 0.0016f + 0.012f * exp(-d * 14f); alpha = al }
            }
            if (j > 0 && dtc < 0.1f) shot(j - 1, 1f)
            shot(j, if (j > 0) c01(dtc / 0.08f) else 1f)
            if (person) { s.person = 1f; s.wrap = 0.55f; s.pGain = 0.98f; s.cast = 0.18f }
            // No cut-out: the shot itself comes back for a moment between the memories.
            else if (j % 2 == 1 && dtc > 0.34f) s.back.clear()
        } else { s.bgGain = 1f }
        val hit = if (inside) exp(-dtc * 9f) else if (t >= to) exp(-(t - to) * 7f) else 0f
        s.flash = hit * (0.2f + 0.7f * punch); s.radial = hit * 0.55f * punch; s.chroma = hit * 0.5f * punch
        s.zoom = 1.015f + 0.035f * hit * punch + 0.02f * t / max(1f, dur); s.leak = (if (inside) 0.3f else 0f) * punch; s.leakT = t * 0.35f + j * 0.37f
        title(s, t, 0.3f, t2 = max(0.2f, to - 1.6f), t1 = max(0.5f, to - 1.2f), big = 0.1f, rec = false, side = true, plate = 0.55f)
    }

    /** Pictures slam onto the shot, faster and faster, then burst away. */
    private fun hit(s: MemScene, t: Float) {
        val end = max(0.8f, dur - min(1.15f, dur * 0.28f))
        val c = cuts(min(0.45f, dur * 0.1f), end - 0.15f, 0.72f / v, 0.26f / v); val j = lastAt(c, t)
        val q = outCubic((t - end) / 0.75f); val gone = t > end
        val on = smooth((t - (c.firstOrNull() ?: 0f)) / 0.3f) * (1f - smooth((t - end) / 0.6f))
        s.bgSat = 1f - 0.85f * on; s.bgGain = 1f - 0.45f * on; s.bgBlur = 0.55f * on; s.vignette = 0.25f + 0.2f * on; s.grain = 0.35f
        val list = if (front) s.back else s.front
        if (front) { s.person = 1f; s.wrap = 0.3f; s.cast = 0.35f }
        val fit = if (a >= 1f) 0.6f else 0.9f * a / 1.5f
        for (i in max(0, j - 6)..j) {
            if (i < 0) continue
            val d = t - c[i]; val p = outBack(d / 0.24f); val age = j - i
            val shape = if (a < 1f) (if (rnd(i, 41) < 0.4f) 0.8f else 1.33f) else (if (rnd(i, 41) < 0.25f) 1.2f else 1.6f)
            val h0 = fit * sizeK * 0.98f * (if (shape < 1f) 1.35f else 1f); val w0 = h0 * shape
            var px = rr(i, 42, -0.5f, 0.5f) * max(0.05f, a - w0) * 0.62f; var py = rr(i, 43, -0.5f, 0.5f) * max(0.05f, 1f - h0) * 0.62f
            var sc = mix(2.1f, 1f, p) * (1f + 0.018f * d); var al = c01(d / 0.05f); var rz = rr(i, 44, -0.13f, 0.13f) * mix(2.2f, 1f, p)
            if (gone) { val g = q * (1.4f + rnd(i, 45)); val l = max(0.06f, sqrt(px * px + py * py)); px += px / l * g * a * 0.9f; py += py / l * g * 0.9f; sc *= 1f + 1.6f * q; rz += (rnd(i, 46) - 0.5f) * 1.6f * q; al *= 1f - smooth((q - 0.55f) / 0.45f) }
            list += MemSprite(mem(i), d, px, py, 0f, w0 * sc, h0 * sc).apply { big = true; this.rz = rz; alpha = al; border = 0.011f; round = 0.004f; gain = 1f - 0.11f * min(age, 5); sat = 1f - 0.1f * min(age, 5); shadow = 0.6f * al; shadowSoft = 0.05f; shadowY = 0.018f; blur = 0.012f * (1f - c01(d / 0.2f)); light = 0.6f * exp(-d * 11f) * punch; my = 0.03f * (1f - c01(d / 0.16f)) }
        }
        if (j >= 0 && !gone) { val d = t - c[j]; val e = exp(-d * 10f) * punch; s.dx = 0.022f * e * sin(d * 74f + j); s.dy = 0.02f * e * cos(d * 61f + j * 2f); s.rot = 0.012f * e * sin(d * 50f); s.zoom = 1.03f + 0.05f * e; s.flash = 0.5f * exp(-d * 13f) * punch; s.radial = 0.5f * e; s.chroma = 0.5f * e }
        else s.zoom = 1.03f
        if (gone) { val e = exp(-(t - end) * 5f) * punch; s.flash = 0.85f * e; s.radial = 0.9f * e; s.zoom = 1.03f + 0.08f * e }
        title(s, t, if (front) 0.33f else 0.02f, t2 = end + 0.12f, t1 = end + 0.3f, big = 0.13f, rec = false)
    }

    /** Memories drift by behind the person, near and far, with a big word between them. */
    private fun float(s: MemScene, t: Float) {
        s.bgSat = 0.12f; s.bgGain = 0.58f; s.bgBlur = 0.5f; s.vignette = 0.35f; s.glow = 0.3f; s.dust = 0.35f * punch
        if (person) { s.person = 1f; s.cast = 0.4f; s.wrap = 0.3f }
        val cnt = (7 + 9 * many).roundToInt(); val all = ArrayList<MemSprite>(cnt)
        for (i in 0 until cnt) {
            val far = (i + 0.5f) / cnt                                  // 0 = far … 1 = near
            val w0 = mix(0.24f, 0.5f, far) * sizeK * k; val shape = shapeOf(i, 52).let { if (it > 3f) 1.78f else it }; val h0 = w0 / shape.coerceAtLeast(1f)
            val span = a + w0 + 0.3f; val sp = mix(0.035f, 0.1f, far) * v * (if (i % 2 == 0) 1f else 0.8f)
            val x = fract(rnd(i, 53) + i * 0.381966f + sp * t / span) * span - span / 2f
            val y = (fract(i * 0.618034f + rnd(i, 54) * 0.2f) - 0.5f) * 0.94f + 0.018f * sin(t * 0.8f + i * 1.7f)
            val p = smooth((t - 0.15f - 0.9f * rnd(i, 55)) / 0.7f); if (p <= 0f) continue
            all += MemSprite(shuffled(i), t + rnd(i, 56) * 2f, x, y + 0.05f * (1f - p), 0f, if (shape < 1f) w0 * 0.62f else w0, if (shape < 1f) w0 * 0.62f / shape else h0).apply {
                alpha = p * mix(0.75f, 1f, far); rz = 0.05f * sin(t * 0.5f + i * 2.1f) + rr(i, 57, -0.06f, 0.06f); ry = 0.3f * sin(t * 0.45f + i * 1.3f); round = 0.008f; blur = mix(0.0055f, 0f, c01(far * 1.5f)); gain = mix(0.72f, 1.02f, far); shadow = 0.5f * p; shadowSoft = 0.05f; shadowY = 0.02f
            }
        }
        val word = ArrayList<MemSprite>()
        if (m.title) {
            val y = if (a >= 1f) -0.08f else -0.34f
            write(word, BIG, 0f, y, 0.4f * (if (a >= 1f) 1f else 0.9f), t - min(0.5f, dur * 0.1f), a * 0.88f, lift = 0.25f, step = 0.09f, len = 0.9f, alpha = 0.95f)
            val q = text(BIG); val hh = if (q == null) 0.3f else min(0.4f * (if (a >= 1f) 1f else 0.9f), a * 0.88f / q.aspect)
            if (m.line1.isNotBlank()) write(word, 0, 0f, y - hh * 0.5f - 0.03f, 0.042f * max(k, 0.7f), t - 1.1f, a * 0.86f, spread = 0.8f, lift = 0f)
        }
        // The word hangs between the far and the near pictures.
        val mid = all.size * 2 / 3; s.back += all.take(mid); s.back += word; s.back += all.drop(mid)
        s.zoom = 1.01f + 0.05f * t / max(3f, dur); s.leak = 0.2f * punch; s.leakT = t * 0.1f
    }

    /** White paper; the person is a window into their memories. */
    private fun inside(s: MemScene, t: Float) {
        val step = 1.5f / v; val c = cuts(0f, dur, step, step * 0.8f); val j = max(0, lastAt(c, t)); val d = t - c[j]
        val x = smooth(d / min(0.5f, step * 0.45f))
        fun shot(i: Int): MemSprite { val dd = t - c[i]; return MemSprite(mem(i), dd, 0f, 0f, 0f, a, 1f).apply { big = true; zoom = 1.04f + 0.06f * dd / step; panX = (if (i % 2 == 0) 0.018f else -0.018f) * dd / step; sat = 1.08f; gain = 1.05f } }
        s.bg = MemScene.WHITE; s.vignette = 0.12f; s.grain = 0.2f
        s.inside = 1f; s.inA = shot(max(0, j - 1)); s.inB = shot(j); s.inMix = if (j == 0) 1f else x
        s.person = if (person) 1f else 0f
        if (!person) { s.bg = MemScene.VIDEO; s.inside = 0.6f }
        s.zoom = 1f + 0.05f * t / max(3f, dur); s.flash = 0.6f * exp(-t * 7f) * punch
        title(s, t, if (a >= 1f) 0.33f else 0.4f, t2 = min(0.7f, dur * 0.15f), t1 = min(1.1f, dur * 0.25f), big = 0.1f, rec = false, side = true, grey = if (person && m.back != 5 && m.back != 2 && m.back != 3 && m.back != 4 && m.back != 1) 0.07f else 1f)
    }

    /** Memories circle around the person: in front at the waist, behind at the head. */
    private fun ring(s: MemScene, t: Float) {
        s.bgGain = 0.42f; s.bgBlur = 0.75f; s.bgSat = 0.6f; s.vignette = 0.42f; s.glow = 0.3f; s.dust = 0.4f * punch
        if (person) { s.person = 1f; s.cast = 0.35f; s.rim = 0.25f; s.wrap = 0.25f }
        val cnt = (7 + 7 * many).roundToInt(); val w0 = 0.44f * sizeK * (if (a >= 1f) 1f else 0.62f); val h0 = w0 * 0.5625f
        val rx = if (a >= 1f) 0.56f * a else 0.72f * a; val rz = 0.8f; s.camD = 2.15f
        val sp = 0.62f * v; val inn = smooth(t / 0.9f); val all = ArrayList<MemSprite>()
        for (i in 0 until cnt) {
            val th = 2f * PI.toFloat() * i / cnt + sp * t + 1.2f * (1f - inn) * (1f - inn) + m.seed * 0.7f
            val cs = cos(th); val sn = sin(th)
            val p = smooth((t - 0.06f * i) / 0.5f); if (p <= 0f) continue
            all += MemSprite(shuffled(i), t + i * 0.37f, sn * rx * (0.5f + 0.5f * inn), (if (a >= 1f) 0.07f else 0.11f) + cs * (if (a >= 1f) 0.18f else 0.13f) + 0.012f * sin(t * 1.3f + i), cs * rz, w0, h0).apply {
                // The picture turns with the ring and always shows its right side.
                ry = (if (cs >= 0f) th else th + PI.toFloat()).let { fract(it / (2f * PI.toFloat()) + 0.5f) * 2f * PI.toFloat() - PI.toFloat() } * 0.8f
                alpha = p; round = 0.012f; gain = mix(0.5f, 1.04f, c01(cs * 0.5f + 0.5f)); blur = if (cs > 0.6f) 0.002f * (cs - 0.6f) / 0.4f else 0.0035f * c01(-cs); shadow = 0.35f; shadowSoft = 0.05f; border = 0.0035f; borderCol = 0.95f; mx = 0.012f * sp * cs
            }
        }
        all.sortBy { it.z }
        for (q in all) if (q.z < 0f || !person) s.back += q else s.front += q
        s.zoom = 1.02f + 0.03f * t / max(3f, dur); s.leak = 0.2f * punch; s.leakT = t * 0.14f; s.flash = 0.5f * exp(-t * 6f) * punch
        if (m.title) { val q = text(BIG); val hh = min(0.24f, a * 0.8f / (q?.aspect ?: 4f)); val y = if (a >= 1f) -0.27f else -0.34f; val w2 = ArrayList<MemSprite>(); write(w2, BIG, 0f, y, hh, t - 0.5f, a * 0.8f, lift = 0.25f, step = 0.08f, len = 0.8f); if (m.line1.isNotBlank()) write(w2, 0, 0f, y - hh * 0.5f - 0.035f, 0.036f * max(k, 0.7f), t - 1f, a * 0.8f, spread = 0.8f, lift = 0f); s.back.addAll(0, w2) }
    }

    /** A flight through them; the person floats in the middle. */
    private fun tunnel(s: MemScene, t: Float) {
        s.bg = MemScene.DARK; s.vignette = 0.25f; s.stars = 0.9f; s.glow = 0.5f
        val cnt = (18 + 18 * many).roundToInt(); val len = 9f; val end = dur - min(0.7f, dur * 0.15f)
        val fly = 1.75f * v * t + (if (t > end) 9f * (t - end) * (t - end) else 0f) + 1.5f * (1f - exp(-t * 2f)); s.starT = fly
        val all = ArrayList<MemSprite>()
        for (i in 0 until cnt) {
            val z0 = (i + 0.5f * rnd(i, 61)) / cnt * len; val lap = floor((z0 + fly) / len).toInt(); val z = fract((z0 + fly) / len) * len - len + 0.72f
            val id = i + lap * cnt; val ang = i * 2.399963f + rnd(id, 62) * 0.7f
            val r = rr(id, 63, 0.42f, 0.74f); val x = cos(ang) * r * (if (a >= 1f) 1.25f * a / 1.78f else 0.62f); val y = sin(ang) * r * (if (a >= 1f) 0.74f else 1.05f)
            val w0 = 0.52f * sizeK * (if (a >= 1f) 1f else 0.7f); val shape = if (rnd(id, 64) < 0.3f) 0.8f else 1.6f
            val fog = smooth((z + len - 0.72f) / 2.6f); val near = 1f - smooth((z - 0.3f) / 0.4f)
            if (fog * near <= 0.004f) continue
            all += MemSprite(shuffled(id), t + rnd(id, 65) * 2f, x, y, z, if (shape < 1f) w0 * 0.6f else w0, if (shape < 1f) w0 * 0.75f else w0 / shape).apply {
                alpha = fog * near; gain = mix(0.35f, 1.05f, c01((z + 5.5f) / 5.2f)); ry = -0.55f * (x / (abs(x) + 0.35f)); rx = 0.3f * (y / (abs(y) + 0.4f)); rz = rr(id, 66, -0.12f, 0.12f) + 0.02f * sin(t + i); round = 0.01f; border = 0.004f; blur = 0.004f * c01(z / 0.5f); light = 0.05f
            }
        }
        all.sortBy { it.z }
        if (front) { s.person = 1f; s.rim = 0.75f; s.pGain = 0.82f; s.wrap = 0.35f }
        for (q in all) if (front && q.z > 0.12f) s.front += q else s.back += q
        s.radial = (0.12f + 0.5f * smooth((t - end) / 0.6f)) * (0.3f + punch); s.zoom = 1.03f; s.roll = 0.05f * sin(t * 0.5f)
        s.flash = max(0.7f * exp(-t * 6f) * punch, smooth((t - dur + 0.3f) / 0.28f) * 0.9f * punch)
        title(s, t, if (front) 0.35f else 0f, t2 = min(1f, dur * 0.2f), t1 = min(1.5f, dur * 0.3f), big = if (front) 0.085f else 0.12f, rec = false, out = end, side = front)
    }

    /** 35 mm film runs past, one roll behind the person, others in front. */
    private fun film(s: MemScene, t: Float) {
        s.bgGain = 0.5f; s.bgBlur = 0.6f; s.bgSat = 0.55f; s.bgR = 1.12f; s.bgG = 0.95f; s.bgB = 0.74f; s.vignette = 0.42f; s.grain = 0.6f; s.glow = 0.3f; s.scratch = 0.35f; s.dust = 0.4f * punch
        if (front) { s.person = 1f; s.wrap = 0.35f; s.cast = 0.4f }
        var id0 = 0
        fun roll(list: MutableList<MemSprite>, ang: Float, y: Float, h0: Float, sp: Float, bl: Float, g: Float, delay: Float) {
            val pitch = h0 * 1.19f; val reach = a * 0.62f + 0.62f * abs(sin(ang)) + pitch
            val inn = outCubic((t - delay) / 0.9f); if (inn <= 0f) return
            val off = sp * v * t + (1f - inn) * 1.7f * (if (sp < 0) -1f else 1f) * -1f; val first = floor((-reach - off) / pitch).toInt(); val last = floor((reach - off) / pitch).toInt()
            for (i in first..last) {
                val u = i * pitch + off + pitch / 2f
                list += MemSprite(shuffled(i * 1 + id0 + 400 * n), t + fract(i * 0.37f) * 2f, u * cos(ang), y + u * sin(ang), 0f, pitch, h0).apply { kind = MemSprite.FILM; rz = ang; blur = bl; gain = g; tr = 1.06f; tg = 0.99f; tb = 0.9f; shadow = if (i == first) 0f else 0f; mx = abs(sp) * v * 0.02f }
            }
            id0 += 7
        }
        val h = 0.36f * sizeK * (if (a >= 1f) 1f else 0.78f)
        // A dark band under each roll gives it weight.
        fun under(list: MutableList<MemSprite>, ang: Float, y: Float, h0: Float, delay: Float) { val q = smooth((t - delay) / 0.9f); if (q > 0f) list += MemSprite(MemSprite.NONE, 0f, 0f, y + 0.02f, 0f, a * 1.7f + 0.8f, h0 * 0.98f).apply { rz = ang; gain = 0f; alpha = 0.55f * q; soft = 0.05f } }
        if (many > 0.45f) { under(s.back, 0.16f, -0.36f, h * 0.72f, 0.3f); roll(s.back, 0.16f, -0.36f, h * 0.72f, 0.1f, 0.0035f, 0.62f, 0.3f) }
        under(s.back, -0.2f, -0.06f, h, 0f); roll(s.back, -0.2f, -0.06f, h, -0.2f, 0f, 1f, 0f)
        val lo = if (front) s.front else s.back
        under(lo, 0.12f, 0.36f, h * 0.86f, 0.2f); roll(lo, 0.12f, 0.36f, h * 0.86f, 0.26f, 0f, 1.02f, 0.2f)
        if (many > 0.7f) roll(s.front, -0.42f, if (a >= 1f) -0.62f else -0.6f, h * 1.7f, 0.5f, 0.014f, 0.6f, 0.5f)
        s.leak = 0.55f * punch + 0.1f; s.leakT = t * 0.22f; s.zoom = 1.02f + 0.04f * t / max(3f, dur); s.flicker = 1f + 0.04f * punch * (sin(t * 37f) * 0.5f + sin(t * 61f) * 0.5f); s.dy = 0.0012f * punch * sin(t * 23f); s.flash = 0.6f * exp(-t * 6f) * punch
        title(s, t, if (a >= 1f) 0.13f else 0.16f, t2 = min(1f, dur * 0.2f), t1 = min(1.5f, dur * 0.3f), big = 0.1f, rec = false, side = front)
    }

    /** Instant photos drop on the table and develop; the last one is alive. */
    private fun polaroid(s: MemScene, t: Float) {
        s.bg = MemScene.TABLE; s.vignette = 0.4f; s.grain = 0.35f
        if (front) { s.person = 1f; s.cast = 0.4f; s.wrap = 0.25f }
        val last = max(0.6f, dur - min(2.6f, dur * 0.36f)); val c = cuts(0.15f, last - 0.2f, 0.7f / v, 0.4f / v); val list = if (front) s.back else s.front
        val h0 = 0.5f * sizeK * (if (a >= 1f) 1f else 0.72f); val w0 = h0 * 0.84f; var hit = 0f
        fun card(memory: Int, tm: Float, x: Float, y: Float, tilt: Float, d: Float, g: Float, key: Int) {
            val p = outCubic(d / 0.42f); val sc = mix(2.3f, 1f, p) * g
            list += MemSprite(memory, tm, x + (1f - p) * rr(key, 71, -0.25f, 0.25f), y - (1f - p) * 0.35f, 0f, w0 * sc, h0 * sc).apply {
                kind = MemSprite.POLAROID; rz = tilt + (1f - p) * rr(key, 72, -0.9f, 0.9f); alpha = c01(d / 0.07f); dev = if (memory == MemSprite.HERO) smooth((d - 0.3f) / 0.8f) else smooth((d - 0.3f) / 1.2f); round = 0.006f; shadow = mix(0.25f, 0.55f, p); shadowSoft = mix(0.16f, 0.022f, p); shadowY = mix(0.16f, 0.009f, p); blur = 0.01f * (1f - p)
            }
            if (d in 0.3f..1.2f) hit = max(hit, exp(-(d - 0.3f) * 8f))
        }
        for (i in c.indices) {
            val d = t - c[i]; if (d < 0f) break; if (i < lastAt(c, t) - 17) continue
            // Spread evenly over the table, never twice on the same spot.
            val wide = mix(0.5f, 1f, smooth(i / 5f)); val x = (fract(i * 0.754878f + 0.42f) - 0.5f) * max(0.1f, a * 1.02f - w0 * 0.7f) * wide; val y = (fract(i * 0.569840f + 0.37f + rnd(0, 74)) - 0.5f) * (1.04f - h0 * 0.62f) * wide
            card(mem(i), d, x, y, rr(i, 75, -0.3f, 0.3f), d, 1f, i)
        }
        val dl = t - last; val alive = !front && dl > 0f
        if (alive) {
            card(MemSprite.HERO, 0f, 0f, 0f, 0.045f * sin(t * 0.7f), dl, 1.42f, 991)
            if (m.title) { val g = 1.42f * mix(2.3f, 1f, outCubic(dl / 0.42f)); write(s.front, 4, 0f, h0 * g * 0.405f, h0 * g * 0.15f, dl - 0.5f, w0 * g * 0.86f, grey = 0.12f, lift = 0f, step = 0.05f, len = 0.25f) }
        } else if (front) title(s, t, 0.35f, t2 = last, t1 = last + 0.3f, rec = false)
        s.zoom = 1.06f - 0.04f * t / max(3f, dur); s.rot = 0.02f * sin(t * 0.3f); s.flash = 0.16f * hit * punch; s.leak = 0.18f * punch; s.leakT = t * 0.1f
    }

    /** Memories inside huge numbers; at the end the camera flies through them into the shot. */
    private fun year(s: MemScene, t: Float) {
        val end = max(0.8f, dur - min(1.5f, dur * 0.3f)); val q = text(BIG)
        val z = c01((t - end) / 1f); val e = z * z * z
        s.bgBlur = 0.5f * (1f - smooth(z)); s.bgGain = mix(0.5f, 1f, smooth(z)); s.bgSat = mix(0.3f, 1f, smooth(z)); s.vignette = 0.35f; s.glow = 0.25f
        if (front) { s.person = 1f; s.cast = 0.35f; s.wrap = 0.25f }
        val list = if (front) s.back else s.front
        if (q != null && q.count > 0 && z < 1f) {
            val cnt = q.count; fun cw(i: Int) = q.cells[i * 2 + 1] - q.cells[i * 2]
            // Upright: two rows, so the numbers fill the picture.
            val rows = if (a < 1f && cnt >= 4) listOf(0 until (cnt + 1) / 2, (cnt + 1) / 2 until cnt) else listOf(0 until cnt)
            val widest = rows.maxOf { r -> r.sumOf { cw(it).toDouble() }.toFloat() }.coerceAtLeast(1e-4f)
            val hh = min(if (rows.size == 2) 0.4f else if (a >= 1f) 0.62f else 0.5f, a * 0.93f / (q.aspect * widest)); val w = hh * q.aspect; val lead = hh * 1.12f
            val y0 = if (front) -0.1f else 0.03f; val xs = FloatArray(cnt); val ys = FloatArray(cnt)
            rows.forEachIndexed { r, l -> val tw = l.sumOf { cw(it).toDouble() }.toFloat() * w; var x = -tw / 2f; for (i in l) { xs[i] = x + cw(i) * w / 2f; x += cw(i) * w; ys[i] = y0 + (r - (rows.size - 1) / 2f) * lead } }
            // Through the hole of a 0 or O; without one, through the gap next to the middle letter.
            val mid = if (q.hole >= 0) q.hole else (cnt / 2).coerceIn(0, cnt - 1); val px = if (q.hole >= 0) xs[mid] else xs[mid] - cw(mid) * w / 2f; val py = ys[mid]
            val sc = 1f + 0.05f * t / max(1f, end) + 24f * e; val go = smooth(z * 1.5f)
            for (i in 0 until cnt) {
                val u0 = q.cells[i * 2]; val u1 = q.cells[i * 2 + 1]; if (u1 - u0 < 1e-5f || t < 0.1f * i) continue
                val p = outBack((t - 0.1f * i) / 0.55f); val step = 0.95f / v; val loc = t + i * step * 0.27f; val g = floor(loc / step).toInt(); val d = loc - g * step
                list += MemSprite(mem(i + g * cnt), d, (xs[i] - px * go) * sc, (ys[i] - py * go + 0.4f * (1f - p)) * sc, 0f, (u1 - u0) * w * sc, hh * sc).apply {
                    kind = MemSprite.GLYPH; line = BIG; this.u0 = u0; this.u1 = u1; big = true; alpha = c01((t - 0.1f * i) / 0.12f) * (1f - smooth((z - 0.8f) / 0.2f)); zoom = 1.08f + 0.07f * d / step; light = 0.45f * exp(-d * 9f) * punch; gain = 1.06f; sat = 1.08f; shadow = 0.4f
                }
            }
            if (m.title && m.line1.isNotBlank()) write(s.front, 0, 0f, (ys[0] - hh * 0.5f - 0.055f) * (1f + 2f * e), 0.045f * max(k, 0.7f), t - 0.7f, a * 0.86f, spread = 0.9f, lift = 0f, alpha = 1f - smooth(z * 3f))
        }
        s.radial = 0.7f * sin(PI.toFloat() * c01(z * 1.1f)) * punch; s.flash = max(0.6f * exp(-t * 7f) * punch, 0.35f * exp(-abs(t - end - 0.85f) * 9f) * punch); s.zoom = 1.02f
    }

    /** A dark room: an old projector throws the memories on the wall behind the person. */
    private fun projector(s: MemScene, t: Float) {
        s.bg = MemScene.ROOM; s.vignette = 0.5f; s.grain = 0.9f; s.scratch = 1f; s.beam = 0.85f; s.glow = 0.55f
        val jit = { i: Int -> rnd(floor(t * 16f).toInt(), 80 + i) - 0.5f }
        s.flicker = 1f + (0.05f + 0.1f * punch) * jit(0)
        val w0 = (if (a >= 1f) min(1.42f, a * 0.84f) else a * 0.94f) * (0.8f + 0.4f * m.size); val h0 = w0 / (if (a >= 1f) 1.42f else 0.8f); val y0 = if (a >= 1f) -0.03f else -0.1f
        val wx = 0.0028f * jit(1) * (0.4f + punch); val wy = 0.004f * jit(2) * (0.4f + punch)
        val c = cuts(0f, dur, 1.25f / v, 0.85f / v); val j = max(0, lastAt(c, t)); val d = t - c[j]
        fun frame(i: Int, oy: Float, al: Float, blurY: Float) {
            val dd = t - c[i]; val old = 0.5f
            s.back += MemSprite(mem(i), dd, wx, y0 + wy + oy, 0f, w0, h0).apply { big = true; ry = -0.1f; rz = 0.008f; round = 0.02f; soft = 0.012f; sat = old; tr = 1.1f; tg = 1f; tb = 0.8f; gain = 0.98f * s.flicker; fade = 0.07f; zoom = 1.03f; my = blurY; alpha = al; blur = 0.0016f; light = 0.5f * exp(-dd * 10f) * punch }
        }
        // The next picture is pulled through the gate.
        val roll = 0.17f
        if (j > 0 && d < roll) { val p = smooth(d / roll); frame(j - 1, -h0 * p, 1f - p * 0.6f, 0.05f); frame(j, h0 * (1f - p), 0.4f + 0.6f * p, 0.05f) } else frame(j, 0f, if (j == 0) c01(t / 0.25f) else 1f, 0f)
        if (person) { s.person = 1f; s.dark = 0.72f; s.rim = 0.6f; s.spill = 0.45f; s.wrap = 0.4f }
        if (t < 0.3f) s.black = 1f - t / 0.3f
        s.zoom = 1.01f + 0.04f * t / max(3f, dur); s.dust = 0.25f
        title(s, t, if (a >= 1f) 0.38f else 0.4f, t2 = min(1f, dur * 0.2f), t1 = min(1.5f, dur * 0.3f), big = 0.085f, rec = false, side = true, plate = 0.6f)
    }

    /** One blow, and memories hang in the air in pieces of glass. */
    private fun glass(s: MemScene, t: Float) {
        val t0 = min(0.55f, dur * 0.12f); val run = t - t0; val on = smooth(run / 0.5f)
        // The pieces drift outwards: in a long clip it breaks again every 7 or 8 seconds, with other memories in the pieces.
        val rounds = max(1, ((dur - t0) / 7.5f).roundToInt()); val len = max(0.1f, (dur - t0) / rounds); val turn = if (run > 0f) min(rounds - 1, floor(run / len).toInt()) else 0
        val d = run - turn * len; val leave = if (turn < rounds - 1) 1f - smooth((d - len + 0.4f) / 0.4f) else 1f
        s.bgGain = mix(1f, 0.42f, on); s.bgBlur = 0.65f * on; s.bgSat = mix(1f, 0.45f, on); s.bgB = mix(1f, 1.12f, on); s.vignette = 0.3f + 0.12f * on; s.glow = 0.35f * on; s.dust = 0.7f * on * punch
        if (front && run > 0f) { s.person = 1f; s.cast = 0.3f * on; s.rim = 0.3f * on; s.wrap = 0.2f }
        if (run > 0f) {
            val cnt = (12 + 14 * many).roundToInt(); val all = ArrayList<MemSprite>(); s.camD = 1.6f
            val burst = 1f - exp(-d * 4.2f)
            for (i in 0 until cnt) {
                val ang = i * 2.399963f + turn * 1.1f + rnd(i, 91) * 0.6f; val r = (0.3f + 0.72f * sqrt((i + 0.6f) / cnt)) * (burst + 0.035f * v * d)
                val z = rr(i, 92, -0.75f, 0.55f) * burst; val sz = rr(i, 93, 0.3f, 0.56f) * sizeK * k * (if (z > 0.2f) 0.9f else 1f)
                val x = cos(ang) * r * (if (a >= 1f) 1.08f * a / 1.78f else 0.52f); val y = sin(ang) * r * (if (a >= 1f) 0.62f else 0.9f) + 0.012f * sin(t * 0.9f + i)
                val spin = 1f - exp(-d * 2f)
                all += MemSprite(shuffled(i + turn * cnt), t + rnd(i, 94) * 2f, x, y, z, sz * 1.35f, sz).apply {
                    kind = MemSprite.GLASS; rx = rr(i, 95, -0.5f, 0.5f) + (rnd(i, 96) - 0.5f) * (2.6f * (1f - spin) + 0.22f * v * d); ry = rr(i, 97, -0.55f, 0.55f) + 0.35f * sin(t * 0.5f + i); rz = rr(i, 98, -0.6f, 0.6f) + (rnd(i, 99) - 0.5f) * (2f * (1f - spin) + 0.16f * v * d)
                    poly = shard(i); alpha = c01(d / 0.06f) * leave; glare = fract(rnd(i, 100) + t * 0.13f); gain = mix(0.78f, 1.08f, c01(z + 0.6f)); blur = if (z > 0.3f) 0.005f * (z - 0.3f) / 0.25f else 0.003f * c01(-z - 0.3f); shadow = 0f; light = 0.5f * exp(-d * 5f) * punch
                }
            }
            all.sortBy { it.z }
            for (q in all) if (front && q.z > 0.16f && abs(q.x) + abs(q.y) * 1.1f > 0.5f * min(1f, a)) s.front += q else if (front) s.back += q else s.front += q
            val e = exp(-d * 6f) * punch; s.flash = (if (turn == 0) 0.9f else 0.5f) * exp(-d * 8f) * punch; s.radial = 0.9f * e; s.chroma = 1f * e; s.dx = 0.02f * e * sin(d * 70f); s.dy = 0.018f * e * cos(d * 58f); s.zoom = 1.03f + 0.07f * e
        } else s.zoom = 1.03f
        title(s, t, if (front) 0.37f else 0f, t2 = t0 + min(0.7f, dur * 0.15f), t1 = t0 + min(1.2f, dur * 0.25f), big = if (front) 0.085f else 0.11f, rec = false, side = front)
    }

    /** A piece of glass: five corners on an uneven circle, in units of the sprite's half size. */
    private fun shard(i: Int): FloatArray {
        val p = FloatArray(10); val five = rnd(i, 101) < 0.55f; val cnt = if (five) 5 else 4; val st = rnd(i, 102) * 6.28f
        for (q in 0 until 5) { val u = min(q, cnt - 1); val an = st + (u + rr(i * 7 + u, 103, -0.3f, 0.3f)) * 6.2831853f / cnt; val r = rr(i * 7 + u, 104, 0.68f, 0.98f); p[q * 2] = cos(an) * r; p[q * 2 + 1] = sin(an) * r }
        return p
    }

    companion object {
        /** Written lines: 0 small line, 1 big line, 2 "++", 3 "rec", 4 by hand, [BIG] the big line set tight for huge words. */
        const val BIG = 5
        /** The emptiest place for the sun, from how much of the person is in each column of the upper half: clear of the head, but near it. */
        fun free(cover: FloatArray): Float {
            val n = cover.size; val top = cover.maxOrNull() ?: 0f; if (n < 8 || top <= 1e-4f) return 0.38f
            var mid = 0f; var sum = 0f; for (i in 0 until n) { mid += i * cover[i]; sum += cover[i] }; mid /= sum
            var best = 0.3f; var cost = Float.MAX_VALUE
            for (i in n / 9..n - 1 - n / 9) {
                var c = 0f; for (d in -n / 14..n / 14) c += cover.getOrElse(i + d) { 0f } / top
                val q = c * 3f + abs(i - mid) / n * 0.9f + abs(i / n.toFloat() - 0.5f) * 0.5f
                if (q < cost) { cost = q; best = (i + 0.5f) / n }
            }
            return best
        }
    }
}
