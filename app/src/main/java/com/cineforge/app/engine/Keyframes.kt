package com.cineforge.app.engine

import com.cineforge.app.safeIn
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * Keyframes.
 *
 * Times are stored in the clip's SOURCE media time (µs into the file), the way Premiere / Resolve
 * attach keyframes to the footage: trimming the head, changing the speed or splitting a clip never
 * moves a keyframe off the frame it was set on, and both halves of a split keep animating exactly
 * as before. The playhead / the GPU effects convert timeline time to source time with
 * [ClipTiming.sourceUs].
 *
 * The easing on a keyframe shapes the segment that LEAVES it (towards the next keyframe), like
 * After Effects' outgoing influence. Every curve is a cubic Bézier (CSS / AE convention) solved
 * exactly, so motion is smooth at any frame rate and identical in preview and 4K/8K export.
 */
@Serializable
data class Keyframe(
    val tUs: Long,
    val v: Float,
    val ease: Int = Ease.SMOOTH,
    /** Custom Bézier handles (only used when [ease] == [Ease.CUSTOM]). y may overshoot 0..1. */
    val x1: Float = 0.45f,
    val y1: Float = 0f,
    val x2: Float = 0.55f,
    val y2: Float = 1f,
)

/** All keyframes of one animated value. [keys] is always sorted by time, one key per time. */
@Serializable
data class KeyTrack(val id: String, val keys: List<Keyframe> = emptyList())

object Ease {
    const val LINEAR = 0
    const val IN = 1
    const val OUT = 2
    const val SMOOTH = 3
    const val HOLD = 4
    const val CUSTOM = 5

    val LABELS = listOf("Linear", "Ease in", "Ease out", "Smooth", "Hold", "Custom")

    /** Bézier handles (x1, y1, x2, y2) for an easing. */
    fun handles(k: Keyframe): FloatArray = when (k.ease) {
        LINEAR -> floatArrayOf(0f, 0f, 1f, 1f)
        IN -> floatArrayOf(0.42f, 0f, 1f, 1f)
        OUT -> floatArrayOf(0f, 0f, 0.58f, 1f)
        SMOOTH -> floatArrayOf(0.45f, 0f, 0.55f, 1f)
        CUSTOM -> floatArrayOf(k.x1.coerceIn(0f, 1f), k.y1, k.x2.coerceIn(0f, 1f), k.y2)
        else -> floatArrayOf(0f, 0f, 1f, 1f)
    }

    /** Eased progress for segment progress [u] (0..1) leaving keyframe [k]. */
    fun apply(k: Keyframe, u: Float): Float {
        if (u <= 0f) return 0f
        if (u >= 1f) return 1f
        return when (k.ease) {
            HOLD -> 0f
            LINEAR -> u
            else -> {
                val h = handles(k)
                bezier(h[0], h[1], h[2], h[3], u)
            }
        }
    }

    /**
     * y of a unit cubic Bézier (P0 = 0,0, P3 = 1,1) at x: Newton–Raphson on x(t), falling back to
     * bisection where the slope is flat (the same robust solve browsers use for CSS easing).
     */
    fun bezier(x1: Float, y1: Float, x2: Float, y2: Float, x: Float): Float {
        val cx = 3.0 * x1
        val bx = 3.0 * (x2 - x1) - cx
        val ax = 1.0 - cx - bx
        val cy = 3.0 * y1
        val by = 3.0 * (y2 - y1) - cy
        val ay = 1.0 - cy - by
        fun sx(t: Double) = ((ax * t + bx) * t + cx) * t
        fun dx(t: Double) = (3.0 * ax * t + 2.0 * bx) * t + cx
        val xd = x.toDouble()
        var t = xd
        var solved = false
        for (i in 0 until 8) {
            val err = sx(t) - xd
            if (abs(err) < 1e-7) { solved = true; break }
            val d = dx(t)
            if (abs(d) < 1e-6) break
            t -= err / d
        }
        if (!solved || t < 0.0 || t > 1.0) {
            var lo = 0.0
            var hi = 1.0
            t = xd
            for (i in 0 until 40) {
                val v = sx(t)
                if (abs(v - xd) < 1e-7) break
                if (v < xd) lo = t else hi = t
                t = (lo + hi) * 0.5
            }
        }
        return (((ay * t + by) * t + cy) * t).toFloat()
    }
}

