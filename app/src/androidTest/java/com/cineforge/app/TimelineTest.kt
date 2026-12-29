package com.cineforge.app

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.model.AudioClip
import com.cineforge.app.model.Project
import com.cineforge.app.model.TimelineOps
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import kotlin.math.abs

/** The pro timeline: edits that render (empty space, adjustment layers, compound, reverse) and the screen under real fingers. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class TimelineTest {
    private val problems = ArrayList<String>()
    private fun check(ok: Boolean, what: String) { TestKit.log("${if (ok) "OK  " else "FAIL"} $what"); if (!ok) problems += what }
    private lateinit var vm: EditorViewModel

    private fun lum(b: Bitmap): Double { var s = 0.0; var n = 0; for (y in 0 until b.height step 5) for (x in 0 until b.width step 5) { val c = b.getPixel(x, y); s += (Color.red(c) + Color.green(c) + Color.blue(c)) / 3.0; n++ }; return s / n }

    private fun export(name: String): File? = try {
        var comp: androidx.media3.transformer.Composition? = null
        TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
        try { TestKit.export(comp ?: error("no composition"), name, sec = 900, stuckSec = 240) } finally { TestKit.main { vm.testRestorePreview() } }
    } catch (e: Throwable) { check(false, "export $name: ${e.message}"); null }

    private fun baked(sec: Int = 400, ok: () -> Boolean): Boolean { TestKit.waitFor(5) { vm.bakeBusy != null }; TestKit.waitFor(sec) { vm.bakeBusy == null }; return TestKit.waitFor(10, ok).also { if (!it) TestKit.main { TestKit.log("     says: ${vm.message}") } } }

    @Test
    fun a_editsRender() {
        TestKit.log("== Timeline: edits ==")
        val one = TestKit.asset("take1.mp4"); val two = TestKit.asset("take2.mp4")
        TestKit.main { vm = EditorViewModel(TestKit.ctx.applicationContext as Application); vm.testBakeShort = 360; vm.createProject(listOf(one, two), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 2 })
        // Magnet off: trimming the first clip leaves empty space, and it exports as black.
        TestKit.main { vm.setMagnetic(false); val p = vm.project!!; vm.applyEdit(TimelineOps.trimMain(p, p.clips[0].id, TimelineOps.Side.RIGHT, -2000, vm.gapUri).first) }
        TestKit.main { val p = vm.project!!; check(p.clips.size == 3 && p.clips[1].gap && p.totalMs() in 7990L..8060L, "empty space appears (${p.clips.map { it.lengthMs }})") }
        export("gap")?.let { f -> check(abs(TestKit.durationMs(f) - 8000) < 150, "length kept (${TestKit.durationMs(f)})")
            val l = listOf(1000L, 3000L, 6000L).map { lum(TestKit.frame(Uri.fromFile(f), it * 1000)) }; check(l[1] < 3 && l[0] > 12 && l[2] > 12, "only the space is black $l") }
        TestKit.main { vm.setMagnetic(true); check(vm.project!!.clips.size == 2 && vm.project!!.totalMs() in 5990L..6060L, "magnet closes it") }

        // Adjustment layer: changes what's below it, only where it stands.
        val plain = export("plain")
        TestKit.main { vm.testSetPosition(500); vm.addAdjustLayer(); val o = vm.project!!.overlays.single()
            check(o.adjust && o.offsetMs == 0L && o.clip.lengthMs in 1980L..2060L, "adjustment layer over the first shot")
            vm.updateOverlay(o.id) { it.copy(clip = it.clip.copy(grade = com.cineforge.app.engine.GradeParams(exposure = 1.5f, saturation = -1f))) } }
        val adj = export("adjust")
        if (plain != null && adj != null) {
            fun d(ms: Long) = TestKit.diff(TestKit.frame(Uri.fromFile(plain), ms * 1000), TestKit.frame(Uri.fromFile(adj), ms * 1000))
            check(d(1000) > 15, "graded under the layer (${d(1000)})"); check(d(4000) < 2.5, "untouched after it (${d(4000)})")
            TestKit.show(TestKit.frame(Uri.fromFile(adj), 1_000_000L, 640, 360), "tl_adjust")
        }

        // Tracks: many sounds, more overlay layers than before, hide and solo.
        TestKit.main { val p = vm.project!!; val m = TestKit.asset("music.m4a")
            vm.applyEdit(p.copy(audio = List(6) { i -> AudioClip(uri = m.toString(), name = "s$i", sourceDurationMs = 4000, endMs = 1500, offsetMs = i * 700L) })) }
        TestKit.main { check(TimelineOps.audioLanes(vm.project!!).values.max() == 2, "sounds share tracks"); vm.toggleTrackOff("o0") }
        export("tracks")?.let { f -> if (plain != null) check(TestKit.diff(TestKit.frame(Uri.fromFile(plain), 1_000_000), TestKit.frame(Uri.fromFile(f), 1_000_000)) < 2.5, "hidden track isn't rendered"); check(abs(TestKit.durationMs(f) - 6020) < 200, "six sounds export") }
        TestKit.main { vm.toggleTrackOff("o0") }

        // Compound: looks the same, opens, changes, breaks apart.
        val before = export("before")
        TestKit.main { vm.clearSelection(); vm.pickAll(); vm.makeCompound() }
        check(baked { vm.project!!.clips.size == 1 && vm.project!!.clips[0].nest != null }, "compound clip made")
        TestKit.main { val p = vm.project!!; TestKit.log("     compound ${p.clips.map { it.lengthMs }}, ${p.clips.map { "${it.width}x${it.height}" }}, inside ${p.nested.firstOrNull()?.clips?.size}"); check(p.overlays.isEmpty() && abs(p.totalMs() - 6030) < 90, "everything is inside it") }
        val comp = export("compound")
        if (before != null && comp != null) for (ms in listOf(1000L, 4000L)) { val x = TestKit.diff(TestKit.frame(Uri.fromFile(before), ms * 1000), TestKit.frame(Uri.fromFile(comp), ms * 1000)); check(x < 4.5, "compound looks the same at $ms ($x)") }
        TestKit.main { vm.clearSelection(); vm.select(Selection.Clip(vm.project!!.clips[0].id)); vm.openCompound() }
        check(TestKit.waitFor(20) { vm.insideOf != null && vm.project!!.clips.size == 2 }, "compound opens")
        TestKit.main { val p = vm.project!!; vm.applyEdit(TimelineOps.delete(p, setOf(p.clips[1].id), vm.gapUri)); vm.saveBlocking(); vm.closeProject() }
        TestKit.waitFor(20) { vm.insideOf == null }
        check(baked { vm.project!!.let { it.clips.size == 1 && abs(it.totalMs() - 2000) < 60 } }, "back in the film, the compound clip is updated")
        TestKit.main { vm.undo(); TestKit.log("     undo → ${vm.project!!.totalMs()}"); vm.redo() }
        TestKit.main { vm.clearSelection(); vm.select(Selection.Clip(vm.project!!.clips[0].id)); vm.breakApart(); check(vm.project!!.clips.single().nest == null && vm.project!!.overlays.size == 1 && vm.project!!.nested.isEmpty(), "broken apart again") }

        // Reverse and detached sound.
        TestKit.main { vm.createProject(listOf(one), Project.ASPECT_16_9) }
        TestKit.waitFor(60) { vm.project?.clips?.size == 1 && vm.project!!.overlays.isEmpty() }
        TestKit.main { vm.clearSelection(); vm.select(Selection.Clip(vm.project!!.clips[0].id)); vm.detachSound(); val p = vm.project!!; check(p.audio.single().link == p.clips[0].id && p.clips[0].volume == 0f, "sound detached") }
        val fwd = export("forward")
        TestKit.main { vm.clearSelection(); vm.select(Selection.Clip(vm.project!!.clips[0].id)); vm.reverseSelected() }
        check(baked { vm.project!!.clips[0].name.endsWith("(reversed)") }, "clip reversed")
        val back = export("backward")
        if (fwd != null && back != null) {
            fun f(x: File, ms: Long) = TestKit.frame(Uri.fromFile(x), ms * 1000)
            val len = TestKit.durationMs(back) - 34
            val mirrored = listOf(500L, 1500L, 3200L).map { TestKit.diff(f(fwd, it), f(back, len - it)) }; val same = TestKit.diff(f(fwd, 500), f(back, 500))
            check(mirrored.max() < 4.5, "backwards is the mirror of forwards $mirrored (same time differs by $same)")
        }
        TestKit.main { vm.closeProject() }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    // ---- the screen

    private val ins get() = InstrumentationRegistry.getInstrumentation()
    private fun touch(points: List<Pair<Float, Float>>, holdMs: Long = 0, stepMs: Long = 16) {
        val t0 = SystemClock.uptimeMillis()
        fun send(a: Int, x: Float, y: Float) { val e = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), a, x, y, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN; ins.uiAutomation.injectInputEvent(e, true); e.recycle() }
        send(MotionEvent.ACTION_DOWN, points[0].first, points[0].second); if (holdMs > 0) SystemClock.sleep(holdMs)
        for (i in 1 until points.size) for (k in 1..12) { val (ax, ay) = points[i - 1]; val (bx, by) = points[i]; send(MotionEvent.ACTION_MOVE, ax + (bx - ax) * k / 12, ay + (by - ay) * k / 12); SystemClock.sleep(stepMs) }
        SystemClock.sleep(120); shot?.let { TestKit.show(screen(), it, 420); shot = null }
        send(MotionEvent.ACTION_UP, points.last().first, points.last().second); SystemClock.sleep(700)
    }
    private var shot: String? = null
    private fun screen(): Bitmap { for (i in 0 until 25) { ins.uiAutomation.takeScreenshot()?.let { return it }; SystemClock.sleep(800) }; return Bitmap.createBitmap(32, 64, Bitmap.Config.ARGB_8888) }

    @Test
    fun b_fingers() {
        TestKit.log("== Timeline: fingers ==")
        val one = TestKit.asset("take1.mp4"); val two = TestKit.asset("take2.mp4"); val m = TestKit.asset("music.m4a")
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(one, two), Project.ASPECT_16_9) }
        check(TestKit.waitFor(60) { vm.project?.clips?.size == 2 }, "project open")
        TestKit.main { vm.setTimelineHeight(0f)
            vm.applyEdit(vm.project!!.copy(audio = listOf(AudioClip(uri = m.toString(), name = "Score", sourceDurationMs = 4000, endMs = 4000), AudioClip(uri = m.toString(), name = "Hit", kind = "sfx", sourceDurationMs = 4000, endMs = 900, offsetMs = 2500)), markers = listOf(1500L)))
            vm.testSetPosition(500); vm.addAdjustLayer(); vm.clearSelection(); vm.seek(2000) }
        SystemClock.sleep(3000); TestKit.main { vm.testClearMessage() }
        SystemClock.sleep(6000)
        TestKit.show(screen(), "tl_screen", 420)
        val dm = act.resources.displayMetrics; val dp = dm.density
        // Where the main track is on the screen: found through the view model's selection.
        val half = dm.widthPixels / 2f
        var y = 0f
        // The film is the lowest row, right above the toolbar (74 dp): its pictures are about 62 dp higher.
        val inset = act.window.decorView.rootWindowInsets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
        for (k in 0 until 6) { val yy = act.window.decorView.height - inset - (74 + 58 + k * 3) * dp; TestKit.main { vm.clearSelection() }; touch(listOf(half + 24 * dp to yy)); var hit = false; TestKit.main { hit = (vm.selection as? Selection.Clip)?.id == vm.project!!.clips[0].id }; if (hit) { y = yy; break } }
        check(y > 0, "tap selects the main clip (y ${y.toInt()} of ${dm.heightPixels})")
        TestKit.show(screen(), "tl_selected", 420)
        fun x(ms: Long): Float { var q = 0f; TestKit.main { q = half + (ms - vm.positionMs) * 64f * dp * vm.tlZoom / 1000f }; return q }
        fun len(i: Int): Long { var v = 0L; TestKit.main { v = vm.project!!.clips.getOrNull(i)?.lengthMs ?: 0 }; return v }
        val total0 = len(0) + len(1)
        // Drag the right edge 60 dp to the left: about a second shorter, the rest follows.
        shot = "tl_trim"
        TestKit.main { vm.seek(3000) }; SystemClock.sleep(500)
        val e0 = x(len(0)) - 5 * dp
        touch(listOf(e0 to y, e0 - 64 * dp to y))
        check(len(0) in 2800..3250 && len(1) in 3990L..4030L, "right edge trims by hand (${len(0)}, total ${len(0) + len(1)} of $total0)")
        TestKit.main { val p = vm.project!!; val f = TimelineOps.frameAt(p, p.clips[0].lengthMs); check(p.clips[0].lengthMs == TimelineOps.frameMs(p, f), "on a whole frame") }
        // Left edge.
        TestKit.main { vm.seek(800) }; SystemClock.sleep(500)
        val l0 = len(0); val s0 = x(0) + 5 * dp
        touch(listOf(s0 to y, s0 + 32 * dp to y))
        check(len(0) in (l0 - 650)..(l0 - 350), "left edge trims by hand ($l0 → ${len(0)})")
        // Hold and drag the first clip behind the second.
        TestKit.main { vm.clearSelection(); vm.tlZoom = 0.5f; vm.seek(2500) }; SystemClock.sleep(600)
        var first = ""; TestKit.main { first = vm.project!!.clips[0].id }
        shot = "tl_move"
        touch(listOf(x(1200) to y, x(6200) to y + 20 * dp), holdMs = 900)
        TestKit.main { check(vm.project!!.clips[1].id == first, "hold and drag changes the order") ; vm.undo(); check(vm.project!!.clips[0].id == first, "undo") }
        // Scrub and steps.
        TestKit.main { vm.tlZoom = 1f; vm.seek(2000) }; SystemClock.sleep(500)
        touch(listOf(half + 60 * dp to y - 50 * dp, half - 4 * dp to y - 50 * dp))
        TestKit.main { check(vm.positionMs in 2700..3700, "scroll scrubs (${vm.positionMs})"); val p = vm.project!!; val f = TimelineOps.frameAt(p, vm.positionMs); vm.stepFrame(1); check(TimelineOps.frameAt(p, vm.positionMs) == f + 1, "one frame on"); vm.stepFrame(-1); check(TimelineOps.frameAt(p, vm.positionMs) == f, "one frame back"); vm.fitTimeline(); vm.startPicking(); vm.pickAll() }
        SystemClock.sleep(3500)
        TestKit.show(screen(), "tl_pick", 420)
        TestKit.main { vm.closeProject(); act.finish() }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun c_screens() {
        TestKit.log("== Timeline: screens ==")
        val one = TestKit.asset("person.mp4"); val two = TestKit.asset("take2.mp4"); val m = TestKit.asset("music.m4a")
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(one, two), Project.ASPECT_16_9) }
        check(TestKit.waitFor(60) { vm.project?.clips?.size == 2 }, "project open")
        val dm = act.resources.displayMetrics; val dp = dm.density
        TestKit.main { vm.setTimelineHeight(200f); vm.applyEdit(vm.project!!.copy(audio = listOf(AudioClip(uri = m.toString(), name = "Score", sourceDurationMs = 4000, endMs = 4000)))) }
        TestKit.main { val p = vm.project!!; vm.applyEdit(p.copy(clips = p.clips.mapIndexed { i, c -> if (i == 1) c.copy(startMs = 900) else c })); vm.setCutSound(vm.project!!.clips[1].id, 1, 500, preview = false) }
        SystemClock.sleep(3500); TestKit.show(screen(), "ui_cut", 420)
        TestKit.main { vm.clearSelection(); vm.seek(600); vm.update(com.cineforge.app.engine.GradeParams(lift = listOf(-0.08f, 0f, 0.08f, -0.05f), gain = listOf(0.1f, 0.02f, -0.12f, 0.12f), zoneExp = listOf(0f, 0.8f, 0f, -0.4f, 0f))) }; SystemClock.sleep(1500)
        fun tap(x: Float, yy: Float) { touch(listOf(x * dp to yy * dp)); SystemClock.sleep(2500) }
        TestKit.show(screen(), "ui_dock", 420); touch(listOf(280f * dp to 500f * dp, 90f * dp to 500f * dp)); TestKit.show(screen(), "ui_dock_swiped", 420)
        tap(60f, 606f); TestKit.show(screen(), "ui_bar", 420)
        touch(listOf(290f * dp to 602f * dp, 20f * dp to 602f * dp)); touch(listOf(290f * dp to 602f * dp, 20f * dp to 602f * dp)); TestKit.show(screen(), "ui_bar_end", 420)
        tap(270f, 602f); TestKit.show(screen(), "ui_audio", 420)
        touch(listOf(30f * dp to 602f * dp, 60f * dp to 602f * dp)); tap(110f, 602f); TestKit.show(screen(), "ui_colour", 420); tap(180f, 490f); TestKit.show(screen(), "ui_wheels", 420)
        val top = (dm.heightPixels / dp) - 396f + 22f
        tap(120f, top); TestKit.show(screen(), "ui_zones", 420); tap(200f, top); TestKit.show(screen(), "ui_skin", 420)
        TestKit.main { vm.closeProject(); act.finish() }
    }
}
