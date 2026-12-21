package com.cineforge.app

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * On-phone diagnostics, nothing leaves the phone unless the user shares it.
 *  - Crashes: uncaught exceptions on any thread are written to `filesDir/diag/crash.txt` (with the
 *    recent event log) before the system handler runs.
 *  - Freezes: a watchdog pings the main thread every second; if it doesn't answer for 4 s, the main
 *    thread's stack (where it is stuck) is written to `freeze.txt`.
 *  - Errors: player / export / engine errors go to a 300-line ring buffer ([log]) included in reports.
 * On the next launch the app offers to share the report.
 */
object CrashLog {
    private lateinit var dir: File
    private val ring = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    @Volatile private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        dir = File(context.filesDir, "diag").apply { mkdirs() }
        runCatching {
            @Suppress("DEPRECATION")
            BuildConfigInfo.VERSION = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { write("crash.txt", "CRASH on thread \"${t.name}\"\n\n${stack(e)}") }
            previous?.uncaughtException(t, e)
        }
        startWatchdog()
        log("app", "started ${BuildConfigInfo.VERSION} on ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
    }

    @Synchronized
    fun log(tag: String, msg: String) {
        ring.addLast("${fmt.format(Date())} [$tag] $msg")
        while (ring.size > 300) ring.removeFirst()
    }

    fun log(tag: String, e: Throwable) = log(tag, stack(e).take(2000))

    private fun stack(e: Throwable): String = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()

    @Synchronized
    private fun recent(): String = ring.joinToString("\n")

    private fun write(name: String, body: String) {
        val header = buildString {
            append("${BuildConfigInfo.APP_NAME} ${BuildConfigInfo.VERSION} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
            append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append("\n\n")
        }
        File(dir, name).writeText(header + body + "\n\n--- recent events ---\n" + recent())
    }

    private fun startWatchdog() {
        val main = Handler(Looper.getMainLooper())
        Thread({
            var reported = false
            while (true) {
                val answered = java.util.concurrent.atomic.AtomicBoolean(false)
                val sent = SystemClock.uptimeMillis()
                main.post { answered.set(true) }
                Thread.sleep(4000)
                if (!answered.get()) {
                    if (!reported) {
                        reported = true
                        val st = Looper.getMainLooper().thread.stackTrace.joinToString("\n") { "    at $it" }
                        runCatching { write("freeze.txt", "FREEZE: main thread blocked for ${SystemClock.uptimeMillis() - sent} ms\n\n$st") }
                    }
                } else {
                    reported = false
                }
            }
        }, "amarudu-watchdog").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /** A preview/export error: saved so it can be shared even though the app didn't crash. */
    fun error(tag: String, e: Throwable) {
        log(tag, e)
        if (installed) runCatching { write("error.txt", "ERROR [$tag]\n\n" + stack(e).take(8000)) }
    }

    /** Playback stopped moving: every thread's stack shows what it is stuck on. */
    fun stall(msg: String) {
        log("stall", msg)
        if (!installed) return
        runCatching {
            val all = Thread.getAllStackTraces().entries
                .filter { (t, st) -> st.isNotEmpty() && (t.name.contains("GL", true) || t.name.contains("Effect", true) || t.name.contains("Codec", true) || t.name.contains("ExoPlayer", true) || t.name.contains("Video", true) || t.name.contains("main", true) || t.name.contains("lut", true) || t.name.contains("Composition", true) || t.name.contains("Playback", true)) }
                .joinToString("\n\n") { (t, st) -> "\"${t.name}\" ${t.state}\n" + st.take(25).joinToString("\n") { "    at $it" } }
            write("stall.txt", "STALL: $msg\n\n$all")
        }
    }

    /** The newest unread report (crash first), or null. */
    fun pendingReport(): String? {
        if (!installed) return null
        val f = listOf("crash.txt", "freeze.txt", "error.txt", "stall.txt").map { File(dir, it) }.filter { it.exists() }.maxByOrNull { it.lastModified() } ?: return null
        return runCatching { f.readText() }.getOrNull()
    }

    fun clearReports() {
        if (!installed) return
        listOf("crash.txt", "freeze.txt", "error.txt", "stall.txt").forEach { File(dir, it).delete() }
    }

    /** A report the user can share now (current state + recent events), even without a crash. */
    fun snapshot(): String = "${BuildConfigInfo.APP_NAME} ${BuildConfigInfo.VERSION} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n\n--- recent events ---\n" + recent()
}
