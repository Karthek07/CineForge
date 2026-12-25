package com.cineforge.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import kotlin.math.roundToInt

/** Film motion: shutter-angle motion blur and true 24p. */
@Composable
fun FilmMotionPanel(vm: EditorViewModel) {
    val p = vm.project ?: return
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Text("Phones and drones use a very fast shutter, so motion looks choppy and \"video\". Film cameras shoot at 180°: every frame holds a little motion blur.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Text("Motion blur (shutter angle)", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Off" to 0, "90°" to 90, "180° film" to 180, "270°" to 270, "360° dreamy" to 360).forEach { (n, d) ->
                Pill(n, p.shutterDeg == d) { vm.setFilmMotion(d, p.cine24) }
            }
        }
        Text("Cinematic 24p", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
        Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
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
        if (p.lookMatch != null) ValueSlider("Strength", "${(p.lookMatchAmt * 100).roundToInt()}%", p.lookMatchAmt, 0f..1f) { vm.update(vm.params.copy(lookMatchAmt = it)) }
        Text("Pause on a typical frame of your shot first: it's measured against the still.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp))
    }
}

/** Freeze frame + push-in. */
@Composable
fun FreezePanel(vm: EditorViewModel) {
    var name by remember { mutableStateOf("") }
    var hold by remember { mutableLongStateOf(2500L) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 16.dp)) {
        Text("Freezes the moment at the playhead with a slow push-in, a flash and an impact.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Text("Hold", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
