package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.cineforge.app.CrashLog
import com.cineforge.app.model.MediaProbe
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Every video and photo format the phone itself can't read, made into one it can. The reading is done by FFmpeg (LGPL, built by
 * tools/ffmpeg/build.sh), which runs as its own process: a broken file can end that process but never the app. Pictures come
 * back uncompressed and the phone's own encoder makes a near-lossless copy of them; a film whose pictures the phone does know
 * (H.264 or H.265 in a TS or FLV file) is only repacked, without any loss.
 */
object AnyFormat {
    /** Nothing in the file that can be shown. */
    class Unreadable(message: String) : Exception(message)

    private fun tool(ctx: Context, name: String) = File(ctx.applicationInfo.nativeLibraryDir, "lib$name.so")
    fun there(ctx: Context) = tool(ctx, "ffmpeg").exists()

    private fun start(ctx: Context, name: String, args: List<String>): Process = ProcessBuilder(listOf(tool(ctx, name).path) + args).apply {
        environment()["LD_LIBRARY_PATH"] = ctx.applicationInfo.nativeLibraryDir; environment()["TMPDIR"] = ctx.cacheDir.path; environment().remove("http_proxy")
    }.start()

    /** The last lines the process wrote about problems. */
    private class Words(p: Process) { private val b = StringBuilder()
        private val t = thread(name = "convert-words") { runCatching { p.errorStream.bufferedReader().forEachLine { l -> synchronized(b) { b.append(l).append('\n'); if (b.length > 4000) b.delete(0, 2000) } } } }
        fun text(): String { t.join(1000); return synchronized(b) { b.toString().trim().takeLast(600) } } }

    // ---------------------------------------------------------------- giving the file to the converter

    /** The file as an address the converter can read from any place: a path, or this phone only (127.0.0.1, secret name) for files of other apps. */
    private class Source(ctx: Context, uri: Uri) : Closeable {
        val url: String
        private var fd: ParcelFileDescriptor? = null; private var s: ServerSocket? = null; private var copy: File? = null
        init {
            if (uri.scheme == "file") url = "file:" + uri.path
            else {
                val f = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw Unreadable("The file isn't there any more.")
                val ch = FileInputStream(f.fileDescriptor).channel
                if (f.statSize < 0 || runCatching { ch.position(1); ch.position(0) }.isFailure) {   // a stream from a cloud app: keep it while it is converted
                    val c = File(File(ctx.cacheDir, "any").apply { mkdirs() }, "in_${System.nanoTime()}"); copy = c
                    f.use { c.outputStream().use { o -> FileInputStream(it.fileDescriptor).copyTo(o, 1 shl 18) } }; url = "file:" + c.path
                } else {
                    fd = f; val size = ch.size(); val key = java.util.UUID.randomUUID().toString().replace("-", "")
                    val so = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")); s = so; url = "http://127.0.0.1:${so.localPort}/$key"
                    thread(name = "convert-file", isDaemon = true) { while (!so.isClosed) { val c = runCatching { so.accept() }.getOrNull() ?: break; thread(name = "convert-read", isDaemon = true) { runCatching { c.use { answer(it, ch, size, key) } } } } }
                }
            }
        }
        private fun answer(c: Socket, ch: java.nio.channels.FileChannel, size: Long, key: String) {
            c.tcpNoDelay = true; val r = c.getInputStream().bufferedReader(Charsets.ISO_8859_1); val first = r.readLine() ?: return; var from = 0L; var to = size - 1; var part = false
            while (true) { val l = r.readLine() ?: return; if (l.isEmpty()) break
                if (l.startsWith("range:", true)) { val (a, b) = l.substringAfter("=").trim().split("-").let { it[0] to it.getOrElse(1) { "" } }; part = true; from = a.toLongOrNull() ?: 0L; b.toLongOrNull()?.let { to = min(it, size - 1) } } }
            val o = c.getOutputStream()
            if (!first.contains("/$key")) { o.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return }
            if (from >= size) { o.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return }
            o.write(("HTTP/1.1 ${if (part) "206 Partial Content" else "200 OK"}\r\nAccept-Ranges: bytes\r\nContent-Type: application/octet-stream\r\nContent-Length: ${to - from + 1}\r\n" + (if (part) "Content-Range: bytes $from-$to/$size\r\n" else "") + "Connection: close\r\n\r\n").toByteArray())
            if (first.startsWith("HEAD")) return
            val b = ByteBuffer.allocate(1 shl 18); var p = from
            while (p <= to) { b.clear(); b.limit(min(b.capacity().toLong(), to - p + 1).toInt()); val n = ch.read(b, p); if (n <= 0) break; o.write(b.array(), 0, n); p += n }
        }
        override fun close() { runCatching { s?.close() }; runCatching { fd?.close() }; copy?.delete() }
    }

