package com.cineforge.app.access

import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import com.cineforge.app.BuildConfig
import com.cineforge.app.BuildConfigInfo
import com.cineforge.app.MainActivity
import com.cineforge.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** A version of the app that can be downloaded. */
@Serializable
data class Update(val code: Int, val name: String, val notes: String, val url: String, val size: Long, val sha256: String)

/**
 * Updates inside the app. The owner gets every new build from the GitHub releases (update.json); everybody else sees only
 * what the owner has shared, and only while they are approved (the server's rules hand it to nobody else).
 * The file comes over Wi-Fi or mobile data through the phone's own download service, so it goes on when the app is closed.
 */
object Updater {
    enum class Step { OFFER, LOADING, CHECKING, READY, INSTALLING }

    /** A newer version than the one on this phone. */
    var offer by mutableStateOf<Update?>(null); private set
    /** Owner: the version on this phone, not shared with the others yet. */
    var mine by mutableStateOf<Update?>(null); private set
    var shared by mutableStateOf<Update?>(null); private set
    var step by mutableStateOf(Step.OFFER); private set
    var progress by mutableFloatStateOf(0f); private set
    /** The download is waiting for a connection. */
    var offline by mutableStateOf(false); private set
    var needsAllow by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null); internal set
    var sharing by mutableStateOf(false); private set

    /** False while an export or another long job runs: installing closes the app. */
    @Volatile var free: () -> Boolean = { true }
    /** The home screen is showing; only there an update may install by itself after the download. */
    @Volatile var atHome = false

    internal var feed = "https://github.com/${BuildConfig.UPDATE_REPO}/releases/latest/download/update.json"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null
    private var asked = 0L
    private var confirming = false

    private fun prefs(c: Context) = c.getSharedPreferences("update", Context.MODE_PRIVATE)
    private fun installed(c: Context) = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode.toInt()
    private fun dm(c: Context) = c.getSystemService(DownloadManager::class.java)

    /** Looks for a new version (at most every two minutes unless [now]). Without internet nothing happens. */
    suspend fun check(ctx: Context, now: Boolean = false) {
        val c = ctx.applicationContext
        if (Access.stage != Access.Stage.IN) return
        pickUp(c)
        val t = System.currentTimeMillis()
        if (!now && t - asked in 0..120_000L) return
        asked = t
        val have = installed(c)
        if (!Access.readUpdate { shared = it }) return
        val newest = if (Access.owner) withContext(Dispatchers.IO) { readFeed() } else shared
        mine = newest?.takeIf { Access.owner && it.code == have && (shared?.code ?: 0) < have }
        if (step == Step.OFFER) offer = newest?.takeIf { it.code > have && allowed(it.url) }
    }

    fun share() {
        val u = mine ?: return
        if (sharing) return
        sharing = true; problem = null
        scope.launch { val e = Access.shareUpdate(u); if (e == null) { shared = u; mine = null } else problem = e; sharing = false }
    }

    fun stopSharing() { scope.launch { val e = Access.shareUpdate(null); if (e == null) { shared = null; asked = 0 } else problem = e } }

    /** The Update button. */
    fun start(ctx: Context) {
        val c = ctx.applicationContext; val u = offer ?: return
        problem = null
        if (step == Step.READY) { if (!canInstall(c)) allow(ctx) else install(c, u); return }
        if (step != Step.OFFER) return
        clear(c)
        if (!load(c, u)) return
        if (!canInstall(c)) allow(ctx)   // asked right away, so the update can go on by itself afterwards
    }

    private fun load(c: Context, u: Update, tries: Int = 0): Boolean {
        val id = try {
            dm(c).enqueue(
                DownloadManager.Request(Uri.parse(u.url)).setTitle("${BuildConfigInfo.APP_NAME} ${u.name}").setDescription("Update")
                    .setAllowedOverMetered(true).setAllowedOverRoaming(true).setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                    .setMimeType("application/vnd.android.package-archive").setDestinationInExternalFilesDir(c, null, "update/amarudu-${u.code}.apk"),
            )
        } catch (e: Exception) { problem = "The download could not start (${e.javaClass.simpleName})."; return false }
        prefs(c).edit().putLong("id", id).putLong("at", System.currentTimeMillis()).putInt("tries", tries).putString("u", Json.encodeToString(Update.serializer(), u)).apply()
        watch(c, id, u); return true
    }

    fun cancel(ctx: Context) { watching?.cancel(); clear(ctx.applicationContext); step = Step.OFFER; problem = null }

    /** Opens the phone's switch "allow this app to install apps". */
    private fun allow(ctx: Context) {
        needsAllow = true
        runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { problem = "Allow ${BuildConfigInfo.APP_NAME} in your phone's settings: Install unknown apps." }
    }

    private fun canInstall(c: Context) = c.packageManager.canRequestPackageInstalls()

    /** A download from before (the app may have been closed meanwhile), or an update that is done. */
    private fun pickUp(c: Context) {
        needsAllow = !canInstall(c)
        val p = prefs(c); val id = p.getLong("id", -1L)
        if (id < 0) return
        val u = runCatching { Json.decodeFromString(Update.serializer(), p.getString("u", "")!!) }.getOrNull()
        if (u == null || u.code <= installed(c)) { clear(c); if (step != Step.OFFER) { step = Step.OFFER; offer = null }; return }
        if (step == Step.READY) { goOn(c, u); return }
        if (watching?.isActive == true || step == Step.INSTALLING) return
        offer = u; watch(c, id, u)
    }

    private fun watch(c: Context, id: Long, u: Update) {
        step = Step.LOADING; progress = 0f; offline = false
        watching = scope.launch {
            while (true) {
                val s = withContext(Dispatchers.IO) { state(c, id) }
                if (s == null) { clear(c); step = Step.OFFER; return@launch }   // removed from the phone's downloads
                if (u.size > 0) progress = (s.done.toFloat() / u.size).coerceIn(0f, 1f)
                offline = s.status == DownloadManager.STATUS_PAUSED || (s.status == DownloadManager.STATUS_PENDING && s.done > 0)
                if (s.status == DownloadManager.STATUS_FAILED) {
                    val tries = prefs(c).getInt("tries", 0)
                    clear(c)
                    // A broken connection that could not be resumed: once more from the start, by itself.
                    if (tries < 3 && s.reason in listOf(DownloadManager.ERROR_CANNOT_RESUME, DownloadManager.ERROR_HTTP_DATA_ERROR, DownloadManager.ERROR_UNKNOWN)) { load(c, u, tries + 1); return@launch }
                    step = Step.OFFER
                    problem = if (s.reason == DownloadManager.ERROR_INSUFFICIENT_SPACE) "Not enough free space on this phone. The update needs about ${u.size * 5 / 2 / 1_000_000} MB."
                    else "The download stopped (error ${s.reason}). Tap Update to try again."
                    return@launch
                }
                if (s.status == DownloadManager.STATUS_SUCCESSFUL) break
                delay(500)
            }
            step = Step.CHECKING
            if (!withContext(Dispatchers.IO) { runCatching { good(c, file(c, u), u) }.getOrDefault(false) }) {
                clear(c); step = Step.OFFER; problem = "The download was damaged. Tap Update to try again."; return@launch
            }
            step = Step.READY; goOn(c, u)
        }
    }

    /** Installs without another tap when nothing is in the way; otherwise the card shows "Install now". */
    private fun goOn(c: Context, u: Update) {
        needsAllow = !canInstall(c)
        val fresh = System.currentTimeMillis() - prefs(c).getLong("at", 0L) in 0..1_800_000L   // (not out of the blue the next day)
        if (!needsAllow && fresh && !confirming && atHome && free() && problem == null) install(c, u)
    }

    private class State(val status: Int, val reason: Int, val done: Long)
    private fun state(c: Context, id: Long): State? = dm(c).query(DownloadManager.Query().setFilterById(id))?.use { q ->
        if (!q.moveToFirst()) return null
        fun n(k: String) = q.getLong(q.getColumnIndexOrThrow(k))
        State(n(DownloadManager.COLUMN_STATUS).toInt(), n(DownloadManager.COLUMN_REASON).toInt(), n(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
    }

    private fun file(c: Context, u: Update) = File(c.getExternalFilesDir("update"), "amarudu-${u.code}.apk")

    /** The very file the owner shared, and really a newer Amarudu. (That it is signed with the same key is checked by Android itself.) */
    private fun good(c: Context, f: File, u: Update): Boolean {
        val d = MessageDigest.getInstance("SHA-256"); val b = ByteArray(1 shl 20)
        f.inputStream().use { i -> while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) } }
        if (!d.digest().joinToString("") { "%02x".format(it) }.equals(u.sha256, true)) return false
        val i = c.packageManager.getPackageArchiveInfo(f.path, 0) ?: return false
        return i.packageName == c.packageName && i.longVersionCode > installed(c)
    }

    private fun install(c: Context, u: Update) {
        if (!free()) { problem = "Wait until the export is finished, then tap Install now."; return }
        step = Step.INSTALLING; problem = null; confirming = false
        scope.launch {
            val e = withContext(Dispatchers.IO) {
                runCatching {
                    val f = file(c, u); val pi = c.packageManager.packageInstaller
                    pi.mySessions.forEach { s -> runCatching { pi.abandonSession(s.sessionId) } }
                    val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    p.setAppPackageName(c.packageName); p.setSize(f.length())
                    if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                    val id = pi.createSession(p)
                    pi.openSession(id).use { s ->
                        s.openWrite("base.apk", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o, 1 shl 20) }; s.fsync(o) }
                        val back = PendingIntent.getBroadcast(c, id, Intent(c, UpdateReceiver::class.java).setAction(UpdateReceiver.RESULT), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                        s.commit(back.intentSender)
                    }
                }.exceptionOrNull()
            }
            if (e != null) { step = Step.READY; problem = "The update could not be installed (${e.message ?: e.javaClass.simpleName})." }
        }
    }

    /** What Android says about the installation (nothing on success: the app is replaced while it runs). */
    internal fun answer(c: Context, i: Intent) {
        confirming = false
        when (val s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                step = Step.READY
                @Suppress("DEPRECATION") val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                problem = null; confirming = true   // Android is asking: nothing may start again behind its question
                runCatching { c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> { step = Step.READY; problem = "Not installed yet. Tap Install now when you are ready." }
            PackageInstaller.STATUS_FAILURE_STORAGE -> { step = Step.READY; problem = "Not enough free space on this phone to install the update." }
            else -> { step = Step.READY; problem = "The update could not be installed (${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: s})." }
        }
    }

    /** After the update: the downloaded file goes away. Returns the new version's name when it came through here. */
    internal fun finished(c: Context): String? {
        val u = runCatching { Json.decodeFromString(Update.serializer(), prefs(c).getString("u", "")!!) }.getOrNull()
        clear(c); return u?.name
    }

    private fun clear(c: Context) {
        val id = prefs(c).getLong("id", -1L)
        if (id >= 0) runCatching { dm(c).remove(id) }
        runCatching { c.getExternalFilesDir("update")?.listFiles()?.forEach { it.delete() } }
        prefs(c).edit().clear().apply(); progress = 0f; offline = false
    }

    /** Only files of this app's own releases. */
    private fun allowed(url: String) = url.startsWith("https://github.com/${BuildConfig.UPDATE_REPO}/releases/download/", true) || (BuildConfig.DEBUG && url.startsWith("http://10.0.2.2:"))

    private fun readFeed(): Update? = runCatching {
        val h = URL(feed).openConnection() as HttpURLConnection
        try {
            h.connectTimeout = 12_000; h.readTimeout = 15_000; h.useCaches = false
            if (h.responseCode != 200) null else Json { ignoreUnknownKeys = true }.decodeFromString(Update.serializer(), h.inputStream.use { it.readBytes().decodeToString() })
        } finally { h.disconnect() }
    }.getOrNull()
}

/** Android's answers while installing, and the moment after the app was replaced. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == RESULT) { Updater.answer(c.applicationContext, i); return }
        if (i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val name = Updater.finished(c.applicationContext) ?: return   // (installed by hand: nothing to say)
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("update", "Updates", NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(
            43,
            NotificationCompat.Builder(c, "update").setSmallIcon(R.drawable.ic_fg).setContentTitle("${BuildConfigInfo.APP_NAME} was updated to $name").setContentText("Tap to open").setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)).build(),
        )
    }

    companion object { const val RESULT = "com.cineforge.app.UPDATE_RESULT" }
}
