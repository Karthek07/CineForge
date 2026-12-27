package com.cineforge.app.engine

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.cineforge.app.CrashLog
import com.cineforge.app.model.VideoClip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import java.io.File
import kotlin.coroutines.resume

/**
 * Editing proxies: light 1080p, ≤60 fps, constant-frame-rate HEVC copies (AAC sound) of heavy or
 * unusual clips — high frame rate action footage (DJI), 8K, variable frame rate or PCM audio from
 * other camera apps (Blackmagic). The live preview plays the proxy; export always reads the original.
 * Proxies keep the clip's timebase, so trims, keyframes and tracking stay exact.
 */
object Proxies {

    private fun dir(ctx: Context) = File(ctx.filesDir, "proxies").apply { mkdirs() }

    fun fileFor(ctx: Context, uri: String): File =
        File(dir(ctx), "q_${Integer.toHexString(uri.hashCode())}_${uri.length}.mp4")

    /** The ready proxy of this clip, or null. */
    fun ready(ctx: Context, c: VideoClip): File? =
        if (c.isImage) null else fileFor(ctx, c.uri).takeIf { it.exists() && it.length() > 1024 }

    /** Clips the phone struggles to play live with effects. */
    fun recommended(c: VideoClip): Boolean =
        !c.isImage && (c.fps > 62f || c.width.toLong() * c.height > 9_000_000L)

    /** Track formats, for diagnostics (goes into the shareable report). */
    fun describe(ctx: Context, uri: Uri): String = runCatching {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            (0 until ex.trackCount).joinToString(" | ") { i ->
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: "?"
                buildString {
                    append(mime)
                    if (f.containsKey(MediaFormat.KEY_WIDTH)) append(" ${f.getInteger(MediaFormat.KEY_WIDTH)}x${f.getInteger(MediaFormat.KEY_HEIGHT)}")
                    if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) append(" ${runCatching { f.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrElse { f.getFloat(MediaFormat.KEY_FRAME_RATE).toInt() }}fps")
                    if (f.containsKey(MediaFormat.KEY_PROFILE)) append(" prof=${f.getInteger(MediaFormat.KEY_PROFILE)}")
                    if (f.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) append(" tr=${f.getInteger(MediaFormat.KEY_COLOR_TRANSFER)}")
                    if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) append(" ${f.getInteger(MediaFormat.KEY_SAMPLE_RATE)}Hz")
                    if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) append(" pcm=${f.getInteger(MediaFormat.KEY_PCM_ENCODING)}")
                    if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) append(" ch=${f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)}")
                }
            }
        } finally {
            ex.release()
        }
    }.getOrElse { "unreadable: ${it.message}" }

    /**
     * Makes the proxy (main thread: Transformer needs a looper). [onProgress] gets 0..100.
     * Returns true when the proxy file is ready.
     */
    suspend fun make(ctx: Context, c: VideoClip, onProgress: (Int) -> Unit): Boolean = coroutineScope {
        val out = fileFor(ctx, c.uri)
        if (out.exists() && out.length() > 1024) return@coroutineScope true
        // Preview copies from before v9.2 were made at less than half the bitrate.
        out.parentFile?.listFiles { f -> f.name.startsWith("p_") }?.forEach { it.delete() }
        val tmp = File(out.parentFile, out.name + ".part")
        tmp.delete()
        CrashLog.log("proxy", "start ${c.name}: ${withContext(Dispatchers.IO) { describe(ctx, Uri.parse(c.uri)) }}")
        val video = buildList<androidx.media3.common.Effect> {
            if (c.fps > 62f) add(FrameDropEffect.createDefaultFrameDropEffect(60f))
            if (minOf(c.width, c.height) > 1080) add(Presentation.createForShortSide(1080))
        }
        val item = EditedMediaItem.Builder(MediaItem.fromUri(c.uri)).setEffects(Effects(emptyList(), video)).build()
        val comp = Composition.Builder(EditedMediaItemSequence.withAudioAndVideoFrom(listOf(item)))
            .setHdrMode(if (c.isHdr) Composition.HDR_MODE_KEEP_HDR else Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()
        val ok = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val enc = DefaultEncoderFactory.Builder(ctx)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(32_000_000).build())
                    .setEnableFallback(true)
                    .build()
                val t = Transformer.Builder(ctx)
                    .setVideoMimeType(MimeTypes.VIDEO_H265)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setAudioMixerFactory(SafeAudioMixer.Factory())
                    .setEncoderFactory(enc)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            CrashLog.error("proxy", exportException)
                            if (cont.isActive) cont.resume(false)
                        }
                    })
                    .build()
                t.start(comp, tmp.path)
                // Progress poller; ends by itself once the export finishes (withContext waits for it).
                launch {
                    val ph = ProgressHolder()
                    while (cont.isActive) {
                        delay(400)
                        if (cont.isActive && t.getProgress(ph) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(ph.progress)
                    }
                }
                cont.invokeOnCancellation { runCatching { t.cancel() } }
            }
        }
        if (ok) tmp.renameTo(out) else tmp.delete()
        CrashLog.log("proxy", "${c.name}: ${if (ok) "ready" else "failed"}")
        ok
    }
}
