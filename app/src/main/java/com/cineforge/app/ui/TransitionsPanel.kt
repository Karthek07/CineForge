package com.cineforge.app.ui

import com.cineforge.app.safeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.EASINGS
import com.cineforge.app.engine.TRANSITION_MAX_MS
import com.cineforge.app.engine.TRANSITION_MIN_MS
import com.cineforge.app.engine.TransitionType
import com.cineforge.app.model.Transition
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Transitions panel for the cut before [clipId]: pick a look, then shape it. */
@Composable
fun TransitionPanel(vm: EditorViewModel, clipId: String) {
    val p = vm.project ?: return
    val current = p.transitionBefore(clipId)
    val type = TransitionType.of(current?.type)
    val cutIndex = p.clips.indexOfFirst { it.id == clipId }

    Column(Modifier.panelScroll().padding(top = 10.dp)) {
        Text(
            when (clipId) {
                com.cineforge.app.model.Transition.INTRO -> "Opening (into the first clip)"
                com.cineforge.app.model.Transition.OUTRO -> "Ending (out of the last clip)"
                else -> "Cut ${cutIndex} → ${cutIndex + 1}"
            } + (type?.let { " · ${it.label}" } ?: " · no transition"),
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 18.dp, bottom = 6.dp),
        )
        LazyRow(contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                TransitionCard("None", null, selected = type == null) { vm.setTransition(clipId, null) }
            }
            items(TransitionType.VISIBLE + listOfNotNull(type?.takeIf { it.hidden })) { t ->
                TransitionCard(t.label, t, selected = t == type) {
                    val base = current ?: Transition(clipId = clipId, type = t.id)
                    val next = if (t == type) base else base.copy(
                        type = t.id,
                        durationMs = t.defaultMs,
                        direction = base.direction.safeIn(0, (t.variants.size - 1).coerceAtLeast(0)),
                    )
                    vm.setTransition(clipId, next, preview = true)
                }
            }
        }
        if (cutIndex > 0) SoundOfCut(vm, clipId)
        if (current != null && type != null) {
            TransitionControls(vm, clipId, current, type)
        } else {
            Text(
                "Pick a transition above. Both shots blend across the cut, each keeping its own framing and grade. The timeline length never changes.",
                fontSize = 12.sp, color = Dim, modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            )
            Row(Modifier.padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Mix of cinematic (all cuts)", false) { vm.randomCinematicAll() }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

/** J and L cuts: the sound crosses before or after the picture. */
@Composable
private fun SoundOfCut(vm: EditorViewModel, clipId: String) {
    val p = vm.project ?: return
    val (mode, ms) = com.cineforge.app.model.TimelineOps.cutSound(p, clipId)
    var x by remember(clipId, mode, ms) { mutableFloatStateOf(if (mode == 0) 700f else ms.toFloat()) }
    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Sound", fontSize = 12.sp, color = Muted, modifier = Modifier.width(48.dp))
        listOf("None", "J cut", "L cut").forEachIndexed { i, n -> Pill(n, mode == i) { vm.setCutSound(clipId, i, x.toLong()) } }
    }
    Text(when (mode) { 1 -> "You hear the next shot before you see it."; 2 -> "The last shot is still heard over the next one."; else -> "Sound and picture change together. J: the next shot is heard first. L: the last one runs on." },
        fontSize = 11.sp, color = Dim, modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp))
    if (mode > 0) {
        val max = com.cineforge.app.model.TimelineOps.cutSoundMax(p, clipId, mode).coerceIn(200L, 4000L).toFloat()
        ValueSlider(if (mode == 1) "How early" else "How long", "%.1f s".format(x / 1000f), x.safeIn(100f, max), 100f..max, onFinished = { vm.setCutSound(clipId, mode, x.toLong()) }) { x = it }
    }
}

