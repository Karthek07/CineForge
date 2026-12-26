package com.cineforge.app

import android.app.Application
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cineforge.app.engine.AudioLab
import com.cineforge.app.engine.GradeParams
import com.cineforge.app.model.AudioClip
import com.cineforge.app.model.Project
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The app as you use it: a real editor (EditorViewModel) with two clips and music, every one-tap
 * feature pressed in turn, then real exports; each exported frame is compared with the source.
 */
@RunWith(AndroidJUnit4::class)
class WorkflowTest {
    private lateinit var vm: EditorViewModel
    private val failures = ArrayList<String>()

    private fun step(name: String, wait: Int = 60, busy: () -> Boolean = { false }, check: () -> String? = { null }, action: () -> Unit) {
        var thrown: Throwable? = null
        TestKit.main { vm.testClearMessage(); try { action() } catch (e: Throwable) { thrown = e } }
        if (thrown != null) { failures.add("$name: threw ${thrown!!.javaClass.simpleName} ${thrown!!.message}"); TestKit.log("ERR  $name: $thrown"); return }
        Thread.sleep(300)
        if (!TestKit.waitFor(wait) { !busy() }) { failures.add("$name: still busy after ${wait}s"); TestKit.log("FAIL $name: timed out"); return }
        var msg: String? = null; var problem: String? = null
        TestKit.main { msg = vm.message; problem = runCatching(check).getOrElse { "check threw $it" } }
        val bad = problem ?: msg?.takeIf { it.startsWith("Couldn't") || it.contains("failed", true) || it.startsWith("Put the playhead") || it.startsWith("Tap ") || it.startsWith("Select") }
        if (bad != null) { failures.add("$name: $bad${if (problem != null && msg != null) " (message: $msg)" else ""}"); TestKit.log("FAIL $name: $bad${if (problem != null && msg != null) " (message: $msg)" else ""}") }
        else TestKit.log("OK   $name${msg?.let { " — $it" } ?: ""}")
    }

    private fun exportAndCompare(name: String, atUs: Long, srcUri: Uri, srcUs: Long, minDiff: Double = 1.0) {
        try {
            var comp: androidx.media3.transformer.Composition? = null
            // Like the app's Export: the preview lets go of the decoders first.
            TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
            val f = try { TestKit.export(comp ?: error("no composition"), name) } finally { TestKit.main { vm.testRestorePreview() } }
            val a = TestKit.frame(srcUri, srcUs); val b = TestKit.frame(Uri.fromFile(f), atUs)
            TestKit.save(b, "${name}_frame")
            val d = TestKit.diff(a, b)
            val ok = d > minDiff
            if (!ok) failures.add("$name: export looks like the source (change ${"%.2f".format(d)})")
            TestKit.log("${if (ok) "OK  " else "FAIL"} export $name: ${TestKit.durationMs(f)} ms, change=${"%.2f".format(d)}")
        } catch (e: Throwable) {
            failures.add("$name export: ${e.message}")
            TestKit.log("ERR  export $name: ${e.message}")
        }
    }

    private fun clip(i: Int) = vm.project!!.clips[i]
    private fun clipStart(i: Int) = vm.project!!.clipStartMs(i)

