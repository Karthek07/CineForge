package com.cineforge.app.engine

import android.media.MediaExtractor
import java.nio.ByteBuffer

/**
 * Reads samples into memory of the app's own and copies them into a decoder's buffer in one quick go.
 *
 * `MediaExtractor.readSampleData(codec.getInputBuffer(i))` writes straight into the decoder's memory while it waits for
 * the file. When the decoder fails or is taken away meanwhile, that memory is gone and the whole app dies (SIGSEGV in
 * NuMediaExtractor::readSampleData). Never hand a decoder's buffer to an extractor.
 */
class SampleReader {
    private var data: ByteBuffer = ByteBuffer.allocateDirect(1 shl 18)
    private var n = -1

    /** Size of the sample the extractor is at, or -1 at the end. */
    fun read(ex: MediaExtractor): Int {
        val need = ex.sampleSize
        if (need > data.capacity()) data = ByteBuffer.allocateDirect((need + need / 4).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        data.clear()
        n = ex.readSampleData(data, 0)
        return n
    }

    /** Puts the sample that was read into [to]. */
    fun put(to: ByteBuffer) { data.position(0); data.limit(n.coerceAtLeast(0)); to.clear(); to.put(data) }
}
