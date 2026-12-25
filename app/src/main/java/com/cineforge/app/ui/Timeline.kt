package com.cineforge.app.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.Selection
import com.cineforge.app.audio.Waveform
import com.cineforge.app.model.AudioClip
import com.cineforge.app.model.VideoClip
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private val VIDEO_H = 56.dp
private val AUDIO_H = 32.dp

/**
 * Multi-track timeline with a fixed centre playhead (like CapCut / VN): scroll to scrub,
 * pinch with two fingers to zoom, tap a clip or audio bar to select it.
 */
@Composable
fun Timeline(vm: EditorViewModel, onAddClip: () -> Unit, onAddAudio: () -> Unit, modifier: Modifier) {
    val p = vm.project ?: return
    val density = LocalDensity.current
    var zoom by remember { mutableFloatStateOf(1f) }
    val pxPerMs = with(density) { 64.dp.toPx() } * zoom / 1000f
    val total = p.totalMs()
    fun msToDp(ms: Long): Dp = with(density) { (ms * pxPerMs).toDp() }

    BoxWithConstraints(
        modifier
            .background(Bg)
            .pointerInput(Unit) {
                // Two-finger pinch = zoom. One finger is left alone so scrolling still works.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.size >= 2) {
                            val z = event.calculateZoom()
                            if (z != 1f) zoom = (zoom * z).coerceIn(0.15f, 8f)
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
    ) {
        val halfPx = constraints.maxWidth / 2
        val halfDp = with(density) { halfPx.toDp() }
        val scroll = rememberScrollState()
        val dragged by scroll.interactionSource.collectIsDraggedAsState()
        var userScrolling by remember { mutableStateOf(false) }

        LaunchedEffect(dragged, scroll.isScrollInProgress) {
            if (dragged && !userScrolling) {
                userScrolling = true
                vm.pause()
                vm.setScrubbing(true)
            } else if (!dragged && !scroll.isScrollInProgress && userScrolling) {
                userScrolling = false
                vm.setScrubbing(false)
            }
        }
        LaunchedEffect(scroll, pxPerMs) {
            snapshotFlow { scroll.value }.collect { v -> if (userScrolling) vm.seek((v / pxPerMs).toLong()) }
        }
        // While playing, follow the playhead every display frame (120 Hz) from the player's clock
        // instead of the 25 Hz position updates, so the timeline glides instead of stepping.
        LaunchedEffect(vm.isPlaying, pxPerMs) {
            if (!vm.isPlaying) return@LaunchedEffect
            while (true) {
                androidx.compose.runtime.withFrameNanos { }
                if (userScrolling || !vm.isPlaying) break
                val target = (vm.player.currentPosition * pxPerMs).roundToInt()
                if (abs(scroll.value - target) >= 1) scroll.scrollTo(target)
            }
        }
        // Observed outside composition: the playhead moving must not rebuild the whole timeline.
        LaunchedEffect(pxPerMs) {
            snapshotFlow { vm.positionMs }.collect { pos ->
                if (!userScrolling && !vm.isPlaying) {
                    val target = (pos * pxPerMs).roundToInt()
                    if (abs(scroll.value - target) > 1) scroll.scrollTo(target)
                }
            }
        }

        val contentW = msToDp(total)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Row(Modifier.horizontalScroll(scroll)) {
                Spacer(Modifier.width(halfDp))
                Column {
                    Ruler(total, pxPerMs, contentW, vm.beatMarks)
                    Spacer(Modifier.height(6.dp))
                    if (p.overlays.isNotEmpty()) {
                        // Overlay tracks above the main video, top = highest layer.
                        for (layer in com.cineforge.app.model.OverlayClip.LAYERS - 1 downTo 0) OverlayLane(vm, layer, pxPerMs, contentW)
                    }
                    if (p.clips.isEmpty()) {
                        Box(
                            Modifier.width(halfDp).height(VIDEO_H).clip(RoundedCornerShape(8.dp))
                                .border(1.dp, Color(0xFF444444), RoundedCornerShape(8.dp))
                                .clickable(onClick = onAddClip),
                            contentAlignment = Alignment.Center,
                        ) { Text("+ Add your first clip", fontSize = 12.sp, color = White) }
                    } else {
                        Box(Modifier.height(VIDEO_H)) {
                            Row(Modifier.height(VIDEO_H)) {
                                p.clips.forEach { c ->
                                    ClipBlock(vm, c, msToDp(c.lengthMs), vm.selection == Selection.Clip(c.id))
                                }
                            }
                            // Square transition markers on every cut (CapCut-style)
                            // Opening and ending transition markers at both ends of the movie.
                            CutMarker(
                                hasTransition = p.intro != null,
                                selected = vm.selection == Selection.Cut(com.cineforge.app.model.Transition.INTRO),
                                modifier = Modifier.align(Alignment.CenterStart).offset(x = (-12).dp),
                            ) { vm.selectCut(com.cineforge.app.model.Transition.INTRO) }
                            CutMarker(
                                hasTransition = p.outro != null,
                                selected = vm.selection == Selection.Cut(com.cineforge.app.model.Transition.OUTRO),
                                modifier = Modifier.align(Alignment.CenterStart).offset(x = msToDp(total) - 12.dp),
                            ) { vm.selectCut(com.cineforge.app.model.Transition.OUTRO) }
                            var acc = 0L
                            p.clips.forEachIndexed { i, c ->
                                if (i > 0) {
                                    CutMarker(
                                        hasTransition = p.transitionBefore(c.id) != null,
                                        selected = vm.selection == Selection.Cut(c.id),
                                        modifier = Modifier.align(Alignment.CenterStart).offset(x = msToDp(acc) - 12.dp),
                                    ) { vm.selectCut(c.id) }
                                }
                                acc += c.lengthMs
                            }
                        }
                    }
                    p.audio.forEach { a ->
                        val visible = min(a.lengthMs, (total - a.offsetMs).coerceAtLeast(100L))
                        Box(Modifier.width(contentW).height(AUDIO_H + 6.dp).padding(top = 6.dp)) {
                            AudioBlock(
                                vm, a, msToDp(visible), vm.selection == Selection.Audio(a.id),
                                Modifier.offset(x = msToDp(a.offsetMs)),
                            )
                        }
                    }
                }
                Spacer(Modifier.width(halfDp))
            }
            Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.clip(RoundedCornerShape(15.dp)).border(1.dp, Color(0xFF555555), RoundedCornerShape(15.dp))
                        .clickable(onClick = onAddAudio).padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlyphIcon(Glyph.ADD, Modifier.size(14.dp), color = Color(0xFFBDBDBD), strokeWidth = 2.4f)
                    Spacer(Modifier.width(6.dp))
                    Text("Add audio layer", fontSize = 11.sp, color = Color(0xFFBDBDBD), fontWeight = FontWeight.SemiBold)
                }
                Text(
                    "Pinch to zoom", fontSize = 10.sp, color = Dim,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
        }

        // Fixed centre playhead
        Box(Modifier.align(Alignment.TopCenter).padding(top = 16.dp).width(2.dp).fillMaxHeight().background(White))
        Box(Modifier.align(Alignment.TopCenter).padding(top = 12.dp).size(10.dp).clip(CircleShape).background(White))

        // Add clip, pinned to the right of the video row
        if (p.clips.isNotEmpty()) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(top = 30.dp, end = 10.dp).size(40.dp)
                    .clip(RoundedCornerShape(10.dp)).background(White).clickable(onClick = onAddClip),
                contentAlignment = Alignment.Center,
            ) { GlyphIcon(Glyph.ADD, Modifier.size(20.dp), color = Bg, strokeWidth = 2.6f) }
        }
    }
}

