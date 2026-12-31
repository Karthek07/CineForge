package com.cineforge.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.MovieSounds
import kotlin.math.roundToInt

/** Templates made from the user's own edits. */
@Composable
fun MyTemplates(vm: EditorViewModel) {
    var using by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(vm.project?.name ?: "") }
    var sure by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(60)) { u -> using?.let { id -> if (u.isNotEmpty()) vm.useTemplate(id, u) }; using = null }
    LaunchedEffect(Unit) { vm.loadMyTemplates() }
    Column(Modifier.padding(top = 10.dp)) {
        if (naming) Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(name, { name = it.take(40) }, singleLine = true, colors = bwFieldColors(), placeholder = { Text("Name") }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp)); Pill("Save", true) { naming = false; vm.saveAsTemplate(name) }
        } else SwipeRow { NonePill(!vm.hasTemplate(true)) { vm.noTemplate(true) }; Pill("Save this edit as a template", true) { name = vm.project?.name ?: ""; naming = true } }
        Small("Keeps the length of every shot, the look, camera moves, titles, music, and the transitions you put in. Tap a template, pick new clips, and you get a new project.")
        Spacer(Modifier.height(10.dp))
        SwipeRow {
            vm.myTemplates.forEach { t ->
                val img = remember(t.id) { runCatching { android.graphics.BitmapFactory.decodeFile(t.thumb.path)?.asImageBitmap() }.getOrNull() }
                Column(Modifier.width(168.dp).clip(RoundedCornerShape(14.dp)).background(ChipBg).clickable { using = t.id; pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }) {
                    Box(Modifier.width(168.dp).height(84.dp).background(Dim)) { if (img != null) androidx.compose.foundation.Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Text(t.name, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 1)
                        Text("${t.shots} shot${if (t.shots == 1) "" else "s"} · ${fmtTime(t.ms)}", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 2.dp))
                        Text(if (sure == t.id) "Tap again to delete" else "Delete", fontSize = 11.sp, color = if (sure == t.id) White else Muted,
                            modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(6.dp)).clickable { if (sure == t.id) { vm.deleteTemplate(t.id); sure = null } else sure = t.id }.padding(vertical = 6.dp, horizontal = 2.dp))
                    }
                }
            }
        }
        if (vm.myTemplates.isEmpty()) Small("No templates of your own yet.")
    }
}

/** Sounds suggested from the picture. */
@Composable
fun MovieSoundPanel(vm: EditorViewModel) {
    val cues = vm.soundCues; val busy = vm.filmBusy
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f, fill = false).panelScroll().padding(top = 8.dp, bottom = 12.dp)) {
            if (cues == null) {
                Small("Watches your film and suggests its sounds: waves for a beach, traffic for a street, footsteps in time with the walk, a whoosh on a fast move.", 4)
                Spacer(Modifier.height(12.dp))
                SwipeRow { NonePill(vm.filmSounds == 0) { if (vm.filmSounds > 0) vm.removeFilmSounds() }; Pill(busy ?: "Watch my film", true) { vm.suggestSounds() } }
                Small(if (vm.freesoundKey.isBlank()) "Made by the app itself. With a free Freesound key (add it in Sounds) you get real recordings instead." else "Real recordings from Freesound. Footsteps are made by the app, so they land on every step.", 10)
                return@Column
            }
            if (cues.isEmpty()) { Small("Nothing clear to hear in these pictures. Add sounds yourself in Music & sound.", 10); return@Column }
            cues.forEach { c ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(if (c.on) ChipBg else Bg).clickable { vm.setCue(c.id) { it.copy(on = !it.on) } }.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(22.dp).clip(CircleShape).background(if (c.on) White else Dim), contentAlignment = Alignment.Center) { if (c.on) GlyphIcon(Glyph.CHECK, Modifier.size(13.dp), color = Bg, strokeWidth = 2.6f) }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(c.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = White)
                        Text("${fmtTime(c.atMs)} · " + if (c.kind == MovieSounds.Kind.STEPS) "${c.times.size} steps" else if (c.kind == MovieSounds.Kind.BED) "${(c.lenMs / 1000f).roundToInt()} s" else "one hit", fontSize = 11.sp, color = Muted)
                    }
                    if (c.kind != MovieSounds.Kind.STEPS && vm.freesoundKey.isNotBlank()) Text("Other", fontSize = 12.sp, color = Muted, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { val n = c.copy(pick = c.pick + 1); vm.setCue(c.id) { n }; vm.playCue(n) }.padding(horizontal = 10.dp, vertical = 10.dp))
                    Box(Modifier.size(40.dp).clip(CircleShape).clickable { vm.playCue(c) }, contentAlignment = Alignment.Center) { GlyphIcon(if (vm.cuePlaying == c.id) Glyph.PAUSE else Glyph.PLAY, Modifier.size(18.dp)) }
                }
            }
        }
        if (cues?.isNotEmpty() == true) Row(Modifier.padding(top = 4.dp, bottom = 8.dp)) { SwipeRow {
            NonePill(vm.filmSounds == 0) { if (vm.filmSounds > 0) vm.removeFilmSounds() }
            Pill(busy ?: "Add ${cues.count { it.on }} sound${if (cues.count { it.on } == 1) "" else "s"}", true) { vm.addCues() }
            Pill("Watch again", false) { vm.suggestSounds() }
        } }
    }
}
