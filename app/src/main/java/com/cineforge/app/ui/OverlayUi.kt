package com.cineforge.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import com.cineforge.app.EditorViewModel
import com.cineforge.app.Selection
import com.cineforge.app.engine.CompositionFactory
import com.cineforge.app.model.ChromaKey
import com.cineforge.app.model.OverlayClip
import com.cineforge.app.model.VideoClip
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

val OVERLAY_LANE_H = 34.dp

// ================================================================== timeline lanes

/** One overlay track on the timeline. Tap to select; long-press and drag to move in time or to the other track. */
@Composable
fun OverlayLane(vm: EditorViewModel, layer: Int, pxPerMs: Float, contentW: Dp) {
    val p = vm.project ?: return
    val density = LocalDensity.current
    Box(Modifier.width(contentW).height(OVERLAY_LANE_H + 4.dp).padding(bottom = 4.dp)) {
        // faint lane background
        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)).background(Color(0xFF0B0B0B)))
        p.overlays.filter { it.layer == layer }.forEach { o ->
            OverlayBlock(vm, o, pxPerMs, density.density)
        }
    }
}

@Composable
private fun OverlayBlock(vm: EditorViewModel, o: OverlayClip, pxPerMs: Float, dens: Float) {
    val selected = vm.selection == Selection.Clip(o.id)
    var dragX by remember(o.id, o.offsetMs) { mutableFloatStateOf(0f) }
    var dragY by remember(o.id, o.layer) { mutableFloatStateOf(0f) }
    val oNow by rememberUpdatedState(o)
    val laneH = OVERLAY_LANE_H.value * dens + 4f * dens
    val wPx = (o.clip.lengthMs * pxPerMs).coerceAtLeast(10f)
    val c = o.clip
    Box(
        Modifier
            .offset { IntOffset((o.offsetMs * pxPerMs + dragX).roundToInt(), dragY.roundToInt()) }
            .width((wPx / dens).dp).height(OVERLAY_LANE_H)
            .clip(RoundedCornerShape(6.dp)).background(Color(0xFF2A2A2A))
            .pointerInput(o.id) {
                detectTapGestures(onTap = { vm.select(Selection.Clip(o.id)) })
            }
            .pointerInput(o.id, pxPerMs) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { vm.select(Selection.Clip(o.id)); vm.pause() },
                    onDrag = { ch, d -> ch.consume(); dragX += d.x; dragY += d.y },
                    onDragEnd = {
                        val cur = oNow
                        val off = (cur.offsetMs + (dragX / pxPerMs)).toLong()
                        // Lanes are drawn top = highest layer; dragging up raises the layer.
                        val dl = -(dragY / laneH).roundToInt()
                        val layer = (cur.layer + dl).coerceIn(0, OverlayClip.LAYERS - 1)
                        dragX = 0f; dragY = 0f
                        vm.moveOverlay(cur.id, off, layer)
                    },
                    onDragCancel = { dragX = 0f; dragY = 0f },
                )
            },
    ) {
        val frames = vm.thumbs[c.uri]
        if (frames != null && frames.isNotEmpty()) {
            val n = max(1, (wPx / dens / 34f).toInt())
            Row(Modifier.fillMaxSize()) {
                repeat(n) { i ->
                    val idx = if (c.isImage) 0 else {
                        val t = c.startMs + (c.endMs - c.startMs) * (i + 0.5f) / n
                        ((t / c.sourceDurationMs.toFloat()) * frames.size).toInt().coerceIn(0, frames.lastIndex)
                    }
                    Image(frames[idx], null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).fillMaxHeight())
                }
            }
            Box(Modifier.fillMaxSize().background(Color(0x33000000)))
        }
        val tags = listOfNotNull(
            if (o.blend != 0) OverlayClip.BLEND_NAMES[o.blend] else null,
            if (o.key?.enabled == true) "key" else null,
            if (o.follow != null) "tracked" else null,
        )
        Text(
            (listOf(fmtShort(c.lengthMs)) + tags).joinToString(" · "), fontSize = 9.sp, fontWeight = FontWeight.Bold, color = White,
            modifier = Modifier.align(Alignment.BottomStart).padding(3.dp)
                .background(Color(0xB3000000), RoundedCornerShape(3.dp)).padding(horizontal = 3.dp),
        )
        if (selected) Box(Modifier.fillMaxSize().border(2.dp, White, RoundedCornerShape(6.dp)))
    }
}

// ================================================================== panels