@Composable
private fun Ruler(totalMs: Long, pxPerMs: Float, width: Dp, beats: List<Long> = emptyList()) {
    val density = LocalDensity.current
    val minGapPx = with(density) { 56.dp.toPx() }
    val textPx = with(density) { 10.sp.toPx() }
    val paint = remember { Paint().apply { color = 0xFF8A8A8A.toInt(); isAntiAlias = true } }
    Canvas(Modifier.width(width).height(18.dp)) {
        paint.textSize = textPx
        val steps = longArrayOf(500, 1000, 2000, 5000, 10000, 15000, 30000, 60000)
        val step = steps.firstOrNull { it * pxPerMs >= minGapPx } ?: 60000L
        var t = 0L
        while (t <= totalMs) {
            val x = t * pxPerMs
            drawLine(Color(0xFF3A3A3A), Offset(x, size.height - 5f), Offset(x, size.height), 2f)
            val s = t / 1000
            val label = if (step < 1000) "%d:%02d.%d".format(s / 60, s % 60, (t % 1000) / 100) else "%d:%02d".format(s / 60, s % 60)
            drawIntoCanvas { it.nativeCanvas.drawText(label, x + 3f, textPx, paint) }
            // minor dots between labels
            val mid = x + step * pxPerMs / 2f
            if (t + step / 2 <= totalMs) drawCircle(Color(0xFF3A3A3A), 1.5f, Offset(mid, size.height - 3f))
            t += step
        }
        // Beat markers of the music: every beat a small tick, every 4th (the bar) brighter.
        beats.forEachIndexed { i, b ->
            val x = b * pxPerMs
            val bar = i % 4 == 0
            drawLine(if (bar) Color(0xFFFFFFFF) else Color(0xFF777777), Offset(x, size.height - if (bar) 9f else 6f), Offset(x, size.height), if (bar) 2.5f else 1.5f)
        }
    }
}

