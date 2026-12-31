package com.cineforge.app.ui

import com.cineforge.app.safeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.Ease
import com.cineforge.app.engine.KeyTrack
import com.cineforge.app.engine.Keyframe
import com.cineforge.app.model.VideoClip
import kotlin.math.abs

/**
 * Keyframe lanes for the selected clip: one lane per animated value, the clip's length across the
 * width, the playhead as a line. Tap a ◆ to select it (the playhead jumps there), drag it to
 * retime it (it snaps to the playhead), tap empty lane to scrub. The selected key gets easing
 * presets, a custom Bézier curve, "same curve on all keys" and delete.
 */
@Composable
fun KeyframesPanel(vm: EditorViewModel, c: VideoClip) {
    val lanes = vm.lanes(c)
    val p = vm.project ?: return
    val idx = p.clips.indexOfFirst { it.id == c.id }
    val clipStart = if (idx >= 0) p.clipStartMs(idx) else 0L
    var selTrack by remember(c.id) { mutableStateOf<String?>(null) }
    var selT by remember(c.id) { mutableLongStateOf(-1L) }
    var curveFor by remember { mutableStateOf<Pair<String, Keyframe>?>(null) }
    var graph by remember { mutableStateOf(false) }
    val selKey: Keyframe? = lanes.firstOrNull { it.id == selTrack }?.keys?.firstOrNull { it.tUs == selT }
    val total = lanes.sumOf { it.keys.size }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            NonePill(lanes.isEmpty()) { lanes.map { it.id }.takeIf { it.isNotEmpty() }?.let { vm.clearKeys(*it.toTypedArray()) } }
            NavButton(Glyph.LEFT) { vm.jumpKey(-1) }
            Text(
                if (lanes.isEmpty()) "No keyframes yet" else "${lanes.size} animated · $total keys",
                fontSize = 12.sp, color = Muted, modifier = Modifier.padding(horizontal = 6.dp),
            )
            NavButton(Glyph.RIGHT) { vm.jumpKey(1) }
            Spacer(Modifier.weight(1f))
            if (lanes.isNotEmpty()) Text(if (graph) "Lanes" else "Graph", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = White,
                modifier = Modifier.padding(end = 10.dp).pointerInput(Unit) { detectTapGestures { graph = !graph } }.padding(horizontal = 8.dp, vertical = 6.dp))
            Text(fmtTime(vm.positionMs - clipStart), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = White)
        }
        HorizontalDivider(color = LineColor)
        if (lanes.isEmpty()) {
            Text(
                "Tap ◆ next to any value — Adjust, HSL, colour wheels, Effects, Masks or Transform — to animate it. " +
                    "Its lane appears here, where you can retime keys and shape the motion.",
                fontSize = 12.sp, color = Muted, modifier = Modifier.padding(18.dp),
            )
            return@Column
        }
        if (graph) {
            GraphEditor(vm, c, lanes, selTrack ?: lanes.first().id, clipStart) { selTrack = it }
            return@Column
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(lanes, key = { it.id }) { tr ->
                LaneRow(
                    vm = vm,
                    clip = c,
                    track = tr,
                    label = vm.trackLabel(c, tr.id),
                    playheadLocalMs = vm.positionMs - clipStart,
                    selectedT = if (tr.id == selTrack) selT else null,
                    onSelect = { t -> selTrack = tr.id; selT = t },
                )
            }
        }
        HorizontalDivider(color = LineColor)
        val sk = selKey
        val st = selTrack
        if (sk != null && st != null) {
            LazyRow(
                Modifier.fillMaxWidth().height(48.dp),
                contentPadding = PaddingValues(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(listOf(Ease.LINEAR, Ease.IN, Ease.OUT, Ease.SMOOTH, Ease.HOLD)) { e ->
                    EasePill(e, sk.ease == e) { vm.setKeyCurve(vm.selectedClip ?: c, st, sk.tUs, e) }
                }
                item { EasePill(Ease.CUSTOM, sk.ease == Ease.CUSTOM) { curveFor = st to sk } }
                item {
                    Box(
                        Modifier.size(36.dp).pointerInput(st, sk.tUs) {
                            detectTapGestures {
                                vm.deleteKey(vm.selectedClip ?: c, st, sk.tUs)
                                selTrack = null; selT = -1L
                            }
                        },
                        contentAlignment = Alignment.Center,
                    ) { GlyphIcon(Glyph.DELETE, Modifier.size(19.dp)) }
                }
            }
        } else {
            Text(
                "Tap a ◆ to select it · drag to retime · tap the lane to scrub",
                fontSize = 11.sp, color = Dim, modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            )
        }
    }

    curveFor?.let { (trackId, key) ->
        CurveEditorDialog(
            Ease.handles(key),
            "${vm.trackLabel(c, trackId)}: from this key to the next",
            onDismiss = { curveFor = null },
            onApplyAll = { h ->
                val cl = vm.selectedClip ?: c
                vm.applyCurveToTrack(cl, trackId, key.copy(ease = Ease.CUSTOM, x1 = h[0], y1 = h[1], x2 = h[2], y2 = h[3]))
                curveFor = null
            },
        ) { h ->
            vm.setKeyCurve(vm.selectedClip ?: c, trackId, key.tUs, Ease.CUSTOM, h)
            curveFor = null
        }
    }
}

@Composable
private fun NavButton(glyph: Glyph, onClick: () -> Unit) {
    Box(
        Modifier.size(34.dp).pointerInput(Unit) { detectTapGestures { onClick() } },
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(glyph, Modifier.size(17.dp)) }
}

