package com.cineforge.app.engine

import ai.onnxruntime.OnnxTensor
import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.LongBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Auto captions on the phone: OpenAI Whisper (base, int8), run with ONNX Runtime. Audio → 30 s windows →
 * log-mel → encoder → greedy decoding with timestamp tokens → timed sentences. Downloaded once (~80 MB).
 */
object Captions {
    class Segment(val startMs: Long, val endMs: Long, val text: String)

    private const val BASE = "https://huggingface.co/onnx-community/whisper-base/resolve/main/"
    private val FILES = listOf("onnx/encoder_model_quantized.onnx" to "whisper_enc.onnx", "onnx/decoder_model_quantized.onnx" to "whisper_dec.onnx", "tokenizer.json" to "whisper_tok.json")
    private fun dir(ctx: Context) = File(ctx.filesDir, "models")
    fun ready(ctx: Context) = FILES.all { File(dir(ctx), it.second).let { f -> f.exists() && f.length() > 1000 } }

    fun download(ctx: Context, progress: (Float) -> Unit) {
        dir(ctx).mkdirs()
        FILES.forEachIndexed { i, (remote, local) ->
            val f = File(dir(ctx), local)
            if (f.exists() && f.length() > 1000) return@forEachIndexed
            val tmp = File(f.path + ".part")
            var url = URL(BASE + remote); var hops = 0
            var c: HttpURLConnection
            while (true) {
                c = url.openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false; c.connectTimeout = 20_000; c.readTimeout = 60_000
                val code = c.responseCode
                if (code in 300..399 && hops < 6) { url = URL(url, c.getHeaderField("Location")); c.disconnect(); hops++; continue }
                if (code != 200) error("download failed (HTTP $code)")
                break
            }
            val total = c.contentLengthLong.takeIf { it > 0 } ?: -1L
            c.inputStream.use { inp -> tmp.outputStream().use { o ->
                val buf = ByteArray(1 shl 16); var got = 0L
                while (true) { val r = inp.read(buf); if (r < 0) break; o.write(buf, 0, r); got += r
                    if (total > 0) progress((i + got.toFloat() / total) / FILES.size) }
            } }
            if (total > 0 && tmp.length() != total) { tmp.delete(); error("download incomplete") }
            tmp.renameTo(f)
        }
        progress(1f)
    }

    // ------------------------------------------------------------------ tokenizer
    private class Tok(val text: Map<Int, String>, val special: Map<String, Int>, val langs: Map<Int, String>)
    private var tok: Tok? = null

    private fun tokenizer(ctx: Context): Tok = tok ?: run {
        val root = Json.parseToJsonElement(File(dir(ctx), "whisper_tok.json").readText()).jsonObject
        val vocab = root["model"]!!.jsonObject["vocab"]!!.jsonObject
        val text = HashMap<Int, String>(vocab.size * 2)
        for ((k, v) in vocab) text[v.jsonPrimitive.int] = k
        val special = HashMap<String, Int>(); val langs = HashMap<Int, String>()
        val langRe = Regex("^<\\|([a-z]{2,3}|haw|yue)\\|>$")
        root["added_tokens"]?.jsonArray?.forEach { t ->
            val o = t.jsonObject; val id = o["id"]!!.jsonPrimitive.int; val c = o["content"]!!.jsonPrimitive.content
            special[c] = id
            langRe.find(c)?.let { langs[id] = it.groupValues[1] }
        }
        langs.keys.removeAll { it <= (special["<|startoftranscript|>"] ?: 0) || it >= (special["<|translate|>"] ?: Int.MAX_VALUE) }
        Tok(text, special, langs).also { tok = it }
    }

    /** GPT-2 byte-level BPE: the printable characters that stand for bytes. */
    private val byteOf: Map<Char, Int> by lazy {
        val bs = ArrayList<Int>(); bs += ('!'.code..'~'.code); bs += ('¡'.code..'¬'.code); bs += ('®'.code..'ÿ'.code)
        val cs = ArrayList(bs); var n = 0
        for (b in 0..255) if (b !in bs) { bs += b; cs += 256 + n; n++ }
        bs.indices.associate { cs[it].toChar() to bs[it] }
    }

