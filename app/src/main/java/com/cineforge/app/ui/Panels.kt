package com.cineforge.app.ui

import com.cineforge.app.safeIn
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.LutLibrary
import com.cineforge.app.engine.GRADE_CHANNELS
import com.cineforge.app.engine.StabSettings
import com.cineforge.app.engine.GradeParams
import com.cineforge.app.engine.HSL_BANDS
import com.cineforge.app.engine.LOOKS
import com.cineforge.app.engine.Look
import com.cineforge.app.model.AudioClip
import com.cineforge.app.model.Project
import com.cineforge.app.model.VideoClip
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class Tool(val label: String) {
    FILTERS("Filters"), ADJUST("Adjust"), HSL("HSL"), WHEELS("Color wheels"), EFFECTS("Effects"),
    LENS("Lens"), CINEMA("Cinema"), CURVES("Curves"), MASKS("Masks"), PRESETS("Presets"),
    CLIP_TRIM("Trim clip"), CLIP_SPEED("Speed"), CLIP_VOLUME("Clip volume"),
    AUDIO_VOLUME("Volume"), AUDIO_FADE("Fade"), AUDIO_TRIM("Trim audio"), AUDIO_POSITION("Position"),
    VOICE("Voice-over"), TRANSITION("Transition"), TRANSFORM("Transform"), KEYFRAMES("Keyframes"), STABILIZE("Stabilize"), CROP("Crop"),
    FILM("Film looks"), SCOPES("Scopes & compare"), TITLES("Titles"), SCENE("Blend into scene"), DOUBLE("Double exposure"), ATMOSPHERE("Atmosphere"), SKY("Sky replacement"), FILM_MOTION("Film motion"), LOOK_STILL("Look from a movie still"), FREEZE("Freeze frame"), AUTOGRADE("Auto Grade"), MOVIE("Make it a movie"), SHOTS("Shot finder"), REFRAME_AI("Smart reframe"), DENOISE("Night denoise"), RELIGHT("AI relight"), SKIN("Skin & face"), REMOVE("Object removal"), DEPTH("Depth moves"), MULTICAM("Multicam"), TRAILER_SFX("Trailer sounds"), TRAILER("Trailer builder"), PRIMARIES("Pro grade"), OVERLAY("Overlay"), KEY("Green screen"), SHAPE("Shape"), REFRAME("Reframe"), TEMPLATES("Templates"),
    FOCUS("Cinematic focus"),
    RACK("Rack focus"), VERTIGO("Vertigo shot"), BULLET("Bullet time"), MATRIX("Matrix slow-mo"), NIGHT("Day for night"), RAYS("God rays"), LENSES("Hollywood lenses"),
    DIOPTER("Split diopter"), CINEMAGRAPH("Cinemagraph"), TWINS("Clone / twins"), STORM("Lightning storm"), HAZE("Blade Runner haze"), GOLDEN("Golden hour"), LENS_RAIN("Rain on the lens"),
    SHAKE("Camera shake"), FILMGATE("Film gate & burns"), LETTERBOX("Bars slide"), POV("POV looks"), TILT("Tilt-shift miniature"), DESQUEEZE("Anamorphic desqueeze"),
    VFX("Fire, sparks & smoke"), FLARES("Lens flares"), HYPERLAPSE("Hyperlapse"), TRACKED_TITLE("3D titles"), DIALOGUE("Dialogue cleanup"), ROOM("Room & space"), MUSICFIT("Music fit"), MASTER("Cinema mastering"),
    SELFTEST("Effects self-test"), EXPLOSION("Explosions & gunfire"), POWERS("Superpowers"), CAPTIONS("Captions"), SCRIPT("Edit by text"), PLACE("New background"), PHOTO3D("3D photo camera"), MOVIESOUND("Movie sounds"), UPSCALE("AI upscale"), MEMORIES("Memories"),
    AUTOEDIT("Auto-edit"),
    MATCH("Colour match"),
}

class ParamDef(
    val label: String,
    val range: ClosedFloatingPointRange<Float>,
    val default: Float,
    val get: (GradeParams) -> Float,
    val set: (GradeParams, Float) -> GradeParams,
    val fmt: (Float) -> String = ::signedPct,
) {
    /** The keyframe track id of this value (grade channels share the label). */
    val key: String get() = GRADE_CHANNELS.values.firstOrNull { it.label == label }?.id ?: ""
}

fun signedPct(v: Float): String {
    val n = (v * 100).roundToInt()
    return if (n > 0) "+$n" else "$n"
}

fun plainPct(v: Float): String = "${(v * 100).roundToInt()}"

fun fmtTime(ms: Long): String {
    val tenths = (ms / 100).coerceAtLeast(0)
    val s = tenths / 10
    return "%02d:%02d.%d".format(s / 60, s % 60, tenths % 10)
}

fun fmtShort(ms: Long): String = "%.1fs".format(ms / 1000f)

val ADJUST_PARAMS = listOf(
    ParamDef("Exposure", -3f..3f, 0f, { it.exposure }, { p, v -> p.copy(exposure = v) }, { "%+.1f".format(it) }),
    ParamDef("Contrast", -1f..1f, 0f, { it.contrast }, { p, v -> p.copy(contrast = v) }),
    ParamDef("Highlights", -1f..1f, 0f, { it.highlights }, { p, v -> p.copy(highlights = v) }),
    ParamDef("Shadows", -1f..1f, 0f, { it.shadows }, { p, v -> p.copy(shadows = v) }),
    ParamDef("Whites", -1f..1f, 0f, { it.whites }, { p, v -> p.copy(whites = v) }),
    ParamDef("Blacks", -1f..1f, 0f, { it.blacks }, { p, v -> p.copy(blacks = v) }),
    ParamDef("Temp", -1f..1f, 0f, { it.temperature }, { p, v -> p.copy(temperature = v) }),
    ParamDef("Tint", -1f..1f, 0f, { it.tint }, { p, v -> p.copy(tint = v) }),
    ParamDef("Saturation", -1f..1f, 0f, { it.saturation }, { p, v -> p.copy(saturation = v) }),
    ParamDef("Vibrance", -1f..1f, 0f, { it.vibrance }, { p, v -> p.copy(vibrance = v) }),
    ParamDef("Clarity", -1f..1f, 0f, { it.clarity }, { p, v -> p.copy(clarity = v) }),
)

val EFFECT_PARAMS = listOf(
    ParamDef("Film grain", 0f..1f, 0f, { it.grain }, { p, v -> p.copy(grain = v) }, ::plainPct),
    ParamDef("Grain size", 0.6f..4f, 1.6f, { it.grainSize }, { p, v -> p.copy(grainSize = v) }, { "%.1f".format(it) }),
    ParamDef("Gate weave", 0f..1f, 0f, { it.weave }, { p, v -> p.copy(weave = v) }, ::plainPct),
    ParamDef("Film flicker", 0f..1f, 0f, { it.flicker }, { p, v -> p.copy(flicker = v) }, ::plainPct),
    ParamDef("Halation", 0f..1f, 0f, { it.halation }, { p, v -> p.copy(halation = v) }, ::plainPct),
    ParamDef("Bloom", 0f..1f, 0f, { it.bloom }, { p, v -> p.copy(bloom = v) }, ::plainPct),
    ParamDef("Anamorphic flare", 0f..1f, 0f, { it.anamorphic }, { p, v -> p.copy(anamorphic = v) }, ::plainPct),
    ParamDef("Flare colour", 0f..1f, 0f, { it.anaTint }, { p, v -> p.copy(anaTint = v) }, { if (it < 0.33f) "Blue" else if (it < 0.66f) "White" else "Amber" }),
    ParamDef("Flare left ↔ right", 0f..1f, 0.25f, { it.flareX }, { p, v -> p.copy(flareX = v) }, ::plainPct),
    ParamDef("Flare up ↕ down", 0f..1f, 0.35f, { it.flareY }, { p, v -> p.copy(flareY = v) }, ::plainPct),
    ParamDef("Night light streaks", 0f..1f, 0f, { it.lightStreaks }, { p, v -> p.copy(lightStreaks = v) }, ::plainPct),
    ParamDef("Pro-Mist", 0f..1f, 0f, { it.mist }, { p, v -> p.copy(mist = v) }, ::plainPct),
    ParamDef("Fade", 0f..1f, 0f, { it.fade }, { p, v -> p.copy(fade = v) }, ::plainPct),
    ParamDef("Vignette", 0f..1f, 0f, { it.vignette }, { p, v -> p.copy(vignette = v) }, ::plainPct),
)

val LENS_PARAMS = listOf(
    ParamDef("Clarity", -1f..1f, 0f, { it.clarity }, { p, v -> p.copy(clarity = v) }),
    ParamDef("Sharpen", 0f..1f, 0f, { it.sharpen }, { p, v -> p.copy(sharpen = v) }, ::plainPct),
    ParamDef("Chromatic", 0f..1f, 0f, { it.chromatic }, { p, v -> p.copy(chromatic = v) }, ::plainPct),
)

