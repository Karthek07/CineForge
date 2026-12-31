package com.cineforge.app.engine

import com.cineforge.app.safeIn
import android.content.Context
import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.dnn.Dnn
import org.opencv.dnn.Net
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * AI image models, on the phone (OpenCV DNN, CPU):
 *  - Real-ESRGAN general x4v3 (BSD-3): 4× super-resolution in 256 px tiles (overlapped, blended).
 *  - MI-GAN 512 (Picsart, MIT): generative inpainting (mask: 255 = keep, 0 = fill).
 */
object AiImage {
    private const val TILE = 256
    private const val PAD = 16

    @Volatile private var esr: Net? = null
    @Volatile private var mig: Net? = null
    @Volatile private var usedAt = 0L
    val loaded get() = esr != null || mig != null
    /** Lets the models go when nobody asked for them since [idleMs] (called by [Ort] while nobody works). */
    fun free(idleMs: Long): Boolean = if (loaded && android.os.SystemClock.elapsedRealtime() - usedAt >= idleMs) { esr = null; mig = null; true } else false

    private fun load(ctx: Context, name: String): Net {
        check(OpenCVLoader.initLocal()); usedAt = android.os.SystemClock.elapsedRealtime()
        val f = File(ctx.filesDir, "models/$name")
        if (!f.exists() || f.length() < 1000) { f.parentFile?.mkdirs(); ctx.assets.open("models/$name").use { i -> f.outputStream().use { i.copyTo(it) } } }
        return Dnn.readNetFromONNX(f.absolutePath)
    }

    @Synchronized private fun esr(ctx: Context) = (esr ?: load(ctx, "realesr_x4v3.onnx").also { esr = it }).also { usedAt = android.os.SystemClock.elapsedRealtime() }
    @Synchronized private fun mig(ctx: Context) = (mig ?: load(ctx, "migan.onnx").also { mig = it }).also { usedAt = android.os.SystemClock.elapsedRealtime() }

    fun available(ctx: Context, name: String) = runCatching { ctx.assets.open("models/$name").close(); true }.getOrDefault(false)

    /** AI upscale of [src] by [scale] (2 or 4; 2 = the 4× result averaged down, sharper than resizing). */
    fun upscale(ctx: Context, src: Bitmap, scale: Int, progress: (Float) -> Unit): Bitmap { return Ort.busy {
        // ONNX Runtime is the faster engine for this model; OpenCV stands in when it can't load it.
        val ort = runCatching { Ort.asset(ctx, "realesr_x4v3.onnx") }.getOrNull()
        val net = if (ort == null) esr(ctx) else null
        val w = src.width; val h = src.height
        val sp = IntArray(w * h); src.getPixels(sp, 0, w, 0, 0, w, h)
        val f = if (scale >= 4) 4 else 2
        val out = Bitmap.createBitmap(w * f, h * f, Bitmap.Config.ARGB_8888)
        val step = TILE - 2 * PAD
        val nx = (w + step - 1) / step; val ny = (h + step - 1) / step
        val blob = Mat(intArrayOf(1, 3, TILE, TILE), CvType.CV_32F)
        val data = FloatArray(3 * TILE * TILE)
        val ow = TILE * 4; val plane = ow * ow
        val res = FloatArray(3 * plane)
        val row = IntArray(step * f)
        var done = 0
        for (ty in 0 until ny) for (tx in 0 until nx) {
            // Tile with PAD context on every side (edges clamp), so seams never show.
            val x0 = tx * step - PAD; val y0 = ty * step - PAD
            for (y in 0 until TILE) {
                val sy = (y0 + y).safeIn(0, h - 1)
                for (x in 0 until TILE) {
                    val v = sp[sy * w + (x0 + x).safeIn(0, w - 1)]; val i = y * TILE + x
                    data[i] = ((v shr 16) and 255) / 255f; data[TILE * TILE + i] = ((v shr 8) and 255) / 255f; data[2 * TILE * TILE + i] = (v and 255) / 255f
                }
            }
            if (ort != null) Ort.tensor(data, 1, 3, TILE.toLong(), TILE.toLong()).use { t -> ort.run(mapOf(ort.inputNames.first() to t)).use { r -> (r.get(0) as ai.onnxruntime.OnnxTensor).floatBuffer.get(res) } }
            else { blob.put(intArrayOf(0, 0, 0, 0), data); val o: Mat; synchronized(net!!) { net.setInput(blob); o = net.forward() }; o.reshape(1, 1).get(0, 0, res); o.release() }
            val cw = min(step, w - tx * step); val ch = min(step, h - ty * step)
            val k4 = 4 / f
            for (yy in 0 until ch * f) {
                for (xx in 0 until cw * f) {
                    var r = 0f; var g = 0f; var b = 0f
                    for (dy in 0 until k4) for (dx in 0 until k4) {
                        val k = (PAD * 4 + yy * k4 + dy) * ow + PAD * 4 + xx * k4 + dx
                        r += res[k]; g += res[plane + k]; b += res[2 * plane + k]
                    }
                    val nn = (k4 * k4).toFloat()
                    row[xx] = (0xFF shl 24) or (q01(r / nn) shl 16) or (q01(g / nn) shl 8) or q01(b / nn)
                }
                out.setPixels(row, 0, cw * f, tx * step * f, ty * step * f + yy, cw * f, 1)
            }
            done++; progress(done.toFloat() / (nx * ny))
        }
        blob.release()
        return out
    } }

