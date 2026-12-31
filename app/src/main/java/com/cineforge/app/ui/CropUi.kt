package com.cineforge.app.ui

import com.cineforge.app.safeIn
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.CROP_BOX_TRACKS
import com.cineforge.app.engine.ClipTransform
import com.cineforge.app.engine.CompositionFactory
import com.cineforge.app.engine.Geometry
import com.cineforge.app.model.VideoClip
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Grid shown on the crop box: 0 none, 1 rule of thirds (box drag), 2 fine (dial). */
private val cropGrid = mutableIntStateOf(0)

private class CropMode(val label: String, val glyph: Glyph, val track: String, val max: Float,
                       val get: (ClipTransform) -> Float, val set: (ClipTransform, Float) -> ClipTransform)

private val CROP_MODES = listOf(
    CropMode("Straighten", Glyph.LEVEL, "tx.str", Geometry.MAX_STRAIGHTEN, { it.straighten }, { t, v -> t.copy(straighten = v) }),
    CropMode("Horizontal", Glyph.KEY_H, "tx.ph", Geometry.MAX_PERSP, { it.perspH }, { t, v -> t.copy(perspH = v) }),
    CropMode("Vertical", Glyph.KEY_V, "tx.pv", Geometry.MAX_PERSP, { it.perspV }, { t, v -> t.copy(perspV = v) }),
)

private class AspectPreset(val label: String, val ratio: (VideoClip, ClipTransform, EditorViewModel) -> Float)

private val ASPECT_PRESETS = listOf(
    AspectPreset("Free") { _, _, _ -> 0f },
    AspectPreset("Original") { c, t, vm -> vm.sourceSize(c).let { (w, h) -> Geometry.orientedSize(t, w, h).let { it.first / it.second } } },
    AspectPreset("Frame") { _, _, vm -> vm.project?.let { com.cineforge.app.model.Project.aspectRatio(it.aspect) } ?: (16f / 9f) },
    AspectPreset("16:9") { _, _, _ -> 16f / 9f },
    AspectPreset("9:16") { _, _, _ -> 9f / 16f },
    AspectPreset("4:3") { _, _, _ -> 4f / 3f },
    AspectPreset("3:4") { _, _, _ -> 3f / 4f },
    AspectPreset("4:5") { _, _, _ -> 4f / 5f },
    AspectPreset("1:1") { _, _, _ -> 1f },
    AspectPreset("2.39:1") { _, _, _ -> 2.39f },
    AspectPreset("1.85:1") { _, _, _ -> 1.85f },
)

private fun haptic(view: View, strong: Boolean) {
    val c = when {
        Build.VERSION.SDK_INT >= 34 && strong -> HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
        Build.VERSION.SDK_INT >= 34 -> HapticFeedbackConstants.SEGMENT_TICK
        strong -> HapticFeedbackConstants.VIRTUAL_KEY
        else -> HapticFeedbackConstants.CLOCK_TICK
    }
    view.performHapticFeedback(c)
}

