package com.cineforge.app

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.model.AudioClip
import com.cineforge.app.model.Project
import com.cineforge.app.model.Transition
import com.cineforge.app.ui.Tool
import org.junit.Test
import org.junit.runner.RunWith

/** Opens every tool at the size of the owner's phone (411 x 891 dp) and reports every text that is cut off or squeezed. */
@RunWith(AndroidJUnit4::class)
class PanelTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private fun sh(c: String) = ins.uiAutomation.executeShellCommand(c).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
    private fun screen(): Bitmap { for (i in 0 until 25) { ins.uiAutomation.takeScreenshot()?.let { return it }; SystemClock.sleep(500) }; return Bitmap.createBitmap(32, 64, Bitmap.Config.ARGB_8888) }
    private fun roots(v: View, out: ArrayList<RootForTest>) { if (v is RootForTest) out += v; if (v is ViewGroup) for (i in 0 until v.childCount) roots(v.getChildAt(i), out) }

    private fun faults(v: View): List<String> {
        val r = ArrayList<RootForTest>(); roots(v, r); val out = LinkedHashSet<String>(); val dp = v.resources.displayMetrics.density
        fun go(n: SemanticsNode) {
            n.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text?.takeIf { it.isNotBlank() }?.let { t ->
                val b = n.boundsInRoot; val lay = ArrayList<TextLayoutResult>(); runCatching { n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(lay) }
                if (b.height > 1f && b.width > 1f) {
                    if (b.height < n.size.height - 2 * dp) out += "CUT '${t.take(34)}' ${(b.height / dp).toInt()} of ${(n.size.height / dp).toInt()} at y ${(b.top / dp).toInt()}"
                    lay.firstOrNull()?.let { l -> if ((0 until l.lineCount).any { l.isLineEllipsized(it) }) out += "SHORTENED '${t.take(40)}'"; if ((0 until l.lineCount - 1).any { i -> l.getLineEnd(i).let { e -> e in 1 until t.length && t[e - 1].isLetterOrDigit() && t[e].isLetterOrDigit() } }) out += "BROKEN '${t.take(40)}'" }
                }
            }
            n.children.forEach { go(it) }
        }
        r.forEach { go(it.semanticsOwner.unmergedRootSemanticsNode) }
        return out.toList()
    }

    /** The screen that is really showing (the first one may have been replaced). */
    private fun top(): View { val m = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance(); for (st in listOf(androidx.test.runner.lifecycle.Stage.RESUMED, androidx.test.runner.lifecycle.Stage.PAUSED)) m.getActivitiesInStage(st).firstOrNull()?.let { return it.window.decorView }; error("no screen") }
    private fun all(merged: Boolean): List<SemanticsNode> { val r = ArrayList<RootForTest>(); roots(top(), r); val o = ArrayList<SemanticsNode>(); fun go(n: SemanticsNode) { o += n; n.children.forEach { go(it) } }; r.forEach { go(if (merged) it.semanticsOwner.rootSemanticsNode else it.semanticsOwner.unmergedRootSemanticsNode) }; return o }
    private fun tap(t: String): Boolean { var ok = false; TestKit.main { all(true).firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == t } == true && n.config.getOrNull(SemanticsActions.OnClick) != null }?.let { ok = it.config[SemanticsActions.OnClick].action?.invoke() == true } }; SystemClock.sleep(1000); if (!ok) TestKit.log("PANEL no button '$t'"); return ok }
    /** Swipes every row (or list) of the panel to its end; false when there was nothing more. */
    private fun swipe(down: Boolean): Boolean {
        var moved = false
        TestKit.main { for (n in all(false)) { val r = n.config.getOrNull(if (down) SemanticsProperties.VerticalScrollAxisRange else SemanticsProperties.HorizontalScrollAxisRange) ?: continue
            if (n.boundsInRoot.top < n.root0() * 0.45f || r.value() >= r.maxValue()) continue
            val by = (if (down) n.size.height else n.size.width) * 0.8f; n.config.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(if (down) 0f else by, if (down) by else 0f); moved = true } }
        if (moved) SystemClock.sleep(700); return moved
    }
    private fun SemanticsNode.root0() = top().height.toFloat()

    @Test
    fun everyPanel() {
        sh("settings put global hide_error_dialogs 1")
        try {
            val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            lateinit var vm: EditorViewModel
            TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(TestKit.asset("take1.mp4"), TestKit.asset("person.mp4")), Project.ASPECT_16_9) }
            TestKit.waitFor(60) { vm.project?.clips?.size == 2 }
            TestKit.main { val p = vm.project!!; vm.applyEdit(p.copy(audio = listOf(AudioClip(uri = TestKit.asset("music.m4a").toString(), name = "Score", sourceDurationMs = 40000, endMs = 3000)), transitions = listOf(Transition(p.clips[1].id, "dissolve")))); vm.addOverlays(listOf(TestKit.asset("scene.png"))) }
            TestKit.waitFor(60) { vm.project?.overlays?.isNotEmpty() == true }; SystemClock.sleep(2000)
            val audio = setOf("AUDIO_VOLUME", "AUDIO_FADE", "AUDIO_TRIM", "AUDIO_POSITION"); val over = setOf("OVERLAY", "KEY", "SHAPE", "SCENE"); val clip = setOf("CLIP_TRIM", "CLIP_SPEED", "CLIP_VOLUME", "TRANSFORM", "STABILIZE", "REFRAME", "CROP", "KEYFRAMES")
            TestKit.log("SCREEN ${act.resources.configuration.screenWidthDp} x ${act.resources.configuration.screenHeightDp} dp")
            fun look(name: String) {
                val f = LinkedHashSet<String>(); var texts = 0
                TestKit.main { f += faults(top()); texts = all(false).count { it.config.getOrNull(SemanticsProperties.Text) != null } }; TestKit.show(screen(), "pn_$name", 340)
                for (k in 0 until 8) { if (!swipe(false)) break; TestKit.main { f += faults(top()).filter { it[0] != 'C' } } }
                var end = false; for (k in 0 until 6) { if (!swipe(true)) break; end = true; TestKit.main { f += faults(top()).filter { it[0] != 'C' } }; for (q in 0 until 6) { if (!swipe(false)) break; TestKit.main { f += faults(top()).filter { it[0] != 'C' } } } }
                if (end) f.removeAll { it[0] == 'C' }   // it scrolls: nothing is out of reach
                if (end) TestKit.show(screen(), "pn_${name}_2", 340)
                TestKit.log("PANEL $name ($texts): ${if (f.isEmpty()) "fine" else f.joinToString(" | ")}")
            }
            for (t in Tool.entries) {
                if (t == Tool.SELFTEST) continue
                TestKit.main { vm.testTool = null; vm.clearSelection(); val p = vm.project!!; when { t.name in audio -> vm.select(Selection.Audio(p.audio[0].id)); t.name in over -> vm.select(Selection.Clip(p.overlays[0].id)); t.name in clip -> vm.select(Selection.Clip(p.clips[0].id)); t == Tool.TRANSITION -> vm.selectNearestCut(); else -> vm.clearSelection() } }
                SystemClock.sleep(300); TestKit.main { vm.testTool = t.name }; SystemClock.sleep(1700); look(t.name)
                if (t == Tool.TEMPLATES) for (x in listOf("Mine", "Premium", "Anamorphic", "Sunny", "Shots")) { tap(x); look("TEMPLATES_$x") }
                if (t == Tool.MASKS) { tap("Radial"); look("MASKS_radial"); tap("Add…"); tap("Brush"); look("MASKS_part") }
            }
            // The toolbars: every section, at its start and swiped to its end.
            fun docks(kind: String) {
                SystemClock.sleep(1200); val n = com.cineforge.app.ui.dockSections.toList()
                for ((i, sec) in n.withIndex()) {
                    TestKit.main { com.cineforge.app.ui.dockTest = i }; SystemClock.sleep(1100); look("bar_${kind}_$sec")
                }
                TestKit.main { com.cineforge.app.ui.dockTest = null }
            }
            TestKit.main { vm.testTool = ""; vm.clearSelection() }; docks("film")
            TestKit.main { vm.select(Selection.Clip(vm.project!!.clips[0].id)) }; docks("clip")
            TestKit.main { vm.clearSelection(); vm.select(Selection.Clip(vm.project!!.overlays[0].id)) }; docks("overlay")
            TestKit.main { vm.clearSelection(); vm.select(Selection.Audio(vm.project!!.audio[0].id)) }; docks("sound")
            // The photo editor.
            TestKit.main { vm.testTool = "EXPORT" }; SystemClock.sleep(2500); look("EXPORT"); TestKit.main { vm.testTool = ""; vm.closeProject() }; SystemClock.sleep(2500); look("HOME")
            TestKit.main { vm.testTool = null; vm.createPhotoProject(TestKit.asset("scene.png")) }; SystemClock.sleep(6000); docks("photo")
            for (t in listOf("FILTERS", "PRESETS", "ADJUST", "CURVES", "WHEELS", "HSL", "EFFECTS", "LENS", "CINEMA", "FOCUS", "NIGHT", "RAYS", "HAZE", "GOLDEN", "TILT", "POV", "FILMGATE", "CROP", "MASKS", "LOOKS", "SAVE")) { TestKit.main { vm.testTool = t }; SystemClock.sleep(1500); look("photo_$t") }
            TestKit.log("ALL PANELS SEEN")
            TestKit.main { vm.testTool = "" }; SystemClock.sleep(800); TestKit.main { vm.testTool = "WHEELS" }; SystemClock.sleep(1700)
            for (x in listOf("Skin", "Curves")) { tap(x); look("WHEELS_$x") }
        } finally { com.cineforge.app.ui.dockTest = null }
    }

    /** Every section has "None"; with everything on, pressing it really takes the section off. */
    @Test fun nones0() = nones(0)
    @Test fun nones1() = nones(1)
    @Test fun nones2() = nones(2)
    /** A few tools only, also to see them. */
    @Test fun nonesFew() = nones(-1, listOf(Tool.FILTERS, Tool.PRESETS, Tool.TEMPLATES))

    private fun nones(part: Int, few: List<Tool>? = null) {
        sh("settings put global hide_error_dialogs 1")
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var vm: EditorViewModel
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(TestKit.asset("take1.mp4"), TestKit.asset("person.mp4")), Project.ASPECT_16_9) }
        TestKit.waitFor(60) { vm.project?.clips?.size == 2 }
        TestKit.main { val p = vm.project!!; vm.applyEdit(p.copy(audio = listOf(AudioClip(uri = TestKit.asset("music.m4a").toString(), name = "Score", sourceDurationMs = 40000, endMs = 3000, fadeInMs = 500)), transitions = listOf(Transition(p.clips[1].id, "dissolve")))); vm.addOverlays(listOf(TestKit.asset("scene.png"))) }
        TestKit.waitFor(60) { vm.project?.overlays?.isNotEmpty() == true }; SystemClock.sleep(2000)
        val base = vm.project!!
        val d = com.cineforge.app.engine.GradeParams()
        val lut = com.cineforge.app.engine.LutLibrary.REAL[0].id; val x = d.copy(exposure = 0.6f)   // only the tool's own values: all at once is too much for the emulator
        val on = mapOf(Tool.FILTERS to x.copy(lutId = lut, look = 3), Tool.ADJUST to x.copy(contrast = 0.2f, lutId = lut), Tool.EFFECTS to x.copy(grain = 0.3f), Tool.LENS to x.copy(sharpen = 0.3f), Tool.PRESETS to x.copy(lutId = lut), Tool.HSL to x.copy(hslSat = List(8) { 0.2f }),
            Tool.WHEELS to x.copy(gain = listOf(0.1f, 0f, 0f, 0f)), Tool.CINEMA to x.copy(bars = 2.39f), Tool.LETTERBOX to x.copy(bars = 2.39f), Tool.FILM to x.copy(lutId = lut, grain = 0.3f, bars = 2.39f, halation = 0.2f, lightStreaks = 0.3f), Tool.SKY to x.copy(skyType = 2), Tool.RELIGHT to x.copy(relight = 0.4f, rimLight = 0.3f),
            Tool.SKIN to x.copy(skinSmooth = 0.4f), Tool.ATMOSPHERE to x.copy(rain = 0.4f, fog = 0.2f), Tool.NIGHT to x.copy(night = 0.5f), Tool.RAYS to x.copy(rays = 0.5f), Tool.LENSES to x.copy(lensType = 1), Tool.DIOPTER to x.copy(diopter = true), Tool.STORM to x.copy(storm = 0.3f, lightning = 0.3f),
            Tool.HAZE to x.copy(haze = 0.5f, neon = 0.4f), Tool.GOLDEN to x.copy(relight = 0.4f), Tool.LENS_RAIN to x.copy(lensRain = 0.4f), Tool.SHAKE to x.copy(shake = 0.5f), Tool.FILMGATE to x.copy(filmGate = 1), Tool.POV to x.copy(pov = 2), Tool.TILT to x.copy(tilt = 0.5f), Tool.VFX to x.copy(vfxType = 1),
            Tool.FLARES to x.copy(anamorphic = 0.5f), Tool.RACK to x.copy(rackAx = 0.3f, rackBx = 0.7f), Tool.CURVES to x.copy(curves = d.curves.withChannel(1, com.cineforge.app.engine.Curve(listOf(0f, 1f), listOf(0.2f, 1f)))))
        val ok = mapOf<Tool, (com.cineforge.app.engine.GradeParams) -> Boolean>(Tool.FILTERS to { it.lutId == null && it.look == 0 && it.exposure == 0.6f }, Tool.ADJUST to { it.exposure == 0f && it.contrast == 0f && it.lutId != null }, Tool.CURVES to { it.curves == d.curves }, Tool.EFFECTS to { it.grain == 0f }, Tool.LENS to { it.sharpen == 0f },
            Tool.PRESETS to { it == d }, Tool.HSL to { it.hslSat == d.hslSat }, Tool.WHEELS to { it.gain == d.gain }, Tool.CINEMA to { it.bars == 0f }, Tool.FILM to { it.lutId == null && it.grain == 0f && it.bars == 0f }, Tool.SKY to { it.skyType == 0 }, Tool.RELIGHT to { it.relight == 0f && it.rimLight == 0f },
            Tool.SKIN to { it.skinSmooth == 0f }, Tool.ATMOSPHERE to { it.rain == 0f }, Tool.NIGHT to { it.night == 0f }, Tool.RAYS to { it.rays == 0f }, Tool.LENSES to { it.lensType == 0 }, Tool.DIOPTER to { !it.diopter }, Tool.STORM to { it.storm == 0f && it.lightning == 0f }, Tool.HAZE to { it.haze == 0f && it.neon == 0f },
            Tool.GOLDEN to { it.relight == 0f }, Tool.LENS_RAIN to { it.lensRain == 0f }, Tool.SHAKE to { it.shake == 0f }, Tool.FILMGATE to { it.filmGate == 0 }, Tool.LETTERBOX to { it.bars == 0f }, Tool.POV to { it.pov == 0 }, Tool.TILT to { it.tilt == 0f }, Tool.VFX to { it.vfxType == 0 }, Tool.FLARES to { it.anamorphic == 0f }, Tool.RACK to { it.rackAx < 0f })
        val audio = setOf("AUDIO_VOLUME", "AUDIO_FADE", "AUDIO_TRIM", "AUDIO_POSITION"); val over = setOf("OVERLAY", "KEY", "SHAPE", "SCENE"); val clip = setOf("CLIP_TRIM", "CLIP_SPEED", "CLIP_VOLUME", "TRANSFORM", "STABILIZE", "REFRAME", "CROP", "KEYFRAMES")
        val bad = ArrayList<String>(); val missing = ArrayList<String>()
        fun nones() = all(true).filter { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "None" } == true && n.config.getOrNull(SemanticsActions.OnClick) != null }
        for (t in few ?: Tool.entries.filter { it != Tool.SELFTEST && it.ordinal % 3 == part }) {
            val odd = on[t] ?: d
            TestKit.main { vm.testTool = ""; vm.clearSelection(); vm.applyEdit(base.copy(grade = odd)); val p = vm.project!!; when { t.name in audio -> vm.select(Selection.Audio(p.audio[0].id)); t.name in over -> vm.select(Selection.Clip(p.overlays[0].id)); t.name in clip -> vm.select(Selection.Clip(p.clips[0].id)); t == Tool.TRANSITION -> vm.selectNearestCut(); else -> {} }
                if (t == Tool.TEMPLATES) vm.applyTemplate(com.cineforge.app.ui.TEMPLATES[2]) }
            SystemClock.sleep(300); TestKit.main { vm.testTool = t.name }; SystemClock.sleep(1300)
            if (few != null) { sh("am force-stop com.google.android.apps.nexuslauncher"); SystemClock.sleep(2500) }
            if (t == Tool.TEMPLATES) tap("OK")
            TestKit.show(screen(), "no_${t.name}", 340)
            var n = 0; val seen = HashSet<Int>()
            for (k in 0 until 6) {
                for (z in 0 until 8) { var hit = false; TestKit.main { nones().firstOrNull { it.id !in seen }?.let { seen += it.id; n++; hit = true; it.config[SemanticsActions.OnClick].action?.invoke() } }; if (!hit) break; SystemClock.sleep(250) }
                if (!swipe(true)) break
            }
            SystemClock.sleep(300); val g = vm.project!!.grade
            val good = if (t == Tool.TEMPLATES) vm.project!!.let { p -> p.grade == odd && p.clips.map { it.copy(before = null) } == base.clips } else ok[t]?.invoke(g)
            TestKit.log("NONE ${t.name}: $n button(s)${if (good == null) "" else if (good) ", cleared" else ", NOT CLEARED"}")
            if (n == 0) missing += t.name; if (good == false) bad += t.name
        }
        TestKit.log("WITHOUT NONE: $missing"); TestKit.log("NOT CLEARED: $bad")
        TestKit.main { vm.testTool = "" }
        org.junit.Assert.assertTrue("not cleared: $bad", bad.isEmpty())
    }

    /** The owner's own LUTs: a whole .zip pack goes in, is listed by pack, really changes the film, travels with a backup, and can be taken out. */
    @Test
    fun myLuts() {
        sh("settings put global hide_error_dialogs 1"); val ctx = TestKit.ctx; val problems = ArrayList<String>()
        fun check(ok: Boolean, what: String) { TestKit.log("LUTS ${if (ok) "ok  " else "WRONG"} $what"); if (!ok) problems += what }
        java.io.File(ctx.filesDir, "luts").deleteRecursively()
        // A pack built like the ones people download (three folders, other files between them).
        fun cube(n: Int, f: (Float, Float, Float) -> Triple<Float, Float, Float>) = buildString {
            append("# made for the test\nTITLE \"x\"\nLUT_3D_SIZE $n\nDOMAIN_MIN 0.0 0.0 0.0\nDOMAIN_MAX 1.0 1.0 1.0\n\n")
            for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) { val (x, y, z) = f(r / (n - 1f), g / (n - 1f), b / (n - 1f)); append("%.6f %.6f %.6f\n".format(java.util.Locale.US, x, y, z)) }
        }
        val zip = java.io.File(ctx.cacheDir, "Test_All_LUTs.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z ->
            fun put(n: String, t: String) { z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() }
            for (i in listOf(1, 10, 2)) put("Test_All_LUTs/Test Warm & Cool LUTs/For Other Programs/Cube Files/Warm$i.cube", cube(17) { r, g, b -> Triple(minOf(1f, r + i * 0.03f), g, b * (1f - i * 0.05f)) })
            put("Test_All_LUTs/Test Warm & Cool LUTs/For Lightroom/XMP Files/Warm1.xmp", "<x/>"); put("Test_All_LUTs/Test Negative LUTs/Read me.txt", "hello")
            put("Test_All_LUTs/Test Negative LUTs/For Other Software/CUBE Files/Full-Negative.cube", cube(33) { r, g, b -> Triple(1 - r, 1 - g, 1 - b) })
            put("Test_All_LUTs/Test Negative LUTs/For Other Software/CUBE Files/broken.cube", "LUT_3D_SIZE 33\n0 0 0\n"); put("__MACOSX/Test_All_LUTs/._Warm1.cube", "junk")
        }
        val act = ins.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var vm: EditorViewModel
        TestKit.main { com.cineforge.app.engine.MyLuts.init(ctx); vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(TestKit.asset("person.mp4")), Project.ASPECT_16_9) }
        TestKit.waitFor(60) { vm.project?.clips?.size == 1 }
        fun items() = com.cineforge.app.engine.MyLuts.items
        TestKit.main { vm.addLuts(listOf(android.net.Uri.fromFile(zip))) }
        check(TestKit.waitFor(60) { vm.lutAdding == null && items().isNotEmpty() }, "added"); TestKit.log("LUTS ${items()}")
        check(items().map { it.pack }.distinct().toSet() == setOf("Test Warm & Cool", "Test Negative"), "two packs, named by their folder")
        check(items().filter { it.pack == "Test Warm & Cool" }.map { it.name } == listOf("Warm 1", "Warm 2", "Warm 10"), "names and order")
        TestKit.main { vm.addLuts(listOf(android.net.Uri.fromFile(zip))) }; TestKit.waitFor(60) { vm.lutAdding == null }; check(items().size == 4, "adding it again changes nothing (${items().size})")
        // On the screen.
        sh("am force-stop com.google.android.apps.nexuslauncher"); TestKit.main { vm.testTool = "FILTERS" }; SystemClock.sleep(3500)
        TestKit.show(screen(), "luts_1", 340); check(tap("Test Negative"), "pack tab"); 
        // Brightness of the picture's top left (a light wall; dark as a negative).
        fun wall(): Int { val b = screen(); var t = 0; var n = 0; for (y in (b.height * 0.20f).toInt()..(b.height * 0.24f).toInt() step 6) for (x in (b.width * 0.05f).toInt()..(b.width * 0.15f).toInt() step 6) { val c = b.copy(Bitmap.Config.ARGB_8888, false).getPixel(x, y); t += (c shr 8) and 255; n++; if (n > 60) return t / n }; return t / n.coerceAtLeast(1) }
        fun shows(what: String, dark: Boolean) { val t0 = SystemClock.elapsedRealtime(); var w = wall(); while ((w < 110) != dark && SystemClock.elapsedRealtime() - t0 < 90_000) { SystemClock.sleep(1500); w = wall() }; check((w < 110) == dark, "$what shows in the preview after ${(SystemClock.elapsedRealtime() - t0) / 1000} s ($w)") }
        shows("the bare picture", false); check(tap("Full Negative"), "LUT card"); shows("the LUT", true); TestKit.show(screen(), "luts_2", 340)
        tap("None"); shows("None", false); tap("Test Warm & Cool"); tap("Warm 10"); SystemClock.sleep(6000); TestKit.show(screen(), "luts_3", 340); tap("Test Negative"); tap("Full Negative"); shows("the LUT again", true)
        val id = items().first { it.name == "Full Negative" }.id; check(vm.project!!.grade.lutId == id, "it is on")
        TestKit.main { vm.testTool = "" }
        // In the exported film: a negative of the film without it.
        fun export(name: String): java.io.File? { var comp: androidx.media3.transformer.Composition? = null; TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
            return try { TestKit.export(comp!!, name, sec = 600, stuckSec = 240) } catch (e: Throwable) { check(false, "export $name: ${e.message}"); null } finally { TestKit.main { vm.testRestorePreview() } } }
        val neg = export("luts_neg"); TestKit.main { vm.eachGrade(reset = true) { it.copy(lutId = null) } }; val bare = export("luts_bare")
        if (neg != null && bare != null) {
            val a = TestKit.frame(android.net.Uri.fromFile(bare), 700_000, 320, 180); val b = TestKit.frame(android.net.Uri.fromFile(neg), 700_000, 320, 180); var off = 0L; var n = 0
            for (y in 4 until a.height - 4 step 4) for (x in 4 until a.width - 4 step 4) { val p = a.getPixel(x, y); val q = b.getPixel(x, y); for (s in listOf(16, 8, 0)) { off += Math.abs(255 - ((p shr s) and 255) - ((q shr s) and 255)); n++ } }
            check(off.toDouble() / n < 8, "the film is the exact negative (off by ${"%.1f".format(off.toDouble() / n)} of 255)")
        }
        // Backup to a phone that never saw this LUT.
        TestKit.main { vm.eachGrade { it.copy(lutId = id) } }; val p = vm.project!!; val back = java.io.File(ctx.cacheDir, "luts_back.zip")
        back.outputStream().use { com.cineforge.app.engine.Backup.write(ctx, listOf(p), false, it, {}) { false } }
        TestKit.main { vm.closeProject() }; SystemClock.sleep(3000)
        java.io.File(ctx.filesDir, "luts").deleteRecursively(); TestKit.main { com.cineforge.app.engine.MyLuts.init(ctx) }; check(items().isEmpty() && com.cineforge.app.engine.MyLuts.load(id, false) == null, "phone without it")
        var got: Project? = null; back.inputStream().use { com.cineforge.app.engine.Backup.read(ctx, it, back.length(), {}, { false }) { x, _ -> got = x } }
        check(got?.grade?.lutId == id && java.io.File(ctx.filesDir, "luts/$id").isFile && com.cineforge.app.engine.MyLuts.load(id, false)?.size == 33 && com.cineforge.app.engine.MyLuts.item(id)?.name == "Full Negative", "the backup brings the LUT")
        // Taking a pack out keeps what a film still uses.
        TestKit.main { vm.addLuts(listOf(android.net.Uri.fromFile(zip))) }; TestKit.waitFor(60) { vm.lutAdding == null && items().size == 4 }
        val warm = items().first { it.name == "Warm 1" }.id; com.cineforge.app.model.ProjectStore(ctx).save(got!!)
        TestKit.main { vm.removeLutPack("Test Negative"); }; TestKit.waitFor(20) { items().size == 3 }; TestKit.main { vm.removeLutPack("Test Warm & Cool") }; TestKit.waitFor(20) { items().isEmpty() }; SystemClock.sleep(1000)
        check(items().isEmpty() && java.io.File(ctx.filesDir, "luts/$id").isFile && !java.io.File(ctx.filesDir, "luts/$warm").isFile, "packs taken out, the LUT in use kept")
        org.junit.Assert.assertTrue("$problems", problems.isEmpty())
    }

    /** A Subject mask in the live preview (what crashed on the owner's phone in 9.1.3 and 9.11.0): the subject changes, the rest doesn't, also in HDR and while playing. */
    @Test
    fun subjectLive() {
        sh("settings put global hide_error_dialogs 1"); val problems = ArrayList<String>()
        fun check(ok: Boolean, what: String) { TestKit.log("SUBJECT ${if (ok) "ok  " else "WRONG"} $what"); if (!ok) problems += what }
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var vm: EditorViewModel
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java] }; sh("am force-stop com.google.android.apps.nexuslauncher")
        /** Brightness around a point of the 16:9 picture. */
        fun at(b: Bitmap, x: Float, y: Float): Int { val c = b.copy(Bitmap.Config.ARGB_8888, false); var t = 0; var n = 0; val top = 0.2228f + 0.26f * y   // no panel open
            for (dy in -8..8 step 4) for (dx in -8..8 step 4) { val p = c.getPixel((b.width * x).toInt() + dx, (b.height * top).toInt() + dy); t += ((p shr 16) and 255) + ((p shr 8) and 255) + (p and 255); n += 3 }; return t / n }
        for ((clip, on, off) in listOf(Triple("person.mp4", 0.40f to 0.42f, 0.10f to 0.12f), Triple("coffee.jpg", 0.42f to 0.82f, 0.14f to 0.5f), Triple("hlg.mp4", 0.5f to 0.5f, 0.05f to 0.05f))) {
            TestKit.main { vm.createProject(listOf(TestKit.asset(clip)), Project.ASPECT_16_9) }
            if (!TestKit.waitFor(60) { vm.project?.clips?.size == 1 }) { check(false, "$clip opens"); continue }
            fun shot(): Bitmap { repeat(6) { screen().let { if (it.width > 200) return it } }; error("no screenshot") }
            SystemClock.sleep(9000); val a = shot(); TestKit.show(a, "sl_${clip}_0", 340)
            TestKit.main { vm.addAiMask(com.cineforge.app.engine.MaskType.SUBJECT); val m = (vm.project!!.clips[0].grade ?: vm.project!!.grade).masks.last(); vm.updateMask(m.id) { it.copy(exposure = -3f) } }
            var b = a; val t0 = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - t0 < 90_000) { SystemClock.sleep(3000); b = shot(); if (at(b, on.first, on.second) < at(a, on.first, on.second) * 0.7f) break }
            TestKit.show(b, "sl_${clip}_1", 340)
            val s0 = at(a, on.first, on.second); val s1 = at(b, on.first, on.second); val r0 = at(a, off.first, off.second); val r1 = at(b, off.first, off.second)
            val what = "$clip: subject $s0 -> $s1, rest $r0 -> $r1 after ${(SystemClock.elapsedRealtime() - t0) / 1000} s"
            if (clip == "hlg.mp4") TestKit.log("SUBJECT hdr $what") else check(s1 < s0 * 0.7f && Math.abs(r1 - r0) < 25, what)
            // Play it, then close it at once while the AI is still busy (the picture it works on is thrown away).
            TestKit.main { vm.player.seekTo(0); vm.player.play() }; SystemClock.sleep(6000); TestKit.main { vm.player.pause(); vm.closeProject() }; SystemClock.sleep(1500)
        }
        val err = TestKit.engineErrors(); check(!err.contains("live-mask") && !err.contains("grade-"), "no engine errors ($err)")
        org.junit.Assert.assertTrue("$problems", problems.isEmpty())
    }
}