/** Keyframe tracks owned by a grading tool (Reset removes them too). */
fun toolKeyIds(tool: Tool): List<String> = when (tool) {
    Tool.ADJUST -> ADJUST_PARAMS.map { it.key }
    Tool.EFFECTS -> EFFECT_PARAMS.map { it.key }
    Tool.LENS -> LENS_PARAMS.map { it.key }
    Tool.HSL -> GRADE_CHANNELS.keys.filter { it.startsWith("hsl") }
    Tool.PRIMARIES -> listOf("shadowHue", "shadowAmt", "midHue", "midAmt", "highHue", "highAmt")
    Tool.WHEELS -> listOf("skinLine", "skinHue", "skinSat", "skinLum")
    Tool.FILTERS -> listOf("lookAmount", "lutAmount")
    Tool.PRESETS -> GRADE_CHANNELS.keys.toList()
    else -> emptyList()
}

/**
 * Reset of a tool: everything it can set goes back to normal, for the selected clip or (nothing selected) the film and
 * all clips, keyframes included. Tools that make things (titles, trailers, auto-edits …) go back to how the film was
 * when the tool was opened ([opened]). Always one undo step, and it says what happened.
 */
fun resetTool(vm: EditorViewModel, tool: Tool, opened: com.cineforge.app.model.Project? = null) {
    val before = vm.project ?: return
    val d = GradeParams()
    fun g(f: (GradeParams) -> GradeParams) = vm.eachGrade(reset = true, f = f)
    fun back() { if (opened != null && opened.id == before.id && opened !== before) vm.revertTo(opened) }
    val o = vm.selectedOverlay
    when (tool) {
        Tool.TRANSFORM, Tool.REFRAME -> vm.resetTransform()
        Tool.CROP -> vm.resetCrop()
        Tool.TEMPLATES -> vm.resetTemplates()
        Tool.PRESETS -> vm.resetAll()
        Tool.OVERLAY -> if (o != null) { vm.updateOverlay(o.id) { it.copy(blend = 0, anim = com.cineforge.app.model.OverlayAnim()) }; vm.selectedOverlay?.let { vm.updateTransform(vm.transformOf(it.clip).copy(opacity = 1f)) } }
        Tool.KEY -> if (o != null) vm.updateOverlay(o.id) { it.copy(key = null) }
        Tool.SHAPE -> if (o != null) vm.updateOverlay(o.id) { it.copy(shape = com.cineforge.app.model.OverlayShape()) }
        Tool.SCENE -> if (o != null) vm.updateOverlay(o.id) { it.copy(people = 0, backdrop = 0f, wrap = 0f, cast = 0f, castLen = -0.35f, castDir = 0.5f) }
        Tool.KEYFRAMES -> vm.selectedClip?.let { c -> vm.lanes(c).map { it.id }.takeIf { it.isNotEmpty() }?.let { vm.clearKeys(*it.toTypedArray()) } }
        // The film look, the phone's own look and an imported .cube file; the Log conversion of the camera stays.
        Tool.FILTERS -> vm.eachGrade(reset = true, dropCube = true) { it.copy(look = 0, lookAmount = 1f, lutId = null, lutAmount = 1f) }
        Tool.ADJUST -> g { ADJUST_PARAMS.fold(it) { acc, def -> def.set(acc, def.default) } }
        Tool.EFFECTS -> g { EFFECT_PARAMS.fold(it) { acc, def -> def.set(acc, def.default) } }
        Tool.LENS -> g { LENS_PARAMS.fold(it) { acc, def -> def.set(acc, def.default) } }
        Tool.HSL -> g { it.copy(hslHue = d.hslHue, hslSat = d.hslSat, hslLum = d.hslLum) }
        Tool.WHEELS -> g { it.copy(lift = d.lift, gamma = d.gamma, gain = d.gain, offset = d.offset, zoneExp = d.zoneExp, zoneSat = d.zoneSat, zoneWarm = d.zoneWarm,
            skinLine = 0f, skinHue = 0f, skinSat = 0f, skinLum = 0f, skinKey = emptyList(), skinRange = d.skinRange, skinPeople = false, curves = d.curves, contrast = 0f, saturation = 0f) }
        Tool.CURVES -> g { it.copy(curves = d.curves) }
        Tool.PRIMARIES -> g { it.copy(shadowHue = d.shadowHue, shadowAmt = 0f, midHue = d.midHue, midAmt = 0f, highHue = d.highHue, highAmt = 0f, printer = d.printer, lumSat = d.lumSat,
            hslHue = d.hslHue, hslSat = d.hslSat, hslLum = d.hslLum) }
        Tool.FILM -> g { it.copy(lutId = null, lutAmount = 1f, grain = 0f, grainSize = d.grainSize, halation = 0f, bloom = 0f, fade = 0f, mist = 0f, weave = 0f, flicker = 0f, lightStreaks = 0f, anamorphic = 0f, bars = 0f) }
        Tool.MASKS -> { g { it.copy(masks = emptyList()) }; vm.selectMask(null) }
        Tool.CINEMA, Tool.LETTERBOX -> g { it.copy(bars = 0f, barsAmt = 1f) }
        Tool.SKY -> g { it.copy(skyType = 0, skyAmt = d.skyAmt, skyRelight = d.skyRelight) }
        Tool.LOOK_STILL -> g { it.copy(lookMatch = null) }
        Tool.RELIGHT -> g { it.copy(relight = 0f, rimLight = 0f, relightAz = d.relightAz, relightEl = d.relightEl, relightWarm = d.relightWarm) }
        Tool.SKIN -> g { it.copy(skinSmooth = 0f, skinEven = 0f) }
        Tool.DEPTH -> g { it.copy(depthFog = 0f, depthBlur = 0f, depthFocus = d.depthFocus, parX = 0f, parY = 0f, dolly = 0f) }
        Tool.RACK -> g { it.copy(rackAx = -1f, rackBx = -1f, rackT = 0f) }
        Tool.VERTIGO -> g { it.copy(vertigo = 0f, vertMax = 0f) }
        Tool.NIGHT -> g { it.copy(night = 0f, nightMoon = 0.6f) }
        Tool.RAYS -> g { it.copy(rays = 0f, rayX = -1f, rayLen = 0.55f, rayWarm = 0.6f) }
        Tool.LENSES -> g { it.copy(lensType = 0, lensAmt = 1f) }
        Tool.DIOPTER -> g { it.copy(diopter = false, diopterAngle = 0f) }
        Tool.STORM -> g { it.copy(storm = 0f, lightning = 0f) }
        Tool.HAZE -> g { it.copy(haze = 0f, neon = 0f, hazeTint = 0f) }
        Tool.LENS_RAIN -> g { it.copy(lensRain = 0f) }
        Tool.SHAKE -> g { it.copy(shake = 0f, shakeType = 0) }
        Tool.FILMGATE -> g { it.copy(filmGate = 0, filmDamage = 0f, filmBurn = 0f) }
        Tool.POV -> g { it.copy(pov = 0, povAmt = 1f) }
        Tool.TILT -> g { it.copy(tilt = 0f, tiltY = 0.55f, tiltWidth = 0.12f) }
        Tool.VFX -> g { it.copy(vfxType = 0, vfx2Type = 0, vfxAmt = 1f, vfx2Amt = 1f) }
        Tool.FLARES -> g { it.copy(anamorphic = 0f, flareType = 0, flareFollow = false) }
        Tool.ATMOSPHERE -> g { it.copy(rain = 0f, snow = 0f, fog = 0f, dust = 0f, embers = 0f, leak = 0f) }
        Tool.GOLDEN -> g { it.copy(relight = 0f, rimLight = 0f, relightAz = d.relightAz, relightEl = d.relightEl, relightWarm = d.relightWarm, temperature = 0f, highAmt = 0f, shadowAmt = 0f,
            bloom = 0f, halation = 0f, rays = 0f, skyType = if (it.skyType == 1) 0 else it.skyType) }
        Tool.FOCUS -> vm.clearCinematicFocus()
        Tool.MATCH -> if (vm.hasMatch) vm.clearMatch() else back()
        Tool.SCOPES -> { vm.endCompare(); vm.pickScope(com.cineforge.app.engine.ScopeMode.OFF); vm.note("Scopes are off."); return }
        Tool.FILM_MOTION -> vm.setFilmMotion(0, false)
        Tool.DENOISE -> vm.setDenoise(vm.selectedClip?.id, 0f)
        Tool.DESQUEEZE -> vm.setSqueeze(1f)
        Tool.MASTER -> if (before.master?.on == true) vm.masterOff()
        Tool.POWERS -> if (vm.powerClipInfo != null) vm.clearPowers() else back()
        Tool.CAPTIONS -> if (vm.captionCount > 0) vm.removeCaptions() else back()
        Tool.MOVIESOUND -> if (vm.filmSounds > 0) vm.removeFilmSounds() else back()
        Tool.PHOTO3D -> if (vm.cam3dClip?.cam3d != null) vm.setCam3D(-1, 0f) else back()
        Tool.MEMORIES -> if (vm.memoryClip?.memories != null) vm.resetMemories() else back()
        Tool.PLACE -> if (vm.placeOverlay != null) vm.updatePlace { com.cineforge.app.model.NewPlace() } else back()
        Tool.CLIP_TRIM -> vm.selectedClip?.let { vm.setClipTrim(it.id, 0L, if (it.isImage) 3000L else it.sourceDurationMs) }
        Tool.CLIP_SPEED -> vm.selectedClip?.let { if (it.hasRamp) vm.setRampPreset(it.id, 0); vm.setClipSpeed(it.id, 1f) }
        Tool.CLIP_VOLUME -> vm.selectedClip?.let { vm.setClipVolume(it.id, 1f) }
        Tool.AUDIO_VOLUME -> vm.selectedAudio?.let { vm.setAudioVolume(it.id, 1f) }
        Tool.AUDIO_FADE -> vm.selectedAudio?.let { vm.setAudioFades(it.id, 0L, 0L) }
        Tool.AUDIO_TRIM -> vm.selectedAudio?.let { vm.setAudioTrim(it.id, 0L, it.sourceDurationMs) }
        Tool.AUDIO_POSITION -> vm.selectedAudio?.let { vm.setAudioOffset(it.id, 0L) }
        Tool.TRANSITION -> vm.selectedCut?.let { vm.setTransition(it, null) }
        Tool.STABILIZE -> vm.selectedClip?.let { c -> c.stab?.let { vm.setStab(c.id, StabSettings(data = it.data, rangeStartMs = it.rangeStartMs, rangeEndMs = it.rangeEndMs)) } }
        Tool.AUTOGRADE -> if (before.autoGenre != null) vm.clearAutoGrade() else back()
        Tool.TITLES, Tool.DOUBLE, Tool.FREEZE, Tool.MOVIE, Tool.SHOTS, Tool.REFRAME_AI, Tool.REMOVE, Tool.BULLET, Tool.MATRIX, Tool.CINEMAGRAPH, Tool.TWINS,
        Tool.HYPERLAPSE, Tool.TRACKED_TITLE, Tool.DIALOGUE, Tool.ROOM, Tool.MUSICFIT, Tool.EXPLOSION, Tool.SCRIPT, Tool.UPSCALE, Tool.AUTOEDIT, Tool.MULTICAM, Tool.TRAILER, Tool.TRAILER_SFX,
        Tool.VOICE, Tool.SELFTEST -> back()
    }
    // Compared without the save time, which every edit changes.
    val now = vm.project ?: return
    vm.note(if (now.copy(updatedAt = 0L) == before.copy(updatedAt = 0L)) "Nothing to reset here." else "Reset. Undo brings it back.")
}

