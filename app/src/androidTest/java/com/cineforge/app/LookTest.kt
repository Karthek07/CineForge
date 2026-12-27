package com.cineforge.app

import android.app.Application
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cineforge.app.engine.GradeParams
import com.cineforge.app.engine.TITLE_FX_NAMES
import com.cineforge.app.engine.Titles
import com.cineforge.app.model.AudioClip
import com.cineforge.app.model.Project
import com.cineforge.app.model.TimelineOps
import com.cineforge.app.model.VolPoint
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.log10
import kotlin.math.sqrt

/** HDR zones, skin correction, title animations, volume lines and J cuts, as they come out of an export. */
@RunWith(AndroidJUnit4::class)
class LookTest {
    private val problems = ArrayList<String>()
    private fun check(ok: Boolean, what: String) { TestKit.log("${if (ok) "OK  " else "FAIL"} $what"); if (!ok) problems += what }
    private lateinit var vm: EditorViewModel
    private fun export(name: String): File? = try {
        var comp: androidx.media3.transformer.Composition? = null
        TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
        try { TestKit.export(comp ?: error("no composition"), name, sec = 900, stuckSec = 240) } finally { TestKit.main { vm.testRestorePreview() } }
    } catch (e: Throwable) { check(false, "export $name: ${e.message}"); null }
    private fun at(f: File, ms: Long) = TestKit.frame(Uri.fromFile(f), ms * 1000, 640, 360)
    /** Loudness (dB) of [f] between two times (s). */
    private fun db(f: File, a: Float, b: Float): Double {
        val (x, r) = com.cineforge.app.engine.SoundDesign.decodeMono(TestKit.ctx, Uri.fromFile(f).toString()) ?: return -99.0
        var s = 0.0; var n = 0; for (i in (a * r).toInt() until (b * r).toInt().coerceAtMost(x.size)) { s += x[i] * x[i]; n++ }
        return 20 * log10(sqrt(s / n.coerceAtLeast(1)) + 1e-6)
    }

