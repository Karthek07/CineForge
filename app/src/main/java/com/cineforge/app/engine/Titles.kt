package com.cineforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Cinematic titles rendered as transparent PNGs (full frame, 3840 wide) that go on an overlay track.
 * Film typography: wide letter-spacing, thin weights, soft shadow, everything inside the 2.39 safe area.
 */
object Titles {
    enum class Style(val label: String, val hint1: String, val hint2: String, val push: Boolean, val def1: String, val def2: String) {
        FEATURE("Feature title", "Title", "Subtitle (optional)", true, "THE LAST LIGHT", ""),
        EPIC("Epic serif", "Title", "Line under (optional)", true, "NORTHBOUND", "A JOURNEY"),
        TRAILER("Trailer card", "Card text", "Second line (optional)", true, "THIS SUMMER", ""),
        CREDIT("Opening credit", "Small line", "Name", true, "A FILM BY", "YOUR NAME"),
        CHAPTER("Chapter card", "Chapter", "Chapter title", false, "CHAPTER ONE", "The Road North"),
        LOCATION("Location", "Place", "Time / detail (optional)", false, "REYKJAVÍK, ICELAND", "DAY 3 · 05:42"),
        LOWER_THIRD("Lower third", "Name", "Role", false, "Karthek", "Director"),
        MINIMAL("Minimal", "Text", "Second line (optional)", false, "somewhere in between", ""),
        CRAWL("End credits", "Title (optional)", "", false, "", ""),
        /** Auto captions (second line = style: "", "cinema", "bold"). */
        CAPTION("Caption", "Text", "", false, "", ""),
    }

    const val W = 3840

    private fun tf(family: Typeface, weight: Int, italic: Boolean = false): Typeface = Typeface.create(family, weight, italic)

    private fun paint(face: Typeface, size: Float, spacing: Float, alpha: Int = 255, h: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = face; textSize = size; letterSpacing = spacing; color = Color.argb(alpha, 255, 255, 255)
        setShadowLayer(h * 0.006f, 0f, h * 0.0015f, Color.argb(120, 0, 0, 0))
    }

    /** Shrinks [p] until [text] fits in [maxW]. */
    private fun fit(p: Paint, text: String, maxW: Float) {
        var w = p.measureText(text)
        while (w > maxW && p.textSize > 8f) { p.textSize *= 0.94f; w = p.measureText(text) }
    }

    /** Draws centred, compensating the trailing letter-spacing so wide-tracked text is truly centred. */
    private fun Canvas.centred(text: String, cx: Float, y: Float, p: Paint) {
        val w = p.measureText(text) - p.letterSpacing * p.textSize
        put(text, cx - w / 2f, y, p)
    }

    /** Where every letter of the title being drawn stands (x0, x1, y0, y1 in 0..1), for the letter animations. */
    private val letters = ThreadLocal<ArrayList<Float>?>()

    private fun Canvas.put(text: String, x: Float, y: Float, p: Paint) {
        drawText(text, x, y, p)
        val out = letters.get() ?: return
        // Cells meet halfway between two letters; the outer ones keep room for shadows and swashes.
        val it = java.text.BreakIterator.getCharacterInstance(); it.setText(text)
        val cuts = ArrayList<Int>(); var i = it.first(); while (i != java.text.BreakIterator.DONE) { cuts += i; i = it.next() }
        val room = p.textSize * 0.45f
        for (k in 0 until cuts.size - 1) {
            val a = x + p.getRunAdvance(text, 0, text.length, 0, text.length, false, cuts[k]); val b = x + p.getRunAdvance(text, 0, text.length, 0, text.length, false, cuts[k + 1])
            if (text.substring(cuts[k], cuts[k + 1]).isBlank()) continue
            out += ((if (k == 0) a - room else a) / width).coerceIn(0f, 1f); out += ((if (k == cuts.size - 2) b + room else b) / width).coerceIn(0f, 1f)
            out += ((y - p.textSize * 1.0f) / height).coerceIn(0f, 1f); out += ((y + p.textSize * 0.33f) / height).coerceIn(0f, 1f)
        }
    }

