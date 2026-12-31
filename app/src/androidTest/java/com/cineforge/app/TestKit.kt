package com.cineforge.app

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Shared helpers: test media, exports, frame comparison, a results log pulled by CI. */
object TestKit {
    const val TAG = "AmaruduTest"
    val ctx: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    val out: File by lazy { File(ctx.getExternalFilesDir(null), "testout").apply { deleteRecursively(); mkdirs() } }
    private val results = StringBuilder()

    fun log(line: String) {
        Log.i(TAG, line)
        synchronized(results) { results.append(line).append('\n') }
        File(out, "results.txt").appendText(line + "\n")
    }

    fun asset(name: String): Uri {
        val f = File(ctx.filesDir, "test_$name")
        if (!f.exists()) InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { i -> f.outputStream().use { i.copyTo(it) } }
        return Uri.fromFile(f)
    }

    fun main(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    /** Polls [cond] (read on the main thread) until true or [sec] pass. */
    fun waitFor(sec: Int, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + sec * 1000L
        while (System.currentTimeMillis() < end) {
            var ok = false
            main { ok = runCatching(cond).getOrDefault(false) }
            if (ok) return true
            Thread.sleep(200)
        }
        return false
    }

    /** Exports [comp] (H.264) and returns the file, or throws with the export error. */
    /**
     * Exports with progress logged every 15 s. Fails only if the export errors, makes no progress
     * for [stuckSec] (a real stall), or exceeds [sec] in total (too slow even for the emulator).
     */
    fun export(comp: Composition, name: String, sec: Int = 900, stuckSec: Int = 200): File {
        androidx.media3.effect.DebugTraceUtil.enableTracing = true; androidx.media3.effect.DebugTraceUtil.reset()
        val f = File(out, "$name.mp4"); f.delete()
        val done = CountDownLatch(1)
        var err: ExportException? = null
        var t: Transformer? = null
        main {
            t = Transformer.Builder(ctx)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setAudioMixerFactory(com.cineforge.app.engine.SafeAudioMixer.Factory())
                .setMaxDelayBetweenMuxerSamplesMs(androidx.media3.common.C.TIME_UNSET)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) { done.countDown() }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) { err = exportException; done.countDown() }
                }).build().also { it.start(comp, f.absolutePath) }
        }
        val start = System.currentTimeMillis()
        var lastMasks = -1L; var lastP = -2; var lastChange = start
        while (!done.await(15, TimeUnit.SECONDS)) {
            var p = -1
            main { val ph = androidx.media3.transformer.ProgressHolder(); if (t?.getProgress(ph) == Transformer.PROGRESS_STATE_AVAILABLE) p = ph.progress }
            val now = System.currentTimeMillis()
            val masks = com.cineforge.app.engine.LiveMasks.exported
            // The muxer's progress comes in bursts; analysed frames count as progress too.
            if (p != lastP || masks != lastMasks) { lastP = p; lastMasks = masks; lastChange = now }
            log("     export $name: ${(now - start) / 1000}s, $p%, masks $masks")
            if (now - lastChange in 60_000L..75_000L) { runCatching { androidx.media3.effect.DebugTraceUtil.generateTraceSummary() }.getOrElse { "$it" }.chunked(900).take(60).forEach { log("TRACE $it") }; dumpThreads(); dumpLog() }
            if (now - lastChange > stuckSec * 1000L) { main { t?.cancel() }; error("export $name STUCK at $p% for ${stuckSec}s") }
            if (now - start > sec * 1000L) { main { t?.cancel() }; error("export $name too slow (${sec}s, at $p%)") }
        }
        err?.let { throw AssertionError("export $name failed: ${it.errorCodeName}: ${it.message} / ${it.cause}", it) }
        check(f.length() > 1000) { "export $name produced an empty file" }
        log("     export $name took ${(System.currentTimeMillis() - start) / 1000}s")
        return f
    }

    /** What every busy thread is doing (a stalled export). */
    private fun dumpThreads() {
        for ((t, st) in Thread.getAllStackTraces()) {
            if (st.isEmpty()) continue
            val top = st.take(14).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }
            val ours = listOf("Transformer", "Effect", "ExoPlayer", "Loader", "Codec", "pool").any { t.name.contains(it, true) }
            if (!ours) if (top.startsWith("MessageQueue.nativePollOnce") || top.startsWith("Object.wait") && !t.name.contains("ffect") || top.startsWith("Unsafe.park") || top.startsWith("VMStack")) continue
            log("     [${t.name} ${t.state}] ${top.take(700)}")
        }
        CrashLog.snapshot().lines().takeLast(40).forEach { log("     event: ${it.take(200)}") }
    }

    /** The system's log of this app: decoders, encoders, the player. */
    private fun dumpLog() = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time", "-t", "1500"))
        p.inputStream.bufferedReader().readLines().filterNot { it.contains(TAG) || it.contains("EGL_emulation") || it.contains("nativeloader") }.takeLast(260).forEach { Log.i(TAG, "SYS " + it.take(230)); Thread.sleep(3) }
    }

    fun frame(uri: Uri, us: Long, w: Int = 320, h: Int = 180): Bitmap {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            return r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, w, h) ?: error("no frame at $us in $uri")
        } finally { r.release() }
    }

    fun durationMs(f: File): Long {
        val r = MediaMetadataRetriever()
        try { r.setDataSource(f.absolutePath); return r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: -1 } finally { r.release() }
    }

    /** Mean absolute difference per channel (0..255) between two bitmaps (resized to the first). */
    fun diff(a: Bitmap, b0: Bitmap): Double {
        val b = if (b0.width != a.width || b0.height != a.height) Bitmap.createScaledBitmap(b0, a.width, a.height, true) else b0
        val pa = IntArray(a.width * a.height); a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height)
        val pb = IntArray(pa.size); b.getPixels(pb, 0, a.width, 0, 0, a.width, a.height)
        var d = 0.0
        for (i in pa.indices) {
            val x = pa[i]; val y = pb[i]
            d += abs(((x shr 16) and 255) - ((y shr 16) and 255)) + abs(((x shr 8) and 255) - ((y shr 8) and 255)) + abs((x and 255) - (y and 255))
        }
        return d / (pa.size * 3.0)
    }

    fun save(b: Bitmap, name: String) { File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }

    /** Puts a small copy of the picture into the log (base64 JPEG in numbered pieces), to look at after the run. */
    fun show(b: Bitmap, name: String, w: Int = 560) {
        val k = Bitmap.createScaledBitmap(b, w, (w * b.height / b.width).coerceAtLeast(1), true)
        val o = java.io.ByteArrayOutputStream(); k.compress(Bitmap.CompressFormat.JPEG, 82, o)
        val t = android.util.Base64.encodeToString(o.toByteArray(), android.util.Base64.NO_WRAP)
        t.chunked(3000).forEachIndexed { i, c -> Log.i(TAG, "PIC $name $i $c"); Thread.sleep(15) }
    }

    /** "grade-…" / effect errors the engine logged since [mark] (CrashLog keeps recent events). */
    fun engineErrors(): String = CrashLog.snapshot().lines().filter {
        (it.contains("grade-") || it.contains("ERROR") || it.contains("Exception") || it.contains("Error:")) && !it.contains("selftest")
    }.takeLast(8).joinToString(" | ")
}
