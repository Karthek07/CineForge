package com.cineforge.app.engine

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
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
    /** What the lens is sharp on: see [FOCUS]; how soft the rest gets, and how fast it changes over. */
    val focus: Int = 0,
    val soft: Float = 0.5f,
    val pull: Float = 0.5f,
    /** The person stands still while the memories go on: 0 = moves, 1 = from the moment [freezeAt] (share of the whole run), 2 = all the time, in the pose of that moment. */
    val freeze: Int = 0,
    val freezeAt: Float = 0.3f,
    /** Into the eye: which one (0 = the one that is seen best, 1 = on the left of the picture, 2 = on the right), and when the camera sets off (share of the whole run; below 0 = soon after the start). */
    val eye: Int = 0,
    val eyeAt: Float = -1f,
) {
    val look get() = MemoryStyle.of(style)
    /** Something in this look needs the person cut out of the shot. */
    val needsCut get() = look != MemoryStyle.EYE && (front || look.needsPerson || look == MemoryStyle.WALL || back == 2 || back == 3)

    companion object {
        val BACKS = listOf("Style's own", "My video", "Sunset", "Night", "Black & white", "Dark", "White")
        const val MAX = 40
        val FREEZE = listOf("I move", "I freeze", "Still all the time")
        val FOCUS = listOf("All sharp", "On you", "On memories", "Moving")
        val EYES = listOf("Best eye", "Left eye", "Right eye")
    }
}

/** The styles, in the order of the panel. [big] = memories fill (most of) the picture, so they're kept in a larger size too. */
enum class MemoryStyle(
    /** Saved in films: never changes, and 9 stays empty (a style with big numbers that is gone). */
    val id: Int, val title: String, val about: String, val big: Boolean, val front: Boolean, val needsPerson: Boolean,
) {
    WALL(0, "Memory wall", "Small clips appear around you one by one", false, false, false),
    FLASHBACK(1, "Flashback", "You stay, your memories play behind you", true, true, true),
    HIT(2, "Memory hit", "Photos and videos slam in, faster and faster", true, false, false),
    FLOAT(3, "Floating behind", "Memories drift behind you", false, true, true),
    INSIDE(4, "Inside me", "Memories play inside your silhouette", true, true, true),
    RING(5, "Ring", "Memories circle around you", false, true, true),
    TUNNEL(6, "Time tunnel", "You fly through your memories", false, true, false),
    FILM(7, "Film strip", "Rolls of film run past you", false, true, false),
    POLAROID(8, "Polaroids", "Instant photos drop on the table and develop", false, false, false),
    PROJECTOR(10, "Old projector", "An old film of your memories on the wall behind you", true, true, true),
    SHARDS(11, "Broken glass", "Memories float around you in pieces of glass", false, true, false),
    GLASS(14, "Cinematic glass", "The picture breaks, your memories turn in the air among glass", false, true, false),
    JOIN(12, "Back together", "Pieces of glass join into a memory, then it breaks", true, true, true),
    GALLERY(13, "Glass gallery", "Glass panels around you shatter one by one", false, true, false),
    EYE(15, "Into the eye", "The camera flies into your eye, your memories play inside", true, false, false);

    companion object { fun of(i: Int) = entries.firstOrNull { it.id == i } ?: WALL }
}

/** One picture or shape in space. Units: the frame is 1 high, the middle is 0,0, y goes down, z comes towards you. */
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
    /** Instant photo: 0 = just out of the camera, 1 = developed. */
    @JvmField var dev = 1f
    /** Glass: 5 corners (x, y in sprite units, clockwise), and how the light falls. */
    @JvmField var poly: FloatArray? = null; @JvmField var glare = 0f
    /** Glass: light in its edges (0 = the cracks can't be seen), and how rough they are (0 = a polished panel). */
    @JvmField var cut = 1f; @JvmField var rough = 1f
    /** Clear glass: how much light lies on it (0 = only its cracks are seen). */
    @JvmField var clear = 1f
    /** Cut out of a larger picture: that one's size and where the middle of this piece is in it (0 = a picture of its own). */
    @JvmField var pw = 0f; @JvmField var ph = 0f; @JvmField var px = 0f; @JvmField var py = 0f
    /** Soft edge (frame heights), for projected light. */
    @JvmField var soft = 0f

    companion object {
        const val HERO = -2; const val NONE = -1
        const val PLAIN = 0; const val POLAROID = 1; const val FILM = 2; const val GLASS = 3; const val CRACK = 4; const val SHARD = 5
    }
}

