package com.cineforge.app.ui

import com.cineforge.app.safeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import com.cineforge.app.EditorViewModel
import com.cineforge.app.GradePreset
import com.cineforge.app.engine.CompositionFactory
import com.cineforge.app.engine.Curve
import com.cineforge.app.engine.CurveSet
import com.cineforge.app.engine.MASK_SHAPE_FIELDS
import com.cineforge.app.engine.MAX_MASKS
import com.cineforge.app.engine.maskTrackId
import com.cineforge.app.engine.Mask
import com.cineforge.app.engine.MaskType
import com.cineforge.app.engine.MonotoneSpline
import com.cineforge.app.engine.ScopeMode
import com.cineforge.app.engine.Scopes
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// ================================================================ masks: panel

private class MaskParam(
    val label: String,
    val range: ClosedFloatingPointRange<Float>,
    val default: Float,
    val get: (Mask) -> Float,
    val set: (Mask, Float) -> Mask,
    val fmt: (Float) -> String = ::signedPct,
    val only: Set<MaskType>? = null,
)

/** Mask slider label → keyframe field. */
private val MASK_PARAM_FIELDS = mapOf(
    "Exposure" to "exposure", "Contrast" to "contrast", "Highlights" to "highlights", "Shadows" to "shadows",
    "Temp" to "temperature", "Tint" to "tint", "Saturation" to "saturation", "Sharp / Blur" to "sharpness",
    "Feather" to "feather", "Opacity" to "opacity", "Roundness" to "roundness", "Luma min" to "lumaLo", "Luma max" to "lumaHi",
)

private fun sharpFmt(v: Float): String {
    val n = (v * 100).roundToInt()
    return when {
        n < 0 -> "B${-n}"
        n > 0 -> "+$n"
        else -> "0"
    }
}

private val MASK_PARAMS = listOf(
    MaskParam("Exposure", -3f..3f, 0f, { it.exposure }, { m, v -> m.copy(exposure = v) }, { "%+.1f".format(it) }),
    MaskParam("Contrast", -1f..1f, 0f, { it.contrast }, { m, v -> m.copy(contrast = v) }),
    MaskParam("Highlights", -1f..1f, 0f, { it.highlights }, { m, v -> m.copy(highlights = v) }),
    MaskParam("Shadows", -1f..1f, 0f, { it.shadows }, { m, v -> m.copy(shadows = v) }),
    MaskParam("Temp", -1f..1f, 0f, { it.temperature }, { m, v -> m.copy(temperature = v) }),
    MaskParam("Tint", -1f..1f, 0f, { it.tint }, { m, v -> m.copy(tint = v) }),
    MaskParam("Saturation", -1f..1f, 0f, { it.saturation }, { m, v -> m.copy(saturation = v) }),
    MaskParam("Sharp / Blur", -1f..1f, 0f, { it.sharpness }, { m, v -> m.copy(sharpness = v) }, ::sharpFmt),
    MaskParam("Feather", 0f..1f, 0.35f, { it.feather }, { m, v -> m.copy(feather = v) }, ::plainPct),
    MaskParam("Opacity", 0f..1f, 1f, { it.opacity }, { m, v -> m.copy(opacity = v) }, ::plainPct),
    MaskParam("Roundness", 0f..1f, 0.2f, { it.roundness }, { m, v -> m.copy(roundness = v) }, ::plainPct, setOf(MaskType.RECT)),
    MaskParam("Luma min", 0f..1f, 0f, { it.lumaLo }, { m, v -> m.copy(lumaLo = min(v, m.lumaHi - 0.02f)) }, ::plainPct),
    MaskParam("Luma max", 0f..1f, 1f, { it.lumaHi }, { m, v -> m.copy(lumaHi = max(v, m.lumaLo + 0.02f)) }, ::plainPct),
    MaskParam("Colour range", 0f..1f, 0f, { it.colorTol }, { m, v -> m.copy(colorTol = v) }, ::plainPct),
    MaskParam("Hue", 0f..1f, 0.58f, { it.colorHue }, { m, v -> m.copy(colorHue = v) }, { "${(it * 360).roundToInt()}°" }),
)

