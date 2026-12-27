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
import androidx.compose.runtime.mutableIntStateOf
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
            "vfx1" -> mark(p.vfxX, p.vfxY, true)
            "vfx2" -> mark(p.vfx2X, p.vfx2Y, true)
            "flare" -> mark(p.flareX, p.flareY, true)
            "power" -> vm.powerTap?.let { mark(it[0], it[1], true) }
            "portal" -> mark(vm.portalPos[0], vm.portalPos[1], true)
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
        ValueSlider("Night", "${(p.night * 100).roundToInt()}", p.night, 0f..1f, default = 0f) { vm.update(vm.params.copy(night = it)) }
        ValueSlider("Moonlight", if (p.nightMoon < 0.3f) "neutral" else if (p.nightMoon < 0.7f) "blue" else "deep blue", p.nightMoon, 0f..1f, default = 0.6f) { vm.update(vm.params.copy(nightMoon = it)) }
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
        ValueSlider("Rays", "${(p.rays * 100).roundToInt()}", p.rays, 0f..1f, default = 0f) { vm.update(vm.params.copy(rays = it)) }
        ValueSlider("Length", "${(p.rayLen * 100).roundToInt()}", p.rayLen, 0.1f..1f, default = 0.55f) { vm.update(vm.params.copy(rayLen = it)) }
        ValueSlider("Colour", if (p.rayWarm < 0.33f) "cool" else if (p.rayWarm < 0.66f) "daylight" else "golden", p.rayWarm, 0f..1f, default = 0.6f) { vm.update(vm.params.copy(rayWarm = it)) }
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
        if (p.lensType != 0) ValueSlider("Strength", "${(p.lensAmt * 100).roundToInt()}", p.lensAmt, 0f..1.5f, default = 1f) { vm.update(vm.params.copy(lensAmt = it)) }
        Note("Lens character stacks with your own Lens and Effects settings and is never baked into them.", 8)
    }
}

@Composable
fun DiopterPanel(vm: EditorViewModel) {
    val p = vm.params
    DisposableEffect(Unit) { onDispose { vm.pickPoint = null } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("A split diopter is half a magnifying glass over the lens: something close on one side and something far on the other are both sharp, with a soft seam between them (De Palma, Tarantino, Spielberg).")
        Head("1 · Tap the near subject (A) and the far one (B)")
        PillRow {
            Pill(if (p.rackAx >= 0f) "A ✓" else "Set A", vm.pickPoint == "rackA") { vm.pickPoint = if (vm.pickPoint == "rackA") null else "rackA" }
            Pill(if (p.rackBx >= 0f) "B ✓" else "Set B", vm.pickPoint == "rackB") { vm.pickPoint = if (vm.pickPoint == "rackB") null else "rackB" }
        }
        Head("2 · Turn it on")
        PillRow {
            Pill("Split diopter", p.diopter) { vm.update(if (p.diopter) vm.params.copy(diopter = false) else vm.params.copy(diopter = true, depthBlur = maxOf(vm.params.depthBlur, 0.5f))) }
        }
        ValueSlider("Seam angle", "${p.diopterAngle.roundToInt()}°", p.diopterAngle, -60f..60f, default = 0f) { vm.update(vm.params.copy(diopterAngle = it)) }
        ValueSlider("Blur in between", "${(maxOf(p.depthBlur, 0.2f) * 100).roundToInt()}", maxOf(p.depthBlur, 0.2f), 0.2f..1f) { vm.update(vm.params.copy(depthBlur = it)) }
        Note("The seam sits halfway between A and B. Hide it along a vertical edge in the shot (a wall, a door frame) for the classic look.", 8)
    }
}

@Composable
fun CinemagraphPanel(vm: EditorViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Time stops, except in one place: paint what should keep moving (hair in the wind, water, smoke, a candle). The rest of the frame freezes on the moment at the playhead. Needs a tripod shot.")
        ValueSlider("Brush", "${(vm.removeBrush * 100).roundToInt()}", vm.removeBrush, 0.01f..0.12f) { vm.removeBrush = it }
        PillRow {
            Pill(vm.shotBusy ?: "Make cinemagraph", false) { if (vm.shotBusy == null) vm.cinemagraph() }
            if (vm.removeStrokes.isNotEmpty()) Pill("Clear paint", false) { vm.removeStrokes.clear() }
        }
        Note("Paint a little wider than the moving thing. Put the playhead on a frame you like as the frozen one.", 8)
    }
}

