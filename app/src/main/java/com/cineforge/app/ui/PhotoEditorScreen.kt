package com.cineforge.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.PhotoRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Preview size the photo is graded at while editing (the save uses the full photo). */
private const val PREVIEW_SIDE = 1600

/**
 * Photo editing: the photo large on top (hold it to see the original), the floating dock below
 * with Looks / Light / Colour / Effects, and Save (full resolution, JPEG / PNG / WebP).
 */
@Composable
fun PhotoEditorScreen(vm: EditorViewModel) {
    val ctx = LocalContext.current
    val clip = vm.project?.clips?.firstOrNull()
    var tool by remember { mutableStateOf<Tool?>(null) }
    var looks by remember { mutableStateOf(false) }
    var showSave by remember { mutableStateOf(false) }
    var src by remember(clip?.uri) { mutableStateOf<PhotoRenderer.Decoded?>(null) }
    var original by remember { mutableStateOf<ImageBitmap?>(null) }
    var thumb by remember { mutableStateOf<ImageBitmap?>(null) }
    var holdOriginal by remember { mutableStateOf(false) }

    LaunchedEffect(clip?.uri) {
        val u = clip?.uri ?: return@LaunchedEffect
        val d = withContext(Dispatchers.IO) { runCatching { PhotoRenderer.decode(ctx, android.net.Uri.parse(u), PREVIEW_SIDE) }.getOrNull() }
        if (d == null) { vm.showMessage("This photo can't be opened (format not supported on this phone, or it was deleted)."); return@LaunchedEffect }
        src = d
        val b8 = if (d.bitmap.config == android.graphics.Bitmap.Config.ARGB_8888) d.bitmap else d.bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        original = b8.asImageBitmap()
        val sc = 360f / maxOf(b8.width, b8.height)
        thumb = android.graphics.Bitmap.createScaledBitmap(b8, (b8.width * sc).toInt().coerceAtLeast(1), (b8.height * sc).toInt().coerceAtLeast(1), true).asImageBitmap()
    }
    // The live preview draws straight to the screen; each grade change just asks for a new frame.
    LaunchedEffect(src, clip?.id) {
        val d = src ?: return@LaunchedEffect
        val id = clip?.id ?: return@LaunchedEffect
        PhotoRenderer.Live.setSource(d.bitmap, vm.holder, id)
    }
    LaunchedEffect(vm.photoDirty) { PhotoRenderer.Live.requestRender() }
    LaunchedEffect(tool) { if (tool == Tool.MASKS) vm.preloadGuide() }
    LaunchedEffect(holdOriginal) { PhotoRenderer.Live.showOriginal = holdOriginal; PhotoRenderer.Live.requestRender() }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { PhotoRenderer.Live.close() } }

    BackHandler {
        when {
            showSave -> showSave = false
            looks -> looks = false
            tool != null -> tool = null
            else -> vm.closeProject()
        }
    }

    Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding()) {
        // ---- top bar
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).clickable { vm.closeProject() }, contentAlignment = Alignment.Center) {
                GlyphIcon(Glyph.CLOSE, Modifier.size(20.dp), strokeWidth = 2.2f)
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(vm.project?.name ?: "", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                src?.let { Text("${it.fullW} × ${it.fullH} · ${(it.mime ?: "image").substringAfter('/').uppercase()}", fontSize = 11.sp, color = Muted) }
            }
            Box(Modifier.size(40.dp).clip(CircleShape).clickable(enabled = vm.canUndo) { vm.undo() }, contentAlignment = Alignment.Center) {
                GlyphIcon(Glyph.UNDO, Modifier.size(20.dp), color = if (vm.canUndo) White else Dim)
            }
            Box(Modifier.size(40.dp).clip(CircleShape).clickable(enabled = vm.canRedo) { vm.redo() }, contentAlignment = Alignment.Center) {
                GlyphIcon(Glyph.REDO, Modifier.size(20.dp), color = if (vm.canRedo) White else Dim)
            }
            Spacer(Modifier.width(4.dp))
            Box(
                Modifier.height(34.dp).clip(RoundedCornerShape(17.dp)).background(if (vm.photoSaving) Dim else White)
                    .clickable(enabled = !vm.photoSaving) { showSave = true }.padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center,
            ) { Text(if (vm.photoSaving) "Saving…" else "Save", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Bg) }
        }

        // ---- the photo (hold to compare with the original)
        Box(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).pointerInput(tool) {
                if (tool == Tool.MASKS || tool == Tool.FOCUS) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown()
                    holdOriginal = true
                    waitForUpOrCancellation()
                    holdOriginal = false
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { c ->
                    android.view.TextureView(c).apply {
                        isOpaque = true
                        surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) = PhotoRenderer.Live.attach(st, w, h)
                            override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) = PhotoRenderer.Live.resize(w, h)
                            override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean { PhotoRenderer.Live.detach(st); return false }
                            override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
                        }
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            if (src == null) Text("Opening photo…", fontSize = 13.sp, color = Muted)
            val aspect = src?.let { it.bitmap.width.toFloat() / it.bitmap.height } ?: 1.5f
            if (tool == Tool.FOCUS && vm.pickingObject) PhotoTouchLayer(vm, aspect, false)
            if (tool == Tool.MASKS) {
                val sel = vm.selectedMask
                val painting = sel != null && (sel.kind == com.cineforge.app.engine.MaskType.BRUSH ||
                    (vm.brushOnPart && sel.partMode != 0 && com.cineforge.app.engine.MaskType.of(sel.partType) == com.cineforge.app.engine.MaskType.BRUSH))
                when {
                    vm.pickingObject || vm.colorPickMask != null || painting -> PhotoTouchLayer(vm, aspect, painting)
                    sel != null && sel.kind.hasShape -> MaskOverlay(vm, Modifier.fillMaxSize(), frameAspect = aspect)
                }
            }
            if (holdOriginal) {
                Box(Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xAA000000)).padding(horizontal = 10.dp, vertical = 4.dp)) {
                    Text("Original", fontSize = 11.sp, color = White)
                }
            }
        }
        Text("Hold the photo to compare with the original", fontSize = 10.sp, color = Dim, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp))

        // ---- tools
        Box(Modifier.fillMaxWidth().height(if (tool == null && !looks && !showSave) DOCK_H.dp else if (tool == Tool.MASKS) 330.dp else 300.dp)) {
            val t = tool
            when {
                showSave -> SavePanel(vm, src) { showSave = false }
                looks -> PanelShell("Looks", null, { looks = false }) { PhotoLooksPanel(vm, thumb) }
                t != null -> {
                    val reset: () -> Unit = { resetTool(vm, t) }
                    val done = { tool = null }
                    when (t) {
                        Tool.FILTERS -> PanelShell("Film & LUTs", reset, done) { FiltersPanel(vm, thumb) }
                        Tool.PRESETS -> PanelShell("Presets", reset, done) { PresetsPanel(vm, thumb) }
                        Tool.ADJUST -> PanelShell("Light", reset, done) { ParamStrip(vm, ADJUST_PARAMS) }
                        Tool.CURVES -> PanelShell("Curves", reset, done) { CurvesPanel(vm) }
                        Tool.WHEELS -> PanelShell("Colour wheels", reset, done) { WheelsPanel(vm) }
                        Tool.HSL -> PanelShell("HSL", reset, done) { HslPanel(vm) }
                        Tool.EFFECTS -> PanelShell("Effects", reset, done) { ParamStrip(vm, EFFECT_PARAMS) }
                        Tool.LENS -> PanelShell("Lens", reset, done) { ParamStrip(vm, LENS_PARAMS) }
                        Tool.CINEMA -> PanelShell("Cinema bars", reset, done) { PhotoBarsPanel(vm) }
                        Tool.FOCUS -> PanelShell("Cinematic focus", null, done) { FocusPanel(vm) }
                        Tool.MASKS -> PanelShell("Masks", null, { vm.brushEnd(); vm.colorPickMask = null; vm.cancelObjectPick(); tool = null }) { MasksPanel(vm) }
                        else -> tool = null
                    }
                }
                else -> FloatingDock(
                    "photo",
                    listOf(
                        Sec("Looks", Glyph.FILTERS, listOf(
                            ToolItem("Looks", Glyph.EFFECTS) { looks = true },
                            ToolItem("Film & LUTs", Glyph.FILTERS) { tool = Tool.FILTERS },
                            ToolItem("Presets", Glyph.PRESET) { tool = Tool.PRESETS },
                        )),
                        Sec("Light", Glyph.ADJUST, listOf(
                            ToolItem("Light", Glyph.ADJUST) { tool = Tool.ADJUST },
                            ToolItem("Curves", Glyph.CURVES) { tool = Tool.CURVES },
                        )),
                        Sec("Masks", Glyph.MASK, listOf(
                            ToolItem("Masks", Glyph.MASK) { tool = Tool.MASKS },
                            ToolItem("Subject", Glyph.MASK) { tool = Tool.MASKS; vm.addAiMask(com.cineforge.app.engine.MaskType.SUBJECT) },
                            ToolItem("Sky", Glyph.MASK) { tool = Tool.MASKS; vm.addAiMask(com.cineforge.app.engine.MaskType.AISKY) },
                            ToolItem("Brush", Glyph.MASK) { tool = Tool.MASKS; vm.addMask(com.cineforge.app.engine.MaskType.BRUSH) },
                        )),
                        Sec("Colour", Glyph.WHEELS, listOf(
                            ToolItem("Wheels", Glyph.WHEELS) { tool = Tool.WHEELS },
                            ToolItem("HSL", Glyph.HSL) { tool = Tool.HSL },
                        )),
                        Sec("Effects", Glyph.LENS, listOf(
                            ToolItem("Effects", Glyph.LENS) { tool = Tool.EFFECTS },
                            ToolItem("Lens", Glyph.LENS) { tool = Tool.LENS },
                            ToolItem("Bars", Glyph.CINEMA) { tool = Tool.CINEMA },
                            ToolItem("Focus", Glyph.LENS) { tool = Tool.FOCUS },
                        )),
                    ),
                )
            }
        }
    }
}