    /** A caption whose words can move by themselves: the picture and one cell (x0, x1, y0, y1) per word. */
    fun captionWords(ctx: Context, words: List<String>, big: Boolean, aspect: Float): Pair<File, List<Float>> {
        val w = 2160; val h = (w / aspect).roundToInt().coerceIn(100, 8192)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(bmp)
        val tall = aspect < 1f
        val hs = min(h.toFloat(), w / 1.7778f)
        val size = if (big) hs * (if (tall) 0.115f else 0.1f) else hs * (if (tall) 0.078f else 0.058f)
        val p = paint(tf(Typeface.SANS_SERIF, if (big) 900 else 800), size, 0f, h = h)
        p.setShadowLayer(size * 0.16f, 0f, size * 0.04f, Color.argb(230, 0, 0, 0))
        // One or two lines, balanced; smaller when even two don't fit.
        val maxW = w * (if (tall) 0.86f else 0.78f)
        fun gap() = p.textSize * 0.3f
        fun width(l: List<String>) = l.sumOf { p.measureText(it).toDouble() }.toFloat() + gap() * (l.size - 1)
        var rows = listOf(words)
        if (width(words) > maxW && words.size > 1) {
            val cut = (1 until words.size).minByOrNull { k -> max(width(words.take(k)), width(words.drop(k))) }!!
            rows = listOf(words.take(cut), words.drop(cut))
        }
        while (rows.any { width(it) > maxW } && p.textSize > 10f) p.textSize *= 0.95f
        val cy = h / 2f
        val bottom = if (big) cy + p.textSize * 0.36f else cy + min(h / 2f, w / 2.39f / 2f) * 0.78f - hs * 0.02f
        val lh = p.textSize * 1.28f
        val out = ArrayList<Float>()
        rows.forEachIndexed { r, row ->
            val y = bottom - (rows.size - 1 - r) * lh
            var x = w / 2f - width(row) / 2
            for (t in row) {
                c.drawText(t, x, y, p)
                val tw = p.measureText(t); val m = gap() / 2
                out += ((x - m) / w).coerceIn(0f, 1f); out += ((x + tw + m) / w).coerceIn(0f, 1f)
                out += ((y - p.textSize * 0.95f) / h).coerceIn(0f, 1f); out += ((y + p.textSize * 0.32f) / h).coerceIn(0f, 1f)
                x += tw + gap()
            }
        }
        return save(ctx, bmp) to out
    }

    /** [render], with the place of every letter. */
    fun renderWithLetters(ctx: Context, style: Style, l1: String, l2: String, aspect: Float): Pair<File, List<Float>> {
        val l = ArrayList<Float>(); letters.set(l)
        val b = try { draw(style, l1, l2, aspect, W) } finally { letters.set(null) }
        return save(ctx, b) to l.toList()
    }

    fun render(ctx: Context, style: Style, l1: String, l2: String, aspect: Float): File = save(ctx, draw(style, l1, l2, aspect, W))
    fun render(ctx: Context, style: Style, l1: String, l2: String, aspect: Float, w: Int): File = save(ctx, draw(style, l1, l2, aspect, w))

