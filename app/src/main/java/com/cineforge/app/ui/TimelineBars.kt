package com.cineforge.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.Selection
import com.cineforge.app.model.TimelineOps

private fun clock(ms: Long) = "%d:%04.1f".format(java.util.Locale.US, ms / 60000, (ms % 60000) / 1000f)

/** Time, play, undo and redo; everything else sits in the toolbar under View. */
@Composable
internal fun TransportBar(vm: EditorViewModel, modifier: Modifier) {
    Box(modifier.fillMaxWidth()) {
        Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.Bottom) {
            Text(clock(vm.positionMs), fontSize = 14.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 1, softWrap = false)
            Text(" / " + clock(vm.durationMs), fontSize = 12.sp, lineHeight = 16.sp, color = Muted, maxLines = 1, softWrap = false)
        }
        Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Tap(Glyph.TO_CUT) { vm.toPreviousCut() }
            Box(Modifier.size(42.dp).clip(CircleShape).clickable { vm.togglePlay() }, contentAlignment = Alignment.Center) { GlyphIcon(if (vm.isPlaying) Glyph.PAUSE else Glyph.PLAY, Modifier.size(26.dp)) }
            Tap(Glyph.TO_CUT, turned = true) { vm.toNextCut() }
        }
        Row(Modifier.align(Alignment.CenterEnd)) {
            Tap(Glyph.UNDO, vm.canUndo) { vm.undo() }
            Tap(Glyph.REDO, vm.canRedo) { vm.redo() }
        }
    }
}

@Composable
private fun Tap(g: Glyph, on: Boolean = true, turned: Boolean = false, onClick: () -> Unit) =
    Box(Modifier.size(38.dp).clip(CircleShape).clickable(enabled = on, onClick = onClick), contentAlignment = Alignment.Center) { GlyphIcon(g, Modifier.size(20.dp).graphicsLayer { scaleX = if (turned) -1f else 1f }, color = if (on) White else Dim) }

@Composable
private fun Small(text: String, on: Boolean, onClick: () -> Unit) =
    Text(text, fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.Bold, color = if (on) Bg else White, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(13.dp)).background(if (on) White else ChipBg).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp))

private val MODES = listOf(
    "Ripple" to "Drag an edge: the rest moves along",
    "Roll" to "Drag an edge: only the cut moves",
    "Slip" to "Drag the clip: other part of the shot",
    "Slide" to "Drag the clip: neighbours adapt",
)

/** How trimming works for the selected clip; each tap goes to the next way and says what it does. */
internal fun trimModeName(vm: EditorViewModel) = "Trim: " + MODES[vm.trimMode].first.lowercase()
internal fun nextTrimMode(vm: EditorViewModel) { vm.trimMode = (vm.trimMode + 1) % MODES.size; vm.note(MODES[vm.trimMode].first + ". " + MODES[vm.trimMode].second + ".") }

/** The two frames at the cut, over the preview, while an edge is dragged. */
@Composable
internal fun TrimPictures(vm: EditorViewModel, modifier: Modifier) {
    val v = vm.trimView ?: return
    Row(modifier.fillMaxSize().background(Bg).padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun One(img: ImageBitmap?, name: String, time: String) = Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = White)
                Spacer(Modifier.width(6.dp))
                Text(time, fontSize = 11.sp, color = Muted, fontFamily = FontFamily.Monospace)
            }
            Spacer(Modifier.height(6.dp))
            if (img != null) Image(img, name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)))
            else Box(Modifier.fillMaxWidth().height(100.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF0E0E0E)), contentAlignment = Alignment.Center) { Text("empty", fontSize = 11.sp, color = Dim) }
        }
        One(v.a, v.aName, v.aTime)
        One(v.b, v.bName, v.bTime)
    }
}

/** A compound clip or a reversed clip is being rendered: the editor waits, with a way out. */
@Composable
internal fun BakeCover(vm: EditorViewModel) {
    val t = vm.bakeBusy ?: return
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)).clickable(remember { MutableInteractionSource() }, null) {}, contentAlignment = Alignment.Center) {
        Column(Modifier.width(280.dp).clip(RoundedCornerShape(22.dp)).background(PanelBg).border(1.dp, LineColor, RoundedCornerShape(22.dp)).padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(Modifier.size(26.dp), color = White, strokeWidth = 2.5.dp)
            Spacer(Modifier.height(14.dp))
            Text(t, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text("Rendered once in full quality", fontSize = 11.sp, color = Muted)
            Spacer(Modifier.height(16.dp))
            Small("Cancel", false) { vm.cancelBake() }
        }
    }
}
