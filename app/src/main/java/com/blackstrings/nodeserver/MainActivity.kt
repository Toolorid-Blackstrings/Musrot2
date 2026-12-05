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
import android.view.WindowManager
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var splashOverlay: FrameLayout
    private var splashDismissed = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableFullScreen()

        val blackBg = Color.parseColor("#0A0A0A")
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

        // Keep top 100% full-screen (top = 0), but prevent overflowing under bottom nav bar or keyboard
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bottomInset = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()
            ).bottom
            val sideInsets = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sideInsets.left, 0, sideInsets.right, bottomInset)
            insets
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
            val sizePx = (72 * resources.displayMetrics.density).toInt()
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

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enableFullScreen()
    }

    private fun enableFullScreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.statusBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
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

              function findArtUrl(a) {
                const m = navigator.mediaSession && navigator.mediaSession.metadata;
                if (m && m.artwork && m.artwork.length) {
                  const u = m.artwork[m.artwork.length - 1].src;
                  if (u) return u;
                }
                const img = document.querySelector('#pArt, #miniArt, #npArt, #coverImg, .player-art img, .mini-art img, img[src*="ytimg"], img[src*="ggpht"], img[src*="googleusercontent"]');
                if (img && img.src && !img.src.endsWith('logo.png')) return img.src;
                const bgEl = document.querySelector('#pArt, #miniArt, .player-art, .cover');
                if (bgEl) {
                  const bg = getComputedStyle(bgEl).backgroundImage;
                  const match = bg && bg.match(/url\(["']?(.*?)["']?\)/);
                  if (match && match[1] && !match[1].endsWith('logo.png')) return match[1];
                }
                if (a && a.src) {
                  const idMatch = a.src.match(/[?&]id=([A-Za-z0-9_-]{11})/);
                  if (idMatch) return 'https://i.ytimg.com/vi/' + idMatch[1] + '/hqdefault.jpg';
                }
                return '';
              }

              function syncFromAudio(a) {
                if (!a) return;
                const pos = Math.floor((a.currentTime || 0) * 1000);
                const dur = isFinite(a.duration) ? Math.floor(a.duration * 1000) : 0;
                window.AndroidMedia.updatePlaybackState(!a.paused, pos, dur);

                const m = navigator.mediaSession && navigator.mediaSession.metadata;
                const art = findArtUrl(a);
                if (m && m.title) {
                  window.AndroidMedia.updateMetadata(m.title, m.artist || '', art, dur);
                } else {
                  const tEl = document.querySelector('#pTitle, #miniTitle, #npTitle, .player-title, .song-title');
                  const aEl = document.querySelector('#pArtist, #miniArtist, #npArtist, .player-artist, .song-artist');
                  const title = (tEl && tEl.textContent.trim()) || (window.currentSong && window.currentSong.title) || '';
                  const artist = (aEl && aEl.textContent.trim()) || (window.currentSong && window.currentSong.artist) || 'Musrot';
                  if (title) {
                    window.AndroidMedia.updateMetadata(title, artist, art, dur);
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
                if (name === 'play' && a) { a.play(); return; }
                if (name === 'pause' && a) { a.pause(); return; }
                if (name === 'nexttrack') {
                  if (typeof window.nextSong === 'function') window.nextSong();
                  else if (typeof window.nextTrack === 'function') window.nextTrack();
                  else if (typeof window.playNext === 'function') window.playNext();
                  else if (typeof window.next === 'function') window.next();
                  else document.querySelector('#nextBtn, #btnNext, .next-btn, [data-action="next"], [onclick*="next" i]')?.click();
                } else if (name === 'previoustrack') {
                  if (typeof window.prevSong === 'function') window.prevSong();
                  else if (typeof window.prevTrack === 'function') window.prevTrack();
                  else if (typeof window.playPrev === 'function') window.playPrev();
                  else if (typeof window.prev === 'function') window.prev();
                  else document.querySelector('#prevBtn, #btnPrev, .prev-btn, [data-action="prev"], [onclick*="prev" i]')?.click();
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
