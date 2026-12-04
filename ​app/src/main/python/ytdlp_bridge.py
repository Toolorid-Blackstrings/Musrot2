import json
import os
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse
import yt_dlp

FFMPEG_PATH = os.environ.get("FFMPEG_PATH", "")

class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        parsed = urlparse(self.path)
        params = parse_qs(parsed.query)

        if parsed.path == "/health":
            self._send(200, {"ok": True, "ffmpeg": FFMPEG_PATH})
            return

        if parsed.path == "/flat":
            q = params.get("q", [""])[0]
            if not q:
                self._send(400, {"ok": False, "error": "Missing q"})
                return
            try:
                opts = {
                    "quiet": True,
                    "no_warnings": True,
                    "extract_flat": True,
                    "skip_download": True,
                }
                with yt_dlp.YoutubeDL(opts) as ydl:
                    info = ydl.extract_info(q, download=False)
                entries = info.get("entries") if isinstance(info, dict) and "entries" in info else [info]
                self._send(200, {"ok": True, "entries": entries or []})
            except Exception as e:
                self._send(500, {"ok": False, "error": str(e)})
            return

        if parsed.path == "/audio":
            vid = params.get("id", [""])[0]
            if not vid:
                self._send(400, {"ok": False, "error": "Missing id"})
                return
            try:
                opts = {
                    "quiet": True,
                    "no_warnings": True,
                    "format": "251/140/bestaudio/best",
                }
                with yt_dlp.YoutubeDL(opts) as ydl:
                    info = ydl.extract_info(f"https://www.youtube.com/watch?v={vid}", download=False)
                self._send(200, {"ok": True, "audioUrl": info.get("url", "")})
            except Exception as e:
                self._send(500, {"ok": False, "error": str(e)})
            return

        if parsed.path == "/mp3":
            vid = params.get("id", [""])[0]
            out_base = params.get("out", [""])[0]
            if not vid or not out_base:
                self._send(400, {"ok": False, "error": "Missing id or out"})
                return
            try:
                os.makedirs(os.path.dirname(out_base), exist_ok=True)
                opts = {
                    "quiet": True,
                    "no_warnings": True,
                    "format": "bestaudio/best",
                    "outtmpl": out_base,
                    "ffmpeg_location": FFMPEG_PATH,
                    "postprocessors": [{
                        "key": "FFmpegExtractAudio",
                        "preferredcodec": "mp3",
                        "preferredquality": "192",
                    }],
                }
                with yt_dlp.YoutubeDL(opts) as ydl:
                    ydl.download([f"https://www.youtube.com/watch?v={vid}"])
                self._send(200, {"ok": True, "file": out_base + ".mp3"})
            except Exception as e:
                self._send(500, {"ok": False, "error": str(e)})
            return

        self._send(404, {"ok": False, "error": "Not found"})

    def _send(self, code, data):
        body = json.dumps(data).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format, *args):
        pass

def start_bridge(port=8999, ffmpeg_path=""):
    global FFMPEG_PATH
    FFMPEG_PATH = ffmpeg_path
    server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    t = threading.Thread(target=server.serve_forever, daemon=True)
    t.start()
