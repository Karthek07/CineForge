package com.cineforge.app.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.cineforge.app.CrashLog
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

/**
 * Files the phone can't play by itself. ProRes is decoded by the app and kept as a near-lossless 10-bit HEVC copy, which
 * the whole app then uses like any other clip. Everything else goes through [AnyFormat]. What nothing can read gets a plain explanation.
 */
object MediaImport {
    class CantOpen(message: String) : Exception(message)

    private val NAMES = mapOf("aprn" to "ProRes RAW", "aprh" to "ProRes RAW HQ", "AVdn" to "DNxHD", "AVdh" to "DNxHR", "CFHD" to "CineForm", "apv1" to "APV", "vvc1" to "H.266", "vvi1" to "H.266", "avc1" to "H.264", "hvc1" to "H.265", "hev1" to "H.265", "av01" to "AV1", "vp09" to "VP9", "mjpa" to "Motion JPEG", "jpeg" to "Motion JPEG")

    /**
     * What to use for [uri]: itself when the phone can play or show it, a converted copy, or [CantOpen]. Call off the main thread.
     * ProRes is decoded by the app itself, everything else the phone doesn't know by [AnyFormat].
     */
    fun open(ctx: Context, uri: Uri, stopped: () -> Boolean, progress: (Int) -> Unit): Uri {
        val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull() ?: ""
        if (mime.startsWith("audio/")) return uri
        try {
            if (!mime.startsWith("video/")) {
                val size = bounds(ctx, uri); val photo = mime.startsWith("image/") || AnyFormat.photoName(ctx, uri)
                if (size != null && (size.third == "image/gif") && AnyFormat.moves(ctx, uri)) return Uri.fromFile(AnyFormat.video(ctx, uri, stopped, progress))
                // (Without a type the rest of the app wouldn't know it is a photo: it gets its own copy.)
                if (size != null) return if (mime.startsWith("image/") || uri.scheme == "file") uri else Uri.fromFile(AnyFormat.keep(ctx, uri, size.third.substringAfter('/').replace("jpeg", "jpg")))
                if (photo) return Uri.fromFile(AnyFormat.photo(ctx, uri))
            }
            // MP4, MOV and MKV are read by everything in the app; other kinds of file only by some phones, and only partly: those are repacked.
            val own = container(ctx, uri); if (own && playable(ctx, uri)) return withSound(ctx, uri, stopped, progress)
            val pfd = runCatching { ctx.contentResolver.openFileDescriptor(uri, "r") }.getOrNull() ?: return uri
            val mov = pfd.use { val m = Mov(FileInputStream(it.fileDescriptor).channel); if (own && runCatching { m.open() }.getOrDefault(false)) { if (m.codec in PRORES) return Uri.fromFile(prores(ctx, uri, m, stopped, progress)); m.codec } else null }
            if (!AnyFormat.there(ctx)) { if (mov == null) return uri; throw CantOpen("This video is ${NAMES[mov] ?: mov}. This phone can't play that kind of video, so it can't be edited.") }
            return try { Uri.fromFile(AnyFormat.video(ctx, uri, stopped, progress)) } catch (e: java.util.concurrent.CancellationException) { throw e }
            catch (e: Exception) { if (playable(ctx, uri)) uri else throw e }
        } catch (e: AnyFormat.Unreadable) { throw CantOpen("${com.cineforge.app.model.MediaProbe.displayName(ctx, uri)}: ${e.message}") }
    }

    private val PRORES = setOf("apch", "apcn", "apcs", "apco", "ap4h", "ap4x")