@Composable
fun TwinsPanel(vm: EditorViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Be in the shot twice. Film two takes from the same tripod spot, you on one side, then the other. Put take 1 at the playhead with take 2 right after it.")
        Head("Where take 2 shows")
        PillRow {
            Pill(vm.shotBusy ?: "Left half", false) { if (vm.shotBusy == null) vm.twins(-1) }
            Pill("Right half", false) { if (vm.shotBusy == null) vm.twins(1) }
            Pill("Where I painted", false) { if (vm.shotBusy == null) vm.twins(0) }
        }
        ValueSlider("Brush", "${(vm.removeBrush * 100).roundToInt()}", vm.removeBrush, 0.01f..0.12f) { vm.removeBrush = it }
        if (vm.removeStrokes.isNotEmpty()) PillRow { Pill("Clear paint", false) { vm.removeStrokes.clear() } }
        Note("To paint: paint over where your second self stands, then tap \"Where I painted\". Keep the lighting the same for both takes; the seam is feathered.", 8)
    }
}

@Composable
fun StormPanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("A storm rolls in: heavy cold light, a dark sky, and lightning that floods the scene for a few flickering frames, with bolts in the sky (behind people and buildings).")
        ValueSlider("Storm", "${(p.storm * 100).roundToInt()}", p.storm, 0f..1f, default = 0f) { vm.update(vm.params.copy(storm = it)) }
        ValueSlider("Lightning", if (p.lightning <= 0.001f) "Off" else "${(p.lightning * 100).roundToInt()}", p.lightning, 0f..1f, default = 0f) { vm.update(vm.params.copy(lightning = it)) }
        PillRow {
            Pill("New strike pattern", false) { vm.update(vm.params.copy(stormSeed = (vm.params.stormSeed * 31 + 17) % 9973)) }
            Pill("Add thunder", false) { vm.addThunder() }
        }
        Note("Add thunder puts a crack-and-rumble on every strike: close ones loud and right after the flash, far ones later and softer. Press it again after changing Lightning.", 8)
    }
}

@Composable
fun HazePanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Blade Runner air: smoky haze lit by the city, neon lights bleeding wide colour into it, thicker in the distance.")
        ValueSlider("Haze", "${(p.haze * 100).roundToInt()}", p.haze, 0f..1f, default = 0f) { vm.update(vm.params.copy(haze = it)) }
        ValueSlider("Neon glow", "${(p.neon * 100).roundToInt()}", p.neon, 0f..1f, default = 0f) { vm.update(vm.params.copy(neon = it)) }
        ValueSlider("Air colour", if (p.hazeTint < 0.33f) "teal" else if (p.hazeTint < 0.66f) "amber" else "magenta", p.hazeTint, 0f..1f, default = 0f) { vm.update(vm.params.copy(hazeTint = it)) }
        PillRow {
            Pill("Blade Runner 2049", false) { vm.update(vm.params.copy(haze = 0.7f, neon = 0.3f, hazeTint = 0.5f, temperature = 0.25f)) }
            Pill("Neon night", false) { vm.update(vm.params.copy(haze = 0.5f, neon = 0.8f, hazeTint = 0.9f)) }
            Pill("Teal smog", false) { vm.update(vm.params.copy(haze = 0.6f, neon = 0.4f, hazeTint = 0.1f)) }
        }
        Note("Best on night city shots, streets with signs, rooms with coloured lamps.", 8)
    }
}

@Composable
fun GoldenHourPanel(vm: EditorViewModel) {
    var sky by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Midday footage relit as the last hour of sun: a low warm light from the side (AI depth relight) with a glowing rim on people, warm highlights against cool shadows, and a soft glow.")
        PillRow { Pill("Also give it a golden sky", sky) { sky = !sky } }
        PillRow {
            Pill("Soft", false) { vm.goldenHour(1, sky) }
            Pill("Strong", false) { vm.goldenHour(2, sky) }
            Pill("Off", false) { vm.goldenHour(0, false) }
        }
        Note("Fine-tune the light direction in VFX → Relight, the sky in VFX → Sky.", 8)
    }
}

@Composable
fun LensRainPanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Rain on the glass: drops on the lens, each one a tiny lens bending the scene behind it, coming and going slowly.")
        ValueSlider("Drops", "${(p.lensRain * 100).roundToInt()}", p.lensRain, 0f..1f, default = 0f) { vm.update(vm.params.copy(lensRain = it)) }
        Note("Pairs well with Atmosphere → Rain and Storm.", 8)
    }
}

@Composable
fun ShakePanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Camera shake with real camera character: an operator's handheld breathing, walking steps, the jolt of an explosion, an earthquake, a car's vibration. Pushes in just enough that no edge shows.")
        Head("Style")
        PillRow {
            listOf("Handheld", "Walking", "Impact", "Earthquake", "Vehicle").forEachIndexed { i, n ->
                Pill(n, p.shakeType == i) { vm.update(vm.params.copy(shakeType = i, shake = if (vm.params.shake == 0f) 0.6f else vm.params.shake)) }
            }
        }
        ValueSlider("Amount", if (p.shake == 0f) "Off" else "${(p.shake * 100).roundToInt()}", p.shake, 0f..1.5f, default = 0f) { vm.update(vm.params.copy(shake = it)) }
        Head("Moments")
        PillRow { Pill("Impact hit at the playhead", false) { vm.shakeImpact() } }
        Note("Impact hit: a violent jolt that settles in under a second (an explosion, a punch landing, a door slam). Pair it with Trailer sounds → Impact.", 8)
    }
}

