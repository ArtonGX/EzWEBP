package com.artongx.ezwebp.core

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

sealed class XExtractResult {
    data class TweetJson(val json: String) : XExtractResult()
    data class DirectMediaUrl(val url: String) : XExtractResult()
    data object SessionExpired : XExtractResult()
    data class Error(val message: String) : XExtractResult()
}

/**
 * Loads an X / Twitter status page in an offscreen WebView using the user's
 * local authenticated CookieManager session, observing the GraphQL tweet response
 * for the requested tweet ID.
 */
object XWebViewMediaExtractor {
    internal const val MOBILE_CHROME_UA =
        "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private const val JS_BRIDGE_NAME = "EzWebpXBridge"

    private fun buildObserverScript(tweetId: String): String = """
        (function() {
            if (window.__ezwebpHooked) return;
            window.__ezwebpHooked = true;
            var targetId = '$tweetId';
            function looksRelevantUrl(url) {
                if (!url) return false;
                var s = String(url);
                return s.indexOf('/graphql/') !== -1 ||
                    s.indexOf('TweetDetail') !== -1 ||
                    s.indexOf('TweetResultByRestId') !== -1;
            }
            function looksRelevantBody(txt) {
                if (!txt || txt.indexOf(targetId) === -1) return false;
                return txt.indexOf('extended_entities') !== -1 ||
                    txt.indexOf('video_info') !== -1 ||
                    txt.indexOf('tweet_results') !== -1 ||
                    txt.indexOf('tweetResult') !== -1 ||
                    txt.indexOf('TweetTombstone') !== -1 ||
                    txt.indexOf('TweetUnavailable') !== -1;
            }
            function forward(txt) {
                try {
                    if (looksRelevantBody(txt) && window.$JS_BRIDGE_NAME && window.$JS_BRIDGE_NAME.onTweetJson) {
                        window.$JS_BRIDGE_NAME.onTweetJson(txt);
                    }
                } catch (e) {}
            }
            if (window.fetch) {
                var origFetch = window.fetch;
                window.fetch = function() {
                    var args = arguments;
                    var url = '';
                    try {
                        url = (args[0] && typeof args[0] === 'object' && args[0].url) ? args[0].url : String(args[0] || '');
                    } catch (e) {}
                    return origFetch.apply(this, args).then(function(resp) {
                        try {
                            if (looksRelevantUrl(url) && resp && typeof resp.clone === 'function') {
                                resp.clone().text().then(forward).catch(function() {});
                            }
                        } catch (e) {}
                        return resp;
                    });
                };
            }
            if (window.XMLHttpRequest) {
                var origOpen = XMLHttpRequest.prototype.open;
                var origSend = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.open = function(method, url) {
                    this.__ezwebpUrl = url ? String(url) : '';
                    return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.send = function() {
                    var xhr = this;
                    xhr.addEventListener('load', function() {
                        try {
                            if (!looksRelevantUrl(xhr.__ezwebpUrl)) return;
                            var txt = '';
                            if (!xhr.responseType || xhr.responseType === 'text') {
                                txt = xhr.responseText || '';
                            } else if (xhr.responseType === 'json' && xhr.response != null) {
                                txt = JSON.stringify(xhr.response);
                            }
                            forward(txt);
                        } catch (e) {}
                    });
                    return origSend.apply(this, arguments);
                };
            }
        })();
    """.trimIndent()

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    suspend fun extractTweetMedia(
        context: Context,
        tweetId: String,
        timeoutMs: Long = 18_000L,
    ): XExtractResult {
        if (!tweetId.all { it.isDigit() } || tweetId.isEmpty()) {
            return XExtractResult.Error("Invalid X post ID.")
        }

        val appContext = context.applicationContext
        val webViewRef = AtomicReference<WebView?>(null)
        val fallbackMp4Ref = AtomicReference<String?>(null)
        val fallbackScoreRef = AtomicReference(0)
        val observerJs = buildObserverScript(tweetId)

        val result = try {
            withTimeoutOrNull(timeoutMs) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine { cont ->
                        val completed = AtomicBoolean(false)

                        fun finish(extractResult: XExtractResult) {
                            if (completed.compareAndSet(false, true) && cont.isActive) {
                                cont.resume(extractResult)
                            }
                        }

                        val wv = WebView(appContext)
                        webViewRef.set(wv)

                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)
                        cookieManager.setAcceptThirdPartyCookies(wv, true)

                        wv.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            mediaPlaybackRequiresUserGesture = true
                            userAgentString = MOBILE_CHROME_UA
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            loadWithOverviewMode = false
                            useWideViewPort = true
                            javaScriptCanOpenWindowsAutomatically = false
                        }

                        wv.layout(0, 0, 1080, 1920)

                        wv.addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun onTweetJson(json: String) {
                                    if (json.isNotBlank()) {
                                        finish(XExtractResult.TweetJson(json))
                                    }
                                }
                            },
                            JS_BRIDGE_NAME,
                        )

                        fun checkLoginRedirect(url: String?) {
                            if (url.isNullOrBlank()) return
                            val lower = url.lowercase()
                            if (lower.contains("/i/flow/login") || lower.contains("://x.com/login") || lower.contains("://twitter.com/login")) {
                                finish(XExtractResult.SessionExpired)
                            }
                        }

                        wv.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                return scheme != "http" && scheme != "https"
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                super.onPageStarted(view, url, favicon)
                                view?.evaluateJavascript(observerJs, null)
                                checkLoginRedirect(url)
                            }

                            override fun onPageCommitVisible(view: WebView?, url: String?) {
                                super.onPageCommitVisible(view, url)
                                view?.evaluateJavascript(observerJs, null)
                                checkLoginRedirect(url)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                view?.evaluateJavascript(observerJs, null)
                                checkLoginRedirect(url)
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                super.doUpdateVisitedHistory(view, url, isReload)
                                checkLoginRedirect(url)
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): WebResourceResponse? {
                                val reqUrl = request?.url?.toString().orEmpty()
                                if (reqUrl.startsWith("https://video.twimg.com/") && reqUrl.contains(".mp4", ignoreCase = true)) {
                                    val score = resolutionScore(reqUrl)
                                    val currentScore = fallbackScoreRef.get()
                                    if (fallbackMp4Ref.get() == null || score > currentScore) {
                                        fallbackScoreRef.set(score)
                                        fallbackMp4Ref.set(reqUrl)
                                    }
                                }
                                return super.shouldInterceptRequest(view, request)
                            }
                        }

                        cont.invokeOnCancellation {
                            Handler(Looper.getMainLooper()).post {
                                destroyWebView(webViewRef)
                            }
                        }

                        wv.loadUrl("https://x.com/i/status/$tweetId")
                    }
                }
            }
        } finally {
            withContext(Dispatchers.Main) {
                destroyWebView(webViewRef)
            }
        }

        if (result != null) return result

        val fallbackMp4 = fallbackMp4Ref.get()
        return if (!fallbackMp4.isNullOrBlank()) {
            XExtractResult.DirectMediaUrl(fallbackMp4)
        } else {
            XExtractResult.Error("Timed out loading post from X. Try again or check your connection.")
        }
    }

    private fun destroyWebView(ref: AtomicReference<WebView?>) {
        val wv = ref.getAndSet(null) ?: return
        runCatching { wv.removeJavascriptInterface(JS_BRIDGE_NAME) }
        runCatching { wv.stopLoading() }
        runCatching { wv.loadUrl("about:blank") }
        runCatching { wv.destroy() }
    }

    private val resRegex = Regex("""/(\d{2,4})x(\d{2,4})/""")

    private fun resolutionScore(url: String): Int {
        val m = resRegex.find(url) ?: return 1
        val w = m.groupValues[1].toIntOrNull() ?: return 1
        val h = m.groupValues[2].toIntOrNull() ?: return 1
        return w * h
    }
}
