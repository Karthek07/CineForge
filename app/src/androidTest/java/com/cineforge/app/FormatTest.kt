package com.cineforge.app

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.model.Project
import com.cineforge.app.model.Word
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import kotlin.math.abs

/** Every kind of video: HDR, 10 bit, ProRes, uncompressed sound, and HDR films with other clips in them. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class FormatTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val problems = ArrayList<String>()
    private fun check(ok: Boolean, what: String) { TestKit.log("${if (ok) "OK  " else "FAIL"} $what"); if (!ok) problems += what }
    private lateinit var vm: EditorViewModel
    private fun done() = assertTrue(problems.joinToString("; "), problems.isEmpty())

    private fun open(vararg u: Uri, aspect: String = Project.ASPECT_16_9) {
        TestKit.main { if (!::vm.isInitialized) vm = EditorViewModel(TestKit.ctx.applicationContext as Application); vm.createProject(u.toList(), aspect) }
        check(TestKit.waitFor(60) { vm.project?.clips?.map { it.uri } == u.map { it.toString() } }, "project open")
    }

    private fun export(name: String): File? = try {
        var comp: androidx.media3.transformer.Composition? = null
        TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
        try { TestKit.export(comp ?: error("no composition"), name, sec = 900, stuckSec = 240) } finally { TestKit.main { vm.testRestorePreview() } }
    } catch (e: Throwable) { check(false, "export $name: ${e.message}"); null }

    private fun f(x: File, ms: Long) = TestKit.frame(Uri.fromFile(x), ms * 1000, 640, 360)
    private fun screen(): Bitmap { for (i in 0 until 25) { ins.uiAutomation.takeScreenshot()?.let { return it }; SystemClock.sleep(800) }; return Bitmap.createBitmap(32, 64, Bitmap.Config.ARGB_8888) }

    /** The clips drawn onto a carrier, in a standard film. */
    private fun carried(name: String, vararg u: Uri): File? {
        open(*u); SystemClock.sleep(5000)
        com.cineforge.app.engine.HdrMix.testCarrier = TestKit.asset("black_sdr.mp4").toString()
        return try { export(name) } finally { com.cineforge.app.engine.HdrMix.testCarrier = null
            CrashLog.snapshot().lines().filter { it.contains("hdr-mix") || it.contains("second-picture") || it.contains("latch") }.takeLast(40).forEach { TestKit.log("     ${it.take(220)}") } }
    }
    private fun mean(b: Bitmap): Int { var s = 0L; var n = 0; for (y in 0 until b.height step 6) for (x in 0 until b.width step 6) { s += Color.green(b.getPixel(x, y)); n++ }; return (s / n).toInt() }

    @Test
    fun a_prores() {
        TestKit.log("== ProRes with 24-bit sound ==")
        val u = TestKit.asset("prores.mov")
        TestKit.main { vm = EditorViewModel(TestKit.ctx.applicationContext as Application); vm.createProject(listOf(u), Project.ASPECT_16_9) }
        check(TestKit.waitFor(200) { vm.project?.clips?.size == 1 }, "opened"); var c = ""; var n = Uri.EMPTY
        TestKit.main { vm.project?.clips?.firstOrNull()?.let { c = "${it.width}x${it.height} ${it.lengthMs}ms ${it.fps}fps sound ${it.hasAudio}"; n = Uri.parse(it.uri) }; vm.message?.let { TestKit.log("     says $it") } }
        CrashLog.snapshot().lines().filter { it.contains("[import") }.takeLast(4).forEach { TestKit.log("     $it") }
        check(c.startsWith("960x540 1000ms"), "the copy: $c"); TestKit.show(TestKit.frame(n, 500_000, 960, 540), "prores")
        val s = com.cineforge.app.engine.AudioLab.decode(TestKit.ctx, n.toString()); val o = 0.125f
        fun peak(x: com.cineforge.app.engine.AudioLab.Stereo?) = x?.l?.maxOf { abs(it) } ?: 0f
        check(s != null && abs(peak(s) - o) < 0.03f && s.size in 46000..52000, "its 24-bit sound is in the copy (${s?.size}, peak ${peak(s)})")
        val h = com.cineforge.app.engine.MediaImport.open(TestKit.ctx, TestKit.asset("h264_pcm24.mov"), { false }) {}; val hs = com.cineforge.app.engine.AudioLab.decode(TestKit.ctx, h.toString())
        check(hs != null && abs(peak(hs) - o) < 0.03f, "H.264 with 24-bit sound: ${h.lastPathSegment}, ${hs?.size}, peak ${peak(hs)}"); TestKit.frame(h, 300_000)
        export("prores")?.let { check(mean(f(it, 500)) > 40, "exports (${mean(f(it, 500))})") }
        done()
    }

    @Test
    fun b_hdrKinds() {
        TestKit.log("== HLG and HDR10 as second pictures ==")
        val got = HashMap<String, Int>()
        for (k in listOf("hlg", "pq")) { carried("kind_$k", TestKit.asset("$k.mp4"))?.let { val p = f(it, 500); TestKit.show(p, "kind_$k"); got[k] = mean(p) }
            TestKit.main { TestKit.log("     $k transfer ${vm.project?.clips?.firstOrNull()?.colorTransfer}") } }
        TestKit.log("     brightness $got"); check((got["hlg"] ?: 0) > 30 && (got["pq"] ?: 0) > 30 && abs(got["hlg"]!! - got["pq"]!!) < 30, "both look alike $got")
        done()
    }

    /** Which order leaves a carried shot black? */
    @Test
    fun c_carriedOrder() {
        TestKit.log("== carried shots after a photo ==")
        val v1 = TestKit.asset("take1.mp4"); val v2 = TestKit.asset("person.mp4"); val ph = TestKit.asset("scene.png")
        for ((n, l) in listOf("photo_video" to listOf(ph, v2), "video_photo_video" to listOf(v2, ph, v1), "three" to listOf(v1, ph, v2))) {
            val x = carried("order_$n", *l.toTypedArray()) ?: continue; var t = 0L; val m = ArrayList<Int>()
            var lens = listOf<Long>(); TestKit.main { lens = vm.project!!.clips.map { it.lengthMs } }
            for (q in lens) { for (k in 1..5) m += mean(f(x, t + q * k / 6)); t += q }
            check(m.all { it > 25 }, "$n $m")
        }
        done()
    }
}