// ---------------------------------------------------------------- shared controls

@Composable
fun panelSliderColors() = SliderDefaults.colors(
    thumbColor = White,
    activeTrackColor = White,
    inactiveTrackColor = Color(0xFF333333),
    activeTickColor = Color.Transparent,
    inactiveTickColor = Color.Transparent,
)

@Composable
fun ValueSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onFinished: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    /** What Reset / double-tap goes back to; null = 0 for centred sliders, else the value when the panel opened. */
    default: Float? = null,
    onChange: (Float) -> Unit,
) {
    val opened = remember(label) { value }
    val def = default ?: if (range.start < 0f && range.endInclusive > 0f) 0f else opened
    val span = (range.endInclusive - range.start).coerceAtLeast(1e-6f)
    val changed = kotlin.math.abs(value - def) > span * 0.002f
    var mine by remember { mutableStateOf(false) }
    if (mine) androidx.compose.runtime.SideEffect { Adjusting.show(label, valueText, (value - range.start) / span) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { if (mine) Adjusting.on = false } }
    val reset = {
        onChange(def.safeIn(range.start, range.endInclusive))
        onFinished?.invoke()
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(
            Modifier.padding(horizontal = 4.dp).height(32.dp)
                .pointerInput(def) { detectTapGestures(onDoubleTap = { reset() }) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, fontSize = 13.sp, color = Muted)
            Spacer(Modifier.weight(1f))
            Text(valueText, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (changed) White else Muted)
            Spacer(Modifier.width(8.dp))
            // Reset just this one (double-tap on the slider does the same).
            ResetOne(changed) { reset() }
            if (trailing != null) {
                Spacer(Modifier.width(6.dp))
                trailing()
            }
        }
        // Double-tap anywhere on the slider resets it (watched before the slider handles the touch).
        var lastTapAt by remember { mutableLongStateOf(0L) }
        var lastTapX by remember { mutableFloatStateOf(-1000f) }
        Slider(
            value = value.safeIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            onValueChangeFinished = onFinished,
            colors = panelSliderColors(),
            modifier = Modifier.pointerInput(def) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val t0 = down.uptimeMillis; val x0 = down.position.x
                    var moved = false
                    try { while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (kotlin.math.abs(ch.position.x - x0) > viewConfiguration.touchSlop && !moved) { moved = true; mine = true; Adjusting.on = true }
                        if (!ch.pressed) {
                            val isTap = !moved && ch.uptimeMillis - t0 < 300
                            if (isTap && t0 - lastTapAt < 350 && kotlin.math.abs(x0 - lastTapX) < 80f) {
                                lastTapAt = 0L
                                // After the slider's own handling of this tap.
                                kotlinx.coroutines.MainScope().launch { reset() }
                            } else if (isTap) { lastTapAt = ch.uptimeMillis; lastTapX = x0 } else lastTapAt = 0L
                            break
                        }
                    } } finally { if (mine) { mine = false; Adjusting.on = false } }
                }
            },
        )
    }
}

@Composable
fun PanelShell(title: String, onReset: (() -> Unit)?, onDone: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    // The bar with the tick stays at the bottom, also when what is above it gets shorter.
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f, fill = false).fillMaxWidth(), content = content)
        Column {
        HorizontalDivider(color = LineColor)
        Row(
            Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onReset != null) {
                Row(
                    Modifier.padding(start = 8.dp).height(36.dp).clip(RoundedCornerShape(18.dp)).background(ChipBg).border(1.dp, Color(0xFF6A6A6A), RoundedCornerShape(18.dp)).clickable(onClick = onReset).padding(horizontal = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ResetIcon(15, White)
                    Spacer(Modifier.width(6.dp))
                    Text("Reset all", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 1)
                }
            } else {
                Spacer(Modifier.width(48.dp))
            }
            Text(title, fontWeight = FontWeight.Bold, color = White, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onDone),
                contentAlignment = Alignment.Center,
            ) { GlyphIcon(Glyph.CHECK, Modifier.size(24.dp), strokeWidth = 2.4f) }
        }
        }
    }
}

/** An arrow turning back round. */
@Composable
internal fun ResetIcon(size: Int, color: Color) {
    Canvas(Modifier.size(size.dp)) {
        val w = 1.8.dp.toPx(); val r = this.size.minDimension / 2 - w; val c = center
        drawArc(color, -60f, 300f, false, androidx.compose.ui.geometry.Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(2 * r, 2 * r), style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round))
        // The arrow head at the top left end of the arc.
        val a = Math.toRadians(240.0); val x = c.x + r * kotlin.math.cos(a).toFloat(); val y = c.y + r * kotlin.math.sin(a).toFloat(); val h = r * 0.75f
        drawLine(color, androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Offset(x - h * 0.15f, y - h), w, androidx.compose.ui.graphics.StrokeCap.Round)
        drawLine(color, androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Offset(x - h, y + h * 0.1f), w, androidx.compose.ui.graphics.StrokeCap.Round)
    }
}

/** Reset of one control: always there, bright when there is something to reset. */
@Composable
internal fun ResetOne(changed: Boolean, onReset: () -> Unit) {
    Box(Modifier.size(30.dp).clip(CircleShape).background(ChipBg).border(1.dp, if (changed) White else Color(0xFF3A3A3A), CircleShape).clickable(onClick = onReset), contentAlignment = Alignment.Center) {
        ResetIcon(14, if (changed) White else Color(0xFF6A6A6A))
    }
}

/** Reset of one row of choices in the look: [f] puts just its values back. */
@Composable
internal fun ResetGrade(vm: EditorViewModel, f: (GradeParams) -> GradeParams) {
    val p = vm.params
    ResetOne(f(p) != p) { vm.eachGrade(reset = true, f = f) }
}

/**
 * "None": the first choice of every section, in the same place everywhere. White when nothing of the section is on;
 * a tap takes the section's effect off again.
 */
@Composable
internal fun NonePill(on: Boolean, onNone: () -> Unit) = Pill("None", on) { if (!on) onNone() }

/** [NonePill] for values of the look: [f] puts just this section's values back (their keyframes go too). */
@Composable
internal fun NoneGrade(vm: EditorViewModel, on: Boolean? = null, f: (GradeParams) -> GradeParams) {
    val p = vm.params
    NonePill(on ?: (f(p) == p)) { vm.eachGrade(reset = true, f = f) }
}

/** What the open tool's "Reset all" does, for a None inside its panel; [changed] = something was done since it opened. */
internal class ToolBack(val changed: Boolean, val back: () -> Unit)
internal val LocalToolBack = androidx.compose.runtime.compositionLocalOf<ToolBack?> { null }

/** [NonePill] of a whole tool: takes off everything it put on. */
@Composable
internal fun NoneTool(on: Boolean? = null) {
    val t = LocalToolBack.current ?: return
    NonePill(on ?: !t.changed) { t.back() }
}

