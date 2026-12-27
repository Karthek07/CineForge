package com.cineforge.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.Backdrops
import com.cineforge.app.engine.CAM3D_NAMES
import com.cineforge.app.engine.CAM3D_NOTES
import com.cineforge.app.model.NewPlace
import kotlin.math.roundToInt

@Composable
internal fun SwipeRow(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = content)

@Composable
internal fun Small(text: String, top: Int = 6) = Text(text, fontSize = 11.sp, lineHeight = 15.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = top.dp))

@Composable
internal fun Name(text: String) = Text(text, fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))

/** The people of a shot in another place, no green screen. */
@Composable
fun PlacePanel(vm: EditorViewModel) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> if (u != null) vm.setPlace(u) }
    val o = vm.placeOverlay; val p = o?.place
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 16.dp)) {
        SwipeRow {
            Pill(if (p == null) "Choose a photo or video" else "Change it", p == null) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
            Backdrops.NAMES.forEachIndexed { i, n -> Pill(n, o?.clip?.uri?.contains("/b_${i}_") == true) { vm.setBackdrop(i) } }
            if (p != null) Pill("Remove", false) { vm.removePlace() }
        }
        if (p == null) {
            Small("Takes the people out of this shot and puts them in another place, without a green screen. The new place lights them.", 10)
            Small("Best with one or two people, clearly seen, and a new place filmed from about the same height.")
            return@Column
        }
        fun s(label: String, v: Float, d: Float, set: (NewPlace, Float) -> NewPlace): @Composable () -> Unit = { ValueSlider(label, "${(v * 100).roundToInt()}", v, 0f..1f, default = d) { x -> vm.updatePlace { set(it, x) } } }
        s("Match the light", p.match, 0.7f) { a, v -> a.copy(match = v) }()
        s("Blur the place", p.soft, 0.35f) { a, v -> a.copy(soft = v) }()
        s("Light around the edges", p.wrap, 0.45f) { a, v -> a.copy(wrap = v) }()
        s("Shadow on the ground", p.shade, 0.7f) { a, v -> a.copy(shade = v) }()
        if (p.shade > 0f) ValueSlider("Shadow falls", if (p.shadeDir < -0.1f) "left" else if (p.shadeDir > 0.1f) "right" else "straight back", p.shadeDir, -1f..1f, default = 0.4f) { v -> vm.updatePlace { it.copy(shadeDir = v) } }
        Spacer(Modifier.height(8.dp))
        SwipeRow {
            Pill("Place stands still", o.plane == null) { if (o.plane != null) vm.placeFollows(false) }
            Pill("Place moves with the camera", o.plane != null) { if (o.plane == null) vm.placeFollows(true) }
        }
        Small("If the camera moves in your shot, let the place move with it. Drag and pinch the preview to frame the place. The shadow shows when their feet are in the picture.")
    }
}

/** A photo becomes a scene the camera moves through. */
@Composable
fun Photo3DPanel(vm: EditorViewModel) {
    val c = vm.cam3dClip; val now = c?.cam3d
    var amount by remember(c?.id) { mutableFloatStateOf(now?.amount ?: 0.6f) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 16.dp)) {
        if (c == null) { Small("Put the playhead on a photo in your timeline."); return@Column }
        SwipeRow {
            CAM3D_NAMES.forEachIndexed { i, n -> Pill(n, now?.move == i) { vm.setCam3D(i, amount) } }
            if (now != null) Pill("Remove", false) { vm.setCam3D(-1, 0f) }
        }
        Small(vm.cam3dBusy ?: now?.let { CAM3D_NOTES[it.move.coerceIn(0, CAM3D_NOTES.lastIndex)] } ?: "AI finds how near everything is and paints what hides behind it. Then the camera really moves through the photo.", 10)
        if (now != null) {
            ValueSlider("How far", "${(amount * 100).roundToInt()}", amount, 0.15f..1f, default = 0.6f) { amount = it }
            SwipeRow { if (kotlin.math.abs(amount - now.amount) > 0.01f) Pill("Use ${(amount * 100).roundToInt()}", true) { vm.setCam3D(now.move, amount) } }
            Small("The move lasts as long as the photo. Make the photo longer for a slower move. Photos with something clearly in front look best.")
        }
    }
}

/** AI rebuilds the detail of a small or soft clip. */
@Composable
fun UpscalePanel(vm: EditorViewModel) {
    val c = vm.upscaleClip; val busy = vm.upscaleBusy
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 16.dp)) {
        if (c == null) { Small("Put the playhead on a video clip."); return@Column }
        val k = com.cineforge.app.engine.UpscaleEffect.scaleFor(c.width, c.height); val o = com.cineforge.app.engine.UpscaleEffect.outSize(c.width, c.height, k.coerceAtLeast(1)); val sec = (c.endMs - c.startMs) / 1000f
        if (k == 0) { Small("This clip is ${c.width}×${c.height}: already sharp enough for a 4K film."); return@Column }
        Small("AI rebuilds fine detail, from ${c.width}×${c.height} to ${o.first}×${o.second}. The new version takes the clip's place.", 4)
        Spacer(Modifier.height(12.dp))
        if (busy != null) { Text(busy, fontSize = 14.sp, color = White, modifier = Modifier.padding(horizontal = 20.dp)); Small("Keep the app open and the phone on a charger."); Spacer(Modifier.height(10.dp)); SwipeRow { Pill("Stop", false) { vm.cancelUpscale() } } }
        else { SwipeRow { Pill("Best", true) { vm.upscaleVideo(true) }; Pill("Faster", false) { vm.upscaleVideo(false) } }
            Small("%.1f s of video. This is slow: it can take many minutes for a few seconds. Cut the clip to the part you need first. You see the time left after a moment.".format(sec), 10) }
    }
}
