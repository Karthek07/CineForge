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
import androidx.compose.foundation.layout.fillMaxWidth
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

/** Camera move a template puts on every clip. */
enum class Moves { NONE, ALTERNATE, PUSH_IN, PULL_OUT, PAN, DRIFT, DUTCH }

object TemplateFx {
/** What a template adds besides colour, in words (card + confirmation). */
fun Template.effects(): String = buildList {
    when (moves) {
        Moves.NONE -> {}
        Moves.ALTERNATE -> add("zoom in/out")
        Moves.PUSH_IN -> add("push-in")
        Moves.PULL_OUT -> add("pull-out")
        Moves.PAN -> add("pan")
        Moves.DRIFT -> add("drift")
        Moves.DUTCH -> add("dutch tilt")
    }
    if (speed < 1f) add("slow-mo")
    if (grade.bloom > 0.05f) add("glow")
    if (grade.halation > 0.03f) add("halation")
    if (grade.mist > 0.03f) add("mist")
    if (grade.grain > 0.03f) add("grain")
}.joinToString(" · ")
}

class Template(
    val name: String,
    val note: String,
    val grade: GradeParams,
    /** Clips longer than this are cut to it around their middle (0 = keep lengths). */
    val maxClipMs: Long,
    val moves: Moves,
    /** Transitions used in turn: type, duration, direction / variant. Empty = straight cuts. */
    val transitions: List<Triple<TransitionType, Long, Int>>,
    val category: String = "Film",
    /** Playback speed for video clips (slow motion < 1). */
    val speed: Float = 1f,
)

private typealias TT = TransitionType
private fun tr(t: TransitionType, ms: Long, v: Int = 0) = Triple(t, ms, v)
private fun look(lut: String, clarity: Float = 0.2f, sharpen: Float = 0.1f, grain: Float = 0.06f, vignette: Float = 0f,
                 bars: Float = 0f, halation: Float = 0f, bloom: Float = 0f, mist: Float = 0f, contrast: Float = 0f) =
    GradeParams(lutId = lut, clarity = clarity, sharpen = sharpen, grain = grain, vignette = vignette, bars = bars,
        halation = halation, bloom = bloom, mist = mist, contrast = contrast)

val TEMPLATE_CATEGORIES = listOf("Sunny & vivid", "Film", "Trailer & action", "Travel & vlog", "Music & social", "Mood & genre",
    "Celebration", "Fitness & sport", "Brand & product", "Retro & stylized", "Night & neon", "Nature & seasons")

/** Bright looks: no grain, light clarity, a touch of glow for shine. */
private fun sunny(lut: String, bloom: Float = 0.06f, halation: Float = 0f, mist: Float = 0f, clarity: Float = 0.08f) =
    look(lut, clarity = clarity, sharpen = 0.04f, grain = 0f, bloom = 0.08f + bloom * 1.6f, halation = halation * 1.5f, mist = mist, vignette = 0.1f)

