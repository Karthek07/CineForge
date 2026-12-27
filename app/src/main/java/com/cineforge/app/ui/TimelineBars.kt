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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.Selection
import com.cineforge.app.model.TimelineOps

/** Timecode, transport, magnet, fit, undo / redo. */
@Composable
internal fun TransportBar(vm: EditorViewModel, modifier: Modifier) {
    val p = vm.project
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(66.dp)) {
            Text(if (p != null) TimelineOps.timecode(p, vm.positionMs) else "", fontSize = 12.sp, lineHeight = 14.sp, color = White, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
            Text(if (p != null) TimelineOps.timecode(p, vm.durationMs) else "", fontSize = 10.sp, lineHeight = 12.sp, color = Dim, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Tap(Glyph.TO_CUT) { vm.toPreviousCut() }
            Tap(Glyph.STEP_BACK) { vm.stepFrame(-1) }
            Box(Modifier.size(42.dp).clip(CircleShape).clickable { vm.togglePlay() }, contentAlignment = Alignment.Center) { GlyphIcon(if (vm.isPlaying) Glyph.PAUSE else Glyph.PLAY, Modifier.size(22.dp)) }
            Tap(Glyph.STEP_FWD) { vm.stepFrame(1) }
        }
        val mag = p?.magnetic != false
        Box(
            Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(if (mag) White else Color.Transparent).border(1.dp, if (mag) White else Dim, RoundedCornerShape(9.dp)).clickable { vm.setMagnetic(!mag) },
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(Glyph.MAGNET, Modifier.size(17.dp), color = if (mag) Bg else White) }
        Tap(Glyph.FIT) { vm.fitTimeline() }
        Tap(Glyph.UNDO, vm.canUndo) { vm.undo() }
        Tap(Glyph.REDO, vm.canRedo) { vm.redo() }
    }
}

@Composable
private fun Tap(g: Glyph, on: Boolean = true, onClick: () -> Unit) =
    Box(Modifier.size(35.dp).clip(CircleShape).clickable(enabled = on, onClick = onClick), contentAlignment = Alignment.Center) { GlyphIcon(g, Modifier.size(19.dp), color = if (on) White else Dim) }

@Composable
private fun Strip(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().height(38.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, content = content)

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

/** Under the timeline: how trimming works for the selected clip, or what's ticked. Nothing otherwise. */
@Composable
internal fun TrimStrip(vm: EditorViewModel) {
    val p = vm.project ?: return
    if (vm.picking) Strip {
        Text("${vm.picked.size} ticked", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = White)
        Small("All", false) { vm.pickAll() }
        Small("From playhead", false) { vm.pickFromHere() }
        Small("None", false) { vm.picked = emptySet() }
        Small("Done", true) { vm.stopPicking() }
    } else {
        val id = (vm.selection as? Selection.Clip)?.id ?: return
        val c = p.clips.firstOrNull { it.id == id } ?: return
        if (c.gap) return
        Strip {
            MODES.forEachIndexed { i, (n, _) -> Small(n, vm.trimMode == i) { vm.trimMode = i } }
            Text(MODES[vm.trimMode].second, fontSize = 10.sp, color = Muted, maxLines = 1)
        }
    }
}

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