/** How a value travels between keyframes. */
enum class Interp {
    LINEAR,
    /** Zoom: interpolated in log space so a 1→2× zoom moves at a constant perceived rate. */
    LOG,
    /** Hue 0..1: takes the shortest way round the colour wheel. */
    CIRCULAR,
}

/** One animatable value inside a parameter set [T]. */
class Channel<T>(
    val id: String,
    val label: String,
    val interp: Interp = Interp.LINEAR,
    val get: (T) -> Float,
    val set: (T, Float) -> T,
)

fun KeyTrack.valueAt(tUs: Long, interp: Interp): Float {
    val k = keys
    if (k.isEmpty()) return 0f
    if (tUs <= k[0].tUs) return k[0].v
    if (tUs >= k[k.size - 1].tUs) return k[k.size - 1].v
    // Binary search for the segment [i, i + 1] containing tUs.
    var lo = 0
    var hi = k.size - 1
    while (hi - lo > 1) {
        val mid = (lo + hi) ushr 1
        if (k[mid].tUs <= tUs) lo = mid else hi = mid
    }
    val a = k[lo]
    val b = k[hi]
    val u = ((tUs - a.tUs).toDouble() / max(1L, b.tUs - a.tUs)).toFloat()
    val e = Ease.apply(a, u)
    return when (interp) {
        Interp.LINEAR -> a.v + (b.v - a.v) * e
        Interp.LOG -> {
            val la = ln(max(a.v, 1e-4f))
            val lb = ln(max(b.v, 1e-4f))
            exp(la + (lb - la) * e)
        }
        Interp.CIRCULAR -> {
            var d = b.v - a.v
            if (d > 0.5f) d -= 1f
            if (d < -0.5f) d += 1f
            val r = a.v + d * e
            r - kotlin.math.floor(r)
        }
    }
}

/** Index of the key within half a frame of [tUs], or -1. */
fun KeyTrack.keyIndexAt(tUs: Long, toleranceUs: Long): Int =
    keys.indexOfFirst { abs(it.tUs - tUs) <= toleranceUs }

/** Adds or replaces a key at [tUs] (keeping the existing key's easing when replacing). */
fun KeyTrack.withKey(tUs: Long, v: Float, toleranceUs: Long, ease: Int = Ease.SMOOTH): KeyTrack {
    val i = keyIndexAt(tUs, toleranceUs)
    val list = keys.toMutableList()
    if (i >= 0) list[i] = list[i].copy(v = v)
    else {
        // A new key inherits the easing of the segment it lands in, so the motion keeps its feel.
        val prev = keys.lastOrNull { it.tUs < tUs }
        list.add(prev?.let { it.copy(tUs = tUs, v = v) } ?: Keyframe(tUs, v, ease))
    }
    return copy(keys = list.sortedBy { it.tUs })
}

// ================================================================== grade channels

private fun hslChannels(): List<Channel<GradeParams>> = buildList<Channel<GradeParams>> {
    HSL_BANDS.forEachIndexed { i, (name, _) ->
        fun upd(l: List<Float>, v: Float) = l.toMutableList().also { it[i] = v }
        add(Channel<GradeParams>("hslHue.$i", "$name hue", get = { it.hslHue[i] }, set = { p, v -> p.copy(hslHue = upd(p.hslHue, v)) }))
        add(Channel<GradeParams>("hslSat.$i", "$name sat", get = { it.hslSat[i] }, set = { p, v -> p.copy(hslSat = upd(p.hslSat, v)) }))
        add(Channel<GradeParams>("hslLum.$i", "$name lum", get = { it.hslLum[i] }, set = { p, v -> p.copy(hslLum = upd(p.hslLum, v)) }))
    }
}

