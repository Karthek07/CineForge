"""Checks the login's Firebase values before an app is built with them, so a wrong setup never reaches a phone.
The values come from the GitHub secret FIREBASE_CONFIG; nothing of them is printed."""
import json, os, sys, urllib.error, urllib.request

SHA1 = "81a31ac36f4c6f380ff7e22f73a97c88ec040e6b"  # of the app's signing key (public, it is inside every APK)
PKG = "com.cineforge.app"
bad = []
def fail(t): bad.append(t); print("::error::" + t)
def call(url, body=None):
    q = urllib.request.Request(url, data=None if body is None else json.dumps(body).encode(), headers={"Content-Type": "application/json", "X-Android-Package": PKG, "X-Android-Cert": SHA1.upper()})
    try:
        with urllib.request.urlopen(q, timeout=30) as r: return r.status, json.loads(r.read() or b"{}")
    except urllib.error.HTTPError as e:
        try: return e.code, json.loads(e.read())
        except Exception: return e.code, {}

t = os.environ.get("AMARUDU_FIREBASE", "").strip()
if not t and os.environ.get("NO_LOGIN") == "true": print("::warning::Rescue build WITHOUT the login."); sys.exit(0)
if not t: fail("The secret FIREBASE_CONFIG is missing: the app would have no login."); sys.exit(1)
try: j = json.loads(t)
except ValueError as e: fail(f"FIREBASE_CONFIG is not the whole text of google-services.json (broken at character {e.pos} of {len(t)})."); sys.exit(1)
apps = [c for c in j.get("client", []) if c.get("client_info", {}).get("android_client_info", {}).get("package_name") == PKG]
if not apps: fail(f"google-services.json has no app called {PKG}: check the package name in Firebase."); sys.exit(1)
o = apps[0].get("oauth_client") or []
if not any(c.get("client_type") == 1 and c.get("android_info", {}).get("certificate_hash", "").lower() == SHA1 for c in o):
    fail("The SHA-1 fingerprint is missing in Firebase (Project settings, Your apps). Add it and download the file again.")
o = o + (apps[0].get("services", {}).get("appinvite_service", {}).get("other_platform_oauth_client") or [])
if not any(c.get("client_type") == 3 for c in o): fail("Google login was not on yet when the file was downloaded. Turn it on in Firebase and download the file again.")
project, key = j["project_info"]["project_id"], apps[0]["api_key"][0]["current_key"]

code, r = call(f"https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key={key}", {"postBody": "id_token=x&providerId=google.com", "requestUri": "http://localhost", "returnSecureToken": True})
m = r.get("error", {}).get("message", "")
print("sign-in service:", code, m.split(":")[0][:60])
if "CONFIGURATION_NOT_FOUND" in m or "OPERATION_NOT_ALLOWED" in m: fail("Google login is not turned on in Firebase (Authentication, Sign-in method).")
elif "INVALID_IDP_RESPONSE" not in m: fail(f"Firebase's sign-in answered in an unexpected way: {code} {m[:120]}")

code, r = call(f"https://firestore.googleapis.com/v1/projects/{project}/databases/(default)/documents/people/check")
msg = r.get("error", {}).get("message", "")
print("approval list:", code, r.get("error", {}).get("status", ""), "-", msg.replace(project, "PROJECT")[:200])
if code == 403 and "insufficient permissions" not in msg.lower(): fail("Firestore is not switched on for this project: " + msg.replace(project, "PROJECT")[:160])
if code in (200, 404) and "database" not in r.get("error", {}).get("message", "").lower(): fail("The approval list is open to everybody: publish the rules in Firestore (Rules).")
elif code == 404: fail("There is no Firestore database yet (Databases & Storage, Firestore, Create database).")
elif code != 403: fail(f"Firestore answered in an unexpected way: {code} {r.get('error', {}).get('message', '')[:160]}")
sys.exit(1 if bad else 0)
