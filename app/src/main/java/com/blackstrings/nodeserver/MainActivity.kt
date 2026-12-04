package com.blackstrings.nodeserver

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var nodeHealth = "Checking..."
    private var ytdlpHealth = "Checking..."

    private val refreshRunnable = object : Runnable {
        override fun run() {
            Thread {
                nodeHealth = fetch("http://127.0.0.1:8000/health")
                ytdlpHealth = fetch("http://127.0.0.1:8999/health")
                runOnUiThread {
                    statusText.text = buildString {
                        append("=== LIVE HEALTH ===\n")
                        append("Node (:8000): $nodeHealth\n\n")
                        append("yt-dlp (:8999): $ytdlpHealth\n\n")
                        append("=== SERVICE LOG ===\n")
                        append(NodeService.statusLog)
                    }
                }
            }.start()
            handler.postDelayed(this, 2000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    100
                )
            }
        }

        startForegroundService(Intent(this, NodeService::class.java))

        statusText = TextView(this).apply {
            textSize = 13f
            setPadding(40, 60, 40, 40)
        }

        val scroll = ScrollView(this).apply { addView(statusText) }
        setContentView(scroll)

        handler.post(refreshRunnable)
    }

    private fun fetch(urlStr: String): String {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 1000
                readTimeout = 1000
            }
            val code = conn.responseCode
            val body = conn.inputStream.bufferedReader().readText()
            "HTTP $code: $body"
        } catch (e: Exception) {
            "ERR: ${e.message}"
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshRunnable)
        super.onDestroy()
    }
}