/** Every keyframable grade value. Looks / LUT choice / bars are choices, not animatable values. */
val GRADE_CHANNELS: Map<String, Channel<GradeParams>> = listOf<Channel<GradeParams>>(
    Channel("exposure", "Exposure", get = { it.exposure }, set = { p, v -> p.copy(exposure = v) }),
    Channel("contrast", "Contrast", get = { it.contrast }, set = { p, v -> p.copy(contrast = v) }),
    Channel("highlights", "Highlights", get = { it.highlights }, set = { p, v -> p.copy(highlights = v) }),
    Channel("shadows", "Shadows", get = { it.shadows }, set = { p, v -> p.copy(shadows = v) }),
    Channel("whites", "Whites", get = { it.whites }, set = { p, v -> p.copy(whites = v) }),
    Channel("blacks", "Blacks", get = { it.blacks }, set = { p, v -> p.copy(blacks = v) }),
    Channel("temperature", "Temp", get = { it.temperature }, set = { p, v -> p.copy(temperature = v) }),
    Channel("tint", "Tint", get = { it.tint }, set = { p, v -> p.copy(tint = v) }),
    Channel("saturation", "Saturation", get = { it.saturation }, set = { p, v -> p.copy(saturation = v) }),
    Channel("skinLine", "Skin to line", get = { it.skinLine }, set = { p, v -> p.copy(skinLine = v) }),
    Channel("skinHue", "Skin hue", get = { it.skinHue }, set = { p, v -> p.copy(skinHue = v) }),
    Channel("skinSat", "Skin saturation", get = { it.skinSat }, set = { p, v -> p.copy(skinSat = v) }),
    Channel("skinLum", "Skin brightness", get = { it.skinLum }, set = { p, v -> p.copy(skinLum = v) }),
    Channel("parX", "Parallax X", get = { it.parX }, set = { p, v -> p.copy(parX = v) }),
    Channel("parY", "Parallax Y", get = { it.parY }, set = { p, v -> p.copy(parY = v) }),
    Channel("dolly", "Dolly zoom", get = { it.dolly }, set = { p, v -> p.copy(dolly = v) }),
    Channel("depthFocus", "Focus depth", get = { it.depthFocus }, set = { p, v -> p.copy(depthFocus = v) }),
    Channel("depthFog", "Depth fog", get = { it.depthFog }, set = { p, v -> p.copy(depthFog = v) }),
    Channel("skyAmt", "Sky", get = { it.skyAmt }, set = { p, v -> p.copy(skyAmt = v) }),
    Channel("rackT", "Rack focus", get = { it.rackT }, set = { p, v -> p.copy(rackT = v) }),
    Channel("vertigo", "Vertigo", get = { it.vertigo }, set = { p, v -> p.copy(vertigo = v) }),
    Channel("night", "Day for night", get = { it.night }, set = { p, v -> p.copy(night = v) }),
    Channel("rays", "God rays", get = { it.rays }, set = { p, v -> p.copy(rays = v) }),
    Channel("shake", "Camera shake", get = { it.shake }, set = { p, v -> p.copy(shake = v) }),
    Channel("filmBurn", "Film burn", get = { it.filmBurn }, set = { p, v -> p.copy(filmBurn = v) }),
    Channel("barsAmt", "Bars slide", get = { it.barsAmt }, set = { p, v -> p.copy(barsAmt = v) }),
    Channel("vfxAmt", "VFX 1", get = { it.vfxAmt }, set = { p, v -> p.copy(vfxAmt = v) }),
    Channel("vfx2Amt", "VFX 2", get = { it.vfx2Amt }, set = { p, v -> p.copy(vfx2Amt = v) }),
    Channel("vibrance", "Vibrance", get = { it.vibrance }, set = { p, v -> p.copy(vibrance = v) }),
    Channel("shadowHue", "Shadow hue", Interp.CIRCULAR, { it.shadowHue }, { p, v -> p.copy(shadowHue = v) }),
    Channel("shadowAmt", "Shadow wheel", get = { it.shadowAmt }, set = { p, v -> p.copy(shadowAmt = v) }),
    Channel("midHue", "Midtone hue", Interp.CIRCULAR, { it.midHue }, { p, v -> p.copy(midHue = v) }),
    Channel("midAmt", "Midtone wheel", get = { it.midAmt }, set = { p, v -> p.copy(midAmt = v) }),
    Channel("highHue", "Highlight hue", Interp.CIRCULAR, { it.highHue }, { p, v -> p.copy(highHue = v) }),
    Channel("highAmt", "Highlight wheel", get = { it.highAmt }, set = { p, v -> p.copy(highAmt = v) }),
    Channel("lookAmount", "Look strength", get = { it.lookAmount }, set = { p, v -> p.copy(lookAmount = v) }),
    Channel("lutAmount", "LUT strength", get = { it.lutAmount }, set = { p, v -> p.copy(lutAmount = v) }),
    Channel("grain", "Film grain", get = { it.grain }, set = { p, v -> p.copy(grain = v) }),
    Channel("grainSize", "Grain size", get = { it.grainSize }, set = { p, v -> p.copy(grainSize = v) }),
    Channel("halation", "Halation", get = { it.halation }, set = { p, v -> p.copy(halation = v) }),
    Channel("bloom", "Bloom", get = { it.bloom }, set = { p, v -> p.copy(bloom = v) }),
    Channel("anamorphic", "Anamorphic", get = { it.anamorphic }, set = { p, v -> p.copy(anamorphic = v) }),
    // Flare position is keyframable, so the flare can follow the sun through a camera move.
    Channel("flareX", "Flare X", get = { it.flareX }, set = { p, v -> p.copy(flareX = v) }),
    Channel("flareY", "Flare Y", get = { it.flareY }, set = { p, v -> p.copy(flareY = v) }),
    Channel("lightStreaks", "Night streaks", get = { it.lightStreaks }, set = { p, v -> p.copy(lightStreaks = v) }),
    Channel("mist", "Pro-Mist", get = { it.mist }, set = { p, v -> p.copy(mist = v) }),
    Channel("fade", "Fade", get = { it.fade }, set = { p, v -> p.copy(fade = v) }),
    Channel("vignette", "Vignette", get = { it.vignette }, set = { p, v -> p.copy(vignette = v) }),
    // Letterbox aspect (animated by opening / ending shots: a huge value = closed to black).
    Channel("bars", "Bars", get = { it.bars }, set = { p, v -> p.copy(bars = v) }),
    Channel("sharpen", "Sharpen", get = { it.sharpen }, set = { p, v -> p.copy(sharpen = v) }),
    Channel("clarity", "Clarity", get = { it.clarity }, set = { p, v -> p.copy(clarity = v) }),
    Channel("chromatic", "Chromatic", get = { it.chromatic }, set = { p, v -> p.copy(chromatic = v) }),
).plus(hslChannels()).associateBy { it.id }

