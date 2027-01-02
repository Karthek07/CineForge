package com.cineforge.app.ui

import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.Memories
import com.cineforge.app.engine.MemoriesStore
import com.cineforge.app.engine.MemoryDirector
import com.cineforge.app.engine.MemoryItem
import com.cineforge.app.engine.MemoryStyle
import com.cineforge.app.engine.MemScene
import com.cineforge.app.engine.MemSprite
import com.cineforge.app.model.Project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * A moving black and white sketch of a style: the same director that makes the film moves grey cards and a silhouette,
 * so what is seen here is what will happen.
 */
private class Sketch(style: MemoryStyle) {
    val dur = 7f
    private val flight = style == MemoryStyle.EYE
    private val director = MemoryDirector(Memories(style = style.id, front = style.front, seed = 3), 9, 16f / 9f, dur, true, FloatArray(0), 0.76f, 0.43f, 0.2f, 0.14f)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val m = Matrix(); private val path = android.graphics.Path(); private val src = FloatArray(8); private val dst = FloatArray(8)
    private fun grey(v: Float, a: Float = 1f): Int { val g = (v.coerceIn(0f, 1f) * 255).toInt(); return android.graphics.Color.argb((a.coerceIn(0f, 1f) * 255).toInt(), g, g, g) }
    private val tones = floatArrayOf(0.62f, 0.4f, 0.74f, 0.5f, 0.82f, 0.34f, 0.68f, 0.45f, 0.56f)

    /** From the sprite's own space (× 1000) to the picture. */
    private fun place(s: MemSprite, sc: MemScene, w: Float, h: Float): Boolean {
        val cx = cos(s.rx); val sx = sin(s.rx); val cy = cos(s.ry); val sy = sin(s.ry); val cz = cos(s.rz); val sz = sin(s.rz); val ro = sc.roll; val cr = cos(ro); val sr = sin(ro)
        for (i in 0 until 4) {
            val u = if (i == 0 || i == 3) -1f else 1f; val v = if (i < 2) -1f else 1f; val lx = u * s.w / 2f; val ly = v * s.h / 2f
            val x1 = lx * cz - ly * sz; val y1 = lx * sz + ly * cz; val y2 = y1 * cx; val z2 = y1 * sx; val x3 = x1 * cy + z2 * sy; val z3 = -x1 * sy + z2 * cy
            val d = (sc.camD - (s.z + z3) + sc.camZ) / sc.camD; if (d < 0.06f) return false
            val x = s.x + x3 - sc.camX; val y = s.y + y2 - sc.camY
            src[i * 2] = lx * 1000f; src[i * 2 + 1] = ly * 1000f; dst[i * 2] = w / 2f + (x * cr - y * sr) * h / d; dst[i * 2 + 1] = h / 2f + (x * sr + y * cr) * h / d
        }
        return m.setPolyToPoly(src, 0, dst, 0, 4)
    }

    private fun photo(c: android.graphics.Canvas, mem: Int, l: Float, t: Float, r: Float, b: Float, a: Float, dev: Float = 1f) {
        val g = tones[((mem % 9) + 9) % 9]; val w = r - l; val h = b - t; fun tone(v: Float) = grey(0.16f + (v - 0.16f) * dev, a)
        p.style = Paint.Style.FILL; p.color = tone(g); c.drawRect(l, t, r, b, p)
        p.color = tone(min(1f, g + 0.2f)); c.drawCircle(l + w * (0.3f + 0.05f * (mem % 9)), t + h * 0.3f, h * 0.11f, p)
        p.color = tone(g * 0.55f); path.rewind(); path.moveTo(l, b); path.lineTo(l, t + h * 0.66f); path.lineTo(l + w * 0.32f, t + h * (0.4f + 0.02f * (mem % 5))); path.lineTo(l + w * 0.6f, t + h * 0.74f); path.lineTo(l + w * 0.8f, t + h * 0.56f); path.lineTo(r, t + h * 0.7f); path.lineTo(r, b); path.close(); c.drawPath(path, p)
    }