@Composable
fun MasksPanel(vm: EditorViewModel) {
    val masks = vm.masks
    val sel = vm.selectedMask
    var adding by remember { mutableStateOf(false) }
    var partMenu by remember { mutableIntStateOf(0) }
    Column(Modifier.panelScroll().padding(top = 8.dp, bottom = 12.dp)) {
        if (masks.isEmpty() || adding) {
            MaskChooser(vm) { adding = false }
            if (adding) {
                Text(
                    "Cancel", fontSize = 12.sp, color = Muted,
                    modifier = Modifier.padding(start = 18.dp, top = 6.dp).clickable { adding = false }.padding(4.dp),
                )
            }
            return@Column
        }
        vm.maskAiBusy?.let { Text(it, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = White, modifier = Modifier.padding(start = 18.dp, bottom = 6.dp)) }
        if (vm.pickingObject) {
            Row(Modifier.padding(start = 18.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Tap the object on the photo", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = White)
                Spacer(Modifier.width(10.dp))
                SmallToggle("Cancel", false) { vm.cancelObjectPick() }
            }
        }
        // Mask list
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item { NonePill(false) { vm.eachGrade(reset = true) { it.copy(masks = emptyList()) }; vm.selectMask(null) } }
            itemsIndexed(masks) { i, m ->
                val selected = m.id == sel?.id
                Text(
                    "${i + 1}  ${m.label}" + (if (m.partMode == 1) " +" else if (m.partMode == 2) " −" else "") + if (!m.enabled) " (off)" else "",
                    fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) Bg else if (m.enabled) White else Dim,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (selected) White else ChipBg)
                        .clickable { vm.selectMask(m.id) }.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
            if (masks.size < MAX_MASKS) {
                item {
                    Box(
                        Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(ChipBg).clickable { adding = true },
                        contentAlignment = Alignment.Center,
                    ) { GlyphIcon(Glyph.ADD, Modifier.size(18.dp)) }
                }
            }
        }
        if (sel == null) {
            Text("Tap a mask to edit it", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(18.dp))
            return@Column
        }
        // Actions
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(top = 6.dp),
        ) {
            if (sel.kind.hasShape) {
                item {
                    // Shape ◆: keys position, size, rotation and feather together (follow a subject).
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Shape", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 4.dp))
                        KeyControls(vm, *MASK_SHAPE_FIELDS.map { maskTrackId(sel.id, it) }.toTypedArray())
                    }
                }
            }
            // AI subject tracking: the mask follows what it covers at the playhead.
            val progress = vm.trackProgress[sel.id]
            val link = vm.trackLink(sel.id)
            if (sel.kind.hasShape) {
                when {
                    progress != null -> {
                        item {
                            Text(
                                "Tracking ${(progress * 100).roundToInt()}%", fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                color = White, modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                            )
                        }
                        item { SmallToggle("Cancel", false) { vm.cancelTrack(sel.id) } }
                    }
                    link != null -> {
                        item { SmallToggle("Tracked ✓", true) { } }
                        item { SmallToggle("Follow size", link.followSize) { vm.setTrackFollowSize(sel.id, !link.followSize) } }
                        item { SmallToggle("Re-track here", false) { vm.trackMask(sel.id) } }
                        item { SmallToggle("Untrack", false) { vm.untrackMask(sel.id) } }
                    }
                    else -> item { SmallToggle("Track subject", false) { vm.trackMask(sel.id) } }
                }
            }
            val photo = vm.project?.isPhoto == true
            if (photo && (sel.kind == MaskType.COLOR || sel.colorTol > 0.001f)) {
                item { SmallToggle("Pick colour", vm.colorPickMask == sel.id) { vm.colorPickMask = if (vm.colorPickMask == sel.id) null else sel.id } }
            }
            if (sel.partMode == 0) {
                item { SmallToggle("Add…", partMenu == 1) { partMenu = if (partMenu == 1) 0 else 1 } }
                item { SmallToggle("Subtract…", partMenu == 2) { partMenu = if (partMenu == 2) 0 else 2 } }
            } else {
                if (MaskType.of(sel.partType) == MaskType.BRUSH) item { SmallToggle("Paint part", vm.brushOnPart) { vm.brushOnPart = !vm.brushOnPart } }
                item { SmallToggle("Invert part", sel.partInvert) { vm.updateMask(sel.id) { it.copy(partInvert = !it.partInvert) } } }
                item { SmallToggle("Remove ${if (sel.partMode == 1) "added" else "subtracted"} part", false) { vm.updateMask(sel.id) { it.copy(partMode = 0) }; vm.brushOnPart = false } }
            }
            item { SmallToggle("Show mask", vm.maskOverlay) { vm.setMaskOverlayEnabled(!vm.maskOverlay) } }
            item { SmallToggle("Invert", sel.invert) { vm.updateMask(sel.id) { it.copy(invert = !it.invert) } } }
            item { SmallToggle(if (sel.enabled) "On" else "Off", sel.enabled) { vm.updateMask(sel.id) { it.copy(enabled = !it.enabled) } } }
            item { SmallToggle("Centre", false) { vm.updateMask(sel.id) { it.copy(cx = 0.5f, cy = 0.5f, rotation = 0f) } } }
            item { SmallToggle("Duplicate", false) { vm.duplicateMask(sel.id) } }
            item { SmallToggle("Delete", false) { vm.deleteMask(sel.id) } }
        }
        if (partMenu != 0) {
            val mode = partMenu
            val photo = vm.project?.isPhoto == true
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                item { Text(if (mode == 1) "Add:" else "Subtract:", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 4.dp, top = 6.dp)) }
                item { SmallToggle("Subject", false) { partMenu = 0; vm.setAiPart(sel.id, MaskType.SUBJECT, mode) } }
                item { SmallToggle("People", false) { partMenu = 0; vm.setAiPart(sel.id, MaskType.PEOPLE, mode) } }
                item { SmallToggle("Sky", false) { partMenu = 0; vm.setAiPart(sel.id, MaskType.AISKY, mode) } }
                item { SmallToggle("Brush", false) { partMenu = 0; vm.updateMask(sel.id) { it.copy(partMode = mode, partType = MaskType.BRUSH.id, partRaster = null) }; vm.brushOnPart = true } }
                item { SmallToggle("Radial", false) { partMenu = 0; vm.updateMask(sel.id) { it.copy(partMode = mode, partType = MaskType.RADIAL.id, partCx = 0.5f, partCy = 0.5f, partRx = 0.18f, partRy = 0.18f, partFeather = 0.4f) } } }
                item { SmallToggle("Linear", false) { partMenu = 0; vm.updateMask(sel.id) { it.copy(partMode = mode, partType = MaskType.LINEAR.id, partCx = 0.5f, partCy = 0.6f, partFeather = 0.3f) } } }
            }
        }
        val painting = sel.kind == MaskType.BRUSH || (vm.brushOnPart && MaskType.of(sel.partType) == MaskType.BRUSH && sel.partMode != 0)
        if (painting) {
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                item { SmallToggle("Paint", !vm.brushErase) { vm.brushErase = false } }
                item { SmallToggle("Erase", vm.brushErase) { vm.brushErase = true } }
                item { SmallToggle("Auto edge", vm.brushAuto) { vm.brushAuto = !vm.brushAuto } }
                listOf(0.02f to "S", 0.05f to "M", 0.1f to "L", 0.18f to "XL").forEach { (v, l) ->
                    item { SmallToggle("Size $l", vm.brushSize == v) { vm.brushSize = v } }
                }
                listOf(0.25f to "Soft", 1f to "Full").forEach { (v, l) -> item { SmallToggle(l, vm.brushFlow == v) { vm.brushFlow = v } } }
            }
        }
        // One slider + parameter chips
        val defs = MASK_PARAMS.filter { it.only == null || sel.kind in it.only }
        var idx by remember { mutableIntStateOf(0) }
        val def = defs[idx.safeIn(0, defs.lastIndex)]
        val label = if (def.label == "Feather" && sel.kind == MaskType.LUMA) "Softness" else def.label
        val field = MASK_PARAM_FIELDS[def.label]
        ValueSlider(
            label, def.fmt(def.get(sel)), def.get(sel), def.range,
            trailing = if (field != null) ({ KeyControls(vm, maskTrackId(sel.id, field)) }) else null,
        ) { v ->
            vm.updateMask(sel.id) { def.set(it, v) }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(defs) { i, d ->
                val v = d.get(sel)
                val l = if (d.label == "Feather" && sel.kind == MaskType.LUMA) "Softness" else d.label
                val keyed = MASK_PARAM_FIELDS[d.label]?.let { f -> vm.gradeClip?.track(maskTrackId(sel.id, f)) != null } == true
                ParamChip(l, d.fmt(v), changed = abs(v - d.default) > 0.001f, selected = d === def, keyed = keyed, onReset = { vm.updateMask(sel.id) { m -> d.set(m, d.default) } }) { idx = i }
            }
        }
    }
}

