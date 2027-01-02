package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.LruCache
import com.cineforge.app.CrashLog
import com.cineforge.app.model.VideoClip
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfInt
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Small files the Memories styles draw from, made once: a few seconds of every picked video as single pictures (any of them
 * can be shown at once, twenty at a time, without twenty video decoders), and the person's cut-out for every frame of the
 * main clip. Everything here can be made again from the originals, so it isn't part of a backup.
 */
object MemoriesStore {
    const val FPS = 24f
    /** Seconds kept of a video; it plays there and back. */
    const val SECONDS = 4f
    /** Every picture is kept three times: as sharp as it is (up to 4K) for when it fills the frame, and two smaller ones for the many little pieces. */
    private const val PHOTO = 4096
    private const val MIDDLE = 1280
    private const val SMALL = 480
    /** Long side of a video's large pictures: its own, up to 4K (about 120 MB for a 4K video); less when the phone is filling up. */
    private fun long(ctx: Context, i: MemoryItem): Int { val free = ctx.filesDir.usableSpace; return if (free < 4_000_000_000L) 1280 else if (free < 12_000_000_000L) 1920 else if (free < 25_000_000_000L) 2560 else 3840 }
    private const val VERSION = 7

    fun dir(ctx: Context) = File(ctx.filesDir, "memories").apply { mkdirs() }
    internal fun hash(s: String) = java.security.MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).take(9).joinToString("") { "%02x".format(it) }
    fun itemFile(ctx: Context, i: MemoryItem) = File(dir(ctx), "i_${hash("$VERSION|${i.uri}|${i.image}|${i.startMs}")}.flip")
    fun has(ctx: Context, i: MemoryItem) = itemFile(ctx, i).length() > 32

    /** Enough memory for the most careful cut-out. */
    internal fun roomy(ctx: Context): Boolean { val m = android.app.ActivityManager.MemoryInfo(); (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(m); return m.totalMem > 7_000_000_000L && ctx.filesDir.usableSpace > 4_000_000_000L }

    /** Cut-outs are named after the file and the stretch of it they cover. */
    private fun matteStart(c: VideoClip) = "m_${hash("M5|${c.uri}")}_"
    private fun matteFile(ctx: Context, c: VideoClip) = File(dir(ctx), matteStart(c) + (if (c.isImage) "0_0" else "${c.startMs}_${c.endMs}") + ".matte")
    /** The cut-out that covers what clip [c] shows, or null when there is none yet. */
    fun matteFor(ctx: Context, c: VideoClip): File? {
        val s = matteStart(c); val a = dir(ctx).list { _, n -> n.startsWith(s) && n.endsWith(".matte") } ?: return null
        return a.filter { n -> val p = n.removePrefix(s).removeSuffix(".matte").split('_'); c.isImage || p.size == 2 && (p[0].toLongOrNull() ?: Long.MAX_VALUE) <= c.startMs + 40 && (p[1].toLongOrNull() ?: 0L) >= c.endMs - 40 }.minOrNull()?.let { File(dir(ctx), it) }
    }

    private val books = object : LruCache<String, FlipBook>(160) { override fun entryRemoved(evicted: Boolean, key: String, old: FlipBook, new: FlipBook?) {} }
    private val mattes = LruCache<String, MatteBook>(8)
    fun book(f: File): FlipBook? = synchronized(books) { books.get(f.path) ?: (if (f.length() > 32) runCatching { FlipBook(f) }.onFailure { f.delete() }.getOrNull() else null)?.also { books.put(f.path, it) } }
    fun matte(f: File): MatteBook? = synchronized(mattes) { mattes.get(f.path) ?: (if (f.length() > 32) runCatching { MatteBook(f) }.onFailure { f.delete() }.getOrNull() else null)?.also { mattes.put(f.path, it) } }

    /** Makes the pictures of one memory. False when the file can't be read. */
    fun makeItem(ctx: Context, item: MemoryItem, stop: () -> Boolean): Boolean {
        if (has(ctx, item)) return true
        val out = itemFile(ctx, item)
        val tmp = File(out.path + "." + Thread.currentThread().id + ".part")
        return try {
            check(OpenCVLoader.initLocal()) { "OpenCV failed to load" }
            RandomAccessFile(tmp, "rw").use { f ->
                f.setLength(0); f.write(ByteArray(HEAD)); val book = Writer(f)
                if (item.image) photo(ctx, item, book) else video(ctx, item, stop, book)
                book.finish()
            } && tmp.renameTo(out)
        } catch (e: VideoFrames.Cancelled) { false } catch (e: Throwable) { CrashLog.error("memories-item", e); false } finally { tmp.delete() }
    }

    private const val HEAD = 48

    /** Writes the pictures as they come (several at once, in any order) and the list of them at the end, so a 4K memory never has to fit into memory. */
    private class Writer(private val f: RandomAccessFile) {
        private class One(val at: Long, val pos: LongArray, val size: IntArray)
        private val list = ArrayList<One>(); private var dims: IntArray? = null
        private fun fit(w: Int, h: Int, long: Int): Size { val k = min(1f, long.toFloat() / max(w, h)); return Size((w * k).roundToInt().coerceAtLeast(2).toDouble(), (h * k).roundToInt().coerceAtLeast(2).toDouble()) }

        /** [m] (BGR) in all three sizes; gives [m] back. */
        fun add(at: Long, m: Mat, quality: Int) {
            val q = MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, quality); val q2 = MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 92); val buf = MatOfByte(); val mid = Mat(); val small = Mat(); val a = fit(m.cols(), m.rows(), MIDDLE); val b = fit(m.cols(), m.rows(), SMALL)
            try {
                check(Imgcodecs.imencode(".jpg", m, buf, q)) { "a picture couldn't be stored" }; val x = buf.toArray()
                Imgproc.resize(m, mid, a, 0.0, 0.0, Imgproc.INTER_AREA); check(Imgcodecs.imencode(".jpg", mid, buf, q2)); val y = buf.toArray()
                Imgproc.resize(mid, small, b, 0.0, 0.0, Imgproc.INTER_AREA); check(Imgcodecs.imencode(".jpg", small, buf, q2)); val z = buf.toArray()
                synchronized(this) {
                    val d = intArrayOf(m.cols(), m.rows(), mid.cols(), mid.rows(), small.cols(), small.rows()); if (dims == null) dims = d else if (!dims.contentEquals(d)) return
                    val p = LongArray(3); val parts = arrayOf(x, y, z); for (i in 0..2) { p[i] = f.length(); f.seek(p[i]); f.write(parts[i]) }; list += One(at, p, IntArray(3) { parts[it].size })
                }
            } finally { listOf(q, q2, buf, mid, small, m).forEach { it.release() } }
        }

        fun finish(): Boolean {
            val d = dims ?: return false; list.sortBy { it.at }; val index = f.length(); f.seek(index)
            val b = ByteBuffer.allocate(list.size * 36); for (o in list) for (i in 0..2) b.putLong(o.pos[i]).putInt(o.size[i]); f.write(b.array())
            val fps = if (list.size < 2) FPS else ((list.size - 1) * 1e6f / (list.last().at - list[0].at).coerceAtLeast(1L)).coerceIn(1f, 60f)
            f.seek(0); f.writeInt(MAGIC); f.writeInt(list.size); d.forEach { f.writeInt(it) }; f.writeFloat(fps); f.writeLong(index); return true
        }
    }

    private fun photo(ctx: Context, item: MemoryItem, book: Writer) {
        val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, Uri.parse(item.uri))) { d, i, _ ->
            val k = min(1f, PHOTO.toFloat() / max(i.size.width, i.size.height)); d.setTargetSize((i.size.width * k).roundToInt().coerceAtLeast(2), (i.size.height * k).roundToInt().coerceAtLeast(2))
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; d.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)); d.setOnPartialImageListener { true }
        }
        val m = Mat(); Utils.bitmapToMat(b, m); b.recycle(); val c = Mat(); Imgproc.cvtColor(m, c, Imgproc.COLOR_RGBA2BGR); m.release()
        book.add(0L, c, 95)
    }

    private fun video(ctx: Context, item: MemoryItem, stop: () -> Boolean, book: Writer) {
        val uri = Uri.parse(item.uri); val from = item.startMs * 1000L; val to = from + (SECONDS * 1_000_000).toLong(); val step = (1_000_000 / FPS).toLong()
        val colour = Colour.of(ctx, uri)
        // The frame nearest to every 1/24 s; a slower clip just has fewer pictures. Colours and packing go on beside the decoder, a few at a time.
        var next = from; val room = java.util.concurrent.Semaphore(4); val made = java.util.concurrent.ConcurrentLinkedQueue<FutureTask<Unit>>(); val bad = java.util.concurrent.atomic.AtomicReference<Throwable>()
        try {
            frames(ctx, uri, from, to, 2 * step, long(ctx, item), stop, { t -> if (t >= next - step / 3) { next = max(next + step, t + step / 2); true } else false }) { t, m, raw ->
                bad.get()?.let { m.release(); throw it }; room.acquire()
                val job = FutureTask<Unit> { try { book.add(t, if (raw) colour.fix(m) else m, 88) } catch (e: Throwable) { bad.compareAndSet(null, e) } finally { room.release() } }; made += job; PACK.execute(job)
            }
        } finally { for (j in made) runCatching { j.get() } }
        bad.get()?.let { throw it }
    }
    private val PACK = Executors.newFixedThreadPool(3) { r -> Thread(r, "memories-pack").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }

    /**
     * Pictures of a video for [each] (time, BGR, straight from the decoder or already in normal colours). When the phone's decoder
     * breaks on a file, the phone's own thumbnail reader gives them instead, one every [slowStep].
     */
    internal fun frames(ctx: Context, uri: Uri, from: Long, to: Long, slowStep: Long, long: Int, stop: () -> Boolean, want: (Long) -> Boolean, each: (Long, Mat, Boolean) -> Unit) {
        var n = 0; var last = from - slowStep
        try { VideoFrames.decode(ctx, uri, from, to, long, color = true, isCancelled = stop, want = want) { t, m -> n++; last = max(last, t); each(t, m, true) }; if (n > 0) return }
        catch (e: VideoFrames.Cancelled) { throw e } catch (e: Exception) { CrashLog.log("memories", "the decoder gave up (${e.message}), reading it the slow way") }
        val r = SafeRetriever()
        try {
            r.setDataSource(ctx, uri); val len = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.times(1000L) ?: to; var t = last + slowStep
            while (t <= min(to, len - 1)) {
                if (stop()) throw VideoFrames.Cancelled()
                r.getScaledFrameAtTime(t, android.media.MediaMetadataRetriever.OPTION_CLOSEST, long, long)?.let { b0 ->
                    val b = if (b0.config == Bitmap.Config.ARGB_8888) b0 else b0.copy(Bitmap.Config.ARGB_8888, false); val m = Mat(); Utils.bitmapToMat(b, m); val c = Mat(); Imgproc.cvtColor(m, c, Imgproc.COLOR_RGBA2BGR); m.release(); b.recycle(); each(t, c, false)
                }
                t += slowStep
            }
        } finally { runCatching { r.release() } }
    }

    private const val MAGIC = 0x414D4632
    private const val MATTE = 0x414D4D32

    /**
     * Cuts the person out of every frame of [c] (30 a second are enough). The file also remembers where they are, so titles and
     * the sun find a free place. [progress] 0..1.
     */
    fun makeMatte(ctx: Context, c: VideoClip, stop: () -> Boolean, progress: (Float) -> Unit): Boolean {
        if (matteFor(ctx, c) != null) return true
        val out = matteFile(ctx, c)
        val tmp = File(out.path + ".part"); val body = File(out.path + ".body"); val moves = File(out.path + ".moves"); val pts = ArrayList<Long>(); val sizes = ArrayList<Int>(); val mid = ArrayList<Float>(); var w = 0; var h = 0
        val grid = FloatArray(GW * GH); val defl = Deflater(Deflater.BEST_SPEED, true); val matting = Matting(ctx, Matting.best(ctx)); val gate = PersonGate()
        try {
            check(OpenCVLoader.initLocal()) { "OpenCV failed to load" }; check(Matting.available(ctx)) { "no cut-out model" }
            DataOutputStream(moves.outputStream().buffered(1 shl 16)).use { mo -> body.outputStream().buffered(1 shl 16).use { o ->
                fun keep(t: Long, raw: ByteArray) {
                    fun a(i: Int) = (raw[i].toInt() and 255) / 255f
                    var sum = 0f; var sx = 0f; var sy = 0f; for (y in 0 until h step 4) for (x in 0 until w step 4) { val v = a(y * w + x); sum += v; sx += v * x; sy += v * y }
                    val there = sum * 16f > w * h * 0.004f; mid += if (there) (sx / sum + 0.5f) / w else -1f; mid += if (there) (sy / sum + 0.5f) / h else -1f
                    for (y in 0 until GH) for (x in 0 until GW) grid[y * GW + x] += a(((y + 0.5f) / GH * h).toInt() * w + ((x + 0.5f) / GW * w).toInt())
                    defl.reset(); defl.setInput(raw); defl.finish(); val z = ByteArray(raw.size + raw.size / 100 + 64); var n = 0; while (!defl.finished()) n += defl.deflate(z, n, z.size - n)
                    o.write(z, 0, n); pts += t; sizes += n
                }
                /** The person of one picture. [look]: long side of what the model thinks about; the edges always come from the full picture. */
                fun cut(b: Bitmap, look: Float): Mat {
                    val a = matting.alpha(b, min(1f, look / max(b.width, b.height)), passes = if (pts.isEmpty()) 4 else 1); w = b.width; h = b.height
                    val raw = ByteArray(w * h) { k -> (a[k].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte() }
                    val m = Mat(h, w, CvType.CV_8U); m.put(0, 0, raw); val c0 = Mat(); Utils.bitmapToMat(b, c0); val g = Mat(); Imgproc.cvtColor(c0, g, Imgproc.COLOR_RGBA2GRAY); c0.release(); gate.apply(m, g); g.release(); return m
                }
                // The model's outline is a soft ramp, eight pixels wide in Full HD; measured against known outlines, half of its mistakes are gone when the ramp is this steep.
                val steep = Mat(1, 256, CvType.CV_8U).apply { put(0, 0, ByteArray(256) { i -> val x = ((i / 255f - 0.16f) / 0.70f).coerceIn(0f, 1f); (x * x * (3f - 2f * x) * 255f + 0.5f).toInt().toByte() }) }
                fun add(t: Long, m: Mat) { val o = Mat(); Core.LUT(m, steep, o); val raw = ByteArray(w * h); o.get(0, 0, raw); o.release(); keep(t, raw) }
                if (c.isImage) {
                    val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, Uri.parse(c.uri))) { d, i, _ -> val k = min(1f, (if (roomy(ctx)) 2560f else 1920f) / max(i.size.width, i.size.height)); d.setTargetSize((i.size.width * k).roundToInt().coerceAtLeast(16), (i.size.height * k).roundToInt().coerceAtLeast(16)); d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
                    val m = cut(b, 1280f); add(0L, m); m.release(); mo.writeFloat(0f); mo.write(ByteArray(max(2, w / 16) * max(2, h / 16) * 2) { -128 }); b.recycle(); progress(1f)
                } else {
                    val from = c.startMs * 1000L; val to = c.endMs * 1000L; 
                    // Every picture of the clip up to 60 a second (a cut-out from the picture before trails behind somebody who moves). Above 40 a second
                    // the model looks at every other one and the one between follows the movement. Very long clips get a quicker look.
                    val secs = (to - from) / 1e6f; val look = if (secs > 60f) 576f else if (secs > 25f) 768f else if (secs > 12f || !roomy(ctx)) 1024f else 1280f; val long = if (max(c.width, c.height) >= 2500 && secs <= 30f && roomy(ctx)) 2560 else 1920; var next = Long.MIN_VALUE; var lastT = Long.MIN_VALUE; val t0 = System.currentTimeMillis(); var cuts = 0
                    var before: Mat? = null; var beforeG: Mat? = null; var wait: Pair<Long, Mat>? = null
                    fun small(m: Mat): Mat { val g = Mat(); Imgproc.cvtColor(m, g, Imgproc.COLOR_BGR2GRAY); val k = 480.0 / max(m.cols(), m.rows()); val s = Mat(); Imgproc.resize(g, s, Size(0.0, 0.0), k, k, Imgproc.INTER_AREA); g.release(); return s }
                    /**
                     * How the person moves from picture [a] to [b] (small, grey), written for playing: slow motion, 24p and 60p films show moments between
                     * two pictures, and there the cut-out has to be between too. Only the person's own movement counts, spread past their edge.
                     */
                    val flow by lazy { org.opencv.video.DISOpticalFlow.create(org.opencv.video.DISOpticalFlow.PRESET_FAST) }
                    /** [m] (the cut-out of picture [b]) moved to where everything is in picture [a]. */
                    fun moved(m: Mat, a: Mat, b: Mat): Mat {
                        val f = Mat(); flow.calc(a, b, f); val k = m.cols().toFloat() / a.cols(); val big = Mat(); Imgproc.resize(f, big, m.size(), 0.0, 0.0, Imgproc.INTER_LINEAR); f.release()
                        val xy = FloatArray(m.cols() * 2); for (y in 0 until m.rows()) { big.get(y, 0, xy); for (x in 0 until m.cols()) { xy[x * 2] = x + xy[x * 2] * k; xy[x * 2 + 1] = y + xy[x * 2 + 1] * k }; big.put(y, 0, xy) }
                        val o = Mat(); Imgproc.remap(m, o, big, Mat(), Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE); big.release(); return o
                    }
                    fun move(a: Mat?, b: Mat?, person: Mat?) {
                        val fw = max(2, w / 16); val fh = max(2, h / 16); val by = ByteArray(fw * fh * 2) { -128 }; var scale = 0f
                        if (a != null && b != null && person != null) {
                            val f = Mat(); flow.calc(a, b, f); val m = Mat(); Imgproc.resize(person, m, a.size(), 0.0, 0.0, Imgproc.INTER_AREA); val k = Mat(); m.convertTo(k, CvType.CV_32F, 1 / 255.0); m.release(); Core.multiply(k, k, k); Core.add(k, org.opencv.core.Scalar(1e-5), k)
                            val k2 = Mat(); Core.merge(listOf(k, k), k2); Core.multiply(f, k2, f)
                            fun spread(s: Double): Pair<Mat, Mat> { val x = Mat(); val y = Mat(); Imgproc.GaussianBlur(f, x, Size(0.0, 0.0), s); Imgproc.GaussianBlur(k, y, Size(0.0, 0.0), s); val x2 = Mat(); val y2 = Mat(); Imgproc.resize(x, x2, Size(fw.toDouble(), fh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA); Imgproc.resize(y, y2, Size(fw.toDouble(), fh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA); x.release(); y.release(); return x2 to y2 }
                            val n = spread(3.0); val g = spread(28.0); val nv = FloatArray(fw * fh * 2); val nk = FloatArray(fw * fh); val gv = FloatArray(fw * fh * 2); val gk = FloatArray(fw * fh); n.first.get(0, 0, nv); n.second.get(0, 0, nk); g.first.get(0, 0, gv); g.second.get(0, 0, gk); listOf(f, k, k2, n.first, n.second, g.first, g.second).forEach { it.release() }
                            val v = FloatArray(fw * fh * 2) { i -> val near = (nk[i / 2] / 0.25f).coerceIn(0f, 1f); near * nv[i] / nk[i / 2] + (1 - near) * gv[i] / gk[i / 2] }
                            val top = v.maxOf { kotlin.math.abs(it) }.coerceAtMost(a.cols() * 0.25f); if (top > 0.05f) { scale = top / 127f; for (i in v.indices) by[i] = ((v[i] / scale).roundToInt().coerceIn(-127, 127) + 128).toByte() }; scale /= a.cols()
                        }
                        mo.writeFloat(scale); mo.write(by)
                    }
                    var moveG: Mat? = null; var moveM: Mat? = null
                    /** Keeps the cut-out [m] of the picture [g] (small, grey). */
                    fun put(t: Long, m: Mat, g: Mat) { if (moveG != null) move(moveG, g, moveM); add(t, m); moveG?.release(); moveM?.release(); moveG = g.clone(); moveM = m.clone() }
                    frames(ctx, Uri.parse(c.uri), from, to, 33_333L, long, stop, { t -> if (next == Long.MIN_VALUE || t >= next - 4_000) { next = t + 16_600; true } else false }) { t, m, _ ->
                        val fast = lastT != Long.MIN_VALUE && t - lastT < 25_000L; lastT = t
                        if (fast && wait == null) { wait = t to small(m); m.release() }
                        else {
                            val rgba = Mat(); Imgproc.cvtColor(m, rgba, Imgproc.COLOR_BGR2RGBA); val g = small(m); m.release()
                            val b = Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888); Utils.matToBitmap(rgba, b); rgba.release()
                            val now = cut(b, look); b.recycle(); cuts++
                            wait?.let { (wt, wg) -> val p = moved(before!!, wg, beforeG!!); val n = moved(now, wg, g); Core.addWeighted(p, 0.5, n, 0.5, 0.0, p); put(wt, p, wg); p.release(); n.release(); wg.release() }; wait = null
                            put(t, now, g); before?.release(); beforeG?.release(); before = now; beforeG = g
                        }
                        progress(((t - from).toFloat() / max(1L, to - from)).coerceIn(0f, 1f))
                    }
                    wait?.let { (wt, wg) -> val p = moved(before!!, wg, beforeG!!); put(wt, p, wg); p.release(); wg.release() }; before?.release(); beforeG?.release(); move(null, null, null); moveG?.release(); moveM?.release()
                    CrashLog.log("memories", "cut out ${w}x$h, ${pts.size} pictures, $cuts looked at, ${(System.currentTimeMillis() - t0) / max(1, cuts)} ms each")
                }
            } }
            if (pts.isEmpty()) return false
            DataOutputStream(tmp.outputStream().buffered(1 shl 16)).use { o ->
                o.writeInt(MATTE); o.writeInt(w); o.writeInt(h); o.writeInt(pts.size); for (g in grid) o.writeFloat(g / pts.size); pts.forEach { o.writeLong(it) }; sizes.forEach { o.writeInt(it) }; mid.forEach { o.writeFloat(it) }
                body.inputStream().use { it.copyTo(o) }; moves.inputStream().use { it.copyTo(o) }
            }
            return tmp.renameTo(out)
        } finally { defl.end(); matting.reset(); gate.release(); tmp.delete(); body.delete(); moves.delete() }
    }

    const val GW = 64; const val GH = 36

    /** The pictures of one memory, read one at a time from its file. */
    class FlipBook(f: File) {
        val w: Int; val h: Int; private val mw: Int; private val mh: Int; private val sw: Int; private val sh: Int; val count: Int; private val fps: Float
        /** For the textures: every book has its own number. */
        val number: Int = ids.incrementAndGet()
        private val at: LongArray; private val size: IntArray; private val ch = RandomAccessFile(f, "r").channel
        init {
            fun part(pos: Long, n: Int): ByteBuffer { val b = ByteBuffer.allocate(n); var p = pos; while (b.hasRemaining()) { val k = ch.read(b, p); check(k >= 0) { "cut short" }; p += k }; b.flip(); return b }
            val i = part(0L, HEAD); check(i.int == MAGIC); count = i.int; w = i.int; h = i.int; mw = i.int; mh = i.int; sw = i.int; sh = i.int; fps = i.float; val index = i.long; check(count in 1..2000 && w in 1..9000 && h in 1..9000 && f.length() >= index + count * 36L) { "cut short" }
            val l = part(index, count * 36); at = LongArray(count * 3); size = IntArray(count * 3); for (k in at.indices) { at[k] = l.long; size[k] = l.int }
        }
        /** Sizes it can be had in, each twice as large or a little less than the next: 0, 1 = from the small one (half, whole), 2, 3 = the middle one, 4, 5 = the large one. The smallest that is at least [height] high. */
        fun level(height: Float): Int = if (sh / 2 >= height) 0 else if (sh >= height || sh >= h) 1 else if (mh / 2 >= height && mh / 2 > sh) 2 else if (mh >= height || mh >= h) 3 else if (h / 2 >= height && h / 2 > mh) 4 else 5
        fun width(level: Int) = when (level) { 0 -> sw / 2; 1 -> sw; 2 -> mw / 2; 3 -> mw; 4 -> w / 2; else -> w }
        fun height(level: Int) = when (level) { 0 -> sh / 2; 1 -> sh; 2 -> mh / 2; 3 -> mh; 4 -> h / 2; else -> h }
        fun bytes(frame: Int, level: Int): ByteArray { val i = frame * 3 + (2 - level / 2); val b = ByteBuffer.allocate(size[i]); var p = at[i]; while (b.hasRemaining()) { val n = ch.read(b, p); if (n < 0) break; p += n }; return b.array() }
        /** There and back again. */
        fun index(t: Float): Int { if (count < 2) return 0; val p = 2 * count - 2; var i = (t * fps).roundToInt() % p; if (i < 0) i += p; return if (i >= count) p - i else i }
        protected fun finalize() { runCatching { ch.close() } }
        private companion object { val ids = AtomicInteger() }
    }

    /** The person's cut-out at any moment of the clip. */
    class MatteBook(f: File) {
        val w: Int; val h: Int; val count: Int
        /** How much of the person is where, over the whole clip ([GW] × [GH]). */
        val grid: FloatArray
        /** Share of the picture the person takes. */
        val cover: Float
        private val pts: LongArray; private val at: LongArray; private val size: IntArray; private val mid: FloatArray; private val ch = RandomAccessFile(f, "r").channel; private val flowAt: Long
        val flowW get() = max(2, w / 16); val flowH get() = max(2, h / 16)
        init {
            DataInputStream(f.inputStream().buffered()).use { i -> check(i.readInt() == MATTE); w = i.readInt(); h = i.readInt(); count = i.readInt(); check(count in 1..200_000 && w in 1..4000 && h in 1..4000); grid = FloatArray(GW * GH) { i.readFloat() }; pts = LongArray(count) { i.readLong() }; size = IntArray(count) { i.readInt() }; mid = FloatArray(count * 2) { i.readFloat() } }
            at = LongArray(count); var p = 16L + 4L * GW * GH + 20L * count; for (k in 0 until count) { at[k] = p; p += size[k] }; flowAt = p; check(f.length() >= p + count * (4L + flowW * flowH * 2L)) { "cut short" }; cover = grid.average().toFloat()
        }
        /** The person's movement from cut-out [i] to the next, into [into] (x and y as bytes around 128): how much one step is, as a share of the width. */
        fun flow(i: Int, into: ByteBuffer): Float {
            val b = ByteBuffer.allocate(4 + flowW * flowH * 2); var p = flowAt + i * b.capacity().toLong(); while (b.hasRemaining()) { val n = ch.read(b, p); if (n < 0) break; p += n }
            b.flip(); val s = b.float; into.clear(); into.put(b); into.flip(); return s
        }
        /** The time of the stored picture nearest to [us]. */
        fun moment(us: Long): Long = pts[index(us)]
        /** The cut-out before [us] and how far it is to the next one (0 when there's nothing to go between). */
        fun between(us: Long): Pair<Int, Float> {
            val k = java.util.Arrays.binarySearch(pts, us); if (k >= 0) return k to 0f; val j = -k - 1; if (j <= 0) return 0 to 0f; if (j >= count) return count - 1 to 0f
            val gap = pts[j] - pts[j - 1]; val f = (us - pts[j - 1]).toFloat() / gap; return if (gap > 120_000L || f < 0.08f) index(us) to 0f else if (f > 0.92f) j to 0f else j - 1 to f
        }
        /** How wide the person is (share of the picture's width), from a few frames over the clip. */
        val wide: Float by lazy {
            val b = ByteBuffer.allocate(w * h); val l = ArrayList<Float>()
            for (k in 0 until 7) { read((count - 1) * k / 6, b); val a = b.array(); var n = 0; for (x in 0 until w step 4) { var c = 0; for (y in 0 until h step 4) if (a[y * w + x].toInt() and 255 > 127) c++; if (c * 4 > h * 0.08f) n++ }; l += n * 4f / w }
            l.sort(); l[l.size / 2]
        }

        /** Where the middle of the person is around [us] (0..1), calmly: averaged over [about] µs to both sides. Null when nobody is there. */
        fun middle(us: Long, about: Long): Pair<Float, Float>? {
            var w = 0f; var x = 0f; var y = 0f
            for (i in 0 until count) { val d = kotlin.math.abs(pts[i] - us).toFloat() / about; if (d >= 1f || mid[i * 2] < 0f) continue; val k = (1f - d * d).let { it * it }; w += k; x += k * mid[i * 2]; y += k * mid[i * 2 + 1] }
            return if (w > 0f) x / w to y / w else null
        }
        fun index(us: Long): Int { val k = java.util.Arrays.binarySearch(pts, us); if (k >= 0) return k; val j = -k - 1; return if (j <= 0) 0 else if (j >= count) count - 1 else if (us - pts[j - 1] <= pts[j] - us) j - 1 else j }
        fun read(i: Int, into: ByteBuffer) {
            val b = ByteBuffer.allocate(size[i]); var p = at[i]; while (b.hasRemaining()) { val n = ch.read(b, p); if (n < 0) break; p += n }
            val inf = Inflater(true); val raw = ByteArray(w * h); try { inf.setInput(b.array()); var n = 0; while (n < raw.size) { val k = inf.inflate(raw, n, raw.size - n); if (k <= 0) break; n += k } } finally { inf.end() }
            into.clear(); into.put(raw); into.flip()
        }
        protected fun finalize() { runCatching { ch.close() } }
    }

    /**
     * [VideoFrames] turns every video into RGB the old way (BT.601), good enough for finding things. Pictures people look at need
     * the video's real colours: HD is BT.709, HDR is BT.2020 with its own brightness curve.
     */
    internal class Colour(private val m: Mat?, private val curve: Mat?, private val back: Mat?, private val toSdr: Mat?) {
        fun fix(b: Mat): Mat {
            if (m == null) return b
            val o = Mat(); Core.transform(b, o, m); b.release()
            if (curve == null || toSdr == null || back == null) return o
            // HDR: code values → light (0..1 = normal white, more above), BT.2020 → BT.709, highlights rolled off, back to code values.
            val lin = Mat(); Core.LUT(o, curve, lin); o.release(); val s = Mat(); Core.transform(lin, s, toSdr); lin.release()
            // (Kept as square roots on the way, so dark parts don't turn into steps.)
            Core.max(s, org.opencv.core.Scalar(0.0, 0.0, 0.0, 0.0), s); Core.sqrt(s, s); val code = Mat(); s.convertTo(code, CvType.CV_8UC3, 255.0 / 2.0); s.release(); val out = Mat(); Core.LUT(code, back, out); code.release(); return out
        }

        companion object {
            private fun inv(k: DoubleArray): DoubleArray { val d = k[0] * (k[4] * k[8] - k[5] * k[7]) - k[1] * (k[3] * k[8] - k[5] * k[6]) + k[2] * (k[3] * k[7] - k[4] * k[6]); return doubleArrayOf(k[4] * k[8] - k[5] * k[7], k[2] * k[7] - k[1] * k[8], k[1] * k[5] - k[2] * k[4], k[5] * k[6] - k[3] * k[8], k[0] * k[8] - k[2] * k[6], k[2] * k[3] - k[0] * k[5], k[3] * k[7] - k[4] * k[6], k[1] * k[6] - k[0] * k[7], k[0] * k[4] - k[1] * k[3]).map { it / d }.toDoubleArray() }
            private fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i -> (0..2).sumOf { a[i / 3 * 3 + it] * b[it * 3 + i % 3] } }
            /** Y, Cb, Cr → R, G, B. */
            private fun yuv(kr: Double, kb: Double): DoubleArray { val kg = 1 - kr - kb; return doubleArrayOf(1.0, 0.0, 2 * (1 - kr), 1.0, -2 * (1 - kb) * kb / kg, -2 * (1 - kr) * kr / kg, 1.0, 2 * (1 - kb), 0.0) }
            /** As an OpenCV matrix for B, G, R. */
            private fun bgr(k: DoubleArray) = Mat(3, 3, CvType.CV_32FC1).apply { put(0, 0, FloatArray(9) { i -> k[(2 - i / 3) * 3 + (2 - i % 3)].toFloat() }) }

            /** [code] = an HDR clip keeps its own code values (the film makes light of them), only the colour mix is put right. */
            fun of(ctx: Context, uri: Uri, code: Boolean = false): Colour {
                val ex = android.media.MediaExtractor()
                val f = try { ex.setDataSource(ctx, uri, null); (0 until ex.trackCount).map { ex.getTrackFormat(it) }.firstOrNull { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true } } catch (e: Exception) { null } finally { ex.release() } ?: return Colour(null, null, null, null)
                fun key(n: String) = if (f.containsKey(n)) runCatching { f.getInteger(n) }.getOrDefault(0) else 0
                val tr = key(android.media.MediaFormat.KEY_COLOR_TRANSFER); val st = key(android.media.MediaFormat.KEY_COLOR_STANDARD); val tall = min(key(android.media.MediaFormat.KEY_WIDTH), key(android.media.MediaFormat.KEY_HEIGHT))
                val hdr = tr == android.media.MediaFormat.COLOR_TRANSFER_HLG || tr == android.media.MediaFormat.COLOR_TRANSFER_ST2084
                val wide = hdr || st == android.media.MediaFormat.COLOR_STANDARD_BT2020
                val old = st == android.media.MediaFormat.COLOR_STANDARD_BT601_PAL || st == android.media.MediaFormat.COLOR_STANDARD_BT601_NTSC || (st == 0 && tall in 1..576)
                if (old && !wide) return Colour(null, null, null, null)
                val m = bgr(mul(if (wide) yuv(0.2627, 0.0593) else yuv(0.2126, 0.0722), inv(yuv(0.299, 0.114))))
                if (!hdr || code) return Colour(m, null, null, null)
                val curve = Mat(1, 256, CvType.CV_32FC1); curve.put(0, 0, FloatArray(256) { i -> val v = i / 255.0; (if (tr == android.media.MediaFormat.COLOR_TRANSFER_HLG) { val e = if (v <= 0.5) v * v / 3 else (Math.exp((v - 0.55991073) / 0.17883277) + 0.28466892) / 12; (e.pow(1.2) * 1000 / 203) } else { val p = v.pow(1 / 78.84375); (max(p - 0.8359375, 0.0) / (18.8515625 - 18.6875 * p)).pow(1 / 0.1593017578125) * 10000 / 203 }).toFloat() })
                val back = Mat(1, 256, CvType.CV_8UC1); back.put(0, 0, ByteArray(256) { i -> val l = (i / 255.0 * 2.0).pow(2); val s = if (l <= 0.7) l else 0.7 + 0.3 * (1 - Math.exp(-(l - 0.7) / 0.55)); (s.coerceIn(0.0, 1.0).pow(1 / 2.2) * 255 + 0.5).toInt().toByte() })
                val to = bgr(doubleArrayOf(1.6605, -0.5876, -0.0728, -0.1246, 1.1329, -0.0083, -0.0182, -0.1006, 1.1187))
                return Colour(m, curve, back, to)
            }
        }
    }
}