/** Back to the usual choice of a row that always has one (a length, a style). */
@Composable
internal fun ResetWord(changed: Boolean, onReset: () -> Unit) {
    val c = if (changed) White else Color(0xFF6A6A6A)
    Row(Modifier.clip(RoundedCornerShape(10.dp)).background(ChipBg).border(1.dp, if (changed) White else Color(0xFF3A3A3A), RoundedCornerShape(10.dp)).clickable(onClick = onReset).padding(horizontal = 11.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        ResetIcon(12, c); Spacer(Modifier.width(5.dp)); Text("Reset", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = c, maxLines = 1)
    }
}

@Composable
internal fun ResetWordGrade(vm: EditorViewModel, f: (GradeParams) -> GradeParams) { val p = vm.params; ResetWord(f(p) != p) { vm.eachGrade(reset = true, f = f) } }

/** A heading with the reset of what is under it. */
@Composable
internal fun HeadReset(title: String, vm: EditorViewModel, f: (GradeParams) -> GradeParams) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 12.sp, color = Muted, modifier = Modifier.weight(1f)); ResetWordGrade(vm, f)
    }
}

/** CapCut-style: one slider on top, a row of parameter chips below. */
@Composable
fun ParamStrip(vm: EditorViewModel, defs: List<ParamDef>) {
    var sel by remember(defs) { mutableIntStateOf(0) }
    val def = defs[sel]
    val p = vm.params
    Column(Modifier.panelScroll().padding(top = 14.dp, bottom = 12.dp)) {
        ValueSlider(def.label, def.fmt(def.get(p)), def.get(p), def.range, trailing = { KeyControls(vm, def.key) }, default = def.default) {
            vm.update(def.set(vm.params, it))
        }
        Spacer(Modifier.height(4.dp))
        val clip = vm.gradeClip
        LazyRow(contentPadding = PaddingValues(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            item { NoneChip(defs.all { it.get(p) == it.default }) { vm.eachGrade(reset = true) { g -> defs.fold(g) { a, d -> d.set(a, d.default) } } } }
            itemsIndexed(defs) { i, d ->
                val v = d.get(p)
                ParamChip(d.label, d.fmt(v), changed = v != d.default, selected = i == sel, keyed = clip?.track(d.key) != null, onReset = { vm.update(d.set(vm.params, d.default)) }) { sel = i }
            }
        }
    }
}

/** "None" as the first circle of a strip: all of its values back to normal. */
@Composable
internal fun NoneChip(on: Boolean, onNone: () -> Unit) {
    Column(Modifier.width(62.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onNone).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(46.dp).clip(CircleShape).background(if (on) White else ChipBg), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(19.dp)) {
                val c = if (on) Bg else White; val w = 1.8.dp.toPx(); val q = size.minDimension / 2 - w
                drawCircle(c, q, style = androidx.compose.ui.graphics.drawscope.Stroke(w)); val k = q * 0.7f
                drawLine(c, androidx.compose.ui.geometry.Offset(center.x - k, center.y - k), androidx.compose.ui.geometry.Offset(center.x + k, center.y + k), w)
            }
        }
        Spacer(Modifier.height(5.dp))
        Text("None", fontSize = 11.sp, lineHeight = 13.sp, maxLines = 1, color = if (on) White else Muted)
    }
}

@Composable
fun ParamChip(label: String, value: String, changed: Boolean, selected: Boolean, keyed: Boolean = false, onReset: (() -> Unit)? = null, onClick: () -> Unit) {
    Box {
    Column(
        Modifier.width(70.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(46.dp).clip(CircleShape)
                .background(if (selected) ChipSel else ChipBg)
                .border(1.5.dp, if (selected) White else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(value, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (changed) White else Dim)
            if (keyed) {
                Canvas(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(7.dp)) {
                    diamond(center, size.minDimension / 2f, filled = true)
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(label, fontSize = 11.sp, lineHeight = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = if (selected) White else Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
    // Its own reset, on the circle, as soon as it is changed.
    if (changed && onReset != null) Box(Modifier.align(Alignment.TopEnd).size(28.dp).clip(CircleShape).clickable(onClick = onReset), contentAlignment = Alignment.Center) {
        Box(Modifier.size(21.dp).clip(CircleShape).background(White), contentAlignment = Alignment.Center) { ResetIcon(12, Bg) }
    }
    }
}

@Composable
fun Pill(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 12.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        color = if (selected) Bg else White,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (selected) White else ChipBg)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 9.dp),
    )
}

// ---------------------------------------------------------------- grading panels

@Composable
fun FiltersPanel(vm: EditorViewModel, thumb: ImageBitmap?) {
    val p = vm.params
    val lutActive = p.lutId != null || vm.lutName != null
    val none = !lutActive && p.look == 0
    val noFilter = { vm.eachGrade(reset = true, dropCube = true) { it.copy(look = 0, lookAmount = 1f, lutId = null, lutAmount = 1f) } }
    Column(Modifier.panelScroll().padding(top = 10.dp)) {
        // What is on now, and the way back, before anything else.
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            NonePill(none) { noFilter() }
            (LutLibrary.def(p.lutId)?.name ?: vm.lutName)?.let { Pill(it, true) {} }
            if (p.look != 0) LOOKS.firstOrNull { it.id == p.look }?.let { Pill(it.name, true) {} }
        }
        val strength = @Composable { ValueSlider("LUT strength", plainPct(p.lutAmount), p.lutAmount, 0f..1f, trailing = { KeyControls(vm, "lutAmount") }, default = 1f) { vm.update(vm.params.copy(lutAmount = it)) } }
        // One of the owner's LUTs: its slider is under the row, so the row stays where it is while trying them.
        val mine = p.lutId?.let { com.cineforge.app.engine.MyLuts.isMine(it) } == true
        if (lutActive && !mine) strength()
        if (p.look != 0) {
            ValueSlider("Look strength", plainPct(p.lookAmount), p.lookAmount, 0f..1f, trailing = { KeyControls(vm, "lookAmount") }, default = 1f) {
                vm.update(vm.params.copy(lookAmount = it))
            }
        }
        MyLutsSection(vm, thumb, none, noFilter)
        if (mine) strength()
        // Camera Log → Rec.709 (technical input conversion, applied first)
        SectionLabel("Camera Log", "Shot in Log? Convert it to normal colour first.")
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Pill("None", p.inputLut == null) { vm.update(vm.params.copy(inputLut = null)) } }
            items(LutLibrary.LOG_LUTS) { d -> Pill(d.name, p.inputLut == d.id) { vm.update(vm.params.copy(inputLut = d.id)) } }
        }
        LutLibrary.def(p.inputLut)?.let { d ->
            Text(d.note, fontSize = 11.sp, color = Dim, modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp))
        }
        // Real film emulation LUTs (bundled, CC BY-SA 4.0)
        SectionLabel("Real film", "Professional film emulation LUTs — cinema prints, film stocks, slide and B&W.")
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { LutThumbCard(null, "None", thumb, selected = none) { noFilter() } }
            items(LutLibrary.REAL) { d ->
                LutThumbCard(d.id, d.name, thumb, selected = p.lutId == d.id) {
                    vm.eachGrade { it.copy(lutId = d.id, lutAmount = if (it.lutId == null) 1f else it.lutAmount) }
                }
            }
        }
        LutLibrary.REAL.firstOrNull { it.id == p.lutId }?.let { d ->
            Text("${d.group} · ${d.note}", fontSize = 11.sp, color = Dim, modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp))
        }
        Text(
            "Film LUTs: Pat David (film stocks), Juan Melara (cinema prints) — CC BY-SA 4.0, github.com/cyangraphics/clut. Names only identify the stock each approximates.",
            fontSize = 10.sp, color = Dim, modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp),
        )
        // The owner's Shutterstock pack
        SectionLabel("Shutterstock", "Bold creative LUTs — start at 80 %.")
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { LutThumbCard(null, "None", thumb, selected = none) { noFilter() } }
            items(LutLibrary.SHUTTERSTOCK) { d ->
                LutThumbCard(d.id, d.name, thumb, selected = p.lutId == d.id) {
                    vm.eachGrade { it.copy(lutId = d.id, lutAmount = if (it.lutId == null) 0.8f else it.lutAmount) }
                }
            }
        }
        LutLibrary.SHUTTERSTOCK.firstOrNull { it.id == p.lutId }?.let { d ->
            Text(d.note, fontSize = 11.sp, color = Dim, modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp))
        }
        // Film LUTs
        SectionLabel("Film LUTs", null)
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { LutThumbCard(null, "None", thumb, selected = none) { noFilter() } }
            // A .cube that an older version put on this project; new ones go to My LUTs.
            if (vm.lutName != null) item { LutCard(vm.lutName) { vm.removeLut() } }
            items(LutLibrary.FILM_LUTS) { d ->
                LutThumbCard(d.id, d.name, thumb, selected = p.lutId == d.id) {
                    vm.eachGrade { it.copy(lutId = d.id, lutAmount = if (it.lutId == null) 0.7f else it.lutAmount) }
                }
            }
        }
        // The old shader "looks" are superseded by the film LUTs; only shown to remove one.
        if (p.look != 0) {
            SectionLabel("Older look on this clip", null)
            Row(Modifier.padding(horizontal = 12.dp)) {
                Pill("Remove ${LOOKS.firstOrNull { it.id == p.look }?.name ?: "look"}", false) { vm.eachGrade { it.copy(look = 0) } }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SectionLabel(title: String, sub: String?, reset: (@Composable () -> Unit)? = null) {
    Row(Modifier.padding(start = 18.dp, end = 16.dp, top = 14.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
        Text(title, fontSize = 12.sp, color = White, fontWeight = FontWeight.Bold)
        if (sub != null) Text(sub, fontSize = 11.sp, lineHeight = 15.sp, color = Dim, modifier = Modifier.padding(top = 2.dp))
    }
    if (reset != null) { Spacer(Modifier.width(10.dp)); reset() }
    }
}

private fun lookFilter(look: Look): ColorFilter? {
    if (look.id == 0) return null
    val m = ColorMatrix().apply { setToSaturation(look.sat) }
    m.timesAssign(ColorMatrix().apply { setToScale(look.r, look.g, look.b, 1f) })
    return ColorFilter.colorMatrix(m)
}

@Composable
private fun LookCard(look: Look, thumb: ImageBitmap?, selected: Boolean, onClick: () -> Unit) {
    Column(Modifier.width(80.dp).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(66.dp).clip(RoundedCornerShape(10.dp))
                .background(Brush.linearGradient(listOf(Color(look.c1), Color(look.c2))))
                .border(2.dp, if (selected) White else Color.Transparent, RoundedCornerShape(10.dp)),
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb, contentDescription = null, contentScale = ContentScale.Crop,
                    colorFilter = lookFilter(look),
                    modifier = Modifier.fillMaxSize().padding(if (selected) 3.dp else 0.dp).clip(RoundedCornerShape(8.dp)),
                )
            }
        }
        Text(
            look.name, fontSize = 11.sp, minLines = 2, maxLines = 2, lineHeight = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center, overflow = TextOverflow.Ellipsis,
            color = if (selected) White else Muted,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.padding(top = 5.dp),
        )
    }
}

