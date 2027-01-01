package com.cineforge.app.model

import com.cineforge.app.safeIn
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Every timeline edit as a pure function Project → Project, so a drag can be shown live, committed once
 * and tested exactly. Times are timeline milliseconds; results are on whole frames of the project.
 */
object TimelineOps {
    const val MIN_MS = 100L

    enum class Side { LEFT, RIGHT }

    /** Frame rate the edit is counted in: that of the first real video clip. */
    fun fps(p: Project): Float = standard(p.clips.firstOrNull { !it.isImage && !it.gap }?.fps?.takeIf { it in 5f..241f } ?: 30f)

    /** Phones report averages like 29.84 or 60.03: the rate that was meant. */
    private fun standard(f: Float): Float =
        floatArrayOf(23.976f, 29.97f, 59.94f).firstOrNull { abs(it - f) < 0.012f }
            ?: floatArrayOf(24f, 25f, 30f, 48f, 50f, 60f, 90f, 120f, 240f).firstOrNull { abs(it - f) / it < 0.02f } ?: f

    /** Frame number at [ms]. */
    fun frameAt(p: Project, ms: Long): Long = ((ms + 0.99) * fps(p) / 1000.0).toLong()

    /** Where to cut for frame [n]: rounded down, so a cut never leaves a sliver of the frame before it. */
    fun frameMs(p: Project, n: Long): Long = floor(n * 1000.0 / fps(p) + 1e-6).toLong()

    /** Where to stand to see frame [n]: rounded up, so the player is really on it. */
    fun seekMs(p: Project, n: Long): Long = ceil(n * 1000.0 / fps(p) - 1e-6).toLong()

    /** [ms] on the nearest frame. */
    fun onFrame(p: Project, ms: Long): Long = frameMs(p, (ms * fps(p) / 1000.0).roundToLong())

    /** 00:00:12:08 (minutes:seconds:frames under an hour). */
    fun timecode(p: Project, ms: Long): String {
        val f = fps(p).roundToLong().coerceAtLeast(1L)
        val n = frameAt(p, ms); val s = (n / fps(p)).toLong(); val fr = (n - (s * fps(p)).toLong()).safeIn(0L, f - 1)
        return "%02d:%02d:%02d".format(s / 60, s % 60, fr)
    }

    // ------------------------------------------------------------------ tracks

    // ------------------------------------------------------------------ own templates

    /** What an edit leaves behind as a template: timing, look, moves, transitions, titles and music, without the footage's own extras. */
    fun asTemplate(p: Project): Project = p.copy(
        clips = p.clips.map { it.copy(stab = null, maskTracks = emptyList(), denoise = 0f, match = null, powers = null, nest = null, cam3d = null, memories = null) },
        overlays = p.overlays.filter { it.clip.name != "Caption" && it.clip.nest == null }.map { it.copy(follow = null, plane = null, gradeLike = null) },
        audio = p.audio.filter { it.link == null && it.kind != AudioClip.KIND_VOICE && it.kind != AudioClip.KIND_VIDEO },
        nested = emptyList(), multicam = emptyList(), trackLock = emptyList(), trackSolo = emptyList(), script = "",
    )

    /** Shots of a template that take new footage. */
    fun slots(t: Project): Int = t.clips.count { !it.gap }

    /**
     * Fills the shots of [t] with [media] in order (starting over when there are fewer; a file used more than once shows
     * a later part each time). Every shot keeps its length, look, moves and transition. [fill] = scale that fills the frame.
     */
    fun fillTemplate(t: Project, media: List<VideoClip>, name: String, fill: (VideoClip) -> Float): Project {
        if (media.isEmpty()) return t
        val n = slots(t); val ids = HashMap<String, String>(); var k = 0
        val uses = IntArray(media.size) { m -> (0 until n).count { it % media.size == m } }; val seen = IntArray(media.size)
        val clips = t.clips.map { s ->
            val id = newId(); ids[s.id] = id
            if (s.gap) return@map s.copy(id = id)
            val m = media[k % media.size]; val mi = k % media.size; k++
            val len = s.lengthMs; val part = seen[mi]++
            // Slow motion only as far as the footage reaches; a photo just stands that long.
            val full = max(1L, m.sourceDurationMs)
            val speed = if (m.isImage) 1f else if (s.isImage) min(1f, full.toFloat() / len) else min(s.speed, full.toFloat() / len)
            val use = if (m.isImage) len else min(full, (len * speed.toDouble()).roundToLong())
            val from = if (m.isImage) 0L else ((full - use) * (if (uses[mi] <= 1) 0.35 else part.toDouble() / (uses[mi] - 1))).toLong().safeIn(0L, full - use)
            val zoom = fill(m) / fill(s).coerceAtLeast(0.01f)
            val keys = s.keyframes.map { tr -> tr.copy(keys = tr.keys.map { q -> val at = (q.tUs - s.startMs * 1000L) / (if (s.isImage) 1f else s.speed).toDouble()
                q.copy(tUs = from * 1000L + (at * speed).toLong(), v = if (tr.id == "tx.scale") q.v * zoom else q.v) }) }
            val tf = s.transform
            s.copy(id = id, uri = m.uri, name = m.name, sourceDurationMs = m.sourceDurationMs, startMs = from, endMs = from + use, speed = speed, width = m.width, height = m.height, colorTransfer = m.colorTransfer,
                fps = m.fps, isImage = m.isImage, hasAudio = m.hasAudio, rampPreset = if (m.isImage) 0 else s.rampPreset, rampCurve = if (m.isImage) null else s.rampCurve,
                transform = tf.copy(cropL = 0f, cropT = 0f, cropR = 0f, cropB = 0f, cropX0 = 0f, cropY0 = 0f, cropX1 = 1f, cropY1 = 1f, quarter = 0, straighten = 0f, scale = if (tf.scale == 1f) 1f else tf.scale * zoom),
                keyframes = keys)
        }
        val now = System.currentTimeMillis()
        return t.copy(id = newId(), name = name, createdAt = now, updatedAt = now, clips = clips, transitions = t.transitions.mapNotNull { tr -> ids[tr.clipId]?.let { tr.copy(clipId = it) } },
            overlays = t.overlays.map { it.copy(clip = it.clip.copy(id = newId())) }, audio = t.audio.map { it.copy(id = newId()) }, markers = emptyList())
    }