    // ---------------------------------------------------------------- what is in it

    class Video(val index: Int, val codec: String, val w: Int, val h: Int, val turn: Int, val fps: Double, val ten: Boolean, val rgb: Boolean, val matrix: String, val wide: Boolean, val transfer: Int, val laced: Boolean, val frames: Int)
    class Look(val kind: String, val video: Video?, val audio: Int?, val audioCodec: String, val seconds: Double)

    private fun ratio(t: String?): Double { val (a, b) = (t ?: "").split("/", ":").let { (it.getOrNull(0)?.toDoubleOrNull() ?: 0.0) to (it.getOrNull(1)?.toDoubleOrNull() ?: 1.0) }; return if (b == 0.0) 0.0 else a / b }

    private fun look(ctx: Context, url: String, count: Boolean = false): Look? {
        val p = start(ctx, "ffprobe", listOf("-v", "error", "-of", "json", "-show_streams", "-show_format") + (if (count) listOf("-count_packets") else emptyList()) + listOf("-i", url)); val w = Words(p)
        val guard = thread(isDaemon = true) { runCatching { if (!p.waitFor(90, TimeUnit.SECONDS)) p.destroyForcibly() } }
        val t = p.inputStream.bufferedReader().readText(); p.waitFor(); guard.interrupt()
        val j = runCatching { JSONObject(t) }.getOrNull(); val a = j?.optJSONArray("streams")
        if (a == null || a.length() == 0) { CrashLog.log("import", "not readable: ${w.text()}"); return null }
        val all = (0 until a.length()).map { a.getJSONObject(it) }; val f = j.optJSONObject("format")
        fun flag(s: JSONObject, n: String) = s.optJSONObject("disposition")?.optInt(n) == 1
        val v = all.filter { it.optString("codec_type") == "video" && !flag(it, "attached_pic") && it.optInt("width") > 0 }.let { l -> l.firstOrNull { flag(it, "default") } ?: l.firstOrNull() }
        val s = all.filter { it.optString("codec_type") == "audio" && it.optString("codec_name", "").isNotEmpty() && it.optInt("channels") > 0 }.let { l -> l.firstOrNull { flag(it, "default") } ?: l.firstOrNull() }
        val sec = f?.optString("duration")?.toDoubleOrNull() ?: v?.optString("duration")?.toDoubleOrNull() ?: 0.0
        val video = v?.let { x ->
            var ww = x.optInt("width").toDouble(); var hh = x.optInt("height").toDouble(); val sar = ratio(x.optString("sample_aspect_ratio")); if (sar in 0.2..5.0) ww *= sar
            val side = x.optJSONArray("side_data_list"); val turn = (0 until (side?.length() ?: 0)).mapNotNull { side!!.getJSONObject(it).let { q -> if (q.has("rotation")) q.optDouble("rotation").roundToInt() else null } }.firstOrNull() ?: 0
            if (abs(turn) % 180 == 90) { val k = ww; ww = hh; hh = k }
            val fmt = x.optString("pix_fmt"); val codec = x.optString("codec_name"); val r = ratio(x.optString("r_frame_rate")); val avg = ratio(x.optString("avg_frame_rate"))
            val order = x.optString("field_order"); val cs = x.optString("color_space"); val rgb = cs == "gbr" || Regex("rgb|bgr|gbr|pal8").containsMatchIn(fmt) && !fmt.startsWith("yuv")
            val tr = x.optString("color_transfer"); val wide = cs.startsWith("bt2020") || x.optString("color_primaries") == "bt2020" || tr == "smpte2084" || tr == "arib-std-b67"
            Video(x.optInt("index"), codec, ww.roundToInt(), hh.roundToInt(), turn, rate(r, avg), Regex("(9|10|12|14|16)(le|be)|p[0-9]1[0-6]|rgb48|bgr48|rgba64|bgra64|f16|f32|x2rgb|x2bgr").containsMatchIn(fmt), rgb,
                if (rgb) "auto" else if (cs.startsWith("bt2020")) "bt2020" else if (cs in setOf("bt709", "smpte170m", "smpte240m", "fcc")) cs else if (cs == "bt470bg") "bt470" else if (x.optInt("height") >= 720) "bt709" else "smpte170m",
                wide, when (tr) { "smpte2084" -> 16; "arib-std-b67" -> 18; else -> 0 }, order in setOf("tt", "bb", "tb", "bt") || order != "progressive" && codec in setOf("mpeg2video", "dvvideo"), x.optString("nb_read_packets").toIntOrNull() ?: 0)
        }
        return Look(f?.optString("format_name") ?: "", video, s?.optInt("index"), s?.optString("codec_name") ?: "", sec)
    }