@Composable
fun FilmGatePanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Real film: the camera gate's rounded corners, dust and dirt on the print, scratches, a hair caught in the gate, and film burns where the stock overexposes.")
        Head("Gate")
        PillRow { listOf("None", "35mm", "16mm", "Super 8").forEachIndexed { i, n -> Pill(n, p.filmGate == i) { vm.update(vm.params.copy(filmGate = i)) } } }
        ValueSlider("Dust & scratches", "${(p.filmDamage * 100).roundToInt()}", p.filmDamage, 0f..1f, default = 0f) { vm.update(vm.params.copy(filmDamage = it)) }
        Head("Film burn")
        PillRow { Pill("Burn at the playhead", false) { vm.filmBurnAt() } }
        Note("Burns are great between scenes and at the end of a flashback. Add grain, gate weave and flicker in Effects for the full film look.", 8)
    }
}

@Composable
fun LetterboxPanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Black bars that slide in when the film turns epic and away again after: the moment the frame goes \"cinema\".")
        Head("Bar shape")
        PillRow { listOf(2.39f to "2.39", 2.0f to "2.00", 1.85f to "1.85", 2.76f to "2.76 (Ultra Panavision)").forEach { (a, n) -> Pill(n, p.bars == a) { vm.update(vm.params.copy(bars = a)) } } }
        Head("Slide")
        PillRow {
            Pill("Slide in at the playhead", false) { vm.barsSlide(true) }
            Pill("Slide out at the playhead", false) { vm.barsSlide(false) }
        }
        Note("Each slide takes 1.2 s. Change the timing in Keyframes → Graph (Bars slide).", 8)
    }
}

@Composable
fun PovPanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("See through someone else's eyes, or a machine's: the looks films use for POV shots and memories.")
        val looks = listOf("None", "Night vision", "Thermal", "CCTV", "VHS found footage", "Flashback / dream")
        looks.chunked(3).forEach { row ->
            PillRow { row.forEach { n -> val i = looks.indexOf(n); Pill(n, p.pov == i) { vm.update(vm.params.copy(pov = i)) } } }
            Spacer(Modifier.height(6.dp))
        }
        if (p.pov != 0) ValueSlider("Strength", "${(p.povAmt * 100).roundToInt()}", p.povAmt, 0f..1f, default = 1f) { vm.update(vm.params.copy(povAmt = it)) }
        Note("Thermal uses the AI depth (near things run hotter) and skin colour. Flashback pairs well with a film burn at each end.", 8)
    }
}

@Composable
fun TiltShiftPanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Miniature world: a thin band in focus with blur above and below, and punchy colour, so a real city looks like a toy model. Best from high up, looking down.")
        ValueSlider("Miniature", "${(p.tilt * 100).roundToInt()}", p.tilt, 0f..1f, default = 0f) { vm.update(vm.params.copy(tilt = it)) }
        ValueSlider("Focus line", "${(p.tiltY * 100).roundToInt()}% down", p.tiltY, 0.1f..0.9f, default = 0.55f) { vm.update(vm.params.copy(tiltY = it)) }
        ValueSlider("Sharp band", "${(p.tiltWidth * 200).roundToInt()}%", p.tiltWidth, 0.03f..0.35f, default = 0.12f) { vm.update(vm.params.copy(tiltWidth = it)) }
        Note("Pair with Speed → faster (2-4×) for the classic tilt-shift time-lapse.", 8)
    }
}

@Composable
fun DesqueezePanel(vm: EditorViewModel) {
    val cur = (vm.selectedClip ?: vm.project?.clips?.firstOrNull())?.transform?.squeeze ?: 1f
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Filmed through an anamorphic lens adapter (Moment, Sirui, Blazar…)? The picture is squeezed; this stretches it back to its real wide shape. Pick your adapter's factor.")
        PillRow {
            listOf(1f to "Off", 1.33f to "1.33×", 1.55f to "1.55×", 1.6f to "1.6×", 2f to "2×").forEach { (f, n) ->
                Pill(n, kotlin.math.abs(cur - f) < 0.01f) { vm.setSqueeze(f) }
            }
        }
        Note(if (vm.selectedClip != null) "Applies to the selected clip." else "Applies to every clip (select one to change only that clip).", 8)
        Note("Then choose 2.39 bars or a 2.39 frame and fill it with Transform → zoom if needed.", 4)
    }
}

