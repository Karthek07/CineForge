package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.cineforge.app.model.VideoClip
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Auto Grade: what a colourist does, automatically, per shot.
 *  1. Measure each shot (5 frames): brightness range, colour cast (grey world on neutral, non-skin
 *     midtones), saturation, skin, and the kind of scene (day / golden hour / night).
 *  2. Correct it to a clean, neutral base (exposure, white balance, black / white points, contrast) —
 *     every shot lands on the same targets, so cuts match.
 *  3. Put the chosen film style on top, adapted to the scene (night and golden-hour variants).
 *  4. Finish: film highlight roll-off, grain, halation, optional 2.39 bars.
 */
object AutoGrade {
    enum class Scene(val label: String) { DAY("Day"), GOLDEN("Golden hour"), NIGHT("Night") }

    enum class Genre(val label: String, val note: String) {
        BLOCKBUSTER("Blockbuster", "Teal shadows, warm skin, punchy: big studio action."),
        DRAMA("Drama", "Soft, natural, gentle contrast: character and emotion."),
        THRILLER("Thriller", "Cold, green-tinged, hard shadows: tension."),
        ROMANCE("Romance", "Warm, glowing, creamy highlights."),
        SCIFI("Sci-fi", "Clean, cool, crisp: the future."),
        WESTERN("Western", "Golden, dusty, sun-baked."),
        NOIR("Noir", "Black and white, deep contrast."),
        DOCUMENTARY("Documentary", "True to life, just cleaner and more cinematic."),
    }

    class Shot(
        val p1: Float, val p50: Float, val p99: Float, val key: Float,
        val castR: Float, val castG: Float, val castB: Float,
        val chroma: Float, val skin: Float, val scene: Scene,
    )

    // ---------------------------------------------------------------- analysis
    private fun lin(v: Float) = v.coerceIn(0f, 1f).pow(2.2f)
    private fun disp(v: Float) = v.coerceAtLeast(0f).pow(1f / 2.2f)

