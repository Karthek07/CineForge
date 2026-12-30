package com.cineforge.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.Titles
import com.cineforge.app.engine.TrailerSounds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
private fun Label(t: String) = Text(t, fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))

@Composable
private fun Note(t: String) = Text(t, fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp))

@Composable
private fun Field(value: String, hint: String, lines: Int = 1, onChange: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = onChange, placeholder = { Text(hint, fontSize = 13.sp) },
        singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else 12, colors = bwFieldColors(),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 3.dp))
}

/** Cinematic titles: pick a style, type, see it, add it at the playhead. */
@Composable
fun TitlesPanel(vm: EditorViewModel) {
    val ctx = LocalContext.current
    var style by remember { mutableStateOf(Titles.Style.FEATURE) }
    var l1 by remember(style) { mutableStateOf(style.def1) }
    var l2 by remember(style) { mutableStateOf(style.def2) }
    var credits by remember { mutableStateOf("Directed by\nDirector: Your Name\nCinematography: Your Name\nEdited by: Your Name\nMusic: Composer\n\nShot on\nCamera: Galaxy S25 Ultra\nDrone: DJI\n\nThank you for watching") }
    var dur by remember { mutableLongStateOf(4000L) }
    var behind by remember { mutableStateOf(false) }
    var fx by remember { mutableStateOf(1) }
    var speed by remember { mutableFloatStateOf(9f) }
    val aspect = vm.project?.let { com.cineforge.app.model.Project.aspectRatio(it.aspect) } ?: (16f / 9f)
    val preview by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, style, l1, l2, aspect) {
        delay(250)
        value = withContext(Dispatchers.Default) { Titles.preview(ctx, style, l1, l2, aspect)?.asImageBitmap() }
    }
    Column(Modifier.panelScroll().padding(top = 8.dp, bottom = 16.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ResetWord(style != Titles.Style.FEATURE) { style = Titles.Style.FEATURE }
            Titles.Style.entries.filter { it != Titles.Style.CAPTION }.forEach { s -> Pill(s.label, style == s) { style = s } }
        }
        if (style != Titles.Style.CRAWL) {
            Box(Modifier.padding(horizontal = 18.dp, vertical = 10.dp).fillMaxWidth().aspectRatio(aspect.coerceIn(0.5f, 2.4f))
                .clip(RoundedCornerShape(8.dp)).background(Color(0xFF2A2A2A))) {
                preview?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
            }
            Field(l1, style.hint1) { l1 = it }
            Field(l2, style.hint2) { l2 = it }
            Label("Length")
            Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ResetWord(dur != 4000L) { dur = 4000L }
                listOf(3000L, 4000L, 6000L, 8000L).forEach { d -> Pill("${d / 1000}s", dur == d) { dur = d } }
            }
            Label("Animation")
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ResetWord(fx != 1) { fx = 1 }
                com.cineforge.app.engine.TITLE_FX_NAMES.forEachIndexed { i, n -> Pill(n, fx == i) { fx = i } }
            }
            Note(com.cineforge.app.engine.TITLE_FX_NOTES[fx])
            Row(Modifier.padding(start = 18.dp, top = 12.dp)) {
                NoneTool()
                androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                Pill(if (vm.titleBusy) "Adding…" else "Add at playhead", true) { if (!vm.titleBusy) vm.addTitle(style, l1, l2, dur, behind, fx) }
                androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                Pill("Behind people", behind) { behind = !behind }
            }
            Note("Sits inside the 2.39 frame, so cinema bars never cover it. To put a title on a wall or the ground, use Shots → 3D titles.")
        } else {
            Field(l1, "Title at the top (optional)") { l1 = it }
            Field(credits, "Role: Name (one per line). Lines without ':' are headings.", lines = 8) { credits = it }
            Label("Speed")
            Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ResetWord(speed != 9f) { speed = 9f }
                listOf("Slow" to 12f, "Normal" to 9f, "Fast" to 6f).forEach { (n, v) -> Pill(n, speed == v) { speed = v } }
            }
            Row(Modifier.padding(start = 18.dp, top = 12.dp)) {
                NoneTool()
                androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                Pill(if (vm.titleBusy) "Adding…" else "Add end credits at playhead", false) { if (!vm.titleBusy) vm.addCrawl(l1, credits, speed) }
            }
            Note("The credits roll up from the bottom of the frame to the top. Put them over black or your last shot.")
        }
    }
}

