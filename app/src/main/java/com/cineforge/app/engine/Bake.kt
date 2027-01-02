@file:OptIn(UnstableApi::class)

package com.cineforge.app.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.cineforge.app.CrashLog
import com.cineforge.app.model.Project
import com.cineforge.app.model.VideoClip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import kotlin.coroutines.resume

/** Renders pieces of the timeline to near-lossless files that the timeline then plays: compound clips and reversed clips. */
object Bake {
    fun dir(ctx: Context) = File(ctx.filesDir, "compound").apply { mkdirs() }

    private val json = Json { encodeDefaults = false }

    /** File a compound clip plays: its name changes whenever anything inside it changes. */
    fun compoundFile(ctx: Context, inner: Project): File {
        val text = json.encodeToString(Project.serializer(), inner.copy(updatedAt = 0L, name = "", markers = emptyList(), trackLock = emptyList()))
        val h = java.security.MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
        return File(dir(ctx), "c_${inner.id}_$h.mp4")
    }

    /** These files are encoded once more in the export, so they stay close to lossless. */
    fun bitrate(shortSide: Int) = if (shortSide > 1440) 160_000_000 else if (shortSide > 1080) 100_000_000 else if (shortSide >= 1000) 70_000_000 else 24_000_000

    /** Runs [comp] into [out] (main thread). [intra] makes every frame a key frame. Throws when it can't. */
    suspend fun render(ctx: Context, comp: Composition, out: File, bitrate: Int, intra: Boolean, h264: Boolean = false, onProgress: (Int) -> Unit) = withContext(Dispatchers.Main) {
        val tmp = File(out.path + ".part"); tmp.delete()
        val err = coroutineScope {
            suspendCancellableCoroutine<Exception?> { cont ->
                val v = VideoEncoderSettings.Builder().setBitrate(bitrate)
                if (intra) v.setiFrameIntervalSeconds(0f)
                val t = Transformer.Builder(ctx)
                    .setVideoMimeType(if (h264) MimeTypes.VIDEO_H264 else MimeTypes.VIDEO_H265).setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setAudioMixerFactory(SafeAudioMixer.Factory())
                    .setEncoderFactory(DefaultEncoderFactory.Builder(ctx).setRequestedVideoEncoderSettings(v.build())
                        .setRequestedAudioEncoderSettings(androidx.media3.transformer.AudioEncoderSettings.Builder().setBitrate(320_000).build()).setEnableFallback(true).build())
                    .setMaxDelayBetweenMuxerSamplesMs(180_000L)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) { if (cont.isActive) cont.resume(null) }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) { if (cont.isActive) cont.resume(exportException) }
                    }).build()
                t.start(comp, tmp.path)
                launch {
                    val ph = ProgressHolder()
                    while (cont.isActive) { delay(300); if (cont.isActive && t.getProgress(ph) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(ph.progress) }
                }
                cont.invokeOnCancellation { android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { t.cancel() }; tmp.delete() } }
            }
        }
        if (err != null) { tmp.delete(); throw err }
        check(tmp.renameTo(out)) { "the file couldn't be saved" }
    }

    /**
     * The used part of [c] played backwards, picture only. Encoded once with every frame a key frame; those
     * frames are then stored in reverse order untouched, so turning it around costs no quality and no memory.
     */
    suspend fun reverse(ctx: Context, c: VideoClip, out: File, onProgress: (Int) -> Unit) {
        val fwd = File(out.path + ".fwd")
        try {
            val item = EditedMediaItem.Builder(MediaItem.Builder().setUri(Uri.parse(c.uri)).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.startMs).setEndPositionMs(c.endMs).build()).build())
                .setRemoveAudio(true)
                // An effect that changes nothing: makes sure the picture is really encoded again, not copied.
                .setEffects(androidx.media3.transformer.Effects(emptyList(), listOf(androidx.media3.effect.Brightness(0.0001f)))).build()
            val comp = Composition.Builder(EditedMediaItemSequence.withAudioAndVideoFrom(listOf(item)))
                .setHdrMode(if (c.isHdr) Composition.HDR_MODE_KEEP_HDR else Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL).build()
            render(ctx, comp, fwd, (bitrate(minOf(c.width, c.height)) * 1.5).toInt(), intra = true) { onProgress(it * 9 / 10) }
            withContext(Dispatchers.IO) { flip(fwd, out) { onProgress(90 + it / 10) } }
        } finally { fwd.delete() }
    }

    private fun flip(src: File, out: File, onProgress: (Int) -> Unit) {
        val ex = MediaExtractor()
        val tmp = File(out.path + ".part")
        var mux: MediaMuxer? = null
        try {
            ex.setDataSource(src.path)
            val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
            val fmt = ex.getTrackFormat(track)
            ex.selectTrack(track)
            val pts = ArrayList<Long>(); var biggest = 0L
            while (ex.sampleTime >= 0) {
                check(ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) { "this phone's encoder can't store single frames" }
                pts += ex.sampleTime; biggest = maxOf(biggest, ex.sampleSize)
                if (!ex.advance()) break
            }
            check(pts.size > 1) { "no frames" }
            val m = MediaMuxer(tmp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { mux = it }
            if (fmt.containsKey(MediaFormat.KEY_ROTATION)) m.setOrientationHint(fmt.getInteger(MediaFormat.KEY_ROTATION))
            val t = m.addTrack(fmt); m.start()
            val buf = ByteBuffer.allocateDirect(biggest.toInt() + 1024)
            val info = MediaCodec.BufferInfo()
            for (i in pts.indices.reversed()) {
                ex.seekTo(pts[i], MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                check(ex.sampleTime == pts[i]) { "frame ${i + 1} can't be found again" }
                buf.clear(); val n = ex.readSampleData(buf, 0)
                info.set(0, n, pts.last() - pts[i], MediaCodec.BUFFER_FLAG_KEY_FRAME)
                m.writeSampleData(t, buf, info)
                if (i % 16 == 0) onProgress((pts.size - i) * 100 / pts.size)
            }
            m.stop(); m.release(); mux = null
            check(tmp.renameTo(out)) { "the file couldn't be saved" }
        } finally { ex.release(); runCatching { mux?.release() }; tmp.delete() }
    }

    /** Deletes renders that no project uses any more (older than a day, so undo keeps working). */
    fun sweep(ctx: Context) = runCatching {
        val old = dir(ctx).listFiles { f -> System.currentTimeMillis() - f.lastModified() > 86_400_000L } ?: return@runCatching
        if (old.isEmpty()) return@runCatching
        val used = File(ctx.filesDir, "projects").listFiles { f -> f.name.endsWith(".json") }?.joinToString("\n") { it.readText() } ?: return@runCatching
        old.forEach { if (!used.contains(it.name)) { CrashLog.log("bake", "removed ${it.name}"); it.delete() } }
    }

    /**
     * Big files no film and no own template uses any more: smooth-playback copies, converted ProRes, AI fills and upscales,
     * recordings, freeze frames. Before, they stayed on the phone for ever, also after the film was deleted.
     */
    fun sweepFiles(ctx: Context, films: List<com.cineforge.app.model.Project>) = runCatching {
        val dayAgo = System.currentTimeMillis() - 86_400_000L; var n = 0; var bytes = 0L
        fun old(dir: String, starts: List<String> = emptyList()) = File(ctx.filesDir, dir).listFiles { f -> f.isFile && f.lastModified() < dayAgo && (starts.isEmpty() || starts.any { f.name.startsWith(it) }) }.orEmpty().toList()
        fun go(f: File) { val b = f.length(); if (f.delete()) { n++; bytes += b } }
        val jsons = File(ctx.filesDir, "projects").listFiles { f -> f.name.endsWith(".json") } ?: return@runCatching
        if (jsons.size > films.size) return@runCatching   // one of them can't be read: better keep everything
        val rest = old("imports") + old("voice") + old("freezes") + old("ai", listOf("fill_", "up_"))
        val restored = File(ctx.filesDir, "restored").listFiles { f -> f.isDirectory && f.lastModified() < dayAgo }.orEmpty()   // the originals of a restored backup
        if (rest.isNotEmpty() || restored.isNotEmpty()) {
            val text = (jsons.toList() + File(ctx.filesDir, "mytemplates").walk().filter { it.name == "template.json" }).joinToString("\n") { it.readText() }
            rest.forEach { if (!text.contains(it.name)) go(it) }
            restored.forEach { d -> if (!text.contains("restored/${d.name}/")) { d.walk().filter { it.isFile }.toList().forEach { go(it) }; d.deleteRecursively() } }
        }
        val copies = old("proxies")
        if (copies.isNotEmpty()) {
            val used = films.flatMap { p -> (listOf(p) + p.nested).flatMap { q -> q.clips.map { it.uri } + q.overlays.map { it.clip.uri } + q.multicam.map { it.uri } } }.map { Proxies.fileFor(ctx, it).name }.toSet()
            copies.forEach { if (it.name !in used) go(it) }
        }
        val shots = old("memories")
        if (shots.isNotEmpty()) {
            val mem = films.flatMap { p -> (listOf(p) + p.nested).flatMap { it.clips } }.filter { it.memories != null }
            val keep = mem.flatMap { c -> c.memories!!.items.map { MemoriesStore.itemFile(ctx, it).name } + listOfNotNull(MemoriesStore.matteFor(ctx, c)?.name) }.toSet()
            val eyes = mem.filter { it.memories?.look == MemoryStyle.EYE }.map { it.uri }.distinct().flatMap { EyeStore.names(it) }
            shots.forEach { f -> if (f.name !in keep && eyes.none { f.name.startsWith(it) }) go(f) }
        }
        if (n > 0) CrashLog.log("files", "removed $n unused files, ${bytes / 1_000_000} MB")
    }

    /** Exact pictures for the trim view, newest request first. One reader per file, a few kept open. */
    class FrameReader(private val ctx: Context) {
        private val open = object : LinkedHashMap<String, SafeRetriever>(4, 0.75f, true) {
            override fun removeEldestEntry(e: MutableMap.MutableEntry<String, SafeRetriever>): Boolean = (size > 3).also { if (it) runCatching { e.value.release() } }
        }

        @Synchronized fun at(uri: String, isImage: Boolean, ms: Long, size: Int): android.graphics.Bitmap? = runCatching {
            if (isImage) return com.cineforge.app.model.MediaProbe.frames(ctx, Uri.parse(uri), true, 0L, 1, size).firstOrNull()
            val r = open.getOrPut(uri) { SafeRetriever().also { it.setDataSource(ctx, Uri.parse(uri)) } }
            r.getScaledFrameAtTime(ms * 1000L, android.media.MediaMetadataRetriever.OPTION_CLOSEST, size, size)
        }.getOrNull()

        @Synchronized fun close() { open.values.forEach { runCatching { it.release() } }; open.clear() }
    }
}
