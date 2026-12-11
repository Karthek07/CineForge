package com.cineforge.app.ui

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.EditorViewModel
import com.cineforge.app.engine.GradeParams
import com.cineforge.app.engine.TransitionType

enum class Guide(val label: String) {
    NONE("Off"), THIRDS("Rule of thirds"), GOLDEN("Golden ratio (phi grid)"), SPIRAL("Golden spiral"),
    CENTER("Centre cross"), DIAGONAL("Diagonals"),
}

private val FRAME_LINES = listOf(0f to "No frame lines", 2.39f to "2.39 : 1 scope", 2.0f to "2.00 : 1", 1.85f to "1.85 : 1 flat",
    16f / 9f to "16 : 9", 4f / 3f to "4 : 3 academy", 1f to "1 : 1", 9f / 16f to "9 : 16 vertical")

// ================================================================== guides on the preview

/** Framing guides over the movie frame (preview only). */
@Composable
fun GuidesOverlay(vm: EditorViewModel, frameAspect: Float, modifier: Modifier) {
    val g = vm.guide
    val fl = vm.frameLine
    if (g == Guide.NONE && fl == 0f && !vm.safeAreas) return
    Canvas(modifier) {
        val r = frameRectOf(size, frameAspect)
        if (r.width <= 0f) return@Canvas
        val line = Color(0xB3FFFFFF)
        val sw = 1.dp.toPx()
        fun vl(f: Float) = drawLine(line, Offset(r.left + r.width * f, r.top), Offset(r.left + r.width * f, r.bottom), sw)
        fun hl(f: Float) = drawLine(line, Offset(r.left, r.top + r.height * f), Offset(r.right, r.top + r.height * f), sw)
        when (g) {
            Guide.THIRDS -> { vl(1 / 3f); vl(2 / 3f); hl(1 / 3f); hl(2 / 3f) }
            Guide.GOLDEN -> { vl(0.382f); vl(0.618f); hl(0.382f); hl(0.618f) }
            Guide.CENTER -> {
                val c = r.center; val a = 14.dp.toPx()
                drawLine(line, Offset(c.x - a, c.y), Offset(c.x + a, c.y), sw * 1.5f)
                drawLine(line, Offset(c.x, c.y - a), Offset(c.x, c.y + a), sw * 1.5f)
                vl(0.5f); hl(0.5f)
            }
            Guide.DIAGONAL -> {
                drawLine(line, r.topLeft, r.bottomRight, sw)
                drawLine(line, Offset(r.right, r.top), Offset(r.left, r.bottom), sw)
                // Baroque / sinister reciprocals.
                val d = Color(0x66FFFFFF)
                drawLine(d, r.topLeft, Offset(r.left + r.height * r.height / r.width, r.bottom), sw)
                drawLine(d, Offset(r.right, r.bottom), Offset(r.right - r.height * r.height / r.width, r.top), sw)
            }
            Guide.SPIRAL -> spiral(r, vm.spiralTurn, line, sw * 1.4f)
            Guide.NONE -> Unit
        }
        if (vm.safeAreas) {
            val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
            for ((k, a) in listOf(0.93f to 0x99FFFFFFL, 0.90f to 0x66FFFFFFL)) {
                val w = r.width * k; val h = r.height * k
                drawRect(Color(a), Offset(r.center.x - w / 2, r.center.y - h / 2), Size(w, h), style = Stroke(sw, pathEffect = dash))
            }
        }
        if (fl > 0f) {
            val fa = r.width / r.height
            val shade = Color(0x8C000000)
            if (fl > fa + 0.01f) {
                val bh = r.height * (1f - fa / fl) / 2f
                drawRect(shade, r.topLeft, Size(r.width, bh))
                drawRect(shade, Offset(r.left, r.bottom - bh), Size(r.width, bh))
                drawLine(line, Offset(r.left, r.top + bh), Offset(r.right, r.top + bh), sw)
                drawLine(line, Offset(r.left, r.bottom - bh), Offset(r.right, r.bottom - bh), sw)
            } else if (fl < fa - 0.01f) {
                val bw = r.width * (1f - fl / fa) / 2f
                drawRect(shade, r.topLeft, Size(bw, r.height))
                drawRect(shade, Offset(r.right - bw, r.top), Size(bw, r.height))
                drawLine(line, Offset(r.left + bw, r.top), Offset(r.left + bw, r.bottom), sw)
                drawLine(line, Offset(r.right - bw, r.top), Offset(r.right - bw, r.bottom), sw)
            }
        }
    }
}