/** The owner's own LUTs: added once from .cube files or .zip packs, then in every project. One tab per pack. */
@Composable
private fun MyLutsSection(vm: EditorViewModel, thumb: ImageBitmap?, none: Boolean, noFilter: () -> Unit) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.addLuts(it) }
    val all = com.cineforge.app.engine.MyLuts.items; val p = vm.params
    val packs = remember(all) { all.map { it.pack }.distinct() }
    val pack = vm.lutPack?.takeIf { it in packs } ?: all.firstOrNull { it.id == p.lutId }?.pack ?: packs.firstOrNull()
    var sure by remember(pack) { mutableStateOf(false) }
    SectionLabel("My LUTs", if (all.isEmpty()) "Add your own: .cube files, or a whole .zip pack at once." else null)
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Pill(vm.lutAdding ?: "+ Add LUTs", vm.lutAdding != null) { if (vm.lutAdding == null) picker.launch(arrayOf("*/*")) } }
        items(packs) { n -> Pill(n, n == pack) { vm.lutPack = n } }
    }
    if (pack == null) return
    val here = remember(all, pack) { all.filter { it.pack == pack } }
    Spacer(Modifier.height(10.dp))
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), state = remember(pack) { androidx.compose.foundation.lazy.LazyListState((here.indexOfFirst { it.id == p.lutId }).coerceAtLeast(0)) }) {
        item { LutThumbCard(null, "None", thumb, selected = none) { noFilter() } }
        items(here) { d ->
            LutThumbCard(d.id, d.name, thumb, selected = p.lutId == d.id) { vm.eachGrade { it.copy(lutId = d.id, lutAmount = if (it.lutId == null) 1f else it.lutAmount) } }
        }
        item {
            Box(Modifier.height(66.dp).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                Pill(if (sure) "Tap again to remove" else "Remove this pack", false) { if (sure) vm.removeLutPack(pack) else sure = true }
            }
        }
    }
}

@Composable
private fun LutCard(name: String?, onClick: () -> Unit) {
    Column(Modifier.width(80.dp).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(66.dp).clip(RoundedCornerShape(10.dp)).background(ChipBg)
                .border(1.dp, if (name != null) White else LineColor, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (name == null) "+ LUT" else "LUT ✓", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = White)
        }
        Text(
            if (name != null) "Remove" else "Import .cube",
            fontSize = 11.sp, maxLines = 1, color = Muted, modifier = Modifier.padding(top = 5.dp),
        )
    }
}

@Composable
fun HslPanel(vm: EditorViewModel) {
    var band by remember { mutableIntStateOf(0) }
    val p = vm.params
    fun setAt(list: List<Float>, v: Float): List<Float> = list.toMutableList().also { it[band] = v }
    Column(Modifier.panelScroll().padding(top = 12.dp)) {
        Row(Modifier.padding(start = 18.dp, bottom = 10.dp)) { NoneGrade(vm) { val d = GradeParams(); it.copy(hslHue = d.hslHue, hslSat = d.hslSat, hslLum = d.hslLum) } }
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            HSL_BANDS.forEachIndexed { i, (_, color) ->
                Box(
                    Modifier.size(30.dp).clip(CircleShape).background(Color(color))
                        .border(2.5.dp, if (band == i) White else Color.Transparent, CircleShape)
                        .clickable { band = i },
                )
            }
        }
        Text(
            HSL_BANDS[band].first, fontSize = 12.sp, color = White, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 20.dp, top = 8.dp),
        )
        ValueSlider("Hue", signedPct(p.hslHue[band]), p.hslHue[band], -1f..1f, trailing = { KeyControls(vm, "hslHue.$band") }) {
            vm.update(vm.params.copy(hslHue = setAt(vm.params.hslHue, it)))
        }
        ValueSlider("Saturation", signedPct(p.hslSat[band]), p.hslSat[band], -1f..1f, trailing = { KeyControls(vm, "hslSat.$band") }) {
            vm.update(vm.params.copy(hslSat = setAt(vm.params.hslSat, it)))
        }
        ValueSlider("Luminance", signedPct(p.hslLum[band]), p.hslLum[band], -1f..1f, trailing = { KeyControls(vm, "hslLum.$band") }) {
            vm.update(vm.params.copy(hslLum = setAt(vm.params.hslLum, it)))
        }
    }
}

@Composable
fun WheelsPanel(vm: EditorViewModel) {
    val p = vm.params
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ColorWheel("Shadows", p.shadowHue, p.shadowAmt) { h, a -> vm.update(vm.params.copy(shadowHue = h, shadowAmt = a)) }
            KeyControls(vm, "shadowAmt", "shadowHue")
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ColorWheel("Midtones", p.midHue, p.midAmt) { h, a -> vm.update(vm.params.copy(midHue = h, midAmt = a)) }
            KeyControls(vm, "midAmt", "midHue")
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ColorWheel("Highlights", p.highHue, p.highAmt) { h, a -> vm.update(vm.params.copy(highHue = h, highAmt = a)) }
            KeyControls(vm, "highAmt", "highHue")
        }
    }
}

@Composable
private fun ColorWheel(label: String, hue: Float, amount: Float, onChange: (Float, Float) -> Unit) {
    val callback by rememberUpdatedState(onChange)
    val currentHue by rememberUpdatedState(hue)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(
            Modifier.size(98.dp).pointerInput(Unit) {
                fun handle(pos: Offset) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val r = min(cx, cy)
                    val dx = pos.x - cx
                    val dy = pos.y - cy
                    val dist = (sqrt(dx * dx + dy * dy) / r).coerceIn(0f, 1f)
                    var a = (atan2(-dy, dx) / (2.0 * PI)).toFloat()
                    if (a < 0f) a += 1f
                    callback(a, dist)
                }
                awaitEachGesture {
                    // A tap moves the puck too, not only a drag.
                    val down = awaitFirstDown()
                    down.consume()
                    handle(down.position)
                    do {
                        val ev = awaitPointerEvent()
                        ev.changes.forEach { ch -> if (ch.pressed) { ch.consume(); handle(ch.position) } }
                    } while (ev.changes.any { it.pressed })
                }
            },
        ) {
            val r = size.minDimension / 2f
            drawCircle(
                brush = Brush.sweepGradient(
                    listOf(Color.Red, Color.Magenta, Color.Blue, Color.Cyan, Color.Green, Color.Yellow, Color.Red), center,
                ),
                radius = r,
            )
            drawCircle(brush = Brush.radialGradient(listOf(Color(0xFF6E6E6E), Color(0x006E6E6E)), center, r), radius = r)
            drawCircle(Color.Black, radius = r, style = Stroke(1.5f))
            val ang = currentHue * 2f * PI.toFloat()
            val puck = Offset(center.x + cos(ang) * amount * r, center.y - sin(ang) * amount * r)
            drawCircle(Color.Black, radius = 8.dp.toPx(), center = puck, style = Stroke(4.dp.toPx()))
            drawCircle(Color.White, radius = 8.dp.toPx(), center = puck, style = Stroke(2.dp.toPx()))
        }
        Text(label, fontSize = 12.sp, color = White, modifier = Modifier.padding(top = 8.dp))
        Text(
            "${(amount * 100).roundToInt()} · reset", fontSize = 11.sp, color = Muted,
            modifier = Modifier.clickable { callback(currentHue, 0f) }.padding(4.dp),
        )
    }
}

