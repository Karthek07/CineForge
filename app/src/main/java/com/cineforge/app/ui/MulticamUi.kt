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
import kotlin.math.roundToInt

/** Atmosphere: rain, snow, dust, embers, fog, light leaks, day-for-night. */
@Composable
fun AtmospherePanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        Text(if (vm.gradeClip != null) "Applies to the selected clip." else "Applies to all clips (select a clip to change only that one).",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoneGrade(vm, p.rain == 0f && p.snow == 0f && p.fog == 0f && p.dust == 0f && p.embers == 0f && p.leak == 0f && p.lutId != "cine.dayfornight") { val dfn = it.lutId == "cine.dayfornight"; it.copy(rain = 0f, snow = 0f, fog = 0f, dust = 0f, embers = 0f, leak = 0f, lutId = if (dfn) null else it.lutId, exposure = if (dfn) 0f else it.exposure, highlights = if (dfn) 0f else it.highlights, temperature = if (dfn) 0f else it.temperature, saturation = if (dfn) 0f else it.saturation, contrast = if (dfn) 0f else it.contrast) }
            Pill("Day for night", p.lutId == "cine.dayfornight") {
                vm.update(vm.params.copy(lutId = "cine.dayfornight", lutAmount = 1f, exposure = -1.2f, highlights = -0.4f, temperature = -0.35f,
                    saturation = -0.35f, contrast = 0.1f))
            }
            Pill("Storm", false) { vm.update(vm.params.copy(rain = 0.85f, fog = 0.35f, exposure = vm.params.exposure - 0.4f, saturation = -0.25f, temperature = -0.15f)) }
            Pill("Blizzard", false) { vm.update(vm.params.copy(snow = 1f, fog = 0.5f, temperature = -0.2f)) }
            Pill("Battlefield", false) { vm.update(vm.params.copy(embers = 0.7f, dust = 0.5f, fog = 0.3f, temperature = 0.15f)) }
        }
        listOf<Triple<String, Float, (Float) -> com.cineforge.app.engine.GradeParams>>(
            Triple("Rain", p.rain) { v -> vm.params.copy(rain = v) },
            Triple("Snow", p.snow) { v -> vm.params.copy(snow = v) },
            Triple("Fog", p.fog) { v -> vm.params.copy(fog = v) },
            Triple("Dust in the light", p.dust) { v -> vm.params.copy(dust = v) },
            Triple("Embers", p.embers) { v -> vm.params.copy(embers = v) },
            Triple("Light leaks", p.leak) { v -> vm.params.copy(leak = v) },
        ).forEach { (n, v, set) ->
            ValueSlider(n, "${(v * 100).roundToInt()}", v, 0f..1f, default = 0f) { vm.update(set(it)) }
        }
        Text("Animated and generated on the GPU in full resolution, so it looks the same in 4K export. The grade sits on top, like real weather.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp))
    }
}