val TEMPLATES = listOf(
    // ---------------------------------------------------------------- Sunny & vivid
    Template("Summer Day", "Warm sunshine, lush colour, glowing skin, gentle drift.",
        sunny("vivid.sunkissed", bloom = 0.08f), 0L, Moves.DRIFT, listOf(tr(TT.LUMA, 600L)), "Sunny & vivid"),
    Template("Beach Escape", "Turquoise water, green palms, warm sand. Slow push-ins.",
        sunny("vivid.tropical"), 0L, Moves.PUSH_IN, listOf(tr(TT.LIGHT_LEAK, 800L)), "Sunny & vivid", speed = 0.75f),
    Template("Golden Hour Glow", "Amber sun, soft highlight glow, warm and rich.",
        sunny("vivid.golden", bloom = 0.1f, halation = 0.06f), 0L, Moves.DRIFT, listOf(tr(TT.FLARE, 800L)), "Sunny & vivid"),
    Template("Colour Pop", "Punchy, clean, full-strength colour with crisp whites.",
        sunny("vivid.pop", bloom = 0.03f, clarity = 0.1f), 0L, Moves.ALTERNATE, emptyList(), "Sunny & vivid"),
    Template("Riviera", "Deep azure sky and sea, sun-white walls, slow pans.",
        sunny("vivid.azure"), 0L, Moves.PAN, listOf(tr(TT.PUSH, 600L)), "Sunny & vivid"),
    Template("Sunset Chaser", "Blazing orange-pink sky, warm glow, violet shadows.",
        sunny("vivid.sunset", bloom = 0.12f, halation = 0.08f), 0L, Moves.PULL_OUT, listOf(tr(TT.LIGHT_LEAK, 900L)), "Sunny & vivid", speed = 0.75f),
    Template("Bright Morning", "Light, fresh and airy with soft pastel colour.",
        sunny("vivid.airy", bloom = 0.04f, mist = 0.08f, clarity = 0.04f), 0L, Moves.DRIFT, listOf(tr(TT.LUMA, 700L)), "Sunny & vivid"),
    Template("Fresh Citrus", "Lemon-lime greens and bright summer yellows.",
        sunny("vivid.citrus"), 0L, Moves.ALTERNATE, listOf(tr(TT.WHIP, 350L)), "Sunny & vivid"),
    Template("Candy Pop", "Playful pink and aqua, glossy and bright.",
        sunny("vivid.candy", bloom = 0.08f), 0L, Moves.ALTERNATE, listOf(tr(TT.ZOOM_PUNCH, 350L)), "Sunny & vivid"),
    Template("Peach Dream", "Soft peach light, creamy skin, dreamy glow.",
        sunny("vivid.peach", bloom = 0.06f, mist = 0.12f, clarity = 0.04f), 0L, Moves.DRIFT, listOf(tr(TT.LUMA, 900L)), "Sunny & vivid", speed = 0.75f),
    Template("Ocean Drive", "Clear teal water, bright blue sky, warm skin, smooth pans.",
        sunny("vivid.ocean"), 0L, Moves.PAN, listOf(tr(TT.WHIP, 400L)), "Sunny & vivid"),
    Template("Sunshine Shine", "Sun-drenched and glossy with sparkling highlights.",
        sunny("vivid.shine", bloom = 0.14f, halation = 0.04f), 0L, Moves.PUSH_IN, listOf(tr(TT.FLASH, 300L)), "Sunny & vivid"),
    // ---------------------------------------------------------------- Film
    Template("Film intro", "Elegant 5 s shots, dissolves through black, print-film colour, scope bars.",
        look("film.print", halation = 0.1f, bars = 2.39f), 5000L, Moves.ALTERNATE, listOf(tr(TT.LUMA, 1200L)), "Film"),
    Template("Epic opening", "Wide 6 s shots pushing in, amber desert world, long fades, scope bars.",
        look("cine.desert", clarity = 0.3f, vignette = 0.12f, bars = 2.39f), 6000L, Moves.PUSH_IN, listOf(tr(TT.LUMA, 1500L)), "Film"),
    Template("Indie drama", "Quiet 4.5 s shots, soft negative, slow drift, 1.85 frame.",
        look("film.soft", clarity = 0.1f, grain = 0.08f, bars = 1.85f), 4500L, Moves.DRIFT, listOf(tr(TT.LUMA, 900L)), "Film"),
    Template("Arthouse", "Long 6 s takes with straight cuts, portrait film, no camera tricks.",
        look("film.portrait", clarity = 0.12f, grain = 0.1f, bars = 1.85f), 6000L, Moves.NONE, emptyList(), "Film"),
    Template("Western", "Sun-bleached amber, slow pans, burned-in cuts, scope bars.",
        look("cine.desert", clarity = 0.35f, grain = 0.12f, vignette = 0.2f, bars = 2.39f), 4000L, Moves.PAN, listOf(tr(TT.FILM_BURN, 900L), tr(TT.LUMA, 900L)), "Film"),
    Template("Sci-fi", "Cold arctic colour, liquid-glass and flare transitions, slow push-ins.",
        look("cine.arctic", clarity = 0.3f, sharpen = 0.15f, bars = 2.39f, halation = 0.08f), 3000L, Moves.PUSH_IN, listOf(tr(TT.GLASS, 800L, 1), tr(TT.FLARE, 800L, 1)), "Film"),
    Template("Romance", "Pastel colour, soft rack focus and white dissolves, gentle drift.",
        look("film.pastel", clarity = 0.05f, grain = 0.05f, mist = 0.08f), 4000L, Moves.DRIFT, listOf(tr(TT.DEFOCUS, 900L), tr(TT.LUMA, 900L, 1)), "Film"),
    Template("Period piece", "Faded 70s print, film-burn cuts, 1.85 frame.",
        look("cine.faded70s", clarity = 0.1f, grain = 0.15f, vignette = 0.18f, bars = 1.85f), 4000L, Moves.ALTERNATE, listOf(tr(TT.FILM_BURN, 1000L)), "Film"),

    // ---------------------------------------------------------------- Trailer & action
    Template("Trailer", "Fast 2.5 s beats, whip pans and flashes, teal & orange, scope bars.",
        look("cine.tealorange", clarity = 0.3f, sharpen = 0.12f, grain = 0.05f, vignette = 0.12f, bars = 2.39f), 2500L, Moves.ALTERNATE,
        listOf(tr(TT.FLASH, 350L), tr(TT.WHIP, 400L), tr(TT.LIGHT_LEAK, 700L, 1), tr(TT.WHIP, 400L, 1)), "Trailer & action"),
    Template("Action", "1.5 s hits, shakes and whips, bleach-bypass grit.",
        look("cine.bleach", clarity = 0.4f, sharpen = 0.18f, grain = 0.1f, bars = 2.39f), 1500L, Moves.ALTERNATE,
        listOf(tr(TT.SHAKE, 450L), tr(TT.WHIP, 350L), tr(TT.FLASH, 300L)), "Trailer & action"),
    Template("Thriller", "Tense 2.5 s shots, night film, flashes and cuts to black, creeping push-ins.",
        look("film.night800", clarity = 0.3f, vignette = 0.25f, bars = 2.39f), 2500L, Moves.PUSH_IN,
        listOf(tr(TT.LUMA, 600L), tr(TT.FLASH, 300L)), "Trailer & action"),
    Template("Horror", "Sickly green cast, canted frames, white flashes and black dissolves.",
        look("cine.matrix", clarity = 0.3f, grain = 0.12f, vignette = 0.35f), 3000L, Moves.DUTCH,
        listOf(tr(TT.FLASH, 250L), tr(TT.LUMA, 1000L)), "Trailer & action"),
    Template("Heist", "Slick 2 s shots, push slides and whips, blockbuster colour, slow pans.",
        look("cine.tealorange", clarity = 0.3f, sharpen = 0.12f, bars = 2.39f), 2000L, Moves.PAN,
        listOf(tr(TT.PUSH, 500L), tr(TT.WHIP, 400L, 1)), "Trailer & action"),
    Template("Sports hype", "1.2 s cuts, zoom punches and shakes, vivid colour.",
        look("film.vivid", clarity = 0.35f, sharpen = 0.15f), 1200L, Moves.PUSH_IN,
        listOf(tr(TT.ZOOM_PUNCH, 400L), tr(TT.SHAKE, 400L), tr(TT.CHROMA, 300L)), "Trailer & action"),

    // ---------------------------------------------------------------- Travel & vlog
    Template("Cinematic vlog", "Keeps your lengths; soft portrait film, rack-focus transitions.",
        look("film.portrait", clarity = 0.1f, sharpen = 0.08f), 0L, Moves.NONE, listOf(tr(TT.DEFOCUS, 800L)), "Travel & vlog"),
    Template("Travel diary", "3 s shots, golden light, push slides and whips, slow pans.",
        look("cine.golden", clarity = 0.15f, sharpen = 0.08f), 3000L, Moves.PAN, listOf(tr(TT.PUSH, 600L), tr(TT.WHIP, 400L)), "Travel & vlog"),
    Template("Road trip", "Classic slide colour, whip pans, gentle drift.",
        look("film.classic", clarity = 0.2f, grain = 0.08f), 2500L, Moves.DRIFT, listOf(tr(TT.WHIP, 400L), tr(TT.WHIP, 400L, 1)), "Travel & vlog"),
    Template("Wanderlust", "Airy pastel colour, light leaks, slow push-ins.",
        look("film.pastel", clarity = 0.08f, halation = 0.08f), 3500L, Moves.PUSH_IN, listOf(tr(TT.LIGHT_LEAK, 1000L), tr(TT.LIGHT_LEAK, 1000L, 1)), "Travel & vlog"),
    Template("Adventure", "Deep teal forests, 2.5 s shots, whips, push-in / pull-out.",
        look("cine.forest", clarity = 0.3f, sharpen = 0.1f, vignette = 0.12f), 2500L, Moves.ALTERNATE, listOf(tr(TT.WHIP, 400L), tr(TT.ZOOM_PUNCH, 450L)), "Travel & vlog"),
    Template("City nights", "Night film with glowing practicals, flares and leaks, slow pans.",
        look("film.night800", clarity = 0.25f, halation = 0.3f, bloom = 0.08f), 2000L, Moves.PAN, listOf(tr(TT.FLARE, 800L), tr(TT.LIGHT_LEAK, 900L)), "Travel & vlog"),
    Template("Food & café", "Warm portrait colour, rack-focus cuts, close push-ins.",
        look("film.portrait", clarity = 0.2f, sharpen = 0.1f), 2500L, Moves.PUSH_IN, listOf(tr(TT.DEFOCUS, 700L)), "Travel & vlog"),
    Template("Nature documentary", "Long 5 s shots, vivid natural colour, slow pans and dissolves.",
        look("film.clean", clarity = 0.3f, sharpen = 0.12f), 5000L, Moves.PAN, listOf(tr(TT.LUMA, 900L)), "Travel & vlog"),

    // ---------------------------------------------------------------- Music & social
    Template("Montage", "Energetic 2 s cuts, push slides, golden colour.",
        look("cine.golden", clarity = 0.15f, sharpen = 0.08f), 2000L, Moves.ALTERNATE,
        listOf(tr(TT.PUSH, 500L), tr(TT.ZOOM_PUNCH, 450L), tr(TT.PUSH, 500L, 1)), "Music & social"),
    Template("Music video", "Punchy 1.5 s cuts, chromatic splits and shakes, vivid colour, 2:1 frame.",
        look("film.vivid", clarity = 0.25f, sharpen = 0.15f, bars = 2.0f), 1500L, Moves.NONE,
        listOf(tr(TT.CHROMA, 350L), tr(TT.SHAKE, 450L), tr(TT.FLASH, 300L)), "Music & social"),
    Template("Hype reel", "1 s beats, zoom punches and flashes, crisp clean colour.",
        look("film.clean", clarity = 0.35f, sharpen = 0.15f), 1000L, Moves.PUSH_IN,
        listOf(tr(TT.ZOOM_PUNCH, 350L), tr(TT.FLASH, 250L)), "Music & social"),
    Template("Lo-fi", "Faded colour, soft dissolves, slow drift, a little slow motion.",
        look("cine.faded70s", clarity = 0.05f, grain = 0.12f), 3000L, Moves.DRIFT, listOf(tr(TT.LUMA, 1000L)), "Music & social", speed = 0.85f),
    Template("Neon nights", "Night colour with glow, chromatic and glass transitions, quick cuts.",
        look("film.night800", clarity = 0.25f, halation = 0.35f, bloom = 0.12f), 1500L, Moves.ALTERNATE,
        listOf(tr(TT.CHROMA, 400L), tr(TT.GLASS, 700L)), "Music & social"),
    Template("Wedding", "Soft portrait film, white dissolves and rack focus, gentle slow motion.",
        look("film.portrait", clarity = 0.05f, mist = 0.1f, grain = 0.04f), 5000L, Moves.DRIFT,
        listOf(tr(TT.LUMA, 1200L, 1), tr(TT.DEFOCUS, 900L)), "Music & social", speed = 0.8f),
    Template("Fashion", "Crisp, contrasty, white flashes and push slides, 1.8 s shots.",
        look("film.clean", clarity = 0.3f, sharpen = 0.15f, contrast = 0.1f), 1800L, Moves.PUSH_IN,
        listOf(tr(TT.FLASH, 300L), tr(TT.PUSH, 450L)), "Music & social"),

    // ---------------------------------------------------------------- Mood & genre
    Template("Noir", "Black & white, hard contrast, 1.85 frame, slow fades and pushes.",
        look("bw.noir", clarity = 0.35f, sharpen = 0.12f, grain = 0.12f, vignette = 0.2f, bars = 1.85f), 4000L, Moves.ALTERNATE,
        listOf(tr(TT.LUMA, 1000L)), "Mood & genre"),
    Template("Silver screen", "Classic black & white in a 4:3 academy frame, iris transitions.",
        look("bw.silver", clarity = 0.2f, grain = 0.15f, vignette = 0.15f, bars = 1.33f), 4000L, Moves.NONE,
        listOf(tr(TT.IRIS, 900L)), "Mood & genre"),
    Template("Documentary", "Straight cuts, honest clean colour, 6 s shots, no effects.",
        look("film.clean", clarity = 0.2f, sharpen = 0.1f, grain = 0f), 6000L, Moves.NONE, emptyList(), "Mood & genre"),
    Template("Memories", "Faded print, white dissolves, a touch of slow motion, gentle drift.",
        look("cine.faded70s", clarity = 0.05f, grain = 0.12f, halation = 0.1f), 4000L, Moves.DRIFT,
        listOf(tr(TT.LUMA, 1200L, 1)), "Mood & genre", speed = 0.85f),
    Template("Dreamy", "Pastel glow, rack focus and light leaks, slow motion, drift.",
        look("film.pastel", clarity = 0f, mist = 0.15f, halation = 0.1f), 4000L, Moves.DRIFT,
        listOf(tr(TT.DEFOCUS, 1000L), tr(TT.LIGHT_LEAK, 1100L)), "Mood & genre", speed = 0.75f),
    Template("Melancholy", "Muted soft colour, slow fades to black, pull-outs.",
        look("film.soft", clarity = 0.1f, grain = 0.08f, vignette = 0.2f), 5000L, Moves.PULL_OUT,
        listOf(tr(TT.LUMA, 1300L)), "Mood & genre"),
    Template("Mystery", "Moonlit blue, ink-smoke reveals, creeping push-ins.",
        look("cine.dayfornight", clarity = 0.15f, vignette = 0.3f), 3500L, Moves.PUSH_IN,
        listOf(tr(TT.INK, 1300L, 1)), "Mood & genre"),

    // ---------------------------------------------------------------- Celebration
    Template("Birthday", "Warm summer colour, zoom punches and warm flashes, 2 s beats.",
        look("cine.summer", clarity = 0.2f, bloom = 0.06f), 2000L, Moves.PUSH_IN, listOf(tr(TT.ZOOM_PUNCH, 400L), tr(TT.FLASH, 350L, 1)), "Celebration"),
    Template("Party night", "Neon teal-magenta, chromatic splits and shakes, 1.2 s cuts.",
        look("cine.cyberpunk", clarity = 0.25f, halation = 0.25f, bloom = 0.1f), 1200L, Moves.ALTERNATE, listOf(tr(TT.CHROMA, 300L), tr(TT.SHAKE, 400L), tr(TT.FLASH, 250L)), "Celebration"),
    Template("Graduation", "Clean bright colour, light leaks, push-in / pull-out.",
        look("film.clean", clarity = 0.2f), 3500L, Moves.ALTERNATE, listOf(tr(TT.LIGHT_LEAK, 900L)), "Celebration"),
    Template("Holiday cheer", "Golden glow, light leaks and diamond irises, gentle drift.",
        look("cine.golden", clarity = 0.15f, bloom = 0.1f, halation = 0.1f), 3000L, Moves.DRIFT, listOf(tr(TT.LIGHT_LEAK, 1000L), tr(TT.IRIS, 800L, 1)), "Celebration"),
    Template("Baby moments", "Soft pastel, white dissolves and rack focus, gentle slow motion.",
        look("film.pastel", clarity = 0f, mist = 0.08f), 4000L, Moves.DRIFT, listOf(tr(TT.DEFOCUS, 900L), tr(TT.LUMA, 1000L, 1)), "Celebration", speed = 0.85f),
    Template("Anniversary", "Portrait film, long white dissolves, slow motion, 5 s moments.",
        look("film.portrait", clarity = 0.05f, mist = 0.06f, grain = 0.05f), 5000L, Moves.PUSH_IN, listOf(tr(TT.LUMA, 1300L, 1)), "Celebration", speed = 0.8f),

    // ---------------------------------------------------------------- Fitness & sport
    Template("Gym grind", "Gritty bleach bypass, 1.2 s hits, shakes and whips.",
        look("cine.bleach", clarity = 0.45f, sharpen = 0.18f, grain = 0.08f, vignette = 0.2f), 1200L, Moves.PUSH_IN, listOf(tr(TT.SHAKE, 400L), tr(TT.WHIP, 350L)), "Fitness & sport"),
    Template("Running", "Vivid colour, whips and push slides, 1.5 s strides, slow pans.",
        look("film.vivid", clarity = 0.3f, sharpen = 0.12f), 1500L, Moves.PAN, listOf(tr(TT.WHIP, 350L), tr(TT.PUSH, 450L)), "Fitness & sport"),
    Template("Skate & BMX", "Cross-processed colour, Dutch angles, zoom punches and chroma splits.",
        look("cine.crossprocess", clarity = 0.35f, sharpen = 0.15f, grain = 0.08f), 1200L, Moves.DUTCH, listOf(tr(TT.ZOOM_PUNCH, 350L), tr(TT.CHROMA, 300L)), "Fitness & sport"),
    Template("Surf", "Bright summer colour, push slides, slow pans across the water.",
        look("cine.summer", clarity = 0.25f), 2500L, Moves.PAN, listOf(tr(TT.PUSH, 600L), tr(TT.LIGHT_LEAK, 900L)), "Fitness & sport"),
    Template("Mountain", "Quiet Nordic colour, long dissolves, slow pans, 4 s views.",
        look("cine.nordic", clarity = 0.3f, sharpen = 0.1f, bars = 2.39f), 4000L, Moves.PAN, listOf(tr(TT.LUMA, 1100L)), "Fitness & sport"),
    Template("Match highlights", "Vivid colour, flashes and whips, push-ins, 1.5 s plays.",
        look("film.vivid", clarity = 0.3f, sharpen = 0.15f), 1500L, Moves.PUSH_IN, listOf(tr(TT.FLASH, 250L), tr(TT.WHIP, 350L)), "Fitness & sport"),

    // ---------------------------------------------------------------- Brand & product
    Template("Product launch", "Crisp clean colour, push slides and flashes, slow push-ins, scope bars.",
        look("film.clean", clarity = 0.35f, sharpen = 0.15f, bars = 2.39f), 2000L, Moves.PUSH_IN, listOf(tr(TT.PUSH, 450L), tr(TT.FLASH, 250L)), "Brand & product"),
    Template("Real estate", "Bright warm interiors, long dissolves, slow pans through rooms.",
        look("cine.summer", clarity = 0.25f, sharpen = 0.1f, grain = 0f), 5000L, Moves.PAN, listOf(tr(TT.LUMA, 900L, 1)), "Brand & product"),
    Template("Luxury", "Rich print colour, deep vignette, slow drift and dissolves, scope bars.",
        look("film.print", clarity = 0.25f, vignette = 0.25f, bars = 2.39f, halation = 0.08f), 4000L, Moves.DRIFT, listOf(tr(TT.LUMA, 1200L)), "Brand & product"),
    Template("Tech reveal", "Cold clean colour, glass and flare transitions, push-ins.",
        look("cine.arctic", clarity = 0.35f, sharpen = 0.15f), 2500L, Moves.PUSH_IN, listOf(tr(TT.GLASS, 700L), tr(TT.FLARE, 700L)), "Brand & product"),
    Template("Restaurant", "Warm autumn colour, rack focus, close push-ins.",
        look("cine.autumn", clarity = 0.25f, sharpen = 0.1f), 3000L, Moves.PUSH_IN, listOf(tr(TT.DEFOCUS, 800L)), "Brand & product"),
    Template("Lookbook", "Soft matte colour, white flashes and push slides, 2 s looks.",
        look("cine.matte", clarity = 0.2f, sharpen = 0.1f), 2000L, Moves.NONE, listOf(tr(TT.FLASH, 300L), tr(TT.PUSH, 450L)), "Brand & product"),

    // ---------------------------------------------------------------- Retro & stylized
    Template("Super 8", "Home-movie feel: faded colour, film burns, academy frame, a touch slow.",
        look("cine.faded70s", clarity = 0f, grain = 0.3f, vignette = 0.3f, bars = 1.33f), 2500L, Moves.DRIFT, listOf(tr(TT.FILM_BURN, 900L)), "Retro & stylized", speed = 0.9f),
    Template("Sepia memories", "Toned black and white, academy frame, slow dissolves.",
        look("bw.sepia", clarity = 0.1f, grain = 0.15f, vignette = 0.25f, bars = 1.33f), 4000L, Moves.DRIFT, listOf(tr(TT.LUMA, 1200L)), "Retro & stylized"),
    Template("80s synthwave", "Magenta and cyan neon, chromatic and glass cuts, slow pans.",
        look("cine.synthwave", clarity = 0.2f, halation = 0.2f, bloom = 0.1f, bars = 2.39f), 2000L, Moves.PAN, listOf(tr(TT.CHROMA, 350L), tr(TT.GLASS, 700L)), "Retro & stylized"),
    Template("Cross-processed", "Punchy yellow-cyan colour, flashes, push-in / pull-out.",
        look("cine.crossprocess", clarity = 0.25f), 2000L, Moves.ALTERNATE, listOf(tr(TT.FLASH, 300L)), "Retro & stylized"),
    Template("Silent film", "High-contrast black and white, iris in / out, academy frame, locked-off.",
        look("bw.noir", clarity = 0.2f, grain = 0.25f, vignette = 0.35f, bars = 1.33f), 3000L, Moves.NONE, listOf(tr(TT.IRIS, 900L)), "Retro & stylized"),
    Template("Polaroid", "Soft matte colour, white flash between shots, still frames.",
        look("cine.matte", clarity = 0.1f, grain = 0.08f, vignette = 0.12f), 3000L, Moves.NONE, listOf(tr(TT.FLASH, 400L)), "Retro & stylized"),

    // ---------------------------------------------------------------- Night & neon
    Template("Cyberpunk", "Teal-magenta city, glass and chroma cuts, slow pans, scope bars.",
        look("cine.cyberpunk", clarity = 0.3f, halation = 0.2f, bloom = 0.08f, bars = 2.39f), 1500L, Moves.PAN, listOf(tr(TT.GLASS, 700L), tr(TT.CHROMA, 350L)), "Night & neon"),
    Template("Blue hour", "Twilight blue, long dissolves, gentle drift, 4 s shots.",
        look("cine.bluehour", clarity = 0.2f), 4000L, Moves.DRIFT, listOf(tr(TT.LUMA, 1100L)), "Night & neon"),
    Template("Midnight drive", "Night film, flares and whips, slow pans past the lights.",
        look("film.night800", clarity = 0.25f, halation = 0.3f), 2000L, Moves.PAN, listOf(tr(TT.FLARE, 800L), tr(TT.WHIP, 400L)), "Night & neon"),
    Template("Concert", "Neon colour with glow, flashes and shakes, 1.2 s cuts.",
        look("cine.cyberpunk", clarity = 0.25f, halation = 0.35f, bloom = 0.12f), 1200L, Moves.ALTERNATE, listOf(tr(TT.FLASH, 250L), tr(TT.SHAKE, 400L)), "Night & neon"),

    // ---------------------------------------------------------------- Nature & seasons
    Template("Autumn", "Amber and rust foliage, slow pans, dissolves.",
        look("cine.autumn", clarity = 0.3f, grain = 0.05f), 4000L, Moves.PAN, listOf(tr(TT.LUMA, 1000L)), "Nature & seasons"),
    Template("Winter", "Cool quiet colour, white dissolves, gentle drift.",
        look("cine.nordic", clarity = 0.2f), 4000L, Moves.DRIFT, listOf(tr(TT.LUMA, 1100L, 1)), "Nature & seasons"),
    Template("Spring bloom", "Pastel colour, light leaks, push-ins toward the blossoms.",
        look("film.pastel", clarity = 0.1f), 3000L, Moves.PUSH_IN, listOf(tr(TT.LIGHT_LEAK, 1000L)), "Nature & seasons"),
    Template("Summer days", "Warm bright colour, whips and push slides, push-in / pull-out.",
        look("cine.summer", clarity = 0.2f), 2500L, Moves.ALTERNATE, listOf(tr(TT.WHIP, 400L), tr(TT.PUSH, 500L)), "Nature & seasons"),
    Template("Ocean", "Blue-hour colour, long dissolves, slow pans along the shore.",
        look("cine.bluehour", clarity = 0.25f), 4000L, Moves.PAN, listOf(tr(TT.LUMA, 1200L)), "Nature & seasons"),
    Template("Rainy day", "Muted Nordic colour, rack focus, slow drift, a little slow motion.",
        look("cine.nordic", clarity = 0.15f, grain = 0.06f, vignette = 0.15f), 4000L, Moves.DRIFT, listOf(tr(TT.DEFOCUS, 1000L)), "Nature & seasons", speed = 0.85f),
)

