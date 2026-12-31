package com.cineforge.app

import android.content.Intent
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.model.AudioClip
import com.cineforge.app.model.Project
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Bugs that were found by reading and by the random-use test; each has to stay fixed. */
@RunWith(AndroidJUnit4::class)
class FixTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private lateinit var act: MainActivity
    private lateinit var vm: EditorViewModel
    private fun sh(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand(c)).use { it.readBytes().decodeToString().trim() }
    private fun <T> on(f: () -> T): T { var r: T? = null; TestKit.main { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun ok(t: String) = TestKit.log("OK $t")
    private fun film(vararg a: String) {
        on { vm.createProject(a.map { TestKit.asset(it) }, Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(90) { vm.project?.clips?.size == a.size }); SystemClock.sleep(2500)
    }

    @Test
    fun all() {
        sh("settings put global hide_error_dialogs 1")
        act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        vm = on { ViewModelProvider(act)[EditorViewModel::class.java] }

        film("take1.mp4", "person.mp4"); val first = on { vm.project!!.id }
        // Undo while the new piece is selected.
        on { vm.addOverlays(listOf(TestKit.asset("scene.png"))) }; assertTrue(TestKit.waitFor(60) { vm.project!!.overlays.size == 1 && vm.selection is Selection.Clip })
        on { vm.undo() }; assertEquals(Selection.None, on { vm.selection }); on { vm.redo() }; assertEquals(1, on { vm.project!!.overlays.size }); on { vm.undo() }; ok("undo lets go of a piece that is gone")

        // A sound of 60 ms.
        val a = AudioClip(uri = TestKit.asset("music.m4a").toString(), name = "Click", sourceDurationMs = 60, endMs = 60)
        on { vm.applyEdit(vm.project!!.copy(audio = listOf(a))); vm.setAudioTrim(a.id, 0L, 60L); vm.setAudioTrim(a.id, 50L, 10L) }
        on { vm.project!!.audio[0] }.let { assertTrue("$it", it.startMs in 0..60 && it.endMs in 1..60) }; on { vm.undo(); vm.undo(); vm.undo() }; ok("trimming a very short sound")

        // An export that is cancelled in its first moment, then one that is cancelled while another waits.
        SystemClock.sleep(1500); on { vm.export(); vm.cancelExport() }; assertEquals(false, on { vm.exporting }); SystemClock.sleep(12_000); ok("cancelled at once: the app lives")
        on { vm.export() }; SystemClock.sleep(3000); on { vm.export() }; assertEquals(1, on { vm.exportQueue.size }); on { vm.clearMessage(); vm.cancelExport() }; SystemClock.sleep(1500)
        assertTrue("the next one starts", on { vm.exporting && vm.exportQueue.isEmpty() }); on { vm.cancelExport() }; ok("cancelled: the waiting film starts")
        assertTrue("no half films", TestKit.ctx.cacheDir.listFiles()!!.none { it.name.startsWith("amarudu_") })
        assertTrue("the preview is back", TestKit.waitFor(40) { vm.player.playbackState == androidx.media3.common.Player.STATE_READY }); on { vm.togglePlay() }
        assertTrue("it plays", TestKit.waitFor(40) { vm.player.isPlaying }); ok("after cancelling, the preview plays again")

        // Leaving the app.
        sh("input keyevent HOME"); SystemClock.sleep(2000); assertEquals("still playing behind another app", false, on { vm.player.playWhenReady }); ; on { vm.player.play() }; SystemClock.sleep(1500); assertEquals("something started it behind another app", false, on { vm.player.playWhenReady }); ok("silent outside the app")
        sh("am start -n com.cineforge.app/.MainActivity"); SystemClock.sleep(3000)
        on { vm.togglePlay() }; assertTrue("plays again after coming back", TestKit.waitFor(40) { vm.player.playWhenReady && vm.player.isPlaying }); on { vm.togglePlay() }; ok("plays again after coming back")

        // Something slow is still being added when another film is opened.
        val n = on { vm.project!!.clips.size }; on { vm.addClips(listOf(TestKit.asset("tall.mp4"), TestKit.asset("wobbly.mp4"))); vm.closeProject() }; assertNull(on { vm.project })
        film("take2.mp4"); SystemClock.sleep(4000); assertEquals("only its own clip", 1, on { vm.project!!.clips.size }); assertNotEquals(first, on { vm.project!!.id }); ok("nothing lands in the wrong film")
        on { vm.closeProject(); vm.openProject(first) }; assertTrue(TestKit.waitFor(30) { vm.project?.id == first }); assertEquals(n, on { vm.project!!.clips.size })
        assertTrue("pictures of other films are gone", on { vm.thumbs.keys.none { it.contains("take2") } }); ok("memory of closed films is given back")

        // The number of a deleted film's name is not used twice.
        on { vm.closeProject() }; SystemClock.sleep(1500); val names = on { vm.projects.map { it.name } }; on { vm.deleteProject(first) }; SystemClock.sleep(1500); film("scene.png")
        assertTrue("$names + ${on { vm.project!!.name }}", on { vm.project!!.name } !in (names - "Project 1")); on { vm.closeProject() }; SystemClock.sleep(1500)
        assertEquals(on { vm.projects.map { it.name } }.toSet().size, on { vm.projects.size }); ok("names are used once")
        // Files of deleted films go after a day; used, new and unreadable ones stay.
        val dir = TestKit.ctx.filesDir; val films = com.cineforge.app.model.ProjectStore(TestKit.ctx).list(); val uri = films[0].clips[0].uri
        fun put(f: File, old: Boolean): File { f.parentFile!!.mkdirs(); f.writeText("x"); if (old) f.setLastModified(System.currentTimeMillis() - 3 * 86_400_000L); return f }
        val gone = listOf(put(File(dir, "imports/pr_gone_1.mp4"), true), put(File(dir, "proxies/q_gone_9.mp4"), true), put(File(dir, "ai/fill_gone.mp4"), true), put(File(dir, "voice/voice_gone.m4a"), true), put(File(dir, "restored/gone1/media/1.mp4"), true))
        File(dir, "restored/gone1").setLastModified(System.currentTimeMillis() - 3 * 86_400_000L)
        val stay = listOf(put(com.cineforge.app.engine.Proxies.fileFor(TestKit.ctx, uri), true), put(File(dir, "imports/pr_new_1.mp4"), false), put(File(dir, "ai/song_history.wav"), true))
        com.cineforge.app.engine.Bake.sweepFiles(TestKit.ctx, films.drop(1)); assertTrue("one can't be read: all stay", gone.all { it.exists() })
        com.cineforge.app.engine.Bake.sweepFiles(TestKit.ctx, films); assertTrue("${gone.map { it.exists() }}", gone.none { it.exists() }); assertTrue("${stay.map { it.exists() }}", stay.all { it.exists() }); stay.forEach { it.delete() }; ok("unused big files are cleared")
        val d = File(TestKit.ctx.filesDir, "diag"); assertTrue("crash report", !File(d, "crash.txt").exists())
    }
}