    private fun decodeText(t: Tok, ids: List<Int>): String {
        val bytes = ArrayList<Byte>()
        for (id in ids) t.text[id]?.forEach { ch -> byteOf[ch]?.let { bytes += it.toByte() } }
        return String(bytes.toByteArray(), Charsets.UTF_8).trim()
    }

    // ------------------------------------------------------------------ audio → log-mel
    private const val SR = 16000; private const val NFFT = 400; private const val HOP = 160; private const val NMEL = 80; private const val FRAMES = 3000
    private val melBank: Array<FloatArray> by lazy {
        val fSp = 200.0 / 3; val minLogHz = 1000.0; val minLogMel = minLogHz / fSp; val logStep = ln(6.4) / 27.0
        fun mel(f: Double) = if (f < minLogHz) f / fSp else minLogMel + ln(f / minLogHz) / logStep
        fun hz(m: Double) = if (m < minLogMel) m * fSp else minLogHz * exp(logStep * (m - minLogMel))
        val mMax = mel(8000.0)
        val pts = DoubleArray(NMEL + 2) { hz(mMax * it / (NMEL + 1)) }
        Array(NMEL) { i ->
            val enorm = 2.0 / (pts[i + 2] - pts[i])
            FloatArray(NFFT / 2 + 1) { k ->
                val f = k * SR.toDouble() / NFFT
                val lower = (f - pts[i]) / (pts[i + 1] - pts[i]); val upper = (pts[i + 2] - f) / (pts[i + 2] - pts[i + 1])
                (max(0.0, min(lower, upper)) * enorm).toFloat()
            }
        }
    }
    private val cosT by lazy { Array(NFFT / 2 + 1) { k -> FloatArray(NFFT) { n -> cos(2 * PI * k * n / NFFT).toFloat() } } }
    private val sinT by lazy { Array(NFFT / 2 + 1) { k -> FloatArray(NFFT) { n -> sin(2 * PI * k * n / NFFT).toFloat() } } }
    private val hann by lazy { FloatArray(NFFT) { (0.5 - 0.5 * cos(2 * PI * it / NFFT)).toFloat() } }

    /** 30 s of 16 kHz audio (zero-padded) → 80 × 3000 log-mel, Whisper's normalisation. */
    private fun logMel(a: FloatArray): FloatArray {
        val n = SR * 30
        val x = FloatArray(n + NFFT)
        for (i in 0 until n + NFFT) {
            // reflect padding of NFFT / 2 at both ends (centre = true)
            var j = i - NFFT / 2
            if (j < 0) j = -j; if (j >= n) j = 2 * n - 2 - j
            x[i] = if (j in a.indices) a[j] else 0f
        }
        val out = FloatArray(NMEL * FRAMES)
        val fr = FloatArray(NFFT); val pw = FloatArray(NFFT / 2 + 1)
        var mx = -1e9f
        for (t in 0 until FRAMES) {
            val o = t * HOP
            for (i in 0 until NFFT) fr[i] = x[o + i] * hann[i]
            for (k in 0..NFFT / 2) {
                var re = 0f; var im = 0f; val c = cosT[k]; val s = sinT[k]
                for (i in 0 until NFFT) { re += fr[i] * c[i]; im -= fr[i] * s[i] }
                pw[k] = re * re + im * im
            }
            for (m in 0 until NMEL) {
                val w = melBank[m]; var acc = 0f
                for (k in 0..NFFT / 2) acc += w[k] * pw[k]
                val v = log10(max(acc, 1e-10f))
                out[m * FRAMES + t] = v; if (v > mx) mx = v
            }
        }
        for (i in out.indices) out[i] = (max(out[i], mx - 8f) + 4f) / 4f
        return out
    }

