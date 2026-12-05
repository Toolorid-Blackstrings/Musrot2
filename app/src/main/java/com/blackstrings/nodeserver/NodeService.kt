package com.blackstrings.nodeserver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.io.FileOutputStream
import kotlin.system.exitProcess

class NodeService : Service() {

    companion object {
        @Volatile
        var isRunning = false
        private var libsLoaded = false

        private const val YTDLP_BRIDGE_PY = """
import glob
import json
import os
import subprocess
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
                opts = {"quiet": True, "no_warnings": True, "extract_flat": True, "skip_download": True}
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
                opts = {"quiet": True, "no_warnings": True, "format": "251/140/bestaudio/best"}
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
                tmp_tmpl = out_base + ".raw.%(ext)s"
                opts = {
                    "quiet": True,
                    "no_warnings": True,
                    "format": "bestaudio/best",
                    "outtmpl": tmp_tmpl,
                }
                with yt_dlp.YoutubeDL(opts) as ydl:
                    ydl.download([f"https://www.youtube.com/watch?v={vid}"])
                matches = glob.glob(out_base + ".raw.*")
                if not matches:
                    self._send(500, {"ok": False, "error": "Raw audio not downloaded"})
                    return
                raw_file = matches[0]
                mp3_file = out_base + ".mp3"
                subprocess.run(
                    [FFMPEG_PATH, "-y", "-i", raw_file, "-vn", "-ab", "192k", mp3_file],
                    check=True,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                )
                try:
                    os.remove(raw_file)
                except Exception:
                    pass
                self._send(200, {"ok": True, "file": mp3_file})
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
"""
    }

    private var wakeLock: PowerManager.WakeLock? = null

    private external fun setEnvVar(key: String, value: String)
    private external fun startNodeWithArguments(arguments: Array<String>): Int

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        acquireWakeLock()

        if (!isRunning) {
            isRunning = true

            Thread {
                try {
                    if (!libsLoaded) {
                        System.loadLibrary("native-lib")
                        System.loadLibrary("node")
                        libsLoaded = true
                    }

                    val nativeDir = applicationInfo.nativeLibraryDir
                    val ffmpegPath = "$nativeDir/libffmpeg_bin.so"
                    val ffprobePath = "$nativeDir/libffprobe_bin.so"

                    val nodeDir = File(filesDir, "nodejs-project")
                    val wwwDir = File(filesDir, "www")

                    // Refresh bundled assets whenever a new APK is installed (preserves OTA updates in between)
                    val prefs = getSharedPreferences("ota_prefs", MODE_PRIVATE)
                    val apkTime = packageManager.getPackageInfo(packageName, 0).lastUpdateTime
                    if (prefs.getLong("apk_time", 0L) != apkTime ||
                        !File(nodeDir, "ult.js").exists() ||
                        !File(wwwDir, "index.html").exists()
                    ) {
                        copyAssetFolder("nodejs-project", nodeDir)
                        copyAssetFolder("www", wwwDir)
                        prefs.edit().putLong("apk_time", apkTime).apply()
                    }

                    // Silent background OTA check for next launch
                    OtaUpdater.checkAndStageInBackground(applicationContext)

                    try {
                        if (!Python.isStarted()) {
                            Python.start(AndroidPlatform(this))
                        }
                        File(filesDir, "ytdlp_bridge.py").writeText(YTDLP_BRIDGE_PY)
                        val py = Python.getInstance()
                        py.getModule("sys")["path"]?.callAttr("insert", 0, filesDir.absolutePath)
                        py.getModule("ytdlp_bridge").callAttr("start_bridge", 8999, ffmpegPath)
                    } catch (_: Throwable) {}

                    setEnvVar("FFMPEG_PATH", ffmpegPath)
                    setEnvVar("FFPROBE_PATH", ffprobePath)
                    setEnvVar("YTDLP_BRIDGE", "http://127.0.0.1:8999")
                    setEnvVar("DATA_DIR", filesDir.absolutePath)
                    setEnvVar("WWW_DIR", wwwDir.absolutePath)

                    val scriptFile = File(nodeDir, "ult.js")
                    startNodeWithArguments(arrayOf("node", scriptFile.absolutePath))
                } catch (_: Throwable) {
                } finally {
                    isRunning = false
                }
            }.start()
        }

        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        super.onTaskRemoved(rootIntent)
        exitProcess(0)
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Musrot::AudioWakeLock").apply {
                acquire()
            }
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun startForegroundCompat() {
        val channelId = "musrot_playback_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Musrot Background Service",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val openAppIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Musrot")
            .setContentText("Music & server running")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                1,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(1, notification)
        }
    }

    private fun copyAssetFolder(assetPath: String, destDir: File) {
        val assetsList = assets.list(assetPath) ?: return
        if (assetsList.isEmpty()) {
            destDir.parentFile?.mkdirs()
            assets.open(assetPath).use { input ->
                FileOutputStream(destDir).use { output -> input.copyTo(output) }
            }
        } else {
            destDir.mkdirs()
            for (child in assetsList) {
                copyAssetFolder("$assetPath/$child", File(destDir, child))
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
