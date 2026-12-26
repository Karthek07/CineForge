package com.cineforge.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.Lenses
import kotlin.math.roundToInt

@Composable
private fun Note(text: String, top: Int = 0) =
    Text(text, fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = top.dp))

@Composable
private fun Head(text: String) =
    Text(text, fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))

@Composable
private fun PillRow(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)

/** Taps on the preview place the point the panel asked for; markers show the points already placed. */
@Composable
fun PointPickLayer(vm: EditorViewModel, aspect: Float) {
    val p = vm.params
    Canvas(
        Modifier.fillMaxSize().pointerInput(aspect, vm.pickPoint) {
            if (vm.pickPoint == null) return@pointerInput
            detectTapGestures { o ->
                val bw = size.width.toFloat(); val bh = size.height.toFloat()
                val (fw, fh) = if (bw / bh > aspect) bh * aspect to bh else bw to bw / aspect
                val l = (bw - fw) / 2f; val t = (bh - fh) / 2f
                vm.placePoint(((o.x - l) / fw).coerceIn(0f, 1f), ((o.y - t) / fh).coerceIn(0f, 1f))
            }
        },
    ) {
        val bw = size.width; val bh = size.height
        val (fw, fh) = if (bw / bh > aspect) bh * aspect to bh else bw to bw / aspect
        val l = (bw - fw) / 2f; val t = (bh - fh) / 2f
        fun mark(x: Float, y: Float, filled: Boolean) {
            val c = Offset(l + x * fw, t + y * fh)
            drawCircle(Color.Black.copy(alpha = 0.5f), 18.dp.toPx(), c)
            drawCircle(Color.White, 18.dp.toPx(), c, style = Stroke(2.dp.toPx()))
            if (filled) drawCircle(Color.White, 5.dp.toPx(), c)
        }
        when (vm.pickPoint) {
            "rackA", "rackB" -> { if (p.rackAx >= 0f) mark(p.rackAx, p.rackAy, true); if (p.rackBx >= 0f) mark(p.rackBx, p.rackBy, false) }
            "vert" -> mark(p.vertX, p.vertY, true)
            "ray" -> if (p.rayX >= 0f) mark(p.rayX, p.rayY, true)
        }
    }
}

@Composable
fun RackFocusPanel(vm: EditorViewModel) {
    val p = vm.params
    var dur by remember { mutableLongStateOf(1500L) }
    DisposableEffect(Unit) { onDispose { vm.pickPoint = null } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("A focus puller's move: the focus slides from one subject to another while the rest melts into lens blur. Works from the AI depth of every frame.")
        Head("1 · Tap the two subjects on the picture")
        PillRow {
            Pill(if (p.rackAx >= 0f) "A ✓" else "Set A", vm.pickPoint == "rackA") { vm.pickPoint = if (vm.pickPoint == "rackA") null else "rackA" }
            Pill(if (p.rackBx >= 0f) "B ✓" else "Set B", vm.pickPoint == "rackB") { vm.pickPoint = if (vm.pickPoint == "rackB") null else "rackB" }
        }
        Head("2 · How long the pull takes")
        PillRow { listOf(800L, 1500L, 2500L, 4000L).forEach { d -> Pill("${d / 1000.0}s", dur == d) { dur = d } } }
        Head("3 · Add it")
        PillRow {
            Pill("Pull focus from the playhead", false) { vm.rackFocus(dur) }
            Pill("Clear", false) { vm.clearRack() }
        }
        ValueSlider("Background blur", "${(maxOf(p.depthBlur, 0.45f) * 100).roundToInt()}", maxOf(p.depthBlur, 0.45f), 0.2f..1f) { vm.update(vm.params.copy(depthBlur = it)) }
        Note("Tip: pick a Hollywood lens too: it breathes (a hair of zoom) as the focus moves, like real cinema glass.", 8)
    }
}

@Composable
fun VertigoPanel(vm: EditorViewModel) {
    val p = vm.params
    var amt by remember { mutableFloatStateOf(-0.7f) }
    DisposableEffect(Unit) { onDispose { vm.pickPoint = null } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("The Hitchcock / Spielberg shot: your subject stays the same size while the world behind them stretches. The AI keeps the subject solid and moves only the background.")
        Head("1 · Tap your subject")
        PillRow { Pill("Tap subject", vm.pickPoint == "vert") { vm.pickPoint = if (vm.pickPoint == "vert") null else "vert" } }
        Head("2 · Direction and strength")
        ValueSlider("Move", if (amt < 0f) "Background rushes in ${(-amt * 100).roundToInt()}" else "Background falls away ${(amt * 100).roundToInt()}", amt, -1f..1f) { amt = it }
        PillRow {
            Pill("Jaws (rush in)", false) { amt = -0.75f }
            Pill("Vertigo (fall away)", false) { amt = 0.7f }
        }
        Head("3 · Add it")
        PillRow {
            Pill("Add to this clip", false) { vm.vertigoMove(amt) }
            Pill("Clear", false) { vm.clearVertigo() }
        }
        Note("Best on a shot with a clear subject and depth behind them, filmed steady. Strong settings crop in a little so no edge shows.", 8)
    }
}

