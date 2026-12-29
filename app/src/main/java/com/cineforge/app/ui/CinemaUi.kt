package com.cineforge.app.ui

import com.cineforge.app.engine.GradeParams
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import kotlin.math.roundToInt

/** Film motion: shutter-angle motion blur and true 24p. */
@Composable
fun FilmMotionPanel(vm: EditorViewModel) {
    val p = vm.project ?: return
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        Text("Phones and drones use a very fast shutter, so motion looks choppy and \"video\". Film cameras shoot at 180°: every frame holds a little motion blur.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Text("Motion blur (shutter angle)", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ResetOne(p.shutterDeg != 0) { vm.setFilmMotion(0, p.cine24) }
            listOf("Off" to 0, "90°" to 90, "180° film" to 180, "270°" to 270, "360° dreamy" to 360).forEach { (n, d) ->
                Pill(n, p.shutterDeg == d) { vm.setFilmMotion(d, p.cine24) }
            }
        }
        Text("Cinematic 24p", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
        Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ResetOne(p.cine24) { vm.setFilmMotion(p.shutterDeg, false) }
            Pill("Off", !p.cine24) { vm.setFilmMotion(p.shutterDeg, false) }
            Pill("On: true 24p", p.cine24) { vm.setFilmMotion(p.shutterDeg, true) }
        }
        Text("30 and 60 fps clips are rebuilt on film cadence: each 24p frame is made from the real frames around it by motion analysis, not by dropping frames. Export is then 24 fps.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp))
        Text("Applies to clips at normal speed (slow-motion clips keep their own smooth frames). Heavy work: the preview may play slower, the export takes longer.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp))
    }
}

/** Look from a movie still. */
@Composable
fun LookStillPanel(vm: EditorViewModel) {
    val p = vm.params
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) vm.lookFromStill(u)
    }
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        Text("Pick a frame from any film you love (a screenshot is fine). The app matches your shot's colour, contrast and tone to it, on top of your grade.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Text(if (vm.gradeClip != null) "Applies to the selected clip." else "Applies to all clips (select a clip to change only that one).",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 6.dp))
        Row(Modifier.padding(start = 18.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (vm.lookBusy) "Matching…" else "Pick a movie still", false) {
                if (!vm.lookBusy) picker.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            if (p.lookMatch != null) Pill("Remove", false) { vm.update(vm.params.copy(lookMatch = null)) }
        }
        if (p.lookMatch != null) ValueSlider("Strength", "${(p.lookMatchAmt * 100).roundToInt()}%", p.lookMatchAmt, 0f..1f, default = 1f) { vm.update(vm.params.copy(lookMatchAmt = it)) }
        Text("Pause on a typical frame of your shot first: it's measured against the still.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp))
    }
}

/** Freeze frame + push-in. */
@Composable
fun FreezePanel(vm: EditorViewModel) {
    var name by remember { mutableStateOf("") }
    var hold by remember { mutableLongStateOf(2500L) }
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        Text("Freezes the moment at the playhead with a slow push-in, a flash and an impact.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Text("Hold", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ResetOne(hold != 2500L) { hold = 2500L }
            listOf(1500L, 2500L, 4000L).forEach { d -> Pill("${d / 1000.0}s", hold == d) { hold = d } }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Freeze + push-in", false) { vm.freezeFrame(0, "", hold) }
            Pill("Colour pop", false) { vm.freezeFrame(2, "", hold) }
            Pill("Character intro", false) { vm.freezeFrame(1, name, hold) }
        }
        OutlinedTextField(value = name, onValueChange = { name = it }, placeholder = { Text("Character name (for the intro)", fontSize = 13.sp) },
            singleLine = true, colors = bwFieldColors(), modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp))
        Text("Character intro: black-and-white freeze with the name as a lower third, like a heist or action film.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
    }
}

