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
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.access.Access
import com.cineforge.app.access.AccessApi
import com.cineforge.app.access.AccessConfig
import com.cineforge.app.model.Project
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The login on the screen, against the Firebase test server that test.yml starts for this class. Google's own account sheet is not part of it. */
@RunWith(AndroidJUnit4::class)
class AccessTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val base = "http://10.0.2.2"
    private fun cfg(port: Int = 8080) = AccessConfig("demo-amarudu", "test", "", "$base:9099/identitytoolkit.googleapis.com/v1", "$base:9099/securetoken.googleapis.com/v1", "$base:$port/v1")
    private val tag = System.currentTimeMillis().toString().takeLast(6)
    private fun google(id: String, email: String, name: String) = """{"sub":"$id","email":"$email","email_verified":true,"name":"$name"}"""

    private fun roots(v: View, out: ArrayList<RootForTest>) { if (v is RootForTest) out += v; if (v is ViewGroup) for (i in 0 until v.childCount) roots(v.getChildAt(i), out) }
    private fun nodes(act: MainActivity): List<SemanticsNode> { val r = ArrayList<RootForTest>(); roots(act.window.decorView, r); val o = ArrayList<SemanticsNode>(); fun go(n: SemanticsNode) { o += n; n.children.forEach { go(it) } }; r.forEach { go(it.semanticsOwner.rootSemanticsNode) }; return o }
    private fun texts(act: MainActivity): List<String> { var l = emptyList<String>(); TestKit.main { l = nodes(act).flatMap { n -> n.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty() } }; return l }
    private fun see(act: MainActivity, t: String, sec: Int = 25): Boolean { val end = SystemClock.uptimeMillis() + sec * 1000; while (SystemClock.uptimeMillis() < end) { if (texts(act).any { it.contains(t) }) return true; SystemClock.sleep(300) }; return false }
    private fun tap(act: MainActivity, t: String, n: Int = 0) { var ok = false; TestKit.main { nodes(act).filter { x -> x.config.getOrNull(SemanticsProperties.Text)?.any { it.text == t } == true && x.config.getOrNull(SemanticsActions.OnClick) != null }.getOrNull(n)?.let { it.config[SemanticsActions.OnClick].action?.invoke(); ok = true } }; assertTrue("tap $t in ${texts(act)}", ok) }
    private fun pic(name: String) { SystemClock.sleep(900); for (i in 0 until 20) { ins.uiAutomation.takeScreenshot()?.let { TestKit.show(it, "ac_$name", 420); return }; SystemClock.sleep(500) } }
    private fun step(t: String) = TestKit.log("OK $t")
    private fun open(): MainActivity = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
    private fun forget() = TestKit.ctx.getSharedPreferences("access", 0).edit().clear().commit()

    @Test
    fun login() {
        ins.uiAutomation.executeShellCommand("settings put global hide_error_dialogs 1").close()
        val owner = AccessApi(cfg()); val me = owner.signIn(google("own1", "owner@example.com", "Karthek"))
        forget(); TestKit.main { Access.start(TestKit.ctx, cfg()) }
        var act = open()
        assertTrue(see(act, "Continue with Google")); assertTrue(texts(act).none { it == "New project" }); pic("signin"); step("a new phone shows only the login")

        val ravi = google("r$tag", "ravi$tag@example.com", "Ravi")
        runBlocking { Access.finish(ravi) }
        assertTrue(see(act, "Waiting for approval")); assertTrue(texts(act).any { it.startsWith("ravi$tag") }); pic("waiting"); step("signed in: waiting, nothing opens")
        TestKit.main { act.recreate() }; SystemClock.sleep(3000); act = open()
        assertTrue(see(act, "Waiting for approval")); step("still waiting after the app is opened again")

        val p = owner.people(me).first { it.email == "ravi$tag@example.com" }; assertEquals("waiting", p.status)
        owner.decide(me, p.uid, true)
        assertTrue("opens by itself", see(act, "New project", 40)); assertTrue(texts(act).none { it.contains("access") && it.contains("want") }); step("approved: the app opens by itself")

        // Without internet: opens for a week.
        TestKit.main { Access.start(TestKit.ctx, cfg(port = 9)) }; act = open()
        assertTrue(see(act, "New project")); SystemClock.sleep(3000); assertTrue(texts(act).any { it == "New project" }); step("opens without internet")

        // Removed while a project is open: it can be finished first, then the app is closed to this account.
        TestKit.main { Access.start(TestKit.ctx, cfg()) }; act = open(); assertTrue(see(act, "New project"))
        lateinit var vm: EditorViewModel
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(TestKit.asset("take1.mp4")), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 1 })
        owner.decide(me, p.uid, false); TestKit.main { Access.check() }
        assertTrue(TestKit.waitFor(30) { Access.stage == Access.Stage.NO }); SystemClock.sleep(1500)
        assertTrue(texts(act).none { it.contains("You don") }); val saved = vm.project!!.id; step("removed: the open project stays open")
        TestKit.main { vm.closeProject() }; assertTrue(see(act, "You don")); assertTrue(texts(act).none { it == "New project" }); pic("removed")
        TestKit.main { assertTrue(vm.projects.any { it.id == saved }) }; step("and then the app is closed, the project is kept")
        tap(act, "Ask again"); assertTrue(see(act, "10 minutes")); pic("again"); step("asking again too soon is refused in plain words")

        // The owner on his phone.
        val anu = owner.signIn(google("a$tag", "anu$tag@example.com", "Anu")); owner.check(anu); val kiran = owner.signIn(google("k$tag", "kiran$tag@example.com", "Kiran Kumar")); owner.check(kiran)
        tap(act, "Use another account"); assertTrue(see(act, "Continue with Google"))
        runBlocking { Access.finish(google("own1", "owner@example.com", "Karthek")) }
        assertTrue(see(act, "New project")); assertTrue(see(act, "2 people want access")); pic("home"); step("the owner sees who is asking")
        TestKit.main { nodes(act).first { x -> x.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "2 people want access" } == true && x.config.getOrNull(SemanticsActions.OnClick) != null }.config[SemanticsActions.OnClick].action?.invoke() }
        assertTrue(see(act, "Asking for access")); pic("people")
        tap(act, "Approve", 0); SystemClock.sleep(1500); tap(act, "Decline", 0); assertTrue("${texts(act)}", see(act, "Nobody is waiting")); SystemClock.sleep(3000); pic("people2")
        val now = owner.people(me).associate { it.name to it.status }; TestKit.log("LIST $now"); assertEquals("yes", now["Kiran Kumar"]); assertEquals("no", now["Anu"])
        tap(act, "Remove", 0); SystemClock.sleep(3000); assertEquals("no", owner.people(me).first { it.name == "Kiran Kumar" }.status); step("approve, decline and remove reach the list")
        val raw = TestKit.ctx.getSharedPreferences("access", 0).getString("a", "")!!; assertTrue(raw.isNotEmpty() && !raw.contains("owner")); step("kept encrypted")
        TestKit.main { act.onBackPressedDispatcher.onBackPressed() }; assertTrue(see(act, "New project")); assertTrue(texts(act).none { it.contains("want access") || it.contains("wants access") }); step("the card is gone when nobody waits")
        forget()
    }
}
