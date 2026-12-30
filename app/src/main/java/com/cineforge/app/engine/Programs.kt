package com.cineforge.app.engine

import androidx.media3.common.util.GlProgram

/**
 * Compiled effects are kept for as long as the preview (or export) runs. Every clip has its own effects, and each
 * compiled all of its programs again at every cut: on the phone 100 to 300 ms, a visible stop.
 * Only on Media3's drawing thread, which lives and dies with its GL context; elsewhere everything is as before.
 */
internal object Programs {
    /** Tests compare with false. */
    @Volatile var keep = true
    private val mine = ThreadLocal<HashMap<String, GlProgram>>()

    private fun shared() = keep && Thread.currentThread().name.contains("VideoFrameProcessor")

    /** [who]: programs are only shared between effects of the same kind, which set the same values. */
    fun get(who: String, vertex: String, fragment: String): GlProgram {
        if (!shared()) return GlProgram(vertex, fragment)
        val map = mine.get() ?: HashMap<String, GlProgram>().also { mine.set(it) }
        return map.getOrPut(who + "\u0000" + vertex + "\u0000" + fragment) { GlProgram(vertex, fragment) }
    }

    fun drop(p: GlProgram) {
        if (mine.get()?.values?.any { it === p } == true) return
        p.delete()
    }
}

/** Frames per second the preview manages, and how it helps itself when that is not enough. */
internal object PlayQuality {
    /** Picture size while playing, per step (1 = as many pixels as the screen shows). */
    val SCALE = floatArrayOf(1f, 0.8f, 0.62f, 0.5f)
    val LAST = SCALE.lastIndex
}
