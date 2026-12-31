package com.cineforge.app.ui

import com.cineforge.app.safeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.ScopeMode
import com.cineforge.app.engine.Scopes
import com.cineforge.app.engine.Zones
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Tests: opens this tab. */
internal var gradeTab by androidx.compose.runtime.mutableStateOf<Int?>(null)
/** The open tab (the panel is as tall as it needs). */
internal var gradeRoomTab by mutableIntStateOf(0)

/** The colour room: four wheels, HDR zones, skin tones and curves behind one row of tabs. */
@Composable
fun GradeRoom(vm: EditorViewModel) {
    val tab = gradeTab ?: gradeRoomTab
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xFF1A1A1A)).padding(3.dp)) {
            listOf("Wheels", "HDR zones", "Skin", "Curves").forEachIndexed { i, n ->
                Box(Modifier.weight(1f).height(28.dp).clip(RoundedCornerShape(11.dp)).background(if (tab == i) White else Color.Transparent).clickable { gradeRoomTab = i }, contentAlignment = Alignment.Center) {
                    Text(n, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (tab == i) Bg else Muted, maxLines = 1)
                }
            }
        }
        Box(Modifier.weight(1f)) { when (tab) { 0 -> WheelsTab(vm); 1 -> ZonesTab(vm); 2 -> SkinTab(vm); else -> CurvesPanel(vm) } }
    }
}

// ------------------------------------------------------------------ wheels

@Composable
private fun WheelsTab(vm: EditorViewModel) {
    val p = vm.params
    var wheel by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.panelScroll().padding(bottom = 12.dp)) {
        // One wheel at a time, so the picture has room.
        val all = listOf(p.lift, p.gamma, p.gain, p.offset); val names = listOf("Lift", "Gamma", "Gain", "Offset"); val what = listOf("shadows", "mids", "highlights", "everything")
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(180.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(116.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                names.forEachIndexed { i, n ->
                    Row(Modifier.fillMaxWidth().height(38.dp).clip(RoundedCornerShape(12.dp)).background(if (wheel == i) White else Color.Transparent).clickable { wheel = i }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(n, fontSize = 13.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold, color = if (wheel == i) Bg else White)
                            Text(what[i], fontSize = 10.sp, lineHeight = 12.sp, color = if (wheel == i) Color(0xFF555555) else Dim)
                        }
                        if (all[i].any { it != 0f }) Box(Modifier.size(6.dp).clip(androidx.compose.foundation.shape.CircleShape).background(if (wheel == i) Bg else White))
                    }
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Column(Modifier.align(Alignment.TopEnd).padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.End) {
                    NoneGrade(vm) { val z = List(4) { 0f }; it.copy(lift = z, gamma = z, gain = z, offset = z) }
                    ResetOne(all[wheel].any { it != 0f }) { val z = List(4) { 0f }; val q = vm.params; vm.update(when (wheel) { 0 -> q.copy(lift = z); 1 -> q.copy(gamma = z); 2 -> q.copy(gain = z); else -> q.copy(offset = z) }) }
                }
                androidx.compose.runtime.key(wheel) { BigWheel(names[wheel], all[wheel]) { v -> val q = vm.params; vm.update(when (wheel) { 0 -> q.copy(lift = v); 1 -> q.copy(gamma = v); 2 -> q.copy(gain = v); else -> q.copy(offset = v) }) } }
            }
        }
        ValueSlider("Contrast", "%+d".format((p.contrast * 100).roundToInt()), p.contrast, -1f..1f, trailing = { KeyControls(vm, "contrast") }) { vm.update(vm.params.copy(contrast = it)) }
        ValueSlider("Saturation", "%+d".format((p.saturation * 100).roundToInt()), p.saturation, -1f..1f, trailing = { KeyControls(vm, "saturation") }) { vm.update(vm.params.copy(saturation = it)) }
        Text("Dot = colour, outer ring = brightness. Double-tap either to reset it.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 4.dp))
    }
}

/**
 * A large colour wheel. Dragging inside moves the dot from where it is (never a jump), at half the finger's
 * speed for fine work; dragging the ring turns the brightness. [v] = r, g, b, master.
 */