/** Night denoise for the selected clip (or all). */
@Composable
fun DenoisePanel(vm: EditorViewModel) {
    val c = vm.selectedClip?.takeIf { cl -> vm.project?.clips?.any { it.id == cl.id } == true }
    var v by remember(c?.id) { mutableFloatStateOf(c?.denoise ?: (vm.project?.clips?.firstOrNull { !it.isImage }?.denoise ?: 0f)) }
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        Text("Cleans grain and colour noise from dark shots by combining each frame with the previous clean frame, lined up by motion, so detail stays sharp.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Text(if (c != null) "Applies to the selected clip." else "Applies to all clips (select a clip to change only that one).", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 6.dp))
        ValueSlider("Strength", if (v == 0f) "Off" else "${(v * 100).roundToInt()}", v, 0f..1f, default = 0f, onFinished = { vm.setDenoise(c?.id, v) }) { v = it }
        Row(Modifier.padding(start = 18.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Off" to 0f, "Light" to 0.35f, "Night" to 0.65f, "Very dark" to 0.9f).forEach { (n, a) -> Pill(n, v == a) { v = a; vm.setDenoise(c?.id, a) } }
        }
        Text("Uses motion analysis on every frame: export takes longer.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 8.dp))
    }
}

/** AI relight. */
@Composable
fun RelightPanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        if (!vm.depthAvailable) { Text("The depth AI model isn't in this build.", fontSize = 12.sp, color = White, modifier = Modifier.padding(20.dp)); return@Column }
        Text("A virtual light on your subject, shaped by the AI depth map. Works best on people and objects close to the camera.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ResetGrade(vm) { val d = GradeParams(); it.copy(relight = 0f, rimLight = 0f, relightAz = d.relightAz, relightEl = d.relightEl, relightWarm = d.relightWarm) }
            Pill("Off", p.relight == 0f && p.rimLight == 0f) { vm.update(vm.params.copy(relight = 0f, rimLight = 0f)) }
            Pill("Key left", false) { vm.update(vm.params.copy(relight = 0.6f, relightAz = 160f, relightEl = 0.5f, relightWarm = 0.2f, rimLight = 0f)) }
            Pill("Key right", false) { vm.update(vm.params.copy(relight = 0.6f, relightAz = 20f, relightEl = 0.5f, relightWarm = 0.2f, rimLight = 0f)) }
            Pill("Golden side", false) { vm.update(vm.params.copy(relight = 0.7f, relightAz = 175f, relightEl = 0.25f, relightWarm = 0.9f, rimLight = 0.3f)) }
            Pill("Moon rim", false) { vm.update(vm.params.copy(relight = 0.25f, relightAz = 30f, relightEl = 0.6f, relightWarm = -0.8f, rimLight = 0.8f)) }
            Pill("Top light", false) { vm.update(vm.params.copy(relight = 0.6f, relightAz = 90f, relightEl = 0.9f, relightWarm = 0f, rimLight = 0f)) }
        }
        ValueSlider("Key light", "${(p.relight * 100).roundToInt()}", p.relight, 0f..1f, default = 0f) { vm.update(vm.params.copy(relight = it)) }
        ValueSlider("Direction", "${p.relightAz.roundToInt()}°", p.relightAz, 0f..360f, default = 150f) { vm.update(vm.params.copy(relightAz = it)) }
        ValueSlider("Height", "${(p.relightEl * 100).roundToInt()}", p.relightEl, 0f..1f, default = 0.5f) { vm.update(vm.params.copy(relightEl = it)) }
        ValueSlider("Colour", if (p.relightWarm >= 0) "warm ${(p.relightWarm * 100).roundToInt()}" else "cool ${(-p.relightWarm * 100).roundToInt()}", p.relightWarm, -1f..1f, default = 0.3f) { vm.update(vm.params.copy(relightWarm = it)) }
        ValueSlider("Rim light", "${(p.rimLight * 100).roundToInt()}", p.rimLight, 0f..1f, default = 0f) { vm.update(vm.params.copy(rimLight = it)) }
    }
}

