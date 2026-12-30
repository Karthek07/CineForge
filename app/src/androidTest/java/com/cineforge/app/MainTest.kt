package com.cineforge.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.model.AudioClip
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The main screen with a vertical video at the owner's screen size: how big the picture is, on the main screen and in every kind of tool. */
@RunWith(AndroidJUnit4::class)
class MainTest {
    @Test
    fun vertical() {
        val ins = InstrumentationRegistry.getInstrumentation()
        for (c in listOf("settings put global hide_error_dialogs 1", "am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")) ins.uiAutomation.executeShellCommand(c).close()
        val tall = TestKit.asset("tall.mp4")
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var vm: EditorViewModel
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(tall, tall), "") }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 2 })
        val bad = ArrayList<String>()
        fun shot(): Bitmap? { for (i in 0 until 12) { ins.uiAutomation.takeScreenshot()?.let { return it.copy(Bitmap.Config.ARGB_8888, false) }; SystemClock.sleep(1500) }; return null }
        fun lit(s: Bitmap, x: Int, y: Int): Boolean { val c = s.getPixel(x, y); return Color.red(c) + Color.green(c) + Color.blue(c) > 100 }
        /** Left edge and share of the screen height of the picture (9:16, centred). */
        fun look(name: String, measure: Boolean = true) {
            var s = shot() ?: run { bad += "$name (no screenshot)"; return }
            var share = 0f; var left = 1f
            for (k in 0 until 6) {
                val xs = (0 until s.width * 74 / 100 step 2).filter { x -> (24..36 step 3).count { y -> lit(s, x, s.height * y / 100) } >= 3 }
                left = (xs.minOrNull() ?: s.width).toFloat() / s.width; share = (1f - 2f * left) * s.width * 16f / 9f / s.height
                if (!measure || left < 0.9f) break
                SystemClock.sleep(3000); s = shot() ?: break
            }
            TestKit.show(s, "main_$name", 340)
            TestKit.log("MAIN $name: picture is ${"%.1f".format(share * 100)}% of the screen high, starts at ${"%.2f".format(left)}")
            if (measure && share !in 0.465f..0.7f) bad += "$name ${"%.2f".format(share)}"
        }
        SystemClock.sleep(9000); look("start")
        TestKit.main { vm.select(Selection.Clip(vm.project!!.clips[0].id)) }; SystemClock.sleep(2500); look("clip")
        for (t in listOf("ADJUST", "CLIP_TRIM", "KEYFRAMES", "VOICE")) { TestKit.main { vm.testTool = t }; SystemClock.sleep(3500); look(t) }
        TestKit.main { vm.clearSelection(); vm.testTool = "" }; SystemClock.sleep(2000); TestKit.main { vm.selectNearestCut() }; SystemClock.sleep(5000); look("TRANSITION")
        TestKit.main { vm.clearSelection(); vm.testTool = ""
            vm.applyEdit(vm.project!!.copy(audio = listOf(AudioClip(uri = TestKit.asset("music.m4a").toString(), name = "Score", sourceDurationMs = 4000, endMs = 4000)))); vm.addOverlays(listOf(TestKit.asset("scene.png"))) }
        TestKit.waitFor(40) { vm.project?.overlays?.isNotEmpty() == true }; SystemClock.sleep(3000); TestKit.main { vm.clearSelection() }; SystemClock.sleep(3000); look("full_tracks")
        /** Seconds until the picture's left edge is where it belongs. */
        fun until(name: String, low: Float, high: Float, side: Boolean = false) {
            val t0 = SystemClock.elapsedRealtime(); var left = 1f; var last: Bitmap? = null
            while (SystemClock.elapsedRealtime() - t0 < 60000) {
                val s = shot() ?: continue; last = s; if ((s.width > s.height) != side) { left = 1f; continue }
                left = 1f
                for (x in 0 until s.width * 74 / 100 step 2) if ((22..46 step 2).count { k -> lit(s, x, s.height * k / 100) } >= 2) { left = x.toFloat() / s.width; break }
                if (left in low..high) break
                SystemClock.sleep(700)
            }
            last?.let { TestKit.show(it, "main_$name", 340) }
            TestKit.log("MAIN $name: right after ${(SystemClock.elapsedRealtime() - t0) / 1000} s, starts at ${"%.2f".format(left)}"); if (left !in low..high) { bad += name; CrashLog.snapshot().lines().takeLast(25).forEach { TestKit.log("MAIN     $it") } }
        }
        // The frame's shape, back and forth, with a colour change right behind it (a redraw while it still loads).
        for (n in 1..4) {
            TestKit.main { vm.setAspect("16:9"); vm.update(vm.params.copy(exposure = 0.02f * n)) }; SystemClock.sleep(120); TestKit.main { vm.update(vm.params.copy(exposure = 0.03f * n)) }; until("wide$n", 0.22f, 0.36f)
            TestKit.main { vm.setAspect(""); vm.update(vm.params.copy(exposure = 0.01f * n)) }; SystemClock.sleep(400); TestKit.main { vm.update(vm.params.copy(exposure = 0f)) }; until("tall$n", 0.12f, 0.215f)
        }
        TestKit.main { vm.setAspect("16:9") }; until("wide", 0.22f, 0.36f)
        TestKit.main { vm.fullPreview = true }; until("wide_full", 0.33f, 0.46f, true)
        TestKit.main { vm.fullPreview = false }; until("wide_back", 0.22f, 0.36f)
        TestKit.main { vm.setAspect("") }; until("end", 0.12f, 0.215f)
        for (k in 0 until 2) { TestKit.main { com.cineforge.app.ui.dockTest = if (k == 0) 0 else 4 }; SystemClock.sleep(2000); look("bar$k") }
        TestKit.main { com.cineforge.app.ui.dockTest = null }
        assertTrue("$bad", bad.isEmpty())
    }
}
