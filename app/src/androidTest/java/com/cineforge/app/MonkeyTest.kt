package com.cineforge.app

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.cineforge.app.model.AudioClip
import com.cineforge.app.model.Project
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/**
 * Somebody who taps everything: for [MIN] minutes it taps, drags and swipes what is on the screen, prefers what it has not
 * touched yet, plays, undoes, turns the phone, leaves and comes back. Every step is in the log, so a crash can be repeated.
 */
@RunWith(AndroidJUnit4::class)
class MonkeyTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private lateinit var vm: EditorViewModel
    private lateinit var r: Random
    private val seen = HashMap<String, Int>()
    private val messages = LinkedHashSet<String>()
    private var photo = false
    private fun sh(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand(c)).use { it.readBytes().decodeToString().trim() }
    private fun now(): MainActivity? { var a: MainActivity? = null; TestKit.main { a = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull() as? MainActivity }; return a }

    private fun roots(v: View, out: ArrayList<Pair<RootForTest, View>>) { if (v is RootForTest) out += v to v; if (v is ViewGroup) for (i in 0 until v.childCount) roots(v.getChildAt(i), out) }
    private class Spot(val node: SemanticsNode, val name: String, val b: Rect, val click: Boolean, val slide: Boolean, val scroll: Boolean, val type: Boolean)
    /** What can be used in the window on top. */
    private fun spots(): List<Spot> {
        val o = ArrayList<Spot>()
        TestKit.main {
            val w = WindowInspector.getGlobalWindowViews().filter { it.isShown && it.width > 0 }; val rs = ArrayList<Pair<RootForTest, View>>()
            for (v in w.asReversed()) { roots(v, rs); if (rs.isNotEmpty()) break }
            for ((root, v) in rs) {
                val at = IntArray(2); v.getLocationOnScreen(at)
                fun words(n: SemanticsNode, d: Int): String = (n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") ?: "").ifBlank { if (d > 3) "" else n.children.joinToString(" ") { words(it, d + 1) }.trim() }
                fun go(n: SemanticsNode) {
                    val q = n.boundsInWindow; val b = Rect(q.left.toInt() + at[0], q.top.toInt() + at[1], q.right.toInt() + at[0], q.bottom.toInt() + at[1])
                    val c = n.config; val click = c.getOrNull(SemanticsActions.OnClick) != null; val slide = c.getOrNull(SemanticsActions.SetProgress) != null; val scroll = c.getOrNull(SemanticsActions.ScrollBy) != null; val type = c.getOrNull(SemanticsActions.SetText) != null
                    if (b.width() > 4 && b.height() > 4 && (click || slide || scroll || type)) o += Spot(n, words(n, 0).take(36), b, click, slide, scroll, type)
                    n.children.forEach { go(it) }
                }
                go(root.semanticsOwner.rootSemanticsNode)
            }
        }
        return o
    }

    private fun touch(x0: Float, y0: Float, x1: Float, y1: Float, ms: Long, hold: Long = 0) {
        val t0 = SystemClock.uptimeMillis()
        fun ev(a: Int, x: Float, y: Float) { val e = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), a, x, y, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN; runCatching { ins.uiAutomation.injectInputEvent(e, false) }; e.recycle() }
        ev(MotionEvent.ACTION_DOWN, x0, y0); if (hold > 0) SystemClock.sleep(hold)
        val n = (ms / 16).toInt().coerceAtLeast(1); for (i in 1..n) { SystemClock.sleep(16); if (x0 != x1 || y0 != y1) ev(MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / n, y0 + (y1 - y0) * i / n) }
        ev(MotionEvent.ACTION_UP, x1, y1)
    }
    private fun pinch(b: Rect) {
        val t0 = SystemClock.uptimeMillis(); val cx = b.exactCenterX(); val cy = b.exactCenterY(); val from = b.width() * (0.1f + r.nextFloat() * 0.3f); val to = b.width() * (0.1f + r.nextFloat() * 0.3f)
        val p = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun ev(a: Int, n: Int, d: Float) { val c = Array(2) { i -> MotionEvent.PointerCoords().apply { x = cx + (if (i == 0) -d else d); y = cy + (if (i == 0) -d else d) * 0.3f; pressure = 1f; size = 1f } }
            val e = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), a, n, p, c, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0); runCatching { ins.uiAutomation.injectInputEvent(e, false) }; e.recycle() }
        ev(MotionEvent.ACTION_DOWN, 1, from); ev(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, from)
        for (i in 1..14) { SystemClock.sleep(16); ev(MotionEvent.ACTION_MOVE, 2, from + (to - from) * i / 14) }
        ev(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, to); ev(MotionEvent.ACTION_UP, 1, to)
    }

    private fun open() { sh("am start -n com.cineforge.app/.MainActivity"); for (i in 0 until 40) { SystemClock.sleep(500); if (now() != null) return } }
    private fun fresh() {
        val act = now() ?: run { open(); now()!! }
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]
            if (photo) vm.createPhotoProject(TestKit.asset("coffee.jpg")) else vm.createProject(listOf(TestKit.asset("take1.mp4"), TestKit.asset("person.mp4"), TestKit.asset("scene.png"), TestKit.asset("tall.mp4")), Project.ASPECT_16_9) }
        TestKit.waitFor(90) { vm.project?.clips?.size == (if (photo) 1 else 4) }; SystemClock.sleep(3000)
        if (!photo) TestKit.main { vm.project?.let { p -> vm.applyEdit(p.copy(audio = listOf(AudioClip(uri = TestKit.asset("music.m4a").toString(), name = "Score", sourceDurationMs = 40000, endMs = 6000)))) } }
        if (!photo) { TestKit.main { vm.addOverlays(listOf(TestKit.asset("scene.png"))) }; TestKit.waitFor(60) { vm.project?.overlays?.isNotEmpty() == true } }
        SystemClock.sleep(1500); TestKit.log("NEW PROJECT")
    }

    /** Every time the screen doesn't answer for 6 s: what each thread is doing then, and how long it took in the end. */
    private fun hangs() = Thread {
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        while (true) {
            val ok = java.util.concurrent.CountDownLatch(1); h.post { ok.countDown() }; val t0 = SystemClock.elapsedRealtime(); var said = 0
            while (!ok.await(6, java.util.concurrent.TimeUnit.SECONDS)) if (said++ < 2) {
                TestKit.log("HANG ${(SystemClock.elapsedRealtime() - t0) / 1000} s, native ${android.os.Debug.getNativeHeapAllocatedSize() / 1048576} MB")
                for ((t, st) in Thread.getAllStackTraces()) { val top = st.take(16).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }
                    if (st.isEmpty() || (t.name != "main" && (top.startsWith("MessageQueue.nativePollOnce") || top.startsWith("Object.wait") || top.startsWith("Unsafe.park") || top.startsWith("VMStack") || top.startsWith("Thread.sleep") || top.startsWith("CountDownLatch")))) continue
                    TestKit.log("     [${t.name}] ${top.take(700)}") }
            }
            if (said > 0) TestKit.log("HANG over after ${(SystemClock.elapsedRealtime() - t0) / 1000} s"); SystemClock.sleep(1000)
        }
    }.apply { name = "hangs"; isDaemon = true }.start()

    private val left = ArrayList<String>()
    /** Every tool gets its turn: something suitable is selected, the playhead goes somewhere, the tool opens. */
    private fun jump(n: Int) {
        val audio = setOf("AUDIO_VOLUME", "AUDIO_FADE", "AUDIO_TRIM", "AUDIO_POSITION")
        val over = setOf("OVERLAY", "KEY", "SHAPE", "SCENE")
        val clip = setOf("CLIP_TRIM", "CLIP_SPEED", "CLIP_VOLUME", "TRANSFORM", "STABILIZE", "REFRAME", "CROP", "KEYFRAMES")
        if (left.isEmpty()) left += (if (photo) PHOTO else com.cineforge.app.ui.Tool.entries.map { it.name }.filter { it != "SELFTEST" }).shuffled(r)
        val t = left.removeAt(0); val a = now() ?: return
        TestKit.main { vm = ViewModelProvider(a)[EditorViewModel::class.java]; vm.testTool = null; val p = vm.project
            if (p != null && !photo) { vm.clearSelection()
                when { t in audio -> p.audio.randomOrNull(r)?.let { vm.select(Selection.Audio(it.id)) }; t in over -> p.overlays.randomOrNull(r)?.let { vm.select(Selection.Clip(it.id)) }; t == "TRANSITION" -> vm.selectNearestCut()
                    t in clip || r.nextBoolean() -> p.clips.randomOrNull(r)?.let { vm.select(Selection.Clip(it.id)) } }
                vm.seek((vm.durationMs * r.nextFloat()).toLong()) } }
        SystemClock.sleep(300); TestKit.main { if (vm.project != null) vm.testTool = t }; TestKit.log("$n TOOL $t"); SystemClock.sleep(900)
    }

    private fun run(seed: Int, minutes: Int, photo: Boolean = false) {
        this.photo = photo; r = Random(seed); sh("settings put global hide_error_dialogs 1"); sh("settings put secure immersive_mode_confirmations confirmed")
        CrashLog.clearReports(); hangs(); open(); SystemClock.sleep(3000); fresh()
        val end = SystemClock.elapsedRealtime() + minutes * 60_000L; var n = 0; var out = 0; var errs = 0; var undoBad = 0; var lastBack = 0
        while (SystemClock.elapsedRealtime() < end) {
            n++
            val a = now()
            if (a == null) { out++; sh("input keyevent BACK"); SystemClock.sleep(900); if (now() == null) { open(); SystemClock.sleep(800) }; continue }
            if (n % 25 == 0) {   // what the app says and whether it holds together
                var pr: Project? = null; TestKit.main { vm = ViewModelProvider(a)[EditorViewModel::class.java]; pr = vm.project; vm.message?.let { if (messages.add(it.take(200))) TestKit.log("SAYS ${it.take(200).replace('\n', ' ')}") } }
                if (pr == null && r.nextInt(3) == 0) { fresh(); continue }
                val f = File(TestKit.ctx.filesDir, "diag/freeze.txt"); if (f.exists()) { TestKit.log("FREEZE after $n: " + f.readText().lines().filter { it.startsWith("FREEZE") || it.contains("    at ") }.take(22).joinToString(" < ") { it.trim().removePrefix("at ") }); f.delete() }
                val e = File(TestKit.ctx.filesDir, "diag/error.txt"); if (e.exists()) { errs++; TestKit.log("ERROR after $n: " + e.readText().lines().filter { it.contains("Exception") || it.contains("Caused") || it.contains("Error") }.take(6).joinToString(" | ") { it.take(220) }); e.delete() }
                val s = File(TestKit.ctx.filesDir, "diag/stall.txt"); if (s.exists()) { TestKit.log("STALL after $n: " + s.readText().lines().firstOrNull { it.startsWith("STALL") }); s.delete() }
            }
            if (n % 150 == 0) { val rt = Runtime.getRuntime(); TestKit.log("STEP $n, places ${seen.size}, java ${(rt.totalMemory() - rt.freeMemory()) / 1048576} MB, native ${android.os.Debug.getNativeHeapAllocatedSize() / 1048576} MB") }
            if (n % 16 == 0) { runCatching { jump(n) }.onFailure { TestKit.log("$n jump: ${it.message}") }; continue }
            when (r.nextInt(100)) {
                0 -> { TestKit.log("$n away and back"); sh("input keyevent HOME"); SystemClock.sleep(1200L + r.nextInt(3000)); open(); continue }
                1 -> { TestKit.log("$n turn"); TestKit.main { a.requestedOrientation = if (r.nextBoolean()) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }; SystemClock.sleep(1500); continue }
                2 -> { TestKit.log("$n made anew"); TestKit.main { a.recreate() }; SystemClock.sleep(2500); continue }
                in 3..6 -> { TestKit.log("$n undo / redo"); TestKit.main { vm = ViewModelProvider(a)[EditorViewModel::class.java]; repeat(1 + r.nextInt(6)) { if (r.nextInt(3) == 0) vm.redo() else vm.undo() } }; SystemClock.sleep(200); continue }
                in 7..9 -> { TestKit.log("$n play"); TestKit.main { vm = ViewModelProvider(a)[EditorViewModel::class.java]; if (vm.project != null) vm.togglePlay() }; SystemClock.sleep(r.nextInt(1500).toLong()); continue }
                10 -> if (n - lastBack > 40) { lastBack = n; TestKit.log("$n back"); sh("input keyevent BACK"); SystemClock.sleep(700); continue }
                11 -> { // undo everything and redo everything: the project must come back the same
                    TestKit.main { vm = ViewModelProvider(a)[EditorViewModel::class.java]
                        val p0 = vm.project; if (p0 != null && vm.canUndo) { var k = 0; while (vm.canUndo && k < 400) { vm.undo(); k++ }; var m = 0; while (vm.canRedo && m < k) { vm.redo(); m++ }
                            val p1 = vm.project; if (p1 != null && p0.copy(updatedAt = 0) != p1.copy(updatedAt = 0)) { undoBad++; TestKit.log("UNDO differs after $k back, $m forward: ${diff(p0, p1)}") } } }
                    SystemClock.sleep(500); continue }
            }
            val all = runCatching { spots() }.getOrElse { SystemClock.sleep(300); emptyList() }.filter { s -> SKIP.none { s.name.contains(it, true) } }
            if (all.isEmpty()) { SystemClock.sleep(400); if (n % 5 == 0) sh("input keyevent BACK"); continue }
            // The less a thing was used, the more likely it is now.
            val pick = List(5) { all[r.nextInt(all.size)] }.minBy { (seen[it.name + it.click] ?: 0) + r.nextFloat() }
            seen[pick.name + pick.click] = (seen[pick.name + pick.click] ?: 0) + 1
            val b = pick.b; val x = b.left + b.width() * (0.15f + 0.7f * r.nextFloat()); val y = b.top + b.height() * (0.15f + 0.7f * r.nextFloat())
            val what = r.nextInt(100)
            val did = when {
                pick.type && what < 60 -> { TestKit.main { runCatching { pick.node.config.getOrNull(SemanticsActions.SetText)?.action?.invoke(androidx.compose.ui.text.AnnotatedString(WORDS[r.nextInt(WORDS.size)])) } }; "type" }
                pick.slide && what < 70 -> { TestKit.main { runCatching { val g = pick.node.config[SemanticsProperties.ProgressBarRangeInfo].range; pick.node.config[SemanticsActions.SetProgress].action?.invoke(when (r.nextInt(4)) { 0 -> g.start; 1 -> g.endInclusive; else -> g.start + r.nextFloat() * (g.endInclusive - g.start) }) } }; "set" }
                pick.scroll && !pick.click && what < 70 -> { val d = if (b.width() > b.height()) 0 else 1; val len = (if (d == 0) b.width() else b.height()) * 0.6f * (if (r.nextInt(3) == 0) 1 else -1); val cx = b.exactCenterX() - (if (d == 0) len / 2 else 0f); val cy = b.exactCenterY() - (if (d == 1) len / 2 else 0f); touch(cx, cy, cx + (if (d == 0) len else 0f), cy + (if (d == 1) len else 0f), 180); "swipe" }
                what < 72 -> { touch(x, y, x, y, 30); "tap" }
                what < 86 -> { touch(x, y, x + (r.nextFloat() - 0.5f) * 700, y + (if (r.nextInt(3) == 0) (r.nextFloat() - 0.5f) * 500 else 0f), 120L + r.nextInt(500)); "drag" }
                what < 91 -> { touch(x, y, x, y, 30, 650); "hold" }
                what < 95 -> { touch(x, y, x + (r.nextFloat() - 0.5f) * 600, y, 400, 600); "hold+drag" }
                what < 98 -> { touch(x, y, x, y, 20); SystemClock.sleep(60); touch(x, y, x, y, 20); "double tap" }
                else -> { pinch(b); "pinch" }
            }
            TestKit.log("$n $did '${pick.name.replace('\n', ' ')}' ${x.toInt()},${y.toInt()}")
            SystemClock.sleep(if (r.nextInt(12) == 0) 1500 else 60L + r.nextInt(260))
        }
        TestKit.log("DONE seed $seed: $n steps, ${seen.size} different places, left the app $out times, $errs preview errors, $undoBad undo differences")
        assertTrue("undo differences", undoBad == 0)
    }

    private fun diff(a: Project, b: Project): String {
        val j = kotlinx.serialization.json.Json { encodeDefaults = true }; val x = j.encodeToString(Project.serializer(), a); val y = j.encodeToString(Project.serializer(), b)
        val i = x.zip(y).indexOfFirst { it.first != it.second }.let { if (it < 0) minOf(x.length, y.length) else it }
        return "at $i  <${x.substring((i - 60).coerceAtLeast(0), (i + 60).coerceAtMost(x.length))}>  <${y.substring((i - 60).coerceAtLeast(0), (i + 60).coerceAtMost(y.length))}>"
    }

    @Test fun video1() = run(11, MIN)
    @Test fun video2() = run(22, MIN)
    @Test fun video3() = run(33, MIN)
    @Test fun video4() = run(44, MIN)
    @Test fun video5() = run(55, MIN)
    @Test fun video6() = run(66, MIN)
    @Test fun photo1() = run(71, MIN, photo = true)
    @Test fun photo2() = run(82, MIN, photo = true)

    private companion object {
        const val MIN = 28
        val PHOTO = listOf("FILTERS", "PRESETS", "ADJUST", "CURVES", "WHEELS", "HSL", "EFFECTS", "LENS", "CINEMA", "FOCUS", "NIGHT", "RAYS", "HAZE", "GOLDEN", "TILT", "POV", "FILMGATE", "CROP", "MASKS", "LOOKS", "SAVE")
        val WORDS = listOf("", "Hi", "  ", "Amarudu", "నమస్తే సినిమా", "A very long title that does not fit on one line of any phone, whatever its size may be", "12", "-5", "1e9", "🎬🔥", "\"quotes\" & <tags>\nsecond line")
        /** Leaves the app, needs the internet for minutes, or ends the run. */
        val SKIP = listOf("Sign out", "Open freesound", "Open huggingface", "Report a problem", "Back up all", "Restore", "Share")
    }
}
