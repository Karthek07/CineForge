package com.cineforge.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cineforge.app.ui.Bg
import com.cineforge.app.ui.CineTheme
import com.cineforge.app.ui.EditorScreen
import com.cineforge.app.ui.HomeScreen
import com.cineforge.app.ui.Muted
import com.cineforge.app.ui.PanelBg
import com.cineforge.app.ui.White

object BuildConfigInfo {
    const val APP_NAME = "Amarudu"
    /** Set from the installed package at start-up (reports always show the real version). */
    @Volatile var VERSION = "?"
}

/** Installs the crash catcher before anything else in the app runs (even library start-up code). */
class AmaruduApp : android.app.Application() {
    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base)
        runCatching { CrashLog.install(base) }
    }
}

class MainActivity : ComponentActivity() {
    private val vm: EditorViewModel by viewModels()
    private var vmUsed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(applicationContext)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // After a crash, show the report first, without loading the editor (a crash while starting
        // would otherwise hide its own report).
        val crash = CrashLog.pendingReport()?.takeIf { it.contains("CRASH") }
        if (crash != null) {
            setContent { CineTheme { SafeReport(crash) { CrashLog.clearReports(); recreate() } } }
            return
        }
        com.cineforge.app.access.Access.start(applicationContext)
        setContent { CineTheme { Gate { vmUsed = true; vm } } }
    }

    override fun onResume() {
        super.onResume()
        com.cineforge.app.access.Access.resumed()
    }

    // Saved before the app leaves the screen (opening Recents already pauses it), so swiping it away loses nothing.
    override fun onPause() {
        if (vmUsed) vm.saveBlocking()
        super.onPause()
    }

    override fun onStop() {
        if (vmUsed) vm.saveBlocking()  // no-op when nothing changed since onPause
        super.onStop()
    }
}

@Composable
private fun SafeReport(report: String, onOpen: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Surface(Modifier.fillMaxSize(), color = Bg) {
        androidx.compose.foundation.layout.Column(
            Modifier.fillMaxSize().padding(28.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        ) {
            Text("Amarudu closed unexpectedly", color = White, fontSize = androidx.compose.ui.unit.TextUnit(20f, androidx.compose.ui.unit.TextUnitType.Sp))
            Text(
                "A report was saved on your phone. Share it with Claude so the exact cause can be fixed. Your projects are safe.",
                color = Muted, modifier = Modifier.padding(top = 14.dp),
            )
            TextButton(onClick = {
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_SUBJECT, "Amarudu report")
                    putExtra(android.content.Intent.EXTRA_TEXT, report)
                }
                ctx.startActivity(android.content.Intent.createChooser(send, "Share report"))
            }, modifier = Modifier.padding(top = 14.dp)) { Text("Share report", color = White) }
            TextButton(onClick = onOpen) { Text("Open Amarudu", color = Muted) }
        }
    }
}


/** The app itself, or the login. Somebody who is removed while a project is open can finish and close it first. */
@Composable
private fun Gate(vm: () -> EditorViewModel) {
    val inside = androidx.compose.runtime.remember { booleanArrayOf(false) }
    val stage = com.cineforge.app.access.Access.stage
    if (stage == com.cineforge.app.access.Access.Stage.OFF || stage == com.cineforge.app.access.Access.Stage.IN) inside[0] = true
    else if (!inside[0] || vm().project == null) { inside[0] = false; com.cineforge.app.ui.AccessGate(); return }
    App(vm())
}

@Composable
private fun App(vm: EditorViewModel) {
    Surface(Modifier.fillMaxSize(), color = Bg) {
        val pr = vm.project
        if (pr == null) HomeScreen(vm) else if (pr.isPhoto) com.cineforge.app.ui.PhotoEditorScreen(vm) else EditorScreen(vm)
    }
    // After a crash or freeze: offer the report (it stays on the phone unless shared).
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var report by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(CrashLog.pendingReport()) }
    report?.let { r ->
        AlertDialog(
            onDismissRequest = { CrashLog.clearReports(); report = null },
            containerColor = PanelBg,
            title = { Text(if (r.contains("FREEZE")) "Amarudu froze last time" else "Amarudu closed unexpectedly", color = White) },
            text = { Text("A report was saved on your phone. Share it with Claude so the exact cause can be fixed.", color = Muted) },
            confirmButton = {
                TextButton(onClick = {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_SUBJECT, "Amarudu report")
                        putExtra(android.content.Intent.EXTRA_TEXT, r)
                    }
                    ctx.startActivity(android.content.Intent.createChooser(send, "Share report"))
                    CrashLog.clearReports(); report = null
                }) { Text("Share report", color = White) }
            },
            dismissButton = { TextButton(onClick = { CrashLog.clearReports(); report = null }) { Text("Dismiss", color = Muted) } },
        )
    }
    // Automatic effects check after each update (quiet unless something is wrong).
    androidx.compose.runtime.LaunchedEffect(Unit) { kotlinx.coroutines.delay(5000); vm.autoSelfTest() }
    vm.selfTestProblem?.let { r ->
        AlertDialog(
            onDismissRequest = { vm.selfTestProblem = null },
            containerColor = PanelBg,
            title = { Text("Some effects don't work on this phone", color = White) },
            text = { Text(r.substringBefore("--- app ---").lines().filter { it.startsWith("FAIL") || it.startsWith("ERR") || it.startsWith("Effects") || it.startsWith("Self-test") }.joinToString("\n") +
                "\n\nShare the report with Claude so it can be fixed.", color = Muted, fontSize = 12.sp) },
            confirmButton = {
                TextButton(onClick = {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"; putExtra(android.content.Intent.EXTRA_SUBJECT, "Amarudu effects report"); putExtra(android.content.Intent.EXTRA_TEXT, r)
                    }
                    ctx.startActivity(android.content.Intent.createChooser(send, "Share report"))
                    vm.selfTestProblem = null
                }) { Text("Share report", color = White) }
            },
            dismissButton = { TextButton(onClick = { vm.selfTestProblem = null }) { Text("Later", color = Muted) } },
        )
    }
    vm.message?.let { msg ->
        AlertDialog(
            onDismissRequest = { vm.clearMessage() },
            containerColor = PanelBg,
            confirmButton = { TextButton(onClick = { vm.clearMessage() }) { Text("OK", color = White) } },
            dismissButton = if (msg.startsWith("Preview problem") || msg.startsWith("Export failed")) {
                {
                    TextButton(onClick = {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_TEXT, CrashLog.pendingReport() ?: CrashLog.snapshot())
                        }
                        ctx.startActivity(android.content.Intent.createChooser(send, "Share report"))
                        CrashLog.clearReports(); vm.clearMessage()
                    }) { Text("Share report", color = Muted) }
                }
            } else null,
            text = { Text(msg, color = Muted) },
        )
    }
}
