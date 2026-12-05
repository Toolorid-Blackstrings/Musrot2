package com.blackstrings.nodeserver

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object OtaUpdater {

    private const val VERSION_URL =
        "https://raw.githubusercontent.com/Toolorid-Blackstrings/Musrot2/main/ota/version.json"

    private const val PREFS_NAME = "ota_prefs"
    private const val KEY_VERSION = "installed_version"

    fun checkAndStageInBackground(context: Context) {
        Thread {
            val statusFile = File(context.filesDir, "ota_status.txt")
            try {
                val bust = System.currentTimeMillis()
                val jsonText = fetchText("$VERSION_URL?t=$bust")
                if (jsonText == null) {
                    statusFile.writeText("Failed: could not fetch version.json")
                    return@Thread
                }

                val json = JSONObject(jsonText)
                val remoteVersion = json.optInt("version", 0)
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val localVersion = prefs.getInt(KEY_VERSION, 1)

                if (remoteVersion <= localVersion) {
                    statusFile.writeText("Up to date (local=$localVersion, remote=$remoteVersion)")
                    return@Thread
                }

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
                    val code = downloadFile("$fileUrl?t=$bust", target)
                    if (code != 200) {
                        stagingDir.deleteRecursively()
                        statusFile.writeText("Failed: HTTP $code on $fileUrl")
                        return@Thread
                    }
                }

                stagingDir.walkTopDown().filter { it.isFile }.forEach { stagedFile ->
                    val rel = stagedFile.relativeTo(stagingDir).path
                    val dest = File(context.filesDir, rel)
                    dest.parentFile?.mkdirs()
                    stagedFile.copyTo(dest, overwrite = true)
                }

                stagingDir.deleteRecursively()
                prefs.edit().putInt(KEY_VERSION, remoteVersion).apply()
                statusFile.writeText("Updated to v$remoteVersion")
            } catch (t: Throwable) {
                statusFile.writeText("Error: ${t.message}")
            }
        }.start()
    }

    private fun fetchText(urlStr: String): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            useCaches = false
            connectTimeout = 5000
            readTimeout = 5000
        }
        return if (conn.responseCode == 200) {
            conn.inputStream.bufferedReader().readText()
        } else null
    }

    private fun downloadFile(urlStr: String, dest: File): Int {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            useCaches = false
            connectTimeout = 10000
            readTimeout = 15000
        }
        val code = conn.responseCode
        if (code != 200) return code
        conn.inputStream.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        }
        return 200
    }
}