/** "Create new mask": AI one-tap masks (photos), then shapes, brush and ranges. */
@Composable
private fun MaskChooser(vm: EditorViewModel, onPicked: () -> Unit) {
    val photo = vm.project?.isPhoto == true
    Column {
        run {
            Text(if (photo) "AI · ONE TAP" else "AI · FOLLOWS MOTION", fontSize = 10.sp, letterSpacing = 2.sp, color = Muted, modifier = Modifier.padding(start = 18.dp, bottom = 6.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { NoneChip(vm.masks.isEmpty()) { onPicked(); vm.eachGrade(reset = true) { it.copy(masks = emptyList()) }; vm.selectMask(null) } }
                item { MaskTypeCard(MaskType.SUBJECT) { onPicked(); vm.addAiMask(MaskType.SUBJECT) } }
                item { MaskTypeCard(MaskType.OBJECT) { onPicked(); vm.addAiMask(MaskType.OBJECT) } }
                item { MaskTypeCard(MaskType.PEOPLE) { onPicked(); vm.addAiMask(MaskType.PEOPLE) } }
                item { MaskTypeCard(MaskType.AISKY, "Sky") { onPicked(); vm.addAiMask(MaskType.AISKY) } }
                item { MaskTypeCard(MaskType.SUBJECT, "Background") { onPicked(); vm.addAiMask(MaskType.SUBJECT, invert = true, name = "Background") } }
            }
            Text("DRAW & RANGE", fontSize = 10.sp, letterSpacing = 2.sp, color = Muted, modifier = Modifier.padding(start = 18.dp, top = 10.dp, bottom = 6.dp))
        }
        val manual = if (photo) listOf(MaskType.BRUSH, MaskType.RADIAL, MaskType.LINEAR, MaskType.COLOR, MaskType.LUMA, MaskType.RECT, MaskType.MIRROR)
        else listOf(MaskType.RADIAL, MaskType.LINEAR, MaskType.BRUSH, MaskType.MIRROR, MaskType.RECT, MaskType.COLOR, MaskType.LUMA, MaskType.SKY)
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(manual) { t -> MaskTypeCard(t) { onPicked(); vm.addMask(t) } }
        }
    }
}

