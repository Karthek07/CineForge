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