    private fun q01(v: Float) = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()

    /**
     * Inpaints [img] (any size; worked at 512²) where [keep] is false: returns a new bitmap the size of
     * [img] with the hole filled (the rest is the original, untouched).
     */
    fun inpaint(ctx: Context, img: Bitmap, keep: BooleanArray): Bitmap { return Ort.busy {
        val net = mig(ctx)
        val n = 512
        val s = Bitmap.createScaledBitmap(img, n, n, true)
        val px = IntArray(n * n); s.getPixels(px, 0, n, 0, 0, n, n); if (s !== img) s.recycle()
        val w = img.width; val h = img.height
        val imgB = ByteArray(3 * n * n); val mB = ByteArray(n * n)
        for (y in 0 until n) for (x in 0 until n) {
            val i = y * n + x; val v = px[i]
            imgB[i] = ((v shr 16) and 255).toByte(); imgB[n * n + i] = ((v shr 8) and 255).toByte(); imgB[2 * n * n + i] = (v and 255).toByte()
            val sx = min(w - 1, x * w / n); val sy = min(h - 1, y * h / n)
            mB[i] = if (keep[sy * w + sx]) -1 else 0
        }
        val a = Mat(intArrayOf(1, 3, n, n), CvType.CV_8U); a.put(intArrayOf(0, 0, 0, 0), imgB)
        val m = Mat(intArrayOf(1, 1, n, n), CvType.CV_8U); m.put(intArrayOf(0, 0, 0, 0), mB)
        val o: Mat
        synchronized(net) { net.setInput(a, "image"); net.setInput(m, "mask"); o = net.forward() }
        a.release(); m.release()
        val res = FloatArray(3 * n * n); o.reshape(1, 1).get(0, 0, res); o.release()
        val fill = IntArray(n * n) { i -> (0xFF shl 24) or (q(res[i]) shl 16) or (q(res[n * n + i]) shl 8) or q(res[2 * n * n + i]) }
        val fb = Bitmap.createBitmap(fill, n, n, Bitmap.Config.ARGB_8888)
        val big = Bitmap.createScaledBitmap(fb, w, h, true); fb.recycle()
        // Original pixels where kept; the AI fill only in the hole.
        val op = IntArray(w * h); img.getPixels(op, 0, w, 0, 0, w, h)
        val bp = IntArray(w * h); big.getPixels(bp, 0, w, 0, 0, w, h)
        for (i in op.indices) if (!keep[i]) op[i] = bp[i]
        big.setPixels(op, 0, w, 0, 0, w, h)
        return big
    } }

    private fun q(v: Float) = v.coerceIn(0f, 255f).toInt()
}
