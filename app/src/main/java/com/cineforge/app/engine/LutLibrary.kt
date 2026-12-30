package com.cineforge.app.engine

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Built-in 3D LUTs, generated on the device from colour-science formulas (no asset files).
 *
 * Film looks work on display-referred Rec.709 (the grade's display value, gamma 2.2), the way a
 * print / look LUT sits at the end of a grade. Camera Log conversions are technical input LUTs: Log
 * code value → scene-linear (published curve) → camera gamut → Rec.709 (matrix built from the
 * published primaries) → filmic tone map → display. Ids are stable (saved in projects).
 */
object LutLibrary {

    enum class Kind { FILM, LOG }

    class Def(val id: String, val name: String, val group: String, val kind: Kind, val note: String, val size: Int, val fn: (DoubleArray) -> DoubleArray)

    private val cache = java.util.concurrent.ConcurrentHashMap<String, CubeLut>()

    /** Set once at start-up: real film LUTs are bundled as HaldCLUT PNGs in assets/luts. */
    @Volatile var assets: android.content.res.AssetManager? = null

    /**
     * Real film emulation LUTs (64³), bundled from the free HaldCLUT collection
     * (github.com/cyangraphics/clut, CC BY-SA 4.0): film stocks by Pat David, cinema print films by
     * Juan Melara (baked with a display → Cineon log conversion at 0.8 exposure so they work on
     * normal video). Trademarked names only say which stock each approximates.
     */
    private fun real(id: String, name: String, group: String, note: String) = Def(id, name, group, Kind.FILM, note, 64) { it }
    val REAL: List<Def> = listOf(
        real("film.k2383", "Kodak 2383", "Cinema print", "The Hollywood print stock: dense rich colour, soft film highlights, deep blacks."),
        real("film.k2393", "Kodak 2393", "Cinema print", "Premier print: a touch more contrast and saturation than 2383."),
        real("film.f3513", "Fuji 3513", "Cinema print", "Fuji Eterna-era print: cooler, cleaner, gentle greens."),
        real("film.f3510", "Fuji 3510", "Cinema print", "Classic Fuji print: neutral and refined."),
        real("film.portra400", "Portra 400", "Film stock", "Warm natural skin, soft pastel colour — the portrait favourite."),
        real("film.portra160vc", "Portra 160 VC", "Film stock", "Vivid Portra: richer colour, same flattering skin."),
        real("film.portra160nc", "Portra 160 NC", "Film stock", "Natural Portra: soft, low-contrast, true skin."),
        real("film.portra800", "Portra 800", "Film stock", "Golden, warm and slightly grainy-looking."),
        real("film.fuji400h", "Fuji 400H", "Film stock", "Airy pastel greens and cool soft light."),
        real("film.fuji160c", "Fuji 160C", "Film stock", "Clean, slightly cool Fuji colour."),
        real("film.reala", "Fuji Reala", "Film stock", "Natural, accurate colour with film softness."),
        real("film.superia200", "Fuji Superia", "Film stock", "Everyday Fuji: punchy greens, cool shadows."),
        real("film.velvia50", "Velvia 50", "Slide film", "Landscape legend: saturated, deep blues and greens."),
        real("film.provia100f", "Provia 100F", "Slide film", "Clean accurate slide colour, crisp."),
        real("film.astia100f", "Astia 100F", "Slide film", "Soft slide film made for skin."),
        real("film.kodachrome64", "Kodachrome 64", "Slide film", "The classic: warm reds, deep blues, vintage richness."),
        real("film.ektachrome", "Ektachrome VS", "Slide film", "Vivid, cool, punchy slide colour."),
        real("film.sunnyrich", "Sunny Rich", "Creative", "Warm, rich sunshine colour."),
        real("film.trix", "Tri-X 400", "Black & white", "The documentary black & white: gritty, deep contrast."),
        real("film.hp5", "Ilford HP5", "Black & white", "Classic soft black & white with smooth tones."),
    )

    /** The owner's Shutterstock free LUT pack (33³ .cube, bundled as-is in assets/luts/ss.*.cube). */
    val SHUTTERSTOCK: List<Def> = listOf(
        Def("ss.bluearchitecture", "Blue Architecture", "Shutterstock", Kind.FILM, "Cool blue skies and shadows, warm sunlit surfaces.", 33) { it },
        Def("ss.bluehour", "Blue Hour", "Shutterstock", Kind.FILM, "Twilight blues with warm practical lights.", 33) { it },
        Def("ss.coldchrome", "Cold Chrome", "Shutterstock", Kind.FILM, "Crisp, cool and metallic, strong contrast.", 33) { it },
        Def("ss.crispautumn", "Crisp Autumn", "Shutterstock", Kind.FILM, "Bright, airy autumn: golden leaves, clean highlights.", 33) { it },
        Def("ss.darkandsomber", "Dark And Somber", "Shutterstock", Kind.FILM, "Muted, desaturated and moody.", 33) { it },
        Def("ss.hardboost", "Hard Boost", "Shutterstock", Kind.FILM, "Punchy landscape colour and contrast.", 33) { it },
        Def("ss.longbeachmorning", "Long Beach Morning", "Shutterstock", Kind.FILM, "Golden-orange morning sun, teal water.", 33) { it },
        Def("ss.lushgreen", "Lush Green", "Shutterstock", Kind.FILM, "Deep rich greens for nature.", 33) { it },
        Def("ss.magichour", "Magic Hour", "Shutterstock", Kind.FILM, "Warm pink-gold sunset light.", 33) { it },
        Def("ss.naturalboost", "Natural Boost", "Shutterstock", Kind.FILM, "Natural colour with extra life.", 33) { it },
        Def("ss.orangeandblue", "Orange And Blue", "Shutterstock", Kind.FILM, "Bold teal & orange.", 33) { it },
        Def("ss.softblackandwhite", "Soft Black And White", "Shutterstock", Kind.FILM, "Gentle, smooth monochrome.", 33) { it },
        Def("ss.waves", "Waves", "Shutterstock", Kind.FILM, "Vivid warm beach colour.", 33) { it },
    )

    /** Loads a bundled 512×512 (64³) HaldCLUT; pixel order = red fastest, then green, then blue — the CubeLut order. */
    private fun loadHald(id: String): CubeLut? {
        val am = assets ?: return null
        val bmp = am.open("luts/$id.png").use { s ->
            android.graphics.BitmapFactory.decodeStream(s, null, android.graphics.BitmapFactory.Options().apply {
                inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888; inScaled = false; inPremultiplied = false
            })
        } ?: return null
        val n = 64
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        bmp.recycle()
        val d = FloatArray(n * n * n * 3)
        for (i in 0 until n * n * n) {
            val c = px[i]
            d[i * 3] = ((c shr 16) and 255) / 255f
            d[i * 3 + 1] = ((c shr 8) and 255) / 255f
            d[i * 3 + 2] = (c and 255) / 255f
        }
        return CubeLut(n, d)
    }
    private val custom = java.util.concurrent.ConcurrentHashMap<String, CubeLut>()
    private val baking = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "lut-bake").apply { isDaemon = true } }

    /** Called when a bundled LUT file fails to load (name, reason), to tell the user. */
    @Volatile var onLoadError: ((String, String) -> Unit)? = null

    /** Called (on the bake thread) when a LUT finishes baking in the background, to redraw. */
    @Volatile var onReady: (() -> Unit)? = null

    /** Blocking: bakes if needed (only this id waits; other ids and the render thread don't). */
    fun get(id: String?): CubeLut? {
        if (id == null) return null
        custom[id]?.let { return it }
        if (MyLuts.isMine(id)) return MyLuts.load(id, keep = true)
        cache[id]?.let { return it }
        val d = ALL.firstOrNull { it.id == id } ?: return null
        // Bundled files are routed by list membership, never by name prefix (built-in generated
        // looks also use ids like "film.print").
        val bundled = when {
            SHUTTERSTOCK.any { it.id == id } -> "cube"
            REAL.any { it.id == id } -> "hald"
            else -> null
        }
        if (bundled != null) {
            cache[id]?.let { return it }
            val r = runCatching {
                val am = assets ?: error("assets not ready")
                if (bundled == "cube") am.open("luts/$id.cube").use { CubeLut.parse(it) } else loadHald(id) ?: error("decode failed")
            }
            r.exceptionOrNull()?.let { e ->
                com.cineforge.app.CrashLog.error("lut", e)
                onLoadError?.invoke(d.name, e.message ?: e.javaClass.simpleName)
                return null
            }
            val l = r.getOrThrow()
            cache[id] = l
            return l
        }
        return cache.computeIfAbsent(id) { bake(d.size, d.fn) }
    }

    /**
     * Non-blocking, for the live preview's render thread: the LUT if it is ready, otherwise null
     * and it is baked in the background (then [onReady] redraws). Never stalls a frame.
     */
    fun getReady(id: String?): CubeLut? {
        if (id == null) return null
        custom[id]?.let { return it }
        if (MyLuts.isMine(id)) { MyLuts.cached(id)?.let { return it }; if (!MyLuts.exists(id)) return null }
        cache[id]?.let { return it }
        if (!MyLuts.isMine(id) && ALL.none { it.id == id }) return null
        if (baking.add(id)) worker.execute {
            try { get(id) } finally { baking.remove(id) }
            onReady?.invoke()
        }
        return null
    }

    /** Bakes these in the background ahead of time (project open / selection). */
    fun prewarm(ids: Collection<String?>) { ids.filterNotNull().forEach { getReady(it) } }

    fun putCustom(id: String, lut: CubeLut) { custom[id] = lut }

    fun def(id: String?): Def? = if (id != null && MyLuts.isMine(id)) MyLuts.item(id)?.let { Def(it.id, it.name, it.pack, Kind.FILM, "", 33) { c -> c } } else ALL.firstOrNull { it.id == id }

    fun bake(n: Int, fn: (DoubleArray) -> DoubleArray): CubeLut {
        val d = FloatArray(n * n * n * 3)
        var i = 0
        val c = DoubleArray(3)
        for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) {
            c[0] = r / (n - 1.0); c[1] = g / (n - 1.0); c[2] = b / (n - 1.0)
            val o = fn(c.copyOf())
            d[i++] = o[0].coerceIn(0.0, 1.0).toFloat()
            d[i++] = o[1].coerceIn(0.0, 1.0).toFloat()
            d[i++] = o[2].coerceIn(0.0, 1.0).toFloat()
        }
        return CubeLut(n, d)
    }

    /** CPU preview of a LUT on one display colour (thumbnails). */
    fun applyCpu(lut: CubeLut, r: Float, g: Float, b: Float, out: FloatArray) {
        val n = lut.size
        fun idx(ri: Int, gi: Int, bi: Int) = (ri + gi * n + bi * n * n) * 3
        val fr = r.coerceIn(0f, 1f) * (n - 1); val fg = g.coerceIn(0f, 1f) * (n - 1); val fb = b.coerceIn(0f, 1f) * (n - 1)
        val r0 = fr.toInt().coerceAtMost(n - 2); val g0 = fg.toInt().coerceAtMost(n - 2); val b0 = fb.toInt().coerceAtMost(n - 2)
        val dr = fr - r0; val dg = fg - g0; val db = fb - b0
        for (ch in 0 until 3) {
            fun v(a: Int, bb: Int, c: Int) = lut.data[idx(r0 + a, g0 + bb, b0 + c) + ch]
            val c00 = v(0, 0, 0) * (1 - dr) + v(1, 0, 0) * dr
            val c10 = v(0, 1, 0) * (1 - dr) + v(1, 1, 0) * dr
            val c01 = v(0, 0, 1) * (1 - dr) + v(1, 0, 1) * dr
            val c11 = v(0, 1, 1) * (1 - dr) + v(1, 1, 1) * dr
            out[ch] = (c00 * (1 - dg) + c10 * dg) * (1 - db) + (c01 * (1 - dg) + c11 * dg) * db
        }
    }

    // ================================================================== colour helpers

    private fun lin(v: Double) = max(v, 0.0).pow(2.2)
    private fun enc(v: Double) = max(v, 0.0).pow(1 / 2.2)
    private fun luma(c: DoubleArray) = 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]
    private fun smooth(e0: Double, e1: Double, x: Double): Double {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0); return t * t * (3 - 2 * t)
    }

    /** Filmic S-curve on a display value around [pivot]. */
    private fun sCurve(x0: Double, amount: Double, pivot: Double = 0.45): Double {
        val x = x0.coerceIn(0.0, 1.0)
        val k = max(0.25, 1 + amount * 3)
        val y = if (x < pivot) pivot * (x / pivot).pow(k) else 1 - (1 - pivot) * ((1 - x) / (1 - pivot)).pow(k)
        return x + (y - x) * min(1.0, amount * 2.2)
    }

    private fun sat(c: DoubleArray, s: Double): DoubleArray {
        val l = luma(c); return doubleArrayOf(l + (c[0] - l) * s, l + (c[1] - l) * s, l + (c[2] - l) * s)
    }

    /** Lift blacks / lower whites (matte print). */
    private fun range(c: DoubleArray, black: Double, white: Double) = DoubleArray(3) { black + c[it] * (white - black) }

    /** Split toning: shadows tinted toward [sh], highlights toward [hi] (rgb offsets), luma kept. */
    private fun split(c: DoubleArray, sh: DoubleArray, hi: DoubleArray, amt: Double = 1.0): DoubleArray {
        val l = luma(c)
        val ws = (1 - smooth(0.0, 0.55, l)) * amt
        val wh = smooth(0.45, 1.0, l) * amt
        val o = DoubleArray(3) { c[it] + sh[it] * ws + hi[it] * wh }
        val d = luma(o) - l
        return DoubleArray(3) { o[it] - d }
    }

    private fun rgb2hsv(c: DoubleArray): DoubleArray {
        val mx = max(c[0], max(c[1], c[2])); val mn = min(c[0], min(c[1], c[2])); val d = mx - mn
        var h = when {
            d < 1e-9 -> 0.0
            mx == c[0] -> ((c[1] - c[2]) / d) % 6
            mx == c[1] -> (c[2] - c[0]) / d + 2
            else -> (c[0] - c[1]) / d + 4
        } / 6
        if (h < 0) h += 1
        return doubleArrayOf(h, if (mx <= 1e-9) 0.0 else d / mx, mx)
    }

    private fun hsv2rgb(h: Double, s: Double, v: Double): DoubleArray {
        val i = ((h * 6) % 6 + 6) % 6
        val f = i - kotlin.math.floor(i)
        val p = v * (1 - s); val q = v * (1 - s * f); val t = v * (1 - s * (1 - f))
        return when (i.toInt()) {
            0 -> doubleArrayOf(v, t, p); 1 -> doubleArrayOf(q, v, p); 2 -> doubleArrayOf(p, v, t)
            3 -> doubleArrayOf(p, q, v); 4 -> doubleArrayOf(t, p, v); else -> doubleArrayOf(v, p, q)
        }
    }

    /** Hue-selective push: hues near [center] (0..1) rotate by [shift] and scale saturation by [satMul]. */
    private fun hueBend(c: DoubleArray, center: Double, width: Double, shift: Double, satMul: Double): DoubleArray {
        val hsv = rgb2hsv(c)
        var d = abs(hsv[0] - center); d = min(d, 1 - d)
        val w = exp(-(d * d) / (2 * width * width)) * smooth(0.02, 0.15, hsv[1])
        if (w < 1e-4) return c
        return hsv2rgb(hsv[0] + shift * w, (hsv[1] * (1 + (satMul - 1) * w)).coerceIn(0.0, 1.0), hsv[2])
    }

    /** Smooth highlight roll-off (film shoulder), in linear light. */
    private fun shoulder(c: DoubleArray, knee: Double = 0.7): DoubleArray = DoubleArray(3) {
        val x = lin(c[it]); val k = lin(knee)
        enc(if (x <= k) x else k + (1 - k) * (1 - exp(-(x - k) / (1 - k))))
    }

    private fun mix(a: DoubleArray, b: DoubleArray, t: Double) = DoubleArray(3) { a[it] + (b[it] - a[it]) * t }
    private fun mono(c: DoubleArray, w: DoubleArray): DoubleArray {
        val l = (c[0] * w[0] + c[1] * w[1] + c[2] * w[2]) / (w[0] + w[1] + w[2]); return doubleArrayOf(l, l, l)
    }
    private fun curve(c: DoubleArray, amt: Double, pivot: Double = 0.45) = DoubleArray(3) { sCurve(c[it], amt, pivot) }
    private fun gain(c: DoubleArray, r: Double, g: Double, b: Double) = DoubleArray(3) { enc(lin(c[it]) * doubleArrayOf(r, g, b)[it]) }

    // ================================================================== film looks (display → display)
    //
    // Built the way a colourist would: every operation is smooth and monotonic, works in OKLab
    // (perceptual, so hue and lightness don't fight), never moves black or white much, keeps
    // local contrast (the tone curve's slope never drops below 0.6), and pulls out-of-gamut colours
    // in by chroma instead of clipping channels — so detail and texture survive at 100 %.

    private class Hue(val center: Double, val shift: Double, val width: Double = 32.0, val chroma: Double = 1.0)

    private class FilmSpec(
        val contrast: Double = 0.2,       // S-curve on OKLab L, −1..1
        val exposure: Double = 0.0,       // stops, in linear light
        val wb: DoubleArray = doubleArrayOf(1.0, 1.0, 1.0),
        val sat: Double = 1.0,
        val hlDesat: Double = 0.25,       // film desaturates bright highlights …
        val shDesat: Double = 0.15,       // … and deep shadows
        val shTint: DoubleArray = doubleArrayOf(0.0, 0.0),   // OKLab a, b added in shadows
        val hlTint: DoubleArray = doubleArrayOf(0.0, 0.0),   // … and in highlights
        val hues: List<Hue> = emptyList(),
        val towardHue: Double = -1.0,     // pull every hue toward this angle (deg) by [toward]
        val toward: Double = 0.0,
        val lift: Double = 0.0,           // matte black (display)
        val white: Double = 1.0,
        val mono: DoubleArray? = null,    // black & white channel mix (linear weights)
        // Subtractive film density: saturated colours print deeper (darker), the way dye layers in
        // a print stock absorb more light — rich, "expensive" colour instead of bright digital
        // saturation. 0..1. Skin keeps most of its lightness.
        val density: Double = 0.0,
    )

    private fun toOklab(r: Double, g: Double, b: Double): DoubleArray {
        val l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return doubleArrayOf(
            0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
        )
    }

    private fun fromOklab(L: Double, a: Double, b: Double): DoubleArray {
        val l = (L + 0.3963377774 * a + 0.2158037573 * b).let { it * it * it }
        val m = (L - 0.1055613458 * a - 0.0638541728 * b).let { it * it * it }
        val s = (L - 0.0894841775 * a - 1.2914855480 * b).let { it * it * it }
        return doubleArrayOf(
            4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
            -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
            -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s,
        )
    }

    /** Monotonic S-curve with fixed end points; slope stays in [1 − |k|/2, 1 + |k|/2]. */
    private fun sc(x: Double, k: Double): Double = x - k * kotlin.math.sin(2 * Math.PI * x) / (2 * Math.PI)

    private fun film(f: FilmSpec): (DoubleArray) -> DoubleArray = { c ->
        // Linear light, white balance + exposure.
        val e = 2.0.pow(f.exposure)
        var r = lin(c[0]) * f.wb[0] * e
        var g = lin(c[1]) * f.wb[1] * e
        var b = lin(c[2]) * f.wb[2] * e
        if (f.mono != null) {
            val y = (r * f.mono[0] + g * f.mono[1] + b * f.mono[2]) / (f.mono[0] + f.mono[1] + f.mono[2])
            r = y; g = y; b = y
        }
        val lab = toOklab(max(r, 0.0), max(g, 0.0), max(b, 0.0))
        // Tone: S-curve on perceptual lightness (detail-safe), then soft highlight shoulder.
        var L = sc(lab[0].coerceIn(0.0, 1.2), f.contrast)
        if (L > 0.95) L = 0.95 + 0.05 * kotlin.math.tanh((L - 0.95) / 0.05)
        var C = sqrt(lab[1] * lab[1] + lab[2] * lab[2])
        var h = Math.toDegrees(kotlin.math.atan2(lab[2], lab[1]))
        // Hue-selective tweaks (smooth Gaussian weights, faded out on near-neutral colours).
        val neutral = smooth(0.01, 0.05, C)
        // Skin protection: faces keep their natural hue and saturation (OKLab skin ≈ 40–75°).
        val skin = run {
            var d = abs(h - 58.0) % 360; if (d > 180) d = 360 - d
            exp(-(d * d) / (2 * 17.0 * 17.0)) * smooth(0.02, 0.05, C) * (1 - smooth(0.16, 0.24, C)) *
                smooth(0.25, 0.45, L) * (1 - smooth(0.9, 0.98, L))
        }
        val keep = 1 - 0.8 * skin
        val h0 = h
        var cm = 1.0
        for (hu in f.hues) {
            var d = abs(h0 - hu.center) % 360; if (d > 180) d = 360 - d
            val w = exp(-(d * d) / (2 * hu.width * hu.width)) * neutral
            h += hu.shift * w * keep
            cm *= 1 + (hu.chroma - 1) * w * keep
        }
        if (f.toward > 0 && f.towardHue >= 0) {
            var d = f.towardHue - h; d = ((d + 540) % 360) - 180
            h += d * f.toward * neutral * keep
        }
        C *= cm * (1 + (f.sat - 1) * keep)
        C *= 1 - f.hlDesat * smooth(0.72, 1.0, L)
        C *= 1 - f.shDesat * (1 - smooth(0.05, 0.35, L))
        if (f.density > 0) L *= 1 - f.density * 0.42 * min(C / 0.22, 1.0) * (1 - 0.6 * skin) * (1 - smooth(0.9, 1.0, L))
        var A = C * kotlin.math.cos(Math.toRadians(h))
        var B = C * kotlin.math.sin(Math.toRadians(h))
        // Split toning, strongest in deep shadows / bright highlights, zero at black and white.
        val ws = (1 - smooth(0.0, 0.6, L)) * smooth(0.0, 0.12, L)
        val wh = smooth(0.45, 0.95, L) * (1 - smooth(0.97, 1.05, L))
        val tk = 1 - 0.6 * skin
        A += (f.shTint[0] * ws + f.hlTint[0] * wh) * tk
        B += (f.shTint[1] * ws + f.hlTint[1] * wh) * tk
        // Gamut: shrink chroma until the colour fits, instead of clipping channels.
        var rgb = fromOklab(L, A, B)
        if (rgb.any { it < 0 || it > 1.0 }) {
            var lo = 0.0; var hi = 1.0
            repeat(12) {
                val m = (lo + hi) / 2
                val t = fromOklab(L, A * m, B * m)
                if (t.all { it >= -1e-4 && it <= 1.0001 }) lo = m else hi = m
            }
            rgb = fromOklab(L, A * lo, B * lo)
        }
        DoubleArray(3) { f.lift + enc(rgb[it].coerceIn(0.0, 1.0)) * (f.white - f.lift) }
    }

    private fun filmDef(id: String, name: String, group: String, note: String, f: FilmSpec) =
        Def(id, name, group, Kind.FILM, note, 33, film(f))

    private val FILM: List<Def> = listOf(
        // ---------------------------------------------------------------- Premium (print-film colour science)
        filmDef("pro.2383", "Kodak 2383 Print", "Premium",
            "The classic cinema print: rich dense colour, warm highlights, cool teal shadows, deep blacks.",
            FilmSpec(contrast = 0.3, exposure = 0.0, wb = doubleArrayOf(1.02, 1.0, 0.98), sat = 1.08, hlDesat = 0.22, shDesat = 0.1,
                shTint = doubleArrayOf(-0.012, -0.012), hlTint = doubleArrayOf(0.006, 0.016), density = 0.65,
                hues = listOf(Hue(140.0, -14.0, 35.0, 0.95), Hue(250.0, -10.0, 35.0, 1.0), Hue(25.0, 4.0, 25.0, 1.1)))),
        filmDef("pro.eterna", "Eterna Soft", "Premium",
            "Soft, low-contrast cinema negative: gentle muted colour, cyan-leaning greens, silky highlights.",
            FilmSpec(contrast = 0.1, exposure = 0.05, sat = 0.86, hlDesat = 0.3, shDesat = 0.15, lift = 0.012,
                shTint = doubleArrayOf(-0.008, -0.004), density = 0.35,
                hues = listOf(Hue(140.0, 18.0, 40.0, 0.85), Hue(100.0, 10.0, 30.0, 0.85)))),
        filmDef("pro.blockbuster", "Blockbuster", "Premium",
            "Refined teal & orange: teal shadows and skies, warm glowing skin, punchy dense contrast.",
            FilmSpec(contrast = 0.32, sat = 1.06, hlDesat = 0.15, shDesat = 0.1, density = 0.55,
                shTint = doubleArrayOf(-0.034, -0.026), hlTint = doubleArrayOf(0.014, 0.024),
                hues = listOf(Hue(250.0, -30.0, 40.0, 1.1), Hue(140.0, 40.0, 40.0, 0.8), Hue(60.0, 0.0, 25.0, 1.1)))),
        filmDef("pro.500t", "Tungsten 500T", "Premium",
            "Night cinema stock: cool cyan cast, warm practical lights, soft grainy-feeling contrast.",
            FilmSpec(contrast = 0.2, wb = doubleArrayOf(0.92, 1.0, 1.1), sat = 0.95, hlDesat = 0.2, density = 0.4,
                shTint = doubleArrayOf(-0.014, -0.02), hlTint = doubleArrayOf(0.014, 0.02),
                hues = listOf(Hue(60.0, -4.0, 30.0, 1.2), Hue(250.0, -12.0, 40.0, 1.05)))),
        filmDef("pro.amberhaze", "Amber Haze", "Premium",
            "Dusty sci-fi amber: the whole frame leans orange, cyan accents, hazy dense contrast.",
            FilmSpec(contrast = 0.24, wb = doubleArrayOf(1.08, 1.0, 0.86), sat = 1.0, hlDesat = 0.2, lift = 0.01, density = 0.5,
                towardHue = 65.0, toward = 0.45, hlTint = doubleArrayOf(0.012, 0.03), shTint = doubleArrayOf(-0.004, 0.004))),
        filmDef("pro.desert", "Desert Planet", "Premium",
            "Sand and haze: muted beige palette, soft warm light, gentle matte blacks.",
            FilmSpec(contrast = 0.2, exposure = 0.05, wb = doubleArrayOf(1.04, 1.0, 0.92), sat = 0.72, hlDesat = 0.3, lift = 0.02, density = 0.3,
                towardHue = 75.0, toward = 0.3, hlTint = doubleArrayOf(0.004, 0.014))),
        filmDef("pro.crimson", "Crimson Noir", "Premium",
            "Dark thriller: deep crushed shadows, everything muted except rich blood-red.",
            FilmSpec(contrast = 0.38, exposure = -0.15, sat = 0.62, hlDesat = 0.25, shDesat = 0.25, density = 0.6,
                shTint = doubleArrayOf(-0.004, -0.01),
                hues = listOf(Hue(25.0, -4.0, 22.0, 2.0), Hue(5.0, 0.0, 20.0, 1.6)))),
        filmDef("pro.thriller", "Thriller Green", "Premium",
            "Cold psychological thriller: sickly green-yellow mids, desaturated, dense dark contrast.",
            FilmSpec(contrast = 0.3, exposure = -0.05, sat = 0.7, hlDesat = 0.3, shDesat = 0.2, density = 0.45,
                shTint = doubleArrayOf(-0.026, 0.012), hlTint = doubleArrayOf(-0.014, 0.026),
                hues = listOf(Hue(250.0, -40.0, 45.0, 0.8)))),
        filmDef("pro.nordic", "Nordic Silver", "Premium",
            "Cold and silvery: steel-blue shadows, pale skies, restrained colour, clean whites.",
            FilmSpec(contrast = 0.22, exposure = 0.05, wb = doubleArrayOf(0.95, 1.0, 1.06), sat = 0.7, hlDesat = 0.35, shDesat = 0.15,
                shTint = doubleArrayOf(-0.006, -0.02), density = 0.3)),
        filmDef("pro.portra", "Portra Warm", "Premium",
            "Portrait film: soft creamy skin, pastel warm colour, gentle open shadows.",
            FilmSpec(contrast = 0.12, exposure = 0.12, wb = doubleArrayOf(1.03, 1.0, 0.96), sat = 0.9, hlDesat = 0.25, lift = 0.015, density = 0.25,
                hlTint = doubleArrayOf(0.008, 0.012), hues = listOf(Hue(140.0, 10.0, 35.0, 0.85), Hue(250.0, -8.0, 30.0, 0.9)))),
        filmDef("pro.commercial", "Clean Commercial", "Premium",
            "High-end commercial: neutral, crisp and rich, deep clean blacks, true skin.",
            FilmSpec(contrast = 0.26, exposure = 0.04, sat = 1.1, hlDesat = 0.1, shDesat = 0.05, density = 0.5)),
        filmDef("pro.moonlight", "Moonlight", "Premium",
            "Cinematic night: deep blue world, silvery highlights, faces stay readable.",
            FilmSpec(contrast = 0.28, exposure = -0.6, wb = doubleArrayOf(0.76, 0.94, 1.28), sat = 0.62, hlDesat = 0.3, density = 0.35,
                towardHue = 255.0, toward = 0.35, shTint = doubleArrayOf(-0.012, -0.04), hlTint = doubleArrayOf(-0.006, -0.012))),
        // ---------------------------------------------------------------- Vivid (sunny, bright, colourful)
        filmDef("vivid.sunkissed", "Sunkissed", "Vivid", "Warm sunshine everywhere: golden light, lush colour, glowing skin.",
            FilmSpec(contrast = 0.14, exposure = 0.12, wb = doubleArrayOf(1.06, 1.0, 0.9), sat = 1.18, hlDesat = 0.1, shDesat = 0.05,
                hlTint = doubleArrayOf(0.006, 0.02), hues = listOf(Hue(140.0, -6.0, chroma = 1.15), Hue(250.0, -4.0, chroma = 1.12)))),
        filmDef("vivid.tropical", "Tropical", "Vivid", "Turquoise water, deep green palms, warm sand and skin.",
            FilmSpec(contrast = 0.16, exposure = 0.08, wb = doubleArrayOf(1.02, 1.0, 0.97), sat = 1.2, hlDesat = 0.1, shDesat = 0.05,
                hues = listOf(Hue(215.0, -18.0, 40.0, 1.3), Hue(250.0, -14.0, 30.0, 1.15), Hue(140.0, 8.0, 35.0, 1.2), Hue(85.0, -6.0, 25.0, 1.1)))),
        filmDef("vivid.golden", "Golden Glow", "Vivid", "Late-sun gold: amber highlights, rich warm mids, clean blacks.",
            FilmSpec(contrast = 0.18, exposure = 0.05, wb = doubleArrayOf(1.09, 1.0, 0.86), sat = 1.12, hlDesat = 0.08, shDesat = 0.1,
                hlTint = doubleArrayOf(0.012, 0.03), hues = listOf(Hue(250.0, 0.0, chroma = 0.95)))),
        filmDef("vivid.pop", "Vivid Pop", "Vivid", "Punchy, clean and bright: every colour at full strength, crisp whites.",
            FilmSpec(contrast = 0.22, exposure = 0.06, sat = 1.3, hlDesat = 0.05, shDesat = 0.05)),
        filmDef("vivid.azure", "Mediterranean", "Vivid", "Deep azure sky and sea, sun-white walls, terracotta warmth.",
            FilmSpec(contrast = 0.2, exposure = 0.08, wb = doubleArrayOf(1.02, 1.0, 0.98), sat = 1.15, hlDesat = 0.12,
                hues = listOf(Hue(250.0, 6.0, 40.0, 1.35), Hue(200.0, 20.0, 30.0, 1.15), Hue(45.0, -4.0, 25.0, 1.15)))),
        filmDef("vivid.sunset", "Sunset Fire", "Vivid", "Blazing orange-pink skies, warm glow, deep violet shadows.",
            FilmSpec(contrast = 0.2, wb = doubleArrayOf(1.08, 0.98, 0.92), sat = 1.22, hlDesat = 0.06,
                shTint = doubleArrayOf(0.012, -0.018), hlTint = doubleArrayOf(0.016, 0.02),
                hues = listOf(Hue(60.0, -10.0, 35.0, 1.25), Hue(20.0, 0.0, 25.0, 1.2), Hue(330.0, 0.0, 30.0, 1.2)))),
        filmDef("vivid.airy", "Bright & Airy", "Vivid", "Light, fresh and pastel-bright: open shadows, soft clean colour.",
            FilmSpec(contrast = 0.06, exposure = 0.3, wb = doubleArrayOf(1.01, 1.0, 1.0), sat = 1.05, hlDesat = 0.2, shDesat = 0.0, lift = 0.015)),
        filmDef("vivid.citrus", "Citrus", "Vivid", "Fresh lemon-lime greens, bright yellows, summer daylight.",
            FilmSpec(contrast = 0.16, exposure = 0.1, wb = doubleArrayOf(1.02, 1.01, 0.94), sat = 1.18,
                hues = listOf(Hue(110.0, 0.0, 30.0, 1.3), Hue(140.0, -12.0, 30.0, 1.2)))),
        filmDef("vivid.candy", "Candy", "Vivid", "Playful pink and aqua pop, glossy and bright.",
            FilmSpec(contrast = 0.15, exposure = 0.1, sat = 1.2, hlTint = doubleArrayOf(0.01, -0.004),
                hues = listOf(Hue(350.0, 0.0, 35.0, 1.3), Hue(200.0, 0.0, 35.0, 1.3), Hue(250.0, -20.0, 30.0, 1.1)))),
        filmDef("vivid.peach", "Peach Glow", "Vivid", "Soft peach highlights, creamy skin, warm pastel sky.",
            FilmSpec(contrast = 0.1, exposure = 0.15, wb = doubleArrayOf(1.05, 1.0, 0.96), sat = 1.08, hlDesat = 0.15,
                hlTint = doubleArrayOf(0.014, 0.012), shTint = doubleArrayOf(0.004, -0.006))),
        filmDef("vivid.ocean", "Ocean Blue", "Vivid", "Clear teal water and bright blue sky; sunny skin stays warm.",
            FilmSpec(contrast = 0.18, exposure = 0.06, sat = 1.16,
                hues = listOf(Hue(210.0, -10.0, 45.0, 1.35), Hue(250.0, -6.0, 30.0, 1.2), Hue(140.0, 15.0, 30.0, 1.0)))),
        filmDef("vivid.shine", "Sunshine HDR", "Vivid", "Sun-drenched and glossy: bright, rich, sparkling highlights.",
            FilmSpec(contrast = 0.24, exposure = 0.1, wb = doubleArrayOf(1.04, 1.0, 0.94), sat = 1.22, hlDesat = 0.02, shDesat = 0.05,
                hues = listOf(Hue(250.0, 0.0, 35.0, 1.15), Hue(140.0, 0.0, 35.0, 1.12)))),
        filmDef("film.print", "Cine Print", "Film", "Motion-picture print: rich contrast, warm highlights, teal-leaning shadows.",
            FilmSpec(contrast = 0.32, sat = 1.0, hlDesat = 0.35, shTint = doubleArrayOf(-0.010, -0.014), hlTint = doubleArrayOf(0.006, 0.016),
                hues = listOf(Hue(140.0, 10.0, chroma = 0.9), Hue(30.0, 0.0, chroma = 1.08), Hue(60.0, 0.0, chroma = 1.04)))),
        filmDef("film.portrait", "Portrait 400", "Film", "Soft colour negative: gentle contrast, flattering skin, calm greens.",
            FilmSpec(contrast = 0.1, sat = 0.94, hlDesat = 0.3, hlTint = doubleArrayOf(0.004, 0.010),
                hues = listOf(Hue(60.0, -2.0, chroma = 0.97), Hue(140.0, 12.0, chroma = 0.82)), lift = 0.012)),
        filmDef("film.tungsten", "Tungsten 500", "Film", "Tungsten-balanced negative: cool and clean, with cyan shadows.",
            FilmSpec(contrast = 0.22, wb = doubleArrayOf(0.94, 1.0, 1.07), sat = 0.95, shTint = doubleArrayOf(-0.012, -0.010))),
        filmDef("film.soft", "Soft Cine", "Film", "Low-contrast cinema negative: open shadows and restrained colour.",
            FilmSpec(contrast = -0.08, sat = 0.84, hlDesat = 0.2, hues = listOf(Hue(140.0, 8.0, chroma = 0.9)), lift = 0.015, white = 0.985)),
        filmDef("film.vivid", "Vivid Slide", "Film", "Saturated reversal film: deep blues, clean punchy colour.",
            FilmSpec(contrast = 0.38, sat = 1.18, hlDesat = 0.2, hues = listOf(Hue(260.0, 0.0, chroma = 1.08)))),
        filmDef("film.pastel", "Pastel 400", "Film", "Bright, airy negative: lifted mids, mint greens, creamy highlights.",
            FilmSpec(contrast = -0.05, exposure = 0.3, sat = 0.86, hlTint = doubleArrayOf(0.002, 0.008),
                hues = listOf(Hue(140.0, 15.0, chroma = 0.78)), lift = 0.015)),
        filmDef("film.night800", "Night 800", "Film", "Night film: cool ambience, warm glowing practicals.",
            FilmSpec(contrast = 0.28, wb = doubleArrayOf(0.95, 1.0, 1.06), shTint = doubleArrayOf(-0.010, -0.016), hlTint = doubleArrayOf(0.010, 0.018),
                hues = listOf(Hue(30.0, 0.0, chroma = 1.12)))),
        filmDef("film.classic", "Classic Slide", "Film", "Mid-century reversal: rich reds, deep blue skies, warm and contrasty.",
            FilmSpec(contrast = 0.36, hlTint = doubleArrayOf(0.004, 0.012),
                hues = listOf(Hue(25.0, 0.0, chroma = 1.15), Hue(260.0, -4.0, chroma = 1.12), Hue(140.0, -5.0, chroma = 0.9)))),
        filmDef("film.clean", "Clean Slide", "Film", "Modern reversal: neutral-cool, clean whites, clear colour.",
            FilmSpec(contrast = 0.26, wb = doubleArrayOf(0.985, 1.0, 1.02), sat = 1.08)),
        filmDef("cine.tealorange", "Teal & Orange", "Cinematic", "Complementary blockbuster grade: warm skin against teal shadows and backgrounds.",
            FilmSpec(contrast = 0.28, shTint = doubleArrayOf(-0.018, -0.020), hlTint = doubleArrayOf(0.008, 0.018),
                hues = listOf(Hue(140.0, 28.0, 40.0, 0.85), Hue(250.0, -25.0, 35.0, 1.0), Hue(60.0, 0.0, chroma = 1.08)))),
        filmDef("cine.bleach", "Bleach Bypass", "Cinematic", "Silver retained: hard contrast, low saturation, metallic sheen.",
            FilmSpec(contrast = 0.5, sat = 0.5, hlDesat = 0.3)),
        filmDef("cine.dayfornight", "Day for Night", "Cinematic", "Daylight turned to moonlight: dark, blue, highlights held back.",
            FilmSpec(contrast = 0.2, exposure = -1.6, wb = doubleArrayOf(0.8, 0.95, 1.25), sat = 0.55)),
        filmDef("cine.forest", "Moody Forest", "Cinematic", "Greens pulled to deep teal, warm skin, dense shadows.",
            FilmSpec(contrast = 0.3, exposure = -0.15, shTint = doubleArrayOf(-0.010, -0.010), hues = listOf(Hue(140.0, 25.0, 40.0, 0.72), Hue(100.0, 10.0, chroma = 0.85)))),
        filmDef("cine.golden", "Golden Hour", "Cinematic", "Low sun: amber highlights, honeyed mids.",
            FilmSpec(contrast = 0.18, wb = doubleArrayOf(1.07, 1.0, 0.9), sat = 1.04, hlTint = doubleArrayOf(0.008, 0.018))),
        filmDef("cine.desert", "Desert Epic", "Cinematic", "Amber world: every hue drawn toward sun-bleached orange.",
            FilmSpec(contrast = 0.24, wb = doubleArrayOf(1.05, 1.0, 0.9), sat = 0.78, towardHue = 65.0, toward = 0.35)),
        filmDef("cine.arctic", "Arctic", "Cinematic", "Cold and crisp: blue-white highlights, steel shadows.",
            FilmSpec(contrast = 0.24, wb = doubleArrayOf(0.93, 0.99, 1.09), sat = 0.84)),
        filmDef("cine.matrix", "Code Green", "Cinematic", "Digital-world green cast with dense blacks.",
            FilmSpec(contrast = 0.32, wb = doubleArrayOf(0.9, 1.05, 0.88), sat = 0.78, towardHue = 140.0, toward = 0.2)),
        filmDef("cine.faded70s", "Faded 70s", "Cinematic", "Aged print: milky blacks, warm yellow cast, soft colour.",
            FilmSpec(contrast = 0.1, wb = doubleArrayOf(1.04, 1.02, 0.9), sat = 0.8, lift = 0.045, white = 0.965)),
        filmDef("cine.bluehour", "Blue Hour", "Cinematic", "Twilight: cool blue mids and shadows, faint warm glow in the highlights.",
            FilmSpec(contrast = 0.2, wb = doubleArrayOf(0.9, 0.97, 1.12), sat = 0.95, hlTint = doubleArrayOf(0.004, 0.010), shTint = doubleArrayOf(-0.006, -0.014))),
        filmDef("cine.summer", "Summer 35", "Cinematic", "Bright, warm summer film: glowing skin, lush colour, open shadows.",
            FilmSpec(contrast = 0.16, exposure = 0.15, wb = doubleArrayOf(1.04, 1.0, 0.94), sat = 1.08, hues = listOf(Hue(60.0, 0.0, chroma = 1.06), Hue(140.0, 6.0, chroma = 1.04)))),
        filmDef("cine.autumn", "Autumn", "Cinematic", "Fall colour: foliage pushed to amber and rust, warm and rich.",
            FilmSpec(contrast = 0.24, wb = doubleArrayOf(1.04, 1.0, 0.92), towardHue = 55.0, toward = 0.18,
                hues = listOf(Hue(130.0, -35.0, 40.0, 1.05), Hue(30.0, 0.0, chroma = 1.15)))),
        filmDef("cine.nordic", "Nordic", "Cinematic", "Overcast Scandinavian: muted, cool, quiet contrast.",
            FilmSpec(contrast = 0.18, wb = doubleArrayOf(0.95, 0.99, 1.05), sat = 0.7, lift = 0.01)),
        filmDef("cine.crossprocess", "Cross Process", "Cinematic", "Slide film in negative chemistry: yellow-green highlights, cyan shadows, punchy.",
            FilmSpec(contrast = 0.36, sat = 1.12, shTint = doubleArrayOf(-0.014, -0.018), hlTint = doubleArrayOf(-0.006, 0.030),
                hues = listOf(Hue(140.0, -18.0, chroma = 1.1), Hue(25.0, 15.0, chroma = 1.05)))),
        filmDef("cine.synthwave", "Synthwave", "Cinematic", "80s neon: magenta shadows, cyan highlights, saturated.",
            FilmSpec(contrast = 0.28, sat = 1.15, shTint = doubleArrayOf(0.030, -0.030), hlTint = doubleArrayOf(-0.020, -0.012),
                hues = listOf(Hue(260.0, 30.0, 40.0, 1.15), Hue(330.0, 0.0, chroma = 1.2)))),
        filmDef("cine.cyberpunk", "Cyberpunk", "Cinematic", "Teal and magenta city light, deep blacks.",
            FilmSpec(contrast = 0.34, sat = 1.12, shTint = doubleArrayOf(-0.020, -0.022), hlTint = doubleArrayOf(0.030, -0.012),
                hues = listOf(Hue(60.0, -30.0, 35.0, 1.1), Hue(140.0, 45.0, 45.0, 0.9)))),
        filmDef("cine.matte", "Matte", "Cinematic", "Modern matte: soft lifted blacks, gentle warmth, calm colour.",
            FilmSpec(contrast = 0.14, sat = 0.9, hlTint = doubleArrayOf(0.004, 0.010), lift = 0.035, white = 0.98)),
        filmDef("bw.sepia", "Sepia", "Black & white", "Toned black and white: warm brown shadows, cream highlights.",
            FilmSpec(contrast = 0.25, mono = doubleArrayOf(0.3, 0.59, 0.11), shTint = doubleArrayOf(0.012, 0.028), hlTint = doubleArrayOf(0.005, 0.022), lift = 0.01)),
        filmDef("bw.highkey", "High Key", "Black & white", "Bright, airy black and white with soft shadows.",
            FilmSpec(contrast = 0.12, exposure = 0.35, mono = doubleArrayOf(0.3, 0.59, 0.11), lift = 0.02)),
        filmDef("bw.noir", "Noir", "Black & white", "Hard black and white through a red filter: dark skies, luminous skin.",
            FilmSpec(contrast = 0.48, mono = doubleArrayOf(0.6, 0.35, 0.05))),
        filmDef("bw.silver", "Silver 400", "Black & white", "Classic panchromatic stock: rich mid-greys, gentle shoulder.",
            FilmSpec(contrast = 0.26, mono = doubleArrayOf(0.3, 0.59, 0.11), lift = 0.008)),
    )

    // ================================================================== camera Log → Rec.709

    private fun xyz(x: Double, y: Double) = doubleArrayOf(x / y, 1.0, (1 - x - y) / y)

    /** RGB→XYZ for primaries (D65 white). Row-major 3×3. */
    private fun rgbToXyz(rx: Double, ry: Double, gx: Double, gy: Double, bx: Double, by: Double): DoubleArray {
        val r = xyz(rx, ry); val g = xyz(gx, gy); val b = xyz(bx, by); val w = xyz(0.3127, 0.3290)
        val m = doubleArrayOf(r[0], g[0], b[0], r[1], g[1], b[1], r[2], g[2], b[2])
        val s = mul3v(Geometry.inv(m), w)
        return doubleArrayOf(m[0] * s[0], m[1] * s[1], m[2] * s[2], m[3] * s[0], m[4] * s[1], m[5] * s[2], m[6] * s[0], m[7] * s[1], m[8] * s[2])
    }

    private fun mul3v(m: DoubleArray, v: DoubleArray) = doubleArrayOf(
        m[0] * v[0] + m[1] * v[1] + m[2] * v[2], m[3] * v[0] + m[4] * v[1] + m[5] * v[2], m[6] * v[0] + m[7] * v[1] + m[8] * v[2],
    )

    private val XYZ_TO_709 = Geometry.inv(rgbToXyz(0.64, 0.33, 0.30, 0.60, 0.15, 0.06))
    private fun toRec709(rx: Double, ry: Double, gx: Double, gy: Double, bx: Double, by: Double) =
        Geometry.mul(XYZ_TO_709, rgbToXyz(rx, ry, gx, gy, bx, by))

    private val BT2020 = toRec709(0.708, 0.292, 0.170, 0.797, 0.131, 0.046)
    private val SGAMUT3CINE = toRec709(0.766, 0.275, 0.225, 0.800, 0.089, -0.087)
    private val VGAMUT = toRec709(0.730, 0.280, 0.165, 0.840, 0.100, -0.030)
    private val DGAMUT = toRec709(0.71, 0.31, 0.21, 0.88, 0.09, -0.08)
    private val CGAMUT = toRec709(0.740, 0.270, 0.170, 1.140, 0.080, -0.100)
    private val AWG3 = toRec709(0.6840, 0.3130, 0.2210, 0.8480, 0.0861, -0.1020)

    /** Normalised video-range value (what the decoder hands over) → 10-bit code / 1023. */
    private fun cv(v: Double) = (64 + 876 * v) / 1023

    private fun slog3(v: Double): Double {
        val x = cv(v)
        return if (x >= 171.2102946929 / 1023) 10.0.pow((x * 1023 - 420) / 261.5) * (0.18 + 0.01) - 0.01
        else (x * 1023 - 95) * 0.01125000 / (171.2102946929 - 95)
    }

    private fun vlog(v: Double): Double {
        val x = cv(v)
        return if (x < 0.181) (x - 0.125) / 5.6 else 10.0.pow((x - 0.598206) / 0.241514) - 0.00873
    }

    private fun logc3(v: Double): Double {
        val t = cv(v)
        val cut = 0.010591; val a = 5.555556; val b = 0.052272; val c = 0.247190; val d = 0.385537; val e = 5.367655; val f = 0.092809
        return if (t > e * cut + f) (10.0.pow((t - d) / c) - b) / a else (t - f) / e
    }

    /** DJI's published curve (D-Log / D-Gamut white paper). */
    private fun dlog(v: Double): Double { val x = cv(v); return if (x <= 0.14) (x - 0.0929) / 6.025 else (10.0.pow(3.89616 * x - 2.27752) - 0.0108) / 0.9892 }

    /** Canon Log 3 (published curve, full-range code). */
    private fun clog3(v: Double): Double { val x = cv(v); return when { x < 0.097465473 -> -(10.0.pow((0.12783901 - x) / 0.36726845) - 1) / 14.98325; x <= 0.15277891 -> (x - 0.12512219) / 1.9754798; else -> (10.0.pow((x - 0.12240537) / 0.36726845) - 1) / 14.98325 } * 0.9 }

    private fun appleLog(p: Double): Double {
        val r0 = -0.05641088; val rt = 0.01; val c = 47.28711236; val beta = 0.00964052; val gamma = 0.08550479; val delta = 0.69336945
        val pt = c * (rt - r0) * (rt - r0)
        return when {
            p >= pt -> 2.0.pow((p - delta) / gamma) - beta
            p >= 0 -> sqrt(p / c) + r0
            else -> r0
        }
    }

    /**
     * Scene-linear Rec.709 → display (our gamma 2.2 working encoding). ACES-style filmic curve
     * (Narkowicz fit) with a 0.6 exposure bias: 18 % grey lands near 41 %, highlights roll off
     * smoothly instead of clipping, which is what makes Log footage look like a film camera's.
     */
    private fun toneMap(l: DoubleArray): DoubleArray {
        // Out-of-gamut (negative) values: pull toward luminance instead of clipping hue.
        val y = max(0.0, 0.2126 * l[0] + 0.7152 * l[1] + 0.0722 * l[2])
        val mn = min(l[0], min(l[1], l[2]))
        val c = if (mn < 0 && y > 0) { val k = y / (y - mn); DoubleArray(3) { y + (l[it] - y) * k } } else l
        return DoubleArray(3) {
            val x = max(c[it], 0.0) * 0.6
            enc((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14))
        }
    }

    private fun logDef(id: String, name: String, note: String, curve: (Double) -> Double, gamut: DoubleArray) =
        Def(id, name, "Camera Log", Kind.LOG, note, 65) { c ->
            val s = doubleArrayOf(curve(c[0]), curve(c[1]), curve(c[2]))
            toneMap(mul3v(gamut, s))
        }

    private val LOG: List<Def> = listOf(
        logDef("log.samsung", "Samsung Log", "Galaxy S25 Log (BT.2020). Samsung's curve is close to S-Log3, which this uses; for an exact match import Samsung's official LUT.", ::slog3, BT2020),
        logDef("log.apple", "Apple Log", "iPhone 15 Pro and later, Apple Log / BT.2020 (Apple's published curve).", ::appleLog, BT2020),
        logDef("log.slog3", "S-Log3 · S-Gamut3.Cine", "Sony S-Log3 with S-Gamut3.Cine primaries.", ::slog3, SGAMUT3CINE),
        logDef("log.dlog", "D-Log · D-Gamut", "DJI D-Log with D-Gamut (DJI's published curve). D-Log M has no published curve: import DJI's free D-Log M LUT for your camera.", ::dlog, DGAMUT),
        logDef("log.clog3", "Canon Log 3", "Canon Log 3 with Cinema Gamut.", ::clog3, CGAMUT),
        logDef("log.vlog", "V-Log · V-Gamut", "Panasonic V-Log with V-Gamut primaries.", ::vlog, VGAMUT),
        logDef("log.logc3", "LogC3 · AWG3", "ARRI LogC3 (EI 800) with ARRI Wide Gamut 3.", ::logc3, AWG3),
    )

    val FILM_LUTS: List<Def> get() = FILM
    val LOG_LUTS: List<Def> get() = LOG
    val ALL: List<Def> = REAL + SHUTTERSTOCK + FILM + LOG
}
