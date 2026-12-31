package com.cineforge.app.engine

import com.cineforge.app.safeIn
import android.content.Context
import com.cineforge.app.model.Script
import com.cineforge.app.model.Word
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What is said in a file, word by word (Whisper + loudness), kept on disk so every file is listened to only once. */
object Speech {
    private val json = Json { ignoreUnknownKeys = true }
    private fun file(ctx: Context, uri: String, lang: String?) = File(File(ctx.filesDir, "transcripts").apply { mkdirs() }, "${(uri + "|" + (lang ?: "")).hashCode().toUInt().toString(16)}.json")

    @kotlinx.serialization.Serializable
    private class Saved(val from: Long, val to: Long, val words: List<Word>)

    fun cached(ctx: Context, uri: String, from: Long, to: Long, lang: String?): List<Word>? = runCatching {
        json.decodeFromString(ListSerializer(Saved.serializer()), file(ctx, uri, lang).readText()).firstOrNull { it.from <= from + 60 && it.to >= to - 60 }?.words
    }.getOrNull()

    /** Words of [uri] between [from] and [to] (source ms). */
    fun words(ctx: Context, uri: String, from: Long, to: Long, lang: String?, progress: (Float) -> Unit): List<Word> {
        cached(ctx, uri, from, to, lang)?.let { w -> return w.filter { it.b > from && it.a < to } }
        val segs = Captions.transcribe(ctx, uri, from, to, lang, progress)
        val env = loudness(ctx, uri)
        val i0 = (from / Script.STEP).toInt().safeIn(0, env.size); val i1 = (to / Script.STEP).toInt().safeIn(i0, env.size)
        val floor = Script.floorOf(env.copyOfRange(i0, i1))
        val out = segs.sortedBy { it.startMs }.flatMap { Script.place(it.text, it.startMs, min(it.endMs, to), env, floor) }
        val f = file(ctx, uri, lang)
        val old = runCatching { json.decodeFromString(ListSerializer(Saved.serializer()), f.readText()) }.getOrDefault(emptyList())
        runCatching { f.writeText(json.encodeToString(ListSerializer(Saved.serializer()), old.takeLast(6) + Saved(from, to, out))) }
        return out
    }

    /** Loudness of the whole file, one value per [Script.STEP] ms. */
    private fun loudness(ctx: Context, uri: String): FloatArray {
        val (x, rate) = SoundDesign.decodeMono(ctx, uri, 3600) ?: return FloatArray(0)
        val n = (x.size.toLong() * 1000 / rate / Script.STEP).toInt()
        val out = FloatArray(n)
        for (i in 0 until n) {
            val a = (i * Script.STEP * rate / 1000).toInt(); val b = min(x.size, ((i + 1) * Script.STEP * rate / 1000).toInt())
            var s = 0f; for (k in a until b) s += x[k] * x[k]
            out[i] = sqrt(s / max(1, b - a))
        }
        return out
    }
}