@Composable
private fun SmallToggle(text: String, on: Boolean, onClick: () -> Unit) {
    Text(
        text, fontSize = 11.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
        color = if (on) Bg else White,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) White else ChipBg)
            .border(1.dp, if (on) White else LineColor, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun MaskTypeCard(t: MaskType, label: String = t.label, onClick: () -> Unit) {
    Column(Modifier.width(74.dp).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(74.dp, 56.dp).clip(RoundedCornerShape(10.dp)).background(ChipBg)) {
            val c = center
            val st = Stroke(1.6.dp.toPx())
            val dash = Stroke(1.2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f)))
            when (t) {
                MaskType.RADIAL -> {
                    drawCircle(White, size.height * 0.32f, c, style = st)
                    drawCircle(Muted, size.height * 0.18f, c, style = dash)
                }
                MaskType.LINEAR -> {
                    drawLine(White, Offset(6f, c.y), Offset(size.width - 6f, c.y), st.width)
                    drawLine(Muted, Offset(6f, c.y - 12f), Offset(size.width - 6f, c.y - 12f), dash.width, pathEffect = dash.pathEffect)
                    drawLine(Muted, Offset(6f, c.y + 12f), Offset(size.width - 6f, c.y + 12f), dash.width, pathEffect = dash.pathEffect)
                }
                MaskType.MIRROR -> {
                    drawLine(White, Offset(6f, c.y - 9f), Offset(size.width - 6f, c.y - 9f), st.width)
                    drawLine(White, Offset(6f, c.y + 9f), Offset(size.width - 6f, c.y + 9f), st.width)
                    drawLine(Muted, Offset(6f, c.y), Offset(size.width - 6f, c.y), dash.width, pathEffect = dash.pathEffect)
                }
                MaskType.RECT -> drawRoundRect(
                    White, Offset(size.width * 0.22f, size.height * 0.24f), Size(size.width * 0.56f, size.height * 0.52f),
                    CornerRadius(6.dp.toPx()), style = st,
                )
                MaskType.LUMA -> {
                    val n = 6
                    for (i in 0 until n) {
                        val g = i / (n - 1f)
                        drawRect(Color(g, g, g, 1f), Offset(size.width * i / n, 0f), Size(size.width / n + 1f, size.height))
                    }
                    drawRect(White, Offset(size.width * 4 / n, 2f), Size(size.width * 2 / n - 2f, size.height - 4f), style = st)
                }
                MaskType.SKY, MaskType.AISKY -> {
                    drawRect(Color(0xFF3B5B85), Offset.Zero, Size(size.width, size.height * 0.55f))
                    drawLine(White, Offset(0f, size.height * 0.55f), Offset(size.width, size.height * 0.55f), st.width)
                }
                MaskType.COLOR -> {
                    val n = 7
                    for (i in 0 until n) drawRect(Color.hsv(i * 360f / n, 0.6f, 0.85f), Offset(size.width * i / n, 0f), Size(size.width / n + 1f, size.height))
                    drawCircle(White, size.height * 0.16f, c, style = st)
                }
                MaskType.SUBJECT, MaskType.OBJECT, MaskType.PEOPLE -> {
                    drawCircle(Color(0xFFCC3333), size.height * 0.14f, Offset(c.x, c.y - size.height * 0.16f))
                    drawRoundRect(Color(0xFFCC3333), Offset(c.x - size.height * 0.2f, c.y + 1f), Size(size.height * 0.4f, size.height * 0.34f), CornerRadius(8f))
                    if (t == MaskType.OBJECT) drawCircle(White, size.height * 0.42f, c, style = dash)
                }
                MaskType.BRUSH -> {
                    val path = androidx.compose.ui.graphics.Path().apply {
                        moveTo(size.width * 0.15f, size.height * 0.7f)
                        cubicTo(size.width * 0.35f, size.height * 0.2f, size.width * 0.6f, size.height * 0.9f, size.width * 0.85f, size.height * 0.3f)
                    }
                    drawPath(path, Color(0xFFCC3333), style = Stroke(9.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round))
                }
            }
        }
        Text(label, fontSize = 11.sp, color = White, modifier = Modifier.padding(top = 5.dp), maxLines = 1)
    }
}

// ================================================================ masks: on-preview handles

private enum class Handle { RX, RY, ROT, FEATHER, BAND }

private fun frameRect(box: Size, aspect: Float): Rect {
    if (box.width <= 0f || box.height <= 0f) return Rect.Zero
    val boxAspect = box.width / box.height
    val (fw, fh) = if (boxAspect > aspect) box.height * aspect to box.height else box.width to box.width / aspect
    val l = (box.width - fw) / 2f
    val t = (box.height - fh) / 2f
    return Rect(l, t, l + fw, t + fh)
}

private class Axes(m: Mask, r: Rect) {
    val c = Offset(r.left + m.cx * r.width, r.top + m.cy * r.height)
    private val th = m.rotation * PI.toFloat() / 180f
    val right = Offset(cos(th), sin(th))
    val up = Offset(sin(th), -cos(th))
    val fh = r.height
}

private fun dot(a: Offset, b: Offset) = a.x * b.x + a.y * b.y

private fun handlesOf(m: Mask, r: Rect, rotGap: Float): List<Pair<Handle, Offset>> {
    val a = Axes(m, r)
    return when (m.kind) {
        MaskType.RADIAL, MaskType.RECT -> listOf(
            Handle.RX to a.c + a.right * (m.rx * a.fh),
            Handle.RY to a.c + a.up * (m.ry * a.fh),
            Handle.ROT to a.c + a.up * (m.ry * a.fh + rotGap),
        )
        MaskType.LINEAR, MaskType.SKY -> listOf(
            Handle.ROT to a.c + a.right * (0.3f * a.fh),
            Handle.FEATHER to a.c + a.up * (max(m.feather * 0.5f, 0.012f) * a.fh),
        )
        MaskType.MIRROR -> listOf(
            Handle.ROT to a.c + a.right * (0.3f * a.fh),
            Handle.BAND to a.c + a.up * (m.ry * a.fh),
            Handle.FEATHER to a.c + a.up * ((m.ry + max(m.feather * 0.5f, 0.012f)) * a.fh),
        )
        else -> emptyList()
    }
}

private fun snapAngle(deg: Float): Float {
    var d = deg % 360f
    if (d > 180f) d -= 360f
    if (d < -180f) d += 360f
    val near = (d / 45f).roundToInt() * 45f
    return if (abs(d - near) < 2.5f) near else d
}

