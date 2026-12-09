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
import androidx.compose.ui.Modifier
import com.cineforge.app.ui.Bg
import com.cineforge.app.ui.CineTheme
import com.cineforge.app.ui.EditorScreen
import com.cineforge.app.ui.HomeScreen
import com.cineforge.app.ui.Muted
import com.cineforge.app.ui.PanelBg
import com.cineforge.app.ui.White

object BuildConfigInfo {
    const val APP_NAME = "Amarudu"
    const val VERSION = "1.9"
}

class MainActivity : ComponentActivity() {
    private val vm: EditorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            CineTheme { App(vm) }
        }
    }

    override fun onStop() {
        super.onStop()
        vm.saveNow()
    }
}

@Composable
private fun App(vm: EditorViewModel) {
    Surface(Modifier.fillMaxSize(), color = Bg) {
        if (vm.project == null) HomeScreen(vm) else EditorScreen(vm)
    }
    vm.message?.let { msg ->
        AlertDialog(
            onDismissRequest = { vm.clearMessage() },
            containerColor = PanelBg,
            confirmButton = { TextButton(onClick = { vm.clearMessage() }) { Text("OK", color = White) } },
            text = { Text(msg, color = Muted) },
        )
    }
}