    private fun sprite(c: android.graphics.Canvas, s: MemSprite, sc: MemScene, w: Float, h: Float) {
        if (s.alpha < 0.02f || s.w <= 0f || s.h <= 0f || !place(s, sc, w, h)) return
        val hw = s.w * 500f; val hh = s.h * 500f; val a = s.alpha; c.save(); c.concat(m)
        when (s.kind) {
            MemSprite.POLAROID -> { p.style = Paint.Style.FILL; p.color = grey(0.95f, a); c.drawRect(-hw, -hh, hw, hh, p); val q = hw * 0.88f; photo(c, s.mem, -q, -hh + hw * 0.12f, q, -hh + hw * 0.12f + q * 2f, a, s.dev) }
            MemSprite.FILM -> {
                p.style = Paint.Style.FILL; p.color = grey(0.05f, a); c.drawRect(-hw, -hh, hw, hh, p); photo(c, s.mem, -hw * 0.93f, -hh * 0.72f, hw * 0.93f, hh * 0.72f, a)
                p.color = grey(0.75f, a); for (k in 0 until 5) { val x = -hw + hw * 2f * (k + 0.5f) / 5f; c.drawRect(x - hw * 0.07f, -hh * 0.93f, x + hw * 0.07f, -hh * 0.8f, p); c.drawRect(x - hw * 0.07f, hh * 0.8f, x + hw * 0.07f, hh * 0.93f, p) }
            }
            MemSprite.CRACK -> { p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.color = grey(1f, a * s.cut.coerceIn(0f, 1f) * 0.8f); c.drawLine(-hw, 0f, -hw + 2f * hw * s.dev, 0f, p); p.style = Paint.Style.FILL }
            MemSprite.GLASS, MemSprite.SHARD -> s.poly?.let { v -> path.rewind(); for (k in 0 until 5) { val x = v[k * 2] * hw; val y = v[k * 2 + 1] * hh; if (k == 0) path.moveTo(x, y) else path.lineTo(x, y) }; path.close()
                val shard = android.graphics.Path(path); p.style = Paint.Style.FILL; p.color = if (s.mem == MemSprite.NONE) grey(1f, a * 0.25f) else if (s.mem == MemSprite.HERO) grey(0.3f, a * 0.6f) else grey(tones[((s.mem % 9) + 9) % 9], a); c.drawPath(shard, p); p.style = Paint.Style.STROKE; p.strokeWidth = 9f; p.color = grey(0.95f, a * 0.8f); c.drawPath(shard, p); p.style = Paint.Style.FILL }
            else -> if (s.mem >= 0) { photo(c, s.mem, -hw, -hh, hw, hh, a); if (s.border > 0.002f) { p.style = Paint.Style.STROKE; p.strokeWidth = s.border * 1500f; p.color = grey(s.borderCol, a); c.drawRect(-hw, -hh, hw, hh, p); p.style = Paint.Style.FILL } }
                else if (s.mem == MemSprite.HERO) { p.color = grey(0.3f, a); c.drawRect(-hw, -hh, hw, hh, p); c.translate(0f, 0f); body(c, 0f, 0f, hh * 2f, grey(0.9f, a), hw) }
                else { p.color = grey((s.tr + s.tg + s.tb) / 3f * s.gain, a); c.drawRoundRect(-hw, -hh, hw, hh, s.round * 1000f, s.round * 1000f, p) }
        }
        c.restore()
    }

    /** Head and shoulders in a picture [h] high with its middle at ([cx], [cy]). */
    private fun body(c: android.graphics.Canvas, cx: Float, cy: Float, h: Float, color: Int, clip: Float = Float.MAX_VALUE) {
        p.style = Paint.Style.FILL; p.color = color; val r = h * 0.115f; val w = min(h * 0.27f, clip)
        path.rewind(); path.addOval(cx - r, cy - h * 0.29f, cx + r, cy + h * 0.01f, android.graphics.Path.Direction.CW); path.addRect(cx - r * 0.45f, cy - h * 0.05f, cx + r * 0.45f, cy + h * 0.1f, android.graphics.Path.Direction.CW)
        path.moveTo(cx - w, cy + h * 0.5f); path.lineTo(cx - w, cy + h * 0.24f); path.quadTo(cx - w, cy + h * 0.1f, cx - w * 0.3f, cy + h * 0.065f); path.lineTo(cx + w * 0.3f, cy + h * 0.065f); path.quadTo(cx + w, cy + h * 0.1f, cx + w, cy + h * 0.24f); path.lineTo(cx + w, cy + h * 0.5f); path.close()
        c.drawPath(path, p)
    }