private val ANIMS = listOf("None", "Fade", "Slide", "Zoom", "Pop")
private val DIRS = listOf("←", "→", "↑", "↓")
private val DURS = listOf(300L, 500L, 800L, 1200L)

/** Blend mode, opacity (keyframable), in / out animation and subject tracking. */
@Composable
fun OverlayPanel(vm: EditorViewModel, o: OverlayClip) {
    val t = vm.transformOf(o.clip)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp)) {
        ValueSlider("Opacity", "${(t.opacity * 100).roundToInt()}%", t.opacity, 0f..1f, trailing = { KeyControls(vm, "tx.op") }) {
            vm.updateTransform(vm.transformOf(o.clip).copy(opacity = it))
        }
        Label("Blend")
        LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(OverlayClip.BLEND_NAMES) { i, n -> Pill(n, o.blend == i) { vm.updateOverlay(o.id) { it.copy(blend = i) } } }
        }
        AnimRow("In", o.anim.inType, o.anim.inDir, o.anim.inMs,
            onType = { v -> vm.updateOverlay(o.id) { it.copy(anim = it.anim.copy(inType = v)) } },
            onDir = { v -> vm.updateOverlay(o.id) { it.copy(anim = it.anim.copy(inDir = v)) } },
            onDur = { v -> vm.updateOverlay(o.id) { it.copy(anim = it.anim.copy(inMs = v)) } })
        AnimRow("Out", o.anim.outType, o.anim.outDir, o.anim.outMs,
            onType = { v -> vm.updateOverlay(o.id) { it.copy(anim = it.anim.copy(outType = v)) } },
            onDir = { v -> vm.updateOverlay(o.id) { it.copy(anim = it.anim.copy(outDir = v)) } },
            onDur = { v -> vm.updateOverlay(o.id) { it.copy(anim = it.anim.copy(outMs = v)) } })
        Label("Follow a subject in the main video")
        Row(Modifier.padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val prog = vm.overlayTrackProgress(o.id)
            when {
                prog != null -> {
                    Text("Tracking ${(prog * 100).roundToInt()}%", fontSize = 12.sp, color = White)
                    Pill("Cancel", false) { vm.cancelOverlayTrack() }
                }
                o.follow != null -> {
                    Pill("Tracked ✓", true) {}
                    Pill("Follow size", o.follow.followSize) { vm.updateOverlay(o.id) { it.copy(follow = it.follow?.let { f -> f.copy(followSize = !f.followSize) }) } }
                    Pill("Re-track here", false) { vm.trackOverlay() }
                    Pill("Untrack", false) { vm.untrackOverlay() }
                }
                else -> Pill("Track subject under it", false) { vm.trackOverlay() }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun Label(text: String) {
    Text(text, fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 18.dp, top = 10.dp, bottom = 6.dp))
}

@Composable
private fun AnimRow(label: String, type: Int, dir: Int, ms: Long, onType: (Int) -> Unit, onDir: (Int) -> Unit, onDur: (Long) -> Unit) {
    Row(
        Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 12.sp, color = Muted, modifier = Modifier.width(30.dp))
        ANIMS.forEachIndexed { i, n ->
            val text = if (i == 2 && type == 2) "Slide ${DIRS[dir.coerceIn(0, 3)]}" else n
            Pill(text, type == i) { if (i == 2 && type == 2) onDir((dir + 1) % 4) else onType(i) }
        }
        if (type != 0) {
            val k = DURS.indexOfFirst { it >= ms }.let { if (it < 0) DURS.lastIndex else it }
            Pill("%.1fs".format(DURS[k] / 1000f), false) { onDur(DURS[(k + 1) % DURS.size]) }
        }
    }
}

private class KeyDef(val label: String, val range: ClosedFloatingPointRange<Float>, val get: (ChromaKey) -> Float, val set: (ChromaKey, Float) -> ChromaKey)

private val KEY_DEFS = listOf(
    KeyDef("Strength", 0f..1f, { it.strength }, { k, v -> k.copy(strength = v) }),
    KeyDef("Softness", 0f..1f, { it.softness }, { k, v -> k.copy(softness = v) }),
    KeyDef("Spill", 0f..1f, { it.spill }, { k, v -> k.copy(spill = v) }),
    KeyDef("Choke", -1f..1f, { it.choke }, { k, v -> k.copy(choke = v) }),
)