/** Samsung-Gallery-style crop editor, black and white: presets, tools, three round modes, a ruler dial. */
@Composable
fun CropPanel(vm: EditorViewModel, c: VideoClip) {
    var mode by remember { mutableIntStateOf(0) }
    val t = vm.transformOf(c)
    val m = CROP_MODES[mode]
    Column(Modifier.panelScroll().padding(top = 8.dp, bottom = 10.dp)) {
        // Aspect presets
        val selectedPreset = ASPECT_PRESETS.indexOfFirst { p ->
            val r = p.ratio(c, t, vm)
            if (t.cropAspect <= 0f) r == 0f else r > 0f && abs(r - t.cropAspect) < 1e-3f
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { NoneTool(vm.cropPlain(c)) }
            items(ASPECT_PRESETS.size) { i ->
                val p = ASPECT_PRESETS[i]
                Pill(p.label, i == selectedPreset) {
                    val r = p.ratio(c, vm.transformOf(c), vm)
                    if (r <= 0f) vm.setCropAspect(0f, free = true) else vm.setCropAspect(r)
                }
            }
        }
        // Tools
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, start = 12.dp, end = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolChip("Auto", Glyph.AI, busy = vm.autoStraightening) { vm.autoStraighten() }
            ToolChip("Rotate", Glyph.ROTATE) { vm.cropRotate() }
            ToolChip("Flip H", Glyph.FLIP_H, selected = t.mirrorH) { vm.cropMirrorH() }
            ToolChip("Flip V", Glyph.FLIP_V, selected = t.mirrorV) { vm.cropMirrorV() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Box", fontSize = 11.sp, color = Muted)
                KeyControls(vm, *CROP_BOX_TRACKS.toTypedArray())
            }
        }
        // Three round mode buttons
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp, Alignment.CenterHorizontally),
        ) {
            CROP_MODES.forEachIndexed { i, cm ->
                ModeButton(cm, cm.get(t), i == mode, keyed = c.track(cm.track) != null) { mode = i }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(m.label, fontSize = 12.sp, color = Muted)
            Spacer(Modifier.width(6.dp))
            Text("%+.1f°".format(m.get(t)), fontSize = 12.sp, color = White, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            KeyControls(vm, m.track)
        }
        RulerDial(
            value = m.get(t),
            max = m.max,
            modifier = Modifier.fillMaxWidth().height(46.dp),
            key = mode,
            onActive = { active -> cropGrid.intValue = if (active) 2 else 0 },
        ) { v -> vm.updateTransform(m.set(vm.transformOf(vm.selectedClip ?: c), v)) }
    }
}

@Composable
private fun ToolChip(label: String, glyph: Glyph, selected: Boolean = false, busy: Boolean = false, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(if (selected) White else ChipBg),
            contentAlignment = Alignment.Center,
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(16.dp), color = White, strokeWidth = 2.dp)
            else GlyphIcon(glyph, Modifier.size(18.dp), color = if (selected) Bg else White)
        }
        Text(label, fontSize = 10.sp, color = if (selected) White else Muted, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun ModeButton(m: CropMode, v: Float, selected: Boolean, keyed: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(50.dp).clip(CircleShape)
                .background(if (selected) White else Color.Transparent)
                .border(1.5.dp, if (selected) White else if (v != 0f) Muted else Dim, CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (v != 0f) {
                Text(
                    "${v.roundToInt()}", fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    color = if (selected) Bg else White,
                )
            } else {
                GlyphIcon(m.glyph, Modifier.size(22.dp), color = if (selected) Bg else White)
            }
            if (keyed) {
                Canvas(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(6.dp)) {
                    val r = size.minDimension / 2f
                    val p = Path().apply {
                        moveTo(center.x, center.y - r); lineTo(center.x + r, center.y)
                        lineTo(center.x, center.y + r); lineTo(center.x - r, center.y); close()
                    }
                    drawPath(p, if (selected) Bg else White)
                }
            }
        }
    }
}

/**
 * Ruler dial: drag (or fling) the scale under the fixed centre mark. Minor tick every degree, major
 * every 5° with labels every 10°. A haptic tick at every 5° and a firmer one at 0°, where the dial
 * also gently catches. Double-tap to zero.
 */