/** The film looks (Hollywood scenes, premium film, anamorphic, sunny) as photo grades. */
@Composable
private fun PhotoLooksPanel(vm: EditorViewModel, thumb: ImageBitmap?) {
    var cat by remember { mutableStateOf(TEMPLATE_CATEGORIES.first()) }
    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TEMPLATE_CATEGORIES.forEach { c -> Pill(c.replace(" grades", "").replace(" scenes", ""), cat == c) { cat = c } }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TEMPLATES.filter { it.category == cat }.forEach { t ->
                Column(Modifier.width(132.dp).clip(RoundedCornerShape(14.dp)).background(ChipBg).clickable { vm.applyPhotoLook(t.grade) }) {
                    val img = rememberLutThumb(thumb, t.grade.lutId)
                    Box(Modifier.fillMaxWidth().height(92.dp).background(Color(0xFF1A1A1A))) {
                        if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                    Text(t.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 9.dp, end = 9.dp, top = 7.dp, bottom = 9.dp))
                }
            }
        }
        Text("Tap a look, then fine-tune it with Light, Colour and Effects.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 18.dp))
    }
}

@Composable
private fun PhotoBarsPanel(vm: EditorViewModel) {
    val bars = listOf(0f to "Off", 1.85f to "1.85", 2.0f to "2.00", 2.39f to "2.39", 2.76f to "2.76")
    Column(Modifier.fillMaxSize().padding(top = 14.dp, start = 18.dp, end = 18.dp)) {
        Text("Letterbox the photo like a film frame.", fontSize = 12.sp, color = Muted)
        Row(Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            bars.forEach { (v, l) -> Pill(l, vm.params.bars == v) { vm.update(vm.params.copy(bars = v)) } }
        }
    }
}

