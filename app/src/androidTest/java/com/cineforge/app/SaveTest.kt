package com.cineforge.app

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cineforge.app.model.Project
import com.cineforge.app.model.ProjectStore
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The real activity: starts on Home, autosaves while editing, and has saved by the time it leaves the screen. */
@RunWith(AndroidJUnit4::class)
class SaveTest {
    private val problems = ArrayList<String>()
    private fun check(ok: Boolean, what: String) {
        TestKit.log("${if (ok) "OK  " else "FAIL"} $what")
        if (!ok) problems += what
    }

    private fun vmOf(s: ActivityScenario<MainActivity>): EditorViewModel {
        lateinit var vm: EditorViewModel
        s.onActivity { vm = ViewModelProvider(it)[EditorViewModel::class.java] }
        return vm
    }

    @Test
    fun savesAndStartsOnHome() {
        TestKit.log("== Save & start ==")
        val disk = ProjectStore(TestKit.ctx)
        val u = TestKit.asset("take1.mp4")
        lateinit var id: String

        val s1 = ActivityScenario.launch(MainActivity::class.java)
        val vm1 = vmOf(s1)
        TestKit.main { vm1.createProject(listOf(u), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm1.project?.clips?.size == 1 })
        TestKit.main { id = vm1.project!!.id; vm1.setAspect(Project.ASPECT_9_16) }
        Thread.sleep(2500)
        check(disk.load(id)?.let { it.aspect == Project.ASPECT_9_16 && it.clips.size == 1 } == true, "autosave while editing")

        // Edit, then leave at once: it must be on disk as soon as the activity has paused / stopped.
        var before: String? = null
        s1.onActivity { vm1.setAspect(Project.ASPECT_1_1); before = disk.load(id)?.aspect }
        s1.moveToState(Lifecycle.State.CREATED)
        val after = disk.load(id)?.aspect
        check(before == Project.ASPECT_9_16 && after == Project.ASPECT_1_1, "saved on leaving the app ($before → $after)")
        s1.close()

        val s2 = ActivityScenario.launch(MainActivity::class.java)
        val vm2 = vmOf(s2)
        check(vm2 !== vm1, "fresh start")
        Thread.sleep(4000)
        var open: String? = null; var listed = false
        TestKit.main { open = vm2.project?.name; listed = vm2.projects.any { it.id == id && it.aspect == Project.ASPECT_1_1 } }
        check(open == null, "starts on Home (open project: $open)")
        check(listed, "project listed on Home with the last edit")
        TestKit.main { vm2.openProject(id) }
        check(TestKit.waitFor(30) { vm2.project?.id == id && vm2.project?.clips?.size == 1 && vm2.project?.aspect == Project.ASPECT_1_1 }, "opens when picked, with the last edit")
        TestKit.main { vm2.setAspect(Project.ASPECT_4_5); vm2.closeProject() }
        check(disk.load(id)?.aspect == Project.ASPECT_4_5, "saved on going back to Home")
        s2.close()
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
