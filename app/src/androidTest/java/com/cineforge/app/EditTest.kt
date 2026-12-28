package com.cineforge.app

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.engine.GradeParams
import com.cineforge.app.engine.LutLibrary
import com.cineforge.app.model.Project
import com.cineforge.app.ui.BUILTIN_PRESETS
import com.cineforge.app.ui.TEMPLATES
import com.cineforge.app.ui.Tool
import com.cineforge.app.ui.resetTool
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/** Reset in the tools, playing while editing, and the big picture while a control is dragged. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class EditTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private lateinit var vm: EditorViewModel
    private lateinit var act: MainActivity

    private fun open(n: Int, aspect: String = Project.ASPECT_16_9) {
        act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(List(n) { TestKit.asset("person.mp4") }, aspect) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == n }); SystemClock.sleep(2500)
    }

    @Test
    fun a_reset() {
        open(2); val bad = ArrayList<String>()
        fun check(name: String, ok: Boolean) { TestKit.log("RESET $name: ${if (ok) "ok" else "WRONG"}"); if (!ok) bad += name }
        val first = vm.project!!
        fun same() = vm.project!!.let { p -> p.grade == first.grade && p.clips.map { it.copy(before = null) } == first.clips }
        fun reset(t: Tool) = TestKit.main { resetTool(vm, t, vm.project) }
        for (sel in listOf(false, true)) {
            val who = if (sel) "one clip" else "all clips"
            fun pick() = TestKit.main { if (sel) vm.select(Selection.Clip(vm.project!!.clips[0].id)) else vm.clearSelection() }
            pick(); TestKit.main { vm.eachGrade { it.copy(lutId = LutLibrary.REAL[0].id, look = 3) } }
            check("filters set, $who", vm.params.lutId != null); reset(Tool.FILTERS); check("filters, $who", same())
            pick(); TestKit.main { vm.eachGrade { BUILTIN_PRESETS[1].grade } }; reset(Tool.PRESETS); check("presets, $who", same())
            pick(); TestKit.main { vm.applyTemplate(TEMPLATES[2], wholeVideo = !sel); vm.applyTemplate(TEMPLATES[5], wholeVideo = !sel) }
            check("template set, $who", !same()); SystemClock.sleep(800); reset(Tool.TEMPLATES); check("templates, $who", same())
            // A clip with its own colours follows "all clips" too.
            TestKit.main { vm.clearSelection(); vm.applyTemplate(TEMPLATES[2]); vm.clearSelection(); vm.update(vm.params.copy(exposure = 0.7f, lutId = null)) }
            check("all clips reach a clip with a template, $who", vm.project!!.clips.all { (it.grade ?: vm.project!!.grade).exposure == 0.7f })
            reset(Tool.ADJUST); check("adjust, $who", vm.project!!.clips.all { (it.grade ?: vm.project!!.grade).exposure == 0f }); reset(Tool.TEMPLATES); reset(Tool.PRESETS)
            pick()
        }
        // Every slider tool: set everything away from normal, and its Reset must bring its own values back.
        TestKit.main { vm.clearSelection() }
        val d = GradeParams()
        val odd = d.copy(night = 0.5f, rays = 0.5f, haze = 0.5f, neon = 0.4f, storm = 0.3f, lightning = 0.3f, lensRain = 0.4f, shake = 0.5f, filmGate = 1, pov = 2, tilt = 0.5f, vfxType = 1, anamorphic = 0.5f, rain = 0.4f, skyType = 2,
            relight = 0.4f, skinSmooth = 0.4f, depthFog = 0.3f, lensType = 1, diopter = true, bars = 2.39f, hslSat = List(8) { 0.2f }, gain = listOf(0.1f, 0f, 0f, 0f), grain = 0.3f, contrast = 0.2f, sharpen = 0.3f)
        val tools = mapOf<Tool, (GradeParams) -> Boolean>(Tool.NIGHT to { it.night == 0f }, Tool.RAYS to { it.rays == 0f }, Tool.HAZE to { it.haze == 0f && it.neon == 0f }, Tool.STORM to { it.storm == 0f && it.lightning == 0f },
            Tool.LENS_RAIN to { it.lensRain == 0f }, Tool.SHAKE to { it.shake == 0f }, Tool.FILMGATE to { it.filmGate == 0 }, Tool.POV to { it.pov == 0 }, Tool.TILT to { it.tilt == 0f }, Tool.VFX to { it.vfxType == 0 },
            Tool.FLARES to { it.anamorphic == 0f }, Tool.ATMOSPHERE to { it.rain == 0f }, Tool.SKY to { it.skyType == 0 }, Tool.RELIGHT to { it.relight == 0f }, Tool.SKIN to { it.skinSmooth == 0f }, Tool.DEPTH to { it.depthFog == 0f },
            Tool.LENSES to { it.lensType == 0 }, Tool.DIOPTER to { !it.diopter }, Tool.CINEMA to { it.bars == 0f }, Tool.HSL to { it.hslSat == d.hslSat }, Tool.WHEELS to { it.gain == d.gain }, Tool.EFFECTS to { it.grain == 0f },
            Tool.ADJUST to { it.contrast == 0f }, Tool.LENS to { it.sharpen == 0f })
        for ((t, ok) in tools) { var good = false; TestKit.main { vm.eachGrade { odd }; resetTool(vm, t, vm.project); good = ok(vm.project!!.grade) }; check(t.name, good) }
        reset(Tool.PRESETS)
        assertTrue("$bad", bad.isEmpty())
    }

    @Test
    fun b_playing() {
        open(8)
        fun state() = "state ${vm.player.playbackState}, wants to play ${vm.player.playWhenReady}, playing ${vm.player.isPlaying}, at ${vm.positionMs} of ${vm.durationMs}, message ${vm.message}"
        TestKit.main { TestKit.log("PLAYING before: ${state()}"); vm.seek(0); if (!vm.isPlaying) vm.togglePlay() }
        val began = TestKit.waitFor(75) { vm.player.isPlaying }; TestKit.main { TestKit.log("PLAYING after play: ${state()}") }
        if (!began) TestKit.log(CrashLog.diagnostics(TestKit.ctx).takeLast(3000)); assertTrue("did not start", began)
        val id = vm.project!!.clips[1].id; val gaps = ArrayList<String>()
        fun edit(name: String, f: () -> Unit) {
            var from = 0L; TestKit.main { if (vm.positionMs > vm.durationMs - 5000) vm.seek(0); if (!vm.isPlaying) { TestKit.log("PLAYING had stopped before $name: ${state()}"); vm.togglePlay() }; from = vm.positionMs; f() }
            val t0 = SystemClock.uptimeMillis(); SystemClock.sleep(120)
            val ok = TestKit.waitFor(45) { vm.player.isPlaying && vm.positionMs != from }
            if (!ok) TestKit.main { TestKit.log("PLAYING stopped at $name: ${state()}, error ${vm.player.playerError}"); if (gaps.none { "STOPPED" in it }) CrashLog.diagnostics(TestKit.ctx).takeLast(7000).lines().forEach { TestKit.log("LOG $it") } }
            if (ok) TestKit.main { TestKit.log("PLAYING after $name: ${state()}") }
            gaps += "$name ${if (ok) "${SystemClock.uptimeMillis() - t0} ms" else "STOPPED"}"; SystemClock.sleep(250)
        }
        edit("colour") { vm.update(vm.params.copy(exposure = 0.4f)) }
        edit("filter") { vm.eachGrade { it.copy(lutId = LutLibrary.REAL[1].id) } }
        edit("volume") { vm.setClipVolume(id, 0.5f) }
        edit("speed") { vm.setClipSpeed(id, 0.5f) }
        edit("three at once") { vm.setClipVolume(id, 0.7f); vm.setClipSpeed(id, 1f); vm.setClipVolume(id, 1f) }
        edit("undo") { vm.undo() }
        edit("frame") { vm.setAspect(Project.ASPECT_9_16) }
        TestKit.log("PLAYING while editing: ${gaps.joinToString(" | ")}")
        TestKit.main { vm.togglePlay() }; SystemClock.sleep(700); val paused = !vm.isPlaying && !vm.player.playWhenReady
        // To the end, then back: it must stay still.
        TestKit.main { vm.seek(vm.durationMs - 700); vm.togglePlay() }; TestKit.waitFor(25) { vm.player.playbackState == Player.STATE_ENDED }; SystemClock.sleep(800)
        TestKit.main { vm.seek(500) }; SystemClock.sleep(2500); val still = !vm.player.isPlaying && !vm.isPlaying
        TestKit.log("PLAYING pause button: $paused; stays still after the end: $still")
        assertTrue("$gaps $paused $still", gaps.none { "STOPPED" in it } && paused && still)
    }

    @Test
    fun c_screens() {
        open(1, Project.ASPECT_9_16)
        fun shot(n: String) = ins.uiAutomation.takeScreenshot()?.let { TestKit.show(it, "ed_$n", 260) }
        SystemClock.sleep(9000); shot("none")
        val dm = act.resources.displayMetrics
        for ((t, y) in listOf("WHEELS" to 150f, "ADJUST" to 0f, "FILTERS" to -1f, "TEMPLATES" to -1f)) {
            TestKit.main { vm.testTool = t }; SystemClock.sleep(6000); shot(t)
            if (y < 0f) continue
            // Hold a finger on the wheel / slider and look at the picture.
            val t0 = SystemClock.uptimeMillis(); val w = dm.widthPixels.toFloat(); val h = act.window.decorView.height.toFloat()
            fun send(a: Int, x: Float, yy: Float) { val e = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), a, x, yy, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN; ins.uiAutomation.injectInputEvent(e, true); e.recycle() }
            val x = if (t == "WHEELS") w * 0.66f else w * 0.5f; val yy = h - (if (t == "WHEELS") 175f else 203f) * dm.density
            send(0, x, yy); for (k in 1..12) { send(2, x + k * 4 * dm.density, yy); SystemClock.sleep(16) }; SystemClock.sleep(3000); shot("${t}_drag"); send(1, x + 48 * dm.density, yy); SystemClock.sleep(900)
            TestKit.log("DRAG $t: adjusting '${com.cineforge.app.ui.Adjusting.label}' ${com.cineforge.app.ui.Adjusting.value}")
        }
        TestKit.main { vm.testTool = "" }
    }
}
