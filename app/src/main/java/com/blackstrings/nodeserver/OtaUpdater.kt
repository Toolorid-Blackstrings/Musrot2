package com.blackstrings.nodeserver

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object OtaUpdater {

    // Point this to your GitHub raw version.json
    private const val VERSION_URL =
        "https://github.com/Toolorid-Blackstrings/Musrot2/blob/main/ota%2Fversion.json"

    private const val PREFS_NAME = "ota_prefs"
    private const val KEY_VERSION = "installed_version"

    fun checkAndStageInBackground(context: Context) {
        Thread {
            try {
                val jsonText = fetchText(VERSION_URL) ?: return@Thread
                val json = JSONObject(jsonText)
                val remoteVersion = json.optInt("version", 0)

                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val localVersion = prefs.getInt(KEY_VERSION, 1)

                if (remoteVersion <= localVersion) return@Thread

                val filesObj = json.optJSONObject("files") ?: return@Thread
                val stagingDir = File(context.filesDir, "ota_staging")
                if (stagingDir.exists()) stagingDir.deleteRecursively()
                stagingDir.mkdirs()

                val keys = filesObj.keys()
                while (keys.hasNext()) {
                    val relPath = keys.next()
                    val fileUrl = filesObj.getString(relPath)
                    val target = File(stagingDir, relPath)
                    target.parentFile?.mkdirs()
                    if (!downloadFile(fileUrl, target)) {
                        stagingDir.deleteRecursively()
                        return@Thread
                    }
                }

                // Atomic swap into live folders for next launch
                stagingDir.walkTopDown().filter { it.isFile }.forEach { stagedFile ->
                    val rel = stagedFile.relativeTo(stagingDir).path
                    val dest = File(context.filesDir, rel)
                    dest.parentFile?.mkdirs()
                    stagedFile.copyTo(dest, overwrite = true)
                }

                stagingDir.deleteRecursively()
                prefs.edit().putInt(KEY_VERSION, remoteVersion).apply()
            } catch (_: Throwable) {
                // Silent fail: never interrupt user playback
            }
        }.start()
    }

    private fun fetchText(urlStr: String): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 5000
        }
        return if (conn.responseCode == 200) {
            conn.inputStream.bufferedReader().readText()
        } else null
    }

    private fun downloadFile(urlStr: String, dest: File): Boolean {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 15000
        }
        if (conn.responseCode != 200) return false
        conn.inputStream.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        }
        return true
    }
}
