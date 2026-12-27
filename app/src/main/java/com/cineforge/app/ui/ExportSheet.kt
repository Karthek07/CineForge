package com.cineforge.app.ui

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
import com.cineforge.app.ExportQuality

@Composable
fun ExportSheet(vm: EditorViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.export() }
    val startExport = {
        val needsAsk = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsAsk) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.export()
    }
    Box(Modifier.fillMaxSize().background(Color(0xB8000000)).pointerInput(Unit) { detectTapGestures { onDismiss() } }) {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)).background(PanelBg)
                .pointerInput(Unit) { detectTapGestures { } }
                .navigationBarsPadding().padding(horizontal = 22.dp, vertical = 14.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).width(40.dp).height(4.dp).clip(CircleShape).background(Color(0xFF3A3A3A)))
            Spacer(Modifier.height(14.dp))
            when {
                vm.exporting -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Exporting movie", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, color = White)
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
                    Text("Saved to Movies/${BuildConfigInfo.APP_NAME}", fontWeight = FontWeight.Bold, color = White, modifier = Modifier.padding(top = 12.dp))
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            Modifier.clip(RoundedCornerShape(12.dp)).border(1.dp, Color(0xFF3A3A3A), RoundedCornerShape(12.dp))
                                .clickable {
                                    vm.savedUri?.let { uri ->
                                        runCatching {
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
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
                else -> ExportSettings(vm, startExport)
            }
        }
    }
}

@Composable
private fun ExportSettings(vm: EditorViewModel, onExport: () -> Unit) {
    val (w, h) = vm.exportSize()
    Column(Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
        Text("Export movie", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, color = White)
        Spacer(Modifier.height(14.dp))
        InfoRow("Resolution", "$w × $h")
        InfoRow("Frame rate", "${"%.0f".format(vm.exportFps())} fps")
        InfoRow("Processing", if (vm.exportShortSide <= 2160) "16-bit float, no banding" else "8-bit + dither")
        InfoRow("Codec", (if (vm.exportH264) "H.264" else "HEVC (H.265)") + if (vm.anyHdr && vm.keepHdr && (!vm.hdrIsMixed || vm.mixHdr) && !vm.exportH264) " · 10-bit HDR" else "")
        InfoRow("Audio", "${(vm.project?.audio?.size ?: 0) + 1} track${if ((vm.project?.audio?.size ?: 0) > 0) "s mixed" else ""} · AAC")
        InfoRow("Length · size", "${fmtTime(vm.durationMs)} · ~${vm.estimatedSizeMb()} MB")
        Text("Resolution", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1080 to "1080p", 1440 to "2K", 2160 to "4K", 4320 to "8K").forEach { (v, l) ->
                Pill(l, vm.exportShortSide == v) { vm.exportShortSide = v }
            }
        }
        Text("Frame rate", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 14.dp, bottom = 8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "As shot", 24 to "24 film", 25 to "25", 30 to "30", 60 to "60").forEach { (v, l) ->
                Pill(l, vm.exportFpsChoice == v) { vm.exportFpsChoice = v }
            }
        }
        Text("Codec", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 14.dp, bottom = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("HEVC · best quality", !vm.exportH264) { vm.exportH264 = false }
            Pill("H.264 · plays everywhere", vm.exportH264) { vm.exportH264 = true }
        }
        Text("Quality", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 14.dp, bottom = 8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ExportQuality.entries.forEach { q ->
                Pill(if (vm.quality == q) "${q.label} · ${vm.estimatedBitrate() / 1_000_000} Mbps" else q.label, vm.quality == q) { vm.quality = q }
            }
        }
        if (vm.anyHdr && !vm.exportH264) {
            Spacer(Modifier.height(14.dp))
            SwitchRow("Keep HDR (10-bit)", "Off = standard video, best for sharing", vm.keepHdr) { vm.keepHdr = it }
            if (vm.hdrIsMixed && vm.keepHdr) SwitchRow("HDR with standard clips (beta)", "Your film mixes HDR with standard clips or photos. On = still HDR. Off = standard video", vm.mixHdr) { vm.mixHdr = it }
        }
        if (vm.exportShortSide >= 4320) {
            Text("8K needs a phone that can encode 8K (S25 Ultra can). Exports take longer.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(18.dp))
        Box(
            Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(14.dp)).background(White).clickable(onClick = onExport),
            contentAlignment = Alignment.Center,
        ) { Text(if (vm.exporting) "Add to export queue" else "Export video", fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = Bg) }
        if (vm.quality == ExportQuality.MASTER) Text("Master: very high bitrate for archiving and big screens. Large files.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, fontSize = 13.sp, color = Muted)
        Spacer(Modifier.weight(1f))
        Text(value, fontSize = 13.sp, color = White)
    }
}