@Composable
fun TemplatesPanel(vm: EditorViewModel, thumb: androidx.compose.ui.graphics.ImageBitmap? = null) {
    var keep by remember { mutableStateOf(false) }
    var bars by remember { mutableStateOf(false) }
    var whole by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 12.dp)) {
        Text(
            "Tap a template to apply it to ${if (whole) "the whole video" else "the selected clip (or the one under the playhead)"}. Your footage is never cut or moved. Undo puts it back.",
            fontSize = 12.sp, color = Muted, modifier = Modifier.padding(horizontal = 18.dp),
        )
        vm.appliedTemplate?.let { TemplateAdjust(vm, it) }
        ShotsSection(vm)
        Text("Looks", fontSize = 15.sp, color = White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 18.dp, top = 18.dp))
        Row(Modifier.padding(start = 12.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("This clip", !whole) { whole = false }
            Pill("Whole video", whole) { whole = true }
        }
        Row(Modifier.padding(start = 12.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Template colours", !keep) { keep = false }
            Pill("Keep my colours", keep) { keep = true }
        }
        Row(Modifier.padding(start = 12.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Keep my frame (${vm.project?.aspect ?: "16:9"})", !bars) { bars = false }
            Pill("Cinema bars", bars) { bars = true }
        }
        TEMPLATE_CATEGORIES.forEach { cat ->
            Text(cat, fontSize = 12.sp, color = White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 18.dp, top = 12.dp, bottom = 6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TEMPLATES.filter { it.category == cat }.forEach { t ->
                    Column(
                        Modifier.width(168.dp).clip(RoundedCornerShape(14.dp)).background(ChipBg)
                            .clickable { vm.applyTemplate(t, keep, bars, whole) },
                    ) {
                        // The look on your own frame (the original when "Keep my colours" is on).
                        val img = rememberLutThumb(thumb, if (keep) null else t.grade.lutId)
                        Box(Modifier.width(168.dp).height(84.dp).background(Color(0xFF1A1A1A))) {
                            if (img != null) androidx.compose.foundation.Image(
                                img, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Column(Modifier.height(92.dp).padding(horizontal = 10.dp, vertical = 8.dp)) {
                            Text(t.name, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 1)
                            Text(t.note, fontSize = 11.sp, color = Muted, lineHeight = 14.sp, maxLines = 2, modifier = Modifier.padding(top = 3.dp))
                            Spacer(Modifier.weight(1f))
                            Text(with(TemplateFx) { t.effects() }, fontSize = 10.sp, color = Dim, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}


/** Fine-tune the template just applied: every effect it added, live on the preview. */
@Composable
private fun TemplateAdjust(vm: EditorViewModel, a: EditorViewModel.AppliedTemplate) {
    var k by remember(a.template.name, a.targetId) { mutableStateOf(a.tweak) }
    fun push(n: EditorViewModel.TemplateTweak) { k = n; vm.tuneTemplate(n) }
    Column(
        Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth()
            .clip(RoundedCornerShape(14.dp)).background(ChipBg).padding(vertical = 10.dp),
    ) {
        Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Adjust · ${a.template.name}", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = White)
                Text(if (a.targetId != null) "This clip" else "Whole video", fontSize = 11.sp, color = Muted)
            }
            Text("Done", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = White,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { vm.closeTemplateTuning() }.padding(horizontal = 12.dp, vertical = 6.dp))
        }
        // Sliders move freely; the video is rebuilt when the finger lifts.
        var draft by remember(a.template.name, a.targetId) { mutableStateOf(k) }
        ValueSlider("Colour", "${(draft.colour * 100).toInt()}%", draft.colour, 0f..1f, onFinished = { push(draft) }) { draft = draft.copy(colour = it) }
        ValueSlider("Camera move", if (draft.motion < 0.01f) "Off" else "${(draft.motion * 100).toInt()}%", draft.motion, 0f..2f, onFinished = { push(draft) }) { draft = draft.copy(motion = it) }
        ValueSlider("Speed", "%.2fx".format(draft.speed), draft.speed, 0.25f..2f, onFinished = { push(draft) }) { draft = draft.copy(speed = it) }
        ValueSlider("Glow", "${(draft.glow / 0.6f * 100).toInt()}", draft.glow, 0f..0.6f, onFinished = { push(draft) }) { draft = draft.copy(glow = it) }
        ValueSlider("Halation", "${(draft.halation / 0.5f * 100).toInt()}", draft.halation, 0f..0.5f, onFinished = { push(draft) }) { draft = draft.copy(halation = it) }
        ValueSlider("Mist", "${(draft.mist / 0.5f * 100).toInt()}", draft.mist, 0f..0.5f, onFinished = { push(draft) }) { draft = draft.copy(mist = it) }
        ValueSlider("Vignette", "${(draft.vignette / 0.6f * 100).toInt()}", draft.vignette, 0f..0.6f, onFinished = { push(draft) }) { draft = draft.copy(vignette = it) }
        ValueSlider("Grain", "${(draft.grain / 0.3f * 100).toInt()}", draft.grain, 0f..0.3f, onFinished = { push(draft) }) { draft = draft.copy(grain = it) }
        Text("Transition", fontSize = 13.sp, color = Muted, modifier = Modifier.padding(start = 20.dp, top = 6.dp, bottom = 4.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("None", draft.transitionType == "none") { draft = draft.copy(transitionType = "none"); push(draft) }
            if (a.template.transitions.isNotEmpty()) Pill("Template's", draft.transitionType == null) { draft = draft.copy(transitionType = null); push(draft) }
            listOf(TransitionType.LUMA, TransitionType.LIGHT_LEAK, TransitionType.FLARE, TransitionType.FLASH, TransitionType.WHIP,
                TransitionType.ZOOM_PUNCH, TransitionType.PUSH, TransitionType.FILM_BURN, TransitionType.DEFOCUS, TransitionType.GLASS).forEach { tt ->
                Pill(tt.label, draft.transitionType == tt.id) { draft = draft.copy(transitionType = tt.id); push(draft) }
            }
        }
        val tl = if (draft.transitionMs > 0) draft.transitionMs / 1000f else 0.7f
        ValueSlider("Transition length", "%.1f s".format(tl), tl, 0.2f..2f, onFinished = { push(draft) }) {
            draft = draft.copy(transitionMs = (it * 1000).toLong())
        }
        Row(Modifier.padding(start = 14.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Keep my frame", !draft.bars) { draft = draft.copy(bars = false); push(draft) }
            Pill("Cinema bars", draft.bars) { draft = draft.copy(bars = true); push(draft) }
        }
    }
}


// ---------------------------------------------------------------- Opening / interval / ending shots

enum class ShotKind(val label: String, val where: String) {
    OPENING("Opening shots", "start of the clip"),
    INTERVAL("Interval shots", "start of the clip — use between scenes"),
    ENDING("Ending shots", "end of the clip"),
}

/**
 * One key of a shot: at [at] (0..1 of the shot's window) the channel [id] gets [value] computed from
 * the clip's own value there ([base]) and its frame-filling scale ([fill], for tx.scale).
 */
class ShotKey(val id: String, val at: Float, val value: (base: Float, fill: Float, frameAspect: Float) -> Float)

class Shot(val name: String, val note: String, val kind: ShotKind, val seconds: Float, val keys: List<ShotKey>)

private fun k(id: String, at: Float, v: (Float, Float, Float) -> Float) = ShotKey(id, at, v)
private val BLACK = { b: Float, _: Float, _: Float -> b - 9f }       // exposure: fully black
private val SAME = { b: Float, _: Float, _: Float -> b }
private val SLIT = { _: Float, _: Float, _: Float -> 60f }            // bars: closed to a slit
private val OPEN = { _: Float, _: Float, a: Float -> a }               // bars: gone (frame aspect)
private val SCOPE = { _: Float, _: Float, _: Float -> 2.39f }
private fun zoom(f: Float) = { _: Float, fill: Float, _: Float -> fill * f }
private fun plus(d: Float) = { b: Float, _: Float, _: Float -> b + d }

val SHOTS = listOf(
    // ---------------------------------------------------------------- openings
    Shot("Fade up", "Rises out of black while the camera eases in.", ShotKind.OPENING, 4f, listOf(
        k("exposure", 0f, BLACK), k("exposure", 0.55f, SAME),
        k("tx.scale", 0f, zoom(1.0f)), k("tx.scale", 1f, zoom(1.06f)))),
    Shot("Letterbox reveal", "Black bars open from a thin slit to scope 2.39 as the scene appears.", ShotKind.OPENING, 4f, listOf(
        k("bars", 0f, SLIT), k("bars", 0.7f, SCOPE), k("exposure", 0f, plus(-3f)), k("exposure", 0.5f, SAME))),
    Shot("Curtain open", "Bars part to full frame, slow push-in.", ShotKind.OPENING, 3.5f, listOf(
        k("bars", 0f, SLIT), k("bars", 0.8f, OPEN), k("tx.scale", 0f, zoom(1.0f)), k("tx.scale", 1f, zoom(1.05f)))),
    Shot("Establishing drift", "Wide, slow pull back and glide across the scene, fading in.", ShotKind.OPENING, 5f, listOf(
        k("exposure", 0f, BLACK), k("exposure", 0.3f, SAME),
        k("tx.scale", 0f, zoom(1.16f)), k("tx.scale", 1f, zoom(1.03f)), k("tx.x", 0f, plus(0.04f)), k("tx.x", 1f, SAME))),
    Shot("Crane down", "Camera descends into the scene out of black.", ShotKind.OPENING, 4.5f, listOf(
        k("exposure", 0f, BLACK), k("exposure", 0.35f, SAME),
        k("tx.y", 0f, plus(0.06f)), k("tx.y", 1f, SAME), k("tx.scale", 0f, zoom(1.12f)), k("tx.scale", 1f, zoom(1.03f)))),
    Shot("Sunrise", "From a warm glow of light into the scene.", ShotKind.OPENING, 3.5f, listOf(
        k("exposure", 0f, plus(2.2f)), k("exposure", 0.6f, SAME), k("bloom", 0f, plus(0.5f)), k("bloom", 0.8f, SAME),
        k("temperature", 0f, plus(0.5f)), k("temperature", 1f, SAME))),
    Shot("Colour bloom", "Starts in black & white and blooms into colour.", ShotKind.OPENING, 3.5f, listOf(
        k("exposure", 0f, BLACK), k("exposure", 0.25f, SAME), k("saturation", 0f, { _, _, _ -> -1f }), k("saturation", 0.9f, SAME))),
    Shot("Dream open", "Out of soft white haze into focus.", ShotKind.OPENING, 3f, listOf(
        k("exposure", 0f, plus(3f)), k("exposure", 0.6f, SAME), k("mist", 0f, plus(0.6f)), k("mist", 0.9f, SAME))),
    // ---------------------------------------------------------------- intervals
    Shot("Dip from black", "A breath between scenes: in from black.", ShotKind.INTERVAL, 1.4f, listOf(
        k("exposure", 0f, BLACK), k("exposure", 1f, SAME))),
    Shot("Flash cut", "A bright white flash into the next scene.", ShotKind.INTERVAL, 0.6f, listOf(
        k("exposure", 0f, plus(3f)), k("exposure", 1f, SAME), k("bloom", 0f, plus(0.5f)), k("bloom", 1f, SAME))),
    Shot("Scope beat", "Bars squeeze in and settle — a chapter feel.", ShotKind.INTERVAL, 1.8f, listOf(
        k("bars", 0f, { _, _, _ -> 4f }), k("bars", 1f, SCOPE), k("exposure", 0f, plus(-2f)), k("exposure", 0.6f, SAME))),
    Shot("Punch in", "A quick push into the new scene.", ShotKind.INTERVAL, 1.2f, listOf(
        k("tx.scale", 0f, zoom(1.15f)), k("tx.scale", 1f, zoom(1.0f)))),
    Shot("Memory", "In from black & white haze, like a flashback.", ShotKind.INTERVAL, 2f, listOf(
        k("saturation", 0f, { _, _, _ -> -1f }), k("saturation", 1f, SAME), k("mist", 0f, plus(0.4f)), k("mist", 1f, SAME))),
    // ---------------------------------------------------------------- endings
    Shot("Fade out", "Slow pull back and fade to black.", ShotKind.ENDING, 4f, listOf(
        k("exposure", 0.45f, SAME), k("exposure", 1f, BLACK),
        k("tx.scale", 0f, zoom(1.06f)), k("tx.scale", 1f, zoom(1.0f)))),
    Shot("Letterbox close", "Bars close in to black — the classic movie ending.", ShotKind.ENDING, 4f, listOf(
        k("bars", 0f, SCOPE), k("bars", 0.85f, SLIT), k("exposure", 0.6f, SAME), k("exposure", 1f, plus(-4f)))),
    Shot("Crane up", "The camera rises away as the scene fades.", ShotKind.ENDING, 5f, listOf(
        k("tx.y", 0f, SAME), k("tx.y", 1f, plus(-0.06f)), k("tx.scale", 0f, zoom(1.03f)), k("tx.scale", 1f, zoom(1.14f)),
        k("exposure", 0.5f, SAME), k("exposure", 1f, BLACK))),
    Shot("Drain to memory", "Colour drains to black & white, then fades out.", ShotKind.ENDING, 5f, listOf(
        k("saturation", 0f, SAME), k("saturation", 0.6f, { _, _, _ -> -1f }), k("exposure", 0.6f, SAME), k("exposure", 1f, BLACK))),
    Shot("Into the light", "Fades up into soft white light.", ShotKind.ENDING, 3.5f, listOf(
        k("exposure", 0.2f, SAME), k("exposure", 1f, plus(3.5f)), k("mist", 0.2f, SAME), k("mist", 1f, plus(0.6f)),
        k("bloom", 0.2f, SAME), k("bloom", 1f, plus(0.5f)))),
    Shot("Sunset fade", "Warms to golden glow, then sinks into black.", ShotKind.ENDING, 5f, listOf(
        k("temperature", 0f, SAME), k("temperature", 0.6f, plus(0.5f)), k("bloom", 0f, SAME), k("bloom", 0.6f, plus(0.3f)),
        k("exposure", 0.55f, SAME), k("exposure", 1f, BLACK))),
)

@Composable
fun ShotsSection(vm: EditorViewModel) {
    ShotKind.entries.forEach { kind ->
        Text(kind.label, fontSize = 12.sp, color = White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 18.dp, top = 12.dp, bottom = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SHOTS.filter { it.kind == kind }.forEach { s ->
                Column(
                    Modifier.width(150.dp).height(104.dp).clip(RoundedCornerShape(14.dp)).background(ChipBg)
                        .clickable { vm.applyShot(s) }.padding(12.dp),
                ) {
                    Text(s.name, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = White, maxLines = 1)
                    Text(s.note, fontSize = 11.sp, color = Muted, lineHeight = 14.sp, maxLines = 3, modifier = Modifier.padding(top = 3.dp))
                    Spacer(Modifier.weight(1f))
                    Text("%.1f s".format(s.seconds), fontSize = 10.sp, color = Dim)
                }
            }
        }
    }
}
