package com.cineforge.app.access

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Where people sign in and where the list of people is kept (Firebase, filled in by the build). */
data class AccessConfig(
    val project: String,
    val key: String,
    val webClient: String,
    val login: String = "https://identitytoolkit.googleapis.com/v1",
    val token: String = "https://securetoken.googleapis.com/v1",
    val store: String = "https://firestore.googleapis.com/v1",
)

data class Person(val uid: String, val name: String, val email: String, val status: String, val asked: Long)

/** [refresh] keeps somebody signed in; [idToken] is good for about an hour. */
data class Session(val uid: String, val email: String, val name: String, val refresh: String, val idToken: String = "", val idUntil: Long = 0)

enum class Answer { OWNER, YES, WAITING, NO }

class AccessException(val kind: Kind, message: String) : Exception(message) {
    /** NETWORK: try later. SIGNED_OUT: the account has to sign in again. TOO_SOON: asked again within 10 minutes. */
    enum class Kind { NETWORK, SIGNED_OUT, TOO_SOON, OTHER }
}

/**
 * Sign-in and the approval list, over plain HTTPS (no Firebase library, so nothing native is added to the app).
 * What a person may read or write is decided by firebase/firestore.rules on the server, not here.
 */
class AccessApi(private val c: AccessConfig, private val headers: Map<String, String> = emptyMap(), private val now: () -> Long = System::currentTimeMillis) {
    private val docs = "projects/${c.project}/databases/(default)/documents"

    /** [google] is the ID token of the Google account that was picked. */
    fun signIn(google: String): Session {
        val body = buildJsonObject {
            put("postBody", "id_token=${enc(google)}&providerId=google.com")
            put("requestUri", "http://localhost"); put("returnSecureToken", true); put("returnIdpCredential", true)
        }
        val (code, o) = call("${c.login}/accounts:signInWithIdp?key=${enc(c.key)}", body.toString())
        if (code != 200) throw AccessException(AccessException.Kind.OTHER, "Sign-in was refused (${reason(o, code)}).")
        val email = o.str("email").orEmpty()
        return Session(
            uid = o.str("localId") ?: throw AccessException(AccessException.Kind.OTHER, "Sign-in gave no account."),
            email = email, name = (o.str("displayName") ?: "").ifBlank { email.substringBefore('@') }.take(80),
            refresh = o.str("refreshToken").orEmpty(), idToken = o.str("idToken").orEmpty(), idUntil = until(o.str("expiresIn")),
        )
    }

    /** The same session with an [Session.idToken] that is still good. */
    fun fresh(s: Session): Session {
        if (s.idToken.isNotEmpty() && now() in (s.idUntil - 3_600_000L)..(s.idUntil - 120_000L)) return s
        val (code, o) = call("${c.token}/token?key=${enc(c.key)}", "grant_type=refresh_token&refresh_token=${enc(s.refresh)}", form = true)
        if (code == 400 || code == 401) throw AccessException(AccessException.Kind.SIGNED_OUT, "Please sign in again (${reason(o, code)}).")
        if (code != 200) throw AccessException(AccessException.Kind.OTHER, "The sign-in could not be checked (${reason(o, code)}).")
        return s.copy(refresh = o.str("refresh_token") ?: s.refresh, idToken = o.str("id_token").orEmpty(), idUntil = until(o.str("expires_in")))
    }

    /** What the owner has decided about this account; somebody new is put on the list as waiting. */
    fun check(s: Session): Answer {
        // The rules let only the owner look at this page (there is nothing on it, so "not found" means "you are the owner").
        val (own, _) = call("${c.store}/$docs/owner/check", null, s)
        if (own == 200 || own == 404) return Answer.OWNER
        val (code, o) = call("${c.store}/$docs/people/${s.uid}", null, s)
        return when (code) {
            200 -> answer(o)
            404 -> { ask(s, first = true); Answer.WAITING }
            else -> throw refused(code, o)
        }
    }

    /** Puts this account on the list, or asks again after a no. */
    fun ask(s: Session, first: Boolean = false) {
        val (code, o) = commit(s) {
            putJsonObject("update") {
                put("name", "$docs/people/${s.uid}")
                putJsonObject("fields") {
                    text("status", "waiting")
                    if (first) { text("email", s.email); text("name", s.name) }
                }
            }
            if (!first) putJsonObject("updateMask") { putJsonArray("fieldPaths") { add("status") } }
            putJsonArray("updateTransforms") { add(buildJsonObject { put("fieldPath", "asked"); put("setToServerValue", "REQUEST_TIME") }) }
            putJsonObject("currentDocument") { put("exists", !first) }
        }
        if (code == 403 && !first) throw AccessException(AccessException.Kind.TOO_SOON, "You can ask again in 10 minutes.")
        if (code != 200) throw refused(code, o)
    }

    /** Everybody on the list, newest request first (owner only). */
    fun people(s: Session): List<Person> {
        val all = ArrayList<Person>(); var page = ""
        while (true) {
            val (code, o) = call("${c.store}/$docs/people?pageSize=300" + if (page.isEmpty()) "" else "&pageToken=${enc(page)}", null, s)
            if (code != 200) throw refused(code, o)
            (o["documents"] as? JsonArray)?.forEach { d ->
                val doc = d.jsonObject; val f = doc["fields"]?.jsonObject ?: return@forEach
                all += Person(
                    uid = doc.str("name").orEmpty().substringAfterLast('/'),
                    name = f.value("name", "stringValue").orEmpty(), email = f.value("email", "stringValue").orEmpty(),
                    status = f.value("status", "stringValue").orEmpty(),
                    asked = runCatching { java.time.Instant.parse(f.value("asked", "timestampValue")!!).toEpochMilli() }.getOrDefault(0L),
                )
            }
            page = o.str("nextPageToken").orEmpty()
            if (page.isEmpty()) return all.sortedByDescending { it.asked }
        }
    }

