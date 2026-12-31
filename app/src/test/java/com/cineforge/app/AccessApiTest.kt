package com.cineforge.app

import com.cineforge.app.access.AccessApi
import com.cineforge.app.access.AccessConfig
import com.cineforge.app.access.AccessException
import com.cineforge.app.access.AccessException.Kind
import com.cineforge.app.access.Answer
import com.cineforge.app.access.Offline
import com.cineforge.app.access.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/** The approval list and its rules, against Google's own Firebase test server (started by .github/workflows/access.yml). */
class AccessApiTest {
    private val host = System.getenv("FIREBASE_TEST") ?: ""
    private val project = "demo-amarudu"
    private val api = AccessApi(AccessConfig(project, "test", "", "http://$host:9099/identitytoolkit.googleapis.com/v1", "http://$host:9099/securetoken.googleapis.com/v1", "http://$host:8080/v1"))
    private val docs = "http://$host:8080/v1/projects/$project/databases/(default)/documents"
    private fun google(id: String, email: String, name: String = "", ok: Boolean = true) = """{"sub":"$id","email":"$email","email_verified":$ok,"name":"$name"}"""
    private fun fails(kind: Kind, f: () -> Unit) { val e = runCatching(f).exceptionOrNull(); assertTrue("$e", e is AccessException); assertEquals(e!!.message, kind, (e as AccessException).kind) }
    private fun raw(method: String, url: String, body: String?, s: Session?): Int {
        val h = URL(url).openConnection() as HttpURLConnection
        h.requestMethod = method; if (s != null) h.setRequestProperty("Authorization", "Bearer ${s.idToken}")
        if (body != null) { h.doOutput = true; h.setRequestProperty("Content-Type", "application/json"); h.outputStream.use { it.write(body.toByteArray()) } }
        return h.responseCode
    }
    private fun write(s: Session?, uid: String, fields: String, mask: String = "") = raw("POST", "$docs:commit", """{"writes":[{"update":{"name":"projects/$project/databases/(default)/documents/people/$uid","fields":{$fields}}$mask}]}""", s)

    @Test fun wholeWay() {
        assumeTrue(host.isNotEmpty())
        val own = api.signIn(google("own1", "Owner@Example.com", "Karthek"))
        assertEquals(Answer.OWNER, api.check(own))
        val ravi = api.signIn(google("ravi1", "ravi@example.com", "Ravi")); val anu = api.signIn(google("anu1", "anu@example.com"))
        assertEquals("anu", anu.name)
        assertEquals(Answer.WAITING, api.check(ravi)); assertEquals(Answer.WAITING, api.check(ravi)); assertEquals(Answer.WAITING, api.check(anu))
        val list = api.people(own)
        assertEquals(setOf("Ravi", "anu"), list.map { it.name }.toSet()); assertTrue(list.all { it.status == "waiting" && it.asked > 0 })
        assertEquals("anu", list.first().name)   // newest first
        api.decide(own, ravi.uid, true); api.decide(own, anu.uid, false)
        assertEquals(Answer.YES, api.check(ravi)); assertEquals(Answer.NO, api.check(anu))
        // Signed in again on another phone: the same answer. After an hour the sign-in renews itself.
        assertEquals(Answer.YES, api.check(api.signIn(google("ravi1", "ravi@example.com", "Ravi"))))
        assertEquals(Answer.YES, api.check(api.fresh(ravi.copy(idToken = "", idUntil = 0))))
        api.decide(own, ravi.uid, false); assertEquals(Answer.NO, api.check(ravi))
        fails(Kind.TOO_SOON) { api.ask(ravi) }
        fails(Kind.SIGNED_OUT) { api.fresh(ravi.copy(idToken = "", refresh = "nonsense")) }
    }

