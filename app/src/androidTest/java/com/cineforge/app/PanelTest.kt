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
                    lay.firstOrNull()?.let { l -> if (l.hasVisualOverflow) out += "SHORTENED '${t.take(40)}'"; if (t.length <= 18 && l.lineCount > 1) out += "WRAPPED '${t}' in ${l.lineCount} lines" }
                }
            }
            n.children.forEach { go(it) }
        }
        r.forEach { go(it.semanticsOwner.unmergedRootSemanticsNode) }
        return out.toList()
    }

    @Test
    fun everyPanel() {
        sh("wm size 1440x3120"); sh("wm density 560"); SystemClock.sleep(3000)
        try {
            val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            lateinit var vm: EditorViewModel
            TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(TestKit.asset("take1.mp4"), TestKit.asset("person.mp4")), Project.ASPECT_16_9) }
            TestKit.waitFor(60) { vm.project?.clips?.size == 2 }
            TestKit.main { val p = vm.project!!; vm.applyEdit(p.copy(audio = listOf(AudioClip(uri = TestKit.asset("music.m4a").toString(), name = "Score", sourceDurationMs = 40000, endMs = 3000)), transitions = listOf(Transition(p.clips[1].id, "dissolve")))); vm.addOverlays(listOf(TestKit.asset("scene.png"))) }
            TestKit.waitFor(60) { vm.project?.overlays?.isNotEmpty() == true }; SystemClock.sleep(2000)
            val audio = setOf("AUDIO_VOLUME", "AUDIO_FADE", "AUDIO_TRIM", "AUDIO_POSITION"); val over = setOf("OVERLAY", "KEY", "SHAPE", "SCENE"); val clip = setOf("CLIP_TRIM", "CLIP_SPEED", "CLIP_VOLUME", "TRANSFORM", "STABILIZE", "REFRAME", "CROP", "KEYFRAMES")
            fun look(name: String) { val f = ArrayList<String>(); TestKit.main { f += faults(act.window.decorView) }; TestKit.log("PANEL $name: ${if (f.isEmpty()) "fine" else f.joinToString(" | ")}"); TestKit.show(screen(), "pn_$name", 300) }
            for (t in Tool.entries) {
                if (t == Tool.SELFTEST) continue
                TestKit.main { vm.testTool = null; val p = vm.project!!; when { t.name in audio -> vm.select(Selection.Audio(p.audio[0].id)); t.name in over -> vm.select(Selection.Clip(p.overlays[0].id)); t.name in clip -> vm.select(Selection.Clip(p.clips[0].id)); t == Tool.TRANSITION -> vm.selectNearestCut(); else -> vm.clearSelection() } }
                SystemClock.sleep(300); TestKit.main { vm.testTool = t.name }; SystemClock.sleep(1500); look(t.name)
            }
            TestKit.log("ALL PANELS SEEN")
        } finally { sh("wm size reset"); sh("wm density reset") }
    }
}
