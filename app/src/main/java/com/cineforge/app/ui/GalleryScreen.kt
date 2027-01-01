package com.cineforge.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.cineforge.app.model.LibraryItem
import com.cineforge.app.model.MediaAccess
import com.cineforge.app.model.MediaLibrary
import com.cineforge.app.model.SongItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Full-screen gallery of every video and photo on the phone (like CapCut): albums, filters,
 * multi-select in the order you tap.
 */
@Composable
fun GalleryScreen(title: String, confirmLabel: String, onClose: () -> Unit, onPicked: (List<Uri>) -> Unit, onSystemPicker: () -> Unit, most: Int = Int.MAX_VALUE, hint: String = "Tap clips in the order you want them") {
    val context = LocalContext.current
    var access by remember { mutableStateOf(MediaLibrary.visualAccess(context)) }
    var items by remember { mutableStateOf<List<LibraryItem>?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var filter by remember { mutableIntStateOf(0) } // 0 all, 1 videos, 2 photos
    var album by remember { mutableStateOf<String?>(null) }
    val selected = remember { mutableStateListOf<Uri>() }

    val asked = remember { mutableLongStateOf(0L) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = MediaLibrary.visualAccess(context)
        reloadKey++
        if (access == MediaAccess.NONE && noQuestion(asked.longValue)) openAppSettings(context)
    }
    LaunchedEffect(Unit) {
        if (access == MediaAccess.NONE) permission.launch(MediaLibrary.visualPermissions())
    }
    LaunchedEffect(access, reloadKey) {
        if (access != MediaAccess.NONE) items = withContext(Dispatchers.IO) { MediaLibrary.loadVisual(context) }
    }
    LifecycleResumeEffect(Unit) {
        val now = MediaLibrary.visualAccess(context)
        if (now != access) {
            access = now
            reloadKey++
        }
        onPauseOrDispose { }
    }
    BackHandler(onBack = onClose)
    // Any file of the phone, also kinds the gallery doesn't list (MXF, PSD, camera raw …).
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { u -> if (u.isNotEmpty()) onPicked(u.take(most)) }

    val all = items ?: emptyList()
    val albums = remember(all) { all.groupBy { it.album }.entries.sortedByDescending { it.value.size }.map { it.key } }
    val shown = all.filter { (filter == 0 || (filter == 1) == it.isVideo) && (album == null || it.album == album) }

    Box(Modifier.fillMaxSize().background(Bg)) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                    GlyphIcon(Glyph.CLOSE, Modifier.size(20.dp), strokeWidth = 2.2f)
                }
                Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = White)
                Spacer(Modifier.weight(1f))
                Text(
                    "Files", fontSize = 12.sp, color = Color(0xFFBDBDBD),
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { runCatching { files.launch(arrayOf("*/*")) } }.padding(10.dp),
                )
                Text(
                    "Other apps", fontSize = 12.sp, color = Color(0xFFBDBDBD),
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onSystemPicker).padding(10.dp),
                )
            }

            when (access) {
                MediaAccess.NONE -> {
                    AccessCard(
                        "Allow access to your videos and photos",
                        "Amarudu needs to see your gallery to add clips. Choose “Allow all” for full access.",
                        "Allow access",
                    ) { asked.longValue = System.currentTimeMillis(); permission.launch(MediaLibrary.visualPermissions()) }
                    return@Column
                }
                MediaAccess.PARTIAL -> LimitedBanner {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }
                MediaAccess.FULL -> Unit
            }

            Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("All", filter == 0) { filter = 0 }
                Pill("Videos", filter == 1) { filter = 1 }
                Pill("Photos", filter == 2) { filter = 2 }
            }
            if (albums.size > 1) {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item { AlbumChip("All albums", album == null) { album = null } }
                    items(albums) { a -> AlbumChip(a, album == a) { album = a } }
                }
            }

            if (items == null) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = White, strokeWidth = 2.dp)
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier.weight(1f).padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(shown, key = { it.uri.toString() }) { item ->
                        val order = selected.indexOf(item.uri)
                        GalleryCell(item, order) {
                            if (order >= 0) selected.remove(item.uri) else { if (most == 1) selected.clear(); if (selected.size < most) selected.add(item.uri) }
                        }
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth().background(PanelBg).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (selected.isEmpty()) hint else "${selected.size} selected",
                    fontSize = 13.sp, color = if (selected.isEmpty()) Muted else White, modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier.height(44.dp).clip(RoundedCornerShape(12.dp)).background(if (selected.isEmpty()) Dim else White)
                        .clickable(enabled = selected.isNotEmpty()) { onPicked(selected.toList()) }.padding(horizontal = 22.dp),
                    contentAlignment = Alignment.Center,
                ) { Text("$confirmLabel${if (selected.isNotEmpty()) " (${selected.size})" else ""}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Bg) }
            }
        }
    }
}

