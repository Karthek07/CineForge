package com.cineforge.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cineforge.app.engine.AiMasks
import com.cineforge.app.engine.MaskType
import com.cineforge.app.engine.Select
import com.cineforge.app.model.Project
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** AI selections: the right area is picked on a still, and a tapped object is followed and exported in a video. */
@RunWith(AndroidJUnit4::class)
class SelectTest {
    private val problems = ArrayList<String>()
    private fun check(ok: Boolean, what: String) { TestKit.log("${if (ok) "OK  " else "FAIL"} $what"); if (!ok) problems += what }
    private fun AiMasks.Coverage.at(x: Float, y: Float) = v[(y * h).toInt().coerceIn(0, h - 1) * w + (x * w).toInt().coerceIn(0, w - 1)]
    private fun show(c: AiMasks.Coverage, name: String) {
        val px = IntArray(c.v.size) { val g = (c.v[it] * 255).toInt(); (0xFF shl 24) or (g shl 16) or (g shl 8) or g }
        TestKit.show(Bitmap.createBitmap(px, c.w, c.h, Bitmap.Config.ARGB_8888), name)
    }
    private fun <T> timed(what: String, f: () -> T): T { val t = System.currentTimeMillis(); return f().also { TestKit.log("     $what took ${System.currentTimeMillis() - t} ms") } }

