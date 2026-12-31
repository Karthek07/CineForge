package com.cineforge.app.access

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.cineforge.app.BuildConfig
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Login with approval. Somebody signs in with Google, the owner approves in People, and only then the app opens.
 * A yes is remembered for [Offline.DAYS] days without internet. A build without the Firebase values has no login (Stage.OFF).
 */
object Access {
    enum class Stage { OFF, SIGN_IN, WAITING, NO, CHECK, IN }

    var stage by mutableStateOf(Stage.OFF); private set
    var owner by mutableStateOf(false); private set
    var name by mutableStateOf(""); private set
    var email by mutableStateOf(""); private set
    var busy by mutableStateOf(false); private set
    /** What went wrong last, in plain words. */
    var problem by mutableStateOf<String?>(null)
    var people by mutableStateOf<List<Person>>(emptyList()); private set
    var peopleLoaded by mutableStateOf(false); private set
    val waiting get() = people.filter { it.status == "waiting" }
    val on get() = stage != Stage.OFF

    @Serializable
    private data class Saved(val uid: String, val email: String, val name: String, val refresh: String, val answer: String, val ok: Long, val seen: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Mutex()
    private lateinit var app: Context
    private var config: AccessConfig? = null
    private var api: AccessApi? = null
    private var session: Session? = null
    private var ok = 0L
    private var seen = 0L
    private var checked = 0L

    /** Called when the app opens. [test] replaces the build's values (device test against the Firebase test server). */
    fun start(ctx: Context, test: AccessConfig? = null) {
        if (config != null && test == null) return
        app = ctx.applicationContext
        val c = test ?: AccessConfig(BuildConfig.ACCESS_PROJECT, BuildConfig.ACCESS_KEY, BuildConfig.ACCESS_WEB)
        if (c.project.isEmpty()) return
        config = c; api = AccessApi(c, identity(app)); session = null; people = emptyList(); peopleLoaded = false; checked = 0; problem = null
        val s = load()
        if (s == null) { ok = 0; seen = 0; owner = false; name = ""; email = ""; stage = Stage.SIGN_IN; return }
        session = Session(s.uid, s.email, s.name, s.refresh); name = s.name; email = s.email; ok = s.ok; seen = s.seen
        val now = System.currentTimeMillis()
        owner = s.answer == Answer.OWNER.name
        stage = when (s.answer) {
            Answer.OWNER.name, Answer.YES.name -> if (Offline.open(ok, seen, now)) Stage.IN else Stage.CHECK
            Answer.NO.name -> Stage.NO
            else -> Stage.WAITING
        }
        if (stage == Stage.IN && now > seen) { seen = now; save(s.answer) }
    }

    /** The app came to the front: ask the server again, at most every five minutes once somebody is in. */
    fun resumed() {
        if (stage == Stage.OFF || session == null) return
        if (stage == Stage.IN && System.currentTimeMillis() - checked in 0..300_000L) return
        check()
    }

    fun check() { scope.launch { checkNow() } }

    suspend fun checkNow(quiet: Boolean = false) = guarded(quiet) { a, s -> answered(net { a.check(s) }) }

    fun askAgain() { scope.launch { guarded(false) { a, s -> net { a.ask(s) }; answered(Answer.WAITING) } } }

    /** The phone's Google account sheet, then the approval list. */
    fun signIn(activity: Activity) {
        val c = config ?: return
        if (busy) return
        busy = true; problem = null
        scope.launch {
            val token = try {
                val o = GetSignInWithGoogleOption.Builder(c.webClient).build()
                val r = CredentialManager.create(activity).getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(o).build()).credential
                if (r is CustomCredential && r.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) GoogleIdTokenCredential.createFrom(r.data).idToken
                else { problem = "Google gave an unknown kind of account."; null }
            } catch (e: NoCredentialException) { problem = "Add a Google account to this phone first (Settings, Accounts)."; null }
            catch (e: GetCredentialCancellationException) { if (e.message?.contains("[") == true) problem = "Google sign-in stopped: ${e.message}"; null }
            catch (e: GetCredentialException) { problem = "Google sign-in didn't work: ${e.message ?: e.type}"; null }
            catch (e: Exception) { problem = "Google sign-in didn't work: ${e.message ?: e.javaClass.simpleName}"; null }
            busy = false
            if (token != null) finish(token)
        }
    }

    /** Signs in with the token of a Google account. */
    suspend fun finish(google: String) {
        val a = api ?: return
        lock.withLock {
            busy = true; problem = null
            try {
                val s = net { a.signIn(google) }
                val r = net { a.check(s) }
                session = s; name = s.name; email = s.email; answered(r)
            } catch (e: AccessException) { problem = e.message } finally { busy = false }
        }
    }