@Composable
fun VfxElementsPanel(vm: EditorViewModel) {
    val p = vm.params
    var slot by remember { mutableIntStateOf(1) }
    DisposableEffect(Unit) { onDispose { vm.pickPoint = null } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Drawn VFX placed in the shot: a fire with flickering light on the scene, a shower of sparks, rising smoke, a muzzle flash. Two at once (slot 1 and 2).")
        PillRow { Pill("Element 1", slot == 1) { slot = 1 }; Pill("Element 2", slot == 2) { slot = 2 } }
        val type = if (slot == 1) p.vfxType else p.vfx2Type
        Head("Type")
        PillRow {
            listOf("None", "Fire", "Sparks", "Smoke", "Muzzle flash").forEachIndexed { i, n ->
                Pill(n, type == i) { vm.update(if (slot == 1) vm.params.copy(vfxType = i, vfxAmt = if (i == 4) 0f else 1f) else vm.params.copy(vfx2Type = i, vfx2Amt = if (i == 4) 0f else 1f)) }
            }
        }
        if (type != 0) {
            val key = if (slot == 1) "vfx1" else "vfx2"
            PillRow { Pill("Place it (tap)", vm.pickPoint == key) { vm.pickPoint = if (vm.pickPoint == key) null else key } }
            val size = if (slot == 1) p.vfxSize else p.vfx2Size
            ValueSlider("Size", "${(size * 100).roundToInt()}", size, 0.05f..1f) { vm.update(if (slot == 1) vm.params.copy(vfxSize = it) else vm.params.copy(vfx2Size = it)) }
            if (type == 4) PillRow { Pill("Flash at the playhead", false) { vm.muzzleFlash(slot) } }
            else {
                val amt = if (slot == 1) p.vfxAmt else p.vfx2Amt
                ValueSlider("Amount", "${(amt * 100).roundToInt()}", amt, 0f..1f) { vm.update(if (slot == 1) vm.params.copy(vfxAmt = it) else vm.params.copy(vfx2Amt = it)) }
            }
        }
        Note("Tap the base of the fire / smoke, or the gun's muzzle. Animate Amount in Keyframes (VFX 1 / 2) to light or put out a fire. Best on steady shots.", 8)
    }
}

@Composable
fun FlareLibraryPanel(vm: EditorViewModel) {
    val p = vm.params
    DisposableEffect(Unit) { onDispose { vm.pickPoint = null } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Cinema lens flares on a light in the shot. They can follow the brightest light as the camera moves.")
        val types = listOf("Anamorphic", "80s star", "Sun ring", "Ghost chain", "Blue streak", "Vintage warm")
        types.chunked(3).forEach { row ->
            PillRow { row.forEach { n -> val i = types.indexOf(n); Pill(n, p.flareType == i) { vm.update(vm.params.copy(flareType = i, anamorphic = if (vm.params.anamorphic == 0f) 0.7f else vm.params.anamorphic)) } } }
            Spacer(Modifier.height(6.dp))
        }
        ValueSlider("Flare", "${(p.anamorphic * 100).roundToInt()}", p.anamorphic, 0f..1f, default = 0f) { vm.update(vm.params.copy(anamorphic = it)) }
        Head("Where")
        PillRow {
            Pill("Follow the brightest light", p.flareFollow) { vm.pickPoint = null; vm.update(vm.params.copy(flareFollow = !p.flareFollow)) }
            Pill("Place it (tap)", vm.pickPoint == "flare") { vm.update(vm.params.copy(flareFollow = false)); vm.pickPoint = if (vm.pickPoint == "flare") null else "flare" }
        }
        Note("Anamorphic and Blue streak use the streak colour from Effects → Anamorphic.", 8)
    }
}

@Composable
fun HyperlapsePanel(vm: EditorViewModel) {
    var speed by remember { mutableFloatStateOf(20f) }
    var blend by remember { mutableIntStateOf(4) }
    var defl by remember { mutableStateOf(true) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Speed a walk, a drive or a sky up 10-100×. Every real frame is used: several are blended into each (motion streaks smoothly, like a long-exposure time-lapse) and brightness flicker is evened out.")
        Head("Speed")
        PillRow { listOf(10f, 20f, 40f, 100f).forEach { s -> Pill("${s.toInt()}×", speed == s) { speed = s } } }
        Head("Motion blend")
        PillRow { listOf(1 to "Crisp", 4 to "Smooth", 8 to "Dreamy").forEach { (b, n) -> Pill(n, blend == b) { blend = b } } }
        PillRow { Pill("Remove flicker", defl) { defl = !defl } }
        Head("Make it")
        PillRow { Pill(vm.lapseBusy ?: "Time-lapse the clip at the playhead", false) { if (vm.lapseBusy == null) vm.hyperlapse(speed, blend, defl) } }
        Note("The clip is replaced by the baked time-lapse (Undo brings it back). For a walking hyperlapse, run Frame → Stabilize on the result.", 8)
    }
}

