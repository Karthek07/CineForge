package com.cineforge.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.HSL_BANDS
import com.cineforge.app.engine.Scopes
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// ===================================================================== scopes

/** The scope picture with its graticule (lines and targets), drawn at any size. */
@Composable
fun ScopeView(vm: EditorViewModel, modifier: Modifier) {
    val img = vm.scopeImage
    val mode = vm.scopeMode
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xE6000000))) {
        if (img != null) Image(img, null, Modifier.fillMaxSize(), contentScale = if (mode == 3) ContentScale.Fit else ContentScale.FillBounds,
            filterQuality = FilterQuality.Low)
        Canvas(Modifier.fillMaxSize()) {
            if (mode == 3) {
                val s = minOf(size.width, size.height)
                val c = Offset(size.width / 2, size.height / 2)
                drawCircle(Color(0x55FFFFFF), s * 0.45f, c, style = Stroke(1f))
                drawCircle(Color(0x33FFFFFF), s * 0.225f, c, style = Stroke(1f))
                drawLine(Color(0x33FFFFFF), Offset(c.x - s / 2, c.y), Offset(c.x + s / 2, c.y))
                drawLine(Color(0x33FFFFFF), Offset(c.x, c.y - s / 2), Offset(c.x, c.y + s / 2))
                // Skin-tone line (~123°)
                val a = Math.toRadians(123.0)
                drawLine(Color(0x99FFC9A0), c, Offset(c.x + (cos(a) * s * 0.45).toFloat(), c.y - (sin(a) * s * 0.45).toFloat()), 1.5f)
                // 75 % colour targets
                listOf(Triple(0.75f, 0f, 0f), Triple(0.75f, 0.75f, 0f), Triple(0f, 0.75f, 0f), Triple(0f, 0.75f, 0.75f), Triple(0f, 0f, 0.75f), Triple(0.75f, 0f, 0.75f)).forEach { (r, g, b) ->
                    val (fx, fy) = Scopes.vecPos(r, g, b)
                    val o = Offset(c.x - s / 2 + fx * s, c.y - s / 2 + fy * s)
                    drawRect(Color(0x88FFFFFF), Offset(o.x - 4, o.y - 4), androidx.compose.ui.geometry.Size(8f, 8f), style = Stroke(1f))
                }
            } else {
                listOf(0f, 0.25f, 0.5f, 0.75f, 1f).forEach { v ->
                    val y = size.height * (1f - v)
                    drawLine(if (v == 0f || v == 1f) Color(0x66FFFFFF) else Color(0x2EFFFFFF), Offset(0f, y), Offset(size.width, y), 1f)
                }
                if (mode == 2) for (k in 1..2) {
                    val x = size.width * k / 3
                    drawLine(Color(0x44FFFFFF), Offset(x, 0f), Offset(x, size.height), 1f)
                }
            }
        }
        if (img == null) Text("Play or move the playhead", fontSize = 10.sp, color = Muted, modifier = Modifier.align(Alignment.Center))
        if (mode != 3) {
            Text("100", fontSize = 8.sp, color = Muted, modifier = Modifier.align(Alignment.TopStart).padding(start = 3.dp))
            Text("0", fontSize = 8.sp, color = Muted, modifier = Modifier.align(Alignment.BottomStart).padding(start = 3.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ScopesPanel(vm: EditorViewModel) {
    LaunchedEffect(Unit) { vm.loadStills(); if (vm.scopeMode == 0) vm.setScope(1) }
    DisposableEffect(Unit) { onDispose { vm.endCompare() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 16.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Waveform", vm.scopeMode == 1) { vm.setScope(1) }
            Pill("RGB parade", vm.scopeMode == 2) { vm.setScope(2) }
            Pill("Vectorscope", vm.scopeMode == 3) { vm.setScope(3) }
            Pill("False colour", vm.falseColor) { vm.setFalseColour(!vm.falseColor) }
            Pill("Keep on preview", vm.scopePinned) { vm.scopePinned = !vm.scopePinned }
        }
        ScopeView(vm, Modifier.padding(horizontal = 18.dp, vertical = 10.dp).fillMaxWidth().height(if (vm.scopeMode == 3) 170.dp else 130.dp))
        Text(
            when {
                vm.falseColor -> "False colour on the preview: purple/blue = crushed, green = 18 % grey, pink = skin, yellow = near clipping, red = clipped."
                vm.scopeMode == 3 -> "Vectorscope: distance from centre = saturation, angle = hue. Skin tones should sit on the skin line."
                vm.scopeMode == 2 -> "Parade: red, green and blue side by side. Equal heights on a white or grey object = neutral balance."
                else -> "Waveform: brightness across the frame, 0 (black) to 100 (white). Keep highlights below 100 and blacks just above 0."
            },
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp),
        )

        Text("Compare", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
        Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Off", vm.compare == 0) { vm.setCompareMode(0) }
            Pill("Before / after", vm.compare == 1) { vm.setCompareMode(1) }
            Pill("Still / now", vm.compare == 2) { vm.setCompareMode(2) }
        }
        if (vm.compare != 0) {
            var x by remember { mutableFloatStateOf(vm.splitX) }
            ValueSlider("Split", "${(x * 100).roundToInt()}%", x, 0.02f..0.98f, onFinished = {}) { x = it; vm.setSplit(it) }
            Text(if (vm.compare == 1) "Left: the footage before any grade. Right: your grade." else "Left: the reference still. Right: the shot now.",
                fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        }

        Row(Modifier.padding(start = 20.dp, end = 18.dp, top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Stills", fontSize = 12.sp, color = Muted, modifier = Modifier.weight(1f))
            Pill("Grab still", false) { vm.grabStill() }
        }
        if (vm.stills.isEmpty()) Text("Grab a still of a graded shot, then compare other shots against it to keep the whole film consistent.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        else Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            vm.stills.forEach { f ->
                val thumb by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, f) {
                    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 })?.asImageBitmap() }.getOrNull()
                    }
                }
                var ask by remember { mutableStateOf(false) }
                Box(Modifier.size(96.dp, 54.dp).clip(RoundedCornerShape(6.dp))
                    .border(if (vm.refStillFile == f) 2.dp else 1.dp, if (vm.refStillFile == f) White else Color(0x33FFFFFF), RoundedCornerShape(6.dp))
                    .combinedClickable(onClick = { vm.useStill(f) }, onLongClick = { ask = true })) {
                    thumb?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    if (ask) Box(Modifier.fillMaxSize().background(Color(0xCC000000)).clickable { vm.deleteStill(f); ask = false }, contentAlignment = Alignment.Center) {
                        Text("Delete", fontSize = 11.sp, color = White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        if (vm.stills.isNotEmpty()) Text("Tap a still to compare. Long-press to delete.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 6.dp))
    }
}

// ===================================================================== primaries

private const val K = 0.5f

/** (r, g, b) offsets that add up to zero, from a puck position in the unit disk (red at the top). */
private fun puckToRgb(px: Float, py: Float): Triple<Float, Float, Float> {
    val rho = hypot(px, py).coerceAtMost(1f)
    val th = atan2(py, px) - (Math.PI / 2).toFloat()
    return Triple(K * rho * cos(th), K * rho * cos(th - 2.0944f), K * rho * cos(th + 2.0944f))
}

private fun rgbToPuck(r: Float, g: Float, b: Float): Offset {
    val c = (r - (g + b) / 2) / (1.5f * K)
    val s = (g - b) / (sqrt(3f) * K)
    val th = atan2(s, c) + (Math.PI / 2).toFloat()
    val rho = hypot(c, s).coerceAtMost(1f)
    return Offset(rho * cos(th), rho * sin(th))
}

/** One colour wheel: drag the puck for colour, drag the bar under it for the master value. Double-tap resets. */
@Composable
private fun PrimaryWheel(name: String, v: List<Float>, onChange: (List<Float>) -> Unit) {
    val cur by rememberUpdatedState(v)
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(84.dp)) {
        Text(name, fontSize = 11.sp, color = White, fontWeight = FontWeight.Bold)
        Box(Modifier.padding(top = 4.dp).size(76.dp)) {
            Canvas(Modifier.fillMaxSize()
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onChange(listOf(0f, 0f, 0f, cur[3])) }) }
                .pointerInput(Unit) {
                    fun set(o: Offset) {
                        val r = size.width / 2f
                        // Fine control: the wheel's full radius = a strong correction; most grades live near the centre.
                        val px = ((o.x - r) / r).coerceIn(-1f, 1f); val py = ((r - o.y) / r).coerceIn(-1f, 1f)
                        val (a, b, c) = puckToRgb(px, py)
                        onChange(listOf(a, b, c, cur[3]))
                    }
                    detectDragGestures(onDragStart = { set(it) }) { ch, _ -> set(ch.position) }
                }) {
                val r = size.width / 2
                val c = Offset(r, r)
                // Hues placed where the puck pushes them: red at the top, green lower-left, blue lower-right.
                drawCircle(Brush.sweepGradient(
                    0f to Color(0xFF7A4AC0), 30f / 360 to Color(0xFF4A5AC0), 90f / 360 to Color(0xFF4AB0B0), 150f / 360 to Color(0xFF4AB04A),
                    210f / 360 to Color(0xFFB0B04A), 270f / 360 to Color(0xFFC04A4A), 330f / 360 to Color(0xFFB04AB0), 1f to Color(0xFF7A4AC0), center = c,
                ), r, c, alpha = 0.55f)
                drawCircle(Brush.radialGradient(listOf(Color(0xFF1A1A1A), Color(0x001A1A1A)), c, r), r, c)
                drawCircle(Color(0x55FFFFFF), r, c, style = Stroke(1f))
                drawLine(Color(0x33FFFFFF), Offset(c.x - 6, c.y), Offset(c.x + 6, c.y)); drawLine(Color(0x33FFFFFF), Offset(c.x, c.y - 6), Offset(c.x, c.y + 6))
                val p = rgbToPuck(v[0], v[1], v[2])
                val o = Offset(c.x + p.x * r, c.y - p.y * r)
                drawCircle(Color.White, 6f, o, style = Stroke(2.5f))
            }
        }
        // Master
        Box(Modifier.padding(top = 6.dp).width(76.dp).height(18.dp)
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onChange(cur.take(3) + 0f) }) }
            .pointerInput(Unit) {
                detectDragGestures { ch, d -> onChange(cur.take(3) + (cur[3] + d.x / size.width * 0.6f).coerceIn(-1f, 1f)) }
            }) {
            Canvas(Modifier.fillMaxSize()) {
                val y = size.height / 2
                drawLine(Color(0x44FFFFFF), Offset(0f, y), Offset(size.width, y), 2f)
                drawLine(Color(0x66FFFFFF), Offset(size.width / 2, y - 4), Offset(size.width / 2, y + 4), 1f)
                drawCircle(Color.White, 5f, Offset(size.width / 2 + v[3] * size.width / 2, y))
            }
        }
        Text("%+.2f".format(v[3]), fontSize = 9.sp, color = Muted)
    }
}

