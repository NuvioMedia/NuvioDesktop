"""Local-only Stremio-style catalog fixture. No external network or media."""
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from pathlib import Path
import json, os, re
from urllib.parse import urlsplit
HOST = "127.0.0.1"
PORT = int(os.environ.get("NUVIO_FIXTURE_PORT", "18491"))
BASE = f"http://{HOST}:{PORT}"
MEDIA = Path(__file__).with_name("test-720p.mp4")
ID = "frame-test:001"
META = {
    "id": ID, "type": "movie", "name": "Steam Frame Test Pattern",
    "description": "Original 12-second silent synthetic test pattern. No account required.",
    "releaseInfo": "2026", "runtime": "12 sec", "poster": BASE + "/poster.svg",
}
MANIFEST = {
    "id": "local.nuvio-frame-test", "version": "1.0.0", "name": "Frame Local Test",
    "description": "Offline synthetic media fixture", "resources": ["catalog", "meta", "stream"],
    "types": ["movie"], "idPrefixes": ["frame-test:"],
    "catalogs": [{"type": "movie", "id": "local-test", "name": "Frame Test"}],
    "behaviorHints": {"configurable": False, "configurationRequired": False},
}
class Handler(BaseHTTPRequestHandler):
    def respond(self, payload: bytes, mime: str, code=200, extra=None):
        self.send_response(code)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(payload)))
        self.send_header("Access-Control-Allow-Origin", "*")
        for key, val in (extra or {}).items(): self.send_header(key, str(val))
        self.end_headers()
        if self.command != "HEAD": self.wfile.write(payload)

    def dispatch(self):
        path = urlsplit(self.path).path
        mapping = {
            "/manifest.json": MANIFEST,
            "/catalog/movie/local-test.json": {"metas": [META]},
            f"/meta/movie/{ID}.json": {"meta": META},
            f"/stream/movie/{ID}.json": {"streams": [{"name": "Local fixture", "title":"720p H.264 (silent)", "url": BASE + "/test-720p.mp4"}]},
        }
        if path in mapping: return self.respond(json.dumps(mapping[path]).encode(), "application/json")
        if path == "/poster.svg":
            return self.respond(b'<svg xmlns="http://www.w3.org/2000/svg" width="300" height="450"><rect width="300" height="450" fill="#12151c"/><rect x="35" y="80" width="230" height="160" fill="#40d5cd"/><text x="150" y="300" font-size="30" text-anchor="middle" fill="white" font-family="sans-serif">FRAME TEST</text></svg>', "image/svg+xml")
        if path == "/test-720p.mp4":
            data = MEDIA.read_bytes()
            headers={"Accept-Ranges": "bytes"}
            m=re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
            if m:
                start=int(m[1]); end=min(int(m[2]) if m[2] else len(data)-1,len(data)-1)
                if start > end: return self.respond(b"", "video/mp4", 416, {"Content-Range": f"bytes */{len(data)}"})
                headers["Content-Range"]=f"bytes {start}-{end}/{len(data)}"
                return self.respond(data[start:end+1], "video/mp4", 206, headers)
            return self.respond(data, "video/mp4", extra=headers)
        self.respond(b"not found","text/plain",404)
    do_GET=dispatch
    do_HEAD=dispatch
    def do_OPTIONS(self):
        self.respond(b"", "text/plain", 204, {"Access-Control-Allow-Methods": "GET,HEAD,OPTIONS", "Access-Control-Allow-Headers":"Range,Content-Type"})
if __name__ == "__main__":
    ThreadingHTTPServer((HOST,PORT),Handler).serve_forever()