/** Fibonacci spiral through golden rectangles, stretched to the frame; [turn] mirrors it (0..3). */
private fun DrawScope.spiral(r: Rect, turn: Int, color: Color, sw: Float) {
    val phi = 1.618034f
    var x = 0f; var y = 0f; var w = 1f; var h = 1f
    val path = Path()
    val boxes = Path()
    fun px(u: Float) = r.left + r.width * (if (turn and 1 == 1) 1f - u else u)
    fun py(v: Float) = r.top + r.height * (if (turn and 2 == 2) 1f - v else v)
    var first = true
    for (i in 0 until 10) {
        // Arc as a polyline (exact under the mirroring), plus the square's dividing line.
        val (cx, cy, rx, ry, a0) = when (i % 4) {
            0 -> { val s = w / phi; val res = arrayOf(x + s, y + h, s, h, 180f); boxes.moveTo(px(x + s), py(y)); boxes.lineTo(px(x + s), py(y + h)); x += s; w -= s; res }
            1 -> { val s = h / phi; val res = arrayOf(x, y + s, w, s, 270f); boxes.moveTo(px(x), py(y + s)); boxes.lineTo(px(x + w), py(y + s)); y += s; h -= s; res }
            2 -> { val s = w / phi; val res = arrayOf(x + w - s, y, s, h, 0f); boxes.moveTo(px(x + w - s), py(y)); boxes.lineTo(px(x + w - s), py(y + h)); w -= s; res }
            else -> { val s = h / phi; val res = arrayOf(x + w, y + h - s, w, s, 90f); boxes.moveTo(px(x), py(y + h - s)); boxes.lineTo(px(x + w), py(y + h - s)); h -= s; res }
        }
        for (k in 0..16) {
            val ang = Math.toRadians((a0 + 90f * k / 16f).toDouble())
            val u = cx + rx * kotlin.math.cos(ang).toFloat()
            val v = cy + ry * kotlin.math.sin(ang).toFloat()
            if (first) { path.moveTo(px(u), py(v)); first = false } else path.lineTo(px(u), py(v))
        }
    }
    drawPath(boxes, Color(0x4DFFFFFF), style = Stroke(sw * 0.7f))
    drawPath(path, color, style = Stroke(sw))
}


