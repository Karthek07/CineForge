package com.cineforge.app.engine

import com.cineforge.app.safeIn
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** ONNX Runtime sessions for the newer AI models (shipped in assets/models, or downloaded once). */
object Ort {
    val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val sessions = HashMap<String, OrtSession>()
    private val used = HashMap<String, Long>()
    private var users = 0
    private const val IDLE_MS = 60_000L

    /** Around everything that works with a model: while anybody is in here, no model is taken away. */
    inline fun <T> busy(work: () -> T): T { enter(); try { return work() } finally { leave() } }
    @Synchronized fun enter() { users++ }
    @Synchronized fun leave() { users--; if (!sweeping) { sweeping = true; sweeper.schedule({ sweep() }, IDLE_MS, java.util.concurrent.TimeUnit.MILLISECONDS) } }

    // One person cut-out or sky keeps up to 900 MB; before, every model ever used stayed until the app was closed.
    private var sweeping = false
    private val sweeper = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ai-models").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private fun sweep() {
        val again = synchronized(this) { free(IDLE_MS); sweeping = sessions.isNotEmpty() || LiveDepth.loaded || AiImage.loaded; sweeping }
        if (again) sweeper.schedule({ sweep() }, 10, java.util.concurrent.TimeUnit.SECONDS)
    }

    /** Gives back models nobody used for [idleMs]. */
    @Synchronized fun free(idleMs: Long = 0L) {
        if (users > 0) return
        val now = android.os.SystemClock.elapsedRealtime()
        val old = sessions.keys.filter { now - (used[it] ?: 0L) >= idleMs }
        for (k in old) { runCatching { sessions.remove(k)?.close() }.onFailure { com.cineforge.app.CrashLog.error("ai-model", it) } }
        val nets = LiveDepth.free(idleMs) or AiImage.free(idleMs)
        if (old.isNotEmpty() || nets) { com.cineforge.app.CrashLog.log("ai-model", "given back: ${old.joinToString { it.substringAfterLast('/') }}${if (nets) " and depth/fill" else ""}"); System.gc() }
    }
    @get:Synchronized val loaded: Int get() = sessions.size

    /** These need hundreds of MB while they work; with the usual arena they'd keep all of it (and more) between two pictures. */
    private val BIG = setOf("sam_enc.onnx", "depth_anything_s.onnx", "lama_fp32.onnx", "whisper_enc.onnx", "realesr_x4v3.onnx")

    private fun opts(name: String) = OrtSession.SessionOptions().apply {
        if (name.substringAfterLast('/') in BIG) setCPUArenaAllocator(false)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
    }

    /** A session for assets/models/[name] (copied to app storage the first time); [from] = another folder of the assets. */
    @Synchronized fun asset(ctx: Context, name: String, from: String = "models"): OrtSession = sessions.getOrPut(name) {
        val f = File(ctx.filesDir, "models/$name")
        if (!f.exists() || f.length() == 0L) {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            ctx.assets.open("$from/$name").use { i -> tmp.outputStream().use { i.copyTo(it) } }
            tmp.renameTo(f)
        }
        env.createSession(f.absolutePath, opts(name))
    }.also { used[name] = android.os.SystemClock.elapsedRealtime() }

    @Synchronized fun file(f: File): OrtSession = sessions.getOrPut(f.absolutePath) { env.createSession(f.absolutePath, opts(f.name)) }.also { used[f.absolutePath] = android.os.SystemClock.elapsedRealtime() }

    fun has(ctx: Context, name: String): Boolean = runCatching { ctx.assets.open("models/$name").close(); true }.getOrDefault(false)

    fun tensor(data: FloatArray, vararg shape: Long): OnnxTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    /** RGB 0..1 (or 0..255 with [scale]) planar CHW floats from a bitmap. */
    fun chw(bmp: Bitmap, scale: Float = 1f / 255f): FloatArray {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h); bmp.getPixels(px, 0, w, 0, 0, w, h)
        val out = FloatArray(3 * w * h); val n = w * h
        for (i in 0 until n) { val c = px[i]; out[i] = ((c shr 16) and 255) * scale; out[n + i] = ((c shr 8) and 255) * scale; out[2 * n + i] = (c and 255) * scale }
        return out
    }
}

/**
 * Robust Video Matting (MobileNetV3): a person cut-out with real alpha (hair, motion blur) and a memory
 * of previous frames, so edges stay steady. Keep one per video stream; [reset] on a cut or a seek.
 */