@Composable
fun CinemaPanel(vm: EditorViewModel) {
    // 1.33 = 4:3 pillarbox (bars at the sides on a wider frame), the rest are letterboxes.
    val bars = listOf(1.33f to "1.33", 1.85f to "1.85", 2.0f to "2.00", 2.39f to "2.39", 2.76f to "2.76")
    val aspects = listOf(
        Project.ASPECT_16_9, Project.ASPECT_9_16, Project.ASPECT_239, Project.ASPECT_1_1,
        Project.ASPECT_4_3, Project.ASPECT_3_4, Project.ASPECT_4_5,
    )
    Column(Modifier.panelScroll().padding(top = 14.dp, start = 18.dp, end = 18.dp)) {
        Text("Cinema bars", fontSize = 13.sp, color = Muted)
        Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoneGrade(vm, vm.params.bars == 0f) { it.copy(bars = 0f, barsAmt = 1f) }
            bars.forEach { (v, l) -> Pill(l, vm.params.bars == v) { vm.update(vm.params.copy(bars = v)) } }
        }
        Text("Movie frame", fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 18.dp))
        Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Original", vm.project?.frameSet == false) { vm.setAspect("") }
            aspects.forEach { a -> Pill(a, vm.project?.let { it.frameSet && it.aspect == a } == true) { vm.setAspect(a) } }
        }
    }
}

// ---------------------------------------------------------------- clip panels

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipTrimPanel(vm: EditorViewModel, c: VideoClip) {
    val max = if (c.isImage) 60_000f else c.sourceDurationMs.toFloat()
    var range by remember(c.id, c.startMs, c.endMs) { mutableStateOf(c.startMs.toFloat()..c.endMs.toFloat()) }
    Column(Modifier.panelScroll().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row {
            Text("In ${fmtTime(range.start.toLong())}", fontSize = 12.sp, color = Muted)
            Spacer(Modifier.weight(1f))
            Text(
                if (c.isImage) "Photo shows ${fmtShort((range.endInclusive - range.start).toLong())}"
                else "Length ${fmtShort(((range.endInclusive - range.start) / c.speed).toLong())}",
                fontSize = 12.sp, color = White, fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.weight(1f))
            Text("Out ${fmtTime(range.endInclusive.toLong())}", fontSize = 12.sp, color = Muted)
        }
        RangeSlider(
            value = range,
            onValueChange = { r -> range = if (c.isImage) 0f..r.endInclusive.coerceAtLeast(300f) else r },
            valueRange = 0f..max,
            onValueChangeFinished = { vm.setClipTrimSnapped(c.id, range.start.toLong(), range.endInclusive.toLong()) },
            colors = panelSliderColors(),
        )
        Text(
            if (c.isImage) "Drag the right handle to set how long the photo stays on screen."
            else "Drag the handles to set where this clip starts and ends.",
            fontSize = 11.sp, color = Muted,
        )
        if (vm.beatMarks.isNotEmpty()) {
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Snap to beat", vm.beatSnap) { vm.beatSnap = !vm.beatSnap }
            }
            if (vm.beatSnap) Text("The cut lands on the nearest beat of the music when you let go.", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
fun ClipSpeedPanel(vm: EditorViewModel, c: VideoClip) {
    var v by remember(c.id, c.speed) { mutableFloatStateOf(c.speed) }
    Column(Modifier.panelScroll().padding(top = 14.dp)) {
        ValueSlider("Speed", "%.2f×".format(v), v, 0.25f..4f, default = 1f, onFinished = { vm.setClipSpeed(c.id, v) }) { v = it }
        Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0.25f, 0.5f, 1f, 1.5f, 2f, 4f).forEach { s ->
                Pill("${if (s % 1f == 0f) s.toInt().toString() else s.toString()}×", v == s) { v = s; vm.setClipSpeed(c.id, s) }
            }
        }
        if (!c.isImage) {
            Text("Speed ramp", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NonePill(!c.hasRamp) { vm.setRampPreset(c.id, 0) }
                Pill("Draw your own", c.rampCurve != null) {
                    if (c.rampCurve == null) {
                        // Start from the preset that is on (resampled to 7 points), else a gentle dip.
                        val from = com.cineforge.app.engine.TransitionPlanner.RAMP_PRESETS.getOrNull(c.rampPreset - 1)?.second
                        val pts = from?.map { it.toFloat() } ?: listOf(1.4f, 1.4f, 0.5f, 0.35f, 0.5f, 1.4f, 1.4f)
                        vm.setRampCurve(c.id, com.cineforge.app.engine.TransitionPlanner.balanced(pts))
                    }
                }
                com.cineforge.app.engine.TransitionPlanner.RAMP_PRESETS.forEachIndexed { i, (name, _) ->
                    Pill(name, c.rampCurve == null && c.rampPreset == i + 1) { vm.setRampPreset(c.id, i + 1) }
                }
            }
            c.rampCurve?.let { pts -> RampGraph(c.id, pts) { vm.setRampCurve(c.id, com.cineforge.app.engine.TransitionPlanner.balanced(it)) } }
            if (c.rampCurve != null) Text(
                "Drag the points up for faster, down for slow motion. The curve is balanced so the clip keeps its length. Slow parts get smooth in-between frames.",
                fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp),
            ) else if (c.rampPreset > 0) Text(
                "Fast → super slow → fast, the clip keeps its length. Slow parts get smooth in-between frames.",
                fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp),
            )
        }
        if (!c.isImage && v < 0.999f) {
            val k = com.cineforge.app.engine.SmoothMotionEffect.factorFor(c.fps, v)
            Row(Modifier.padding(horizontal = 18.dp).padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Smooth slow motion", c.smoothSlowMo) { vm.setSmoothSlowMo(c.id, !c.smoothSlowMo) }
            }
            Text(
                if (k <= 1) "This footage already has enough frames for smooth slow motion at this speed."
                else if (c.smoothSlowMo) "On: the app creates ${k - 1} new frame${if (k > 2) "s" else ""} between each real frame, so it plays fluidly (~${(c.fps * v * k).roundToInt()} fps)."
                else "Off: each frame is shown ${k}× (stutters). Turn on for fluid slow motion.",
                fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp),
            )
        } else {
            Text(
                "Below 1× = slow motion. Pitch is kept natural.",
                fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp),
            )
        }
    }
}

@Composable
fun ClipVolumePanel(vm: EditorViewModel, c: VideoClip) {
    var v by remember(c.id, c.volume) { mutableFloatStateOf(c.volume) }
    Column(Modifier.panelScroll().padding(top = 14.dp, bottom = 12.dp)) {
        ValueSlider("Clip volume", "${(v * 100).roundToInt()}%", v, 0f..1f, default = 1f, onFinished = { vm.setClipVolume(c.id, v) }) { v = it }
        Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Mute clip", v == 0f) { v = 0f; vm.setClipVolume(c.id, 0f) }
            Pill("Mute all clips", false) { vm.setAllClipsVolume(0f) }
            Pill("All 100%", false) { vm.setAllClipsVolume(1f) }
        }
    }
}

// ---------------------------------------------------------------- audio panels

@Composable
fun AudioVolumePanel(vm: EditorViewModel, a: AudioClip) {
    var v by remember(a.id, a.volume) { mutableFloatStateOf(a.volume) }
    Column(Modifier.panelScroll().padding(top = 14.dp, bottom = 12.dp)) {
        ValueSlider("Volume", "${(v * 100).roundToInt()}%", v, 0f..1f, default = 1f, onFinished = { vm.setAudioVolume(a.id, v) }) { v = it }
        Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0.25f, 0.5f, 0.8f, 1f).forEach { s ->
                Pill("${(s * 100).roundToInt()}%", v == s) { v = s; vm.setAudioVolume(a.id, s) }
            }
        }
        Text(
            "Tip: background music usually sits at 20–35% under dialogue.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp),
        )
    }
}

