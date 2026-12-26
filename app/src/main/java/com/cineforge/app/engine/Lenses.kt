package com.cineforge.app.engine

/**
 * Hollywood lens profiles. Each one is the character of a real cinema lens family, built from the
 * engine's lens tools: geometry (distortion), edge softness, the shape of out-of-focus blur (oval for
 * anamorphic), focus breathing, and how it renders light (flare colour, streaks, glow, fringing, falloff).
 */
object Lenses {
    data class Lens(
        val k1: Float = 0f, val k2: Float = 0f,   // distortion (k1 > 0 barrel, k2 < 0 with it = mustache)
        val soft: Float = 0f,                      // edge softness 0..1
        val oval: Float = 1f,                      // out-of-focus blur: >1 = tall ovals (anamorphic)
        val breath: Float = 0f,                    // focus breathing on a rack focus
        val streaks: Float = 0f, val streakTint: Float = -1f,  // automatic light streaks and their colour (-1 = keep)
        val glow: Float = 0f,                      // diffusion (mist)
        val halation: Float = 0f,
        val fringe: Float = 0f,                    // chromatic aberration
        val falloff: Float = 0f,                   // vignette
        val warmth: Float = 0f,                    // the lens' colour cast
        val contrast: Float = 0f,                  // micro contrast (+ crisp, - vintage veil)
        val bars: Float = 0f,                      // anamorphic: 2.39 frame if none is set
    )

    data class Info(val id: Int, val name: String, val note: String)

    val ALL = listOf(
        Info(0, "None", "Your camera's own lens."),
        Info(1, "Panavision anamorphic", "Blue horizontal streaks, tall oval bokeh, gentle mustache distortion, soft edges, 2.39 frame. Star Wars, Tarantino."),
        Info(2, "Cooke S4", "The \"Cooke look\": warm, creamy, kind to skin, soft roll-off into blur. Period dramas, The Crown."),
        Info(3, "Vintage K35", "1970s glass: glow around highlights, warm veiling flare, fringing, heavy falloff. Taxi Driver, Stranger Things."),
        Info(4, "Zeiss Master Prime", "Modern and clinical: crisp, no distortion, neutral colour. Fincher, Villeneuve."),
        Info(5, "Helios vintage", "Soviet swirl-era character: strong falloff, glowing highlights, soft busy edges."),
    )

    fun of(type: Int, amt: Float): Lens {
        val a = amt.coerceIn(0f, 1.5f)
        val l = when (type) {
            1 -> Lens(k1 = 0.06f, k2 = -0.03f, soft = 0.55f, oval = 2.0f, breath = 0.03f, streaks = 0.45f, streakTint = 0f,
                fringe = 0.18f, falloff = 0.28f, contrast = -0.02f, bars = 2.39f)
            2 -> Lens(k1 = 0.015f, soft = 0.25f, breath = 0.02f, glow = 0.08f, halation = 0.06f, falloff = 0.18f, warmth = 0.06f, contrast = -0.04f, streakTint = 1f)
            3 -> Lens(k1 = 0.03f, soft = 0.5f, breath = 0.04f, glow = 0.3f, halation = 0.22f, fringe = 0.35f, falloff = 0.42f, warmth = 0.1f, contrast = -0.1f, streakTint = 1f)
            4 -> Lens(contrast = 0.06f)
            5 -> Lens(k1 = 0.02f, soft = 0.8f, breath = 0.05f, glow = 0.18f, halation = 0.1f, fringe = 0.25f, falloff = 0.55f, warmth = 0.04f, contrast = -0.06f)
            else -> return Lens()
        }
        return Lens(
            l.k1 * a, l.k2 * a, (l.soft * a).coerceAtMost(1f), 1f + (l.oval - 1f) * a.coerceAtMost(1f), l.breath * a,
            l.streaks * a, l.streakTint, l.glow * a, l.halation * a, l.fringe * a, l.falloff * a, l.warmth * a, l.contrast * a, l.bars,
        )
    }

    /** The grade as this lens renders it (never stored: the user's own values stay untouched). */
    fun apply(p: GradeParams, l: Lens): GradeParams {
        if (l == Lens()) return p
        return p.copy(
            lightStreaks = maxOf(p.lightStreaks, l.streaks),
            anaTint = if (l.streakTint >= 0f) l.streakTint else p.anaTint,
            mist = maxOf(p.mist, l.glow),
            halation = maxOf(p.halation, l.halation),
            chromatic = maxOf(p.chromatic, l.fringe),
            vignette = maxOf(p.vignette, l.falloff),
            temperature = (p.temperature + l.warmth).coerceIn(-1f, 1f),
            clarity = (p.clarity + l.contrast).coerceIn(-1f, 1f),
            bars = if (p.bars == 0f && l.bars > 0f) l.bars else p.bars,
        )
    }
}
