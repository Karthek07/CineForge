package com.cineforge.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** AI shot finder: search the footage by what's in it. */
@Composable
fun ShotFinderPanel(vm: EditorViewModel) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { vm.indexShots() }
    var q by remember { mutableStateOf("") }
    val idx = vm.shotIndex
    val names = vm.project?.clips?.associate { it.uri to it.name } ?: emptyMap()
    // Most common things in your footage, as quick searches.
    val top = remember(idx) {
        idx.values.flatten().flatMap { it.labels.keys }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(14).map { it.key }
    }
    val hits = remember(idx, q) {
        val t = q.trim().lowercase()
        if (t.isEmpty()) emptyList() else idx.flatMap { (uri, ms) ->
            ms.mapNotNull { m ->
                val score = if (t == "people" || t == "person" || t == "face") (if (m.faces > 0) 1f else 0f)
                    else m.labels.entries.filter { it.key.contains(t) }.maxOfOrNull { it.value } ?: 0f
                if (score > 0f) Triple(uri, m, score) else null
            }
        }.sortedByDescending { it.third }.distinctBy { it.first + (it.second.ms / 4000) }.take(24)
    }
    Column(Modifier.fillMaxSize().padding(top = 6.dp)) {
        OutlinedTextField(value = q, onValueChange = { q = it }, placeholder = { Text("Search: beach, car, sunset, dog, people…", fontSize = 13.sp) },
            singleLine = true, colors = bwFieldColors(), modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp))
        if (vm.visionBusy != null) Text(vm.visionBusy!!, fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 6.dp))
        if (top.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("people", q == "people") { q = "people" }
            top.forEach { l -> Pill(l, q == l) { q = l } }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 8.dp)) {
            if (q.isNotBlank() && hits.isEmpty() && vm.visionBusy == null) Text("Nothing like that found in this project's clips.", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(20.dp))
            hits.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (uri, m, _) ->
                        val thumb by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, uri, m.ms) {
                            value = withContext(Dispatchers.IO) {
                                runCatching {
                                    val r = com.cineforge.app.engine.SafeRetriever()
                                    try { r.setDataSource(ctx, android.net.Uri.parse(uri)); r.getScaledFrameAtTime(m.ms * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 180)?.asImageBitmap() }
                                    finally { runCatching { r.release() } }
                                }.getOrNull()
                            }
                        }
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1A1A1A)).clickable { vm.addMoment(uri, m.ms) }) {
                            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) { thumb?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
                            Text("${names[uri]?.take(12) ?: "clip"} · ${m.ms / 60000}:${"%02d".format((m.ms / 1000) % 60)}", fontSize = 9.sp, color = Muted, maxLines = 1,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (hits.isNotEmpty()) Text("Tap a moment to add 3 seconds of it after the clip at the playhead.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 4.dp, bottom = 12.dp))
        }
    }
}

/** Smart reframe: change the frame shape, subjects stay in frame. */
@Composable
fun SmartReframePanel(vm: EditorViewModel) {
    val cur = vm.project?.aspect
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Text("Pick a new frame shape. AI finds the faces (or the main subject) in every shot and moves the frame to follow them smoothly, like a camera operator.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("2.39 film" to com.cineforge.app.model.Project.ASPECT_239, "16:9" to com.cineforge.app.model.Project.ASPECT_16_9,
                "4:5" to com.cineforge.app.model.Project.ASPECT_4_5, "1:1" to com.cineforge.app.model.Project.ASPECT_1_1,
                "9:16" to com.cineforge.app.model.Project.ASPECT_9_16).forEach { (n, a) ->
                Pill(n, cur == a) { if (vm.visionBusy == null) vm.smartReframe(a) }
            }
        }
        Text(vm.visionBusy ?: "Takes a few seconds per clip. Fine-tune any shot afterwards in Keyframes → Graph (Position X / Y).",
            fontSize = 11.sp, color = if (vm.visionBusy != null) White else Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp))
    }
}
