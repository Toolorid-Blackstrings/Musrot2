package com.blackstrings.nodeserver

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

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

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }

        val statusText = TextView(this).apply {
            text = "ult.js server is running in background\n\nFFmpeg + yt-dlp bridge ready on 127.0.0.1:8999"
            textSize = 16f
            gravity = Gravity.CENTER
        }

        layout.addView(statusText)
        setContentView(layout)
    }

    override fun onDestroy() {
        if (isFinishing) {
            stopService(Intent(this, NodeService::class.java))
        }
        super.onDestroy()
    }
}
