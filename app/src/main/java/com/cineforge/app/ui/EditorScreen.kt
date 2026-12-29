package com.cineforge.app.ui

import android.Manifest
import android.view.SurfaceView
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.cineforge.app.EditorViewModel
import com.cineforge.app.Selection
import com.cineforge.app.engine.CompositionFactory
import com.cineforge.app.engine.createPlayerView
import com.cineforge.app.model.AudioClip
import kotlin.math.min

/** Height of the floating-dock toolbar (tool card + dock). */
internal const val DOCK_H = 226f

internal class ToolItem(val label: String, val glyph: Glyph, val enabled: Boolean = true, val onClick: () -> Unit)

private val CLIP_TOOLS = setOf(Tool.CLIP_TRIM, Tool.CLIP_SPEED, Tool.CLIP_VOLUME, Tool.TRANSFORM, Tool.KEYFRAMES, Tool.STABILIZE, Tool.CROP, Tool.OVERLAY, Tool.KEY, Tool.SHAPE, Tool.SCENE, Tool.REFRAME)
private val AUDIO_TOOLS = setOf(Tool.AUDIO_VOLUME, Tool.AUDIO_FADE, Tool.AUDIO_TRIM, Tool.AUDIO_POSITION)
private val GRADE_TOOLS = setOf(
    Tool.FILTERS, Tool.ADJUST, Tool.HSL, Tool.WHEELS, Tool.EFFECTS, Tool.LENS, Tool.CINEMA,
    Tool.CURVES, Tool.MASKS, Tool.PRESETS, Tool.NIGHT, Tool.RAYS, Tool.LENSES, Tool.RACK, Tool.VERTIGO,
    Tool.DIOPTER, Tool.STORM, Tool.HAZE, Tool.GOLDEN, Tool.LENS_RAIN,
    Tool.SHAKE, Tool.FILMGATE, Tool.LETTERBOX, Tool.POV, Tool.TILT, Tool.VFX, Tool.FLARES,
)

@Composable
fun EditorScreen(vm: EditorViewModel) {
    val context = LocalContext.current
    var tool by remember { mutableStateOf<Tool?>(null) }
    LaunchedEffect(vm.testTool) { vm.testTool?.let { n -> tool = Tool.entries.firstOrNull { it.name == n } } }
    var showExport by remember { mutableStateOf(false) }
    LaunchedEffect(vm.testTool) { vm.testTool?.let { showExport = it == "EXPORT" } }
    var showAudioMenu by remember { mutableStateOf(false) }
    var showSounds by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showGallery by remember { mutableStateOf(false) }
    var showOverlayGallery by remember { mutableStateOf(false) }
    val barDragPx = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    var showMusic by remember { mutableStateOf(false) }
    var showAi by remember { mutableStateOf(false) }

    val clipPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris ->
        vm.addClips(uris)
    }
    val overlayPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        vm.addOverlays(uris)
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.addAudio(uri, AudioClip.KIND_MUSIC)
    }
    val extractPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.addAudio(uri, AudioClip.KIND_VIDEO)
    }
    var hasMic by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasMic = granted
        if (granted) tool = Tool.VOICE
    }
    val systemClipPicker = { clipPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
    val addClips = { showGallery = true }
    val openVoice = { if (hasMic) tool = Tool.VOICE else micPermission.launch(Manifest.permission.RECORD_AUDIO) }

    LaunchedEffect(vm.selection) {
        // Selecting something brings the slid-away toolbar back.
        if (vm.selection != Selection.None && vm.timelineDp < 60f) vm.setTimelineHeight(60f, save = true)
        val t = tool
        if (t in CLIP_TOOLS && vm.selection !is Selection.Clip) tool = null
        if (t in AUDIO_TOOLS && vm.selection !is Selection.Audio) tool = null
        if (vm.selection is Selection.Cut) tool = Tool.TRANSITION
        else if (t == Tool.TRANSITION) tool = null
    }

    // Matte view / eyedropper only live inside the green-screen panel.
    LaunchedEffect(tool, vm.selectedOverlay?.id) {
        if (tool != Tool.KEY) { if (vm.matteView) vm.showMatte(false); vm.eyedropper = false }
    }

    // The crop editor shows the clip's whole (warped) picture while it is open.
    LaunchedEffect(tool, vm.selectedClip?.id) {
        if (tool == Tool.CROP && vm.selectedClip != null) vm.beginCropEdit() else vm.endCropEdit()
    }

    // Masks belong to the grade being edited: pick that grade's first mask when the target changes.
    LaunchedEffect(tool, vm.gradeClip?.id) {
        if (tool == Tool.MASKS) {
            if (vm.masks.none { it.id == vm.selectedMaskId }) vm.selectMask(vm.masks.firstOrNull()?.id)
            else vm.selectMask(vm.selectedMaskId)
        } else {
            vm.endMaskEditing()
        }
    }

    // Full-screen preview turns the phone sideways for wide frames.
    val activity = context as? android.app.Activity
    LaunchedEffect(vm.fullPreview, vm.project?.aspect) {
        val wide = (vm.project?.let { com.cineforge.app.model.Project.aspectRatio(it.aspect) } ?: 1.7f) > 1.01f
        activity?.requestedOrientation = if (vm.fullPreview && wide) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

    BackHandler {
        when {
            vm.fullPreview -> vm.fullPreview = false
            showAi -> showAi = false
            showGallery -> showGallery = false
            showOverlayGallery -> showOverlayGallery = false
            showMusic -> showMusic = false
            showSounds -> showSounds = false
            showAudioMenu -> showAudioMenu = false
            showExport -> showExport = false
            tool == Tool.TRANSITION -> vm.clearSelection()
            tool != null -> { if (vm.isRecording) vm.stopRecording(); tool = null }
            vm.bakeBusy != null -> vm.cancelBake()
            vm.picking -> vm.stopPicking()
            vm.selection != Selection.None -> vm.clearSelection()
            else -> vm.closeProject()
        }
    }

    // A tool is open: the timeline makes room for the picture (drag the play row up to see it anyway).
    var peek by remember(tool) { mutableStateOf(false) }
    val roomy = tool != null && tool !in TIMELINE_TOOLS && !peek
    // While a slider or wheel is dragged, the panel goes away and the picture fills the screen. The video surface itself
    // keeps its size (it is only shown larger), so nothing restarts or flickers.
    var wantBig by remember { mutableStateOf(false) }
    LaunchedEffect(Adjusting.on) { if (Adjusting.on) wantBig = true else { kotlinx.coroutines.delay(260); wantBig = false } }
    LaunchedEffect(tool) { if (tool == null) { Adjusting.on = false; wantBig = false } }
    var room by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    var picBox by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    val filmAspect = vm.project?.let { com.cineforge.app.model.Project.aspectRatio(it.aspect) } ?: (16f / 9f)
    val freeH = room.height - with(density) { 104.dp.toPx() }
    val growTo = if (picBox.width <= 0f || picBox.height <= 0f || room.width <= 0) 1f else {
        val fitH = minOf(picBox.height, picBox.width / filmAspect); (minOf(freeH, room.width / filmAspect) / fitH)
    }
    val canGrow = tool != null && !vm.fullPreview && growTo >= 1.12f
    val grow by androidx.compose.animation.core.animateFloatAsState(if (wantBig && canGrow) 1f else 0f, androidx.compose.animation.core.tween(170), label = "grow")

    Box(Modifier.fillMaxSize().background(Bg)) {
        Column(Modifier.fillMaxSize().systemBarsPadding().onSizeChanged { room = it }) {
            if (!vm.fullPreview) TopBar(vm, onRename = { showRename = true }, onExport = { vm.clearSaved(); showExport = true })
            // Exporting in the background: a small progress chip; tap to see it.
            if (vm.exporting && !showExport) {
                Row(
                    Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF1C1C1C))
                        .clickable { showExport = true }.padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text("Exporting ${vm.exportProgress}%" + if (vm.exportQueue.isNotEmpty()) " · ${vm.exportQueue.size} queued" else "", fontSize = 12.sp, color = White)
                }
            }
            PreviewArea(vm, tool, Modifier.weight(1f).onGloballyPositioned { c -> val o = c.positionInParent(); picBox = androidx.compose.ui.geometry.Rect(o.x, o.y, o.x + c.size.width, o.y + c.size.height) }
                .graphicsLayer { val k = 1f + (growTo - 1f) * grow; if (grow > 0f) { scaleX = k; scaleY = k; translationY = (freeH / 2f - picBox.center.y) * grow } })
            // Dragging the bar only slides the panel (a draw-time offset, 120 Hz, no layout); the
            // preview is resized once, when the finger lifts, so the video never re-sizes mid-drag.
            Column(Modifier.fillMaxWidth().graphicsLayer { translationY = barDragPx.floatValue; alpha = 1f - grow }) {
            PlaybackRow(
                vm,
                onDrag = { dy ->
                    val px = with(density) { 1.dp.toPx() }
                    val minPx = (vm.timelineDp - com.cineforge.app.TIMELINE_MAX_DP) * px
                    val maxPx = (vm.timelineDp - com.cineforge.app.TIMELINE_MIN_DP) * px
                    barDragPx.floatValue = (barDragPx.floatValue + dy).coerceIn(minPx, maxPx)
                },
                onDouble = if (tool == null || tool in TIMELINE_TOOLS) null else ({ peek = !peek }),
                onDragEnd = {
                    val px = with(density) { 1.dp.toPx() }
                    if (tool != null && tool !in TIMELINE_TOOLS) {
                        // With a tool open the row only shows or hides the timeline; its height stays as you left it.
                        if (barDragPx.floatValue < -20 * px) peek = true else if (barDragPx.floatValue > 20 * px) peek = false
                        barDragPx.floatValue = 0f; return@PlaybackRow
                    }
                    vm.setTimelineHeight(vm.timelineDp - barDragPx.floatValue / px, save = true)
                    barDragPx.floatValue = 0f
                },
            )
            if (!vm.fullPreview) {
            if (roomy) SeekLine(vm) else Timeline(
                vm,
                onAddClip = addClips,
                onAddAudio = { showAudioMenu = true },
                // The strip under it takes its room from the timeline, so selecting a clip never resizes the picture.
                modifier = Modifier.fillMaxWidth().height(if (tool == null) (maxOf(vm.timelineDp, 60f) - if (vm.timelineDp >= 130f && vm.showsStrip) 38f else 0f).dp else minOf(maxOf(vm.timelineDp, 60f), 128f).dp),
            )
            if (tool == null && vm.timelineDp >= 130f) TrimStrip(vm)
            // Dragging the bar under the preview past the timeline's minimum slides the toolbar down too.
            val toolsCollapse = if (tool == null) (60f - vm.timelineDp).coerceIn(0f, DOCK_H) else 0f
            Box(
                Modifier.fillMaxWidth().then(if (tool == null) Modifier.height((DOCK_H - toolsCollapse).dp) else panelHeight(tool!!))
                    .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).background(if (tool == null) Bg else PanelBg),
                propagateMinConstraints = tool != null,
            ) {
                val t = tool
                if (t == null) {
                    // Keep the toolbar its full size and let the panel clip it as it slides down.
                    Box(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).height(DOCK_H.dp)) {
                    ContextToolbar(
                        vm,
                        onTool = { tool = it },
                        onAddClip = addClips,
                        onAudio = { showAudioMenu = true },
                        onAi = { showAi = true },
                        onOverlay = { showOverlayGallery = true },
                    )
                    }
                } else {
                    ToolContent(vm, t, onDone = {
                        if (vm.isRecording) vm.stopRecording()
                        if (t == Tool.TRANSITION) vm.clearSelection()
                        tool = null
                    }, onNeedMic = {
                        micPermission.launch(Manifest.permission.RECORD_AUDIO)
                    }, hasMic = hasMic)
                }
            }
            }
            }
        }

        if (grow > 0.01f) AdjustingCard(Modifier.align(Alignment.BottomCenter).systemBarsPadding().graphicsLayer { alpha = grow })
        vm.tip?.let { Text(it, fontSize = 12.sp, lineHeight = 16.sp, color = White, modifier = Modifier.align(Alignment.TopCenter).padding(top = 72.dp, start = 28.dp, end = 28.dp)
            .clip(RoundedCornerShape(16.dp)).background(Color(0xF0111111)).border(1.dp, LineColor, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 10.dp)) }
        BakeCover(vm)
        vm.busy?.let { text ->
            Row(
                Modifier.align(Alignment.TopCenter).padding(top = 70.dp).clip(RoundedCornerShape(20.dp))
                    .background(Color(0xE6111111)).border(1.dp, LineColor, RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), color = White, strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(text, fontSize = 13.sp, color = White)
            }
        }

        if (showAudioMenu) {
            AudioMenuSheet(
                onDismiss = { showAudioMenu = false },
                onAi = { showAudioMenu = false; showAi = true },
                onSounds = { showAudioMenu = false; showSounds = true },
                onFiles = { showAudioMenu = false; showMusic = true },
                onVoice = { showAudioMenu = false; openVoice() },
                onExtract = {
                    showAudioMenu = false
                    extractPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                },
            )
        }
        if (showSounds) {
            SoundsScreen(
                vm,
                onClose = { vm.stopPreview(); showSounds = false },
                onFiles = { showSounds = false; showMusic = true },
                onRecord = { showSounds = false; openVoice() },
            )
        }
        if (showOverlayGallery) {
            GalleryScreen(
                title = "Add overlay",
                confirmLabel = "Add",
                onClose = { showOverlayGallery = false },
                onPicked = { uris ->
                    showOverlayGallery = false
                    vm.addOverlays(uris)
                },
                onSystemPicker = {
                    showOverlayGallery = false
                    overlayPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                },
            )
        }
        if (showGallery) {
            GalleryScreen(
                title = "Add clips",
                confirmLabel = "Add",
                onClose = { showGallery = false },
                onPicked = { uris ->
                    showGallery = false
                    vm.addClips(uris)
                },
                onSystemPicker = {
                    showGallery = false
                    systemClipPicker()
                },
            )
        }
        if (showMusic) {
            MusicScreen(
                onClose = { showMusic = false },
                onPicked = { uri ->
                    showMusic = false
                    vm.addAudio(uri, AudioClip.KIND_MUSIC)
                },
                onFiles = {
                    showMusic = false
                    audioPicker.launch(arrayOf("audio/*"))
                },
            )
        }
        if (showAi) {
            AiStudioScreen(vm, onClose = { vm.stopPreview(); showAi = false })
        }
        if (showExport) {
            ExportSheet(vm, onDismiss = { showExport = false })
        }
        if (showRename) {
            RenameDialog(vm.project?.name ?: "", onDismiss = { showRename = false }) { name ->
                vm.project?.let { vm.renameProject(it.id, name) }
                showRename = false
            }
        }
    }
}

