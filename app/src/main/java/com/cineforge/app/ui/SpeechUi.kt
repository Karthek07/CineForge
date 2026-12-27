package com.cineforge.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.WORD_FX_NAMES
import com.cineforge.app.engine.WORD_FX_NOTES

@Composable
private fun Swipe(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = content)

@Composable
private fun Line(text: String, top: Int = 6) = Text(text, fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = top.dp))

@Composable
private fun Title(text: String) = Text(text, fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))

val ACCENTS = listOf(0xFFFFFF, 0xFFD54A, 0x7CF29C, 0x6FD3FF, 0xFF8A5C, 0xFF6B8B)

@Composable
internal fun AccentRow(accent: Int, onPick: (Int) -> Unit) = Swipe {
    ACCENTS.forEach { c -> Box(Modifier.size(34.dp).clip(CircleShape).background(Color(0xFF000000 or c.toLong())).border(if (accent == c) 3.dp else 1.dp, if (accent == c) White else Dim, CircleShape).clickable { onPick(c) }, contentAlignment = Alignment.Center) {
        if (accent == c) Box(Modifier.size(9.dp).clip(CircleShape).background(Bg)) } }
}

private val LANGS = listOf(null to "Detect", "en" to "English", "ta" to "Tamil", "hi" to "Hindi", "fr" to "French", "es" to "Spanish", "de" to "German")

/** Captions from speech: plain lines or word by word. */
@Composable
fun CaptionsPanel(vm: EditorViewModel) {
    var lang by rememberSaveable { mutableStateOf<String?>(null) }
    var word by rememberSaveable { mutableStateOf(0) }       // −1 = plain
    var style by rememberSaveable { mutableStateOf("") }
    var accent by rememberSaveable { mutableStateOf(ACCENTS[1]) }
    val busy = vm.captionBusy
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        if (!vm.captionsReady) {
            Swipe { Pill(busy ?: "Get the speech model (~80 MB, once)", true) { vm.downloadCaptionModel() } }
            Line("OpenAI Whisper, free. Downloaded once over Wi-Fi; after that it works without internet.")
        }
        Title("Look")
        Swipe {
            WORD_FX_NAMES.forEachIndexed { i, n -> Pill(n, word == i) { word = i } }
            Pill("Clean lines", word < 0 && style == "") { word = -1; style = "" }
            Pill("Cinema lines", word < 0 && style == "cinema") { word = -1; style = "cinema" }
            Pill("Boxed lines", word < 0 && style == "bold") { word = -1; style = "bold" }
        }
        Line(if (word >= 0) WORD_FX_NOTES[word] else "Whole lines, like subtitles in a film.")
        if (word >= 0) { Title("Colour"); AccentRow(accent) { accent = it } }
        Title("Language")
        Swipe { LANGS.forEach { (k, n) -> Pill(n, lang == k) { lang = k } } }
        Spacer(Modifier.height(12.dp))
        Swipe {
            Pill(if (busy != null && vm.captionsReady) busy else "Make captions", true) { vm.makeCaptions(lang, style, word, accent) }
            if (vm.captionCount > 0) Pill("Remove captions (${vm.captionCount})", false) { vm.removeCaptions() }
        }
        Line(if (busy != null) "Keep the app open." else "Listens on the phone, offline. Every caption is its own piece on the timeline.")
    }
}

