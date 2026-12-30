package com.cineforge.app.engine

import kotlinx.serialization.Serializable

/** Every grading control. Defaults = untouched footage. */
@Serializable
data class GradeParams(
    // Light
    val exposure: Float = 0f,     // -3..3 EV (applied in linear light)
    val contrast: Float = 0f,     // -1..1
    val highlights: Float = 0f,   // -1..1
    val shadows: Float = 0f,      // -1..1
    val whites: Float = 0f,       // -1..1
    val blacks: Float = 0f,       // -1..1
    // Color
    val temperature: Float = 0f,  // -1..1 (applied in linear light)
    val tint: Float = 0f,         // -1..1
    val saturation: Float = 0f,   // -1..1
    val vibrance: Float = 0f,     // -1..1
    // Color wheels (hue 0..1, amount 0..1)
    val shadowHue: Float = 0.55f, val shadowAmt: Float = 0f,
    val midHue: Float = 0.08f, val midAmt: Float = 0f,
    val highHue: Float = 0.10f, val highAmt: Float = 0f,
    // Looks
    val look: Int = 0,
    val lookAmount: Float = 1f,
    val lutAmount: Float = 1f,
    /** Built-in / imported creative LUT id (LutLibrary); null = the project LUT, if any. */
    val lutId: String? = null,
    /** Camera Log → Rec.709 conversion applied to the clip's raw picture first (LutLibrary "log.*"). */
    val inputLut: String? = null,
    // Film
    val grain: Float = 0f,        // 0..1
    val grainSize: Float = 1.6f,  // 0.6..4 px
    val halation: Float = 0f,     // 0..1
    val bloom: Float = 0f,        // 0..1
    /** Anamorphic lens streaks from bright lights, 0..1. */
    val anamorphic: Float = 0f,
    /** Streak colour: 0 = blue, 0.5 = white, 1 = amber. */
    val anaTint: Float = 0f,
    /** Where the anamorphic flare's light sits, 0..1 from the frame's left / top. */
    val flareX: Float = 0.25f,
    val flareY: Float = 0.35f,
    /** Automatic streaks from every point light (night scenes), 0..1. */
    val lightStreaks: Float = 0f,
    /** Film projection: gate weave (the frame drifts a hair, 0..1) and exposure flicker (0..1). */
    val weave: Float = 0f,
    val flicker: Float = 0f,
    val mist: Float = 0f,         // 0..1  (Black Pro-Mist style diffusion)
    val fade: Float = 0f,         // 0..1  (matte blacks)
    val vignette: Float = 0f,     // 0..1
    // Lens
    val sharpen: Float = 0f,      // 0..1
    val clarity: Float = 0f,      // -1..1 local contrast
    val chromatic: Float = 0f,    // 0..1
    val bars: Float = 0f,         // 0 = off, otherwise target aspect (2.39, 2.0, 1.85 ...)
    // HSL mixer: 8 color ranges (Red, Orange, Yellow, Green, Aqua, Blue, Purple, Magenta), -1..1
    /** Primaries (Resolve style): lift / gamma / gain / offset as R, G, B, master. */
    val lift: List<Float> = List(4) { 0f },
    val gamma: List<Float> = List(4) { 0f },
    val gain: List<Float> = List(4) { 0f },
    val offset: List<Float> = List(4) { 0f },
    /** Printer lights in printer points (R, G, B; 12 points = 1 stop). */
    val printer: List<Float> = List(3) { 0f },
    /** Luma vs saturation: saturation change at luma 0, ¼, ½, ¾, 1 (-1..1). */
    val lumSat: List<Float> = List(5) { 0f },
    /** Atmosphere (0..1): rain, snow, floating dust, rising embers, drifting fog, film light leaks. */
    val rain: Float = 0f,
    val snow: Float = 0f,
    val dust: Float = 0f,
    val embers: Float = 0f,
    val fog: Float = 0f,
    val leak: Float = 0f,
    /** Sky replacement: 0 off, 1 golden hour, 2 clear blue, 3 storm, 4 night, 5 pink dusk, 6 your photo. */
    val skyType: Int = 0,
    val skyAmt: Float = 1f,
    val skyImage: String? = null,
    /** How much the new sky's light tints the scene below it (0..1). */
    val skyRelight: Float = 0.35f,
    /** Depth (AI): fog by distance, lens blur by distance from the focus depth, 2.5D parallax, dolly zoom. */
    val depthFog: Float = 0f,
    val depthBlur: Float = 0f,
    val depthFocus: Float = 0.85f,
    val parX: Float = 0f,
    val parY: Float = 0f,
    val dolly: Float = 0f,
    /** Rack focus (AI depth): focus pulls from point A to point B (frame 0..1, -1 = not set) as rackT goes 0 → 1. */
    val rackAx: Float = -1f, val rackAy: Float = 0.5f,
    val rackBx: Float = -1f, val rackBy: Float = 0.5f,
    val rackT: Float = 0f,
    /** Vertigo dolly zoom (AI depth): -1..1; the subject at (vertX, vertY) keeps its size while the background moves. */
    val vertigo: Float = 0f, val vertX: Float = 0.5f, val vertY: Float = 0.5f,
    /** The strongest vertigo value of the move (so the crop stays the same through it). */
    val vertMax: Float = 0f,
    /** Day for night: amount 0..1, moonlight colour 0 (neutral) .. 1 (deep blue). */
    val night: Float = 0f, val nightMoon: Float = 0.6f,
    /** God rays: amount, light position (-1 = follows the brightest light), ray length, colour 0 cool .. 1 warm. */
    val rays: Float = 0f, val rayX: Float = -1f, val rayY: Float = 0.25f, val rayLen: Float = 0.55f, val rayWarm: Float = 0.6f,
    /** Split diopter: two focus planes (A on one side of the seam, B on the other; uses the rack points). */
    val diopter: Boolean = false, val diopterAngle: Float = 0f,
    /** Storm: darker stormy grade (0..1), lightning rate (0..1, 0 = none), seed for the strike pattern. */
    val storm: Float = 0f, val lightning: Float = 0f, val stormSeed: Int = 7,
    /** Blade Runner haze: light scattering in the air (0..1), neon glow (0..1), colour 0 teal-amber .. 1 magenta-cyan. */
    val haze: Float = 0f, val neon: Float = 0f, val hazeTint: Float = 0f,
    /** Rain drops on the lens glass, 0..1. */
    val lensRain: Float = 0f,
    /** Camera shake: amount (keyframable), type 0 handheld, 1 walking, 2 impact, 3 earthquake, 4 vehicle. */
    val shake: Float = 0f, val shakeType: Int = 0,
    /** Film: gate 0 none, 1 35mm, 2 16mm, 3 Super 8; dust/scratches/hairs 0..1; film burn 0..1 (keyframable). */
    val filmGate: Int = 0, val filmDamage: Float = 0f, val filmBurn: Float = 0f,
    /** How far the cinema bars have slid in, 0..1 (keyframable: bars sliding in for a big moment). */
    val barsAmt: Float = 1f,
    /** POV look: 0 none, 1 night vision, 2 thermal, 3 CCTV, 4 VHS found footage, 5 flashback / dream; strength. */
    val pov: Int = 0, val povAmt: Float = 1f,
    /** Tilt-shift miniature: amount, focus line (0 top .. 1 bottom), sharp band half-width. */
    val tilt: Float = 0f, val tiltY: Float = 0.55f, val tiltWidth: Float = 0.12f,
    /** VFX elements (2 slots): type 0 none, 1 fire, 2 sparks, 3 smoke, 4 muzzle flash; position (0..1), size (frame heights), amount (keyframable). */
    val vfxType: Int = 0, val vfxX: Float = 0.5f, val vfxY: Float = 0.75f, val vfxSize: Float = 0.3f, val vfxAmt: Float = 1f,
    val vfx2Type: Int = 0, val vfx2X: Float = 0.3f, val vfx2Y: Float = 0.75f, val vfx2Size: Float = 0.3f, val vfx2Amt: Float = 1f,
    /** Placed flare style: 0 anamorphic, 1 80s star, 2 sun ring, 3 ghost chain, 4 blue streak, 5 vintage warm; follow the brightest light. */
    val flareType: Int = 0, val flareFollow: Boolean = false,
    /** Hollywood lens: 0 none, 1 Panavision anamorphic, 2 Cooke S4, 3 vintage (K35 / Super Baltar), 4 Zeiss Master Prime, 5 Helios swirl. */
    val lensType: Int = 0, val lensAmt: Float = 1f,
    /** Display transform: 0 standard, 1 ACES filmic, 2 film highlight roll-off. */
    val toneMap: Int = 0,
    /** Look from a movie still: OKLab gain (3) + offset (3) applied after the look / LUT, and its strength. */
    val lookMatch: List<Float>? = null,
    val lookMatchAmt: Float = 1f,
    /** AI relight (needs depth): key light strength, direction (degrees, 0 = from the right, 90 = from above), height, colour (-1 cool .. 1 warm), rim light. */
    val relight: Float = 0f,
    val relightAz: Float = 150f,
    val relightEl: Float = 0.5f,
    val relightWarm: Float = 0.3f,
    val rimLight: Float = 0f,
    /** Skin: smoothing (blemishes, texture) and evening the tone (blotches, redness), 0..1. */
    val skinSmooth: Float = 0f,
    val skinEven: Float = 0f,
    /** Skin-tone correction: pull toward the skin line 0..1, hue (−1 redder .. 1 yellower), saturation, brightness (−1..1). */
    val skinLine: Float = 0f,
    val skinHue: Float = 0f,
    val skinSat: Float = 0f,
    val skinLum: Float = 0f,
    /** The tapped skin colour (Cb, Cr of the footage); empty = skin in general. [skinRange] = how much around it counts. */
    val skinKey: List<Float> = emptyList(),
    val skinRange: Float = 0.5f,
    /** Only on people (AI, follows them), so sand, wood and brick stay as they are. */
    val skinPeople: Boolean = false,
    /** HDR zones, dark to bright (Black, Shadow, Mid, Light, Specular): exposure in stops, saturation, warmth. */
    val zoneExp: List<Float> = List(5) { 0f },
    val zoneSat: List<Float> = List(5) { 0f },
    val zoneWarm: List<Float> = List(5) { 0f },
    val hslHue: List<Float> = List(8) { 0f },
    val hslSat: List<Float> = List(8) { 0f },
    val hslLum: List<Float> = List(8) { 0f },
    // Curves (Master / R / G / B)
    val curves: CurveSet = CurveSet(),
    // Local adjustments, up to MAX_MASKS
    val masks: List<Mask> = emptyList(),
)

