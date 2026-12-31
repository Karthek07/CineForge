package com.cineforge.app.ui

import com.cineforge.app.safeIn
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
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
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.Selection
import com.cineforge.app.audio.Waveform
import com.cineforge.app.model.AudioClip
import com.cineforge.app.model.OverlayClip
import com.cineforge.app.model.Project
import com.cineforge.app.model.TimelineOps
import com.cineforge.app.model.Transition
import com.cineforge.app.model.VideoClip
import com.cineforge.app.model.VolPoint
import kotlin.math.abs
import kotlin.math.max
import androidx.compose.ui.graphics.drawscope.translate
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val HEAD_W = 58.dp
private const val RULER = 24f
private const val LANE = 38f
private const val MAIN = 76f
/** An empty row that says what goes there. */
private const val GHOST = 34f
private const val AUDIO = 40f
/** The selected sound's track: room for its volume line. */
private const val AUDIO_BIG = 84f

/** Height (0..1) of [db] on the volume line: 0 dB a third from the top, silence at the bottom. */
private fun lineY(db: Float) = if (db >= 0f) 0.32f * (1f - db / VolPoint.MAX_DB) else 0.32f + 0.62f * (db / VolPoint.MIN_DB)
private fun lineDb(y: Float) = if (y <= 0.32f) VolPoint.MAX_DB * (1f - y / 0.32f) else VolPoint.MIN_DB * (y - 0.32f) / 0.62f

/** One row of the timeline, top to bottom (dp). */
private class Track(val key: String, val label: String, val kind: Int, val n: Int, val top: Float, val h: Float)

private const val OVER = 1
private const val VIDEO = 2
private const val SOUND = 3
private const val EMPTY = 4

private val GHOSTS = listOf("Tap to add music or sound", "Tap to add text", "Tap to add a video or photo on top")

private fun isText(o: OverlayClip) = !o.adjust && (o.clip.uri.contains("/titles/") || o.letters.isNotEmpty())

/** The height the whole timeline of [p] needs, so nothing of it is cut off. */
internal fun timelineBody(p: Project): Float = tracksOf(p, TimelineOps.audioLanes(p), -1).last().let { it.top + it.h } + 6f

private fun tracksOf(p: Project, lanes: Map<String, Int>, big: Int): List<Track> {
    // Sound on top, then text, then pictures over the film, and the film itself always at the bottom.
    val out = ArrayList<Track>(); var y = RULER
    fun ghost(n: Int) { out += Track("g$n", "", EMPTY, n, y, GHOST); y += GHOST }
    for (a in 0..(lanes.values.maxOrNull() ?: -1)) { val h = if (a == big) AUDIO_BIG else AUDIO; out += Track("a$a", "A${a + 1}", SOUND, a, y, h); y += h }
    if (lanes.isEmpty()) ghost(0)
    if (p.overlays.none { isText(it) }) ghost(1)
    for (l in TimelineOps.overlayTracks(p) - 1 downTo 0) {
        val on = p.overlays.filter { it.layer == l }
        out += Track("o$l", if (on.isNotEmpty() && on.all { it.adjust }) "FX" else "V${l + 2}", OVER, l, y, LANE); y += LANE
    }
    if (p.overlays.all { isText(it) }) ghost(2)
    out += Track("v", "V1", VIDEO, 0, y, MAIN)
    return out
}

/** What a finger touched. */
private class Piece(val id: String, val kind: Int, val at: Long, val len: Long, val edge: TimelineOps.Side?)

/** A piece lifted by a long press: where it would land. */
private class Lift(val id: String, val kind: Int, val len: Long, val at: Long, val track: Int, val y: Float, val cut: Long?, val fresh: Boolean)

/**
 * The timeline: any number of tracks around a fixed centre playhead. One canvas draws only what is on
 * screen, so length and zoom don't matter. Scroll to scrub, pinch to zoom, tap to select, drag the white
 * edges to trim (frame by frame, snapping to cuts, beats, markers and the playhead), hold to move.
 */
@Composable
fun Timeline(vm: EditorViewModel, onAddClip: () -> Unit, onAddAudio: () -> Unit, onAddText: () -> Unit, onAddOverlay: () -> Unit, modifier: Modifier) {
    val onAdd by rememberUpdatedState<(Int) -> Unit>({ n -> when { n < 0 || vm.project?.clips.isNullOrEmpty() -> onAddClip(); n == 0 -> onAddAudio(); n == 1 -> onAddText(); else -> onAddOverlay() } })
    val base = vm.project ?: return
    val p = vm.draft ?: base
    val density = LocalDensity.current
    val view = LocalView.current
    val lanes = remember(p.audio) { TimelineOps.audioLanes(p) }
    val big = (vm.selection as? Selection.Audio)?.let { if (vm.picking) null else lanes[it.id] } ?: -1
    val tracks = remember(p.overlays, lanes, big) { tracksOf(p, lanes, big) }
    val total = p.totalMs()
    // Milliseconds under the playhead; follows the player except while a finger is moving things.
    var at by remember { mutableDoubleStateOf(vm.positionMs.toDouble()) }
    var editing by remember { mutableStateOf(false) }
    var lift by remember { mutableStateOf<Lift?>(null) }
    var snapAt by remember { mutableStateOf<Long?>(null) }
    var bubble by remember { mutableStateOf<Pair<Long, String>?>(null) }
    val dp = density.density

    BoxWithConstraints(
        modifier.background(Bg).clipToBounds().pointerInput(Unit) {
            // Two-finger pinch = zoom around the playhead. One finger is left alone.
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } >= 2) {
                        val z = event.calculateZoom()
                        if (z != 1f) vm.tlZoom = (vm.tlZoom * z).coerceIn(0.02f, 24f)
                        event.changes.forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        },
    ) {
        val half = constraints.maxWidth / 2f
        val px = 64f * dp * vm.tlZoom / 1000f
        val nowPx by rememberUpdatedState(px)
        val nowTotal by rememberUpdatedState(total)
        LaunchedEffect(constraints.maxWidth) { vm.tlFit = {
            val t = max(500L, vm.project?.totalMs() ?: 0L); val here = vm.positionMs.safeIn(0L, t); val h = constraints.maxWidth / dp / 2
            min((h - HEAD_W.value - 10f) / max(1L, here), (h - 14f) / max(1L, t - here)).times(1000f / 64f).coerceIn(0.02f, 24f)
        } }

        val scroll = rememberScrollableState { d ->
            val was = at
            at = (at - d / nowPx).safeIn(0.0, nowTotal.toDouble())
            vm.seek(at.toLong())
            ((was - at) * nowPx).toFloat()
        }
        LaunchedEffect(scroll) {
            var on = false
            snapshotFlow { scroll.isScrollInProgress }.collect { s ->
                if (s && !on) { on = true; vm.pause(); vm.setScrubbing(true) } else if (!s && on) { on = false; vm.setScrubbing(false) }
            }
        }
        // While playing, follow the player's clock, so the timeline glides.
        LaunchedEffect(vm.isPlaying) {
            var drawn = 0L
            while (vm.isPlaying) {
                val t = androidx.compose.runtime.withFrameNanos { it }
                // 60 times a second is smooth; more only takes drawing power away from the video.
                if (scroll.isScrollInProgress || editing || t - drawn < 14_000_000L) continue
                drawn = t
                at = vm.player.currentPosition.toDouble().safeIn(0.0, nowTotal.toDouble())
            }
        }
        LaunchedEffect(Unit) {
            snapshotFlow { vm.positionMs }.collect { if (!scroll.isScrollInProgress && !vm.isPlaying && !editing) at = it.toDouble() }
        }

        val paint = remember { Paint().apply { isAntiAlias = true } }
        val bodyH = (tracks.last().top + tracks.last().h + 6f).dp
        // More rows than fit: the film (at the bottom) stays in view, or the sound being worked on.
        val rows = androidx.compose.foundation.rememberScrollState(Int.MAX_VALUE)
        LaunchedEffect(bodyH, big, constraints.maxHeight) {
            androidx.compose.runtime.withFrameNanos { }
            val t = tracks.firstOrNull { it.kind == SOUND && it.n == big }
            rows.animateScrollTo(if (t != null) ((t.top - RULER) * dp).toInt() else rows.maxValue)
        }
        Column(Modifier.fillMaxHeight().verticalScroll(rows)) {
            Box(Modifier.fillMaxWidth().height(bodyH)) {
                val state = rememberUpdatedState(Touch(vm, p, tracks, lanes, half, px, dp, { rows.value.toFloat() }))
                Canvas(
                    Modifier.fillMaxSize()
                        .scrollable(scroll, Orientation.Horizontal)
                        .pointerInput(Unit) {
                            touches({ state.value }, { at }, { at = it }, { editing = it }, { lift = it }, { snapAt = it }, { bubble = it }, view, { onAdd(it) })
                        },
                ) {
                    val c = Drawer(this, vm, p, tracks, lanes, paint, half, px, dp, at)
                    c.pieces(lift)
                    c.cuts(total)
                    if (p.clips.isEmpty()) c.empty()
                    // The ruler stays at the top when the rows are scrolled.
                    translate(0f, rows.value.toFloat()) { drawRect(Bg, Offset.Zero, Size(size.width, RULER * dp)); c.ruler(total); c.markers() }
                    lift?.let { c.lifted(it) }
                    snapAt?.let { c.snapLine(it) }
                    bubble?.let { translate(0f, rows.value.toFloat()) { c.bubble(it.first, it.second) } }
                }
                Heads(vm, base, tracks, Modifier.align(Alignment.TopStart)) { onAdd(it) }
            }
        }

        // Rows scrolled up pass behind the ruler, their icons too.
        Box(Modifier.align(Alignment.TopStart).size(HEAD_W, RULER.dp).background(Bg))
        // Fixed centre playhead
        Box(Modifier.align(Alignment.TopCenter).padding(top = 16.dp).width(2.dp).fillMaxHeight().background(White))
        Box(Modifier.align(Alignment.TopCenter).padding(top = 12.dp).size(10.dp).clip(CircleShape).background(White))

    }
}

