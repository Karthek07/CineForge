package com.cineforge.app.audio

import com.cineforge.app.safeIn
import kotlinx.serialization.Serializable
import org.json.JSONArray
import kotlin.random.Random

enum class AiMode(val label: String) { SFX("Sound FX"), MUSIC("Music & Score"), SONG("Song") }

data class AiPreset(val name: String, val prompt: String, val seconds: Int)
data class AiSection(val title: String, val presets: List<AiPreset>)

@Serializable
data class AiSound(
    val id: String,
    val title: String,
    val prompt: String,
    val mode: String,
    val engine: String,
    val seconds: Float,
    val path: String,
    val createdAt: Long,
    val lyrics: String = "",
)

private fun p(name: String, prompt: String, seconds: Int) = AiPreset(name, prompt, seconds)

/** Film-sound vocabulary turned into prompts the models understand well. */
object AiPresets {

    val SFX = listOf(
        AiSection("Cinematic hits", listOf(
            p("Hit", "massive cinematic hit, punchy transient, deep low end, trailer impact", 4),
            p("Boom", "deep cinematic boom, huge low-frequency impact with long rumbling tail", 6),
            p("Sub-boom", "sub bass boom, very deep 30 Hz impact, slow decay", 6),
            p("Braam", "loud distorted brass braam, Inception style, huge cinematic horn blast", 6),
            p("Stinger", "short dramatic orchestral stinger, sudden shock accent", 3),
            p("Riser", "cinematic tension riser, rising pitch and intensity, ends at peak", 8),
            p("Sub drop", "sub drop, deep bass falling in pitch, cinematic drop", 4),
            p("Reverse cymbal", "reverse cymbal swell building into a hit", 4),
            p("Sonic boom", "sonic boom, explosive pressure blast, wide and powerful", 5),
            p("Audio swell", "cinematic audio swell, slow crescendo of strings and noise", 8),
            p("Heartbeat", "slow heavy heartbeat, deep thumping, tense", 10),
            p("Rumble", "deep rolling rumble, earthquake-like low frequency texture", 10),
            p("Glitch", "digital glitch burst, stutter, bit crush, electronic malfunction", 3),
            p("Distorted hit", "distorted industrial impact, gritty metallic crunch", 4),
        )),
        AiSection("Transitions", listOf(
            p("Whoosh", "fast whoosh, air movement passing by camera, clean transition", 2),
            p("Swish", "quick swish, light fabric-like movement, short", 1),
            p("Whip pan", "whip pan transition sound, very fast whoosh with snap", 1),
            p("Sweep", "smooth transition sweep, filtered noise rising and falling", 3),
            p("Pass-by", "object passing by fast from left to right, doppler effect", 3),
            p("Fly-by", "jet fly-by overhead, strong doppler, roaring", 5),
            p("Zip", "short zip sound, fast cartoon-free zip movement", 1),
            p("Zoom", "zoom in transition, rising whoosh with tonal shimmer", 2),
            p("Reverse whoosh", "reverse whoosh building into a cut", 2),
            p("Impact transition", "whoosh into a heavy impact, cinematic scene transition", 3),
            p("Riser transition", "short riser transition into a hit", 4),
            p("Glitch transition", "digital glitch transition, stutter and swipe", 2),
            p("Stutter", "rhythmic stutter effect, chopped audio transition", 2),
            p("Spin", "spinning whoosh, circular motion sound", 2),
            p("Warp", "time warp effect, pitch bending whoosh, sci-fi transition", 3),
        )),
        AiSection("Foley", listOf(
            p("Footsteps", "footsteps on concrete, leather shoes, steady walk, close", 6),
            p("Running", "person running fast on pavement, sneakers, breathing", 6),
            p("Gravel", "footsteps walking on gravel, crunchy, close perspective", 6),
            p("Snow", "footsteps in fresh snow, soft crunch", 6),
            p("Wood floor", "footsteps on creaky wooden floor, old house", 6),
            p("Clothing", "clothing rustling, jacket movement, close", 4),
            p("Punch", "hard punch to the face, film fight foley, impact", 2),
            p("Slap", "sharp slap on skin, close", 1),
            p("Kick", "heavy kick to body, fight foley, thud", 2),
            p("Body fall", "body falling on the ground, heavy thud", 3),
            p("Door open", "wooden door opening, handle click, interior", 3),
            p("Door slam", "door slamming shut, heavy wood, room reverb", 3),
            p("Keys", "keys jingling in hand, close", 3),
            p("Glass", "glass placed on wooden table, clink", 2),
            p("Paper", "paper crumpling in hands, close", 3),
            p("Eating", "eating crunchy food, chewing, close", 4),
            p("Drinking", "drinking water, gulping, close", 3),
            p("Breathing", "calm breathing, close microphone", 6),
            p("Chair", "wooden chair dragged on floor, creak", 3),
            p("Furniture", "heavy furniture being moved, scraping floor", 4),
        )),
        AiSection("Ambience", listOf(
            p("Room tone", "quiet interior room tone, subtle air, very soft hum", 20),
            p("Wind", "strong wind gusting outdoors, howling", 20),
            p("Rain", "steady rain falling on street, drips, night", 20),
            p("Thunderstorm", "thunderstorm with heavy rain and distant thunder rolls", 20),
            p("Birdsong", "morning birdsong in a garden, many birds", 20),
            p("Crickets", "night crickets and insects, calm countryside", 20),
            p("Traffic", "city traffic, cars passing, distant horns", 20),
            p("Crowd", "crowd of people talking in a busy hall, walla", 20),
            p("Ocean", "ocean waves crashing on beach, seagulls far away", 20),
            p("Forest", "forest ambience, leaves rustling, distant birds, wind in trees", 20),
            p("City night", "city at night ambience, distant sirens, low hum", 20),
            p("Café", "busy café interior, cups, chatter, espresso machine", 20),
        )),
        AiSection("Human", listOf(
            p("Heavy breathing", "heavy breathing after running, exhausted", 6),
            p("Gasp", "sharp gasp of surprise, close", 2),
            p("Sigh", "long tired sigh", 2),
            p("Grunt", "male effort grunt, fighting", 2),
            p("Scream", "terrified scream, horror film", 3),
            p("Whisper", "whispering voice, unintelligible, close", 5),
            p("Laugh", "group of people laughing", 4),
            p("Crying", "person crying softly, sobbing", 6),
            p("Cough", "single cough, close", 2),
            p("Crowd cheer", "stadium crowd cheering and clapping", 8),
        )),
        AiSection("Mechanical", listOf(
            p("Engine start", "car engine starting and idling, V8", 6),
            p("Engine rev", "sports car engine revving loudly", 5),
            p("Car pass-by", "car passing by fast on highway, doppler", 4),
            p("Tire screech", "tires screeching on asphalt, car drift", 4),
            p("Door creak", "old metal door creaking slowly", 4),
            p("Metal scrape", "metal scraping on concrete, harsh", 4),
            p("Metal clang", "heavy metal clang, industrial", 3),
            p("Glass shatter", "window glass shattering, shards falling", 4),
            p("Wood crack", "wood cracking and splintering", 3),
            p("Machine hum", "industrial machine humming, factory", 15),
            p("Electric buzz", "electrical buzzing, neon light hum", 10),
            p("Switch click", "light switch click, close", 1),
            p("Phone ring", "old telephone ringing", 6),
            p("Computer beeps", "computer interface beeps, sci-fi UI", 4),
            p("Alarm", "loud alarm siren, emergency", 8),
            p("Clock ticking", "clock ticking, quiet room", 10),
            p("Lock click", "door lock clicking open", 2),
            p("Chains", "heavy chains rattling", 4),
        )),
        AiSection("Horror & Sci-fi", listOf(
            p("Horror stinger", "horror jump scare stinger, screeching strings", 3),
            p("Scary ambience", "dark scary ambience, low drone, distant whispers", 20),
            p("Creature", "monster creature growl, deep and wet", 4),
            p("Laser", "sci-fi laser gun shot, futuristic", 2),
            p("Spaceship", "spaceship engine hum, deep space, interior", 15),
            p("Magic spell", "magic spell casting, sparkling shimmer and whoosh", 4),
            p("Shimmer", "mystical shimmer, glassy chimes and air", 6),
            p("Drone", "dark cinematic drone, evolving low texture", 20),
        )),
    )

