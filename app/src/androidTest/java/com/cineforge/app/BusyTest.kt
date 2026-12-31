package com.cineforge.app

import android.content.Intent
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.media3.effect.SmoothPreview
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.model.Project
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * A slow graphics chip: it is kept busy longer than Media3 waits (5 s here, half a second on a phone) while the app goes to
 * the background, the playhead jumps, and the project is closed. (Nothing A142, 9.13.0: "Error processing video frames".)
 */
@RunWith(AndroidJUnit4::class)
class BusyTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private fun sh(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand(c)).use { it.readBytes().decodeToString().trim() }
    private fun errors() = CrashLog.diagnostics(TestKit.ctx).lines().count { it.contains("[player]") && it.contains("PlaybackException") && !it.startsWith("ERROR") }
    private lateinit var act: MainActivity
    private lateinit var vm: EditorViewModel
    private fun shown() = SmoothPreview.shown()
    /** What the watchdog saw since the last call: the chip here is busy far longer (7 s) than on any phone, so this is only told. */
    private fun froze(at: String) { val f = File(TestKit.ctx.filesDir, "diag/freeze.txt"); if (f.exists()) { TestKit.log("FROZE at $at: " + f.readText().lines().filter { it.startsWith("FREEZE") || it.contains("    at ") }.take(26).joinToString(" < ") { it.trim().removePrefix("at ").substringAfterLast("androidx.media3.") }); f.delete() } }
    private fun plays(): Boolean {
        TestKit.main { vm.seek(0); vm.player.play() }; val a = shown(); var ok = false
        for (i in 0 until 60) { SystemClock.sleep(500); if (shown() > a + 15) { ok = true; break }; if (i % 10 == 9) TestKit.main { TestKit.log("  waiting: shown ${shown() - a}, state ${vm.player.playbackState}, playing ${vm.player.isPlaying}, at ${vm.player.currentPosition}, error ${vm.player.playerError?.cause}") } }
        if (!ok) { TestKit.log(CrashLog.diagnostics(TestKit.ctx).lines().takeLast(14).joinToString("\n") { "  | " + it.take(170) }); Thread.getAllStackTraces().entries.filter { (t, _) -> t.name.contains("GL", true) || t.name.contains("Effect", true) || t.name.contains("Playback", true) || t.name.contains("Composition", true) }.forEach { (t, st) -> TestKit.log("  # ${t.name} ${t.state} " + st.take(9).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }) } }
        TestKit.main { vm.player.pause() }; return ok
    }
    private fun back() { sh("am start -n com.cineforge.app/.MainActivity"); SystemClock.sleep(4000) }

    private fun open() {
        sh("settings put global hide_error_dialogs 1")
        act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(TestKit.asset("take1.mp4")), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 1 }); SystemClock.sleep(5000); assertTrue("plays at first", plays())
    }
    private fun away(): Int { val e = errors(); assertTrue("busy", SmoothPreview.busy(7000)); SystemClock.sleep(200); sh("input keyevent HOME"); SystemClock.sleep(9500); return errors() - e }

    @Test
    fun slowPhone() {
        open()
        val e2 = errors(); assertTrue("busy", SmoothPreview.busy(7000)); SystemClock.sleep(100); TestKit.main { vm.seek(1500) }; SystemClock.sleep(9500); assertEquals(0, errors() - e2); assertTrue("plays after the jump", plays()); TestKit.log("OK a jump while the chip is busy"); froze("jump")
        val n = away(); TestKit.log("RESULT new: background while busy -> $n errors"); back(); assertEquals(0, n); assertTrue("plays after coming back", plays()); TestKit.log("OK the picture goes away while the chip is busy: no error, and it plays again"); froze("background")
        val e3 = errors(); assertTrue("busy", SmoothPreview.busy(7000)); SystemClock.sleep(100); TestKit.main { vm.closeProject() }; SystemClock.sleep(9500); assertEquals(0, errors() - e3); TestKit.log("OK closing while the chip is busy"); froze("closing")
    }

    /** For comparison only: what Media3 does by itself. */
    @Test
    fun oldWay() { open(); SmoothPreview.patient = false; try { TestKit.log("RESULT old: background while busy -> ${away()} errors") } finally { SmoothPreview.patient = true } }

    @Test
    fun reports() {
        act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        SystemClock.sleep(3000); CrashLog.clearReports(); for (i in 0 until 120) CrashLog.log("test", "line $i of a longer history")
        CrashLog.error("player", IllegalStateException("made up by the test")); SystemClock.sleep(500)
        // The preview's own trouble is in the report, but the app does not claim that it closed.
        assertTrue(CrashLog.diagnostics(TestKit.ctx).contains("--- error.txt")); assertNull(CrashLog.pendingReport()); TestKit.log("OK no 'closed unexpectedly' for a preview that recovered")
        TestKit.main { CrashLog.send(act) }; SystemClock.sleep(2500)
        val f = File(TestKit.ctx.cacheDir, "reports").listFiles()!!.single(); TestKit.log("REPORT ${f.name} ${f.length()} bytes"); assertTrue(f.length() > 4096 && f.readText().contains("last events")); TestKit.log("OK the whole report goes out as a file")
    }
}
