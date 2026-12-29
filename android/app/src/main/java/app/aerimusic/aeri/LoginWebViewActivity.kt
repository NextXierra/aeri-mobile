package app.aerimusic.aeri

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

class LoginWebViewActivity : AppCompatActivity() {
    private var webView: WebView? = null
    private var finished = false
    private val handler = Handler(Looper.getMainLooper())
    private var mode = MODE_LOGIN
    private var homePrefix = ""
    private var cookieName = ""
    private var reqId = 0L

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        reqId = intent.getLongExtra(EXTRA_REQ_ID, 0L)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_LOGIN
        val startUrl = intent.getStringExtra(EXTRA_START_URL).orEmpty()
        homePrefix = intent.getStringExtra(EXTRA_HOME_PREFIX).orEmpty()
        cookieName = intent.getStringExtra(EXTRA_COOKIE_NAME).orEmpty()

        val wv = WebView(this)
        webView = wv
        setContentView(wv)

        val settings = wv.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.userAgentString = settings.userAgentString.replace("; wv", "")

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)
        if (mode == MODE_LOGIN) {
            cm.removeAllCookies(null)
            cm.flush()
        } else {
            wv.addJavascriptInterface(TurnstileBridge(), "ipc")
            handler.postDelayed({
                if (!finished) {
                    finishWith(STATUS_ERROR, "timed out")
                }
            }, 120_000L)
        }

        wv.webChromeClient = WebChromeClient()
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url ?: return false
                if (url.scheme == "http" || url.scheme == "https") {
                    return false
                }
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (mode == MODE_TURNSTILE) {
                    view?.evaluateJavascript(TURNSTILE_JS, null)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (mode == MODE_TURNSTILE) {
                    view?.evaluateJavascript(TURNSTILE_JS, null)
                } else if (url != null) {
                    checkLoginCookies(url)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (mode == MODE_LOGIN && url != null) {
                    checkLoginCookies(url)
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (wv.canGoBack()) {
                    wv.goBack()
                } else {
                    finishWith(STATUS_CANCELLED, "")
                }
            }
        })

        if (startUrl.isNotEmpty()) {
            wv.loadUrl(startUrl)
        } else {
            finishWith(STATUS_ERROR, "missing url")
        }
    }

    private fun checkLoginCookies(currentUrl: String) {
        if (finished || !currentUrl.startsWith(homePrefix)) return
        val cm = CookieManager.getInstance()
        cm.flush()
        val cookieHeader = buildCookieHeader(cm, currentUrl)
        if (cookieHeader != null && hasCookie(cookieHeader, cookieName)) {
            val payload = if (cookieName == "sp_dc") {
                extractCookie(cookieHeader, "sp_dc").orEmpty()
            } else {
                cookieHeader
            }
            if (payload.isNotEmpty()) {
                finishWith(STATUS_OK, payload)
            }
        }
    }

    private fun buildCookieHeader(cm: CookieManager, url: String): String? {
        val uri = Uri.parse(url)
        val host = uri.host ?: return null
        val collected = LinkedHashMap<String, String>()
        val candidates = mutableListOf(url)
        if (host.endsWith("youtube.com")) {
            candidates += listOf("https://youtube.com/", "https://music.youtube.com/")
        } else if (host.endsWith("spotify.com")) {
            candidates += listOf("https://open.spotify.com/", "https://spotify.com/")
        }
        for (c in candidates) {
            val raw = cm.getCookie(c) ?: continue
            for (part in raw.split(";")) {
                val trimmed = part.trim()
                val eq = trimmed.indexOf('=')
                if (eq > 0) {
                    collected[trimmed.substring(0, eq)] = trimmed.substring(eq + 1)
                }
            }
        }
        if (collected.isEmpty()) return null
        return collected.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun hasCookie(header: String, name: String): Boolean = extractCookie(header, name) != null

    private fun extractCookie(header: String, name: String): String? {
        for (part in header.split(";")) {
            val trimmed = part.trim()
            if (trimmed.startsWith("$name=")) {
                return trimmed.substring(name.length + 1)
            }
        }
        return null
    }

    private inner class TurnstileBridge {
        @JavascriptInterface
        fun postMessage(raw: String) {
            runOnUiThread {
                if (finished) return@runOnUiThread
                runCatching {
                    val obj = JSONObject(raw)
                    when (obj.optString("type")) {
                        "turnstile-success", "turnstile-token" -> {
                            val token = obj.optString("token").ifEmpty { obj.optString("value") }
                            if (token.isNotEmpty()) {
                                finishWith(STATUS_OK, token)
                            }
                        }
                        "turnstile-error" -> {
                            val err = obj.optString("error", "challenge error")
                            finishWith(STATUS_ERROR, err)
                        }
                    }
                }
            }
        }
    }

    private fun finishWith(status: Int, payload: String) {
        if (finished) return
        finished = true
        handler.removeCallbacksAndMessages(null)
        val data = Intent().apply {
            putExtra(EXTRA_REQ_ID, reqId)
            putExtra(EXTRA_STATUS, status)
            putExtra(EXTRA_PAYLOAD, payload)
        }
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (!finished) {
            finished = true
            NativeBridge.nativeOnWebViewResult(reqId, STATUS_CANCELLED, "")
        }
        webView?.destroy()
        webView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_REQ_ID = "req_id"
        const val EXTRA_MODE = "mode"
        const val EXTRA_START_URL = "start_url"
        const val EXTRA_HOME_PREFIX = "home_prefix"
        const val EXTRA_COOKIE_NAME = "cookie_name"
        const val EXTRA_STATUS = "status"
        const val EXTRA_PAYLOAD = "payload"

        const val MODE_LOGIN = "login"
        const val MODE_TURNSTILE = "turnstile"

        const val STATUS_OK = 0
        const val STATUS_CANCELLED = 1
        const val STATUS_ERROR = 2

        private const val TURNSTILE_JS = """
            (function() {
              if (window.__aeriTurnstileHooked) return;
              window.__aeriTurnstileHooked = true;
              window.addEventListener('message', function(e) {
                if (e.data && typeof e.data.type === 'string' && e.data.type.indexOf('turnstile-') === 0) {
                  window.ipc.postMessage(JSON.stringify(e.data));
                }
              });
              window.ytmTurnstileInteractive = function() {
                window.ipc.postMessage(JSON.stringify({ type: 'turnstile-interactive' }));
              };
              function attach() {
                document.querySelectorAll('.cf-turnstile').forEach(function(el) {
                  if (!el.getAttribute('data-before-interactive-callback')) {
                    el.setAttribute('data-before-interactive-callback', 'ytmTurnstileInteractive');
                  }
                });
              }
              if (document.readyState === 'loading') {
                document.addEventListener('DOMContentLoaded', attach);
              } else {
                attach();
              }
            })();
        """
    }
}