    /** A face, an eye, its iris with the fibres, and the photo in the pupil that fills the card. */
    private fun eye(c: android.graphics.Canvas, w: Float, h: Float, t: Float) {
        val q = (t % dur) / dur; val x = if (q < 0.55f) (q / 0.55f) else if (q < 0.8f) 1f else 1f - (q - 0.8f) / 0.2f; val e = x * x * (3f - 2f * x); val k = Math.pow(150.0, e.toDouble()).toFloat(); val r = h * 0.016f * k; val cx = w * (0.47f + 0.03f * min(1f, e * 3f)); val cy = h * (0.41f + 0.09f * min(1f, e * 3f))
        c.drawColor(grey(0.16f)); c.save(); c.clipRect(0f, 0f, w, h); p.style = Paint.Style.FILL
        fun lid(mx: Float, s: Float, color: Int) { path.rewind(); path.moveTo(mx - 2.5f * s, cy + 0.25f * s); path.quadTo(mx, cy - 2.1f * s, mx + 2.5f * s, cy + 0.1f * s); path.quadTo(mx, cy + 1.9f * s, mx - 2.5f * s, cy + 0.25f * s); path.close(); p.color = color; c.drawPath(path, p) }
        if (k < 40f) { val f = h * 0.3f * k; p.color = grey(0.62f); c.drawOval(cx - f * 0.56f, cy - f * 0.62f, cx + f * 0.8f, cy + f * 1.02f, p); p.color = grey(0.3f); c.drawOval(cx - f * 0.08f, cy + f * 0.62f, cx + f * 0.32f, cy + f * 0.68f, p); val other = cx + 15f * r; lid(other, r, grey(0.92f)); p.color = grey(0.25f); c.drawCircle(other, cy, r, p) }
        lid(cx, r, grey(0.93f)); c.save(); if (r < h * 1.2f) c.clipPath(path); p.color = grey(0.30f); c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = max(0.6f, r * 0.018f); if (r > h * 0.06f) for (i in 0 until 54) { val a = i * 0.11636f; val o = 0.72f + 0.2f * tones[i % 9]; p.color = grey(0.35f + 0.6f * tones[(i * 5) % 9]); c.drawLine(cx + cos(a) * r * 0.4f, cy + sin(a) * r * 0.4f, cx + cos(a + 0.03f) * r * o, cy + sin(a + 0.03f) * r * o, p) }
        p.style = Paint.Style.FILL; val hole = r * 0.42f; p.color = grey(0.02f); c.drawCircle(cx, cy, hole, p)
        if (hole > h * 0.05f) { path.rewind(); path.addCircle(cx, cy, hole, android.graphics.Path.Direction.CW); c.clipPath(path); val z = min(1f, hole * 2f / h); photo(c, if (q < 0.66f) 0 else 4, cx - w * z / 2f, cy - h * z / 2f, cx + w * z / 2f, cy + h * z / 2f, 1f) }
        c.restore(); c.restore()
    }

    fun draw(c: android.graphics.Canvas, w: Float, h: Float, t: Float) {
        if (flight) { eye(c, w, h, t); return }
        val s = director.at(t); c.save(); c.clipRect(0f, 0f, w, h); val z = s.zoom.coerceIn(0.5f, 3f); c.scale(z, z, w / 2f, h / 2f); c.translate(s.dx * h, s.dy * h)
        val light = s.bg == MemScene.SUNSET || s.bg == MemScene.WHITE; val me = w * 0.43f
        p.style = Paint.Style.FILL
        p.color = grey(when (s.bg) { MemScene.SUNSET -> 0.62f; MemScene.NIGHT -> 0.2f; MemScene.DARK -> 0.06f; MemScene.WHITE -> 0.93f; MemScene.ROOM -> 0.1f; MemScene.TABLE -> 0.27f; else -> 0.2f * s.bgGain.coerceIn(0.4f, 1.4f) }); c.drawRect(-w, -h, 2 * w, 2 * h, p)
        if (s.bg == MemScene.SUNSET || s.bg == MemScene.NIGHT) { p.color = grey(0.96f); c.drawCircle(s.sunX * w, s.sunY * h, h * 0.085f, p); p.color = grey(if (light) 0.4f else 0.1f); c.drawRect(-w, h * 0.74f, 2 * w, 2 * h, p) }
        if (s.bg == MemScene.VIDEO && s.person <= 0f) body(c, me, h / 2f, h, grey(0.5f * s.bgGain.coerceIn(0.5f, 1.3f)))
        for (q in s.back) sprite(c, q, s, w, h)
        if (s.person > 0f) {
            if (s.inside > 0.5f) { body(c, me, h / 2f, h, grey(0.2f)); c.save(); c.clipPath(path); photo(c, if (s.inMix > 0.5f) s.inB?.mem ?: 0 else s.inA?.mem ?: 0, 0f, 0f, w, h, 1f); c.restore() }
            else body(c, me, h / 2f, h, grey(if (s.dark > 0.5f) 0.08f else 0.93f, s.person))
        }
        for (q in s.front) sprite(c, q, s, w, h)
        c.restore()
        if (s.flash > 0.02f) c.drawColor(grey(1f, min(0.8f, s.flash * 0.7f))); if (s.black > 0.01f) c.drawColor(grey(0f, s.black))
    }
}