/** Skin and face cleanup. */
@Composable
fun SkinPanel(vm: EditorViewModel) {
    val p = vm.params
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        Text("Works only on skin colours: smooths blemishes and texture while keeping edges, eyes and hair sharp, and evens blotchy or red tone toward natural skin.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        ValueSlider("Smooth skin", "${(p.skinSmooth * 100).roundToInt()}", p.skinSmooth, 0f..1f, default = 0f) { vm.update(vm.params.copy(skinSmooth = it)) }
        ValueSlider("Even tone", "${(p.skinEven * 100).roundToInt()}", p.skinEven, 0f..1f, default = 0f) { vm.update(vm.params.copy(skinEven = it)) }
        Row(Modifier.padding(start = 18.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ResetGrade(vm) { it.copy(skinSmooth = 0f, skinEven = 0f) }
            listOf("Off" to (0f to 0f), "Subtle" to (0.3f to 0.25f), "Film beauty" to (0.55f to 0.45f)).forEach { (n, v) ->
                Pill(n, p.skinSmooth == v.first && p.skinEven == v.second) { vm.update(vm.params.copy(skinSmooth = v.first, skinEven = v.second)) }
            }
        }
        Text("Keep it subtle: real skin texture reads as high-end on a big screen.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 8.dp))
    }
}

/** Object removal. */
@Composable
fun RemovePanel(vm: EditorViewModel) {
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        Text("Paint over what to remove on the picture above. For locked-off shots (tripod or steady drone hover).",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        ValueSlider("Brush", "${(vm.removeBrush * 100).roundToInt()}", vm.removeBrush, 0.01f..0.12f) { vm.removeBrush = it }
        Text("AI generative fill (any shot, also moving camera)", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 10.dp, bottom = 4.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (vm.fillBusy != null) Pill("Cancel", false) { vm.cancelAiFill() }
            else {
                Pill("AI fill: follow the object", false) { vm.aiFill(true) }
                Pill("AI fill: fixed spot", false) { vm.aiFill(false) }
            }
        }
        Text(vm.fillBusy ?: "AI paints in what was behind it on every frame, then the clip is replaced by the cleaned version. About 1 second per frame: a 10 s clip takes a few minutes.",
            fontSize = 11.sp, color = if (vm.fillBusy != null) White else Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp))
        Text("Quick (locked-off shots)", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(vm.removeBusy ?: "Remove moving object", false) { if (vm.removeBusy == null) vm.removeObject(true) }
            Pill("Remove still object", false) { if (vm.removeBusy == null) vm.removeObject(false) }
            if (vm.removeStrokes.isNotEmpty()) Pill("Clear paint", false) { vm.removeStrokes.clear() }
        }
        Text("Moving object: someone walking through, a car passing; the clean background comes from the other frames of the clip.\nStill object: a sign, a cable, litter; filled from what's around it (best for small things).",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp))
    }
}

/** Paint layer on the preview for object removal. */
@Composable
fun RemovePaintLayer(vm: EditorViewModel, aspect: Float) {
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize().pointerInput(aspect) {
        fun frame(): androidx.compose.ui.geometry.Rect {
            val bw = size.width.toFloat(); val bh = size.height.toFloat()
            val (fw, fh) = if (bw / bh > aspect) bh * aspect to bh else bw to bw / aspect
            return androidx.compose.ui.geometry.Rect((bw - fw) / 2f, (bh - fh) / 2f, (bw + fw) / 2f, (bh + fh) / 2f)
        }
        fun add(o: androidx.compose.ui.geometry.Offset) {
            val r = frame()
            vm.removeStrokes.add(floatArrayOf(((o.x - r.left) / r.width).coerceIn(0f, 1f), ((o.y - r.top) / r.height).coerceIn(0f, 1f), vm.removeBrush))
        }
        detectDragGestures(onDragStart = { add(it) }) { ch, _ -> ch.consume(); add(ch.position) }
    }) {
        val bw = size.width; val bh = size.height
        val (fw, fh) = if (bw / bh > aspect) bh * aspect to bh else bw to bw / aspect
        val l = (bw - fw) / 2f; val t = (bh - fh) / 2f
        for (s in vm.removeStrokes) drawCircle(androidx.compose.ui.graphics.Color(0x66FF3030), s[2] * fh, androidx.compose.ui.geometry.Offset(l + s[0] * fw, t + s[1] * fh))
    }
}