@Composable
fun BulletTimePanel(vm: EditorViewModel) {
    var hold by remember { mutableLongStateOf(3000L) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("The Matrix freeze: time stops at the playhead and the camera swings around the frozen moment in 3D (built from the AI depth), with a whoosh.")
        Head("Length")
        PillRow { listOf(2000L, 3000L, 4500L).forEach { d -> Pill("${d / 1000.0}s", hold == d) { hold = d } } }
        Head("Add")
        PillRow { Pill("Freeze & orbit here", false) { vm.freezeFrame(3, "", hold) } }
        Note("Put the playhead on the peak of the action (a jump, a punch, a splash). Shape the swing in Keyframes → Graph (Parallax X).", 8)
    }
}

@Composable
fun MatrixSlowPanel(vm: EditorViewModel) {
    var slow by remember { mutableFloatStateOf(0.15f) }
    var hold by remember { mutableLongStateOf(1500L) }
    var green by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("The shot races in, drops into extreme slow motion on the moment at the playhead, then snaps back. Real in-between frames are made for the slow part, with a whoosh in and a boom out.")
        ValueSlider("Slow motion", "${"%.2f".format(slow)}×", slow, 0.1f..0.4f) { slow = it }
        Head("How long it stays slow (in the film)")
        PillRow { listOf(800L, 1500L, 2500L).forEach { d -> Pill("${d / 1000.0}s", hold == d) { hold = d } } }
        PillRow { Pill("Matrix green grade", green) { green = !green } }
        Head("Add")
        PillRow { Pill("Slow-mo at the playhead", false) { vm.matrixSlowMo(slow, hold, green) } }
        Note("Smoothest from 60 or 120 fps footage. The clip keeps its length: the slow part is paid for by racing the rest.", 8)
    }
}

@Composable
fun DayForNightPanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Hollywood's oldest trick (Mad Max: Fury Road, westerns): shoot in daylight, turn it into a moonlit night. The AI finds the sky and darkens it below the land; far things sink into the dark.")
        ValueSlider("Night", "${(p.night * 100).roundToInt()}", p.night, 0f..1f) { vm.update(vm.params.copy(night = it)) }
        ValueSlider("Moonlight", if (p.nightMoon < 0.3f) "neutral" else if (p.nightMoon < 0.7f) "blue" else "deep blue", p.nightMoon, 0f..1f) { vm.update(vm.params.copy(nightMoon = it)) }
        PillRow {
            Pill("Moonlit", false) { vm.update(vm.params.copy(night = 1f, nightMoon = 0.6f)) }
            Pill("Deep night", false) { vm.update(vm.params.copy(night = 1f, nightMoon = 0.95f)) }
            Pill("Dusk", false) { vm.update(vm.params.copy(night = 0.55f, nightMoon = 0.4f)) }
            Pill("Off", false) { vm.update(vm.params.copy(night = 0f)) }
        }
        Note("Works best on shots with the sun behind or to the side, no sun in frame. Add Night denoise if the result looks grainy.", 8)
    }
}

@Composable
fun GodRaysPanel(vm: EditorViewModel) {
    val p = vm.params
    DisposableEffect(Unit) { onDispose { vm.pickPoint = null } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Beams of light through trees, windows, smoke and haze, coming from the light in the shot.")
        ValueSlider("Rays", "${(p.rays * 100).roundToInt()}", p.rays, 0f..1f) { vm.update(vm.params.copy(rays = it)) }
        ValueSlider("Length", "${(p.rayLen * 100).roundToInt()}", p.rayLen, 0.1f..1f) { vm.update(vm.params.copy(rayLen = it)) }
        ValueSlider("Colour", if (p.rayWarm < 0.33f) "cool" else if (p.rayWarm < 0.66f) "daylight" else "golden", p.rayWarm, 0f..1f) { vm.update(vm.params.copy(rayWarm = it)) }
        Head("Where the light is")
        PillRow {
            Pill("Follow the brightest light", p.rayX < 0f) { vm.pickPoint = null; vm.update(vm.params.copy(rayX = -1f)) }
            Pill("Place it (tap)", vm.pickPoint == "ray") { vm.pickPoint = if (vm.pickPoint == "ray") null else "ray" }
        }
        Note("Needs something bright to come from: sun, sky through leaves, a window, a lamp. Following keeps the rays locked to the light as the camera moves.", 8)
    }
}

@Composable
fun LensesPanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Shoot through a famous cinema lens: distortion, edge softness, the shape of the blur, how it flares and glows, its colour.")
        Lenses.ALL.forEach { l ->
            val on = p.lensType == l.id
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp))
                    .background(if (on) Color.White else Color(0xFF111111))
                    .border(1.dp, Color(0xFF2A2A2A), RoundedCornerShape(12.dp))
                    .clickable { vm.update(vm.params.copy(lensType = l.id)) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(l.name, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (on) Color.Black else White)
                Text(l.note, fontSize = 11.sp, color = if (on) Color(0xFF333333) else Muted)
            }
        }
        if (p.lensType != 0) ValueSlider("Strength", "${(p.lensAmt * 100).roundToInt()}", p.lensAmt, 0f..1.5f) { vm.update(vm.params.copy(lensAmt = it)) }
        Note("Lens character stacks with your own Lens and Effects settings and is never baked into them.", 8)
    }
}
