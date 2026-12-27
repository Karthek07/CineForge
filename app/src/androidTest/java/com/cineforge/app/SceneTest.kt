package com.cineforge.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cineforge.app.engine.Titles
import com.cineforge.app.model.OverlayClip
import com.cineforge.app.model.Project
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Overlays that stand in the shot: behind people, inside a silhouette, with wrapped light and a ground shadow. */
@RunWith(AndroidJUnit4::class)
class SceneTest {
    private val problems = ArrayList<String>()
    private fun check(ok: Boolean, what: String) { TestKit.log("${if (ok) "OK  " else "FAIL"} $what"); if (!ok) problems += what }
    private lateinit var vm: EditorViewModel

    private fun drop() { for (o in vm.project!!.overlays) { vm.clearSelection(); vm.select(Selection.Clip(o.id)); vm.deleteSelected() } }
    private fun state(w: String) = TestKit.main { val p = vm.project!!
        p.clips.forEach { TestKit.log("     $w main ${it.id} x${it.transform.scale} y${it.transform.y} keys ${it.keyframes.map { k -> k.id }}") }
        p.overlays.forEach { TestKit.log("     $w over ${it.id} at ${it.offsetMs}+${it.clip.lengthMs} x${it.clip.transform.scale} y${it.clip.transform.y} people ${it.people} ${it.clip.uri.takeLast(30)} ${it.clip.width}x${it.clip.height}") } }

    private fun export(name: String): File? = try {
        state(name)
        var comp: androidx.media3.transformer.Composition? = null
        TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
        try { TestKit.export(comp ?: error("no composition"), name, sec = 1500, stuckSec = 300) } finally { TestKit.main { vm.testRestorePreview() } }
    } catch (e: Throwable) { check(false, "export $name: ${e.message}"); null }

    private fun lum(b: Bitmap, x: Float, y: Float): Int { val c = b.getPixel((x * (b.width - 1)).toInt(), (y * (b.height - 1)).toInt()); return (Color.red(c) + Color.green(c) + Color.blue(c)) / 3 }

    @Test
    fun overlaysBelongToTheScene() {
        TestKit.log("== Scene ==")
        val u = TestKit.asset("person.mp4")
        TestKit.main { vm = EditorViewModel(TestKit.ctx.applicationContext as Application); vm.createProject(listOf(u), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 1 })
        export("bare")?.let { TestKit.show(TestKit.frame(Uri.fromFile(it), 1_000_000L, 640, 360), "scene_bare") }
        // A title behind the person.
        TestKit.main { vm.testSetPosition(0L); vm.addTitle(Titles.Style.FEATURE, "COLLINS", "", 1500L, behindPeople = true) }
        check(TestKit.waitFor(60) { vm.project?.overlays?.size == 1 }, "title added")
        TestKit.main { val o = vm.project!!.overlays[0]; check(o.people == OverlayClip.PEOPLE_BEHIND, "title stands behind people")
            vm.updateOverlay(o.id) { it.copy(clip = it.clip.copy(transform = it.clip.transform.copy(scale = 1.9f, y = -0.02f), keyframes = emptyList())) } }
        val behind = export("behind")?.let { TestKit.frame(Uri.fromFile(it), 1_000_000L, 640, 360) }?.also { TestKit.show(it, "scene_behind") }
        TestKit.main { vm.updateOverlay(vm.project!!.overlays[0].id) { it.copy(people = 0) } }
        val front = export("front")?.let { TestKit.frame(Uri.fromFile(it), 1_000_000L, 640, 360) }?.also { TestKit.show(it, "scene_front") }
        if (behind != null && front != null) check(TestKit.diff(behind, front) > 0.4, "behind differs from in front (${TestKit.diff(behind, front)})")
        // Double exposure.
        val pic = File(TestKit.ctx.filesDir, "de.png")
        Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888).also { b -> val c = Canvas(b); val p = Paint()
            for (i in 0 until 16) { p.color = if (i % 2 == 0) Color.rgb(20, 60, 90) else Color.rgb(230, 170, 90); c.drawRect(i * 80f, 0f, i * 80f + 80f, 720f, p) }
            pic.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        TestKit.main { drop(); vm.testSetPosition(500L); vm.addDoubleExposure(Uri.fromFile(pic), true) }
        check(TestKit.waitFor(30) { vm.project?.overlays?.singleOrNull()?.people == OverlayClip.PEOPLE_INSIDE }, "double exposure added")
        export("double")?.let { TestKit.frame(Uri.fromFile(it), 1_000_000L, 640, 360) }?.let { b -> TestKit.show(b, "scene_double")
            check(lum(b, 0.03f, 0.35f) > 200 && lum(b, 0.93f, 0.1f) > 200, "the surroundings are white (${lum(b, 0.05f, 0.9f)})")
            val low = listOf(0.38f, 0.44f, 0.5f, 0.56f).minOf { lum(b, it, 0.95f) }; check(low < 150, "the person is not ($low)") }
        // A cut-out person standing on the grass: light wrap and ground shadow.
        TestKit.main { vm.closeProject(); vm.createProject(listOf(TestKit.asset("take1.mp4")), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 1 })
        TestKit.main { vm.setClipTrim(vm.project!!.clips[0].id, 1000L, 2000L) }
        val man = File(TestKit.ctx.filesDir, "man.png")
        Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888).also { b -> val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = Color.rgb(120, 40, 40); c.drawRoundRect(230f, 330f, 330f, 520f, 30f, 30f, p); c.drawRect(240f, 500f, 275f, 660f, p); c.drawRect(290f, 500f, 325f, 660f, p)
            p.color = Color.rgb(200, 150, 120); c.drawCircle(280f, 285f, 45f, p)
            man.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        TestKit.main { drop(); vm.testSetPosition(0L); vm.addOverlays(listOf(Uri.fromFile(man))) }
        check(TestKit.waitFor(30) { vm.project?.overlays?.size == 1 }, "cut-out added")
        TestKit.main { vm.updateOverlay(vm.project!!.overlays[0].id) { it.copy(clip = it.clip.copy(transform = it.clip.transform.copy(scale = 1f))) } }
        val plain = export("plain")?.let { TestKit.frame(Uri.fromFile(it), 500_000L, 640, 360) }?.also { TestKit.show(it, "scene_plain") }
        TestKit.main { vm.updateOverlay(vm.project!!.overlays[0].id) { it.copy(wrap = 0.8f, cast = 0.8f, castLen = -0.35f, castDir = 0.6f) } }
        val real = export("real")?.let { TestKit.frame(Uri.fromFile(it), 500_000L, 640, 360) }?.also { TestKit.show(it, "scene_real") }
        if (plain != null && real != null) check(TestKit.diff(plain, real) > 0.15, "shadow and light wrap show (${TestKit.diff(plain, real)})")
        val err = TestKit.engineErrors()
        check(!err.contains("overlay-people") && !err.contains("grade-"), "no engine errors ($err)")
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