/** Channel lookup for a grade track id (part B adds per-mask channels here). */
fun gradeChannel(id: String): Channel<GradeParams>? = GRADE_CHANNELS[id] ?: maskChannel(id)

/** Keyframable fields of a mask: id suffix → (label, interpolation, get, set). */
private class MaskField(val label: String, val interp: Interp, val get: (Mask) -> Float, val set: (Mask, Float) -> Mask)

private val MASK_FIELDS: Map<String, MaskField> = mapOf(
    "cx" to MaskField("Position X", Interp.LINEAR, { it.cx }, { m, v -> m.copy(cx = v) }),
    "cy" to MaskField("Position Y", Interp.LINEAR, { it.cy }, { m, v -> m.copy(cy = v) }),
    "rx" to MaskField("Width", Interp.LOG, { it.rx }, { m, v -> m.copy(rx = v) }),
    "ry" to MaskField("Height", Interp.LOG, { it.ry }, { m, v -> m.copy(ry = v) }),
    "rotation" to MaskField("Rotation", Interp.LINEAR, { it.rotation }, { m, v -> m.copy(rotation = v) }),
    "feather" to MaskField("Feather", Interp.LINEAR, { it.feather }, { m, v -> m.copy(feather = v) }),
    "roundness" to MaskField("Roundness", Interp.LINEAR, { it.roundness }, { m, v -> m.copy(roundness = v) }),
    "opacity" to MaskField("Opacity", Interp.LINEAR, { it.opacity }, { m, v -> m.copy(opacity = v) }),
    "lumaLo" to MaskField("Luma min", Interp.LINEAR, { it.lumaLo }, { m, v -> m.copy(lumaLo = v) }),
    "lumaHi" to MaskField("Luma max", Interp.LINEAR, { it.lumaHi }, { m, v -> m.copy(lumaHi = v) }),
    "exposure" to MaskField("Exposure", Interp.LINEAR, { it.exposure }, { m, v -> m.copy(exposure = v) }),
    "contrast" to MaskField("Contrast", Interp.LINEAR, { it.contrast }, { m, v -> m.copy(contrast = v) }),
    "highlights" to MaskField("Highlights", Interp.LINEAR, { it.highlights }, { m, v -> m.copy(highlights = v) }),
    "shadows" to MaskField("Shadows", Interp.LINEAR, { it.shadows }, { m, v -> m.copy(shadows = v) }),
    "temperature" to MaskField("Temp", Interp.LINEAR, { it.temperature }, { m, v -> m.copy(temperature = v) }),
    "tint" to MaskField("Tint", Interp.LINEAR, { it.tint }, { m, v -> m.copy(tint = v) }),
    "saturation" to MaskField("Saturation", Interp.LINEAR, { it.saturation }, { m, v -> m.copy(saturation = v) }),
    "sharpness" to MaskField("Sharp / Blur", Interp.LINEAR, { it.sharpness }, { m, v -> m.copy(sharpness = v) }),
)