// ---------------------------------------------------------------- track headers

/**
 * Left column: what each row is for. An empty row's icon (with a +) adds to it; a track's icon opens its choices
 * (add, hide or mute, solo, lock), and shows at a glance when it is off or locked.
 */
@Composable
private fun Heads(vm: EditorViewModel, p: Project, tracks: List<Track>, modifier: Modifier, onAdd: (Int) -> Unit) {
    var menu by remember { mutableStateOf<String?>(null) }
    Box(modifier.width(HEAD_W).fillMaxHeight().padding(top = RULER.dp).background(Color(0xF2000000)))
    Box(modifier.width(HEAD_W).fillMaxHeight()) {
        tracks.forEach { t ->
            val off = t.key in p.trackOff; val lock = t.key in p.trackLock; val solo = t.key in p.trackSolo
            val text = t.kind == EMPTY && t.n == 1 || t.kind == OVER && p.overlays.filter { it.layer == t.n }.let { l -> l.isNotEmpty() && l.all { isText(it) } }
            val icon = when { t.kind == VIDEO -> Glyph.CINEMA; t.kind == SOUND || t.kind == EMPTY && t.n == 0 -> Glyph.MUSIC; text -> Glyph.TITLE; t.label == "FX" -> Glyph.ADJUST; else -> Glyph.LAYERS }
            Column(Modifier.offset(y = t.top.dp).height((t.h - 4f).dp).fillMaxWidth()) {
                Box(
                    Modifier.fillMaxWidth().weight(1f).clickable { when (t.kind) { EMPTY -> onAdd(t.n); VIDEO -> onAdd(-1); else -> menu = t.key } },
                    contentAlignment = Alignment.Center,
                ) {
                    GlyphIcon(icon, Modifier.size(21.dp), color = if (off && t.kind != VIDEO) Dim else White, strokeWidth = 1.9f)
                    val mark = when { t.kind == EMPTY || t.kind == VIDEO -> Glyph.ADD; lock -> Glyph.LOCK; off -> if (t.kind == OVER) Glyph.EYE_OFF else Glyph.MUTE; else -> null }
                    if (mark != null) GlyphIcon(mark, Modifier.align(Alignment.Center).offset(x = 18.dp, y = 7.dp).size(11.dp), strokeWidth = if (mark == Glyph.ADD) 3.4f else 2.6f)
                    else if (solo) Text("S", fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold, color = White, modifier = Modifier.align(Alignment.Center).offset(x = 18.dp, y = 6.dp))
                }
                // The film's own sound: tap to mute.
                if (t.kind == VIDEO) Box(Modifier.fillMaxWidth().height(30.dp).pointerInput(Unit) { detectTapGestures(onLongPress = { menu = "v" }, onTap = { vm.toggleTrackOff("v") }) }, contentAlignment = Alignment.Center) {
                    GlyphIcon(if (off) Glyph.MUTE else Glyph.VOLUME, Modifier.size(20.dp), color = if (off) Dim else White)
                    if (lock) GlyphIcon(Glyph.LOCK, Modifier.offset(x = 18.dp, y = 4.dp).size(11.dp), strokeWidth = 2.6f)
                }
            }
            if (menu == t.key) Box(Modifier.offset(y = t.top.dp)) {
                androidx.compose.material3.DropdownMenu(true, { menu = null }, containerColor = Color(0xFF1C1C1C)) {
                    @Composable
                    fun One(g: Glyph, name: String, f: () -> Unit) = androidx.compose.material3.DropdownMenuItem(
                        text = { Text(name, fontSize = 14.sp, color = White) }, leadingIcon = { GlyphIcon(g, Modifier.size(18.dp)) }, onClick = { menu = null; f() })
                    if (t.kind == SOUND) One(Glyph.ADD, "Add another sound") { onAdd(0) }
                    if (t.kind == OVER) One(Glyph.ADD, if (text) "Add another text" else "Add another video or photo") { onAdd(if (text) 1 else 2) }
                    if (t.kind == OVER) One(if (off) Glyph.EYE else Glyph.EYE_OFF, if (off) "Show" else "Hide") { vm.toggleTrackOff(t.key) }
                    else One(if (off) Glyph.VOLUME else Glyph.MUTE, if (off) "Sound on" else "Mute") { vm.toggleTrackOff(t.key) }
                    One(Glyph.PERSON, if (solo) "Stop solo" else "Solo: only this one") { vm.toggleTrackSolo(t.key) }
                    One(if (lock) Glyph.UNLOCK else Glyph.LOCK, if (lock) "Unlock" else "Lock") { vm.toggleTrackLock(t.key) }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- touch

private class Touch(val vm: EditorViewModel, val p: Project, val tracks: List<Track>, val lanes: Map<String, Int>, val half: Float, val px: Float, val dp: Float, val scrolled: () -> Float) {
    fun x(ms: Long, at: Double) = (half + (ms - at) * px).toFloat()
    fun ms(x: Float, at: Double) = (at + (x - half) / px).toLong()
    fun track(y: Float) = tracks.firstOrNull { y >= it.top * dp && y < (it.top + it.h) * dp }

    fun pieces(t: Track): List<Piece> = when (t.kind) {
        EMPTY -> emptyList()
        VIDEO -> p.clips.mapIndexed { i, c -> Piece(c.id, VIDEO, p.clipStartMs(i), c.lengthMs, null) }
        OVER -> p.overlays.filter { it.layer == t.n }.map { Piece(it.id, OVER, it.offsetMs, it.clip.lengthMs, null) }
        else -> p.audio.filter { lanes[it.id] == t.n }.map { Piece(it.id, SOUND, it.offsetMs, it.lengthMs, null) }
    }

    val chosen: String? get() = (vm.selection as? Selection.Clip)?.id ?: (vm.selection as? Selection.Audio)?.id

    fun hit(o: Offset, at: Double): Piece? {
        val t = track(o.y) ?: return null
        val list = pieces(t)
        // The white handles of the selected piece first; they reach a little outside it.
        if (!vm.picking) list.firstOrNull { it.id == chosen }?.let { h ->
            val a = x(h.at, at); val b = x(h.at + h.len, at); val inside = min(20f * dp, (b - a) / 3f)
            if (o.x > a - 18f * dp && o.x < a + inside) return Piece(h.id, h.kind, h.at, h.len, TimelineOps.Side.LEFT)
            if (o.x < b + 18f * dp && o.x > b - inside) return Piece(h.id, h.kind, h.at, h.len, TimelineOps.Side.RIGHT)
        }
        return list.lastOrNull { o.x >= x(it.at, at) && o.x < max(x(it.at + it.len, at), x(it.at, at) + 10f * dp) }
    }

    private fun row(id: String) = tracks.first { it.kind == SOUND && it.n == (lanes[id] ?: 0) }
    fun lineTop(id: String) = row(id).top * dp
    fun lineH(id: String) = (row(id).h - 4f) * dp

    /** The point of the volume line under the finger (index), −1 = the line itself, null = neither. */
    fun line(a: AudioClip, o: Offset, at: Double): Int? {
        val top = lineTop(a.id); val h = lineH(a.id)
        a.env.indices.filter { a.env[it].t in a.startMs..a.endMs }.map { i -> i to (Offset(x(a.offsetMs + a.env[i].t - a.startMs, at), top + lineY(a.env[i].db) * h) - o).getDistance() }
            .minByOrNull { it.second }?.let { if (it.second < 20f * dp) return it.first }
        val t = ms(o.x, at) - a.offsetMs + a.startMs
        return if (abs(top + lineY(a.dbAt(t)) * h - o.y) < 14f * dp) -1 else null
    }

    /** The cut marker under the finger: "intro", "outro" or a clip id. */
    fun cut(o: Offset, at: Double): String? {
        val t = track(o.y)?.takeIf { it.kind == VIDEO } ?: return null
        if (p.clips.isEmpty() || vm.picking || abs(o.y / dp - t.top - (MAIN - 18f) / 2) > 16f) return null
        val i = p.clips.indexOfFirst { it.id == chosen }
        val near = 14f * dp
        if (i != 0 && abs(o.x - x(0, at) ) < near) return Transition.INTRO
        if (i != p.clips.lastIndex && abs(o.x - x(p.totalMs(), at)) < near) return Transition.OUTRO
        for (k in 1..p.clips.lastIndex) if (k != i && k - 1 != i && !p.clips[k].gap && !p.clips[k - 1].gap && abs(o.x - x(p.clipStartMs(k), at)) < near) return p.clips[k].id
        return null
    }
}

private suspend fun PointerInputScope.touches(
    now: () -> Touch, at: () -> Double, setAt: (Double) -> Unit, setEditing: (Boolean) -> Unit, setLift: (Lift?) -> Unit,
    setSnap: (Long?) -> Unit, setBubble: (Pair<Long, String>?) -> Unit, view: android.view.View, onAdd: (Int) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown()
    val s = now(); val vm = s.vm; val base = s.p
    val hit = s.hit(down.position, at())
    val slop = viewConfiguration.touchSlop
    fun tick() = view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    val reach = (9f * s.dp / s.px).toLong().coerceAtLeast(1L)
    fun points(skip: Set<String>) = TimelineOps.snapPoints(base, skip, at().toLong(), if (vm.beatSnap) vm.beatMarks else emptyList())

    // ---- the volume line of the selected sound: tap the line for a point, drag points, drag one off to remove it
    val sound = if (hit?.kind == SOUND && hit.edge == null && hit.id == s.chosen && !vm.picking) base.audio.firstOrNull { it.id == hit.id } else null
    val grip = sound?.let { s.line(it, down.position, at()) }
    if (sound != null && grip != null && grip >= 0) {
        val h = s.lineH(sound.id); val first = sound.env[grip]; var out = base; var started = false
        while (true) {
            val e = awaitPointerEvent(); val c = e.changes.firstOrNull { it.id == down.id } ?: break
            if (e.changes.count { it.pressed } > 1) { out = base; break }
            if (!c.pressed) break
            val dd = c.position - down.position
            if (!started) { if (dd.getDistance() < slop * 0.6f) continue; started = true; vm.pause(); setEditing(true); tick(); view.parent?.requestDisallowInterceptTouchEvent(true) }
            c.consume()
            val lo = if (grip > 0) sound.env[grip - 1].t + 10 else sound.startMs; val hi = if (grip < sound.env.lastIndex) sound.env[grip + 1].t - 10 else sound.endMs
            val gone = c.position.y < s.lineTop(sound.id) - 26 * s.dp || c.position.y > s.lineTop(sound.id) + h + 26 * s.dp
            var db = lineDb((lineY(first.db) + dd.y / h).coerceIn(0f, 0.94f)).coerceIn(VolPoint.MIN_DB, VolPoint.MAX_DB)
            if (abs(db) < 0.7f) { if (db != 0f) db = 0f }
            val t = if (lo <= hi) (first.t + (dd.x / s.px).toLong()).safeIn(lo, hi) else first.t
            val env = if (gone) sound.env.filterIndexed { i, _ -> i != grip } else sound.env.mapIndexed { i, q -> if (i == grip) VolPoint(t, db) else q }
            out = base.copy(audio = base.audio.map { if (it.id == sound.id) it.copy(env = env) else it })
            vm.draft = out
            setBubble((sound.offsetMs + t - sound.startMs) to if (gone) "remove" else if (db <= VolPoint.MIN_DB + 0.5f) "silent" else "%+.1f dB".format(db))
        }
        setEditing(false); setBubble(null)
        if (started) vm.applyEdit(out)
        vm.draft = null
        return@awaitEachGesture
    }

    // ---- an edge, or the body in slip / slide: starts as soon as the finger moves sideways
    val mode = if (hit?.kind == VIDEO) vm.trimMode else if (hit?.kind == OVER && vm.trimMode == 2 && base.overlay(hit.id)?.clip?.isImage == false) 2 else 0
    val body = hit != null && hit.edge == null && hit.id == s.chosen && !vm.picking && mode >= 2
    if (hit != null && (hit.edge != null || body)) {
        var moved = 0f; var started = false; var lastSnap: Long? = null; var out = base; var real = 0L
        val at0 = at(); val pts = points(setOf(hit.id))
        val left = hit.edge == TimelineOps.Side.LEFT
        val edge = if (left) hit.at else hit.at + hit.len
        while (true) {
            val e = awaitPointerEvent(); val c = e.changes.firstOrNull { it.id == down.id } ?: break
            if (e.changes.count { it.pressed } > 1) { if (started) { vm.draft = null; vm.endTrim(); setAt(at0) }; started = false; break }
            if (!c.pressed) { if (!started) tapped(s, down.position, at(), onAdd); break }
            if (c.isConsumed) break
            val dx = c.position.x - down.position.x; val dy = c.position.y - down.position.y
            if (!started) {
                if (abs(dy) > slop && abs(dy) > abs(dx)) break
                if (abs(dx) < slop * 0.6f) continue
                started = true; moved = dx; vm.pause(); setEditing(true); tick()
                view.parent?.requestDisallowInterceptTouchEvent(true)
            }
            c.consume()
            var d = ((dx - moved) / s.px).toLong()
            var snapped: Long? = null
            if (mode < 2) TimelineOps.snap(listOf(edge + d), pts, reach)?.let { d += it.first; snapped = it.second }
            else if (mode == 3) TimelineOps.snap(listOf(hit.at + d, hit.at + hit.len + d), pts, reach)?.let { d += it.first; snapped = it.second }
            val r = when {
                hit.kind == VIDEO && mode == 1 && hit.edge != null -> {
                    // Rolling an edge moves the cut it belongs to.
                    val k = base.clips.indexOfFirst { it.id == hit.id } + if (left) 0 else 1
                    base.clips.getOrNull(k)?.let { TimelineOps.roll(base, it.id, d) } ?: (base to 0L)
                }
                mode == 2 -> TimelineOps.slip(base, hit.id, d)
                mode == 3 -> TimelineOps.slide(base, hit.id, d)
                hit.kind == VIDEO -> TimelineOps.trimMain(base, hit.id, hit.edge!!, d, vm.gapUri)
                hit.kind == OVER -> TimelineOps.trimOverlay(base, hit.id, hit.edge!!, d)
                else -> TimelineOps.trimAudio(base, hit.id, hit.edge!!, d)
            }
            if (abs(r.second - d) > 40) snapped = null
            if (snapped != lastSnap) { if (snapped != null) tick(); lastSnap = snapped }
            if (r.second == real && out !== base) continue
            out = r.first; real = r.second
            vm.draft = out
            val ripplesLeft = hit.kind == VIDEO && mode == 0 && left && base.magnetic
            // With the magnet on the start of a clip can't move, so everything else does: the finger stays on the edge.
            setAt(if (ripplesLeft) at0 - real else at0)
            setSnap(if (ripplesLeft) null else snapped)
            val f = (real * TimelineOps.fps(base) / 1000f).roundToInt()
            val sign = if (mode == 0 && left) -f else f
            setBubble((if (ripplesLeft) hit.at else if (mode >= 2) at0.toLong() else edge + real) to "${if (sign > 0) "+" else ""}$sign frame${if (abs(sign) == 1) "" else "s"}")
            frames(vm, out, hit, mode, left)
        }
        setEditing(false); setSnap(null); setBubble(null)
        if (started) { vm.endTrim(); vm.applyEdit(out, at().toLong().safeIn(0L, max(0L, out.totalMs() - 1))) }
        vm.draft = null
        return@awaitEachGesture
    }

    // ---- tap, hold to move, or leave it to scrolling
    val held = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        while (true) {
            val e = awaitPointerEvent(); val c = e.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
            if (e.changes.count { it.pressed } > 1 || c.isConsumed) return@withTimeoutOrNull false
            if (!c.pressed) { tapped(s, down.position, at(), onAdd); return@withTimeoutOrNull false }
            if ((c.position - down.position).getDistance() > slop) return@withTimeoutOrNull false
        }
        @Suppress("UNREACHABLE_CODE") false
    }
    if (held != null || hit == null) return@awaitEachGesture
    if (hit.kind == VIDEO && base.findClip(hit.id)?.gap == true) return@awaitEachGesture
    if (TimelineOps.locked(base, s.track(down.position.y)?.key ?: "")) { tick(); return@awaitEachGesture }

    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    view.parent?.requestDisallowInterceptTouchEvent(true)
    vm.pause(); setEditing(true)
    val group = if (vm.picking && hit.id in vm.picked && vm.picked.size > 1) vm.picked else setOf(hit.id)
    val grab = s.ms(down.position.x, at()) - hit.at
    val main = s.tracks.first { it.kind == VIDEO }
    val pts = points(group)
    var pos = down.position; var lastSnap: Long? = null; var res: Lift? = null; var gone = false
    while (true) {
        // Near the edges of the screen the timeline runs along under the finger.
        val e = withTimeoutOrNull(16) { awaitPointerEvent() }
        if (e != null) {
            val c = e.changes.firstOrNull { it.id == down.id }
            if (c == null || e.changes.count { it.pressed } > 1) { gone = true; break }
            pos = c.position; if (c.positionChange() != Offset.Zero) c.consume()
            if (!c.pressed) { c.consume(); break }
        }
        val w = size.width; val zone = 56f * s.dp
        val push = if (pos.x > w - zone) (pos.x - w + zone) / zone else if (pos.x < HEAD_W.toPx() + zone * 0.6f) (pos.x - HEAD_W.toPx() - zone * 0.6f) / zone else 0f
        if (push != 0f) setAt((at() + push.coerceIn(-1f, 1f) * 11f * s.dp / s.px).safeIn(0.0, base.totalMs().toDouble()))
        var t = s.ms(pos.x, at()) - grab
        var snapped: Long? = null
        if (hit.kind != VIDEO || !base.magnetic) TimelineOps.snap(listOf(t, t + hit.len), pts, reach)?.let { t += it.first; snapped = it.second }
        t = t.coerceAtLeast(0L)
        if (snapped != lastSnap) { if (snapped != null) tick(); lastSnap = snapped }
        setSnap(snapped)
        val y = pos.y / s.dp
        val tr = when (hit.kind) {
            OVER -> s.tracks.filter { it.kind == OVER }.let { o -> o.firstOrNull { y >= it.top && y < it.top + it.h }?.n ?: if (y < main.top) o.size else 0 }
            SOUND -> s.tracks.filter { it.kind == SOUND }.let { o -> o.firstOrNull { y >= it.top && y < it.top + it.h }?.n ?: if (o.isNotEmpty() && y >= o.last().top + o.last().h) o.size else 0 }
            else -> 0
        }
        val cut = if (hit.kind == VIDEO && base.magnetic) {
            val k = TimelineOps.dropIndex(base, hit.id, t + hit.len / 2)
            val rest = base.clips.filter { it.id != hit.id }.take(k)
            // Shown where that cut is now, with the lifted clip still in place.
            val i = base.clips.indexOfFirst { it.id == hit.id }
            rest.sumOf { it.lengthMs } + if (k > i) hit.len else 0L
        } else null
        val old = res
        if (old != null && (old.cut != cut || old.track != tr)) tick()
        res = Lift(hit.id, hit.kind, hit.len, t, tr, pos.y, cut, hit.kind != VIDEO && tr >= s.tracks.count { it.kind == hit.kind })
        setLift(res)
        setBubble(t to TimelineOps.timecode(base, t))
    }
    setEditing(false); setLift(null); setSnap(null); setBubble(null)
    val r = res ?: return@awaitEachGesture
    if (gone) return@awaitEachGesture
    var next = base
    if (group.size > 1) {
        // Everything ticked above and below moves by the same amount; main clips keep their order.
        val d = r.at - hit.at
        base.overlays.filter { it.id in group }.sortedBy { if (d > 0) -it.offsetMs else it.offsetMs }.forEach { next = TimelineOps.moveOverlay(next, it.id, it.offsetMs + d, it.layer) }
        base.audio.filter { it.id in group }.sortedBy { if (d > 0) -it.offsetMs else it.offsetMs }.forEach { next = TimelineOps.moveAudio(next, it.id, it.offsetMs + d, s.lanes[it.id] ?: 0) }
        if (hit.kind == VIDEO) vm.note("Clips of the main track move one at a time. Use Copy and Paste to move several.")
    } else next = when (hit.kind) {
        VIDEO -> TimelineOps.moveMain(base, hit.id, r.at, vm.gapUri)
        OVER -> TimelineOps.moveOverlay(base, hit.id, r.at, r.track)
        else -> TimelineOps.moveAudio(base, hit.id, r.at, r.track)
    }
    vm.applyEdit(next, at().toLong().safeIn(0L, max(0L, next.totalMs() - 1)))
}

private fun tapped(s: Touch, o: Offset, at: Double, onAdd: (Int) -> Unit) {
    val vm = s.vm
    if (s.p.clips.isEmpty()) { if (s.track(o.y)?.kind == VIDEO || s.track(o.y)?.kind == EMPTY) onAdd(-1); return }
    val ruler = o.y - s.scrolled() < RULER * s.dp
    if (!ruler) s.track(o.y)?.takeIf { it.kind == EMPTY && !vm.picking }?.let { onAdd(it.n); return }
    if (ruler) {
        // Ruler: a marker close by, or that moment.
        val t = s.ms(o.x, at)
        vm.pause(); vm.seek(s.p.markers.minByOrNull { abs(it - t) }?.takeIf { abs(it - t) * s.px < 14f * s.dp } ?: t)
        return
    }
    s.cut(o, at)?.let { vm.selectCut(it); return }
    val h = s.hit(o, at)
    if (vm.picking) { if (h != null && s.p.findClip(h.id)?.gap != true) vm.pick(h.id); return }
    if (h == null) { vm.clearSelection(); return }
    if (h.edge != null) return
    if (h.kind == SOUND && h.id == s.chosen) {
        // On the volume line: a new point there.
        val a = s.p.audio.first { it.id == h.id }
        when (val g = s.line(a, o, at)) {
            null -> Unit
            -1 -> { val t = (s.ms(o.x, at) - a.offsetMs + a.startMs).safeIn(a.startMs, a.endMs)
                vm.applyEdit(s.p.copy(audio = s.p.audio.map { if (it.id == a.id) it.copy(env = (it.env + VolPoint(t, a.dbAt(t))).sortedBy { q -> q.t }) else it })); return }
            else -> { check(g >= 0); return }
        }
    }
    vm.select(if (h.kind == SOUND) Selection.Audio(h.id) else Selection.Clip(h.id))
}

/** The two pictures that matter for the edit: what the cut leaves and what it enters. */
private fun frames(vm: EditorViewModel, p: Project, h: Piece, mode: Int, left: Boolean) {
    fun first(c: VideoClip?) = c?.let { EditorViewModel.Shot(it, it.startMs + 4) }
    fun last(c: VideoClip?) = c?.let { EditorViewModel.Shot(it, max(it.startMs, it.endMs - (700f / it.fps.coerceAtLeast(5f)).toLong())) }
    if (h.kind == SOUND) return
    if (h.kind == OVER) { val c = p.overlay(h.id)?.clip ?: return; if (p.overlay(h.id)?.adjust != true) vm.showTrim(first(c), last(c), "First", "Last"); return }
    val i = p.clips.indexOfFirst { it.id == h.id }; if (i < 0) return
    val a = p.clips.getOrNull(i - 1); val c = p.clips[i]; val b = p.clips.getOrNull(i + 1)
    when {
        mode == 2 -> vm.showTrim(first(c), last(c), "First", "Last")
        mode == 3 -> vm.showTrim(last(a), first(b), "Before", "After")
        left -> vm.showTrim(last(a), first(c), "Out", "In")
        else -> vm.showTrim(last(c), first(b), "Out", "In")
    }
}

// ---------------------------------------------------------------- drawing

private class Drawer(
    private val d: DrawScope, private val vm: EditorViewModel, private val p: Project, private val tracks: List<Track>, private val lanes: Map<String, Int>,
    private val paint: Paint, private val half: Float, private val px: Float, private val dp: Float, private val at: Double,
) {
    private val w = d.size.width
    private fun x(ms: Long) = (half + (ms - at) * px).toFloat()
    private val main = tracks.first { it.kind == VIDEO }

    private fun text(s: String, x: Float, y: Float, sp: Float, color: Color, bold: Boolean = true, plate: Color? = null, right: Float = Float.MAX_VALUE) {
        paint.textSize = sp * dp; paint.isFakeBoldText = bold; paint.color = android.graphics.Color.argb((color.alpha * 255).toInt(), (color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt())
        var t = s
        val room = right - x
        if (room < 14f * dp) return
        if (paint.measureText(t) > room) { while (t.length > 1 && paint.measureText("$t…") > room) t = t.dropLast(1); if (t.length < 2) return; t += "…" }
        if (plate != null) d.drawRoundRect(plate, Offset(x - 3 * dp, y - sp * dp), Size(paint.measureText(t) + 6 * dp, sp * dp * 1.35f), CornerRadius(3 * dp))
        d.drawIntoCanvas { it.nativeCanvas.drawText(t, x, y, paint) }
    }

    fun ruler(total: Long) = with(d) {
        val fps = TimelineOps.fps(p); val frame = 1000f / fps
        val steps = floatArrayOf(frame, frame * 5, frame * 10, 500f, 1000f, 2000f, 5000f, 10000f, 15000f, 30000f, 60000f, 120000f, 300000f, 600000f)
        val step = steps.firstOrNull { it * px >= 58f * dp } ?: 600000f
        var k = max(0, ((at - half / px) / step).toInt())
        while (k * step <= total) {
            val ms = k * step; val x = (half + (ms - at) * px).toFloat()
            if (x > w) break
            drawLine(Color(0xFF444444), Offset(x, 17f * dp), Offset(x, 22f * dp), 1.4f)
            val lab = if (step < 500f) TimelineOps.timecode(p, (ms + 1).toLong()) else "%d:%02d".format((ms / 60000).toInt(), (ms / 1000).toInt() % 60) + if (step == 500f && k % 2 == 1) ".5" else ""
            text(lab, x + 3 * dp, 11f * dp, 9.5f, Color(0xFF8A8A8A), bold = false)
            for (q in 1..4) { val m = ms + step * q / 5f; if (m <= total) { val xm = (half + (m - at) * px).toFloat(); drawLine(Color(0xFF333333), Offset(xm, 20f * dp), Offset(xm, 22f * dp), 1.2f) } }
            k++
        }
        // Every beat a small tick, every 4th (the bar) brighter.
        vm.beatMarks.forEachIndexed { i, b ->
            val x = x(b); if (x < 0 || x > w) return@forEachIndexed
            val bar = i % 4 == 0
            if (bar || px * 400 > 5 * dp) drawLine(if (bar) White else Color(0xFF777777), Offset(x, (if (bar) 13f else 16f) * dp), Offset(x, 22f * dp), if (bar) 2.5f else 1.5f)
        }
    }

    fun markers() = with(d) {
        for (m in p.markers) {
            val x = x(m); if (x < -9 * dp || x > w + 9 * dp) continue
            drawLine(Color(0x66FFFFFF), Offset(x, 12f * dp), Offset(x, size.height), 1.2f)
            drawPath(Path().apply { moveTo(x - 5 * dp, 1 * dp); lineTo(x + 5 * dp, 1 * dp); lineTo(x + 5 * dp, 9 * dp); lineTo(x, 15 * dp); lineTo(x - 5 * dp, 9 * dp); close() }, White)
        }
    }

    fun empty() = with(d) {
        val r = Rect(half - 90 * dp, main.top * dp, half + 110 * dp, (main.top + MAIN - 8) * dp)
        drawRoundRect(Color(0xFF555555), r.topLeft, r.size, CornerRadius(8 * dp), style = Stroke(1.2f * dp))
        text("+ Add your first clip", half + 10 * dp, (main.top + 34f) * dp, 12f, White)
    }

    fun pieces(lift: Lift?) {
        for (t in tracks) {
            val top = t.top * dp; val h = (t.h - 4f) * dp
            if (t.kind == EMPTY) {
                // Stays put while the film scrolls under the playhead, so its words can always be read.
                d.drawRoundRect(Color(0xFF181818), Offset(HEAD_W.value * dp + 2 * dp, top), Size(w, h), CornerRadius(6 * dp))
                text(GHOSTS[t.n], HEAD_W.value * dp + 14 * dp, top + h / 2 + 4 * dp, 11.5f, Color(0xFF8E8E8E), bold = false)
                continue
            }
            if (t.kind != VIDEO) d.drawRect(Color(0xFF0B0B0B), Offset(max(0f, x(0)), top), Size((min(w, x(p.totalMs())) - max(0f, x(0))).coerceAtLeast(0f), h))
            val dim = t.key in p.trackOff
            when (t.kind) {
                VIDEO -> { var s = 0L; for (c in p.clips) { piece(c.id, s, c.lengthMs, top, h, c, null, null, dim, lift?.id == c.id); s += c.lengthMs } }
                EMPTY -> Unit
                OVER -> p.overlays.forEach { if (it.layer == t.n) piece(it.id, it.offsetMs, it.clip.lengthMs, top, h, it.clip, it, null, dim, lift?.id == it.id) }
                else -> p.audio.forEach { if (lanes[it.id] == t.n) piece(it.id, it.offsetMs, it.lengthMs, top, h, null, null, it, dim, lift?.id == it.id) }
            }
            if (t.key in p.trackLock) d.clipRect(max(0f, x(0)), top, min(w, x(p.totalMs())).coerceAtLeast(0f), top + h) {
                // Locked: fine diagonal lines.
                var k = -h; while (k < w) { drawLine(Color(0x40FFFFFF), Offset(k, top + h), Offset(k + h, top), 1.2f); k += 9 * dp }
            }
        }
    }

    private fun piece(id: String, start: Long, len: Long, top: Float, h: Float, c: VideoClip?, o: OverlayClip?, a: AudioClip?, dim: Boolean, ghost: Boolean) = with(d) {
        val x0 = x(start); val x1 = max(x(start + len) - 1.2f * dp, x0 + 3f * dp)
        if (x1 < -24 * dp || x0 > w + 24 * dp) return@with
        val sel = (vm.selection as? Selection.Clip)?.id == id || (vm.selection as? Selection.Audio)?.id == id
        val tick = vm.picking && id in vm.picked
        // Drawn only as far as it's on screen (plus a little, for the round corners).
        val l = max(x0, -12 * dp); val r = min(x1, w + 12 * dp)
        val shape = Path().apply { addRoundRect(RoundRect(l, top, r, top + h, CornerRadius(6 * dp))) }
        clipPath(shape) {
            when {
                a != null -> audio(a, x0, x1, l, r, top, h)
                c != null && c.gap -> {
                    drawRect(Color(0xFF070707), Offset(l, top), Size(r - l, h))
                    var k = x0 - h; while (k < r) { if (k > l - h) drawLine(Color(0xFF1D1D1D), Offset(k, top + h), Offset(k + h, top), 1.5f); k += 10 * dp }
                }
                o?.adjust == true -> {
                    drawRect(Color(0xFF2B2B2B), Offset(l, top), Size(r - l, h))
                    var k = x0 - h; while (k < r) { if (k > l - h) drawLine(Color(0xFF454545), Offset(k, top + h), Offset(k + h, top), 4f * dp); k += 13 * dp }
                }
                c != null -> picture(c, x0, x1, l, r, top, h, wave = o == null)
            }
            if (dim) drawRect(Color(0xB3000000), Offset(l, top), Size(r - l, h))
            if (ghost) drawRect(Color(0xA6000000), Offset(l, top), Size(r - l, h))
        }
        if (c?.gap == true) { if (sel) drawPath(shape, White, style = Stroke(1.6f * dp)); return@with }
        val from = max(x0, HEAD_W.toPx()) + 8 * dp + if (sel) 10 * dp else 0f
        val to = r - 6 * dp - if (sel) 10 * dp else 0f
        when {
            a != null -> text((if (a.link != null) "⛓ " else "") + a.name, from, top + 11 * dp, 9.5f, White, plate = Color(0x80000000), right = to)
            o != null -> text(
                if (o.adjust) "Adjustment" else (listOf(fmtShort(c!!.lengthMs)) + listOfNotNull(if (o.blend != 0) OverlayClip.BLEND_NAMES[o.blend] else null, if (o.key?.enabled == true) "key" else null, if (o.follow != null) "tracked" else null,
                    if (o.people == 1) "behind people" else null)).joinToString(" · "),
                from, top + h - 5 * dp, 9f, White, plate = Color(0x99000000), right = to)
            else -> {
                text((if (c!!.nest != null) "▣ ${c.name} · " else "") + fmtShort(c.lengthMs), from, top + 12 * dp, 9.5f, White, plate = Color(0x99000000), right = to)
                val tags = listOfNotNull(if (c.speed != 1f) "%.2g×".format(c.speed) else null, if (c.name.endsWith("(reversed)")) "◀◀" else null).joinToString(" ")
                if (tags.isNotEmpty()) text(tags, from, top + 27 * dp, 9f, Bg, plate = White, right = to)
            }
        }
        if (c != null && c.keyframes.any { it.keys.isNotEmpty() }) vm.keyTimesOnTimeline(c, 0L).forEach { t ->
            val q = Offset(x0 + (t.toFloat() / c.lengthMs) * (x1 - x0), top + h - (if (o == null) 24f else 8f) * dp)
            if (q.x > l && q.x < r) { diamond(q, 5.4f * dp, filled = true, color = Bg); diamond(q, 4.2f * dp, filled = true, color = if (sel) White else Color(0xFFBDBDBD)) }
        }
        if (a != null && (sel || a.env.isNotEmpty())) {
            // Volume line.
            fun yy(db: Float) = top + lineY(db) * h
            val path = Path(); val pts = a.env.filter { it.t in a.startMs..a.endMs }
            path.moveTo(l, yy(a.dbAt(a.startMs + ((l - x0) / px).toLong())))
            for (q in pts) { val qx = x0 + (q.t - a.startMs) * px; if (qx > l && qx < r) path.lineTo(qx, yy(q.db)) }
            path.lineTo(r, yy(a.dbAt(a.startMs + ((r - x0) / px).toLong())))
            clipPath(shape) {
                if (sel) drawLine(Color(0x30FFFFFF), Offset(l, yy(0f)), Offset(r, yy(0f)), 1f)
                drawPath(path, Color(0xB3000000), style = Stroke(4 * dp)); drawPath(path, if (sel) White else Color(0xCCFFFFFF), style = Stroke((if (sel) 2f else 1.4f) * dp))
            }
            if (sel) for (q in pts) { val c0 = Offset(x0 + (q.t - a.startMs) * px, yy(q.db)); if (c0.x > l - 8 * dp && c0.x < r + 8 * dp) { drawCircle(Bg, 7.5f * dp, c0); drawCircle(White, 5.5f * dp, c0) } }
        }
        if (sel || tick) drawPath(shape, White, style = Stroke(2 * dp))
        if (sel && !ghost) for (right in listOf(false, true)) {
            // The handles you drag.
            val hx = if (right) x1 - 10 * dp else x0
            if (hx < -12 * dp || hx > w) continue
            drawRoundRect(White, Offset(hx, top), Size(10 * dp, h), CornerRadius(4 * dp))
            drawLine(Bg, Offset(hx + 5 * dp, top + h / 2 - 7 * dp), Offset(hx + 5 * dp, top + h / 2 + 7 * dp), 2 * dp)
        }
        if (vm.picking) {
            val q = Offset(min(max(x0, HEAD_W.toPx()) + 14 * dp, x1 - 4 * dp), top + h / 2)
            drawCircle(if (tick) White else Color(0xB3000000), 9 * dp, q); drawCircle(White, 9 * dp, q, style = Stroke(1.6f * dp))
            if (tick) { drawLine(Bg, q + Offset(-4 * dp, 0f), q + Offset(-1 * dp, 3.4f * dp), 2 * dp); drawLine(Bg, q + Offset(-1 * dp, 3.4f * dp), q + Offset(4.4f * dp, -3.4f * dp), 2 * dp) }
        }
    }

    /** Pictures of the clip; each stays on its own moment while an edge is dragged. */
    private fun picture(c: VideoClip, x0: Float, x1: Float, l: Float, r: Float, top: Float, h: Float, wave: Boolean) = with(d) {
        drawRect(ChipBg, Offset(l, top), Size(r - l, h))
        val waveH = if (wave && !c.isImage && c.hasAudio) 18 * dp else 0f
        val ph = h - waveH
        val fr: List<ImageBitmap>? = vm.thumbs[c.uri]
        if (!fr.isNullOrEmpty()) {
            val tile = 44f * dp
            val srcPx = if (c.isImage) px else px / c.speed           // pixels per source ms
            val zero = if (c.isImage) x0 else x0 - c.startMs * srcPx // where the source starts
            var k = ((l - zero) / tile).toInt() - 1
            while (zero + k * tile < r) {
                val tx = zero + k * tile
                if (tx + tile > l) {
                    val ms = (k + 0.5f) * tile / srcPx
                    val img = if (c.isImage) fr[0] else fr[(ms / c.sourceDurationMs * fr.size).toInt().safeIn(0, fr.lastIndex)]
                    cover(img, tx, top, tile, ph)
                }
                k++
            }
        }
        if (waveH > 0f) {
            drawRect(Color(0xFF141414), Offset(l, top + ph), Size(r - l, waveH))
            val peaks = vm.waves[c.uri]
            if (peaks != null && peaks.isNotEmpty()) {
                val step = 2.6f * dp; var q = max(l, x0); val gain = c.volume.coerceIn(0f, 1f)
                while (q < min(r, x1)) {
                    val ms = c.startMs + (q - x0) / px * c.speed
                    val v = peaks[(ms / 1000f * Waveform.PER_SECOND).toInt().safeIn(0, peaks.lastIndex)] * gain
                    val b = (v * (waveH - 4 * dp)).coerceAtLeast(1f * dp)
                    drawLine(if (gain > 0f) Color(0xFFB4B4B4) else Color(0xFF444444), Offset(q, top + h - 1.5f * dp), Offset(q, top + h - 1.5f * dp - b), 1.5f * dp)
                    q += step
                }
            }
        }
    }

    private fun DrawScope.cover(img: ImageBitmap, x: Float, y: Float, w: Float, h: Float) {
        // Fills the tile, cropping what sticks out.
        val k = max(w / img.width, h / img.height)
        val sw = (w / k).roundToInt().safeIn(1, img.width); val sh = (h / k).roundToInt().safeIn(1, img.height)
        drawImage(img, IntOffset((img.width - sw) / 2, (img.height - sh) / 2), IntSize(sw, sh), IntOffset(x.toInt(), y.toInt()), IntSize(w.toInt() + 1, h.toInt() + 1), filterQuality = FilterQuality.Low)
    }

    private fun audio(a: AudioClip, x0: Float, x1: Float, l: Float, r: Float, top: Float, h: Float) = with(d) {
        val (bg, ink) = when (a.kind) {
            AudioClip.KIND_VOICE -> Color(0xFF3A3A3A) to Color(0xFFE6E6E6)
            AudioClip.KIND_SFX -> Color(0xFF1E1E1E) to Color(0xFF8C8C8C)
            AudioClip.KIND_VIDEO -> Color(0xFF2E2E2E) to Color(0xFFC8C8C8)
            else -> Color(0xFF262626) to Color(0xFFA6A6A6)
        }
        drawRect(bg, Offset(l, top), Size(r - l, h))
        val peaks = vm.waves[a.uri]
        val step = 2.8f * dp; var q = max(l, x0) + 2f
        while (q < min(r, x1)) {
            val ms = a.startMs + (q - x0) / px
            val v = (if (peaks != null && peaks.isNotEmpty()) peaks[(ms / 1000f * Waveform.PER_SECOND).toInt().safeIn(0, peaks.lastIndex)] else 0.12f) *
                (if (a.env.isEmpty()) 1f else Math.pow(10.0, a.dbAt(ms.toLong()) / 20.0).toFloat().coerceAtMost(1.6f))
            val b = (v * a.volume.coerceIn(0f, 1f) * h * 0.82f).safeIn(1.5f * dp, h)
            drawLine(ink, Offset(q, top + (h - b) / 2), Offset(q, top + (h + b) / 2), 1.5f * dp)
            q += step
        }
        if (a.fadeInMs > 0) { val f = a.fadeInMs * px; drawPath(Path().apply { moveTo(x0, top); lineTo(x0 + f, top); lineTo(x0, top + h); close() }, Color(0xA6000000)) }
        if (a.fadeOutMs > 0) { val f = a.fadeOutMs * px; drawPath(Path().apply { moveTo(x1, top); lineTo(x1 - f, top); lineTo(x1, top + h); close() }, Color(0xA6000000)) }
    }

    /** Transition squares on the cuts and at both ends of the film. */
    fun cuts(total: Long) {
        if (p.clips.isEmpty() || vm.picking || vm.draft != null) return
        val i = p.clips.indexOfFirst { (vm.selection as? Selection.Clip)?.id == it.id }
        val cy = (main.top + (MAIN - 18f) / 2) * dp
        fun one(ms: Long, key: String, has: Boolean) = with(d) {
            val cx = x(ms); if (cx < -12 * dp || cx > w + 12 * dp) return@with
            val sel = vm.selection == Selection.Cut(key); val on = has || sel
            val s = 9 * dp; val ink = if (on) Bg else White
            drawRoundRect(if (on) White else Color(0xE6161616), Offset(cx - s, cy - s), Size(2 * s, 2 * s), CornerRadius(4 * dp))
            drawRoundRect(if (sel) Bg else White, Offset(cx - s, cy - s), Size(2 * s, 2 * s), CornerRadius(4 * dp), style = Stroke(1.5f * dp))
            if (has) { val q = 5 * dp
                drawPath(Path().apply { moveTo(cx - q, cy - q); lineTo(cx, cy); lineTo(cx - q, cy + q); close(); moveTo(cx + q, cy - q); lineTo(cx, cy); lineTo(cx + q, cy + q); close() }, ink)
            } else { drawLine(ink, Offset(cx - 4 * dp, cy), Offset(cx + 4 * dp, cy), 1.5f * dp); drawLine(ink, Offset(cx, cy - 4 * dp), Offset(cx, cy + 4 * dp), 1.5f * dp) }
        }
        if (i != 0) one(0L, Transition.INTRO, p.intro != null)
        if (i != p.clips.lastIndex) one(total, Transition.OUTRO, p.outro != null)
        var s = 0L; var last = -1e9f
        p.clips.forEachIndexed { k, c ->
            // Zoomed far out there's no room for all of them: the ones with a transition stay.
            if (k > 0 && k != i && k - 1 != i && !c.gap && !p.clips[k - 1].gap) { val has = p.transitionBefore(c.id) != null; val cx = x(s); if (has || cx - last > 24 * dp) { one(s, c.id, has); last = cx } }
            s += c.lengthMs
        }
    }

    fun lifted(f: Lift) = with(d) {
        val h = (when (f.kind) { VIDEO -> MAIN; OVER -> LANE; else -> AUDIO } - 4f) * dp
        // Where it lands.
        if (f.cut != null) { val cx = x(f.cut); drawLine(White, Offset(cx, main.top * dp - 5 * dp), Offset(cx, (main.top + MAIN) * dp), 3.5f * dp) }
        else {
            val t = tracks.firstOrNull { it.kind == f.kind && it.n == f.track }
            val y = if (t != null) t.top * dp else if (f.kind == OVER) ((tracks.firstOrNull { it.kind == OVER } ?: main).top - 5f) * dp else ((tracks.lastOrNull { it.kind == SOUND }?.let { it.top + it.h } ?: RULER) - 4f) * dp
            val lh = if (t != null) h else 5 * dp
            drawRoundRect(if (t != null) White else White, Offset(x(f.at), y), Size(f.len * px, lh), CornerRadius(6 * dp), style = if (t != null) Stroke(1.6f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5 * dp, 4 * dp))) else androidx.compose.ui.graphics.drawscope.Fill)
            if (f.fresh) text("New track", max(x(f.at), HEAD_W.toPx() + 6 * dp), if (f.kind == OVER) y + 16 * dp else y - 5 * dp, 10f, White, plate = Color(0xCC000000))
        }
        // The piece itself, under the finger.
        val y = f.y - h / 2
        val shift = f.at
        val a = p.audio.firstOrNull { it.id == f.id }; val o = p.overlay(f.id); val c = if (a == null) p.findClip(f.id) else null
        val x0 = x(shift); val x1 = x0 + f.len * px; val l = max(x0, -12 * dp); val r = min(x1, w + 12 * dp)
        if (r <= l) return@with
        val shape = Path().apply { addRoundRect(RoundRect(l, y, r, y + h, CornerRadius(7 * dp))) }
        drawPath(Path().apply { addRoundRect(RoundRect(l - 3 * dp, y - 1 * dp, r + 3 * dp, y + h + 6 * dp, CornerRadius(9 * dp))) }, Color(0x80000000))
        clipPath(shape) {
            if (a != null) audio(a, x0, x1, l, r, y, h) else if (o?.adjust == true) drawRect(Color(0xFF3A3A3A), Offset(l, y), Size(r - l, h)) else if (c != null) picture(c, x0, x1, l, r, y, h, wave = o == null)
        }
        drawPath(shape, White, style = Stroke(2 * dp))
    }

    fun snapLine(ms: Long) = with(d) {
        val cx = x(ms)
        drawLine(White, Offset(cx, 12 * dp), Offset(cx, size.height), 1.6f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4 * dp, 4 * dp)))
    }

    fun bubble(ms: Long, s: String) = with(d) {
        paint.textSize = 11.5f * dp; paint.isFakeBoldText = true
        val bw = paint.measureText(s) + 16 * dp
        val bx = (x(ms) - bw / 2).safeIn(HEAD_W.toPx() + 2 * dp, w - bw - 4 * dp)
        drawRoundRect(White, Offset(bx, 1 * dp), Size(bw, 20 * dp), CornerRadius(10 * dp))
        paint.color = android.graphics.Color.BLACK
        drawIntoCanvas { it.nativeCanvas.drawText(s, bx + 8 * dp, 15 * dp, paint) }
    }
}

@Suppress("unused")
private fun unusedRound(v: Double, d: Dp) = v.roundToLong() + d.value.toLong()
