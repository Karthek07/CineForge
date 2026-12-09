import json, os, sys, time, traceback
sys.path.insert(0, os.path.dirname(__file__))
from probe_gen import call, download
os.makedirs("out", exist_ok=True)
rep = {}
SUB = "ace-music-ace-step-v1-5"
try:
    r = call(SUB, "handle_create_sample_wrapper", ["emotional cinematic piano and strings for a film scene", True, "unknown", 0.85, 0, 0.9, False])
    rep["create_sample"] = r
except Exception as e:
    rep["create_sample"] = {"exception": repr(e)}
print("create_sample", json.dumps(rep["create_sample"])[:2000], flush=True)

base = ["acestep-v15-turbo", "custom", "", "unknown",
        "emotional cinematic underscore, solo piano with warm string ensemble, slow tempo, film score",
        "[Instrumental]", 0, "", "", "unknown", 8, 7.0, True, "-1", None, 40, 2, None, "", 0.0, -1,
        "Fill the audio semantic mask based on the given conditions:", 1.0, "text2music", False, 0.0, 1.0, 3.0,
        "ode", "", "mp3", 0.85, True, 2.0, 0, 0.9, "NO USER INPUT", True, True, True, False, True, False, False,
        0.5, 8, "fx", [], False]
try:
    r = call(SUB, "generation_wrapper", base, timeout=900)
    r["file"] = download(r, "ace_song.mp3") if r["event"] == "complete" else None
    rep["gen_raw"] = r
except Exception as e:
    rep["gen_raw"] = {"exception": repr(e)}
print("gen_raw", json.dumps(rep["gen_raw"])[:2000], flush=True)

try:
    from gradio_client import Client
    c = Client("ACE-Music/Ace-Step-v1.5")
    t0 = time.time()
    res = c.predict(*base, api_name="/generation_wrapper")
    rep["gen_client"] = {"ok": True, "seconds": round(time.time() - t0, 1), "res": str(res)[:2000]}
except Exception as e:
    rep["gen_client"] = {"exception": repr(e)[:3000], "tb": traceback.format_exc()[-1500:]}
print("gen_client", json.dumps(rep["gen_client"])[:3000], flush=True)
json.dump(rep, open("out/report_ace.json", "w"), indent=1)
