package com.cineforge.app.ui

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.ClipTransform
import com.cineforge.app.engine.CompositionFactory
import com.cineforge.app.engine.Ease
import com.cineforge.app.model.VideoClip
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// ================================================================== ◆ keyframe button

/** Draws a keyframe diamond: outline (not animated), outline + dot (animated), filled (on a key). */
fun DrawScope.diamond(center: Offset, r: Float, filled: Boolean, color: Color = White, stroke: Float = 1.6f) {
    val path = Path().apply {
        moveTo(center.x, center.y - r); lineTo(center.x + r, center.y)
        lineTo(center.x, center.y + r); lineTo(center.x - r, center.y); close()
    }
    if (filled) drawPath(path, color) else drawPath(path, color, style = Stroke(stroke))
}

/**
 * ‹ ◆ › next to a value. Tap ◆ to add / remove a key at the playhead; long-press ◆ on a key to
 * pick its easing. The arrows jump between this value's keys.
 */
@Composable
fun KeyControls(vm: EditorViewModel, vararg ids: String) {
    val ui = vm.keyUi(ids.first())
    var menu by remember { mutableStateOf(false) }
    var curve by remember { mutableStateOf<FloatArray?>(null) }
    curve?.let { init ->
        CurveEditorDialog(init, "Shapes the move from this key to the next", onDismiss = { curve = null }) { hv ->
            vm.setKeyCurveAtPlayhead(hv, *ids)
            curve = null
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (ui.animated) {
            Box(
                Modifier.size(28.dp).pointerInput(ids.toList()) { detectTapGestures { vm.jumpKey(-1, *ids) } },
                contentAlignment = Alignment.Center,
            ) { GlyphIcon(Glyph.LEFT, Modifier.size(15.dp), color = if (ui.hasPrev) White else Dim) }
        }
        Box(contentAlignment = Alignment.Center) {
            Canvas(
                Modifier.size(32.dp).pointerInput(ids.toList()) {
                    detectTapGestures(
                        onTap = { vm.toggleKey(*ids) },
                        onLongPress = { if (vm.keyUi(ids.first()).onKey) menu = true },
                    )
                },
            ) {
                val r = 6.5.dp.toPx()
                diamond(center, r, filled = ui.onKey, stroke = 1.6.dp.toPx())
                if (ui.animated && !ui.onKey) drawCircle(White, 1.6.dp.toPx(), center)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = PanelBg) {
                Text(
                    "Easing to the next key", fontSize = 11.sp, color = Muted,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
                Ease.LABELS.forEachIndexed { i, label ->
                    if (i == Ease.CUSTOM) return@forEachIndexed
                    DropdownMenuItem(
                        text = {
                            Text(label, color = White, fontWeight = if (ui.ease == i) FontWeight.Bold else FontWeight.Normal)
                        },
                        leadingIcon = { EaseIcon(i, ui.ease == i) },
                        onClick = { vm.setKeyEase(i, *ids); menu = false },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Custom curve…", color = White, fontWeight = if (ui.ease == Ease.CUSTOM) FontWeight.Bold else FontWeight.Normal) },
                    leadingIcon = { EaseIcon(Ease.CUSTOM, ui.ease == Ease.CUSTOM) },
                    onClick = {
                        menu = false
                        curve = vm.keyAtPlayhead(ids.first())?.let { Ease.handles(it) } ?: floatArrayOf(0.45f, 0f, 0.55f, 1f)
                    },
                )
                DropdownMenuItem(
                    text = { Text("Remove all keys", color = Muted) },
                    onClick = { vm.clearKeys(*ids); menu = false },
                )
            }
        }
        if (ui.animated) {
            Box(
                Modifier.size(28.dp).pointerInput(ids.toList()) { detectTapGestures { vm.jumpKey(1, *ids) } },
                contentAlignment = Alignment.Center,
            ) { GlyphIcon(Glyph.RIGHT, Modifier.size(15.dp), color = if (ui.hasNext) White else Dim) }
        }
    }
}

/** A tiny plot of an easing curve. */
@Composable
fun EaseIcon(ease: Int, selected: Boolean) {
    Canvas(Modifier.size(22.dp)) {
        val k = com.cineforge.app.engine.Keyframe(0L, 0f, ease)
        val path = Path()
        val n = 24
        for (i in 0..n) {
            val u = i / n.toFloat()
            val y = Ease.apply(k, u)
            val px = Offset(u * size.width, size.height - y * size.height)
            if (i == 0) path.moveTo(px.x, px.y) else path.lineTo(px.x, px.y)
        }
        if (ease == Ease.HOLD) path.lineTo(size.width, 0f)
        drawPath(path, if (selected) White else Muted, style = Stroke(1.6.dp.toPx()))
    }
}

// ================================================================== transform panel

private class TxDef(
    val id: String,
    val label: String,
    val range: ClosedFloatingPointRange<Float>,
    val default: Float,
    val get: (ClipTransform) -> Float,
    val set: (ClipTransform, Float) -> ClipTransform,
    val fmt: (Float) -> String,
)

private val TX_DEFS = listOf(
    TxDef("tx.scale", "Scale", 0.1f..5f, 1f, { it.scale }, { t, v -> t.copy(scale = v) }, { "${(it * 100).roundToInt()}%" }),
    TxDef("tx.x", "Position X", -1f..1f, 0f, { it.x }, { t, v -> t.copy(x = v) }, ::signedPct),
    TxDef("tx.y", "Position Y", -1f..1f, 0f, { it.y }, { t, v -> t.copy(y = v) }, ::signedPct),
    TxDef("tx.rot", "Rotation", -180f..180f, 0f, { it.rotation }, { t, v -> t.copy(rotation = v) }, { "%.1f°".format(it) }),
)

/** Position / scale / rotation with keyframes, plus one-tap Ken Burns moves. */
@Composable
fun TransformPanel(vm: EditorViewModel, c: VideoClip) {
    var sel by remember { mutableIntStateOf(0) }
    val def = TX_DEFS[sel]
    val t = vm.transformOf(c)
    Column(Modifier.panelScroll().padding(top = 10.dp, bottom = 12.dp)) {
        ValueSlider(def.label, def.fmt(def.get(t)), def.get(t), def.range, trailing = { KeyControls(vm, def.id) }) {
            vm.updateTransform(def.set(vm.transformOf(vm.selectedClip ?: c), it))
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            item { NoneChip(TX_DEFS.all { abs(it.get(t) - it.default) < 1e-4f && c.track(it.id) == null }) { vm.resetTransform() } }
            itemsIndexed(TX_DEFS) { i, d ->
                val v = d.get(t)
                ParamChip(d.label, d.fmt(v), changed = abs(v - d.default) > 1e-4f, selected = i == sel, keyed = c.track(d.id) != null, onReset = { vm.updateTransform(d.set(vm.transformOf(vm.selectedClip ?: c), d.default)) }) { sel = i }
            }
        }
        Spacer(Modifier.height(10.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Pill("Ken Burns in", false) { vm.kenBurns(zoomIn = true) } }
            item { Pill("Ken Burns out", false) { vm.kenBurns(zoomIn = false) } }
            item { Pill("Fill frame", false) { vm.updateTransform(vm.transformOf(c).copy(scale = vm.fillScale(c), x = 0f, y = 0f)) } }
            item { Pill("Fit", false) { vm.updateTransform(vm.transformOf(c).copy(scale = 1f, x = 0f, y = 0f)) } }
            item { Pill("Flip H", t.mirrorH != t.flipH) { vm.cropMirrorH() } }
            item { Pill("Flip V", t.mirrorV != t.flipV) { vm.cropMirrorV() } }
        }
    }
}

// ================================================================== transform on-preview handles

internal fun frameRectOf(box: Size, aspect: Float): Rect {
    if (box.width <= 0f || box.height <= 0f) return Rect.Zero
    val boxAspect = box.width / box.height
    val (fw, fh) = if (boxAspect > aspect) box.height * aspect to box.height else box.width to box.width / aspect
    val l = (box.width - fw) / 2f
    val t = (box.height - fh) / 2f
    return Rect(l, t, l + fw, t + fh)
}

/** Corners of the clip's visible (cropped) picture on screen, clockwise from top-left. */
private fun clipCorners(t: ClipTransform, r: Rect, clipAspect: Float): List<Offset> {
    val frameAspect = r.width / r.height
    val (w, h) = if (clipAspect > frameAspect) r.width to r.width / clipAspect else r.height * clipAspect to r.height
    val th = t.rotation * PI.toFloat() / 180f
    val cs = cos(th)
    val sn = sin(th)
    val cx = r.center.x + t.x * r.width
    val cy = r.center.y + t.y * r.height
    val fx = if (t.flipH) -1f else 1f
    val fy = if (t.flipV) -1f else 1f
    fun map(u: Float, v: Float): Offset {
        // u, v in 0..1 of the source picture → centred, flipped, scaled, rotated.
        val lx = (u - 0.5f) * w * t.scale * fx
        val ly = (v - 0.5f) * h * t.scale * fy
        return Offset(cx + lx * cs - ly * sn, cy + lx * sn + ly * cs)
    }
    val l = t.cropL; val rr = 1f - t.cropR; val tp = t.cropT; val b = 1f - t.cropB
    return listOf(map(l, tp), map(rr, tp), map(rr, b), map(l, b))
}

private fun snapRotation(deg: Float): Float {
    val near = (deg / 90f).roundToInt() * 90f
    return if (abs(deg - near) < 3f) near else deg
}

/** Drag to move, pinch to scale, twist to rotate the selected clip; snaps to centre and 90°. */
@Composable
fun TransformOverlay(vm: EditorViewModel, modifier: Modifier) {
    val p = vm.project ?: return
    val c = vm.selectedClip ?: return
    val (cw, ch) = CompositionFactory.canvasSize(p.aspect, 1080)
    val aspect = cw.toFloat() / ch
    val tNow by rememberUpdatedState(vm.transformOf(c))
    // The picture is the crop editor's box (its shape), placed by position / scale / rotation.
    val clipAspect = vm.sourceSize(c).let { (w, h) -> com.cineforge.app.engine.Geometry.pictureSize(tNow, w, h) }.let { it.first / it.second }
    var guideX by remember { mutableStateOf(false) }
    var guideY by remember { mutableStateOf(false) }
    var guideEdge by remember { mutableStateOf(false) }

    Canvas(
        modifier.pointerInput(aspect, c.id) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                val r = frameRectOf(size.toSize(), aspect)
                var cur = tNow
                var travel = 0f
                var moved = false
                // Unsnapped values, so snapping never makes the clip "stick" while you drag.
                var rawX = cur.x
                var rawY = cur.y
                var rawRot = cur.rotation
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    travel += event.changes.first().positionChange().getDistance()
                    if (!moved && travel < viewConfiguration.touchSlop && pressed.size < 2) continue
                    if (!moved) vm.pause()
                    moved = true
                    event.changes.forEach { it.consume() }
                    val pan = event.calculatePan()
                    rawX += pan.x / r.width
                    rawY += pan.y / r.height
                    var n = cur
                    if (pressed.size >= 2) {
                        n = n.copy(scale = (n.scale * event.calculateZoom()).coerceIn(0.1f, 5f))
                        rawRot += event.calculateRotation()
                    }
                    val sx = abs(rawX) < 0.012f
                    val sy = abs(rawY) < 0.012f
                    guideX = sx; guideY = sy
                    n = n.copy(
                        x = if (sx) 0f else rawX.coerceIn(-1.5f, 1.5f),
                        y = if (sy) 0f else rawY.coerceIn(-1.5f, 1.5f),
                        rotation = snapRotation(rawRot).coerceIn(-720f, 720f),
                    )
                    // Snap the picture's edges to the frame's edges (PiP corners).
                    if (!sx || !sy) {
                        val pts = clipCorners(n, r, clipAspect)
                        val th = 0.012f * r.width
                        val minX = pts.minOf { it.x }; val maxX = pts.maxOf { it.x }
                        val minY = pts.minOf { it.y }; val maxY = pts.maxOf { it.y }
                        var e = false
                        if (!sx) when {
                            abs(minX - r.left) < th -> { n = n.copy(x = n.x + (r.left - minX) / r.width); e = true }
                            abs(maxX - r.right) < th -> { n = n.copy(x = n.x + (r.right - maxX) / r.width); e = true }
                        }
                        if (!sy) when {
                            abs(minY - r.top) < th -> { n = n.copy(y = n.y + (r.top - minY) / r.height); e = true }
                            abs(maxY - r.bottom) < th -> { n = n.copy(y = n.y + (r.bottom - maxY) / r.height); e = true }
                        }
                        guideEdge = e
                    }
                    cur = n
                    vm.updateTransform(n)
                }
                guideX = false; guideY = false; guideEdge = false
            }
        },
    ) {
        val r = frameRectOf(size, aspect)
        if (r.width <= 0f) return@Canvas
        val t = vm.transformOf(c)
        val pts = clipCorners(t, r, clipAspect)
        val path = Path().apply { moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) }; close() }
        drawPath(path, Color(0x99000000), style = Stroke(3.dp.toPx()))
        drawPath(path, White, style = Stroke(1.5.dp.toPx()))
        pts.forEach { drawCircle(White, 4.dp.toPx(), it) }
        val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
        if (guideX) drawLine(Color(0xCCFFFFFF), Offset(r.center.x, r.top), Offset(r.center.x, r.bottom), 1.dp.toPx(), pathEffect = dash)
        if (guideY) drawLine(Color(0xCCFFFFFF), Offset(r.left, r.center.y), Offset(r.right, r.center.y), 1.dp.toPx(), pathEffect = dash)
        // Frame outline so you can see what ends up in the movie.
        drawRect(if (guideEdge) White else Color(0x66FFFFFF), r.topLeft, r.size, style = Stroke((if (guideEdge) 2 else 1).dp.toPx()))
    }
}

