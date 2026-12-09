"""Gradio queue protocol (join + SSE data stream) exactly as the Kotlin client will implement it."""
import json, os, random, string, time, urllib.request
os.makedirs("out", exist_ok=True)

def fn_index(sub, api):
    cfg = json.load(urllib.request.urlopen(f"https://{sub}.hf.space/config", timeout=60))
    for i, d in enumerate(cfg["dependencies"]):
        if d.get("api_name") == api:
            return d.get("id", i), cfg.get("protocol"), cfg.get("version")
    raise RuntimeError("no endpoint " + api)

def predict(sub, api, data, token=None):
    fi, proto, ver = fn_index(sub, api)
    session = "".join(random.choices(string.ascii_lowercase + string.digits, k=11))
    hdr = {"Content-Type": "application/json"}
    if token:
        hdr["Authorization"] = "Bearer " + token
    body = {"data": data, "event_data": None, "fn_index": fi, "trigger_id": None, "session_hash": session}
    req = urllib.request.Request(f"https://{sub}.hf.space/gradio_api/queue/join", json.dumps(body).encode(), hdr)
    join = json.load(urllib.request.urlopen(req, timeout=60))
    msgs = []
    t0 = time.time()
    r = urllib.request.urlopen(urllib.request.Request(
        f"https://{sub}.hf.space/gradio_api/queue/data?session_hash={session}", headers=hdr), timeout=900)
    result = None
    for raw in r:
        line = raw.decode().strip()
        if not line.startswith("data:"):
            continue
        m = json.loads(line[5:])
        msgs.append({k: m.get(k) for k in ("msg", "rank", "queue_size", "rank_eta", "success")})
        if m.get("msg") == "process_completed":
            result = m
            break
    return {"fn_index": fi, "protocol": proto, "version": ver, "join": join, "msgs": msgs[:20],
            "seconds": round(time.time() - t0, 1), "success": result and result.get("success"),
            "output": json.dumps(result.get("output") if result else None)[:1500]}

rep = {}
rep["sa3_sfx"] = predict("stabilityai-stable-audio-3", "infer",
                         ["small-sfx", "heavy wooden door slowly creaking open, old house, close perspective", 5, 8, 1.0, "pingpong", 0])
print(json.dumps(rep["sa3_sfx"])[:2500], flush=True)
rep["ace_quota"] = predict("ace-music-ace-step-v1-5", "handle_create_sample_wrapper",
                           ["emotional cinematic piano", True, "unknown", 0.85, 0, 0.9, False])
print(json.dumps(rep["ace_quota"])[:2500], flush=True)
json.dump(rep, open("out/report_queue.json", "w"), indent=1)
