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
        for (t in listOf("ADJUST", "PRIMARIES", "WHEELS", "CURVES", "FILTERS", "MASKS", "SHAKE", "CLIP_TRIM", "CLIP_SPEED", "KEYFRAMES")) { TestKit.main { vm.testTool = t }; SystemClock.sleep(3500); look(t) }
        TestKit.main { vm.clearSelection(); vm.selectNearestCut() }; SystemClock.sleep(3500); look("TRANSITION")
        TestKit.main { vm.clearSelection(); vm.testTool = ""
            vm.applyEdit(vm.project!!.copy(audio = listOf(AudioClip(uri = TestKit.asset("music.m4a").toString(), name = "Score", sourceDurationMs = 4000, endMs = 4000)))); vm.addOverlays(listOf(TestKit.asset("scene.png"))) }
        TestKit.waitFor(40) { vm.project?.overlays?.isNotEmpty() == true }; SystemClock.sleep(3000); TestKit.main { vm.clearSelection() }; SystemClock.sleep(3000); look("full_tracks")
        TestKit.main { vm.setAspect("16:9") }; SystemClock.sleep(6000); look("wide", false)
        TestKit.main { vm.fullPreview = true }; SystemClock.sleep(8000); look("wide_full", false)
        TestKit.main { vm.fullPreview = false }; SystemClock.sleep(8000); look("wide_back", false)
        TestKit.main { vm.setAspect("") }; SystemClock.sleep(6000); look("end")
        assertTrue("$bad", bad.isEmpty())
    }
}