@Composable
private fun SavePanel(vm: EditorViewModel, src: PhotoRenderer.Decoded?, onClose: () -> Unit) {
    var fmt by remember { mutableStateOf(PhotoRenderer.Format.JPEG) }
    PanelShell("Save photo", null, onClose) {
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PhotoRenderer.Format.entries.forEach { f -> Pill(f.label, fmt == f) { fmt = f } }
            }
            val w = src?.fullW ?: 0
            val h = src?.fullH ?: 0
            val sc = if (w > 0) minOf(1f, PhotoRenderer.MAX_SIDE.toFloat() / maxOf(w, h)) else 1f
            Text(
                buildString {
                    append("Saved at ${(w * sc).toInt()} × ${(h * sc).toInt()}")
                    if (sc < 1f) append(" (your ${w} × ${h} photo is graded at 50 MP)")
                    append(" to Pictures/Amarudu. ")
                    append(when (fmt) {
                        PhotoRenderer.Format.JPEG -> "Highest JPEG quality." + if (src?.gainmap != null) " Ultra HDR is kept." else ""
                        PhotoRenderer.Format.PNG -> "Lossless, larger file."
                        PhotoRenderer.Format.WEBP -> "Lossless, smaller than PNG."
                    })
                },
                fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 12.dp),
            )
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(23.dp)).background(White)
                    .clickable { vm.savePhoto(fmt); onClose() },
                contentAlignment = Alignment.Center,
            ) { Text("Save to gallery", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Bg) }
        }
    }
}


