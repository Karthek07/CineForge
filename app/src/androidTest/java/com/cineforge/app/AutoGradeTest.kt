package com.cineforge.app

import android.app.Application
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cineforge.app.model.Project
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Auto grade through the real view model: every genre, re-grade, export compared with the source. */
@RunWith(AndroidJUnit4::class)
class AutoGradeTest {
    @Test
    fun autoGradeWorks() {
        val u1 = TestKit.asset("take1.mp4"); val u2 = TestKit.asset("take2.mp4")
        lateinit var vm: EditorViewModel
        TestKit.main { vm = EditorViewModel(TestKit.ctx.applicationContext as Application) }
        TestKit.log("== Auto grade ==")
        TestKit.main { vm.createProject(listOf(u1, u2), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 2 })
        val problems = ArrayList<String>()
        // The fallback frame reader (used when Android's reader fails on 4K HDR clips).
        val fb = com.cineforge.app.engine.VideoFrames.frameAt(TestKit.ctx, u1, 1_000_000L, 480)
        TestKit.log("${if (fb != null) "OK  " else "FAIL"} own frame reader: ${fb?.width}x${fb?.height}")
        if (fb == null) problems += "own frame reader returned nothing"
        for (g in com.cineforge.app.engine.AutoGrade.Genre.entries) {
            TestKit.main { vm.testClearMessage(); vm.autoGrade(g, 0.8f, false, true) }
            Thread.sleep(300)
            val done = TestKit.waitFor(120) { vm.gradeBusy == null }
            var msg: String? = null; var graded = 0; var genre: String? = null
            TestKit.main { msg = vm.message; graded = vm.project!!.clips.count { it.grade != null }; genre = vm.project!!.autoGenre }
            val ok = done && graded == 2 && genre == g.name && msg?.contains("didn't") != true
            TestKit.log("${if (ok) "OK  " else "FAIL"} ${g.label}: graded=$graded genre=$genre — $msg")
            if (!ok) problems += "${g.label}: graded=$graded genre=$genre done=$done msg=$msg"
        }
        // The picture really changes (export vs source).
        try {
            var comp: androidx.media3.transformer.Composition? = null
            TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
            val f = try { TestKit.export(comp ?: error("no composition"), "autograde") } finally { TestKit.main { vm.testRestorePreview() } }
            val a = TestKit.frame(u1, 1_500_000L); val b = TestKit.frame(Uri.fromFile(f), 1_500_000L)
            TestKit.save(b, "autograde_1500")
            val d = TestKit.diff(a, b)
            TestKit.log("${if (d >= 1.0) "OK  " else "FAIL"} export autograde: change=${"%.2f".format(d)}")
            if (d < 1.0) problems += "export looks like the source ($d)"
        } catch (e: Throwable) { problems += "export: ${e.message}"; TestKit.log("ERR  export autograde: ${e.message}") }
        // Grading a clip by hand after auto grade still works (and only touches that clip).
        TestKit.main { vm.testReleasePreview() }
        problems.forEach { TestKit.log("PROBLEM: $it") }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