    fun analyze(ctx: Context, c: VideoClip): Shot? {
        val frames = ArrayList<Bitmap>()
        try {
            if (c.isImage) {
                val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = 16 }
                ctx.contentResolver.openInputStream(Uri.parse(c.uri))?.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }?.let { frames += it }
            } else {
                val r = com.cineforge.app.engine.SafeRetriever()
                try {
                    r.setDataSource(ctx, Uri.parse(c.uri))
                    for (k in 0 until 5) {
                        val t = c.startMs + (c.endMs - c.startMs) * (k * 2 + 1) / 10
                        runCatching { r.getScaledFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 192, 108) }.getOrNull()?.let { frames += it }
                    }
                } finally { runCatching { r.release() } }
            }
        } catch (e: Exception) { com.cineforge.app.CrashLog.log("autograde", e) }
        com.cineforge.app.CrashLog.log("autograde", "${c.name}: ${frames.size} frames read")
        if (frames.isEmpty()) return null
        val hist = IntArray(256)
        var sr = 0.0; var sg = 0.0; var sb = 0.0; var sn = 0L
        var chroma = 0.0; var skin = 0L; var n = 0L
        for (b in frames) {
            val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height); b.recycle()
            for (v in px) {
                val r = ((v shr 16) and 255) / 255f; val g = ((v shr 8) and 255) / 255f; val bl = (v and 255) / 255f
                val y = 0.2126f * r + 0.7152f * g + 0.0722f * bl
                hist[(y * 255f).toInt().coerceIn(0, 255)]++
                n++
                val mx = max(r, max(g, bl)); val mn = min(r, min(g, bl))
                val sat = if (mx > 1e-4f) (mx - mn) / mx else 0f
                chroma += (mx - mn)
                val cb = (bl - y) * 0.564f; val cr = (r - y) * 0.713f
                val isSkin = cr in 0.02f..0.18f && cb in -0.16f..0.0f && y > 0.12f
                if (isSkin) skin++
                // Grey world on neutral-ish midtones (not skin, not strongly coloured, not clipped / crushed).
                if (!isSkin && y in 0.12f..0.88f && sat < 0.18f) { sr += lin(r); sg += lin(g); sb += lin(bl); sn++ }
            }
        }
        fun pct(p: Double): Float { var acc = 0L; val target = (n * p).toLong(); for (i in 0..255) { acc += hist[i]; if (acc >= target) return i / 255f }; return 1f }
        val p1 = pct(0.01); val p50 = pct(0.5); val p99 = pct(0.99)
        // Exposure "key": mean linear light of the middle 90 % (bright skies / dark corners don't dominate).
        var kl = 0.0; var kn = 0L
        val lo = (pct(0.05) * 255).toInt(); val hi = (pct(0.95) * 255).toInt()
        for (i in lo..hi) { kl += hist[i] * lin(i / 255f).toDouble(); kn += hist[i] }
        val key = if (kn > 0) disp((kl / kn).toFloat()) else p50
        // Colour cast only from enough truly neutral pixels (grey world fails on a blue sea or green forest).
        val (cr, cg, cb) = if (sn > n * 0.03) Triple((sr / sn).toFloat(), (sg / sn).toFloat(), (sb / sn).toFloat()) else Triple(1f, 1f, 1f)
        val warm = cr / max(cb, 1e-4f)
        val scene = when {
            p50 < 0.14f || (p50 < 0.2f && p99 < 0.7f) -> Scene.NIGHT
            warm > 1.45f && p50 > 0.18f -> Scene.GOLDEN
            else -> Scene.DAY
        }
        return Shot(p1, p50, p99, key, cr, cg, cb, (chroma / n).toFloat(), skin.toFloat() / n, scene)
    }

    // ---------------------------------------------------------------- grade
    /** Neutral, matched base for a shot: only the corrections. */
    fun correction(s: Shot, hasLogInput: Boolean): GradeParams {
        val target = when (s.scene) { Scene.NIGHT -> 0.3f; Scene.GOLDEN -> 0.42f; Scene.DAY -> 0.43f }
        // Gentle: lift under-exposed shots more than we darken bright ones (high-key skies are meant to be bright).
        val raw = ln(lin(target) / max(lin(s.key), 1e-4f)) / ln(2f) * 0.6f
        // Darken only shots that are really too bright (clipping); backlit / sunset frames stay luminous.
        val ev = if (raw < 0f) (if (s.p99 > 0.985f && s.key > 0.6f) raw.coerceAtLeast(-0.4f) else 0f) else raw.coerceAtMost(1.3f)
        val k = 2f.pow(ev)
        val p1n = disp(lin(s.p1) * k); val p99n = disp(lin(s.p99) * k)
        // White balance: keep golden hour warm (it's the point of it), neutralise the rest.
        val wbAmt = when (s.scene) { Scene.GOLDEN -> 0.2f; Scene.NIGHT -> 0.4f; Scene.DAY -> 0.6f }
        val temp = ((s.castB - s.castR) / (0.2f * max(s.castR + s.castB, 1e-4f)) * wbAmt).coerceIn(-0.4f, 0.4f)
        val tint = ((1f - (s.castR + s.castB) / 2f / max(s.castG, 1e-4f)) / 0.15f * wbAmt * 0.6f).coerceIn(-0.15f, 0.15f)
        var blacks = 0f; var whites = 0f; var contrast = 0f; var highlights = 0f
        if (!hasLogInput) {
            blacks = (-(p1n - 0.025f) / 0.06f * 0.7f).coerceIn(-1f, 0.6f)
            whites = if (p99n < 0.92f) ((0.95f / max(p99n, 0.2f) - 1f) / 0.25f * 0.6f).coerceIn(0f, 1f) else 0f
            if (p99n > 0.985f) highlights = -0.3f
            val spread = p99n - p1n
            contrast = if (spread < 0.75f) ((0.85f / max(spread, 0.3f) - 1f) * 0.45f).coerceIn(0f, 0.35f) else 0f
        }
        val sat = when { s.chroma < 0.07f -> 0.12f; s.chroma > 0.26f -> -0.1f; else -> 0f }
        return GradeParams(exposure = ev, temperature = temp, tint = tint, blacks = blacks, whites = whites, contrast = contrast,
            highlights = highlights, saturation = sat)
    }

    /** The film style (full strength) for a genre and scene. */
    fun look(g: Genre, scene: Scene, finish: Boolean): GradeParams {
        val night = scene == Scene.NIGHT; val gold = scene == Scene.GOLDEN
        var p = when (g) {
            Genre.BLOCKBUSTER -> GradeParams(lutId = "pro.blockbuster", lutAmount = 0.8f, contrast = 0.1f, saturation = 0.05f,
                shadowHue = 0.5f, shadowAmt = 0.18f, highHue = 0.07f, highAmt = 0.1f, halation = 0.05f, bloom = 0.04f, grain = 0.03f, vignette = 0.15f)
            Genre.DRAMA -> GradeParams(lutId = "pro.eterna", lutAmount = 0.75f, contrast = -0.04f, saturation = -0.06f, mist = 0.05f, fade = 0.03f,
                halation = 0.04f, grain = 0.035f, vignette = 0.12f)
            Genre.THRILLER -> GradeParams(lutId = "pro.thriller", lutAmount = 0.8f, contrast = 0.12f, temperature = -0.22f, tint = -0.12f, saturation = -0.25f,
                shadowHue = 0.42f, shadowAmt = 0.12f, grain = 0.05f, grainSize = 2f, vignette = 0.26f, clarity = 0.06f)
            Genre.ROMANCE -> GradeParams(lutId = "film.portra400", lutAmount = 0.8f, contrast = -0.05f, temperature = 0.12f, saturation = 0.04f,
                highHue = 0.08f, highAmt = 0.08f, bloom = 0.08f, mist = 0.08f, halation = 0.06f, grain = 0.03f, vignette = 0.1f)
            Genre.SCIFI -> GradeParams(lutId = "cine.arctic", lutAmount = 0.8f, contrast = 0.1f, temperature = -0.3f, saturation = -0.15f,
                shadowHue = 0.55f, shadowAmt = 0.1f, clarity = 0.08f, bloom = 0.04f, grain = 0.02f, vignette = 0.16f)
            Genre.WESTERN -> GradeParams(lutId = "cine.desert", lutAmount = 0.85f, contrast = 0.12f, temperature = 0.2f, saturation = -0.06f,
                highHue = 0.09f, highAmt = 0.12f, halation = 0.05f, grain = 0.06f, grainSize = 2.1f, vignette = 0.22f)
            Genre.NOIR -> GradeParams(lutId = "film.trix", lutAmount = 1f, contrast = 0.25f, saturation = -1f, grain = 0.08f, grainSize = 2f, vignette = 0.35f, clarity = 0.06f)
            Genre.DOCUMENTARY -> GradeParams(lutId = "film.clean", lutAmount = 0.5f, contrast = 0.03f, saturation = 0.02f, grain = 0.02f, vignette = 0.08f)
        }
        if (night && g != Genre.NOIR) p = p.copy(exposure = p.exposure - 0.15f, temperature = p.temperature - 0.1f, saturation = p.saturation - 0.1f,
            halation = p.halation + 0.05f, bloom = p.bloom + 0.03f)
        if (gold && g != Genre.NOIR) p = p.copy(temperature = p.temperature + 0.05f, halation = p.halation + 0.03f, bloom = p.bloom + 0.02f)
        if (!finish) p = p.copy(grain = 0f, halation = 0f, bloom = 0f, mist = 0f)
        return p.copy(toneMap = 2)
    }

    /** Final grade: corrections + the look at [strength]; keeps the clip's masks and log input. */
    fun combine(corr: GradeParams, look: GradeParams, strength: Float, bars: Boolean, keep: GradeParams?): GradeParams {
        val s = strength.coerceIn(0f, 1f)
        return look.copy(
            exposure = corr.exposure + look.exposure * s,
            temperature = corr.temperature + look.temperature * s,
            tint = corr.tint + look.tint * s,
            contrast = corr.contrast + look.contrast * s,
            blacks = corr.blacks, whites = corr.whites, highlights = corr.highlights,
            saturation = (corr.saturation + look.saturation * s).coerceIn(-1f, 1f),
            lutAmount = look.lutAmount * s,
            shadowAmt = look.shadowAmt * s, highAmt = look.highAmt * s, midAmt = look.midAmt * s,
            grain = look.grain * s, halation = look.halation * s, bloom = look.bloom * s, mist = look.mist * s,
            fade = look.fade * s, vignette = look.vignette * s, clarity = look.clarity * s,
            bars = if (bars) 2.39f else 0f,
            masks = keep?.masks ?: emptyList(),
            inputLut = keep?.inputLut,
        )
    }
}
