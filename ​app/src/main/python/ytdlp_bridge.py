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

        if parsed.path == "/info":
            url = params.get("url", [""])[0]
            if not url:
                self._send(400, {"error": "Missing url"})
                return
            try:
                opts = {"quiet": True, "no_warnings": True, "skip_download": True}
                if FFMPEG_PATH:
                    opts["ffmpeg_location"] = os.path.dirname(FFMPEG_PATH)
                with yt_dlp.YoutubeDL(opts) as ydl:
                    info = ydl.extract_info(url, download=False)
                self._send(200, {
                    "id": info.get("id"),
                    "title": info.get("title"),
                    "url": info.get("url"),
                    "duration": info.get("duration"),
                    "thumbnail": info.get("thumbnail"),
                })
            except Exception as e:
                self._send(500, {"error": str(e)})
            return

        if parsed.path == "/download":
            url = params.get("url", [""])[0]
            out_dir = params.get("dir", ["/tmp"])[0]
            fmt = params.get("format", ["bestaudio/best"])[0]
            if not url:
                self._send(400, {"error": "Missing url"})
                return
            try:
                os.makedirs(out_dir, exist_ok=True)
                opts = {
                    "quiet": True,
                    "no_warnings": True,
                    "format": fmt,
                    "outtmpl": os.path.join(out_dir, "%(id)s.%(ext)s"),
                }
                if FFMPEG_PATH:
                    opts["ffmpeg_location"] = FFMPEG_PATH
                with yt_dlp.YoutubeDL(opts) as ydl:
                    info = ydl.extract_info(url, download=True)
                    filepath = ydl.prepare_filename(info)
                self._send(200, {"ok": True, "file": filepath, "title": info.get("title")})
            except Exception as e:
                self._send(500, {"error": str(e)})
            return

        self._send(404, {"error": "Not found"})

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
