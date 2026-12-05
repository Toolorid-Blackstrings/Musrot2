package com.blackstrings.nodeserver

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var splashOverlay: FrameLayout
    private var splashDismissed = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val blackBg = Color.parseColor("#0A0A0A")
        window.statusBarColor = blackBg
        window.navigationBarColor = blackBg
        window.decorView.setBackgroundColor(blackBg)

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

        NodeService.mediaCommandListener = { cmd ->
            runOnUiThread { dispatchMediaCommandToWeb(cmd) }
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(blackBg)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        webView = WebView(this).apply {
            setBackgroundColor(blackBg)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.allowFileAccess = true

            addJavascriptInterface(MediaBridge(), "AndroidMedia")

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val url = request.url.toString()
                    if (url.startsWith("file:///android_asset/")) {
                        val page = url.removePrefix("file:///android_asset/")
                        view.loadUrl("http://127.0.0.1:8000/app/$page")
                        return true
                    }
                    return false
                }

                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    injectMediaBridge(view)
                    if (!splashDismissed) {
                        splashDismissed = true
                        splashOverlay.animate()
                            .alpha(0f)
                            .setDuration(220)
                            .withEndAction { splashOverlay.visibility = View.GONE }
                            .start()
                    }
                }
            }
            webChromeClient = WebChromeClient()
        }

        splashOverlay = FrameLayout(this).apply {
            setBackgroundColor(blackBg)
            val logoView = ImageView(this@MainActivity).apply {
                try {
                    assets.open("www/logo.png").use { stream ->
                        setImageBitmap(BitmapFactory.decodeStream(stream))
                    }
                } catch (_: Throwable) {}
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val sizePx = (128 * resources.displayMetrics.density).toInt()
            addView(
                logoView,
                FrameLayout.LayoutParams(sizePx, sizePx, Gravity.CENTER)
            )
        }

        root.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            splashOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    moveTaskToBack(true)
                }
            }
        })

        waitForServerAndLoad()
    }

    override fun onDestroy() {
        NodeService.mediaCommandListener = null
        super.onDestroy()
    }

    private fun waitForServerAndLoad() {
        Thread {
            repeat(80) {
                try {
                    val conn = (URL("http://127.0.0.1:8000/health").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 200
                        readTimeout = 200
                    }
                    if (conn.responseCode == 200) {
                        runOnUiThread {
                            webView.loadUrl("http://127.0.0.1:8000/app/index.html")
                        }
                        return@Thread
                    }
                } catch (_: Throwable) {}
                Thread.sleep(100)
            }
        }.start()
    }

    private fun dispatchMediaCommandToWeb(cmd: String) {
        val js = when {
            cmd == "play" -> "window.__musrotAction && window.__musrotAction('play');"
            cmd == "pause" -> "window.__musrotAction && window.__musrotAction('pause');"
            cmd == "next" -> "window.__musrotAction && window.__musrotAction('nexttrack');"
            cmd == "prev" -> "window.__musrotAction && window.__musrotAction('previoustrack');"
            cmd.startsWith("seek:") -> {
                val ms = cmd.removePrefix("seek:").toLongOrNull() ?: 0L
                "window.__musrotSeek && window.__musrotSeek($ms);"
            }
            else -> return
        }
        webView.evaluateJavascript(js, null)
    }

    private fun injectMediaBridge(view: WebView) {
        val script = """
            (function() {
              if (window.__musrotBridgeInstalled || !window.AndroidMedia) return;
              window.__musrotBridgeInstalled = true;

              const handlers = {};
              if (navigator.mediaSession) {
                const origSetAction = navigator.mediaSession.setActionHandler.bind(navigator.mediaSession);
                navigator.mediaSession.setActionHandler = function(action, fn) {
                  handlers[action] = fn;
                  try { origSetAction(action, fn); } catch(e) {}
                };

                try {
                  let _meta = navigator.mediaSession.metadata;
                  Object.defineProperty(navigator.mediaSession, 'metadata', {
                    configurable: true,
                    get() { return _meta; },
                    set(val) {
                      _meta = val;
                      if (val) {
                        const art = (val.artwork && val.artwork.length) ? (val.artwork[val.artwork.length - 1].src || '') : '';
                        const a = document.querySelector('audio');
                        const dur = (a && isFinite(a.duration)) ? Math.floor(a.duration * 1000) : 0;
                        window.AndroidMedia.updateMetadata(val.title || 'Musrot', val.artist || '', art, dur);
                      }
                    }
                  });
                } catch(e) {}
              }

              function syncFromAudio(a) {
                if (!a) return;
                const pos = Math.floor((a.currentTime || 0) * 1000);
                const dur = isFinite(a.duration) ? Math.floor(a.duration * 1000) : 0;
                window.AndroidMedia.updatePlaybackState(!a.paused, pos, dur);

                const m = navigator.mediaSession && navigator.mediaSession.metadata;
                if (m && m.title) {
                  const art = (m.artwork && m.artwork.length) ? (m.artwork[m.artwork.length - 1].src || '') : '';
                  window.AndroidMedia.updateMetadata(m.title, m.artist || '', art, dur);
                } else {
                  const tEl = document.querySelector('#pTitle, #miniTitle, .player-title, .song-title');
                  const aEl = document.querySelector('#pArtist, #miniArtist, .player-artist, .song-artist');
                  const imgEl = document.querySelector('#pArt, #miniArt, .player-art img');
                  if (tEl && tEl.textContent.trim()) {
                    window.AndroidMedia.updateMetadata(
                      tEl.textContent.trim(),
                      aEl ? aEl.textContent.trim() : 'Musrot',
                      imgEl ? (imgEl.src || '') : '',
                      dur
                    );
                  }
                }
              }

              let lastSync = 0;
              document.addEventListener('play', (e) => { if (e.target && e.target.tagName === 'AUDIO') syncFromAudio(e.target); }, true);
              document.addEventListener('pause', (e) => { if (e.target && e.target.tagName === 'AUDIO') syncFromAudio(e.target); }, true);
              document.addEventListener('loadedmetadata', (e) => { if (e.target && e.target.tagName === 'AUDIO') syncFromAudio(e.target); }, true);
              document.addEventListener('timeupdate', (e) => {
                if (e.target && e.target.tagName === 'AUDIO') {
                  const now = Date.now();
                  if (now - lastSync > 1000) { lastSync = now; syncFromAudio(e.target); }
                }
              }, true);

              window.__musrotAction = function(name) {
                if (typeof handlers[name] === 'function') { handlers[name](); return; }
                const a = document.querySelector('audio');
                if (name === 'play' && a) a.play();
                else if (name === 'pause' && a) a.pause();
                else if (name === 'nexttrack') {
                  if (typeof window.nextSong === 'function') window.nextSong();
                  else document.querySelector('#nextBtn, .next-btn, [data-action="next"]')?.click();
                } else if (name === 'previoustrack') {
                  if (typeof window.prevSong === 'function') window.prevSong();
                  else document.querySelector('#prevBtn, .prev-btn, [data-action="prev"]')?.click();
                }
              };

              window.__musrotSeek = function(ms) {
                const sec = ms / 1000;
                if (typeof handlers['seekto'] === 'function') {
                  handlers['seekto']({ seekTime: sec });
                } else {
                  const a = document.querySelector('audio');
                  if (a) a.currentTime = sec;
                }
              };
            })();
        """.trimIndent()
        view.evaluateJavascript(script, null)
    }

    inner class MediaBridge {
        @JavascriptInterface
        fun updateMetadata(title: String, artist: String, artUrl: String, durationMs: Long) {
            NodeService.instance?.updateMediaMetadata(title, artist, artUrl, durationMs)
        }

        @JavascriptInterface
        fun updatePlaybackState(isPlaying: Boolean, positionMs: Long, durationMs: Long) {
            NodeService.instance?.updatePlaybackState(isPlaying, positionMs, durationMs)
        }
    }
}