/** Top-right preview button: guides, frame lines, safe areas. */
@Composable
fun GuidesButton(vm: EditorViewModel) {
    var open by remember { mutableStateOf(false) }
    val on = vm.guide != Guide.NONE || vm.frameLine > 0f || vm.safeAreas
    Box {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(if (on) White else Color(0xB3000000))
                .border(1.dp, Color(0xFF333333), CircleShape).clickable { open = true },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(16.dp)) {
                val c = if (on) Color.Black else Color.White
                val s = 1.4.dp.toPx()
                drawRect(c, style = Stroke(s))
                drawLine(c, Offset(size.width / 3, 0f), Offset(size.width / 3, size.height), s)
                drawLine(c, Offset(size.width * 2 / 3, 0f), Offset(size.width * 2 / 3, size.height), s)
                drawLine(c, Offset(0f, size.height / 3), Offset(size.width, size.height / 3), s)
                drawLine(c, Offset(0f, size.height * 2 / 3), Offset(size.width, size.height * 2 / 3), s)
            }
        }
        DropdownMenu(open, onDismissRequest = { open = false }, containerColor = PanelBg) {
            Text("Composition guide", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
            Guide.entries.forEach { g ->
                DropdownMenuItem(
                    text = { Text((if (vm.guide == g) "✓  " else "     ") + g.label, color = White, fontSize = 14.sp) },
                    onClick = {
                        if (g == Guide.SPIRAL && vm.guide == Guide.SPIRAL) vm.spiralTurn = (vm.spiralTurn + 1) % 4 else vm.guide = g
                    },
                )
            }
            Text("Frame lines", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
            FRAME_LINES.forEach { (a, l) ->
                DropdownMenuItem(
                    text = { Text((if (vm.frameLine == a) "✓  " else "     ") + l, color = White, fontSize = 14.sp) },
                    onClick = { vm.frameLine = a },
                )
            }
            DropdownMenuItem(
                text = { Text((if (vm.safeAreas) "✓  " else "     ") + "Action / title safe", color = White, fontSize = 14.sp) },
                onClick = { vm.safeAreas = !vm.safeAreas },
            )
            Text("Tap Golden spiral again to turn it", fontSize = 11.sp, color = Dim, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
        }
    }
}

// ================================================================== auto-reframe

enum class Reframe(val label: String, val note: String) {
    PUNCH("Punch-in", "Closer, subject centred"),
    THIRDS_L("Thirds · left", "Subject on the left third"),
    THIRDS_R("Thirds · right", "Subject on the right third"),
    HEADROOM("Eye line", "Eyes on the upper third"),
    DUTCH("Dutch tilt", "7° canted frame"),
    PUSH_IN("Slow push-in", "Creeps in toward the subject"),
    PULL_OUT("Pull-out", "Reveals from the subject"),
    PAN("Slow pan", "Glides across the shot"),
    RESET("Reset", "Back to the full shot"),
}

@Composable
private fun ReframeIcon(r: Reframe, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val s = 1.4.dp.toPx()
        drawRect(White, style = Stroke(s))
        val dot = 3.dp.toPx()
        fun subj(x: Float, y: Float) = drawCircle(White, dot, Offset(w * x, h * y))
        when (r) {
            Reframe.PUNCH -> { drawRect(Muted, Offset(w * 0.2f, h * 0.2f), Size(w * 0.6f, h * 0.6f), style = Stroke(s)); subj(0.5f, 0.5f) }
            Reframe.THIRDS_L -> { drawLine(Dim, Offset(w / 3, 0f), Offset(w / 3, h), s); subj(1 / 3f, 0.45f) }
            Reframe.THIRDS_R -> { drawLine(Dim, Offset(w * 2 / 3, 0f), Offset(w * 2 / 3, h), s); subj(2 / 3f, 0.45f) }
            Reframe.HEADROOM -> { drawLine(Dim, Offset(0f, h / 3), Offset(w, h / 3), s); subj(0.5f, 1 / 3f) }
            Reframe.DUTCH -> { rotateBox(this, 7f, s); subj(0.5f, 0.5f) }
            Reframe.PUSH_IN -> { drawRect(Muted, Offset(w * 0.25f, h * 0.25f), Size(w * 0.5f, h * 0.5f), style = Stroke(s)); arrow(this, Offset(w * 0.1f, h * 0.1f), Offset(w * 0.3f, h * 0.3f), s) }
            Reframe.PULL_OUT -> { drawRect(Muted, Offset(w * 0.25f, h * 0.25f), Size(w * 0.5f, h * 0.5f), style = Stroke(s)); arrow(this, Offset(w * 0.3f, h * 0.3f), Offset(w * 0.1f, h * 0.1f), s) }
            Reframe.PAN -> arrow(this, Offset(w * 0.2f, h * 0.5f), Offset(w * 0.8f, h * 0.5f), s)
            Reframe.RESET -> { drawLine(White, Offset(w * 0.3f, h * 0.3f), Offset(w * 0.7f, h * 0.7f), s); drawLine(White, Offset(w * 0.7f, h * 0.3f), Offset(w * 0.3f, h * 0.7f), s) }
        }
    }
}

private fun rotateBox(d: DrawScope, deg: Float, s: Float) {
    val c = d.size.center
    val hw = d.size.width * 0.32f; val hh = d.size.height * 0.32f
    val a = Math.toRadians(deg.toDouble()); val co = kotlin.math.cos(a).toFloat(); val si = kotlin.math.sin(a).toFloat()
    val pts = listOf(-hw to -hh, hw to -hh, hw to hh, -hw to hh).map { (x, y) -> Offset(c.x + x * co - y * si, c.y + x * si + y * co) }
    val p = Path().apply { moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) }; close() }
    d.drawPath(p, Muted, style = Stroke(s))
}

private fun arrow(d: DrawScope, a: Offset, b: Offset, s: Float) {
    d.drawLine(White, a, b, s)
    val ang = kotlin.math.atan2(b.y - a.y, b.x - a.x)
    val l = 5.dp.value * d.density
    for (k in listOf(0.5f, -0.5f)) {
        d.drawLine(White, b, Offset(b.x - l * kotlin.math.cos(ang + k), b.y - l * kotlin.math.sin(ang + k)), s)
    }
}

