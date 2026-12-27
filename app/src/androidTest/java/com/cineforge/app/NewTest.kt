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

/** v9.6: words, new background, 3D photo, templates, movie sounds, upscale. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class NewTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val problems = ArrayList<String>()
    private fun check(ok: Boolean, what: String) { TestKit.log("${if (ok) "OK  " else "FAIL"} $what"); if (!ok) problems += what }
    private lateinit var vm: EditorViewModel
    private fun done() = assertTrue(problems.joinToString("; "), problems.isEmpty())

    private fun open(vararg u: Uri, aspect: String = Project.ASPECT_16_9) {
        TestKit.main { if (!::vm.isInitialized) vm = EditorViewModel(TestKit.ctx.applicationContext as Application); vm.createProject(u.toList(), aspect) }
        check(TestKit.waitFor(60) { vm.project?.clips?.size == u.size }, "project open")
    }

    private fun export(name: String): File? = try {
        var comp: androidx.media3.transformer.Composition? = null
        TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
        try { TestKit.export(comp ?: error("no composition"), name, sec = 900, stuckSec = 240) } finally { TestKit.main { vm.testRestorePreview() } }
    } catch (e: Throwable) { check(false, "export $name: ${e.message}"); null }

    private fun f(x: File, ms: Long) = TestKit.frame(Uri.fromFile(x), ms * 1000, 640, 360)
    private fun screen(): Bitmap { for (i in 0 until 25) { ins.uiAutomation.takeScreenshot()?.let { return it }; SystemClock.sleep(800) }; return Bitmap.createBitmap(32, 64, Bitmap.Config.ARGB_8888) }

    @Test
    fun a_words() {
        TestKit.log("== Words ==")
        val one = TestKit.asset("person.mp4")
        open(one)
        val len = TestKit.durationMs(File(one.path!!))
        val ws = listOf("We", "were", "um", "never", "alone", "tonight.").mapIndexed { i, t -> Word(200L + i * 300, 420L + i * 300, t) }
        TestKit.main { vm.testScript(vm.project!!.clips[0].uri, ws); vm.testCaptions(ws, 0, 0xFFD54A) }
        check(TestKit.waitFor(30) { vm.project!!.overlays.any { it.words.isNotEmpty() } }, "captions made")
        export("cap_highlight")?.let { TestKit.show(f(it, 1250), "cap_highlight"); check(TestKit.diff(f(it, 500), f(it, 1250)) > 0.5, "caption changes with the words") }
        for ((i, n) in listOf(1 to "pop", 2 to "box", 3 to "glow")) { TestKit.main { vm.restyleCaptions(i, 0x7CF29C) }; export("cap_$n")?.let { TestKit.show(f(it, 1250), "cap_$n") } }
        var t0 = 0L; TestKit.main { t0 = vm.project!!.totalMs(); vm.cutFillers() }
        TestKit.main { val t = vm.project!!.totalMs(); check(t0 - t in 150..700, "um cut: $t0 → $t (file $len)"); check(vm.said().sumOf { it.words.size } == 5, "words left ${vm.said().sumOf { it.words.size }}") }
        done()
    }

    @Test
    fun z_screens() {
        TestKit.log("== Screens ==")
        val one = TestKit.asset("person.mp4")
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(one), Project.ASPECT_16_9) }
        check(TestKit.waitFor(60) { vm.project?.clips?.size == 1 }, "project open")
        val text = "We were never alone out there and I knew it the moment the lights went out over the valley that night."
        TestKit.main { vm.testScript(vm.project!!.clips[0].uri, text.split(" ").mapIndexed { i, w -> Word(100L + i * 150, 230L + i * 150, w) }); vm.setScript(text) }
        for (t in com.cineforge.app.ui.Tool.entries.filter { it.name in setOf("SCRIPT", "CAPTIONS", "VOICE", "PLACE", "PHOTO3D", "MOVIESOUND") }) {
            TestKit.main { vm.testTool = t.name }; SystemClock.sleep(3500); TestKit.show(screen(), "tool_${t.name}", 420)
        }
        TestKit.main { vm.closeProject(); act.finish() }
        done()
    }
}