/**
 * Touches on the photo while masking: paint the brush (auto edge, erase), tap an object for the
 * AI object mask, or tap a colour for the colour range.
 */
@Composable
internal fun PhotoTouchLayer(vm: EditorViewModel, aspect: Float, painting: Boolean) {
    var cursor by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
    androidx.compose.foundation.Canvas(
        Modifier.fillMaxSize().pointerInput(aspect, painting, vm.pickingObject, vm.colorPickMask) {
            fun frame(): androidx.compose.ui.geometry.Rect {
                val bw = size.width.toFloat(); val bh = size.height.toFloat()
                val (fw, fh) = if (bw / bh > aspect) bh * aspect to bh else bw to bw / aspect
                return androidx.compose.ui.geometry.Rect((bw - fw) / 2f, (bh - fh) / 2f, (bw + fw) / 2f, (bh + fh) / 2f)
            }
            fun toFrame(o: androidx.compose.ui.geometry.Offset): Pair<Float, Float> {
                val r = frame()
                return ((o.x - r.left) / r.width).coerceIn(0f, 1f) to ((o.y - r.top) / r.height).coerceIn(0f, 1f)
            }
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val sel = vm.selectedMask
                val (fx, fy) = toFrame(down.position)
                when {
                    vm.pickingObject -> vm.pickObjectAt(fx, fy)
                    vm.colorPickMask != null -> { vm.pickColor(vm.colorPickMask!!, fx, fy); vm.colorPickMask = null }
                    painting && sel != null -> {
                        val part = sel.kind != com.cineforge.app.engine.MaskType.BRUSH
                        vm.brushBegin(sel.id, part)
                        var last = down.position
                        cursor = last
                        vm.brushDab(fx, fy, vm.brushSize, 0.6f, vm.brushFlow, vm.brushErase, vm.brushAuto, aspect)
                        val step = (frame().height * vm.brushSize * 0.3f).coerceAtLeast(2f)
                        do {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull() ?: break
                            if (!ch.pressed) break
                            ch.consume()
                            val p = ch.position
                            val d = (p - last).getDistance()
                            if (d >= step) {
                                val n = (d / step).toInt()
                                for (k in 1..n) {
                                    val q = last + (p - last) * (k.toFloat() / n)
                                    val (qx, qy) = toFrame(q)
                                    vm.brushDab(qx, qy, vm.brushSize, 0.6f, vm.brushFlow, vm.brushErase, vm.brushAuto, aspect)
                                }
                                last = p
                            }
                            cursor = p
                        } while (true)
                        cursor = null
                        vm.brushCommit()
                    }
                }
            }
        },
    ) {
        val c = cursor ?: return@Canvas
        val bw = size.width; val bh = size.height
        val fh = if (bw / bh > aspect) bh else bw / aspect
        val r = vm.brushSize * fh
        drawCircle(Color.White, r, c, style = androidx.compose.ui.graphics.drawscope.Stroke(2f))
        drawCircle(Color.White, r * 0.4f, c, style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
    }
}