/** Draws the selected mask over the preview and handles drag / pinch / twist on it. */
@Composable
fun MaskOverlay(vm: EditorViewModel, modifier: Modifier, frameAspect: Float? = null) {
    val p = vm.project ?: return
    val (cw, ch) = CompositionFactory.canvasSize(p.aspect, 1080)
    val aspect = frameAspect ?: (cw.toFloat() / ch)
    val mask = vm.selectedMask
    val maskNow by rememberUpdatedState(mask)
    val allNow by rememberUpdatedState(vm.masks)

    Canvas(
        modifier.pointerInput(aspect) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val r = frameRect(size.toSize(), aspect)
                val m0 = maskNow
                val slop = viewConfiguration.touchSlop
                val handle = if (m0 == null) null else handlesOf(m0, r, 34.dp.toPx())
                    .map { it.first to (it.second - down.position).getDistance() }
                    .filter { it.second < 30.dp.toPx() }
                    .minByOrNull { it.second }?.first
                var cur = m0
                var moved = false
                var travel = 0f
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    val m = cur ?: continue
                    if (!m.kind.hasShape) continue
                    travel += event.changes.first().positionChange().getDistance()
                    if (!moved && travel < slop && pressed.size < 2) continue
                    if (!moved) { moved = true; vm.setMaskDragging(true) }
                    event.changes.forEach { it.consume() }
                    val a = Axes(m, r)
                    cur = if (handle != null) {
                        val pos = pressed.first().position
                        val v = pos - a.c
                        when (handle) {
                            Handle.RX -> m.copy(rx = (dot(v, a.right) / a.fh).coerceIn(0.02f, 2f))
                            Handle.RY -> m.copy(ry = (dot(v, a.up) / a.fh).coerceIn(0.02f, 2f))
                            Handle.ROT -> {
                                val deg = if (m.kind == MaskType.RADIAL || m.kind == MaskType.RECT) atan2(v.x, -v.y) else atan2(v.y, v.x)
                                m.copy(rotation = snapAngle(deg * 180f / PI.toFloat()))
                            }
                            Handle.FEATHER -> {
                                val d = dot(v, a.up) / a.fh
                                val f = if (m.kind == MaskType.MIRROR) 2f * (d - m.ry) else 2f * d
                                m.copy(feather = f.coerceIn(0.005f, 1f))
                            }
                            Handle.BAND -> m.copy(ry = (dot(v, a.up) / a.fh).coerceIn(0.004f, 1f))
                        }
                    } else {
                        val pan = event.calculatePan()
                        var n = m.copy(
                            cx = (m.cx + pan.x / r.width).coerceIn(-0.25f, 1.25f),
                            cy = (m.cy + pan.y / r.height).coerceIn(-0.25f, 1.25f),
                        )
                        if (pressed.size >= 2) {
                            val z = event.calculateZoom()
                            n = when (n.kind) {
                                MaskType.RADIAL, MaskType.RECT -> n.copy(rx = (n.rx * z).coerceIn(0.02f, 2f), ry = (n.ry * z).coerceIn(0.02f, 2f))
                                MaskType.MIRROR -> n.copy(ry = (n.ry * z).coerceIn(0.004f, 1f))
                                else -> n.copy(feather = (n.feather * z).coerceIn(0.005f, 1f))
                            }
                            n = n.copy(rotation = snapAngle(n.rotation + event.calculateRotation()))
                        }
                        n
                    }
                    val updated = cur
                    if (updated != null) vm.updateMask(updated.id) { updated }
                }
                if (moved) {
                    vm.setMaskDragging(false)
                } else {
                    // A tap: select the mask whose centre is nearest (within reach).
                    val hit = allNow.map { it to (Axes(it, r).c - down.position).getDistance() }
                        .filter { it.second < 56.dp.toPx() && it.first.kind.hasShape }
                        .minByOrNull { it.second }?.first
                    if (hit != null) vm.selectMask(hit.id)
                }
            }
        },
    ) {
        val r = frameRect(size, aspect)
        if (r.width <= 0f) return@Canvas
        // Other masks: small markers
        vm.masks.forEach { m ->
            if (m.id != mask?.id && m.kind.hasShape) {
                val c = Axes(m, r).c
                drawCircle(Color(0x99000000), 7.dp.toPx(), c)
                drawCircle(Color(0xCCFFFFFF), 5.dp.toPx(), c, style = Stroke(1.5.dp.toPx()))
            }
        }
        if (mask != null && mask.kind.hasShape) drawMask(mask, r)
    }
}