    /** The title drawn on a transparent bitmap [w] wide (all sizes scale with it). */
    fun draw(style: Style, l1: String, l2: String, aspect: Float, w: Int): Bitmap {
        val h = (w / aspect).roundToInt().coerceIn(100, 8192)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = w / 2f; val cy = h / 2f
        val hs = min(h.toFloat(), w / 1.7778f)          // type scale from the 16:9 equivalent height
        val maxW = w * 0.82f
        // Bottom of the 2.39 picture area, so lower text never sits under cinema bars.
        val safeBottom = cy + min(h / 2f, w / 2.39f / 2f) * 0.78f
        val left = w * 0.08f
        val sans = Typeface.SANS_SERIF; val serif = Typeface.SERIF; val mono = Typeface.MONOSPACE
        when (style) {
            Style.FEATURE -> {
                val p = paint(tf(sans, 200), hs * 0.085f, 0.42f, h = h); fit(p, l1.uppercase(), maxW)
                c.centred(l1.uppercase(), cx, cy + p.textSize * 0.35f, p)
                if (l2.isNotBlank()) { val q = paint(tf(sans, 300), hs * 0.022f, 0.55f, 210, h); fit(q, l2.uppercase(), maxW); c.centred(l2.uppercase(), cx, cy + p.textSize * 0.35f + hs * 0.075f, q) }
            }
            Style.EPIC -> {
                val p = paint(tf(serif, 500), hs * 0.095f, 0.16f, h = h); fit(p, l1.uppercase(), maxW)
                c.centred(l1.uppercase(), cx, cy + p.textSize * 0.33f, p)
                if (l2.isNotBlank()) {
                    val q = paint(tf(serif, 400), hs * 0.024f, 0.5f, 220, h); fit(q, l2.uppercase(), maxW * 0.6f)
                    val y = cy + p.textSize * 0.33f + hs * 0.08f
                    c.centred(l2.uppercase(), cx, y, q)
                    val tw = q.measureText(l2.uppercase()) / 2f + hs * 0.03f
                    val r = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 255, 255, 255); strokeWidth = max(2f, hs * 0.0018f) }
                    val ly = y - q.textSize * 0.33f
                    c.drawLine(cx - tw - hs * 0.08f, ly, cx - tw, ly, r); c.drawLine(cx + tw, ly, cx + tw + hs * 0.08f, ly, r)
                }
            }
            Style.TRAILER -> {
                val p = paint(tf(serif, 400), hs * 0.06f, 0.26f, h = h); fit(p, l1.uppercase(), maxW)
                val y0 = if (l2.isBlank()) cy + p.textSize * 0.33f else cy - hs * 0.01f
                c.centred(l1.uppercase(), cx, y0, p)
                if (l2.isNotBlank()) { val q = paint(tf(serif, 400), hs * 0.06f, 0.26f, h = h); q.textSize = p.textSize; c.centred(l2.uppercase(), cx, y0 + p.textSize * 1.35f, q) }
            }
            Style.CREDIT -> {
                val q = paint(tf(sans, 300), hs * 0.018f, 0.6f, 200, h); fit(q, l1.uppercase(), maxW)
                val p = paint(tf(sans, 200), hs * 0.055f, 0.36f, h = h); fit(p, l2.uppercase(), maxW)
                c.centred(l1.uppercase(), cx, cy - hs * 0.035f, q)
                c.centred(l2.uppercase(), cx, cy + p.textSize * 0.9f, p)
            }
            Style.CHAPTER -> {
                val q = paint(tf(sans, 300), hs * 0.02f, 0.65f, 200, h); fit(q, l1.uppercase(), maxW)
                val p = paint(tf(serif, 400, italic = true), hs * 0.065f, 0.02f, h = h); fit(p, l2, maxW)
                c.centred(l1.uppercase(), cx, cy - hs * 0.05f, q)
                c.centred(l2, cx, cy + p.textSize * 0.55f, p)
            }
            Style.LOCATION -> {
                val p = paint(tf(mono, 400), hs * 0.03f, 0.12f, h = h); fit(p, l1.uppercase(), maxW)
                val q = paint(tf(mono, 400), hs * 0.02f, 0.12f, 200, h)
                val y = if (l2.isBlank()) safeBottom else safeBottom - hs * 0.04f
                c.put(l1.uppercase(), left, y, p)
                if (l2.isNotBlank()) c.put(l2.uppercase(), left, y + hs * 0.042f, q)
            }
            Style.LOWER_THIRD -> {
                val p = paint(tf(sans, 500), hs * 0.038f, 0.02f, h = h); fit(p, l1, maxW * 0.6f)
                val q = paint(tf(sans, 300), hs * 0.019f, 0.35f, 210, h)
                val y = safeBottom - hs * 0.04f
                val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = max(3f, hs * 0.003f) }
                c.drawLine(left - hs * 0.022f, y - p.textSize * 0.85f, left - hs * 0.022f, y + hs * 0.05f, bar)
                c.put(l1, left, y, p)
                if (l2.isNotBlank()) c.put(l2.uppercase(), left, y + hs * 0.045f, q)
            }
            Style.MINIMAL -> {
                val p = paint(tf(sans, 300), hs * 0.045f, 0.06f, h = h); fit(p, l1, maxW)
                c.centred(l1, cx, cy + p.textSize * 0.33f, p)
                if (l2.isNotBlank()) { val q = paint(tf(sans, 300), hs * 0.024f, 0.1f, 200, h); fit(q, l2, maxW); c.centred(l2, cx, cy + p.textSize * 0.33f + hs * 0.06f, q) }
            }
            Style.CRAWL -> {}
            Style.CAPTION -> {
                // Subtitles: bottom centre, inside the safe area; "cinema" = soft yellow serif-free italic, "bold" = big with a box.
                val bold = l2 == "bold"; val cinema = l2 == "cinema"
                val p = paint(tf(sans, if (bold) 700 else 500, italic = false), hs * (if (bold) 0.052f else 0.042f), 0.01f, h = h)
                if (cinema) p.color = Color.rgb(255, 236, 170)
                fit(p, l1, maxW)
                val y = safeBottom - hs * 0.02f
                if (bold) {
                    val tw = p.measureText(l1); val pad = hs * 0.018f
                    val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 0, 0, 0) }
                    c.drawRoundRect(cx - tw / 2 - pad, y - p.textSize - pad * 0.4f, cx + tw / 2 + pad, y + pad * 0.9f, pad, pad, box)
                } else p.setShadowLayer(hs * 0.008f, 0f, hs * 0.002f, Color.argb(220, 0, 0, 0))
                c.centred(l1, cx, y, p)
            }
        }
        return bmp
    }

    /**
     * End credits: one tall PNG (frame width) for an upward crawl. Lines "Role: Name" become two
     * columns; other lines are headings. Returns the file and its height in frame heights.
     */
    fun crawl(ctx: Context, title: String, text: String, aspect: Float): Pair<File, Float> {
        val w = 2400
        val unit = w * 0.022f
        data class Row(val role: String?, val name: String, val heading: Boolean)
        val rows = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { l ->
            val i = l.indexOf(':')
            if (i > 0) Row(l.substring(0, i).trim(), l.substring(i + 1).trim(), false) else Row(null, l, true)
        }
        var hh = unit * 4f
        if (title.isNotBlank()) hh += unit * 5f
        rows.forEach { hh += if (it.heading) unit * 3.2f else unit * 1.9f }
        hh += unit * 4f
        val h = hh.roundToInt().coerceIn(200, 8192)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = w / 2f
        var y = unit * 4f
        if (title.isNotBlank()) {
            val p = paint(tf(Typeface.SANS_SERIF, 200), unit * 2.2f, 0.4f, h = w * 9 / 16); fit(p, title.uppercase(), w * 0.85f)
            c.centred(title.uppercase(), cx, y + p.textSize, p); y += unit * 5f
        }
        val role = paint(tf(Typeface.SANS_SERIF, 300), unit * 0.72f, 0.22f, 190, w * 9 / 16)
        val name = paint(tf(Typeface.SANS_SERIF, 400), unit * 0.9f, 0.04f, h = w * 9 / 16)
        val head = paint(tf(Typeface.SANS_SERIF, 300), unit * 0.95f, 0.45f, h = w * 9 / 16)
        for (r in rows) {
            if (y > h - unit) break
            if (r.heading) { y += unit * 1.6f; c.centred(r.name.uppercase(), cx, y, head); y += unit * 1.6f }
            else {
                y += unit * 1.2f
                val rt = r.role!!.uppercase()
                c.drawText(rt, cx - unit * 0.7f - role.measureText(rt), y, role)
                c.drawText(r.name, cx + unit * 0.7f, y, name)
                y += unit * 0.7f
            }
        }
        return save(ctx, bmp) to (h.toFloat() / w) * aspect
    }

    /** A plain black still for title cards on the main track. */
    fun black(ctx: Context, aspect: Float): File {
        val w = 640; val h = (w / aspect).roundToInt().coerceAtLeast(2)
        val f = File(File(ctx.filesDir, "titles").also { it.mkdirs() }, "black_${w}x$h.png")
        if (!f.exists()) {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); b.eraseColor(Color.BLACK)
            f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; b.recycle()
        }
        return f
    }

    private fun save(ctx: Context, bmp: Bitmap): File {
        val f = File(File(ctx.filesDir, "titles").also { it.mkdirs() }, "title_${System.currentTimeMillis()}_${(Math.random() * 1e6).toInt()}.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return f
    }

    /** Small preview of a title (for the panel), over dark grey. */
    fun preview(ctx: Context, style: Style, l1: String, l2: String, aspect: Float): Bitmap? =
        if (style == Style.CRAWL) null else runCatching { draw(style, l1, l2, aspect, 960) }.getOrNull()
}