@Composable
private fun BigWheel(name: String, v: List<Float>, onChange: (List<Float>) -> Unit) {
    val cur by rememberUpdatedState(v)
    val send by rememberUpdatedState(onChange)
    var mine by remember { androidx.compose.runtime.mutableStateOf(false) }
    if (mine) androidx.compose.runtime.SideEffect { Adjusting.show(name, "%+.2f   R%+.2f G%+.2f B%+.2f".format(v[3], v[0], v[1], v[2]), -1f) }
    DisposableEffect(Unit) { onDispose { if (mine) Adjusting.on = false } }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val last = remember { longArrayOf(0L, 0L) }
        Canvas(Modifier.width(158.dp).aspectRatio(1f).pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(); down.consume()
                val c = Offset(size.width / 2f, size.height / 2f); val r = size.width / 2f; val inner = r - 17.dp.toPx()
                val ring = (down.position - c).getDistance() > inner + 2.dp.toPx()
                val slot = if (ring) 1 else 0
                if (down.uptimeMillis - last[slot] < 320) { last[slot] = 0; send(if (ring) cur.take(3) + 0f else listOf(0f, 0f, 0f, cur[3])) } else last[slot] = down.uptimeMillis
                var puck = rgbToPuck(cur[0], cur[1], cur[2]); var m = cur[3]; var was = down.position; var far = 0f
                try { while (true) {
                    val e = awaitPointerEvent(); val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed) break
                    ch.consume()
                    val d = ch.position - was; far += d.getDistance()
                    if (far < 3.dp.toPx()) continue
                    if (!mine) { mine = true; Adjusting.on = true }
                    if (ring) {
                        var a = atan2(ch.position.y - c.y, ch.position.x - c.x) - atan2(was.y - c.y, was.x - c.x)
                        if (a > PI) a -= (2 * PI).toFloat() else if (a < -PI) a += (2 * PI).toFloat()
                        m = (m + a / ARC).coerceIn(-1f, 1f)
                        send(cur.take(3) + if (kotlin.math.abs(m) < 0.008f) 0f else m)
                    } else {
                        puck += Offset(d.x, -d.y) / inner * 0.5f
                        val k = hypot(puck.x, puck.y); if (k > 1f) puck /= k
                        val (x, y, z) = puckToRgb(puck.x, puck.y)
                        send(listOf(x, y, z, cur[3]))
                    }
                    was = ch.position
                } } finally { if (mine) { mine = false; Adjusting.on = false } }
            }
        }) {
            val r = size.width / 2; val c = Offset(r, r); val rr = r - 5.dp.toPx(); val inner = r - 17.dp.toPx()
            // Brightness ring: a track with the change filled in from the top.
            val box = Size(rr * 2, rr * 2); val tl = Offset(c.x - rr, c.y - rr)
            drawArc(Color(0xFF2A2A2A), 135f, 270f, false, tl, box, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round))
            drawArc(White, -90f, v[3] * 135f, false, tl, box, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round))
            val a = (-90f + v[3] * 135f) * PI.toFloat() / 180f
            drawCircle(Bg, 8.dp.toPx(), Offset(c.x + cos(a) * rr, c.y + sin(a) * rr)); drawCircle(White, 6.dp.toPx(), Offset(c.x + cos(a) * rr, c.y + sin(a) * rr))
            // Hues where the dot pushes them: red at the top, green lower left, blue lower right.
            drawCircle(Brush.sweepGradient(
                0f to Color(0xFF7A4AC0), 30f / 360 to Color(0xFF4A5AC0), 90f / 360 to Color(0xFF4AB0B0), 150f / 360 to Color(0xFF4AB04A),
                210f / 360 to Color(0xFFB0B04A), 270f / 360 to Color(0xFFC04A4A), 330f / 360 to Color(0xFFB04AB0), 1f to Color(0xFF7A4AC0), center = c), inner, c, alpha = 0.8f)
            drawCircle(Brush.radialGradient(0f to Color(0xFF161616), 0.62f to Color(0xE6161616), 1f to Color(0x00161616), center = c, radius = inner), inner, c)
            drawLine(Color(0x2EFFFFFF), Offset(c.x - inner, c.y), Offset(c.x + inner, c.y)); drawLine(Color(0x2EFFFFFF), Offset(c.x, c.y - inner), Offset(c.x, c.y + inner))
            val p = rgbToPuck(v[0], v[1], v[2]); val o = Offset(c.x + p.x * inner, c.y - p.y * inner)
            if (p != Offset.Zero) drawLine(Color(0x99FFFFFF), c, o, 1.5f)
            drawCircle(Bg, 8.dp.toPx(), o); drawCircle(White, 6.dp.toPx(), o, style = Stroke(2.2.dp.toPx()))
        }
        Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Y" to v[3], "R" to v[0] + v[3], "G" to v[1] + v[3], "B" to v[2] + v[3]).forEach { (n, x) ->
                Text("$n${"%+.2f".format(x)}", fontSize = 9.sp, lineHeight = 11.sp, color = if (x == 0f) Dim else White, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
            }
        }
    }
}