/** Generic point curve: evenly spaced points, live edits. */
@Composable
private fun PointGraph(key: Any, values: List<Float>, lo: Float, hi: Float, height: Int = 120, bg: DrawScope.() -> Unit = {}, onChange: (List<Float>) -> Unit) {
    val cur by rememberUpdatedState(values)
    var active by remember { mutableIntStateOf(-1) }
    val pad = 12f
    Canvas(Modifier.padding(horizontal = 18.dp).fillMaxWidth().height(height.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF111111))
        .pointerInput(key) {
            val w = size.width - 2 * pad
            fun xOf(i: Int) = pad + w * i / (cur.size - 1)
            detectDragGestures(
                onDragStart = { o -> active = cur.indices.minByOrNull { kotlin.math.abs(xOf(it) - o.x) } ?: -1 },
                onDragEnd = { active = -1 }, onDragCancel = { active = -1 },
            ) { ch, _ ->
                if (active >= 0) {
                    val t = 1f - (ch.position.y / size.height).coerceIn(0f, 1f)
                    var v = lo + t * (hi - lo)
                    if (kotlin.math.abs(v) < (hi - lo) * 0.03f) v = 0f
                    onChange(cur.toMutableList().also { it[active] = v })
                }
            }
        }) {
        bg()
        val w = size.width - 2 * pad
        fun xOf(i: Int) = pad + w * i / (values.size - 1)
        fun yOf(v: Float) = size.height * (1f - (v - lo) / (hi - lo))
        drawLine(Color(0x55FFFFFF), Offset(0f, yOf(0f)), Offset(size.width, yOf(0f)), 1f)
        val path = androidx.compose.ui.graphics.Path()
        values.forEachIndexed { i, v -> if (i == 0) path.moveTo(xOf(i), yOf(v)) else path.lineTo(xOf(i), yOf(v)) }
        drawPath(path, Color.White, style = Stroke(2.5f))
        values.forEachIndexed { i, v ->
            drawCircle(Color.Black, if (i == active) 11f else 8f, Offset(xOf(i), yOf(v)))
            drawCircle(Color.White, if (i == active) 11f else 8f, Offset(xOf(i), yOf(v)), style = Stroke(2.5f))
        }
    }
}

