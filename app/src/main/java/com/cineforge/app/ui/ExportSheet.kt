package com.cineforge.app.ui

import com.cineforge.app.safeIn
import com.cineforge.app.BuildConfigInfo
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.cineforge.app.EditorViewModel

@Composable
fun ExportSheet(vm: EditorViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.export() }
    val startExport = {
        val needsAsk = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsAsk) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.export()
    }
    // A screen of its own: the picture, then every choice in full size.
    Column(
        Modifier.fillMaxSize().background(Bg).pointerInput(Unit) { detectTapGestures { } }
            .statusBarsPadding().navigationBarsPadding(),
    ) {
        Box(Modifier.padding(start = 10.dp, top = 6.dp).size(48.dp).clip(CircleShape).clickable { vm.saveExportChoices(); onDismiss() }, contentAlignment = Alignment.Center) {
            GlyphIcon(Glyph.CLOSE, Modifier.size(24.dp))
        }
        if (vm.exporting || vm.savedUri != null) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Picture(vm, 190)
            Spacer(Modifier.height(26.dp))
        when {
            vm.exporting -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Exporting", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, color = White)
                Spacer(Modifier.height(22.dp))
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        progress = { vm.exportProgress / 100f }, modifier = Modifier.size(116.dp),
                        color = White, trackColor = ChipBg, strokeWidth = 6.dp,
                    )
                    Text("${vm.exportProgress}%", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = White)
                }
                Spacer(Modifier.height(16.dp))
                Text("You can keep editing or leave the app. It keeps exporting with a notification.", fontSize = 12.sp, color = Muted)
                if (vm.exportQueue.isNotEmpty()) Text("${vm.exportQueue.size} more in the queue", fontSize = 12.sp, color = White, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(14.dp))
                Box(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(White)
                        .clickable { onDismiss() }.padding(horizontal = 22.dp, vertical = 10.dp),
                ) { Text("Keep editing", color = Bg, fontWeight = FontWeight.Bold) }
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.clip(RoundedCornerShape(12.dp)).border(1.dp, Color(0xFF3A3A3A), RoundedCornerShape(12.dp))
                        .clickable { vm.cancelExport() }.padding(horizontal = 22.dp, vertical = 10.dp),
                ) { Text("Cancel", color = White) }
                Spacer(Modifier.height(10.dp))
            }
            vm.savedUri != null -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(White), contentAlignment = Alignment.Center) {
                    GlyphIcon(Glyph.CHECK, Modifier.size(30.dp), color = Bg, strokeWidth = 2.6f)
                }
                Text("Saved to ${if (vm.savedAudio) "Music" else "Movies"}/${BuildConfigInfo.APP_NAME}", fontWeight = FontWeight.Bold, color = White, modifier = Modifier.padding(top = 12.dp))
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier.clip(RoundedCornerShape(12.dp)).border(1.dp, Color(0xFF3A3A3A), RoundedCornerShape(12.dp))
                            .clickable {
                                vm.savedUri?.let { uri ->
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW).setDataAndType(uri, if (vm.savedAudio) "audio/mp4" else "video/mp4")
                                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                        )
                                    }
                                }
                            }.padding(horizontal = 24.dp, vertical = 12.dp),
                    ) { Text("Play", color = White, fontWeight = FontWeight.SemiBold) }
                    Box(
                        Modifier.clip(RoundedCornerShape(12.dp)).background(White)
                            .clickable { vm.clearSaved(); onDismiss() }.padding(horizontal = 24.dp, vertical = 12.dp),
                    ) { Text("Done", color = Bg, fontWeight = FontWeight.Bold) }
                }
                Spacer(Modifier.height(10.dp))
            }
            }
            Spacer(Modifier.height(30.dp))
        } else ExportSettings(vm, startExport)
    }
}

