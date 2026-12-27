package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlin.math.max

/**
 * Android's frame reader with a safety net. On some phones / Android versions it returns nothing (or crashes)
 * for 4K HDR high-frame-rate clips; then frames come from the app's own MediaCodec decoder instead.
 * Drop-in replacement for MediaMetadataRetriever.
 */
class SafeRetriever : MediaMetadataRetriever() {
    private var ctx: Context? = null
    private var uri: Uri? = null

    override fun setDataSource(context: Context, uri: Uri) {
        ctx = context.applicationContext; this.uri = uri
        super.setDataSource(context, uri)
    }

    override fun getScaledFrameAtTime(timeUs: Long, option: Int, dstWidth: Int, dstHeight: Int): Bitmap? {
        if (!com.cineforge.app.NativeGuard.disabled("thumbs")) {
            val b = com.cineforge.app.NativeGuard.run("thumbs") { runCatching { super.getScaledFrameAtTime(timeUs, option, dstWidth, dstHeight) }.getOrNull() }
            if (b != null) return b
        }
        return own(timeUs, max(dstWidth, dstHeight))
    }

    override fun getFrameAtTime(timeUs: Long, option: Int): Bitmap? {
        if (!com.cineforge.app.NativeGuard.disabled("thumbs")) {
            val b = com.cineforge.app.NativeGuard.run("thumbs") { runCatching { super.getFrameAtTime(timeUs, option) }.getOrNull() }
            if (b != null) return b
        }
        return own(timeUs, 1920)
    }

    private fun own(timeUs: Long, longSide: Int): Bitmap? {
        val c = ctx ?: return null; val u = uri ?: return null
        return VideoFrames.frameAt(c, u, timeUs, longSide)
    }
}