/** Auto Grade: one tap, per-shot correction + matched + genre style + film finish. */
@Composable
fun AutoGradePanel(vm: EditorViewModel) {
    val p = vm.project ?: return
    var genre by remember { mutableStateOf(p.autoGenre?.let { n -> com.cineforge.app.engine.AutoGrade.Genre.entries.firstOrNull { it.name == n } } ?: com.cineforge.app.engine.AutoGrade.Genre.BLOCKBUSTER) }
    var strength by remember { mutableFloatStateOf(p.autoStrength) }
    var bars by remember { mutableStateOf(p.autoBars) }
    var finish by remember { mutableStateOf(p.autoFinish) }
    val applied = p.autoGenre != null
    fun run() = vm.autoGrade(genre, strength, bars, finish)
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        Text("Tap a style: every shot is measured and corrected (exposure, white balance, contrast) so they all match, then graded in that film style. Night and golden-hour shots get their own version.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Text("Style", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            com.cineforge.app.engine.AutoGrade.Genre.entries.forEach { g -> Pill(g.label, genre == g && applied) { genre = g; vm.autoGrade(g, strength, bars, finish) } }
        }
        Text(genre.note, fontSize = 11.sp, color = White, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp))
        ValueSlider("Strength", "${(strength * 100).roundToInt()}%", strength, 0f..1f, onFinished = { run() }) { strength = it }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Film finish", finish) { finish = !finish; vm.autoGrade(genre, strength, bars, finish) }
            Pill("2.39 bars", bars) { bars = !bars; vm.autoGrade(genre, strength, bars, finish) }
        }
        Row(Modifier.padding(start = 18.dp, top = 12.dp)) {
            Pill(vm.gradeBusy ?: if (applied) "Re-measure and re-grade" else "Auto grade all clips", false) { if (vm.gradeBusy == null) { vm.forgetShots(); run() } }
        }
        Text("Film finish = soft highlight roll-off, grain and halation. Compare: Colour → Scopes → Before / after. You can still adjust any clip by hand afterwards.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp))
    }
}