    val MUSIC = listOf(
        AiSection("Film score", listOf(
            p("Epic trailer", "epic cinematic trailer music, huge orchestra, choir, taiko drums, braams, rising intensity", 60),
            p("Action chase", "high energy action chase score, driving percussion, staccato strings, brass hits", 60),
            p("Tension bed", "suspense underscore, low pulsing synth, ticking percussion, tense strings", 60),
            p("Emotional", "emotional cinematic score, solo piano with warm string ensemble, slow, heartfelt", 60),
            p("Hopeful", "uplifting hopeful film score, soaring strings, gentle piano, building to a triumphant end", 60),
            p("Dark thriller", "dark thriller score, deep synth bass, cold strings, menacing", 60),
            p("Horror", "horror film score, dissonant strings, eerie drones, sudden swells", 45),
            p("Mystery", "mystery investigation score, pizzicato strings, soft piano, curious mood", 60),
            p("Romantic", "romantic film score, lush strings, piano melody, warm", 60),
            p("Adventure", "adventure orchestral theme, heroic brass, fast strings, exciting", 60),
            p("Sad", "sad melancholic score, slow cello and piano, lonely", 60),
            p("War", "war battle score, massive drums, low brass, choir, intense", 60),
            p("Sci-fi", "sci-fi synth score, analog synthesizers, arpeggios, futuristic, Blade Runner style mood", 60),
            p("Fantasy", "fantasy orchestral score, magical woodwinds, harp, choir, enchanting", 60),
            p("Western", "western film score, twangy guitar, whistling, trumpet, desert mood", 60),
            p("Comedy", "light comedy score, pizzicato strings, bassoon, playful", 45),
            p("Indian epic", "Indian cinematic epic score, tabla, dhol, sitar, strings, powerful choir", 60),
        )),
        AiSection("Modern & BGM", listOf(
            p("Lo-fi chill", "lo-fi hip hop beat, mellow piano chords, vinyl crackle, relaxed", 60),
            p("Cinematic hip-hop", "cinematic hip hop beat, heavy drums, orchestral samples, dark", 60),
            p("Ambient pad", "ambient atmospheric pads, slow evolving, calm, spacious", 90),
            p("Corporate", "inspiring corporate background music, light piano, guitar, claps", 60),
            p("Travel vlog", "upbeat travel vlog music, acoustic guitar, happy, summer", 60),
            p("Synthwave", "synthwave retro 80s, driving bass, neon synths, drums", 60),
            p("Electronic", "dark electronic music, pulsing bass, cinematic drops", 60),
            p("Rock", "energetic rock instrumental, electric guitars, drums, powerful", 60),
            p("Piano solo", "beautiful solo piano piece, emotional, reflective", 60),
            p("Wedding", "romantic wedding music, strings and piano, elegant", 60),
        )),
    )