private fun DrawScope.drawMask(m: Mask, r: Rect) {
    val a = Axes(m, r)
    val fh = a.fh
    val dash = PathEffect.dashPathEffect(floatArrayOf(9.dp.toPx(), 6.dp.toPx()))
    val shadow = Color(0x8C000000)
    fun strokePair(dashed: Boolean, draw: (Color, Stroke) -> Unit) {
        draw(shadow, Stroke(3.2.dp.toPx(), pathEffect = if (dashed) dash else null))
        draw(if (dashed) Color(0xCCFFFFFF) else Color.White, Stroke(1.4.dp.toPx(), pathEffect = if (dashed) dash else null))
    }
    clipRect(r.left, r.top, r.right, r.bottom) {
        rotate(m.rotation, a.c) {
            when (m.kind) {
                MaskType.RADIAL -> {
                    val rx = m.rx * fh
                    val ry = m.ry * fh
                    strokePair(false) { col, st -> drawOval(col, a.c - Offset(rx, ry), Size(rx * 2, ry * 2), style = st) }
                    val k = (1f - m.feather * 0.98f).coerceAtLeast(0.02f)
                    strokePair(true) { col, st -> drawOval(col, a.c - Offset(rx * k, ry * k), Size(rx * 2 * k, ry * 2 * k), style = st) }
                }
                MaskType.RECT -> {
                    val rx = m.rx * fh
                    val ry = m.ry * fh
                    val rad = m.roundness * min(rx, ry)
                    strokePair(false) { col, st -> drawRoundRect(col, a.c - Offset(rx, ry), Size(rx * 2, ry * 2), CornerRadius(rad), style = st) }
                    val inset = m.feather * min(rx, ry)
                    if (inset > 2f) {
                        val ix = (rx - inset).coerceAtLeast(1f)
                        val iy = (ry - inset).coerceAtLeast(1f)
                        strokePair(true) { col, st ->
                            drawRoundRect(col, a.c - Offset(ix, iy), Size(ix * 2, iy * 2), CornerRadius((rad - inset).coerceAtLeast(0f)), style = st)
                        }
                    }
                }
                MaskType.LINEAR, MaskType.SKY -> {
                    val big = hypot(r.width, r.height) * 1.5f
                    val len = max(m.feather * 0.5f, 0.012f) * fh
                    fun hline(y: Float, dashed: Boolean) = strokePair(dashed) { col, st ->
                        drawLine(col, Offset(a.c.x - big, y), Offset(a.c.x + big, y), st.width, pathEffect = st.pathEffect)
                    }
                    hline(a.c.y, false)
                    hline(a.c.y - len, true)
                    hline(a.c.y + len, true)
                }
                MaskType.MIRROR -> {
                    val big = hypot(r.width, r.height) * 1.5f
                    val band = m.ry * fh
                    val len = max(m.feather * 0.5f, 0.012f) * fh
                    fun hline(y: Float, dashed: Boolean) = strokePair(dashed) { col, st ->
                        drawLine(col, Offset(a.c.x - big, y), Offset(a.c.x + big, y), st.width, pathEffect = st.pathEffect)
                    }
                    hline(a.c.y - band, false); hline(a.c.y + band, false)
                    hline(a.c.y - band - len, true); hline(a.c.y + band + len, true)
                }
                else -> Unit
            }
        }
    }
    // Centre puck and handles (drawn unrotated, at their rotated positions)
    drawCircle(shadow, 9.dp.toPx(), a.c)
    drawCircle(Color.White, 6.dp.toPx(), a.c)
    drawCircle(Color.Black, 2.dp.toPx(), a.c)
    handlesOf(m, r, 34.dp.toPx()).forEach { (h, pos) ->
        if (h == Handle.ROT) {
            val anchor = if (m.kind == MaskType.RADIAL || m.kind == MaskType.RECT) a.c + a.up * (m.ry * fh) else a.c
            drawLine(Color(0x99FFFFFF), anchor, pos, 1.dp.toPx())
            drawCircle(shadow, 8.dp.toPx(), pos)
            drawCircle(Color.White, 6.dp.toPx(), pos, style = Stroke(2.dp.toPx()))
        } else {
            drawCircle(shadow, 8.dp.toPx(), pos)
            drawCircle(if (h == Handle.FEATHER) Color(0xFFBDBDBD) else Color.White, 5.5.dp.toPx(), pos)
        }
    }
}

// ================================================================ curves

private val CURVE_CHANNELS = listOf("All" to Color.White, "R" to Color(0xFFFF5A5A), "G" to Color(0xFF4CD964), "B" to Color(0xFF4A90FF))

@Composable
fun CurvesPanel(vm: EditorViewModel) {
    var ch by remember { mutableIntStateOf(0) }
    val curves = vm.params.curves
    Row(Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 8.dp)) {
        Column(Modifier.width(56.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val plain = (0..3).all { curves.channel(it).isIdentity }
            Box(Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(10.dp)).background(if (plain) White else ChipBg).clickable { vm.eachGrade(reset = true) { it.copy(curves = CurveSet()) } }, contentAlignment = Alignment.Center) {
                Text("None", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (plain) Bg else White, maxLines = 1)
            }
            CURVE_CHANNELS.forEachIndexed { i, (label, color) ->
                val selected = i == ch
                val edited = !curves.channel(i).isIdentity
                Row(
                    Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(10.dp))
                        .background(if (selected) ChipSel else ChipBg)
                        .border(1.dp, if (selected) White else Color.Transparent, RoundedCornerShape(10.dp))
                        .clickable { ch = i },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(color))
                    Spacer(Modifier.width(6.dp))
                    Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (selected || edited) White else Muted)
                }
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { ResetOne(!curves.channel(ch).isIdentity) { vm.update(vm.params.copy(curves = vm.params.curves.withChannel(ch, Curve()))) } }
        }
        Spacer(Modifier.width(10.dp))
        CurveEditor(vm, ch, curves, Modifier.weight(1f).fillMaxHeight())
    }
}