/** Green / blue screen: eyedropper or presets, strength, softness, spill, choke, matte view. */
@Composable
fun KeyPanel(vm: EditorViewModel, o: OverlayClip) {
    var sel by remember { mutableIntStateOf(0) }
    val k = o.key ?: ChromaKey(enabled = false)
    val def = KEY_DEFS[sel]
    fun set(f: (ChromaKey) -> ChromaKey) = vm.updateOverlay(o.id) { it.copy(key = f(it.key ?: ChromaKey())) }
    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Pill(if (k.enabled) "Key on" else "Key off", k.enabled) { set { it.copy(enabled = !k.enabled) } }
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(Color(0xFF000000 or k.color.toLong()))
                    .border(2.dp, if (vm.eyedropper) White else Dim, CircleShape)
                    .clickable { vm.eyedropper = !vm.eyedropper },
                contentAlignment = Alignment.Center,
            ) { if (vm.eyedropper) Box(Modifier.size(8.dp).clip(CircleShape).background(White)) }
            Pill(if (vm.eyedropper) "Tap the screen…" else "Pick colour", vm.eyedropper) { vm.eyedropper = !vm.eyedropper }
            Pill("Green", k.enabled && k.color == 0x00B140) { set { it.copy(enabled = true, color = 0x00B140) } }
            Pill("Blue", k.enabled && k.color == 0x0047BB) { set { it.copy(enabled = true, color = 0x0047BB) } }
            Pill("Matte", vm.matteView) { vm.showMatte(!vm.matteView) }
        }
        Spacer(Modifier.height(6.dp))
        val v = def.get(k)
        ValueSlider(def.label, if (def.range.start < 0f) signedPct(v) else plainPct(v), v, def.range) { nv -> set { def.set(it, nv).copy(enabled = true) } }
        LazyRow(contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(KEY_DEFS) { i, d ->
                val dv = d.get(k)
                ParamChip(d.label, if (d.range.start < 0f) signedPct(dv) else plainPct(dv), changed = dv != d.get(ChromaKey()), selected = i == sel) { sel = i }
            }
        }
    }
}

/** Where the overlay stands in the shot: behind or inside people, with wrapped light and a shadow on the ground. */
@Composable
fun ScenePanel(vm: EditorViewModel, o: OverlayClip) {
    fun set(f: (OverlayClip) -> OverlayClip) = vm.updateOverlay(o.id, f = f)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 4.dp, bottom = 14.dp)) {
        Label("Place it")
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("In front", "Behind people", "Inside people").forEachIndexed { i, n -> Pill(n, o.people == i) { set { it.copy(people = i) } } }
        }
        if (o.people == OverlayClip.PEOPLE_INSIDE) ValueSlider("Around them", if (o.backdrop > 0.005f) "white ${plainPct(o.backdrop)}" else if (o.backdrop < -0.005f) "black ${plainPct(-o.backdrop)}" else "the shot",
            o.backdrop, -1f..1f, default = 0f) { v -> set { it.copy(backdrop = v) } }
        Label("Make it belong (green screen, clones, cut-outs)")
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Pill("Natural", o.wrap == 0.45f && o.cast == 0.6f) { set { it.copy(wrap = 0.45f, cast = 0.6f) } }
            Pill("Bright backlight", o.wrap == 0.9f && o.castLen > 0f) { set { it.copy(wrap = 0.9f, cast = 0.7f, castLen = 0.45f) } }
            Pill("Off", o.wrap == 0f && o.cast == 0f) { set { it.copy(wrap = 0f, cast = 0f) } }
        }
        ValueSlider("Light wrap", plainPct(o.wrap), o.wrap, 0f..1f, default = 0f) { v -> set { it.copy(wrap = v) } }
        ValueSlider("Ground shadow", plainPct(o.cast), o.cast, 0f..1f, default = 0f) { v -> set { it.copy(cast = v) } }
        if (o.cast > 0.001f) {
            ValueSlider("Shadow falls", if (o.castLen < 0f) "back ${plainPct(-o.castLen)}" else "forward ${plainPct(o.castLen)}", o.castLen, -1f..1f, default = -0.35f) { v -> set { it.copy(castLen = v) } }
            ValueSlider("Shadow side", if (o.castDir < 0f) "left ${plainPct(-o.castDir)}" else "right ${plainPct(o.castDir)}", o.castDir, -1f..1f, default = 0.5f) { v -> set { it.copy(castDir = v) } }
        }
        Text("Match the shadow to the sun in your shot: if the light comes from behind, it falls forward.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 8.dp))
    }
}

