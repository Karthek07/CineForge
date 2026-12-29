package com.cineforge.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The main screen with a vertical film, as the owner sees it. */
@RunWith(AndroidJUnit4::class)
class MainTest {
    @Test
    fun vertical() {
        val ins = InstrumentationRegistry.getInstrumentation()
        val b = BitmapFactory.decodeFile(TestKit.asset("scene.png").path); val w = b.height * 9 / 16
        val f = File(TestKit.ctx.filesDir, "tall.jpg"); f.outputStream().use { Bitmap.createBitmap(b, (b.width - w) / 2, 0, w, b.height).compress(Bitmap.CompressFormat.JPEG, 95, it) }
        // The emulator's own launcher often hangs and puts a box over the app.
        for (c in listOf("settings put global hide_error_dialogs 1", "am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")) ins.uiAutomation.executeShellCommand(c).close()
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var vm: EditorViewModel
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(Uri.fromFile(f), Uri.fromFile(f)), "") }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 2 })
        val t0 = SystemClock.elapsedRealtime()
        // How long the first picture takes, with nobody touching anything.
        val seen = TestKit.waitFor(90) {
            SystemClock.sleep(1000)
            ins.uiAutomation.takeScreenshot()?.copy(Bitmap.Config.ARGB_8888, false)?.let { s -> (0 until s.width * 74 / 100 step 5).count { x -> val c = s.getPixel(x, s.height * 27 / 100); Color.red(c) + Color.green(c) + Color.blue(c) > 110 } > 20 } == true
        }
        TestKit.log("MAIN first picture: $seen after ${(SystemClock.elapsedRealtime() - t0) / 1000} s, playing ${vm.isPlaying}")
        val bad = ArrayList<String>()
        fun look(name: String, centre: Boolean = true) {
            var raw: Bitmap? = null; for (i in 0 until 10) { raw = ins.uiAutomation.takeScreenshot(); if (raw != null) break; SystemClock.sleep(1500) }
            if (raw == null) { TestKit.log("MAIN $name: no screenshot"); bad += "$name (no screenshot)"; return }
            val s = raw.copy(Bitmap.Config.ARGB_8888, false); TestKit.show(s, "main_$name", 340)
            // Left and right edge of the picture, on a line through the upper part of it.
            var lo = s.width; var hi = 0
            for (y in s.height * 22 / 100..s.height * 32 / 100 step 7) for (x in 0 until s.width * 74 / 100) { val c = s.getPixel(x, y); if (Color.red(c) + Color.green(c) + Color.blue(c) > 110) { lo = minOf(lo, x); hi = maxOf(hi, x) } }
            val left = lo.toFloat() / s.width
            TestKit.log("MAIN $name: frame ${vm.project?.aspect}, picture starts at ${"%.2f".format(left)}"); if (centre && (left > 0.45f || left < 0.05f && !name.startsWith("full"))) bad += name
        }
        if (vm.project?.aspect != "9:16") bad += "frame ${vm.project?.aspect}"
        look("start")
        for (a in listOf("16:9", "")) {
            TestKit.main { vm.setAspect(a) }; SystemClock.sleep(6000); look("frame_${a.ifEmpty { "original" }}".replace(":", "x"))
            for (n in 1..3) {
                TestKit.main { vm.fullPreview = true }; SystemClock.sleep(8000); look("full_${a.replace(":", "x")}_$n")
                TestKit.main { vm.fullPreview = false }; SystemClock.sleep(8000); look("back_${a.replace(":", "x")}_$n")
            }
        }
        TestKit.main { vm.select(Selection.Clip(vm.project!!.clips[0].id)) }; SystemClock.sleep(2500); look("clip")
        for (t in listOf("ADJUST", "PRIMARIES", "SHAKE")) { TestKit.main { vm.testTool = t }; SystemClock.sleep(3500); look(t) }
        TestKit.main { vm.testTool = "" }
        fun dump(cmd: String, keep: Regex) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand(cmd)).bufferedReader().readLines().filter { keep.containsMatchIn(it) }.takeLast(60).forEach { TestKit.log("SURF " + it.take(170)) }
        TestKit.ctx.filesDir.walkTopDown().filter { it.name == "events.txt" }.forEach { f2 -> f2.readLines().filter { "[surface]" in it || "[player]" in it }.takeLast(60).forEach { TestKit.log("SURF ev $it") } }
        dump("logcat -d -t 6000", Regex("BLASTBufferQueue|rejecting|EGL_BAD|FinalShader|dropping frame"))
        assertTrue("$bad", bad.isEmpty())
    }
}
