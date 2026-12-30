package com.cineforge.app

import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.media3.effect.SmoothPreview
import androidx.media3.transformer.Composition
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.engine.CompositionFactory
import com.cineforge.app.engine.ParamsHolder
import com.cineforge.app.engine.Programs
import com.cineforge.app.model.Project
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** Smooth playback, exact export frame rates, and the export screen. */
@RunWith(AndroidJUnit4::class)
class PlayTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private var running: MainActivity? = null
    private fun open(vararg names: String): EditorViewModel {
        val act = running ?: (ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity).also { running = it }
        lateinit var vm: EditorViewModel
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(names.map { TestKit.asset(it) }, "") }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == names.size }); SystemClock.sleep(8000)
        return vm
    }
    private fun shot(name: String) { for (i in 0 until 10) { ins.uiAutomation.takeScreenshot()?.let { TestKit.show(it.copy(Bitmap.Config.ARGB_8888, false), "play_$name", 400); return }; SystemClock.sleep(1500) } }

    /** Frame times of a file's picture. */
    private fun times(f: File): List<Long> {
        val ex = MediaExtractor(); val out = ArrayList<Long>()
        try {
            ex.setDataSource(f.path); val t = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
            ex.selectTrack(t); while (ex.sampleTime >= 0) { out += ex.sampleTime; if (!ex.advance()) break }
        } finally { ex.release() }
        return out.sorted()
    }

    /** How many frames reach the screen: the old way, and now (each in a run of its own, same emulator). */
    private fun play(name: String, old: Boolean) {
        SmoothPreview.setDepth(if (old) 2 else 4); Programs.keep = !old
        val vm = open("take1.mp4", "take2.mp4")
        TestKit.main { while (vm.playMode != (if (old) 1 else 0)) vm.nextPlayMode(); if (old) vm.shownShort = 1080 }
        SystemClock.sleep(3000)
        for (round in 1..3) {
            TestKit.main { vm.seek(0) }; SystemClock.sleep(4000)
            val a = SmoothPreview.shown(); val t = SystemClock.elapsedRealtime()
            TestKit.main { vm.togglePlay() }
            TestKit.waitFor(45) { !vm.isPlaying && vm.positionMs > 500 }
            val s = (SystemClock.elapsedRealtime() - t) / 1000.0; val n = SmoothPreview.shown() - a
            TestKit.log("PLAY $name round $round: $n frames in ${"%.1f".format(s)} s for ${"%.1f".format(vm.durationMs / 1000f)} s of film, ended at ${vm.positionMs}")
        }
        SystemClock.sleep(2500); shot("paused_$name")
        CrashLog.snapshot().lines().filter { "[play]" in it || "[player]" in it || "stall" in it }.takeLast(12).forEach { TestKit.log("PLAY     $it") }
    }
    /** What the machine is busy with while the preview plays: with the timeline on the screen, and with the picture alone. */
    @Test
    fun a_where() {
        val vm = open("take1.mp4", "take2.mp4")
        for ((name, full) in listOf("timeline" to false, "picture alone" to true)) {
            TestKit.main { vm.fullPreview = full; vm.seek(0) }; SystemClock.sleep(6000)
            val a = SmoothPreview.shown(); val t = SystemClock.elapsedRealtime()
            TestKit.main { vm.togglePlay() }; SystemClock.sleep(6000)
            val top = android.os.ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand("top -H -b -n 1 -d 2 -m 16 -o %CPU,CMD,NAME")).bufferedReader().readLines()
            TestKit.log("PLAY $name: ${SmoothPreview.shown() - a} frames in ${(SystemClock.elapsedRealtime() - t) / 1000.0} s, playing ${vm.isPlaying}")
            top.filter { it.isNotBlank() }.take(24).forEach { TestKit.log("PLAY     $it") }
            TestKit.main { vm.pause() }; SystemClock.sleep(2000)
        }
    }
    @Test fun a_now() = play("now", false)
    @Test fun a_before() = play("before", true)

    private fun rate(file: String, rate: Float, fill: Boolean, clips: Int = 1): Boolean {
        val vm = open(*Array(clips) { file }); val p: Project; val h: ParamsHolder
        var comp: Composition? = null
        TestKit.main { comp = CompositionFactory.build(vm.project!!, vm.testHolder(), 360, Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL, deep = false, rate = rate, fill = fill); vm.closeProject() }; SystemClock.sleep(1500)
        val f = TestKit.export(comp!!, "rate_${file.take(4)}_${rate.toInt()}_$fill$clips")
        val t = times(f); val step = 1_000_000.0 / rate
        val worst = t.zipWithNext { a, b -> abs((b - a) - step) }.maxOrNull() ?: 9e9
        val len = (t.last() - t.first()) / 1e6
        TestKit.log("RATE $file x$clips to ${"%.2f".format(rate)} ${if (fill) "made" else "repeated"}: ${t.size} frames, ${"%.2f".format((t.size - 1) / len)} fps, worst gap error ${"%.2f".format(worst / 1000)} ms, ${"%.2f".format(len)} s")
        return worst < 1500 && abs((t.size - 1) / len - rate) < 0.2
    }

    @Test
    fun b_rates() {
        val bad = ArrayList<String>()
        for ((r, fill) in listOf(30f to false, 60f to false, 60f to true, 24f to true, 25f to false, 50f to true)) if (!rate("wobbly.mp4", r, fill)) bad += "$r $fill"
        if (!rate("wobbly.mp4", 30f, false, clips = 3)) bad += "three clips"
        assertTrue("$bad", bad.isEmpty())
    }

    /** The export screen, then a real export and a sound-only one, through the buttons' own code. */
    @Test
    fun c_export() {
        val vm = open("tall.mp4")
        TestKit.main { vm.testTool = "EXPORT" }; SystemClock.sleep(3000); shot("export_auto")
        TestKit.main { vm.exportAuto = false; vm.exportShortSide = 2160; vm.exportFpsChoice = 30 }; SystemClock.sleep(2000); shot("export_manual")
        TestKit.main { vm.exportFpsChoice = 60; vm.exportMbps = 13f }; SystemClock.sleep(2000); shot("export_60")
        TestKit.main { vm.exportShortSide = 720; vm.exportFpsChoice = 30; vm.exportH264 = true; vm.exportMbps = 6f; vm.export() }; SystemClock.sleep(4000); shot("exporting")
        assertTrue("export", TestKit.waitFor(400) { vm.savedUri != null }); SystemClock.sleep(1500); shot("exported")
        val f = File(TestKit.out, "end.mp4"); TestKit.ctx.contentResolver.openInputStream(vm.savedUri!!)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
        val t = times(f); val sec = (t.last() - t.first()) / 1e6
        TestKit.log("EXPORT video: ${t.size} frames in ${"%.2f".format(sec)} s, ${"%.1f".format(f.length() * 8 / 1e6 / sec)} Mbps (6 asked)")
        TestKit.main { vm.clearSaved(); vm.exportAudioOnly = true }; SystemClock.sleep(1500); shot("export_sound")
        TestKit.main { vm.export() }; assertTrue("sound", TestKit.waitFor(120) { vm.savedUri != null && vm.savedAudio }); SystemClock.sleep(1000)
        val g = File(TestKit.out, "end.m4a"); TestKit.ctx.contentResolver.openInputStream(vm.savedUri!!)!!.use { i -> g.outputStream().use { i.copyTo(it) } }
        val ex = MediaExtractor(); ex.setDataSource(g.path); val fm = ex.getTrackFormat(0)
        TestKit.log("EXPORT sound: ${ex.trackCount} track, ${fm.getString(MediaFormat.KEY_MIME)}, ${fm.getLong(MediaFormat.KEY_DURATION) / 1000} ms, ${g.length() / 1000} kB")
        assertTrue(ex.trackCount == 1 && abs((t.size - 1) / sec - 30) < 0.2); ex.release()
    }
}