/** A second picture inside the silhouette of the person in the shot. */
@Composable
fun DoubleExposurePanel(vm: EditorViewModel, onDone: () -> Unit) {
    var white by remember { mutableStateOf(true) }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) { vm.addDoubleExposure(u, white); onDone() }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 14.dp)) {
        Text("A landscape or city inside the silhouette of the person in your shot. It follows them. Best with one clear person against a simple background.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 18.dp))
        Label("Around them")
        Row(Modifier.padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Pill("White", white) { white = true }
            Pill("Black", !white) { white = false }
        }
        Row(Modifier.padding(start = 14.dp, top = 14.dp)) {
            Pill("Choose the photo or video", false) {
                pick.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
        }
    }
}

private class ShapeDef(val label: String, val max: Float, val get: (com.cineforge.app.model.OverlayShape) -> Float,
                       val set: (com.cineforge.app.model.OverlayShape, Float) -> com.cineforge.app.model.OverlayShape)

private val SHAPE_DEFS = listOf(
    ShapeDef("Corner", 0.5f, { it.corner }, { s, v -> s.copy(corner = v) }),
    ShapeDef("Feather", 0.3f, { it.feather }, { s, v -> s.copy(feather = v) }),
    ShapeDef("Border", 0.08f, { it.borderWidth }, { s, v -> s.copy(borderWidth = v) }),
    ShapeDef("Shadow", 1f, { it.shadow }, { s, v -> s.copy(shadow = v) }),
    ShapeDef("Shadow blur", 0.4f, { it.shadowBlur }, { s, v -> s.copy(shadowBlur = v) }),
    ShapeDef("Shadow X", 0.1f, { it.shadowX }, { s, v -> s.copy(shadowX = v) }),
    ShapeDef("Shadow Y", 0.1f, { it.shadowY }, { s, v -> s.copy(shadowY = v) }),
)

private val BORDER_COLORS = listOf(0xFFFFFF, 0x000000, 0x8A8A8A, 0xE53935, 0xFFC107, 0x1E88E5)

/** Rectangle / rounded / circle with feather, border and drop shadow. */
@Composable
fun ShapePanel(vm: EditorViewModel, o: OverlayClip) {
    var sel by remember { mutableIntStateOf(0) }
    val s = o.shape
    val def = SHAPE_DEFS[sel]
    fun set(f: (com.cineforge.app.model.OverlayShape) -> com.cineforge.app.model.OverlayShape) = vm.updateOverlay(o.id) { it.copy(shape = f(it.shape)) }
    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf("Rectangle", "Rounded", "Circle").forEachIndexed { i, n -> Pill(n, s.kind == i) { set { it.copy(kind = i) } } }
            Spacer(Modifier.width(6.dp))
            BORDER_COLORS.forEach { col ->
                Box(
                    Modifier.size(26.dp).clip(CircleShape).background(Color(0xFF000000 or col.toLong()))
                        .border(2.dp, if (s.borderColor == col) White else Dim, CircleShape)
                        .clickable { set { it.copy(borderColor = col, borderWidth = if (it.borderWidth == 0f) 0.015f else it.borderWidth) } },
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        val v = def.get(s)
        ValueSlider(def.label, plainPct(v / def.max), v, 0f..def.max) { nv -> set { def.set(it, nv) } }
        LazyRow(contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(SHAPE_DEFS) { i, d ->
                val dv = d.get(s)
                ParamChip(d.label, plainPct(dv / d.max), changed = abs(dv - d.get(com.cineforge.app.model.OverlayShape())) > 1e-4f, selected = i == sel) { sel = i }
            }
        }
    }
}

// ================================================================== eyedropper on the preview

/** While the eyedropper is armed: tap the preview to pick the overlay's screen colour. */
@Composable
fun EyedropperLayer(vm: EditorViewModel, modifier: Modifier) {
    val p = vm.project ?: return
    val (cw, ch) = CompositionFactory.canvasSize(p.aspect, 1080)
    val aspect = cw.toFloat() / ch
    Box(
        modifier.pointerInput(aspect) {
            detectTapGestures { pos ->
                val r = frameRectOf(size.toSize(), aspect)
                if (r.width > 0f) vm.pickKeyColor((pos.x - r.left) / r.width, (pos.y - r.top) / r.height)
            }
        },
    ) {
        Text(
            "Tap the screen colour on the overlay", fontSize = 12.sp, color = White,
            modifier = Modifier.align(Alignment.TopCenter).padding(10.dp).clip(RoundedCornerShape(8.dp))
                .background(Color(0xCC000000)).padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Suppress("unused")
private fun keep(c: VideoClip) = c
@Suppress("unused")
private val keepCanvas: @Composable () -> Unit = { Canvas(Modifier) {} }
