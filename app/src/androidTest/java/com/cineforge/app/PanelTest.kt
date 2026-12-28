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
                    lay.firstOrNull()?.let { l -> if ((0 until l.lineCount).any { l.isLineEllipsized(it) } || l.didOverflowWidth) out += "SHORTENED '${t.take(40)}'"; if ((0 until l.lineCount - 1).any { i -> l.getLineEnd(i).let { e -> e in 1 until t.length && t[e - 1].isLetterOrDigit() && t[e].isLetterOrDigit() } }) out += "BROKEN '${t.take(40)}'" }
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
}