private const val ARC = (135.0 * PI / 180.0).toFloat()

// ------------------------------------------------------------------ HDR zones

@Composable
private fun ZonesTab(vm: EditorViewModel) {
    val p = vm.params
    var sel by rememberSaveable { mutableIntStateOf(1) }
    val now by rememberUpdatedState(p.zoneExp)
    fun put(l: List<Float>, i: Int, v: Float) = List(5) { if (it == i) v else l.getOrElse(it) { 0f } }
    Column(Modifier.panelScroll().padding(bottom = 12.dp)) {
        val lo = -6.3f; val hi = 3.4f; val top = 2f
        Canvas(Modifier.padding(horizontal = 14.dp).fillMaxWidth().height(132.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF0E0E0E)).pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(); down.consume()
                val i = (0 until 5).minByOrNull { kotlin.math.abs((Zones.AT[it] - lo) / (hi - lo) * size.width - down.position.x) }!!
                sel = i
                var v = now.getOrElse(i) { 0f }; var was = down.position; var far = 0f
                while (true) {
                    val e = awaitPointerEvent(); val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed) break
                    ch.consume(); far += (ch.position - was).getDistance()
                    if (far > 4.dp.toPx()) { v = (v - (ch.position.y - was.y) / size.height * 2 * top).safeIn(-top, top); vm.update(vm.params.copy(zoneExp = put(now, i, if (kotlin.math.abs(v) < 0.04f) 0f else v))) }
                    was = ch.position
                }
            }
        }) {
            fun x(s: Float) = (s - lo) / (hi - lo) * size.width
            fun y(e: Float) = size.height * (0.5f - e / (2 * top))
            // What each part of the picture is: from black to the brightest lights.
            drawRect(Brush.horizontalGradient(listOf(Color(0xFF000000), Color(0xFF101010), Color(0xFF3A3A3A), Color(0xFF8A8A8A), Color(0xFFE8E8E8))), Offset(0f, size.height - 9.dp.toPx()), Size(size.width, 9.dp.toPx()))
            for (s in -6..3) drawLine(Color(0x14FFFFFF), Offset(x(s.toFloat()), 0f), Offset(x(s.toFloat()), size.height))
            drawLine(Color(0x40FFFFFF), Offset(0f, y(0f)), Offset(size.width, y(0f)))
            // The chosen zone's reach.
            val a = if (sel == 0) lo else Zones.AT[sel - 1]; val b = if (sel == 4) hi else Zones.AT[sel + 1]
            drawRect(Brush.horizontalGradient(listOf(Color(0x00FFFFFF), Color(0x24FFFFFF), Color(0x00FFFFFF)), x(a), x(b)), Offset(x(a), 0f), Size(x(b) - x(a), size.height))
            val e = Zones.safe(p.zoneExp)
            fun at(s: Float): Float { var v = e[0]; for (i in 0 until 4) { val t = ((s - Zones.AT[i]) / (Zones.AT[i + 1] - Zones.AT[i])).coerceIn(0f, 1f); v += (e[i + 1] - v) * (t * t * (3 - 2 * t)) }; return v }
            val path = Path(); for (k in 0..80) { val s = lo + (hi - lo) * k / 80f; if (k == 0) path.moveTo(x(s), y(at(s))) else path.lineTo(x(s), y(at(s))) }
            drawPath(path, White, style = Stroke(2.dp.toPx()))
            for (i in 0 until 5) { val o = Offset(x(Zones.AT[i]), y(e[i])); drawCircle(Bg, 9.dp.toPx(), o); if (i == sel) drawCircle(White, 7.dp.toPx(), o) else drawCircle(White, 6.dp.toPx(), o, style = Stroke(2.dp.toPx())) }
        }
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Zones.NAMES.forEachIndexed { i, n ->
                val used = p.zoneExp.getOrElse(i) { 0f } != 0f || p.zoneSat.getOrElse(i) { 0f } != 0f || p.zoneWarm.getOrElse(i) { 0f } != 0f
                Box(Modifier.weight(1f).height(28.dp).clip(RoundedCornerShape(9.dp)).background(if (sel == i) White else ChipBg).clickable { sel = i }, contentAlignment = Alignment.Center) {
                    Text(n + if (used && sel != i) " •" else "", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (sel == i) Bg else White, maxLines = 1)
                }
            }
        }
        val z = p.zoneExp.getOrElse(sel) { 0f }; val s = p.zoneSat.getOrElse(sel) { 0f }; val w = p.zoneWarm.getOrElse(sel) { 0f }
        ValueSlider("Exposure", "%+.2f stops".format(z), z, -2f..2f) { vm.update(vm.params.copy(zoneExp = put(vm.params.zoneExp, sel, it))) }
        ValueSlider("Saturation", "%+d".format((s * 100).roundToInt()), s, -1f..1f) { vm.update(vm.params.copy(zoneSat = put(vm.params.zoneSat, sel, it))) }
        ValueSlider("Warmth", "%+d".format((w * 100).roundToInt()), w, -1f..1f) { vm.update(vm.params.copy(zoneWarm = put(vm.params.zoneWarm, sel, it))) }
        Text("Each zone changes only its own range of light. Steps that would flip light and dark are softened by themselves.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp))
    }
}

