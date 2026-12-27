package com.artongx.ezwebp.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.artongx.ezwebp.core.XWebViewMediaExtractor
import com.artongx.ezwebp.data.XAuthStore
import com.artongx.ezwebp.ui.theme.EzTheme
import java.util.concurrent.atomic.AtomicBoolean

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun XLoginDialog(
    onSignedIn: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ez = EzTheme.colors
    var loadProgress by remember { mutableIntStateOf(0) }
    var statusHint by remember { mutableStateOf<String?>(null) }
    val completed = remember { AtomicBoolean(false) }
    var webViewInstance by remember { mutableStateOf<WebView?>(null) }

    fun finishIfSignedIn(url: String?, forceCheck: Boolean) {
        if (completed.get()) return
        val signedIn = XAuthStore.isSignedIn()
        if (!signedIn) {
            if (forceCheck) statusHint = "Finish signing in first"
            return
        }
        if (!forceCheck) {
            val lower = url.orEmpty().lowercase()
            val onXHost = lower.contains("://x.com") || lower.contains("://twitter.com")
            val stillInLoginFlow = lower.contains("/i/flow/") ||
                lower.contains("/login") ||
                lower.contains("/account/login") ||
                lower.contains("/logout")
            if (!onXHost || stillInLoginFlow) return
        }
        if (completed.compareAndSet(false, true)) {
            statusHint = null
            XAuthStore.flush()
            onSignedIn()
        }
    }

    BackHandler {
        val wv = webViewInstance
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onDismiss()
        }
    }

    // Full-screen in-Activity overlay so it inherits MainActivity's adjustResize IME behavior
    // and avoids Compose Dialog window/WebView viewport desync.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ez.bg)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ez.surface)
                    .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Sign in to X",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ez.ink,
                    )
                    Text(
                        text = "Stays strictly on this device",
                        fontSize = 11.5.sp,
                        color = ez.muted,
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(ez.freshBg)
                        .border(1.dp, ez.freshBorder, RoundedCornerShape(9.dp))
                        .clickable { finishIfSignedIn(webViewInstance?.url, forceCheck = true) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "Done",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ez.fresh,
                    )
                }

                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = ez.muted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = ez.border)

            // Subtle guidance banner
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ez.surfaceSubtle)
                    .padding(horizontal = 16.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = statusHint
                        ?: "Use your X username/email & password (Google sign-in is blocked in embedded browsers).",
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = if (statusHint != null) ez.danger else ez.muted,
                    modifier = Modifier.weight(1f),
                )
            }

            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { (loadProgress / 100f).coerceIn(0.02f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp),
                    color = ez.fresh,
                    trackColor = ez.surfaceHover,
                )
            }

            AndroidView(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        // Explicit MATCH_PARENT forces Compose AndroidViewHolder to measure
                        // with MeasureSpec.EXACTLY instead of collapsing 100vh SPAs.
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        setBackgroundColor(android.graphics.Color.BLACK)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        isVerticalScrollBarEnabled = true
                        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS

                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)

                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            userAgentString = XWebViewMediaExtractor.MOBILE_CHROME_UA
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            useWideViewPort = true
                            loadWithOverviewMode = false
                            setSupportZoom(false)
                            builtInZoomControls = false
                            displayZoomControls = false
                            setSupportMultipleWindows(false)
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                return scheme != "http" && scheme != "https"
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                super.onPageStarted(view, url, favicon)
                                if (statusHint != null) statusHint = null
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                finishIfSignedIn(url, forceCheck = false)
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                super.doUpdateVisitedHistory(view, url, isReload)
                                finishIfSignedIn(url, forceCheck = false)
                            }
                        }

                        webViewInstance = this
                        loadUrl("https://x.com/i/flow/login")
                    }
                },
                onRelease = { wv ->
                    if (webViewInstance === wv) {
                        webViewInstance = null
                    }
                    runCatching { wv.stopLoading() }
                    runCatching { wv.loadUrl("about:blank") }
                    runCatching { wv.destroy() }
                },
            )
        }
    }
}