/** The five HDR zones: where they sit (stops from mid grey), and their exposures made safe. */
object Zones {
    val NAMES = listOf("Black", "Shadow", "Mid", "Light", "Specular")
    val AT = floatArrayOf(-5.5f, -2.8f, -0.3f, 1.4f, 2.6f)

    /** Exposures whose curve never turns over (a brighter tone always stays brighter): too steep steps are shared out. */
    fun safe(e: List<Float>): FloatArray {
        val v = FloatArray(5) { e.getOrElse(it) { 0f } }
        repeat(40) {
            var ok = true
            for (i in 0 until 4) {
                val most = (AT[i + 1] - AT[i]) * 0.6f
                val over = v[i] - v[i + 1] - most
                if (over > 0.001f) { v[i] -= over / 2; v[i + 1] += over / 2; ok = false }
            }
            if (ok) return v
        }
        return v
    }
}

val HSL_BANDS = listOf(
    "Red" to 0xFFE5484D, "Orange" to 0xFFF76B15, "Yellow" to 0xFFFFD60A, "Green" to 0xFF30A46C,
    "Aqua" to 0xFF12A594, "Blue" to 0xFF0090FF, "Purple" to 0xFF8E4EC6, "Magenta" to 0xFFD6409F,
)

/**
 * A cinematic look. [sat]/[r]/[g]/[b] are only used to tint the small preview thumbnails;
 * the real look is computed in the GPU shader (applyLook ids must match).
 */
