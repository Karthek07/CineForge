package com.cineforge.app.ui

import com.cineforge.app.safeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.Ease
import com.cineforge.app.engine.Interp
import com.cineforge.app.engine.KeyTrack
import com.cineforge.app.engine.TRANSFORM_CHANNELS
import com.cineforge.app.engine.gradeChannel
import com.cineforge.app.engine.valueAt
import com.cineforge.app.model.VideoClip
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Ease presets for whole tracks (After Effects style names). */
private val EASES = listOf(
    "Easy ease" to floatArrayOf(0.33f, 0f, 0.67f, 1f),
    "Cinematic" to floatArrayOf(0.7f, 0f, 0.3f, 1f),
    "Strong" to floatArrayOf(0.85f, 0f, 0.15f, 1f),
    "Ease in" to floatArrayOf(0.6f, 0f, 1f, 1f),
    "Ease out" to floatArrayOf(0f, 0f, 0.4f, 1f),
    "Overshoot" to floatArrayOf(0.3f, 0f, 0.3f, 1.25f),
)

/**
 * Value graph of one animated value over the clip: drag keys in time and value, drag the yellow-free
 * white handles to shape the speed between two keys (Bézier), tap a key to select it.
 */
@Composable
fun ColumnScope.GraphEditor(vm: EditorViewModel, c: VideoClip, lanes: List<KeyTrack>, trackId: String, clipStart: Long, onTrack: (String) -> Unit) {
    val track = lanes.firstOrNull { it.id == trackId } ?: lanes.first()
    val interp = TRANSFORM_CHANNELS[track.id]?.interp ?: gradeChannel(track.id)?.interp ?: Interp.LINEAR
    val t0 = c.startMs * 1000L
    val t1 = max(t0 + 1, c.sourceUsAt(c.lengthMs))
    var sel by remember(track.id) { mutableIntStateOf(-1) }
    // Value range from the keys (+ overshoot room), frozen while dragging so the graph doesn't jump.
    var dragging by remember { mutableStateOf(false) }
    var range by remember(track.id) { mutableStateOf(0f to 1f) }
    if (!dragging) {
        val vs = track.keys.map { it.v }
        val lo = vs.minOrNull() ?: 0f; val hi = vs.maxOrNull() ?: 1f
        val pad = max((hi - lo) * 0.25f, max(abs(hi), 0.05f) * 0.1f)
        range = (lo - pad) to (hi + pad)
    }
    val latest by rememberUpdatedState(track)

    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        lanes.forEach { tr -> Pill(vm.trackLabel(c, tr.id), tr.id == track.id) { onTrack(tr.id) } }
    }
    Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF0E0E0E))) {
        Canvas(Modifier.fillMaxSize()
            .pointerInput(track.id) {
                detectTapGestures { o ->
                    val w = size.width.toFloat(); val h = size.height.toFloat()
                    val (lo, hi) = range
                    val i = latest.keys.indices.minByOrNull { k ->
                        val kx = (latest.keys[k].tUs - t0).toFloat() / (t1 - t0) * w
                        val ky = h - (latest.keys[k].v - lo) / (hi - lo) * h
                        abs(kx - o.x) + abs(ky - o.y)
                    } ?: -1
                    sel = i
                    if (i >= 0) vm.seek(clipStart + c.localMsOf(latest.keys[i].tUs))
                }
            }
            .pointerInput(track.id) {
                var mode = 0      // 1 key, 2 handle out, 3 handle in (of the previous segment)
                var idx = -1
                var startT = 0L
                detectDragGestures(
                    onDragStart = { o ->
                        val w = size.width.toFloat(); val h = size.height.toFloat()
                        val (lo, hi) = range
                        fun px(tUs: Long, v: Float) = Offset((tUs - t0).toFloat() / (t1 - t0) * w, h - (v - lo) / (hi - lo) * h)
                        mode = 0; idx = -1
                        val ks = latest.keys
                        // Handles of the selected segment first.
                        if (sel in 0 until ks.size - 1) {
                            val a = ks[sel]; val b = ks[sel + 1]; val hd = Ease.handles(a)
                            val h1 = px(a.tUs + ((b.tUs - a.tUs) * hd[0]).toLong(), a.v + (b.v - a.v) * hd[1])
                            val h2 = px(a.tUs + ((b.tUs - a.tUs) * hd[2]).toLong(), a.v + (b.v - a.v) * hd[3])
                            if ((h1 - o).getDistance() < 48f) { mode = 2; idx = sel }
                            else if ((h2 - o).getDistance() < 48f) { mode = 3; idx = sel }
                        }
                        if (mode == 0) {
                            val i = ks.indices.minByOrNull { (px(ks[it].tUs, ks[it].v) - o).getDistance() } ?: -1
                            if (i >= 0 && (px(ks[i].tUs, ks[i].v) - o).getDistance() < 60f) { mode = 1; idx = i; sel = i; startT = ks[i].tUs }
                        }
                        dragging = mode != 0
                    },
                    onDragEnd = { dragging = false; mode = 0 },
                    onDragCancel = { dragging = false; mode = 0 },
                ) { ch, _ ->
                    val w = size.width.toFloat(); val h = size.height.toFloat()
                    val (lo, hi) = range
                    val ks = latest.keys
                    val tAt = t0 + ((ch.position.x / w).coerceIn(0f, 1f) * (t1 - t0)).toLong()
                    val vAt = lo + (1f - ch.position.y / h) * (hi - lo)
                    when (mode) {
                        1 -> if (idx in ks.indices) {
                            val landed = vm.editKey(vm.selectedClip ?: c, latest.id, ks[idx].tUs, tAt, vAt)
                            if (landed != ks[idx].tUs) vm.seek(clipStart + c.localMsOf(landed))
                        }
                        2, 3 -> if (idx in 0 until ks.size - 1) {
                            val a = ks[idx]; val b = ks[idx + 1]
                            val hd = Ease.handles(a).copyOf()
                            val ux = ((tAt - a.tUs).toFloat() / (b.tUs - a.tUs).coerceAtLeast(1)).coerceIn(0f, 1f)
                            val dv = b.v - a.v
                            val uy = if (abs(dv) < 1e-6f) (if (mode == 2) 0f else 1f) else ((vAt - a.v) / dv).coerceIn(-0.5f, 1.5f)
                            if (mode == 2) { hd[0] = ux; hd[1] = uy } else { hd[2] = ux; hd[3] = uy }
                            vm.setKeyHandlesLive(vm.selectedClip ?: c, latest.id, a.tUs, hd)
                        }
                    }
                }
            }) {
            val w = size.width; val h = size.height
            val (lo, hi) = range
            fun px(tUs: Long, v: Float) = Offset((tUs - t0).toFloat() / (t1 - t0) * w, h - (v - lo) / (hi - lo) * h)
            // Grid
            for (k in 1..3) { val y = h * k / 4; drawLine(Color(0x1FFFFFFF), Offset(0f, y), Offset(w, y), 1f) }
            for (k in 1..7) { val x = w * k / 8; drawLine(Color(0x14FFFFFF), Offset(x, 0f), Offset(x, h), 1f) }
            // Playhead
            val ph = c.sourceUsAt((vm.positionMs - clipStart).safeIn(0L, c.lengthMs))
            val phx = (ph - t0).toFloat() / (t1 - t0) * w
            drawLine(Color(0x88FFFFFF), Offset(phx, 0f), Offset(phx, h), 1.5f)
            // The value curve exactly as it plays
            val path = Path()
            val steps = 160
            for (s in 0..steps) {
                val t = t0 + (t1 - t0) * s / steps
                val o = px(t, track.valueAt(t, interp))
                if (s == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
            }
            drawPath(path, Color.White, style = Stroke(2.5f))
            // Handles of the selected segment
            val ks = track.keys
            if (sel in 0 until ks.size - 1) {
                val a = ks[sel]; val b = ks[sel + 1]; val hd = Ease.handles(a)
                val pa = px(a.tUs, a.v); val pb = px(b.tUs, b.v)
                val h1 = px(a.tUs + ((b.tUs - a.tUs) * hd[0]).toLong(), a.v + (b.v - a.v) * hd[1])
                val h2 = px(a.tUs + ((b.tUs - a.tUs) * hd[2]).toLong(), a.v + (b.v - a.v) * hd[3])
                val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
                drawLine(Color(0x99FFFFFF), pa, h1, 1.5f, pathEffect = dash)
                drawLine(Color(0x99FFFFFF), pb, h2, 1.5f, pathEffect = dash)
                drawCircle(Color.White, 9f, h1); drawCircle(Color.Black, 5f, h1)
                drawCircle(Color.White, 9f, h2); drawCircle(Color.Black, 5f, h2)
            }
            // Keys
            ks.forEachIndexed { i, k ->
                val o = px(k.tUs, k.v)
                diamond(o, if (i == sel) 13f else 10f, filled = i == sel)
            }
        }
        Text("%.3g".format(range.second), fontSize = 9.sp, color = Muted, modifier = Modifier.padding(start = 6.dp, top = 2.dp))
        Text("%.3g".format(range.first), fontSize = 9.sp, color = Muted, modifier = Modifier.align(androidx.compose.ui.Alignment.BottomStart).padding(start = 6.dp, bottom = 2.dp))
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        EASES.forEach { (n, hd) ->
            Pill(if (sel >= 0 && sel < track.keys.size - 1) n else "$n (all)", false) {
                val cl = vm.selectedClip ?: c
                if (sel in 0 until track.keys.size - 1) vm.setKeyCurve(cl, track.id, track.keys[sel].tUs, Ease.CUSTOM, hd)
                else vm.applyCurveToTrack(cl, track.id, track.keys.first().copy(ease = Ease.CUSTOM, x1 = hd[0], y1 = hd[1], x2 = hd[2], y2 = hd[3]))
            }
        }
    }
    Text(
        if (sel >= 0) "Drag a ◆ to move it in time and value. The two round handles shape the motion to the next key." else "Tap a ◆ to select it and show its curve handles. Presets apply to the selected key, or to all keys.",
        fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
    )
}