/** The film's picture, in its own shape. */
@Composable
private fun Picture(vm: EditorViewModel, most: Int) {
    val p = vm.project ?: return
    val c = p.clips.firstOrNull()
    val pic = c?.let { vm.thumbs[it.uri]?.let { l -> l.getOrNull(l.size / 2) } } ?: vm.projectThumbs[p.id]
    val r = com.cineforge.app.model.Project.aspectRatio(p.aspect)
    val h = minOf(most.toFloat(), 340f / r)
    Box(Modifier.size((h * r).dp, h.dp).clip(RoundedCornerShape(4.dp)).background(ChipBg)) {
        if (pic != null) androidx.compose.foundation.Image(pic, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

private fun sizeName(short: Int) = when (short) { 720 -> "720p"; 1080 -> "1080p"; 1440 -> "2K"; 1520 -> "2.7K"; 2160 -> "4K"; 4320 -> "8K"; else -> "${short}p" }
private fun fpsName(f: Float) = if (kotlin.math.abs(f - Math.round(f)) < 0.01f) "${Math.round(f)}" else "%.2f".format(java.util.Locale.US, f)

@Composable
private fun ExportSettings(vm: EditorViewModel, onExport: () -> Unit) {
    val sizes = listOf(720, 1080, 1440, 1520, 2160, 4320)
    val rates = listOf(24, 25, 30, 50, 60) + if (vm.filmedFps() > 100f) listOf(120) else emptyList()
    val sound = vm.exportAudioOnly
    var typing by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().panelScroll(Bg, 18, 0).padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(6.dp))
            Picture(vm, 150)
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Title("Export setting")
                    Text(if (sound) "Sound only (M4A)" else "${sizeName(vm.outShort())} / ${fpsName(vm.exportFps())}fps", fontSize = 14.sp, color = Muted, modifier = Modifier.padding(top = 6.dp))
                }
                Row(Modifier.clip(RoundedCornerShape(12.dp)).background(ChipBg).padding(3.dp)) {
                    listOf(true to "Auto", false to "Manual").forEach { (a, n) ->
                        val on = vm.exportAuto == a
                        Text(n, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = if (on) Bg else White, modifier = Modifier.clip(RoundedCornerShape(9.dp)).background(if (on) White else Color.Transparent)
                            .clickable {
                                // Manual starts from what Auto had chosen.
                                if (!a && vm.exportAuto) { vm.exportShortSide = vm.outShort(); vm.exportFpsChoice = vm.exportFps().let { f -> rates.minByOrNull { kotlin.math.abs(it - f) } ?: 30 }; vm.exportMbps = 0f }
                                vm.exportAuto = a
                            }.padding(horizontal = 15.dp, vertical = 9.dp))
                    }
                }
            }
            if (vm.exportAuto && !sound) Text("Same size and frame rate as your video.", fontSize = 12.sp, color = Muted, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Title("Export audio only") }
                Toggle(sound) { vm.exportAudioOnly = it }
            }
            if (!sound && !vm.exportAuto) {
                Spacer(Modifier.height(16.dp))
                Box(Modifier.fillMaxWidth()) { Title("Resolution") }
                Steps(sizes.map { sizeName(it) }, sizes.indexOf(vm.exportShortSide).let { if (it < 0) 4 else it }) { vm.exportShortSide = sizes[it] }
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Title("FPS") }
                    Text("Your video: ${fpsName(vm.filmedFps())}", fontSize = 12.sp, color = Muted)
                }
                val now = vm.exportFps()
                Steps(rates.map { "$it" }, rates.indices.minByOrNull { kotlin.math.abs(rates[it] - now) } ?: 2) { vm.exportFpsChoice = rates[it] }
                if (vm.project?.cine24 == true) Text("True 24p film motion is on, so this film is 24 fps.", fontSize = 12.sp, color = Muted, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                else if (vm.fpsChanges()) Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Smooth motion", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = White)
                        Text(if (vm.exportSmooth) "Makes the missing frames. Takes longer." else "Off: repeats or skips frames.", fontSize = 12.sp, color = Muted)
                    }
                    Toggle(vm.exportSmooth) { vm.exportSmooth = it }
                }
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Title("Average bitrate (Mbps)") }
                    Box(Modifier.clip(RoundedCornerShape(8.dp)).background(ChipBg).clickable { typing = true }.widthIn(min = 72.dp).padding(horizontal = 14.dp, vertical = 9.dp), contentAlignment = Alignment.Center) {
                        Text("%.1f".format(java.util.Locale.US, vm.mbps()), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = White)
                    }
                }
                // Finer steps at the low end, where they matter.
                val top = com.cineforge.app.MAX_MBPS
                Slide(kotlin.math.sqrt((vm.mbps() - 1f) / (top - 1f))) { f -> vm.exportMbps = Math.round(1f + f * f * (top - 1f)).toFloat() }
                Row(Modifier.fillMaxWidth()) {
                    Text("1 Mbps", fontSize = 12.sp, color = Muted); Spacer(Modifier.weight(1f))
                    val rec = vm.recommendedMbps()
                    Text(if (vm.exportMbps <= 0f || vm.exportMbps == rec) "Recommended" else "Use recommended: ${rec.toInt()}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (vm.exportMbps <= 0f || vm.exportMbps == rec) Muted else White,
                        modifier = Modifier.clickable { vm.exportMbps = 0f })
                    Spacer(Modifier.weight(1f)); Text("${top.toInt()} Mbps", fontSize = 12.sp, color = Muted)
                }
                Spacer(Modifier.height(26.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Title("Plays on old devices")
                        Text(if (vm.exportH264) "H.264" else "Off: HEVC, better quality", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
                    }
                    Toggle(vm.exportH264) { vm.exportH264 = it }
                }
            }
            if (!sound && vm.anyHdr && !(vm.exportH264 && !vm.exportAuto)) {
                Spacer(Modifier.height(24.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Title("Keep HDR"); Text("Off = standard video, best for sharing", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 4.dp)) }
                    Toggle(vm.keepHdr) { vm.keepHdr = it }
                }
                if (vm.hdrIsMixed && vm.keepHdr) Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Title("HDR with standard clips (beta)"); Text("Your film mixes both. Off = standard video", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 4.dp)) }
                    Toggle(vm.mixHdr) { vm.mixHdr = it }
                }
            }
            if (!sound && vm.outShort() >= 4320) Text("8K needs a phone that can record 8K, and takes much longer.", fontSize = 12.sp, color = Muted, modifier = Modifier.fillMaxWidth().padding(top = 14.dp))
            Spacer(Modifier.height(24.dp))
        }
        Column(Modifier.padding(horizontal = 32.dp)) {
            Row(Modifier.padding(top = 10.dp, bottom = 14.dp)) {
                Text("Estimated file size", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = White)
                val mb = vm.estimatedMb()
                Text(if (mb >= 1000f) "%.2f GB".format(java.util.Locale.US, mb / 1000f) else "%.1f MB".format(java.util.Locale.US, mb), fontSize = 14.sp, color = Muted, modifier = Modifier.padding(start = 10.dp))
            }
            Box(Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(12.dp)).background(White).clickable(onClick = onExport), contentAlignment = Alignment.Center) {
                Text("Export", fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, color = Bg)
            }
            Spacer(Modifier.height(14.dp))
        }
    }
    if (typing) Number(vm.mbps(), onDismiss = { typing = false }) { vm.exportMbps = it; typing = false }
}

