package com.cineforge.app

import android.content.Intent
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
import com.cineforge.app.access.Session
import com.cineforge.app.access.Update
import com.cineforge.app.access.Updater
import com.cineforge.app.model.Project
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URL

/** Updates inside the app. test.yml builds a second, "newer" app, serves it on the build machine, and runs `install` by itself (it replaces the app that runs the test). */
@RunWith(AndroidJUnit4::class)
class UpdateTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val base = "http://10.0.2.2"
    private val cfg = AccessConfig("demo-amarudu", "test", "", "$base:9099/identitytoolkit.googleapis.com/v1", "$base:9099/securetoken.googleapis.com/v1", "$base:8080/v1")
    private val api = AccessApi(cfg)
    private fun google(id: String, name: String) = """{"sub":"$id","email":"$id@example.com","email_verified":true,"name":"$name"}"""
    private val owner: Session by lazy { api.signIn("""{"sub":"own1","email":"owner@example.com","email_verified":true,"name":"Karthek"}""") }
    private val newer: Update by lazy { Json.decodeFromString(Update.serializer(), URL("$base:8000/newer.json").readText()) }

    private fun roots(v: View, out: ArrayList<RootForTest>) { if (v is RootForTest) out += v; if (v is ViewGroup) for (i in 0 until v.childCount) roots(v.getChildAt(i), out) }
    private fun nodes(act: MainActivity): List<SemanticsNode> { val r = ArrayList<RootForTest>(); roots(act.window.decorView, r); val o = ArrayList<SemanticsNode>(); fun go(n: SemanticsNode) { o += n; n.children.forEach { go(it) } }; r.forEach { go(it.semanticsOwner.rootSemanticsNode) }; return o }
    private fun texts(act: MainActivity): List<String> { var l = emptyList<String>(); TestKit.main { l = nodes(act).flatMap { n -> n.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty() } }; return l }
    private fun see(act: MainActivity, t: String, sec: Int = 25): Boolean { val end = SystemClock.uptimeMillis() + sec * 1000; while (SystemClock.uptimeMillis() < end) { if (texts(act).any { it.contains(t) }) return true; SystemClock.sleep(200) }; return false }
    private fun tap(act: MainActivity, t: String) { var ok = false; TestKit.main { nodes(act).firstOrNull { x -> x.config.getOrNull(SemanticsProperties.Text)?.any { it.text == t } == true && x.config.getOrNull(SemanticsActions.OnClick) != null }?.let { it.config[SemanticsActions.OnClick].action?.invoke(); ok = true } }; assertTrue("tap $t in ${texts(act)}", ok) }
    private fun pic(name: String) { sh("am force-stop com.google.android.apps.nexuslauncher"); SystemClock.sleep(900); for (i in 0 until 20) { ins.uiAutomation.takeScreenshot()?.let { TestKit.show(it, "up_$name", 420); return }; SystemClock.sleep(500) } }
    private fun front() = sh("dumpsys activity activities").lines().firstOrNull { it.contains("ResumedActivity") }.orEmpty()
    /** Back from Android's "allow" page, as a person does. */
    private fun back() { SystemClock.sleep(2500); assertTrue(front(), front().contains("settings")); sh("input keyevent BACK"); for (i in 0 until 30) { if (front().contains("MainActivity")) return; SystemClock.sleep(500) }; throw AssertionError("not back: ${front()}") }
    private fun step(t: String) = TestKit.log("OK $t")
    private fun open(): MainActivity = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
    private fun again() = runBlocking { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { Updater.check(TestKit.ctx, now = true) } }
    private fun sh(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand(c)).use { it.readBytes().decodeToString().trim() }
    private fun signedIn(who: String?) {
        TestKit.ctx.getSharedPreferences("access", 0).edit().clear().commit()
        TestKit.main { Access.start(TestKit.ctx, cfg) }
        if (who == null) { runBlocking { Access.finish("""{"sub":"own1","email":"owner@example.com","email_verified":true,"name":"Karthek"}""") }; return }
        val s = api.signIn(google(who, who)); api.check(s); api.decide(owner, s.uid, true)
        runBlocking { Access.finish(google(who, who)) }; assertEquals(Access.Stage.IN, Access.stage)
    }

    @Test
    fun card() {
        sh("settings put global hide_error_dialogs 1"); sh("appops set com.cineforge.app REQUEST_INSTALL_PACKAGES deny")
        val have = TestKit.ctx.packageManager.getPackageInfo(TestKit.ctx.packageName, 0).longVersionCode.toInt(); assertTrue(newer.code > have)
        api.share(owner, null)
        // Owner: the newest build is the one on this phone -> share it with the others.
        Updater.feed = "$base:8000/same.json"; signedIn(null); var act = open()
        assertTrue("${texts(act)}", see(act, "is on your phone")); pic("owner"); assertEquals(null, api.update(owner))
        tap(act, "Share with everyone"); for (i in 0 until 40) { if (api.update(owner)?.code == have) break; SystemClock.sleep(500) }; assertEquals("${Updater.problem}", have, api.update(owner)?.code); SystemClock.sleep(1000); assertTrue(texts(act).none { it.contains("is on your phone") }); step("the owner shares his version with one tap")
        // Owner: a newer build is offered to him first; the others don't have it.
        Updater.feed = "$base:8000/newer.json"; again(); assertTrue(see(act, "Update ready: ${newer.name}")); assertEquals(have, api.update(owner)!!.code); step("the owner gets a newer build first")

        // Somebody approved: nothing until the owner shares.
        signedIn("maya"); act = open(); assertTrue(see(act, "New project")); again(); SystemClock.sleep(1500); assertTrue(texts(act).none { it.contains("Update ready") }); step("the others don't see it yet")
        api.share(owner, newer.copy(sha256 = "00")); again(); assertTrue(see(act, "Update ready")); assertTrue(texts(act).any { it.contains("${(newer.size + 500_000) / 1_000_000} MB") }); pic("offer"); step("shared: the card is there")
        // A file that isn't the shared one is thrown away.
        tap(act, "Update"); back()
        assertTrue("${Updater.step} ${Updater.problem}", TestKit.waitFor(240) { Updater.problem != null }); assertTrue("${Updater.problem}", Updater.problem!!.contains("damaged")); assertEquals(0, TestKit.ctx.getExternalFilesDir("update")!!.listFiles()!!.size); step("a wrong file is not installed")
        // The right one: downloaded, checked, and it waits for the permission.
        TestKit.main { Updater.problem = null }; api.share(owner, newer); again(); SystemClock.sleep(1000); assertTrue(see(act, "Update ready")); tap(act, "Update"); back()
        see(act, "Downloading", 6); pic("loading")
        assertTrue("${Updater.step} ${Updater.problem}", TestKit.waitFor(240) { Updater.step == Updater.Step.READY }); assertTrue(see(act, "Android asks once")); pic("allow"); assertEquals(have, TestKit.ctx.packageManager.getPackageInfo(TestKit.ctx.packageName, 0).longVersionCode.toInt()); step("checked, and nothing is installed without the permission")
        TestKit.main { Updater.cancel(TestKit.ctx) }; api.share(owner, null); again(); SystemClock.sleep(1000); assertTrue(texts(act).none { it.contains("Update ready") }); step("no longer shared: the card is gone")
    }

    /** Run alone: at the end Android replaces this very app, so the test never returns. */
    @Test
    fun install() {
        api.share(owner, newer); signedIn("maya"); val act = open(); assertTrue(see(act, "New project"))
        lateinit var vm: EditorViewModel
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(TestKit.asset("take1.mp4")), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 1 }); TestKit.main { vm.renameProject(vm.project!!.id, "Before the update") }; TestKit.main { vm.closeProject() }
        SystemClock.sleep(2000); again(); assertTrue(see(act, "Update ready")); step("ready to install"); tap(act, "Update")
        for (i in 0 until 400) { SystemClock.sleep(500); if (i % 10 == 0) TestKit.log("step ${Updater.step} ${(Updater.progress * 100).toInt()}% ${Updater.problem ?: ""}") }
        throw AssertionError("still running: ${Updater.step} ${Updater.problem}")
    }
}
