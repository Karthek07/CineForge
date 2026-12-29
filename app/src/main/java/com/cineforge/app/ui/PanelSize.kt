package com.cineforge.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** The tallest a tool panel gets; the picture above keeps the rest. */
internal const val PANEL_MAX = 312

/** Panels that need a set height (canvases, lists); all others fit themselves to what is in them and never shrink while open. */
@Composable
internal fun panelHeight(t: Tool, most: Int = PANEL_MAX): Modifier {
    val fixed = when (t) { Tool.WHEELS -> when (gradeTab ?: gradeRoomTab) { 0 -> 288; 3 -> 340; else -> PANEL_MAX }; Tool.VOICE -> PANEL_MAX; Tool.CURVES, Tool.KEYFRAMES -> 330; else -> 0 }
    if (fixed > 0) return Modifier.height(fixed.dp)
    val d = LocalDensity.current; var seen by remember(t) { mutableIntStateOf(0) }
    return Modifier.heightIn(min = with(d) { minOf(seen.toDp(), most.dp) }, max = most.dp).onSizeChanged { if (it.height > seen) seen = it.height }
}

/**
 * A panel as tall as what is in it, up to the room it gets; then it scrolls, and fades out at the bottom so a row that
 * goes on below never looks cut off.
 */
internal fun Modifier.panelScroll(over: Color = PanelBg, fade: Int = 34, end: Int = 10): Modifier = composed {
    val s = rememberScrollState()
    fillMaxWidth().drawWithContent {
        drawContent()
        val h = fade.dp.toPx()
        if (s.canScrollForward) drawRect(Brush.verticalGradient(listOf(over.copy(alpha = 0f), over), startY = size.height - h, endY = size.height), Offset(0f, size.height - h), Size(size.width, h))
    }.verticalScroll(s).padding(bottom = end.dp)
}