class Matting(private val ctx: Context, private val model: String = MODEL) {
    private var rec: Array<OnnxTensor>? = null
    private var recW = 0; private var recH = 0

    @Synchronized fun reset() { rec?.forEach { it.close() }; rec = null }

    /** Alpha (0..1, [bmp] size, top row first). [ratio] = how much the model looks at (0.25 for 1080p, 0.5 for small). */
    @Synchronized fun alpha(bmp: Bitmap, ratio: Float, passes: Int = 1): FloatArray { return Ort.busy {
        val s = Ort.asset(ctx, model)
        val w = bmp.width; val h = bmp.height
        if (w != recW || h != recH) { reset(); recW = w; recH = h }
        val src = Ort.tensor(Ort.chw(bmp), 1, 3, h.toLong(), w.toLong())
        val ds = Ort.tensor(floatArrayOf(ratio), 1)
        var out = FloatArray(w * h)
        try {
            repeat(passes) {
                val r = rec ?: Array(4) { Ort.tensor(floatArrayOf(0f), 1, 1, 1, 1) }
                val res = s.run(mapOf("src" to src, "r1i" to r[0], "r2i" to r[1], "r3i" to r[2], "r4i" to r[3], "downsample_ratio" to ds), OUT)
                res.use {
                    val pha = (it.get("pha").get() as OnnxTensor).floatBuffer
                    pha.get(out, 0, min(out.size, pha.remaining()))
                    val next = Array(4) { k ->
                        val t = it.get("r${k + 1}o").get() as OnnxTensor
                        val fb = t.floatBuffer; val a = FloatArray(fb.remaining()); fb.get(a)
                        OnnxTensor.createTensor(Ort.env, FloatBuffer.wrap(a), t.info.shape)
                    }
                    r.forEach { t -> t.close() }
                    rec = next
                }
            }
        } finally { src.close(); ds.close() }
        return out
    } }

    companion object {
        /** The model looks best at the picture when its inner copy is about 512 px on the long side. */
        fun ratioFor(bmp: Bitmap): Float = min(1f, 512f / max(bmp.width, bmp.height))

        private val OUT = setOf("pha", "r1o", "r2o", "r3o", "r4o")
        const val MODEL = "rvm.onnx"
        /** The stronger one (ResNet-50): whole bodies without holes, finer hair; about three times slower. */
        const val FINE = "rvm50.onnx"
        fun best(ctx: Context) = if (Ort.has(ctx, FINE)) FINE else MODEL
        fun available(ctx: Context) = Ort.has(ctx, MODEL)
    }
}

/**
 * The main subject of a picture, whatever it is (U²-Net small, Apache-2.0). It replaced Google's subject finder, whose
 * own GPU thread took the whole app down on the owner's phone (v9.1.3 and v9.11.0): everything runs in ONNX Runtime now.
 */
object Salient {
    private const val MODEL = "u2netp.onnx"
    private const val N = 320
    fun available(ctx: Context) = Ort.has(ctx, MODEL)

    /** How much every pixel belongs to the subject (0..1, [bmp] size, top row first). [bmp] is only read here, never kept. */
    fun find(ctx: Context, bmp: Bitmap): AiMasks.Coverage { return Ort.busy {
        val s = Ort.asset(ctx, MODEL)
        val small = Bitmap.createScaledBitmap(bmp, N, N, true)
        val a = Ort.chw(small); if (small !== bmp) small.recycle()
        var top = 1e-6f; for (v in a) if (v > top) top = v
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f); val std = floatArrayOf(0.229f, 0.224f, 0.225f); val n = N * N
        for (c in 0..2) for (i in c * n until (c + 1) * n) a[i] = (a[i] / top - mean[c]) / std[c]
        val v = FloatArray(n)
        Ort.tensor(a, 1, 3, N.toLong(), N.toLong()).use { t ->
            // The first of its seven outputs is the finished one.
            s.run(mapOf(s.inputNames.first() to t), setOf(s.outputNames.first())).use { o -> val fb = (o.get(0) as OnnxTensor).floatBuffer; fb.get(v, 0, min(n, fb.remaining())) }
        }
        for (i in v.indices) v[i] = v[i].coerceIn(0f, 1f)
        return AiMasks.resize(AiMasks.Coverage(N, N, v), bmp.width, bmp.height)
    } }
}

/**
 * MobileSAM (segment anything): a precise outline of whatever is under a tap or inside a box.
 * The picture is encoded once ([encode]); prompts are cheap ([mask]).
 */