    /** Mono 48 kHz → 16 kHz (low-pass, then every third sample). */
    private fun to16k(x: FloatArray): FloatArray {
        val taps = 31; val fc = 7200.0 / 48000.0
        val h = FloatArray(taps) { i -> val m = i - taps / 2
            val sinc = if (m == 0) 2 * fc else sin(2 * PI * fc * m) / (PI * m)
            (sinc * (0.54 - 0.46 * cos(2 * PI * i / (taps - 1)))).toFloat() }
        val out = FloatArray(x.size / 3)
        for (o in out.indices) {
            val c = o * 3; var acc = 0f
            for (i in 0 until taps) { val j = c + i - taps / 2; if (j in x.indices) acc += x[j] * h[i] }
            out[o] = acc
        }
        return out
    }

    // ------------------------------------------------------------------ transcription
    /**
     * Timed sentences of [uri] between [fromMs] and [toMs] (source time). [language] null = detect.
     */
    fun transcribe(ctx: Context, uri: String, fromMs: Long, toMs: Long, language: String?, progress: (Float) -> Unit, cancelled: () -> Boolean = { false }): List<Segment> { return Ort.busy {
        val st = AudioLab.decode(ctx, uri, fromMs * 1000L, toMs * 1000L) ?: return emptyList()
        val mono = FloatArray(st.size) { (st.l[it] + st.r[it]) * 0.5f }
        val a = to16k(mono)
        val t = tokenizer(ctx)
        val enc = Ort.file(File(dir(ctx), "whisper_enc.onnx")); val dec = Ort.file(File(dir(ctx), "whisper_dec.onnx"))
        val eot = t.special["<|endoftext|>"] ?: 50257; val sot = t.special["<|startoftranscript|>"] ?: 50258
        val transcribe = t.special["<|transcribe|>"] ?: 50359; val translate = t.special["<|translate|>"] ?: 50358
        val noTs = t.special["<|notimestamps|>"] ?: 50363; val tsBegin = t.special["<|0.00|>"] ?: (noTs + 1)
        val segs = ArrayList<Segment>()
        var seek = 0
        var lang: Int? = language?.let { l -> t.special["<|$l|>"] }
        while (seek < a.size - SR / 2) {
            if (cancelled()) break
            progress(seek.toFloat() / a.size)
            val chunk = a.copyOfRange(seek, min(a.size, seek + SR * 30))
            val mel = logMel(chunk)
            val hidden = Ort.tensor(mel, 1, NMEL.toLong(), FRAMES.toLong()).use { mt ->
                enc.run(mapOf(enc.inputNames.first() to mt)).use { r ->
                    val o = r.get(0) as OnnxTensor; val fb = o.floatBuffer; val d = FloatArray(fb.remaining()); fb.get(d); d to o.info.shape
                }
            }
            val hT = OnnxTensor.createTensor(Ort.env, java.nio.FloatBuffer.wrap(hidden.first), hidden.second)
            try {
                fun logits(ids: List<Int>): FloatArray {
                    val it0 = OnnxTensor.createTensor(Ort.env, LongBuffer.wrap(ids.map { it.toLong() }.toLongArray()), longArrayOf(1, ids.size.toLong()))
                    it0.use {
                        val names = dec.inputNames.toList()
                        val inp = mapOf(names.first { n -> n.contains("input_ids") } to it0, names.first { n -> n.contains("encoder") } to hT)
                        dec.run(inp).use { r ->
                            val o = r.get(0) as OnnxTensor; val v = o.info.shape.last().toInt()
                            val fb = o.floatBuffer; val all = FloatArray(fb.remaining()); fb.get(all)
                            return all.copyOfRange(all.size - v, all.size)
                        }
                    }
                }
                if (lang == null) {
                    val lg = logits(listOf(sot))
                    lang = t.langs.keys.maxByOrNull { lg[it] } ?: t.special["<|en|>"]
                }
                val prompt = listOf(sot, lang!!, transcribe)
                val out = ArrayList<Int>()
                var lastTs = tsBegin
                while (out.size < 200) {
                    val lg = logits(prompt + out)
                    val v = lg.size
                    // Suppress the control tokens.
                    for (id in listOf(sot, transcribe, translate, noTs)) if (id < v) lg[id] = Float.NEGATIVE_INFINITY
                    for (id in t.langs.keys) if (id < v) lg[id] = Float.NEGATIVE_INFINITY
                    for (id in eot + 1 until min(tsBegin, v)) lg[id] = Float.NEGATIVE_INFINITY
                    val lastIsTs = out.isNotEmpty() && out.last() >= tsBegin
                    val prevIsTs = out.size < 2 || out[out.size - 2] >= tsBegin
                    if (out.isEmpty()) { for (id in 0 until tsBegin) lg[id] = Float.NEGATIVE_INFINITY; for (id in tsBegin + 51 until v) lg[id] = Float.NEGATIVE_INFINITY }
                    else if (lastIsTs) {
                        if (prevIsTs) for (id in tsBegin until v) lg[id] = Float.NEGATIVE_INFINITY
                        else for (id in 0 until eot) lg[id] = Float.NEGATIVE_INFINITY
                    }
                    for (id in tsBegin until min(lastTs, v)) lg[id] = Float.NEGATIVE_INFINITY
                    // Timestamps win when, together, they're likelier than any single text token.
                    var mxAll = Float.NEGATIVE_INFINITY; for (x in lg) if (x > mxAll) mxAll = x
                    var sum = 0.0; for (id in tsBegin until v) if (lg[id] > Float.NEGATIVE_INFINITY) sum += exp((lg[id] - mxAll).toDouble())
                    var maxText = Float.NEGATIVE_INFINITY; for (id in 0 until tsBegin) if (lg[id] > maxText) maxText = lg[id]
                    val tsLogit = if (sum > 0) (ln(sum) + mxAll).toFloat() else Float.NEGATIVE_INFINITY
                    val next = if (tsLogit > maxText) (tsBegin until v).maxByOrNull { lg[it] }!! else (0 until v).maxByOrNull { lg[it] }!!
                    if (next == eot) break
                    out += next
                    if (next >= tsBegin) lastTs = next
                }
                // Pairs of timestamps around text → segments.
                var segStart = -1; val txt = ArrayList<Int>(); var lastEnd = 0
                for (id in out) {
                    if (id >= tsBegin) {
                        val sec = (id - tsBegin) * 0.02
                        if (segStart < 0) segStart = (sec * 1000).toInt()
                        else {
                            val e = (sec * 1000).toInt()
                            val s0 = decodeText(t, txt)
                            if (s0.isNotBlank()) segs += Segment(fromMs + seek * 1000L / SR + segStart, fromMs + seek * 1000L / SR + e, s0)
                            txt.clear(); segStart = -1; lastEnd = e
                        }
                    } else if (id < eot) txt += id
                }
                if (txt.isNotEmpty() && segStart >= 0) {
                    val s0 = decodeText(t, txt)
                    val endMs = min(30_000, (chunk.size * 1000L / SR).toInt())
                    if (s0.isNotBlank()) segs += Segment(fromMs + seek * 1000L / SR + segStart, fromMs + seek * 1000L / SR + endMs, s0)
                    lastEnd = endMs
                }
                // Continue from the last complete sentence (or the next window).
                seek += if (lastEnd in 1000..28_999 && chunk.size == SR * 30) lastEnd * SR / 1000 else chunk.size
            } finally { hT.close() }
        }
        progress(1f)
        return segs
    } }

    /** Long sentences split into caption-sized pieces (≤ ~42 characters, time shared by length). */
    fun lines(segs: List<Segment>): List<Segment> = segs.flatMap { s ->
        val words = s.text.split(Regex("\\s+")).filter { it.isNotBlank() }
        val parts = ArrayList<String>(); var cur = StringBuilder()
        for (w in words) { if (cur.isNotEmpty() && cur.length + 1 + w.length > 42) { parts += cur.toString(); cur = StringBuilder() }; if (cur.isNotEmpty()) cur.append(' '); cur.append(w) }
        if (cur.isNotEmpty()) parts += cur.toString()
        val total = parts.sumOf { it.length }.coerceAtLeast(1)
        var t0 = s.startMs
        parts.map { pt -> val d = (s.endMs - s.startMs) * pt.length / total; Segment(t0, t0 + d, pt).also { t0 += d } }
    }
}
