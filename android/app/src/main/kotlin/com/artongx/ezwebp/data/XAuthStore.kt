package com.artongx.ezwebp.data

import android.webkit.CookieManager
import android.webkit.WebStorage

data class XSession(
    val cookieHeader: String,
    val authToken: String,
    val ct0: String,
)

/**
 * Local-only accessor for the user's X / Twitter WebView session cookies.
 * Never persists auth tokens to SharedPreferences and never logs cookie values.
 */
object XAuthStore {
    private const val X_ORIGIN = "https://x.com"
    private const val TWITTER_ORIGIN = "https://twitter.com"

    /**
     * Parses a `;`-separated Cookie header and returns an [XSession] only when
     * both `auth_token` and `ct0` are non-blank.
     */
    fun parseXSession(cookieHeader: String?): XSession? {
        if (cookieHeader.isNullOrBlank()) return null
        val map = linkedMapOf<String, String>()
        for (part in cookieHeader.split(";")) {
            val trimmed = part.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) continue
            val key = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                map[key] = value
            }
        }
        val authToken = map["auth_token"]?.takeIf { it.isNotBlank() } ?: return null
        val ct0 = map["ct0"]?.takeIf { it.isNotBlank() } ?: return null
        val normalizedHeader = map.entries.joinToString("; ") { "${it.key}=${it.value}" }
        return XSession(
            cookieHeader = normalizedHeader,
            authToken = authToken,
            ct0 = ct0,
        )
    }

    fun getSession(): XSession? = runCatching {
        val cm = CookieManager.getInstance()
        val xCookies = cm.getCookie(X_ORIGIN).orEmpty()
        parseXSession(xCookies)?.let { return@runCatching it }
        val twitterCookies = cm.getCookie(TWITTER_ORIGIN).orEmpty()
        val merged = when {
            xCookies.isNotBlank() && twitterCookies.isNotBlank() -> "$twitterCookies; $xCookies"
            xCookies.isNotBlank() -> xCookies
            else -> twitterCookies
        }
        parseXSession(merged)
    }.getOrNull()

    fun isSignedIn(): Boolean = getSession() != null

    fun flush() {
        runCatching { CookieManager.getInstance().flush() }
    }

    fun signOut(onDone: () -> Unit = {}) {
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies {
                runCatching { cm.flush() }
                runCatching { WebStorage.getInstance().deleteAllData() }
                onDone()
            }
        }.onFailure {
            runCatching { WebStorage.getInstance().deleteAllData() }
            onDone()
        }
    }
}