// ================================================================== custom curve editor

/** Named Bézier presets (x1, y1, x2, y2), including overshoot / anticipation shapes. */
val CURVE_PRESETS: List<Pair<String, FloatArray>> = listOf(
    "Linear" to floatArrayOf(0f, 0f, 1f, 1f),
    "Smooth" to floatArrayOf(0.45f, 0f, 0.55f, 1f),
    "Ease in" to floatArrayOf(0.42f, 0f, 1f, 1f),
    "Ease out" to floatArrayOf(0f, 0f, 0.58f, 1f),
    "Expo in" to floatArrayOf(0.7f, 0f, 0.84f, 0f),
    "Expo out" to floatArrayOf(0.16f, 1f, 0.3f, 1f),
    "Expo both" to floatArrayOf(0.87f, 0f, 0.13f, 1f),
    "Snap" to floatArrayOf(0.9f, 0f, 0.1f, 1f),
    "Overshoot" to floatArrayOf(0.34f, 1.56f, 0.64f, 1f),
    "Anticipate" to floatArrayOf(0.36f, 0f, 0.66f, -0.56f),
    "Back both" to floatArrayOf(0.68f, -0.6f, 0.32f, 1.6f),
)

private const val CURVE_Y_MIN = -0.6f
private const val CURVE_Y_MAX = 1.6f