// ---------------------------------------------------------------- top bar / preview / transport

@Composable
private fun TopBar(vm: EditorViewModel, onRename: () -> Unit, onExport: () -> Unit) {
    val p = vm.project
    Row(
        Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).clickable { vm.closeProject() },
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(if (vm.insideOf != null) Glyph.BACK else Glyph.CLOSE, Modifier.size(20.dp), strokeWidth = 2.2f) }
        Text(
            (vm.insideOf?.let { "$it › " } ?: "") + (p?.name ?: ""), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = White,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).clickable(onClick = onRename).padding(horizontal = 4.dp, vertical = 8.dp),
        )
        Spacer(Modifier.width(6.dp))
        if (p != null) FrameMenu(vm, p)
        if (vm.anyHdr) {
            Spacer(Modifier.width(5.dp))
            Tag("HDR")
        }
        Spacer(Modifier.weight(1f))
        Box(
            Modifier.height(34.dp).clip(RoundedCornerShape(17.dp)).background(if (p?.clips?.isNotEmpty() == true) White else Dim)
                .clickable(enabled = p?.clips?.isNotEmpty() == true, onClick = onExport).padding(horizontal = 18.dp),
            contentAlignment = Alignment.Center,
        ) { Text("Export", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Bg) }
    }
}

/** The film's frame: tap for Original or another shape. */
@Composable
private fun FrameMenu(vm: EditorViewModel, p: com.cineforge.app.model.Project) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(10.dp)).background(ChipBg).clickable { open = true }.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (p.frameSet) p.aspect else "Original", fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 1)
            Spacer(Modifier.width(5.dp))
            androidx.compose.foundation.Canvas(Modifier.size(7.dp, 5.dp)) {
                drawPath(androidx.compose.ui.graphics.Path().apply { moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(size.width / 2, size.height); close() }, White)
            }
        }
        androidx.compose.material3.DropdownMenu(open, { open = false }, containerColor = Color(0xFF1C1C1C)) {
            (listOf("" to "Original") + listOf("16:9" to "16:9  Movie", "9:16" to "9:16  Reel", "2.39:1" to "2.39  Cinema", "1:1" to "1:1  Square", "4:3" to "4:3  Classic", "3:4" to "3:4  Portrait", "4:5" to "4:5  Feed")).forEach { (a, n) ->
                val on = if (a.isEmpty()) !p.frameSet else p.frameSet && p.aspect == a
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(n, fontSize = 14.sp, color = White, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal) },
                    onClick = { open = false; vm.setAspect(a) },
                    trailingIcon = if (on) ({ GlyphIcon(Glyph.CHECK, Modifier.size(16.dp)) }) else null,
                )
            }
        }
    }
}

@Composable
fun Tag(text: String) {
    Text(
        text, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = White,
        modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(ChipBg).padding(horizontal = 6.dp, vertical = 3.dp),
    )
}