@Composable
fun ReframePanel(vm: EditorViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 10.dp)) {
        Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Finds the face or subject under the playhead and frames it like a camera operator.", fontSize = 12.sp, color = Muted, modifier = Modifier.weight(1f))
            if (vm.reframing) CircularProgressIndicator(Modifier.size(18.dp), color = White, strokeWidth = 2.dp)
        }
        Spacer(Modifier.height(10.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(Reframe.entries) { r ->
                Column(
                    Modifier.width(84.dp).clip(RoundedCornerShape(12.dp)).clickable(enabled = !vm.reframing) { vm.reframe(r) }.padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(76.dp, 50.dp).clip(RoundedCornerShape(8.dp)).background(ChipBg).padding(9.dp)) {
                        ReframeIcon(r, Modifier.fillMaxSize())
                    }
                    Text(r.label, fontSize = 11.sp, color = White, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.padding(top = 5.dp))
                    Text(r.note, fontSize = 9.5.sp, color = Dim, maxLines = 2, lineHeight = 12.sp)
                }
            }
        }
    }
}

// ================================================================== cinematic templates

class Template(
    val name: String,
    val note: String,
    val grade: GradeParams,
    /** Clips longer than this are cut to it around their middle (0 = keep lengths). */
    val maxClipMs: Long,
    val moves: Boolean,
    /** Transitions used in turn: type, duration, direction / variant. */
    val transitions: List<Triple<TransitionType, Long, Int>>,
)

val TEMPLATES = listOf(
    Template(
        "Trailer", "Fast 2.5 s beats, whip pans and flashes, blockbuster teal & orange, scope bars.",
        GradeParams(lutId = "cine.tealorange", clarity = 0.3f, sharpen = 0.12f, grain = 0.05f, vignette = 0.12f, bars = 2.39f),
        2500L, true,
        listOf(Triple(TransitionType.FLASH, 350L, 0), Triple(TransitionType.WHIP, 400L, 0), Triple(TransitionType.LIGHT_LEAK, 700L, 1), Triple(TransitionType.WHIP, 400L, 1)),
    ),
    Template(
        "Film intro", "Slow, elegant: 5 s shots, dissolves through black, print-film look, scope bars.",
        GradeParams(lutId = "film.print", clarity = 0.2f, sharpen = 0.1f, grain = 0.08f, halation = 0.1f, bars = 2.39f),
        5000L, true,
        listOf(Triple(TransitionType.LUMA, 1200L, 0)),
    ),
    Template(
        "Montage", "Energetic 2 s cuts with push slides, warm golden-hour colour.",
        GradeParams(lutId = "cine.golden", clarity = 0.15f, sharpen = 0.08f, grain = 0.05f),
        2000L, true,
        listOf(Triple(TransitionType.PUSH, 500L, 0), Triple(TransitionType.ZOOM_PUNCH, 450L, 0), Triple(TransitionType.PUSH, 500L, 1)),
    ),
    Template(
        "Noir", "Black & white, hard contrast, 1.85 frame, slow fades and pushes.",
        GradeParams(lutId = "bw.noir", clarity = 0.35f, sharpen = 0.12f, grain = 0.12f, vignette = 0.2f, bars = 1.85f),
        4000L, true,
        listOf(Triple(TransitionType.LUMA, 1000L, 0)),
    ),
    Template(
        "Cinematic vlog", "Keeps your lengths; soft portrait film, rack-focus transitions.",
        GradeParams(lutId = "film.portrait", clarity = 0.1f, sharpen = 0.08f, grain = 0.06f),
        0L, false,
        listOf(Triple(TransitionType.DEFOCUS, 800L, 0)),
    ),
    Template(
        "Music video", "Punchy 1.5 s cuts, chromatic splits and shakes, vivid slide colour.",
        GradeParams(lutId = "film.vivid", clarity = 0.25f, sharpen = 0.15f, bars = 2.0f),
        1500L, false,
        listOf(Triple(TransitionType.CHROMA, 350L, 0), Triple(TransitionType.SHAKE, 450L, 0), Triple(TransitionType.FLASH, 300L, 0)),
    ),
)

@Composable
fun TemplatesPanel(vm: EditorViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 10.dp)) {
        Text(
            "One tap edits the whole film: look, frame, pacing, transitions and camera moves. Undo puts it back.",
            fontSize = 12.sp, color = Muted, modifier = Modifier.padding(horizontal = 18.dp),
        )
        Spacer(Modifier.height(10.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TEMPLATES.forEach { t ->
                Column(
                    Modifier.width(164.dp).clip(RoundedCornerShape(14.dp)).background(ChipBg)
                        .clickable { vm.applyTemplate(t) }.padding(12.dp),
                ) {
                    Text(t.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = White)
                    Text(t.note, fontSize = 11.sp, color = Muted, lineHeight = 14.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}