    /** Size and kind of a picture the phone can show, or null. */
    private fun bounds(ctx: Context, uri: Uri): Triple<Int, Int, String>? = runCatching {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }; ctx.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
        // (A few zeros at the start of an MPEG file look like the old WAP picture kind.)
        if (o.outWidth > 0 && o.outHeight > 0 && o.outMimeType != "image/vnd.wap.wbmp") Triple(o.outWidth, o.outHeight, o.outMimeType ?: "") else null
    }.getOrNull()
    internal fun bounds(f: File): Pair<Int, Int>? { val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }; android.graphics.BitmapFactory.decodeFile(f.path, o); return if (o.outWidth > 0) o.outWidth to o.outHeight else null }

    /** MP4, MOV, 3GP, MKV or WebM. */
    private fun container(ctx: Context, uri: Uri): Boolean = runCatching {
        val b = ByteArray(12); ctx.contentResolver.openInputStream(uri)!!.use { i -> var n = 0; while (n < 12) { val k = i.read(b, n, 12 - n); if (k < 0) break; n += k } }
        val t = String(b, 4, 4, Charsets.ISO_8859_1); b[0] == 0x1A.toByte() && b[1] == 0x45.toByte() && b[2] == 0xDF.toByte() || t in setOf("ftyp", "moov", "mdat", "wide", "free", "skip", "pnot")
    }.getOrDefault(false)

    /** Some files carry uncompressed sound the phone doesn't see: the picture is then copied untouched next to sound it can play. */
    private fun withSound(ctx: Context, uri: Uri, stopped: () -> Boolean, progress: (Int) -> Unit): Uri {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            val at = Pcm.track(ex)
            if (at != null) {
                val f = ex.getTrackFormat(at); if (f.getString(MediaFormat.KEY_MIME) == "audio/raw" || runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(f) }.getOrNull() != null || !AnyFormat.there(ctx)) return uri
                CrashLog.log("import", "sound ${f.getString(MediaFormat.KEY_MIME)} can't be played here: made again"); return runCatching { Uri.fromFile(AnyFormat.video(ctx, uri, stopped, progress, only = true)) }.getOrElse { if (it is java.util.concurrent.CancellationException) throw it; uri }
            }
            val pfd = runCatching { ctx.contentResolver.openFileDescriptor(uri, "r") }.getOrNull() ?: return uri
            pfd.use { p ->
                val mov = Mov(FileInputStream(p.fileDescriptor).channel); if (!runCatching { mov.open() }.getOrDefault(false) || mov.sound == null) {
                    // Sound of a kind the phone doesn't even list (DTS in an MKV).
                    if (ex.trackCount > 0 && AnyFormat.sound(ctx, uri) != null) return runCatching { Uri.fromFile(AnyFormat.video(ctx, uri, stopped, progress, only = true)) }.getOrElse { if (it is java.util.concurrent.CancellationException) throw it; uri }
                    return uri
                }
                val out = File(File(ctx.filesDir, "imports").apply { mkdirs() }, "s_${uri.toString().hashCode().toUInt().toString(16)}_${mov.sizes.size}_${mov.durationUs}.mp4"); if (out.length() > 1000) return Uri.fromFile(out)
                val s = aac(ctx, uri, mov, stopped) ?: return uri
                CrashLog.log("import", "sound the phone can't see: ${mov.sound!!.bits} bit, ${mov.sound!!.channels} ch; the picture is copied")
                val t = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }; val f = ex.getTrackFormat(t); ex.selectTrack(t)
                val tmp = File(out.path + ".part"); tmp.delete(); val m = MediaMuxer(tmp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    m.setOrientationHint(mov.rotation); val vt = m.addTrack(f); val at = m.addTrack(s.first); m.start()
                    val buf = ByteBuffer.allocateDirect((mov.sizes.maxOrNull() ?: 0) + (1 shl 20)); val info = MediaCodec.BufferInfo(); var i = 0; var n = 0
                    while (ex.sampleTime >= 0) {
                        if (stopped()) throw java.util.concurrent.CancellationException()
                        buf.clear(); val k = ex.readSampleData(buf, 0); val ts = ex.sampleTime; info.set(0, k, ts, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0); m.writeSampleData(vt, buf, info)
                        while (i < s.second.size && s.second[i].first <= ts) { val (q, d) = s.second[i++]; info.set(0, d.size, q, 0); m.writeSampleData(at, ByteBuffer.wrap(d), info) }
                        if (n++ % 30 == 0) progress((n * 100L / mov.sizes.size.coerceAtLeast(1)).toInt().coerceAtMost(99)); if (!ex.advance()) break
                    }
                    while (i < s.second.size) { val (q, d) = s.second[i++]; info.set(0, d.size, q, 0); m.writeSampleData(at, ByteBuffer.wrap(d), info) }
                    m.stop(); check(tmp.renameTo(out)); return Uri.fromFile(out)
                } finally { runCatching { m.release() }; tmp.delete() }
            }
        } catch (e: java.util.concurrent.CancellationException) { throw e }
        catch (e: Exception) { CrashLog.error("import-sound", e); return uri } finally { ex.release() }
    }

    /** True when there is no video in it, or video with a decoder on this phone. */
    internal fun playable(ctx: Context, uri: Uri): Boolean {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(ctx, uri, null)
            val v = (0 until ex.trackCount).map { ex.getTrackFormat(it) }.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            if (v == null) return false
            val m = v.getString(MediaFormat.KEY_MIME)!!
            val all = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { c -> !c.isEncoder && c.supportedTypes.any { it.equals(m, true) } }
            if (m == MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION) return true
            if (all.isEmpty()) return false
            // The camera kinds of H.264 (10 bit, 4:2:2) and H.265 (4:2:2, 4:4:4): many phones have the decoder but not for these.
            val head = v.getByteBuffer("csd-0")?.let { b -> ByteArray(min(b.remaining(), 200)).also { b.duplicate().get(it) } } ?: return true
            if (m == MediaFormat.MIMETYPE_VIDEO_AVC) {
                val i = (0 until head.size - 5).firstOrNull { head[it].toInt() == 0 && head[it + 1].toInt() == 0 && head[it + 2].toInt() == 1 && head[it + 3].toInt() and 31 == 7 } ?: return true
                val need = when (head[i + 4].toInt() and 255) { 110 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10; 122 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh422; 244, 44 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh444; else -> return true }
                return all.any { c -> c.getCapabilitiesForType(m).profileLevels.any { it.profile == need } }
            }
            if (m == MediaFormat.MIMETYPE_VIDEO_HEVC) {
                val i = (0 until head.size - 7).firstOrNull { head[it].toInt() == 0 && head[it + 1].toInt() == 0 && head[it + 2].toInt() == 1 && (head[it + 3].toInt() shr 1) and 63 == 33 } ?: return true
                if (head[i + 6].toInt() and 31 < 4) return true
                var seen = false; runCatching { if (org.opencv.android.OpenCVLoader.initLocal()) VideoFrames.decode(ctx, uri, 0L, 200_000L, 320, color = false, isCancelled = { seen }) { _, x -> seen = true; x.release() } }
                return seen
            }
            true
        } catch (e: Exception) { false } finally { ex.release() }
    }

    internal class Enc(val name: String, val mime: String, val ten: Boolean)

    internal fun encoder(w: Int, h: Int, deep: Boolean = true): Enc {
        fun find(mime: String, color: Int) = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, true) } }
            .filter { i -> val c = i.getCapabilitiesForType(mime); color in c.colorFormats && c.videoCapabilities?.isSizeSupported(w, h) == true }.sortedBy { if (it.isHardwareAccelerated) 0 else 1 }.firstOrNull()?.name
        if (deep) find(MediaFormat.MIMETYPE_VIDEO_HEVC, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010)?.let { return Enc(it, MediaFormat.MIMETYPE_VIDEO_HEVC, true) }
        val f = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        find(MediaFormat.MIMETYPE_VIDEO_HEVC, f)?.let { return Enc(it, MediaFormat.MIMETYPE_VIDEO_HEVC, false) }
        find(MediaFormat.MIMETYPE_VIDEO_AVC, f)?.let { return Enc(it, MediaFormat.MIMETYPE_VIDEO_AVC, false) }
        error("this phone has no encoder for ${w}×$h")
    }

    private fun prores(ctx: Context, uri: Uri, mov: Mov, stopped: () -> Boolean, progress: (Int) -> Unit): File {
        val dir = File(ctx.filesDir, "imports").apply { mkdirs() }
        val out = File(dir, "pr_${uri.toString().hashCode().toUInt().toString(16)}_${mov.sizes.size}_${mov.durationUs}.mp4")
        if (out.length() > 1000) return out
        val n = mov.sizes.size; val w = mov.width / 2 * 2; val h = mov.height / 2 * 2; val fps = (n * 1_000_000.0 / mov.durationUs.coerceAtLeast(1)).coerceIn(1.0, 240.0)
        val sound = runCatching { aac(ctx, uri, mov, stopped) }.onFailure { if (!stopped()) CrashLog.error("import-sound", it) }.getOrNull()
        val e = encoder(w, h); CrashLog.log("import", "ProRes ${mov.codec} ${w}x$h ${"%.2f".format(fps)}fps $n frames -> ${e.name}${if (e.ten) " 10-bit" else " 8-bit"}, sound ${sound?.second?.size}")
        val tmp = File(out.path + ".part"); tmp.delete()
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(2, 8); val pool = Executors.newFixedThreadPool(cores)
        val run: (List<() -> Unit>) -> Unit = { l -> val i = AtomicInteger(); pool.invokeAll(List(cores) { Callable { while (true) { val k = i.getAndIncrement(); if (k >= l.size) break; l[k]() } } }).forEach { it.get() } }
        val enc = MediaCodec.createByCodecName(e.name); var mux: MediaMuxer? = null
        try {
            val pr = ProRes(); var bytes = mov.frame(0, null); var f = pr.decode(bytes, null, run)
            val hdr = f.transfer == 18 || f.transfer == 16
            val fmt = MediaFormat.createVideoFormat(e.mime, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, if (e.ten) MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010 else MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, (Bake.bitrate(min(w, h)) * (if (fps > 40) 1.4 else 1.0)).toInt()); setFloat(MediaFormat.KEY_FRAME_RATE, fps.toFloat()); setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, 0.5f)
                if (e.ten) setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, if (hdr || f.primaries == 9 || f.matrix == 9) MediaFormat.COLOR_STANDARD_BT2020 else MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, if (!e.ten) MediaFormat.COLOR_TRANSFER_SDR_VIDEO else when (f.transfer) { 18 -> MediaFormat.COLOR_TRANSFER_HLG; 16 -> MediaFormat.COLOR_TRANSFER_ST2084; else -> MediaFormat.COLOR_TRANSFER_SDR_VIDEO })
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            }
            enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); enc.start()
            val m = MediaMuxer(tmp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { mux = it }; m.setOrientationHint(mov.rotation)
            var vt = -1; var at = -1; var si = 0; val info = MediaCodec.BufferInfo(); var fed = 0; var done = false; var quiet = System.currentTimeMillis()
            fun sounds(until: Long) { val s = sound ?: return; while (si < s.second.size && s.second[si].first <= until) { val (t, d) = s.second[si++]; info.set(0, d.size, t, 0); m.writeSampleData(at, ByteBuffer.wrap(d), info) } }
            while (!done) {
                if (stopped()) throw java.util.concurrent.CancellationException()
                if (fed <= n) { val i = enc.dequeueInputBuffer(2_000); if (i >= 0) {
                    if (fed == n) { enc.queueInputBuffer(i, 0, 0, mov.durationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed++ }
                    else {
                        if (fed > 0) { bytes = mov.frame(fed, bytes); runCatching { f = pr.decode(bytes, f, run) }.onFailure { CrashLog.log("import", "frame $fed: ${it.message}") } }
                        val img = enc.getInputImage(i); val size = if (img != null) { fill(img, f, w, h, e.ten, run); w * h * (if (e.ten) 3 else 3) / (if (e.ten) 1 else 2) } else raw(enc.getInputBuffer(i)!!, enc.inputFormat, f, w, h, e.ten)
                        enc.queueInputBuffer(i, 0, size, mov.times[fed], 0); fed++; quiet = System.currentTimeMillis(); progress((fed * 100L / n).toInt())
                    } } }
                while (true) {
                    val o = enc.dequeueOutputBuffer(info, if (fed > n) 10_000 else 0)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { vt = m.addTrack(enc.outputFormat); if (sound != null) at = m.addTrack(sound.first); m.start(); continue }
                    if (o < 0) break
                    quiet = System.currentTimeMillis()
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) { val t = info.presentationTimeUs; m.writeSampleData(vt, enc.getOutputBuffer(o)!!, info); val fl = info.flags; enc.releaseOutputBuffer(o, false); sounds(t); if (fl and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { done = true; break } }
                    else { val fl = info.flags; enc.releaseOutputBuffer(o, false); if (fl and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { done = true; break } }
                }
                check(System.currentTimeMillis() - quiet < 30_000) { "the encoder stopped answering" }
            }
            sounds(Long.MAX_VALUE); m.stop(); m.release(); mux = null
            check(tmp.renameTo(out)) { "the copy couldn't be saved" }
            return out
        } finally { pool.shutdownNow(); runCatching { enc.stop() }; runCatching { enc.release() }; runCatching { mux?.release() }; tmp.delete() }
    }

    /** Writes a frame into the encoder's picture: 4:2:0 from 4:2:2 (or 4:4:4), 10 bits kept when the encoder has them. */
    private fun fill(img: android.media.Image, f: ProRes.Frame, w: Int, h: Int, ten: Boolean, run: (List<() -> Unit>) -> Unit) {
        val pl = img.planes; val jobs = ArrayList<() -> Unit>()
        val yb = pl[0].buffer; val ys = pl[0].rowStride; val yp = pl[0].pixelStride
        val band = 64
        for (y0 in 0 until h step band) jobs += { val b = yb.duplicate().order(ByteOrder.nativeOrder()); val row = ByteArray(w * yp)
            for (y in y0 until min(h, y0 + band)) { var s = y * f.stride; if (ten) for (x in 0 until w) { val v = f.y[s++].toInt() shl 6; row[x * yp] = v.toByte(); row[x * yp + 1] = (v shr 8).toByte() } else for (x in 0 until w) row[x * yp] = min(255, (f.y[s++] + 2) shr 2).toByte()
                b.position(y * ys); b.put(row, 0, if (yp == 1 || ten) w * yp else (w - 1) * yp + 1) } }
        for (c in 1..2) { val src = if (c == 1) f.u else f.v; val cb = pl[c].buffer; val cs = pl[c].rowStride; val cp = pl[c].pixelStride
            for (y0 in 0 until h / 2 step band) jobs += { val b = cb.duplicate().order(ByteOrder.nativeOrder())
                for (y in y0 until min(h / 2, y0 + band)) { val a = y * 2 * f.cStride; val d = a + f.cStride; var o = y * cs
                    for (x in 0 until w / 2) { val v = if (f.c444) (src[a + x * 2] + src[a + x * 2 + 1] + src[d + x * 2] + src[d + x * 2 + 1] + 2) shr 2 else (src[a + x] + src[d + x] + 1) shr 1
                        if (ten) { b.put(o, (v shl 6).toByte()); b.put(o + 1, (v shr 2).toByte()) } else b.put(o, min(255, (v + 2) shr 2).toByte()); o += cp } } } }
        run(jobs)
    }

    /** The same into a plain buffer (Y, then UV pairs), for encoders that give no picture view. */
    private fun raw(b: ByteBuffer, fmt: MediaFormat, f: ProRes.Frame, w: Int, h: Int, ten: Boolean): Int {
        val k = if (ten) 2 else 1; val st = if (fmt.containsKey(MediaFormat.KEY_STRIDE)) fmt.getInteger(MediaFormat.KEY_STRIDE).coerceAtLeast(w * k) else w * k; val sh = if (fmt.containsKey(MediaFormat.KEY_SLICE_HEIGHT)) fmt.getInteger(MediaFormat.KEY_SLICE_HEIGHT).coerceAtLeast(h) else h
        b.clear(); val row = ByteArray(w * k)
        fun p(i: Int, v: Int) { if (ten) { row[i * 2] = (v shl 6).toByte(); row[i * 2 + 1] = (v shr 2).toByte() } else row[i] = min(255, (v + 2) shr 2).toByte() }
        for (y in 0 until h) { for (x in 0 until w) p(x, f.y[y * f.stride + x].toInt()); b.position(y * st); b.put(row) }
        for (y in 0 until h / 2) { val a = y * 2 * f.cStride; val q = if (f.c444) 2 else 1; for (x in 0 until w / 2) { p(x * 2, (f.u[a + x * q] + f.u[a + f.cStride + x * q] + 1) shr 1); p(x * 2 + 1, (f.v[a + x * q] + f.v[a + f.cStride + x * q] + 1) shr 1) }; b.position(st * sh + y * st); b.put(row) }
        return st * sh + (h / 2 - 1) * st + w * k
    }

    /** The file's sound as AAC (320 kb/s): format and (time, data) of every packet, or null when it is silent. */
    private fun aac(ctx: Context, uri: Uri, mov: Mov, stopped: () -> Boolean): Pair<MediaFormat, List<Pair<Long, ByteArray>>>? {
        val ex = MediaExtractor(); val has = try { ex.setDataSource(ctx, uri, null); Pcm.track(ex) != null } finally { ex.release() }
        val own = mov.sound; if (!has && own == null) return null
        val rate = AudioLab.RATE
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 2).apply { setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC); setInteger(MediaFormat.KEY_BIT_RATE, 320_000); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384) }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC); val out = ArrayList<Pair<Long, ByteArray>>(); var of: MediaFormat? = null
        try {
            enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); enc.start(); val info = MediaCodec.BufferInfo(); var fed = 0L; var win = 0; var end = false; var done = false
            var s: AudioLab.Stereo? = null; var p = 0; val sec = 30
            while (!done) {
                if (stopped()) return null
                if (!end) { val i = enc.dequeueInputBuffer(2_000); if (i >= 0) {
                    if (s == null || p >= s.size) { s = if (own != null) {
                            // Read by the app itself, brought to 48 kHz where needed.
                            val r = own.rate.toDouble() / rate; val a = (win.toLong() * sec * rate * r).toLong(); val y = mov.soundAt(a, (sec * rate * r).toInt() + 2); val k = min((sec * rate).toLong(), ((own.total - a) / r).toLong().coerceAtLeast(0)).toInt()
                            fun g(j: Int, h: Int): Float { val q = j * r; val i0 = q.toInt(); val t = (q - i0).toFloat(); val u = y.getOrElse(i0 * 2 + h) { 0f }; val v = y.getOrElse(i0 * 2 + 2 + h) { u }; return u + (v - u) * t }
                            AudioLab.Stereo(FloatArray(k) { g(it, 0) }, FloatArray(k) { g(it, 1) })
                        } else AudioLab.decode(ctx, uri.toString(), win * sec * 1_000_000L, (win + 1) * sec * 1_000_000L - 1, maxSec = sec); p = 0; win++ }
                    val x = s
                    if (x == null || x.size == 0) { enc.queueInputBuffer(i, 0, 0, fed * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM); end = true }
                    else { val b = enc.getInputBuffer(i)!!.order(ByteOrder.nativeOrder()); b.clear(); val k = min(x.size - p, min(1024, b.capacity() / 4)); for (j in 0 until k) { b.putShort((x.l[p + j].coerceIn(-1f, 1f) * 32767).toInt().toShort()); b.putShort((x.r[p + j].coerceIn(-1f, 1f) * 32767).toInt().toShort()) }
                        enc.queueInputBuffer(i, 0, k * 4, fed * 1_000_000L / rate, 0); fed += k; p += k } } }
                val o = enc.dequeueOutputBuffer(info, 2_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) of = enc.outputFormat
                else if (o >= 0) { if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) { val a = ByteArray(info.size); val b = enc.getOutputBuffer(o)!!; b.position(info.offset); b.get(a); out += info.presentationTimeUs to a }; enc.releaseOutputBuffer(o, false); if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true }
            }
        } finally { runCatching { enc.stop() }; runCatching { enc.release() } }
        return of?.let { it to out }
    }
}
