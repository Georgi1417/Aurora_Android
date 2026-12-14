package com.aurora.cinema

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * Persists Aurora's `sessionStorage` login state (`aurora_auth_token` and
 * `aurora_active_profile`) in native Android [SharedPreferences] so users remain signed in
 * across cold app restarts.
 *
 * Security & Timing:
 * - On modern Android System WebViews, uses `WebViewCompat.addDocumentStartJavaScript` and
 *   `WebViewCompat.addWebMessageListener`, BOTH strictly scoped to [AuroraConfig.ORIGIN].
 *   This guarantees:
 *     1. Persisted credentials are restored into `sessionStorage` synchronously *before* any
 *        Aurora page script executes.
 *     2. Third-party video embed iframes cannot access the native bridge or read tokens.
 * - Automatically updates the registered document-start script whenever the user logs in,
 *   switches profiles, or logs out, keeping in-session reloads consistent.
 */
class AuthPersistenceBridge(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(AuroraConfig.PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var attachedWebView: WebView? = null
    private var documentStartHandler: ScriptHandler? = null
    private var supportsDocumentStart = false
    private var supportsWebMessageListener = false

    @SuppressLint("JavascriptInterface")
    fun attach(webView: WebView) {
        attachedWebView = webView
        val allowedOrigins = setOf(AuroraConfig.ORIGIN)

        supportsWebMessageListener =
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        supportsDocumentStart =
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

        if (supportsWebMessageListener) {
            WebViewCompat.addWebMessageListener(
                webView,
                NATIVE_MESSAGE_BRIDGE,
                allowedOrigins
            ) { _, message, sourceOrigin, isMainFrame, _ ->
                if (!isMainFrame) return@addWebMessageListener
                if (sourceOrigin.toString() != AuroraConfig.ORIGIN) return@addWebMessageListener
                val payload = message.data ?: return@addWebMessageListener
                handleSyncPayload(payload)
            }
        } else {
            // Legacy WebView fallback (guarded by main-frame URL origin check)
            webView.addJavascriptInterface(LegacyJsBridge(), LEGACY_JS_BRIDGE)
        }

        if (supportsDocumentStart) {
            registerOrRefreshDocumentStartScript(webView)
        }
    }

    /**
     * Fallback injection hook called from WebViewClient.onPageStarted when a device's WebView
     * does not support DOCUMENT_START_SCRIPT.
     */
    fun onPageStarted(webView: WebView, url: String?) {
        if (supportsDocumentStart) return
        if (url != null && url.startsWith(AuroraConfig.ORIGIN)) {
            webView.evaluateJavascript(buildSyncScript(), null)
        }
    }

    /**
     * Performs a final snapshot read from `sessionStorage` on the Aurora origin (called on
     * Activity pause/stop) so credentials saved right before closing the app are never lost.
     */
    fun syncFromWebView(webView: WebView) {
        val currentUrl = webView.url ?: return
        if (!currentUrl.startsWith(AuroraConfig.ORIGIN)) return

        val readScript = """
            (function() {
                try {
                    if (window.location.origin !== ${JSONObject.quote(AuroraConfig.ORIGIN)}) return null;
                    return JSON.stringify({
                        token: window.sessionStorage.getItem(${JSONObject.quote(AuroraConfig.KEY_AUTH_TOKEN)}),
                        profile: window.sessionStorage.getItem(${JSONObject.quote(AuroraConfig.KEY_ACTIVE_PROFILE)})
                    });
                } catch (e) {
                    return null;
                }
            })();
        """.trimIndent()

        webView.evaluateJavascript(readScript) { rawResult ->
            if (rawResult.isNullOrBlank() || rawResult == "null") return@evaluateJavascript
            try {
                // evaluateJavascript returns a JSON-encoded string literal; unwrap it cleanly.
                val unwrapped = JSONObject("{\"v\":$rawResult}").optString("v", "")
                if (unwrapped.isNotEmpty()) {
                    handleSyncPayload(unwrapped)
                }
            } catch (_: Exception) {
                // Ignore malformed snapshot if page was mid-navigation
            }
        }
    }

    fun detach() {
        documentStartHandler?.remove()
        documentStartHandler = null
        attachedWebView = null
    }

    private fun handleSyncPayload(jsonPayload: String) {
        try {
            val obj = JSONObject(jsonPayload)
            val token = if (obj.isNull("token")) null else obj.optString("token").ifEmpty { null }
            val profile = if (obj.isNull("profile")) null else obj.optString("profile").ifEmpty { null }

            val prevToken = prefs.getString(AuroraConfig.KEY_AUTH_TOKEN, null)
            val prevProfile = prefs.getString(AuroraConfig.KEY_ACTIVE_PROFILE, null)

            if (token == prevToken && profile == prevProfile) return

            prefs.edit().apply {
                if (token != null) putString(AuroraConfig.KEY_AUTH_TOKEN, token)
                else remove(AuroraConfig.KEY_AUTH_TOKEN)

                if (profile != null) putString(AuroraConfig.KEY_ACTIVE_PROFILE, profile)
                else remove(AuroraConfig.KEY_ACTIVE_PROFILE)
                apply()
            }

            // Refresh document-start script so subsequent page reloads reflect login/logout immediately
            if (supportsDocumentStart) {
                mainHandler.post {
                    attachedWebView?.let { registerOrRefreshDocumentStartScript(it) }
                }
            }
        } catch (_: Exception) {
            // Ignore unexpected payloads
        }
    }

    private fun registerOrRefreshDocumentStartScript(webView: WebView) {
        try {
            documentStartHandler?.remove()
            documentStartHandler = WebViewCompat.addDocumentStartJavaScript(
                webView,
                buildSyncScript(),
                setOf(AuroraConfig.ORIGIN)
            )
        } catch (_: Exception) {
            supportsDocumentStart = false
        }
    }

    /**
     * Generates the self-contained script that:
     * 1. Synchronously restores `aurora_auth_token` and `aurora_active_profile` into
     *    `sessionStorage` before page scripts run.
     * 2. Intercepts `sessionStorage` writes/removals/clears (and polls lightly for direct
     *    property mutations) to persist changes back to native SharedPreferences + localStorage.
     */
    private fun buildSyncScript(): String {
        val savedToken = prefs.getString(AuroraConfig.KEY_AUTH_TOKEN, null)
        val savedProfile = prefs.getString(AuroraConfig.KEY_ACTIVE_PROFILE, null)

        val tokenLiteral = if (savedToken != null) JSONObject.quote(savedToken) else "null"
        val profileLiteral = if (savedProfile != null) JSONObject.quote(savedProfile) else "null"

        return """
            (function() {
                if (window.__auroraAuthBridgeInstalled) return;
                window.__auroraAuthBridgeInstalled = true;

                var ORIGIN = ${JSONObject.quote(AuroraConfig.ORIGIN)};
                var KEY_TOKEN = ${JSONObject.quote(AuroraConfig.KEY_AUTH_TOKEN)};
                var KEY_PROFILE = ${JSONObject.quote(AuroraConfig.KEY_ACTIVE_PROFILE)};
                var LS_TOKEN = '__aurora_persist_auth_token';
                var LS_PROFILE = '__aurora_persist_active_profile';
                var NATIVE_TOKEN = $tokenLiteral;
                var NATIVE_PROFILE = $profileLiteral;

                if (window.location.origin !== ORIGIN) return;

                var origSetItem = Storage.prototype.setItem;
                var origRemoveItem = Storage.prototype.removeItem;
                var origClear = Storage.prototype.clear;
                var origGetItem = Storage.prototype.getItem;

                function safeGet(storage, key) {
                    try { return origGetItem.call(storage, key); } catch (e) { return null; }
                }
                function safeSet(storage, key, val) {
                    try { origSetItem.call(storage, key, val); } catch (e) {}
                }
                function safeRemove(storage, key) {
                    try { origRemoveItem.call(storage, key); } catch (e) {}
                }

                // 1. Restore persisted state into sessionStorage BEFORE page scripts execute
                var restoredToken = NATIVE_TOKEN !== null ? NATIVE_TOKEN : safeGet(window.localStorage, LS_TOKEN);
                var restoredProfile = NATIVE_PROFILE !== null ? NATIVE_PROFILE : safeGet(window.localStorage, LS_PROFILE);

                if (restoredToken && !safeGet(window.sessionStorage, KEY_TOKEN)) {
                    safeSet(window.sessionStorage, KEY_TOKEN, restoredToken);
                }
                if (restoredProfile && !safeGet(window.sessionStorage, KEY_PROFILE)) {
                    safeSet(window.sessionStorage, KEY_PROFILE, restoredProfile);
                }

                // Keep localStorage mirror aligned with native state
                if (restoredToken) safeSet(window.localStorage, LS_TOKEN, restoredToken);
                else safeRemove(window.localStorage, LS_TOKEN);

                if (restoredProfile) safeSet(window.localStorage, LS_PROFILE, restoredProfile);
                else safeRemove(window.localStorage, LS_PROFILE);

                var lastToken = safeGet(window.sessionStorage, KEY_TOKEN);
                var lastProfile = safeGet(window.sessionStorage, KEY_PROFILE);

                function postToNative(token, profile) {
                    var payload = JSON.stringify({ token: token, profile: profile });
                    try {
                        if (window.$NATIVE_MESSAGE_BRIDGE && typeof window.$NATIVE_MESSAGE_BRIDGE.postMessage === 'function') {
                            window.$NATIVE_MESSAGE_BRIDGE.postMessage(payload);
                        } else if (window.$LEGACY_JS_BRIDGE && typeof window.$LEGACY_JS_BRIDGE.syncSession === 'function') {
                            window.$LEGACY_JS_BRIDGE.syncSession(payload);
                        }
                    } catch (e) {}
                }

                function syncNow(force) {
                    var curToken = safeGet(window.sessionStorage, KEY_TOKEN);
                    var curProfile = safeGet(window.sessionStorage, KEY_PROFILE);
                    if (!force && curToken === lastToken && curProfile === lastProfile) return;

                    lastToken = curToken;
                    lastProfile = curProfile;

                    if (curToken) safeSet(window.localStorage, LS_TOKEN, curToken);
                    else safeRemove(window.localStorage, LS_TOKEN);

                    if (curProfile) safeSet(window.localStorage, LS_PROFILE, curProfile);
                    else safeRemove(window.localStorage, LS_PROFILE);

                    postToNative(curToken, curProfile);
                }

                // 2. Intercept sessionStorage mutations immediately
                Storage.prototype.setItem = function(key, value) {
                    origSetItem.call(this, key, value);
                    if (this === window.sessionStorage && (key === KEY_TOKEN || key === KEY_PROFILE)) {
                        syncNow(false);
                    }
                };

                Storage.prototype.removeItem = function(key) {
                    origRemoveItem.call(this, key);
                    if (this === window.sessionStorage && (key === KEY_TOKEN || key === KEY_PROFILE)) {
                        syncNow(false);
                    }
                };

                Storage.prototype.clear = function() {
                    origClear.call(this);
                    if (this === window.sessionStorage) {
                        syncNow(false);
                    }
                };

                // 3. Catch direct property assignments & flush on lifecycle transitions
                window.addEventListener('pagehide', function() { syncNow(false); });
                document.addEventListener('visibilitychange', function() {
                    if (document.visibilityState === 'hidden') syncNow(false);
                });
                window.setInterval(function() { syncNow(false); }, 1500);
            })();
        """.trimIndent()
    }

    private inner class LegacyJsBridge {
        @JavascriptInterface
        fun syncSession(payload: String) {
            mainHandler.post {
                val url = attachedWebView?.url ?: return@post
                if (!url.startsWith(AuroraConfig.ORIGIN)) return@post
                handleSyncPayload(payload)
            }
        }
    }

    companion object {
        private const val NATIVE_MESSAGE_BRIDGE = "AuroraNativeBridge"
        private const val LEGACY_JS_BRIDGE = "AuroraFallbackBridge"
    }
}
