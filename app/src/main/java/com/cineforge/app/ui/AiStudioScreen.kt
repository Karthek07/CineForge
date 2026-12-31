package com.cineforge.app.ui

import com.cineforge.app.safeIn
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.audio.AiMode
import com.cineforge.app.audio.AiPreset
import com.cineforge.app.audio.AiPresets
import com.cineforge.app.audio.AiSound
import kotlin.math.roundToInt

/** Create sound effects, film score and songs with free AI models. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiStudioScreen(vm: EditorViewModel, onClose: () -> Unit) {
    val focus = LocalFocusManager.current
    var mode by remember { mutableStateOf(AiMode.SFX) }
    var section by remember { mutableIntStateOf(0) }
    var title by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var seconds by remember { mutableFloatStateOf(6f) }
    var best by remember { mutableStateOf(true) }
    var perspective by remember { mutableStateOf<String?>(null) }
    var space by remember { mutableStateOf<String?>(null) }
    var moods by remember { mutableStateOf(setOf<String>()) }
    var instruments by remember { mutableStateOf(setOf<String>()) }
    var bpmOn by remember { mutableStateOf(false) }
    var bpm by remember { mutableFloatStateOf(100f) }
    var lyrics by remember { mutableStateOf("") }
    var instrumental by remember { mutableStateOf(false) }
    var language by remember { mutableStateOf("en") }

    BackHandler { if (vm.aiBusy) vm.cancelAi() else onClose() }

    fun choose(pr: AiPreset) {
        title = pr.name
        prompt = pr.prompt
        seconds = pr.seconds.toFloat()
    }

    val maxSeconds = when (mode) {
        AiMode.SFX -> if (best) 60f else 30f
        AiMode.MUSIC -> if (best) 380f else 120f
        AiMode.SONG -> 240f
    }
    val minSeconds = when (mode) { AiMode.SFX -> 1f; AiMode.MUSIC -> 10f; AiMode.SONG -> 30f }

    Box(Modifier.fillMaxSize().background(Bg).pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }) {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                    GlyphIcon(Glyph.BACK, Modifier.size(22.dp), strokeWidth = 2.2f)
                }
                GlyphIcon(Glyph.AI, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("AI Studio", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = White)
                Spacer(Modifier.weight(1f))
                Text("Free · no card", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(end = 10.dp))
            }
            Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(PanelBg).padding(3.dp)) {
                AiMode.entries.forEach { m ->
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (mode == m) White else Color.Transparent)
                            .clickable {
                                mode = m
                                section = 0
                                title = ""
                                prompt = ""
                                seconds = when (m) { AiMode.SFX -> 6f; AiMode.MUSIC -> 60f; AiMode.SONG -> 120f }
                            }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(m.label, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (mode == m) Bg else Color(0xFFBDBDBD))
                    }
                }
            }

            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                // Presets from the film-sound glossary
                if (mode != AiMode.SONG) {
                    val sections = if (mode == AiMode.SFX) AiPresets.SFX else AiPresets.MUSIC
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(sections.size) { i -> Pill(sections[i].title, section == i) { section = i } }
                    }
                    FlowRow(
                        Modifier.padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        sections.getOrNull(section)?.presets?.forEach { pr ->
                            PresetChip(pr.name, title == pr.name) { choose(pr) }
                        }
                    }
                } else {
                    Text("Style", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 8.dp))
                    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AiPresets.SONG_STYLES.forEach { pr -> PresetChip(pr.name, title == pr.name) { choose(pr) } }
                    }
                }

                // Description
                Text(
                    when (mode) { AiMode.SFX -> "Describe the sound"; AiMode.MUSIC -> "Describe the music"; AiMode.SONG -> "Describe the song" },
                    fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 6.dp),
                )
                OutlinedTextField(
                    value = prompt, onValueChange = { prompt = it },
                    placeholder = {
                        Text(
                            when (mode) {
                                AiMode.SFX -> "e.g. heavy iron gate slamming shut in a stone corridor"
                                AiMode.MUSIC -> "e.g. dark suspense underscore with ticking clock and low strings"
                                AiMode.SONG -> "e.g. emotional cinematic ballad about coming home"
                            },
                            fontSize = 13.sp,
                        )
                    },
                    minLines = 2, maxLines = 4,
                    colors = bwFieldColors(),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )

                when (mode) {
                    AiMode.SFX -> {
                        Label("Perspective")
                        ChipRow(AiPresets.PERSPECTIVES, perspective) { perspective = if (perspective == it) null else it }
                        Label("Space")
                        ChipRow(AiPresets.SPACES, space) { space = if (space == it) null else it }
                    }
                    AiMode.MUSIC -> {
                        Label("Mood")
                        MultiChipRow(AiPresets.MOODS, moods) { moods = if (it in moods) moods - it else moods + it }
                        Label("Instruments")
                        MultiChipRow(AiPresets.INSTRUMENTS, instruments) { instruments = if (it in instruments) instruments - it else instruments + it }
                        Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Pill(if (bpmOn) "Tempo ${bpm.roundToInt()} BPM" else "Tempo: auto", bpmOn) { bpmOn = !bpmOn }
                        }
                        if (bpmOn) {
                            Slider(value = bpm, onValueChange = { bpm = it }, valueRange = 50f..180f, colors = panelSliderColors(), modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
                    AiMode.SONG -> {
                        Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Pill("With vocals", !instrumental) { instrumental = false }
                            Pill("Instrumental", instrumental) { instrumental = true }
                        }
                        if (!instrumental) {
                            Label("Vocal language")
                            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(AiPresets.LANGUAGES) { (code, name) -> Pill(name, language == code) { language = code } }
                            }
                            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Lyrics", fontSize = 12.sp, color = Muted, modifier = Modifier.weight(1f))
                                Row(
                                    Modifier.clip(RoundedCornerShape(10.dp)).border(1.dp, Color(0xFF3A3A3A), RoundedCornerShape(10.dp))
                                        .clickable(enabled = !vm.lyricsBusy) {
                                            vm.writeLyrics(prompt.ifBlank { title }, language) { cap, lyr ->
                                                if (cap.isNotBlank()) prompt = cap
                                                lyrics = lyr
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (vm.lyricsBusy) CircularProgressIndicator(Modifier.size(12.dp), color = White, strokeWidth = 1.5.dp)
                                    else GlyphIcon(Glyph.AI, Modifier.size(12.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Write lyrics for me", fontSize = 11.sp, color = White)
                                }
                            }
                            OutlinedTextField(
                                value = lyrics, onValueChange = { lyrics = it },
                                placeholder = { Text("[Verse]\n…\n[Chorus]\n…", fontSize = 13.sp) },
                                minLines = 4, maxLines = 10,
                                colors = bwFieldColors(),
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 110.dp),
                            )
                        }
                        if (vm.hfToken.isBlank()) TokenCard(vm)
                    }
                }

                // Length + quality
                Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Length", fontSize = 12.sp, color = Muted)
                    Spacer(Modifier.weight(1f))
                    Text(fmtLen(seconds.roundToInt()), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = White)
                }
                Slider(
                    value = seconds.safeIn(minSeconds, maxSeconds), onValueChange = { seconds = it },
                    valueRange = minSeconds..maxSeconds, colors = panelSliderColors(), modifier = Modifier.padding(horizontal = 16.dp),
                )
                if (mode != AiMode.SONG) {
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("Best quality", best) { best = true }
                        Pill("Fast", !best) { best = false }
                    }
                }
                Text(
                    when (mode) {
                        AiMode.SONG -> "ACE-Step 1.5 · open-source song model · uses your free Hugging Face time"
                        else -> "Stable Audio 3 by Stability AI · 44.1 kHz stereo · usually ready in seconds"
                    },
                    fontSize = 11.sp, color = Dim, modifier = Modifier.padding(start = 16.dp, top = 10.dp),
                )

                vm.aiError?.let {
                    Text(it, fontSize = 12.sp, color = Color(0xFFE6E6E6), modifier = Modifier.padding(16.dp).fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp)).background(PanelBg).border(1.dp, Color(0xFF444444), RoundedCornerShape(10.dp)).padding(12.dp))
                }

                // Creations
                if (vm.aiHistory.isNotEmpty()) {
                    Text("My creations", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = White, modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp))
                    vm.aiHistory.forEach { s -> CreationRow(vm, s) }
                }
                Spacer(Modifier.height(16.dp))
            }

            // Generate bar
            Column(Modifier.fillMaxWidth().background(PanelBg).padding(horizontal = 16.dp, vertical = 12.dp)) {
                if (vm.aiBusy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = White, strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(vm.aiStatus ?: "Working…", fontSize = 13.sp, color = White, modifier = Modifier.weight(1f))
                        Text("Cancel", fontSize = 13.sp, color = Muted, modifier = Modifier.clickable { vm.cancelAi() }.padding(8.dp))
                    }
                } else {
                    val canGo = prompt.isNotBlank() && (mode != AiMode.SONG || vm.hfToken.isNotBlank())
                    Box(
                        Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(14.dp)).background(if (canGo) White else Dim)
                            .clickable(enabled = canGo) {
                                focus.clearFocus()
                                val full = when (mode) {
                                    AiMode.SFX -> AiPresets.sfxPrompt(prompt, perspective, space)
                                    AiMode.MUSIC -> AiPresets.musicPrompt(prompt, moods, instruments, if (bpmOn) bpm.roundToInt() else null)
                                    AiMode.SONG -> prompt
                                }
                                vm.generateAi(mode, title.ifBlank { prompt.take(32) }, full, seconds.roundToInt(), best, lyrics, language, instrumental)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            GlyphIcon(Glyph.AI, Modifier.size(18.dp), color = Bg)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                when (mode) { AiMode.SFX -> "Create sound"; AiMode.MUSIC -> "Compose music"; AiMode.SONG -> "Create song" },
                                fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = Bg,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun fmtLen(s: Int): String = if (s >= 60) "%d:%02d".format(s / 60, s % 60) else "${s}s"

@Composable
private fun Label(text: String) {
    Text(text, fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 8.dp))
}

@Composable
private fun PresetChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text, fontSize = 12.sp, color = if (selected) Bg else White,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (selected) White else ChipBg)
            .border(1.dp, if (selected) White else LineColor, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

@Composable
private fun ChipRow(options: List<String>, selected: String?, onPick: (String) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(options) { o -> Pill(o, selected == o) { onPick(o) } }
    }
}

@Composable
private fun MultiChipRow(options: List<String>, selected: Set<String>, onToggle: (String) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(options) { o -> Pill(o, o in selected) { onToggle(o) } }
    }
}

@Composable
private fun CreationRow(vm: EditorViewModel, s: AiSound) {
    val playing = vm.aiPreviewing == s.id
    Row(
        Modifier.fillMaxWidth().background(if (playing) PanelBg else Color.Transparent).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(if (playing) White else ChipBg).clickable { vm.toggleAiPreview(s) },
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(if (playing) Glyph.PAUSE else Glyph.PLAY, Modifier.size(15.dp), color = if (playing) Bg else White) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${AiMode.valueOf(s.mode).label} · ${fmtLen(s.seconds.roundToInt())} · ${s.engine}",
                fontSize = 10.sp, color = Muted, maxLines = 1,
            )
        }
        Box(Modifier.size(34.dp).clip(CircleShape).clickable { vm.deleteAi(s) }, contentAlignment = Alignment.Center) {
            GlyphIcon(Glyph.DELETE, Modifier.size(16.dp), color = Muted)
        }
        Spacer(Modifier.width(4.dp))
        Box(
            Modifier.height(34.dp).clip(RoundedCornerShape(10.dp)).background(White).clickable { vm.addAiToTimeline(s) }.padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.ADD, Modifier.size(14.dp), color = Bg, strokeWidth = 2.6f)
                Spacer(Modifier.width(4.dp))
                Text("Use", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Bg)
            }
        }
    }
}

@Composable
private fun TokenCard(vm: EditorViewModel) {
    val context = LocalContext.current
    var token by remember { mutableStateOf("") }
    Column(
        Modifier.padding(16.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(PanelBg)
            .border(1.dp, Color(0xFF333333), RoundedCornerShape(14.dp)).padding(14.dp),
    ) {
        Text("Songs need a free Hugging Face token", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = White)
        Text(
            "The song model runs on Hugging Face's free GPUs. A free account gives you daily GPU time.",
            fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            "1. Sign up free at huggingface.co\n2. Settings → Access Tokens → Create new token\n3. Type: Read → Create → copy it and paste here",
            fontSize = 12.sp, color = White, modifier = Modifier.padding(top = 10.dp),
        )
        Box(
            Modifier.padding(top = 10.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, Color(0xFF3A3A3A), RoundedCornerShape(10.dp))
                .clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://huggingface.co/settings/tokens"))) } }
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) { Text("Open huggingface.co/settings/tokens", fontSize = 12.sp, color = White, fontWeight = FontWeight.SemiBold) }
        OutlinedTextField(
            value = token, onValueChange = { token = it }, singleLine = true,
            placeholder = { Text("hf_…") }, colors = bwFieldColors(),
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        )
        Box(
            Modifier.padding(top = 10.dp).fillMaxWidth().height(44.dp).clip(RoundedCornerShape(12.dp))
                .background(if (token.isNotBlank()) White else Dim).clickable(enabled = token.isNotBlank()) { vm.saveHfToken(token) },
            contentAlignment = Alignment.Center,
        ) { Text("Save token", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Bg) }
        Text("Stored only on this phone.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 6.dp))
    }
}