@Composable
private fun PreviewArea(vm: EditorViewModel, tool: Tool?, modifier: Modifier) {
    val frameAspect = vm.project?.let { com.cineforge.app.model.Project.aspectRatio(it.aspect) } ?: (16f / 9f)
    Box(modifier.fillMaxWidth().background(Bg).clipToBounds()) {
        AndroidView(
            factory = { ctx -> createPlayerView(ctx, vm.player).also { vm.attachPreview(it.videoSurfaceView as? SurfaceView) } },
            // The player is replaced when the project switches between HDR and SDR.
            update = { pv -> if (pv.player !== vm.player) pv.player = vm.player },
            modifier = Modifier.fillMaxSize(),
        )
        // While pinching a paused frame: the snapshot, moved by Compose at display rate.
        vm.viewGestureSnap?.let { snap ->
            Box(Modifier.fillMaxSize().background(Bg))
            androidx.compose.foundation.Canvas(
                Modifier.fillMaxSize().graphicsLayer {
                    val r = frameRectOf(size, frameAspect)
                    val f = vm.viewGestureFrom
                    val z = vm.viewZoom
                    scaleX = z / f[0]
                    scaleY = z / f[0]
                    translationX = (f[1] - vm.viewPanX) * z * r.width
                    translationY = (f[2] - vm.viewPanY) * z * r.height
                },
            ) {
                val r = frameRectOf(size, frameAspect)
                drawImage(
                    snap,
                    dstOffset = androidx.compose.ui.unit.IntOffset(r.left.toInt(), r.top.toInt()),
                    dstSize = androidx.compose.ui.unit.IntSize(r.width.toInt(), r.height.toInt()),
                    filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                )
            }
        }
        // Viewer zoom: pinch to zoom (up to 8×), drag to look around, double-tap = 2.5× here / back to fit.
        // Only the view changes (a preview-only GPU step); the edit and the export never do.
        Box(
            Modifier.fillMaxSize()
                .pointerInput(frameAspect) {
                    detectTapGestures(
                        onTap = { vm.togglePlay() },
                        onDoubleTap = { pos ->
                            if (vm.viewZoom > 1.01f) vm.resetView() else {
                                val r = frameRectOf(size.toSize(), frameAspect)
                                val z = 2.5f
                                vm.setView(z, (pos.x - r.center.x) / r.width * (1f - 1f / z), (pos.y - r.center.y) / r.height * (1f - 1f / z))
                            }
                        },
                    )
                }
                .pointerInput(frameAspect) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var began = false
                        while (true) {
                            val ev = awaitPointerEvent()
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            if (!began && (pressed.size >= 2 || vm.viewZoom > 1.01f)) { began = true; vm.beginViewGesture() }
                            val r = frameRectOf(size.toSize(), frameAspect)
                            if (r.width <= 0f) continue
                            val z0 = vm.viewZoom
                            if (pressed.size >= 2) {
                                val c = ev.calculateCentroid()
                                val pan = ev.calculatePan()
                                val z1 = (z0 * ev.calculateZoom()).coerceIn(1f, 8f)
                                // Keep the frame point under the fingers in place.
                                val fx = 0.5f + vm.viewPanX + ((c.x - pan.x - r.center.x) / r.width) / z0
                                val fy = 0.5f + vm.viewPanY + ((c.y - pan.y - r.center.y) / r.height) / z0
                                vm.setView(z1, fx - 0.5f - ((c.x - r.center.x) / r.width) / z1, fy - 0.5f - ((c.y - r.center.y) / r.height) / z1)
                                ev.changes.forEach { it.consume() }
                            } else if (z0 > 1.01f) {
                                val d = ev.calculatePan()
                                if (d.getDistance() > 0f) {
                                    vm.setView(z0, vm.viewPanX - d.x / (r.width * z0), vm.viewPanY - d.y / (r.height * z0))
                                    if (d.getDistance() > 1f) ev.changes.forEach { it.consume() }
                                }
                            }
                        }
                        if (began) vm.endViewGesture()
                    }
                },
        )
        // Editing handles live in the same zoomed view as the picture.
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val z = vm.viewZoom
                val r = frameRectOf(size, frameAspect)
                scaleX = z
                scaleY = z
                translationX = -vm.viewPanX * z * r.width
                translationY = -vm.viewPanY * z * r.height
            },
        ) {
            GuidesOverlay(vm, frameAspect, Modifier.fillMaxSize())
            if (tool == Tool.FOCUS && vm.pickingObject) PhotoTouchLayer(vm, frameAspect, false)
            if (tool == Tool.REMOVE || tool == Tool.CINEMAGRAPH || tool == Tool.TWINS) RemovePaintLayer(vm, frameAspect)
            if (tool == Tool.POWERS && vm.fixPainting) FixPaintLayer(vm, frameAspect)
            if (vm.pickPoint != null && (tool == Tool.RACK || tool == Tool.VERTIGO || tool == Tool.RAYS || tool == Tool.DIOPTER || tool == Tool.VFX || tool == Tool.FLARES || tool == Tool.EXPLOSION || tool == Tool.POWERS || tool == Tool.WHEELS)) PointPickLayer(vm, frameAspect)
            if (tool == Tool.MASKS) {
                val sel = vm.selectedMask
                val painting = sel != null && (sel.kind == com.cineforge.app.engine.MaskType.BRUSH ||
                    (vm.brushOnPart && sel.partMode != 0 && com.cineforge.app.engine.MaskType.of(sel.partType) == com.cineforge.app.engine.MaskType.BRUSH))
                if (vm.pickingObject || painting) PhotoTouchLayer(vm, frameAspect, painting)
                else if (vm.masks.isNotEmpty()) MaskOverlay(vm, Modifier.fillMaxSize())
            }
            if ((tool == Tool.TRANSFORM || ((tool == null || tool == Tool.OVERLAY || tool == Tool.SHAPE || tool == Tool.SCENE) && vm.selectedOverlay != null)) && vm.selectedClip != null && vm.selectedOverlay?.adjust != true) {
                TransformOverlay(vm, Modifier.fillMaxSize())
            }
            if (tool == Tool.KEY && vm.eyedropper && vm.selectedOverlay != null) {
                EyedropperLayer(vm, Modifier.fillMaxSize())
            }
            if (tool == Tool.CROP && vm.selectedClip != null) {
                CropOverlay(vm, Modifier.fillMaxSize())
            }
        }
        TrimPictures(vm, Modifier)
        vm.proxyStatus?.let { st ->
            Text(
                st, fontSize = 11.sp, color = White, maxLines = 1,
                modifier = Modifier.align(Alignment.TopStart).padding(10.dp).clip(RoundedCornerShape(14.dp))
                    .background(Color(0xB3000000)).padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        // Zoom read-out (tap = back to fit) and full screen.
        Row(Modifier.align(Alignment.TopEnd).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GuidesButton(vm)
            if (vm.viewZoom > 1.01f) {
                Text(
                    "%.1f×  ·  Fit".format(vm.viewZoom), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = White,
                    modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xB3000000))
                        .border(1.dp, Color(0xFF333333), RoundedCornerShape(16.dp))
                        .clickable { vm.resetView() }.padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(Color(0xB3000000)).border(1.dp, Color(0xFF333333), CircleShape)
                    .clickable { vm.fullPreview = !vm.fullPreview },
                contentAlignment = Alignment.Center,
            ) { GlyphIcon(if (vm.fullPreview) Glyph.CLOSE else Glyph.EXPAND, Modifier.size(16.dp)) }
        }
        ScopeOverlay(vm, Modifier.align(Alignment.TopStart).padding(8.dp))
        if (vm.project?.clips?.isNotEmpty() == true) {
            ScopeButton(vm, Modifier.align(Alignment.BottomStart).padding(12.dp))
        }
        if (vm.project?.clips?.isEmpty() == true) {
            Text("Add clips to start your movie", fontSize = 13.sp, color = Muted, modifier = Modifier.align(Alignment.Center))
        }
        if (tool == Tool.MASKS && vm.selectedMaskId != null) {
            // Eye: show the selected mask in red, or hide it to see the edit.
            Box(
                Modifier.align(Alignment.BottomEnd).padding(end = 64.dp, bottom = 12.dp).size(42.dp).clip(CircleShape)
                    .background(if (vm.maskOverlay) Color(0xFFFFFFFF) else Color(0xB3000000))
                    .border(1.dp, Color(0xFF333333), CircleShape)
                    .clickable { vm.setMaskOverlayEnabled(!vm.maskOverlay) },
                contentAlignment = Alignment.Center,
            ) { GlyphIcon(if (vm.maskOverlay) Glyph.EYE else Glyph.EYE_OFF, Modifier.size(22.dp), color = if (vm.maskOverlay) Color.Black else White) }
        }
        if (vm.comparing) {
            Text(
                "ORIGINAL", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = White,
                modifier = Modifier.align(Alignment.TopCenter).padding(10.dp).clip(RoundedCornerShape(6.dp))
                    .background(Color(0xAA000000)).padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        Box(
            Modifier.align(Alignment.BottomEnd).padding(12.dp).size(42.dp).clip(CircleShape)
                .background(Color(0xB3000000)).border(1.dp, Color(0xFF333333), CircleShape)
                .pointerInput(Unit) {
                    detectTapGestures(onPress = {
                        vm.setCompare(true)
                        tryAwaitRelease()
                        vm.setCompare(false)
                    })
                },
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(Glyph.COMPARE, Modifier.size(20.dp)) }
    }
}

@Composable
private fun PlaybackRow(vm: EditorViewModel, onDrag: (Float) -> Unit = {}, onDouble: (() -> Unit)? = null, onDragEnd: () -> Unit = {}) {
    val drag by androidx.compose.runtime.rememberUpdatedState(onDrag); val dragEnd by androidx.compose.runtime.rememberUpdatedState(onDragEnd); val double by androidx.compose.runtime.rememberUpdatedState(onDouble)
    // This row is also the divider: drag it down for a bigger preview, up for a taller timeline.
    Box(
        Modifier.fillMaxWidth().height(50.dp)
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragEnd = { dragEnd() },
                    onDragCancel = { dragEnd() },
                ) { ch, dy ->
                    ch.consume()
                    drag(dy)
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    // Double-tap the bar: big preview ↔ normal.
                    val f = double; if (f != null) f() else vm.setTimelineHeight(if (vm.timelineDp > 200f) com.cineforge.app.TIMELINE_MIN_DP else 300f, save = true)
                })
            }
            .padding(horizontal = 12.dp),
    ) {
        // grabber
        Box(Modifier.align(Alignment.TopCenter).padding(top = 3.dp).width(36.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF3A3A3A)))
        TransportBar(vm, Modifier.align(Alignment.Center).padding(top = 5.dp))
    }
}

// ---------------------------------------------------------------- toolbars