@Composable
private fun TransitionControls(vm: EditorViewModel, clipId: String, t: Transition, type: TransitionType) {
    // Sliders edit locally and commit once on release, so one drag = one undo step and one rebuild.
    var dur by remember(t) { mutableFloatStateOf(t.durationMs.toFloat()) }
    var amt by remember(t) { mutableFloatStateOf(t.intensity) }
    Spacer(Modifier.height(8.dp))
    ValueSlider("Duration", "%.1fs".format(dur / 1000f), dur, TRANSITION_MIN_MS.toFloat()..TRANSITION_MAX_MS.toFloat(), default = 600f,
        onFinished = { vm.setTransition(clipId, t.copy(durationMs = (dur / 50f).roundToInt() * 50L), preview = true) },
    ) { dur = it }
    ValueSlider("Intensity", "${(amt * 100).roundToInt()}", amt, 0.1f..1.5f, default = 1f,
        onFinished = { vm.setTransition(clipId, t.copy(intensity = amt), preview = true) },
    ) { amt = it }
    if (type.variants.isNotEmpty()) {
        OptionRow(if (type.variants.first() == "Left") "Direction" else "Style", type.variants, t.direction) {
            vm.setTransition(clipId, t.copy(direction = it), preview = true)
        }
    }
    OptionRow("Easing", EASINGS, t.easing, 1) { vm.setTransition(clipId, t.copy(easing = it), preview = true) }
    Spacer(Modifier.height(6.dp))
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Pill("▶ Preview", false) { vm.previewCut(clipId, t.durationMs) }
        Pill("Apply to all cuts", false) { vm.applyTransitionToAll(t) }
        Pill("Mix of cinematic", false) { vm.randomCinematicAll() }
    }
}