@Composable
private fun MemorySketch(style: MemoryStyle, modifier: Modifier) {
    val art = remember(style) { Sketch(style) }; var t by remember { mutableFloatStateOf(2.6f) }
    LaunchedEffect(style) { var t0 = -1L; var last = 0L; while (true) withFrameMillis { n -> if (t0 < 0) t0 = n; if (n - last >= 40) { last = n; t = ((n - t0) / 1000f + 2.6f) % art.dur } } }
    Canvas(modifier) { val now = t; drawIntoCanvas { art.draw(it.nativeCanvas, size.width, size.height, now) } }
}

@Composable
private fun StyleCard(style: MemoryStyle, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(if (on) ChipSel else ChipBg).border(1.5.dp, if (on) White else ChipBg, RoundedCornerShape(14.dp)).clickable(onClick = onClick)) {
        MemorySketch(style, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)))
        Text(style.title, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 1, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
    }
}

/** One picked photo or video. */
@Composable
private fun MemoryThumb(item: MemoryItem, tick: Int, on: Boolean, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val img by produceState<ImageBitmap?>(null, item, tick) { if (value == null) value = withContext(Dispatchers.IO) { runCatching { MemoriesStore.book(MemoriesStore.itemFile(ctx, item))?.bytes(0, 1)?.let { b -> android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() } }.getOrNull() } }
    Box(Modifier.size(58.dp).clip(RoundedCornerShape(10.dp)).background(Dim).clickable(onClick = onClick)) {
        img?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        if (!item.image) Box(Modifier.align(Alignment.BottomStart).padding(4.dp).size(16.dp).clip(CircleShape).background(Bg), contentAlignment = Alignment.Center) { GlyphIcon(Glyph.PLAY, Modifier.size(8.dp)) }
        if (on) Box(Modifier.fillMaxSize().border(2.5.dp, White, RoundedCornerShape(10.dp)))
    }
}

