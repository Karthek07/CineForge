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
        checkLastExit(context)
        startWatchdog()
        log("app", "started ${BuildConfigInfo.VERSION} on ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
    }

    @Synchronized
    fun log(tag: String, msg: String) {
        val line = "${fmt.format(Date())} [$tag] $msg"
        ring.addLast(line)
        while (ring.size > 300) ring.removeFirst()
        // Also on disk: if the system kills the app, the next start can still show what it was doing.
        if (installed) runCatching {
            val f = File(dir, "events.txt")
            if (f.length() > 200_000) { File(dir, "events_prev.txt").delete(); f.renameTo(File(dir, "events_prev.txt")) }
            f.appendText(line + "\n")
        }
    }

    /** Everything useful for finding a problem: how recent runs ended, saved reports and the last events. */
    fun diagnostics(context: Context): String = buildString {
        append("${BuildConfigInfo.APP_NAME} ${BuildConfigInfo.VERSION} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            append("memory: ${mi.availMem / 1_048_576} MB free of ${mi.totalMem / 1_048_576} MB, app limit ${am.largeMemoryClass} MB\n")
            if (Build.VERSION.SDK_INT >= 30) {
                append("\n--- how the last runs ended ---\n")
                am.getHistoricalProcessExitReasons(context.packageName, 0, 6).forEach { i ->
                    append("${SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(i.timestamp))}  ${reasonName(i.reason)}  importance ${i.importance}  status ${i.status}  pss ${i.pss / 1024} MB rss ${i.rss / 1024} MB  ${i.description ?: ""}\n")
                }
            }
        }
        listOf("crash.txt", "freeze.txt", "error.txt", "stall.txt").map { File(dir, it) }.filter { it.exists() }.forEach { append("\n--- ${it.name} ---\n").append(it.readText().take(6000)).append('\n') }
        val prev = File(dir, "events_prev.txt").takeIf { it.exists() }?.readText().orEmpty()
        val ev = (prev + (File(dir, "events.txt").takeIf { it.exists() }?.readText().orEmpty())).lines().takeLast(250)
        append("\n--- last events (this and earlier runs) ---\n").append(ev.joinToString("\n"))
    }

    private fun reasonName(r: Int) = when (r) {
        1 -> "EXIT_SELF"; 2 -> "SIGNALED"; 3 -> "LOW_MEMORY"; 4 -> "CRASH"; 5 -> "CRASH_NATIVE"; 6 -> "ANR"; 7 -> "INIT_FAILURE"
        8 -> "PERMISSION_CHANGE"; 9 -> "EXCESSIVE_RESOURCE_USAGE"; 10 -> "USER_REQUESTED"; 11 -> "USER_STOPPED"; 12 -> "DEPENDENCY_DIED"
        13 -> "OTHER"; 14 -> "FREEZER"; 15 -> "PACKAGE_STATE_CHANGE"; 16 -> "PACKAGE_UPDATED"; else -> "UNKNOWN($r)"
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

    /** True when the last run ended in a crash or a freeze (the editor then starts on Home, not in the project). */
    @Volatile var lastExitWasCrash = false
        private set

    /**
     * Native crashes (graphics driver, AI libraries) and freezes kill the app without reaching the Java crash
     * handler, so the system's record of how the last run ended is read at start and saved as a report.
     */
    private fun checkLastExit(context: Context) {
        if (File(dir, "crash.txt").exists()) lastExitWasCrash = true
        if (Build.VERSION.SDK_INT < 30) return
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val info = am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() ?: return
            val seenF = File(dir, "last_exit_seen")
            val seen = seenF.takeIf { it.exists() }?.readText()?.trim()?.toLongOrNull() ?: 0L
            if (info.timestamp <= seen) return
            seenF.writeText(info.timestamp.toString())
            val r = info.reason
            val onScreen = info.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
            val bad = r == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE || r == android.app.ApplicationExitInfo.REASON_ANR ||
                r == android.app.ApplicationExitInfo.REASON_CRASH ||
                (onScreen && r in listOf(2, 3, 9, 12, 13, 0))   // killed while on screen: signal, low memory, resources, other
            if (!bad) return
            lastExitWasCrash = true
            if (r == android.app.ApplicationExitInfo.REASON_CRASH && File(dir, "crash.txt").exists()) return   // the Java handler already wrote it
            val kind = when (r) { android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"; android.app.ApplicationExitInfo.REASON_ANR -> "freeze (not responding)"
                3 -> "killed: out of memory"; 2 -> "killed by a signal"; 9 -> "killed: too many resources"; 4 -> "crash"; else -> "closed by the system (${reasonName(r)})" }
            // The tombstone / ANR trace: keep the readable lines (libraries, functions, the abort message).
            val trace = runCatching {
                info.traceInputStream?.use { ins ->
                    val bytes = ins.readBytes()
                    val txt = StringBuilder(); val cur = StringBuilder()
                    for (b in bytes) { val c = b.toInt() and 0xFF
                        if (c in 32..126) cur.append(c.toChar()) else { if (cur.length >= 6) txt.append(cur).append('\n'); cur.setLength(0) } }
                    txt.lines().filter { l -> l.contains(".so") || l.contains("Abort") || l.contains("signal") || l.contains("SIG") || l.contains("Java_") ||
                        l.contains("cineforge") || l.contains("at ") || l.contains("Cause") || l.contains("fault") }.distinct().take(80).joinToString("\n")
                }
            }.getOrNull().orEmpty()
            val head = if (r == android.app.ApplicationExitInfo.REASON_ANR) "FREEZE" else "CRASH"
            write(if (head == "FREEZE") "freeze.txt" else "crash.txt",
                "$head ($kind) at ${fmt.format(Date(info.timestamp))}\n${info.description ?: ""}\nstatus ${info.status} · memory pss ${info.pss / 1024} MB rss ${info.rss / 1024} MB\n\n$trace\n\n--- events before it ---\n" +
                    (File(dir, "events.txt").takeIf { it.exists() }?.readText()?.lines()?.takeLast(120)?.joinToString("\n").orEmpty()))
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
