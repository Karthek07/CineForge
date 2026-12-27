package com.cineforge.app.engine

import kotlinx.serialization.Serializable
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// ---------------------------------------------------------------- masks

/** Mask shapes. Ids are sent to the shader, keep them stable. */
enum class MaskType(val id: Int, val label: String) {
    RADIAL(0, "Radial"),
    LINEAR(1, "Linear"),
    MIRROR(2, "Mirror"),
    RECT(3, "Rectangle"),
    LUMA(4, "Luma range"),
    SKY(5, "Sky"),
    COLOR(6, "Color range"),
    /** AI masks and the brush are pictures (rasters) of the mask, made on the phone. */
    SUBJECT(7, "Subject"),
    OBJECT(8, "Object"),
    PEOPLE(9, "People"),
    BRUSH(10, "Brush"),
    AISKY(11, "AI Sky"),
    ;

    val isRaster: Boolean get() = id >= 7
    /** Has a shape to drag on the picture (and can follow a tracked subject). */
    val hasShape: Boolean get() = this == RADIAL || this == LINEAR || this == MIRROR || this == RECT || this == SKY

    companion object {
        fun of(id: Int) = entries.firstOrNull { it.id == id } ?: RADIAL
    }
}

const val MAX_MASKS = 4

/** Side of the square raster an AI / brush mask is stored and sampled at (frame space). */
const val RASTER_SIZE = 1024

/**
 * A local adjustment ("power window"). Geometry is in frame space with y pointing DOWN
 * (0,0 = top-left, 1,1 = bottom-right). Sizes are in units of the frame HEIGHT, so a radial mask is a
 * true circle at any aspect ratio and resolution. [rotation] is in degrees, clockwise on screen.
 */
@Serializable
data class Mask(
    val id: String = UUID.randomUUID().toString().take(8),
    val type: Int = MaskType.RADIAL.id,
    val enabled: Boolean = true,
    val invert: Boolean = false,
    val cx: Float = 0.5f,
    val cy: Float = 0.5f,
    /** Radial/rect: half-width. Linear/mirror/sky: unused. */
    val rx: Float = 0.32f,
    /** Radial/rect: half-height. Mirror: half-width of the band. */
    val ry: Float = 0.24f,
    val rotation: Float = 0f,
    /** Edge softness 0..1. For linear/mirror/sky it is the transition length (in frame heights). */
    val feather: Float = 0.35f,
    /** Rectangle corner rounding 0..1. */
    val roundness: Float = 0.2f,
    val opacity: Float = 1f,
    /** Luminance refine (a qualifier): the mask only acts where luma is inside [lumaLo, lumaHi]. */
    val lumaLo: Float = 0f,
    val lumaHi: Float = 1f,
    // Adjustments inside the mask
    val exposure: Float = 0f,     // -3..3 EV, linear light
    val contrast: Float = 0f,     // -1..1
    val highlights: Float = 0f,   // -1..1
    val shadows: Float = 0f,      // -1..1
    val temperature: Float = 0f,  // -1..1, linear light
    val tint: Float = 0f,         // -1..1
    val saturation: Float = 0f,   // -1..1
    /** -1..1. Positive = sharpen, negative = lens blur (defocus) inside the mask. */
    val sharpness: Float = 0f,
    /** Raster masks: grey PNG of the mask (frame space, white = inside) and its version (bumped on every change). */
    val raster: String? = null,
    val rasterVer: Int = 0,
    /** Shown name ("Background" = inverted subject, "Object" …); null = the type's name. */
    val name: String? = null,
    /** Colour range (a qualifier on any mask; the whole mask for COLOR): hue 0..1, saturation 0..1, tolerance 0 = off. */
    val colorHue: Float = 0f,
    val colorSat: Float = 0.5f,
    val colorTol: Float = 0f,
    /** A second part combined with this one: 0 none, 1 add, 2 subtract. */
    val partMode: Int = 0,
    val partType: Int = MaskType.RADIAL.id,
    val partInvert: Boolean = false,
    val partCx: Float = 0.5f,
    val partCy: Float = 0.5f,
    val partRx: Float = 0.2f,
    val partRy: Float = 0.2f,
    val partRotation: Float = 0f,
    val partFeather: Float = 0.4f,
    val partRaster: String? = null,
    val partRasterVer: Int = 0,
    /** Object masks in videos: file of the tapped object's box in every frame of the clip it was tapped in. */
    val track: String? = null,
) {
    val kind: MaskType get() = MaskType.of(type)
    val label: String get() = name ?: kind.label
    val active: Boolean get() = enabled && opacity > 0.001f

    companion object {
        fun create(type: MaskType): Mask = when (type) {
            MaskType.RADIAL -> Mask(type = type.id, rx = 0.30f, ry = 0.30f, feather = 0.5f, exposure = 0.4f)
            MaskType.LINEAR -> Mask(type = type.id, cy = 0.38f, feather = 0.30f, exposure = -0.5f)
            MaskType.MIRROR -> Mask(type = type.id, ry = 0.10f, feather = 0.18f, sharpness = -0.6f, invert = true)
            MaskType.RECT -> Mask(type = type.id, rx = 0.45f, ry = 0.28f, feather = 0.3f, roundness = 0.25f, exposure = 0.3f)
            MaskType.LUMA -> Mask(type = type.id, lumaLo = 0.65f, lumaHi = 1f, feather = 0.3f, highlights = -0.3f)
            MaskType.SKY -> Mask(type = type.id, cy = 0.55f, feather = 0.25f, saturation = 0.2f, exposure = -0.3f)
            MaskType.COLOR -> Mask(type = type.id, colorHue = 0.58f, colorSat = 0.5f, colorTol = 0.35f, feather = 0.3f, saturation = 0.25f)
            MaskType.SUBJECT, MaskType.OBJECT, MaskType.PEOPLE -> Mask(type = type.id, feather = 0.1f, exposure = 0.3f)
            MaskType.AISKY -> Mask(type = type.id, feather = 0.1f, exposure = -0.3f, saturation = 0.2f)
            MaskType.BRUSH -> Mask(type = type.id, feather = 0.1f, exposure = -0.4f)
        }
    }
}

