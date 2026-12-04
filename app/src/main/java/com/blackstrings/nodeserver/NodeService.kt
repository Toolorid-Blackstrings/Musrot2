package com.blackstrings.nodeserver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.io.FileOutputStream

class NodeService : Service() {

    companion object {
        @Volatile
        var statusLog: String = "Service not started yet"
        private var isRunning = false
        private var libsLoaded = false

        fun log(msg: String) {
            statusLog = "$statusLog\n• $msg"
        }
    }

    private external fun setEnvVar(key: String, value: String)
    private external fun startNodeWithArguments(arguments: Array<String>): Int

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()

        if (!isRunning) {
            isRunning = true
            statusLog = "Starting NodeService..."

            Thread {
                try {
                    if (!libsLoaded) {
                        log("Loading native-lib & libnode.so...")
                        System.loadLibrary("native-lib")
                        System.loadLibrary("node")
                        libsLoaded = true
                        log("Native libs loaded OK")
                    }

                    val nativeDir = applicationInfo.nativeLibraryDir
                    val ffmpegPath = "$nativeDir/libffmpeg_bin.so"
                    val ffprobePath = "$nativeDir/libffprobe_bin.so"
                    log("FFmpeg exists: ${File(ffmpegPath).exists()}")

                    val nodeDir = File(filesDir, "nodejs-project")
                    copyAssetFolder("nodejs-project", nodeDir)
                    val scriptFile = File(nodeDir, "ult.js")
                    log("ult.js exists: ${scriptFile.exists()}")

                    log("Starting Python + yt-dlp bridge...")
                    if (!Python.isStarted()) {
                        Python.start(AndroidPlatform(this))
                    }
                    Python.getInstance()
                        .getModule("ytdlp_bridge")
                        .callAttr("start_bridge", 8999, ffmpegPath)
                    log("Python bridge started on :8999")

                    setEnvVar("FFMPEG_PATH", ffmpegPath)
                    setEnvVar("FFPROBE_PATH", ffprobePath)
                    setEnvVar("YTDLP_BRIDGE", "http://127.0.0.1:8999")
                    setEnvVar("DATA_DIR", filesDir.absolutePath)

                    log("Starting Node.js (ult.js)...")
                    val exitCode = startNodeWithArguments(arrayOf("node", scriptFile.absolutePath))
                    log("Node exited with code: $exitCode")
                } catch (t: Throwable) {
                    log("ERROR: ${t.javaClass.simpleName}: ${t.message}")
                } finally {
                    isRunning = false
                }
            }.start()
        }

        return START_STICKY
    }

    private fun startForegroundCompat() {
        val channelId = "node_server_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Node Server",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Ult Server Running")
            .setContentText("ult.js is active in the background")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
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
