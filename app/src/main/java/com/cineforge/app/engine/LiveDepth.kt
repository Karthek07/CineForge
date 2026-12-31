package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.dnn.Dnn
import org.opencv.dnn.Net
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Per-frame depth maps from MiDaS v2.1 small (MIT, Intel ISL; bundled ONNX, run with OpenCV DNN on
 * the CPU). 256×256, 1 = near, 0 = far. Preview: async, the latest finished map is shown. Export:
 * computed for every frame. Normalised with a smoothed range + temporal blend, so it doesn't flicker.
 */
class LiveDepth(private val ctx: Context) {
    companion object {
        const val N = 256
        private const val ASSET = "models/midas_small.onnx"
        private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "live-depth").apply { priority = Thread.NORM_PRIORITY - 1 } }
        @Volatile private var net: Net? = null
        @Volatile private var failed = false

        fun available(ctx: Context): Boolean = !failed && runCatching { ctx.assets.open(ASSET).close(); true }.getOrDefault(false)

        @Volatile private var usedAt = 0L
        val loaded get() = net != null
        /** Lets the model go when nobody asked for it since [idleMs] (called by [Ort] while nobody works). */
        fun free(idleMs: Long): Boolean = if (net != null && android.os.SystemClock.elapsedRealtime() - usedAt >= idleMs) { net = null; true } else false

        @Synchronized private fun net(ctx: Context): Net? {
            usedAt = android.os.SystemClock.elapsedRealtime()
            net?.let { return it }
            if (failed) return null
            return runCatching {
                check(OpenCVLoader.initLocal())
                val f = File(ctx.filesDir, "models/midas_small.onnx")
                if (!f.exists() || f.length() < 1000) {
                    f.parentFile?.mkdirs()
                    ctx.assets.open(ASSET).use { i -> f.outputStream().use { i.copyTo(it) } }
                }
                Dnn.readNetFromONNX(f.absolutePath).also { net = it }
            }.onFailure { failed = true; com.cineforge.app.CrashLog.error("depth-model", it) }.getOrNull()
        }
    }

    @Volatile private var job: Future<*>? = null
    @Volatile private var latest: FloatArray? = null
    @Volatile var version = 0
        private set
    private var lastSig = 0L
    private var same = 0
    private var lo = Float.NaN
    private var hi = Float.NaN

    fun frame(grab: () -> Bitmap, realtime: Boolean, onReady: () -> Unit): FloatArray? {
        if (!realtime) {
            latest = compute(grab()) ?: latest
            version++
            return latest
        }
        val j = job
        if (j == null || j.isDone) {
            val bmp = grab()
            // The same paused frame: nothing new to measure.
            var sig = 7L; val row = IntArray(bmp.width)
            for (y in 0 until bmp.height step 9) { bmp.getPixels(row, 0, bmp.width, 0, y, bmp.width, 1); for (x in row.indices step 5) sig = sig * 1000003L + row[x] }
            if (sig == lastSig && latest != null) { if (++same > 4) { bmp.recycle(); return latest } } else same = 0
            lastSig = sig
            job = exec.submit {
                runCatching { compute(bmp) }.onSuccess { if (it != null) { latest = it; version++; onReady() } }
                    .onFailure { com.cineforge.app.CrashLog.error("live-depth", it) }
                bmp.recycle()
            }
        }
        return latest
    }

    private fun compute(src: Bitmap): FloatArray? { return Ort.busy {
        val n = net(ctx) ?: return null
        val b = Bitmap.createScaledBitmap(src, N, N, true)
        val px = IntArray(N * N); b.getPixels(px, 0, N, 0, 0, N, N)
        if (b !== src) b.recycle()
        // ImageNet normalisation, CHW.
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f); val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        val data = FloatArray(3 * N * N)
        for (i in 0 until N * N) {
            val v = px[i]
            data[i] = (((v shr 16) and 255) / 255f - mean[0]) / std[0]
            data[N * N + i] = (((v shr 8) and 255) / 255f - mean[1]) / std[1]
            data[2 * N * N + i] = ((v and 255) / 255f - mean[2]) / std[2]
        }
        val blob = Mat(intArrayOf(1, 3, N, N), CvType.CV_32F)
        blob.put(intArrayOf(0, 0, 0, 0), data)
        val out: Mat
        synchronized(n) { n.setInput(blob); out = n.forward() }
        blob.release()
        val total = out.total().toInt()
        val flat = out.reshape(1, 1)
        val raw = FloatArray(total)
        flat.get(0, 0, raw)
        out.release()
        if (total != N * N) return null
        // Robust range (2nd / 98th percentile), smoothed over time.
        val sorted = raw.copyOf().also { it.sort() }
        val p2 = sorted[(total * 0.02).toInt()]; val p98 = sorted[(total * 0.98).toInt()]
        lo = if (lo.isNaN()) p2 else lo * 0.8f + p2 * 0.2f
        hi = if (hi.isNaN()) p98 else hi * 0.8f + p98 * 0.2f
        val span = (hi - lo).coerceAtLeast(1e-6f)
        val prev = latest
        val res = FloatArray(total) { i -> ((raw[i] - lo) / span).coerceIn(0f, 1f) }
        if (prev != null && prev.size == total) for (i in res.indices) res[i] = res[i] * 0.6f + prev[i] * 0.4f
        return res
    } }
}
