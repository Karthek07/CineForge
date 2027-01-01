package com.cineforge.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.BuildConfigInfo
import com.cineforge.app.EditorViewModel
import com.cineforge.app.access.Access
import com.cineforge.app.model.Project
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(vm: EditorViewModel) {
    var aspect by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Project?>(null) }
    var deleting by remember { mutableStateOf<Project?>(null) }
    var showGallery by remember { mutableStateOf(false) }
    var showPeople by remember { mutableStateOf(false) }
    var showMemories by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris ->
        if (uris.isNotEmpty()) vm.createProject(uris, aspect)
    }
    val systemPicker = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
    val newProject = { showGallery = true }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.createPhotoProject(uri)
    }

    // Backup: what to include, then where to put it (null ids = every project).
    var backupAsk by remember { mutableStateOf<Pair<List<String>?, String>?>(null) }
    var backupMedia by remember { mutableStateOf(true) }
    var backupIds by remember { mutableStateOf<List<String>?>(null) }
    val backupTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { u ->
        if (u != null) vm.backup(u, backupIds, backupMedia)
    }
    val restoreFrom = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) vm.restoreBackup(u) }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize().background(Bg).systemBarsPadding(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(span = { GridItemSpan(2) }) {
            Column {
                Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(BuildConfigInfo.APP_NAME.uppercase(), fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 4.sp, color = White)
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier.size(40.dp).clip(CircleShape).background(PanelBg).clickable { showSettings = true },
                        contentAlignment = Alignment.Center,
                    ) { GlyphIcon(Glyph.SETTINGS, Modifier.size(20.dp)) }
                }
                vm.message?.let { msg ->
                    Text(msg, fontSize = 12.sp, color = White, modifier = Modifier.padding(top = 10.dp).fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp)).background(PanelBg).clickable { vm.clearMessage() }.padding(12.dp))
                }
                RequestCard(Modifier.padding(top = 14.dp)) { showPeople = true }
                UpdateCard(Modifier.padding(top = 14.dp)) { !vm.exporting && vm.backupBusy == null }
                Column(
                    Modifier.padding(top = 16.dp).fillMaxWidth().height(120.dp).clip(RoundedCornerShape(18.dp)).background(White)
                        .clickable(onClick = newProject),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(Bg), contentAlignment = Alignment.Center) {
                        GlyphIcon(Glyph.ADD, Modifier.size(22.dp), strokeWidth = 2.4f)
                    }
                    Text("New project", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Bg, modifier = Modifier.padding(top = 10.dp))
                }
                // Photo editing: its own section, every image format the phone can read (incl. RAW DNG, HEIC, AVIF).
                Row(
                    Modifier.padding(top = 10.dp).fillMaxWidth().height(64.dp).clip(RoundedCornerShape(18.dp)).background(PanelBg)
                        .border(0.5.dp, Color(0xFF2C2C2C), RoundedCornerShape(18.dp))
                        .clickable { photoPicker.launch(arrayOf("image/*", "application/octet-stream", "application/photoshop", "application/x-photoshop")) }.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(38.dp).clip(CircleShape).background(ChipBg), contentAlignment = Alignment.Center) {
                        GlyphIcon(Glyph.FILTERS, Modifier.size(19.dp))
                    }
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Text("Edit a photo", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = White)
                        Text("Film looks & full grading · JPEG, HEIC, RAW, PNG, WebP, AVIF", fontSize = 11.sp, color = Muted, maxLines = 1)
                    }
                    GlyphIcon(Glyph.RIGHT, Modifier.size(16.dp), color = Muted)
                }
                // Memories: one video of you, and your photos and videos play around it.
                Row(
                    Modifier.padding(top = 10.dp).fillMaxWidth().height(64.dp).clip(RoundedCornerShape(18.dp)).background(PanelBg)
                        .border(0.5.dp, Color(0xFF2C2C2C), RoundedCornerShape(18.dp))
                        .clickable { vm.clearMessage(); showMemories = true }.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(38.dp).clip(CircleShape).background(ChipBg), contentAlignment = Alignment.Center) {
                        GlyphIcon(Glyph.LAYERS, Modifier.size(19.dp))
                    }
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Text("Memories", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = White)
                        Text("Your photos and videos around you", fontSize = 11.sp, color = Muted, maxLines = 1)
                    }
                    GlyphIcon(Glyph.RIGHT, Modifier.size(16.dp), color = Muted)
                }
                Row(
                    Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val cardW = Modifier.width(84.dp)
                    AspectCard("Original", "", aspect, cardW) { aspect = it }
                    AspectCard("Movie 16:9", Project.ASPECT_16_9, aspect, cardW) { aspect = it }
                    AspectCard("Reel 9:16", Project.ASPECT_9_16, aspect, cardW) { aspect = it }
                    AspectCard("Cinema 2.39", Project.ASPECT_239, aspect, cardW) { aspect = it }
                    AspectCard("Square 1:1", Project.ASPECT_1_1, aspect, cardW) { aspect = it }
                    AspectCard("Classic 4:3", Project.ASPECT_4_3, aspect, cardW) { aspect = it }
                    AspectCard("Portrait 3:4", Project.ASPECT_3_4, aspect, cardW) { aspect = it }
                    AspectCard("Feed 4:5", Project.ASPECT_4_5, aspect, cardW) { aspect = it }
                }
                Row(Modifier.padding(top = 26.dp), verticalAlignment = Alignment.Bottom) {
                    Text("Projects", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = White)
                    Text("  ${vm.projects.size}", fontSize = 13.sp, color = Muted)
                }
                if (vm.projects.isEmpty()) {
                    Text(
                        "Your projects appear here and save automatically, even if the app is closed.",
                        fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 10.dp),
                    )
                }
            }
        }
        items(vm.projects, key = { it.id }) { p ->
            ProjectCard(
                p, vm,
                onOpen = { vm.openProject(p.id) },
                onRename = { renaming = p },
                onDuplicate = { vm.duplicateProject(p.id) },
                onDelete = { deleting = p },
                onBackup = { backupAsk = listOf(p.id) to p.name },
            )
        }
    }

    renaming?.let { p ->
        RenameDialog(p.name, onDismiss = { renaming = null }) { name ->
            vm.renameProject(p.id, name)
            renaming = null
        }
    }
    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = PanelBg,
            title = { Text("Delete “${p.name}”?", color = White) },
            text = { Text("The project is removed from Amarudu. Your original videos stay in your gallery.", color = Muted) },
            confirmButton = { TextButton(onClick = { vm.deleteProject(p.id); deleting = null }) { Text("Delete", color = White) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel", color = Muted) } },
        )
    }
    if (showPeople) PeopleScreen { showPeople = false }
    if (showSettings) SettingsDialog(vm, onPeople = { showSettings = false; showPeople = true }, onBackup = { showSettings = false; backupAsk = null to "All projects" },
        onRestore = { showSettings = false; restoreFrom.launch(arrayOf("application/zip", "application/octet-stream")) }) { showSettings = false }
    backupAsk?.let { (ids, label) ->
        fun go(media: Boolean) {
            backupIds = ids; backupMedia = media; backupAsk = null
            val name = label.replace(Regex("[^\\p{L}0-9 _-]"), "").trim().ifEmpty { "Project" }.replace(' ', '_')
            backupTo.launch("Amarudu_backup_${name}_${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.zip")
        }
        AlertDialog(
            onDismissRequest = { backupAsk = null },
            containerColor = PanelBg,
            title = { Text("Back up “$label”", color = White) },
            text = { Text("With videos: a complete copy that opens on a new phone. It can be large.\n\nEdits only: small, but it needs the original videos to stay on this phone.", color = Muted) },
            confirmButton = { TextButton(onClick = { go(true) }) { Text("With videos", color = White) } },
            dismissButton = { TextButton(onClick = { go(false) }) { Text("Edits only", color = Muted) } },
        )
    }
    vm.backupBusy?.let { b ->
        AlertDialog(
            onDismissRequest = { },
            containerColor = PanelBg,
            title = { Text(b, color = White) },
            text = { Text("Keep Amarudu open until this is done.", color = Muted) },
            confirmButton = { TextButton(onClick = { vm.cancelBackup() }) { Text("Cancel", color = White) } },
        )
    }
    if (showMemories) MemoriesStart(vm) { showMemories = false }
    if (showGallery) {
        GalleryScreen(
            title = "New project",
            confirmLabel = "Create",
            onClose = { showGallery = false },
            onPicked = { uris ->
                showGallery = false
                vm.createProject(uris, aspect)
            },
            onSystemPicker = {
                showGallery = false
                systemPicker()
            },
        )
    }
}