object Sam {
    const val ENC = "sam_enc.onnx"
    const val DEC = "sam_dec.onnx"
    fun available(ctx: Context) = Ort.has(ctx, ENC) && Ort.has(ctx, DEC)

    class Embedding(val data: FloatArray, val shape: LongArray, val rw: Int, val rh: Int)

    @Synchronized fun encode(ctx: Context, bmp: Bitmap): Embedding { return Ort.busy {
        val s = Ort.asset(ctx, ENC)
        val k = 1024f / max(bmp.width, bmp.height)
        val rw = (bmp.width * k).roundToInt().coerceIn(1, 1024); val rh = (bmp.height * k).roundToInt().coerceIn(1, 1024)
        val r = Bitmap.createScaledBitmap(bmp, rw, rh, true)
        val px = IntArray(rw * rh); r.getPixels(px, 0, rw, 0, 0, rw, rh); if (r !== bmp) r.recycle()
        val name = s.inputNames.first()
        val rank = (s.inputInfo[name]!!.info as ai.onnxruntime.TensorInfo).shape.size
        val t = if (rank == 3) {
            // The model normalises and pads itself: HWC, 0..255.
            val a = FloatArray(rw * rh * 3)
            for (i in px.indices) { val c = px[i]; a[i * 3] = ((c shr 16) and 255).toFloat(); a[i * 3 + 1] = ((c shr 8) and 255).toFloat(); a[i * 3 + 2] = (c and 255).toFloat() }
            Ort.tensor(a, rh.toLong(), rw.toLong(), 3)
        } else {
            val mean = floatArrayOf(123.675f, 116.28f, 103.53f); val std = floatArrayOf(58.395f, 57.12f, 57.375f)
            val n = 1024 * 1024; val a = FloatArray(3 * n)
            for (y in 0 until rh) for (x in 0 until rw) { val c = px[y * rw + x]; val o = y * 1024 + x
                a[o] = (((c shr 16) and 255) - mean[0]) / std[0]; a[n + o] = (((c shr 8) and 255) - mean[1]) / std[1]; a[2 * n + o] = ((c and 255) - mean[2]) / std[2] }
            Ort.tensor(a, 1, 3, 1024, 1024)
        }
        t.use { s.run(mapOf(name to it)).use { res ->
            val o = res.get(0) as OnnxTensor
            val fb = o.floatBuffer; val d = FloatArray(fb.remaining()); fb.get(d)
            return Embedding(d, o.info.shape, rw, rh)
        } }
    } }

    /**
     * Soft mask (0..1, outW × outH, top row first). [box] = x0, y0, x1, y1 and [point] = x, y (0..1, any of them).
     */
    @Synchronized fun mask(ctx: Context, e: Embedding, box: FloatArray?, point: FloatArray?, outW: Int, outH: Int): FloatArray { return Ort.busy {
        val s = Ort.asset(ctx, DEC)
        val pts = ArrayList<Float>(); val lab = ArrayList<Float>()
        point?.let { pts += it[0] * e.rw; pts += it[1] * e.rh; lab += 1f }
        if (box != null) { pts += box[0] * e.rw; pts += box[1] * e.rh; lab += 2f; pts += box[2] * e.rw; pts += box[3] * e.rh; lab += 3f }
        else { pts += 0f; pts += 0f; lab += -1f }
        val n = lab.size.toLong()
        val inputs = HashMap<String, OnnxTensor>()
        try {
            for (nm in s.inputNames) inputs[nm] = when (nm) {
                "image_embeddings" -> Ort.tensor(e.data, *e.shape)
                "point_coords" -> Ort.tensor(pts.toFloatArray(), 1, n, 2)
                "point_labels" -> Ort.tensor(lab.toFloatArray(), 1, n)
                "mask_input" -> Ort.tensor(FloatArray(256 * 256), 1, 1, 256, 256)
                "has_mask_input" -> Ort.tensor(floatArrayOf(0f), 1)
                "orig_im_size" -> Ort.tensor(floatArrayOf(outH.toFloat(), outW.toFloat()), 2)
                else -> error("unknown SAM input $nm")
            }
            s.run(inputs).use { res ->
                val m = (res.get("masks").orElse(null) ?: res.get(0)) as OnnxTensor
                val shp = m.info.shape
                val mh = shp[shp.size - 2].toInt(); val mw = shp[shp.size - 1].toInt()
                val fb = m.floatBuffer; val raw = FloatArray(mw * mh); fb.get(raw, 0, min(raw.size, fb.remaining()))
                val soft = FloatArray(raw.size) { 1f / (1f + exp(-raw[it])) }
                return if (mw == outW && mh == outH) soft else AiMasks.resize(AiMasks.Coverage(mw, mh, soft), outW, outH).v
            }
        } finally { inputs.values.forEach { it.close() } }
    } }
}