/** What one clip's memories need while they're drawn. */
class MemoriesRuntime(
    val m: Memories, val files: List<File>, val matteFile: File?,
    /** Where this piece starts in its whole run, and how long that run is (seconds). */
    val fromS: Float, val totalS: Float,
    /** Beats inside the run (seconds). */
    val beats: FloatArray,
    /** The clip itself, for the still when the person freezes ("" = a photo, which stands still anyway). */
    val uri: String = "", val fps: Float = 30f,
    /** When the clip was split and the freeze falls into another piece: that moment of the file, and that piece's cut-outs. */
    val stillUs: Long = -1L, val stillMatte: File? = null,
    /** "Into the eye": what was found, or null while it's being looked for (or when there is no eye). */
    val eye: EyeRun? = null,
)

/** Textures for the pictures. */
private object MemTex {
    /** They're filled on a unit the shaders don't use, so nothing that is bound gets lost. */
    const val UPLOAD = GLES20.GL_TEXTURE7
    fun create(): Int { val i = IntArray(1); GLES20.glGenTextures(1, i, 0); GLES20.glActiveTexture(UPLOAD); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, i[0]); MemoryGl.nice(); return i[0] }
}

/**
 * Hands the pictures to [MemoryGl]. Playing: whatever is ready is shown, the next ones are loaded ahead on other threads.
 * Export ([live] false): every picture of every frame is waited for.
 */