@Composable
private fun OptionRow(title: String, options: List<String>, selected: Int, default: Int = 0, onPick: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 12.sp, color = Muted, modifier = Modifier.width(68.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            ResetWord(selected != default) { onPick(default) }
            options.forEachIndexed { i, o ->
                Text(
                    o, fontSize = 11.sp,
                    fontWeight = if (i == selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (i == selected) Bg else White,
                    modifier = Modifier.clip(RoundedCornerShape(9.dp)).background(if (i == selected) White else ChipBg)
                        .clickable { onPick(i) }.padding(horizontal = 11.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun TransitionCard(label: String, type: TransitionType?, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.width(76.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(54.dp).clip(RoundedCornerShape(12.dp)).background(if (selected) ChipSel else ChipBg)
                .border(1.5.dp, if (selected) White else Color.Transparent, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(36.dp)) { drawTransitionIcon(type) }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            label, fontSize = 11.sp, minLines = 2, maxLines = 2, lineHeight = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center, overflow = TextOverflow.Ellipsis,
            color = if (selected) White else Muted, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

/** Small monochrome pictogram of each transition on a 36-unit grid. */
private fun DrawScope.drawTransitionIcon(type: TransitionType?) {
    val u = size.minDimension / 36f
    val w = Color.White
    val g = Color(0xFF7A7A7A)
    val s = Stroke(width = 2f * u, cap = StrokeCap.Round)
    fun o(x: Float, y: Float) = Offset(x * u, y * u)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, c: Color = w, sw: Float = 2f) =
        drawLine(c, o(x1, y1), o(x2, y2), sw * u, StrokeCap.Round)
    fun frame(x: Float, y: Float, fw: Float, fh: Float, c: Color = w) =
        drawRoundRect(c, o(x, y), Size(fw * u, fh * u), androidx.compose.ui.geometry.CornerRadius(2.5f * u), style = s)
    when (type) {
        null -> { drawCircle(g, 11f * u, o(18f, 18f), style = s); line(10f, 26f, 26f, 10f, g) }
        TransitionType.WHIP -> {
            frame(15f, 9f, 16f, 18f)
            line(3f, 13f, 12f, 13f); line(6f, 18f, 12f, 18f, g); line(3f, 23f, 12f, 23f)
        }
        TransitionType.ZOOM_PUNCH -> {
            frame(12f, 12f, 12f, 12f)
            listOf(0f, 90f, 180f, 270f).forEach { a ->
                val r = Math.toRadians(a + 45.0)
                line(18f + 9f * cos(r).toFloat(), 18f + 9f * sin(r).toFloat(), 18f + 15f * cos(r).toFloat(), 18f + 15f * sin(r).toFloat())
            }
        }
        TransitionType.PUSH -> { frame(3f, 10f, 13f, 16f, g); frame(19f, 10f, 14f, 16f); line(13f, 18f, 23f, 18f) }
        TransitionType.SHAKE -> {
            frame(10f, 10f, 16f, 16f, g); frame(12f, 8f, 16f, 16f)
            line(4f, 9f, 6f, 13f); line(6f, 13f, 4f, 17f); line(32f, 19f, 30f, 23f); line(30f, 23f, 32f, 27f)
        }
        TransitionType.SPEED_RAMP -> {
            val path = Path().apply { moveTo(4f * u, 28f * u); cubicTo(14f * u, 28f * u, 16f * u, 26f * u, 20f * u, 18f * u); cubicTo(23f * u, 10f * u, 26f * u, 8f * u, 32f * u, 8f * u) }
            drawPath(path, w, style = s); line(4f, 31f, 32f, 31f, g, 1.5f)
        }
        TransitionType.LIGHT_LEAK -> {
            drawCircle(Brush.radialGradient(listOf(Color(0xFFFFFFFF), Color(0x00FFFFFF)), o(10f, 12f), 22f * u), 22f * u, o(10f, 12f))
            frame(5f, 8f, 26f, 20f, g)
        }
        TransitionType.FILM_BURN -> {
            frame(5f, 8f, 26f, 20f, g)
            val path = Path().apply {
                moveTo(18f * u, 10f * u); cubicTo(26f * u, 14f * u, 27f * u, 22f * u, 20f * u, 26f * u)
                cubicTo(13f * u, 27f * u, 9f * u, 20f * u, 14f * u, 15f * u); cubicTo(15f * u, 19f * u, 18f * u, 19f * u, 18f * u, 10f * u); close()
            }
            drawPath(path, w)
        }
        TransitionType.FLARE -> {
            line(2f, 18f, 34f, 18f, w, 1.5f); drawCircle(w, 4f * u, o(18f, 18f))
            drawCircle(g, 2.5f * u, o(9f, 22f), style = Stroke(1.5f * u)); drawCircle(g, 1.5f * u, o(5f, 24f))
        }
        TransitionType.FLASH -> {
            drawCircle(w, 5f * u, o(18f, 18f))
            for (i in 0 until 8) {
                val r = Math.toRadians(i * 45.0)
                line(18f + 9f * cos(r).toFloat(), 18f + 9f * sin(r).toFloat(), 18f + 14f * cos(r).toFloat(), 18f + 14f * sin(r).toFloat())
            }
        }
        TransitionType.DEFOCUS -> {
            drawCircle(w, 7f * u, o(13f, 15f)); drawCircle(g, 5f * u, o(24f, 21f)); drawCircle(Color(0xFF4A4A4A), 4f * u, o(15f, 26f))
        }
        TransitionType.LUMA -> {
            drawRoundRect(Brush.horizontalGradient(listOf(Color.Black, Color.White), 5f * u, 31f * u), o(5f, 9f), Size(26f * u, 18f * u))
            frame(5f, 9f, 26f, 18f, g)
        }
        TransitionType.CHROMA -> {
            drawCircle(Color(0xFFBBBBBB), 8f * u, o(15f, 18f), style = s)
            drawCircle(w, 8f * u, o(18f, 18f), style = s)
            drawCircle(Color(0xFF777777), 8f * u, o(21f, 18f), style = s)
        }
        TransitionType.GLASS -> {
            frame(5f, 8f, 26f, 20f)
            line(14f, 8f, 18f, 18f, w, 1.5f); line(18f, 18f, 31f, 15f, w, 1.5f); line(18f, 18f, 12f, 28f, w, 1.5f); line(18f, 18f, 5f, 17f, w, 1.5f)
        }
        TransitionType.INK -> {
            val path = Path().apply {
                moveTo(8f * u, 24f * u); cubicTo(6f * u, 12f * u, 16f * u, 6f * u, 22f * u, 11f * u)
                cubicTo(31f * u, 10f * u, 32f * u, 22f * u, 25f * u, 25f * u); cubicTo(20f * u, 31f * u, 11f * u, 30f * u, 8f * u, 24f * u); close()
            }
            drawPath(path, w); drawCircle(w, 1.8f * u, o(29f, 29f)); drawCircle(w, 1.2f * u, o(6f, 9f))
        }
        TransitionType.IRIS -> {
            frame(4f, 7f, 28f, 22f, g); drawCircle(w, 7f * u, o(18f, 18f))
        }
        // ---- the Hollywood set: two overlapping frames, the way an editor thinks of a blend
        TransitionType.DISSOLVE -> {
            frame(4f, 8f, 18f, 14f, g); frame(14f, 14f, 18f, 14f)
            drawRect(Color(0x55FFFFFF), o(14f, 14f), Size(8f * u, 8f * u))
        }
        TransitionType.DIP -> {
            drawRoundRect(Brush.horizontalGradient(listOf(Color.White, Color.Black, Color.White), 5f * u, 31f * u), o(5f, 9f), Size(26f * u, 18f * u))
            frame(5f, 9f, 26f, 18f, g)
        }
        TransitionType.LUMA_DISSOLVE -> {
            frame(5f, 9f, 26f, 18f, g)
            drawCircle(w, 4f * u, o(13f, 15f)); drawCircle(Color(0xFFAAAAAA), 3f * u, o(23f, 20f)); drawCircle(Color(0xFF555555), 2.5f * u, o(16f, 23f))
        }
        TransitionType.FOCUS_DISSOLVE -> {
            drawCircle(Color(0xFF666666), 9f * u, o(14f, 16f)); drawCircle(w, 6f * u, o(22f, 21f), style = s)
        }
        TransitionType.LIGHT_DISSOLVE -> {
            frame(5f, 8f, 26f, 20f, g)
            drawCircle(Brush.radialGradient(listOf(Color(0xFFFFFFFF), Color(0x00FFFFFF)), o(26f, 12f), 18f * u), 18f * u, o(26f, 12f))
        }
        TransitionType.FLARE_WIPE -> {
            frame(5f, 8f, 26f, 20f, g)
            line(2f, 18f, 34f, 18f, w, 1.2f); drawCircle(w, 3.5f * u, o(18f, 18f)); line(18f, 8f, 18f, 28f, g, 1f)
        }
        TransitionType.SEAMLESS_WHIP -> {
            frame(3f, 10f, 12f, 16f, g); frame(21f, 10f, 12f, 16f)
            line(12f, 14f, 24f, 14f); line(10f, 18f, 26f, 18f, g); line(12f, 22f, 24f, 22f)
        }
        TransitionType.SEAMLESS_PUSH -> {
            frame(6f, 9f, 24f, 18f, g); frame(12f, 13f, 12f, 10f)
            line(7f, 10f, 11f, 13f); line(29f, 10f, 25f, 13f); line(7f, 26f, 11f, 23f); line(29f, 26f, 25f, 23f)
        }
        TransitionType.PASSING -> {
            drawRect(Color.White, o(5f, 9f), Size(12f * u, 18f * u))
            frame(5f, 9f, 26f, 18f, g)
            drawCircle(Color(0xFF8A8A8A), 3f * u, o(18f, 13f)); drawRoundRect(Color(0xFF8A8A8A), o(14f, 16f), Size(8f * u, 11f * u), androidx.compose.ui.geometry.CornerRadius(3f * u))
        }
        TransitionType.SOFT_WIPE -> {
            drawRoundRect(Brush.horizontalGradient(listOf(Color(0xFF555555), Color(0xFF555555), Color.White), 5f * u, 31f * u), o(5f, 9f), Size(26f * u, 18f * u))
            frame(5f, 9f, 26f, 18f, g)
        }
    }
}
