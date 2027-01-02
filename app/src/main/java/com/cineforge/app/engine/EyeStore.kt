package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import com.cineforge.app.CrashLog
import com.cineforge.app.model.VideoClip
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfInt
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What "Into the eye" needs of one clip while it's drawn. */
class EyeRun(
    val times: EyeTimes, val track: EyeTrack, val eye: Int,
    /** The stills flown into and out of (null = none there: the memories come without the flight). */
    val inPlate: File?, val outPlate: File?,
    /** When (seconds of the run) the still takes over from the running film and when it lets go, and the moments of the file the film shows then. */
    val inCut: Float, val outCut: Float, val inUs: Long, val outUs: Long,
)

/**
 * Finds the eyes in a clip and keeps what was found: a small file with the path of both eyes, and for every flight a still with a close-up of the eye.
 * Everything here can be made again from the clip.
 */
object EyeStore {
    private const val V = 1; private const val MAGIC = 0x45594550
    private val dir get() = "eye"

    /** What the files of a clip's eyes are called (they begin with one of these). */
    fun names(uri: String) = listOf("e_${MemoriesStore.hash("E$V|$uri")}_", "p_${MemoriesStore.hash("P$V|$uri")}_")
    private fun start(c: VideoClip) = "e_${MemoriesStore.hash("E$V|${c.uri}")}_"
    private fun trackFile(ctx: Context, c: VideoClip) = File(MemoriesStore.dir(ctx), start(c) + (if (c.isImage) "0_0" else "${c.startMs}_${c.endMs}") + ".eye")
    private val tracks = LruCache<String, EyeTrack>(12); private val heads = LruCache<String, EyePlate>(12)

    /** The path that covers what [c] shows, or null when nobody looked yet. */
    fun trackFor(ctx: Context, c: VideoClip): EyeTrack? {
        val s = start(c); val a = MemoriesStore.dir(ctx).list { _, n -> n.startsWith(s) && n.endsWith(".eye") } ?: return null
        val f = a.filter { n -> val p = n.removePrefix(s).removeSuffix(".eye").split('_'); c.isImage || p.size == 2 && (p[0].toLongOrNull() ?: Long.MAX_VALUE) <= c.startMs + 40 && (p[1].toLongOrNull() ?: 0L) >= c.endMs - 40 }.minOrNull()?.let { File(MemoriesStore.dir(ctx), it) } ?: return null
        return synchronized(tracks) { tracks.get(f.path) ?: runCatching { DataInputStream(f.inputStream().buffered(1 shl 16)).use { EyeTrack.read(it) } }.onFailure { f.delete() }.getOrNull()?.also { tracks.put(f.path, it) } }
    }

    private fun plateStart(uri: String, eye: Int) = "p_${MemoriesStore.hash("P$V|$uri")}_${eye}_"
    fun plateFile(ctx: Context, uri: String, us: Long, eye: Int) = File(MemoriesStore.dir(ctx), plateStart(uri, eye) + "$us.eye")
    /** A still that was made already between [from] and [to], the one nearest to [us]. */
    fun nearPlate(ctx: Context, uri: String, us: Long, eye: Int, from: Long, to: Long): Long? { val s = plateStart(uri, eye); return MemoriesStore.dir(ctx).list { _, n -> n.startsWith(s) && n.endsWith(".eye") }?.mapNotNull { it.removePrefix(s).removeSuffix(".eye").toLongOrNull() }?.filter { it in from..to }?.minByOrNull { abs(it - us) } }
    fun hasPlate(f: File) = f.length() > 2000

    /** One small model: [name] with [x] in, its outputs. */
    private fun run(ctx: Context, name: String, x: FloatArray): Array<FloatArray> {
        val s = Ort.asset(ctx, name, dir); val n = kotlin.math.sqrt(x.size / 3.0).roundToInt().toLong()
        return Ort.tensor(x, 1, n, n, 3).use { t -> s.run(mapOf(s.inputNames.first() to t)).use { r -> Array(r.size()) { k -> val b = (r.get("out$k").get() as ai.onnxruntime.OnnxTensor).floatBuffer; FloatArray(b.remaining()).also { b.get(it) } } } }
    }
    fun available(ctx: Context) = runCatching { ctx.assets.open("$dir/eye_iris.onnx").close(); true }.getOrDefault(false)

    private fun pic(m: Mat): EyePic { val b = ByteArray(m.rows() * m.cols() * 3); if (m.isContinuous) m.get(0, 0, b) else m.clone().let { it.get(0, 0, b); it.release() }; return EyePic(m.cols(), m.rows(), b) }