@Composable
private fun ContextToolbar(vm: EditorViewModel, onTool: (Tool) -> Unit, onAddClip: () -> Unit, onAudio: () -> Unit, onAi: () -> Unit, onOverlay: () -> Unit) {
    val clip = vm.selectedClip
    val audio = vm.selectedAudio
    val overlay = vm.selectedOverlay
    when {
        vm.picking -> {
            val n = vm.picked.size
            FloatingDock("pick", listOf(Sec("Ticked pieces", Glyph.PICK, listOf(
                ToolItem("Copy", Glyph.COPY, enabled = n > 0) { vm.copyPieces() },
                ToolItem("Compound", Glyph.COMPOUND, enabled = vm.project?.clips?.any { it.id in vm.picked } == true) { vm.makeCompound() },
                ToolItem("Same look", Glyph.WHEELS, enabled = n > 1) { vm.matchPicked() },
                ToolItem("Delete", Glyph.DELETE, enabled = n > 0) { vm.deletePicked() },
                ToolItem("Done", Glyph.CHECK) { vm.stopPicking() },
            ))))
        }
        overlay?.adjust == true -> ToolbarWithHeader(
            title = "Adjustment layer",
            meta = fmtShort(overlay.clip.lengthMs) + " · changes everything below it",
            onDone = { vm.clearSelection() },
            tabs = listOf(
                Sec("Look", Glyph.FILTERS, listOf(
                    ToolItem(listOf("On: everything", "On: background", "On: people")[overlay.people.coerceIn(0, 2)], Glyph.MASK) { vm.updateOverlay(overlay.id) { it.copy(people = (it.people + 1) % 3) } },
                    ToolItem("Strength & fade", Glyph.FADE) { onTool(Tool.OVERLAY) },
                    ToolItem("Film looks", Glyph.CINEMA) { onTool(Tool.FILM) },
                    ToolItem("Filters", Glyph.FILTERS) { onTool(Tool.FILTERS) },
                    ToolItem("Effects", Glyph.EFFECTS) { onTool(Tool.EFFECTS) },
                    ToolItem("Lens", Glyph.LENS) { onTool(Tool.LENS) },
                    ToolItem("Presets", Glyph.PRESET) { onTool(Tool.PRESETS) },
                )),
                Sec("Colour", Glyph.WHEELS, listOf(
                    ToolItem("Adjust", Glyph.ADJUST) { onTool(Tool.ADJUST) },
                    ToolItem("Wheels", Glyph.WHEELS) { onTool(Tool.WHEELS) },
                    ToolItem("Pro grade", Glyph.WHEELS) { onTool(Tool.PRIMARIES) },
                    ToolItem("Curves", Glyph.CURVES) { onTool(Tool.CURVES) },
                    ToolItem("HSL", Glyph.HSL) { onTool(Tool.HSL) },
                    ToolItem("Masks", Glyph.MASK) { onTool(Tool.MASKS) },
                    ToolItem("Keyframes", Glyph.KEYFRAME) { onTool(Tool.KEYFRAMES) },
                )),
                Sec("Edit", Glyph.SPLIT, listOf(
                    ToolItem("Split", Glyph.SPLIT) { vm.splitAtPlayhead() },
                    ToolItem("Copy", Glyph.COPY) { vm.copyPieces() },
                    ToolItem("Duplicate", Glyph.DUPLICATE) { vm.duplicateSelected() },
                    ToolItem("Select more", Glyph.PICK) { vm.startPicking() },
                    ToolItem("Delete", Glyph.DELETE) { vm.deleteSelected() },
                )),
            ),
        )
        overlay != null -> {
            val c = overlay.clip
            val n = (vm.project?.overlays?.indexOfFirst { it.id == overlay.id } ?: 0) + 1
            ToolbarWithHeader(
                title = "Overlay $n",
                meta = "${fmtShort(c.lengthMs)} · track ${overlay.layer + 1} · ${com.cineforge.app.model.OverlayClip.BLEND_NAMES[overlay.blend]}" +
                    (if (overlay.key?.enabled == true) " · keyed" else "") + (if (c.grade != null) " · own grade" else ""),
                onDone = { vm.clearSelection() },
                tabs = listOf(
                    Sec("Layer", Glyph.TRANSFORM, listOf(
                        ToolItem("Overlay", Glyph.TRANSFORM) { onTool(Tool.OVERLAY) },
                        ToolItem("Green screen", Glyph.MASK) { onTool(Tool.KEY) },
                        ToolItem("Shape", Glyph.CROP) { onTool(Tool.SHAPE) },
                        ToolItem("Into scene", Glyph.MASK) { onTool(Tool.SCENE) },
                        ToolItem("Transform", Glyph.TRANSFORM) { onTool(Tool.TRANSFORM) },
                        ToolItem("Crop", Glyph.CROP) { onTool(Tool.CROP) },
                        ToolItem("Keyframes", Glyph.KEYFRAME) { onTool(Tool.KEYFRAMES) },
                    )),
                    Sec("Edit", Glyph.SPLIT, listOf(
                        ToolItem("Split", Glyph.SPLIT) { vm.splitAtPlayhead() },
                        ToolItem("Trim", Glyph.TRIM) { onTool(Tool.CLIP_TRIM) },
                        ToolItem("Volume", Glyph.VOLUME, enabled = !c.isImage) { onTool(Tool.CLIP_VOLUME) },
                        ToolItem("Reverse", Glyph.REVERSE, enabled = !c.isImage) { vm.reverseSelected() },
                        ToolItem("Copy", Glyph.COPY) { vm.copyPieces() },
                        ToolItem("Duplicate", Glyph.DUPLICATE) { vm.duplicateSelected() },
                        ToolItem("Select more", Glyph.PICK) { vm.startPicking() },
                        ToolItem("Delete", Glyph.DELETE) { vm.deleteSelected() },
                    )),
                    Sec("Colour", Glyph.WHEELS, listOf(
                        ToolItem("Adjust", Glyph.ADJUST) { onTool(Tool.ADJUST) },
                        ToolItem("Filters", Glyph.FILTERS) { onTool(Tool.FILTERS) },
                        ToolItem("Curves", Glyph.CURVES) { onTool(Tool.CURVES) },
                        ToolItem("Wheels", Glyph.WHEELS) { onTool(Tool.WHEELS) },
                        ToolItem("HSL", Glyph.HSL) { onTool(Tool.HSL) },
                        ToolItem("Masks", Glyph.MASK) { onTool(Tool.MASKS) },
                        ToolItem("Effects", Glyph.EFFECTS) { onTool(Tool.EFFECTS) },
                        ToolItem(if (vm.lutBusy) "Saving LUT…" else "Export LUT", Glyph.PRESET, enabled = !vm.lutBusy) { vm.exportLut() },
                    )),
                ),
            )
        }
        clip != null -> {
            val idx = vm.project?.clips?.indexOfFirst { it.id == clip.id } ?: 0
            val count = vm.project?.clips?.size ?: 0
            val v = !clip.isImage
            ToolbarWithHeader(
                title = if (clip.isImage) "Photo ${idx + 1}" else "Clip ${idx + 1}",
                meta = "${fmtShort(clip.lengthMs)} · ${"%.2g".format(clip.speed)}× · vol ${(clip.volume * 100).toInt()}%" +
                    if (clip.grade != null) " · own grade" else "",
                onDone = { vm.clearSelection() },
                tabs = listOf(
                    Sec("Edit", Glyph.SPLIT, (if (clip.nest != null) listOf(
                        ToolItem("Open", Glyph.COMPOUND) { vm.openCompound() },
                        ToolItem("Break apart", Glyph.EXTRACT) { vm.breakApart() },
                    ) else emptyList()) + listOf(
                        ToolItem("Split", Glyph.SPLIT) { vm.splitAtPlayhead() },
                        ToolItem(if (vm.visionBusy != null) "Working…" else "Scene split", Glyph.AI, enabled = v && vm.visionBusy == null) { vm.splitScenes() },
                        ToolItem("Trim", Glyph.TRIM) { onTool(Tool.CLIP_TRIM) },
                        ToolItem("Speed", Glyph.SPEED, enabled = v) { onTool(Tool.CLIP_SPEED) },
                        ToolItem("Volume", Glyph.VOLUME, enabled = v) { onTool(Tool.CLIP_VOLUME) },
                        ToolItem("Detach sound", Glyph.EXTRACT, enabled = v && clip.hasAudio) { vm.detachSound() },
                        ToolItem("Reverse", Glyph.REVERSE, enabled = v) { vm.reverseSelected() },
                        ToolItem("Compound", Glyph.COMPOUND) { vm.makeCompound() },
                        ToolItem("Select more", Glyph.PICK) { vm.startPicking() },
                        ToolItem("Copy", Glyph.COPY) { vm.copyPieces() },
                        ToolItem("Duplicate", Glyph.DUPLICATE) { vm.duplicateSelected() },
                        ToolItem("Move ◀", Glyph.LEFT, enabled = idx > 0) { vm.moveSelectedClip(-1) },
                        ToolItem("Move ▶", Glyph.RIGHT, enabled = idx < count - 1) { vm.moveSelectedClip(1) },
                        ToolItem("Delete", Glyph.DELETE) { vm.deleteSelected() },
                    )),
                    Sec("Frame", Glyph.CROP, listOf(
                        ToolItem("Angles", Glyph.EXPAND) { onTool(Tool.REFRAME) },
                        ToolItem("Crop", Glyph.CROP) { onTool(Tool.CROP) },
                        ToolItem("Stabilize", Glyph.STABILIZE, enabled = v) { onTool(Tool.STABILIZE) },
                        ToolItem("Transform", Glyph.TRANSFORM) { onTool(Tool.TRANSFORM) },
                        ToolItem("Keyframes", Glyph.KEYFRAME) { onTool(Tool.KEYFRAMES) },
                    )),
                    Sec("Look", Glyph.FILTERS, listOf(
                        ToolItem("Templates", Glyph.EFFECTS) { onTool(Tool.TEMPLATES) },
                        ToolItem("Film looks", Glyph.CINEMA) { onTool(Tool.FILM) },
                        ToolItem("Filters", Glyph.FILTERS) { onTool(Tool.FILTERS) },
                        ToolItem("Effects", Glyph.EFFECTS) { onTool(Tool.EFFECTS) },
                        ToolItem("Lens", Glyph.LENS) { onTool(Tool.LENS) },
                        ToolItem("Focus", Glyph.LENS) { onTool(Tool.FOCUS) },
                    )),
                    Sec("Colour", Glyph.WHEELS, listOf(
                        ToolItem("Adjust", Glyph.ADJUST) { onTool(Tool.ADJUST) },
                        ToolItem("Wheels", Glyph.WHEELS) { onTool(Tool.WHEELS) },
                        ToolItem("Pro grade", Glyph.WHEELS) { onTool(Tool.PRIMARIES) },
                        ToolItem("Curves", Glyph.CURVES) { onTool(Tool.CURVES) },
                        ToolItem("HSL", Glyph.HSL) { onTool(Tool.HSL) },
                        ToolItem("Masks", Glyph.MASK) { onTool(Tool.MASKS) },
                        ToolItem("Scopes", Glyph.CURVES) { onTool(Tool.SCOPES) },
                        ToolItem("Match", Glyph.COMPARE, enabled = v) { onTool(Tool.MATCH) },
                        ToolItem("Movie still", Glyph.FILTERS) { onTool(Tool.LOOK_STILL) },
                        ToolItem("Presets", Glyph.PRESET) { onTool(Tool.PRESETS) },
                        ToolItem("Copy grade", Glyph.COPY) { vm.copyGrade() },
                        ToolItem("Paste grade", Glyph.PASTE, enabled = vm.gradeClipboard != null) { vm.pasteGrade() },
                    )),
                    Sec("VFX", Glyph.AI, listOf(
                        ToolItem("New background", Glyph.PERSON) { onTool(Tool.PLACE) },
                        ToolItem("3D photo", Glyph.CUBE, enabled = clip.isImage) { onTool(Tool.PHOTO3D) },
                        ToolItem("Sky", Glyph.FILTERS, enabled = v) { onTool(Tool.SKY) },
                        ToolItem("Atmosphere", Glyph.EFFECTS) { onTool(Tool.ATMOSPHERE) },
                        ToolItem("Depth", Glyph.LENS, enabled = v) { onTool(Tool.DEPTH) },
                        ToolItem("Relight", Glyph.LENS, enabled = v) { onTool(Tool.RELIGHT) },
                        ToolItem("Skin & face", Glyph.ADJUST) { onTool(Tool.SKIN) },
                        ToolItem("Night denoise", Glyph.ADJUST, enabled = v) { onTool(Tool.DENOISE) },
                        ToolItem("AI upscale", Glyph.EXPAND, enabled = v) { onTool(Tool.UPSCALE) },
                        ToolItem("Remove object", Glyph.MASK, enabled = v) { onTool(Tool.REMOVE) },
                    )),
                    Sec("Shots", Glyph.LENS, listOf(
                        ToolItem("Rack focus", Glyph.LENS, enabled = v) { onTool(Tool.RACK) },
                        ToolItem("Vertigo", Glyph.LENS, enabled = v) { onTool(Tool.VERTIGO) },
                        ToolItem("Matrix slow-mo", Glyph.SPEED, enabled = v) { onTool(Tool.MATRIX) },
                        ToolItem("Bullet time", Glyph.PAUSE, enabled = v) { onTool(Tool.BULLET) },
                        ToolItem("Day for night", Glyph.FILTERS) { onTool(Tool.NIGHT) },
                        ToolItem("God rays", Glyph.EFFECTS) { onTool(Tool.RAYS) },
                        ToolItem("Lenses", Glyph.LENS) { onTool(Tool.LENSES) },
                        ToolItem("Split diopter", Glyph.LENS, enabled = v) { onTool(Tool.DIOPTER) },
                        ToolItem("Cinemagraph", Glyph.PAUSE, enabled = v) { onTool(Tool.CINEMAGRAPH) },
                        ToolItem("Clone / twins", Glyph.DUPLICATE, enabled = v) { onTool(Tool.TWINS) },
                        ToolItem("Double exposure", Glyph.PRESET, enabled = v) { onTool(Tool.DOUBLE) },
                        ToolItem("Storm", Glyph.EFFECTS) { onTool(Tool.STORM) },
                        ToolItem("Blade Runner haze", Glyph.EFFECTS) { onTool(Tool.HAZE) },
                        ToolItem("Golden hour", Glyph.FILTERS) { onTool(Tool.GOLDEN) },
                        ToolItem("Rain on lens", Glyph.EFFECTS) { onTool(Tool.LENS_RAIN) },
                        ToolItem("Camera shake", Glyph.STABILIZE) { onTool(Tool.SHAKE) },
                        ToolItem("Film gate & burns", Glyph.CINEMA) { onTool(Tool.FILMGATE) },
                        ToolItem("Bars slide", Glyph.RATIO) { onTool(Tool.LETTERBOX) },
                        ToolItem("POV looks", Glyph.EFFECTS) { onTool(Tool.POV) },
                        ToolItem("Miniature", Glyph.LENS) { onTool(Tool.TILT) },
                        ToolItem("Desqueeze", Glyph.RATIO, enabled = v) { onTool(Tool.DESQUEEZE) },
                        ToolItem("Fire & sparks", Glyph.EFFECTS) { onTool(Tool.VFX) },
                        ToolItem("Explosions & guns", Glyph.EFFECTS) { onTool(Tool.EXPLOSION) },
                        ToolItem("Superpowers", Glyph.EFFECTS, enabled = v) { onTool(Tool.POWERS) },
                        ToolItem("Lens flares", Glyph.LENS) { onTool(Tool.FLARES) },
                        ToolItem("Hyperlapse", Glyph.SPEED, enabled = v) { onTool(Tool.HYPERLAPSE) },
                        ToolItem("3D titles", Glyph.CINEMA) { onTool(Tool.TRACKED_TITLE) },
                    )),
                ),
            )
        }
        audio != null -> ToolbarWithHeader(
            title = audio.name,
            meta = "starts ${fmtTime(audio.offsetMs)} · ${fmtShort(audio.lengthMs)} · vol ${(audio.volume * 100).toInt()}%",
            onDone = { vm.clearSelection() },
            tabs = listOf(
                Sec("Edit", Glyph.SPLIT, listOf(
                    ToolItem("Trim", Glyph.TRIM) { onTool(Tool.AUDIO_TRIM) },
                    ToolItem("Position", Glyph.POSITION) { onTool(Tool.AUDIO_POSITION) },
                    ToolItem("Split", Glyph.SPLIT) { vm.splitAtPlayhead() },
                    ToolItem("Copy", Glyph.COPY) { vm.copyPieces() },
                    ToolItem("Duplicate", Glyph.DUPLICATE) { vm.duplicateSelected() },
                    ToolItem("Select more", Glyph.PICK) { vm.startPicking() },
                    ToolItem("Delete", Glyph.DELETE) { vm.deleteSelected() },
                )),
                Sec("Sound", Glyph.VOLUME, listOf(
                    ToolItem("Volume point", Glyph.CURVES) { vm.addVolumePoint() },
                    ToolItem("Clear line", Glyph.CLOSE, enabled = audio.env.isNotEmpty()) { vm.clearVolumeLine() },
                    ToolItem("Volume", Glyph.VOLUME) { onTool(Tool.AUDIO_VOLUME) },
                    ToolItem("Fade", Glyph.FADE) { onTool(Tool.AUDIO_FADE) },
                    ToolItem(if (vm.project?.duckMusic == true) "Duck: on" else "Duck: off", Glyph.VOLUME) { vm.setDuckMusic(vm.project?.duckMusic != true) },
                    ToolItem(if (vm.beatBusy) "Finding beat…" else "Cut to beat", Glyph.SPLIT, enabled = !vm.beatBusy) { vm.cutToBeat(2) },
                )),
                Sec("Hollywood", Glyph.MIC, listOf(
                    ToolItem("Dialogue cleanup", Glyph.MIC) { onTool(Tool.DIALOGUE) },
                    ToolItem("Room & space", Glyph.MIC) { onTool(Tool.ROOM) },
                    ToolItem("Music fit", Glyph.MUSIC) { onTool(Tool.MUSICFIT) },
                    ToolItem("Mastering", Glyph.VOLUME) { onTool(Tool.MASTER) },
                )),
            ),
        )
        else -> {
            val hasClips = vm.project?.clips?.isNotEmpty() == true
            // Clip tools act on the clip under the playhead.
            fun clipTool(t: Tool) { if (vm.selectClipAtPlayhead()) onTool(t) }
            fun gradeTool(t: Tool) { vm.selectGradeTargetAtPlayhead(); onTool(t) }
            Column(Modifier.fillMaxSize()) {
                FloatingDock(
                    "main",
                    listOf(
                        Sec("Edit", Glyph.SPLIT, listOf(
                            ToolItem("Add clip", Glyph.ADD, onClick = onAddClip),
                            ToolItem("Self-test", Glyph.CHECK) { onTool(Tool.SELFTEST) },
                            ToolItem("Make it a movie", Glyph.AI, enabled = hasClips) { vm.clearSelection(); onTool(Tool.MOVIE) },
                            ToolItem("Split", Glyph.SPLIT, enabled = hasClips) { vm.splitAtPlayhead() },
                            ToolItem("Marker", Glyph.MARKER, enabled = hasClips) { vm.toggleMarker() },
                            ToolItem("Adjust layer", Glyph.LAYERS, enabled = hasClips) { vm.addAdjustLayer() },
                            ToolItem("Select", Glyph.PICK, enabled = hasClips) { vm.startPicking() },
                            ToolItem("Paste", Glyph.PASTE, enabled = hasClips && vm.canPaste) { vm.pastePieces() },
                            ToolItem("Trim", Glyph.TRIM, enabled = hasClips) { clipTool(Tool.CLIP_TRIM) },
                            ToolItem("Speed", Glyph.SPEED, enabled = hasClips) { clipTool(Tool.CLIP_SPEED) },
                            ToolItem("Transitions", Glyph.TRANSITION, enabled = hasClips) { vm.selectNearestCut() },
                            ToolItem("Overlay", Glyph.TRANSFORM, enabled = hasClips, onClick = onOverlay),
                            ToolItem("Shot finder", Glyph.SEARCH, enabled = hasClips) { vm.clearSelection(); onTool(Tool.SHOTS) },
                            ToolItem(vm.visionBusy?.let { "Working…" } ?: "Scene split", Glyph.SPLIT, enabled = hasClips && vm.visionBusy == null) { vm.splitScenes() },
                            ToolItem("Auto-edit", Glyph.AI, enabled = hasClips) { onTool(Tool.AUTOEDIT) },
                            ToolItem("Multicam", Glyph.COMPARE, enabled = hasClips) { onTool(Tool.MULTICAM) },
                            ToolItem("Smooth play", Glyph.PLAY, enabled = hasClips) { vm.makeProxiesForAll() },
                        )),
                        Sec("Frame", Glyph.CROP, listOf(
                            ToolItem("Smart reframe", Glyph.AI, enabled = hasClips) { vm.clearSelection(); onTool(Tool.REFRAME_AI) },
                            ToolItem("Angles", Glyph.EXPAND, enabled = hasClips) { clipTool(Tool.REFRAME) },
                            ToolItem("Crop", Glyph.CROP, enabled = hasClips) { clipTool(Tool.CROP) },
                            ToolItem("Stabilize", Glyph.STABILIZE, enabled = hasClips) { clipTool(Tool.STABILIZE) },
                            ToolItem("Transform", Glyph.TRANSFORM, enabled = hasClips) { clipTool(Tool.TRANSFORM) },
                            ToolItem("Keyframes", Glyph.KEYFRAME, enabled = hasClips) { clipTool(Tool.KEYFRAMES) },
                            ToolItem("Film motion", Glyph.SPEED, enabled = hasClips) { onTool(Tool.FILM_MOTION) },
                            ToolItem("Freeze frame", Glyph.PAUSE, enabled = hasClips) { onTool(Tool.FREEZE) },
                        )),
                        Sec("Story", Glyph.CINEMA, listOf(
                            ToolItem("Make it a movie", Glyph.AI, enabled = hasClips) { vm.clearSelection(); onTool(Tool.MOVIE) },
                            ToolItem("Templates", Glyph.EFFECTS, enabled = hasClips) { onTool(Tool.TEMPLATES) },
                            ToolItem("Captions", Glyph.CAPTION, enabled = hasClips) { vm.clearSelection(); onTool(Tool.CAPTIONS) },
                            ToolItem("Edit by text", Glyph.TEXT, enabled = hasClips) { vm.clearSelection(); onTool(Tool.SCRIPT) },
                            ToolItem("Titles", Glyph.CINEMA, enabled = hasClips) { onTool(Tool.TITLES) },
                            ToolItem("Trailer", Glyph.PLAY, enabled = hasClips) { onTool(Tool.TRAILER) },
                        )),
                        Sec("Look", Glyph.FILTERS, listOf(
                            ToolItem("Auto Grade", Glyph.AI, enabled = hasClips) { vm.clearSelection(); onTool(Tool.AUTOGRADE) },
                            ToolItem("Film looks", Glyph.CINEMA, enabled = hasClips) { gradeTool(Tool.FILM) },
                            ToolItem("Filters", Glyph.FILTERS) { gradeTool(Tool.FILTERS) },
                            ToolItem("Effects", Glyph.EFFECTS) { gradeTool(Tool.EFFECTS) },
                            ToolItem("Lens", Glyph.LENS) { gradeTool(Tool.LENS) },
                            ToolItem("Cinema bars", Glyph.RATIO) { gradeTool(Tool.CINEMA) },
                            ToolItem("Focus", Glyph.LENS, enabled = hasClips) { gradeTool(Tool.FOCUS) },
                        )),
                        Sec("Colour", Glyph.WHEELS, listOf(
                            ToolItem("Auto Grade", Glyph.AI, enabled = hasClips) { vm.clearSelection(); onTool(Tool.AUTOGRADE) },
                            ToolItem("Adjust", Glyph.ADJUST) { gradeTool(Tool.ADJUST) },
                            ToolItem("Wheels", Glyph.WHEELS) { gradeTool(Tool.WHEELS) },
                            ToolItem("Pro grade", Glyph.WHEELS) { gradeTool(Tool.PRIMARIES) },
                            ToolItem("Curves", Glyph.CURVES) { gradeTool(Tool.CURVES) },
                            ToolItem("HSL", Glyph.HSL) { gradeTool(Tool.HSL) },
                            ToolItem("Masks", Glyph.MASK) { gradeTool(Tool.MASKS) },
                            ToolItem("Scopes", Glyph.CURVES, enabled = hasClips) { gradeTool(Tool.SCOPES) },
                            ToolItem("Match", Glyph.COMPARE, enabled = hasClips) { onTool(Tool.MATCH) },
                            ToolItem("Movie still", Glyph.FILTERS, enabled = hasClips) { gradeTool(Tool.LOOK_STILL) },
                            ToolItem("Presets", Glyph.PRESET) { gradeTool(Tool.PRESETS) },
                            ToolItem(if (vm.lutBusy) "Saving LUT…" else "Export LUT", Glyph.EXTRACT, enabled = hasClips && !vm.lutBusy) { vm.exportLut() },
                        )),
                        Sec("VFX", Glyph.AI, listOf(
                            ToolItem("New background", Glyph.PERSON, enabled = hasClips) { onTool(Tool.PLACE) },
                            ToolItem("3D photo", Glyph.CUBE, enabled = vm.cam3dClip != null) { onTool(Tool.PHOTO3D) },
                            ToolItem("Sky", Glyph.FILTERS, enabled = hasClips) { gradeTool(Tool.SKY) },
                            ToolItem("Atmosphere", Glyph.EFFECTS, enabled = hasClips) { gradeTool(Tool.ATMOSPHERE) },
                            ToolItem("Depth", Glyph.LENS, enabled = hasClips) { gradeTool(Tool.DEPTH) },
                            ToolItem("Relight", Glyph.LENS, enabled = hasClips) { gradeTool(Tool.RELIGHT) },
                            ToolItem("Skin & face", Glyph.ADJUST, enabled = hasClips) { gradeTool(Tool.SKIN) },
                            ToolItem("Remove object", Glyph.MASK, enabled = hasClips) { onTool(Tool.REMOVE) },
                            ToolItem("Night denoise", Glyph.ADJUST, enabled = hasClips) { onTool(Tool.DENOISE) },
                            ToolItem("AI upscale", Glyph.EXPAND, enabled = vm.upscaleClip != null) { onTool(Tool.UPSCALE) },
                        )),
                        Sec("Shots", Glyph.LENS, listOf(
                            ToolItem("Rack focus", Glyph.LENS, enabled = hasClips) { gradeTool(Tool.RACK) },
                            ToolItem("Vertigo", Glyph.LENS, enabled = hasClips) { gradeTool(Tool.VERTIGO) },
                            ToolItem("Matrix slow-mo", Glyph.SPEED, enabled = hasClips) { gradeTool(Tool.MATRIX) },
                            ToolItem("Bullet time", Glyph.PAUSE, enabled = hasClips) { onTool(Tool.BULLET) },
                            ToolItem("Day for night", Glyph.FILTERS, enabled = hasClips) { gradeTool(Tool.NIGHT) },
                            ToolItem("God rays", Glyph.EFFECTS, enabled = hasClips) { gradeTool(Tool.RAYS) },
                            ToolItem("Lenses", Glyph.LENS, enabled = hasClips) { gradeTool(Tool.LENSES) },
                            ToolItem("Split diopter", Glyph.LENS, enabled = hasClips) { gradeTool(Tool.DIOPTER) },
                            ToolItem("Cinemagraph", Glyph.PAUSE, enabled = hasClips) { onTool(Tool.CINEMAGRAPH) },
                            ToolItem("Clone / twins", Glyph.DUPLICATE, enabled = hasClips) { onTool(Tool.TWINS) },
                            ToolItem("Double exposure", Glyph.PRESET, enabled = hasClips) { onTool(Tool.DOUBLE) },
                            ToolItem("Storm", Glyph.EFFECTS, enabled = hasClips) { gradeTool(Tool.STORM) },
                            ToolItem("Blade Runner haze", Glyph.EFFECTS, enabled = hasClips) { gradeTool(Tool.HAZE) },
                            ToolItem("Golden hour", Glyph.FILTERS, enabled = hasClips) { gradeTool(Tool.GOLDEN) },
                            ToolItem("Rain on lens", Glyph.EFFECTS, enabled = hasClips) { gradeTool(Tool.LENS_RAIN) },
                            ToolItem("Camera shake", Glyph.STABILIZE, enabled = hasClips) { gradeTool(Tool.SHAKE) },
                            ToolItem("Film gate & burns", Glyph.CINEMA, enabled = hasClips) { gradeTool(Tool.FILMGATE) },
                            ToolItem("Bars slide", Glyph.RATIO, enabled = hasClips) { gradeTool(Tool.LETTERBOX) },
                            ToolItem("POV looks", Glyph.EFFECTS, enabled = hasClips) { gradeTool(Tool.POV) },
                            ToolItem("Miniature", Glyph.LENS, enabled = hasClips) { gradeTool(Tool.TILT) },
                            ToolItem("Desqueeze", Glyph.RATIO, enabled = hasClips) { onTool(Tool.DESQUEEZE) },
                            ToolItem("Fire & sparks", Glyph.EFFECTS, enabled = hasClips) { gradeTool(Tool.VFX) },
                            ToolItem("Explosions & guns", Glyph.EFFECTS, enabled = hasClips) { gradeTool(Tool.EXPLOSION) },
                            ToolItem("Superpowers", Glyph.EFFECTS, enabled = hasClips) { onTool(Tool.POWERS) },
                            ToolItem("Lens flares", Glyph.LENS, enabled = hasClips) { gradeTool(Tool.FLARES) },
                            ToolItem("Hyperlapse", Glyph.SPEED, enabled = hasClips) { onTool(Tool.HYPERLAPSE) },
                            ToolItem("3D titles", Glyph.CINEMA, enabled = hasClips) { onTool(Tool.TRACKED_TITLE) },
                        )),
                        Sec("Audio", Glyph.MUSIC, listOf(
                            ToolItem("Music & sound", Glyph.MUSIC, enabled = hasClips, onClick = onAudio),
                            ToolItem("Movie sounds", Glyph.WAVE, enabled = hasClips) { onTool(Tool.MOVIESOUND) },
                            ToolItem("Trailer sounds", Glyph.MUSIC, enabled = hasClips) { onTool(Tool.TRAILER_SFX) },
                            ToolItem("Clip volume", Glyph.VOLUME, enabled = hasClips) { clipTool(Tool.CLIP_VOLUME) },
                            ToolItem("AI Sound", Glyph.AI, onClick = onAi),
                            ToolItem("Dialogue cleanup", Glyph.MIC, enabled = hasClips) { onTool(Tool.DIALOGUE) },
                            ToolItem("Room & space", Glyph.MIC, enabled = hasClips) { onTool(Tool.ROOM) },
                            ToolItem("Music fit", Glyph.MUSIC, enabled = hasClips) { onTool(Tool.MUSICFIT) },
                            ToolItem("Cinema mastering", Glyph.VOLUME, enabled = hasClips) { onTool(Tool.MASTER) },
                            ToolItem(if (vm.beatBusy) "Finding beat…" else "Cut to beat", Glyph.SPLIT, enabled = hasClips && !vm.beatBusy) { vm.cutToBeat(2) },
                            ToolItem("Fast beat cuts", Glyph.SPLIT, enabled = hasClips && !vm.beatBusy) { vm.cutToBeat(1) },
                            ToolItem(if (vm.project?.duckMusic == true) "Duck: on" else "Duck: off", Glyph.VOLUME, enabled = hasClips) {
                                vm.setDuckMusic(vm.project?.duckMusic != true)
                            },
                            ToolItem(when (vm.project?.transitionSfx ?: 0) { 1 -> "Whoosh"; 2 -> "Whoosh+hit"; else -> "Sfx: off" }, Glyph.MUSIC, enabled = hasClips) {
                                vm.cycleTransitionSfx()
                            },
                        )),
                    ),
                )
            }
        }
    }
}

