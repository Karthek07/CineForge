package com.cineforge.app

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.SpeedParameters
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.effect.FrameDropEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cineforge.app.engine.TimelapseEffect
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One export ingredient at a time, with progress logged, to tell "slow" from "stuck". */
@RunWith(AndroidJUnit4::class)
class AExportIsolationTest {

    private fun speed(s: Float) = SpeedParameters(object : SpeedProvider {
        override fun getSpeed(timeUs: Long) = s
        override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
    }, false)

    private fun run(name: String, item: EditedMediaItem, compEffects: Effects? = null, sec: Int = 150): String {
        val f = File(TestKit.out, "iso_$name.mp4"); f.delete()
        val b = Composition.Builder(EditedMediaItemSequence.withAudioAndVideoFrom(listOf(item)))
        if (compEffects != null) b.setEffects(compEffects)
        val comp = b.build()
        val done = CountDownLatch(1)
        var err: ExportException? = null
        var t: Transformer? = null
        TestKit.main {
            t = Transformer.Builder(TestKit.ctx).setVideoMimeType(MimeTypes.VIDEO_H264).setMaxDelayBetweenMuxerSamplesMs(C.TIME_UNSET)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) { done.countDown() }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) { err = exportException; done.countDown() }
                }).build().also { it.start(comp, f.absolutePath) }
        }
        val start = System.currentTimeMillis()
        var last = -1
        while (!done.await(10, TimeUnit.SECONDS)) {
            var p = -1
            TestKit.main { val ph = ProgressHolder(); if (t?.getProgress(ph) == Transformer.PROGRESS_STATE_AVAILABLE) p = ph.progress }
            TestKit.log("     iso $name: ${(System.currentTimeMillis() - start) / 1000}s progress=$p%")
            if (System.currentTimeMillis() - start > sec * 1000L) {
                TestKit.main { t?.cancel() }
                return "STUCK at $p% (was $last% 10 s earlier)"
            }
            last = p
        }
        err?.let { return "ERROR ${it.errorCodeName}: ${it.message}" }
        return "OK ${(System.currentTimeMillis() - start) / 1000}s, ${TestKit.durationMs(f)} ms"
    }

    @Test
    fun exportIngredients() {
        val uri = TestKit.asset("take1.mp4")
        val mi = MediaItem.fromUri(uri)
        val results = linkedMapOf<String, String>()
        TestKit.log("== Export isolation ==")
        results["plain"] = run("plain", EditedMediaItem.Builder(mi).build())
        results["speed4"] = run("speed4", EditedMediaItem.Builder(mi).setSpeed(speed(4f)).build())
        results["speed4_noaudio"] = run("speed4_noaudio", EditedMediaItem.Builder(mi).setRemoveAudio(true).setSpeed(speed(4f)).build())
        results["framedrop24_comp"] = run("framedrop24_comp", EditedMediaItem.Builder(mi).build(), Effects(emptyList(), listOf(FrameDropEffect.createDefaultFrameDropEffect(24f))))
        results["framedrop24_item"] = run("framedrop24_item", EditedMediaItem.Builder(mi).setEffects(Effects(emptyList(), listOf(FrameDropEffect.createDefaultFrameDropEffect(24f)))).build())
        results["timelapse_effect"] = run("timelapse_effect", EditedMediaItem.Builder(mi).setRemoveAudio(true).setEffects(Effects(emptyList(), listOf(TimelapseEffect(2, true, 4f)))).build())
        results["speed4_drop30_comp"] = run("speed4_drop30_comp", EditedMediaItem.Builder(mi).setRemoveAudio(true).setSpeed(speed(4f)).build(),
            Effects(emptyList(), listOf(FrameDropEffect.createDefaultFrameDropEffect(30f))))
        results["speed4_timelapse_drop30_item"] = run("speed4_timelapse_drop30_item", EditedMediaItem.Builder(mi).setRemoveAudio(true).setSpeed(speed(4f))
            .setEffects(Effects(emptyList(), listOf(TimelapseEffect(2, true, 4f), FrameDropEffect.createDefaultFrameDropEffect(30f)))).build())
        results["plain_again"] = run("plain_again", EditedMediaItem.Builder(mi).build())
        results.forEach { (k, v) -> TestKit.log("ISO  $k: $v") }
        assertTrue("Stuck / failed: ${results.filterValues { !it.startsWith("OK") }}", results.values.all { it.startsWith("OK") })
    }
}