    /** Approve ([yes]) or decline / remove (owner only). */
    fun decide(s: Session, uid: String, yes: Boolean) {
        val (code, o) = commit(s) {
            putJsonObject("update") { put("name", "$docs/people/$uid"); putJsonObject("fields") { text("status", if (yes) "yes" else "no") } }
            putJsonObject("updateMask") { putJsonArray("fieldPaths") { add("status") } }
            putJsonObject("currentDocument") { put("exists", true) }
        }
        if (code != 200) throw refused(code, o)
    }

    /** The version the owner has shared; null when there is none or this account may not see it. */
    fun update(s: Session): Update? {
        val (code, o) = call("${c.store}/$docs/app/update", null, s)
        if (code == 404 || code == 403) return null
        if (code != 200) throw refused(code, o)
        val f = o["fields"] as? JsonObject ?: return null
        fun t(k: String) = f.value(k, "stringValue").orEmpty()
        fun n(k: String) = f.value(k, "integerValue")?.toLongOrNull() ?: 0L
        return Update(n("code").toInt(), t("name"), t("notes"), t("url"), n("size"), t("sha256"))
    }

    /** Shares [u] with everybody who is approved, or stops sharing (owner only). */
    fun share(s: Session, u: Update?) {
        val (code, o) = commit(s) {
            if (u == null) put("delete", "$docs/app/update")
            else putJsonObject("update") {
                put("name", "$docs/app/update")
                putJsonObject("fields") {
                    text("name", u.name); text("notes", u.notes); text("url", u.url); text("sha256", u.sha256)
                    putJsonObject("code") { put("integerValue", u.code.toString()) }; putJsonObject("size") { put("integerValue", u.size.toString()) }
                }
            }
        }
        if (code == 403) throw AccessException(AccessException.Kind.OTHER, "Firebase refused. Paste the new rules there first, then tap again.")
        if (code != 200) throw refused(code, o)
    }

    private fun commit(s: Session, write: JsonObjectBuilder.() -> Unit) =
        call("${c.store}/$docs:commit", buildJsonObject { put("writes", buildJsonArray { add(buildJsonObject(write)) }) }.toString(), s)

    private fun answer(o: JsonObject) = when (o["fields"]?.jsonObject?.value("status", "stringValue")) { "yes" -> Answer.YES; "no" -> Answer.NO; else -> Answer.WAITING }

    private fun refused(code: Int, o: JsonObject) = when (code) {
        401 -> AccessException(AccessException.Kind.SIGNED_OUT, "Please sign in again.")
        403 -> AccessException(AccessException.Kind.OTHER, "The approval list isn't ready yet. The owner has to finish the setup.")
        429, in 500..599 -> AccessException(AccessException.Kind.NETWORK, "The approval list is busy. Try again in a minute.")
        else -> AccessException(AccessException.Kind.OTHER, "The approval list didn't answer (${reason(o, code)}).")
    }

    private fun call(url: String, body: String?, s: Session? = null, form: Boolean = false): Pair<Int, JsonObject> {
        try {
            val h = URL(url).openConnection() as HttpURLConnection
            try {
                h.connectTimeout = 12_000; h.readTimeout = 15_000; h.useCaches = false
                headers.forEach { (k, v) -> h.setRequestProperty(k, v) }
                if (s != null) h.setRequestProperty("Authorization", "Bearer ${s.idToken}")
                if (body != null) {
                    h.requestMethod = "POST"; h.doOutput = true
                    h.setRequestProperty("Content-Type", if (form) "application/x-www-form-urlencoded" else "application/json")
                    h.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = h.responseCode
                val text = (if (code < 400) h.inputStream else h.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
                return code to (runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap()))
            } finally { h.disconnect() }
        } catch (e: IOException) {
            throw AccessException(AccessException.Kind.NETWORK, "No internet connection.")
        }
    }

    private fun until(seconds: String?) = now() + (seconds?.toLongOrNull() ?: 3600L) * 1000L
    private fun enc(t: String) = URLEncoder.encode(t, "UTF-8")
    private fun reason(o: JsonObject, code: Int) = runCatching { (o["error"] as? JsonObject)?.str("message") }.getOrNull()?.take(120) ?: "error $code"
    private fun JsonObject.str(k: String) = runCatching { this[k]?.jsonPrimitive?.contentOrNull }.getOrNull()
    private fun JsonObject.value(k: String, type: String) = (this[k] as? JsonObject)?.str(type)
    private fun JsonObjectBuilder.text(k: String, v: String) = putJsonObject(k) { put("stringValue", v) }
}

/** May the app open without asking the server? [ok] = last time the server said yes, [seen] = latest time the app has seen. */
object Offline {
    const val DAYS = 7
    private const val HOUR = 3_600_000L
    fun open(ok: Long, seen: Long, now: Long): Boolean =
        ok > 0 && now >= seen - 2 * HOUR && now >= ok - 2 * HOUR && now - ok <= DAYS * 24 * HOUR   // (a clock turned back doesn't count)
}
