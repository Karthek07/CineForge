package com.cineforge.app

import android.content.Intent
import android.os.Debug
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.model.Project
import org.junit.Test
import org.junit.runner.RunWith

/** How much memory the app takes, from the first screen on. */
@RunWith(AndroidJUnit4::class)
class MemTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private fun sh(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand(c)).use { it.readBytes().decodeToString().trim() }
    private fun mem(t: String, full: Boolean = false) {
        Runtime.getRuntime().gc(); SystemClock.sleep(500)
        TestKit.log("MEM $t: native ${Debug.getNativeHeapAllocatedSize() / 1048576} MB, pss ${Debug.getPss() / 1024} MB")
        if (full) sh("dumpsys meminfo com.cineforge.app").lines().take(60).forEach { TestKit.log("     $it") }
    }

    /** Says what every busy thread does whenever the native memory jumps. */
    private fun watch() = Thread {
        var last = Debug.getNativeHeapAllocatedSize() / 1048576
        while (true) {
            Thread.sleep(40); val m = Debug.getNativeHeapAllocatedSize() / 1048576
            if (m - last > 25) {
                TestKit.log("JUMP $last -> $m MB")
                for ((t, st) in Thread.getAllStackTraces()) { val top = st.take(26).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }
                    if (st.isEmpty() || t.name.contains("mem-watch") || top.startsWith("MessageQueue.nativePollOnce") || top.startsWith("Object.wait") || top.startsWith("Unsafe.park") || top.startsWith("VMStack") || top.startsWith("Thread.sleep")) continue
                    TestKit.log("     [${t.name}] ${top.take(900)}") }
            }
            if (m != last) last = m
        }
    }.apply { name = "mem-watch"; isDaemon = true; priority = Thread.MAX_PRIORITY }.start()

    /** AI models: loaded when needed, given back when nobody uses them, and they work again afterwards. */
    @Test
    fun models() {
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var vm: EditorViewModel; TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createPhotoProject(TestKit.asset("coffee.jpg")) }
        TestKit.waitFor(90) { vm.selfTestResult != null }; TestKit.log(vm.selfTestResult!!.lines().first()); mem("photo open, self-test over"); org.junit.Assert.assertTrue(vm.selfTestResult!!.lines().first(), vm.selfTestResult!!.contains("10 / 10 passed"))
        org.junit.Assert.assertTrue("no models for nothing", com.cineforge.app.engine.Ort.loaded == 0 && Debug.getNativeHeapAllocatedSize() / 1048576 < 300)
        val b = android.graphics.BitmapFactory.decodeStream(ins.context.assets.open("scene.png"))
        fun work(): Float { val c = com.cineforge.app.engine.Salient.find(TestKit.ctx, b); val e = com.cineforge.app.engine.Sam.encode(TestKit.ctx, b); val m = com.cineforge.app.engine.Sam.mask(TestKit.ctx, e, null, floatArrayOf(0.5f, 0.5f), b.width, b.height)
            val d = com.cineforge.app.engine.LiveDepth(TestKit.ctx).frame({ b.copy(android.graphics.Bitmap.Config.ARGB_8888, false) }, false) {}; return c.v.average().toFloat() + m.average().toFloat() + d!!.average().toFloat() }
        val a = work(); for (k in 0..3) { val t0 = SystemClock.elapsedRealtime(); com.cineforge.app.engine.Sam.encode(TestKit.ctx, b); TestKit.log("outline model ${SystemClock.elapsedRealtime() - t0} ms, native ${Debug.getNativeHeapAllocatedSize() / 1048576} MB") }
        // A picture that is sky all over: this failed ("radius >= 0").
        val sky = android.graphics.Bitmap.createBitmap(640, 360, android.graphics.Bitmap.Config.ARGB_8888).also { it.eraseColor(0xFF6FA8E8.toInt()) }
        val all = com.cineforge.app.engine.Select.skyShape(TestKit.ctx, sky, com.cineforge.app.engine.Sam.encode(TestKit.ctx, sky), com.cineforge.app.engine.AiMasks.Coverage(640, 360, FloatArray(640 * 360) { 1f })); TestKit.log("OK sky all over: ${all.v.average()}")
        mem("models in use"); org.junit.Assert.assertTrue(com.cineforge.app.engine.Ort.loaded >= 3)
        // One is busy: nothing may be taken away. Then nobody is.
        com.cineforge.app.engine.Ort.busy { com.cineforge.app.engine.Ort.free(); org.junit.Assert.assertTrue(com.cineforge.app.engine.Ort.loaded >= 3) }
        com.cineforge.app.engine.Ort.free(); mem("given back"); org.junit.Assert.assertEquals(0, com.cineforge.app.engine.Ort.loaded)
        org.junit.Assert.assertEquals("same result with fresh models", a, work(), 1e-4f)
        // Many at once while somebody keeps giving them back.
        val bad = java.util.concurrent.atomic.AtomicInteger(); val ts = List(3) { Thread { repeat(4) { runCatching { if (Math.abs(work() - a) > 1e-3f) bad.incrementAndGet() }.onFailure { TestKit.log("FAIL $it"); bad.incrementAndGet() } } }.apply { start() } }
        while (ts.any { it.isAlive }) { com.cineforge.app.engine.Ort.free(); SystemClock.sleep(30) }; org.junit.Assert.assertEquals(0, bad.get()); TestKit.log("OK models come and go")
        SystemClock.sleep(85_000); org.junit.Assert.assertEquals("by themselves after a minute", 0, com.cineforge.app.engine.Ort.loaded); mem("by itself after a minute"); TestKit.log("OK given back by itself")
    }

    /** What takes the memory: one photo, then one film. */
    @Test
    fun who() {
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        SystemClock.sleep(6000); watch(); lateinit var vm: EditorViewModel; TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createPhotoProject(TestKit.asset("coffee.jpg")) }
        SystemClock.sleep(30_000); mem("photo open"); TestKit.main { vm.closeProject() }; SystemClock.sleep(6000); mem("photo closed")
        CrashLog.snapshot().lines().takeLast(60).forEach { TestKit.log("     event: ${it.take(200)}") }
    }

    @Test
    fun all() {
        mem("before the app"); val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        mem("first screen", true); SystemClock.sleep(8000); mem("first screen, later", true)
        lateinit var vm: EditorViewModel; TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createPhotoProject(TestKit.asset("coffee.jpg")) }
        SystemClock.sleep(10_000); mem("photo open", true); TestKit.main { vm.closeProject() }; SystemClock.sleep(3000); mem("photo closed")
        TestKit.main { vm.createProject(listOf(TestKit.asset("take1.mp4"), TestKit.asset("person.mp4")), Project.ASPECT_16_9) }; SystemClock.sleep(15_000); mem("film open", true)
        TestKit.main { vm.closeProject() }; SystemClock.sleep(4000); mem("film closed", true)
        repeat(6) { i -> TestKit.main { vm.createProject(listOf(TestKit.asset("take1.mp4"), TestKit.asset("person.mp4")), Project.ASPECT_16_9) }; SystemClock.sleep(9000); TestKit.main { vm.closeProject() }; SystemClock.sleep(2500); mem("film ${i + 2} closed") }
    }
}