/**
 * LaMa (big): sharper, more structured fills than MI-GAN for large holes. Downloaded once (208 MB) on request.
 */
object Lama {
    private const val URL_ = "https://huggingface.co/Carve/LaMa-ONNX/resolve/main/lama_fp32.onnx"
    private const val SIZE = 208_044_816L
    fun file(ctx: Context) = File(ctx.filesDir, "models/lama_fp32.onnx")
    fun ready(ctx: Context) = file(ctx).length() == SIZE

    /** Downloads the model; [progress] 0..1. */
    fun download(ctx: Context, progress: (Float) -> Unit) {
        val f = file(ctx); f.parentFile?.mkdirs()
        val tmp = File(f.path + ".part")
        var url = URL(URL_)
        var c: HttpURLConnection
        var hops = 0
        while (true) {
            c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false; c.connectTimeout = 20_000; c.readTimeout = 60_000
            val code = c.responseCode
            if (code in 300..399 && hops < 6) { url = URL(url, c.getHeaderField("Location")); c.disconnect(); hops++; continue }
            if (code != 200) error("download failed (HTTP $code)")
            break
        }
        c.inputStream.use { i -> tmp.outputStream().use { o ->
            val buf = ByteArray(1 shl 16); var got = 0L
            while (true) { val r = i.read(buf); if (r < 0) break; o.write(buf, 0, r); got += r; progress((got.toFloat() / SIZE).coerceIn(0f, 1f)) }
        } }
        if (tmp.length() != SIZE) { tmp.delete(); error("download incomplete") }
        tmp.renameTo(f)
    }

    /** Fills [img] where [keep] is false (worked at 512²; the rest of the picture is untouched). */
    @Synchronized fun inpaint(ctx: Context, img: Bitmap, keep: BooleanArray): Bitmap { return Ort.busy {
        val s = Ort.file(file(ctx))
        val n = 512
        val sm = Bitmap.createScaledBitmap(img, n, n, true)
        val w = img.width; val h = img.height
        val mask = FloatArray(n * n)
        for (y in 0 until n) for (x in 0 until n) {
            val sx = (x * w / n).safeIn(0, w - 1); val sy = (y * h / n).safeIn(0, h - 1)
            mask[y * n + x] = if (keep[sy * w + sx]) 0f else 1f
        }
        // Grow the hole a little so no edge of the removed thing survives.
        val grown = mask.copyOf()
        for (y in 1 until n - 1) for (x in 1 until n - 1) if (mask[y * n + x] > 0f) { grown[(y - 1) * n + x] = 1f; grown[(y + 1) * n + x] = 1f; grown[y * n + x - 1] = 1f; grown[y * n + x + 1] = 1f }
        val img0 = Ort.chw(sm); if (sm !== img) sm.recycle()
        val names = s.inputNames.toList()
        val ti = Ort.tensor(img0, 1, 3, n.toLong(), n.toLong()); val tm = Ort.tensor(grown, 1, 1, n.toLong(), n.toLong())
        val out = try {
            s.run(mapOf(names.first { it.contains("image") } to ti, names.first { it.contains("mask") } to tm)).use { res ->
                val o = res.get(0) as OnnxTensor; val fb = o.floatBuffer; val a = FloatArray(fb.remaining()); fb.get(a); a
            }
        } finally { ti.close(); tm.close() }
        val mx = out.maxOrNull() ?: 1f
        val sc = if (mx <= 1.5f) 255f else 1f
        val plane = n * n
        val px = IntArray(plane) { i ->
            val r = (out[i] * sc).roundToInt().coerceIn(0, 255); val g = (out[plane + i] * sc).roundToInt().coerceIn(0, 255); val b = (out[2 * plane + i] * sc).roundToInt().coerceIn(0, 255)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val filled = Bitmap.createScaledBitmap(Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888), w, h, true)
        // Only the hole changes.
        val src = IntArray(w * h); img.getPixels(src, 0, w, 0, 0, w, h)
        val f = IntArray(w * h); filled.getPixels(f, 0, w, 0, 0, w, h); filled.recycle()
        for (i in src.indices) if (!keep[i]) src[i] = f[i]
        return Bitmap.createBitmap(src, w, h, Bitmap.Config.ARGB_8888)
    } }
}
