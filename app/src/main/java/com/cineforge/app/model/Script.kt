package com.cineforge.app.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One spoken word at its place in the source file (ms). */
@Serializable
data class Word(val a: Long, val b: Long, val t: String)

/** What was said, word by word: timing, captions and cutting the film by its text. Pure functions. */
object Script {
    /** Loudness steps of [STEP] ms. */
    const val STEP = 10L

    private fun weight(w: String): Float {
        // Syllables for words written in letters with vowels, characters otherwise (Tamil, Hindi, …).
        var n = 0; var was = false
        for (c in w.lowercase()) { val v = c in "aeiouyàâäáãåæèéêëìíîïòóôöõøùúûüœ"; if (v && !was) n++; was = v }
        val letters = w.count { it.isLetterOrDigit() }
        return 0.6f + (if (n > 0) n.toFloat() else letters / 2.2f) + letters * 0.08f + if (w.any { it.isDigit() }) letters * 0.8f else 0f
    }

    /**
     * Places the words of a sentence heard between [from] and [to]: time is given only where there is voice in
     * [env] (loudness per [STEP] ms from 0), by the length of the words, and the borders look for pauses and quiet spots.
     */
    fun place(text: String, from: Long, to: Long, env: FloatArray, floor: Float): List<Word> {
        val ws = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (ws.isEmpty() || to <= from) return emptyList()
        fun lv(i: Int) = env.getOrElse(i) { 0f }
        val i0 = (from / STEP).toInt(); val i1 = max(i0 + 1, (to / STEP).toInt())
        // Voice, with short gaps inside words filled.
        val on = BooleanArray(i1 - i0) { lv(i0 + it) > floor }
        var last = -100; for (i in on.indices) if (on[i]) { if (i - last in 2..9) for (k in last + 1 until i) on[k] = true; last = i }
        val voiced = on.count { it }
        if (voiced < ws.size * 4) java.util.Arrays.fill(on, true)
        val n = on.size
        val seen = IntArray(n + 1); for (i in 0 until n) seen[i + 1] = seen[i] + if (on[i]) 1 else 0
        val sum = ws.sumOf { weight(it).toDouble() }; val want = DoubleArray(ws.size) { (weight(ws[it]) / sum * seen[n]).coerceAtLeast(2.0) }
        var top = 1e-6f; for (i in 0 until n) top = max(top, lv(i0 + i))
        // Best borders over the whole sentence: every word close to its expected length, borders in pauses or at quiet spots.
        fun border(j: Int) = if (!on[j]) 0.0 else 0.4 + 0.9 * (lv(i0 + j) / top)
        val cost = Array(ws.size) { DoubleArray(n + 1) { Double.MAX_VALUE } }; val from1 = Array(ws.size) { IntArray(n + 1) }
        for (w in ws.indices) {
            val lastWord = w == ws.lastIndex
            for (j in (if (lastWord) n..n else (w + 1) * 2 until n)) {
                val e = if (lastWord) 0.0 else border(j)
                var i = if (w == 0) 0 else j - 2
                while (i >= 0) {
                    val base = if (w == 0) 0.0 else cost[w - 1][i]
                    val d = (seen[j] - seen[i]).toDouble()
                    if (base < Double.MAX_VALUE) { val x = (d - want[w]) / (want[w] + 6.0); val t = base + e + x * x * 1.4; if (t < cost[w][j]) { cost[w][j] = t; from1[w][j] = i } }
                    if (w == 0 || (d > want[w] * 3.5 + 12 && cost[w][j] < Double.MAX_VALUE)) break
                    i--
                }
            }
        }
        val cuts = ArrayList<Int>(); var at = n
        for (w in ws.lastIndex downTo 1) { at = from1[w][at]; cuts.add(0, at) }
        cuts += on.size
        var s = 0
        return ws.mapIndexed { i, w ->
            var a = s; var b = min(cuts[i], on.size).coerceAtLeast(a + 1); s = b
            // A word starts with its sound and ends with it; pauses belong to nobody.
            while (a < b - 6 && !on.getOrElse(a) { true }) a++
            while (b > a + 6 && !on.getOrElse(b - 1) { true }) b--
            Word(from + a * STEP, min(to, from + b * STEP), w)
        }
    }

    /** Loudness above which something is being said: between the quiet and the loud parts. */
    fun floorOf(env: FloatArray): Float {
        if (env.isEmpty()) return 0f
        val s = env.sortedArray(); val lo = s[(s.size * 0.15f).toInt()]; val hi = s[(s.size * 0.92f).toInt().coerceAtMost(s.size - 1)]
        return lo + (hi - lo) * 0.14f + 1e-4f
    }

    private val FILLERS = setOf("um", "uh", "uhm", "umm", "erm", "er", "ah", "eh", "hmm", "mm", "mhm", "euh", "äh", "ähm", "hm")
    fun isFiller(w: Word) = w.t.lowercase().trim { !it.isLetter() } in FILLERS

    /** Pauses longer than [min] ms between words in [from]..[to], with [keep] ms left on both sides so speech can breathe. */
    fun pauses(words: List<Word>, from: Long, to: Long, min: Long = 600L, keep: Long = 140L): List<LongRange> {
        val w = words.filter { it.b > from && it.a < to }.sortedBy { it.a }
        if (w.isEmpty()) return emptyList()
        val out = ArrayList<LongRange>(); var at = from
        for (x in w) { val a = if (at == from) at else at + keep; val b = x.a - keep; if (x.a - at > min && b - a > 150) out += a..b; at = max(at, x.b) }
        if (to - at > min && to - at - keep > 150) out += (at + keep)..to
        return out
    }

    /** What to cut for the words [del] (indices into the sorted [words]): from the pause before to the pause after them. */
    fun rangesOf(words: List<Word>, del: Set<Int>): List<LongRange> {
        val out = ArrayList<LongRange>()
        var i = 0
        while (i < words.size) {
            if (i !in del) { i++; continue }
            var j = i; while (j + 1 < words.size && j + 1 in del) j++
            val a = words.getOrNull(i - 1)?.let { p -> max(p.b, words[i].a - 60) } ?: (words[i].a - 60)
            val b = words.getOrNull(j + 1)?.let { n -> max(words[j].b, n.a - 60) } ?: (words[j].b + 60)
            out += max(0L, a)..b
            i = j + 1
        }
        return out
    }

    /** Caption lines: at most [chars] letters or [count] words, broken at pauses and sentence ends. */
    fun lines(words: List<Word>, chars: Int, count: Int): List<List<Word>> {
        val out = ArrayList<ArrayList<Word>>(); var cur = ArrayList<Word>()
        for (w in words) {
            val p = cur.lastOrNull()
            if (p != null && (w.a - p.b > 700 || cur.size >= count || cur.sumOf { it.t.length + 1 } + w.t.length > chars || p.t.last() in ".?!…")) { out += cur; cur = ArrayList() }
            cur += w
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }
}
