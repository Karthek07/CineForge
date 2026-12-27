package com.cineforge.app

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cineforge.app.model.Project
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Auto captions on synthetic speech ("Hello world. This is a test of automatic captions."). */
@RunWith(AndroidJUnit4::class)
class ZCaptionsTest {
    @Test
    fun captionsFromSpeech() {
        val sp = runCatching { TestKit.asset("speech.mp4") }.getOrNull()
        if (sp == null) { TestKit.log("(no speech asset: captions not tested)"); return }
        lateinit var vm: EditorViewModel
        TestKit.main { vm = EditorViewModel(TestKit.ctx.applicationContext as Application) }
        TestKit.log("== Captions ==")
        TestKit.main { vm.downloadCaptionModel() }
        Thread.sleep(500)
        assertTrue("model download stuck", TestKit.waitFor(600) { vm.captionBusy == null })
        assertTrue("model not ready: ${vm.message}", vm.captionsReady)
        val t0 = System.currentTimeMillis()
        val segs = com.cineforge.app.engine.Captions.transcribe(TestKit.ctx, sp.toString(), 0L, 6000L, "en", {})
        val txt = segs.joinToString(" | ") { "${it.startMs}-${it.endMs}: ${it.text}" }
        TestKit.log("captions (${(System.currentTimeMillis() - t0) / 1000}s): $txt")
        val auto = com.cineforge.app.engine.Captions.transcribe(TestKit.ctx, sp.toString(), 0L, 6000L, null, {})
        TestKit.log("captions, language detected: ${auto.joinToString(" | ") { it.text }}")
        val low = txt.lowercase()
        assertTrue("captions don't match the speech: $txt", low.contains("hello") || low.contains("test") || low.contains("caption"))
        TestKit.main { vm.createProject(listOf(sp), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 1 })
        TestKit.main { vm.makeCaptions("en", "bold") }
        Thread.sleep(500)
        assertTrue("captions stuck", TestKit.waitFor(600) { vm.captionBusy == null })
        TestKit.log("make captions: ${vm.message} (count ${vm.captionCount})")
        assertTrue("no captions added: ${vm.message}", vm.captionCount > 0)
        TestKit.log("== captions: OK ==")
        // Let go of the preview player's decoders (the emulator has very few) before the next test.
        TestKit.main { vm.testReleasePreview() }
    }
}