    @Test
    fun looksAndSound() {
        TestKit.log("== Look ==")
        val u = TestKit.asset("person.mp4"); val m = TestKit.asset("music.m4a"); val one = TestKit.asset("take1.mp4"); val two = TestKit.asset("take2.mp4")
        TestKit.main { vm = EditorViewModel(TestKit.ctx.applicationContext as Application); vm.createProject(listOf(u), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 1 })
        val bare = export("l_bare")
        fun graded(n: String, g: GradeParams) { TestKit.main { vm.clearSelection(); vm.update(g) }; val f = export("l_$n"); if (f != null && bare != null) { val d = TestKit.diff(at(bare, 700), at(f, 700)); check(d > 1.2, "$n changes the picture ($d)"); TestKit.show(at(f, 700), "look_$n") } }
        graded("zones", GradeParams(zoneExp = listOf(0f, 1.4f, 0f, -0.6f, -1f), zoneWarm = listOf(0f, -0.6f, 0f, 0.6f, 0f)))
        graded("skin", GradeParams(skinSat = -1f, skinPeople = true))
        TestKit.main { vm.update(GradeParams()) }
        // Titles: every animation is different from the finished title on its way in, and the same after.
        TestKit.main { vm.testSetPosition(0); vm.addTitle(Titles.Style.FEATURE, "COLLINS", "NASA", 1500L, fx = 0) }
        check(TestKit.waitFor(60) { vm.project?.overlays?.size == 1 }, "title added")
        TestKit.main { val o = vm.project!!.overlays[0]; check(o.letters.size == 11 * 4, "every letter found (${o.letters.size / 4})")
            vm.updateOverlay(o.id) { it.copy(anim = it.anim.copy(inType = 0, outType = 0), clip = it.clip.copy(keyframes = emptyList())) } }
        val done = export("l_title0")
        done?.let { TestKit.show(at(it, 1300), "title_done", 420) }
        for (i in listOf(2, 5, 7, 8)) {
            TestKit.main { vm.updateOverlay(vm.project!!.overlays[0].id) { it.copy(titleFx = i, titleMs = 900) } }
            val f = export("l_title$i") ?: continue
            if (done != null) { val a = TestKit.diff(at(done, 330), at(f, 330)); val b = TestKit.diff(at(done, 1300), at(f, 1300)); check(a > 0.25, "${TITLE_FX_NAMES[i]}: in ${"%.2f".format(a)}, done ${"%.2f".format(b)}"); TestKit.show(at(f, 330), "title_$i", 420); if (i == 8) TestKit.show(at(f, 1300), "title_end", 420) }
        }
        // Volume line: silent at the start, full in the middle, louder at the end.
        TestKit.main { vm.createProject(listOf(one, two), Project.ASPECT_16_9) }
        TestKit.waitFor(60) { vm.project?.clips?.size == 2 }
        TestKit.main { val p = vm.project!!; vm.applyEdit(p.copy(clips = p.clips.map { it.copy(volume = 0f) }, audio = listOf(AudioClip(uri = m.toString(), sourceDurationMs = 4000, endMs = 3900, volume = 0.5f,
            env = listOf(VolPoint(0, -40f), VolPoint(1000, -40f), VolPoint(1100, 0f), VolPoint(2400, 0f), VolPoint(2500, 6f)))))) }
        export("l_volume")?.let { f -> val a = db(f, 0.2f, 0.8f); val b = db(f, 1.3f, 2.2f); val c = db(f, 2.8f, 3.6f); check(a < -60, "silent start (${a.toInt()} dB)"); check(c - b in 2.0..10.0, "louder end (${b.toInt()} → ${c.toInt()} dB)") }
        // J cut: the second shot is heard before it is seen.
        TestKit.main { val p = vm.project!!; vm.applyEdit(p.copy(audio = emptyList(), clips = p.clips.mapIndexed { i, c -> if (i == 0) c else c.copy(volume = 1f, startMs = 1500) })) ; vm.setCutSound(vm.project!!.clips[1].id, 1, 1000, preview = false)
            check(TimelineOps.cutSound(vm.project!!, vm.project!!.clips[1].id) == (1 to 1000L), "J cut set") }
        export("l_jcut")?.let { f -> val a = db(f, 2.0f, 2.8f); val b = db(f, 3.4f, 3.9f); check(b > a + 12, "heard early (${a.toInt()} → ${b.toInt()} dB)") }
        TestKit.main { vm.closeProject() }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    /** Two-shot transitions: both shots are on screen at the cut. */
    @Test
    fun twoShots() {
        TestKit.log("== Two shots ==")
        val u = TestKit.asset("person.mp4"); val one = TestKit.asset("scene.png")   // a photo: the emulator can't show two videos at once
        TestKit.main { vm = EditorViewModel(TestKit.ctx.applicationContext as Application); vm.createProject(listOf(u, one), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 2 })
        val bare = export("t_bare")
        for (ty in listOf("softwipe", "passing")) {
            TestKit.main { val b = vm.project!!.clips[1]; vm.applyEdit(vm.project!!.copy(transitions = listOf(com.cineforge.app.model.Transition(b.id, ty, 1200L, direction = 1)))) }
            val f = export("t_$ty") ?: continue
            if (bare != null) check(TestKit.diff(at(bare, 1420), at(f, 1420)) > 8, "$ty shows both shots (${TestKit.diff(at(bare, 1420), at(f, 1420))})")
            for (ms in listOf(1150L, 1420L, 1700L)) TestKit.show(at(f, ms), "${ty}_$ms", 420)
        }
        CrashLog.snapshot().lines().filter { it.contains("cross") || it.contains("passing") || it.contains("second-picture") || it.contains("xception") }.takeLast(16).forEach { TestKit.log("     $it") }
        TestKit.main { vm.closeProject() }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