internal class Sec(val name: String, val glyph: Glyph, val tools: List<ToolItem>)

/**
 * Floating dock: the sections sit in a floating pill at thumb height (the active one is a white
 * circle); only that section's tools show, in one row above it that is swiped sideways.
 */
@Composable
internal fun FloatingDock(key: String, secs: List<Sec>, header: (@Composable (String) -> Unit)? = null) {
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("dock", android.content.Context.MODE_PRIVATE)
    // Opens on the section you used last (kept across launches), so your usual tools are one tap away.
    var sel by androidx.compose.runtime.saveable.rememberSaveable(key) { mutableStateOf(prefs.getInt("tab:$key", 0)) }
    val idx = (dockTest ?: sel).coerceIn(0, secs.lastIndex)
    androidx.compose.runtime.SideEffect { dockSections = secs.map { it.name } }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp).padding(top = 6.dp, bottom = 8.dp)) {
        Column(
            Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(22.dp)).background(Color(0xFF121212))
                .border(0.5.dp, Color(0xFF2C2C2C), RoundedCornerShape(22.dp)).padding(horizontal = 6.dp, vertical = 8.dp),
        ) {
            if (header != null) header(secs[idx].name)
            else Text(secs[idx].name.uppercase(), fontSize = 10.sp, letterSpacing = 2.sp, color = Muted, modifier = Modifier.padding(start = 10.dp, bottom = 8.dp))
            androidx.compose.animation.Crossfade(targetState = idx, label = "dockTools") { i ->
                // One row, swiped sideways; it stays where you left it, also after a tool was open.
                val list = dockScroll.getOrPut("$key/${secs[i].name}") { androidx.compose.foundation.lazy.LazyListState() }
                Box(Modifier.fillMaxWidth()) {
                    LazyRow(state = list, contentPadding = PaddingValues(horizontal = 4.dp)) { items(secs[i].tools) { t -> DockTool(t, Modifier.width(86.dp)) } }
                    // Soft edges where there is more to swipe to.
                    if (list.canScrollBackward) Box(Modifier.align(Alignment.CenterStart).width(22.dp).height(88.dp).background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color(0xFF121212), Color(0x00121212)))))
                    if (list.canScrollForward) Box(Modifier.align(Alignment.CenterEnd).width(22.dp).height(88.dp).background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color(0x00121212), Color(0xFF121212)))))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        // The sections: as wide as they need, swiped sideways, each with its name.
        val bar = dockScroll.getOrPut("bar/$key") { androidx.compose.foundation.lazy.LazyListState() }
        androidx.compose.runtime.LaunchedEffect(idx) {
            // The chosen section is always fully in view, with a bit of the next one.
            val v = bar.layoutInfo; val it0 = v.visibleItemsInfo.firstOrNull { it.index == idx }
            if (it0 == null) bar.animateScrollToItem((idx - 1).coerceAtLeast(0))
            else if (it0.offset < 0) bar.animateScrollToItem((idx - 1).coerceAtLeast(0))
            else if (it0.offset + it0.size * 3 / 2 > v.viewportEndOffset) bar.animateScrollToItem((v.visibleItemsInfo.first().index + 1).coerceAtMost(secs.lastIndex))
        }
        Box(
            Modifier.align(Alignment.CenterHorizontally).height(60.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xFF161616))
                .border(0.5.dp, Color(0xFF333333), RoundedCornerShape(24.dp)),
        ) {
            LazyRow(state = bar, contentPadding = PaddingValues(horizontal = 5.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                items(secs.size) { i ->
                    val sec = secs[i]; val on = i == idx
                    val bg by androidx.compose.animation.animateColorAsState(if (on) White else Color.Transparent, label = "dockBg")
                    val fg by androidx.compose.animation.animateColorAsState(if (on) Bg else Color(0xFFB8B8B8), label = "dockFg")
                    Column(
                        Modifier.width(72.dp).height(50.dp).clip(RoundedCornerShape(19.dp)).background(bg).clickable { sel = i; prefs.edit().putInt("tab:$key", i).apply() },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                    ) {
                        GlyphIcon(sec.glyph, Modifier.size(23.dp), color = fg)
                        Spacer(Modifier.height(3.dp))
                        Text(sec.name, fontSize = 11.sp, lineHeight = 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (bar.canScrollBackward) Box(Modifier.align(Alignment.CenterStart).width(26.dp).height(60.dp).background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color(0xFF161616), Color(0x00161616)))))
            if (bar.canScrollForward) Box(Modifier.align(Alignment.CenterEnd).width(26.dp).height(60.dp).background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color(0x00161616), Color(0xFF161616)))))
        }
    }
}

