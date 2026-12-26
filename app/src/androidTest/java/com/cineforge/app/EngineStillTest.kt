package com.cineforge.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cineforge.app.engine.GradeParams
import com.cineforge.app.engine.ParamsHolder
import com.cineforge.app.engine.PhotoRenderer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every grade / look / VFX feature through the real effects engine (Kotlin + the GPU shader) on an
 * Android GPU: each must change the picture, without engine errors. Pictures are saved for review.
 */
@RunWith(AndroidJUnit4::class)
class EngineStillTest {

    private val cases: List<Pair<String, GradeParams>> = listOf(
        "exposure" to GradeParams(exposure = 1f),
        "contrast" to GradeParams(contrast = 0.6f),
        "highlights_shadows" to GradeParams(highlights = -0.8f, shadows = 0.8f),
        "whites_blacks" to GradeParams(whites = 0.6f, blacks = -0.6f),
        "temperature_tint" to GradeParams(temperature = 0.8f, tint = 0.6f),
        "saturation_bw" to GradeParams(saturation = -1f),
        "vibrance" to GradeParams(vibrance = 1f),
        "wheels" to GradeParams(shadowAmt = 0.8f, midAmt = 0.6f, highAmt = 0.8f),
        "look_teal_orange" to GradeParams(look = 1),
        "look_noir" to GradeParams(look = 6),
        "lut_k2383" to GradeParams(lutId = "film.k2383"),
        "lut_portra" to GradeParams(lutId = "film.portra400"),
        "grain" to GradeParams(grain = 1f),
        "halation" to GradeParams(halation = 1f),
        "bloom" to GradeParams(bloom = 1f),
        "mist" to GradeParams(mist = 1f),
        "fade" to GradeParams(fade = 1f),
        "vignette" to GradeParams(vignette = 1f),
        "anamorphic_flare" to GradeParams(anamorphic = 1f),
        "light_streaks" to GradeParams(lightStreaks = 1f, exposure = 1.5f),
        "sharpen" to GradeParams(sharpen = 1f),
        "clarity" to GradeParams(clarity = 1f),
        "chromatic" to GradeParams(chromatic = 1f),
        "bars_239" to GradeParams(bars = 2.39f),
        "primaries" to GradeParams(lift = listOf(0.1f, 0f, -0.1f, 0f), gain = listOf(0f, 0f, 0f, 0.3f)),
        "printer_lights" to GradeParams(printer = listOf(6f, 0f, -6f)),
        "lum_sat" to GradeParams(lumSat = listOf(-1f, -1f, 0f, 1f, 1f)),
        "hsl" to GradeParams(hslHue = List(8) { 0.5f }, hslSat = List(8) { -0.5f }),
        "rain" to GradeParams(rain = 1f),
        "snow" to GradeParams(snow = 1f),
        "dust" to GradeParams(dust = 1f),
        "embers" to GradeParams(embers = 1f),
        "fog" to GradeParams(fog = 1f),
        "leak" to GradeParams(leak = 1f),
        "sky_golden" to GradeParams(skyType = 1),
        "depth_fog" to GradeParams(depthFog = 1f),
        "depth_blur" to GradeParams(depthBlur = 1f, depthFocus = 0.9f),
        "parallax" to GradeParams(parX = 2f),
        "dolly" to GradeParams(dolly = 1f),
        "tone_aces" to GradeParams(toneMap = 1, exposure = 1f),
        "relight" to GradeParams(relight = 1f, rimLight = 1f),
        "skin" to GradeParams(skinSmooth = 1f, skinEven = 1f),
        "rack_focus" to GradeParams(rackAx = 0.3f, rackAy = 0.5f, rackBx = 0.7f, rackBy = 0.5f, rackT = 0.5f, depthBlur = 0.8f),
        "vertigo_in" to GradeParams(vertigo = -1f, vertMax = -1f),
        "vertigo_out" to GradeParams(vertigo = 1f, vertMax = 1f),
        "day_for_night" to GradeParams(night = 1f),
        "god_rays" to GradeParams(rays = 1f, exposure = 1f),
        "split_diopter" to GradeParams(diopter = true, rackAx = 0.25f, rackAy = 0.5f, rackBx = 0.75f, rackBy = 0.5f, depthBlur = 0.8f),
        "storm" to GradeParams(storm = 1f),
        "lightning" to GradeParams(storm = 0.5f, lightning = 1f),
        "haze" to GradeParams(haze = 1f, neon = 1f),
        "lens_rain" to GradeParams(lensRain = 1f),
        "shake" to GradeParams(shake = 1.5f, shakeType = 2),
        "film_gate_s8" to GradeParams(filmGate = 3),
        "film_damage" to GradeParams(filmDamage = 1f),
        "film_burn" to GradeParams(filmBurn = 0.7f),
        "bars_slide_half" to GradeParams(bars = 2.39f, barsAmt = 0.5f),
        "tilt_shift" to GradeParams(tilt = 1f),
        "vfx_fire" to GradeParams(vfxType = 1, vfxY = 0.8f, vfxSize = 0.6f),
        "vfx_sparks" to GradeParams(vfxType = 2, vfxY = 0.8f, vfxSize = 0.6f),
        "vfx_smoke" to GradeParams(vfxType = 3, vfxY = 0.8f, vfxSize = 0.6f),
        "vfx_muzzle" to GradeParams(vfxType = 4, vfxY = 0.5f, vfxSize = 0.4f),
        "vfx_explosion" to GradeParams(vfx2Type = 5, vfx2Amt = 0.15f, vfx2Y = 0.6f, vfx2Size = 0.5f),
    ) + (1..5).map { "pov_$it" to GradeParams(pov = it) } +
        (0..5).map { "flare_type_$it" to GradeParams(anamorphic = 1f, flareType = it, flareX = 0.6f, flareY = 0.3f) } +
        (1..5).map { "lens_$it" to GradeParams(lensType = it, lensAmt = 1.5f) } +
        listOf("flare_follow" to GradeParams(anamorphic = 1f, flareFollow = true))