@Composable
fun TrackedTitlePanel(vm: EditorViewModel) {
    var l1 by remember { mutableStateOf("") }
    var l2 by remember { mutableStateOf("") }
    var style by remember { mutableStateOf(com.cineforge.app.engine.Titles.Style.LOCATION) }
    var dur by remember { mutableLongStateOf(4000L) }
    val o = vm.selectedOverlay
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Text that lives in the scene: it sticks to a wall, the ground or the landscape and moves with real perspective as the camera moves (Fincher, Breaking Bad, Zombieland).")
        Head("1 · The title")
        PillRow {
            listOf(com.cineforge.app.engine.Titles.Style.LOCATION, com.cineforge.app.engine.Titles.Style.FEATURE, com.cineforge.app.engine.Titles.Style.MINIMAL, com.cineforge.app.engine.Titles.Style.EPIC).forEach { s ->
                Pill(s.label, style == s) { style = s }
            }
        }
        androidx.compose.material3.OutlinedTextField(value = l1, onValueChange = { l1 = it }, placeholder = { Text(style.hint1, fontSize = 13.sp) }, singleLine = true,
            colors = bwFieldColors(), modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp))
        androidx.compose.material3.OutlinedTextField(value = l2, onValueChange = { l2 = it }, placeholder = { Text(style.hint2, fontSize = 13.sp) }, singleLine = true,
            colors = bwFieldColors(), modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp))
        PillRow { listOf(2500L, 4000L, 6000L).forEach { d -> Pill("${d / 1000.0}s", dur == d) { dur = d } } }
        PillRow { Pill(if (vm.titleBusy) "Adding…" else "Add at the playhead", false) { if (!vm.titleBusy) vm.addTrackedTitle(style, l1, l2, dur) } }
        Head("2 · Place it (Transform), then stick it")
        PillRow {
            if (vm.trackBusy != null) Pill("Cancel · ${vm.trackBusy}", false) { vm.cancelTrack() }
            else {
                Pill("Stick to the surface under it", false) { vm.stickToScene(false) }
                Pill("Stick to the whole scene", false) { vm.stickToScene(true) }
            }
            if (o?.plane != null) Pill("Unstick", false) { vm.unstick() }
        }
        Note(if (o == null) "Select the title on the timeline to stick it." else if (o.plane != null) "This title is stuck to the scene." else "Selected: ${o.clip.name}.", 8)
        Note("Works best on shots where the camera moves but the surface doesn't (pans, drone shots, walking past a wall).", 4)
    }
}

@Composable
fun DialogueCleanPanel(vm: EditorViewModel) {
    var amt by remember { mutableFloatStateOf(0.6f) }
    var wind by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Removes steady noise behind voices (traffic, fans, hiss, air conditioning) by learning it from the pauses between words. Wind mode also cuts rumble and gusts.")
        ValueSlider("Strength", "${(amt * 100).roundToInt()}", amt, 0.1f..1f) { amt = it }
        PillRow { Pill("Wind / rumble", wind) { wind = !wind } }
        PillRow { Pill(vm.soundBusy ?: "Clean it", false) { if (vm.soundBusy == null) vm.cleanDialogue(amt, wind) } }
        Note(if (vm.selectedAudio != null) "Cleans the selected sound layer." else "Cleans the sound of the clip at the playhead onto a voice layer (select a layer to clean that instead).", 8)
    }
}

@Composable
fun RoomSpacePanel(vm: EditorViewModel) {
    var amt by remember { mutableFloatStateOf(0.7f) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Makes a voice-over sound like it was recorded in the scene. Built on the phone from real room acoustics: early echoes and a decaying tail.")
        ValueSlider("Amount", "${(amt * 100).roundToInt()}", amt, 0.1f..1f) { amt = it }
        com.cineforge.app.engine.AudioLab.Space.values().forEach { sp ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 3.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF111111))
                .clickable { if (vm.soundBusy == null) vm.roomSpace(sp, amt) }.padding(horizontal = 14.dp, vertical = 8.dp)) {
                Text(sp.label, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = White)
                Text(sp.note, fontSize = 11.sp, color = Muted)
            }
        }
        if (vm.selectedAudio?.original != null) PillRow { Pill("Restore original", false) { vm.restoreOriginalSound() } }
        Note(vm.soundBusy ?: "Select the voice layer first. Each tap processes the sound as it is now (restore the original before trying another space).", 8)
    }
}

@Composable
fun MusicFitPanel(vm: EditorViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Re-cuts the song so it ends exactly when the film ends, on its real ending: whole bars are removed (or repeated) in the middle, where the music sounds most alike on both sides, joined on the beat.")
        PillRow { Pill(vm.soundBusy ?: "Fit the music to the film", false) { if (vm.soundBusy == null) vm.musicFit() } }
        if (vm.selectedAudio?.original != null) PillRow { Pill("Restore original", false) { vm.restoreOriginalSound() } }
        Note("Uses the selected music layer (or the first one). Fit again after changing the edit.", 8)
    }
}