    /** One steady speed for the copy: the film's own, also when the file doesn't say it plainly. */
    internal fun rate(r: Double, avg: Double): Double {
        val known = doubleArrayOf(24000 / 1001.0, 24.0, 25.0, 30000 / 1001.0, 30.0, 48.0, 50.0, 60000 / 1001.0, 60.0, 90.0, 100.0, 120000 / 1001.0, 120.0, 240.0)
        val a = if (avg in 0.5..1000.0) avg else r
        val x = if (r in 1.0..61.0 && r >= a * 0.98 || r in 61.0..241.0 && abs(r - a) < r * 0.05) r else a
        if (x !in 0.5..1000.0) return 25.0
        val near = known.minByOrNull { abs(it - x) }!!; return if (abs(near - x) < near * 0.004) near else if (x > 240) 240.0 else if (x < 1) 1.0 else if (x in 61.0..100.0) 60.0 else x
    }

    fun moves(ctx: Context, uri: Uri): Boolean = there(ctx) && runCatching { Source(ctx, uri).use { s -> (look(ctx, s.url, true)?.video?.frames ?: 0) > 1 } }.getOrDefault(false)
    fun sound(ctx: Context, uri: Uri): String? = if (!there(ctx)) null else runCatching { Source(ctx, uri).use { s -> look(ctx, s.url)?.let { if (it.audio != null) it.audioCodec else null } } }.getOrNull()

    // ---------------------------------------------------------------- names of the copies