@Composable
fun AudioFadePanel(vm: EditorViewModel, a: AudioClip) {
    val maxFade = (a.lengthMs / 2).coerceIn(500L, 10_000L).toFloat()
    var fi by remember(a.id, a.fadeInMs) { mutableFloatStateOf(a.fadeInMs.toFloat()) }
    var fo by remember(a.id, a.fadeOutMs) { mutableFloatStateOf(a.fadeOutMs.toFloat()) }
    Column(Modifier.panelScroll().padding(top = 12.dp, bottom = 12.dp)) {
        Row(Modifier.padding(start = 18.dp, bottom = 6.dp)) { NonePill(a.fadeInMs == 0L && a.fadeOutMs == 0L) { vm.setAudioFades(a.id, 0L, 0L) } }
        ValueSlider("Fade in", fmtShort(fi.toLong()), fi, 0f..maxFade, default = 0f, onFinished = { vm.setAudioFades(a.id, fi.toLong(), fo.toLong()) }) { fi = it }
        ValueSlider("Fade out", fmtShort(fo.toLong()), fo, 0f..maxFade, default = 0f, onFinished = { vm.setAudioFades(a.id, fi.toLong(), fo.toLong()) }) { fo = it }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioTrimPanel(vm: EditorViewModel, a: AudioClip) {
    var range by remember(a.id, a.startMs, a.endMs) { mutableStateOf(a.startMs.toFloat()..a.endMs.toFloat()) }
    Column(Modifier.panelScroll().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row {
            Text("In ${fmtTime(range.start.toLong())}", fontSize = 12.sp, color = Muted)
            Spacer(Modifier.weight(1f))
            Text("Length ${fmtShort((range.endInclusive - range.start).toLong())}", fontSize = 12.sp, color = White, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text("Out ${fmtTime(range.endInclusive.toLong())}", fontSize = 12.sp, color = Muted)
        }
        RangeSlider(
            value = range,
            onValueChange = { range = it },
            valueRange = 0f..a.sourceDurationMs.toFloat(),
            onValueChangeFinished = { vm.setAudioTrim(a.id, range.start.toLong(), range.endInclusive.toLong()) },
            colors = panelSliderColors(),
        )
        Text("Choose which part of the sound plays.", fontSize = 11.sp, color = Muted)
    }
}

@Composable
fun AudioPositionPanel(vm: EditorViewModel, a: AudioClip) {
    val total = vm.durationMs.coerceAtLeast(1000L).toFloat()
    var off by remember(a.id, a.offsetMs) { mutableFloatStateOf(a.offsetMs.toFloat()) }
    Column(Modifier.panelScroll().padding(top = 14.dp, bottom = 12.dp)) {
        ValueSlider("Starts at", fmtTime(off.toLong()), off, 0f..(total - 300f).coerceAtLeast(1f), default = 0f, onFinished = { vm.setAudioOffset(a.id, off.toLong()) }) { off = it }
        Row(Modifier.padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Start of movie", false) { off = 0f; vm.setAudioOffset(a.id, 0L) }
            Pill("At playhead", false) { off = vm.positionMs.toFloat(); vm.setAudioOffset(a.id, vm.positionMs) }
        }
    }
}

@Composable
fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = White, fontSize = 14.sp)
            Text(subtitle, fontSize = 11.sp, color = Muted)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Bg, checkedTrackColor = White,
                uncheckedThumbColor = Muted, uncheckedTrackColor = ChipBg, uncheckedBorderColor = Color(0xFF3A3A3A),
            ),
        )
    }
}

@Suppress("unused")
private val keepSize = Size.Zero