/** Tests: shows this section, and what sections there are. */
internal var dockTest by mutableStateOf<Int?>(null)
internal var dockSections: List<String> = emptyList()

/** Where each section's row was left. */
private val dockScroll = HashMap<String, androidx.compose.foundation.lazy.LazyListState>()

@Composable
private fun DockTool(t: ToolItem, modifier: Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).clickable(enabled = t.enabled, onClick = t.onClick).padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(54.dp).clip(RoundedCornerShape(27.dp)).background(Color(0xFF1F1F1F)), contentAlignment = Alignment.Center) {
            GlyphIcon(t.glyph, Modifier.size(26.dp), color = if (t.enabled) White else Dim)
        }
        Spacer(Modifier.height(5.dp))
        Text(t.label, fontSize = 12.sp, lineHeight = 14.sp, color = if (t.enabled) Color(0xFFDDDDDD) else Dim, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(horizontal = 1.dp))
    }
}

@Composable
private fun ToolbarWithHeader(title: String, meta: String, onDone: () -> Unit, items: List<ToolItem> = emptyList(), tabs: List<Sec>? = null) {
    @Composable
    fun Header(mod: Modifier) {
        Row(mod, verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 130.dp))
            Spacer(Modifier.width(8.dp))
            Text(meta, fontSize = 11.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Box(
                Modifier.height(26.dp).clip(RoundedCornerShape(13.dp)).background(White).clickable(onClick = onDone).padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) { Text("Done", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Bg) }
        }
    }
    if (tabs != null) {
        FloatingDock("sel:" + title.substringBefore(' '), tabs) { _ ->
            Header(Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, bottom = 6.dp))
        }
    } else {
        Column(Modifier.fillMaxSize().padding(top = 10.dp)) {
            Header(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, bottom = 8.dp))
            ToolRow(items, tile = 44)
        }
    }
}