@Composable
private fun EasePill(ease: Int, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.height(34.dp).background(if (selected) White else ChipBg, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
            .pointerInput(ease) { detectTapGestures { onClick() } }.padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(16.dp)) {
            val k = Keyframe(0L, 0f, if (ease == Ease.CUSTOM) Ease.OUT else ease)
            val path = Path()
            for (i in 0..20) {
                val u = i / 20f
                val o = Offset(u * size.width, size.height - Ease.apply(k, u) * size.height)
                if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
            }
            if (ease == Ease.HOLD) path.lineTo(size.width, 0f)
            drawPath(path, if (selected) Bg else White, style = Stroke(1.5.dp.toPx()))
        }
        Spacer(Modifier.width(6.dp))
        Text(
            if (ease == Ease.CUSTOM) "Curve…" else Ease.LABELS[ease],
            fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Bg else White,
        )
    }
}

@Composable
private fun LaneRow(
    vm: EditorViewModel,
    clip: VideoClip,
    track: KeyTrack,
    label: String,
    playheadLocalMs: Long,
    selectedT: Long?,
    onSelect: (Long) -> Unit,
) {
    val trackNow by rememberUpdatedState(track)
    val clipNow by rememberUpdatedState(clip)
    val playNow by rememberUpdatedState(playheadLocalMs)
    val select by rememberUpdatedState(onSelect)
    Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label, fontSize = 11.sp, color = if (selectedT != null) White else Muted, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.width(104.dp).padding(start = 12.dp, end = 4.dp),
        )
        Canvas(
            Modifier.weight(1f).fillMaxHeight().padding(end = 12.dp).pointerInput(track.id, clip.id) {
                val pad = 9.dp.toPx()
                fun xOf(c: VideoClip, tUs: Long) = pad + (c.localMsOf(tUs).toFloat() / c.lengthMs) * (size.width - 2 * pad)
                fun localOf(c: VideoClip, x: Float) =
                    (((x - pad) / (size.width - 2 * pad)).coerceIn(0f, 1f) * c.lengthMs).toLong()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val c0 = clipNow
                    val hit = trackNow.keys
                        .map { it to abs(xOf(c0, it.tUs) - down.position.x) }
                        .filter { it.second < 18.dp.toPx() }
                        .minByOrNull { it.second }?.first
                    var curT = hit?.tUs
                    if (curT != null) {
                        select(curT)
                        vm.seekSource(c0, curT)
                    } else {
                        vm.seekSource(c0, c0.sourceUsAt(localOf(c0, down.position.x)))
                    }
                    var travel = 0f
                    while (true) {
                        val e = awaitPointerEvent()
                        val ch = e.changes.firstOrNull() ?: break
                        if (!ch.pressed) break
                        travel += abs(ch.positionChange().x)
                        if (travel < viewConfiguration.touchSlop) continue
                        ch.consume()
                        val c = vm.selectedClip ?: c0
                        var local = localOf(c, ch.position.x)
                        val t = curT
                        if (t != null) {
                            // Snap to the playhead when close (8 dp).
                            val msPerPx = c.lengthMs / (size.width - 2 * pad)
                            if (abs(local - playNow) * 1f / msPerPx < 8.dp.toPx()) local = playNow
                            val landed = vm.moveKey(c, trackNow.id, t, c.sourceUsAt(local))
                            curT = landed
                            select(landed)
                        } else {
                            vm.seekSource(c, c.sourceUsAt(local))
                        }
                    }
                }
            },
        ) {
            val pad = 9.dp.toPx()
            val w = size.width - 2 * pad
            fun xOf(tUs: Long) = pad + (clip.localMsOf(tUs).toFloat() / clip.lengthMs) * w
            val mid = size.height / 2f
            drawLine(Color(0xFF2A2A2A), Offset(pad, mid), Offset(pad + w, mid), 1.dp.toPx())
            // Value sparkline: the track's shape across the clip, normalised to the lane height.
            val n = 48
            val vals = FloatArray(n + 1) { i -> vm.trackValue(track.id, track, clip.sourceUsAt(clip.lengthMs * i / n)) }
            val lo = vals.min()
            val hi = vals.max()
            if (hi - lo > 1e-5f) {
                val path = Path()
                for (i in 0..n) {
                    val x = pad + w * i / n
                    val y = size.height - 6.dp.toPx() - (vals[i] - lo) / (hi - lo) * (size.height - 12.dp.toPx())
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, Color(0x55FFFFFF), style = Stroke(1.2.dp.toPx()))
            }
            // Playhead
            val px = pad + (playheadLocalMs.safeIn(0L, clip.lengthMs).toFloat() / clip.lengthMs) * w
            drawLine(White, Offset(px, 0f), Offset(px, size.height), 1.5.dp.toPx())
            // Keys
            track.keys.forEach { k ->
                val x = xOf(k.tUs)
                if (x < pad - 1f || x > pad + w + 1f) return@forEach
                val sel = selectedT == k.tUs
                val r = if (sel) 7.dp.toPx() else 5.5.dp.toPx()
                diamond(Offset(x, mid), r + 2.dp.toPx(), filled = true, color = Bg)
                if (k.ease == Ease.HOLD) {
                    // Hold keys are drawn as squares, like After Effects.
                    drawRect(if (sel) White else Color(0xFFCFCFCF), Offset(x - r * 0.75f, mid - r * 0.75f), androidx.compose.ui.geometry.Size(r * 1.5f, r * 1.5f))
                } else {
                    diamond(Offset(x, mid), r, filled = true, color = if (sel) White else Color(0xFFCFCFCF))
                }
                if (sel) drawCircle(White, r + 4.dp.toPx(), Offset(x, mid), style = Stroke(1.dp.toPx()))
            }
        }
    }
}