    /** Track of every audio layer: the one it was put on, or the next free one below when it would overlap. */
    fun audioLanes(p: Project): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        val placed = ArrayList<Pair<Int, AudioClip>>()
        for (a in p.audio) {
            var l = a.lane.coerceAtLeast(0)
            while (placed.any { (k, b) -> k == l && b.offsetMs < a.offsetMs + a.lengthMs && b.offsetMs + b.lengthMs > a.offsetMs }) l++
            placed += l to a; out[a.id] = l
        }
        return out
    }

    fun overlayTracks(p: Project): Int = (p.overlays.maxOfOrNull { it.layer } ?: -1) + 1

    /** Lowest overlay track that is free between [at] and [at] + [len] (a new one on top when none is). */
    fun freeLayer(p: Project, at: Long, len: Long): Int {
        var l = 0
        while (p.overlays.any { it.layer == l && it.offsetMs < at + len && it.endMs > at }) l++
        return l
    }

    fun locked(p: Project, key: String) = key in p.trackLock

    /** What is really seen and heard: hidden, muted and un-soloed tracks taken out. */
    fun effective(p: Project): Project {
        if (p.trackOff.isEmpty() && p.trackSolo.isEmpty()) return p
        val lanes = audioLanes(p)
        val soloSound = p.trackSolo.any { it == "v" || it.startsWith("a") }
        val soloLayers = p.trackSolo.filter { it.startsWith("o") }
        fun heard(k: String) = k !in p.trackOff && (!soloSound || k in p.trackSolo)
        return p.copy(
            clips = if (heard("v")) p.clips else p.clips.map { if (it.volume > 0f) it.copy(volume = 0f) else it },
            audio = p.audio.filter { heard("a${lanes[it.id]}") },
            overlays = p.overlays.filter { o -> "o${o.layer}" !in p.trackOff && (soloLayers.isEmpty() || "o${o.layer}" in soloLayers) }
                .map { if (soloSound && it.clip.volume > 0f) it.copy(clip = it.clip.copy(volume = 0f)) else it },
        )
    }

    /** Sound detached from a clip always starts where that clip's picture has it. */
    fun synced(p: Project): Project {
        if (p.audio.none { it.link != null }) return p
        val starts = HashMap<String, Pair<Long, VideoClip>>(); var t = 0L
        for (c in p.clips) { starts[c.id] = t to c; t += c.lengthMs }
        var changed = false
        val audio = p.audio.map { a ->
            val s = a.link?.let { starts[it] } ?: return@map if (a.link != null) { changed = true; a.copy(link = null) } else a
            var off = s.first + (a.startMs - s.second.startMs)
            var st = a.startMs
            if (off < 0) { st -= off; off = 0 }          // it can't start before the film does
            if (off == a.offsetMs && st == a.startMs) a else { changed = true; a.copy(offsetMs = off, startMs = min(st, a.endMs - 1)) }
        }
        return if (changed) p.copy(audio = audio) else p
    }

    // ------------------------------------------------------------------ helpers

    /** Overlay [o] standing at [off]; a surface track (3D title) moves along. */
    private fun put(o: OverlayClip, off: Long) =
        if (off == o.offsetMs) o else o.copy(offsetMs = off, plane = o.plane?.let { pl -> pl.copy(times = pl.times.map { it + (off - o.offsetMs) * 1000L }) })

    /** How much a piece of [len] can lose. */
    private fun shrink(len: Long) = max(0L, len - MIN_MS)
    private fun spd(c: VideoClip) = if (c.isImage) 1f else c.speed
    /** Timeline length [ms] of clip [c] as source time. */
    private fun src(c: VideoClip, ms: Long) = (ms * spd(c).toDouble()).roundToLong()
    /** How far a clip can grow to the left / right (timeline ms). Photos and empty space have no end. */
    private fun handleL(c: VideoClip) = if (c.isImage) Long.MAX_VALUE / 4 else (c.startMs / spd(c)).toLong()
    private fun handleR(c: VideoClip) = if (c.isImage) Long.MAX_VALUE / 4 else max(0L, ((c.sourceDurationMs - c.endMs) / spd(c)).toLong())

    /** Clip with its left edge moved by [d] (> 0 shorter), [d] already allowed. */
    private fun left(c: VideoClip, d: Long): VideoClip =
        if (c.isImage) c.copy(endMs = max(c.startMs + 1, c.endMs - d)) else c.copy(startMs = (c.startMs + src(c, d)).safeIn(0L, c.endMs - 1))
    /** Clip with its right edge moved by [d] (> 0 longer). */
    private fun right(c: VideoClip, d: Long): VideoClip {
        val e = c.endMs + src(c, d)
        return c.copy(endMs = if (c.isImage) max(c.startMs + 1, e) else e.safeIn(c.startMs + 1, c.sourceDurationMs))
    }

    fun gapClip(ms: Long, uri: String): VideoClip = VideoClip(uri = uri, name = "Empty", sourceDurationMs = 600_000L, endMs = ms, isImage = true, hasAudio = false, volume = 0f, gap = true,
        width = 16, height = 16)

    /** Neighbouring gaps joined, empty ones and one at the very end removed. */
    fun tidy(clips: List<VideoClip>): List<VideoClip> {
        val out = ArrayList<VideoClip>()
        for (c in clips) {
            if (c.gap && c.endMs - c.startMs < 2) continue
            val l = out.lastOrNull()
            if (c.gap && l != null && l.gap) out[out.lastIndex] = l.copy(endMs = l.endMs + (c.endMs - c.startMs)) else out += c
        }
        while (out.isNotEmpty() && out.last().gap) out.removeAt(out.lastIndex)
        return out
    }

    /**
     * The main track grew ([d] > 0) or lost [d] ms ending at [from]: everything above and below that starts
     * later moves along; what stood inside the lost part goes to the cut. Locked tracks, detached sound and
     * music that starts with the film stay.
     */
    fun ripple(p: Project, from: Long, d: Long): Project {
        if (d == 0L) return p
        val lanes = audioLanes(p)
        fun move(at: Long) = if (at >= from) at + d else if (d < 0 && at > from + d) from + d else at
        return p.copy(
            overlays = p.overlays.map { if (locked(p, "o${it.layer}")) it else put(it, move(it.offsetMs)) },
            audio = p.audio.map { if (it.link != null || (it.kind == AudioClip.KIND_MUSIC && it.offsetMs == 0L) || locked(p, "a${lanes[it.id]}")) it else it.copy(offsetMs = move(it.offsetMs)) },
            markers = p.markers.map { move(it) }.distinct(),
        )
    }

    // ------------------------------------------------------------------ main track

    /** Drags an edge of main clip [id] by [d] ms (right = positive). Returns the project and how far it really went. */
    fun trimMain(p: Project, id: String, side: Side, d: Long, gapUri: String): Pair<Project, Long> {
        val i = p.clips.indexOfFirst { it.id == id }
        if (i < 0 || locked(p, "v")) return p to 0L
        val c = p.clips[i]; val at = p.clipStartMs(i); val len = c.lengthMs
        val prev = p.clips.getOrNull(i - 1); val next = p.clips.getOrNull(i + 1)
        val list = p.clips.toMutableList()
        if (side == Side.LEFT) {
            var lo = -handleL(c)
            if (!p.magnetic) lo = max(lo, -(prev?.takeIf { it.gap }?.lengthMs ?: 0L))
            else if (c.isImage) lo = max(lo, -600_000L)
            val want = onFrame(p, at + d.safeIn(lo, shrink(len))) - at
            val k = want.safeIn(lo, shrink(len))
            val n = left(c, k); val real = len - n.lengthMs
            list[i] = n
            if (!p.magnetic) {
                if (prev?.gap == true) list[i - 1] = prev.copy(endMs = prev.endMs + real) else if (real > 0) list.add(i, gapClip(real, gapUri))
                return p.copy(clips = tidy(list)) to real
            }
            return ripple(p.copy(clips = list), at + max(real, 0L), -real).let { it.copy(clips = list) } to real
        }
        var hi = handleR(c)
        if (!p.magnetic && next != null) hi = min(hi, if (next.gap) next.lengthMs else 0L) else if (c.isImage) hi = min(hi, 600_000L - len)
        val want = onFrame(p, at + len + d.safeIn(-shrink(len), hi)) - at - len
        val k = want.safeIn(-shrink(len), hi)
        val n = right(c, k); val real = n.lengthMs - len
        list[i] = n
        if (!p.magnetic) {
            if (next?.gap == true) list[i + 1] = next.copy(endMs = next.endMs - real) else if (real < 0 && next != null) list.add(i + 1, gapClip(-real, gapUri))
            return p.copy(clips = tidy(list)) to real
        }
        return ripple(p, at + len, real).copy(clips = list) to real
    }

    /** Roll: only the cut before clip [id] moves; the film keeps its length. */
    fun roll(p: Project, id: String, d: Long): Pair<Project, Long> {
        val i = p.clips.indexOfFirst { it.id == id }
        if (i < 1 || locked(p, "v")) return p to 0L
        val a = p.clips[i - 1]; val b = p.clips[i]; val at = p.clipStartMs(i)
        val lo = max(-shrink(a.lengthMs), -handleL(b)); val hi = min(handleR(a), shrink(b.lengthMs))
        if (lo > hi) return p to 0L
        val k = (onFrame(p, at + d.safeIn(lo, hi)) - at).safeIn(lo, hi)
        val list = p.clips.toMutableList(); list[i - 1] = right(a, k); list[i] = left(b, k)
        return p.copy(clips = list) to k
    }

    /** Slip: the clip stays where it is and shows an earlier (drag right) or later part of its footage. */
    fun slip(p: Project, id: String, d: Long): Pair<Project, Long> {
        val c = p.findClip(id) ?: return p to 0L
        if (c.isImage || locked(p, p.overlay(id)?.let { "o${it.layer}" } ?: "v")) return p to 0L
        val k = d.safeIn(-handleR(c), handleL(c))
        val s = (c.startMs - src(c, k)).safeIn(0L, c.sourceDurationMs - (c.endMs - c.startMs))
        return p.mapClip(id) { it.copy(startMs = s, endMs = s + (c.endMs - c.startMs)) } to k
    }

    /** Slide: the clip moves between its neighbours, which give and take the time. */
    fun slide(p: Project, id: String, d: Long): Pair<Project, Long> {
        val i = p.clips.indexOfFirst { it.id == id }
        if (i < 1 || i >= p.clips.lastIndex || locked(p, "v")) return p to 0L
        val a = p.clips[i - 1]; val b = p.clips[i + 1]; val at = p.clipStartMs(i)
        val lo = max(-shrink(a.lengthMs), -handleL(b)); val hi = min(handleR(a), shrink(b.lengthMs))
        if (lo > hi) return p to 0L
        val k = (onFrame(p, at + d.safeIn(lo, hi)) - at).safeIn(lo, hi)
        val list = p.clips.toMutableList(); list[i - 1] = right(a, k); list[i + 1] = left(b, k)
        return p.copy(clips = list) to k
    }

    /** Where a clip dropped with its middle at [mid] would go in the order of the others. */
    fun dropIndex(p: Project, id: String, mid: Long): Int {
        var t = 0L; var k = 0
        for (c in p.clips) { if (c.id == id) continue; if (mid <= t + c.lengthMs / 2) return k; t += c.lengthMs; k++ }
        return k
    }

    /** Moves main clip [id] so that it starts at [at]: a new place in the order (magnet on) or exactly there (off). */
    fun moveMain(p: Project, id: String, at: Long, gapUri: String): Project {
        val i = p.clips.indexOfFirst { it.id == id }
        if (i < 0 || locked(p, "v")) return p
        val c = p.clips[i]; val len = c.lengthMs
        if (p.magnetic) {
            val k = dropIndex(p, id, at + len / 2)
            val list = p.clips.filterNot { it.id == id }.toMutableList(); list.add(k.safeIn(0, list.size), c)
            return p.copy(clips = list)
        }
        val rest = tidy(p.clips.flatMap { if (it.id == id) listOf(gapClip(len, gapUri)) else listOf(it) }.let { l -> if (l.lastOrNull()?.gap == true) l.dropLast(1) else l })
        val target = onFrame(p, max(0L, at))
        val end = rest.sumOf { it.lengthMs }
        if (target >= end) return p.copy(clips = tidy(rest + gapClip(target - end, gapUri) + c))
        var t = 0L
        rest.forEachIndexed { j, g ->
            if (target < t + g.lengthMs) {
                val list = rest.toMutableList()
                if (g.gap && g.lengthMs >= len) {
                    // Room for it here: split the empty space around it.
                    val before = (target - t).safeIn(0L, g.lengthMs - len)
                    list.removeAt(j); list.addAll(j, listOf(gapClip(before, gapUri), c, gapClip(g.lengthMs - len - before, gapUri)))
                } else {
                    // No room: it goes in at the nearest cut and pushes the rest along.
                    val k = if (target + len / 2 < t + g.lengthMs / 2) j else j + 1
                    list.add(k, c)
                }
                return p.copy(clips = tidy(list))
            }
            t += g.lengthMs
        }
        return p.copy(clips = tidy(rest + c))
    }

    /** Magnet switched on: the empty space closes. */
    fun closeGaps(p: Project): Project {
        var q = p
        while (true) {
            val i = q.clips.indexOfFirst { it.gap }
            if (i < 0) return q
            val at = q.clipStartMs(i); val len = q.clips[i].lengthMs
            q = ripple(q, at + len, -len).copy(clips = q.clips.filterIndexed { k, _ -> k != i })
        }
    }

    /** Removes [ids] from every track. The main track closes up (magnet on) or keeps the space (off). */
    fun delete(p: Project, ids: Set<String>, gapUri: String): Project {
        val lanes = audioLanes(p)
        var q = p.copy(
            overlays = p.overlays.filterNot { it.id in ids && !locked(p, "o${it.layer}") },
            audio = p.audio.filterNot { it.id in ids && !locked(p, "a${lanes[it.id]}") },
        )
        if (locked(p, "v")) return q
        for (id in p.clips.map { it.id }.filter { it in ids }) {
            val i = q.clips.indexOfFirst { it.id == id }
            val at = q.clipStartMs(i); val len = q.clips[i].lengthMs
            // Its own detached sound goes with it.
            q = q.copy(audio = q.audio.filterNot { it.link == id })
            q = if (q.magnetic || q.clips[i].gap) ripple(q, at + len, -len).copy(clips = q.clips.filterIndexed { k, _ -> k != i })
            else q.copy(clips = q.clips.map { if (it.id == id) gapClip(len, gapUri) else it })
        }
        return q.copy(clips = tidy(q.clips))
    }

    // ------------------------------------------------------------------ overlays and sound

    fun trimOverlay(p: Project, id: String, side: Side, d: Long): Pair<Project, Long> {
        val o = p.overlay(id) ?: return p to 0L
        if (locked(p, "o${o.layer}")) return p to 0L
        val c = o.clip; val len = c.lengthMs
        if (side == Side.LEFT) {
            val lo = max(-handleL(c), -o.offsetMs)
            val k = (onFrame(p, o.offsetMs + d.safeIn(lo, shrink(len))) - o.offsetMs).safeIn(lo, shrink(len))
            val n = left(c, k); val real = len - n.lengthMs
            return p.mapOverlay(id) { it.copy(clip = n, offsetMs = o.offsetMs + real) } to real
        }
        val hi = handleR(c)
        val k = (onFrame(p, o.endMs + d.safeIn(-shrink(len), hi)) - o.endMs).safeIn(-shrink(len), hi)
        val n = right(c, k)
        return p.mapOverlay(id) { it.copy(clip = n) } to n.lengthMs - len
    }

    fun trimAudio(p: Project, id: String, side: Side, d: Long): Pair<Project, Long> {
        val a = p.audio.firstOrNull { it.id == id } ?: return p to 0L
        if (locked(p, "a${audioLanes(p)[id]}")) return p to 0L
        val len = a.lengthMs
        fun put(n: AudioClip) = p.copy(audio = p.audio.map { if (it.id == id) n else it })
        if (side == Side.LEFT) {
            val lo = max(-a.startMs, -a.offsetMs)
            val k = (onFrame(p, a.offsetMs + d.safeIn(lo, shrink(len))) - a.offsetMs).safeIn(lo, shrink(len))
            return put(a.copy(startMs = a.startMs + k, offsetMs = a.offsetMs + k)) to k
        }
        val hi = max(0L, a.sourceDurationMs - a.endMs); val e = a.offsetMs + len
        val k = (onFrame(p, e + d.safeIn(-shrink(len), hi)) - e).safeIn(-shrink(len), hi)
        return put(a.copy(endMs = a.endMs + k)) to k
    }

    /** Moves an overlay to [at] on track [layer]; when that spot is taken it goes to the next free track above. */
    fun moveOverlay(p: Project, id: String, at: Long, layer: Int): Project {
        val o = p.overlay(id) ?: return p
        if (locked(p, "o${o.layer}")) return p
        val t = onFrame(p, at.safeIn(0L, max(0L, p.totalMs() - MIN_MS)))
        var l = layer.coerceAtLeast(0)
        while (locked(p, "o$l") || p.overlays.any { it.id != id && it.layer == l && it.offsetMs < t + o.clip.lengthMs && it.endMs > t }) l++
        return p.mapOverlay(id) { put(it, t).copy(layer = l) }
    }

    /** Moves a sound to [at] on track [lane]. Moving detached sound by hand frees it from its clip. */
    fun moveAudio(p: Project, id: String, at: Long, lane: Int): Project {
        val a = p.audio.firstOrNull { it.id == id } ?: return p
        val lanes = audioLanes(p)
        if (locked(p, "a${lanes[id]}")) return p
        val t = onFrame(p, at.safeIn(0L, max(0L, p.totalMs() - MIN_MS)))
        // Everyone else keeps the track they are on now.
        return p.copy(audio = p.audio.map { if (it.id == id) it.copy(offsetMs = t, lane = lane.coerceAtLeast(0), link = if (t == a.offsetMs) it.link else null) else it.copy(lane = lanes[it.id] ?: it.lane) }
            .let { l -> l.filter { it.id != id } + l.first { it.id == id } })
    }

    // ------------------------------------------------------------------ snapping

    /** Everything an edge can snap to, without the pieces in [skip]. */
    fun snapPoints(p: Project, skip: Set<String>, playhead: Long, beats: List<Long>): List<Long> {
        val out = sortedSetOf(0L, playhead)
        var t = 0L
        for (c in p.clips) { if (c.id !in skip) out += t; t += c.lengthMs; if (c.id !in skip) out += t }
        p.overlays.forEach { if (it.id !in skip) { out += it.offsetMs; out += it.endMs } }
        p.audio.forEach { if (it.id !in skip) { out += it.offsetMs; out += it.offsetMs + it.lengthMs } }
        out += p.markers; out += beats
        return out.toList()
    }

    /** The snap point nearest to any of [edges] within [reach] ms: (move by, snapped at), or null. */
    fun snap(edges: List<Long>, points: List<Long>, reach: Long): Pair<Long, Long>? {
        var best: Pair<Long, Long>? = null
        for (e in edges) for (q in points) { val d = q - e; if (abs(d) <= reach && (best == null || abs(d) < abs(best.first))) best = d to q }
        return best
    }

    // ------------------------------------------------------------------ copy and paste

    /** What was copied: main clips in order, and layers with their distance from the first piece. */
    class Clip(val main: List<VideoClip>, val overlays: List<OverlayClip>, val audio: List<AudioClip>, val from: Long, val nested: List<Project> = emptyList())

    fun copyOf(p: Project, ids: Set<String>): Clip? {
        val main = p.clips.filter { it.id in ids && !it.gap }; val ov = p.overlays.filter { it.id in ids }; val au = p.audio.filter { it.id in ids }
        val starts = p.clips.mapIndexedNotNull { i, c -> if (c.id in ids) p.clipStartMs(i) else null } + ov.map { it.offsetMs } + au.map { it.offsetMs }
        return if (starts.isEmpty()) null else Clip(main, ov, au, starts.min(), p.nested.filter { n -> main.any { it.nest == n.id } || ov.any { it.clip.nest == n.id } })
    }

    /** Pastes at [at]: main clips go in at the cut nearest to it, layers exactly there. Returns the new pieces' ids too. */
    fun paste(p: Project, c: Clip, at: Long): Pair<Project, Set<String>> {
        val ids = LinkedHashSet<String>()
        var k = 0; var t = 0L; var cut = 0L; var bestD = at
        p.clips.forEachIndexed { i, v -> t += v.lengthMs; if (abs(t - at) < bestD) { bestD = abs(t - at); k = i + 1; cut = t } }
        val main = c.main.map { it.copy(id = newId()).also { n -> ids += n.id } }
        val len = main.sumOf { it.lengthMs }
        var q = if (main.isEmpty()) p else (if (p.magnetic) ripple(p, cut, len) else p).let { r -> r.copy(clips = r.clips.toMutableList().apply { addAll(k, main) }) }
        val base = if (main.isNotEmpty()) cut else at
        for (o in c.overlays) {
            val off = max(0L, base + o.offsetMs - c.from)
            val n = put(o, off).copy(clip = o.clip.copy(id = newId()), layer = freeLayer(q, off, o.clip.lengthMs)); ids += n.id
            q = q.copy(overlays = q.overlays + n)
        }
        for (a in c.audio) { val n = a.copy(id = newId(), offsetMs = max(0L, base + a.offsetMs - c.from), link = null); ids += n.id; q = q.copy(audio = q.audio + n) }
        return q.copy(nested = q.nested + c.nested.filter { n -> q.nested.none { it.id == n.id } }) to ids
    }

    // ------------------------------------------------------------------ compound clips

    /**
     * Takes main clips [ids] (made contiguous) with everything standing over them out of [p] as a sequence of its own.
     * Returns (the sequence, index where it was, ids of all pieces taken) or null when there is nothing to take.
     */
    fun compound(p: Project, ids: Set<String>, name: String): Triple<Project, Int, Set<String>>? {
        val idx = p.clips.indices.filter { p.clips[it].id in ids }
        if (idx.isEmpty()) return null
        val a = idx.min(); val b = idx.max()
        val from = p.clipStartMs(a); val to = p.clipStartMs(b) + p.clips[b].lengthMs
        val main = p.clips.subList(a, b + 1).toList(); val mainIds = main.map { it.id }.toSet()
        // Layers that lie completely over it, or were selected.
        val ov = p.overlays.filter { it.id in ids || (it.offsetMs >= from && it.endMs <= to) }
        val au = p.audio.filter { it.id in ids || it.link in mainIds || (it.kind != AudioClip.KIND_MUSIC && it.offsetMs >= from && it.offsetMs + it.lengthMs <= to) }
        val inner = p.copy(
            id = newId(), name = name, clips = main,
            overlays = ov.map { put(it, max(0L, it.offsetMs - from)) }, audio = au.map { it.copy(offsetMs = max(0L, it.offsetMs - from)) },
            transitions = p.transitions.filter { t -> t.clipId in mainIds && t.clipId != main.first().id },
            intro = if (a == 0) p.intro else null, outro = if (b == p.clips.lastIndex) p.outro else null,
            markers = p.markers.filter { it in from..to }.map { it - from }, master = null, nested = p.nested.filter { n -> main.any { it.nest == n.id } || ov.any { it.clip.nest == n.id } },
            trackSolo = emptyList(), trackLock = emptyList(), multicam = emptyList(), cine24 = false, shutterDeg = 0,
        )
        return Triple(inner, a, mainIds + ov.map { it.id } + au.map { it.id })
    }

    /** [p] with the pieces [taken] replaced by the compound clip [c] at index [at]; [inner] is kept inside the project. */
    fun insertCompound(p: Project, inner: Project, at: Int, taken: Set<String>, c: VideoClip): Project {
        val last = p.clips.last().id
        val clips = p.clips.filterNot { it.id in taken }.toMutableList().apply { add(at.safeIn(0, size), c) }
        val q = p.copy(
            clips = clips, overlays = p.overlays.filterNot { it.id in taken }, audio = p.audio.filterNot { it.id in taken },
            // The transition into the first piece now leads into the compound clip.
            transitions = p.transitions.mapNotNull { t -> if (t.clipId == inner.clips.first().id) t.copy(clipId = c.id) else if (t.clipId in taken) null else t },
            intro = if (at == 0) null else p.intro, outro = if (last in taken) null else p.outro,
            nested = p.nested + inner,
        )
        return q.copy(nested = usedNested(q))
    }

    private fun usedNested(p: Project) = p.nested.filter { n -> p.clips.any { it.nest == n.id } || p.overlays.any { it.clip.nest == n.id } }.distinctBy { it.id }

    /** Puts the pieces of compound clip [id] back on the timeline. */
    fun uncompound(p: Project, id: String): Project? {
        val i = p.clips.indexOfFirst { it.id == id }; val c = p.clips.getOrNull(i) ?: return null
        val inner = p.nested.firstOrNull { it.id == c.nest } ?: return null
        val at = p.clipStartMs(i)
        // A copy of the compound clip may already have been opened up: then these pieces need names of their own.
        val taken = (p.clips.map { it.id } + p.overlays.map { it.id } + p.audio.map { it.id }).toSet()
        val names = (inner.clips.map { it.id } + inner.overlays.map { it.id } + inner.audio.map { it.id }).associateWith { if (it in taken) newId() else it }
        fun n(s: String?) = s?.let { names[it] ?: it }
        val same = inner.grade == p.grade
        val main = inner.clips.map { v -> v.copy(id = names.getValue(v.id), grade = v.grade ?: if (same) null else inner.grade) }
        val grow = main.sumOf { it.lengthMs } - c.lengthMs
        val base = ripple(p, at + c.lengthMs, grow)
        val up = overlayTracks(inner).let { k -> if (p.overlays.any { it.offsetMs < at + c.lengthMs && it.endMs > at }) k else 0 }
        val lanes = audioLanes(inner)
        return base.copy(
            clips = tidy(p.clips.take(i) + main + p.clips.drop(i + 1)),
            // Its layers go under those that already stand over it.
            overlays = base.overlays.map { if (up > 0) it.copy(layer = it.layer + up) else it } +
                inner.overlays.map { o -> put(o, o.offsetMs + at).copy(clip = o.clip.copy(id = names.getValue(o.id)), follow = o.follow?.copy(clipId = n(o.follow.clipId)!!), gradeLike = n(o.gradeLike)) },
            audio = base.audio + inner.audio.map { a -> a.copy(id = names.getValue(a.id), offsetMs = a.offsetMs + at, link = n(a.link), lane = lanes[a.id] ?: a.lane) },
            transitions = base.transitions.map { if (it.clipId == id) it.copy(clipId = main.first().id) else it } + inner.transitions.map { it.copy(clipId = n(it.clipId)!!) },
            intro = if (i == 0) p.intro ?: inner.intro else p.intro, outro = if (i == p.clips.lastIndex) p.outro ?: inner.outro else p.outro,
            nested = base.nested + inner.nested,
        ).let { it.copy(nested = usedNested(it)) }
    }

    // ------------------------------------------------------------------ sound of a cut

    /**
     * Detached sound follows the trims of its clip: between [old] and [new], what a clip lost or gained at an
     * end, its sound does too (a J or L cut keeps its size). A clip whose footage was replaced lets its sound go.
     */
    fun linkedTrim(old: Project, new: Project): Project {
        if (new.audio.none { it.link != null }) return new
        val before = old.clips.associateBy { it.id }; val now = new.clips.associateBy { it.id }; val had = old.audio.associateBy { it.id }
        var changed = false
        val audio = new.audio.map { a ->
            val b = before[a.link]; val c = now[a.link]
            if (a.link == null || b == null || c == null || had[a.id] != a || (b.startMs == c.startMs && b.endMs == c.endMs && b.uri == c.uri)) return@map a
            changed = true
            if (b.uri != c.uri) return@map a.copy(link = null)
            val s = (a.startMs + c.startMs - b.startMs).safeIn(0L, max(0L, a.sourceDurationMs - 2)); val e = (a.endMs + c.endMs - b.endMs).safeIn(s + 1, a.sourceDurationMs)
            a.copy(startMs = s, endMs = e)
        }
        return if (changed) new.copy(audio = audio) else new
    }

    /** The sound of [c] on a track of its own, or null when it can't be (no sound, or not at normal speed). */
    fun detached(p: Project, c: VideoClip, split: Boolean): Pair<Project, AudioClip>? {
        p.audio.firstOrNull { it.link == c.id }?.let { return p to it }
        if (c.isImage || c.gap || !c.hasAudio || c.volume <= 0.001f || abs(c.speed - 1f) > 0.001f || c.hasRamp) return null
        val a = AudioClip(uri = c.uri, name = "Sound of ${c.name.ifEmpty { "clip" }}", kind = AudioClip.KIND_VIDEO, sourceDurationMs = c.sourceDurationMs,
            startMs = c.startMs, endMs = c.endMs, offsetMs = p.startMsOf(c.id) ?: 0L, volume = c.volume, link = c.id, split = split)
        return p.mapClip(c.id) { it.copy(volume = 0f) }.let { it.copy(audio = it.audio + a) } to a
    }

    /** How the sound crosses the cut before clip [id]: 0 straight, 1 J (starts early), 2 L (runs on); and by how much. */
    fun cutSound(p: Project, id: String): Pair<Int, Long> {
        val i = p.clips.indexOfFirst { it.id == id }; if (i < 1) return 0 to 0L
        val b = p.clips[i]; val a = p.clips[i - 1]
        p.audio.firstOrNull { it.link == b.id }?.let { if (b.startMs - it.startMs > 5) return 1 to b.startMs - it.startMs }
        p.audio.firstOrNull { it.link == a.id }?.let { if (it.endMs - a.endMs > 5) return 2 to it.endMs - a.endMs }
        return 0 to 0L
    }

    /** The most a J ([mode] 1) or L (2) cut can be here: there must be footage to hear, and a shot to hear it under. */
    fun cutSoundMax(p: Project, id: String, mode: Int): Long {
        val i = p.clips.indexOfFirst { it.id == id }; if (i < 1) return 0L
        val b = p.clips[i]; val a = p.clips[i - 1]
        return if (mode == 1) min(b.startMs, a.lengthMs) else min(max(0L, a.sourceDurationMs - a.endMs), b.lengthMs)
    }

    /** Sets it. Null when the clip has no sound that can be moved. */
    fun setCutSound(p: Project, id: String, mode: Int, ms: Long): Project? {
        val i = p.clips.indexOfFirst { it.id == id }; if (i < 1) return null
        val b = p.clips[i]; val a = p.clips[i - 1]
        fun edit(q: Project, aid: String, f: (AudioClip) -> AudioClip) = q.copy(audio = q.audio.map { if (it.id == aid) f(it) else it })
        // Straight first: both sounds end and start at the cut, and go back into their clips when nothing else holds them out.
        var q = p
        q.audio.firstOrNull { it.link == b.id }?.let { s -> if (s.startMs < b.startMs) q = edit(q, s.id) { it.copy(startMs = b.startMs, fadeInMs = if (it.split) 0L else it.fadeInMs) } }
        q.audio.firstOrNull { it.link == a.id }?.let { s -> if (s.endMs > a.endMs) q = edit(q, s.id) { it.copy(endMs = a.endMs, fadeOutMs = if (it.split) 0L else it.fadeOutMs) } }
        for (c in listOf(a, b)) q.audio.firstOrNull { it.link == c.id && it.split && it.startMs == c.startMs && it.endMs == c.endMs && it.env.isEmpty() }?.let { s ->
            q = q.mapClip(c.id) { it.copy(volume = s.volume) }.let { r -> r.copy(audio = r.audio.filterNot { it.id == s.id }) } }
        if (mode == 0) return synced(q)
        val x = min(ms, cutSoundMax(q, id, mode)); if (x < 1) return null
        val (r, s) = detached(q, if (mode == 1) b else a, split = true) ?: return null
        return synced(edit(r, s.id) { if (mode == 1) it.copy(startMs = b.startMs - x, fadeInMs = min(x * 2 / 3, 500L)) else it.copy(endMs = a.endMs + x, fadeOutMs = min(x * 2 / 3, 800L)) })
    }

    // ------------------------------------------------------------------ cutting by the text

    /** Main clip [id] split at source time [cut]; its detached sound too. Null when that leaves a piece too short. */
    fun splitMain(p: Project, id: String, cut: Long): Pair<Project, String>? {
        val c = p.clips.firstOrNull { it.id == id } ?: return null
        if (cut - c.startMs < 30 || c.endMs - cut < 30) return null
        val b = c.copy(id = newId(), startMs = cut)
        val audio = p.audio.flatMap { s ->
            if (s.link != id || cut <= s.startMs + 1 || cut >= s.endMs - 1) listOf(s)
            else listOf(s.copy(endMs = cut, fadeOutMs = 0L), s.copy(id = newId(), startMs = cut, fadeInMs = 0L, link = b.id))
        }
        return p.copy(clips = p.clips.flatMap { if (it.id == id) listOf(c.copy(endMs = cut), b) else listOf(it) }, audio = audio) to b.id
    }

    /** The pieces of a split clip that still follow each other and have the same memories: those tell one story over all of them. */
    fun memoryRun(p: Project, id: String): List<VideoClip> {
        val l = p.clips; val i = l.indexOfFirst { it.id == id }; if (i < 0) return emptyList()
        fun joined(a: VideoClip, b: VideoClip) = a.memories != null && a.memories == b.memories && a.uri == b.uri && !a.isImage && kotlin.math.abs(a.endMs - b.startMs) <= 40
        var from = i; var to = i; while (from > 0 && joined(l[from - 1], l[from])) from--; while (to < l.lastIndex && joined(l[to], l[to + 1])) to++
        return l.subList(from, to + 1)
    }

    /** Takes the source stretches [cuts] (ms) out of main clip [id]; the film closes up over them, layers move along. */
    fun cutOut(p: Project, id: String, cuts: List<LongRange>, gapUri: String): Project {
        var q = p
        val c0 = p.clips.firstOrNull { it.id == id } ?: return p
        if (c0.isImage || c0.hasRamp || locked(p, "v")) return p
        val step = 1000.0 / (c0.fps.takeIf { it in 5f..241f } ?: 30f)
        fun frame(t: Long) = (floor(t / step + 0.5) * step + 1e-6).toLong()
        // Joined where they touch, last one first, so the first part keeps the clip's name and place.
        val list = ArrayList<LongRange>()
        for (r in cuts.map { max(c0.startMs, frame(it.first))..min(c0.endMs, frame(it.last)) }.filter { it.last - it.first >= 60 }.sortedBy { it.first })
            if (list.isNotEmpty() && r.first <= list.last().last + 40) list[list.lastIndex] = list.last().first..max(list.last().last, r.last) else list += r
        for (r in list.reversed()) {
            val c = q.clips.firstOrNull { it.id == id } ?: return q
            val tail = splitMain(q, id, r.last)?.also { q = it.first }?.second
            val mid = splitMain(q, id, r.first)?.also { q = it.first }?.second
            // The whole start of the clip goes: what is left takes its name, so its transition stays.
            val gone = mid ?: id
            if (tail == null && mid == null) { if (r.first <= c.startMs + 30 && r.last >= c.endMs - 30) q = delete(q, setOf(id), gapUri); continue }
            val keepName = mid == null
            q = delete(q, setOf(gone), gapUri)
            if (keepName && tail != null) q = q.copy(clips = q.clips.map { if (it.id == tail) it.copy(id = id) else it }, audio = q.audio.map { if (it.link == tail) it.copy(link = id) else it })
        }
        return synced(q)
    }
}