/**
 * After Effects / CSS-style cubic-Bézier editor: drag the two handles; handles above or below the
 * box make the value overshoot or wind up before it moves. A dot replays the motion live.
 */
@Composable
fun CurveEditorDialog(
    initial: FloatArray,
    subtitle: String,
    onDismiss: () -> Unit,
    onApplyAll: ((FloatArray) -> Unit)? = null,
    onApply: (FloatArray) -> Unit,
) {
    var h by remember { mutableStateOf(initial.copyOf()) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.width(340.dp).clip(RoundedCornerShape(20.dp)).background(PanelBg).padding(16.dp),
        ) {
            Text("Custom curve", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = White)
            Text(subtitle, fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
            BezierGraph(h, Modifier.fillMaxWidth().aspectRatio(0.85f)) { h = it }
            MotionPreview(h)
            Text(
                "cubic-bezier(%.2f, %.2f, %.2f, %.2f)".format(h[0], h[1], h[2], h[3]),
                fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 6.dp),
            )
            LazyRow(
                Modifier.padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(CURVE_PRESETS.size) { i ->
                    val (name, v) = CURVE_PRESETS[i]
                    val on = v.contentEquals(h)
                    Column(
                        Modifier.clip(RoundedCornerShape(10.dp)).background(if (on) White else ChipBg)
                            .pointerInput(i) { detectTapGestures { h = v.copyOf() } }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Canvas(Modifier.size(26.dp)) { drawBezier(v, if (on) Bg else White, 1.5.dp.toPx(), 0.2f) }
                        Text(name, fontSize = 10.sp, color = if (on) Bg else White)
                    }
                }
            }
            Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel", color = Muted) }
                Spacer(Modifier.weight(1f))
                if (onApplyAll != null) {
                    androidx.compose.material3.TextButton(onClick = { onApplyAll(h) }) { Text("All keys", color = White) }
                }
                androidx.compose.material3.TextButton(onClick = { onApply(h) }) {
                    Text("Apply", color = White, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}


/** Draws a unit Bézier into the scope with [pad] fraction of padding (preset thumbnails). */
private fun DrawScope.drawBezier(v: FloatArray, color: Color, stroke: Float, pad: Float) {
    val ys = (0..32).map { i -> bezierPoint(v, i / 32f) }
    val lo = minOf(0f, ys.minOf { it.y })
    val hi = maxOf(1f, ys.maxOf { it.y })
    val path = Path()
    ys.forEachIndexed { i, pt ->
        val x = size.width * (pad / 2 + (1 - pad) * pt.x)
        val y = size.height * (pad / 2 + (1 - pad) * (1f - (pt.y - lo) / (hi - lo)))
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, color, style = Stroke(stroke))
}

/** Point on the Bézier at parameter [t] (x = time, y = progress). */
private fun bezierPoint(v: FloatArray, t: Float): Offset {
    val u = 1f - t
    val b1 = 3 * u * u * t
    val b2 = 3 * u * t * t
    val b3 = t * t * t
    return Offset(b1 * v[0] + b2 * v[2] + b3, b1 * v[1] + b2 * v[3] + b3)
}

@Composable
private fun BezierGraph(h: FloatArray, modifier: Modifier, onChange: (FloatArray) -> Unit) {
    val cur by rememberUpdatedState(h)
    val change by rememberUpdatedState(onChange)
    Canvas(
        modifier.pointerInput(Unit) {
            val pad = 14.dp.toPx()
            fun toPx(x: Float, y: Float) = Offset(
                pad + x * (size.width - 2 * pad),
                pad + (CURVE_Y_MAX - y) / (CURVE_Y_MAX - CURVE_Y_MIN) * (size.height - 2 * pad),
            )
            fun fromPx(o: Offset) = Offset(
                ((o.x - pad) / (size.width - 2 * pad)).coerceIn(0f, 1f),
                (CURVE_Y_MAX - (o.y - pad) / (size.height - 2 * pad) * (CURVE_Y_MAX - CURVE_Y_MIN)).coerceIn(CURVE_Y_MIN, CURVE_Y_MAX),
            )
            awaitEachGesture {
                val down = awaitFirstDown()
                val v = cur
                val d1 = (toPx(v[0], v[1]) - down.position).getDistance()
                val d2 = (toPx(v[2], v[3]) - down.position).getDistance()
                val which = if (d1 <= d2) 0 else 1
                while (true) {
                    val e = awaitPointerEvent()
                    val ch = e.changes.firstOrNull() ?: break
                    if (!ch.pressed) break
                    ch.consume()
                    val q = fromPx(ch.position)
                    val n = cur.copyOf()
                    // Round to 0.01 so the numbers stay tidy; snap near the box edges.
                    fun tidy(f: Float): Float {
                        val r = (f * 100f).roundToInt() / 100f
                        return when { abs(r) < 0.02f -> 0f; abs(r - 1f) < 0.02f -> 1f; else -> r }
                    }
                    n[which * 2] = tidy(q.x)
                    n[which * 2 + 1] = tidy(q.y)
                    change(n)
                }
            }
        },
    ) {
        val pad = 14.dp.toPx()
        fun toPx(x: Float, y: Float) = Offset(
            pad + x * (size.width - 2 * pad),
            pad + (CURVE_Y_MAX - y) / (CURVE_Y_MAX - CURVE_Y_MIN) * (size.height - 2 * pad),
        )
        // Unit box and quarter grid.
        val a = toPx(0f, 1f)
        val b = toPx(1f, 0f)
        for (i in 1..3) {
            val x = a.x + (b.x - a.x) * i / 4f
            val y = a.y + (b.y - a.y) * i / 4f
            drawLine(Color(0xFF222222), Offset(x, a.y), Offset(x, b.y), 1f)
            drawLine(Color(0xFF222222), Offset(a.x, y), Offset(b.x, y), 1f)
        }
        drawRect(Color(0xFF444444), a, Size(b.x - a.x, b.y - a.y), style = Stroke(1.dp.toPx()))
        drawLine(
            Color(0xFF3A3A3A), b.copy(x = a.x), a.copy(x = b.x), 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
        )
        // Curve
        val path = Path()
        for (i in 0..96) {
            val pt = bezierPoint(h, i / 96f)
            val px = toPx(pt.x, pt.y)
            if (i == 0) path.moveTo(px.x, px.y) else path.lineTo(px.x, px.y)
        }
        drawPath(path, White, style = Stroke(2.5.dp.toPx()))
        // Handles
        val p0 = toPx(0f, 0f)
        val p3 = toPx(1f, 1f)
        val h1 = toPx(h[0], h[1])
        val h2 = toPx(h[2], h[3])
        drawLine(Muted, p0, h1, 1.5.dp.toPx())
        drawLine(Muted, p3, h2, 1.5.dp.toPx())
        drawCircle(White, 3.dp.toPx(), p0)
        drawCircle(White, 3.dp.toPx(), p3)
        for (hp in listOf(h1, h2)) {
            drawCircle(Bg, 10.dp.toPx(), hp)
            drawCircle(White, 10.dp.toPx(), hp, style = Stroke(2.dp.toPx()))
            drawCircle(White, 3.dp.toPx(), hp)
        }
    }
}

/** A dot that replays the motion (top) next to a linear reference (bottom). */
@Composable
private fun MotionPreview(h: FloatArray) {
    val tr = androidx.compose.animation.core.rememberInfiniteTransition(label = "curve")
    val t by tr.animateFloat(
        0f, 1.35f,
        androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween<Float>(1500, easing = androidx.compose.animation.core.LinearEasing),
        ),
        label = "t",
    )
    Canvas(Modifier.fillMaxWidth().height(34.dp).padding(top = 8.dp)) {
        val u = t.coerceIn(0f, 1f)
        val e = Ease.bezier(h[0], h[1], h[2], h[3], u)
        val pad = 10.dp.toPx()
        val w = size.width - 2 * pad
        val y1 = size.height * 0.3f
        val y2 = size.height * 0.8f
        drawLine(Color(0xFF2A2A2A), Offset(pad, y1), Offset(pad + w, y1), 2.dp.toPx())
        drawLine(Color(0xFF1E1E1E), Offset(pad, y2), Offset(pad + w, y2), 1.dp.toPx())
        drawCircle(White, 6.dp.toPx(), Offset(pad + w * e, y1))
        drawCircle(Dim, 3.dp.toPx(), Offset(pad + w * u, y2))
    }
}