    val SONG_STYLES = listOf(
        p("Cinematic ballad", "cinematic pop ballad, emotional vocals, piano and strings, big chorus", 120),
        p("Pop", "modern pop song, catchy hook, bright synths, punchy drums", 120),
        p("Rock anthem", "rock anthem, powerful vocals, electric guitars, stadium drums", 120),
        p("Hip-hop", "hip hop track, confident rap vocals, heavy 808 bass, trap drums", 120),
        p("Indian film song", "Indian film song, melodic vocals, tabla, strings, flute, romantic", 150),
        p("Acoustic", "acoustic folk song, warm vocals, guitar, intimate", 120),
        p("EDM", "EDM festival track, euphoric vocals, big drop, synth leads", 120),
        p("Lo-fi", "lo-fi chill song, soft vocals, mellow keys", 100),
    )

    val MOODS = listOf("Epic", "Tense", "Dark", "Sad", "Hopeful", "Romantic", "Mysterious", "Energetic", "Calm", "Heroic")
    val INSTRUMENTS = listOf("Orchestra", "Piano", "Strings", "Brass", "Choir", "Synth", "Drums", "Taiko", "Guitar", "Cello", "Tabla")
    val PERSPECTIVES = listOf("Close-up", "Medium", "Distant")
    val SPACES = listOf("Dry", "Room", "Hall", "Outdoors", "Cave")
    val LANGUAGES = listOf("en" to "English", "hi" to "Hindi", "ta" to "Tamil", "te" to "Telugu", "es" to "Spanish", "fr" to "French", "ja" to "Japanese", "ko" to "Korean")