/** The trailer sound kit: tap to drop a sound at the playhead. */
@Composable
fun TrailerSoundsPanel(vm: EditorViewModel) {
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        Note("Made in the app, free to use. Hits start at the playhead; risers and swells end on it, right on your cut.")
        Row(Modifier.padding(start = 18.dp, top = 8.dp, bottom = 4.dp)) { NoneTool() }
        TrailerSounds.Kind.entries.forEach { k ->
            Row(Modifier.fillMaxWidth().clickable(enabled = !vm.titleBusy) { vm.addTrailerSound(k) }.padding(horizontal = 20.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(k.label, fontSize = 14.sp, color = White, fontWeight = FontWeight.Bold)
                    Text(k.note, fontSize = 11.sp, color = Muted)
                }
                Text(if (k.peakAtEnd) "ends here" else "${k.sec.toInt()}s", fontSize = 11.sp, color = Muted,
                    modifier = Modifier.border(1.dp, Color(0xFF333333), RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
            }
        }
        if (vm.titleBusy) Note("Adding…")
    }
}

/** Trailer builder: cards + length → a new trailer project. */
@Composable
fun TrailerPanel(vm: EditorViewModel) {
    var genre by remember { mutableIntStateOf(0) }
    var title by remember { mutableStateOf(vm.project?.name?.uppercase().orEmpty()) }
    var c1 by remember { mutableStateOf("") }
    var c2 by remember { mutableStateOf("") }
    var c3 by remember { mutableStateOf("") }
    var end by remember { mutableStateOf("") }
    var len by remember { mutableIntStateOf(30) }
    val g = vm.genres.getOrNull(genre)
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        Note("One tap: AI picks your best moments and cuts a trailer as a new project. Each genre has its own look, cards, slow motion, shakes, film burns and sound hits. With a song in the project, every cut lands on the beat. Your project stays unchanged.")
        Label("Genre")
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ResetWord(genre != 0) { genre = 0 }
            vm.genres.forEachIndexed { i, x -> Pill(x.name, genre == i) { genre = i } }
            Pill("Classic", genre == -1) { genre = -1 }
        }
        if (g != null) Note("${g.look} look · cards: ${g.cards.joinToString(" / ")}" + (if (g.ramp > 0) " · hero slow-mo" else "") + (if (g.shake) " · hit shakes" else "") + (if (g.burn) " · film burns" else ""))
        Label("Title cards (empty = the genre's)")
        Field(c1, g?.cards?.getOrNull(0) ?: "Card 1") { c1 = it }
        Field(c2, g?.cards?.getOrNull(1) ?: "Card 2") { c2 = it }
        Field(c3, g?.cards?.getOrNull(2) ?: "Card 3") { c3 = it }
        Label("Main title")
        Field(title, "Film title") { title = it }
        Field(end, g?.end ?: "COMING SOON") { end = it }
        Label("Length")
        Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ResetWord(len != 30) { len = 30 }
            listOf(30, 45, 60).forEach { s -> Pill("~${s}s", len == s) { len = s } }
        }
        Row(Modifier.padding(start = 18.dp, top = 12.dp)) {
            Pill(vm.trailerBusy ?: "Build ${g?.name?.lowercase() ?: "classic"} trailer", false) { if (vm.trailerBusy == null) vm.buildTrailer(title, listOf(c1, c2, c3), end, len, genre) }
        }
        Note("Uses your music if the project has a track, otherwise a dark drone bed.")
    }
}
