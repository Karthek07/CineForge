package com.cineforge.app.ui

import com.cineforge.app.safeIn
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectDragGestures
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
    LaunchedEffect(vm.testTool) { vm.testTool?.let { n -> tool = Tool.entries.firstOrNull { it.name == n } } }
    var looks by remember { mutableStateOf(false) }
    var showSave by remember { mutableStateOf(false) }
    LaunchedEffect(vm.testTool) { vm.testTool?.let { looks = it == "LOOKS"; showSave = it == "SAVE" } }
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
    // Crop / rotate / straighten: the preview shows the cropped photo (the whole photo while cropping).
    val xf = clip?.transform ?: com.cineforge.app.engine.ClipTransform()
    val cropping = tool == Tool.CROP
    var shown by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(src, xf, cropping) {
        val d = src ?: return@LaunchedEffect
        val b = withContext(Dispatchers.Default) { runCatching { com.cineforge.app.engine.PhotoGeometry.apply(d.bitmap, xf, crop = !cropping) }.getOrDefault(d.bitmap) }
        shown = b
    }
    // The live preview draws straight to the screen; each grade change just asks for a new frame.
    LaunchedEffect(shown, clip?.id) {
        val b = shown ?: return@LaunchedEffect
        val id = clip?.id ?: return@LaunchedEffect
        PhotoRenderer.Live.setSource(b, vm.holder, id)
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

        vm.photoProgress?.let { Text(it, fontSize = 11.sp, color = White, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 2.dp)) }
        // ---- the photo (hold to compare with the original)
        Box(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).pointerInput(tool) {
                if (tool == Tool.MASKS || tool == Tool.FOCUS || tool == Tool.CROP) return@pointerInput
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
            val aspect = shown?.let { it.width.toFloat() / it.height } ?: src?.let { it.bitmap.width.toFloat() / it.bitmap.height } ?: 1.5f
            if (cropping && clip != null) PhotoCropOverlay(vm, xf, aspect)
            if (tool == Tool.FOCUS && vm.pickingObject) PhotoTouchLayer(vm, aspect, false)
            if (tool == Tool.RAYS && vm.pickPoint != null) PointPickLayer(vm, aspect)
            if (tool == Tool.MASKS) {
                val sel = vm.selectedMask
                val painting = sel != null && (sel.kind == com.cineforge.app.engine.MaskType.BRUSH ||
                    (vm.brushOnPart && sel.partMode != 0 && com.cineforge.app.engine.MaskType.of(sel.partType) == com.cineforge.app.engine.MaskType.BRUSH))
                when {
                    vm.pickingObject || vm.colorPickMask != null || painting -> PhotoTouchLayer(vm, aspect, painting)
                    sel != null && sel.kind.hasShape -> MaskOverlay(vm, Modifier.fillMaxSize(), frameAspect = aspect)
                }
                if (sel != null) Box(
                    Modifier.align(Alignment.TopEnd).padding(10.dp).size(42.dp).clip(CircleShape)
                        .background(if (vm.maskOverlay) Color(0xFFFFFFFF) else Color(0xB3000000))
                        .border(1.dp, Color(0xFF333333), CircleShape)
                        .clickable { vm.setMaskOverlayEnabled(!vm.maskOverlay) },
                    contentAlignment = Alignment.Center,
                ) { GlyphIcon(if (vm.maskOverlay) Glyph.EYE else Glyph.EYE_OFF, Modifier.size(22.dp), color = if (vm.maskOverlay) Color.Black else White) }
            }
            if (holdOriginal) {
                Box(Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xAA000000)).padding(horizontal = 10.dp, vertical = 4.dp)) {
                    Text("Original", fontSize = 11.sp, color = White)
                }
            }
        }
        Text("Hold the photo to compare with the original", fontSize = 10.sp, color = Dim, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp))

        // ---- tools
        Box(Modifier.fillMaxWidth().then(if (tool == null && !looks && !showSave) Modifier.height(DOCK_H.dp) else if (tool == null) Modifier.heightIn(max = PANEL_MAX.dp) else panelHeight(tool!!)), propagateMinConstraints = tool != null) {
            val t = tool
            when {
                showSave -> SavePanel(vm, src) { showSave = false }
                looks -> PanelShell("Looks", { resetTool(vm, Tool.PRESETS) }, { looks = false }) { PhotoLooksPanel(vm, thumb) }
                t != null -> {
                    val opened = remember(t, vm.project?.id) { vm.project }
                    val reset: () -> Unit = { resetTool(vm, t, opened) }
                    val done = { tool = null }
                    androidx.compose.runtime.CompositionLocalProvider(LocalToolBack provides ToolBack(vm.project?.copy(updatedAt = 0L) != opened?.copy(updatedAt = 0L), reset)) { when (t) {
                        Tool.FILTERS -> PanelShell("Film & LUTs", reset, done) { FiltersPanel(vm, thumb) }
                        Tool.PRESETS -> PanelShell("Presets", reset, done) { PresetsPanel(vm, thumb) }
                        Tool.ADJUST -> PanelShell("Light", reset, done) { ParamStrip(vm, ADJUST_PARAMS) }
                        Tool.CURVES -> PanelShell("Curves", reset, done) { CurvesPanel(vm) }
                        Tool.WHEELS -> PanelShell("Colour wheels", reset, done) { GradeRoom(vm) }
                        Tool.HSL -> PanelShell("HSL", reset, done) { HslPanel(vm) }
                        Tool.EFFECTS -> PanelShell("Effects", reset, done) { ParamStrip(vm, EFFECT_PARAMS) }
                        Tool.LENS -> PanelShell("Lens", reset, done) { ParamStrip(vm, LENS_PARAMS) }
                        Tool.CINEMA -> PanelShell("Cinema bars", reset, done) { PhotoBarsPanel(vm) }
                        Tool.FOCUS -> PanelShell("Cinematic focus", reset, done) { FocusPanel(vm) }
                        Tool.NIGHT -> PanelShell("Day for night", reset, done) { DayForNightPanel(vm) }
                        Tool.RAYS -> PanelShell("God rays", reset, done) { GodRaysPanel(vm) }
                        Tool.HAZE -> PanelShell("Blade Runner haze", reset, done) { HazePanel(vm) }
                        Tool.GOLDEN -> PanelShell("Golden hour", reset, done) { GoldenHourPanel(vm) }
                        Tool.TILT -> PanelShell("Miniature", reset, done) { TiltShiftPanel(vm) }
                        Tool.POV -> PanelShell("POV looks", reset, done) { PovPanel(vm) }
                        Tool.FILMGATE -> PanelShell("Film gate", reset, done) { FilmGatePanel(vm) }
                        Tool.CROP -> PanelShell("Crop & rotate", { vm.setPhotoTransform(com.cineforge.app.engine.ClipTransform()) }, done) { PhotoCropPanel(vm, src) }
                        Tool.MASKS -> PanelShell("Masks", reset, { vm.brushEnd(); vm.colorPickMask = null; vm.cancelObjectPick(); tool = null }) { MasksPanel(vm) }
                        else -> tool = null
                    } }
                }
                else -> FloatingDock(
                    "photo",
                    listOf(
                        Sec("Crop", Glyph.CROP, listOf(
                            ToolItem("Crop & rotate", Glyph.CROP) { tool = Tool.CROP },
                            ToolItem("Rotate 90°", Glyph.ROTATE) { vm.setPhotoTransform(xf.copy(quarter = (xf.quarter + 1) % 4, cropX0 = 0f, cropY0 = 0f, cropX1 = 1f, cropY1 = 1f)) },
                            ToolItem("Flip", Glyph.FLIP_H) { vm.setPhotoTransform(xf.copy(flipH = !xf.flipH)) },
                        )),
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
                            ToolItem("Day for night", Glyph.FILTERS) { tool = Tool.NIGHT },
                            ToolItem("God rays", Glyph.EFFECTS) { tool = Tool.RAYS },
                            ToolItem("Haze", Glyph.EFFECTS) { tool = Tool.HAZE },
                            ToolItem("Golden hour", Glyph.FILTERS) { tool = Tool.GOLDEN },
                            ToolItem("Miniature", Glyph.LENS) { tool = Tool.TILT },
                            ToolItem("POV looks", Glyph.EFFECTS) { tool = Tool.POV },
                            ToolItem("Film gate", Glyph.CINEMA) { tool = Tool.FILMGATE },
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
            Column(Modifier.width(104.dp).clip(RoundedCornerShape(14.dp)).background(ChipBg).clickable { resetTool(vm, Tool.PRESETS) }) {
                Box(Modifier.fillMaxWidth().height(92.dp).background(Color(0xFF1A1A1A))) { if (thumb != null) Image(thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                Text("None", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = White, maxLines = 1, modifier = Modifier.padding(start = 9.dp, end = 9.dp, top = 7.dp, bottom = 9.dp))
            }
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
    val bars = listOf(1.85f to "1.85", 2.0f to "2.00", 2.39f to "2.39", 2.76f to "2.76")
    Column(Modifier.fillMaxSize().padding(top = 14.dp, start = 18.dp, end = 18.dp)) {
        Text("Letterbox the photo like a film frame.", fontSize = 12.sp, color = Muted)
        Row(Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoneGrade(vm) { it.copy(bars = 0f) }
            bars.forEach { (v, l) -> Pill(l, vm.params.bars == v) { vm.update(vm.params.copy(bars = v)) } }
        }
    }
}

@Composable
private fun SavePanel(vm: EditorViewModel, src: PhotoRenderer.Decoded?, onClose: () -> Unit) {
    var fmt by remember { mutableStateOf(PhotoRenderer.Format.JPEG) }
    var full by remember { mutableStateOf(true) }
    var aiHdr by remember { mutableStateOf(true) }
    PanelShell("Save photo", null, onClose) {
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PhotoRenderer.Format.entries.forEach { f -> Pill(f.label, fmt == f) { fmt = f } }
            }
            if (fmt == PhotoRenderer.Format.JPEG && android.os.Build.VERSION.SDK_INT >= 34) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(if (aiHdr) "✓ Ultra HDR (AI)" else "Ultra HDR (AI)", aiHdr) { aiHdr = !aiHdr }
            }
            if (fmt == PhotoRenderer.Format.JPEG && aiHdr && android.os.Build.VERSION.SDK_INT >= 34)
                Text("The sun, lights, bright sky and reflections glow on HDR screens like your S25; faces stay natural. Looks normal on other screens.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
            val t = vm.project?.clips?.firstOrNull()?.transform ?: com.cineforge.app.engine.ClipTransform()
            val w0 = src?.fullW ?: 0
            val h0 = src?.fullH ?: 0
            val (ow, oh) = if (w0 > 0) com.cineforge.app.engine.PhotoGeometry.plan(t, w0, h0).let { it.first to it.second } else 0 to 0
            val bigPhoto = maxOf(w0, h0) > PhotoRenderer.MAX_SIDE
            if (bigPhoto) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Full ${ow * oh / 1_000_000} MP", full) { full = true }
                Pill("Standard (faster)", !full) { full = false }
            }
            val sc = if (bigPhoto && full) 1f else if (w0 > 0) minOf(1f, PhotoRenderer.MAX_SIDE.toFloat() / maxOf(w0, h0)) else 1f
            Text(
                buildString {
                    append("Saved at ${(ow * sc).toInt()} × ${(oh * sc).toInt()}")
                    if (bigPhoto && full) append(" (full resolution: colour is exact, local effects are measured on a copy and added back; takes up to a minute)")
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
                    .clickable { vm.savePhoto(fmt, full, aiHdr); onClose() },
                contentAlignment = Alignment.Center,
            ) { Text("Save to gallery", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Bg) }
            Text("AI upscale (Real-ESRGAN): rebuilds fine detail for small or old photos. Takes a minute or more.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 14.dp))
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("AI 2× and save", false) { vm.upscalePhoto(2, fmt); onClose() }
                Pill("AI 4× and save", false) { vm.upscalePhoto(4, fmt); onClose() }
            }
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


/** Crop & rotate panel: aspect ratios, quarter turns, flip, straighten. */
@Composable
private fun PhotoCropPanel(vm: EditorViewModel, src: PhotoRenderer.Decoded?) {
    val t = vm.project?.clips?.firstOrNull()?.transform ?: com.cineforge.app.engine.ClipTransform()
    val (ow, oh) = src?.let { com.cineforge.app.engine.PhotoGeometry.orientedSize(t, it.bitmap.width, it.bitmap.height) } ?: (3 to 2)
    val fa = ow.toFloat() / oh
    fun setAspect(a: Float) {
        // Largest centred rectangle of that shape.
        val (cw, ch) = if (a <= 0f) 1f to 1f else if (a > fa) 1f to fa / a else a / fa to 1f
        vm.setPhotoTransform(t.copy(cropAspect = a, cropX0 = (1f - cw) / 2f, cropX1 = (1f + cw) / 2f, cropY0 = (1f - ch) / 2f, cropY1 = (1f + ch) / 2f))
    }
    var str by remember(t.straighten) { mutableFloatStateOf(t.straighten) }
    Column(Modifier.panelScroll().padding(top = 8.dp, bottom = 16.dp)) {
        Text("Drag the corners or the middle of the frame on the photo.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NonePill(t == com.cineforge.app.engine.ClipTransform()) { vm.setPhotoTransform(com.cineforge.app.engine.ClipTransform()) }
            listOf("Free" to 0f, "Original" to fa, "1:1" to 1f, "4:5" to 0.8f, "3:2" to 1.5f, "16:9" to 16f / 9f, "2.39 film" to 2.39f, "9:16" to 9f / 16f, "2:3" to 2f / 3f).forEach { (n, a) ->
                Pill(n, kotlin.math.abs(t.cropAspect - a) < 0.005f) { if (a == 0f) vm.setPhotoTransform(t.copy(cropAspect = 0f)) else setAspect(a) }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Rotate ↻", false) { vm.setPhotoTransform(t.copy(quarter = (t.quarter + 1) % 4, cropX0 = 0f, cropY0 = 0f, cropX1 = 1f, cropY1 = 1f, cropAspect = 0f)) }
            Pill("Rotate ↺", false) { vm.setPhotoTransform(t.copy(quarter = (t.quarter + 3) % 4, cropX0 = 0f, cropY0 = 0f, cropX1 = 1f, cropY1 = 1f, cropAspect = 0f)) }
            Pill("Flip", t.flipH) { vm.setPhotoTransform(t.copy(flipH = !t.flipH)) }
        }
        ValueSlider("Straighten", "%.1f°".format(str), str, -15f..15f, onFinished = { vm.setPhotoTransform(t.copy(straighten = str)) }) { str = it }
    }
}

/** The crop frame over the photo (shown whole while cropping): drag corners to resize, inside to move. */
@Composable
private fun PhotoCropOverlay(vm: EditorViewModel, t: com.cineforge.app.engine.ClipTransform, aspect: Float) {
    var r by remember(t) { mutableStateOf(floatArrayOf(t.cropX0, t.cropY0, t.cropX1, t.cropY1)) }
    val latest by androidx.compose.runtime.rememberUpdatedState(t)
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize().pointerInput(aspect) {
        fun frame(): androidx.compose.ui.geometry.Rect {
            val bw = size.width.toFloat(); val bh = size.height.toFloat()
            val (fw, fh) = if (bw / bh > aspect) bh * aspect to bh else bw to bw / aspect
            return androidx.compose.ui.geometry.Rect((bw - fw) / 2f, (bh - fh) / 2f, (bw + fw) / 2f, (bh + fh) / 2f)
        }
        var mode = -1   // 0..3 corners (TL, TR, BR, BL), 4 move
        detectDragGestures(
            onDragStart = { o ->
                val f = frame()
                val pts = listOf(Offset(f.left + r[0] * f.width, f.top + r[1] * f.height), Offset(f.left + r[2] * f.width, f.top + r[1] * f.height),
                    Offset(f.left + r[2] * f.width, f.top + r[3] * f.height), Offset(f.left + r[0] * f.width, f.top + r[3] * f.height))
                val k = pts.indices.minByOrNull { (pts[it] - o).getDistance() } ?: 0
                mode = if ((pts[k] - o).getDistance() < 90f) k else 4
            },
            onDragEnd = { val tt = latest; vm.setPhotoTransform(tt.copy(cropX0 = r[0], cropY0 = r[1], cropX1 = r[2], cropY1 = r[3])) },
        ) { ch, d ->
            ch.consume()
            val f = frame()
            val dx = d.x / f.width; val dy = d.y / f.height
            val n = r.copyOf()
            val lock = latest.cropAspect
            when (mode) {
                4 -> { val w = n[2] - n[0]; val h = n[3] - n[1]
                    n[0] = (n[0] + dx).safeIn(0f, 1f - w); n[2] = n[0] + w
                    n[1] = (n[1] + dy).safeIn(0f, 1f - h); n[3] = n[1] + h }
                0 -> { n[0] = (n[0] + dx).safeIn(0f, n[2] - 0.05f); n[1] = (n[1] + dy).safeIn(0f, n[3] - 0.05f) }
                1 -> { n[2] = (n[2] + dx).safeIn(n[0] + 0.05f, 1f); n[1] = (n[1] + dy).safeIn(0f, n[3] - 0.05f) }
                2 -> { n[2] = (n[2] + dx).safeIn(n[0] + 0.05f, 1f); n[3] = (n[3] + dy).safeIn(n[1] + 0.05f, 1f) }
                3 -> { n[0] = (n[0] + dx).safeIn(0f, n[2] - 0.05f); n[3] = (n[3] + dy).safeIn(n[1] + 0.05f, 1f) }
            }
            if (lock > 0f && mode in 0..3) {
                // Keep the chosen shape: height follows width (in picture proportions).
                val wN = n[2] - n[0]
                val hN = (wN * aspect / lock).coerceAtMost(1f)
                if (mode == 0 || mode == 1) n[1] = (n[3] - hN).coerceAtLeast(0f) else n[3] = (n[1] + hN).coerceAtMost(1f)
            }
            r = n
        }
    }) {
        val bw = size.width; val bh = size.height
        val (fw, fh) = if (bw / bh > aspect) bh * aspect to bh else bw to bw / aspect
        val l = (bw - fw) / 2f; val tp = (bh - fh) / 2f
        val x0 = l + r[0] * fw; val y0 = tp + r[1] * fh; val x1 = l + r[2] * fw; val y1 = tp + r[3] * fh
        val dim = Color(0x99000000)
        drawRect(dim, Offset(l, tp), androidx.compose.ui.geometry.Size(fw, y0 - tp))
        drawRect(dim, Offset(l, y1), androidx.compose.ui.geometry.Size(fw, tp + fh - y1))
        drawRect(dim, Offset(l, y0), androidx.compose.ui.geometry.Size(x0 - l, y1 - y0))
        drawRect(dim, Offset(x1, y0), androidx.compose.ui.geometry.Size(l + fw - x1, y1 - y0))
        drawRect(Color.White, Offset(x0, y0), androidx.compose.ui.geometry.Size(x1 - x0, y1 - y0), style = androidx.compose.ui.graphics.drawscope.Stroke(2f))
        for (k in 1..2) {
            drawLine(Color(0x66FFFFFF), Offset(x0 + (x1 - x0) * k / 3, y0), Offset(x0 + (x1 - x0) * k / 3, y1), 1f)
            drawLine(Color(0x66FFFFFF), Offset(x0, y0 + (y1 - y0) * k / 3), Offset(x1, y0 + (y1 - y0) * k / 3), 1f)
        }
        for ((cx, cy) in listOf(x0 to y0, x1 to y0, x1 to y1, x0 to y1)) drawCircle(Color.White, 9f, Offset(cx, cy))
    }
}