@Composable
private fun AspectCard(label: String, value: String, current: String, modifier: Modifier, onPick: (String) -> Unit) {
    val selected = value == current
    Column(
        modifier.height(64.dp).clip(RoundedCornerShape(14.dp)).background(if (selected) ChipSel else PanelBg)
            .border(1.dp, if (selected) White else LineColor, RoundedCornerShape(14.dp)).clickable { onPick(value) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // Icon box with the frame's real proportions, fitted in 24 × 18 dp.
        val r = Project.aspectRatio(value)
        val (w, h) = if (r >= 24f / 18f) 24.dp to (24f / r).dp else (18f * r).dp to 18.dp
        Box(Modifier.width(w).height(h).border(1.5.dp, White, RoundedCornerShape(2.dp)))
        Text(label, fontSize = 10.sp, color = White, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp), maxLines = 1)
    }
}

@Composable
private fun ProjectCard(
    p: Project,
    vm: EditorViewModel,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onBackup: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Column {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 10f).clip(RoundedCornerShape(12.dp)).background(PanelBg).clickable(onClick = onOpen),
        ) {
            vm.projectThumbs[p.id]?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            Text(
                p.aspect, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Bg,
                modifier = Modifier.align(Alignment.TopStart).padding(7.dp).background(White, RoundedCornerShape(3.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
            Text(
                fmtTime(p.totalMs()).substringBeforeLast('.'), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = White,
                modifier = Modifier.align(Alignment.BottomEnd).padding(7.dp).background(Color(0xBF000000), RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${p.clips.size} clip${if (p.clips.size == 1) "" else "s"} · ${relativeDate(p.updatedAt)}",
                    fontSize = 11.sp, color = Muted, maxLines = 1,
                )
            }
            Box {
                Box(Modifier.size(30.dp).clip(CircleShape).clickable { menu = true }, contentAlignment = Alignment.Center) {
                    GlyphIcon(Glyph.MORE, Modifier.size(18.dp), color = Color(0xFFBDBDBD))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = ChipBg) {
                    DropdownMenuItem(text = { Text("Rename", color = White) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("Duplicate", color = White) }, onClick = { menu = false; onDuplicate() })
                    DropdownMenuItem(text = { Text("Back up", color = White) }, onClick = { menu = false; onBackup() })
                    DropdownMenuItem(text = { Text("Delete", color = White) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

private fun relativeDate(t: Long): String {
    val diff = System.currentTimeMillis() - t
    return when {
        diff < 60_000 -> "just now"
        diff < 3_600_000 -> "${diff / 60_000} min ago"
        diff < 86_400_000 -> "${diff / 3_600_000} h ago"
        diff < 2 * 86_400_000 -> "Yesterday"
        else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(t))
    }
}

@Composable
private fun SettingsDialog(vm: EditorViewModel, onPeople: () -> Unit, onBackup: () -> Unit, onRestore: () -> Unit, onDismiss: () -> Unit) {
    var key by remember { mutableStateOf(vm.freesoundKey) }
    var hf by remember { mutableStateOf(vm.hfToken) }
    // Only for somebody who uses these: Sounds and the AI songs ask for the key themselves the first time.
    val hasKeys = remember { vm.freesoundKey.isNotBlank() || vm.hfToken.isNotBlank() }
    var showKeys by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelBg,
        title = { Text("Settings", color = White) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (Access.on) {
                    Text("Signed in as ${Access.email}", fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 16.dp))
                    Row {
                        if (Access.owner) TextButton(onClick = onPeople) { Text("People", color = White) }
                        TextButton(onClick = { onDismiss(); Access.signOut() }) { Text("Sign out", color = White) }
                    }
                    val shared = com.cineforge.app.access.Updater.shared
                    if (Access.owner && shared != null) {
                        Text("Shared with everyone: version ${shared.name}", fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 8.dp))
                        TextButton(onClick = { com.cineforge.app.access.Updater.stopSharing() }) { Text("Stop sharing", color = White) }
                    }
                }
                Text("Projects", fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 16.dp))
                Row {
                    TextButton(onClick = onBackup) { Text("Back up all", color = White) }
                    TextButton(onClick = onRestore) { Text("Restore a backup", color = White) }
                }
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val off = com.cineforge.app.NativeGuard.disabledList()
                if (off.isNotEmpty()) {
                    Text("Safe mode: " + off.joinToString { com.cineforge.app.NativeGuard.names[it] ?: it } + " switched off after it crashed on this phone; the app uses its own fallback.",
                        fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 14.dp))
                    TextButton(onClick = { com.cineforge.app.NativeGuard.reset(); onDismiss() }) { Text("Turn it back on", color = White) }
                }
                TextButton(onClick = {
                    com.cineforge.app.CrashLog.send(ctx)
                }, modifier = Modifier.padding(top = 10.dp)) { Text("Report a problem", color = White) }
                if (hasKeys) TextButton(onClick = { showKeys = !showKeys }) { Text(if (showKeys) "Hide sound keys" else "Sound keys", color = White) }
                if (showKeys) {
                    Text("Sound library key (Freesound)", fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 8.dp))
                    OutlinedTextField(
                        value = key, onValueChange = { key = it }, singleLine = true,
                        placeholder = { Text("Paste your API key") },
                        colors = bwFieldColors(),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Text(
                        "Free key: freesound.org/apiv2/apply · stored only on this phone.",
                        fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 6.dp),
                    )
                    Text("Hugging Face token (AI songs)", fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 16.dp))
                    OutlinedTextField(
                        value = hf, onValueChange = { hf = it }, singleLine = true,
                        placeholder = { Text("hf_…") },
                        colors = bwFieldColors(),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Text(
                        "Free: huggingface.co/settings/tokens → Create new token → Read.",
                        fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 6.dp),
                    )
                }
                Text("${BuildConfigInfo.APP_NAME} ${BuildConfigInfo.VERSION}", fontSize = 11.sp, color = Dim, modifier = Modifier.padding(top = 6.dp))
            }
        },
        confirmButton = {
            if (showKeys) TextButton(onClick = { vm.saveFreesoundKey(key); vm.saveHfToken(hf); onDismiss() }) { Text("Save", color = White) }
            else TextButton(onClick = onDismiss) { Text("Close", color = White) }
        },
        dismissButton = { if (showKeys) TextButton(onClick = onDismiss) { Text("Close", color = Muted) } },
    )
}