data class Look(
    val id: Int, val name: String, val c1: Long, val c2: Long,
    val sat: Float, val r: Float, val g: Float, val b: Float,
)

val LOOKS = listOf(
    Look(0, "None", 0xFF3A3A3F, 0xFF8A8A90, 1f, 1f, 1f, 1f),
    Look(1, "Teal Orange", 0xFF0E5A66, 0xFFF0954A, 1.15f, 1.08f, 1f, 0.92f),
    Look(2, "Blockbuster", 0xFF073B4C, 0xFFFF8C32, 1.25f, 1.12f, 1f, 0.88f),
    Look(3, "Warm Film", 0xFF5A3A22, 0xFFF2C38B, 0.9f, 1.08f, 1.02f, 0.9f),
    Look(4, "Cool Film", 0xFF22384F, 0xFFB9D3E4, 0.9f, 0.92f, 1f, 1.08f),
    Look(5, "Bleach", 0xFF2B2E2F, 0xFFBFC4C2, 0.5f, 1f, 1f, 1f),
    Look(6, "Noir", 0xFF050505, 0xFFE8E8E8, 0f, 1f, 1f, 1f),
    Look(7, "Neo Noir", 0xFF0B3D49, 0xFFD45A9E, 0.85f, 0.95f, 0.98f, 1.1f),
    Look(8, "Forest", 0xFF13261C, 0xFF8DA37A, 0.75f, 0.92f, 1.02f, 0.92f),
    Look(9, "Vintage 70s", 0xFF5C4325, 0xFFE8CF8F, 0.8f, 1.08f, 1f, 0.82f),
    Look(10, "Night Blue", 0xFF071226, 0xFF6E8FC4, 0.8f, 0.82f, 0.92f, 1.12f),
    Look(11, "Desert Gold", 0xFF6B4011, 0xFFF5C25C, 1.05f, 1.15f, 1f, 0.78f),
    Look(12, "Pastel", 0xFF9C8FB5, 0xFFF4D9E2, 0.75f, 1.02f, 0.98f, 1.04f),
    Look(13, "Matte", 0xFF3C3C40, 0xFFCFCBC4, 0.85f, 0.95f, 0.95f, 0.95f),
    Look(14, "Cyber Neon", 0xFF2A0E5C, 0xFF00E5FF, 1.4f, 1.05f, 0.9f, 1.15f),
    Look(15, "Silver", 0xFF2C2E33, 0xFFD9DCE2, 0f, 1f, 1f, 1.02f),
    Look(16, "Arctic", 0xFF33475C, 0xFFE3F0F7, 0.7f, 0.94f, 1f, 1.08f),
    Look(17, "Golden Hour", 0xFF6E3412, 0xFFFFC46B, 1.15f, 1.12f, 1.02f, 0.85f),
    Look(18, "Thriller", 0xFF1C2410, 0xFFC9C46A, 0.7f, 1f, 1.04f, 0.85f),
)