    private fun named(ctx: Context, uri: Uri, ext: String): File {
        val name = MediaProbe.displayName(ctx, uri).substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_-]+"), "-").trim('-').take(40).ifEmpty { "file" }
        val size = runCatching { if (uri.scheme == "file") File(uri.path!!).length() else ctx.contentResolver.openFileDescriptor(uri, "r")!!.use { it.statSize } }.getOrDefault(0L)
        return File(File(ctx.filesDir, "imports").apply { mkdirs() }, "$name~${uri.toString().hashCode().toUInt().toString(16)}${size.toString(16)}.$ext")
    }

    private fun room(ctx: Context, bytes: Long) { if (ctx.filesDir.usableSpace < bytes + 400_000_000L) throw Unreadable("Not enough free space on the phone to open this file (it needs about ${(bytes / 1_000_000_000.0).let { "%.1f".format(it) }} GB).") }

    /** A plain copy, for files that come without saying what they are. */
    fun keep(ctx: Context, uri: Uri, ext: String): File { val o = named(ctx, uri, ext.filter { it.isLetterOrDigit() }.ifEmpty { "jpg" }); if (o.length() == 0L) { val t = File(o.path + ".part"); ctx.contentResolver.openInputStream(uri)!!.use { i -> t.outputStream().use { i.copyTo(it, 1 shl 18) } }; t.renameTo(o) }; return o }

    // ---------------------------------------------------------------- video

    /** A copy of [uri] the whole app can use. [only]: the pictures are fine, just give it sound the phone can play. */
    fun video(ctx: Context, uri: Uri, stopped: () -> Boolean, progress: (Int) -> Unit, only: Boolean = false): File {
        val out = named(ctx, uri, "mp4"); if (out.length() > 1000) return out
        Source(ctx, uri).use { s ->
            val l = look(ctx, s.url); val v = l?.video ?: throw Unreadable(if (l?.audio != null) "There is only sound in this file, no video." else "This file is damaged or protected, or it isn't a video or a photo.")
            CrashLog.log("import", "converting ${l.kind} ${v.codec} ${v.w}x${v.h} ${"%.3f".format(v.fps)}fps ${if (v.ten) "10" else "8"} bit, turn ${v.turn}, ${if (v.laced) "interlaced, " else ""}sound ${l.audioCodec}, ${l.seconds} s")
            val known = v.codec == "h264" || v.codec == "hevc"
            if (only || known && !v.laced && !v.rgb && (v.codec == "hevc" || !v.ten) && !l.kind.contains("avi")) repack(ctx, s.url, l, v, out, stopped, progress)?.let { return it }
            if (only) throw Unreadable("its sound can't be read")
            return convert(ctx, s.url, l, v, out, stopped, progress)
        }
    }

    /** Waits for a process that tells its progress; its result. */
    private fun follow(p: Process, seconds: Double, stopped: () -> Boolean, progress: (Int) -> Unit): Int {
        val t = thread(isDaemon = true) { runCatching { p.inputStream.bufferedReader().forEachLine { l -> if (l.startsWith("out_time_us=") && seconds > 0) l.substringAfter('=').toLongOrNull()?.let { progress((it / 10_000 / seconds).toInt().coerceIn(0, 99)) } } } }
        while (!p.waitFor(150, TimeUnit.MILLISECONDS)) if (stopped()) { p.destroyForcibly(); throw CancellationException() }
        t.join(1000); return p.exitValue()
    }

    private val QUIET = listOf("-hide_banner", "-nostdin", "-nostats", "-y", "-loglevel", "error")
    private val AAC = listOf("-c:a", "aac", "-b:a", "320k", "-ac", "2", "-ar", "48000")

    private fun repack(ctx: Context, url: String, l: Look, v: Video, out: File, stopped: () -> Boolean, progress: (Int) -> Unit): File? {
        val tmp = File(out.path + ".part"); tmp.delete()
        try {
            val p = start(ctx, "ffmpeg", QUIET + listOf("-i", url, "-map", "0:${v.index}", "-c:v", "copy") + (if (v.codec == "hevc") listOf("-tag:v", "hvc1") else emptyList()) +
                (if (l.audio != null) listOf("-map", "0:${l.audio}", "-af", "aresample=async=1") + AAC else emptyList()) + listOf("-strict", "-2", "-movflags", "+faststart", "-progress", "pipe:1", "-f", "mp4", "file:" + tmp.path))
            val w = Words(p); val code = follow(p, l.seconds, stopped, progress)
            if (code != 0 || tmp.length() < 1000 || !MediaImport.playable(ctx, Uri.fromFile(tmp))) { CrashLog.log("import", "repacking didn't work ($code): ${w.text()}"); return null }
            return if (tmp.renameTo(out)) out else null
        } finally { tmp.delete() }
    }

    /** The biggest size near [w]×[h] this phone can write, with the encoder for it. */
    private fun fit(w: Int, h: Int, ten: Boolean): Triple<Int, Int, MediaImport.Enc> {
        val sizes = ArrayList<Pair<Int, Int>>(); fun add(k: Double) { sizes += max(2, (w * k / 2).roundToInt() * 2) to max(2, (h * k / 2).roundToInt() * 2) }
        add(1.0); if (min(w, h) < 400) for (k in intArrayOf(2, 3, 4, 8, 16)) add(k.toDouble()); for (m in intArrayOf(4096, 3840, 2560, 1920, 1280)) if (max(w, h) > m) add(m.toDouble() / max(w, h))
        for ((a, b) in sizes) runCatching { MediaImport.encoder(a, b, ten) }.getOrNull()?.let { return Triple(a, b, it) }
        throw Unreadable("This video's size (${w}×$h) can't be used on this phone.")
    }

    private fun convert(ctx: Context, url: String, l: Look, v: Video, out: File, stopped: () -> Boolean, progress: (Int) -> Unit): File {
        val (w, h, e) = fit(v.w, v.h, v.ten); val fps = v.fps; val total = (l.seconds * fps).toLong().coerceAtLeast(1)
        val bits = (Bake.bitrate(min(w, h)) * (if (fps > 40) 1.4 else 1.0)).toInt(); room(ctx, (l.seconds * bits / 8 * 0.6).toLong())
        val tmp = File(out.path + ".part"); tmp.delete(); val sound = File(out.path + ".m4a"); sound.delete()
        var p: Process? = null; val cores = Runtime.getRuntime().availableProcessors().coerceIn(2, 8); val pool = Executors.newFixedThreadPool(cores)
        val run: (List<() -> Unit>) -> Unit = { j -> val i = AtomicInteger(); pool.invokeAll(List(cores) { Callable { while (true) { val k = i.getAndIncrement(); if (k >= j.size) break; j[k]() } } }).forEach { it.get() } }
        var enc: MediaCodec? = null; var mux: MediaMuxer? = null; var ex: MediaExtractor? = null; val free = ArrayBlockingQueue<ByteArray>(3); val full = ArrayBlockingQueue<ByteArray>(4); val end = ByteArray(0)
        try {
            // The sound first, as its own small file.
            if (l.audio != null) {
                val q = start(ctx, "ffmpeg", QUIET + listOf("-i", url, "-map", "0:${l.audio}", "-vn", "-af", "aresample=48000:async=1:first_pts=0") + AAC + listOf("-use_editlist", "0", "-progress", "pipe:1", "-f", "ipod", "file:" + sound.path)); val said = Words(q)
                val code = follow(q, l.seconds, stopped) { progress(it / 20) }
                if (sound.length() > 500) ex = runCatching { MediaExtractor().apply { setDataSource(sound.path); selectTrack(0) } }.getOrNull()
                if (code != 0) CrashLog.log("import", "sound of the file ($code): ${said.text()}")
            }
            val ten = e.ten; val one = w * h * 3 / 2 * (if (ten) 2 else 1); val matrix = if (v.wide) "bt2020" else "bt709"
            val filter = (if (v.laced) "bwdif=mode=send_frame:parity=auto:deint=interlaced," else "") + "scale=$w:$h:flags=lanczos+accurate_rnd+full_chroma_int:in_color_matrix=${v.matrix}:out_color_matrix=$matrix:out_range=tv,setsar=1,format=${if (ten) "p010le" else "nv12"}"
            val pr = start(ctx, "ffmpeg", QUIET + listOf("-i", url, "-map", "0:${v.index}", "-an", "-sn", "-dn", "-vf", filter, "-fps_mode", "cfr", "-r", "%.6f".format(java.util.Locale.US, fps), "-f", "rawvideo", "pipe:1")); p = pr; val words = Words(pr)
            repeat(3) { free.put(ByteArray(one)) }
            thread(name = "convert-pictures", isDaemon = true) {
                runCatching { val i = pr.inputStream; while (true) { val b = free.take(); if (b === end || !filled(i, b)) break; full.put(b) } }; runCatching { full.put(end) }
            }
            val en = MediaCodec.createByCodecName(e.name); enc = en
            en.configure(MediaFormat.createVideoFormat(e.mime, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, if (ten) MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010 else MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, bits); setFloat(MediaFormat.KEY_FRAME_RATE, fps.toFloat()); setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, 0.5f)
                if (ten) setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, if (v.wide) MediaFormat.COLOR_STANDARD_BT2020 else MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, if (!ten) MediaFormat.COLOR_TRANSFER_SDR_VIDEO else when (v.transfer) { 18 -> MediaFormat.COLOR_TRANSFER_HLG; 16 -> MediaFormat.COLOR_TRANSFER_ST2084; else -> MediaFormat.COLOR_TRANSFER_SDR_VIDEO })
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); en.start()
            val m = MediaMuxer(tmp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4); mux = m
            var vt = -1; var at = -1; val info = MediaCodec.BufferInfo(); var fed = 0L; var ended = false; var done = false; var quiet = System.currentTimeMillis(); val sb = ByteBuffer.allocateDirect(1 shl 18); val ai = MediaCodec.BufferInfo()
            // The first packet of an AAC track is only its run-up: left out, so sound and picture stay together.
            val lead = if (ex != null) 21_333L else 0L
            fun sounds(until: Long) { val x = ex ?: return; while (x.sampleTime in 0..(if (until == Long.MAX_VALUE) until else until + lead)) { val t = x.sampleTime - lead; sb.clear(); val n = x.readSampleData(sb, 0); if (n > 0 && t >= -2000) { ai.set(0, n, t.coerceAtLeast(0), 0); m.writeSampleData(at, sb, ai) }; if (!x.advance()) break } }
            var next: ByteArray? = null
            while (!done) {
                if (stopped()) throw CancellationException()
                if (!ended && next == null) { next = full.poll(if (fed == 0L) 200 else 4, TimeUnit.MILLISECONDS); if (next != null) quiet = System.currentTimeMillis()
                    if (next === end && fed == 0L) throw Unreadable("No picture in this file could be read.").also { CrashLog.log("import", "no pictures: ${words.text()}") } }
                if (next != null && !ended) { val i = en.dequeueInputBuffer(2_000); if (i >= 0) {
                    val t = (fed * 1_000_000.0 / fps).toLong()
                    if (next === end) { en.queueInputBuffer(i, 0, 0, t, MediaCodec.BUFFER_FLAG_END_OF_STREAM); ended = true }
                    else {
                        val img = en.getInputImage(i); val n = if (img != null) { fill(img, next!!, w, h, ten, run); one } else raw(en.getInputBuffer(i)!!, en.inputFormat, next!!, w, h, ten)
                        en.queueInputBuffer(i, 0, n, t, 0); free.offer(next!!); fed++; progress((5 + fed * 95 / total).toInt().coerceAtMost(99))
                    }
                    next = null; quiet = System.currentTimeMillis() } }
                while (true) {
                    val o = en.dequeueOutputBuffer(info, if (ended) 10_000 else 0)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { vt = m.addTrack(en.outputFormat); ex?.let { at = m.addTrack(it.getTrackFormat(0)) }; m.start(); continue }
                    if (o < 0) break
                    quiet = System.currentTimeMillis(); val fl = info.flags; val t = info.presentationTimeUs
                    if (info.size > 0 && fl and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) { info.flags = fl and MediaCodec.BUFFER_FLAG_KEY_FRAME; m.writeSampleData(vt, en.getOutputBuffer(o)!!, info); en.releaseOutputBuffer(o, false); sounds(t) } else en.releaseOutputBuffer(o, false)
                    if (fl and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { done = true; break }
                }
                check(System.currentTimeMillis() - quiet < 90_000) { "the converter stopped answering: ${words.text()}" }
            }
            sounds(Long.MAX_VALUE); m.stop(); m.release(); mux = null
            val code = if (pr.waitFor(5, TimeUnit.SECONDS)) pr.exitValue() else -1; CrashLog.log("import", "$fed pictures ${w}x$h -> ${e.name}${if (code != 0) ", ended with $code: ${words.text()}" else ""}")
            check(tmp.renameTo(out)) { "the copy couldn't be saved" }
            return out
        } finally { runCatching { p?.destroyForcibly() }; free.offer(end); pool.shutdownNow(); runCatching { enc?.stop() }; runCatching { enc?.release() }; runCatching { mux?.release() }; runCatching { ex?.release() }; tmp.delete(); sound.delete() }
    }

    private fun filled(i: InputStream, b: ByteArray): Boolean { var n = 0; while (n < b.size) { val k = i.read(b, n, b.size - n); if (k < 0) return false; n += k }; return true }

    /** A picture (all Y, then U and V in turns) into the encoder's own layout. */
    private fun fill(img: android.media.Image, f: ByteArray, w: Int, h: Int, ten: Boolean, run: (List<() -> Unit>) -> Unit) {
        val pl = img.planes; val jobs = ArrayList<() -> Unit>(); val s = if (ten) 2 else 1; val band = 64
        val yb = pl[0].buffer; val ys = pl[0].rowStride; val yp = pl[0].pixelStride
        for (y0 in 0 until h step band) jobs += { val b = yb.duplicate(); for (y in y0 until min(h, y0 + band)) if (yp == s) { b.position(y * ys); b.put(f, y * w * s, w * s) } else for (x in 0 until w) b.put(y * ys + x * yp, f[y * w + x]) }
        val base = w * h * s
        for (c in 1..2) { val cb = pl[c].buffer; val cs = pl[c].rowStride; val cp = pl[c].pixelStride
            for (y0 in 0 until h / 2 step band) jobs += { val b = cb.duplicate()
                for (y in y0 until min(h / 2, y0 + band)) { var i = base + y * w * s + (c - 1) * s; var o = y * cs; if (ten) for (x in 0 until w / 2) { b.put(o, f[i]); b.put(o + 1, f[i + 1]); i += 4; o += cp } else for (x in 0 until w / 2) { b.put(o, f[i]); i += 2; o += cp } } } }
        run(jobs)
    }

    /** The same into a plain buffer, for encoders that give no picture view. */
    private fun raw(b: ByteBuffer, fmt: MediaFormat, f: ByteArray, w: Int, h: Int, ten: Boolean): Int {
        val k = if (ten) 2 else 1; val st = if (fmt.containsKey(MediaFormat.KEY_STRIDE)) fmt.getInteger(MediaFormat.KEY_STRIDE).coerceAtLeast(w * k) else w * k; val sh = if (fmt.containsKey(MediaFormat.KEY_SLICE_HEIGHT)) fmt.getInteger(MediaFormat.KEY_SLICE_HEIGHT).coerceAtLeast(h) else h
        b.clear(); for (y in 0 until h) { b.position(y * st); b.put(f, y * w * k, w * k) }
        for (y in 0 until h / 2) { b.position(st * sh + y * st); b.put(f, (h + y) * w * k, w * k) }
        return st * sh + (h / 2 - 1) * st + w * k
    }

    // ---------------------------------------------------------------- photos

    private val RAW = setOf("cr3", "cr2", "crw", "nef", "nrw", "arw", "sr2", "srf", "raf", "rw2", "rwl", "orf", "dng", "pef", "srw", "x3f", "3fr", "fff", "iiq", "erf", "mrw", "kdc", "dcr", "mos", "raw")
    private val PHOTO = RAW + setOf("tif", "tiff", "psd", "psb", "tga", "exr", "hdr", "jp2", "j2k", "jpf", "jpx", "j2c", "jxl", "dds", "pcx", "qoi", "ppm", "pgm", "pbm", "pnm", "pam", "pfm", "sgi", "rgb", "bw", "ras", "sun", "dpx", "cin", "xbm", "xpm", "xwd", "jls", "pcd", "pic", "fits", "fit", "ico", "bmp", "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif")
    private fun ext(ctx: Context, uri: Uri) = MediaProbe.displayName(ctx, uri).substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }.take(5)
    fun photoName(ctx: Context, uri: Uri) = ext(ctx, uri) in PHOTO

    /** A JPEG (or PNG when it is see-through) of a photo the phone can't read. */
    fun photo(ctx: Context, uri: Uri): File {
        named(ctx, uri, "jpg").let { if (it.length() > 100) return it }; named(ctx, uri, "png").let { if (it.length() > 100) return it }
        val x = ext(ctx, uri); val dir = File(ctx.cacheDir, "any").apply { mkdirs() }; val src = File(dir, "p_${System.nanoTime()}.${x.ifEmpty { "bin" }}")
        try {
            (ctx.contentResolver.openInputStream(uri) ?: throw Unreadable("The file isn't there any more.")).use { i -> src.outputStream().use { i.copyTo(it, 1 shl 18) } }
            if (x in RAW) inside(src, named(ctx, uri, "jpg"))?.let { return it }
            val l = if (there(ctx)) look(ctx, "file:" + src.path) else null; val v = l?.video
            if (v != null) {
                val clear = v.codec !in setOf("mjpeg", "jpegls") && alpha(ctx, src)
                val out = named(ctx, uri, if (clear) "png" else "jpg"); val tmp = File(dir, "o_${System.nanoTime()}.${out.extension}")
                // Film-studio photos count light, not screen values.
                val light = if (v.codec == "exr" || v.codec == "hdr") "in_transfer=linear:out_transfer=iec61966-2-1:in_primaries=bt709:out_primaries=bt709:" else ""
                val p = start(ctx, "ffmpeg", QUIET + listOf("-i", "file:" + src.path, "-map", "0:${v.index}", "-frames:v", "1", "-vf", if (clear) "format=rgba" else "scale=${light}flags=lanczos+accurate_rnd+full_chroma_int:in_color_matrix=${v.matrix}:out_color_matrix=bt601:out_range=pc,format=yuvj444p") +
                    (if (clear) listOf("-c:v", "png") else listOf("-c:v", "mjpeg", "-q:v", "1", "-qmin", "1", "-strict", "-1")) + listOf("-update", "1", "-f", "image2", "file:" + tmp.path)); val w = Words(p)
                if (!p.waitFor(120, TimeUnit.SECONDS)) p.destroyForcibly(); val said = w.text()
                if (tmp.length() > 100 && MediaImport.bounds(tmp) != null) { CrashLog.log("import", "photo ${v.codec} ${v.w}x${v.h} -> ${out.extension}"); return out.also { tmp.copyTo(it, true); tmp.delete() } }
                tmp.delete(); CrashLog.log("import", "photo ${v.codec} not readable: $said")
            }
            // OpenCV reads some kinds the other doesn't.
            runCatching { if (org.opencv.android.OpenCVLoader.initLocal()) { val m = org.opencv.imgcodecs.Imgcodecs.imread(src.path, org.opencv.imgcodecs.Imgcodecs.IMREAD_COLOR); val o = named(ctx, uri, "jpg"); val ok = !m.empty() && org.opencv.imgcodecs.Imgcodecs.imwrite(o.path, m, org.opencv.core.MatOfInt(org.opencv.imgcodecs.Imgcodecs.IMWRITE_JPEG_QUALITY, 97)); m.release(); if (ok && o.length() > 100) { CrashLog.log("import", "photo .$x by OpenCV"); return o } else o.delete() } }
            inside(src, named(ctx, uri, "jpg"))?.let { return it }
            throw Unreadable("This photo (.$x) can't be read. It may be damaged.")
        } finally { src.delete() }
    }

    private fun alpha(ctx: Context, f: File): Boolean {
        val p = start(ctx, "ffprobe", listOf("-v", "error", "-select_streams", "v:0", "-show_entries", "stream=pix_fmt", "-of", "csv=p=0", "-i", "file:" + f.path)); Words(p)
        val t = p.inputStream.bufferedReader().readText().trim(); p.waitFor(); return Regex("rgba|bgra|argb|abgr|gbrap|yuva|ya8|ya16|pal8").containsMatchIn(t)
    }

    /** Camera raw files carry a finished JPEG of the photo: the biggest one in [f]. */
    private fun inside(f: File, out: File): File? = runCatching {
        if (f.length() > 400_000_000L) return null
        FileInputStream(f).channel.use { ch ->
            val b = ch.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, ch.size()); val n = b.limit(); var best = -1; var area = 0L; var i = 0; var tries = 0
            class At(var p: Int) : InputStream() { override fun read() = if (p < n) b.get(p++).toInt() and 255 else -1
                override fun read(a: ByteArray, o: Int, l: Int): Int { if (p >= n) return -1; val k = min(l, n - p); val d = b.duplicate(); d.position(p); d.get(a, o, k); p += k; return k } }
            while (i < n - 4 && tries < 200) {
                if (b.get(i) == 0xFF.toByte() && b.get(i + 1) == 0xD8.toByte() && b.get(i + 2) == 0xFF.toByte() && (b.get(i + 3).toInt() and 255) in 0xC0..0xEF) {
                    tries++; val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; runCatching { BitmapFactory.decodeStream(At(i), null, o) }
                    val a = o.outWidth.toLong() * o.outHeight; if (o.outWidth > 0 && a > area) { area = a; best = i }; i += 4
                } else i++
            }
            if (best < 0 || area < 400_000) return null
            var bmp = BitmapFactory.decodeStream(At(best)) ?: return null
            val turn = when (orientation(b)) { 3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f }
            val own = runCatching { android.media.ExifInterface(At(best)).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
            val t = if (own in intArrayOf(3, 6, 8)) when (own) { 3 -> 180f; 6 -> 90f; else -> 270f } else turn
            if (t != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(t) }, true)
            out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 98, it) }; CrashLog.log("import", "photo inside .${f.extension}: ${bmp.width}x${bmp.height}"); bmp.recycle(); out
        }
    }.getOrNull()

    /** How the camera was held, from a raw file's first list of facts (TIFF kinds, and CR3 where it sits after "CMT1"). */
    private fun orientation(b: ByteBuffer): Int = runCatching {
        val n = min(b.limit(), 200_000); var s = -1
        if (b.get(0) == b.get(1) && (b.get(0) == 'I'.code.toByte() || b.get(0) == 'M'.code.toByte())) s = 0
        else for (i in 0 until n - 12) if (b.get(i) == 'C'.code.toByte() && b.get(i + 1) == 'M'.code.toByte() && b.get(i + 2) == 'T'.code.toByte() && b.get(i + 3) == '1'.code.toByte()) { s = i + 4; break }
        if (s < 0) return 1
        val d = b.duplicate().order(if (b.get(s) == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN); val at = s + d.getInt(s + 4); val c = d.getShort(at).toInt() and 0xFFFF
        for (k in 0 until min(c, 200)) { val q = at + 2 + k * 12; if (d.getShort(q).toInt() and 0xFFFF == 0x0112) return d.getShort(q + 8).toInt() }
        1
    }.getOrDefault(1)
}