    @Test
    fun everyFeatureChangesThePicture() = runBlocking {
        // The app loads its film LUTs when the editor opens; do the same here.
        com.cineforge.app.engine.LutLibrary.assets = TestKit.ctx.assets
        val src = TestKit.frame(TestKit.asset("take1.mp4"), 1_000_000, 640, 360)
        TestKit.save(src, "still_source")
        val failures = ArrayList<String>()
        TestKit.log("== Engine stills: ${cases.size} features ==")
        for ((name, g) in cases) {
            val res = runCatching {
                withContext(PhotoRenderer.dispatcher) {
                    val h = ParamsHolder().also { it.params = g; it.appContext = TestKit.ctx.applicationContext; it.realtime = false }
                    PhotoRenderer.renderBlocking(h, "still_$name", src, 640)
                }
            }
            res.onSuccess { out ->
                val d = TestKit.diff(src, out)
                TestKit.save(out, "still_$name")
                // Subtle by design (fine detail, sparse particles, skin only, a clean modern lens).
                val subtle = setOf("sharpen", "skin", "dust", "embers", "film_damage", "light_streaks", "lens_4", "vfx_sparks", "rain", "snow", "lens_rain", "vfx_muzzle")
                val ok = d > (if (name in subtle) 0.12 else 0.8)
                if (!ok) failures.add("$name (change ${"%.2f".format(d)})")
                val px = IntArray(out.width * out.height); out.getPixels(px, 0, out.width, 0, 0, out.width, out.height)
                val mean = px.sumOf { ((it shr 16 and 255) + (it shr 8 and 255) + (it and 255)).toLong() } / (px.size * 3.0)
                // A black or white frame is a broken render, whatever the change says.
                val broken = mean < 3.0 || mean > 252.0
                if (broken) failures.add("$name (blank frame, mean ${"%.1f".format(mean)})")
                TestKit.log("${if (ok && !broken) "OK  " else "FAIL"} still $name change=${"%.2f".format(d)} mean=${"%.1f".format(mean)}")
            }.onFailure { e ->
                failures.add("$name: ${e.javaClass.simpleName} ${e.message}")
                TestKit.log("ERR  still $name: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        TestKit.log("engine log: ${TestKit.engineErrors()}")
        assertTrue("Features that did not change the picture: $failures", failures.isEmpty())
    }

    @Test
    fun selfTestPasses() = runBlocking {
        val r = PhotoRenderer.selfTest(TestKit.ctx)
        r.lines().forEach { TestKit.log("selftest: $it") }
        assertTrue(r, !r.contains("FAIL") && !r.contains("ERR"))
    }
}