    fun signOut() {
        session = null; ok = 0; seen = 0; owner = false; name = ""; email = ""; people = emptyList(); peopleLoaded = false; problem = null
        prefs().edit().remove("a").apply(); stage = Stage.SIGN_IN
        scope.launch { runCatching { CredentialManager.create(app).clearCredentialState(ClearCredentialStateRequest()) } }
    }

    // ---------- owner ----------

    suspend fun loadPeople() {
        if (!owner) return
        guarded(true) { a, s -> val l = net { a.people(s) }; people = l; peopleLoaded = true }
    }

    fun decide(p: Person, yes: Boolean) {
        fun show(status: String) { people = people.map { if (it.uid == p.uid) it.copy(status = status) else it } }
        val answer = if (yes) "yes" else "no"
        show(answer)
        // Shown again afterwards: the list may have been read just before the answer arrived.
        scope.launch { show(if (guarded(false) { a, s -> net { a.decide(s, p.uid, yes) } }) answer else p.status) }
    }

    // ---------- updates (see Updater) ----------

    /** False when the server could not be asked. */
    internal suspend fun readUpdate(got: (Update?) -> Unit): Boolean = guarded(true) { a, s -> got(net { a.update(s) }) }

    /** Returns what went wrong, or null. */
    internal suspend fun shareUpdate(u: Update?): String? {
        if (!owner) return "Only the owner can do this."
        var e: String? = null
        val done = guarded(true) { a, s -> try { net { a.share(s, u) } } catch (x: AccessException) { e = x.message } }
        return e ?: if (done) null else "No internet connection."
    }

    // ---------- inside ----------

    private suspend fun guarded(quiet: Boolean, f: suspend (AccessApi, Session) -> Unit): Boolean = lock.withLock {
        val a = api ?: return false; val s0 = session ?: return false
        if (!quiet) { busy = true; problem = null }
        try {
            val s = net { a.fresh(s0) }
            if (session?.uid != s0.uid) return false   // signed out meanwhile
            session = s
            f(a, s); true
        } catch (e: AccessException) {
            if (e.kind == AccessException.Kind.SIGNED_OUT) { signOut(); problem = "Please sign in again." }
            else {
                if (!quiet || e.kind != AccessException.Kind.NETWORK) problem = e.message
                if (stage == Stage.IN && !Offline.open(ok, seen, System.currentTimeMillis())) stage = Stage.CHECK
            }
            false
        } finally { if (!quiet) busy = false }
    }

    /** Every talk with the server goes through here: off the main thread, and nothing unexpected can close the app. */
    private suspend fun <T> net(f: () -> T): T = withContext(Dispatchers.IO) {
        try { f() } catch (e: AccessException) { throw e }
        catch (e: Exception) { throw AccessException(AccessException.Kind.OTHER, "The approval list couldn't be read (${e.javaClass.simpleName}).") }
    }

    private fun answered(r: Answer) {
        val now = System.currentTimeMillis(); checked = now; seen = now
        val yes = r == Answer.OWNER || r == Answer.YES
        ok = if (yes) now else 0L; owner = r == Answer.OWNER
        save(r.name)
        stage = when (r) { Answer.OWNER, Answer.YES -> Stage.IN; Answer.WAITING -> Stage.WAITING; Answer.NO -> Stage.NO }
    }

    private fun prefs() = app.getSharedPreferences("access", Context.MODE_PRIVATE)

    /** Kept encrypted with a key that never leaves this phone, so it can't be copied to another phone or edited. */
    private fun save(answer: String) {
        val s = session ?: return
        runCatching {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
            val t = c.doFinal(Json.encodeToString(Saved.serializer(), Saved(s.uid, s.email, s.name, s.refresh, answer, ok, seen)).toByteArray())
            prefs().edit().putString("a", Base64.encodeToString(byteArrayOf(c.iv.size.toByte()) + c.iv + t, Base64.NO_WRAP)).apply()
        }
    }

    private fun load(): Saved? = runCatching {
        val b = Base64.decode(prefs().getString("a", null) ?: return null, Base64.NO_WRAP); val n = b[0].toInt()
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 1, n)) }
        Json.decodeFromString(Saved.serializer(), c.doFinal(b, 1 + n, b.size - 1 - n).decodeToString())
    }.getOrNull()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("amarudu.access", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("amarudu.access", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    /** Tells Google which app is asking (needed when the key is limited to this app). */
    private fun identity(ctx: Context): Map<String, String> = runCatching {
        val sig = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners.first().toByteArray()
        mapOf("X-Android-Package" to ctx.packageName, "X-Android-Cert" to MessageDigest.getInstance("SHA-1").digest(sig).joinToString("") { "%02X".format(it) })
    }.getOrDefault(emptyMap())
}
