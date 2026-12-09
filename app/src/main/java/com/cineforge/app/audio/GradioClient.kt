package com.cineforge.app.audio

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.random.Random

/**
 * Minimal client for the free Hugging Face Spaces (Gradio "sse_v3" queue protocol):
 * POST /gradio_api/queue/join, then stream /gradio_api/queue/data for queue position, progress
 * and the result. Same protocol the official Python client uses.
 */
class GradioClient(private val host: String, private val token: String?) {

    class GradioException(message: String, val quota: Boolean = false) : Exception(message)

    private val fnCache = HashMap<String, Int>()

    private fun open(url: String, method: String = "GET", timeoutMs: Int = 30_000): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20_000
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", "Amarudu-Android")
            if (!token.isNullOrBlank()) setRequestProperty("Authorization", "Bearer ${token.trim()}")
        }

    private fun fnIndex(apiName: String): Int {
        fnCache[apiName]?.let { return it }
        val conn = open("https://$host/config")
        try {
            if (conn.responseCode != 200) throw GradioException("The AI server is starting or busy (code ${conn.responseCode}). Try again in a minute.")
            val cfg = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val deps = cfg.getJSONArray("dependencies")
            for (i in 0 until deps.length()) {
                val d = deps.getJSONObject(i)
                if (d.optString("api_name") == apiName) {
                    val idx = d.optInt("id", i)
                    fnCache[apiName] = idx
                    return idx
                }
            }
            throw GradioException("The AI server changed and no longer offers “$apiName”. An app update will fix this.")
        } finally {
            conn.disconnect()
        }
    }

    /** Runs [apiName] with [data]; [onStatus] receives human-readable progress. Returns output data. */
    fun predict(apiName: String, data: JSONArray, onStatus: (String) -> Unit): JSONArray {
        val fi = fnIndex(apiName)
        val session = (1..11).map { "abcdefghijklmnopqrstuvwxyz0123456789"[Random.nextInt(36)] }.joinToString("")
        val body = JSONObject()
            .put("data", data)
            .put("event_data", JSONObject.NULL)
            .put("fn_index", fi)
            .put("trigger_id", JSONObject.NULL)
            .put("session_hash", session)

        val join = open("https://$host/gradio_api/queue/join", "POST")
        try {
            join.doOutput = true
            join.setRequestProperty("Content-Type", "application/json")
            join.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = join.responseCode
            if (code != 200) {
                val err = join.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                throw GradioException("The AI server refused the request ($code). ${err.take(160)}")
            }
            join.inputStream.close()
        } finally {
            join.disconnect()
        }

        onStatus("Connecting…")
        val stream = open("https://$host/gradio_api/queue/data?session_hash=$session", timeoutMs = 15 * 60_000)
        try {
            stream.setRequestProperty("Accept", "text/event-stream")
            stream.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (!line.startsWith("data:")) continue
                    val msg = runCatching { JSONObject(line.substring(5).trim()) }.getOrNull() ?: continue
                    when (msg.optString("msg")) {
                        "estimation" -> {
                            val rank = msg.optInt("rank", 0)
                            val eta = msg.optDouble("rank_eta", Double.NaN)
                            onStatus(
                                if (rank > 0) "In queue · position ${rank + 1}" + (if (!eta.isNaN()) " · ~${eta.toInt()}s" else "")
                                else "Starting…"
                            )
                        }
                        "process_starts" -> onStatus("Generating…")
                        "progress" -> {
                            val pd = msg.optJSONArray("progress_data")?.optJSONObject(0)
                            val idx = pd?.optDouble("index", Double.NaN) ?: Double.NaN
                            val len = pd?.optDouble("length", Double.NaN) ?: Double.NaN
                            onStatus(if (!idx.isNaN() && !len.isNaN() && len > 0) "Generating… ${(idx / len * 100).toInt()}%" else "Generating…")
                        }
                        "process_completed" -> {
                            val out = msg.optJSONObject("output")
                            if (msg.optBoolean("success") && out != null && out.has("data")) return out.getJSONArray("data")
                            val err = out?.optString("error")?.takeIf { it.isNotBlank() && it != "null" }
                                ?: "The AI server could not create this sound. Try a different description."
                            throw GradioException(friendly(err), quota = err.contains("quota", ignoreCase = true))
                        }
                        "unexpected_error" -> throw GradioException(friendly(msg.optString("message", "Unexpected server error.")))
                    }
                }
            }
        } finally {
            stream.disconnect()
        }
        throw GradioException("The connection to the AI server closed early. Please try again.")
    }

    private fun friendly(err: String): String = when {
        err.contains("ZeroGPU quota", ignoreCase = true) -> {
            val wait = Regex("Try again in ([0-9:]+)").find(err)?.groupValues?.get(1)
            "Today's free AI time on this server is used up" + (if (wait != null) " (resets in $wait)" else "") +
                ". Adding your free Hugging Face token in Settings gives you more."
        }
        else -> err.take(300)
    }

    companion object {
        /** First file URL in a Gradio output array. */
        fun firstFileUrl(data: JSONArray): String? {
            for (i in 0 until data.length()) {
                val o = data.opt(i)
                if (o is JSONObject && o.optString("url").isNotBlank()) return o.getString("url")
                if (o is JSONArray) firstFileUrl(o)?.let { return it }
            }
            return null
        }

        fun download(url: String, target: File, token: String?) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 120_000
                if (!token.isNullOrBlank()) setRequestProperty("Authorization", "Bearer ${token.trim()}")
            }
            try {
                if (conn.responseCode != 200) throw GradioException("Couldn't download the result (${conn.responseCode}).")
                target.parentFile?.mkdirs()
                val tmp = File(target.parentFile, target.name + ".part")
                conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            } finally {
                conn.disconnect()
            }
        }
    }
}