    fun sfxPrompt(base: String, perspective: String?, space: String?): String {
        val extra = listOfNotNull(
            perspective?.let { if (it == "Close-up") "close-up perspective" else "${it.lowercase()} perspective" },
            space?.let {
                when (it) {
                    "Dry" -> "dry studio recording"
                    "Room" -> "small room reverb"
                    "Hall" -> "large hall reverb"
                    "Outdoors" -> "outdoor acoustics"
                    else -> "cave echo"
                }
            },
        )
        return (listOf(base) + extra + "high quality professional film sound effect, clean, isolated, 44.1kHz").joinToString(", ")
    }

    fun musicPrompt(base: String, moods: Set<String>, instruments: Set<String>, bpm: Int?): String {
        val parts = mutableListOf(base)
        if (moods.isNotEmpty()) parts.add(moods.joinToString(" ") { it.lowercase() } + " mood")
        if (instruments.isNotEmpty()) parts.add("featuring " + instruments.joinToString(", ") { it.lowercase() })
        if (bpm != null) parts.add("$bpm BPM")
        parts.add("Hollywood film score quality, professional mix and master, high fidelity, stereo")
        return parts.joinToString(", ")
    }
}

/** Stable Audio 3 (Stability AI, official free Space): sound effects and music, 44.1 kHz stereo. */
object StableAudio3 {
    const val HOST = "stabilityai-stable-audio-3.hf.space"
    const val ENGINE = "Stable Audio 3"

    fun request(mode: AiMode, prompt: String, seconds: Int, best: Boolean): JSONArray {
        val variant = when (mode) {
            AiMode.SFX -> if (best) "medium" else "small-sfx"
            else -> if (best) "medium" else "small-music"
        }
        val maxSec = if (variant == "medium") 380 else 120
        return JSONArray()
            .put(variant)
            .put(prompt)
            .put(seconds.safeIn(1, maxSec).toDouble())
            .put(8.0)
            .put(1.0)
            .put("pingpong")
            .put(Random.nextInt(1, Int.MAX_VALUE))
    }
}

/** ACE-Step 1.5 (open-source, free Space): full songs with vocals and lyrics, or instrumentals. */
object AceStep {
    const val HOST = "ace-music-ace-step-v1-5.hf.space"
    const val ENGINE = "ACE-Step 1.5"

    fun lyricsRequest(description: String, instrumental: Boolean, language: String): JSONArray =
        JSONArray().put(description).put(instrumental).put(language).put(0.85).put(0).put(0.9).put(false)

    fun songRequest(caption: String, lyrics: String, seconds: Int, language: String, instrumental: Boolean, bpm: Int): JSONArray {
        val a = JSONArray()
        val values: List<Any?> = listOf(
            "acestep-v15-xl-turbo", "custom", "", "unknown",
            caption, if (instrumental || lyrics.isBlank()) "[Instrumental]" else lyrics,
            bpm, "", "", if (instrumental) "unknown" else language,
            8, 7.0, true, "-1", null, seconds, 1, null, "", 0.0, -1,
            "Fill the audio semantic mask based on the given conditions:", 1.0, "text2music", false, 0.0, 1.0, 3.0,
            "ode", "", "mp3", 0.85, true, 2.0, 0, 0.9, "NO USER INPUT", true, true, true, false, true, false, false,
            0.5, 8, "fx", JSONArray(), false,
        )
        values.forEach { a.put(it ?: org.json.JSONObject.NULL) }
        return a
    }
}