@Composable
private fun GalleryCell(item: LibraryItem, order: Int, onClick: () -> Unit) {
    val context = LocalContext.current
    var looked by remember(item.uri) { mutableStateOf(false) }
    val thumb by produceState<ImageBitmap?>(null, item.uri) {
        value = withContext(Dispatchers.IO) { MediaLibrary.thumbnail(context, item.uri) }; looked = true
    }
    Box(Modifier.fillMaxWidth().aspectRatio(1f).background(PanelBg).clickable(onClick = onClick)) {
        thumb?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        // A kind the phone has no small picture for: its name instead.
        if (thumb == null && looked) Text(item.name, fontSize = 10.sp, color = Color(0xFFBDBDBD), maxLines = 3, modifier = Modifier.align(Alignment.Center).padding(6.dp))
        if (item.isVideo) {
            Text(
                fmtTime(item.durationMs).substringBeforeLast('.'), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = White,
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).background(Color(0xB3000000), RoundedCornerShape(3.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
        if (order >= 0) Box(Modifier.fillMaxSize().border(3.dp, White))
        Box(
            Modifier.align(Alignment.TopEnd).padding(5.dp).size(22.dp).clip(CircleShape)
                .background(if (order >= 0) White else Color(0x66000000)).border(1.5.dp, White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (order >= 0) Text("${order + 1}", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Bg)
        }
    }
}

@Composable
private fun AlbumChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text, fontSize = 11.sp, maxLines = 1, color = if (selected) Bg else Color(0xFFBDBDBD),
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (selected) White else PanelBg)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun LimitedBanner(onFix: () -> Unit) {
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(PanelBg).border(1.dp, Color(0xFF3A3A3A), RoundedCornerShape(12.dp)).clickable(onClick = onFix)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Limited access", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = White)
            Text("You only allowed some photos. Tap → Permissions → Photos and videos → Allow all.", fontSize = 11.sp, color = Muted)
        }
        GlyphIcon(Glyph.RIGHT, Modifier.size(18.dp), color = Muted)
    }
}

@Composable
private fun AccessCard(title: String, body: String, button: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(24.dp)) {
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = White)
        Text(body, fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 8.dp))
        Box(
            Modifier.padding(top = 18.dp).fillMaxWidth().height(50.dp).clip(RoundedCornerShape(12.dp)).background(White)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { Text(button, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Bg) }
    }
}

/** After two refusals Android answers "no" by itself, at once and without a question; then only the phone's settings help. */
private fun noQuestion(askedAt: Long) = askedAt > 0 && System.currentTimeMillis() - askedAt < 500

private fun openAppSettings(context: android.content.Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Every song / audio file on the phone. */
@Composable
fun MusicScreen(onClose: () -> Unit, onPicked: (Uri) -> Unit, onFiles: () -> Unit) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(MediaLibrary.audioAccess(context)) }
    var songs by remember { mutableStateOf<List<SongItem>?>(null) }
    val asked = remember { mutableLongStateOf(0L) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = MediaLibrary.audioAccess(context)
        if (!granted && noQuestion(asked.longValue)) openAppSettings(context)
    }
    LifecycleResumeEffect(Unit) { granted = MediaLibrary.audioAccess(context); onPauseOrDispose { } }
    LaunchedEffect(Unit) { if (!granted) permission.launch(MediaLibrary.audioPermissions()) }
    LaunchedEffect(granted) { if (granted) songs = withContext(Dispatchers.IO) { MediaLibrary.loadSongs(context) } }
    BackHandler(onBack = onClose)

    Box(Modifier.fillMaxSize().background(Bg)) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                    GlyphIcon(Glyph.BACK, Modifier.size(22.dp), strokeWidth = 2.2f)
                }
                Text("My music", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = White)
                Spacer(Modifier.weight(1f))
                Text(
                    "Browse files", fontSize = 12.sp, color = Color(0xFFBDBDBD),
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onFiles).padding(10.dp),
                )
            }
            if (!granted) {
                AccessCard("Allow access to your music", "Amarudu lists the songs and sounds on your phone so you can add them.", "Allow access") {
                    asked.longValue = System.currentTimeMillis(); permission.launch(MediaLibrary.audioPermissions())
                }
                return@Column
            }
            val list = songs
            if (list == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = White, strokeWidth = 2.dp) }
            } else if (list.isEmpty()) {
                Text("No audio files found on this phone.", fontSize = 13.sp, color = Muted, modifier = Modifier.padding(20.dp))
            } else {
                LazyColumn {
                    items(list, key = { it.uri.toString() }) { s ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onPicked(s.uri) }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(ChipBg), contentAlignment = Alignment.Center) {
                                GlyphIcon(Glyph.MUSIC, Modifier.size(20.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(s.title, fontSize = 14.sp, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    listOf(s.artist, fmtTime(s.durationMs).substringBeforeLast('.')).filter { it.isNotEmpty() }.joinToString(" · "),
                                    fontSize = 11.sp, color = Muted, maxLines = 1,
                                )
                            }
                            Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(White), contentAlignment = Alignment.Center) {
                                GlyphIcon(Glyph.ADD, Modifier.size(16.dp), color = Bg, strokeWidth = 2.6f)
                            }
                        }
                    }
                }
            }
        }
    }
}
