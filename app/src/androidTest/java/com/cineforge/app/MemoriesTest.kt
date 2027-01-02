package com.cineforge.app

import kotlin.math.min
import kotlin.math.max
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.engine.Memories
import com.cineforge.app.engine.MemoriesStore
import com.cineforge.app.engine.MemoryItem
import com.cineforge.app.engine.MemoryStyle
import com.cineforge.app.model.Project
import com.cineforge.app.model.Transition
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File

/** v9.15: memories around the person. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class MemoriesTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val problems = ArrayList<String>()
    private fun check(ok: Boolean, what: String) { TestKit.log("${if (ok) "OK  " else "FAIL"} $what"); if (!ok) problems += what }
    private lateinit var vm: EditorViewModel
    private fun done() { crashes(); assertTrue(problems.joinToString("; "), problems.isEmpty()) }
    private fun crashes() { val e = CrashLog.snapshot().lines().filter { it.contains("[memories") && (it.contains("ERROR") || it.contains("Exception") || it.contains("GL error")) }; check(e.isEmpty(), "no errors from the memories ${e.takeLast(4)}") }
    private val mix = listOf("take1.mp4", "scene.png", "tall.mp4", "coffee.jpg", "take2.mp4", "hlg.mp4", "wobbly.mp4", "pq.mp4")
    private fun uris(vararg n: String) = n.map { TestKit.asset(it) }

    private fun open(vararg u: Uri, aspect: String = Project.ASPECT_16_9) {
        TestKit.main { if (!::vm.isInitialized) vm = EditorViewModel(TestKit.ctx.applicationContext as Application); vm.createProject(u.toList(), aspect) }
        check(TestKit.waitFor(60) { vm.project?.clips?.map { it.uri } == u.map { it.toString() } }, "project open")
    }
    private fun screen(): Bitmap { for (i in 0 until 25) { ins.uiAutomation.takeScreenshot()?.let { return it }; SystemClock.sleep(800) }; return Bitmap.createBitmap(32, 64, Bitmap.Config.ARGB_8888) }
    private fun slow() = TestKit.main { val p = vm.project!!; vm.applyEdit(p.copy(clips = p.clips.map { if (it.uri.contains("person")) it.copy(speed = 0.25f) else it })) }
    private fun ready(sec: Int = 600) { SystemClock.sleep(600); val t0 = System.currentTimeMillis(); check(TestKit.waitFor(sec) { vm.memoryBusy == null && vm.busy == null }, "memories prepared in ${(System.currentTimeMillis() - t0) / 1000} s"); TestKit.main { vm.message?.let { TestKit.log("     says $it"); vm.clearMessage() } } }
    private fun export(name: String, short: Int = 360): File? = try {
        var comp: androidx.media3.transformer.Composition? = null
        TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(short) }
        try { TestKit.export(comp ?: error("no composition"), name, sec = 1500, stuckSec = 300) } finally { TestKit.main { vm.testRestorePreview() } }
    } catch (e: Throwable) { check(false, "export $name: ${e.message}"); null }
    /** Frames next to each other. */
    private fun strip(f: File, name: String, at: List<Long>, w: Int = 426, h: Int = 240) {
        val b = Bitmap.createBitmap(w * 3, h * ((at.size + 2) / 3), Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(b)
        at.forEachIndexed { i, t -> c.drawBitmap(TestKit.frame(Uri.fromFile(f), t * 1000, w, h), (i % 3 * w).toFloat(), (i / 3 * h).toFloat(), null) }
        TestKit.show(b, name, 1000)
    }

    @Test
    fun a_files() {
        TestKit.log("== Memories: files =="); val ctx = TestKit.ctx
        for (n in mix) {
            val u = TestKit.asset(n); val i = com.cineforge.app.model.MediaProbe.probe(ctx, u)!!; val m = MemoryItem(u.toString(), i.isImage, 0L, i.durationMs, i.width, i.height); val t0 = System.currentTimeMillis()
            val ok = MemoriesStore.makeItem(ctx, m) { false }; val b = MemoriesStore.book(MemoriesStore.itemFile(ctx, m)); if (n.startsWith("hlg") || n.startsWith("pq")) TestKit.log("     $n (this emulator has no decoder for it): ${b != null}") else check(ok && b != null, "$n made in ${System.currentTimeMillis() - t0} ms"); b ?: continue
            TestKit.log("     $n ${b.w}x${b.h} ${b.count} pictures, ${MemoriesStore.itemFile(ctx, m).length() / 1000} KB")
            check(kotlin.math.abs(b.w.toFloat() / b.h - i.width.toFloat() / i.height) < 0.03f, "$n keeps its shape")
            val p = b.bytes(b.count / 2, 5).let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }; val s = b.bytes(b.count / 2, 1).let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
            check(p.width == b.w && p.height == b.h && TestKit.diff(s, p) < 6, "$n both sizes show the same (${TestKit.diff(s, p)})")
            val long = 360; val real = if (i.isImage) null else TestKit.frame(u, (b.count / 2) * 41_667L, long * b.w / maxOf(b.w, b.h), long * b.h / maxOf(b.w, b.h))
            if (real != null) { val d = TestKit.diff(real, p); TestKit.log("     $n against the phone's own picture: $d"); if (!n.startsWith("hlg") && !n.startsWith("pq")) check(d < 9, "$n has the right colours ($d)")
                val two = Bitmap.createBitmap(640, 180 * 2, Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(two); val k = 320f / real.width; c.drawBitmap(real, null, android.graphics.RectF(0f, 0f, 320f, real.height * k), null); c.drawBitmap(p, null, android.graphics.RectF(320f, 0f, 640f, real.height * k), null); TestKit.show(two, "mem_file_${n.substringBefore('.')}", 480) }
            else TestKit.show(p, "mem_file_${n.substringBefore('.')}", 360)
        }
        done()
    }

    /** A 12 megapixel photo and a 4K video stay as sharp as they are. */
    @Test
    fun s_fourK() {
        TestKit.log("== Memories stay 4K =="); val ctx = TestKit.ctx
        val b = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(b); c.drawColor(android.graphics.Color.WHITE); val p = android.graphics.Paint(); for (x in 0 until 4000 step 8) c.drawRect(x.toFloat(), 0f, x + 4f, 3000f, p)
        val f = File(ctx.cacheDir, "big.jpg"); f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }; b.recycle()
        val m = MemoryItem(Uri.fromFile(f).toString(), true, 0L, 0L, 4000, 3000); check(MemoriesStore.makeItem(ctx, m) { false }, "the photo is kept"); val k = MemoriesStore.book(MemoriesStore.itemFile(ctx, m))!!
        check(k.w == 4000 && k.h == 3000, "the photo is ${k.w}x${k.h}"); val l = k.level(1600f); val d = k.bytes(0, l).let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }; var lo = 255; var hi = 0; for (x in 1000 until 1040) { val v = android.graphics.Color.green(d.getPixel(x, 1500)); lo = minOf(lo, v); hi = maxOf(hi, v) }
        check(l == 5 && d.width == 4000 && hi - lo > 200, "its fine lines are all there ($lo to $hi)"); check(k.level(200f) == 1 && k.level(700f) == 3 && k.level(1200f) == 4, "sizes ${k.level(200f)} ${k.level(700f)} ${k.level(1200f)}"); d.recycle()
        done()
    }

    /** All twelve, as the film is saved. */
    private fun styles(from: Int, to: Int, aspect: String = Project.ASPECT_16_9, tag: String = "") {
        open(TestKit.asset("person.mp4"), aspect = aspect); slow(); TestKit.main { vm.addMemories(mix.map { TestKit.asset(it) }, from) }
        check(TestKit.waitFor(60) { vm.project!!.clips[0].memories?.items?.size == mix.size }, "memories added"); ready()
        if (aspect == Project.ASPECT_9_16) { check(TestKit.waitFor(10) { vm.project!!.clips[0].transform.scale > 1.3f }, "the shot fills the upright frame"); TestKit.main { val c = vm.project!!.clips[0]; TestKit.log("     framing ${c.transform.scale} ${c.transform.x} ${c.transform.y} keys ${c.keyframes.map { it.id + it.keys.size }}")
            vm.setMemoryFill(false); check(vm.project!!.clips[0].transform.scale == 1f && vm.project!!.clips[0].keyframes.isEmpty(), "whole shot"); vm.undo(); check(vm.project!!.clips[0].transform.scale > 1.3f, "and back") } }
        for (i in from..to) {
            val s = MemoryStyle.entries.firstOrNull { it.id == i } ?: continue; TestKit.main { vm.updateMemories { it.copy(style = i, front = s.front) } }; ready()
            TestKit.main { val c = vm.project!!.clips[0]; check(!c.memories!!.needsCut || MemoriesStore.matteFor(TestKit.ctx, c) != null, "${s.title}: cut-out there") }
            val t0 = System.currentTimeMillis(); val up = aspect == Project.ASPECT_9_16
            export("mem$tag${i}")?.let { f -> TestKit.log("     ${s.title}: ${(System.currentTimeMillis() - t0) / 1000} s, ${TestKit.durationMs(f)} ms"); strip(f, "mem$tag${i}", listOf(300, 1200, 2200, 3300, 4500, 5700), if (up) 240 else 426, if (up) 426 else 240) }
        }
    }
    @Test fun b_styles1() { TestKit.log("== Styles 1-4 =="); styles(0, 3); done() }
    @Test fun c_styles2() { TestKit.log("== Styles 5-8 =="); styles(4, 7); done() }
    @Test fun d_styles3() { TestKit.log("== Styles 9-12 =="); styles(8, 11); done() }
    @Test fun q_glass() { TestKit.log("== Glass =="); styles(11, 14); done() }
    @Test fun t_galleryUp() { TestKit.log("== Gallery upright =="); styles(13, 13, Project.ASPECT_9_16, "u"); done() }
    @Test fun r_glassUp() { TestKit.log("== Glass upright =="); styles(11, 13, Project.ASPECT_9_16, "u"); done() }
    @Test fun e_upright1() { TestKit.log("== Upright 1-6 =="); styles(0, 5, Project.ASPECT_9_16, "u"); done() }
    @Test fun f_upright2() { TestKit.log("== Upright 7-12 =="); styles(6, 11, Project.ASPECT_9_16, "u"); done() }

    @Test
    fun g_edits() {
        TestKit.log("== Memories: editing ==")
        open(TestKit.asset("person.mp4"), TestKit.asset("take1.mp4")); slow()
        fun m(): Memories? { var r: Memories? = null; TestKit.main { r = vm.project!!.clips[0].memories }; return r }
        TestKit.main { vm.addMemories(uris("take1.mp4", "scene.png", "tall.mp4"), 1) }; check(TestKit.waitFor(60) { vm.project!!.clips[0].memories?.items?.size == 3 }, "three added")
        check(m()!!.style == 1 && m()!!.front, "style with its own settings"); ready()
        TestKit.main { vm.addMemories(uris("coffee.jpg", "scene.png"), 0) }; check(TestKit.waitFor(60) { vm.project!!.clips[0].memories?.items?.size == 4 }, "one more, the same one not twice"); check(m()!!.style == 1, "the style stays")
        TestKit.main { vm.moveMemory(0, 1) }; check(m()!!.items[1].uri.contains("take1"), "moved"); val st = m()!!.items[2].startMs; TestKit.main { vm.otherMoment(2) }; check(m()!!.items[2].startMs != st, "another moment $st → ${m()!!.items[2].startMs}"); ready()
        TestKit.main { vm.dropMemory(0) }; check(m()!!.items.size == 3, "one removed"); TestKit.main { vm.undo() }; check(m()!!.items.size == 4, "undo"); TestKit.main { vm.redo() }; check(m()!!.items.size == 3, "redo")
        TestKit.main { vm.updateMemories { it.copy(many = 1f) }; vm.setMemoryStyle(7) }; check(m()!!.many == 1f && m()!!.style == 7, "own settings stay with a new style")
        TestKit.main { vm.resetMemories() }; check(m()!!.many == 0.6f && m()!!.items.size == 3 && m()!!.style == 7, "reset")
        // Saved and opened again.
        var id = ""; TestKit.main { id = vm.project!!.id; vm.saveBlocking(); vm.openProject(id) }; SystemClock.sleep(1500); check(m()?.items?.size == 3, "still there after opening again"); ready()
        // Split: both pieces tell one story.
        TestKit.main { vm.updateMemories { it.copy(style = 0, front = false) }; vm.seek(3000) }; ready(); SystemClock.sleep(500); val whole = export("mem_whole"); TestKit.main { vm.clearSelection(); vm.seek(3000); vm.splitAtPlayhead() }
        check(TestKit.waitFor(20) { vm.project!!.clips.size == 3 && vm.project!!.clips[1].memories != null }, "split"); ready(); var l = 0L; TestKit.main { l = vm.project!!.clips[0].lengthMs }
        val cut = export("mem_split"); if (whole != null && cut != null) for (t in listOf(1500L, l + 250, 5200L)) { val d = TestKit.diff(TestKit.frame(Uri.fromFile(whole), t * 1000), TestKit.frame(Uri.fromFile(cut), t * 1000)); check(d < 5, "same picture at $t as before the split ($d)") }
        TestKit.main { vm.undo() }; check(TestKit.waitFor(10) { vm.project!!.clips.size == 2 }, "split undone")
        // Nobody in the picture, and a photo as the main shot.
        TestKit.main { vm.clearSelection(); val p = vm.project!!; vm.seek(p.clips[0].lengthMs + 500) }; SystemClock.sleep(800); TestKit.main { check(vm.memoryClip?.uri?.contains("take1") == true, "the clip at the playhead"); vm.addMemories(uris("scene.png"), 1) }
        check(TestKit.waitFor(60) { vm.project!!.clips[1].memories?.items?.size == 1 }, "one memory on a clip with nobody in it"); ready(); export("mem_nobody")?.let { val a = vm.project!!.clips[0].lengthMs; strip(it, "mem_nobody", listOf(a + 200, a + 1000, a + 2000, a + 2600, a + 3200, a + 3800)) }
        TestKit.main { vm.removeMemories() }; TestKit.main { check(vm.project!!.clips[1].memories == null && vm.project!!.clips[0].memories != null, "None takes them off this clip only") }
        done()
    }

    @Test
    fun h_more() {
        TestKit.log("== Memories: photo, transition, beat, real export ==")
        open(TestKit.asset("person.mp4"), TestKit.asset("person.mp4")); slow()
        TestKit.main { val p = vm.project!!; val it = listOf("take1.mp4", "scene.png", "tall.mp4").map { n -> MemoryItem(TestKit.asset(n).toString(), n.endsWith("png"), 0, 4000, 640, 360) }
            vm.applyEdit(p.copy(clips = p.clips.mapIndexed { i, c -> c.copy(speed = 0.5f, memories = Memories(style = if (i == 0) 1 else 5, items = it, front = true)) }, transitions = listOf(Transition(p.clips[1].id, "dissolve", durationMs = 900)),
                audio = listOf(com.cineforge.app.model.AudioClip(uri = TestKit.asset("music.m4a").toString(), name = "Score", sourceDurationMs = 40000, endMs = 6000))) ) }
        ready(); export("mem_cross")?.let { strip(it, "mem_cross", listOf(2300, 2600, 2850, 3000, 3150, 3500)) }
        TestKit.main { vm.seek(500) }; SystemClock.sleep(500); TestKit.main { vm.toggleMemoryBeat() }; check(TestKit.waitFor(60) { vm.beatMarks.isNotEmpty() }, "beats found"); SystemClock.sleep(500)
        TestKit.main { val r = vm.testHolder().anim[vm.project!!.clips[0].id]!!.memories!!; check(r.beats.isNotEmpty() && r.beats.all { it < r.totalS }, "beats in the clip: ${r.beats.size} in ${r.totalS} s") }
        // The app's own export while the memories aren't ready: it waits for them.
        open(TestKit.asset("person.mp4")); slow(); MemoriesStore.dir(TestKit.ctx).listFiles()?.forEach { it.delete() }
        TestKit.main { vm.addMemories(uris("take1.mp4", "scene.png", "tall.mp4", "take2.mp4"), 3) }; check(TestKit.waitFor(60) { vm.project!!.clips[0].memories != null }, "added")
        TestKit.main { vm.exportAuto = false; vm.exportShortSide = 720; vm.exportH264 = true; vm.export(); check(vm.exportWaits && !vm.exporting, "the export waits"); TestKit.log("     says ${vm.busy}") }
        check(TestKit.waitFor(600) { vm.exporting }, "then it starts"); TestKit.main { check(!vm.exportWaits && vm.memoryBusy == null, "everything was ready") }; check(TestKit.waitFor(900) { !vm.exporting }, "and ends")
        TestKit.main { TestKit.log("     says ${vm.message}"); check(vm.savedUri != null, "saved") }
        vm.savedUri?.let { u -> TestKit.show(TestKit.frame(u, 2_500_000, 1280, 720), "mem_real", 900) }
        done()
    }

    private fun top(): android.view.View { val m = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance(); return m.getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).first().window.decorView }
    private fun roots(v: android.view.View, out: ArrayList<androidx.compose.ui.node.RootForTest>) { if (v is androidx.compose.ui.node.RootForTest) out += v; if (v is android.view.ViewGroup) for (i in 0 until v.childCount) roots(v.getChildAt(i), out) }
    private fun nodes(): List<androidx.compose.ui.semantics.SemanticsNode> { val r = ArrayList<androidx.compose.ui.node.RootForTest>(); roots(top(), r); val o = ArrayList<androidx.compose.ui.semantics.SemanticsNode>(); fun go(n: androidx.compose.ui.semantics.SemanticsNode) { o += n; n.children.forEach { go(it) } }; r.forEach { go(it.semanticsOwner.rootSemanticsNode) }; return o }
    private fun tap(t: String): Boolean { for (k in 0 until 10) { var ok = false; TestKit.main { ok = nodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == t } == true && n.config.getOrNull(SemanticsActions.OnClick) != null }?.config?.getOrNull(SemanticsActions.OnClick)?.action?.invoke() == true }; if (ok) return true; SystemClock.sleep(700) }; return false }
    /** Scrolls whatever scrolls up and down. */
    private fun swipeUp() { TestKit.main { for (n in nodes()) { val r = n.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) ?: continue; if (r.value() < r.maxValue()) n.config.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(0f, n.size.height * 0.8f) } }; SystemClock.sleep(2200) }
    /** The preview has the picture of this moment (the emulator draws very slowly). */
    private fun settle(ms: Long) { TestKit.main { vm.pause() }; SystemClock.sleep(600); val a = com.cineforge.app.engine.Pulse.count.get(); TestKit.main { vm.seek(ms) }; TestKit.waitFor(40) { com.cineforge.app.engine.Pulse.count.get() > a + 1 }; SystemClock.sleep(6000) }

    /** What the eye sees: home, the start page, the panel, playing. */
    @Test
    fun i_screens() {
        TestKit.log("== Memories: screens ==")
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java] }; SystemClock.sleep(3000)
        check(tap("Memories"), "card on the home screen"); SystemClock.sleep(3500); TestKit.show(screen(), "ms_start", 420); swipeUp(); TestKit.show(screen(), "ms_start2", 420); swipeUp(); TestKit.show(screen(), "ms_start3", 420)
        TestKit.main { act.onBackPressedDispatcher.onBackPressed() }; SystemClock.sleep(1500); TestKit.show(screen(), "ms_home", 420)
        TestKit.main { vm.createMemories(TestKit.asset("person.mp4"), mix.map { TestKit.asset(it) }, 4, Project.ASPECT_16_9) }
        check(TestKit.waitFor(90) { vm.project?.clips?.size == 1 && vm.busy == null }, "film made from the home screen"); TestKit.main { check(vm.project!!.name.startsWith("Memories") && vm.project!!.clips[0].memories?.items?.size == mix.size, "with its memories: ${vm.project!!.name}") }
        slow(); SystemClock.sleep(1500); TestKit.show(screen(), "ms_busy", 420); ready()
        for (i in listOf(4, 0, 3, 5, 15)) { TestKit.main { vm.setMemoryStyle(i) }; SystemClock.sleep(1200); if (i == 15) ready(); settle(if (i == 15) 1700 else 3200); TestKit.show(screen(), "ms_panel$i", 420) }
        swipeUp(); TestKit.show(screen(), "ms_down1", 420); swipeUp(); TestKit.show(screen(), "ms_down2", 420); swipeUp(); TestKit.show(screen(), "ms_down3", 420)
        val mem = android.os.Debug.MemoryInfo().also { android.os.Debug.getMemoryInfo(it) }; TestKit.log("     memory ${mem.totalPss / 1024} MB")
        done()
    }

    /** Playing while everything changes: no crash, no errors, memory stays. */
    @Test
    fun j_stress() {
        TestKit.log("== Memories: playing and changing ==")
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java] }; SystemClock.sleep(2000)
        TestKit.main { vm.createMemories(TestKit.asset("person.mp4"), mix.map { TestKit.asset(it) }, 0, Project.ASPECT_9_16) }; check(TestKit.waitFor(90) { vm.project?.clips?.size == 1 && vm.busy == null }, "film made"); slow(); ready()
        fun mb(): Int { val m = android.os.Debug.MemoryInfo(); android.os.Debug.getMemoryInfo(m); return m.totalPss / 1024 }
        val r = java.util.Random(5); var start = 0; var top = 0; val t0 = System.currentTimeMillis(); var n = 0
        while (System.currentTimeMillis() - t0 < 300_000) {
            TestKit.main { when (r.nextInt(12)) {
                0, 1, 2 -> vm.setMemoryStyle(MemoryStyle.entries[r.nextInt(MemoryStyle.entries.size)].id); 3 -> vm.updateMemories { it.copy(many = r.nextFloat(), size = r.nextFloat()) }; 4, 5 -> vm.otherMoment(r.nextInt(5)); 6 -> vm.updateMemories { it.copy(back = r.nextInt(7), front = r.nextBoolean()) }; 7 -> vm.undo(); 8 -> vm.seek(r.nextInt(6000).toLong())
                9 -> vm.togglePlay(); 10 -> vm.updateMemories { it.copy(seed = r.nextInt(50), punch = r.nextFloat()) }; else -> if (vm.project!!.clips[0].memories!!.items.size > 3) vm.dropMemory(0) else vm.undo() } }
            n++; SystemClock.sleep(300L + r.nextInt(2200)); val m = mb(); if (n == 15) start = m; top = maxOf(top, m)
        }
        TestKit.log("     $n changes, memory at first $start MB, highest $top MB, now ${mb()} MB"); check(top < start + 500, "memory stays")
        TestKit.main { vm.updateMemories { it.copy(style = 1, front = true, back = 0) } }; ready(); settle(5200); TestKit.show(screen(), "ms_words", 420)
        check(vm.project != null, "still alive"); done()
    }

    /** Films made with 9.15.0 had words and a style with a year: both are gone, the film opens. */
    @Test
    fun l_old() {
        TestKit.log("== Memories: films from 9.15.0 ==")
        val j = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val m = j.decodeFromString(Memories.serializer(), """{"style":9,"items":[{"uri":"a","image":true}],"line1":"THANK YOU","line2":"2026","title":true,"many":0.3}"""); check(m.items.size == 1 && m.many == 0.3f && m.look == MemoryStyle.WALL, "an old film with the year opens as ${m.look.title}")
        check(MemoryStyle.entries.map { it.id } == listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 10, 11) && MemoryStyle.of(10) == MemoryStyle.PROJECTOR && MemoryStyle.of(11) == MemoryStyle.GLASS, "styles keep their numbers"); done()
    }

    /** A photo as the main shot, a compound clip with memories in it, one memory only, odd words. */
    @Test
    fun k_kinds() {
        TestKit.log("== Memories: photo, compound ==")
        val b = TestKit.frame(TestKit.asset("person.mp4"), 500_000, 1280, 720); val ph = File(TestKit.ctx.filesDir, "test_mp.png"); ph.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        open(Uri.fromFile(ph)); TestKit.main { vm.applyEdit(vm.project!!.let { p -> p.copy(clips = p.clips.map { it.copy(endMs = 5000) }) }); vm.addMemories(uris("take1.mp4"), 1) }; check(TestKit.waitFor(60) { vm.project!!.clips[0].memories != null }, "one memory on a photo"); ready()
        export("mem_photo")?.let { strip(it, "mem_photo", listOf(200, 900, 1800, 2700, 3600, 4700)) }
        open(TestKit.asset("person.mp4"), TestKit.asset("take2.mp4")); slow(); TestKit.main { vm.addMemories(uris("take1.mp4", "scene.png", "coffee.jpg"), 10) }; check(TestKit.waitFor(60) { vm.project!!.clips[0].memories != null }, "added")
        TestKit.main { vm.testBakeShort = 360; vm.select(Selection.Clip(vm.project!!.clips[0].id)); vm.makeCompound() }; check(TestKit.waitFor(900) { vm.bakeBusy == null && vm.project!!.clips[0].nest != null }, "compound clip made")
        val u = vm.project!!.clips[0].uri; TestKit.show(TestKit.frame(Uri.parse(u), 3_000_000, 640, 360), "mem_compound"); check(TestKit.diff(TestKit.frame(Uri.parse(u), 3_000_000, 320, 180), TestKit.frame(TestKit.asset("person.mp4"), 750_000, 320, 180)) > 12, "the memories are in it")
        done()
    }

    /** 60 pictures a second with somebody small further back: every picture has its own cut-out, only the main person is in it. */
    @Test
    fun m_crowd() {
        TestKit.log("== Memories: 60 a second, a stranger in the back ==")
        val u = TestKit.asset("crowd60.mp4"); val c = com.cineforge.app.model.VideoClip(uri = u.toString(), name = "crowd", sourceDurationMs = 1500, startMs = 0, endMs = 1500, width = 1280, height = 720, fps = 60f)
        MemoriesStore.dir(TestKit.ctx).listFiles()?.filter { it.name.endsWith(".matte") }?.forEach { it.delete() }; val t0 = System.currentTimeMillis()
        check(MemoriesStore.makeMatte(TestKit.ctx, c, { false }) { }, "cut out in ${(System.currentTimeMillis() - t0) / 1000} s"); val b = MemoriesStore.matte(MemoriesStore.matteFor(TestKit.ctx, c)!!)!!
        check(b.count in 86..91, "a cut-out for each of ${b.count} pictures, ${b.w}x${b.h}"); val buf = java.nio.ByteBuffer.allocate(b.w * b.h); val mid = FloatArray(b.count); var far = 0f; var head = 1f
        for (k in 0 until b.count) {
            b.read(k, buf); val a = buf.array(); fun at(x: Int, y: Int) = (a[y * b.h / 720 * b.w + x * b.w / 1280].toInt() and 255) / 255f
            val off = (-60 + 160 * k / 60f).toInt(); var n = 0f; var sx = 0f; for (x in 0 until 1000 step 4) { val v = at(x, 400); n += v; sx += v * x }; mid[k] = if (n > 0) sx / n else 0f
            var f = 0f; for (y in 440 until 550 step 5) for (x in 1080 until 1170 step 5) f += at(x, y); far = max(far, f / (22 * 18)); head = min(head, at(380 + off, 380))
            if (k == 31) { val o = Bitmap.createBitmap(b.w, b.h, Bitmap.Config.ARGB_8888); o.setPixels(IntArray(b.w * b.h) { val v = a[it].toInt() and 255; -0x1000000 or (v shl 16) or (v shl 8) or v }, 0, b.w, 0, 0, b.w, b.h); TestKit.show(o, "mem_crowd") }
        }
        var worst = 0f; for (k in 3 until b.count - 3) worst = max(worst, kotlin.math.abs(mid[k] - (mid[k - 1] + mid[k + 1]) / 2))
        check(far < 0.04f, "the stranger is left out ($far)"); check(head > 0.9f, "the main person is whole ($head)"); check(worst < 3f, "the cut-out moves evenly with the person (off by $worst of 1280)")
        check((mid[b.count - 4] - mid[3]) in 170f..300f, "and about as far as they do (${mid[b.count - 4] - mid[3]})")
        done()
    }

    /** The real size of a 4K film, with 16 bits a colour, as Export makes it. */
    @Test
    fun n_4k() {
        TestKit.log("== Memories in 4K =="); open(TestKit.asset("person.mp4")); TestKit.main { vm.applyEdit(vm.project!!.let { p -> p.copy(clips = p.clips.map { it.copy(endMs = 700) }) }); vm.addMemories(uris("coffee.jpg", "take1.mp4"), 3) }
        check(TestKit.waitFor(60) { vm.project!!.clips[0].memories != null }, "added"); ready()
        try { var comp: androidx.media3.transformer.Composition? = null; TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(2160, true) }
            val f = try { TestKit.export(comp!!, "mem_4k", sec = 1500, stuckSec = 600) } finally { TestKit.main { vm.testRestorePreview() } }
            val i = com.cineforge.app.model.MediaProbe.probe(TestKit.ctx, Uri.fromFile(f)); check(i?.width == 3840 && i.height == 2160, "the file is ${i?.width}x${i?.height}, ${i?.durationMs} ms"); TestKit.show(TestKit.frame(Uri.fromFile(f), 400_000, 1280, 720), "mem_4k", 1000)
        } catch (e: Throwable) { check(false, "4K export: $e") }
        done()
    }

    /** Somebody crossing a bright green room quickly: wherever the cut-out is late or early, green shows at the edge. Also in slow motion (new pictures in between) and as a 60p film. */
    @Test
    fun o_trace() {
        TestKit.log("== Memories: the cut-out follows the person =="); open(TestKit.asset("green30.mp4")); TestKit.main { vm.addMemories(uris("coffee.jpg"), 3) }
        check(TestKit.waitFor(60) { vm.project!!.clips[0].memories != null }, "added"); TestKit.main { vm.updateMemories { it.copy(back = 5, punch = 0f, many = 0f) } }; ready()
        for ((name, speed, smooth) in listOf(Triple("normal", 1f, true), Triple("slow", 0.3f, true), Triple("slow_plain", 0.3f, false))) {
            TestKit.main { val p = vm.project!!; vm.applyEdit(p.copy(clips = p.clips.map { it.copy(speed = speed, smoothSlowMo = smooth) })) }; ready(); val f = export("trace_$name") ?: continue
            val len = TestKit.durationMs(f); val n = 14; var all = 0f; var worst = 0f; val pics = ArrayList<Bitmap>()
            for (k in 1..n) { val b = TestKit.frame(Uri.fromFile(f), len * 1000L * k / (n + 2), 640, 360); var g = 0; for (y in 0 until 345) for (x in 0 until 640) { val c = b.getPixel(x, y); val r = Color.red(c); val gr = Color.green(c); val bl = Color.blue(c); if (gr > 60 && gr > r * 1.4f && gr > bl * 1.4f) g++ }; all += g; worst = max(worst, g.toFloat()); if (k % 3 == 1) pics += b }
            check(all / n < 60f && worst < 140f, "$name: green at the edge ${all / n} points a picture, at most $worst ($len ms)")
            val s = Bitmap.createBitmap(1280, 720 + 360, Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(s); pics.take(6).forEachIndexed { i, b -> c.drawBitmap(b, (i % 2 * 640).toFloat(), (i / 2 * 360).toFloat(), null) }; TestKit.show(s, "trace_$name", 1000)
        }
        done()
    }

    /** The person stands still from a moment on (or all the time) while everything else goes on; also in a split clip, and in the preview after a jump. */
    @Test
    fun p_freeze() {
        TestKit.log("== Memories: freeze =="); open(TestKit.asset("green30.mp4")); TestKit.main { vm.addMemories(uris("coffee.jpg", "take1.mp4"), 3) }
        check(TestKit.waitFor(60) { vm.project!!.clips[0].memories != null }, "added"); TestKit.main { vm.updateMemories { it.copy(back = 5, punch = 0f, many = 0f, freeze = 1, freezeAt = 0.4f) } }; ready()
        /** Where the face is (its skin), in points of 640. */
        fun face(b: Bitmap): Float { var n = 0; var x0 = 0L; for (y in 120 until 300 step 2) for (x in 0 until 640 step 2) { val c = b.getPixel(x, y); val r = Color.red(c); val g = Color.green(c); val bl = Color.blue(c); if (r > 130 && r > g + 18 && r < g + 75 && g > bl && bl > 70) { n++; x0 += x } }; return if (n < 60) -1f else x0.toFloat() / n }
        fun at(f: File) = listOf(100L, 400L, 700L, 1000L, 1400L).map { face(TestKit.frame(Uri.fromFile(f), it * 1000, 640, 360)) }
        export("freeze1")?.let { f -> val a = at(f); strip(f, "freeze1", listOf(100, 400, 700, 1000, 1400)); check(a[1] - a[0] > 40 && a[2] - a[1] > 15 && kotlin.math.abs(a[3] - a[2]) < 3 && kotlin.math.abs(a[4] - a[2]) < 3, "moves, then stands still: $a") }
        TestKit.main { vm.updateMemories { it.copy(freeze = 2, freezeAt = 0.7f) } }; ready(); var whole = -1f
        export("freeze2")?.let { f -> val a = at(f); whole = a[0]; strip(f, "freeze2", listOf(100, 400, 700, 1000, 1400)); check(a.max() - a.min() < 9 && a[0] > 250, "still all the time: $a") }
        // Split in two: both pieces show the same still.
        TestKit.main { vm.seek(700); vm.splitAtPlayhead() }; check(TestKit.waitFor(20) { vm.project!!.clips.size == 2 }, "split"); ready()
        export("freeze3")?.let { f -> val a = at(f); strip(f, "freeze3", listOf(100, 400, 700, 1000, 1400)); check(a.max() - a.min() < 9 && kotlin.math.abs(a[0] - whole) < 9, "the same in both pieces: $a") }
        TestKit.main { vm.undo(); vm.updateMemories { it.copy(freeze = 1, freezeAt = 0.3f) } }; ready(); TestKit.main { vm.seek(1300) }; SystemClock.sleep(2500); val errors = CrashLog.snapshot().lines().filter { it.contains("still:") }; check(errors.isEmpty(), "the preview has its still after a jump $errors")
        // Focus goes together with it.
        TestKit.main { vm.updateMemories { it.copy(focus = 3, pull = 1f) } }; ready(); export("freeze4")?.let { f -> strip(f, "freeze4", listOf(100, 400, 700, 1000, 1400)) }
        done()
    }

    private fun run(): com.cineforge.app.engine.EyeRun? { var r: com.cineforge.app.engine.EyeRun? = null; TestKit.main { r = vm.testHolder().anim[vm.project!!.clips[0].id]?.memories?.eye }; return r }
    private fun frames(f: File, name: String, at: List<Float>, w: Int = 426, h: Int = 240) = strip(f, name, at.map { (it * 1000).toLong() }, w, h)
    private fun flight(w: com.cineforge.app.engine.EyeTimes) = listOf(w.t0 - 0.1f, w.t0 + (w.t1 - w.t0) * 0.25f, w.t0 + (w.t1 - w.t0) * 0.36f, w.t0 + (w.t1 - w.t0) * 0.5f, w.t0 + (w.t1 - w.t0) * 0.62f, w.t0 + (w.t1 - w.t0) * 0.76f, w.t0 + (w.t1 - w.t0) * 0.9f, w.t1 + 0.1f, (w.t1 + w.t2) / 2f, w.t2 + (w.t3 - w.t2) * 0.15f, w.t2 + (w.t3 - w.t2) * 0.4f, w.t2 + (w.t3 - w.t2) * 0.6f, w.t2 + (w.t3 - w.t2) * 0.75f, w.t3 - 0.1f, w.t3 + 0.15f)
    private fun lum(c: Int) = (Color.red(c) * 30 + Color.green(c) * 59 + Color.blue(c) * 11) / 100
    /** The pupil in the middle of the frame is dark, the iris around it has light fibres. */
    private fun iris(f: File, t: Float, what: String) { val b = TestKit.frame(Uri.fromFile(f), (t * 1e6f).toLong(), 640, 360); val x = b.width / 2; val y = b.height / 2; var hole = 255; for (dx in -9..9 step 3) for (dy in -9..9 step 3) hole = minOf(hole, lum(b.getPixel(x + dx, y + dy)))   // (a reflection may lie right on the pupil)
        var top = 0; for (a in 0 until 72) for (r in 26..42 step 4) { val q = a * 0.0873; top = maxOf(top, lum(b.getPixel(x + (r * Math.cos(q)).toInt(), y + (r * Math.sin(q)).toInt()))) }; check(hole < 40 && top > 70, "$what: pupil $hole, fibres $top") }

    /** v9.19: the flight into the eye. */
    @Test
    fun u_eye() {
        TestKit.log("== Into the eye =="); val ctx = TestKit.ctx; open(TestKit.asset("person.mp4")); slow(); TestKit.main { vm.addMemories(uris("take1.mp4", "scene.png", "tall.mp4", "coffee.jpg"), 15) }
        check(TestKit.waitFor(60) { vm.project!!.clips[0].memories?.items?.size == 4 }, "memories added"); ready()
        val r = run(); check(r?.inPlate != null && r.outPlate != null, "the eye was found"); r ?: return done(); val c = vm.project!!.clips[0]; check(c.memories!!.style == 15 && !c.memories!!.needsCut, "no cut-out needed")
        val t = com.cineforge.app.engine.EyeStore.trackFor(ctx, c)!!; check(t.seen > 0.95f && t.count > 20, "seen in ${t.seen} of ${t.count} pictures"); val p = com.cineforge.app.engine.EyeStore.head(r.inPlate!!)!!; TestKit.log("     iris ${p.r * 640} px at ${p.cx * 640}, ${p.cy * 360}, light ${p.light}, around ${p.around}, pupil ${p.pupil}, flight ${r.times.t0} ${r.times.t1} ${r.times.t2} ${r.times.t3}, note ${vm.eyeNote(c)}")
        check(p.r * 640 in 5.2f..9f && p.cy * 360 in 150f..176f, "where the eye is"); val w = r.times
        export("eye", 720)?.let { f ->
            frames(f, "eye", flight(w)); iris(f, w.t0 + (w.t1 - w.t0) * 0.5f, "flying in")
            // Before and after, the shot is as it was.
            val plain = TestKit.asset("person.mp4"); for (q in listOf(0.1f, w.t3 + 0.2f)) { val d = TestKit.diff(TestKit.frame(Uri.fromFile(f), (q * 1e6f).toLong(), 640, 360), TestKit.frame(plain, (q * 0.25f * 1e6f).toLong(), 640, 360)); check(d < 7, "the shot is untouched at $q s ($d)") }
            // In the middle a whole memory, sharp.
            val mid = TestKit.frame(Uri.fromFile(f), ((w.t1 + 0.4f) * 1e6f).toLong(), 640, 360); val d = (0..40).minOf { TestKit.diff(mid, TestKit.frame(TestKit.asset("take1.mp4"), it * 100_000L, 640, 360)) }; check(d < 22, "the first memory fills the picture ($d)")
        }
        // The other eye, another moment.
        val x0 = p.cx; val side = if (r.eye == 0) 2 else 1; TestKit.main { vm.updateMemories { it.copy(eye = side, eyeAt = 0.3f) } }; ready(); val r2 = run()!!; val p2 = r2.inPlate?.let { com.cineforge.app.engine.EyeStore.head(it) }; check(p2 != null && kotlin.math.abs(p2.cx - x0) > 0.05f, "the other eye (${p2?.cx} instead of $x0)"); check(r2.times.t0 > w.t0 + 0.3f, "later (${r2.times.t0})")
        export("eye_other", 360)?.let { f -> frames(f, "eye_other", flight(r2.times)); iris(f, r2.times.t0 + (r2.times.t1 - r2.times.t0) * 0.5f, "the other eye") }
        // Saved and opened again: nothing is looked for twice.
        var id = ""; TestKit.main { id = vm.project!!.id; vm.saveBlocking(); vm.openProject(id) }; SystemClock.sleep(1500); ready(5); check(run()?.inPlate != null && vm.project!!.clips[0].memories?.eye == side, "still there after opening again")
        done()
    }

    @Test
    fun v_eyeMore() {
        TestKit.log("== Into the eye: mirrored, split, frozen, photo, nobody =="); open(TestKit.asset("person.mp4")); slow(); TestKit.main { vm.addMemories(uris("take1.mp4", "scene.png"), 15) }; check(TestKit.waitFor(60) { vm.project!!.clips[0].memories != null }, "added"); ready()
        val r = run() ?: return check(false, "no eye").also { done() }; val w = r.times; val q = (w.t0 + (w.t1 - w.t0) * 0.5f); val whole = export("eye_whole")
        // Split while the camera is on its way: both pieces show one flight.
        TestKit.main { vm.clearSelection(); vm.seek(((w.t0 + (w.t1 - w.t0) * 0.4f) * 1000).toLong()); vm.splitAtPlayhead() }; check(TestKit.waitFor(20) { vm.project!!.clips.size == 2 }, "split"); ready(); val cut = export("eye_split")
        if (whole != null && cut != null) for (t in listOf(w.t0 + 0.3f, q, w.t1 - 0.1f, w.t2 + 0.4f, w.t3 - 0.2f)) { val d = TestKit.diff(TestKit.frame(Uri.fromFile(whole), (t * 1e6f).toLong()), TestKit.frame(Uri.fromFile(cut), (t * 1e6f).toLong())); check(d < 7, "the same at $t as before the split ($d)") }
        TestKit.main { vm.undo() }; check(TestKit.waitFor(10) { vm.project!!.clips.size == 1 }, "split undone")
        TestKit.main { val p = vm.project!!; vm.applyEdit(p.copy(clips = p.clips.map { it.copy(transform = it.transform.copy(flipH = true, scale = 1.2f, rotation = 8f)) })) }; ready(); export("eye_mirror")?.let { f -> frames(f, "eye_mirror", flight(w)); iris(f, q, "mirrored and turned") }
        TestKit.main { vm.undo(); vm.updateMemories { it.copy(freeze = 2, freezeAt = 0.8f) } }; ready(); export("eye_still")?.let { f -> frames(f, "eye_still", flight(w)); iris(f, q, "standing still") }
        // A photo of the person, upright film.
        val photo = File(TestKit.ctx.cacheDir, "me.png"); TestKit.frame(TestKit.asset("person.mp4"), 300_000L, 640, 360).let { b -> photo.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        open(Uri.fromFile(photo), aspect = Project.ASPECT_9_16); TestKit.main { val p = vm.project!!; vm.applyEdit(p.copy(clips = p.clips.map { it.copy(endMs = it.startMs + 8000) })); vm.addMemories(uris("tall.mp4", "scene.png", "take2.mp4"), 15) }; check(TestKit.waitFor(60) { vm.project!!.clips[0].memories != null }, "on a photo"); ready()
        check(vm.project!!.clips[0].transform.scale > 1.3f, "the photo fills the upright frame (${vm.project!!.clips[0].transform.scale})"); val u = run(); check(u?.inPlate != null, "the eye in the photo"); if (u != null) export("eye_photo")?.let { f -> frames(f, "eye_photo", flight(u.times), 240, 426) }
        // Nobody there.
        open(TestKit.asset("take1.mp4")); TestKit.main { vm.addMemories(uris("scene.png", "coffee.jpg"), 15) }; check(TestKit.waitFor(60) { vm.project!!.clips[0].memories != null }, "on a clip with nobody in it"); ready(); val n = run(); check(n != null && n.inPlate == null, "no eye"); check(vm.eyeNote(vm.project!!.clips[0])?.startsWith("No open eye") == true, "it says so: ${vm.eyeNote(vm.project!!.clips[0])}")
        if (n != null) export("eye_nobody")?.let { f -> frames(f, "eye_nobody", flight(n.times)) }
        done()
    }

    /** What the preview shows, jumping around and playing. */
    @Test
    fun w_eyeLive() {
        TestKit.log("== Into the eye: preview =="); val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity; TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java] }; SystemClock.sleep(2500)
        open(TestKit.asset("person.mp4")); slow(); TestKit.main { vm.addMemories(uris("take1.mp4", "scene.png", "tall.mp4"), 15) }; check(TestKit.waitFor(60) { vm.project!!.clips[0].memories != null }, "added"); ready(); val w = run()?.times ?: return check(false, "no eye").also { done() }
        val b = Bitmap.createBitmap(3 * 360, 3 * 400, Bitmap.Config.ARGB_8888); val cv = android.graphics.Canvas(b)
        for ((i, t) in listOf(0.2f, w.t0 + (w.t1 - w.t0) * 0.4f, w.t0 + (w.t1 - w.t0) * 0.6f, w.t0 + (w.t1 - w.t0) * 0.85f, (w.t1 + w.t2) / 2f, w.t2 + (w.t3 - w.t2) * 0.2f, w.t2 + (w.t3 - w.t2) * 0.5f, w.t2 + (w.t3 - w.t2) * 0.8f, w.t3 + 0.1f).withIndex()) { settle((t * 1000).toLong()); SystemClock.sleep(900); val s = screen(); if (i == 2) TestKit.show(s, "eye_screen", 540); cv.drawBitmap(s, android.graphics.Rect(0, 0, s.width, s.width * 400 / 360), android.graphics.Rect(i % 3 * 360, i / 3 * 400, i % 3 * 360 + 360, i / 3 * 400 + 400), null) }
        TestKit.main { vm.seek(0) }; swipeUp(); SystemClock.sleep(900); TestKit.show(screen(), "eye_screen2", 540)
        TestKit.show(b, "eye_live", 1080); TestKit.main { vm.seek(0); vm.togglePlay() }; SystemClock.sleep(9000); TestKit.main { vm.pause() }
        // Through every style and back.
        for (i in listOf(0, 11, 15, 4, 15, 2, 15)) { TestKit.main { vm.setMemoryStyle(i) }; SystemClock.sleep(700) }; ready(); TestKit.main { vm.pause() }; check(run()?.inPlate != null, "back to the eye"); SystemClock.sleep(500); done()
    }
}