/** Make it a movie: one tap from clips (+ song) to a finished, graded, titled film. */
@Composable
fun MoviePanel(vm: EditorViewModel) {
    val p = vm.project ?: return
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) vm.addAudio(u, com.cineforge.app.model.AudioClip.KIND_MUSIC)
    }
    val onAddMusic = { picker.launch(arrayOf("audio/*")) }
    val hasMusic = p.audio.any { it.kind == com.cineforge.app.model.AudioClip.KIND_MUSIC }
    var genre by remember { mutableStateOf(com.cineforge.app.engine.AutoGrade.Genre.BLOCKBUSTER) }
    var len by remember { mutableIntStateOf(0) }
    var pace by remember { mutableIntStateOf(1) }
    var title by remember { mutableStateOf(p.name.uppercase()) }
    var director by remember { mutableStateOf("") }
    var stab by remember { mutableStateOf(true) }
    var blur by remember { mutableStateOf(true) }
    var credits by remember { mutableStateOf(true) }
    var bars by remember { mutableStateOf(true) }
    Column(Modifier.panelScroll().padding(top = 6.dp, bottom = 16.dp)) {
        Text("Picks your best moments, cuts them to the music, steadies shaky shots, adds film motion blur, grades everything in the style you choose, and adds an opening title and end credits. It becomes a new project; this one stays as it is.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Row(Modifier.padding(start = 18.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hasMusic) Text("♪ Using your music track", fontSize = 12.sp, color = White, modifier = Modifier.padding(top = 6.dp))
            else Pill("Add a song (recommended)", false) { onAddMusic() }
        }
        Text("Style", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ResetOne(genre != com.cineforge.app.engine.AutoGrade.Genre.BLOCKBUSTER) { genre = com.cineforge.app.engine.AutoGrade.Genre.BLOCKBUSTER }
            com.cineforge.app.engine.AutoGrade.Genre.entries.forEach { g -> Pill(g.label, genre == g) { genre = g } }
        }
        Text("Length", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ResetOne(len != 0) { len = 0 }
            listOf((if (hasMusic) "Whole song" else "45 s") to 0, "30 s" to 30, "60 s" to 60, "90 s" to 90, "2 min" to 120).forEach { (n, v) -> Pill(n, len == v) { len = v } }
        }
        Text("Pace", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ResetOne(pace != 1) { pace = 1 }
            listOf("Calm" to 0, "Balanced" to 1, "Energetic" to 2).forEach { (n, v) -> Pill(n, pace == v) { pace = v } }
        }
        OutlinedTextField(value = title, onValueChange = { title = it }, placeholder = { Text("Film title", fontSize = 13.sp) }, singleLine = true,
            colors = bwFieldColors(), modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 12.dp))
        OutlinedTextField(value = director, onValueChange = { director = it }, placeholder = { Text("Your name (for the credits)", fontSize = 13.sp) }, singleLine = true,
            colors = bwFieldColors(), modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Steady shaky shots", stab) { stab = !stab }
            Pill("Film motion blur", blur) { blur = !blur }
            Pill("End credits", credits) { credits = !credits }
            Pill("2.39 bars", bars) { bars = !bars }
        }
        Row(Modifier.padding(start = 18.dp, top = 14.dp)) {
            Pill(vm.movieBusy ?: "Make my movie", false) { if (vm.movieBusy == null) vm.makeMovie(genre, len, pace, title, director, stab, blur, credits, bars) }
        }
        Text("Takes about a minute (longer with many clips). Everything stays editable afterwards.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 8.dp))
    }
}


/** Paint layer for touching up the superpowers' selection (green = add, red = take away). */
@Composable
fun FixPaintLayer(vm: EditorViewModel, aspect: Float) {
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize().pointerInput(aspect) {
        fun frame(): androidx.compose.ui.geometry.Rect {
            val bw = size.width.toFloat(); val bh = size.height.toFloat()
            val (fw, fh) = if (bw / bh > aspect) bh * aspect to bh else bw to bw / aspect
            return androidx.compose.ui.geometry.Rect((bw - fw) / 2f, (bh - fh) / 2f, (bw + fw) / 2f, (bh + fh) / 2f)
        }
        fun add(o: androidx.compose.ui.geometry.Offset) {
            val r = frame()
            vm.fixStrokes.add(floatArrayOf(((o.x - r.left) / r.width).coerceIn(0f, 1f), ((o.y - r.top) / r.height).coerceIn(0f, 1f), vm.fixBrush))
        }
        detectDragGestures(onDragStart = { add(it) }) { ch, _ -> ch.consume(); add(ch.position) }
    }) {
        val bw = size.width; val bh = size.height
        val (fw, fh) = if (bw / bh > aspect) bh * aspect to bh else bw to bw / aspect
        val l = (bw - fw) / 2f; val t = (bh - fh) / 2f
        val col = if (vm.fixAdd) androidx.compose.ui.graphics.Color(0x6630FF60) else androidx.compose.ui.graphics.Color(0x66FF3030)
        for (s in vm.fixStrokes) drawCircle(col, s[2] * fh, androidx.compose.ui.geometry.Offset(l + s[0] * fw, t + s[1] * fh))
    }
}