@Composable
private fun Title(t: String) = Text(t, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold, color = White)

@Composable
private fun Toggle(on: Boolean, set: (Boolean) -> Unit) = androidx.compose.material3.Switch(
    on, set, colors = androidx.compose.material3.SwitchDefaults.colors(
        checkedThumbColor = Bg, checkedTrackColor = White, uncheckedThumbColor = White, uncheckedTrackColor = Bg, uncheckedBorderColor = White,
    ),
)

/** A line with a white knob; [at] 0..1. */
@Composable
private fun Slide(at: Float, stops: Int = 0, set: (Float) -> Unit) {
    val now by rememberUpdatedState(set)
    androidx.compose.foundation.Canvas(
        Modifier.fillMaxWidth().height(44.dp).pointerInput(Unit) {
            val k = 9.dp.toPx()
            fun f(x: Float) = ((x - k) / (size.width - 2 * k)).coerceIn(0f, 1f)
            detectTapGestures { now(f(it.x)) }
        }.pointerInput(Unit) {
            val k = 9.dp.toPx()
            detectHorizontalDragGestures { ch, _ -> ch.consume(); now(((ch.position.x - k) / (size.width - 2 * k)).coerceIn(0f, 1f)) }
        },
    ) {
        val k = 9.dp.toPx(); val y = size.height / 2; val x = k + at.coerceIn(0f, 1f) * (size.width - 2 * k); val w = 3.dp.toPx()
        drawLine(Color(0xFF2C2C2C), androidx.compose.ui.geometry.Offset(k, y), androidx.compose.ui.geometry.Offset(size.width - k, y), w, androidx.compose.ui.graphics.StrokeCap.Round)
        for (n in 0 until stops) drawCircle(Color(0xFF5A5A5A), 2.5.dp.toPx(), androidx.compose.ui.geometry.Offset(k + n * (size.width - 2 * k) / (stops - 1), y))
        drawLine(White, androidx.compose.ui.geometry.Offset(k, y), androidx.compose.ui.geometry.Offset(x, y), w, androidx.compose.ui.graphics.StrokeCap.Round)
        drawCircle(White, k, androidx.compose.ui.geometry.Offset(x, y))
    }
}