/**
 * Shared between the UI thread and the GPU thread. The shader reads the latest values on every
 * frame, so slider changes appear live without rebuilding the video pipeline.
 */
class ParamsHolder {
    /** The project ("all clips") grade. */
    @Volatile var params: GradeParams = GradeParams()
    /** Clips that have their own grade, by clip id. Others follow [params]. */
    @Volatile var clipParams: Map<String, GradeParams> = emptyMap()
    @Volatile var bypass: Boolean = false
    /** Preview only: id of a mask to show as a red overlay while it is being edited. */
    @Volatile var overlayMaskId: String? = null
    /** Overlays (sorted bottom → top) with their tracked subject, if any. */
    @Volatile var overlays: List<OverlayRuntime> = emptyList()
    /** Preview only: overlay shown as its key matte (white = kept). */
    @Volatile var matteOverlayId: String? = null
    /** True for the live preview holder; the export snapshot is false (blocking work allowed). */
    @Volatile var realtime: Boolean = true
    /** Preview only: viewer zoom (z, panX, panY in frame fractions). Never copied to the export. */
    @Volatile var viewZoom: FloatArray = floatArrayOf(1f, 0f, 0f)
    /** Preview only: size of the effects' picture while playing (1 = full, always when paused). */
    @Volatile var playScale: Float = 1f
    /** Preview only: clip shown uncropped (whole warped picture) while the crop editor is open. */
    @Volatile var cropEditClipId: String? = null
    @Volatile var lut: CubeLut? = null
    /** Colour transfer tag per clip id (3 SDR, 6 PQ, 7 HLG), for decoding Log code values. */
    @Volatile var clipTransfer: Map<String, Int> = emptyMap()
    /** Colour match per clip: OKLab mul (3), add (3), strength. */
    @Volatile var clipMatch: Map<String, FloatArray> = emptyMap()
    @Volatile var lutVersion: Int = 0
    /** Preview only: before / after split (0 = off, else the split's x 0..1). */
    @Volatile var splitX: Float = 0f
    /** Preview only: what the left side shows: 0 = ungraded footage, 1 = the reference still. */
    @Volatile var splitSrc: Int = 0
    /** Preview only: the reference still (top-down ARGB) and its version. */
    @Volatile var refStill: android.graphics.Bitmap? = null
    @Volatile var refVersion: Int = 0
    /** Preview only: false colour exposure view. */
    @Volatile var falseColor: Boolean = false
    /** Preview only: one full-size graded frame wanted (Grab still). */
    @Volatile var stillSink: ((android.graphics.Bitmap) -> Unit)? = null
    /** Linear value of SDR reference white inside Media3's HDR working space. */
    @Volatile var hdrWhite: Float = 0.265f

