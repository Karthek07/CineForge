package com.cineforge.app

import android.content.Intent
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.model.Project
import org.junit.Test
import org.junit.runner.RunWith

/** The colour room's HDR zones tab opens and draws. */
@RunWith(AndroidJUnit4::class)
class ZonesTest {
    @Test
    fun opens() {
        val ins = InstrumentationRegistry.getInstrumentation()
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var vm: EditorViewModel
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(TestKit.asset("person.mp4")), Project.ASPECT_16_9) }
        TestKit.waitFor(60) { vm.project?.clips?.size == 1 }; SystemClock.sleep(2000)
        for (t in 1..3) {
            TestKit.log("ZONES tab $t"); TestKit.main { com.cineforge.app.ui.gradeTab = t; vm.testTool = "WHEELS" }; SystemClock.sleep(2500)
            ins.uiAutomation.takeScreenshot()?.let { TestKit.show(it, "zones_$t", 300) }; TestKit.log("ZONES tab $t drawn")
        }
        TestKit.main { com.cineforge.app.ui.gradeTab = null }
    }
}