/** Memories on the clip at the playhead. */
@Composable
fun MemoriesPanel(vm: EditorViewModel) {
    val c = vm.memoryClip; val m = c?.memories
    var first by remember(c?.id) { mutableIntStateOf(0) }; var sel by remember(c?.id) { mutableIntStateOf(-1) }
    Column(Modifier.panelScroll().padding(top = 8.dp, bottom = 16.dp)) {
        if (c == null) { Small("Put the playhead on a clip of yourself."); return@Column }
        SwipeRow {
            NonePill(m == null) { vm.removeMemories(); sel = -1 }
            Pill(if (m == null) "Choose photos & videos" else "Add more", m == null) { vm.pickMemories = m?.style ?: first }
            if (m != null) {
                Pill("Shuffle", false) { vm.updateMemories(undo = true) { it.copy(seed = it.seed % 997 + 1) } }
                if (!m.look.needsPerson && m.look != MemoryStyle.EYE) Pill("Me in front", m.front) { vm.updateMemories(undo = true) { it.copy(front = !it.front) } }
                if (vm.memoryOffShape(c)) { val full = c.transform.scale > 1.05f || c.transform.y != 0f; Pill("Fill the frame", full) { vm.setMemoryFill(!full) } }
                Pill("On the beat", m.beat) { vm.toggleMemoryBeat() }
            }
        }
        Spacer(Modifier.height(10.dp))
        val now = m?.look ?: MemoryStyle.of(first)
        // The chosen one is always in view.
        val row = rememberScrollState(); val px = with(androidx.compose.ui.platform.LocalDensity.current) { 148.dp.toPx() }
        LaunchedEffect(now) { row.animateScrollTo(((now.ordinal - 0.7f) * px).roundToInt().coerceAtLeast(0)) }
        Row(Modifier.horizontalScroll(row).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { MemoryStyle.entries.forEach { s -> StyleCard(s, now == s, Modifier.width(140.dp)) { if (m == null) first = s.id else if (m.look != s) vm.setMemoryStyle(s.id) } } }
        Small(vm.memoryBusy ?: (if (m?.look == MemoryStyle.EYE) vm.eyeNote(c) else null) ?: now.about + ".", 8)
        if (m == null) { Small("Pick a style, then your photos and videos. This clip is you; they play around you."); return@Column }
        Name("Your memories · ${m.items.size}")
        SwipeRow { m.items.forEachIndexed { i, it -> MemoryThumb(it, vm.memoryTick, sel == i) { sel = if (sel == i) -1 else i } } }
        m.items.getOrNull(sel)?.let { it ->
            Spacer(Modifier.height(8.dp))
            SwipeRow {
                if (!it.image && it.lenMs > 4400) Pill("Other moment", false) { vm.otherMoment(sel) }
                if (sel > 0) Pill("Earlier", false) { vm.moveMemory(sel, -1); sel-- }
                if (sel < m.items.lastIndex) Pill("Later", false) { vm.moveMemory(sel, 1); sel++ }
                Pill("Remove", false) { vm.dropMemory(sel); sel = -1 }
            }
        }
        val fly = m.look == MemoryStyle.EYE
        if (fly) {
            Name("The eye")
            SwipeRow { Memories.EYES.forEachIndexed { i, n -> Pill(n, m.eye == i) { vm.updateMemories(undo = true) { it.copy(eye = i) } } }
                Pill("Fly in at the playhead", false) { val x = vm.memoryMoment(); vm.updateMemories(undo = true) { it.copy(eyeAt = x) } }
                if (m.eyeAt >= 0f) Pill("Soon after the start", false) { vm.updateMemories(undo = true) { it.copy(eyeAt = -1f) } } }
            Small("Left and right as you see them in the picture.")
        } else {
            Name("Behind you")
            SwipeRow { Memories.BACKS.forEachIndexed { i, n -> Pill(n, m.back == i) { vm.updateMemories(undo = true) { it.copy(back = i) } } } }
        }
        @Composable fun s(label: String, v: Float, d: Float, set: (Memories, Float) -> Memories) = ValueSlider(label, "${(v * 100).roundToInt()}", v, 0f..1f, default = d) { x -> vm.updateMemories { set(it, x) } }
        if (m.needsCut && m.look != MemoryStyle.INSIDE && m.look != MemoryStyle.POLAROID) {
            Name("Focus")
            SwipeRow { Memories.FOCUS.forEachIndexed { i, n -> Pill(n, m.focus == i) { vm.updateMemories(undo = true) { it.copy(focus = i) } } } }
            if (m.focus != 0) { Spacer(Modifier.height(8.dp)); s("Softness", m.soft, 0.5f) { a, v -> a.copy(soft = v) } }
            if (m.focus == 3) s("How fast it changes", m.pull, 0.5f) { a, v -> a.copy(pull = v) }
        }
        if (!c.isImage) {
            Name("Freeze")
            SwipeRow { Memories.FREEZE.forEachIndexed { i, n -> Pill(n, m.freeze == i) { vm.updateMemories(undo = true) { it.copy(freeze = i) } } }
                if (m.freeze != 0) Pill("At the playhead", false) { val x = vm.memoryMoment(); vm.updateMemories(undo = true) { it.copy(freezeAt = x) } } }
            if (m.freeze != 0) { Spacer(Modifier.height(8.dp)); ValueSlider(if (m.freeze == 1) "Freezes at" else "Pose from", "%.1f s".format(m.freezeAt * vm.memorySeconds()), m.freezeAt, 0f..1f, default = 0.3f) { x -> vm.updateMemories { it.copy(freezeAt = x) } } }
            Small("Your memories keep playing while you stand still.")
        }
        Spacer(Modifier.height(8.dp))
        s(if (fly) "Time for each memory" else "How many", m.many, 0.6f) { a, v -> a.copy(many = v) }
        if (!fly) s("Size", m.size, 0.5f) { a, v -> a.copy(size = v) }
        s(if (fly) "Speed of the flight" else "Speed", m.speed, 0.5f) { a, v -> a.copy(speed = v) }
        s("Punch", m.punch, 0.6f) { a, v -> a.copy(punch = v) }
        Small("Punch is how strong the flashes, shakes and film dust are.")
    }
}

/** From the home screen: a style, your shot and your memories, and the film is there. */
@Composable
fun MemoriesStart(vm: EditorViewModel, onClose: () -> Unit) {
    var style by remember { mutableIntStateOf(0) }; var me by remember { mutableStateOf<Uri?>(null) }; var mem by remember { mutableStateOf<List<Uri>>(emptyList()) }; var aspect by remember { mutableStateOf("") }
    var picking by remember { mutableIntStateOf(0) }   // 1 = me, 2 = the memories
    val pickMe = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> if (u != null) me = u }
    val pickMem = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Memories.MAX)) { u -> if (u.isNotEmpty()) mem = u }
    val ask = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
    BackHandler(onBack = onClose)
    Box(Modifier.fillMaxSize().background(Bg)) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) { GlyphIcon(Glyph.BACK, Modifier.size(20.dp), strokeWidth = 2.2f) }
                Text("Memories", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = White)
            }
            LazyVerticalGrid(GridCells.Fixed(2), Modifier.weight(1f), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item(span = { GridItemSpan(2) }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PickCard("You", if (me == null) "One video or photo" else "Chosen · change", Glyph.PERSON, me?.let { listOf(it) }.orEmpty(), Modifier.weight(1f)) { picking = 1 }
                        PickCard("Your memories", if (mem.isEmpty()) "Photos and videos" else "${mem.size} chosen · change", Glyph.LAYERS, mem, Modifier.weight(1f)) { picking = 2 }
                    }
                }
                item(span = { GridItemSpan(2) }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pill("Your video's shape", aspect == "") { aspect = "" }; Pill("9:16", aspect == Project.ASPECT_9_16) { aspect = Project.ASPECT_9_16 }; Pill("16:9", aspect == Project.ASPECT_16_9) { aspect = Project.ASPECT_16_9 }; Pill("1:1", aspect == Project.ASPECT_1_1) { aspect = Project.ASPECT_1_1 } }
                }
                item(span = { GridItemSpan(2) }) { Text(MemoryStyle.of(style).about + ".", fontSize = 12.sp, lineHeight = 16.sp, color = Muted) }
                items(MemoryStyle.entries, key = { it.name }) { s -> StyleCard(s, style == s.id, Modifier.fillMaxWidth()) { style = s.id } }
            }
            vm.message?.let { Text(it, fontSize = 12.sp, lineHeight = 16.sp, color = White, modifier = Modifier.padding(horizontal = 18.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(PanelBg).clickable { vm.clearMessage() }.padding(12.dp)) }
            val ready = me != null && mem.isNotEmpty() && vm.busy == null
            Box(Modifier.padding(horizontal = 18.dp, vertical = 12.dp).fillMaxWidth().height(52.dp).clip(RoundedCornerShape(14.dp)).background(if (ready) White else ChipSel).clickable(enabled = vm.busy == null) {
                if (me == null) picking = 1 else if (mem.isEmpty()) picking = 2 else vm.createMemories(me!!, mem, style, aspect)
            }, contentAlignment = Alignment.Center) { Text(vm.busy ?: if (me == null) "Choose your video" else if (mem.isEmpty()) "Choose your memories" else "Make it", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = if (ready) Bg else White) }
        }
    }
    if (picking == 1) GalleryScreen("You", "Use", { picking = 0 }, { u -> picking = 0; me = u.firstOrNull() }, { picking = 0; pickMe.launch(ask) }, most = 1, hint = "The video or photo of you")
    if (picking == 2) GalleryScreen("Your memories", "Use", { picking = 0 }, { u -> picking = 0; mem = u }, { picking = 0; pickMem.launch(ask) }, most = Memories.MAX, hint = "Photos and videos, up to ${Memories.MAX}")
}

@Composable
private fun PickCard(title: String, sub: String, glyph: Glyph, uris: List<Uri>, modifier: Modifier, onClick: () -> Unit) {
    val ctx = LocalContext.current
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(PanelBg).border(1.dp, if (uris.isEmpty()) LineColor else White, RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(12.dp)) {
        Row(Modifier.height(44.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (uris.isEmpty()) Box(Modifier.size(40.dp).clip(CircleShape).background(ChipBg), contentAlignment = Alignment.Center) { GlyphIcon(glyph, Modifier.size(19.dp)) }
            else uris.take(3).forEach { u ->
                val img by produceState<ImageBitmap?>(null, u) { value = withContext(Dispatchers.IO) { runCatching { com.cineforge.app.model.MediaLibrary.thumbnail(ctx, u) }.getOrNull() } }
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(Dim)) { img?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) } }
            }
        }
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 1, modifier = Modifier.padding(top = 8.dp))
        Text(sub, fontSize = 11.sp, color = Muted, maxLines = 1)
    }
}