@Composable
private fun CurveEditor(vm: EditorViewModel, ch: Int, curves: CurveSet, modifier: Modifier) {
    val curveNow by rememberUpdatedState(curves.channel(ch))
    Canvas(
        modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xFF0A0A0A)).border(1.dp, LineColor, RoundedCornerShape(10.dp))
            .pointerInput(ch) {
                val pad = 12.dp.toPx()
                fun toV(o: Offset) = Offset((o.x - pad) / (size.width - 2 * pad), 1f - (o.y - pad) / (size.height - 2 * pad))
                fun toPx(x: Float, y: Float) = Offset(pad + x * (size.width - 2 * pad), pad + (1f - y) * (size.height - 2 * pad))
                fun commit(list: List<Pair<Float, Float>>) {
                    vm.update(vm.params.copy(curves = vm.params.curves.withChannel(ch, Curve.of(list))))
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val curve = curveNow
                    val pts = curve.points().toMutableList()
                    var idx = pts.indices.map { it to (toPx(pts[it].first, pts[it].second) - down.position).getDistance() }
                        .filter { it.second < 26.dp.toPx() }.minByOrNull { it.second }?.first ?: -1
                    if (idx < 0) {
                        // Add a point on the curve under the finger, then drag it.
                        val x = toV(down.position).x.coerceIn(0.01f, 0.99f)
                        if (pts.none { abs(it.first - x) < 0.02f }) {
                            pts.add(x to MonotoneSpline(curve).eval(x))
                            pts.sortBy { it.first }
                            idx = pts.indexOfFirst { it.first == x }
                            commit(pts)
                        } else {
                            idx = pts.indices.minByOrNull { abs(pts[it].first - x) } ?: return@awaitEachGesture
                        }
                    }
                    val grab = toPx(pts[idx].first, pts[idx].second) - down.position
                    down.consume()
                    var removing = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        change.consume()
                        val v = toV(change.position + grab)
                        val isEnd = idx == 0 || idx == pts.lastIndex
                        val lo = if (idx == 0) 0f else pts[idx - 1].first + 0.01f
                        val hi = if (idx == pts.lastIndex) 1f else pts[idx + 1].first - 0.01f
                        pts[idx] = v.x.safeIn(lo, hi) to v.y.coerceIn(0f, 1f)
                        // Drag a middle point off the top or bottom to remove it.
                        removing = !isEnd && (v.y < -0.15f || v.y > 1.15f)
                        commit(if (removing) pts.filterIndexed { i, _ -> i != idx } else pts)
                    }
                }
            },
    ) {
        val pad = 12.dp.toPx()
        val w = size.width - 2 * pad
        val h = size.height - 2 * pad
        fun px(x: Float, y: Float) = Offset(pad + x * w, pad + (1f - y) * h)
        for (i in 0..4) {
            val g = i / 4f
            drawLine(Color(0xFF1E1E1E), px(g, 0f), px(g, 1f), 1f)
            drawLine(Color(0xFF1E1E1E), px(0f, g), px(1f, g), 1f)
        }
        drawLine(Color(0xFF2E2E2E), px(0f, 0f), px(1f, 1f), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
        fun curvePath(c: Curve): Path {
            val s = MonotoneSpline(c)
            return Path().apply {
                for (i in 0..160) {
                    val x = i / 160f
                    val o = px(x, s.eval(x))
                    if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y)
                }
            }
        }
        // Other channels, faint
        for (i in 0..3) {
            if (i == ch || curves.channel(i).isIdentity) continue
            drawPath(curvePath(curves.channel(i)), CURVE_CHANNELS[i].second.copy(alpha = 0.35f), style = Stroke(1.2.dp.toPx()))
        }
        val active = curves.channel(ch)
        val color = CURVE_CHANNELS[ch].second
        drawPath(curvePath(active), color, style = Stroke(2.dp.toPx()))
        active.points().forEach { (x, y) ->
            val o = px(x, y)
            drawCircle(Color.Black, 6.5.dp.toPx(), o)
            drawCircle(color, 5.dp.toPx(), o)
        }
    }
}

// ================================================================ presets, copy / paste

@Composable
fun PresetsPanel(vm: EditorViewModel, thumb: androidx.compose.ui.graphics.ImageBitmap? = null) {
    var showSave by remember { mutableStateOf(false) }
    val clip = vm.gradeClip
    // What presets leave alone: masks, curves and the camera's Log conversion.
    fun plain(g: com.cineforge.app.engine.GradeParams) = com.cineforge.app.engine.GradeParams(masks = g.masks, curves = g.curves, inputLut = g.inputLut)
    Column(Modifier.panelScroll().padding(top = 12.dp)) {
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { ActionTile(Glyph.COPY, "Copy grade") { vm.copyGrade() } }
            item { ActionTile(Glyph.PASTE, "Paste", enabled = vm.gradeClipboard != null) { vm.pasteGrade() } }
            item { ActionTile(Glyph.PASTE, "Paste to all", enabled = vm.gradeClipboard != null) { vm.pasteGrade(toAll = true) } }
            item { ActionTile(Glyph.PRESET, "Save preset") { showSave = true } }
            if (clip != null) {
                item { ActionTile(Glyph.DUPLICATE, "Grade → all") { vm.applyGradeToAll() } }
                item { ActionTile(Glyph.UNDO, "Use project", enabled = clip.grade != null) { vm.clearClipGrade() } }
            }
        }
        Text(
            "Cinematic", fontSize = 12.sp, color = Muted, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 18.dp, top = 12.dp, bottom = 8.dp),
        )
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { LutThumbCard(null, "None", thumb, selected = plain(vm.params) == vm.params && vm.lutName == null) { vm.eachGrade(reset = true, dropCube = true) { plain(it) } } }
            items(BUILTIN_PRESETS) { pr ->
                LutThumbCard(pr.lut, pr.name, thumb, selected = vm.params.lutId == pr.lut && pr.lut != null) {
                    // Keep the clip's masks, curves and Log conversion; replace the look.
                    vm.eachGrade { pr.grade.copy(masks = it.masks, curves = it.curves, inputLut = it.inputLut) }
                }
            }
        }
        Text(
            "My presets", fontSize = 12.sp, color = Muted, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 18.dp, top = 12.dp, bottom = 8.dp),
        )
        if (vm.presets.isEmpty()) {
            Text(
                "Save a grade (colour, curves, masks, film effects) to reuse it on any clip or project.",
                fontSize = 12.sp, color = Dim, modifier = Modifier.padding(horizontal = 18.dp),
            )
        } else {
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { NonePill(plain(vm.params) == vm.params && vm.lutName == null) { vm.eachGrade(reset = true, dropCube = true) { plain(it) } } }
                items(vm.presets) { pr -> PresetCard(pr, onApply = { vm.applyPreset(pr) }, onDelete = { vm.deletePreset(pr) }) }
            }
        }
    }
    if (showSave) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSave = false },
            containerColor = PanelBg,
            title = { Text("Save grade preset", color = White) },
            text = {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    placeholder = { Text("e.g. Warm interview") }, colors = bwFieldColors(),
                )
            },
            confirmButton = { TextButton(onClick = { vm.savePreset(name); showSave = false }) { Text("Save", color = White) } },
            dismissButton = { TextButton(onClick = { showSave = false }) { Text("Cancel", color = Muted) } },
        )
    }
}