    @Test
    fun selectionsArePrecise() {
        TestKit.log("== Selections ==")
        val scene = BitmapFactory.decodeFile(Uri.parse(TestKit.asset("scene.png").toString()).path)!!
        val k = 1024f / maxOf(scene.width, scene.height)
        val b = Bitmap.createScaledBitmap(scene, (scene.width * k).toInt(), (scene.height * k).toInt(), true).copy(Bitmap.Config.ARGB_8888, false)
        val sky = timed("sky") { Select.sky(TestKit.ctx, b) }; show(sky, "sel_sky")
        check(sky.at(0.5f, 0.1f) > 0.8f && sky.at(0.05f, 0.05f) > 0.8f, "sky is selected (${sky.at(0.5f, 0.1f)})")
        check(sky.at(0.3f, 0.9f) < 0.1f && sky.at(0.32f, 0.42f) < 0.2f, "ground and buildings are not (${sky.at(0.3f, 0.9f)}, ${sky.at(0.32f, 0.42f)})")
        val man = timed("people") { Select.people(TestKit.ctx, b) }; show(man, "sel_people")
        check(man.at(0.487f, 0.65f) > 0.6f && man.at(0.8f, 0.8f) < 0.1f, "person is selected (${man.at(0.487f, 0.65f)})")
        val house = timed("tap") { Select.tap(TestKit.ctx, b, 0.91f, 0.4f) }
        check(house != null, "tap finds something")
        house?.let { show(it, "sel_tap"); check(it.at(0.91f, 0.4f) > 0.7f && it.at(0.91f, 0.8f) < 0.2f && it.at(0.5f, 0.1f) < 0.2f, "tap outlines the building only") }

        val u = TestKit.asset("take1.mp4")
        lateinit var vm: EditorViewModel
        TestKit.main { vm = EditorViewModel(TestKit.ctx.applicationContext as Application); vm.createProject(listOf(u), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 1 })
        TestKit.main { vm.testSetPosition(1000L); vm.pickObjectAt(0.487f, 0.65f) }
        Thread.sleep(500)
        check(TestKit.waitFor(300) { vm.maskAiBusy == null }, "object followed (finished)")
        var track: String? = null; var msg: String? = null
        TestKit.main {
            val m = vm.project!!.clips[0].grade?.masks?.lastOrNull(); track = m?.track; msg = vm.message
            if (m != null) vm.updateMask(m.id) { it.copy(exposure = 1.6f, invert = false) }
            vm.addAiMask(MaskType.AISKY)
            vm.project!!.clips[0].grade?.masks?.lastOrNull()?.let { s -> vm.updateMask(s.id) { it.copy(exposure = -1.5f) } }
        }
        check(track != null, "object is linked to its track ($track, message $msg)")
        try {
            var comp: androidx.media3.transformer.Composition? = null
            TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
            val f = try { TestKit.export(comp ?: error("no composition"), "select", sec = 2400, stuckSec = 150) } finally { TestKit.main { vm.testRestorePreview() } }
            for (us in longArrayOf(300_000L, 2_000_000L)) {
                val a = TestKit.frame(u, us); val c = TestKit.frame(Uri.fromFile(f), us)
                TestKit.show(TestKit.frame(u, us, 640, 360), "sel_src_${us / 1000}"); TestKit.show(TestKit.frame(Uri.fromFile(f), us, 640, 360), "sel_export_${us / 1000}")
                TestKit.log("     export @${us / 1000}ms change=${"%.2f".format(TestKit.diff(a, c))}")
                check(TestKit.diff(a, c) > 1.0, "masks change the export @${us / 1000}ms")
            }
        } catch (e: Throwable) { check(false, "export: ${e.message}") }
        TestKit.log("     " + (CrashLog.snapshot().lines().lastOrNull { it.contains("ms per frame") } ?: "no timing"))
        val err = TestKit.engineErrors()
        check(!err.contains("grade-") && !err.contains("live-mask"), "no engine errors ($err)")
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    /** The main subject: found on stills (an object, a person), many times in a row with the picture thrown away right after, and in HDR and normal video. */
    @Test
    fun mainSubject() {
        TestKit.log("== Main subject ==")
        fun pic(n: String) = BitmapFactory.decodeFile(Uri.parse(TestKit.asset(n).toString()).path)!!.copy(Bitmap.Config.ARGB_8888, false)
        val cup = pic("coffee.jpg"); val s = timed("subject") { AiMasks.subjects(TestKit.ctx, cup) }; show(s.all, "sub_coarse")
        check(s.all.at(0.48f, 0.5f) > 0.8f && s.all.at(0.05f, 0.1f) < 0.1f && s.all.at(0.95f, 0.9f) < 0.1f && s.parts.isNotEmpty(), "the cup is the subject (${s.all.at(0.48f, 0.5f)}, ${s.parts.size} part(s))")
        val fine = timed("exact outline") { Select.subject(TestKit.ctx, cup, s.all, null) }; show(fine, "sub_fine")
        check(fine.at(0.48f, 0.5f) > 0.8f && fine.at(0.05f, 0.1f) < 0.1f, "exact outline")
        val scene = pic("scene.png"); val man = Select.subject(TestKit.ctx, scene, AiMasks.subjects(TestKit.ctx, scene).all, Select.people(TestKit.ctx, scene)); show(man, "sub_man")
        check(man.at(0.487f, 0.65f) > 0.6f && man.at(0.9f, 0.45f) < 0.2f, "the man, not the houses behind him (${man.at(0.487f, 0.65f)}, ${man.at(0.9f, 0.45f)})")
        val t = System.currentTimeMillis(); repeat(40) { val b = Bitmap.createScaledBitmap(cup, 512 - it, 288 + it, true); AiMasks.subjects(TestKit.ctx, b); b.recycle() }
        check(true, "40 times in a row, ${(System.currentTimeMillis() - t) / 40} ms each")
        lateinit var vm: EditorViewModel
        for (clip in listOf("person.mp4", "hlg.mp4")) {
            TestKit.main { vm = EditorViewModel(TestKit.ctx.applicationContext as Application); vm.createProject(listOf(TestKit.asset(clip)), Project.ASPECT_16_9) }
            assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 1 })
            fun out(n: String): java.io.File { var comp: androidx.media3.transformer.Composition? = null; TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
                return try { TestKit.export(comp ?: error("no composition"), n, sec = 1500, stuckSec = 240) } finally { TestKit.main { vm.testRestorePreview() } } }
            try {
                val bare = out("sub_bare")
                TestKit.main { vm.addAiMask(MaskType.SUBJECT); val m = (vm.project!!.clips[0].grade ?: vm.project!!.grade).masks.last(); vm.updateMask(m.id) { it.copy(exposure = -3f) } }
                val f = out("sub_mask"); val a = TestKit.frame(Uri.fromFile(bare), 500_000, 640, 360); val b = TestKit.frame(Uri.fromFile(f), 500_000, 640, 360); TestKit.show(b, "sub_$clip")
                check(TestKit.diff(a, b) > 1.0, "$clip: the subject mask works in the film (change ${"%.1f".format(TestKit.diff(a, b))})")
            } catch (e: Throwable) { check(false, "$clip: ${e.message}") }
            TestKit.main { vm.closeProject() }
        }
        val err = TestKit.engineErrors(); check(!err.contains("grade-") && !err.contains("live-mask"), "no engine errors ($err)")
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