@Composable
fun MasterPanel(vm: EditorViewModel) {
    val m = vm.project?.master
    var eq by remember { mutableStateOf(m?.dialogueEq ?: true) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Finishes the whole mix like a film: measured to the loudness standard where you'll show it, a limiter so nothing ever clips, and an EQ that keeps voices clear.")
        PillRow { Pill("Dialogue EQ", eq) { eq = !eq } }
        Head("Master for")
        PillRow {
            Pill("Streaming (-14)", false) { if (vm.soundBusy == null) vm.master(-14f, eq) }
            Pill("YouTube (-14)", false) { if (vm.soundBusy == null) vm.master(-14f, eq) }
            Pill("Cinema / TV (-24)", false) { if (vm.soundBusy == null) vm.master(-24f, eq) }
            Pill("Loud social (-11)", false) { if (vm.soundBusy == null) vm.master(-11f, eq) }
        }
        if (m?.on == true) PillRow { Pill("Turn mastering off", false) { vm.masterOff() } }
        Note(vm.soundBusy ?: (if (m?.on == true) "Mastered: measured ${"%.1f".format(m.measuredLufs)} LUFS → ${"%.0f".format(m.targetLufs)} LUFS (${"%.1f".format(m.gainDb)} dB)." else "Master after the edit and the music are done; again if you change them."), 8)
    }
}

@Composable
fun SelfTestPanel(vm: EditorViewModel) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Runs a test picture through the real effects engine on this phone, checks every effect group changes the picture, and reads the GPU's limits. If effects don't apply, this shows why.")
        PillRow {
            Pill(if (vm.selfTestBusy) "Testing…" else "Run the self-test", false) { vm.runSelfTest() }
            vm.selfTestResult?.let { r ->
                Pill("Copy report", false) {
                    val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Amarudu self-test", r))
                }
            }
        }
        vm.selfTestResult?.let { r ->
            Text(r.substringBefore("--- app ---").trim(), fontSize = 11.sp, color = White,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
        }
        Note("Copy the report and paste it to me: it includes the self-test and the app's recent events.", 4)
    }
}

@Composable
fun ExplosionPanel(vm: EditorViewModel) {
    val p = vm.params
    var size by remember { mutableFloatStateOf(0.45f) }
    var gunSize by remember { mutableFloatStateOf(0.12f) }
    DisposableEffect(Unit) { onDispose { vm.pickPoint = null } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Note("Action in one tap at the playhead: picture, camera shake and sound together.")
        Head("Explosion")
        PillRow { Pill("Place it (tap)", vm.pickPoint == "vfx2") { vm.pickPoint = if (vm.pickPoint == "vfx2") null else "vfx2" } }
        ValueSlider("Size", "${(size * 100).roundToInt()}", size, 0.15f..1f) { size = it }
        PillRow { Pill("Explosion here", false) { vm.explosionAt(p.vfx2X, p.vfx2Y, size) } }
        Note("Flash, a fireball rolling into black smoke, a shockwave, flying debris, a violent shake and the blast.", 4)
        Head("Gunshot")
        PillRow { Pill("Place the muzzle (tap)", vm.pickPoint == "vfx1") { vm.pickPoint = if (vm.pickPoint == "vfx1") null else "vfx1" } }
        ValueSlider("Flash size", "${(gunSize * 100).roundToInt()}", gunSize, 0.05f..0.4f) { gunSize = it }
        PillRow { Pill("Shot here", false) { vm.gunshotAt(p.vfx1X(), p.vfxY, gunSize) } }
        Note("Muzzle flash, a recoil jolt and the shot with its echo. Move the playhead a few frames and tap again for bursts.", 4)
    }
}

private fun com.cineforge.app.engine.GradeParams.vfx1X() = vfxX