// ------------------------------------------------------------------ skin

@Composable
private fun SkinTab(vm: EditorViewModel) {
    val p = vm.params
    DisposableEffect(Unit) {
        val before = vm.scopeMode
        vm.scopeInPanel = true; vm.pickScope(ScopeMode.VECTORSCOPE)
        onDispose { vm.pickPoint = null; vm.scopeInPanel = false; vm.pickScope(before) }
    }
    Column(Modifier.panelScroll().padding(bottom = 12.dp)) {
        Row(Modifier.padding(horizontal = 14.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(124.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF0E0E0E)).padding(5.dp)) { VectorScope(vm, Modifier.fillMaxSize()) }
            Column(Modifier.padding(start = 12.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (vm.project?.isPhoto != true) {
                    Pill(if (vm.pickPoint == "skin") "Tap a cheek now…" else if (p.skinKey.size >= 2) "Pick another skin" else "Tap the skin", vm.pickPoint == "skin") { vm.pickPoint = if (vm.pickPoint == "skin") null else "skin" }
                    Pill("Only on people", p.skinPeople) { vm.update(vm.params.copy(skinPeople = !vm.params.skinPeople)) }
                }
                if (p.skinKey.size >= 2) Pill("All skin tones", false) { vm.update(vm.params.copy(skinKey = emptyList())) }
                Text("Natural skin of every colour sits on the line.", fontSize = 11.sp, color = Muted)
            }
        }
        @Composable
        fun S(n: String, key: String, v: Float, from: Float, set: (com.cineforge.app.engine.GradeParams, Float) -> com.cineforge.app.engine.GradeParams) =
            ValueSlider(n, if (from < 0f) "%+d".format((v * 100).roundToInt()) else "${(v * 100).roundToInt()}", v, from..1f, default = 0f, trailing = if (key.isEmpty()) null else ({ KeyControls(vm, key) })) { vm.update(set(vm.params, it)) }
        S("Onto the skin line", "skinLine", p.skinLine, 0f) { g, x -> g.copy(skinLine = x) }
        S("Hue: redder – yellower", "skinHue", p.skinHue, -1f) { g, x -> g.copy(skinHue = x) }
        S("Saturation", "skinSat", p.skinSat, -1f) { g, x -> g.copy(skinSat = x) }
        S("Brightness", "skinLum", p.skinLum, -1f) { g, x -> g.copy(skinLum = x) }
        if (p.skinKey.size >= 2) ValueSlider("Range", "${(p.skinRange * 100).roundToInt()}", p.skinRange, 0f..1f, default = 0.5f) { vm.update(vm.params.copy(skinRange = it)) }
        S("Even tone", "", p.skinEven, 0f) { g, x -> g.copy(skinEven = x) }
        S("Smooth", "", p.skinSmooth, 0f) { g, x -> g.copy(skinSmooth = x) }
    }
}

/** Colours of the picture as angle (hue) and distance (saturation), with the line natural skin sits on. */
@Composable
internal fun VectorScope(vm: EditorViewModel, modifier: Modifier) {
    val img = vm.scopeImage
    Canvas(modifier) {
        val grid = Color(0x33FFFFFF); val r = min(size.width, size.height) / 2f
        drawCircle(grid, r * 0.98f, center, style = Stroke(1f)); drawCircle(grid, r * 0.5f, center, style = Stroke(1f))
        drawLine(grid, Offset(center.x - r, center.y), Offset(center.x + r, center.y), 1f)
        drawLine(grid, Offset(center.x, center.y - r), Offset(center.x, center.y + r), 1f)
        if (img != null) drawImage(img, dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Medium)
        val sk = 123f * PI.toFloat() / 180f
        drawLine(White, center, Offset(center.x + cos(sk) * r, center.y - sin(sk) * r), 2.5f)
        Scopes.targets.forEach { (_, xy) -> val o = Offset(xy.first * size.width, xy.second * size.height); drawRect(grid, o - Offset(4f, 4f), Size(8f, 8f), style = Stroke(1f)) }
    }
}
