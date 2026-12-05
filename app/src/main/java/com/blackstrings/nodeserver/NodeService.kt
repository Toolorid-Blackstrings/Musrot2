package com.blackstrings.nodeserver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.system.exitProcess

class NodeService : Service() {

    companion object {
        @Volatile
        var isRunning = false
        private var libsLoaded = false

        @Volatile
        var instance: NodeService? = null

        @Volatile
        var mediaCommandListener: ((String) -> Unit)? = null

        private const val ACTION_PLAY_PAUSE = "com.blackstrings.nodeserver.ACTION_PLAY_PAUSE"
        private const val ACTION_NEXT = "com.blackstrings.nodeserver.ACTION_NEXT"
        private const val ACTION_PREV = "com.blackstrings.nodeserver.ACTION_PREV"
        private const val CHANNEL_ID = "musrot_playback_channel"
        private const val NOTIF_ID = 1

        private const val YTDLP_BRIDGE_PY = """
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
                opts = {
                    "quiet": True,
                    "no_warnings": True,
                    "format": "140/bestaudio[ext=m4a]/bestaudio/best",
                    "outtmpl": out_base + ".%(ext)s",
                }
                with yt_dlp.YoutubeDL(opts) as ydl:
                    info = ydl.extract_info(f"https://www.youtube.com/watch?v={vid}", download=True)
                    filepath = ydl.prepare_filename(info)
                if not os.path.exists(filepath):
                    self._send(500, {"ok": False, "error": "File not created"})
                    return
                self._send(200, {"ok": True, "file": filepath})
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
    private lateinit var mediaSession: MediaSessionCompat

    private var logoBitmap: Bitmap? = null
    private var smallLogoIcon: IconCompat? = null
    private var currentArtBitmap: Bitmap? = null
    private var currentArtUrl: String = ""

    private var currentTitle: String = "Musrot"
    private var currentArtist: String = "Ready to play"
    private var currentDurationMs: Long = 0L
    private var currentPositionMs: Long = 0L
    private var currentIsPlaying: Boolean = false

    private external fun setEnvVar(key: String, value: String)
    private external fun startNodeWithArguments(arguments: Array<String>): Int

    override fun onCreate() {
        super.onCreate()
        instance = this
        loadLogoAssets()
        initMediaSession()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> {
                mediaCommandListener?.invoke(if (currentIsPlaying) "pause" else "play")
                return START_NOT_STICKY
            }
            ACTION_NEXT -> {
                mediaCommandListener?.invoke("next")
                return START_NOT_STICKY
            }
            ACTION_PREV -> {
                mediaCommandListener?.invoke("prev")
                return START_NOT_STICKY
            }
        }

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

                    // Run silent OTA check in parallel so it doesn't delay Node startup
                    Thread {
                        OtaUpdater.checkAndStageInBackground(applicationContext)
                    }.start()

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

    fun updateMediaMetadata(title: String, artist: String, artUrl: String, durationMs: Long) {
        currentTitle = title.ifBlank { "Musrot" }
        currentArtist = artist.ifBlank { "Musrot" }
        if (durationMs > 0) currentDurationMs = durationMs

        pushMediaSessionMetadata()
        refreshNotification()

        if (artUrl.isNotBlank() && artUrl != currentArtUrl) {
            currentArtUrl = artUrl
            Thread {
                val bmp = downloadBitmap(artUrl)
                if (bmp != null) {
                    currentArtBitmap = bmp
                    pushMediaSessionMetadata()
                    refreshNotification()
                }
            }.start()
        }
    }

    fun updatePlaybackState(isPlaying: Boolean, positionMs: Long, durationMs: Long = -1L) {
        currentIsPlaying = isPlaying
        if (positionMs >= 0) currentPositionMs = positionMs
        if (durationMs > 0) currentDurationMs = durationMs

        val state = if (isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SEEK_TO

        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(state, currentPositionMs, if (isPlaying) 1.0f else 0.0f)
                .build()
        )
        mediaSession.isActive = true
        refreshNotification()
    }

    private fun initMediaSession() {
        mediaSession = MediaSessionCompat(this, "MusrotMediaSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { mediaCommandListener?.invoke("play") }
                override fun onPause() { mediaCommandListener?.invoke("pause") }
                override fun onSkipToNext() { mediaCommandListener?.invoke("next") }
                override fun onSkipToPrevious() { mediaCommandListener?.invoke("prev") }
                override fun onSeekTo(pos: Long) { mediaCommandListener?.invoke("seek:$pos") }
            })
            isActive = true
        }
        pushMediaSessionMetadata()
    }

    private fun pushMediaSessionMetadata() {
        val art = currentArtBitmap ?: logoBitmap
        val builder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentArtist)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, currentDurationMs)
        if (art != null) {
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art)
        }
        mediaSession.setMetadata(builder.build())
    }

    private fun loadLogoAssets() {
        try {
            assets.open("www/logo.png").use { stream ->
                val bmp = BitmapFactory.decodeStream(stream)
                if (bmp != null) {
                    logoBitmap = bmp
                    val scaled = Bitmap.createScaledBitmap(bmp, 64, 64, true)
                    smallLogoIcon = IconCompat.createWithBitmap(scaled)
                }
            }
        } catch (_: Throwable) {}
    }

    private fun downloadBitmap(urlStr: String): Bitmap? {
        return try {
            if (urlStr.startsWith("data:image")) {
                val base64Part = urlStr.substringAfter("base64,", "")
                if (base64Part.isNotEmpty()) {
                    val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
                return null
            }
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 4000
            }
            conn.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildMediaNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val prevIntent = PendingIntent.getService(
            this, 1,
            Intent(this, NodeService::class.java).setAction(ACTION_PREV),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val playPauseIntent = PendingIntent.getService(
            this, 2,
            Intent(this, NodeService::class.java).setAction(ACTION_PLAY_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val nextIntent = PendingIntent.getService(
            this, 3,
            Intent(this, NodeService::class.java).setAction(ACTION_NEXT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val playPauseIcon = if (currentIsPlaying) {
            android.R.drawable.ic_media_pause
        } else {
            android.R.drawable.ic_media_play
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(currentTitle)
            .setContentText(currentArtist)
            .setContentIntent(openAppIntent)
            .setLargeIcon(currentArtBitmap ?: logoBitmap)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(currentIsPlaying)
            .setSilent(true)
            .addAction(android.R.drawable.ic_media_previous, "Previous", prevIntent)
            .addAction(playPauseIcon, if (currentIsPlaying) "Pause" else "Play", playPauseIntent)
            .addAction(android.R.drawable.ic_media_next, "Next", nextIntent)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )

        if (smallLogoIcon != null) {
            builder.setSmallIcon(smallLogoIcon!!)
        } else {
            builder.setSmallIcon(android.R.drawable.ic_media_play)
        }

        return builder.build()
    }

    private fun refreshNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildMediaNotification())
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        releaseWakeLock()
        mediaSession.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        super.onTaskRemoved(rootIntent)
        exitProcess(0)
    }

    override fun onDestroy() {
        instance = null
        releaseWakeLock()
        mediaSession.release()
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Musrot Player",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val notification = buildMediaNotification()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_ID, notification)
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