/** The fields keyed together by a mask's "shape" ◆ (Resolve-style window keyframe). */
val MASK_SHAPE_FIELDS = listOf("cx", "cy", "rx", "ry", "rotation", "feather")

fun maskTrackId(maskId: String, field: String) = "m.$maskId.$field"

fun isMaskTrack(id: String) = id.startsWith("m.")

/** "m.<maskId>.<field>" → (maskId, field), or null. */
fun parseMaskTrack(id: String): Pair<String, String>? {
    if (!isMaskTrack(id)) return null
    val dot = id.lastIndexOf('.')
    if (dot <= 2) return null
    return id.substring(2, dot) to id.substring(dot + 1)
}

fun maskFieldLabel(field: String): String = MASK_FIELDS[field]?.label ?: field

private val maskChannelCache = java.util.concurrent.ConcurrentHashMap<String, Channel<GradeParams>>()

/** Per-mask channels ("m.<maskId>.<field>"), cached because the GPU thread looks them up every frame. */
internal fun maskChannel(id: String): Channel<GradeParams>? {
    maskChannelCache[id]?.let { return it }
    val (maskId, field) = parseMaskTrack(id) ?: return null
    val f = MASK_FIELDS[field] ?: return null
    val ch = Channel<GradeParams>(
        id, f.label, f.interp,
        get = { p -> p.masks.firstOrNull { it.id == maskId }?.let(f.get) ?: 0f },
        set = { p, v -> if (p.masks.none { it.id == maskId }) p else p.copy(masks = p.masks.map { if (it.id == maskId) f.set(it, v) else it }) },
    )
    maskChannelCache[id] = ch
    return ch
}

// ================================================================== clip transform

/**
 * Where the clip sits in the movie frame. Position is in frame widths / heights from the centre
 * (y down), [scale] 1 = fit inside the frame, [rotation] in degrees clockwise, crop in fractions of
 * the clip's own picture.
 *
 * Picture geometry (the crop editor) happens first, in the clip's own picture: [quarter] turns
 * (90° clockwise each) and [mirrorH]/[mirrorV], then [straighten] (degrees clockwise) and the
 * keystone [perspH]/[perspV] (degrees of a virtual camera turn: + widens the right / the top), all
 * as ONE projective warp. The crop rectangle [cropX0]..[cropY1] is in fractions of the oriented
 * picture, measured in the warped image; with [autoFill] it shrinks (about its centre, keeping its
 * shape) on every frame so no empty corners ever show. The cropped picture is what gets fitted /
 * scaled / moved by the values above, so Ken Burns, stabilization and tracking all work on top.
 */
