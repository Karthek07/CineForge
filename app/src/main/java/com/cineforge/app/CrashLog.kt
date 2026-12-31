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
        runCatching { NativeGuard.install(context, nativeCrashed) }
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
    @Volatile var nativeCrashed = false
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
            nativeCrashed = r == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE
            if (r == android.app.ApplicationExitInfo.REASON_CRASH && File(dir, "crash.txt").exists()) return   // the Java handler already wrote it
            val kind = when (r) { android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"; android.app.ApplicationExitInfo.REASON_ANR -> "freeze (not responding)"
                3 -> "killed: out of memory"; 2 -> "killed by a signal"; 9 -> "killed: too many resources"; 4 -> "crash"; else -> "closed by the system (${reasonName(r)})" }
            // The tombstone / ANR trace: keep the readable lines (libraries, functions, the abort message).
            val trace = runCatching {
                info.traceInputStream?.use { ins ->
                    val bytes = ins.readBytes()
                    Tombstone.summary(bytes)?.let { return@use it + "\n\n--- other threads (readable parts) ---\n" + readable(bytes) }
                    readable(bytes)
                }
            }.getOrNull().orEmpty()
            val head = if (r == android.app.ApplicationExitInfo.REASON_ANR) "FREEZE" else "CRASH"
            write(if (head == "FREEZE") "freeze.txt" else "crash.txt",
                "$head ($kind) at ${fmt.format(Date(info.timestamp))}\n${info.description ?: ""}\nstatus ${info.status} · memory pss ${info.pss / 1024} MB rss ${info.rss / 1024} MB\n\n$trace\n\n--- events before it ---\n" +
                    (File(dir, "events.txt").takeIf { it.exists() }?.readText()?.lines()?.takeLast(120)?.joinToString("\n").orEmpty()))
        }
    }

    private fun readable(bytes: ByteArray): String {
        val txt = StringBuilder(); val cur = StringBuilder()
        for (b in bytes) { val c = b.toInt() and 0xFF
            if (c in 32..126) cur.append(c.toChar()) else { if (cur.length >= 6) txt.append(cur).append('\n'); cur.setLength(0) } }
        return txt.lines().filter { l -> l.contains(".so") || l.contains("Abort") || l.contains("SIG") || l.contains("cineforge") || l.contains("mlkit") }.distinct().take(60).joinToString("\n")
    }

    /** Why the app really closed or froze last time, or null. (A preview that failed and started again by itself is only in [diagnostics].) */
    fun pendingReport(): String? {
        if (!installed) return null
        val f = listOf("crash.txt", "freeze.txt").map { File(dir, it) }.filter { it.exists() }.maxByOrNull { it.lastModified() } ?: return null
        return runCatching { f.readText() }.getOrNull()
    }

    fun clearReports() {
        if (!installed) return
        listOf("crash.txt", "freeze.txt", "error.txt", "stall.txt").forEach { File(dir, it).delete() }
    }

    /** Sends the whole report as a file: as a message, chat apps cut it off after 4096 characters. */
    fun send(ctx: Context, extra: String = "") {
        val text = extra + (if (extra.isEmpty()) "" else "\n\n") + diagnostics(ctx)
        val i = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(android.content.Intent.EXTRA_SUBJECT, "${BuildConfigInfo.APP_NAME} problem report")
            runCatching {
                val d = File(ctx.cacheDir, "reports").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val f = File(d, "${BuildConfigInfo.APP_NAME}-report-${SimpleDateFormat("MMdd-HHmm", Locale.US).format(Date())}.txt").apply { writeText(text) }
                val u = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                putExtra(android.content.Intent.EXTRA_STREAM, u); clipData = android.content.ClipData.newRawUri("", u); addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.onFailure { putExtra(android.content.Intent.EXTRA_TEXT, text) }
        }
        ctx.startActivity(android.content.Intent.createChooser(i, "Send the report").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** A report the user can share now (current state + recent events), even without a crash. */
    fun snapshot(): String = "${BuildConfigInfo.APP_NAME} ${BuildConfigInfo.VERSION} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n\n--- recent events ---\n" + recent()
}


/**
 * Self-healing for crashes inside phone-system native code (ML Kit, the media framework, drivers): risky calls
 * are wrapped in [run]; a marker file exists while one runs. If the app dies with a native crash while a marker
 * is set, that engine is switched off at the next start and the app uses its fallback instead.
 */
object NativeGuard {
    private var dir: File? = null
    private val disabled = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    val names = mapOf("thumbs" to "system thumbnail reader")

    fun install(ctx: Context, nativeCrash: Boolean) {
        val d = File(ctx.filesDir, "diag/native").apply { mkdirs() }; dir = d
        val off = File(d, "disabled.txt")
        if (off.exists()) disabled += off.readLines().filter { it in names }
        val hot = d.listFiles { f -> f.name.endsWith(".busy") }.orEmpty()
        if (nativeCrash && hot.isNotEmpty()) {
            hot.forEach { disabled += it.name.removeSuffix(".busy") }
            off.writeText(disabled.joinToString("\n"))
            CrashLog.log("guard", "switched off after a native crash: ${hot.joinToString { it.name.removeSuffix(".busy") }}")
        }
        hot.forEach { it.delete() }
    }

    fun disabled(name: String) = name in disabled
    fun disabledList(): List<String> = disabled.toList()
    fun reset() { disabled.clear(); dir?.let { File(it, "disabled.txt").delete() } }

    fun <T> run(name: String, block: () -> T): T {
        val f = dir?.let { File(it, "$name.busy") }
        runCatching { f?.createNewFile() }
        try { return block() } finally { runCatching { f?.delete() } }
    }
}

/** Minimal reader for Android tombstones (protobuf): the crashing thread, the signal and its top frames. */
internal object Tombstone {
    private class R(val b: ByteArray, var p: Int = 0, val end: Int = b.size) {
        fun more() = p < end
        fun varint(): Long { var r = 0L; var s = 0; while (true) { val x = b[p++].toInt() and 0xFF; r = r or ((x and 0x7F).toLong() shl s); if (x < 0x80) return r; s += 7 } }
        fun bytes(): ByteArray { val n = varint().toInt(); val o = b.copyOfRange(p, p + n); p += n; return o }
        fun skip(wt: Int) { when (wt) { 0 -> varint(); 1 -> p += 8; 2 -> { val n = varint().toInt(); p += n }; 5 -> p += 4; else -> p = end } }
    }
    private fun fields(b: ByteArray, f: (Int, Int, R) -> Unit) { val r = R(b); while (r.more()) { val k = r.varint().toInt(); f(k ushr 3, k and 7, r) } }

    fun summary(b: ByteArray): String? = runCatching {
        var tid = 0L; var sig = ""; var fault = ""; var abort = ""
        val threads = HashMap<Long, Pair<String, List<String>>>()
        fields(b) { n, wt, r ->
            when {
                n == 6 && wt == 0 -> tid = r.varint()
                n == 10 && wt == 2 -> { val sb = r.bytes(); fields(sb) { m, w2, r2 -> when { m == 2 && w2 == 2 -> sig = String(r2.bytes()); m == 9 && w2 == 0 -> fault = "0x" + java.lang.Long.toHexString(r2.varint()); else -> r2.skip(w2) } } }
                n == 14 && wt == 2 -> abort = String(r.bytes())
                n == 16 && wt == 2 -> {
                    val entry = r.bytes(); var key = 0L; var th: ByteArray? = null
                    fields(entry) { m, w2, r2 -> when { m == 1 && w2 == 0 -> key = r2.varint(); m == 2 && w2 == 2 -> th = r2.bytes(); else -> r2.skip(w2) } }
                    th?.let { t ->
                        var name = ""; val frames = ArrayList<String>()
                        fields(t) { m, w2, r2 -> when {
                            m == 2 && w2 == 2 -> name = String(r2.bytes())
                            m == 4 && w2 == 2 -> { val fr = r2.bytes(); var fn = ""; var file = ""
                                fields(fr) { q, w3, r3 -> when { q == 4 && w3 == 2 -> fn = String(r3.bytes()); q == 6 && w3 == 2 -> file = String(r3.bytes()); else -> r3.skip(w3) } }
                                frames += "${fn.ifBlank { "?" }}  (${file.substringAfterLast('/')})" }
                            else -> r2.skip(w2) } }
                        threads[key] = name to frames
                    }
                }
                else -> r.skip(wt)
            }
        }
        val (name, frames) = threads[tid] ?: return@runCatching null
        "crashed thread: \"$name\" (tid $tid) · signal $sig · fault $fault" + (if (abort.isNotBlank()) "\nabort: $abort" else "") +
            "\n" + frames.take(24).joinToString("\n") { "    $it" }
    }.getOrNull()
}
