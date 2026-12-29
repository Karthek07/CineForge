package com.cineforge.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke

/** Line icons drawn on a 24-unit grid (no icon library needed). */
enum class Glyph {
    ADD, MUSIC, SPLIT, FILTERS, ADJUST, HSL, WHEELS, EFFECTS, LENS, CINEMA, TRIM, SPEED, VOLUME,
    DUPLICATE, LEFT, RIGHT, DELETE, FADE, POSITION, MIC, FOLDER, EXTRACT, AI, CLOSE, PLAY, PAUSE,
    UNDO, REDO, COMPARE, CHECK, BACK, SETTINGS, RATIO, MORE, SEARCH, TRANSITION,
    CURVES, MASK, PRESET, COPY, PASTE, TRANSFORM, KEYFRAME, STABILIZE,
    CROP, ROTATE, FLIP_H, FLIP_V, LEVEL, KEY_H, KEY_V, EXPAND, EYE, EYE_OFF,
    MAGNET, FIT, STEP_BACK, STEP_FWD, TO_CUT, LOCK, UNLOCK, MARKER, COMPOUND, REVERSE, LAYERS, PICK, MUTE, CAPTION, TEXT, PERSON, CUBE, WAVE, TITLE,
}

@Composable
fun GlyphIcon(glyph: Glyph, modifier: Modifier, color: Color = White, strokeWidth: Float = 1.8f) {
    Canvas(modifier) {
        val u = size.minDimension / 24f
        val s = Stroke(width = strokeWidth * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun p(x: Float, y: Float) = Offset(x * u, y * u)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float, w: Float = strokeWidth) =
            drawLine(color, p(x1, y1), p(x2, y2), w * u, StrokeCap.Round)
        fun circle(x: Float, y: Float, r: Float, fill: Boolean = false) =
            if (fill) drawCircle(color, r * u, p(x, y)) else drawCircle(color, r * u, p(x, y), style = s)
        fun path(fill: Boolean = false, block: Path.() -> Unit) {
            val pa = Path().apply(block)
            if (fill) drawPath(pa, color) else drawPath(pa, color, style = s)
        }
        fun Path.m(x: Float, y: Float) = moveTo(x * u, y * u)
        fun Path.l(x: Float, y: Float) = lineTo(x * u, y * u)
        fun arc(x: Float, y: Float, w: Float, h: Float, start: Float, sweep: Float) =
            drawArc(color, start, sweep, false, p(x, y), Size(w * u, h * u), style = s)

        when (glyph) {
            Glyph.ADD -> { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) }
            Glyph.MUSIC -> { path { m(9f, 18f); l(9f, 6f); l(19f, 4f); l(19f, 16f) }; circle(7f, 18f, 2f); circle(17f, 16f, 2f) }
            Glyph.SPLIT -> { circle(6f, 6f, 2.5f); circle(6f, 18f, 2.5f); line(8.2f, 7.6f, 20f, 18f); line(8.2f, 16.4f, 20f, 6f) }
            Glyph.FILTERS -> { circle(9f, 9f, 4.5f); circle(15f, 9f, 4.5f); circle(12f, 14.5f, 4.5f) }
            Glyph.ADJUST -> {
                line(4f, 7f, 20f, 7f); line(4f, 12f, 20f, 12f); line(4f, 17f, 20f, 17f)
                listOf(9f to 7f, 15f to 12f, 11f to 17f).forEach { (x, y) ->
                    drawCircle(ChipBg, 2.2f * u, p(x, y)); circle(x, y, 2f)
                }
            }
            Glyph.HSL -> { circle(12f, 12f, 8f); line(12f, 4f, 12f, 20f); line(5.1f, 8f, 18.9f, 16f); line(5.1f, 16f, 18.9f, 8f) }
            Glyph.WHEELS -> { circle(12f, 12f, 8f); circle(15f, 9f, 1.5f, fill = true); line(10f, 12f, 14f, 12f); line(12f, 10f, 12f, 14f) }
            Glyph.EFFECTS, Glyph.AI -> {
                path(fill = true) {
                    m(11f, 3f); quadraticTo(11f * u, 9f * u, 17f * u, 9f * u)
                    quadraticTo(11f * u, 9f * u, 11f * u, 15f * u)
                    quadraticTo(11f * u, 9f * u, 5f * u, 9f * u)
                    quadraticTo(11f * u, 9f * u, 11f * u, 3f * u); close()
                }
                path(fill = true) {
                    m(18f, 14f); quadraticTo(18f * u, 16.4f * u, 20.4f * u, 16.4f * u)
                    quadraticTo(18f * u, 16.4f * u, 18f * u, 18.8f * u)
                    quadraticTo(18f * u, 16.4f * u, 15.6f * u, 16.4f * u)
                    quadraticTo(18f * u, 16.4f * u, 18f * u, 14f * u); close()
                }
            }
            Glyph.LENS -> { circle(12f, 12f, 8f); circle(12f, 12f, 3.5f) }
            Glyph.CINEMA, Glyph.RATIO -> {
                drawRoundRect(color, p(3f, 6f), Size(18f * u, 12f * u), CornerRadius(1.5f * u), style = s)
                line(3f, 9f, 21f, 9f); line(3f, 15f, 21f, 15f)
            }
            Glyph.TRIM -> { path { m(8f, 4f); l(5f, 4f); l(5f, 20f); l(8f, 20f) }; path { m(16f, 4f); l(19f, 4f); l(19f, 20f); l(16f, 20f) }; line(12f, 8f, 12f, 16f) }
            Glyph.SPEED -> { arc(4f, 5f, 16f, 16f, 160f, 220f); line(12f, 13f, 16f, 9f) }
            Glyph.VOLUME -> {
                path(fill = true) { m(4f, 10f); l(8f, 10f); l(13f, 6f); l(13f, 18f); l(8f, 14f); l(4f, 14f); close() }
                arc(12.5f, 8.5f, 7f, 7f, -55f, 110f); arc(11f, 5.5f, 13f, 13f, -55f, 110f)
            }
            Glyph.DUPLICATE -> {
                drawRoundRect(color, p(8f, 8f), Size(12f * u, 12f * u), CornerRadius(2f * u), style = s)
                path { m(16f, 8f); l(16f, 4f); l(4f, 4f); l(4f, 16f); l(8f, 16f) }
            }
            Glyph.LEFT, Glyph.BACK -> path { m(15f, 6f); l(9f, 12f); l(15f, 18f) }
            Glyph.RIGHT -> path { m(9f, 6f); l(15f, 12f); l(9f, 18f) }
            Glyph.DELETE -> { line(5f, 7f, 19f, 7f); path { m(10f, 7f); l(10f, 4f); l(14f, 4f); l(14f, 7f) }; path { m(7f, 7f); l(8f, 20f); l(16f, 20f); l(17f, 7f) } }
            Glyph.FADE -> path { m(3f, 18f); l(9f, 6f); l(15f, 6f); l(21f, 18f) }
            Glyph.POSITION -> { line(4f, 12f, 20f, 12f); path { m(7f, 9f); l(4f, 12f); l(7f, 15f) }; path { m(17f, 9f); l(20f, 12f); l(17f, 15f) } }
            Glyph.MIC -> {
                drawRoundRect(color, p(9f, 3f), Size(6f * u, 11f * u), CornerRadius(3f * u), style = s)
                arc(5.5f, 4.5f, 13f, 13f, 0f, 180f); line(12f, 17.5f, 12f, 21f)
            }
            Glyph.FOLDER -> path { m(3f, 6f); l(9f, 6f); l(11f, 8f); l(21f, 8f); l(21f, 19f); l(3f, 19f); close() }
            Glyph.EXTRACT -> {
                drawRoundRect(color, p(4f, 4f), Size(16f * u, 10f * u), CornerRadius(1.5f * u), style = s)
                line(12f, 14f, 12f, 21f); path { m(9f, 18f); l(12f, 21f); l(15f, 18f) }
            }
            Glyph.CLOSE -> { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
            Glyph.PLAY -> path(fill = true) { m(7f, 4.5f); l(19.5f, 12f); l(7f, 19.5f); close() }
            Glyph.PAUSE -> {
                drawRoundRect(color, p(6f, 5f), Size(4f * u, 14f * u), CornerRadius(1f * u))
                drawRoundRect(color, p(14f, 5f), Size(4f * u, 14f * u), CornerRadius(1f * u))
            }
            Glyph.UNDO -> { path { m(9f, 14f); l(4f, 9f); l(9f, 4f) }; path { m(4f, 9f); l(14f, 9f); quadraticTo(20f * u, 9f * u, 20f * u, 15f * u); quadraticTo(20f * u, 21f * u, 14f * u, 21f * u); l(11f, 21f) } }
            Glyph.REDO -> { path { m(15f, 14f); l(20f, 9f); l(15f, 4f) }; path { m(20f, 9f); l(10f, 9f); quadraticTo(4f * u, 9f * u, 4f * u, 15f * u); quadraticTo(4f * u, 21f * u, 10f * u, 21f * u); l(13f, 21f) } }
            Glyph.COMPARE -> { circle(12f, 12f, 8f); drawArc(color, 90f, 180f, true, p(4f, 4f), Size(16f * u, 16f * u)) }
            Glyph.EYE, Glyph.EYE_OFF -> {
                path { m(2.5f, 12f); cubicTo(6f * u, 5.5f * u, 18f * u, 5.5f * u, 21.5f * u, 12f * u); cubicTo(18f * u, 18.5f * u, 6f * u, 18.5f * u, 2.5f * u, 12f * u); close() }
                circle(12f, 12f, 3f)
                if (glyph == Glyph.EYE_OFF) line(4f, 4f, 20f, 20f)
            }
            Glyph.CHECK -> path { m(5f, 12.5f); l(9.5f, 17f); l(19f, 7f) }
            Glyph.SETTINGS -> { line(4f, 7f, 20f, 7f); line(4f, 12f, 20f, 12f); line(4f, 17f, 20f, 17f) }
            Glyph.MORE -> { circle(6f, 12f, 1.6f, true); circle(12f, 12f, 1.6f, true); circle(18f, 12f, 1.6f, true) }
            Glyph.SEARCH -> { circle(10.5f, 10.5f, 6.5f); line(15.5f, 15.5f, 20f, 20f) }
            Glyph.TRANSITION -> {
                path { m(3f, 7f); l(10f, 7f); l(10f, 17f); l(3f, 17f); close() }
                path { m(14f, 7f); l(21f, 7f); l(21f, 17f); l(14f, 17f); close() }
                path(fill = true) { m(12f, 9f); l(14.5f, 12f); l(12f, 15f); l(9.5f, 12f); close() }
            }
            Glyph.TRANSFORM -> {
                path { m(6f, 4f); l(4f, 4f); l(4f, 6f) }; path { m(18f, 4f); l(20f, 4f); l(20f, 6f) }
                path { m(6f, 20f); l(4f, 20f); l(4f, 18f) }; path { m(18f, 20f); l(20f, 20f); l(20f, 18f) }
                path { m(8.5f, 8.5f); l(15.5f, 8.5f); l(15.5f, 15.5f); l(8.5f, 15.5f); close() }
            }
            Glyph.STABILIZE -> {
                path { m(7f, 7f); l(17f, 7f); l(17f, 17f); l(7f, 17f); close() }
                circle(12f, 12f, 2.2f)
                path { m(3f, 9f); quadraticTo(1.5f * u, 12f * u, 3f * u, 15f * u) }
                path { m(21f, 9f); quadraticTo(22.5f * u, 12f * u, 21f * u, 15f * u) }
            }
            Glyph.CROP -> {
                path { m(7f, 3f); l(7f, 17f); l(21f, 17f) }
                path { m(3f, 7f); l(17f, 7f); l(17f, 21f) }
            }
            Glyph.ROTATE -> {
                path { m(5f, 9f); l(5f, 20f); l(16f, 20f); l(16f, 9f); close() }
                path { m(9f, 5f); quadraticTo(16f * u, 3f * u, 19f * u, 8f * u) }
                path { m(19.5f, 4.5f); l(19f, 8f); l(15.5f, 7.5f) }
            }
            Glyph.FLIP_H -> {
                line(12f, 3f, 12f, 21f, 1.2f)
                path { m(9f, 6f); l(3f, 18f); l(9f, 18f); close() }
                path(fill = true) { m(15f, 6f); l(21f, 18f); l(15f, 18f); close() }
            }
            Glyph.FLIP_V -> {
                line(3f, 12f, 21f, 12f, 1.2f)
                path { m(6f, 9f); l(18f, 3f); l(18f, 9f); close() }
                path(fill = true) { m(6f, 15f); l(18f, 21f); l(18f, 15f); close() }
            }
            Glyph.LEVEL -> {
                circle(12f, 12f, 8.5f)
                line(5f, 14f, 19f, 10f)
                line(12f, 3.5f, 12f, 6f); line(12f, 18f, 12f, 20.5f)
            }
            Glyph.EXPAND -> {
                path { m(4f, 9f); l(4f, 4f); l(9f, 4f) }; path { m(15f, 4f); l(20f, 4f); l(20f, 9f) }
                path { m(20f, 15f); l(20f, 20f); l(15f, 20f) }; path { m(9f, 20f); l(4f, 20f); l(4f, 15f) }
            }
            Glyph.MAGNET -> {
                path { m(5f, 4f); l(5f, 12f); cubicTo(5f * u, 21.5f * u, 19f * u, 21.5f * u, 19f * u, 12f * u); l(19f, 4f); l(14.5f, 4f); l(14.5f, 12f); cubicTo(14.5f * u, 15.5f * u, 9.5f * u, 15.5f * u, 9.5f * u, 12f * u); l(9.5f, 4f); close() }
                line(5f, 8f, 9.5f, 8f); line(14.5f, 8f, 19f, 8f)
            }
            Glyph.FIT -> { line(3f, 5f, 3f, 19f); line(21f, 5f, 21f, 19f); line(6.5f, 12f, 17.5f, 12f)
                path { m(9.5f, 9f); l(6.5f, 12f); l(9.5f, 15f) }; path { m(14.5f, 9f); l(17.5f, 12f); l(14.5f, 15f) } }
            Glyph.STEP_BACK -> { path(fill = true) { m(16f, 6f); l(8f, 12f); l(16f, 18f); close() }; line(19f, 6.5f, 19f, 17.5f) }
            Glyph.STEP_FWD -> { path(fill = true) { m(8f, 6f); l(16f, 12f); l(8f, 18f); close() }; line(5f, 6.5f, 5f, 17.5f) }
            Glyph.TO_CUT -> { path(fill = true) { m(19f, 6f); l(10f, 12f); l(19f, 18f); close() }; line(6f, 6f, 6f, 18f, 2.4f) }
            Glyph.LOCK, Glyph.UNLOCK -> {
                path(fill = glyph == Glyph.LOCK) { m(5.5f, 11f); l(18.5f, 11f); l(18.5f, 20f); l(5.5f, 20f); close() }
                if (glyph == Glyph.LOCK) path { m(8.5f, 11f); l(8.5f, 8f); cubicTo(8.5f * u, 3f * u, 15.5f * u, 3f * u, 15.5f * u, 8f * u); l(15.5f, 11f) }
                else path { m(8.5f, 11f); l(8.5f, 7f); cubicTo(8.5f * u, 2f * u, 15.5f * u, 2f * u, 15.5f * u, 7f * u) }
            }
            Glyph.MARKER -> path { m(6f, 3.5f); l(18f, 3.5f); l(18f, 14f); l(12f, 20.5f); l(6f, 14f); close() }
            Glyph.COMPOUND -> { path { m(3f, 8f); l(21f, 8f); l(21f, 20f); l(3f, 20f); close() }; line(12f, 8f, 12f, 20f); line(5.5f, 4.5f, 18.5f, 4.5f) }
            Glyph.REVERSE -> { path { m(11f, 6f); l(4f, 12f); l(11f, 18f); close() }; path { m(20f, 6f); l(13f, 12f); l(20f, 18f); close() } }
            Glyph.LAYERS -> { path { m(12f, 3.5f); l(21f, 8.5f); l(12f, 13.5f); l(3f, 8.5f); close() }; path { m(3f, 13f); l(12f, 18f); l(21f, 13f) } }
            Glyph.PICK -> { path { m(4f, 4f); l(20f, 4f); l(20f, 20f); l(4f, 20f); close() }; path { m(8f, 12f); l(11f, 15.2f); l(16.5f, 8.8f) } }
            Glyph.MUTE -> { path { m(4f, 9f); l(8f, 9f); l(12.5f, 5f); l(12.5f, 19f); l(8f, 15f); l(4f, 15f); close() }; line(16f, 9.5f, 21f, 14.5f); line(21f, 9.5f, 16f, 14.5f) }
            Glyph.CAPTION -> { path { m(3f, 5f); l(21f, 5f); l(21f, 19f); l(3f, 19f); close() }; line(6.5f, 12f, 11f, 12f); line(13.5f, 12f, 17.5f, 12f); line(6.5f, 15.5f, 14f, 15.5f) }
            Glyph.TEXT -> { line(4f, 6f, 20f, 6f); line(4f, 10.5f, 20f, 10.5f); line(4f, 15f, 12f, 15f); line(14.5f, 13f, 20f, 18.5f); line(20f, 13f, 14.5f, 18.5f) }
            Glyph.TITLE -> { drawRoundRect(color, p(3f, 3f), Size(18f * u, 18f * u), androidx.compose.ui.geometry.CornerRadius(4f * u), style = s); line(8f, 8.5f, 16f, 8.5f); line(12f, 8.5f, 12f, 16.5f) }
            Glyph.PERSON -> { circle(12f, 7.5f, 3.6f); path { m(4.5f, 20.5f); cubicTo(5f * u, 11.5f * u, 19f * u, 11.5f * u, 19.5f * u, 20.5f * u) } }
            Glyph.CUBE -> { path { m(12f, 3f); l(20f, 7.5f); l(20f, 16.5f); l(12f, 21f); l(4f, 16.5f); l(4f, 7.5f); close() }; path { m(4f, 7.5f); l(12f, 12f); l(20f, 7.5f) }; line(12f, 12f, 12f, 21f) }
            Glyph.WAVE -> { line(4f, 10f, 4f, 14f); line(8f, 6.5f, 8f, 17.5f); line(12f, 3.5f, 12f, 20.5f); line(16f, 7.5f, 16f, 16.5f); line(20f, 10f, 20f, 14f) }
            Glyph.KEY_H -> path { m(4f, 6f); l(20f, 3f); l(20f, 21f); l(4f, 18f); close() }
            Glyph.KEY_V -> path { m(6f, 4f); l(18f, 4f); l(21f, 20f); l(3f, 20f); close() }
            Glyph.KEYFRAME -> path { m(12f, 4f); l(20f, 12f); l(12f, 20f); l(4f, 12f); close() }
            Glyph.CURVES -> {
                line(4f, 4f, 4f, 20f, 1.2f); line(4f, 20f, 20f, 20f, 1.2f)
                path { m(4f, 19f); cubicTo(11f * u, 19f * u, 12f * u, 5f * u, 20f * u, 5f * u) }
                circle(9.6f, 14.6f, 1.6f, fill = true); circle(14.6f, 8.2f, 1.6f, fill = true)
            }
            Glyph.MASK -> {
                path { m(3f, 5f); l(21f, 5f); l(21f, 19f); l(3f, 19f); close() }
                circle(12f, 12f, 4.5f, fill = true)
            }
            Glyph.PRESET -> {
                path { m(6f, 4f); l(18f, 4f); l(18f, 20f); l(12f, 15.5f); l(6f, 20f); close() }
                line(9f, 8.5f, 15f, 8.5f)
            }
            Glyph.COPY -> {
                path { m(8f, 8f); l(19f, 8f); l(19f, 20f); l(8f, 20f); close() }
                path { m(5f, 16f); l(5f, 4f); l(15f, 4f) }
            }
            Glyph.PASTE -> {
                path { m(6f, 6f); l(18f, 6f); l(18f, 20f); l(6f, 20f); close() }
                path { m(9f, 4f); l(15f, 4f); l(15f, 8f); l(9f, 8f); close() }
                line(9f, 13f, 15f, 13f); line(9f, 16.5f, 13f, 16.5f)
            }
        }
    }
}

@Suppress("unused")
private fun DrawScope.unused() = Unit