@Composable
fun RulerDial(
    value: Float,
    max: Float,
    modifier: Modifier,
    key: Any = Unit,
    onActive: (Boolean) -> Unit = {},
    onChange: (Float) -> Unit,
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val cur by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    var fling by remember { mutableStateOf<Job?>(null) }
    val pxPerDeg = with(androidx.compose.ui.platform.LocalDensity.current) { 11.dp.toPx() }

    Canvas(
        modifier
            .pointerInput(key) { detectTapGestures(onDoubleTap = { fling?.cancel(); change(0f); haptic(view, true) }) }
            .pointerInput(key, max) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    fling?.cancel()
                    var raw = cur
                    var last = cur
                    var moved = false
                    val vt = VelocityTracker()
                    fun emit(nv: Float) {
                        val clamped = nv.safeIn(-max, max)
                        // Gentle detent at zero.
                        val shown = if (abs(clamped) < 0.35f) 0f else (clamped * 10f).roundToInt() / 10f
                        if (shown != last) {
                            val crossed5 = floor(last / 5f) != floor(shown / 5f) || (shown % 5f == 0f && last % 5f != 0f)
                            if (shown == 0f && last != 0f) haptic(view, true)
                            else if (crossed5) haptic(view, false)
                            last = shown
                            change(shown)
                        }
                    }
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull() ?: break
                        if (!ch.pressed) break
                        val dx = ch.positionChange().x
                        if (!moved && abs(dx) > 0.5f) { moved = true; onActive(true) }
                        if (moved) {
                            vt.addPosition(ch.uptimeMillis, ch.position)
                            raw = (raw - dx / pxPerDeg).safeIn(-max, max)
                            emit(raw)
                            ch.consume()
                        }
                    }
                    if (!moved) return@awaitEachGesture
                    val vx = vt.calculateVelocity().x
                    if (abs(vx) > 300f) {
                        fling = scope.launch {
                            val st = AnimationState(initialValue = raw, initialVelocity = -vx / pxPerDeg)
                            st.animateDecay(exponentialDecay(frictionMultiplier = 3f)) {
                                if (abs(this.value) >= max) cancelAnimation()
                                emit(this.value)
                            }
                            onActive(false)
                        }
                    } else {
                        onActive(false)
                    }
                }
            },
    ) {
        val cx = size.width / 2f
        val mid = size.height * 0.62f
        val first = floor((value - cx / pxPerDeg)).toInt() - 1
        val lastTick = (value + cx / pxPerDeg).toInt() + 1
        for (d in first..lastTick) {
            if (d < -max - 0.001f || d > max + 0.001f) continue
            val x = cx + (d - value) * pxPerDeg
            val fade = (1f - abs(x - cx) / cx).coerceIn(0f, 1f)
            val major = d % 5 == 0
            val h = if (major) 14.dp.toPx() else 7.dp.toPx()
            val col = White.copy(alpha = (0.25f + 0.6f * fade) * (if (major) 1f else 0.7f))
            drawLine(col, Offset(x, mid - h / 2f), Offset(x, mid + h / 2f), (if (major) 1.6.dp else 1.dp).toPx(), StrokeCap.Round)
            if (d % 10 == 0) {
                val txt = if (d == 0) "0" else "$d"
                drawContext.canvas.nativeCanvas.drawText(
                    txt, x, mid - 12.dp.toPx(),
                    android.graphics.Paint().apply {
                        isAntiAlias = true
                        textAlign = android.graphics.Paint.Align.CENTER
                        textSize = 9.sp.toPx()
                        color = android.graphics.Color.argb((255 * (0.3f + 0.6f * fade)).toInt(), 255, 255, 255)
                    },
                )
            }
        }
        // Centre mark
        drawLine(White, Offset(cx, mid - 12.dp.toPx()), Offset(cx, mid + 12.dp.toPx()), 2.5.dp.toPx(), StrokeCap.Round)
        val p = Path().apply {
            moveTo(cx - 4.dp.toPx(), size.height - 1.dp.toPx()); lineTo(cx + 4.dp.toPx(), size.height - 1.dp.toPx())
            lineTo(cx, size.height - 6.dp.toPx()); close()
        }
        drawPath(p, White)
    }
}

// ================================================================== on-preview crop box

private enum class Hit { NONE, TL, TR, BR, BL, L, T, R, B, MOVE }

/**
 * The crop box over the whole warped picture: drag corners / edges / the box (it stops at the
 * picture's edge), outside dimmed, rule-of-thirds while dragging, fine grid while turning the dial.
 */
