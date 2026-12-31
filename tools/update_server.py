"""Serves the update test's files the way GitHub does (ETag, ranges), and breaks the first download off in the middle."""
import http.server, os, sys

ROOT, cut = sys.argv[1], [True]

class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        p = os.path.join(ROOT, os.path.basename(self.path))
        if not os.path.isfile(p): self.send_error(404); return
        size = os.path.getsize(p); tag = f'"{size}-{int(os.path.getmtime(p))}"'
        r = self.headers.get("Range"); start = int(r.split("=")[1].split("-")[0]) if r else 0
        self.send_response(206 if r else 200); self.send_header("ETag", tag); self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(size - start)); self.send_header("Content-Type", "application/octet-stream")
        if r: self.send_header("Content-Range", f"bytes {start}-{size - 1}/{size}")
        self.end_headers(); print("GET", self.path, "from", start, flush=True)
        with open(p, "rb") as f:
            f.seek(start); done = start
            while b := f.read(1 << 20):
                if cut[0] and p.endswith(".apk") and done > size * 0.4: cut[0] = False; print("CUT at", done, flush=True); self.connection.close(); return
                self.wfile.write(b); done += len(b)
    def log_message(self, *a): pass

http.server.ThreadingHTTPServer(("0.0.0.0", 8000), H).serve_forever()
