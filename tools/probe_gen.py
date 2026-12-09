"""Calls free Hugging Face Spaces exactly like the app will (raw Gradio HTTP API)."""
import json, sys, time, urllib.request, os

def call(sub, api, data, timeout=600):
    base = f"https://{sub}.hf.space/gradio_api"
    req = urllib.request.Request(f"{base}/call/{api}", data=json.dumps({"data": data}).encode(),
                                 headers={"Content-Type": "application/json"})
    t0 = time.time()
    ev = json.load(urllib.request.urlopen(req, timeout=60))["event_id"]
    out = {"event": None, "data": None}
    with urllib.request.urlopen(f"{base}/call/{api}/{ev}", timeout=timeout) as r:
        event = None
        for raw in r:
            line = raw.decode().rstrip("\n")
            if line.startswith("event:"):
                event = line[6:].strip()
            elif line.startswith("data:"):
                payload = line[5:].strip()
                if event in ("complete", "error"):
                    out = {"event": event, "data": payload[:4000]}
                    break
    out["seconds"] = round(time.time() - t0, 1)
    return out

def download(result, name):
    try:
        arr = json.loads(result["data"])
        f = next(x for x in arr if isinstance(x, dict) and x.get("url"))
        urllib.request.urlretrieve(f["url"], f"out/{name}")
        return os.path.getsize(f"out/{name}")
    except Exception as e:
        return f"no file: {e}"

os.makedirs("out", exist_ok=True)
report = {}
tests = {
    "sfx_small": ("stabilityai-stable-audio-3", "infer",
                  ["small-sfx", "glass window shattering on concrete floor, close perspective, high detail", 6, 8, 1.0, "pingpong", 0]),
    "music_medium": ("stabilityai-stable-audio-3", "infer",
                     ["medium", "epic cinematic orchestral trailer music, taiko drums, low brass, rising strings, 100 BPM, Hollywood score", 30, 8, 1.0, "pingpong", 0]),
}
for name, (sub, api, data) in tests.items():
    try:
        r = call(sub, api, data)
        r["file"] = download(r, name + ".wav") if r["event"] == "complete" else None
    except Exception as e:
        r = {"exception": repr(e)}
    report[name] = r
    print(name, json.dumps(r)[:800], flush=True)

# ACE-Step 1.5: custom text2music, instrumental
ace = ["acestep-v15-xl-turbo", "custom", "", "unknown",
       "emotional cinematic underscore, solo piano with warm string ensemble, slow tempo, film score, instrumental",
       "[Instrumental]", 0, "", "", "unknown", 8, 7.0, True, "-1", None, 40, 1, None, "", 0.0, -1,
       "Fill the audio semantic mask based on the given conditions:", 1.0, "text2music", False, 0.0, 1.0, 3.0,
       "ode", "", "mp3", 0.85, True, 2.0, 0, 0.9, "NO USER INPUT", True, True, True, False, True, False, False,
       0.5, 8, None, [], False]
try:
    r = call("ace-music-ace-step-v1-5", "generation_wrapper", ace, timeout=900)
    r["file"] = download(r, "ace_song.mp3") if r["event"] == "complete" else None
except Exception as e:
    r = {"exception": repr(e)}
report["ace_song"] = r
print("ace_song", json.dumps(r)[:1500])
json.dump(report, open("out/report.json", "w"), indent=1)