/** Superpowers: one target, found again in every frame by AI, and powers placed at the playhead. */
@Composable
fun PowersPanel(vm: EditorViewModel) {
    val E = com.cineforge.app.model.PowerEvent
    var color by remember { mutableIntStateOf(0) }
    var trailSec by remember { mutableFloatStateOf(2f) }
    var cloakSec by remember { mutableFloatStateOf(1.2f) }
    var portalSize by remember { mutableFloatStateOf(0.32f) }
    val busy = vm.powerBusy
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { u -> if (u != null) vm.setPortalImage(u) }
    DisposableEffect(Unit) { onDispose { vm.pickPoint = null } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        if (busy != null) Note(busy + " (keep the app open)")
        Head("Quality")
        val cin = vm.project?.cinemaFx == true
        PillRow {
            Pill("Fast", !cin) { vm.setCinemaFx(false) }
            Pill("Cinema quality", cin) { vm.setCinemaFx(true) }
            if (cin) Pill("Rebuild backgrounds", false) { vm.rebuildPlate() }
        }
        Note(if (cin) "Exports use the AI at full size: crisp hair and edges, and erased areas at your video's own resolution. Slower to export." else "Quick to export. Switch to Cinema quality for your final export.", 4)
        val lp = vm.lamaProgress
        if (!vm.lamaReady) PillRow { Pill(if (lp != null) "Downloading… ${(lp * 100).toInt()}%" else "Get the sharp fill model (208 MB, once)", false) { vm.downloadLama() } }
        if (!vm.lamaReady) Note("Fills spots the camera never saw behind the target with much more detail. Free, downloaded once over Wi-Fi.", 4)
        Head("Who")
        PillRow {
            Pill("Everyone", vm.powerTarget == 0) { vm.powerTarget = 0 }
            Pill("A person", vm.powerTarget == 1) { vm.powerTarget = 1; vm.pickPoint = "power" }
            Pill("An object", vm.powerTarget == 2) { vm.powerTarget = 2; vm.pickPoint = "power" }
        }
        if (vm.powerTarget != 0) PillRow { Pill(if (vm.powerTap == null) "Tap them on the picture" else "Pick again (tap)", vm.pickPoint == "power") { vm.pickPoint = if (vm.pickPoint == "power") null else "power" } }
        Note("AI finds them again in every frame. The first vanishing power builds a clean background from the clip itself (a few seconds per second of video). It works best when they move around or the camera moves.", 4)
        Head("Colour")
        PillRow { com.cineforge.app.engine.Powers.COLOR_NAMES.forEachIndexed { i, n -> Pill(n, color == i) { color = i } } }

        Head("Touch up the selection")
        PillRow {
            Pill("Show selection", vm.showSelection) { vm.showSelectionOn(!vm.showSelection) }
            Pill("Paint", vm.fixPainting) { vm.fixPainting = !vm.fixPainting; if (vm.fixPainting) { vm.pickPoint = null; if (!vm.showSelection) vm.showSelectionOn(true) } }
        }
        if (vm.fixPainting) {
            PillRow {
                Pill("Add to it", vm.fixAdd) { vm.fixAdd = true }
                Pill("Take away", !vm.fixAdd) { vm.fixAdd = false }
                if (vm.fixStrokes.isNotEmpty()) Pill("Clear paint", false) { vm.fixStrokes.clear() }
            }
            ValueSlider("Brush", "${(vm.fixBrush * 100).roundToInt()}", vm.fixBrush, 0.008f..0.1f) { vm.fixBrush = it }
            PillRow {
                Pill("Save: this moment", false) { vm.saveFix(0.4f) }
                Pill("± 2 s", false) { vm.saveFix(2f) }
                Pill("Whole clip", false) { vm.saveFix(-1f) }
            }
        }
        Note("Blue = what the AI picked. Paint what it missed (or take away what it grabbed by mistake), then save it for this moment or the whole clip. Touch-ups follow the person or object as they move.", 4)
        if ((vm.powerClipInfo?.fixes?.size ?: 0) > 0) PillRow { Pill("Remove touch-ups (${vm.powerClipInfo?.fixes?.size})", false) { vm.clearFixes() } }

        Head("Locked to the scene")
        val locked = vm.powerClipInfo?.lock == true
        PillRow { Pill(if (locked) "Locked ✓ (tap to unlock)" else "Lock effects to the scene", locked) { vm.lockToScene(!locked) } }
        Note("Tracks the camera so portals, fire, sparks, smoke and explosions stay in their place in the scene (with perspective) while the camera moves. Place them first, then lock.", 4)

        Head("Remove")
        PillRow { Pill("Erase from the whole clip", false) { vm.addPower(E.REMOVE) } }
        Note("Gone from every frame, with the background filled in behind them.", 4)

        Head("Invisibility cloak")
        ValueSlider("Transition", "%.1fs".format(cloakSec), cloakSec, 0.3f..3f) { cloakSec = it }
        PillRow {
            Pill("Vanish", false) { vm.addPower(E.CLOAK, 0, color, cloakSec) }
            Pill("Glass shimmer", false) { vm.addPower(E.CLOAK, 1, color, cloakSec) }
            Pill("Reappear", false) { vm.addPower(E.CLOAK, 2, color, cloakSec) }
        }
        Note("Vanish: they burn away into glowing embers. Glass shimmer: they turn into rippling, light-bending glass. Reappear: they burn back in.", 4)

        Head("Teleport")
        PillRow {
            Pill("Teleport out", false) { vm.addPower(E.TELEPORT, 0, color) }
            Pill("Teleport in", false) { vm.addPower(E.TELEPORT, 1, color) }
        }
        Note("Energy crackles over the body, then a flash, a column of light and a shockwave, and they're gone (or arrive). Add Trailer sounds → Whoosh or Impact for the sound.", 4)

        Head("Speed-force trails")
        ValueSlider("Length", "%.1fs".format(trailSec), trailSec, 0.5f..8f) { trailSec = it }
        PillRow {
            Pill("Echo ghosts", false) { vm.addPower(E.TRAILS, 0, color, trailSec) }
            Pill("Lightning streak", false) { vm.addPower(E.TRAILS, 1, color, trailSec) }
        }
        Note("Ghost copies follow them, or a crackling lightning streak. Best on someone running across the frame.", 4)

        Head("Freeze the world")
        var freezeSec by remember { mutableFloatStateOf(3f) }
        ValueSlider("Length", "%.1fs".format(freezeSec), freezeSec, 0.5f..10f) { freezeSec = it }
        PillRow { Pill("Freeze here", false) { vm.addPower(E.FREEZE, 0, color, freezeSec) } }
        Note("Everything stops at the playhead with a time-stop wave, except them: they keep moving through the frozen world. Best on a tripod or a steady shot.", 4)

        Head("Disintegrate to dust")
        var dustSec by remember { mutableFloatStateOf(2.5f) }
        var dustDir by remember { mutableIntStateOf(0) }
        ValueSlider("Length", "%.1fs".format(dustSec), dustSec, 0.8f..6f) { dustSec = it }
        PillRow {
            Pill("Drift right", dustDir == 0) { dustDir = 0 }
            Pill("Drift left", dustDir == 1) { dustDir = 1 }
            Pill("Rise up", dustDir == 2) { dustDir = 2 }
        }
        PillRow { Pill("Crumble here", false) { vm.addPower(E.DUST, dustDir, color, dustSec) } }
        Note("They crumble into ash from one side and drift away on the wind.", 4)

        Head("Clone army")
        var clones by remember { mutableFloatStateOf(4f) }
        var cloneSec by remember { mutableFloatStateOf(4f) }
        ValueSlider("Clones", "${clones.roundToInt()}", clones, 2f..8f) { clones = it }
        ValueSlider("Length", "%.1fs".format(cloneSec), cloneSec, 1f..12f) { cloneSec = it }
        PillRow { Pill("Clones here", false) { vm.addPower(E.CLONES, 0, color, cloneSec, 1f, clones.roundToInt().toFloat()) } }
        Note("Copies of them stand around them, each a moment behind, with a back row for depth. Best with one person and room around them.", 4)

        Head("Portal")
        PillRow {
            Pill("Place it (tap)", vm.pickPoint == "portal") { vm.pickPoint = if (vm.pickPoint == "portal") null else "portal" }
            Pill(if (vm.portalImage == null) "Other side: pick a photo" else "Change the photo", false) {
                picker.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        }
        ValueSlider("Size", "${(portalSize * 100).roundToInt()}", portalSize, 0.1f..0.6f) { portalSize = it }
        PillRow { Pill("Open portal here", false) { vm.addPower(E.PORTAL, 0, if (color == 0) 1 else color, 30f, 1f, portalSize) } }
        Note("A ring of sparks spins open onto your photo (or a swirling void). People walk in front of it.", 4)

        Head("This clip")
        val n = vm.powerClipInfo?.events?.size ?: 0
        Note(if (n == 0) "No powers yet." else "$n power${if (n > 1) "s" else ""} on this clip.", 4)
        PillRow {
            Pill("Undo last", false) { vm.undoLastPower() }
            Pill("Remove all", false) { vm.clearPowers() }
        }
    }
}


/** Auto captions: on-device speech recognition → timed subtitles on the overlay track. */
@Composable
fun CaptionsPanel(vm: EditorViewModel) {
    var lang by remember { mutableStateOf<String?>(null) }
    var style by remember { mutableStateOf("") }
    val busy = vm.captionBusy
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        if (busy != null) Note(busy + " (keep the app open)")
        Note("Listens to everything said in your clips (on the phone, offline) and writes timed captions.")
        if (!vm.captionsReady) {
            PillRow { Pill(busy ?: "Get the speech model (~80 MB, once)", false) { vm.downloadCaptionModel() } }
            Note("OpenAI Whisper, free. Downloaded once over Wi-Fi; after that it works without internet.", 4)
        }
        Head("Language")
        PillRow {
            listOf(null to "Detect", "en" to "English", "ta" to "Tamil", "hi" to "Hindi", "fr" to "French", "es" to "Spanish", "de" to "German").forEach { (k, n) -> Pill(n, lang == k) { lang = k } }
        }
        Head("Style")
        PillRow {
            Pill("Clean", style == "") { style = "" }
            Pill("Cinema", style == "cinema") { style = "cinema" }
            Pill("Bold box", style == "bold") { style = "bold" }
        }
        PillRow {
            Pill(if (busy != null && vm.captionsReady) busy else "Make captions", false) { vm.makeCaptions(lang, style) }
            if (vm.captionCount > 0) Pill("Remove captions (${vm.captionCount})", false) { vm.removeCaptions() }
        }
        Note("Each caption is its own piece on the overlay track: move, trim or delete any of them.", 4)
    }
}