/** A slider with fixed stops and their names under it; the names can be tapped too. */
@Composable
private fun Steps(names: List<String>, at: Int, set: (Int) -> Unit) {
    val n = names.size
    val pick by rememberUpdatedState(set)
    Slide(at.toFloat() / (n - 1), n) { pick(Math.round(it * (n - 1))) }
    androidx.compose.ui.layout.Layout(content = {
        names.forEachIndexed { i, s ->
            Text(s, fontSize = 13.sp, maxLines = 1, softWrap = false, fontWeight = if (i == at) FontWeight.Bold else FontWeight.Normal, color = if (i == at) White else Muted, modifier = Modifier.clickable { pick(i) }.padding(vertical = 4.dp))
        }
    }, modifier = Modifier.fillMaxWidth()) { ms, c ->
        val ps = ms.map { it.measure(androidx.compose.ui.unit.Constraints()) }
        val k = 9.dp.toPx(); val w = c.maxWidth
        layout(w, ps.maxOf { it.height }) {
            ps.forEachIndexed { i, p -> p.place((k + i * (w - 2 * k) / (n - 1) - p.width / 2f).toInt().safeIn(0, (w - p.width).coerceAtLeast(0)), 0) }
        }
    }
}

@Composable
private fun Number(now: Float, onDismiss: () -> Unit, set: (Float) -> Unit) {
    var t by remember { mutableStateOf("%.0f".format(java.util.Locale.US, now)) }
    val v = t.replace(',', '.').toFloatOrNull()
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss, containerColor = PanelBg,
        title = { Text("Bitrate in Mbps", color = White, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            androidx.compose.material3.OutlinedTextField(
                t, { t = it.take(5) }, singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                supportingText = { Text("1 to ${com.cineforge.app.MAX_MBPS.toInt()}", color = Muted) },
                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(focusedTextColor = White, unfocusedTextColor = White, focusedBorderColor = White, cursorColor = White),
            )
        },
        confirmButton = { Text("OK", color = if (v != null) White else Muted, fontWeight = FontWeight.Bold, modifier = Modifier.clickable(enabled = v != null) { set(v!!.coerceIn(1f, com.cineforge.app.MAX_MBPS)) }.padding(12.dp)) },
        dismissButton = { Text("Cancel", color = Muted, modifier = Modifier.clickable(onClick = onDismiss).padding(12.dp)) },
    )
}
