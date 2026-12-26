package com.cineforge.app

import android.app.Application
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cineforge.app.model.PowerEvent
import com.cineforge.app.model.Project
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Superpowers and genre trailers through the real view model, exported and compared. */
@RunWith(AndroidJUnit4::class)
class PowersTest {
    private lateinit var vm: EditorViewModel
    private val failures = ArrayList<String>()

    private fun step(name: String, wait: Int, busy: () -> Boolean, check: () -> String?, action: () -> Unit) {
        var thrown: Throwable? = null
        TestKit.main { vm.testClearMessage(); try { action() } catch (e: Throwable) { thrown = e } }
        if (thrown != null) { failures.add("$name: threw $thrown"); TestKit.log("ERR  $name: $thrown"); return }
        Thread.sleep(300)
        if (!TestKit.waitFor(wait) { !busy() }) { failures.add("$name: still busy after ${wait}s"); TestKit.log("FAIL $name: timed out"); return }
        var msg: String? = null; var problem: String? = null
        TestKit.main { msg = vm.message; problem = runCatching(check).getOrElse { "check threw $it" } }
        val bad = problem ?: msg?.takeIf { it.startsWith("Couldn't") || it.contains("didn't", true) }
        if (bad != null) { failures.add("$name: $bad (message: $msg)"); TestKit.log("FAIL $name: $bad (message: $msg)") }
        else TestKit.log("OK   $name — $msg")
    }

