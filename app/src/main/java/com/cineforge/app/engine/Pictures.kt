package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.cineforge.app.CrashLog
import java.nio.ByteBuffer

/**
 * Every photo the app opens goes through here. Android's own decoder refuses a photo whose file stops
 * early (a download or a copy that didn't finish), although galleries show it. Here the file is read
 * again as a whole, in case it was only read badly; if data is really missing, what is there is shown.
 */
object Pictures {
    /** Told once per file, with a sentence for the user. */
    @Volatile var onDamaged: ((String) -> Unit)? = null
    private val told = HashSet<String>()

    fun decode(ctx: Context, uri: Uri, set: (ImageDecoder, ImageDecoder.ImageInfo) -> Unit): Bitmap {
        var why = ""
        fun go(src: ImageDecoder.Source): Pair<Bitmap, Boolean> {
            var partial = false
            val b = ImageDecoder.decodeBitmap(src) { dec, info, _ -> set(dec, info); dec.setOnPartialImageListener { e -> partial = true; why = e.message ?: "incomplete"; true } }
            return b to partial
        }
        val first = runCatching { go(ImageDecoder.createSource(ctx.contentResolver, uri)) }
        first.getOrNull()?.let { if (!it.second) return it.first }
        first.exceptionOrNull()?.let { if (it is OutOfMemoryError) throw it; why = it.message ?: it.javaClass.simpleName }
        val bytes = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        val second = bytes?.let { runCatching { go(ImageDecoder.createSource(ByteBuffer.wrap(it))) }.getOrNull() }
        if (second != null && !second.second) { first.getOrNull()?.first?.recycle(); note(uri, "$why; fine when read as a whole", bytes, null); return second.first }
        second?.first?.recycle()
        val b = first.getOrNull()?.first ?: throw first.exceptionOrNull()!!
        note(uri, why, bytes, "This photo's file is incomplete (the download or copy didn't finish). The missing part stays black; add the photo again from the original.")
        return b
    }

    private fun note(uri: Uri, why: String, bytes: ByteArray?, say: String?) {
        synchronized(told) { if (!told.add(uri.toString())) return }
        fun hex(a: List<Byte>) = a.joinToString("") { "%02x".format(it) }
        CrashLog.log("photo", "$why | ${uri.scheme}://${uri.authority}/…${uri.lastPathSegment?.takeLast(24)} | ${bytes?.size ?: -1} bytes, starts ${hex(bytes?.take(12).orEmpty())}, ends ${hex(bytes?.takeLast(8).orEmpty())}")
        if (say != null) onDamaged?.invoke(say)
    }
}
