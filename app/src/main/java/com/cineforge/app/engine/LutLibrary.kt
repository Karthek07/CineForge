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

    private val cache = HashMap<String, CubeLut>()
    private val custom = HashMap<String, CubeLut>()

    @Synchronized
    fun get(id: String?): CubeLut? {
        if (id == null) return null
        custom[id]?.let { return it }
        cache[id]?.let { return it }
        val d = ALL.firstOrNull { it.id == id } ?: return null
        val lut = bake(d.size, d.fn)
        cache[id] = lut
        return lut
    }

    @Synchronized
    fun putCustom(id: String, lut: CubeLut) { custom[id] = lut }

    fun def(id: String?): Def? = ALL.firstOrNull { it.id == id }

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

    private val FILM: List<Def> = listOf(
        Def("film.print", "Cine Print", "Film", Kind.FILM, "Motion-picture print stock: dense blacks, warm highlights, teal shadows.", 33) { c ->
            var o = curve(c, 0.32, 0.42)
            o = split(o, doubleArrayOf(-0.02, 0.01, 0.035), doubleArrayOf(0.035, 0.012, -0.03))
            o = hueBend(o, 0.03, 0.06, 0.0, 1.12)      // reds richer
            o = hueBend(o, 0.33, 0.08, 0.04, 0.85)     // greens toward teal, calmer
            o = shoulder(sat(o, 1.05), 0.72)
            range(o, 0.012, 0.985)
        },
        Def("film.portrait", "Portrait 400", "Film", Kind.FILM, "Soft negative look: gentle contrast, warm skin, pastel greens.", 33) { c ->
            var o = curve(c, 0.08)
            o = hueBend(o, 0.07, 0.07, 0.005, 0.95)
            o = hueBend(o, 0.30, 0.08, 0.03, 0.75)
            o = split(o, doubleArrayOf(0.0, 0.01, 0.02), doubleArrayOf(0.025, 0.012, -0.012))
            range(shoulder(sat(o, 0.92), 0.65), 0.03, 0.98)
        },
        Def("film.tungsten", "Tungsten 500", "Film", Kind.FILM, "Night negative balanced for tungsten: cool, cyan shadows, soft highlights.", 33) { c ->
            var o = gain(c, 0.92, 1.0, 1.1)
            o = curve(o, 0.22)
            o = split(o, doubleArrayOf(-0.03, 0.015, 0.04), doubleArrayOf(0.02, 0.0, -0.01))
            range(shoulder(sat(o, 0.95), 0.62), 0.02, 0.98)
        },
        Def("film.soft", "Soft Cine", "Film", Kind.FILM, "Low-contrast cinema negative: muted colour, open shadows, a cool green tint.", 33) { c ->
            var o = curve(c, -0.12)
            o = sat(o, 0.78)
            o = split(o, doubleArrayOf(-0.01, 0.015, 0.01), doubleArrayOf(0.005, 0.01, -0.01))
            range(o, 0.035, 0.97)
        },
        Def("film.vivid", "Vivid Slide", "Film", Kind.FILM, "Saturated reversal film: deep blues, punchy greens and reds.", 33) { c ->
            var o = curve(c, 0.38)
            o = sat(o, 1.32)
            o = hueBend(o, 0.62, 0.08, -0.01, 1.15)
            shoulder(o, 0.75)
        },
        Def("film.pastel", "Pastel 400", "Film", Kind.FILM, "Airy, over-exposed negative: lifted mids, mint shadows, creamy highlights.", 33) { c ->
            var o = DoubleArray(3) { enc(lin(c[it]) * 1.18) }
            o = curve(o, -0.05)
            o = split(o, doubleArrayOf(-0.01, 0.02, 0.015), doubleArrayOf(0.015, 0.012, -0.005))
            o = hueBend(o, 0.30, 0.09, 0.05, 0.7)
            range(shoulder(sat(o, 0.85), 0.6), 0.04, 0.985)
        },
        Def("film.night800", "Night 800", "Film", Kind.FILM, "Tungsten night film: cool tones with warm, glowing practicals.", 33) { c ->
            var o = gain(c, 0.95, 1.0, 1.08)
            o = curve(o, 0.28)
            o = split(o, doubleArrayOf(-0.025, 0.01, 0.045), doubleArrayOf(0.05, 0.01, -0.03))
            o = hueBend(o, 0.0, 0.05, 0.0, 1.2)
            shoulder(o, 0.62)
        },
        Def("film.classic", "Classic Slide", "Film", Kind.FILM, "Mid-century reversal: rich reds, deep blue skies, contrasty and warm.", 33) { c ->
            var o = curve(c, 0.34, 0.4)
            o = hueBend(o, 0.0, 0.06, 0.008, 1.25)
            o = hueBend(o, 0.6, 0.08, 0.01, 1.2)
            o = hueBend(o, 0.3, 0.08, -0.02, 0.9)
            o = split(o, doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.03, 0.015, -0.025))
            shoulder(sat(o, 1.1), 0.7)
        },
        Def("film.clean", "Clean Slide", "Film", Kind.FILM, "Modern reversal: neutral-cool, clean whites, clear saturated colour.", 33) { c ->
            var o = curve(c, 0.25)
            o = gain(o, 0.98, 1.0, 1.04)
            o = sat(o, 1.18)
            shoulder(o, 0.75)
        },
        Def("cine.tealorange", "Teal & Orange", "Cinematic", Kind.FILM, "Blockbuster complementary grade: warm skin against teal shadows and backgrounds.", 33) { c ->
            var o = curve(c, 0.28)
            o = split(o, doubleArrayOf(-0.05, 0.02, 0.06), doubleArrayOf(0.05, 0.015, -0.04))
            o = hueBend(o, 0.55, 0.12, -0.04, 1.15)  // blues/cyans → teal
            o = hueBend(o, 0.33, 0.1, 0.12, 0.8)     // greens → teal
            o = hueBend(o, 0.07, 0.06, 0.0, 1.12)    // orange skin
            shoulder(o, 0.7)
        },
        Def("cine.bleach", "Bleach Bypass", "Cinematic", Kind.FILM, "Silver retained: low saturation, hard contrast, metallic highlights.", 33) { c ->
            val m = mono(c, doubleArrayOf(0.3, 0.59, 0.11))
            var o = mix(c, DoubleArray(3) { sCurve(m[it], 0.5) }, 0.55)
            o = curve(o, 0.3)
            sat(o, 0.55)
        },
        Def("cine.dayfornight", "Day for Night", "Cinematic", Kind.FILM, "Turns daylight into moonlight: dark, blue, highlights held back.", 33) { c ->
            var o = DoubleArray(3) { enc(lin(c[it]) * 0.32) }
            o = sat(o, 0.45)
            o = gain(o, 0.75, 0.92, 1.35)
            curve(o, 0.18, 0.3)
        },
        Def("cine.forest", "Moody Forest", "Cinematic", Kind.FILM, "Greens pulled toward deep teal, warm skin, crushed shadows.", 33) { c ->
            var o = hueBend(c, 0.3, 0.1, 0.09, 0.65)
            o = hueBend(o, 0.18, 0.06, -0.04, 0.8)
            o = curve(o, 0.3, 0.5)
            o = split(o, doubleArrayOf(-0.01, 0.01, 0.025), doubleArrayOf(0.02, 0.008, -0.02))
            range(o, 0.01, 0.95)
        },
        Def("cine.golden", "Golden Hour", "Cinematic", Kind.FILM, "Low sun: amber highlights, honeyed mids, soft roll-off.", 33) { c ->
            var o = gain(c, 1.1, 1.02, 0.85)
            o = split(o, doubleArrayOf(0.01, 0.0, 0.01), doubleArrayOf(0.04, 0.02, -0.04))
            o = curve(o, 0.15)
            shoulder(sat(o, 1.08), 0.6)
        },
        Def("cine.desert", "Desert Epic", "Cinematic", Kind.FILM, "Monochromatic amber world: warm, sun-bleached, restrained colour.", 33) { c ->
            val m = luma(c)
            var o = mix(c, doubleArrayOf(m * 1.12, m * 0.96, m * 0.72), 0.55)
            o = curve(o, 0.25)
            range(shoulder(o, 0.65), 0.02, 0.97)
        },
        Def("cine.arctic", "Arctic", "Cinematic", Kind.FILM, "Cold, clean and crisp: blue-white highlights, steel shadows.", 33) { c ->
            var o = gain(c, 0.9, 0.98, 1.12)
            o = sat(o, 0.8)
            o = curve(o, 0.22)
            split(o, doubleArrayOf(-0.01, 0.0, 0.025), doubleArrayOf(-0.01, 0.005, 0.02))
        },
        Def("cine.matrix", "Code Green", "Cinematic", Kind.FILM, "Digital-world green cast with sickly highlights and dense blacks.", 33) { c ->
            var o = gain(c, 0.85, 1.08, 0.82)
            o = sat(o, 0.7)
            o = curve(o, 0.3)
            range(o, 0.0, 0.96)
        },
        Def("cine.faded70s", "Faded 70s", "Cinematic", Kind.FILM, "Aged print: lifted milky blacks, yellow-warm cast, soft colour.", 33) { c ->
            var o = sat(c, 0.75)
            o = gain(o, 1.06, 1.02, 0.86)
            o = curve(o, 0.1)
            range(o, 0.08, 0.93)
        },
        Def("bw.noir", "Noir", "Black & white", Kind.FILM, "Hard-light black and white with a red filter: dark skies, bright skin.", 33) { c ->
            val m = mono(c, doubleArrayOf(0.6, 0.35, 0.05))
            curve(m, 0.45, 0.42)
        },
        Def("bw.silver", "Silver 400", "Black & white", Kind.FILM, "Classic panchromatic stock: rich mid-greys, gentle shoulder.", 33) { c ->
            val m = mono(c, doubleArrayOf(0.3, 0.59, 0.11))
            range(shoulder(curve(m, 0.22), 0.7), 0.02, 0.98)
        },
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
        logDef("log.vlog", "V-Log · V-Gamut", "Panasonic V-Log with V-Gamut primaries.", ::vlog, VGAMUT),
        logDef("log.logc3", "LogC3 · AWG3", "ARRI LogC3 (EI 800) with ARRI Wide Gamut 3.", ::logc3, AWG3),
    )

    val FILM_LUTS: List<Def> get() = FILM
    val LOG_LUTS: List<Def> get() = LOG
    val ALL: List<Def> = FILM + LOG
}
