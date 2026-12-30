package com.cineforge.app

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cineforge.app.engine.VideoFrames
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Decoders that fail in the middle of a video must never take the app down. */
@RunWith(AndroidJUnit4::class)
class DecodeTest {
    @Test
    fun damagedVideos() {
        check(org.opencv.android.OpenCVLoader.initLocal()); val why = java.util.concurrent.ConcurrentHashMap<String, Int>(); val pics = AtomicInteger()
        // Copies with random damage in the picture data: the decoder gives up at a different moment each time.
        val rnd = java.util.Random(7)
        val files = listOf("hlg.mp4", "person.mp4", "take1.mp4").flatMap { n ->
            val src = File(Uri.parse(TestKit.asset(n).toString()).path!!).readBytes()
            (0 until 4).map { k -> val b = src.copyOf(); val from = src.size / 8; val to = src.size * 3 / 4
                repeat(20 + k * 60) { val p = from + rnd.nextInt(to - from); for (i in 0 until 24) if (p + i < to) b[p + i] = rnd.nextInt(256).toByte() }
                File(TestKit.ctx.cacheDir, "bad_${k}_$n").also { it.writeBytes(b) } }
        } + listOf("hlg.mp4", "person.mp4").map { File(Uri.parse(TestKit.asset(it).toString()).path!!) }
        val good = AtomicInteger(); val failed = AtomicInteger(); val until = System.currentTimeMillis() + 200_000
        (0 until 4).map { t -> Thread {
            val r = java.util.Random(t.toLong())
            while (System.currentTimeMillis() < until) {
                val f = files[r.nextInt(files.size)]
                runCatching { VideoFrames.decode(TestKit.ctx, Uri.fromFile(f), 0L, 3_000_000L, 320, color = true, isCancelled = { System.currentTimeMillis() > until }) { _, m -> m.release(); pics.incrementAndGet() } }.onSuccess { good.incrementAndGet() }.onFailure { failed.incrementAndGet(); why.merge("${f.name.takeLast(9)} ${it.javaClass.simpleName} ${it.message?.take(50)}", 1, Int::plus) }
                if ((good.get() + failed.get()) % 25 == 0) TestKit.log("DECODE ${good.get()} read, ${failed.get()} given up")
            }
        }.also { it.start() } }.forEach { it.join() }
        why.entries.sortedByDescending { it.value }.take(8).forEach { TestKit.log("DECODE why ${it.value} x ${it.key}") }
        TestKit.log("DECODE done: ${pics.get()} pictures, ${good.get()} read, ${failed.get()} given up, app still alive")
    }

    /** The emulator's HEVC decoder breaks on this 10-bit video each time: hundreds of tries, four at once. */
    @Test
    fun breakingDecoder() {
        check(org.opencv.android.OpenCVLoader.initLocal()); val f = TestKit.asset("hlg.mp4"); val tries = AtomicInteger(); val broke = AtomicInteger(); val until = System.currentTimeMillis() + 170_000
        (0 until 4).map { Thread {
            while (System.currentTimeMillis() < until) {
                runCatching { VideoFrames.decode(TestKit.ctx, f, 0L, 100_000L, 64, color = false, isCancelled = { System.currentTimeMillis() > until }) { _, m -> m.release(); throw IllegalArgumentException("enough") } }
                    .onFailure { if (it !is IllegalArgumentException) broke.incrementAndGet() }
                if (tries.incrementAndGet() % 50 == 0) TestKit.log("BREAK ${tries.get()} tries, decoder broke ${broke.get()} times")
            }
        }.also { it.start() } }.forEach { it.join() }
        TestKit.log("BREAK done: ${tries.get()} tries, decoder broke ${broke.get()} times, app still alive")
    }
}