    /** App context (AI masks in videos run ML Kit). */
    @Volatile var appContext: android.content.Context? = null
    /** Superpowers in cinema quality (export only): full-size AI masks and edges. */
    @Volatile var cinemaFx: Boolean = false
    /** Preview only: tint what the superpowers' AI selected (touch-up mode). */
    @Volatile var showPowerMask: Boolean = false
    /** Preview only: a live AI mask finished in the background; redraw the paused frame. */
    @Volatile var onLiveMask: (() -> Unit)? = null

    /** Keyframes, transform and timing of every clip, by clip id. */
    @Volatile var anim: Map<String, ClipAnim> = emptyMap()
    /** Boxes of tapped objects (Mask.track file → box in every frame). */
    @Volatile var objTracks: Map<String, BoxTrack> = emptyMap()

    fun paramsFor(clipId: String?): GradeParams = clipId?.let { clipParams[it] } ?: params

    /** The clip's grade at composition time [compUs], keyframes and tracked masks applied. */
    fun paramsAt(clipId: String?, compUs: Long): GradeParams {
        val base = paramsFor(clipId)
        return if (clipId == null) base else evaluate(clipId, base, compUs)
    }

    /** [base] with the clip's keyframes (and, when [tracking], tracked masks) applied at [compUs]. */
    fun evaluate(clipId: String, base: GradeParams, compUs: Long, tracking: Boolean = true): GradeParams {
        val a = anim[clipId] ?: return base
        var p = if (a.gradeTracks.isEmpty()) base else animate(base, a.gradeTracks, a.timing.sourceUs(compUs), ::gradeChannel)
        if (tracking && a.maskTracks.isNotEmpty() && p.masks.isNotEmpty()) {
            for ((link, box) in a.maskTracks) {
                val b = boxInFrame(clipId, box, compUs) ?: continue
                val f = if (link.followSize && link.refH > 1e-4f) (b[2] / link.refH).coerceIn(0.05f, 20f) else 1f
                p = p.copy(masks = p.masks.map { m ->
                    if (m.id != link.maskId) m
                    else m.copy(
                        cx = b[0] + link.offX * f, cy = b[1] + link.offY * f,
                        rx = if (link.followSize) m.rx * f else m.rx,
                        ry = if (link.followSize) m.ry * f else m.ry,
                    )
                })
            }
        }
        return p
    }

    /** Source → movie-frame mapping of a clip at [compUs] (transform + stabilization), in the clip's reference sizes. */
    fun mappingAt(clipId: String, compUs: Long): TransformMapping? {
        val a = anim[clipId] ?: return null
        val tr = transformAt(clipId, compUs)
        val sqW = a.srcW * tr.squeeze.coerceIn(1f, 2.5f)
        var m = TransformMapping.of(tr, sqW, a.srcH, a.canvasW, a.canvasH)
        stabAt(clipId, compUs)?.let { (st, k) -> m = TransformMapping.withStab(m, st, k, sqW, a.srcH) }
        return m
    }

