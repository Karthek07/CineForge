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
    @Test fun nonesFew() = nones(-1, listOf(Tool.ROOM, Tool.CAPTIONS, Tool.PHOTO3D, Tool.AUTOEDIT, Tool.HYPERLAPSE, Tool.ROOM, Tool.FILTERS, Tool.CURVES, Tool.WHEELS, Tool.PRESETS, Tool.TEMPLATES, Tool.CROP, Tool.MASKS))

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
            if (few != null) SystemClock.sleep(1500)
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
}