/** Everything one frame shows, back to front. */
class MemScene {
    /** Background: see [VIDEO] …; its look when it's the clip itself. */
    var bg = VIDEO; var bgBlur = 0f; var bgSat = 1f; var bgGain = 1f; var bgR = 1f; var bgG = 1f; var bgB = 1f; var bgFade = 0f
    /** The place gets dark away from here (0..1, y down): the person stands in the light. */
    var fallX = 0.5f; var fallY = 0.5f; var fall = 0f
    /** Sun / moon place (0..1, y down) and strength. */
    var sunX = 0.5f; var sunY = 0.3f; var sun = 1f
    val back = ArrayList<MemSprite>(64)
    /** The person, drawn again over [back]: 0 = not. [dark] = silhouette, [rim] = light around the edge, [wrap] = light from behind, [cast] = soft shadow on what's behind. */
    var person = 0f; var dark = 0f; var rim = 0f; var wrap = 0f; var cast = 0f; var pSat = 1f; var pGain = 1f
    /** Memories inside the person: two big ones and the mix between them. */
    var inA: MemSprite? = null; var inB: MemSprite? = null; var inMix = 0f; var inside = 0f
    /** Projected light falling on the person (the last [back] picture). */
    var spill = 0f
    /** How much the person takes on the light of the place behind them. */
    var match = 0.75f
    /** Out of focus (share of the frame's height): the place with its memories, the person. */
    var softBack = 0f; var softMe = 0f
    val front = ArrayList<MemSprite>(64)
    /** Camera: how far away (1 = a picture at z 0 has its own size), where, and its roll. */
    var camD = 1f; var camX = 0f; var camY = 0f; var camZ = 0f; var roll = 0f
    /** Additive light: beam with dust, flying dust, each 0..1. */
    var beam = 0f; var dust = 0f; var speck = 0f; var stars = 0f; var starT = 0f
    /** The finished picture. */
    var zoom = 1f; var dx = 0f; var dy = 0f; var rot = 0f
    var flash = 0f; var black = 0f; var radial = 0f; var chroma = 0f; var vignette = 0.25f; var grain = 0.25f; var glow = 0f
    var leak = 0f; var leakT = 0f; var flicker = 1f; var scratch = 0f; var time = 0f
    /** The camera is on its way into an eye or out of it: [back] is what is seen through the pupil then. */
    var eye: EyeShot? = null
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
    /** The head: its middle (0..1 of the width), its top (0..1 of the height), its width (0..1 of the width). Small clips keep off the face. */
    private val headX: Float = 0.5f, private val headTop: Float = 0.2f, private val headW: Float = 0.12f,
    /** An eye was found to fly into; without one the memories simply come and go. */
    private val flight: Boolean = true,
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
            MemoryStyle.PROJECTOR -> projector(s, t); MemoryStyle.GLASS -> glass(s, t); MemoryStyle.SHARDS -> shards(s, t)
            MemoryStyle.JOIN -> join(s, t); MemoryStyle.GALLERY -> gallery(s, t); MemoryStyle.EYE -> eye(s, t)
        }
        if (m.back != 0 && style != MemoryStyle.EYE) background(s, m.back)
        s.grain *= 0.4f + punch; s.scratch *= 0.3f + punch * 1.1f
        if (m.focus != 0 && s.person > 0f) {
            val x = when (m.focus) { 1 -> 0f; 2 -> 1f; else -> rack(t) }; val r = 0.004f + 0.02f * m.soft
            s.softBack = r * (1f - x).coerceIn(0f, 1f); s.softMe = r * 0.85f * x.coerceIn(0f, 1f)
            if (m.focus == 3) s.zoom *= 1f + 0.018f * x   // a real lens breathes a little when its focus moves
        }
        return s
    }

    /** Where the focus is: 0 = the person, 1 = the memories. It starts on the person, goes over, settles with a tiny swing, and comes back. */
    private fun rack(t: Float): Float {
        val hold = mix(3.2f, 1.1f, m.pull); val go = mix(1.4f, 0.6f, m.pull); val q = t % (2f * (hold + go))
        fun move(d: Float): Float { val u = (d / go).coerceIn(0f, 1f); val e = u * u * (3f - 2f * u); return e - 0.07f * sin(u * 3.1416f * 2f) * u * u }
        return when { q < hold -> 0f; q < hold + go -> move(q - hold); q < 2f * hold + go -> 1f; else -> 1f - move(q - 2f * hold - go) }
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
        s.bg = MemScene.SUNSET; s.person = if (person) 1f else 0f; s.match = 0f; s.dark = 0.86f; s.rim = 0.9f; s.wrap = 0.35f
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

    /** A picture that appears small among others: shape and crop differ a little from one to the next. */
    private fun shapeOf(i: Int, j: Int): Float { val r = rnd(i, j); return if (r < 0.66f) 1.78f else if (r < 0.8f) 1.33f else if (r < 0.92f) 0.8f else 3.6f }

    // ---- the styles -------------------------------------------------------------------------------------------

    /** The reel: small clips fade in all around, the camera slowly moves in. */
    private fun wall(s: MemScene, t: Float) {
        sunset(s); s.glow = 0.35f; s.leak = 0.25f * punch; s.leakT = t * 0.12f; s.vignette = 0.3f
        if (front) s.person = 1f
        val rows = if (a >= 1f) 5 else 7; val cols = max(3, (a * rows * 0.56f).roundToInt())
        val cells = rows * cols; val want = (cells * (0.35f + 0.6f * many)).roundToInt().coerceIn(6, cells)
        val cw = a * 1.06f / cols; val ch = 1.04f / rows
        val tileW = min(cw * 0.98f, 0.315f) * (0.72f + 0.56f * m.size)
        val appear = min(dur * 0.42f, 4.2f) / v
        val list = if (front) s.back else s.front
        // A shuffled grid keeps them apart, and off the face.
        val hw = (headW * a).coerceIn(0.1f, 0.42f); val hx = (headX - 0.5f) * a; val hy = headTop - 0.5f + hw * 0.66f
        val cellsOrder = (0 until cells).sortedBy { rnd(it, 11) }.filter { c ->
            val cx = ((c % cols) + 0.5f) * cw - a * 0.53f; val cy = ((c / cols) + 0.5f) * ch - 0.52f
            !(person && !front && abs(cx - hx) < tileW * 0.5f + hw * 0.5f && abs(cy - hy) < tileW * 0.28f + hw * 0.66f)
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
            if (person) { s.person = 1f; s.match = 1f; s.wrap = 0.34f; s.cast = 0.18f }
            // No cut-out: the shot itself comes back for a moment between the memories.
            else if (j % 2 == 1 && dtc > 0.34f) s.back.clear()
        } else { s.bgGain = 1f }
        val hit = if (inside) exp(-dtc * 9f) else if (t >= to) exp(-(t - to) * 7f) else 0f
        s.flash = hit * (0.2f + 0.7f * punch); s.radial = hit * 0.55f * punch; s.chroma = hit * 0.5f * punch
        s.zoom = 1.015f + 0.035f * hit * punch + 0.02f * t / max(1f, dur); s.leak = (if (inside) 0.3f else 0f) * punch; s.leakT = t * 0.35f + j * 0.37f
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
    }

    /** Memories drift by behind the person, near and far. */
    private fun float(s: MemScene, t: Float) {
        s.bgSat = 0.12f; s.bgGain = 0.58f; s.bgBlur = 0.5f; s.vignette = 0.35f; s.glow = 0.3f; s.dust = 0.35f * punch
        if (person) { s.person = 1f; s.cast = 0.4f; s.wrap = 0.3f }
        val cnt = (9 + 11 * many).roundToInt(); val all = ArrayList<MemSprite>(cnt)
        for (i in 0 until cnt) {
            val far = (i + 0.5f) / cnt                                  // 0 = far … 1 = near
            val w0 = mix(0.25f, 0.56f, far) * sizeK * k; val shape = shapeOf(i, 52).let { if (it > 3f) 1.78f else it }; val h0 = w0 / shape.coerceAtLeast(1f)
            val span = a + w0 + 0.3f; val sp = mix(0.035f, 0.1f, far) * v * (if (i % 2 == 0) 1f else 0.8f)
            val x = fract(rnd(0, 53) + i * 0.754878f + sp * t / span) * span - span / 2f
            val y = (fract(rnd(0, 54) + i * 0.569840f) - 0.5f) * 0.94f + 0.018f * sin(t * 0.8f + i * 1.7f)
            val p = smooth((t - 0.15f - 0.9f * rnd(i, 55)) / 0.7f); if (p <= 0f) continue
            all += MemSprite(shuffled(i), t + rnd(i, 56) * 2f, x, y + 0.05f * (1f - p), 0f, if (shape < 1f) w0 * 0.62f else w0, if (shape < 1f) w0 * 0.62f / shape else h0).apply {
                alpha = p * mix(0.75f, 1f, far); rz = 0.05f * sin(t * 0.5f + i * 2.1f) + rr(i, 57, -0.06f, 0.06f); ry = 0.3f * sin(t * 0.45f + i * 1.3f); round = 0.008f; blur = mix(0.0055f, 0f, c01(far * 1.5f)); gain = mix(0.72f, 1.02f, far); shadow = 0.5f * p; shadowSoft = 0.05f; shadowY = 0.02f
            }
        }
        s.back += all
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
        }
        s.zoom = 1.06f - 0.04f * t / max(3f, dur); s.rot = 0.02f * sin(t * 0.3f); s.flash = 0.16f * hit * punch; s.leak = 0.18f * punch; s.leakT = t * 0.1f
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
        if (person) { s.person = 1f; s.match = 0f; s.dark = 0.72f; s.rim = 0.6f; s.spill = 0.45f; s.wrap = 0.4f }
        if (t < 0.3f) s.black = 1f - t / 0.3f
        s.zoom = 1.01f + 0.04f * t / max(3f, dur); s.dust = 0.25f
    }

    /** A piece of the pane: its corners (x, y from the middle of the piece, clockwise), where that middle is, and its box. */
    private class Shard(val x: Float, val y: Float, val w: Float, val h: Float, val poly: FloatArray, val from: Float)

    /** Where the blow lands: at the shoulder, not in the face. */
    private val hitX = if (person) ((headX - 0.5f) * a + (if (headX > 0.5f) -0.13f else 0.13f) * min(1f, a)) else 0.06f * a
    private val hitY = if (person) (headTop - 0.5f + 0.36f).coerceIn(-0.2f, 0.22f) else -0.04f

    /** The pane breaks like real glass: long cracks out from the blow, others across them, so all pieces fit together until they fly apart. */
    private val panes = HashMap<Int, List<Shard>>()
    private fun pane(turn: Int): List<Shard> = panes.getOrPut(turn) {
        val sd = 7000 + turn * 400; val rays = (9 + 5 * many).roundToInt(); val big = max(a, 1f)
        val an = FloatArray(rays) { i -> (i + rr(i, sd, -0.3f, 0.3f)) * 6.2831853f / rays + turn * 1.3f }
        // Rings at uneven distances; the last one lies outside the frame.
        val rings = arrayOf(0.15f, 0.44f, 0.95f, 2.1f)
        val r = Array(rings.size) { q -> FloatArray(rays) { i -> rings[q] * big / 1.78f.coerceAtMost(big + 0.78f) * 1.15f * rr(i, sd + 1 + q, 0.72f, 1.3f) } }
        fun pt(i: Int, q: Int): FloatArray { val j = i % rays; val bend = if (q < 1) 0f else (rnd(j, sd + 20 + q) - 0.5f) * 0.16f; val g = an[j] + bend; return if (q < 0) floatArrayOf(hitX, hitY) else floatArrayOf(hitX + cos(g) * r[q][j], hitY + sin(g) * r[q][j]) }
        val out = ArrayList<Shard>()
        fun add(vararg c: FloatArray) {
            val x0 = c.minOf { it[0] }; val x1 = c.maxOf { it[0] }; val y0 = c.minOf { it[1] }; val y1 = c.maxOf { it[1] }
            if (x0 > a / 2f || x1 < -a / 2f || y0 > 0.5f || y1 < -0.5f || x1 - x0 < 0.02f || y1 - y0 < 0.02f) return
            val mx = (x0 + x1) / 2f; val my = (y0 + y1) / 2f; val w = x1 - x0; val h = y1 - y0; val l = FloatArray(10)
            for (q in 0 until 5) { val z = c[min(q, c.size - 1)]; l[q * 2] = (z[0] - mx) / (w / 2f); l[q * 2 + 1] = (z[1] - my) / (h / 2f) }
            out += Shard(mx, my, w, h, l, c.minOf { hypot(it[0] - hitX, it[1] - hitY) })
        }
        for (i in 0 until rays) {
            add(pt(i, -1), pt(i, 0), pt(i + 1, 0))
            for (q in 1 until rings.size) {
                val p0 = pt(i, q - 1); val p1 = pt(i, q); val p2 = pt(i + 1, q); val p3 = pt(i + 1, q - 1)
                // Some break once more, corner to corner: the long pointed ones.
                val how = rnd(i * 5 + q, sd + 40)
                if (q < 3 && how < 0.3f) { add(p0, p1, p2); add(p0, p2, p3) } else if (q < 3 && how < 0.55f) { add(p0, p1, p3); add(p1, p2, p3) } else if (convex(p0, p1, p2, p3)) add(p0, p1, p2, p3) else { add(p0, p1, p3); add(p1, p2, p3) }
            }
        }
        out
    }
    private fun convex(vararg p: FloatArray): Boolean { for (i in p.indices) { val u = p[i]; val v = p[(i + 1) % p.size]; val w = p[(i + 2) % p.size]; if ((v[0] - u[0]) * (w[1] - v[1]) - (v[1] - u[1]) * (w[0] - v[0]) <= 1e-5f) return false }; return true }

    /** How the pieces hang in the air: corners in a picture 1672 × 941, the head at 790, 300. Picked by eye, so it looks arranged, not thrown. */
    private object Hang {
        val memories = arrayOf(
            floatArrayOf(183f, 286f, 396f, 334f, 506f, 461f, 350f, 591f, 155f, 455f), floatArrayOf(1313f, 385f, 1490f, 412f, 1565f, 508f, 1297f, 643f, 1229f, 511f), floatArrayOf(222f, 616f, 546f, 659f, 482f, 828f, 106f, 740f), floatArrayOf(1022f, 56f, 1232f, 20f, 1271f, 172f, 1063f, 232f),
            floatArrayOf(330f, -34f, 622f, -14f, 523f, 176f, 300f, 78f), floatArrayOf(1193f, 252f, 1343f, 208f, 1405f, 355f, 1250f, 375f), floatArrayOf(1395f, 376f, 1585f, 355f, 1680f, 505f, 1442f, 508f), floatArrayOf(1278f, 592f, 1412f, 775f, 1340f, 795f, 1146f, 670f),
            floatArrayOf(-40f, 300f, 92f, 262f, 150f, 372f, 60f, 428f, -50f, 410f), floatArrayOf(1480f, 590f, 1640f, 560f, 1720f, 700f, 1540f, 735f), floatArrayOf(-60f, 30f, 150f, 70f, 120f, 220f, -50f, 240f), floatArrayOf(1420f, 60f, 1560f, 90f, 1530f, 240f, 1400f, 200f),
        )
        /** How far away: 0 = in focus, below = further back, above = closer. */
        val depth = floatArrayOf(0.06f, -0.04f, 0.1f, -0.1f, -0.42f, -0.36f, 0.04f, -0.5f, -0.6f, -0.45f, -0.65f, -0.7f)
        val clear = arrayOf(
            floatArrayOf(300f, 70f, 548f, 212f, 545f, 296f, 340f, 228f, 237f, 157f), floatArrayOf(-24f, 500f, 108f, 443f, 248f, 489f, 165f, 541f, -24f, 565f), floatArrayOf(708f, 675f, 680f, 805f, 500f, 932f, 583f, 723f), floatArrayOf(967f, 272f, 1087f, 232f, 1050f, 290f, 935f, 347f), floatArrayOf(990f, 702f, 940f, 752f, 875f, 783f, 935f, 715f),
            floatArrayOf(-14f, 655f, 38f, 648f, 83f, 663f, 20f, 700f, -14f, 690f),
        )
        val gems = arrayOf(
            floatArrayOf(973f, 36f, 992f, 20f, 1018f, 27f, 1004f, 49f), floatArrayOf(1463f, 76f, 1530f, 42f, 1536f, 54f, 1520f, 82f), floatArrayOf(1465f, 120f, 1534f, 186f, 1527f, 198f), floatArrayOf(1627f, 200f, 1648f, 193f, 1645f, 229f), floatArrayOf(1078f, 401f, 1098f, 382f, 1143f, 420f, 1134f, 426f), floatArrayOf(1505f, 312f, 1514f, 299f, 1568f, 320f, 1560f, 326f),
            floatArrayOf(1390f, 800f, 1520f, 749f, 1526f, 758f, 1430f, 823f), floatArrayOf(453f, 893f, 480f, 853f, 486f, 862f, 462f, 894f), floatArrayOf(250f, 821f, 266f, 806f, 271f, 815f, 256f, 829f), floatArrayOf(515f, 584f, 575f, 557f, 568f, 576f), floatArrayOf(1180f, 580f, 1192f, 571f, 1201f, 582f, 1188f, 590f), floatArrayOf(1548f, 596f, 1560f, 591f, 1566f, 603f), floatArrayOf(1650f, 410f, 1676f, 402f, 1676f, 422f, 1660f, 424f),
            floatArrayOf(125f, 603f, 148f, 594f, 150f, 601f, 132f, 610f), floatArrayOf(560f, 20f, 580f, 12f, 590f, 26f), floatArrayOf(40f, 250f, 62f, 262f, 50f, 276f), floatArrayOf(1215f, 850f, 1240f, 838f, 1246f, 850f, 1226f, 866f), floatArrayOf(1600f, 130f, 1630f, 118f, 1626f, 138f),
        )
        /** Out of focus before the lens. */
        val lens = arrayOf(floatArrayOf(60f, -70f, 262f, -40f, 214f, 108f, 180f, 96f), floatArrayOf(80f, 980f, 322f, 850f, 296f, 975f), floatArrayOf(1522f, 690f, 1700f, 606f, 1700f, 712f, 1566f, 800f), floatArrayOf(985f, 985f, 1036f, 905f, 1294f, 828f, 1180f, 985f), floatArrayOf(0f, 830f, 36f, 815f, 26f, 860f), floatArrayOf(1490f, 860f, 1552f, 905f, 1540f, 950f))
        /** Cracks: strength, then the points they run through. */
        val cracks = arrayOf(
            floatArrayOf(0.8f, 752f, 62f, 572f, 188f, 632f, 252f), floatArrayOf(0.5f, 752f, 62f, 765f, -10f), floatArrayOf(0.6f, 752f, 62f, 804f, -10f), floatArrayOf(0.9f, 912f, -10f, 880f, 112f, 835f, 112f), floatArrayOf(0.6f, 818f, -10f, 832f, 78f, 838f, 112f, 790f, 190f), floatArrayOf(1f, 920f, 160f, 1025f, 65f, 1148f, -6f), floatArrayOf(0.8f, 880f, 112f, 920f, 160f),
            floatArrayOf(1f, 1025f, 65f, 1143f, 133f, 1234f, -8f), floatArrayOf(1f, 1143f, 133f, 1090f, 232f, 1095f, 380f), floatArrayOf(0.7f, 920f, 160f, 912f, 215f, 898f, 320f, 940f, 345f), floatArrayOf(0.8f, 920f, 160f, 935f, 222f, 970f, 268f), floatArrayOf(0.5f, 1095f, 384f, 1073f, 432f, 1028f, 470f), floatArrayOf(0.7f, 1073f, 432f, 1157f, 470f, 1230f, 512f), floatArrayOf(0.5f, 1157f, 470f, 1128f, 542f),
            floatArrayOf(0.8f, 1271f, 172f, 1193f, 252f), floatArrayOf(0.35f, 1271f, 172f, 1372f, 142f, 1465f, 121f), floatArrayOf(0.5f, 1535f, 190f, 1627f, 200f), floatArrayOf(0.9f, 600f, 540f, 680f, 502f, 745f, 496f, 852f, 470f, 936f, 449f), floatArrayOf(1f, 826f, 410f, 936f, 447f, 1060f, 502f, 1115f, 547f, 1132f, 600f, 985f, 632f, 908f, 566f, 852f, 476f),
            floatArrayOf(0.6f, 600f, 540f, 593f, 505f, 588f, 400f, 526f, 414f), floatArrayOf(0.9f, 600f, 540f, 574f, 562f, 556f, 668f, 583f, 722f), floatArrayOf(0.8f, 600f, 540f, 668f, 590f, 726f, 612f), floatArrayOf(1f, 722f, 620f, 830f, 674f, 935f, 715f, 986f, 704f), floatArrayOf(0.9f, 726f, 610f, 708f, 676f), floatArrayOf(0.8f, 980f, 632f, 975f, 655f, 990f, 702f, 1075f, 766f, 1052f, 905f), floatArrayOf(0.6f, 940f, 752f, 992f, 842f, 1042f, 910f),
            floatArrayOf(1f, 875f, 783f, 747f, 812f, 680f, 950f), floatArrayOf(0.5f, 747f, 812f, 782f, 738f), floatArrayOf(0.8f, 875f, 783f, 804f, 908f, 735f, 850f, 680f, 805f), floatArrayOf(0.6f, 555f, 896f, 620f, 945f), floatArrayOf(0.4f, 546f, 659f, 490f, 640f, 452f, 648f), floatArrayOf(0.4f, 0f, 622f, 70f, 585f, 140f, 560f), floatArrayOf(0.4f, 545f, 296f, 566f, 352f), floatArrayOf(0.3f, 0f, 290f, 120f, 240f, 200f, 222f), floatArrayOf(0.35f, 1330f, 632f, 1440f, 690f, 1560f, 720f), floatArrayOf(0.3f, 1420f, 290f, 1480f, 256f), floatArrayOf(0.35f, 700f, 690f, 640f, 760f, 583f, 723f), floatArrayOf(0.4f, 320f, 160f, 400f, 120f, 480f, 60f),
        )
        /** Warm and white lights far behind: x, y, size. */
        val lights = arrayOf(floatArrayOf(20f, 838f, 20f), floatArrayOf(70f, 868f, 15f), floatArrayOf(244f, 34f, 15f), floatArrayOf(1180f, 660f, 11f), floatArrayOf(404f, 925f, 12f), floatArrayOf(1352f, 900f, 9f), floatArrayOf(12f, 44f, 10f), floatArrayOf(1610f, 320f, 9f))
    }

    /** One blow, and memories hang in the air in pieces of glass. */
    private fun shards(s: MemScene, t: Float) {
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
                    kind = MemSprite.SHARD; rx = rr(i, 95, -0.5f, 0.5f) + (rnd(i, 96) - 0.5f) * (2.6f * (1f - spin) + 0.22f * v * d); ry = rr(i, 97, -0.55f, 0.55f) + 0.35f * sin(t * 0.5f + i); rz = rr(i, 98, -0.6f, 0.6f) + (rnd(i, 99) - 0.5f) * (2f * (1f - spin) + 0.16f * v * d)
                    poly = shard(i); alpha = c01(d / 0.06f) * leave; glare = fract(rnd(i, 100) + t * 0.13f); gain = mix(0.78f, 1.08f, c01(z + 0.6f)); blur = if (z > 0.3f) 0.005f * (z - 0.3f) / 0.25f else 0.003f * c01(-z - 0.3f); shadow = 0f; light = 0.5f * exp(-d * 5f) * punch
                }
            }
            all.sortBy { it.z }
            for (q in all) if (front && q.z > 0.16f && abs(q.x) + abs(q.y) * 1.1f > 0.5f * min(1f, a)) s.front += q else if (front) s.back += q else s.front += q
            val e = exp(-d * 6f) * punch; s.flash = (if (turn == 0) 0.9f else 0.5f) * exp(-d * 8f) * punch; s.radial = 0.9f * e; s.chroma = 1f * e; s.dx = 0.02f * e * sin(d * 70f); s.dy = 0.018f * e * cos(d * 58f); s.zoom = 1.03f + 0.07f * e
        } else s.zoom = 1.03f
    }

    /** A piece of glass: five corners on an uneven circle, in units of the sprite's half size. */
    private fun shard(i: Int): FloatArray {
        val p = FloatArray(10); val five = rnd(i, 101) < 0.55f; val cnt = if (five) 5 else 4; val st = rnd(i, 102) * 6.28f
        for (q in 0 until 5) { val u = min(q, cnt - 1); val an = st + (u + rr(i * 7 + u, 103, -0.3f, 0.3f)) * 6.2831853f / cnt; val r = rr(i * 7 + u, 104, 0.68f, 0.98f); p[q * 2] = cos(an) * r; p[q * 2 + 1] = sin(an) * r }
        return p
    }

    /** One blow: the picture cracks like a pane of glass and bursts; the memories turn slowly in the air among clear pieces, and fine cracks stay. */
    private fun glass(s: MemScene, t: Float) {
        val t0 = min(0.5f, dur * 0.1f); val run = t - t0
        // In a long clip it breaks again every 7 or 8 seconds, with other memories in the pieces.
        val rounds = max(1, ((dur - t0) / 7.5f).roundToInt()); val len = max(0.1f, (dur - t0) / rounds); val turn = if (run > 0f) min(rounds - 1, floor(run / len).toInt()) else 0
        val d = run - turn * len; val leave = if (turn < rounds - 1) 1f - smooth((d - len + 0.4f) / 0.4f) else 1f
        val crack = 0.24f; val d2 = d - crack; val on = if (turn == 0) smooth(d2 / 0.5f) else max(1f - smooth((d + 0.01f) / 0.05f), smooth(d2 / 0.5f))
        s.fall = on; s.fallX = if (person) headX * 0.7f + 0.15f else 0.5f; s.fallY = 0.42f; s.bgGain = mix(1f, 0.74f, on); s.bgBlur = 0.34f * on; s.bgSat = mix(1f, 0.62f, on); s.bgR = mix(1f, 1.05f, on); s.bgB = mix(1f, 0.92f, on); s.vignette = 0.16f + 0.14f * on; s.glow = 0.22f * on; s.camX = 0.045f * sin(t * 0.5f * v) * min(1f, a) * on; s.camY = 0.012f * sin(t * 0.37f) * on; s.speck = on * leave * (0.35f + 0.75f * punch); s.grain = 0.14f
        if (front && run > 0f) { s.person = 1f; s.cast = 0.2f * on; s.rim = 0.2f * on; s.wrap = 0.1f; s.pSat = mix(1f, 0.86f, on); s.pGain = mix(1f, 0.92f, on) }
        s.zoom = 1.03f
        if (run <= 0f) return
        s.camD = 1.6f; val all = ArrayList<MemSprite>(); val burst = if (d2 > 0f) 1f - exp(-d2 * 3.6f) else 0f; val slow = max(0f, d2); val u = min(1f, a)
        val reach = d / 0.13f * (a + 0.6f)   // how far the cracks have run
        fun put(q: MemSprite, before: Boolean) { q.big = !before; all += q }
        // The film itself in pieces: cracked at first, then flying off.
        val film = 1f - smooth(d2 / 0.35f)
        if (film > 0f) for ((i, c) in pane(turn).withIndex()) {
            val seen = c01((reach - c.from) / 0.12f) * leave * film; if (seen <= 0f) continue; val ang = atan2(c.y - hitY, c.x - hitX) + rr(i, 91 + turn, -0.3f, 0.3f); val far = rr(i, 90 + turn, 0.5f, 1.3f) * burst; val z = rr(i, 92 + turn, -0.8f, 0.62f); val g = mix(1f, 0.72f, burst); val sp = 1f - exp(-slow * 1.9f)
            put(MemSprite(MemSprite.HERO, t, c.x + cos(ang) * far * max(a, 1f) * 0.42f, c.y + sin(ang) * far * 0.42f, z * burst, c.w * g, c.h * g).apply {
                kind = MemSprite.GLASS; poly = c.poly; glare = rnd(i, 100); dev = burst; rough = 0.25f; cut = 0.85f; alpha = seen; pw = a * g; ph = g; px = c.x * g; py = c.y * g; panX = rr(i, 105, -0.003f, 0.003f); panY = rr(i, 106, -0.004f, 0.004f); gain = 1f + 0.08f * (rnd(i, 107) - 0.5f)
                rx = sp * rr(i, 95, -0.9f, 0.9f); ry = sp * rr(i, 97, -0.9f, 0.9f); rz = sp * rr(i, 98, -0.8f, 0.8f)
            }, true)
        }
        if (d2 <= -0.1f) { s.front += all; s.flash = 0.22f * exp(-d * 26f) * punch; s.dx = 0.006f * exp(-d * 16f) * punch * sin(d * 70f); return }
        // The arrangement follows the head, and the film's shape.
        val flip = if (turn % 2 == 1 || (front && headX > 0.56f)) -1f else 1f; val tall = a < 1f; val kx = if (!tall) a / 1.777f else 0.66f; val ky = if (!tall) 1f else 0.66f; val fx = (headX - 0.5f) * a; val fy = (headTop - 0.5f + 0.17f)
        fun X(v: Float) = (v - 836f) / 941f * kx * flip
        fun Y(v: Float) = (v - 470f) / 941f * ky
        val ax = if (front) fx - X(790f) else 0f; val ay = if (front) (fy + 0.18f * ky).coerceIn(-0.14f, 0.16f) else 0f
        /** A piece with these corners, [z] deep; it flew here from the blow and turns slowly. [live] = how much it moves. */
        fun piece(mem: Int, c: FloatArray, i: Int, z: Float, live: Float, delay: Float = 0f): MemSprite {
            val n = c.size / 2; var x0 = 9f; var x1 = -9f; var y0 = 9f; var y1 = -9f; for (q in 0 until n) { val x = X(c[q * 2]); val y = Y(c[q * 2 + 1]); x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) }
            var mx = (x0 + x1) / 2f; var my = (y0 + y1) / 2f; val cx = mx; val cy = my; val w = x1 - x0; val h = y1 - y0; val l = FloatArray(10)
            if (tall) { mx = mx / kx * a / 1.777f * 0.97f; my = my / ky * 1.16f }   // an upright film: the same pieces, closer together and spread up and down
            for (q in 0 until 5) { var k = min(q, n - 1); if (flip < 0f) k = (n - k) % n; l[q * 2] = (X(c[k * 2]) - cx) / (w / 2f); l[q * 2 + 1] = (Y(c[k * 2 + 1]) - cy) / (h / 2f) }
            val e = 1f - exp(-max(0f, slow - delay) * 3.8f); val deep = (1.6f - z * 1f) / 1.6f; val go = 1f + 0.010f * v * slow
            return MemSprite(mem, t, mix(hitX + (mx - hitX) * 0.2f, (mx + ax * 0.35f) * deep * go, e) + 0.008f * live * sin(t * 0.55f * v + i * 2.3f), mix(hitY + (my - hitY) * 0.2f, (my + ay * 0.35f) * deep * go, e) + 0.010f * live * sin(t * 0.7f * v + i * 1.7f), z * e, w * deep * mix(0.3f, 1f, e), h * deep * mix(0.3f, 1f, e)).apply {
                kind = MemSprite.GLASS; poly = l; rough = 0.12f; glare = fract(rnd(i, 100) + t * 0.05f); dev = 1f; val sp = 1f - e
                // It turns all the time, each its own way: tipping, swinging and slowly rolling.
                rx = 2.2f * sp * (rnd(i, 196) - 0.5f) + live * (0.24f * sin(t * 0.8f * v + i * 1.3f)); ry = 2.2f * sp * (rnd(i, 197) - 0.5f) + live * (0.44f * sin(t * 0.72f * v + i * 2.1f)); rz = 1.6f * sp * (rnd(i, 199) - 0.5f) + live * (0.08f * sin(t * 0.5f * v + i) + (rnd(i, 198) - 0.5f) * 0.07f * v * slow); alpha = c01((slow - delay) / 0.14f) * leave
            }
        }
        if (d2 > 0f) {
            val cnt = (4 + 7 * many).roundToInt().coerceAtMost(Hang.memories.size); val big = (0.72f + 0.56f * m.size)
            for (i in 0 until cnt) { val z = Hang.depth[i]; piece(shuffled(i + turn * cnt), Hang.memories[i], i, z, 1f, 0.02f * i).apply { w *= big; h *= big; tm = t + rnd(i, 94) * 2f; zoom = 1.02f; gain = mix(0.48f, 0.84f, c01((z + 0.55f) / 0.55f)); sat = 0.88f; tr = 1.05f; tg = 0.98f; tb = 0.9f; cut = if (z < -0.2f) 0.55f else 1f; blur = if (z < -0.2f) 0.0045f * (-z - 0.1f) / 0.4f else 0f }.let { q -> put(q, !front || z > 0.05f && (!tall || hypot(q.x - fx, (q.y - fy) * 0.8f) > 0.2f + q.w * 0.4f)) } }
            for ((i, c) in Hang.clear.withIndex()) piece(MemSprite.NONE, c, i + 20, if (i == 2 || i == 4) 0.03f else 0.08f, if (i in 2..4) 0.35f else 0.9f).apply { clear = if (i == 3) 1.9f else 1.15f }.let { q -> put(q, !front || hypot(q.x - fx, (q.y - fy) * 0.85f) > 0.05f + headW * a * 0.42f + min(q.w, q.h) * 0.5f) }
            for ((i, c) in Hang.gems.withIndex()) put(piece(MemSprite.NONE, c, i + 40, rr(i, 141, -0.1f, 0.14f), 2.2f).apply { clear = 1.1f; cut = 0.95f }, true)
            for ((i, c) in Hang.lens.withIndex()) put(piece(MemSprite.NONE, c, i + 70, 0.5f, 0.8f).apply { blur = if (i == 4) 0.007f else rr(i, 142, 0.0075f, 0.0125f); cut = 1f; clear = 1f }, true)
            for ((i, c) in Hang.lights.withIndex()) { val r = c[2] / 941f; put(MemSprite(MemSprite.NONE, t, X(c[0]) * 1.45f, Y(c[1]) * 1.45f + 0.006f * sin(t * 0.4f + i), -0.72f, r * 2.9f, r * 2.9f).apply { round = r * 1.45f; soft = r * 0.9f; tg = 0.86f; tb = 0.7f; alpha = on * leave * (0.35f + 0.2f * sin(t * 0.9f + i * 2f)) }, false) }
        }
        // The fine cracks hanging before the person: they run out from the blow, and stay.
        for ((i, c) in Hang.cracks.withIndex()) {
            val n = (c.size - 1) / 2; var go = 0f; val g = 1f + 0.006f * v * slow; val sway = 0.0035f * sin(t * 0.6f + i * 0.2f)
            fun P(q: Int) = floatArrayOf((X(c[1 + q * 2]) + ax * 0.8f) * g + sway, (Y(c[2 + q * 2]) + ay * 0.8f) * g + sway * 0.6f + (if (front) 0.03f else 0f))
            for (q in 0 until n - 1) {
                val A = P(q); val B = P(q + 1); val L = hypot(B[0] - A[0], B[1] - A[1]); val first = hypot(A[0] - hitX, A[1] - hitY); val done = c01(((d2 + 0.1f) / 0.4f * (a + 0.4f) - first * 0.6f - go) / L); go += L * 0.35f; if (done <= 0f) continue
                // Not across the eyes.
                val mx = (A[0] + B[0]) / 2f; val my = (A[1] + B[1]) / 2f; val face = if (front) mix(0.16f, 1f, smooth((min(hypot(mx - fx, (my - fy) * 0.85f), min(hypot(A[0] - fx, (A[1] - fy) * 0.85f), hypot(B[0] - fx, (B[1] - fy) * 0.85f))) - (0.07f + headW * a * 0.42f)) / 0.06f)) else 1f
                put(MemSprite(MemSprite.NONE, t, mx, my, 0.02f, L + 0.002f, 0.02f).apply { kind = MemSprite.CRACK; rz = atan2(B[1] - A[1], B[0] - A[0]); round = 0.0024f + 0.0030f * c[0]; cut = (0.35f + 0.75f * c[0]) * face; rough = 1f - 0.8f * c[0]; dev = done; glare = fract(rnd(i * 9 + q, 143) + 0.02f * sin(t * 0.8f + i)); alpha = leave }, true)
            }
        }
        all.sortBy { it.z }
        for (q in all) (if (q.big) s.back else s.front) += q.also { it.big = false }
        // First the crack, then the burst.
        fun kick(x: Float, f: Float) = if (x < 0f) 0f else exp(-x * f) * punch
        val e = kick(d, 16f) * 0.45f + kick(d2, 9f)
        s.flash = 0.22f * kick(d, 26f) + (if (turn == 0) 0.42f else 0.3f) * kick(d2, 15f); s.radial = 0.45f * kick(d2, 13f); s.chroma = 0.5f * kick(d2, 12f); s.dx = 0.014f * e * sin(d * 70f); s.dy = 0.013f * e * cos(d * 58f); s.zoom = 1.03f + 0.05f * e + 0.02f * c01(slow / 6f)
    }

    /** A sheet of glass [w] × [h], hit at ([x], [y]) from its middle: pieces that fill it exactly. */
    private val sheets = HashMap<Int, List<Shard>>()
    private fun sheet(key: Int, w: Float, h: Float, x: Float, y: Float, rays: Int): List<Shard> = sheets.getOrPut(key) {
        val sd = 9000 + key * 37; val an = ArrayList<Float>()
        for (i in 0 until rays) an += ((i + rr(i, sd, 0.1f, 0.9f)) * 6.2831853f / rays) % 6.2831853f
        for (c in listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f)) an += (atan2(c.second * h / 2f - y, c.first * w / 2f - x) + 6.2831853f) % 6.2831853f
        an.sort(); val n = an.size
        val edge = Array(n) { i -> val cx = cos(an[i]); val cy = sin(an[i]); val u = min(if (abs(cx) < 1e-4f) 99f else ((if (cx > 0) w / 2f else -w / 2f) - x) / cx, if (abs(cy) < 1e-4f) 99f else ((if (cy > 0) h / 2f else -h / 2f) - y) / cy); floatArrayOf(x + cx * u, y + cy * u) }
        fun at(i: Int, f: Float) = floatArrayOf(x + (edge[i][0] - x) * f, y + (edge[i][1] - y) * f)
        val f1 = FloatArray(n) { rr(it, sd + 1, 0.2f, 0.42f) }; val f2 = FloatArray(n) { rr(it, sd + 2, 0.55f, 0.8f) }; val out = ArrayList<Shard>()
        fun add(vararg c: FloatArray) {
            val x0 = c.minOf { it[0] }; val x1 = c.maxOf { it[0] }; val y0 = c.minOf { it[1] }; val y1 = c.maxOf { it[1] }; if (x1 - x0 < 0.004f || y1 - y0 < 0.004f) return
            val mx = (x0 + x1) / 2f; val my = (y0 + y1) / 2f; val l = FloatArray(10); for (q in 0 until 5) { val z = c[min(q, c.size - 1)]; l[q * 2] = (z[0] - mx) / ((x1 - x0) / 2f); l[q * 2 + 1] = (z[1] - my) / ((y1 - y0) / 2f) }
            out += Shard(mx, my, x1 - x0, y1 - y0, l, c.minOf { hypot(it[0] - x, it[1] - y) })
        }
        for (i in 0 until n) {
            val j = (i + 1) % n; val hit = floatArrayOf(x, y); val p1 = at(i, f1[i]); val p2 = at(j, f1[j]); val q1 = at(i, f2[i]); val q2 = at(j, f2[j])
            add(hit, p1, p2)
            for ((u, v, z) in listOf(Triple(arrayOf(p1, q1), arrayOf(p2, q2), 0), Triple(arrayOf(q1, edge[i]), arrayOf(q2, edge[j]), 1))) {
                val how = rnd(i * 3 + z, sd + 3); if (how < 0.35f || !convex(u[0], u[1], v[1], v[0])) { add(u[0], u[1], v[1]); add(u[0], v[1], v[0]) } else if (how < 0.55f) { add(u[0], u[1], v[0]); add(u[1], v[1], v[0]) } else add(u[0], u[1], v[1], v[0])
            }
        }
        out
    }

    /** Pieces of glass fly together into one memory that fills the picture, its cracks close, and it breaks into the next one. */
    private fun join(s: MemScene, t: Float) {
        val from = min(0.35f, dur * 0.06f); val end = max(from + 1f, dur - min(0.9f, dur * 0.14f))
        val c = cuts(from, max(from + 0.2f, end - 1.2f / v), 2.5f / v, 2.0f / v); val j = lastAt(c, t)
        s.vignette = 0.2f; s.grain = 0.12f; s.glow = 0.12f; s.zoom = 1.02f; s.camD = 1.6f
        if (person) { s.person = 1f; s.match = 0.9f; s.wrap = 0.24f; s.cast = 0.22f; s.rim = 0.15f }
        if (j < 0) return
        val crack = 0.16f
        fun over(i: Int) = if (i + 1 < c.size) c[i + 1] else end
        fun late(i: Int) = if (person || i == 0) 0f else 0.45f
        val w = a * 1.06f; val h = 1.06f; val rays = (8 + 6 * many).roundToInt(); var full = 0f; var kick = 0f
        fun where(i: Int) = floatArrayOf(rr(i, 130, -0.26f, 0.26f) * a, rr(i, 131, -0.22f, 0.2f))
        fun piece(i: Int, q: Int, g: Shard, x: Float, y: Float, z: Float, k: Float) = MemSprite(mem(i), t - c[i], x, y, z, g.w * k, g.h * k).apply { kind = MemSprite.GLASS; poly = g.poly; pw = w * k; ph = h * k; px = g.x * k; py = g.y * k; glare = fract(rnd(q, 132) + t * 0.06f); zoom = 1.04f; rough = 0.5f }
        // The one before bursts past us.
        if (j > 0 || t >= end) { val i = if (t >= end) c.size - 1 else j - 1; val o = t - over(i); val hit = where(i); if (o < 1.15f) {
            kick = max(kick, exp(-o * 8f))
            for ((q, g) in sheet(i, w, h, hit[0], hit[1], rays).withIndex()) {
                val b = 1f - exp(-o * 3.4f); val ang = atan2(g.y - hit[1], g.x - hit[0]) + rr(q, 133, -0.3f, 0.3f); val go = b * rr(q, 134, 0.35f, 1.15f) + 0.25f * o; val z = b * rr(q, 135, -0.7f, 0.95f)
                val x = g.x + cos(ang) * go * max(a, 1f) * 0.62f; val y = g.y + sin(ang) * go * 0.7f + 0.3f * o * o
                val sp = piece(i, q, g, x, y, z, 1f).apply { dev = c01(b * 1.6f); rx = b * rr(q, 136, -1.5f, 1.5f); ry = b * rr(q, 137, -1.5f, 1.5f); rz = b * rr(q, 138, -0.9f, 0.9f); alpha = 1f - smooth((o - 0.45f) / 0.65f); blur = if (z > 0.55f) 0.006f * (z - 0.55f) else 0f; my = 0.012f * exp(-o * 6f) }
                val hx = (headX - 0.5f) * a; val clear = hypot(x - hx, (y - headTop + 0.4f) * 0.8f) > 0.34f * min(1f, a) + (g.w + g.h) * 0.22f; if (person && !(clear && z > 0.15f)) s.back += sp else s.front += sp
            }
        } }
        if (t < end) {
            val i = j; val d = t - c[i] - late(i); val len = over(i) - c[i] - late(i); val g0 = min(1.0f / v.coerceAtLeast(0.7f), len * 0.46f); val hit = where(i)
            val shut = smooth((d - g0) / 0.3f); val open = smooth((d - (len - crack)) / 0.03f); full = c01((d - g0 + 0.03f) / 0.05f)
            if (full > 0f) s.back += MemSprite(mem(i), t - c[i], 0f, 0f, 0f, w, h).apply { zoom = 1.04f; alpha = full; gain = 1f }
            if (d > 0f && (shut < 1f || open > 0f)) for ((q, g) in sheet(i, w, h, hit[0], hit[1], rays).withIndex()) {
                val wait = 0.3f * rnd(q, 140) * g0; val e = outCubic((d - wait) / (g0 - wait)); val u = 1f - e; val ang = atan2(g.y, g.x) + rr(q, 141, -0.9f, 0.9f) * u; val out = u * rr(q, 142, 0.7f, 1.7f)
                val seen = if (open > 0f) c01(((d - len + crack) / (crack * 0.75f) * (a * 0.6f + 0.6f) - g.from) / 0.12f) else 1f - shut; if (seen <= 0f) continue
                s.back += piece(i, q, g, g.x + cos(ang) * out * max(a, 1f) * 0.8f, g.y + sin(ang) * out * 0.9f, u * rr(q, 143, -1.5f, 0.5f), 1f).apply { dev = c01(u * 2.5f); cut = 0.72f; rx = u * rr(q, 144, -2.4f, 2.4f); ry = u * rr(q, 145, -2.4f, 2.4f); rz = u * rr(q, 146, -1.6f, 1.6f); alpha = c01((d - wait) / 0.14f) * seen; gain = mix(1f, 0.85f, u) }
            }
            // A light runs over it as the cracks close.
            val snap = d - g0; if (snap > 0f) { s.flash += 0.12f * exp(-snap * 9f) * punch; s.zoom += 0.014f * exp(-snap * 7f) * sin(snap * 20f) * punch }
            s.zoom += 0.035f * c01(d / max(0.3f, len))
        } else s.zoom += 0.035f * exp(-(t - end) * 4f)
        val dim = if (t < end) smooth((t - c[0]) / 0.4f) else 1f - smooth((t - end) / 0.5f); s.bgGain = mix(1f, 0.7f, dim); s.bgBlur = 0.38f * dim; s.bgSat = mix(1f, 0.62f, dim); s.bgR = mix(1f, 1.05f, dim); s.bgB = mix(1f, 0.92f, dim); s.fall = dim; s.fallX = if (person) headX * 0.7f + 0.15f else 0.5f; s.fallY = 0.42f; s.speck = 0.4f * dim * (0.4f + punch)
        s.flash += 0.3f * kick * kick * punch; s.radial = 0.5f * kick * punch * c01(kick * 1.6f - 0.6f); s.chroma = 0.45f * kick * kick * punch; s.dx = 0.014f * kick * sin(t * 70f) * punch; s.dy = 0.013f * kick * cos(t * 58f) * punch; s.zoom += 0.04f * kick * punch
        s.back.sortBy { if (it.kind == MemSprite.PLAIN) -9f else it.z }; s.front.sortBy { it.z }
    }

    /** Big panels of glass hang around the person; one after another is hit, shatters and falls, and the next memory takes its place. */
    private fun gallery(s: MemScene, t: Float) {
        s.bgGain = 0.68f; s.bgBlur = 0.42f; s.bgSat = 0.62f; s.bgR = 1.05f; s.bgB = 0.92f; s.fall = 1f; s.fallX = if (person) headX * 0.7f + 0.15f else 0.5f; s.fallY = 0.42f; s.vignette = 0.3f; s.glow = 0.3f; s.speck = 0.45f * (0.4f + punch); s.grain = 0.12f; s.dust = 0.3f * punch; s.camD = 1.6f; s.zoom = 1.02f
        if (front) { s.person = 1f; s.cast = 0.28f; s.rim = 0.35f; s.wrap = 0.18f }
        s.camX = 0.05f * sin(t * 0.42f * v) * min(1f, a); s.camY = 0.012f * sin(t * 0.3f); s.camZ = -0.10f * t / max(4f, dur)
        // x, y, z, width, height, turned.
        val land = arrayOf(floatArrayOf(-0.60f, -0.05f, -0.1f, 0.56f, 0.62f, 0.5f), floatArrayOf(0.62f, -0.03f, -0.1f, 0.56f, 0.62f, -0.5f), floatArrayOf(-0.34f, -0.24f, -0.85f, 0.74f, 0.5f, 0.22f), floatArrayOf(0.40f, -0.22f, -0.85f, 0.74f, 0.5f, -0.22f), floatArrayOf(-0.72f, 0.30f, 0.22f, 0.44f, 0.36f, 0.62f), floatArrayOf(0.72f, 0.31f, 0.22f, 0.44f, 0.36f, -0.62f), floatArrayOf(0.02f, -0.42f, -1.5f, 0.9f, 0.56f, 0f), floatArrayOf(-0.98f, -0.36f, -0.7f, 0.6f, 0.44f, 0.5f), floatArrayOf(1.02f, -0.34f, -0.7f, 0.6f, 0.44f, -0.5f))
        val tall = arrayOf(floatArrayOf(-0.19f, -0.27f, -0.25f, 0.32f, 0.3f, 0.42f), floatArrayOf(0.2f, -0.2f, -0.25f, 0.32f, 0.3f, -0.42f), floatArrayOf(0.02f, -0.47f, -0.9f, 0.5f, 0.34f, 0f), floatArrayOf(-0.21f, 0.12f, -0.5f, 0.32f, 0.3f, 0.4f), floatArrayOf(0.22f, 0.17f, -0.5f, 0.32f, 0.3f, -0.4f), floatArrayOf(-0.2f, 0.36f, 0.2f, 0.24f, 0.18f, 0.5f), floatArrayOf(0.21f, 0.38f, 0.2f, 0.24f, 0.18f, -0.5f))
        val slots = if (a >= 1f) land else tall; val cnt = ((slots.size - 3) + 3 * many * 1.4f).roundToInt().coerceIn(5, slots.size); val wide = if (a >= 1f) a / 1.78f else a / 0.5625f; val lift = if (front) 0f else 0.1f; val size = 0.75f + 0.5f * m.size.coerceIn(0f, 1f)
        val c = cuts(min(1.5f, dur * 0.25f), max(1.6f, dur - 0.9f), 1.0f / v, 0.62f / v); val all = ArrayList<MemSprite>()
        // Whose turn it is: the near ones first, never the same twice in a row.
        fun slotOf(k: Int) = intArrayOf(1, 0, 3, 4, 2, 5, 7, 8, 6).filter { it < cnt }.let { l -> l[k % l.size] }
        for (q in 0 until cnt) {
            val p = slots[q]; val ry = p[5] + 0.07f * sin(t * 0.5f * v + q * 1.7f); val cy = cos(ry); val sy = sin(ry); val w = p[3] * size * (if (a >= 1f) min(1f, wide) else 1f); val h = p[4] * size; val bob = 0.01f * sin(t * 0.8f + q * 2.1f)
            val X = p[0] * wide; val Y = p[1] + lift + bob; val Z = p[2]
            val hits = c.indices.filter { slotOf(it) == q }; val last = hits.lastOrNull { c[it] <= t }; val next = hits.firstOrNull { c[it] > t }; val here = (last ?: -1).let { l -> if (l < 0) q else cnt + l }
            val born = if (last == null) 0.09f * q else c[last] + 0.42f; val age = t - born; val in_ = outCubic(age / 0.75f)
            fun look(sp: MemSprite) = sp.apply { kind = MemSprite.GLASS; this.ry = ry; gain = mix(0.72f, 1.05f, c01((Z + 1.1f) / 1.1f)); blur = if (Z < -0.6f) 0.0014f * (-Z - 0.6f) else 0f; glare = fract(0.13f * q + t * 0.045f); rough = 0.5f }
            val crack = 0.15f; val soon = if (next != null) t - (c[next] - crack) else -1f
            if (age > 0f) {
                val back = 1f - in_; val zz = Z - 0.9f * back; val turnIn = back * (if (p[0] > 0f) -0.9f else 0.9f)
                if (soon <= 0f) all += look(MemSprite(shuffled(here), t + q, X, Y + 0.12f * back, zz, w, h)).apply { this.ry += turnIn; poly = floatArrayOf(-1f, -1f, 1f, -1f, 1f, 1f, -1f, 1f, -1f, 1f); rough = 0f; alpha = c01(age / 0.25f) }
                else {
                    all += look(MemSprite(shuffled(here), t + q, X, Y, Z, w, h)).apply { poly = floatArrayOf(-1f, -1f, 1f, -1f, 1f, 1f, -1f, 1f, -1f, 1f); rough = 0f }
                    val hx = rr(here, 150, -0.28f, 0.28f) * w; val hy = rr(here, 151, -0.28f, 0.28f) * h
                    for (g in sheet(500 + here, w, h, hx, hy, 7)) { val seen = c01((soon / crack * 1.3f * max(w, h) - g.from) / 0.05f); if (seen > 0f) all += look(MemSprite(shuffled(here), t + q, X + g.x * cy, Y + g.y, Z - g.x * sy + 0.002f, g.w, g.h)).apply { poly = g.poly; pw = w; ph = h; px = g.x; py = g.y; dev = 0.12f; alpha = seen } }
                }
            }
            if (last != null && t - c[last] < 1.5f) {
                val o = t - c[last]; val was = hits.lastOrNull { it < last }.let { l -> if (l == null) q else cnt + l }; val hx = rr(was, 150, -0.28f, 0.28f) * w; val hy = rr(was, 151, -0.28f, 0.28f) * h; val b = 1f - exp(-o * 5f)
                for ((i, g) in sheet(500 + was, w, h, hx, hy, 7).withIndex()) {
                    val dx = (g.x - hx) * b * rr(i, 152, 0.5f, 1.1f); val dy = (g.y - hy) * b * rr(i, 153, 0.3f, 0.8f); val out = b * rr(i, 154, 0.02f, 0.42f); val x = g.x + dx
                    all += look(MemSprite(shuffled(was), t + q, X + x * cy + out * sy * 0.8f, Y + g.y + dy - 0.05f * b + 0.62f * o * o, Z - x * sy + out * cy, g.w, g.h)).apply { poly = g.poly; pw = w; ph = h; px = g.x; py = g.y; dev = c01(0.12f + b); rx = b * rr(i, 155, -0.9f, 0.9f) + o * rr(i, 156, -1.6f, 1.6f); this.ry += o * rr(i, 157, -1.6f, 1.6f); rz = o * rr(i, 158, -1.1f, 1.1f); alpha = 1f - smooth((o - 1.0f) / 0.5f) }
                }
                for (i in 0 until 12) { val g = rnd(i + was * 12, 160) * 6.28f; val far = b * rr(i, 161, 0.1f, 0.42f); val sz = 0.008f + 0.02f * rnd(i, 162); all += MemSprite(MemSprite.NONE, t, X + hx * cy + cos(g) * far, Y + hy + sin(g) * far + 0.6f * o * o, Z + 0.1f + 0.5f * b * rnd(i, 163), sz * 1.3f, sz).apply { kind = MemSprite.GLASS; poly = splinter(i); rx = 6f * rnd(i, 164) + 5f * o; this.ry = 4f * o * rnd(i, 165); rz = 6f * rnd(i, 166); alpha = 0.9f * (1f - smooth((o - 0.9f) / 0.5f)) } }
            }
        }
        all.sortBy { it.z }
        for (q in all) if (front && q.z > 0.1f && abs(q.x - (headX - 0.5f) * a) > 0.3f * min(1f, a) + q.w * 0.3f) s.front += q else if (front) s.back += q else s.front += q
        val j = lastAt(c, t); val e = if (j >= 0) exp(-(t - c[j]) * 11f) * punch else 0f
        s.flash = 0.10f * e; s.chroma = 0.25f * e; s.dx = 0.007f * e * sin(t * 71f); s.dy = 0.006f * e * cos(t * 59f); s.zoom += 0.012f * e; if (t < 0.25f) { val q = t / 0.25f; s.fall = q; s.speck *= q; s.bgGain = mix(1f, s.bgGain, q); s.bgBlur *= q; s.bgSat = mix(1f, s.bgSat, q) }
    }

    private val times by lazy { EyeTimes(m, n, dur) }
    /** When each memory inside the eye begins. The first can already be seen in the pupil, the last one until the eye closes around it. */
    private val inEye: FloatArray by lazy {
        val from = if (flight) times.t1 - min(0.9f, (times.t1 - times.t0) * 0.34f) else times.t1; val to = times.t2; val per = 0.85f + 2.2f * many
        val want = ((to - times.t1) / min(per, max(0.6f, (to - times.t1) / n))).roundToInt().coerceIn(1, 200); val r = ArrayList<Float>(); r += from
        if (m.beat && beats.size > 2) { val gap = (to - times.t1) / want * 0.8f; for (b in beats) if (b > times.t1 + gap * 0.5f && b < to - 0.3f && b - (if (r.size == 1) times.t1 else r.last()) >= gap) r += b }
        if (r.size == 1) for (i in 1 until want) r += times.t1 + (to - times.t1) * i / want
        r.toFloatArray()
    }

    /** Inside the eye: one memory after another, whole and sharp, each coming out of a soft light. How the camera gets in and out: [EyeCamera]. */
    private fun eye(s: MemScene, t: Float) {
        val w = times; s.vignette = 0f; s.grain = 0f
        val from = if (flight) w.t0 else w.t1; val end = if (flight) w.t3 else w.t2 + 0.45f; if (t <= from || t >= end) return
        // The darker corners, the grain and the soft light come and go with the flight.
        val on = smooth((t - from) / 0.5f) * smooth((end - t) / 0.5f); s.vignette = 0.24f * on; s.grain = 0.10f * on; s.glow = 0.14f * on; if (t <= inEye[0]) return
        val j = max(0, lastAt(inEye, t)); val d = t - inEye[j]; val len = (if (j + 1 < inEye.size) inEye[j + 1] else w.t3) - inEye[j]
        fun shot(i: Int, al: Float) {
            val q = t - inEye[i]; val l = max(0.6f, (if (i + 1 < inEye.size) inEye[i + 1] else w.t3) - inEye[i]); val p = q / l; val dir = if (i % 2 == 0) 1f else -1f
            s.back += MemSprite(if (m.seed <= 1) mem(i) else shuffled(i), q, 0f, 0f, 0f, a * 1.002f, 1.002f).apply { big = true; zoom = 1.02f + 0.045f * (if (i % 3 == 1) 1f - p else p); panX = dir * 0.008f * (p - 0.5f); alpha = al; gain = 1f }
        }
        val fade = 0.22f; if (j > 0 && d < fade) shot(j - 1, 1f); shot(j, if (j > 0) smooth(d / fade) else if (flight) 1f else smooth(d / 0.35f) )
        if (!flight && t > w.t2) s.back.last().alpha = 1f - smooth((t - w.t2) / 0.45f)
        val inside = t in w.t1..w.t2; val hit = if (j > 0) exp(-d * 9f) else 0f; val pass = if (t >= w.t1) exp(-(t - w.t1) * 5f) else exp(-(w.t1 - t) * 11f); val leave = if (t <= w.t2) exp(-(w.t2 - t) * 9f) else exp(-(t - w.t2) * 9f)
        s.flash = (0.34f * hit + 0.30f * pass + 0.16f * leave) * punch; s.chroma = (0.30f * hit + 0.5f * pass) * punch; s.radial = 0.16f * hit * punch; s.zoom = 1f + 0.012f * hit * punch; if (inside) s.glow = 0.14f + 0.20f * max(hit, pass) * punch
    }

    /** A splinter: three corners, mostly long and thin. */
    private fun splinter(i: Int): FloatArray {
        val p = FloatArray(10); val st = rnd(i, 102) * 6.28f
        for (q in 0 until 5) { val u = min(q, 2); val an = st + (u + rr(i * 7 + u, 103, -0.28f, 0.28f)) * 2.0943951f; val r = rr(i * 7 + u, 104, 0.4f, 1f); p[q * 2] = cos(an) * r; p[q * 2 + 1] = sin(an) * r }
        return p
    }

    companion object {
        /** Reads from [cover] (how much of the person is where, [gw] × [gh] over the frame): the free place beside the head, and the head (middle, top, width). */
        fun place(cover: FloatArray, gw: Int, gh: Int): FloatArray {
            val c = FloatArray(gw); for (x in 0 until gw) for (y in gh / 20..gh * 47 / 100) c[x] += cover[y * gw + x]
            val most = cover.maxOrNull() ?: 0f; if (most < 0.05f) return floatArrayOf(free(c), 0.5f, 0.2f, 0.12f)
            val top = (0 until gh).firstOrNull { y -> (0 until gw).any { cover[y * gw + it] > most * 0.45f } } ?: 0; val end = min(gh - 1, top + gh / 7)
            var s = 0f; var q = 0f; for (y in top..end) for (x in 0 until gw) { val v = cover[y * gw + x]; s += v; q += v * (x + 0.5f) }
            return floatArrayOf(free(c), if (s > 0f) q / s / gw else 0.5f, top.toFloat() / gh, s / most / (end - top + 1) / gw * 1.25f)
        }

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
