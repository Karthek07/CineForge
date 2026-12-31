package com.cineforge.app.audio

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class SoundResult(
    val id: Long,
    val name: String,
    val durationSec: Double,
    val previewUrl: String,
    val license: String,
    val tags: List<String>,
    val author: String,
)

data class SoundCategory(val name: String, val query: String)

/**
 * Freesound (freesound.org) search: Creative Commons sounds, previews are high-quality MP3s.
 * Free for personal (non-commercial) use with a personal API key.
 */
object SoundLibrary {

    val CATEGORIES = listOf(
        SoundCategory("Cinematic BGM", "cinematic music score"),
        SoundCategory("Tension", "tension suspense drone"),
        SoundCategory("Ambience", "ambience atmosphere room tone"),
        SoundCategory("Whoosh", "whoosh swoosh transition"),
        SoundCategory("Impacts", "cinematic impact hit boom"),
        SoundCategory("Risers", "riser build up sweep"),
        SoundCategory("Foley", "foley footsteps cloth"),
        SoundCategory("Nature", "nature wind forest birds"),
        SoundCategory("City", "city traffic street ambience"),
        SoundCategory("Rain & storm", "rain thunder storm"),
        SoundCategory("Crowd", "crowd people walla"),
        SoundCategory("Sci-fi", "sci-fi futuristic ui"),
    )

    /** Film-sound vocabulary: scene words -> search terms that sound designers use. */
    private val VOCAB = mapOf(
        "chase" to listOf("action drums", "tension"), "fight" to listOf("punch impact", "whoosh"),
        "rain" to listOf("rain ambience"), "storm" to listOf("thunder", "rain heavy"),
        "thunder" to listOf("thunder"), "wind" to listOf("wind howling"), "ocean" to listOf("ocean waves"),
        "sea" to listOf("ocean waves"), "beach" to listOf("waves beach"), "forest" to listOf("forest birds ambience"),
        "night" to listOf("night crickets ambience"), "city" to listOf("city traffic ambience"),
        "street" to listOf("street ambience"), "crowd" to listOf("crowd walla"), "car" to listOf("car engine pass by"),
        "bike" to listOf("motorcycle engine"), "train" to listOf("train passing"), "plane" to listOf("airplane flyby"),
        "fire" to listOf("fire crackling"), "explosion" to listOf("explosion cinematic"), "gun" to listOf("gunshot"),
        "sword" to listOf("sword clash"), "heartbeat" to listOf("heartbeat"), "horror" to listOf("horror drone", "creepy"),
        "scary" to listOf("horror ambience"), "tense" to listOf("tension drone"), "tension" to listOf("tension drone"),
        "suspense" to listOf("suspense"), "epic" to listOf("epic orchestral"), "trailer" to listOf("trailer braam", "riser"),
        "sad" to listOf("sad piano"), "emotional" to listOf("emotional strings"), "happy" to listOf("happy upbeat"),
        "romantic" to listOf("romantic piano"), "wedding" to listOf("wedding strings"), "drums" to listOf("cinematic drums"),
        "piano" to listOf("piano"), "strings" to listOf("strings orchestral"), "space" to listOf("space ambience"),
        "sci-fi" to listOf("sci-fi"), "footsteps" to listOf("footsteps"), "running" to listOf("running footsteps"),
        "door" to listOf("door"), "whoosh" to listOf("whoosh"), "transition" to listOf("whoosh transition"),
        "slow" to listOf("slow motion"), "boom" to listOf("boom impact"), "riser" to listOf("riser"),
        "birds" to listOf("birds"), "river" to listOf("river stream"), "snow" to listOf("snow wind"),
        "cafe" to listOf("cafe ambience"), "office" to listOf("office ambience"), "party" to listOf("party crowd"),
        "war" to listOf("battle ambience"), "magic" to listOf("magic spell"), "underwater" to listOf("underwater"),
    )

    /** Turns a scene description into search terms (shown as chips; the first is searched). */
    fun sceneToTerms(text: String): List<String> {
        val words = text.lowercase().split(Regex("[^a-z0-9-]+")).filter { it.length > 2 }
        val terms = LinkedHashSet<String>()
        words.forEach { w -> VOCAB[w]?.let { terms.addAll(it) } }
        if (terms.isEmpty()) terms.add(words.take(4).joinToString(" "))
        return terms.take(6).toList()
    }

    private fun licenseShort(url: String): String = when {
        url.contains("publicdomain/zero") -> "CC0"
        url.contains("by-nc") -> "CC BY-NC"
        url.contains("sampling+") -> "Sampling+"
        url.contains("/by/") -> "CC BY"
        else -> "CC"
    }

    fun search(apiKey: String, query: String): List<SoundResult> {
        val q = URLEncoder.encode(query, "UTF-8")
        val fields = "id,name,duration,previews,license,tags,username"
        val url = "https://freesound.org/apiv2/search/text/?query=$q&fields=$fields&page_size=30" +
            "&filter=duration:%5B0.5%20TO%20900%5D&token=" + URLEncoder.encode(apiKey, "UTF-8")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 20_000
        }
        try {
            val code = conn.responseCode
            if (code == 401 || code == 403) throw IllegalStateException("The Freesound key was not accepted. Check it in Settings, Sound keys.")
            if (code != 200) throw IllegalStateException("Freesound answered $code. Try again in a moment.")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONObject(body).getJSONArray("results")
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val previews = o.optJSONObject("previews") ?: return@mapNotNull null
                val preview = previews.optString("preview-hq-mp3").ifEmpty { previews.optString("preview-lq-mp3") }
                if (preview.isEmpty()) return@mapNotNull null
                val tags = o.optJSONArray("tags")
                SoundResult(
                    id = o.getLong("id"),
                    name = o.optString("name").substringBeforeLast('.'),
                    durationSec = o.optDouble("duration", 0.0),
                    previewUrl = preview,
                    license = licenseShort(o.optString("license")),
                    tags = if (tags != null) (0 until minOf(tags.length(), 4)).map { tags.getString(it) } else emptyList(),
                    author = o.optString("username"),
                )
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Downloads a sound's HQ preview into the app's storage, returns the file. */
    fun download(dir: File, sound: SoundResult): File {
        dir.mkdirs()
        val target = File(dir, "fs_${sound.id}.mp3")
        if (target.exists() && target.length() > 0) return target
        val conn = (URL(sound.previewUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 30_000
        }
        try {
            val tmp = File(dir, "fs_${sound.id}.part")
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            tmp.renameTo(target)
            return target
        } finally {
            conn.disconnect()
        }
    }
}
