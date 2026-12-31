package com.cineforge.app

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The Settings menu: short for everybody, the sound keys only for somebody who uses them. */
@RunWith(AndroidJUnit4::class)
class MenuTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private fun roots(v: View, out: ArrayList<RootForTest>) { if (v is RootForTest) out += v; if (v is ViewGroup) for (i in 0 until v.childCount) roots(v.getChildAt(i), out) }
    private fun nodes(): List<SemanticsNode> { val r = ArrayList<RootForTest>(); WindowInspector.getGlobalWindowViews().forEach { roots(it, r) }; val o = ArrayList<SemanticsNode>(); fun go(n: SemanticsNode) { o += n; n.children.forEach { go(it) } }; r.forEach { go(it.semanticsOwner.rootSemanticsNode) }; return o }
    private fun texts(): List<String> { var l = emptyList<String>(); TestKit.main { l = nodes().flatMap { n -> n.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty() } }; return l }
    private fun tap(t: String) { var ok = false; TestKit.main { nodes().firstOrNull { x -> x.config.getOrNull(SemanticsProperties.Text)?.any { it.text == t } == true && x.config.getOrNull(SemanticsActions.OnClick) != null }?.let { it.config[SemanticsActions.OnClick].action?.invoke(); ok = true } }; assertTrue("tap $t in ${texts()}", ok); SystemClock.sleep(1200) }
    /** The round menu button has no words: it is the first thing to tap without any. */
    private fun menu() { TestKit.main { nodes().first { it.config.getOrNull(SemanticsActions.OnClick) != null && it.config.getOrNull(SemanticsProperties.Text) == null }.config[SemanticsActions.OnClick].action?.invoke() }; SystemClock.sleep(1500); assertTrue("${texts()}", texts().contains("Settings")) }
    private fun pic(name: String) { ins.uiAutomation.executeShellCommand("am force-stop com.google.android.apps.nexuslauncher").close(); SystemClock.sleep(900); for (i in 0 until 20) { ins.uiAutomation.takeScreenshot()?.let { TestKit.show(it, "mn_$name", 420); return }; SystemClock.sleep(500) } }

    @Test
    fun settings() {
        ins.uiAutomation.executeShellCommand("settings put global hide_error_dialogs 1").close()
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var vm: EditorViewModel
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.saveFreesoundKey(""); vm.saveHfToken("") }; SystemClock.sleep(2500)
        menu(); var t = texts(); pic("plain"); TestKit.log("MENU $t")
        assertTrue(t.containsAll(listOf("Back up all", "Restore a backup", "Close"))); assertFalse(t.any { it.contains("Freesound") || it.contains("Hugging") || it.contains("Sound keys") || it == "Save" }); TestKit.log("OK short menu, no keys")
        tap("Close"); assertFalse(texts().contains("Settings"))

        TestKit.main { vm.saveFreesoundKey("abc123") }; menu(); t = texts(); assertTrue("$t", t.contains("Sound keys")); assertFalse(t.any { it.contains("Freesound") })
        tap("Sound keys"); t = texts(); pic("keys"); assertTrue("$t", t.any { it.contains("Freesound") } && t.any { it.contains("Hugging") } && t.contains("Save")); TestKit.log("OK saved keys can still be opened")
        tap("Save"); TestKit.main { assertTrue(vm.freesoundKey == "abc123"); vm.saveFreesoundKey("") }; TestKit.log("OK the key is kept")
    }
}