@Composable
fun CropOverlay(vm: EditorViewModel, modifier: Modifier) {
    val p = vm.project ?: return
    val c = vm.selectedClip ?: return
    val (cw, ch) = CompositionFactory.canvasSize(p.aspect, 1080)
    val frameAspect = cw.toFloat() / ch
    val tNow by rememberUpdatedState(vm.transformOf(c))
    val clipNow by rememberUpdatedState(c)

    // Warped px → screen: centre of frame + u·S
    fun scaleOf(r: Rect, t: ClipTransform): Float {
        val (sw, sh) = vm.sourceSize(clipNow)
        val (oW, oH) = Geometry.orientedSize(t, sw, sh)
        val fit = min(cw / oW, ch / oH)
        return fit * Geometry.EDIT_ZOOM * r.width / cw
    }

    Canvas(
        modifier.pointerInput(frameAspect, c.id) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val r = frameRectOf(size.toSize(), frameAspect)
                val t0 = tNow
                val (sw, sh) = vm.sourceSize(clipNow)
                val (oW, oH) = Geometry.orientedSize(t0, sw, sh)
                val s = scaleOf(r, t0)
                val start = Geometry.effectiveRect(t0, oW, oH)
                fun toScreen(x: Double, y: Double) = Offset(r.center.x + x.toFloat() * s, r.center.y + y.toFloat() * s)
                val tl = toScreen(start[0], start[1]); val br = toScreen(start[2], start[3])
                val pos = down.position
                val tolC = 30.dp.toPx(); val tolE = 22.dp.toPx()
                fun near(a: Offset) = (a - pos).getDistance() < tolC
                val hit = when {
                    near(tl) -> Hit.TL
                    near(Offset(br.x, tl.y)) -> Hit.TR
                    near(br) -> Hit.BR
                    near(Offset(tl.x, br.y)) -> Hit.BL
                    abs(pos.x - tl.x) < tolE && pos.y in tl.y..br.y -> Hit.L
                    abs(pos.x - br.x) < tolE && pos.y in tl.y..br.y -> Hit.R
                    abs(pos.y - tl.y) < tolE && pos.x in tl.x..br.x -> Hit.T
                    abs(pos.y - br.y) < tolE && pos.x in tl.x..br.x -> Hit.B
                    pos.x in tl.x..br.x && pos.y in tl.y..br.y -> Hit.MOVE
                    else -> Hit.NONE
                }
                if (hit == Hit.NONE) return@awaitEachGesture
                down.consume()
                cropGrid.intValue = 1
                var total = Offset.Zero
                var valid = start
                val aspect = t0.cropAspect.toDouble() // picture width / height (warped px)
                val minW = 0.06 * oW; val minH = 0.06 * oH
                while (true) {
                    val ev = awaitPointerEvent()
                    val chg = ev.changes.firstOrNull() ?: break
                    if (!chg.pressed) break
                    total += chg.positionChange()
                    chg.consume()
                    val dx = total.x / s.toDouble(); val dy = total.y / s.toDouble()
                    var x0 = start[0]; var y0 = start[1]; var x1 = start[2]; var y1 = start[3]
                    when (hit) {
                        Hit.MOVE -> { x0 += dx; x1 += dx; y0 += dy; y1 += dy }
                        Hit.TL -> { x0 += dx; y0 += dy }
                        Hit.TR -> { x1 += dx; y0 += dy }
                        Hit.BR -> { x1 += dx; y1 += dy }
                        Hit.BL -> { x0 += dx; y1 += dy }
                        Hit.L -> x0 += dx
                        Hit.R -> x1 += dx
                        Hit.T -> y0 += dy
                        Hit.B -> y1 += dy
                        Hit.NONE -> {}
                    }
                    if (hit != Hit.MOVE) {
                        // Minimum size, never inverted.
                        if (x1 - x0 < minW) { if (hit in setOf(Hit.TL, Hit.BL, Hit.L)) x0 = x1 - minW else x1 = x0 + minW }
                        if (y1 - y0 < minH) { if (hit in setOf(Hit.TL, Hit.TR, Hit.T)) y0 = y1 - minH else y1 = y0 + minH }
                        if (aspect > 0) {
                            val cxm = (start[0] + start[2]) / 2; val cym = (start[1] + start[3]) / 2
                            when (hit) {
                                Hit.L, Hit.R -> { val hh = (x1 - x0) / aspect / 2; y0 = cym - hh; y1 = cym + hh }
                                Hit.T, Hit.B -> { val hw = (y1 - y0) * aspect / 2; x0 = cxm - hw; x1 = cxm + hw }
                                else -> {
                                    // Corner: keep the shape, anchored at the opposite corner.
                                    val w = x1 - x0; val h = y1 - y0
                                    val nw = max(w, h * aspect); val nh = nw / aspect
                                    when (hit) {
                                        Hit.TL -> { x0 = x1 - nw; y0 = y1 - nh }
                                        Hit.TR -> { x1 = x0 + nw; y0 = y1 - nh }
                                        Hit.BR -> { x1 = x0 + nw; y1 = y0 + nh }
                                        else -> { x0 = x1 - nw; y1 = y0 + nh }
                                    }
                                }
                            }
                        }
                    }
                    // Inside the oriented frame box, then inside the warped picture.
                    val hw0 = oW / 2.0; val hh0 = oH / 2.0
                    if (hit == Hit.MOVE) {
                        val w = x1 - x0; val h = y1 - y0
                        x0 = x0.safeIn(-hw0, hw0 - w); x1 = x0 + w
                        y0 = y0.safeIn(-hh0, hh0 - h); y1 = y0 + h
                    } else {
                        x0 = x0.coerceAtLeast(-hw0); y0 = y0.coerceAtLeast(-hh0)
                        x1 = x1.coerceAtMost(hw0); y1 = y1.coerceAtMost(hh0)
                    }
                    val want = doubleArrayOf(x0, y0, x1, y1)
                    valid = Geometry.constrainMove(t0, oW, oH, valid, want)
                    val f = Geometry.toFractions(valid, oW, oH)
                    vm.updateTransform(vm.transformOf(clipNow).copy(cropX0 = f[0], cropY0 = f[1], cropX1 = f[2], cropY1 = f[3]))
                }
                cropGrid.intValue = 0
            }
        },
    ) {
        val r = frameRectOf(size, frameAspect)
        if (r.width <= 0f) return@Canvas
        val t = vm.transformOf(c)
        val (sw, sh) = vm.sourceSize(c)
        val (oW, oH) = Geometry.orientedSize(t, sw, sh)
        val s = scaleOf(r, t)
        val e = Geometry.effectiveRect(t, oW, oH)
        val box = Rect(
            r.center.x + e[0].toFloat() * s, r.center.y + e[1].toFloat() * s,
            r.center.x + e[2].toFloat() * s, r.center.y + e[3].toFloat() * s,
        )
        // Dim everything outside the box.
        val dim = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(0f, 0f, size.width, size.height))
            addRect(box)
        }
        drawPath(dim, Color(0xB3000000))
        // Grid
        val g = cropGrid.intValue
        if (g > 0) {
            val n = if (g == 1) 3 else 9
            val a = if (g == 1) 0.55f else 0.28f
            for (i in 1 until n) {
                val x = box.left + box.width * i / n
                val y = box.top + box.height * i / n
                drawLine(White.copy(alpha = a), Offset(x, box.top), Offset(x, box.bottom), 1.dp.toPx())
                drawLine(White.copy(alpha = a), Offset(box.left, y), Offset(box.right, y), 1.dp.toPx())
            }
        }
        drawRect(White, box.topLeft, box.size, style = Stroke(1.5.dp.toPx()))
        // Corner brackets + edge bars
        val L = min(22.dp.toPx(), min(box.width, box.height) / 3f)
        val w = 3.5.dp.toPx()
        fun bracket(o: Offset, sx: Float, sy: Float) {
            drawLine(White, o, Offset(o.x + sx * L, o.y), w, StrokeCap.Square)
            drawLine(White, o, Offset(o.x, o.y + sy * L), w, StrokeCap.Square)
        }
        bracket(box.topLeft, 1f, 1f); bracket(Offset(box.right, box.top), -1f, 1f)
        bracket(box.bottomRight, -1f, -1f); bracket(Offset(box.left, box.bottom), 1f, -1f)
        val e2 = 9.dp.toPx()
        drawLine(White, Offset(box.center.x - e2, box.top), Offset(box.center.x + e2, box.top), w)
        drawLine(White, Offset(box.center.x - e2, box.bottom), Offset(box.center.x + e2, box.bottom), w)
        drawLine(White, Offset(box.left, box.center.y - e2), Offset(box.left, box.center.y + e2), w)
        drawLine(White, Offset(box.right, box.center.y - e2), Offset(box.right, box.center.y + e2), w)
    }
}