@Composable
private fun CutMarker(hasTransition: Boolean, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.size(24.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(18.dp).clip(RoundedCornerShape(4.dp))
                .background(if (hasTransition || selected) White else Color(0xE6161616))
                .border(1.5.dp, if (selected) Bg else White, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (hasTransition) {
                // bow-tie: two frames meeting at the cut
                Canvas(Modifier.size(10.dp)) {
                    val w = size.width
                    val h = size.height
                    drawPath(Path().apply { moveTo(0f, 0f); lineTo(w / 2f, h / 2f); lineTo(0f, h); close() }, Bg)
                    drawPath(Path().apply { moveTo(w, 0f); lineTo(w / 2f, h / 2f); lineTo(w, h); close() }, Bg)
                }
            } else {
                Box(Modifier.width(1.5.dp).height(8.dp).background(if (selected) Bg else White))
                Box(Modifier.width(8.dp).height(1.5.dp).background(if (selected) Bg else White))
            }
        }
    }
}

@Composable
private fun ClipBlock(vm: EditorViewModel, c: VideoClip, width: Dp, selected: Boolean) {
    Box(
        Modifier.width(width).fillMaxHeight().padding(end = 2.dp).clip(RoundedCornerShape(6.dp))
            .background(ChipBg).clickable { vm.select(Selection.Clip(c.id)) },
    ) {
        val frames = vm.thumbs[c.uri]
        if (frames != null && frames.isNotEmpty()) {
            val n = max(1, (width / 40.dp).toInt())
            Row(Modifier.fillMaxSize()) {
                repeat(n) { i ->
                    val idx = if (c.isImage) 0 else {
                        val t = c.startMs + (c.endMs - c.startMs) * (i + 0.5f) / n
                        ((t / c.sourceDurationMs.toFloat()) * frames.size).toInt().coerceIn(0, frames.lastIndex)
                    }
                    Image(
                        bitmap = frames[idx], contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
        }
        Text(
            fmtShort(c.lengthMs), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = White,
            modifier = Modifier.align(Alignment.BottomStart).padding(5.dp)
                .background(Color(0xB3000000), RoundedCornerShape(3.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
        )
        if (c.speed != 1f || c.volume == 0f) {
            Text(
                listOfNotNull(if (c.speed != 1f) "%.2g×".format(c.speed) else null, if (c.volume == 0f) "muted" else null).joinToString(" · "),
                fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Bg,
                modifier = Modifier.align(Alignment.TopStart).padding(4.dp)
                    .background(White, RoundedCornerShape(3.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
        if (c.keyframes.any { it.keys.isNotEmpty() }) {
            // ◆ at every keyframe time of this clip (grade + transform).
            val times = vm.keyTimesOnTimeline(c, 0L)
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val r = 4.5.dp.toPx()
                val y = size.height - r - 3.dp.toPx()
                times.forEach { t ->
                    val x = (t.toFloat() / c.lengthMs * size.width).coerceIn(r, size.width - r)
                    diamond(androidx.compose.ui.geometry.Offset(x, y), r + 1.2.dp.toPx(), filled = true, color = Bg)
                    diamond(androidx.compose.ui.geometry.Offset(x, y), r, filled = true, color = if (selected) White else Color(0xFFBDBDBD))
                }
            }
        }
        if (selected) {
            Box(Modifier.fillMaxSize().border(2.dp, White, RoundedCornerShape(6.dp)))
            Box(Modifier.align(Alignment.CenterStart).width(10.dp).fillMaxHeight().background(White), contentAlignment = Alignment.Center) {
                Box(Modifier.width(2.dp).height(16.dp).background(Bg))
            }
            Box(Modifier.align(Alignment.CenterEnd).width(10.dp).fillMaxHeight().background(White), contentAlignment = Alignment.Center) {
                Box(Modifier.width(2.dp).height(16.dp).background(Bg))
            }
        }
    }
}

@Composable
private fun AudioBlock(vm: EditorViewModel, a: AudioClip, width: Dp, selected: Boolean, modifier: Modifier) {
    val (bg, wave) = when (a.kind) {
        AudioClip.KIND_VOICE -> Color(0xFF3A3A3A) to Color(0xFFE6E6E6)
        AudioClip.KIND_SFX -> Color(0xFF1E1E1E) to Color(0xFF8C8C8C)
        AudioClip.KIND_VIDEO -> Color(0xFF2E2E2E) to Color(0xFFC8C8C8)
        else -> Color(0xFF262626) to Color(0xFFA6A6A6)
    }
    val peaks = vm.waves[a.uri]
    Box(
        modifier.width(width.coerceAtLeast(8.dp)).height(AUDIO_H).clip(RoundedCornerShape(6.dp)).background(bg)
            .clickable { vm.select(Selection.Audio(a.id)) },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val step = 3f
            var x = 2f
            val len = a.lengthMs.toFloat()
            while (x < size.width - 2f) {
                val tMs = a.startMs + (x / size.width) * len
                val amp = if (peaks != null && peaks.isNotEmpty()) {
                    peaks[((tMs / 1000f) * Waveform.PER_SECOND).toInt().coerceIn(0, peaks.lastIndex)]
                } else {
                    0.35f + 0.3f * abs(sin(x * 0.11f + a.id.hashCode()))
                }
                val h = (amp * size.height * 0.78f).coerceAtLeast(2f)
                drawLine(wave, Offset(x, (size.height - h) / 2f), Offset(x, (size.height + h) / 2f), 1.6f)
                x += step
            }
            // fade ramps
            val pxPerMsLocal = size.width / len
            if (a.fadeInMs > 0) {
                val w = a.fadeInMs * pxPerMsLocal
                drawPath(Path().apply { moveTo(0f, 0f); lineTo(w, 0f); lineTo(0f, size.height); close() }, Color(0x99000000))
            }
            if (a.fadeOutMs > 0) {
                val w = a.fadeOutMs * pxPerMsLocal
                drawPath(Path().apply { moveTo(size.width, 0f); lineTo(size.width - w, 0f); lineTo(size.width, size.height); close() }, Color(0x99000000))
            }
        }
        Text(
            a.name, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 7.dp, top = 2.dp).background(Color(0x66000000), RoundedCornerShape(3.dp))
                .padding(horizontal = 3.dp),
        )
        if (selected) Box(Modifier.fillMaxSize().border(2.dp, White, RoundedCornerShape(6.dp)))
    }
}

@Suppress("unused")
private val unusedSize = Size.Zero

@Suppress("unused")
private fun unusedRow() = Unit

@Composable
@Suppress("unused")
private fun KeepImports() {
    Box(Modifier.fillMaxWidth())
}