// ---------------------------------------------------------------- curves

/** One curve: control points sorted by x, both in 0..1. Always has the two end points. */
@Serializable
data class Curve(val xs: List<Float> = listOf(0f, 1f), val ys: List<Float> = listOf(0f, 1f)) {
    val isIdentity: Boolean
        get() = xs.size == ys.size && xs.indices.all { abs(xs[it] - ys[it]) < 1e-4f }

    fun points(): List<Pair<Float, Float>> = xs.zip(ys)

    companion object {
        fun of(points: List<Pair<Float, Float>>): Curve {
            val s = points.sortedBy { it.first }
            return Curve(s.map { it.first.coerceIn(0f, 1f) }, s.map { it.second.coerceIn(0f, 1f) })
        }
    }
}

/**
 * Master + per-channel RGB curves. Evaluated with monotone cubic Hermite (Fritsch-Carlson) splines:
 * smooth like Resolve / Lightroom, but never overshoots, so no inverted tones or clipping ripples.
 */
@Serializable
data class CurveSet(
    val master: Curve = Curve(),
    val red: Curve = Curve(),
    val green: Curve = Curve(),
    val blue: Curve = Curve(),
) {
    val isIdentity: Boolean get() = master.isIdentity && red.isIdentity && green.isIdentity && blue.isIdentity

    fun channel(i: Int): Curve = when (i) { 1 -> red; 2 -> green; 3 -> blue; else -> master }

    fun withChannel(i: Int, c: Curve): CurveSet = when (i) {
        1 -> copy(red = c); 2 -> copy(green = c); 3 -> copy(blue = c); else -> copy(master = c)
    }

    /** RGB lookup table with [n] entries per channel (output already includes the master curve). */
    fun bake(n: Int = CURVE_LUT_SIZE): FloatArray {
        val m = MonotoneSpline(master)
        val r = MonotoneSpline(red)
        val g = MonotoneSpline(green)
        val b = MonotoneSpline(blue)
        val out = FloatArray(n * 3)
        for (i in 0 until n) {
            val x = i / (n - 1f)
            val v = m.eval(x)
            out[i * 3] = r.eval(v)
            out[i * 3 + 1] = g.eval(v)
            out[i * 3 + 2] = b.eval(v)
        }
        return out
    }
}

const val CURVE_LUT_SIZE = 1024

class MonotoneSpline(curve: Curve) {
    private val x: FloatArray
    private val y: FloatArray
    private val m: FloatArray

    init {
        val pts = curve.points().sortedBy { it.first }.distinctBy { (it.first * 10000).toInt() }
        x = FloatArray(pts.size) { pts[it].first }
        y = FloatArray(pts.size) { pts[it].second }
        val n = pts.size
        m = FloatArray(n)
        if (n >= 2) {
            val d = FloatArray(n - 1) { (y[it + 1] - y[it]) / max(x[it + 1] - x[it], 1e-6f) }
            m[0] = d[0]
            m[n - 1] = d[n - 2]
            for (i in 1 until n - 1) m[i] = if (d[i - 1] * d[i] <= 0f) 0f else (d[i - 1] + d[i]) / 2f
            for (i in 0 until n - 1) {
                if (d[i] == 0f) {
                    m[i] = 0f; m[i + 1] = 0f
                } else {
                    val a = m[i] / d[i]
                    val b = m[i + 1] / d[i]
                    val s = a * a + b * b
                    if (s > 9f) {
                        val t = 3f / sqrt(s)
                        m[i] = t * a * d[i]
                        m[i + 1] = t * b * d[i]
                    }
                }
            }
        }
    }

    fun eval(v: Float): Float {
        val n = x.size
        if (n == 0) return v
        if (n == 1) return y[0]
        if (v <= x[0]) return y[0]
        if (v >= x[n - 1]) return y[n - 1]
        var i = 0
        while (i < n - 2 && v > x[i + 1]) i++
        val h = x[i + 1] - x[i]
        val t = (v - x[i]) / h
        val t2 = t * t
        val t3 = t2 * t
        val r = (2 * t3 - 3 * t2 + 1) * y[i] + (t3 - 2 * t2 + t) * h * m[i] +
            (-2 * t3 + 3 * t2) * y[i + 1] + (t3 - t2) * h * m[i + 1]
        return min(max(r, 0f), 1f)
    }
}