class MemoryPlayer(private val live: Boolean, private val onReady: () -> Unit) : MemPictures {
    private class Tex(val id: Int, val bytes: Int, var used: Int)
    private class Made(val b: Bitmap)
    /** What is shown now; can change while playing, loaded pictures stay. */
    var rt: MemoriesRuntime? = null
        set(v) { if (v?.matteFile != field?.matteFile) matteBook = null; field = v }
    private val tex = LinkedHashMap<Long, Tex>(128, 0.75f, true); private var bytes = 0L
    private val jobs = ConcurrentHashMap<Long, FutureTask<Unit>>(); private val done = ConcurrentHashMap<Long, Made>()
    private val last = HashMap<Int, Long>(); private val asked = LinkedHashSet<Long>()
    private val budget = if (live) 180_000_000L else 300_000_000L
    private val waiting = AtomicInteger(); @Volatile private var closed = false
    /** Counts the drawn frames; pictures of the last ones are never thrown away, and old requests aren't worth loading any more. */
    @Volatile private var frame = 0
    /** Something in the last frame wasn't there yet: draw it again when it has come. */
    @Volatile private var hungry = false
    /** After a jump the first picture waits a moment, so nothing pops in. */
    var patience = 0L
    /** The film is running: only so much is handed to the graphics chip for one frame, the rest comes with the next ones. The person and the glass stay sharp and smooth that way. */
    var hurry = false
    private var left = Int.MAX_VALUE
    private var matteTex = 0; private var matteBuf: ByteBuffer? = null; private var spare: ByteBuffer? = null; private var soon: Triple<Int, MemoriesStore.MatteBook, FutureTask<Unit>>? = null; private var matteBook: MemoriesStore.MatteBook? = null