/** Cinematic focus: AI keeps the subject sharp and blurs the background like a big-sensor lens. */
@Composable
fun FocusPanel(vm: EditorViewModel) {
    val m = vm.focusMask
    var blur by remember(m?.id) { mutableFloatStateOf(m?.let { -it.sharpness } ?: 0.6f) }
    Column(Modifier.panelScroll().padding(top = 10.dp)) {
        Text(
            if (m == null) "Pick what stays in focus. The background melts into lens blur, and in videos the focus follows the subject as it moves."
            else "In focus: ${m.label.let { _ -> com.cineforge.app.engine.MaskType.of(m.type).label }}. Drag to set how strong the background blur is.",
            fontSize = 12.sp, color = Muted, modifier = Modifier.padding(horizontal = 18.dp),
        )
        Row(Modifier.padding(start = 14.dp, top = 12.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NonePill(m == null) { vm.clearCinematicFocus() }
            Pill("Subject", m?.type == com.cineforge.app.engine.MaskType.SUBJECT.id) { vm.cinematicFocus(com.cineforge.app.engine.MaskType.SUBJECT, blur) }
            Pill("People", m?.type == com.cineforge.app.engine.MaskType.PEOPLE.id) { vm.cinematicFocus(com.cineforge.app.engine.MaskType.PEOPLE, blur) }
            Pill("Tap an object", m?.type == com.cineforge.app.engine.MaskType.OBJECT.id) { vm.cinematicFocus(com.cineforge.app.engine.MaskType.OBJECT, blur) }
        }
        if (vm.pickingObject) Text("Tap the object on the picture", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = White, modifier = Modifier.padding(start = 18.dp, top = 10.dp))
        vm.maskAiBusy?.let { Text(it, fontSize = 12.sp, color = White, modifier = Modifier.padding(start = 18.dp, top = 10.dp)) }
        if (m != null) {
            ValueSlider("Background blur", "${(blur * 100).roundToInt()}", blur, 0.05f..1f, onFinished = { vm.setFocusBlur(blur) }) { blur = it }
            Row(Modifier.padding(start = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0.3f to "f/2.8", 0.6f to "f/1.8", 0.9f to "f/1.2").forEach { (v, l) -> Pill(l, kotlin.math.abs(blur - v) < 0.02f) { blur = v; vm.setFocusBlur(v) } }
            }
            if (vm.project?.isPhoto != true) {
                Text(
                    if (vm.hasRack) "Rack focus is set around the playhead. Pick again to move it here." else "Rack focus: move the playhead to where the focus should shift, then pick the second subject.",
                    fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp),
                )
                Row(Modifier.padding(start = 14.dp, top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Rack to People", false) { vm.rackFocus(com.cineforge.app.engine.MaskType.PEOPLE) }
                    Pill("Rack to tapped object", false) { vm.rackFocus(com.cineforge.app.engine.MaskType.OBJECT) }
                    Pill("Rack to subject", false) { vm.rackFocus(com.cineforge.app.engine.MaskType.SUBJECT) }
                }
            }
        }
    }
}


/** Auto-edit: pick a look, a pace and a length; the app builds a new edit on the music's beat. */
@Composable
fun AutoEditPanel(vm: EditorViewModel) {
    val looks = TEMPLATES.filter { it.category == HOLLYWOOD }
    var look by remember { mutableStateOf(looks.firstOrNull()?.name) }
    var pace by remember { mutableIntStateOf(1) }
    var len by remember { mutableIntStateOf(0) }
    Column(Modifier.panelScroll().padding(top = 8.dp, bottom = 12.dp)) {
        Text(
            "Uses your clips and the music track: the best moments (sharp, steady, well lit), cut on the beat, with Hollywood transitions and a look. It makes a new project; this one stays as it is.",
            fontSize = 12.sp, color = Muted, modifier = Modifier.padding(horizontal = 18.dp),
        )
        Text("Look", fontSize = 12.sp, color = White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 18.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            NonePill(look == null) { look = null }
            looks.forEach { t -> Pill(t.name, look == t.name) { look = t.name } }
        }
        Text("Pace", fontSize = 12.sp, color = White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 18.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ResetWord(pace != 1) { pace = 1 }
            listOf("Calm", "Cinematic", "Fast").forEachIndexed { i, n -> Pill(n, pace == i) { pace = i } }
        }
        Text("Length", fontSize = 12.sp, color = White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 18.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ResetWord(len != 0) { len = 0 }
            listOf(0 to "Whole song", 30 to "30 s", 60 to "60 s", 90 to "90 s").forEach { (v, n) -> Pill(n, len == v) { len = v } }
        }
        Spacer(Modifier.height(16.dp))
        val busy = vm.autoBusy
        Box(
            Modifier.padding(horizontal = 18.dp).fillMaxWidth().height(46.dp).clip(RoundedCornerShape(23.dp))
                .background(if (busy != null) ChipBg else White)
                .clickable(enabled = busy == null) { vm.autoEdit(looks.firstOrNull { it.name == look }, pace, len) },
            contentAlignment = Alignment.Center,
        ) { Text(busy ?: "Build my edit", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = if (busy != null) White else Bg) }
    }
}


/** Colour match: one clip is the reference; the others get its colour and exposure. */
@Composable
fun MatchPanel(vm: EditorViewModel) {
    val p = vm.project
    val ref = vm.selectedClip ?: p?.clips?.firstOrNull { vm.playheadInside(it) }
    val idx = p?.clips?.indexOfFirst { it.id == ref?.id } ?: -1
    var amt by remember { mutableFloatStateOf(p?.clips?.firstOrNull { it.match != null }?.matchAmount ?: 1f) }
    Column(Modifier.panelScroll().padding(top = 10.dp)) {
        Text(
            "Makes clips from different cameras (phone, DJI, Blackmagic) look like one: the other clips take the colour, contrast and exposure of the reference clip. Your grade and looks still apply on top.",
            fontSize = 12.sp, color = Muted, modifier = Modifier.padding(horizontal = 18.dp),
        )
        Text(
            if (ref != null) "Reference: clip ${idx + 1} (the selected clip, or the one under the playhead)" else "Select a clip (or put the playhead on it) to use as the reference.",
            fontSize = 12.sp, color = White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 12.dp),
        )
        Row(Modifier.padding(start = 14.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NonePill(!vm.hasMatch) { if (vm.hasMatch) vm.clearMatch() }
            Pill(vm.matchBusy ?: "Match all clips to it", false) { if (ref != null && vm.matchBusy == null) vm.matchAllTo(ref.id) }
        }
        if (vm.hasMatch) {
            ValueSlider("Match strength", "${(amt * 100).roundToInt()}%", amt, 0f..1f, default = 1f, onFinished = { vm.setMatchAmount(amt) }) { amt = it }
        }
    }
}


/**
 * Speed ramp graph: evenly spaced points over the clip, speed on a log scale (0.2×…4×).
 * Drag a point up / down; the change is applied when you let go.
 */
@Composable
private fun RampGraph(clipId: String, committed: List<Float>, onCommit: (List<Float>) -> Unit) {
    var pts by remember(clipId, committed) { mutableStateOf(committed) }
    var active by remember { mutableIntStateOf(-1) }
    val lo = kotlin.math.ln(0.2f); val hi = kotlin.math.ln(4f)
    fun yOf(s: Float, h: Float) = h - (kotlin.math.ln(s.coerceIn(0.2f, 4f)) - lo) / (hi - lo) * h
    fun sOf(y: Float, h: Float) = kotlin.math.exp(lo + (1f - (y / h).coerceIn(0f, 1f)) * (hi - lo))
    val pad = 14f
    Box(Modifier.padding(horizontal = 18.dp).padding(top = 10.dp).fillMaxWidth().height(170.dp)
        .background(Color(0xFF111111), RoundedCornerShape(12.dp))) {
        Canvas(Modifier.fillMaxSize().padding(vertical = 12.dp).pointerInput(clipId, committed) {
            val w = size.width - 2 * pad; val h = size.height.toFloat()
            fun xOf(i: Int) = pad + w * i / (pts.size - 1)
            detectDragGestures(
                onDragStart = { o -> active = pts.indices.minByOrNull { kotlin.math.abs(xOf(it) - o.x) } ?: -1 },
                onDragEnd = { if (active >= 0) onCommit(pts); active = -1 },
                onDragCancel = { active = -1; pts = committed },
            ) { ch, _ ->
                val i = active
                if (i >= 0) {
                    val s = sOf(ch.position.y, h)
                    // Snap near 1× so a flat "normal speed" is easy to hit.
                    pts = pts.toMutableList().also { it[i] = if (kotlin.math.abs(s - 1f) < 0.06f) 1f else s }
                }
            }
        }) {
            val w = size.width - 2 * pad; val h = size.height
            fun xOf(i: Int) = pad + w * i / (pts.size - 1)
            listOf(4f, 2f, 1f, 0.5f, 0.25f).forEach { s ->
                val y = yOf(s, h)
                drawLine(if (s == 1f) Color(0x66FFFFFF) else Color(0x22FFFFFF), Offset(pad, y), Offset(pad + w, y), if (s == 1f) 2f else 1f)
            }
            // Smooth curve exactly as the export plays it.
            val curve = com.cineforge.app.engine.TransitionPlanner.customCurve(pts)
            val path = androidx.compose.ui.graphics.Path()
            val steps = 64
            for (k in 0..steps) {
                val x = k / steps.toFloat()
                val v = curve[(x * curve.size).toInt().safeIn(0, curve.size - 1)].toFloat()
                val px = pad + w * x; val py = yOf(v, h)
                if (k == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, Color.White, style = androidx.compose.ui.graphics.drawscope.Stroke(3f))
            pts.forEachIndexed { i, s ->
                drawCircle(Color.Black, if (i == active) 13f else 10f, Offset(xOf(i), yOf(s, h)))
                drawCircle(Color.White, if (i == active) 13f else 10f, Offset(xOf(i), yOf(s, h)), style = androidx.compose.ui.graphics.drawscope.Stroke(3f))
            }
        }
        Text("4×", fontSize = 9.sp, color = Muted, modifier = Modifier.align(Alignment.TopStart).padding(start = 6.dp, top = 2.dp))
        Text("1×", fontSize = 9.sp, color = Muted, modifier = Modifier.align(Alignment.CenterStart).padding(start = 6.dp))
        Text("0.2×", fontSize = 9.sp, color = Muted, modifier = Modifier.align(Alignment.BottomStart).padding(start = 6.dp, bottom = 2.dp))
        if (active >= 0) Text("%.2f×".format(pts[active]), fontSize = 11.sp, color = White, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopEnd).padding(end = 10.dp, top = 4.dp))
    }
}


/** A motion-picture stock: its print-film colour plus the texture that stock is known for. */
private data class FilmStock(
    val name: String, val note: String, val lut: String?, val grain: Float, val grainSize: Float,
    val halation: Float, val bloom: Float = 0f, val fade: Float = 0f, val mist: Float = 0f,
    val sat: Float = 0f, val contrast: Float = 0f, val weave: Float = 0f, val flicker: Float = 0f,
)

private val FILM_STOCKS = listOf(
    FilmStock("500T Tungsten", "Fast night stock: warm red halation round lights, visible grain.", "pro.500t", 0.055f, 1.8f, 0.13f, bloom = 0.05f),
    FilmStock("250D Daylight", "The all-round daylight stock: natural skin, gentle grain.", "film.k2393", 0.035f, 1.5f, 0.06f, bloom = 0.03f),
    FilmStock("50D Fine", "Slow, ultra-fine daylight stock: crisp, rich, almost no grain.", "film.clean", 0.015f, 1.1f, 0.035f, contrast = 0.05f),
    FilmStock("Print 2383", "The classic cinema print: dense blacks, warm highlights.", "pro.2383", 0.03f, 1.5f, 0.08f, bloom = 0.05f),
    FilmStock("Eterna", "Low-contrast, soft, muted: drama and period films.", "pro.eterna", 0.03f, 1.5f, 0.05f, bloom = 0.04f, fade = 0.04f, mist = 0.06f, sat = -0.05f),
    FilmStock("Bleach bypass", "Silver kept in the print: hard contrast, drained colour.", "cine.bleach", 0.08f, 2.1f, 0.03f, sat = -0.3f, contrast = 0.12f),
    FilmStock("Super 16", "16 mm: big organic grain, halation and a hint of gate weave.", "film.k2383", 0.11f, 2.5f, 0.1f, bloom = 0.04f, weave = 0.3f, flicker = 0.15f),
    FilmStock("Night 800T", "Pushed night stock: glowing lights, deep blue shadows.", "film.night800", 0.07f, 2f, 0.15f, bloom = 0.07f),
    FilmStock("Double-X B&W", "Classic black-and-white negative: punchy and grainy.", "film.trix", 0.08f, 2f, 0f, contrast = 0.08f),
)

/** Film looks: stock emulation, anamorphic streaks, halation and the projection gate, each one tap. */
@Composable
fun FilmLooksPanel(vm: EditorViewModel) {
    val p = vm.params
    fun near(a: Float, b: Float) = kotlin.math.abs(a - b) < 0.004f
    val stock = FILM_STOCKS.firstOrNull { it.lut == p.lutId && near(it.grain, p.grain) }
    Column(Modifier.panelScroll().padding(top = 10.dp, bottom = 16.dp)) {
        Text(
            if (vm.gradeClip != null) "Applies to the selected clip." else "Applies to all clips (select a clip to change only that one).",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 20.dp),
        )
        Text("Film stock", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoneGrade(vm, p.lutId == null && p.grain == 0f) { g -> g.copy(lutId = null, lutAmount = 1f, grain = 0f, halation = 0f, bloom = 0f, fade = 0f, mist = 0f, weave = 0f, flicker = 0f,
                // A stock also sets these two; only its own values are taken back.
                saturation = if (stock != null && g.saturation == stock.sat) 0f else g.saturation, contrast = if (stock != null && g.contrast == stock.contrast) 0f else g.contrast) }
            FILM_STOCKS.forEach { s ->
                Pill(s.name, stock == s) {
                    vm.update(p.copy(lutId = s.lut, lutAmount = 1f, grain = s.grain, grainSize = s.grainSize, halation = s.halation, bloom = s.bloom,
                        fade = s.fade, mist = s.mist, saturation = s.sat, contrast = s.contrast, weave = s.weave, flicker = s.flicker))
                }
            }
        }
        stock?.let { Text(it.note, fontSize = 11.sp, color = White, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp)) }

        Text("Anamorphic streaks", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoneGrade(vm, p.lightStreaks == 0f) { it.copy(lightStreaks = 0f, anaTint = 0f) }
            listOf(Triple("Blue", 0f, 0.6f), Triple("Clean white", 0.5f, 0.45f), Triple("Amber", 1f, 0.55f), Triple("Heavy blue", 0f, 0.95f)).forEach { (n, t, a) ->
                Pill(n, near(p.lightStreaks, a) && near(p.anaTint, t)) { vm.update(p.copy(lightStreaks = a, anaTint = t)) }
            }
        }
        Text("Every bright light throws a horizontal lens streak, like anamorphic cinema lenses. Best on night scenes and practical lights.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp))

        Text("Halation", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoneGrade(vm) { it.copy(halation = 0f) }
            listOf("Subtle" to 0.05f, "Classic" to 0.1f, "Strong" to 0.18f).forEach { (n, a) ->
                Pill(n, near(p.halation, a)) { vm.update(p.copy(halation = a)) }
            }
        }
        Text("The red-orange glow film gets round bright edges and highlights.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp))

        Text("Gate (frame shape)", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoneGrade(vm) { it.copy(bars = 0f) }
            listOf("2.39 Scope" to 2.39f, "2.20 70mm" to 2.2f, "2.00" to 2f, "1.85 Flat" to 1.85f, "1.43 IMAX" to 1.43f, "1.33 Academy" to 1.333f).forEach { (n, a) ->
                Pill(n, near(p.bars, a)) { vm.update(p.copy(bars = a)) }
            }
        }
        Text("Black bars crop the picture to a cinema gate. Taller gates (IMAX, Academy) add bars at the sides.",
            fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp))
    }
}