    @Test fun nobodyGetsAround() {
        assumeTrue(host.isNotEmpty())
        val x = api.signIn(google("x1", "x@example.com", "X")); val y = api.signIn(google("y1", "y@example.com", "Y"))
        val st = { v: String -> "\"status\":{\"stringValue\":\"$v\"}" }; val mask = ""","updateMask":{"fieldPaths":["status"]}"""
        val full = { v: String, mail: String -> st(v) + ""","email":{"stringValue":"$mail"},"name":{"stringValue":"X"},"asked":{"timestampValue":"2020-01-01T00:00:00Z"}""" }
        // Not on the list yet: cannot add itself as approved, with another address, with an old date, or for somebody else.
        assertEquals(403, write(x, x.uid, full("yes", "x@example.com"))); assertEquals(403, write(x, x.uid, full("waiting", "owner@example.com")))
        assertEquals(403, write(x, x.uid, full("waiting", "x@example.com"))); assertEquals(403, write(x, y.uid, full("waiting", "y@example.com")))
        assertEquals(Answer.WAITING, api.check(x)); assertEquals(Answer.WAITING, api.check(y))
        assertEquals(403, write(x, x.uid, st("yes"), mask)); assertEquals(403, write(x, y.uid, st("yes"), mask)); assertEquals(403, write(null, x.uid, st("yes"), mask))
        assertEquals(403, raw("DELETE", "$docs/people/${x.uid}", null, x))
        assertEquals(403, raw("GET", "$docs/people/${y.uid}", null, x)); assertEquals(403, raw("GET", "$docs/people", null, x))
        assertEquals(403, raw("GET", "$docs/people/${x.uid}", null, null)); assertEquals(403, raw("GET", "$docs/owner/check", null, x))
        assertEquals(403, raw("GET", "$docs/anything/else", null, x))
        fails(Kind.OTHER) { api.people(x) }; fails(Kind.OTHER) { api.decide(x, x.uid, true) }
        // The owner's address without Google's confirmation is not the owner.
        assertEquals(403, raw("POST", "$docs:commit", """{"writes":[{"update":{"name":"projects/$project/databases/(default)/documents/owner/check","fields":{${st("x")}}}}]}""", x))
        assertEquals(Answer.WAITING, api.check(x))
    }

    @Test fun sharedVersion() {
        assumeTrue(host.isNotEmpty())
        val own = api.signIn(google("own1", "Owner@Example.com", "Karthek")); val p = api.signIn(google("p1", "p@example.com", "P")); val q = api.signIn(google("q1", "q@example.com", "Q"))
        val u = com.cineforge.app.access.Update(130, "9.20.0", "Line one\nand \"two\"", "https://github.com/x/y.apk", 253_085_879L, "ab12")
        api.share(own, null); assertEquals(null, api.update(own))
        api.check(p); api.check(q); api.share(own, u); assertEquals(u, api.update(own))
        assertEquals("waiting: sees nothing", null, api.update(p)); assertEquals(403, raw("GET", "$docs/app/update", null, p)); assertEquals(403, raw("GET", "$docs/app/update", null, null))
        val never = api.signIn(google("n1", "n@example.com", "N")); assertEquals(403, raw("GET", "$docs/app/update", null, never))
        api.decide(own, p.uid, true); assertEquals(u, api.update(p)); assertEquals(403, raw("GET", "$docs/app", null, p))
        fails(Kind.OTHER) { api.share(p, u.copy(url = "https://bad")) }; fails(Kind.OTHER) { api.share(p, null) }; fails(Kind.OTHER) { api.share(q, u) }
        api.decide(own, p.uid, false); assertEquals("removed: sees nothing", null, api.update(p))
        api.share(own, null); assertEquals(null, api.update(own))
    }

    @Test fun noInternet() {
        val dead = AccessApi(AccessConfig("p", "k", "", "http://127.0.0.1:9", "http://127.0.0.1:9", "http://127.0.0.1:9"))
        fails(Kind.NETWORK) { dead.signIn("x") }; fails(Kind.NETWORK) { dead.fresh(Session("u", "e", "n", "r")) }
        fails(Kind.NETWORK) { dead.check(Session("u", "e", "n", "r", "t", Long.MAX_VALUE)) }
    }

    @Test fun sevenDays() {
        val d = 24 * 3_600_000L; val ok = 100 * d
        assertTrue(Offline.open(ok, ok, ok + 1)); assertTrue(Offline.open(ok, ok + 6 * d, ok + 7 * d - 1)); assertFalse(Offline.open(ok, ok, ok + 7 * d + 1))
        assertFalse(Offline.open(ok, ok + 6 * d, ok + 3 * d)); assertFalse(Offline.open(ok, ok, ok - d)); assertFalse(Offline.open(0, 0, 5))
    }
}