    /**
     * Where the tracked box is in the movie frame at [compUs]: (centre x, centre y as fractions of
     * the frame, height in frame heights), following the clip's Ken Burns move and stabilization.
     */
    fun boxInFrame(clipId: String, box: BoxTrack, compUs: Long): FloatArray? {
        val a = anim[clipId] ?: return null
        val i = box.indexAt(a.timing.sourceUs(compUs))
        if (i < 0) return null
        val m = mappingAt(clipId, compUs) ?: return null
        val sq = transformAt(clipId, compUs).squeeze.coerceIn(1f, 2.5f)
        val o = m.toOutput((box.cx[i] * a.srcW * sq).toDouble(), (box.cy[i] * a.srcH).toDouble())
        val px = o[0].toFloat()
        val py = o[1].toFloat()
        if (!px.isFinite() || !py.isFinite()) return null
        val k = m.scaleAt(o[0], o[1]).toFloat()
        if (k < 1e-6f) return null
        val hPx = box.h[i] * a.srcH / k
        return floatArrayOf(px / a.canvasW, py / a.canvasH, hPx / a.canvasH)
    }

    /** The tracked box as x0, y0, x1, y1 (frame fractions) at [compUs], or null. */
    fun rectInFrame(clipId: String, box: BoxTrack, compUs: Long): FloatArray? {
        val a = anim[clipId] ?: return null
        val i = box.indexAt(a.timing.sourceUs(compUs))
        if (i < 0) return null
        val m = mappingAt(clipId, compUs) ?: return null
        val sw = a.srcW * transformAt(clipId, compUs).squeeze.coerceIn(1f, 2.5f)
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) {
            val o = m.toOutput(((box.cx[i] + sx * box.w[i] / 2f) * sw).toDouble(), ((box.cy[i] + sy * box.h[i] / 2f) * a.srcH).toDouble())
            val x = o[0].toFloat() / a.canvasW; val y = o[1].toFloat() / a.canvasH
            if (!x.isFinite() || !y.isFinite()) return null
            x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y)
        }
        return floatArrayOf(x0, y0, x1, y1)
    }

    /** Current size factor of a tracked mask (1 when it doesn't follow size). */
    fun trackScale(clipId: String, maskId: String, compUs: Long): Float {
        val a = anim[clipId] ?: return 1f
        val (link, box) = a.maskTracks.firstOrNull { it.first.maskId == maskId } ?: return 1f
        if (!link.followSize || link.refH <= 1e-4f) return 1f
        val b = boxInFrame(clipId, box, compUs) ?: return 1f
        return (b[2] / link.refH).coerceIn(0.05f, 20f)
    }

    /** Stabilization correction for the frame at composition time [compUs] (index into the track), or null. */
    fun stabAt(clipId: String, compUs: Long): Pair<StabTrack, Int>? {
        val a = anim[clipId] ?: return null
        val s = a.stab ?: return null
        val i = s.indexAt(a.timing.sourceUs(compUs))
        return if (i < 0) null else s to i
    }

    /**
     * The clip's transform at composition time [compUs], keyframes applied. Overlays also follow
     * their tracked subject and play their in / out animation ([raw] = keyframes only, for editing).
     */
    fun transformAt(clipId: String, compUs: Long, raw: Boolean = false): ClipTransform {
        val a = anim[clipId] ?: return ClipTransform()
        val t = if (a.transformTracks.isEmpty()) a.transform
        else animate(a.transform, a.transformTracks, a.timing.sourceUs(compUs)) { TRANSFORM_CHANNELS[it] }
        if (raw) return t
        val ov = overlays.firstOrNull { it.o.id == clipId } ?: return t
        return OverlayMotion.apply(this, ov, t, compUs, a)
    }

    /** Overlay opacity at [compUs] (fade animations included). */
    fun overlayAlphaAt(ov: OverlayRuntime, compUs: Long): Float {
        val a = anim[ov.o.id] ?: return 0f
        return transformAt(ov.o.id, compUs, raw = true).opacity.coerceIn(0f, 1f) * OverlayMotion.fade(ov.o, compUs, a)
    }

    fun snapshot(): ParamsHolder = ParamsHolder().also {
        it.params = params
        it.clipParams = clipParams
        it.anim = anim
        it.objTracks = objTracks
        it.lut = lut
        it.clipTransfer = clipTransfer
        it.clipMatch = clipMatch
        it.realtime = false
        it.lutVersion = lutVersion
        it.hdrWhite = hdrWhite
        it.overlays = overlays
        it.appContext = appContext
        it.cinemaFx = cinemaFx
    }
}