@Composable
private fun ToolRow(items: List<ToolItem>, tile: Int = 48) {
    LazyRow(contentPadding = PaddingValues(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        items(items) { t ->
            Column(
                Modifier.width(70.dp).clip(RoundedCornerShape(14.dp)).clickable(enabled = t.enabled, onClick = t.onClick)
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(tile.dp).clip(RoundedCornerShape(16.dp)).background(ChipBg)
                        .border(0.6.dp, Color(0x22FFFFFF), RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    GlyphIcon(t.glyph, Modifier.size((tile * 0.48f).dp), color = if (t.enabled) White else Dim)
                }
                Spacer(Modifier.height(6.dp))
                Text(t.label, fontSize = 11.sp, color = if (t.enabled) Color(0xFFE6E6E6) else Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ToolContent(vm: EditorViewModel, t: Tool, onDone: () -> Unit, onNeedMic: () -> Unit, hasMic: Boolean) {
    val opened = remember(t, vm.project?.id) { vm.project }
    val reset: () -> Unit = { resetTool(vm, t, opened) }
    val title = if (t in GRADE_TOOLS) "${t.label} · ${vm.gradeTargetLabel}" else t.label
    val firstClip = vm.project?.clips?.firstOrNull()
    val thumb = firstClip?.let { c -> vm.thumbs[c.uri]?.let { it[min(it.size / 2, it.lastIndex)] } }
    when (t) {
        Tool.FILTERS -> PanelShell(title, reset, onDone) { FiltersPanel(vm, thumb) }
        Tool.ADJUST -> PanelShell(title, reset, onDone) { ParamStrip(vm, ADJUST_PARAMS) }
        Tool.HSL -> PanelShell(title, reset, onDone) { HslPanel(vm) }
        Tool.WHEELS -> PanelShell(title, reset, onDone) { GradeRoom(vm) }
        Tool.EFFECTS -> PanelShell(title, reset, onDone) {
            Column {
                Row(Modifier.padding(start = 12.dp, top = 8.dp)) {
                    Pill("Anamorphic flare on the brightest light", false) { vm.placeFlareOnBrightest() }
                }
                ParamStrip(vm, EFFECT_PARAMS)
            }
        }
        Tool.LENS -> PanelShell(title, reset, onDone) { ParamStrip(vm, LENS_PARAMS) }
        Tool.CINEMA -> PanelShell(title, reset, onDone) { CinemaPanel(vm) }
        Tool.FOCUS -> PanelShell(title, reset, onDone) { FocusPanel(vm) }
        Tool.AUTOEDIT -> PanelShell(title, reset, onDone) { AutoEditPanel(vm) }
        Tool.MATCH -> PanelShell(title, reset, onDone) { MatchPanel(vm) }
        Tool.FILM -> PanelShell(title, reset, onDone) { FilmLooksPanel(vm) }
        Tool.SCOPES -> PanelShell(title, reset, onDone) { ScopesPanel(vm) }
        Tool.TITLES -> PanelShell(title, reset, onDone) { TitlesPanel(vm) }
        Tool.ATMOSPHERE -> PanelShell(title, reset, onDone) { AtmospherePanel(vm) }
        Tool.SKY -> PanelShell(title, reset, onDone) { SkyPanel(vm) }
        Tool.FILM_MOTION -> PanelShell(title, reset, onDone) { FilmMotionPanel(vm) }
        Tool.LOOK_STILL -> PanelShell(title, reset, onDone) { LookStillPanel(vm) }
        Tool.FREEZE -> PanelShell(title, reset, onDone) { FreezePanel(vm) }
        Tool.AUTOGRADE -> PanelShell(title, reset, onDone) { AutoGradePanel(vm) }
        Tool.MOVIE -> PanelShell(title, reset, onDone) { MoviePanel(vm) }
        Tool.SHOTS -> PanelShell(title, reset, onDone) { ShotFinderPanel(vm) }
        Tool.REFRAME_AI -> PanelShell(title, reset, onDone) { SmartReframePanel(vm) }
        Tool.DENOISE -> PanelShell(title, reset, onDone) { DenoisePanel(vm) }
        Tool.RELIGHT -> PanelShell(title, reset, onDone) { RelightPanel(vm) }
        Tool.SKIN -> PanelShell(title, reset, onDone) { SkinPanel(vm) }
        Tool.REMOVE -> PanelShell(title, reset, onDone) { RemovePanel(vm) }
        Tool.DEPTH -> PanelShell(title, reset, onDone) { DepthPanel(vm) }
        Tool.RACK -> PanelShell(title, reset, onDone) { RackFocusPanel(vm) }
        Tool.VERTIGO -> PanelShell(title, reset, onDone) { VertigoPanel(vm) }
        Tool.BULLET -> PanelShell(title, reset, onDone) { BulletTimePanel(vm) }
        Tool.MATRIX -> PanelShell(title, reset, onDone) { MatrixSlowPanel(vm) }
        Tool.NIGHT -> PanelShell(title, reset, onDone) { DayForNightPanel(vm) }
        Tool.RAYS -> PanelShell(title, reset, onDone) { GodRaysPanel(vm) }
        Tool.LENSES -> PanelShell(title, reset, onDone) { LensesPanel(vm) }
        Tool.DIOPTER -> PanelShell(title, reset, onDone) { DiopterPanel(vm) }
        Tool.CINEMAGRAPH -> PanelShell(title, reset, onDone) { CinemagraphPanel(vm) }
        Tool.TWINS -> PanelShell(title, reset, onDone) { TwinsPanel(vm) }
        Tool.STORM -> PanelShell(title, reset, onDone) { StormPanel(vm) }
        Tool.HAZE -> PanelShell(title, reset, onDone) { HazePanel(vm) }
        Tool.GOLDEN -> PanelShell(title, reset, onDone) { GoldenHourPanel(vm) }
        Tool.LENS_RAIN -> PanelShell(title, reset, onDone) { LensRainPanel(vm) }
        Tool.SHAKE -> PanelShell(title, reset, onDone) { ShakePanel(vm) }
        Tool.FILMGATE -> PanelShell(title, reset, onDone) { FilmGatePanel(vm) }
        Tool.LETTERBOX -> PanelShell(title, reset, onDone) { LetterboxPanel(vm) }
        Tool.POV -> PanelShell(title, reset, onDone) { PovPanel(vm) }
        Tool.TILT -> PanelShell(title, reset, onDone) { TiltShiftPanel(vm) }
        Tool.DESQUEEZE -> PanelShell(title, reset, onDone) { DesqueezePanel(vm) }
        Tool.VFX -> PanelShell(title, reset, onDone) { VfxElementsPanel(vm) }
        Tool.FLARES -> PanelShell(title, reset, onDone) { FlareLibraryPanel(vm) }
        Tool.HYPERLAPSE -> PanelShell(title, reset, onDone) { HyperlapsePanel(vm) }
        Tool.TRACKED_TITLE -> PanelShell(title, reset, onDone) { TrackedTitlePanel(vm) }
        Tool.DIALOGUE -> PanelShell(title, reset, onDone) { DialogueCleanPanel(vm) }
        Tool.ROOM -> PanelShell(title, reset, onDone) { RoomSpacePanel(vm) }
        Tool.MUSICFIT -> PanelShell(title, reset, onDone) { MusicFitPanel(vm) }
        Tool.MASTER -> PanelShell(title, reset, onDone) { MasterPanel(vm) }
        Tool.SELFTEST -> PanelShell(title, null, onDone) { SelfTestPanel(vm) }
        Tool.EXPLOSION -> PanelShell(title, reset, onDone) { ExplosionPanel(vm) }
        Tool.POWERS -> PanelShell(title, reset, onDone) { PowersPanel(vm) }
        Tool.CAPTIONS -> PanelShell(title, reset, onDone) { CaptionsPanel(vm) }
        Tool.SCRIPT -> PanelShell(title, reset, onDone) { ScriptPanel(vm) }
        Tool.PLACE -> PanelShell(title, reset, onDone) { PlacePanel(vm) }
        Tool.PHOTO3D -> PanelShell(title, reset, onDone) { Photo3DPanel(vm) }
        Tool.MOVIESOUND -> PanelShell(title, reset, onDone) { MovieSoundPanel(vm) }
        Tool.UPSCALE -> PanelShell(title, reset, onDone) { UpscalePanel(vm) }
        Tool.MULTICAM -> PanelShell(title, reset, onDone) { MulticamPanel(vm) }
        Tool.TRAILER_SFX -> PanelShell(title, reset, onDone) { TrailerSoundsPanel(vm) }
        Tool.TRAILER -> PanelShell(title, reset, onDone) { TrailerPanel(vm) }
        Tool.PRIMARIES -> PanelShell(title, reset, onDone) { PrimariesPanel(vm) }
        Tool.CURVES -> PanelShell(title, reset, onDone) { CurvesPanel(vm) }
        Tool.MASKS -> PanelShell(title, reset, onDone) { MasksPanel(vm) }
        Tool.PRESETS -> PanelShell(title, reset, onDone) { PresetsPanel(vm, thumb) }
        Tool.CLIP_TRIM -> vm.selectedClip?.let { c -> PanelShell(t.label, reset, onDone) { ClipTrimPanel(vm, c) } }
        Tool.CLIP_SPEED -> vm.selectedClip?.let { c -> PanelShell(t.label, reset, onDone) { ClipSpeedPanel(vm, c) } }
        Tool.CLIP_VOLUME -> vm.selectedClip?.let { c -> PanelShell(t.label, reset, onDone) { ClipVolumePanel(vm, c) } }
        Tool.AUDIO_VOLUME -> vm.selectedAudio?.let { a -> PanelShell(t.label, reset, onDone) { AudioVolumePanel(vm, a) } }
        Tool.AUDIO_FADE -> vm.selectedAudio?.let { a -> PanelShell(t.label, reset, onDone) { AudioFadePanel(vm, a) } }
        Tool.AUDIO_TRIM -> vm.selectedAudio?.let { a -> PanelShell(t.label, reset, onDone) { AudioTrimPanel(vm, a) } }
        Tool.AUDIO_POSITION -> vm.selectedAudio?.let { a -> PanelShell(t.label, reset, onDone) { AudioPositionPanel(vm, a) } }
        Tool.VOICE -> PanelShell(t.label, reset, onDone) { VoicePanel(vm, onNeedMic, hasMic) }
        Tool.TRANSITION -> vm.selectedCut?.let { id -> PanelShell(t.label, reset, onDone) { TransitionPanel(vm, id) } }
        Tool.TRANSFORM -> vm.selectedClip?.let { c -> PanelShell("Transform · keyframes", reset, onDone) { TransformPanel(vm, c) } }
        Tool.STABILIZE -> vm.selectedClip?.let { c -> PanelShell("Stabilize · ${vm.gradeTargetLabel}", reset, onDone) { StabilizePanel(vm, c) } }
        Tool.REFRAME -> vm.selectedClip?.let { PanelShell("Camera angles", reset, onDone) { ReframePanel(vm) } }
        Tool.TEMPLATES -> PanelShell("Templates", reset, onDone) { TemplatesPanel(vm, thumb) }
        Tool.OVERLAY -> vm.selectedOverlay?.let { o -> PanelShell("Overlay · blend · animation", reset, onDone) { OverlayPanel(vm, o) } }
        Tool.KEY -> vm.selectedOverlay?.let { o -> PanelShell("Green screen", reset, onDone) { KeyPanel(vm, o) } }
        Tool.SCENE -> vm.selectedOverlay?.let { o -> PanelShell("Blend into the scene", reset, onDone) { ScenePanel(vm, o) } }
        Tool.DOUBLE -> PanelShell("Double exposure", reset, onDone) { DoubleExposurePanel(vm, onDone) }
        Tool.SHAPE -> vm.selectedOverlay?.let { o -> PanelShell("Shape · border · shadow", reset, onDone) { ShapePanel(vm, o) } }
        Tool.CROP -> vm.selectedClip?.let { c -> PanelShell("Crop · perspective", reset, onDone) { CropPanel(vm, c) } }
        Tool.KEYFRAMES -> vm.selectedClip?.let { c -> PanelShell("Keyframes · ${vm.gradeTargetLabel}", reset, onDone) { KeyframesPanel(vm, c) } }
    }
}

// ---------------------------------------------------------------- sheets & dialogs

@Composable
private fun AudioMenuSheet(onDismiss: () -> Unit, onAi: () -> Unit, onSounds: () -> Unit, onFiles: () -> Unit, onVoice: () -> Unit, onExtract: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)).pointerInput(Unit) { detectTapGestures { onDismiss() } }) {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)).background(PanelBg)
                .pointerInput(Unit) { detectTapGestures { } }
                .navigationBarsPadding().padding(20.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).width(40.dp).height(4.dp).clip(CircleShape).background(Color(0xFF3A3A3A)))
            Text("Add audio", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = White, modifier = Modifier.padding(top = 14.dp, bottom = 12.dp))
            MenuRow(Glyph.AI, "AI Studio", "Create sound effects, film score or songs with AI", onAi)
            MenuRow(Glyph.SEARCH, "Sound library", "Free Creative Commons sounds (Freesound)", onSounds)
            MenuRow(Glyph.FOLDER, "My music & files", "Songs and sounds on your phone", onFiles)
            MenuRow(Glyph.MIC, "Voice-over", "Record your voice while the movie plays", onVoice)
            MenuRow(Glyph.EXTRACT, "Extract audio", "Use the sound from another video", onExtract)
        }
    }
}

@Composable
private fun MenuRow(glyph: Glyph, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(46.dp).clip(RoundedCornerShape(13.dp)).background(ChipBg), contentAlignment = Alignment.Center) {
            GlyphIcon(glyph, Modifier.size(22.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = White)
            Text(subtitle, fontSize = 12.sp, color = Muted)
        }
        GlyphIcon(Glyph.RIGHT, Modifier.size(18.dp), color = Muted)
    }
}

@Composable
fun RenameDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelBg,
        title = { Text("Rename project", color = White) },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                colors = bwFieldColors(),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text("Save", color = White) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Muted) } },
    )
}

@Composable
fun bwFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = White,
    unfocusedBorderColor = Color(0xFF3A3A3A),
    cursorColor = White,
    focusedTextColor = White,
    unfocusedTextColor = White,
    focusedPlaceholderColor = Muted,
    unfocusedPlaceholderColor = Muted,
)

@Suppress("unused")
private val keep = CompositionFactory