@Serializable
data class ClipTransform(
    val x: Float = 0f,
    val y: Float = 0f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val cropL: Float = 0f,
    val cropT: Float = 0f,
    val cropR: Float = 0f,
    val cropB: Float = 0f,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val straighten: Float = 0f,
    val perspH: Float = 0f,
    val perspV: Float = 0f,
    val cropX0: Float = 0f,
    val cropY0: Float = 0f,
    val cropX1: Float = 1f,
    val cropY1: Float = 1f,
    val quarter: Int = 0,
    val mirrorH: Boolean = false,
    val mirrorV: Boolean = false,
    /** Locked crop shape (picture width / height), 0 = free. Editor setting, not animated. */
    val cropAspect: Float = 0f,
    /** Anamorphic desqueeze: the picture is this many times wider than recorded (1.33 / 1.55 / 2 adapters). Not animated. */
    val squeeze: Float = 1f,
    val autoFill: Boolean = true,
    /** Overlays: opacity 0..1 (keyframable). */
    val opacity: Float = 1f,
) {
    val isIdentity: Boolean get() = this == ClipTransform()

    /** True when the crop editor changed anything. */
    val hasGeometry: Boolean get() = straighten != 0f || perspH != 0f || perspV != 0f || quarter % 4 != 0 ||
        mirrorH || mirrorV || cropX0 != 0f || cropY0 != 0f || cropX1 != 1f || cropY1 != 1f

    /** Only the crop editor's values (position / scale / rotation / old crop back to defaults). */
    fun geometryOnly() = ClipTransform(
        straighten = straighten, perspH = perspH, perspV = perspV,
        cropX0 = cropX0, cropY0 = cropY0, cropX1 = cropX1, cropY1 = cropY1,
        quarter = quarter, mirrorH = mirrorH, mirrorV = mirrorV, cropAspect = cropAspect, autoFill = autoFill, squeeze = squeeze,
    )

    /** Same picture with the crop editor reset (position / scale / Ken Burns kept). */
    fun withoutGeometry() = copy(
        straighten = 0f, perspH = 0f, perspV = 0f, cropX0 = 0f, cropY0 = 0f, cropX1 = 1f, cropY1 = 1f,
        quarter = 0, mirrorH = false, mirrorV = false, cropAspect = 0f, autoFill = true,
    )
}

val TRANSFORM_CHANNELS: Map<String, Channel<ClipTransform>> = listOf<Channel<ClipTransform>>(
    Channel("tx.x", "Position X", get = { it.x }, set = { t, v -> t.copy(x = v) }),
    Channel("tx.y", "Position Y", get = { it.y }, set = { t, v -> t.copy(y = v) }),
    Channel("tx.scale", "Scale", Interp.LOG, { it.scale }, { t, v -> t.copy(scale = v) }),
    Channel("tx.rot", "Rotation", get = { it.rotation }, set = { t, v -> t.copy(rotation = v) }),
    Channel("tx.cropL", "Crop left", get = { it.cropL }, set = { t, v -> t.copy(cropL = v) }),
    Channel("tx.cropT", "Crop top", get = { it.cropT }, set = { t, v -> t.copy(cropT = v) }),
    Channel("tx.cropR", "Crop right", get = { it.cropR }, set = { t, v -> t.copy(cropR = v) }),
    Channel("tx.cropB", "Crop bottom", get = { it.cropB }, set = { t, v -> t.copy(cropB = v) }),
    Channel("tx.str", "Straighten", get = { it.straighten }, set = { t, v -> t.copy(straighten = v) }),
    Channel("tx.ph", "Horizontal perspective", get = { it.perspH }, set = { t, v -> t.copy(perspH = v) }),
    Channel("tx.pv", "Vertical perspective", get = { it.perspV }, set = { t, v -> t.copy(perspV = v) }),
    Channel("tx.cx0", "Crop box left", get = { it.cropX0 }, set = { t, v -> t.copy(cropX0 = v) }),
    Channel("tx.cy0", "Crop box top", get = { it.cropY0 }, set = { t, v -> t.copy(cropY0 = v) }),
    Channel("tx.cx1", "Crop box right", get = { it.cropX1 }, set = { t, v -> t.copy(cropX1 = v) }),
    Channel("tx.cy1", "Crop box bottom", get = { it.cropY1 }, set = { t, v -> t.copy(cropY1 = v) }),
    Channel("tx.op", "Opacity", get = { it.opacity }, set = { t, v -> t.copy(opacity = v) }),
).associateBy { it.id }