/** Multicam: set up (sync by sound) or switch angles. */
@Composable
fun MulticamPanel(vm: EditorViewModel) {
    val p = vm.project ?: return
    if (p.multicam.isEmpty()) {
        val sources = p.clips.filter { !it.isImage }.distinctBy { it.uri }
        var chosen by remember { mutableStateOf(sources.map { it.uri }.toSet()) }
        var audio by remember { mutableStateOf(sources.firstOrNull { it.hasAudio }?.uri ?: sources.firstOrNull()?.uri) }
        Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
            Text("Add every camera's full recording to the timeline first (phone, DJI, Blackmagic…). The app lines them up by their sound, then you cut between angles like a TV director.",
                fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
            if (sources.size < 2) Text("Add at least two recordings of the same moment.", fontSize = 12.sp, color = White, modifier = Modifier.padding(20.dp))
            sources.forEachIndexed { i, c ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pill(if (c.uri in chosen) "✓ Cam ${i + 1}" else "Cam ${i + 1}", c.uri in chosen) {
                        chosen = if (c.uri in chosen) chosen - c.uri else chosen + c.uri
                    }
                    Text(c.name, fontSize = 12.sp, color = White, maxLines = 1, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
                    if (c.hasAudio) Pill("Sound", audio == c.uri) { audio = c.uri }
                }
            }
            Text("\"Sound\" = the camera whose audio the film uses (the best microphone).", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 6.dp))
            Row(Modifier.padding(start = 18.dp, top = 12.dp)) {
                Pill(vm.mcBusy ?: "Sync & create multicam", false) {
                    val a = audio
                    if (vm.mcBusy == null && a != null) vm.createMulticam(sources.map { it.uri }.filter { it in chosen }, a)
                }
            }
        }
        return
    }
    val ctx = LocalContext.current
    val cur = vm.angleAtPlayhead()
    val tick = vm.positionMs / 400
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        Text(if (vm.pendingCutCount > 0) "${vm.pendingCutCount} cut${if (vm.pendingCutCount > 1) "s" else ""} recorded: they appear when you stop."
            else "Tap an angle to cut to it at the playhead. While playing, tap along like a live director; the cuts land when you stop.",
            fontSize = 11.sp, color = if (vm.pendingCutCount > 0) White else Muted, modifier = Modifier.padding(horizontal = 20.dp))
        val rows = p.multicam.withIndex().chunked(2)
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (k, a) ->
                    val local = vm.positionMs - a.offsetMs
                    val has = local >= 0 && local < a.durationMs
                    val thumb by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, a.uri, if (vm.isPlaying) -1L else tick) {
                        if (vm.isPlaying && value != null) return@produceState
                        value = if (!has) null else withContext(Dispatchers.IO) {
                            runCatching {
                                val r = com.cineforge.app.engine.SafeRetriever()
                                try { r.setDataSource(ctx, android.net.Uri.parse(a.uri)); r.getScaledFrameAtTime(local * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 180)?.asImageBitmap() }
                                finally { runCatching { r.release() } }
                            }.getOrNull()
                        }
                    }
                    Box(Modifier.weight(1f).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1A1A1A))
                        .border(if (k == cur) 3.dp else 1.dp, if (k == cur) White else Color(0x33FFFFFF), RoundedCornerShape(8.dp))
                        .clickable(enabled = has) { vm.cutToAngle(k) }) {
                        thumb?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        if (!has) Text("No footage here", fontSize = 10.sp, color = Muted, modifier = Modifier.align(Alignment.Center))
                        Text("${k + 1}  ${a.name}", fontSize = 10.sp, color = White, fontWeight = FontWeight.Bold, maxLines = 1,
                            modifier = Modifier.align(Alignment.BottomStart).background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        Text("The film's sound stays continuous from your sound camera; picture cuts never cause audio jumps.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp))
    }
}

/** Sky replacement. */
@Composable
fun SkyPanel(vm: EditorViewModel) {
    val p = vm.params
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) vm.setSkyImage(u)
    }
    val onPickPhoto = { picker.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        Text("AI finds the sky in every frame and swaps it. The scene below takes a little of the new sky's light.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoneGrade(vm) { it.copy(skyType = 0) }
            listOf("Golden hour" to 1, "Clear blue" to 2, "Storm" to 3, "Night" to 4, "Pink dusk" to 5).forEach { (n, k) ->
                Pill(n, p.skyType == k) { vm.update(vm.params.copy(skyType = k)) }
            }
            Pill("Your photo…", p.skyType == 6) { onPickPhoto() }
        }
        if (p.skyType > 0) {
            ValueSlider("Amount", "${(p.skyAmt * 100).roundToInt()}", p.skyAmt, 0f..1f, default = 1f) { vm.update(vm.params.copy(skyAmt = it)) }
            ValueSlider("Scene relight", "${(p.skyRelight * 100).roundToInt()}", p.skyRelight, 0f..1f, default = 0.35f) { vm.update(vm.params.copy(skyRelight = it)) }
        }
        Text("Works best with a clear sky edge (horizon, buildings, trees). The new sky stays still while clouds drift, so it suits locked-off and slow shots best.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp))
    }
}

/** Depth (AI): 2.5D moves, dolly zoom, rack focus, depth fog. */
@Composable
fun DepthPanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        if (!vm.depthAvailable) {
            Text("The depth AI model isn't in this build.", fontSize = 12.sp, color = White, modifier = Modifier.padding(20.dp))
            return@Column
        }
        Text("An AI depth map of every frame (what's near, what's far) drives real camera tricks.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Text("Moves (on the clip at the playhead)", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NonePill((vm.selectedClip?.let { listOf(it) } ?: vm.project?.clips.orEmpty()).none { c -> listOf("parX", "parY", "dolly").any { c.track(it) != null } }) { vm.depthMove(5) }
            Pill("2.5D slide", false) { vm.depthMove(0) }
            Pill("2.5D rise", false) { vm.depthMove(1) }
            Pill("Vertigo", false) { vm.depthMove(2) }
            Pill("Reverse vertigo", false) { vm.depthMove(3) }
            Pill("Rack focus", false) { vm.depthMove(4) }
        }
        Text("2.5D: near things move more than far ones, like a real camera move. Vertigo: the background grows while your subject keeps its size (the Jaws / Vertigo shot).",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp))
        ValueSlider("Depth fog", "${(p.depthFog * 100).roundToInt()}", p.depthFog, 0f..1f, default = 0f) { vm.update(vm.params.copy(depthFog = it)) }
        ValueSlider("Depth blur", "${(p.depthBlur * 100).roundToInt()}", p.depthBlur, 0f..1f, default = 0f) { vm.update(vm.params.copy(depthBlur = it)) }
        if (p.depthBlur > 0f) ValueSlider("Focus distance", if (p.depthFocus > 0.66f) "near" else if (p.depthFocus > 0.33f) "middle" else "far", p.depthFocus, 0f..1f, default = 0.85f) { vm.update(vm.params.copy(depthFocus = it)) }
        Text("Small amounts look real. The first frames take a moment while the AI computes depth.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp))
    }
}