@Composable
private fun ActionTile(glyph: Glyph, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Column(
        Modifier.width(72.dp).clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(ChipBg), contentAlignment = Alignment.Center) {
            GlyphIcon(glyph, Modifier.size(21.dp), color = if (enabled) White else Dim)
        }
        Text(label, fontSize = 10.5.sp, color = if (enabled) White else Dim, maxLines = 1, modifier = Modifier.padding(top = 5.dp))
    }
}

@Composable
private fun PresetCard(pr: GradePreset, onApply: () -> Unit, onDelete: () -> Unit) {
    Box(
        Modifier.size(104.dp, 58.dp).clip(RoundedCornerShape(10.dp)).background(ChipBg)
            .border(1.dp, LineColor, RoundedCornerShape(10.dp)).clickable(onClick = onApply),
    ) {
        Text(
            pr.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = White, maxLines = 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
        )
        val tags = buildList {
            if (pr.grade.masks.isNotEmpty()) add("${pr.grade.masks.size}M")
            if (!pr.grade.curves.isIdentity) add("C")
        }.joinToString(" ")
        if (tags.isNotEmpty()) Text(tags, fontSize = 9.sp, color = Muted, modifier = Modifier.align(Alignment.TopStart).padding(6.dp))
        Box(
            Modifier.align(Alignment.TopEnd).size(24.dp).clickable(onClick = onDelete),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(Glyph.CLOSE, Modifier.size(11.dp), color = Muted) }
    }
}

// ================================================================ scopes

@Composable
fun ScopeButton(vm: EditorViewModel, modifier: Modifier) {
    Text(
        if (vm.scopeMode == ScopeMode.OFF) "Scopes" else vm.scopeMode.label,
        fontSize = 11.sp, fontWeight = FontWeight.Bold, color = White,
        modifier = modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xB3000000))
            .border(1.dp, Color(0xFF333333), RoundedCornerShape(14.dp))
            .clickable { vm.cycleScope() }.padding(horizontal = 12.dp, vertical = 7.dp),
    )
}

@Composable
fun ScopeOverlay(vm: EditorViewModel, modifier: Modifier) {
    val mode = vm.scopeMode
    if (mode == ScopeMode.OFF || vm.scopeInPanel) return
    val img = vm.scopeImage
    val vec = mode == ScopeMode.VECTORSCOPE
    Box(
        modifier.size(if (vec) 132.dp else 200.dp, if (vec) 132.dp else 104.dp)
            .clip(RoundedCornerShape(8.dp)).background(Color(0xA6000000))
            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(8.dp)),
    ) {
        Canvas(Modifier.fillMaxSize().padding(4.dp)) {
            val grid = Color(0x33FFFFFF)
            if (vec) {
                val r = size.minDimension / 2f
                drawCircle(grid, r * 0.98f, center, style = Stroke(1f))
                drawLine(grid, Offset(center.x - r, center.y), Offset(center.x + r, center.y), 1f)
                drawLine(grid, Offset(center.x, center.y - r), Offset(center.x, center.y + r), 1f)
                // Skin-tone line (~123° from the +Cb axis)
                val sk = 123f * PI.toFloat() / 180f
                drawLine(Color(0x66FFC58F), center, Offset(center.x + cos(sk) * r, center.y - sin(sk) * r), 1.2f)
                Scopes.targets.forEach { (_, xy) ->
                    val o = Offset(xy.first * size.width, xy.second * size.height)
                    drawRect(grid, o - Offset(4f, 4f), Size(8f, 8f), style = Stroke(1f))
                }
            } else if (mode == ScopeMode.HISTOGRAM) {
                for (i in 1..3) drawLine(grid, Offset(size.width * i / 4f, 0f), Offset(size.width * i / 4f, size.height), 1f)
            } else {
                for (i in 0..4) drawLine(grid, Offset(0f, size.height * i / 4f), Offset(size.width, size.height * i / 4f), 1f)
            }
            if (img != null) {
                drawImage(
                    img, dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Medium,
                )
            }
        }
        Text(
            mode.label, fontSize = 8.sp, color = Color(0x99FFFFFF),
            modifier = Modifier.align(Alignment.TopEnd).padding(horizontal = 6.dp, vertical = 3.dp),
        )
    }
}