    /** A photo as the film shows it, at most [long] pixels on its long side. */
    private fun photo(ctx: Context, uri: String, long: Int): Mat {
        val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, Uri.parse(uri))) { d, i, _ ->
            val k = min(1f, long.toFloat() / max(i.size.width, i.size.height)); d.setTargetSize((i.size.width * k).roundToInt().coerceAtLeast(2), (i.size.height * k).roundToInt().coerceAtLeast(2))
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; d.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)); d.setOnPartialImageListener { true }
        }
        val m = Mat(); Utils.bitmapToMat(b, m); b.recycle(); val c = Mat(); Imgproc.cvtColor(m, c, Imgproc.COLOR_RGBA2BGR); m.release(); return c
    }

    /** Never larger than it is. */
    private fun long(c: VideoClip, most: Int) = if (c.width > 0 && c.height > 0) min(most, max(c.width, c.height)) else min(most, 1920)

    /** Looks for the eyes in every picture of [c] (30 a second; fewer in long clips, where the path between two is filled in). False when the clip can't be read. */
    fun makeTrack(ctx: Context, c: VideoClip, stop: () -> Boolean, progress: (Float) -> Unit): Boolean {
        if (trackFor(ctx, c) != null) return true
        check(OpenCVLoader.initLocal()) { "OpenCV failed to load" }; check(available(ctx)) { "no eye model" }
        val out = trackFile(ctx, c); val tmp = File(out.path + ".part"); val t0 = System.currentTimeMillis()
        return try { Ort.busy {
            val maker = EyeTrack.Maker(); val finder = EyeFinder { n, x -> run(ctx, n, x) }
            if (c.isImage) { val m = photo(ctx, c.uri, 2560); val p = pic(m); m.release(); maker.add(0L, p.w, p.h, finder.look(p)); progress(1f) }
            else {
                val from = c.startMs * 1000L; val to = c.endMs * 1000L; val secs = (to - from) / 1e6f; val step = if (secs <= 12f) 30_000L else if (secs <= 40f) 60_000L else if (secs <= 120f) 100_000L else 200_000L; var next = Long.MIN_VALUE; var lost = 0
                MemoriesStore.frames(ctx, Uri.parse(c.uri), from, to, 66_000L, long(c, 1920), stop, { t -> if (next == Long.MIN_VALUE || t >= next - 4_000) { next = t + step; true } else false }) { t, m, _ ->
                    // (Nobody there: no need to search every single picture.)
                    val p = if (lost > 3 && lost % 5 != 0) null else pic(m); val f = p?.let { finder.look(it) }; if (f == null) lost++ else lost = 0
                    maker.add(t, m.cols(), m.rows(), f); m.release(); progress(((t - from).toFloat() / max(1L, to - from)).coerceIn(0f, 1f))
                }
            }
            if (maker.size == 0) return@busy false
            val t = maker.done(); DataOutputStream(tmp.outputStream().buffered(1 shl 16)).use { t.write(it) }; CrashLog.log("memories", "eyes: ${t.count} pictures, seen in ${(t.seen * 100).roundToInt()} %, ${(System.currentTimeMillis() - t0) / max(1, t.count)} ms each"); tmp.renameTo(out)
        } } finally { tmp.delete() }
    }

    /** Makes the still of the moment [us] with its close-up of [eye]. False when there's no eye one can fly into. */
    fun makePlate(ctx: Context, c: VideoClip, track: EyeTrack, us: Long, eye: Int, stop: () -> Boolean): Boolean {
        val out = plateFile(ctx, c.uri, us, eye); if (hasPlate(out)) return true
        check(OpenCVLoader.initLocal()) { "OpenCV failed to load" }; val t0 = System.currentTimeMillis(); var whole: Mat? = null; var code = true
        if (c.isImage) { whole = photo(ctx, c.uri, 4096); code = false }
        else {
            val uri = Uri.parse(c.uri); val colour = MemoriesStore.Colour.of(ctx, uri, code = true); var at = Long.MIN_VALUE
            MemoriesStore.frames(ctx, uri, max(0L, us - 20_000L), us + 60_000L, 20_000L, long(c, 4096), { stop() }, { t -> whole == null || abs(t - us) < abs(at - us) }) { t, m, raw -> if (whole == null || abs(t - us) < abs(at - us)) { whole?.release(); whole = if (raw) colour.fix(m) else m; code = raw; at = t } else m.release() }
        }
        val w = whole ?: return false
        try { return Ort.busy {
            val p = pic(w); val s = track.at(us, eye); val finder = EyeFinder { n, x -> run(ctx, n, x) }; track.face(us)?.let { finder.hint(it[0] * p.w, it[1] * p.w, it[2] * p.w, it[3]) }
            fun fits(f: EyeFace?): EyeSpot? { val e = f?.let { if (eye == 0) it.left else it.right } ?: return null; return if (s == null || hypot(e.cx - s.x * p.w, e.cy - s.y * p.w) < 1.2f * e.wide) e else null }
            val e = fits(finder.look(p)) ?: run { finder.forget(); fits(finder.look(p)) } ?: return@busy false
            val up = if (Ort.has(ctx, "realesr_x4v3.onnx")) { x: FloatArray -> val q = Ort.asset(ctx, "realesr_x4v3.onnx"); Ort.tensor(x, 1, 3, 256, 256).use { t -> q.run(mapOf(q.inputNames.first() to t)).use { r -> val b = (r.get(0) as ai.onnxruntime.OnnxTensor).floatBuffer; FloatArray(b.remaining()).also { b.get(it) } } } } else null
            val pl = (try { EyePlate.make(p, e, up) } catch (x: OutOfMemoryError) { CrashLog.log("memories", "little memory: a smaller close-up"); System.gc(); EyePlate.make(p, e, up, 90f) }) ?: return@busy false; if (stop()) throw VideoFrames.Cancelled()
            val tmp = File(out.path + "." + Thread.currentThread().id + ".part")
            try {
                DataOutputStream(tmp.outputStream().buffered(1 shl 16)).use { o ->
                    o.writeInt(MAGIC); o.writeInt(if (code) 1 else 0); for (v in floatArrayOf(pl.cx, pl.cy, pl.r, pl.angle, pl.rx, pl.ry, pl.pupil, pl.light, pl.colour, pl.noise, pl.around, pl.warm)) o.writeFloat(v); o.writeInt(pl.n); o.writeInt(pl.m); o.write(pl.iris)
                    val mask = java.io.ByteArrayOutputStream().also { b -> java.util.zip.DeflaterOutputStream(b).use { it.write(pl.mask) } }.toByteArray(); val cm = Mat(pl.n, pl.n, CvType.CV_8UC3); cm.put(0, 0, pl.close); Imgproc.cvtColor(cm, cm, Imgproc.COLOR_RGB2BGR)
                    for (b in listOf(mask, jpeg(w, 96), jpeg(cm, 97))) { o.writeInt(b.size); o.write(b) }; cm.release()
                }
                CrashLog.log("memories", "eye at ${us / 1000} ms: iris ${(pl.r * p.w * 10).roundToInt() / 10f} px of ${p.w}x${p.h}, light ${(pl.light * 100).roundToInt()} %, ${System.currentTimeMillis() - t0} ms")
                // (Old stills go; they can be made again.)
                MemoriesStore.dir(ctx).listFiles { f -> f.name.startsWith("p_") && f.name.endsWith(".eye") }?.sortedByDescending { it.lastModified() }?.drop(40)?.forEach { it.delete() }
                tmp.renameTo(out)
            } finally { tmp.delete() }
        } } finally { w.release() }
    }

    private fun jpeg(m: Mat, quality: Int): ByteArray { val b = MatOfByte(); val q = MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, quality); try { check(Imgcodecs.imencode(".jpg", m, b, q)) { "a picture couldn't be stored" }; return b.toArray() } finally { b.release(); q.release() } }

    /** A still ready for the graphics chip. */
    class Loaded(val plate: EyePlate, val whole: Bitmap, val close: Bitmap)

    private fun numbers(i: DataInputStream): Pair<EyePlate, Boolean> {
        check(i.readInt() == MAGIC) { "not an eye" }; val code = i.readInt() == 1; val v = FloatArray(12) { i.readFloat() }; val n = i.readInt(); val m = i.readInt(); check(n in 16..4096 && m in 8..2048); val iris = ByteArray(EyePlate.IW * EyePlate.IH * 3); i.readFully(iris)
        return EyePlate(v[0], v[1], v[2], v[3], v[4], v[5], v[6], n, NOTHING, m, NOTHING, iris, v[7], v[8], v[9], v[10], v[11]) to code
    }
    private val NOTHING = ByteArray(0); private val coded = HashMap<String, Boolean>()

    /** Only the numbers of a still. */
    fun head(f: File): EyePlate? = synchronized(heads) { heads.get(f.path) ?: (if (hasPlate(f)) runCatching { DataInputStream(f.inputStream().buffered(8192)).use { numbers(it) } }.onFailure { f.delete() }.getOrNull() else null)?.let { (p, c) -> coded[f.path] = c; heads.put(f.path, p); p } }
    /** The still holds the clip's own code values (an HDR clip's have to be made into light first). */
    fun isCode(f: File): Boolean = synchronized(heads) { coded[f.path] ?: true }

    fun load(f: File, live: Boolean): Loaded = DataInputStream(f.inputStream().buffered(1 shl 16)).use { i ->
        val (p, _) = numbers(i); fun part(): ByteArray { val n = i.readInt(); check(n in 1..80_000_000); return ByteArray(n).also { i.readFully(it) } }
        val mask = java.util.zip.InflaterInputStream(part().inputStream()).use { it.readBytes() }; check(mask.size == p.m * p.m * 3); val w = part(); val c = part()
        // (On the phone's screen Full HD is enough for the moment the whole still is seen.)
        val o = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }; if (live) { o.inJustDecodeBounds = true; BitmapFactory.decodeByteArray(w, 0, w.size, o); o.inSampleSize = if (max(o.outWidth, o.outHeight) >= 3000) 2 else 1; o.inJustDecodeBounds = false }
        val a = BitmapFactory.decodeByteArray(w, 0, w.size, o) ?: error("no still"); val b = BitmapFactory.decodeByteArray(c, 0, c.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }) ?: error("no close-up")
        Loaded(EyePlate(p.cx, p.cy, p.r, p.angle, p.rx, p.ry, p.pupil, p.n, NOTHING, p.m, mask, p.iris, p.light, p.colour, p.noise, p.around, p.warm), a, b)
    }
}