    @Test
    fun powersAndTrailers() {
        val u1 = TestKit.asset("take1.mp4"); val u2 = TestKit.asset("take2.mp4")
        TestKit.main { vm = EditorViewModel(TestKit.ctx.applicationContext as Application) }
        TestKit.log("== Powers ==")
        TestKit.main { vm.createProject(listOf(u1, u2), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 2 })
        val busy = { vm.powerBusy != null }
        fun events() = vm.project!!.clips[0].powers?.events?.size ?: 0
        step("remove (clean background)", 400, busy, { if (vm.project!!.clips[0].powers?.plate?.let { File(it).length() > 1000 } != true) "no clean plate" else null }) {
            vm.testSetPosition(200L); vm.addPower(PowerEvent.REMOVE)
        }
        step("portal", 60, busy, { if (events() < 2) "portal not added" else null }) { vm.testSetPosition(500L); vm.addPower(PowerEvent.PORTAL, 0, 1, 30f, 1f, 0.35f) }
        step("teleport out", 60, busy, { if (events() < 3) "teleport not added" else null }) { vm.testSetPosition(2500L); vm.addPower(PowerEvent.TELEPORT, 0, 0) }
        step("speed trails", 60, busy, { if (events() < 4) "trails not added" else null }) { vm.testSetPosition(1000L); vm.addPower(PowerEvent.TRAILS, 1, 0, 2f) }
        step("cloak shimmer", 60, busy, { if (events() < 5) "cloak not added" else null }) { vm.testSetPosition(1200L); vm.addPower(PowerEvent.CLOAK, 1, 4, 1f) }
        try {
            var comp: androidx.media3.transformer.Composition? = null
            TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
            val f = try { TestKit.export(comp ?: error("no composition"), "powers") } finally { TestKit.main { vm.testRestorePreview() } }
            for (us in longArrayOf(1_500_000L, 2_520_000L)) {
                val a = TestKit.frame(u1, us); val b = TestKit.frame(Uri.fromFile(f), us)
                TestKit.save(b, "powers_${us / 1000}")
                val d = TestKit.diff(a, b)
                if (d < 1.0) failures.add("powers export at ${us / 1000} ms looks like the source ($d)")
                TestKit.log("${if (d >= 1.0) "OK  " else "FAIL"} export powers @${us / 1000}ms: change=${"%.2f".format(d)}")
            }
        } catch (e: Throwable) { failures.add("powers export: ${e.message}"); TestKit.log("ERR  export powers: ${e.message}") }
        step("undo last power", 10, { false }, { if (events() != 4) "undo didn't remove one" else null }) { vm.testSetPosition(200L); vm.undoLastPower() }

        // Cinema quality + segment anything on a tapped object (a building in the test scene).
        TestKit.log("models: matting=${com.cineforge.app.engine.Matting.available(TestKit.ctx)} sam=${com.cineforge.app.engine.Sam.available(TestKit.ctx)}")
        step("cinema quality on", 10, { false }, { if (vm.project!!.cinemaFx != true) "not on" else null }) { vm.setCinemaFx(true) }
        step("tap an object + vanish (segment anything)", 900, busy, {
            val pw = vm.project!!.clips[0].powers
            if (pw?.target != 2 || pw.track == null || pw.plate == null) "object not followed / no plate (target=${pw?.target} track=${pw?.track} plate=${pw?.plate})" else null
        }) { vm.powerTarget = 2; vm.pickPoint = "power"; vm.placePoint(0.13f, 0.42f); vm.testSetPosition(300L); vm.addPower(PowerEvent.CLOAK, 0, 1, 1f) }
        try {
            val t0 = System.currentTimeMillis()
            var comp: androidx.media3.transformer.Composition? = null
            TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
            val f = try { TestKit.export(comp ?: error("no composition"), "powers_cinema") } finally { TestKit.main { vm.testRestorePreview() } }
            val a = TestKit.frame(u1, 2_000_000L); val b = TestKit.frame(Uri.fromFile(f), 2_000_000L)
            TestKit.save(b, "powers_cinema_2000")
            val d = TestKit.diff(a, b)
            if (d < 1.0) failures.add("cinema export looks like the source ($d)")
            TestKit.log("${if (d >= 1.0) "OK  " else "FAIL"} export powers cinema: change=${"%.2f".format(d)} in ${(System.currentTimeMillis() - t0) / 1000}s")
        } catch (e: Throwable) { failures.add("cinema export: ${e.message}"); TestKit.log("ERR  export powers cinema: ${e.message}") }

        // New powers: freeze the world, dust, clones; locked to the scene; touch-up brush.
        step("lock to the scene", 300, busy, { if (vm.project!!.clips[0].powers?.lock != true || vm.project!!.clips[0].powers?.cam == null) "not locked / no camera track" else null }) {
            vm.testSetPosition(500L); vm.lockToScene(true)
        }
        step("portal locked to the scene", 60, busy, { if (vm.project!!.clips[0].powers?.events?.lastOrNull()?.f0 != true) "portal not in scene coordinates" else null }) {
            vm.testSetPosition(600L); vm.addPower(PowerEvent.PORTAL, 0, 1, 30f, 1f, 0.3f)
        }
        step("freeze the world", 120, busy, { if (vm.project!!.clips[0].powers?.events?.lastOrNull()?.let { it.kind == PowerEvent.FREEZE && it.image != null && it.image2 != null } != true) "no frozen frame" else null }) {
            vm.testSetPosition(1800L); vm.addPower(PowerEvent.FREEZE, 0, 0, 1.5f)
        }
        step("disintegrate to dust", 60, busy, { if (vm.project!!.clips[0].powers?.events?.lastOrNull()?.kind != PowerEvent.DUST) "dust not added" else null }) {
            vm.testSetPosition(3000L); vm.addPower(PowerEvent.DUST, 0, 0, 1f)
        }
        step("clone army", 60, busy, { if (vm.project!!.clips[0].powers?.events?.lastOrNull()?.kind != PowerEvent.CLONES) "clones not added" else null }) {
            vm.testSetPosition(200L); vm.addPower(PowerEvent.CLONES, 0, 0, 3f, 1f, 4f)
        }
        step("touch-up brush", 10, { false }, { if (vm.project!!.clips[0].powers?.fixes?.isNotEmpty() != true) "no touch-up saved" else null }) {
            vm.testSetPosition(1000L); vm.setShowSelection(true)
            vm.fixAdd = true; vm.fixStrokes.add(floatArrayOf(0.5f, 0.5f, 0.05f)); vm.fixStrokes.add(floatArrayOf(0.52f, 0.5f, 0.05f)); vm.saveFix(2f)
            vm.setShowSelection(false)
        }
        try {
            var comp: androidx.media3.transformer.Composition? = null
            TestKit.main { vm.setCinemaFx(false); vm.testReleasePreview(); comp = vm.testComposition(360) }
            val f = try { TestKit.export(comp ?: error("no composition"), "powers2") } finally { TestKit.main { vm.testRestorePreview() } }
            for (us in longArrayOf(1_000_000L, 2_200_000L, 3_500_000L)) {
                val a = TestKit.frame(u1, us); val b = TestKit.frame(Uri.fromFile(f), us)
                TestKit.save(b, "powers2_${us / 1000}")
                val d = TestKit.diff(a, b)
                if (d < 1.0) failures.add("powers2 export at ${us / 1000} ms looks like the source ($d)")
                TestKit.log("${if (d >= 1.0) "OK  " else "FAIL"} export powers2 @${us / 1000}ms: change=${"%.2f".format(d)}")
            }
        } catch (e: Throwable) { failures.add("powers2 export: ${e.message}"); TestKit.log("ERR  export powers2: ${e.message}") }

        // Auto captions on synthetic speech ("hello world, this is a test of automatic captions").
        runCatching { TestKit.ctx.assets.open("speech.mp4").close() }.onSuccess {
            val sp = TestKit.asset("speech.mp4")
            step("speech model download", 600, { vm.captionBusy != null }, { if (!vm.captionsReady) "model not ready" else null }) { vm.downloadCaptionModel() }
            if (vm.captionsReady) {
                val segs = com.cineforge.app.engine.Captions.transcribe(TestKit.ctx, sp.toString(), 0L, 6000L, "en", {})
                val txt = segs.joinToString(" | ") { "${it.startMs}-${it.endMs}: ${it.text}" }
                TestKit.log("captions: $txt")
                val low = txt.lowercase()
                if (!(low.contains("hello") || low.contains("test") || low.contains("caption"))) failures.add("captions don't match the speech: $txt")
                TestKit.main { vm.createProject(listOf(sp), Project.ASPECT_16_9) }
                TestKit.waitFor(60) { vm.project?.clips?.size == 1 && vm.project?.clips?.first()?.uri == sp.toString() }
                step("make captions", 600, { vm.captionBusy != null }, { if (vm.captionCount == 0) "no captions added" else null }) { vm.makeCaptions("en", "bold") }
            }
        }.onFailure { TestKit.log("(no speech asset: captions not tested)") }

        // Genre trailer (needs more footage than two 4 s takes: add copies).
        TestKit.main { vm.addClips(listOf(u1, u2, u1, u2, u1, u2)) }
        TestKit.waitFor(60) { vm.project!!.clips.size >= 8 }
        val before = vm.project!!.id
        step("action trailer", 300, { vm.trailerBusy != null }, { if (vm.project!!.id == before) "no trailer project" else null }) { vm.buildTrailer("TEST FILM", emptyList(), "", 30, 0) }
        TestKit.log(if (failures.isEmpty()) "== powers: all OK ==" else "== powers: ${failures.size} problem(s) ==")
        failures.forEach { TestKit.log("PROBLEM: $it") }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