    private fun book(mem: Int) = rt?.files?.getOrNull(mem)?.let { MemoriesStore.book(it) }
    private fun keyFor(b: MemoriesStore.FlipBook, t: Float, need: Float) = (b.number.toLong() shl 32) or (b.index(t).toLong() shl 8) or b.level(need * (if (live && b.count > 1) 0.8f else 0.96f)).toLong()

    override fun want(mem: Int, t: Float, big: Boolean, need: Float) {
        val b = book(mem) ?: return; val k = keyFor(b, t, need)
        asked += k; if (tex.containsKey(k) || done.containsKey(k) || jobs.containsKey(k)) return
        // Too much to do: keep to what is shown now.
        if (live && waiting.get() > 90) return
        waiting.incrementAndGet(); val asked = frame
        val job = FutureTask<Unit> {
            try { if (!closed && (!live || frame - asked < 10)) decode(b, k)?.let { done[k] = Made(it) } } catch (e: Throwable) { CrashLog.error("memories-picture", e) }
            jobs.remove(k); if (waiting.decrementAndGet() == 0 && live && hungry && !closed) onReady()
        }
        jobs[k] = job; POOL.execute(job)
    }

    private fun decode(b: MemoriesStore.FlipBook, k: Long): Bitmap? {
        val level = (k and 0xFF).toInt(); val d = b.bytes(((k shr 8) and 0xFFFFFF).toInt(), level); val w = b.width(level); val h = b.height(level)
        val o = BitmapFactory.Options().apply { inSampleSize = if (level % 2 == 0) 2 else 1; inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        o.inBitmap = synchronized(SPARE) { val i = SPARE.indexOfFirst { it.width == w && it.height == h }; if (i >= 0) SPARE.removeAt(i) else null }
        return try { BitmapFactory.decodeByteArray(d, 0, d.size, o) } catch (e: IllegalArgumentException) { o.inBitmap = null; BitmapFactory.decodeByteArray(d, 0, d.size, o) }
    }

    override fun ready() {
        val end = System.nanoTime() + (if (live) patience else 60_000L) * 1_000_000L
        for (k in asked) { val j = jobs[k] ?: continue; val left = end - System.nanoTime(); if (left <= 0) break; runCatching { j.get(left, TimeUnit.NANOSECONDS) } }
        left = if (live && hurry) 7_500_000 else Int.MAX_VALUE; frame++; hungry = false
        if (left == Int.MAX_VALUE) take() else for (k in done.keys) if (k !in asked) done.remove(k)?.b?.let { spare(it) }
        asked.clear()
    }

    private fun spare(b: Bitmap) { synchronized(SPARE) { if (b.isMutable) SPARE += b else b.recycle(); while (SPARE.size > 24 || SPARE.size > 2 && SPARE.sumOf { it.byteCount.toLong() } > 60_000_000L) SPARE.removeAt(0).recycle() } }

    /** Loaded pictures become textures (GL thread). [only] = just this one. */
    private fun take(only: Long = -1L) {
        for (k in if (only >= 0L) listOf(only) else done.keys.toList()) {
            val b = done.remove(k)?.b ?: continue
            if (!tex.containsKey(k)) { val id = MemTex.create(); GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0); tex[k] = Tex(id, b.width * b.height * 4, frame); bytes += b.width * b.height * 4; if (left != Int.MAX_VALUE) left -= b.width * b.height * 4 }
            spare(b)
        }
        val e = tex.entries.iterator()
        while (bytes > budget && e.hasNext()) { val (k, t) = e.next(); if (t.used >= frame - 1 || t.used >= frame - 20 && last[(k shr 32).toInt()] == k) continue; GLES20.glDeleteTextures(1, intArrayOf(t.id), 0); bytes -= t.bytes; e.remove() }
    }

