package com.cineforge.app.audio

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

/** Records voice-over as 48 kHz AAC (high quality) into the app's storage. */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    var file: File? = null
        private set

    fun start(): File {
        val dir = File(context.filesDir, "voice").apply { mkdirs() }
        val f = File(dir, "voice_${System.currentTimeMillis()}.m4a")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setAudioSamplingRate(48_000)
        r.setAudioEncodingBitRate(192_000)
        r.setAudioChannels(1)
        r.setOutputFile(f.absolutePath)
        try { r.prepare(); r.start() } catch (e: Exception) { runCatching { r.release() }; f.delete(); throw e }   // (else the microphone stays taken)
        recorder = r
        file = f
        return f
    }

    /** Returns the finished file, or null if nothing usable was recorded. */
    fun stop(): File? {
        val r = recorder ?: return null
        recorder = null
        val ok = runCatching { r.stop() }.isSuccess
        runCatching { r.release() }
        if (!ok) file?.delete()
        return if (ok) file else null
    }

    val isRecording: Boolean get() = recorder != null
}
