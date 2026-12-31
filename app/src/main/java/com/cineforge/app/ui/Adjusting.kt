package com.cineforge.app.ui

import com.cineforge.app.safeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel

/** What the finger is changing right now. While it does, the editor shows the picture big and only this. */
internal object Adjusting {
    var on by mutableStateOf(false)
    var label by mutableStateOf("")
    var value by mutableStateOf("")
    /** Where the slider stands, 0..1; below 0 = no bar (wheels). */
    var at by mutableFloatStateOf(-1f)
    fun show(l: String, v: String, f: Float) { label = l; value = v; at = f }
}

/** Tools that work on the timeline keep it on screen; for all others the picture gets that room. */
internal val TIMELINE_TOOLS = setOf(
    Tool.CLIP_TRIM, Tool.CLIP_SPEED, Tool.AUDIO_VOLUME, Tool.AUDIO_FADE, Tool.AUDIO_TRIM, Tool.AUDIO_POSITION, Tool.TRANSITION,
    Tool.FREEZE, Tool.MULTICAM, Tool.MUSICFIT, Tool.MOVIESOUND, Tool.CAPTIONS, Tool.SCRIPT, Tool.TITLES, Tool.TRACKED_TITLE,
    Tool.TRAILER, Tool.TRAILER_SFX, Tool.BULLET, Tool.MATRIX, Tool.HYPERLAPSE, Tool.EXPLOSION, Tool.AUTOEDIT, Tool.SHOTS,
)

@Composable
internal fun AdjustingCard(modifier: Modifier) {
    Column(modifier.padding(horizontal = 20.dp, vertical = 14.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xE6101010)).padding(horizontal = 18.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Adjusting.label, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 1)
            Spacer(Modifier.weight(1f))
            Text(Adjusting.value, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 1)
        }
        if (Adjusting.at >= 0f) Box(Modifier.padding(top = 10.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF3A3A3A))) {
            Box(Modifier.fillMaxWidth(Adjusting.at.coerceIn(0f, 1f)).fillMaxHeight().background(White))
        }
    }
}

/** A thin line to move through the film while a tool covers the timeline. */
@Composable
internal fun SeekLine(vm: EditorViewModel) {
    Canvas(Modifier.fillMaxWidth().height(24.dp).padding(horizontal = 18.dp).pointerInput(Unit) {
        awaitEachGesture {
            val d = awaitFirstDown(); d.consume()
            fun go(x: Float) = vm.seek((x / size.width.coerceAtLeast(1) * vm.durationMs).toLong().safeIn(0L, vm.durationMs))
            vm.pause(); vm.setScrubbing(true)
            try {
                go(d.position.x)
                while (true) { val c = awaitPointerEvent().changes.firstOrNull { it.id == d.id } ?: break; if (!c.pressed) break; c.consume(); go(c.position.x) }
            } finally { vm.setScrubbing(false) }
        }
    }) {
        val y = size.height * 0.4f; val x = size.width * (vm.positionMs.toFloat() / vm.durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f); val w = 3.dp.toPx()
        drawLine(Color(0xFF333333), Offset(0f, y), Offset(size.width, y), w, StrokeCap.Round)
        drawLine(White, Offset(0f, y), Offset(x, y), w, StrokeCap.Round)
        drawCircle(White, 6.dp.toPx(), Offset(x, y))
    }
}