    @Test
    fun everyOneTapFeatureWorksAndExports() {
        val u1 = TestKit.asset("take1.mp4"); val u2 = TestKit.asset("take2.mp4"); val music = TestKit.asset("music.m4a")
        TestKit.main { vm = EditorViewModel(TestKit.ctx.applicationContext as Application) }
        TestKit.log("== Workflow ==")
        TestKit.main { vm.createProject(listOf(u1, u2), Project.ASPECT_16_9) }
        assertTrue("clips not added: ${vm.message}", TestKit.waitFor(60) { vm.project?.clips?.size == 2 })
        TestKit.log("project with ${vm.project!!.clips.size} clips, ${vm.project!!.totalMs()} ms")

        // 0. Untouched export must work.
        exportAndCompare("plain", 1_000_000, u1, 1_000_000, minDiff = -1.0)

        // 1. Colour from the main dock: film grade on the clip at the playhead.
        step("grade from main dock") { vm.testSetPosition((500).toLong()); vm.selectGradeTargetAtPlayhead(); vm.update(vm.params.copy(look = 1, saturation = -0.6f, contrast = 0.4f, vignette = 0.8f)) }
        exportAndCompare("grade", 1_000_000, u1, 1_000_000)

        // 2. Colour with another clip selected earlier: must still change the clip on screen.
        step("grade with stale selection") {
            vm.select(Selection.Clip(clip(1).id))
            vm.testSetPosition((300).toLong()); vm.selectGradeTargetAtPlayhead(); vm.update(vm.params.copy(exposure = 0.8f))
        }

        // 3. Light shots, exported (heavy AI looks are covered one by one in EngineStillTest;
        //    software graphics on the emulator is far too slow to export them all at once).
        step("impact shake", check = { if (clip(0).keyframes.none { it.id == "shake" }) "no shake keys" else null }) { vm.testSetPosition((1200).toLong()); vm.shakeImpact() }
        step("film burn") { vm.testSetPosition((2500).toLong()); vm.filmBurnAt() }
        step("bars slide") { vm.testSetPosition((400).toLong()); vm.barsSlide(true) }
        step("explosion") { vm.testSetPosition((1500).toLong()); vm.explosionAt(0.6f, 0.6f, 0.4f) }
        step("gunshot") { vm.testSetPosition((2200).toLong()); vm.gunshotAt(0.4f, 0.5f, 0.15f) }
        exportAndCompare("shots", 1_600_000, u1, 1_600_000)

        // 3b. The AI shots: buttons only (keys / settings land where they should).
        step("rack points") { vm.testSetPosition((300).toLong()); vm.pickPoint = "rackA"; vm.placePoint(0.3f, 0.5f); vm.placePoint(0.7f, 0.5f) }
        step("rack focus", check = { if (clip(0).keyframes.none { it.id == "rackT" }) "no rackT keys" else null }) { vm.testSetPosition((300).toLong()); vm.rackFocus(1500) }
        step("vertigo", check = { if (clip(0).keyframes.none { it.id == "vertigo" }) "no vertigo keys" else null }) { vm.vertigoMove(-0.7f) }
        step("day for night + rays + haze + lens", check = { val g = clip(0).grade!!; if (g.night == 0f || g.lensType != 1) "settings not stored" else null }) { vm.testSetPosition((300).toLong()); vm.update(vm.params.copy(night = 0.6f, rays = 0.5f, haze = 0.4f, lensType = 1)) }
        step("golden hour", check = { if (clip(0).grade!!.relight == 0f) "no relight" else null }) { vm.goldenHour(1, false) }
        step("storm + thunder", wait = 30, busy = { vm.project!!.audio.none { it.name == "Thunder" } }) { vm.update(vm.params.copy(storm = 0.5f, lightning = 1f)); vm.addThunder() }
        step("POV + film gate + tilt") { vm.update(vm.params.copy(pov = 0, filmGate = 2, filmDamage = 0.5f, tilt = 0.5f)) }
        step("fire element") { vm.update(vm.params.copy(vfxType = 1, vfxX = 0.2f, vfxY = 0.8f, vfxSize = 0.3f)) }
        step("flare follow") { vm.update(vm.params.copy(anamorphic = 0.6f, flareType = 1, flareFollow = true)) }

        // 4. Time, on a fresh project.
        TestKit.main { vm.createProject(listOf(u1, u2), Project.ASPECT_16_9) }
        TestKit.waitFor(60) { vm.project?.clips?.size == 2 && vm.project?.clips?.all { it.grade == null } == true }
        step("matrix slow-mo", wait = 30, busy = { clip(0).rampCurve == null }, check = { if (clip(0).rampCurve == null) "no ramp" else null }) { vm.testSetPosition((1500).toLong()); vm.matrixSlowMo(0.2f, 1000, false) }
        exportAndCompare("time", 300_000, u1, 300_000, minDiff = -1.0)
        step("bullet time", wait = 60, busy = { vm.project!!.clips.none { it.name == "Freeze" } }, check = { if (vm.project!!.clips.none { it.name == "Freeze" }) "no freeze clip" else null }) { vm.testSetPosition((5000).toLong()); vm.freezeFrame(3, "", 2000) }
        step("hyperlapse", wait = 400, busy = { vm.lapseBusy != null }, check = { if (vm.project!!.clips.none { it.name.contains("×") }) "no time-lapse clip" else null }) {
            vm.testSetPosition((clipStart(vm.project!!.clips.size - 1) + 200).toLong()); vm.hyperlapse(4f, 2, true)
        }

        // 5. Cinemagraph and twins need clean (untransformed) clips: a fresh project.
        TestKit.main { vm.createProject(listOf(u1, u2, u1), Project.ASPECT_16_9) }
        TestKit.waitFor(60) { vm.project?.clips?.size == 3 && vm.project?.clips?.all { it.grade == null } == true }
        step("cinemagraph", wait = 120, busy = { vm.shotBusy != null }, check = { if (vm.project!!.overlays.none { it.clip.name == "Cinemagraph" }) "no cinemagraph overlay" else null }) {
            vm.testSetPosition((1000).toLong()); vm.removeStrokes.clear(); vm.removeStrokes.add(floatArrayOf(0.5f, 0.5f, 0.1f)); vm.cinemagraph()
        }
        exportAndCompare("cinemagraph", 2_500_000, u1, 2_500_000, minDiff = 0.5)
        step("twins", wait = 120, busy = { vm.shotBusy != null }, check = { if (vm.project!!.overlays.none { it.mask != null }) "no twin overlay" else null }) {
            vm.testSetPosition((500).toLong()); vm.twins(1)
        }
        exportAndCompare("twins", 1_000_000, u1, 1_000_000)
        step("desqueeze") { vm.select(Selection.Clip(clip(0).id)); vm.setSqueeze(1.33f) }
        exportAndCompare("desqueeze", 1_000_000, u1, 1_000_000)

        // 6. Titles stuck to the scene.
        step("3D title", wait = 60, busy = { vm.titleBusy }) { vm.testSetPosition((300).toLong()); vm.addTrackedTitle(com.cineforge.app.engine.Titles.Style.LOCATION, "TEST CITY", "", 2500) }
        step("stick to scene", wait = 180, busy = { vm.trackBusy != null }, check = { if (vm.selectedOverlay?.plane == null) "no plane track" else null }) { vm.stickToScene(true) }
        exportAndCompare("title3d", 2_000_000, u1, 2_000_000)

        // 7. Sound.
        // Music fit needs at least 10 s of film after the music starts.
        TestKit.main { vm.addClips(listOf(u2, u1)) }
        TestKit.waitFor(60) { vm.project!!.totalMs() >= 12_000 }
        step("music layer", wait = 30) { vm.testSetPosition((0).toLong()); vm.addAudio(music, AudioClip.KIND_MUSIC) }
        TestKit.waitFor(30) { vm.project!!.audio.any { it.kind == AudioClip.KIND_MUSIC } }
        step("music fit", wait = 180, busy = { vm.soundBusy != null }, check = { val m = vm.project!!.audio.first { it.kind == AudioClip.KIND_MUSIC }; if (m.original == null) "music not re-cut" else null }) {
            vm.select(Selection.Audio(vm.project!!.audio.first { it.kind == AudioClip.KIND_MUSIC }.id)); vm.musicFit()
        }
        step("dialogue cleanup", wait = 180, busy = { vm.soundBusy != null }, check = { if (vm.project!!.audio.none { it.name == "Clean dialogue" }) "no clean layer" else null }) {
            vm.clearSelection(); vm.testSetPosition((500).toLong()); vm.cleanDialogue(0.6f, false)
        }
        step("room & space", wait = 180, busy = { vm.soundBusy != null }) {
            vm.select(Selection.Audio(vm.project!!.audio.first { it.name == "Clean dialogue" }.id)); vm.roomSpace(AudioLab.Space.HALL, 0.7f)
        }
        step("mastering", wait = 180, busy = { vm.soundBusy != null }, check = { if (vm.project!!.master?.on != true) "not mastered" else null }) { vm.master(-14f, true) }
        exportAndCompare("final", 1_000_000, u1, 1_000_000, minDiff = -1.0)

        TestKit.log("engine log: ${TestKit.engineErrors()}")
        TestKit.log("== ${failures.size} problem(s) ==")
        failures.forEach { TestKit.log("PROBLEM: $it") }
        assertTrue("Problems: $failures", failures.isEmpty())
    }
}