@Composable
fun PrimariesPanel(vm: EditorViewModel) {
    val p = vm.params
    var hueTab by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 16.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            PrimaryWheel("Lift", p.lift) { vm.update(vm.params.copy(lift = it)) }
            PrimaryWheel("Gamma", p.gamma) { vm.update(vm.params.copy(gamma = it)) }
            PrimaryWheel("Gain", p.gain) { vm.update(vm.params.copy(gain = it)) }
            PrimaryWheel("Offset", p.offset) { vm.update(vm.params.copy(offset = it)) }
        }
        Text("Lift = shadows, Gamma = mids, Gain = highlights, Offset = everything. Bar under a wheel = brightness. Double-tap to reset.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp))

        Text("Printer lights", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("R", "G", "B", "Density").forEachIndexed { i, n ->
                val shown = if (i < 3) p.printer[i] else (p.printer.sum() / 3f)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pill("−", false) { vm.update(vm.params.let { g -> g.copy(printer = g.printer.mapIndexed { k, x -> if (i == 3 || k == i) (x - 1f).coerceIn(-24f, 24f) else x }) }) }
                    Text("$n ${if (shown >= 0) "+" else ""}${shown.roundToInt()}", fontSize = 12.sp, color = White, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp))
                    Pill("+", false) { vm.update(vm.params.let { g -> g.copy(printer = g.printer.mapIndexed { k, x -> if (i == 3 || k == i) (x + 1f).coerceIn(-24f, 24f) else x }) }) }
                }
            }
        }
        Text("Like a film lab: each point is 1/12 of a stop of that colour of light. Density moves all three.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp))

        Text("Hue curves", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
        Row(Modifier.padding(horizontal = 18.dp).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Hue vs hue", hueTab == 0) { hueTab = 0 }
            Pill("Hue vs sat", hueTab == 1) { hueTab = 1 }
            Pill("Hue vs lum", hueTab == 2) { hueTab = 2 }
        }
        val list = when (hueTab) { 0 -> p.hslHue; 1 -> p.hslSat; else -> p.hslLum }
        PointGraph("hue$hueTab", list, -1f, 1f, bg = {
            val cols = HSL_BANDS.map { Color(it.second) }
            drawRect(Brush.horizontalGradient(cols.map { it.copy(alpha = 0.35f) }), size = androidx.compose.ui.geometry.Size(size.width, size.height))
        }) { v -> vm.update(when (hueTab) { 0 -> vm.params.copy(hslHue = v); 1 -> vm.params.copy(hslSat = v); else -> vm.params.copy(hslLum = v) }) }
        Text("Drag a colour's point: up / down shifts its hue, saturation or brightness.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp))

        Text("Luma vs saturation", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
        PointGraph("lumsat", p.lumSat, -1f, 1f, height = 100, bg = {
            drawRect(Brush.horizontalGradient(listOf(Color(0xFF000000), Color(0xFF555555))), size = androidx.compose.ui.geometry.Size(size.width, size.height))
        }) { v -> vm.update(vm.params.copy(lumSat = v)) }
        Text("Shadows on the left, highlights on the right. Pull the ends down for clean, film-like blacks and whites.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp))
    }
}
