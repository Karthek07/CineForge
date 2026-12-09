package com.cineforge.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.audio.SoundLibrary
import com.cineforge.app.audio.SoundResult
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun SoundsScreen(vm: EditorViewModel, onClose: () -> Unit, onFiles: () -> Unit, onRecord: () -> Unit) {
    val focus = LocalFocusManager.current
    var scene by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<String?>(null) }

    Box(
        Modifier.fillMaxSize().background(Bg).pointerInput(Unit) { detectTapGestures { focus.clearFocus() } },
    ) {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                    GlyphIcon(Glyph.BACK, Modifier.size(22.dp), strokeWidth = 2.2f)
                }
                Text("Sounds", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = White)
                Spacer(Modifier.weight(1f))
                Row(Modifier.clip(RoundedCornerShape(10.dp)).background(PanelBg).padding(3.dp)) {
                    Segment("Library", true) {}
                    Segment("My files", false, onFiles)
                    Segment("Record", false, onRecord)
                }
            }

            if (vm.freesoundKey.isBlank()) {
                KeySetup(vm)
                return@Column
            }

            // AI scene search
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(PanelBg).border(1.dp, Color(0xFF2A2A2A), RoundedCornerShape(16.dp)).padding(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GlyphIcon(Glyph.AI, Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("AI SEARCH · DESCRIBE THE SCENE", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFFBDBDBD), letterSpacing = 1.sp)
                }
                OutlinedTextField(
                    value = scene,
                    onValueChange = { scene = it },
                    placeholder = { Text("e.g. tense night chase in the rain, thunder", fontSize = 14.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); category = null; vm.searchScene(scene) }),
                    trailingIcon = {
                        Box(
                            Modifier.size(36.dp).clip(CircleShape).background(White)
                                .clickable { focus.clearFocus(); category = null; vm.searchScene(scene) },
                            contentAlignment = Alignment.Center,
                        ) { GlyphIcon(Glyph.SEARCH, Modifier.size(18.dp), color = Bg, strokeWidth = 2.4f) }
                    },
                    colors = bwFieldColors(),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                if (vm.soundTerms.isNotEmpty()) {
                    LazyRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(vm.soundTerms) { term ->
                            Text(
                                term, fontSize = 11.sp, color = White,
                                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(ChipSel)
                                    .clickable { vm.searchSounds(term) }.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }

            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(SoundLibrary.CATEGORIES) { c ->
                    Pill(c.name, category == c.name) {
                        category = c.name
                        vm.searchSounds(c.query)
                    }
                }
            }

            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (vm.soundResults.isEmpty()) "Start with a scene or a category" else "Best matches", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = White)
                Spacer(Modifier.weight(1f))
                if (vm.soundLoading) CircularProgressIndicator(Modifier.size(16.dp), color = White, strokeWidth = 2.dp)
                else Text("Creative Commons · free", fontSize = 11.sp, color = Muted)
            }
            vm.soundError?.let { Text(it, fontSize = 12.sp, color = Color(0xFFE0E0E0), modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }

            LazyColumn(Modifier.weight(1f)) {
                items(vm.soundResults, key = { it.id }) { s -> SoundRow(vm, s) }
            }
        }
    }
}

@Composable
private fun Segment(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        color = if (selected) Bg else Color(0xFFBDBDBD),
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (selected) White else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun SoundRow(vm: EditorViewModel, s: SoundResult) {
    val playing = vm.previewingId == s.id
    val downloading = vm.downloadingId == s.id
    Row(
        Modifier.fillMaxWidth().background(if (playing) PanelBg else Color.Transparent).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(if (playing) White else ChipBg).clickable { vm.togglePreview(s) },
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(if (playing) Glyph.PAUSE else Glyph.PLAY, Modifier.size(15.dp), color = if (playing) Bg else White) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Canvas(Modifier.fillMaxWidth().height(16.dp).padding(top = 3.dp)) {
                val seed = s.id.toFloat()
                var x = 0f
                while (x < size.width) {
                    val h = (3f + abs(sin(x * 0.08f + seed) * cos(x * 0.021f + seed * 0.5f)) * (size.height - 3f))
                    drawLine(Color(0xFF6A6A6A), Offset(x, (size.height - h) / 2f), Offset(x, (size.height + h) / 2f), 2f)
                    x += 4f
                }
            }
            Text(
                "${fmtDur(s.durationSec)} · ${s.license} · ${s.author}" + if (s.tags.isNotEmpty()) " · ${s.tags.take(2).joinToString(", ")}" else "",
                fontSize = 10.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(White).clickable(enabled = !downloading) { vm.addSound(s) },
            contentAlignment = Alignment.Center,
        ) {
            if (downloading) CircularProgressIndicator(Modifier.size(16.dp), color = Bg, strokeWidth = 2.dp)
            else GlyphIcon(Glyph.ADD, Modifier.size(18.dp), color = Bg, strokeWidth = 2.6f)
        }
    }
}

private fun fmtDur(sec: Double): String {
    val s = sec.toInt()
    return if (s >= 60) "%d:%02d".format(s / 60, s % 60) else "%.1fs".format(sec)
}

@Composable
private fun KeySetup(vm: EditorViewModel) {
    val context = LocalContext.current
    var key by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(20.dp)) {
        Text("Connect the free sound library", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = White)
        Text(
            "Amarudu searches Freesound: over half a million Creative Commons sounds, ambiences, music and effects, free for personal use.",
            fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 8.dp),
        )
        Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("1. Log in to freesound.org", fontSize = 13.sp, color = White)
            Text("2. Open freesound.org/apiv2/apply and create a key (Name: Amarudu)", fontSize = 13.sp, color = White)
            Text("3. Copy the “Client secret / Api key” and paste it here", fontSize = 13.sp, color = White)
        }
        Box(
            Modifier.padding(top = 14.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, Color(0xFF3A3A3A), RoundedCornerShape(10.dp))
                .clickable {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://freesound.org/apiv2/apply"))) }
                }
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) { Text("Open freesound.org/apiv2/apply", fontSize = 13.sp, color = White, fontWeight = FontWeight.SemiBold) }
        OutlinedTextField(
            value = key, onValueChange = { key = it }, singleLine = true,
            placeholder = { Text("Paste your API key") },
            colors = bwFieldColors(),
            modifier = Modifier.fillMaxWidth().padding(top = 18.dp),
        )
        Box(
            Modifier.padding(top = 12.dp).fillMaxWidth().height(50.dp).clip(RoundedCornerShape(12.dp))
                .background(if (key.isNotBlank()) White else Dim).clickable(enabled = key.isNotBlank()) { vm.saveFreesoundKey(key) },
            contentAlignment = Alignment.Center,
        ) { Text("Save key", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Bg) }
        Text("The key is stored only on this phone.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 10.dp))
    }
}