/** The film as text: tap words, delete them, and the film is cut there. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ScriptPanel(vm: EditorViewModel) {
    var lang by rememberSaveable { mutableStateOf<String?>(null) }
    var sel by remember(vm.project?.clips) { mutableStateOf<Set<Pair<String, Int>>>(emptySet()) }
    var first by remember(vm.project?.clips) { mutableStateOf<Pair<String, Int>?>(null) }
    val busy = vm.captionBusy
    if (vm.scriptOf == null) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 10.dp, bottom = 16.dp)) {
            Line("Writes down everything said in your clips. Then you edit the film like a text: delete a word or a sentence, and that part of the video is gone too.", 0)
            Title("Language")
            Swipe { LANGS.forEach { (k, n) -> Pill(n, lang == k) { lang = k } } }
            Spacer(Modifier.height(14.dp))
            Swipe {
                if (!vm.captionsReady) Pill(busy ?: "Get the speech model (~80 MB, once)", true) { vm.downloadCaptionModel() }
                else Pill(busy ?: "Write it down", true) { vm.listenForText(lang) }
            }
            if (busy != null) Line("Keep the app open.")
        }
        return
    }
    val said = remember(vm.scriptOf, vm.project?.clips) { vm.said() }
    // The word being said now.
    val now by remember(said) { derivedStateOf {
        val t = vm.positionMs
        said.firstOrNull { t >= it.at && t < it.at + it.clip.lengthMs }?.let { s -> val src = s.clip.startMs + ((t - s.at) * s.clip.speed).toLong(); s.words.indexOfLast { it.a <= src + 40 }.takeIf { it >= 0 }?.let { s.clipId to it } }
    } }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
            Swipe {
                if (sel.isNotEmpty()) {
                    Pill("Delete ${sel.size} word${if (sel.size == 1) "" else "s"}", true) { vm.cutWords(sel.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }) }
                    Pill("Cancel", false) { sel = emptySet(); first = null }
                } else {
                    Pill("Cut long pauses", false) { vm.cutPauses() }
                    Pill("Cut “um”, “uh”", false) { vm.cutFillers() }
                    Pill("Listen again", false) { vm.listenForText(lang) }
                }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 10.dp)) {
            if (said.isEmpty()) Text("Nothing is said in these clips.", fontSize = 13.sp, color = Muted, modifier = Modifier.padding(12.dp))
            said.forEachIndexed { k, s ->
                if (k > 0) Spacer(Modifier.height(10.dp))
                FlowRow {
                    s.words.forEachIndexed { i, w ->
                        val id = s.clipId to i; val on = id in sel; val here = now == id
                        Text(
                            w.t, fontSize = 16.sp, lineHeight = 24.sp, fontWeight = if (here) FontWeight.Bold else FontWeight.Normal,
                            color = if (on) Bg else if (here) White else Color(0xFFC4C4C4), textDecoration = if (on) TextDecoration.LineThrough else null,
                            modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(if (on) White else if (here) Color(0xFF3A3A3A) else Color.Transparent)
                                .combinedClickable(
                                    onLongClick = { sel = setOf(id); first = id },
                                    onClick = {
                                        val f = first
                                        when {
                                            sel.isEmpty() -> { vm.pause(); vm.seek(s.at + ((w.a - s.clip.startMs) / s.clip.speed).toLong().coerceAtLeast(0L)) }
                                            // From the first held word to this one, inside one clip.
                                            f != null && f.first == s.clipId && !on -> sel = sel + (minOf(f.second, i)..maxOf(f.second, i)).map { s.clipId to it }
                                            else -> { sel = if (on) sel - id else sel + id; if (sel.isEmpty()) first = null }
                                        }
                                    },
                                ).padding(horizontal = 3.dp, vertical = 1.dp),
                        )
                    }
                }
            }
            Text(if (sel.isEmpty()) "Tap a word to go there. Hold a word to start selecting." else "Tap another word to select everything up to it. Tap a selected word to keep it.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 12.dp, start = 3.dp))
        }
    }
}

/** Recording a voice-over, with the text to read rolling by. */
@Composable
fun VoicePanel(vm: EditorViewModel, onNeedPermission: () -> Unit, hasPermission: Boolean) {
    var text by remember { mutableStateOf(vm.project?.script ?: "") }
    var wpm by rememberSaveable { mutableFloatStateOf(130f) }
    val roll = rememberScrollState()
    val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
    LaunchedEffect(vm.isRecording) {
        if (!vm.isRecording) { roll.scrollTo(0); return@LaunchedEffect }
        // Rolls evenly, so the last line is reached when the text has been read at this speed.
        val total = (words / wpm * 60_000f).coerceAtLeast(1000f)
        while (true) { androidx.compose.runtime.withFrameNanos { }; if (roll.maxValue in 1 until Int.MAX_VALUE) roll.scrollTo((roll.maxValue * ((vm.recordMs - 1200) / total)).toInt().coerceIn(0, roll.maxValue)) }
    }
    Row(Modifier.fillMaxSize().padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 8.dp)) {
        Column(Modifier.weight(1f)) {
            if (vm.isRecording && words > 0) Column(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Bg).padding(horizontal = 14.dp)) {
                Column(Modifier.weight(1f).verticalScroll(roll, enabled = false)) {
                    Spacer(Modifier.height(30.dp))
                    Text(text, fontSize = 22.sp, lineHeight = 31.sp, fontWeight = FontWeight.SemiBold, color = White)
                    Spacer(Modifier.height(120.dp))
                }
            } else {
                OutlinedTextField(value = text, onValueChange = { text = it; vm.setScript(it) }, placeholder = { Text("Write what you want to say (optional). It rolls by in big letters while you record.", fontSize = 13.sp) },
                    colors = bwFieldColors(), modifier = Modifier.weight(1f).fillMaxWidth())
                if (words > 0) ValueSlider("Reading speed", "${wpm.toInt()} words / min · ${(words / wpm * 60).toInt()} s", wpm, 80f..220f, default = 130f) { wpm = it }
            }
        }
        Column(Modifier.width(104.dp).padding(start = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier.size(76.dp).clip(CircleShape).background(if (vm.isRecording) White else ChipBg).border(3.dp, White, CircleShape)
                    .clickable { when { vm.isRecording -> vm.stopRecording(); !hasPermission -> onNeedPermission(); else -> vm.startRecording() } },
                contentAlignment = Alignment.Center,
            ) { if (vm.isRecording) Box(Modifier.size(26.dp).clip(RoundedCornerShape(5.dp)).background(Bg)) else Box(Modifier.size(30.dp).clip(CircleShape).background(White)) }
            Text(if (vm.isRecording) fmtTime(vm.recordMs) else "Record", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = White, modifier = Modifier.padding(top = 10.dp))
            Text(if (vm.isRecording) "Tap to stop" else "Starts at the playhead, the video plays along", fontSize = 11.sp, lineHeight = 14.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
        }
    }
}
