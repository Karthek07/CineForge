package com.cineforge.app

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.model.Project
import com.cineforge.app.model.Word
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import kotlin.math.abs

/** v9.6: words, new background, 3D photo, templates, movie sounds, upscale. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class NewTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val problems = ArrayList<String>()
    private fun check(ok: Boolean, what: String) { TestKit.log("${if (ok) "OK  " else "FAIL"} $what"); if (!ok) problems += what }
    private lateinit var vm: EditorViewModel
    private fun done() = assertTrue(problems.joinToString("; "), problems.isEmpty())

    private fun open(vararg u: Uri, aspect: String = Project.ASPECT_16_9) {
        TestKit.main { if (!::vm.isInitialized) vm = EditorViewModel(TestKit.ctx.applicationContext as Application); vm.createProject(u.toList(), aspect) }
        check(TestKit.waitFor(60) { vm.project?.clips?.map { it.uri } == u.map { it.toString() } }, "project open")
    }

    private fun export(name: String): File? = try {
        var comp: androidx.media3.transformer.Composition? = null
        TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
        try { TestKit.export(comp ?: error("no composition"), name, sec = 900, stuckSec = 240) } finally { TestKit.main { vm.testRestorePreview() } }
    } catch (e: Throwable) { check(false, "export $name: ${e.message}"); null }

    private fun f(x: File, ms: Long) = TestKit.frame(Uri.fromFile(x), ms * 1000, 640, 360)
    private fun screen(): Bitmap { for (i in 0 until 25) { ins.uiAutomation.takeScreenshot()?.let { return it }; SystemClock.sleep(800) }; return Bitmap.createBitmap(32, 64, Bitmap.Config.ARGB_8888) }

    @Test
    fun a_words() {
        TestKit.log("== Words ==")
        val one = TestKit.asset("person.mp4")
        open(one)
        val len = TestKit.durationMs(File(one.path!!))
        val ws = listOf("We", "were", "um", "never", "alone", "tonight.").mapIndexed { i, t -> Word(200L + i * 300, 420L + i * 300, t) }
        TestKit.main { vm.testScript(vm.project!!.clips[0].uri, ws); vm.testCaptions(ws, 0, 0xFFD54A) }
        check(TestKit.waitFor(30) { vm.project!!.overlays.any { it.words.isNotEmpty() } }, "captions made")
        export("cap_highlight")?.let { TestKit.show(f(it, 1250), "cap_highlight"); check(TestKit.diff(f(it, 500), f(it, 1250)) > 0.5, "caption changes with the words") }
        for ((i, n) in listOf(1 to "pop", 2 to "box", 3 to "glow")) { TestKit.main { vm.restyleCaptions(i, 0x7CF29C) }; export("cap_$n")?.let { TestKit.show(f(it, 1250), "cap_$n") } }
        var t0 = 0L; TestKit.main { t0 = vm.project!!.totalMs(); vm.cutFillers() }
        TestKit.main { val t = vm.project!!.totalMs(); check(t0 - t in 150..700, "um cut: $t0 → $t (file $len)"); check(vm.said().sumOf { it.words.size } == 3, "words left ${vm.said().sumOf { it.words.size }}") }
        done()
    }

    @Test
    fun b_place() {
        TestKit.log("== New background ==")
        open(TestKit.asset("person.mp4"))
        val plain = export("place_none") ?: return done()
        TestKit.main { vm.setPlace(TestKit.asset("take2.mp4")) }
        check(TestKit.waitFor(60) { vm.placeOverlay != null }, "place added"); TestKit.main { check(vm.project!!.overlays.all { it.layer == 0 }, "at the bottom") }
        export("place_video")?.let { val a = f(it, 700); val b = f(plain, 700); TestKit.show(a, "place_video")
            var corner = 0; var face = 0; for (y in 0 until 40) for (x in 0 until 40) { corner += abs(Color.green(a.getPixel(x + 60, y)) - Color.green(b.getPixel(x + 60, y))); face += abs(Color.green(a.getPixel(290 + x, 170 + y)) - Color.green(b.getPixel(290 + x, 170 + y))) }
            check(corner / 1600 > 12, "the old place is gone (${corner / 1600})"); check(face / 1600 < 60, "the face stays (${face / 1600})") }
        TestKit.main { vm.setPlace(TestKit.asset("scene.png")) }; TestKit.waitFor(20) { vm.placeOverlay?.clip?.isImage == true }
        export("place_photo")?.let { TestKit.show(f(it, 700), "place_photo") }
        TestKit.main { vm.setBackdrop(0) }; TestKit.waitFor(40) { vm.placeOverlay?.clip?.uri?.contains("/b_0_") == true }
        export("place_studio")?.let { TestKit.show(f(it, 700), "place_studio") }
        TestKit.log("     errors: ${TestKit.engineErrors()}"); done()
    }

    @Test
    fun c_photo3d() {
        TestKit.log("== 3D photo ==")
        val r = android.graphics.Bitmap.createBitmap(f(File(TestKit.asset("person.mp4").path!!), 500)); val ph = File(TestKit.ctx.filesDir, "test_p.png"); ph.outputStream().use { r.compress(Bitmap.CompressFormat.PNG, 100, it) }
        for ((n, u) in listOf("person" to Uri.fromFile(ph), "scene" to TestKit.asset("scene.png"))) {
            open(u); val t0 = System.currentTimeMillis()
            TestKit.main { vm.setCam3D(0, 0.8f) }
            check(TestKit.waitFor(400) { vm.project!!.clips[0].cam3d != null }, "$n: scene built in ${(System.currentTimeMillis() - t0) / 1000}s"); TestKit.main { vm.message?.let { TestKit.log("     says $it") } }
            TestKit.log("     " + CrashLog.snapshot().lines().filter { it.contains("photo3d") || it.contains("depth-any") }.takeLast(3).joinToString(" | "))
            export("p3d_$n")?.let { val a = f(it, 100); val b = f(it, TestKit.durationMs(it) - 150); TestKit.show(a, "p3d_${n}_a"); TestKit.show(b, "p3d_${n}_b"); check(TestKit.diff(a, b) > 1.5, "$n: the camera moved (${TestKit.diff(a, b)})") }
            android.graphics.BitmapFactory.decodeFile(File(com.cineforge.app.engine.Photo3D.dir(TestKit.ctx, u.toString()), "behind.jpg").path)?.let { TestKit.show(it, "p3d_${n}_behind") }
        }
        done()
    }

    @Test
    fun d_templates() {
        TestKit.log("== Own templates ==")
        open(TestKit.asset("take1.mp4"), TestKit.asset("person.mp4"))
        TestKit.main { val p = vm.project!!; vm.applyEdit(p.copy(clips = p.clips.mapIndexed { i, c -> if (i == 0) c.copy(startMs = 0, endMs = 1200) else c.copy(endMs = 900) }, audio = listOf(com.cineforge.app.model.AudioClip(uri = TestKit.asset("music.m4a").toString(), name = "Score", sourceDurationMs = 4000, endMs = 2000)),
            transitions = listOf(com.cineforge.app.model.Transition(p.clips[1].id, "dissolve")))); vm.saveAsTemplate("Mine test") }
        check(TestKit.waitFor(60) { vm.myTemplates.any { it.name == "Mine test" } }, "template saved"); var old = ""; var id = ""; TestKit.main { old = vm.project!!.id; id = vm.myTemplates.first { it.name == "Mine test" }.id; vm.useTemplate(id, listOf(TestKit.asset("take2.mp4"), TestKit.asset("scene.png"))) }
        check(TestKit.waitFor(60) { vm.project?.id != old && vm.project?.clips?.size == 2 }, "new project from it")
        TestKit.main { val q = vm.project!!; check(q.totalMs() in 2080..2120 && q.clips[1].isImage && q.transitions.single().clipId == q.clips[1].id && q.audio.single().uri.contains("mytemplates"), "timing, transition and music kept: ${q.totalMs()} ${q.clips.map { it.name }} ${q.transitions.size} ${q.audio.size}") }
        export("template")?.let { TestKit.show(f(it, 400), "template_a"); TestKit.show(f(it, 1800), "template_b") }
        TestKit.main { vm.deleteTemplate(id) }; done()
    }

    @Test
    fun e_sounds() {
        TestKit.log("== Movie sounds ==")
        open(TestKit.asset("scene.png"), TestKit.asset("take1.mp4"))
        TestKit.main { vm.suggestSounds() }
        check(TestKit.waitFor(200) { vm.soundCues != null }, "film watched"); TestKit.main { TestKit.log("     cues: ${vm.soundCues?.joinToString { "${it.name} ${it.atMs}+${it.lenMs} ${it.on}" }} says ${vm.message}") }
        TestKit.main { vm.testCues(listOf(com.cineforge.app.engine.MovieSounds.Cue(kind = com.cineforge.app.engine.MovieSounds.Kind.BED, name = "Waves", query = "", synth = "ocean", atMs = 0, lenMs = 3000, volume = 0.5f),
            com.cineforge.app.engine.MovieSounds.Cue(kind = com.cineforge.app.engine.MovieSounds.Kind.STEPS, name = "Footsteps", query = "", synth = "hard", atMs = 500, lenMs = 2000, volume = 0.5f, times = listOf(100, 600, 1100, 1600)))); vm.addCues() }
        check(TestKit.waitFor(120) { vm.filmSounds == 2 }, "sounds added"); export("sounds")?.let { val s = com.cineforge.app.engine.AudioLab.decode(TestKit.ctx, Uri.fromFile(it).toString()); check(s != null && s.l.maxOf { v -> abs(v) } > 0.02f, "they are heard") }
        done()
    }

    /** The film of e through the app's own Export, without and with the added sounds. */
    @Test
    fun e_soundsReal() {
        TestKit.log("== Movie sounds, the app's own export ==")
        open(TestKit.asset("scene.png"), TestKit.asset("take1.mp4"))
        fun real(n: String) {
            TestKit.main { vm.clearMessage(); vm.exportAuto = false; vm.exportShortSide = 720; vm.exportH264 = true; vm.export() }
            check(TestKit.waitFor(20) { vm.exporting }, "$n: export runs"); check(TestKit.waitFor(700) { !vm.exporting }, "$n: export ends"); TestKit.main { TestKit.log("     $n says ${vm.message}") }
            CrashLog.snapshot().lines().filter { it.contains("[export") || it.contains("Caused by") }.takeLast(10).forEach { TestKit.log("     $n $it".take(300)) }
            TestKit.main { check(vm.message?.contains("fail", true) != true && vm.message?.contains("couldn't", true) != true, "$n: finished without an error") }
            SystemClock.sleep(3000)
        }
        real("plain")
        TestKit.main { vm.testCues(listOf(com.cineforge.app.engine.MovieSounds.Cue(kind = com.cineforge.app.engine.MovieSounds.Kind.BED, name = "Waves", query = "", synth = "ocean", atMs = 0, lenMs = 3000, volume = 0.5f),
            com.cineforge.app.engine.MovieSounds.Cue(kind = com.cineforge.app.engine.MovieSounds.Kind.STEPS, name = "Footsteps", query = "", synth = "hard", atMs = 500, lenMs = 2000, volume = 0.5f, times = listOf(100, 600, 1100, 1600)))); vm.addCues() }
        check(TestKit.waitFor(120) { vm.filmSounds == 2 }, "sounds added"); real("sounds")
        done()
    }

    @Test
    fun f_upscale() {
        TestKit.log("== AI upscale ==")
        val u = TestKit.asset("person.mp4"); open(u)
        TestKit.main { val p = vm.project!!; vm.applyEdit(p.copy(clips = p.clips.map { it.copy(startMs = 300, endMs = 600) })); vm.upscaleVideo(false) }
        check(TestKit.waitFor(1500) { vm.upscaleBusy == null }, "finished"); var c = ""; TestKit.main { c = vm.project!!.clips[0].let { "${it.width}x${it.height} ${it.uri} ${it.lengthMs}" }; vm.message?.let { TestKit.log("     says $it") } }
        check(c.startsWith("2560x1440") && c.contains("/up_"), "bigger clip: $c")
        val n = Uri.parse(c.split(" ")[1]); val a = TestKit.frame(u, 450_000, 2560, 1440); val b = TestKit.frame(n, 150_000, 2560, 1440)
        fun cr(x: Bitmap) = Bitmap.createBitmap(x, 900, 300, 560, 420)
        TestKit.show(cr(a), "up_before"); TestKit.show(cr(b), "up_after"); val df = TestKit.diff(a, b); check(df < 14.0, "same picture ($df)")
        done()
    }

    /** The pictures drawn onto a carrier look, move and sound like the clips themselves (in standard video: the emulator has no HDR). */
    @Test
    fun g_carrier() {
        TestKit.log("== HDR mix, the carrier ==")
        open(TestKit.asset("take1.mp4"), TestKit.asset("scene.png"), TestKit.asset("person.mp4"))
        TestKit.main { val p = vm.project!!; vm.applyEdit(p.copy(clips = p.clips.mapIndexed { i, c -> when (i) { 0 -> c.copy(startMs = 400, endMs = 2000, speed = 0.8f, smoothSlowMo = false); 1 -> c.copy(endMs = 700); else -> c } })) }
        SystemClock.sleep(6000)
        val a = export("carrier_no") ?: return done()
        com.cineforge.app.engine.HdrMix.testCarrier = TestKit.asset("black_sdr.mp4").toString()
        val b = try { export("carrier_yes") } finally { com.cineforge.app.engine.HdrMix.testCarrier = null } ?: return done()
        check(abs(TestKit.durationMs(a) - TestKit.durationMs(b)) < 120, "same length ${TestKit.durationMs(a)} ${TestKit.durationMs(b)}")
        for (t in listOf(300L, 1500L, 2300L, 3300L)) { val d = TestKit.diff(f(a, t), f(b, t)); check(d < 6, "same picture at $t ms ($d)") }
        TestKit.show(f(b, 1500), "carrier"); TestKit.show(f(b, 3300), "carrier3"); TestKit.show(f(a, 3300), "carrier3a")
        CrashLog.snapshot().lines().filter { it.contains("hdr-mix") || it.contains("second-picture") }.takeLast(6).forEach { TestKit.log("     $it") }
        val sa = com.cineforge.app.engine.AudioLab.decode(TestKit.ctx, Uri.fromFile(a).toString()); val sb = com.cineforge.app.engine.AudioLab.decode(TestKit.ctx, Uri.fromFile(b).toString())
        fun rms(s: com.cineforge.app.engine.AudioLab.Stereo?) = kotlin.math.sqrt((s?.l?.sumOf { (it * it).toDouble() } ?: 0.0) / (s?.size ?: 1).coerceAtLeast(1))
        check(abs(rms(sa) - rms(sb)) < 0.02, "same sound ${rms(sa)} ${rms(sb)}")
        done()
    }

    /** The app's own export: the first try is taken for stuck, the second must finish. */
    @Test
    fun h_restart() {
        TestKit.log("== Export starts again ==")
        open(TestKit.asset("person.mp4"))
        TestKit.main { vm.testStall = true; vm.exportAuto = false; vm.exportShortSide = 720; vm.exportH264 = true; vm.export() }
        check(TestKit.waitFor(20) { vm.exporting }, "export runs"); check(TestKit.waitFor(500) { !vm.exporting }, "export ends")
        val log = CrashLog.snapshot().lines().filter { it.contains("[export") }; log.takeLast(8).forEach { TestKit.log("     $it") }
        check(log.any { it.contains("starting again (1)") }, "it started again"); TestKit.main { TestKit.log("     says ${vm.message}"); check(vm.message?.contains("fail", true) != true, "and finished") }
        done()
    }

    /** The same shot as in g, but first on the timeline. */
    @Test
    fun i_carrierFirst() {
        TestKit.log("== HDR mix, other order ==")
        open(TestKit.asset("person.mp4"), TestKit.asset("take1.mp4")); SystemClock.sleep(6000)
        com.cineforge.app.engine.HdrMix.testCarrier = TestKit.asset("black_sdr.mp4").toString()
        val b = try { export("carrier_first") } finally { com.cineforge.app.engine.HdrMix.testCarrier = null } ?: return done()
        TestKit.show(f(b, 700), "first_a"); TestKit.show(f(b, 2300), "first_b")
        for (t in listOf(700L, 2300L)) { val p = f(b, t); var s = 0; for (x in 0 until 640 step 8) for (y in 0 until 360 step 8) s += Color.green(p.getPixel(x, y)); check(s / 3600 > 25, "picture at $t (${s / 3600})") }
        done()
    }

    @Test
    fun z_screens() {
        TestKit.log("== Screens ==")
        val one = TestKit.asset("person.mp4")
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(one), Project.ASPECT_16_9) }
        check(TestKit.waitFor(60) { vm.project?.clips?.size == 1 }, "project open")
        val text = "We were never alone out there and I knew it the moment the lights went out over the valley that night."
        TestKit.main { vm.testScript(vm.project!!.clips[0].uri, text.split(" ").mapIndexed { i, w -> Word(100L + i * 150, 230L + i * 150, w) }); vm.setScript(text) }
        for (t in com.cineforge.app.ui.Tool.entries.filter { it.name in setOf("SCRIPT", "CAPTIONS", "VOICE", "PLACE", "PHOTO3D", "MOVIESOUND") }) {
            TestKit.main { vm.testTool = t.name }; SystemClock.sleep(3500); TestKit.show(screen(), "tool_${t.name}", 420)
        }
        TestKit.main { vm.closeProject(); act.finish() }
        done()
    }
}