/** Crop-box tracks, keyed together (Resolve-style) so the box moves as one. */
val CROP_BOX_TRACKS = listOf("tx.cx0", "tx.cy0", "tx.cx1", "tx.cy1")

fun isTransformTrack(id: String) = id.startsWith("tx.")

/** Applies every track found by [lookup] to [base] at source time [tUs]. */
fun <T> animate(base: T, tracks: List<KeyTrack>, tUs: Long, lookup: (String) -> Channel<T>?): T {
    var out = base
    for (tr in tracks) {
        if (tr.keys.isEmpty()) continue
        val ch = lookup(tr.id) ?: continue
        out = ch.set(out, tr.valueAt(tUs, ch.interp))
    }
    return out
}

// ================================================================== timing

/**
 * Maps a clip's timeline time to its source time. With a speed ramp the mapping is piecewise:
 * segment k starts at timeline offset [segLocalUs]k / source offset [segSrcUs]k and plays at
 * [segSpeed]k — the exact inverse of the SpeedProvider Media3 plays, so per-frame data
 * (stabilization) lines up with the very frame on screen.
 */
class ClipTiming(
    val clipStartUs: Long,
    val clipLengthUs: Long,
    val sourceStartUs: Long,
    val speed: Float,
    private val segLocalUs: LongArray? = null,
    private val segSrcUs: LongArray? = null,
    private val segSpeed: FloatArray? = null,
) {
    /** Source time for a composition / timeline time [compUs]. */
    fun sourceUs(compUs: Long): Long {
        val local = (compUs - clipStartUs).safeIn(0L, clipLengthUs)
        val sl = segLocalUs
        val ss = segSrcUs
        val sp = segSpeed
        if (sl == null || ss == null || sp == null || sl.isEmpty()) return sourceStartUs + (local * speed.toDouble()).toLong()
        var k = 0
        for (i in sl.indices) if (sl[i] <= local) k = i else break
        return sourceStartUs + ss[k] + ((local - sl[k]) * sp[k].toDouble()).toLong()
    }

    companion object {
        /** Builds the piecewise timing from ramp segments (source offsets + speeds). */
        fun withRamp(clipStartUs: Long, clipLengthUs: Long, sourceStartUs: Long, speed: Float, src: LongArray, speeds: FloatArray): ClipTiming {
            val local = LongArray(src.size)
            for (i in 1 until src.size) local[i] = local[i - 1] + ((src[i] - src[i - 1]) / speeds[i - 1].toDouble()).toLong()
            return ClipTiming(clipStartUs, clipLengthUs, sourceStartUs, speed, local, src, speeds)
        }
    }
}

/** Per-clip animation data read by the GPU effects on every frame. */
class ClipAnim(
    val timing: ClipTiming,
    val gradeTracks: List<KeyTrack>,
    val transform: ClipTransform,
    val transformTracks: List<KeyTrack>,
    /** Stabilization correction, or null. */
    val stab: StabTrack? = null,
    /** Display-oriented source size and movie-frame size (any scale), for tracked masks. */
    val srcW: Float = 1920f,
    val srcH: Float = 1080f,
    val canvasW: Float = 1920f,
    val canvasH: Float = 1080f,
    /** Masks that follow a tracked subject. */
    val maskTracks: List<Pair<MaskTrackLink, BoxTrack>> = emptyList(),
    /** Superpowers (loaded tracks), or null. */
    val powers: PowerRuntime? = null,
    /** Memories around the person, or null. */
    val memories: MemoriesRuntime? = null,
)