    override fun picture(mem: Int, t: Float, big: Boolean, need: Float): Int {
        val b = book(mem) ?: return 0; val k = keyFor(b, t, need)
        tex[k]?.let { last[b.number] = k; it.used = frame; return it.id }
        hungry = true
        if (done.containsKey(k) && (left > 0 || last[b.number] == null)) { take(k); tex[k]?.let { last[b.number] = k; it.used = frame; return it.id } }   // it came this very moment
        // Not there in time: the last one of this memory stays a moment longer.
        return last[b.number]?.let { tex[it]?.also { t -> t.used = frame }?.id } ?: 0
    }

    // The eye's pictures: read on another thread, then one after the other to the graphics chip.
    private class EyeSet(val file: File, val job: FutureTask<EyeStore.Loaded?>) { var data: EyeStore.Loaded? = null; val id = IntArray(4); var step = 0; var tex: EyeTex? = null; var used = 0 }
    private val eyes = LinkedHashMap<String, EyeSet>()
    /** This eye comes soon. */
    fun eyeSoon(f: File) {
        val e = eyes.getOrPut(f.path) { EyeSet(f, FutureTask { runCatching { EyeStore.load(f, live) }.onFailure { CrashLog.error("memories-eye", it) }.getOrNull() }.also { POOL.execute(it) }) }; e.used = frame
        if (e.step < 4 && e.job.isDone) up(e)
        while (eyes.size > 2) { val k = eyes.entries.minByOrNull { it.value.used }!!; if (k.value.used >= frame) break; drop(k.value); eyes.remove(k.key) }
    }
    private fun up(e: EyeSet) {
        val d = e.data ?: e.job.get()?.also { e.data = it } ?: run { e.step = 9; return }
        when (e.step) { 0 -> { e.id[0] = MemTex.create(); GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, d.whole, 0) }; 1 -> { e.id[1] = MemTex.create(); GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, d.close, 0) }; 2 -> e.id[2] = EyeGl.upload(d.plate.mask, d.plate.m, d.plate.m); 3 -> { e.id[3] = EyeGl.upload(d.plate.iris, EyePlate.IW, EyePlate.IH, true); e.tex = EyeTex(e.id[0], d.whole.width, d.whole.height, e.id[1], e.id[2], e.id[3]); d.whole.recycle(); d.close.recycle() } }
        e.step++
    }
    private fun drop(e: EyeSet) { e.job.cancel(false); for (t in e.id) if (t != 0) GLES20.glDeleteTextures(1, intArrayOf(t), 0); e.id.fill(0); if (e.step < 4) e.data?.let { runCatching { it.whole.recycle(); it.close.recycle() } } }
    override fun eye(shot: EyeShot): EyeTex? {
        if (shot.key.isEmpty()) return null; val f = File(shot.key); eyeSoon(f); val e = eyes[f.path] ?: return null
        if (e.step < 4) { if (!live) runCatching { e.job.get(60, TimeUnit.SECONDS) } else runCatching { e.job.get(if (hurry) 12L else 900L, TimeUnit.MILLISECONDS) }; if (e.job.isDone) while (e.step < 4) up(e) else hungry = true }
        if (e.tex == null && !live) error("the close-up of the eye can't be read"); return e.tex
    }
    /** The still of this eye, as soon as it has been read (its numbers are needed to aim the camera). */
    fun plate(f: File): EyePlate? = EyeStore.head(f)

    override fun aspect(mem: Int): Float = book(mem)?.let { it.w.toFloat() / it.h } ?: 1.78f

    /** The cut-out, when somebody was found in the clip. */
    val person: MemoriesStore.MatteBook? get() = (matteBook ?: rt?.matteFile?.let { MemoriesStore.matte(it) }?.also { matteBook = it })?.takeIf { it.cover > 0.004f }

    /** Cut-outs on the graphics chip: number of the picture → texture. Two are in use, one is the next. */
    private val cuts = LinkedHashMap<Int, Int>(4, 0.75f, true); private var flowTex = 0; private var flowOf = -1; private var flowScale = 0f; private var mix: MatteMix? = null
    private fun cutOut(b: MemoriesStore.MatteBook, i: Int): Int {
        cuts[i]?.let { return it }
        val buf = matteBuf?.takeIf { it.capacity() == b.w * b.h } ?: ByteBuffer.allocateDirect(b.w * b.h).also { matteBuf = it }
        val ahead = soon; if (ahead != null && ahead.first == i && ahead.second === b && ahead.third.isDone && runCatching { ahead.third.get() }.isSuccess) { buf.clear(); spare!!.rewind(); buf.put(spare!!); buf.flip() } else b.read(i, buf)
        if (live && i + 1 < b.count) { if (ahead?.third?.isDone != false) { val s = spare?.takeIf { it.capacity() == b.w * b.h } ?: ByteBuffer.allocateDirect(b.w * b.h).also { spare = it }; soon = Triple(i + 1, b, FutureTask<Unit> { b.read(i + 1, s) }.also { POOL.execute(it) }) } }
        val t = if (cuts.size < 3) MemTex.create() else { val e = cuts.entries.iterator().next(); cuts.remove(e.key); GLES20.glActiveTexture(MemTex.UPLOAD); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, e.value); e.value }
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1); GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, b.w, b.h, 0, GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, buf); GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4); cuts[i] = t; return t
    }
    private fun dropCuts() { if (cuts.isNotEmpty()) GLES20.glDeleteTextures(cuts.size, cuts.values.toIntArray(), 0); cuts.clear(); flowOf = -1; mix = null; matteTex = 0 }

    /** Loads the cut-out for source time [us]; between two pictures (slow motion, a film with another speed) both, and the way between them. */
    fun matteFor(us: Long, from: File? = null) {
        val b = from?.let { MemoriesStore.matte(it) } ?: person ?: return; if (cutsOf !== b) { dropCuts(); cutsOf = b }
        val (i, f) = b.between(us); matteTex = cutOut(b, i); mix = null; if (f <= 0f || i + 1 >= b.count) return
        val next = cutOut(b, i + 1); matteTex = cutOut(b, i)
        if (flowOf != i) {
            val buf = ByteBuffer.allocateDirect(b.flowW * b.flowH * 2); flowScale = b.flow(i, buf); flowOf = i
            if (flowTex == 0) flowTex = MemTex.create() else { GLES20.glActiveTexture(MemTex.UPLOAD); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, flowTex) }
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1); GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE_ALPHA, b.flowW, b.flowH, 0, GLES20.GL_LUMINANCE_ALPHA, GLES20.GL_UNSIGNED_BYTE, buf); GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
        }
        mix = MatteMix(matteTex, next, flowTex, f, flowScale, flowScale * b.w / b.h, b.w, b.h)
    }
    private var cutsOf: MemoriesStore.MatteBook? = null
    override fun between(): MatteMix? = if (person == null) null else mix
    override fun matte(): Int = if (person == null) 0 else matteTex
    override fun matteWidth(): Int = cutsOf?.w ?: 0

    fun release() {
        closed = true; jobs.values.forEach { it.cancel(false) }; jobs.clear(); tex.values.forEach { GLES20.glDeleteTextures(1, intArrayOf(it.id), 0) }; tex.clear(); bytes = 0; done.clear()
        eyes.values.forEach { drop(it) }; eyes.clear(); dropCuts(); if (flowTex != 0) { GLES20.glDeleteTextures(1, intArrayOf(flowTex), 0); flowTex = 0 }
    }

    companion object {
        private val POOL = Executors.newFixedThreadPool(min(4, max(2, Runtime.getRuntime().availableProcessors() - 2))) { r -> Thread(r, "memories").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
        private val SPARE = ArrayList<Bitmap>()
    }
}
