package com.aurora.cinema

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.button.MaterialButton

/**
 * Main native shell for the Aurora cinema web app.
 *
 * Responsibilities:
 * - Edge-to-edge dark cinema noir chrome with safe-area insets (never overlaps notch/status bar)
 * - Branded splash / Render cold-start wake-up indicator + native dark offline/error screen
 * - Persistent sessionStorage auth sync via [AuthPersistenceBridge]
 * - True immersive fullscreen video playback with automatic landscape rotation
 * - Anti-popup & ad-redirect shield via [AdBlockFilter]
 * - Smart Back button flow: exit fullscreen -> close web modal (Escape) -> WebView back -> double-press exit
 */
class MainActivity : AppCompatActivity() {

    private lateinit var contentContainer: FrameLayout
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var splashOverlay: LinearLayout
    private lateinit var splashStatusText: TextView
    private lateinit var splashSubText: TextView
    private lateinit var errorOverlay: LinearLayout
    private lateinit var errorTitleText: TextView
    private lateinit var errorMessageText: TextView
    private lateinit var retryButton: MaterialButton

    private lateinit var authBridge: AuthPersistenceBridge
    private val mainHandler = Handler(Looper.getMainLooper())

    // Loading & error state
    private var hasInitialLoadCompleted = false
    private var hasLoadError = false
    private var isRendererGone = false
    private var lastRequestedUrl: String = AuroraConfig.BASE_URL

    // Fullscreen video state
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var previousOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    // Double-back-to-exit timestamp
    private var lastBackPressedAtMs: Long = 0L

    private val wakeUpStatusRunnable = Runnable {
        if (splashOverlay.visibility == View.VISIBLE && !hasLoadError) {
            splashStatusText.text = getString(R.string.splash_status_waking)
            splashSubText.visibility = View.VISIBLE
            splashSubText.animate()
                .alpha(1f)
                .setDuration(350L)
                .start()
        }
    }

    private val extendedWakeUpRunnable = Runnable {
        if (splashOverlay.visibility == View.VISIBLE && !hasLoadError) {
            splashStatusText.text = getString(R.string.splash_status_almost_ready)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Dark transparent system bars for crisp edge-to-edge on Android 8–15
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        setContentView(R.layout.activity_main)
        bindViews()
        applySafeAreaInsets()
        enforceDarkSystemBars()

        authBridge = AuthPersistenceBridge(this)
        configureWebView()
        setupBackNavigation()

        retryButton.setOnClickListener {
            if (isRendererGone) {
                recreate()
            } else {
                loadAurora(lastRequestedUrl)
            }
        }

        loadAurora(AuroraConfig.BASE_URL)
    }

    private fun bindViews() {
        contentContainer = findViewById(R.id.contentContainer)
        fullscreenContainer = findViewById(R.id.fullscreenContainer)
        webView = findViewById(R.id.webView)
        splashOverlay = findViewById(R.id.splashOverlay)
        splashStatusText = findViewById(R.id.splashStatusText)
        splashSubText = findViewById(R.id.splashSubText)
        errorOverlay = findViewById(R.id.errorOverlay)
        errorTitleText = findViewById(R.id.errorTitleText)
        errorMessageText = findViewById(R.id.errorMessageText)
        retryButton = findViewById(R.id.retryButton)
    }

    /**
     * Applies status bar, navigation bar, display cutout, and IME (keyboard) insets to
     * [contentContainer] so Aurora's navbar and UI never overlap the notch or gesture bar.
     * [fullscreenContainer] remains a sibling outside these insets for true edge-to-edge video.
     */
    private fun applySafeAreaInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(contentContainer) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            windowInsets
        }
        ViewCompat.requestApplyInsets(contentContainer)
    }

    private fun enforceDarkSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        webView.setBackgroundColor(getColor(R.color.aurora_background))
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        webView.overScrollMode = View.OVER_SCROLL_NEVER
        webView.isVerticalScrollBarEnabled = false
        webView.isHorizontalScrollBarEnabled = false

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = false
            displayZoomControls = false
            setSupportZoom(false)
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

            // Strip the "; wv" WebView marker so third-party embed players treat this like mobile Chrome
            val defaultUa = userAgentString ?: ""
            userAgentString = defaultUa.replace("; wv)", ")").replace("Version/4.0 ", "")
        }

        // Persistent cookies + third-party cookies for embedded streaming players
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        // Attach persistent sessionStorage <-> SharedPreferences auth bridge
        authBridge.attach(webView)

        webView.webViewClient = AuroraWebViewClient()
        webView.webChromeClient = AuroraWebChromeClient()
    }

    private fun loadAurora(url: String) {
        val target = if (AdBlockFilter.isAuroraUrl(Uri.parse(url))) url else AuroraConfig.BASE_URL
        lastRequestedUrl = target

        if (!isNetworkAvailable()) {
            showOfflineError()
            return
        }

        hasLoadError = false
        showSplashOverlay()
        webView.loadUrl(target)
    }

    // -------------------------------------------------------------------------
    // Splash / Server Wake-Up & Native Error Overlays
    // -------------------------------------------------------------------------

    private fun showSplashOverlay() {
        cancelWakeUpTimers()
        errorOverlay.visibility = View.GONE
        splashStatusText.text = getString(R.string.splash_status_connecting)
        splashSubText.alpha = 0f
        splashSubText.visibility = View.INVISIBLE
        splashOverlay.alpha = 1f
        splashOverlay.visibility = View.VISIBLE

        mainHandler.postDelayed(wakeUpStatusRunnable, AuroraConfig.SPLASH_WAKEUP_DELAY_MS)
        mainHandler.postDelayed(extendedWakeUpRunnable, AuroraConfig.SPLASH_EXTENDED_DELAY_MS)
    }

    private fun revealWebView() {
        if (hasLoadError) return
        cancelWakeUpTimers()
        hasInitialLoadCompleted = true
        errorOverlay.visibility = View.GONE
        webView.visibility = View.VISIBLE

        if (splashOverlay.visibility == View.VISIBLE) {
            splashOverlay.animate()
                .alpha(0f)
                .setDuration(260L)
                .withEndAction {
                    splashOverlay.visibility = View.GONE
                    splashOverlay.alpha = 1f
                }
                .start()
        }
    }

    private fun showOfflineError() {
        hasLoadError = true
        cancelWakeUpTimers()
        webView.visibility = View.INVISIBLE
        splashOverlay.visibility = View.GONE
        errorTitleText.text = getString(R.string.error_title_offline)
        errorMessageText.text = getString(R.string.error_message_offline)
        errorOverlay.visibility = View.VISIBLE
    }

    private fun showServerError(httpStatusCode: Int? = null) {
        hasLoadError = true
        cancelWakeUpTimers()
        webView.visibility = View.INVISIBLE
        splashOverlay.visibility = View.GONE

        if (httpStatusCode != null) {
            errorTitleText.text = getString(R.string.error_title_http)
            errorMessageText.text = getString(R.string.error_message_http, httpStatusCode)
        } else if (!isNetworkAvailable()) {
            errorTitleText.text = getString(R.string.error_title_offline)
            errorMessageText.text = getString(R.string.error_message_offline)
        } else {
            errorTitleText.text = getString(R.string.error_title_server)
            errorMessageText.text = getString(R.string.error_message_server)
        }
        errorOverlay.visibility = View.VISIBLE
    }

    private fun cancelWakeUpTimers() {
        mainHandler.removeCallbacks(wakeUpStatusRunnable)
        mainHandler.removeCallbacks(extendedWakeUpRunnable)
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    // -------------------------------------------------------------------------
    // Fullscreen Video & Immersive Landscape Handling
    // -------------------------------------------------------------------------

    private fun enterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            callback.onCustomViewHidden()
            return
        }

        customView = view
        customViewCallback = callback
        previousOrientation = requestedOrientation

        fullscreenContainer.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        fullscreenContainer.visibility = View.VISIBLE
        contentContainer.visibility = View.INVISIBLE

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }

        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    private fun exitFullscreen() {
        val view = customView ?: return

        fullscreenContainer.removeView(view)
        fullscreenContainer.visibility = View.GONE
        contentContainer.visibility = View.VISIBLE

        customViewCallback?.onCustomViewHidden()
        customView = null
        customViewCallback = null

        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            show(WindowInsetsCompat.Type.systemBars())
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        requestedOrientation = previousOrientation
        ViewCompat.requestApplyInsets(contentContainer)
    }

    // -------------------------------------------------------------------------
    // Android Back Button Navigation
    // -------------------------------------------------------------------------

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // 1. Always exit video fullscreen first
                if (customView != null) {
                    exitFullscreen()
                    return
                }

                // If splash or error overlay is up, handle double-press exit directly
                if (errorOverlay.visibility == View.VISIBLE || !hasInitialLoadCompleted) {
                    handleDoubleBackExit()
                    return
                }

                // 2. Dispatch Escape key to close any open modal/overlay in the Aurora web app
                dispatchEscapeToCloseModal { modalClosed ->
                    if (modalClosed) return@dispatchEscapeToCloseModal

                    // Otherwise navigate WebView history back if available
                    if (webView.canGoBack()) {
                        webView.goBack()
                    } else {
                        // 3. Double-press confirmation before closing the app
                        handleDoubleBackExit()
                    }
                }
            }
        })
    }

    /**
     * Dispatches an `Escape` KeyboardEvent into the Aurora document to close any active modal,
     * detail sheet, or player overlay. Reports `true` if a modal/overlay was open or the page
     * explicitly handled the Escape event.
     */
    private fun dispatchEscapeToCloseModal(onResult: (Boolean) -> Unit) {
        val script = """
            (function() {
                try {
                    function isVisible(el) {
                        if (!el) return false;
                        var style = window.getComputedStyle(el);
                        if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') {
                            return false;
                        }
                        var rect = el.getBoundingClientRect();
                        return rect.width > 0 && rect.height > 0;
                    }

                    function hasOpenModal() {
                        var selectors = [
                            '[role="dialog"]',
                            '[aria-modal="true"]',
                            'dialog[open]',
                            '.modal.open',
                            '.modal.active',
                            '.modal.show',
                            '[data-modal="open"]',
                            '[data-state="open"][role="dialog"]',
                            '.player-overlay',
                            '.player-modal',
                            '.detail-modal',
                            '.details-modal',
                            '.search-modal',
                            '.modal-backdrop'
                        ];
                        for (var i = 0; i < selectors.length; i++) {
                            var nodes = document.querySelectorAll(selectors[i]);
                            for (var j = 0; j < nodes.length; j++) {
                                if (isVisible(nodes[j])) return true;
                            }
                        }
                        // Fallback heuristic: visible fixed fullscreen backdrop/overlay with high z-index
                        var allFixed = document.querySelectorAll('div, section, aside');
                        var vw = window.innerWidth;
                        var vh = window.innerHeight;
                        for (var k = 0; k < allFixed.length; k++) {
                            var el = allFixed[k];
                            var st = window.getComputedStyle(el);
                            if (st.position === 'fixed') {
                                var z = parseInt(st.zIndex, 10);
                                if (!isNaN(z) && z >= 40 && isVisible(el)) {
                                    var r = el.getBoundingClientRect();
                                    if (r.width >= vw * 0.85 && r.height >= vh * 0.65) {
                                        var tag = el.tagName.toLowerCase();
                                        if (tag !== 'header' && tag !== 'nav') return true;
                                    }
                                }
                            }
                        }
                        return false;
                    }

                    var hadModal = hasOpenModal();
                    var evInit = {
                        key: 'Escape',
                        code: 'Escape',
                        keyCode: 27,
                        which: 27,
                        bubbles: true,
                        cancelable: true
                    };
                    // Dispatch once on the active element/body so it bubbles naturally to document & window
                    var target = document.activeElement || document.body || document;
                    var keyDown = new KeyboardEvent('keydown', evInit);
                    var notCancelled = target.dispatchEvent(keyDown);
                    target.dispatchEvent(new KeyboardEvent('keyup', evInit));

                    return (hadModal || !notCancelled) ? 'handled' : 'unhandled';
                } catch (e) {
                    return 'unhandled';
                }
            })();
        """.trimIndent()

        webView.evaluateJavascript(script) { result ->
            val handled = result?.trim('"') == "handled"
            onResult(handled)
        }
    }

    private fun handleDoubleBackExit() {
        val now = System.currentTimeMillis()
        if (now - lastBackPressedAtMs <= AuroraConfig.DOUBLE_BACK_EXIT_WINDOW_MS) {
            finish()
        } else {
            lastBackPressedAtMs = now
            Toast.makeText(this, R.string.press_back_again_to_exit, Toast.LENGTH_SHORT).show()
        }
    }

    // -------------------------------------------------------------------------
    // WebViewClient & WebChromeClient
    // -------------------------------------------------------------------------

    private inner class AuroraWebViewClient : WebViewClient() {

        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest
        ): Boolean {
            val uri = request.url ?: return true

            if (request.isForMainFrame) {
                // Allow navigation strictly within the Aurora host; silently block external ad redirects
                return if (AdBlockFilter.isAuroraUrl(uri)) {
                    lastRequestedUrl = uri.toString()
                    false
                } else {
                    true
                }
            }

            // Subframe (e.g., video embed iframe): block non-HTTP hijack schemes & known ad networks
            return !AdBlockFilter.isAllowedSubframeUrl(uri)
        }

        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest
        ): WebResourceResponse? {
            if (!request.isForMainFrame && AdBlockFilter.shouldBlockSubresource(request.url)) {
                return AdBlockFilter.emptyBlockedResponse()
            }
            return super.shouldInterceptRequest(view, request)
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            super.onPageStarted(view, url, favicon)
            authBridge.onPageStarted(view, url)
        }

        override fun onPageCommitVisible(view: WebView, url: String?) {
            super.onPageCommitVisible(view, url)
            if (!hasLoadError && url != null && url.startsWith(AuroraConfig.ORIGIN)) {
                revealWebView()
            }
        }

        override fun onPageFinished(view: WebView, url: String?) {
            super.onPageFinished(view, url)
            CookieManager.getInstance().flush()
            if (!hasLoadError && url != null && url.startsWith(AuroraConfig.ORIGIN)) {
                revealWebView()
            }
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError
        ) {
            if (!request.isForMainFrame) return
            // Ignore benign aborts triggered when a new navigation supersedes an in-flight one
            val desc = error.description?.toString() ?: ""
            if (desc.contains("ERR_ABORTED", ignoreCase = true)) return
            showServerError()
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse
        ) {
            if (!request.isForMainFrame) return
            if (errorResponse.statusCode >= 500) {
                showServerError(errorResponse.statusCode)
            }
        }

        override fun onRenderProcessGone(
            view: WebView,
            detail: RenderProcessGoneDetail
        ): Boolean {
            // Mark renderer dead so Retry cleanly recreates the Activity & WebView
            isRendererGone = true
            showServerError()
            return true
        }
    }

    private inner class AuroraWebChromeClient : WebChromeClient() {

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (view == null || callback == null) return
            enterFullscreen(view, callback)
        }

        override fun onHideCustomView() {
            exitFullscreen()
        }

        /**
         * Anti-Popup Shield: blocks unprompted popup windows / ad tabs triggered by
         * third-party video embed iframes (`window.open`, `target="_blank"`).
         */
        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message?
        ): Boolean {
            // Only allow if the user explicitly tapped a link pointing back to Aurora itself
            val extraUrl = view?.hitTestResult?.extra
            if (isUserGesture && !extraUrl.isNullOrBlank()) {
                val uri = Uri.parse(extraUrl)
                if (AdBlockFilter.isAuroraUrl(uri)) {
                    view.loadUrl(extraUrl)
                }
            }
            return false
        }

        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            super.onProgressChanged(view, newProgress)
            if (!hasLoadError && !hasInitialLoadCompleted && newProgress >= 92) {
                val currentUrl = view?.url
                if (currentUrl != null && currentUrl.startsWith(AuroraConfig.ORIGIN)) {
                    revealWebView()
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Activity Lifecycle
    // -------------------------------------------------------------------------

    override fun onResume() {
        super.onResume()
        webView.onResume()
        webView.resumeTimers()
        if (customView != null) {
            WindowCompat.getInsetsController(window, window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onPause() {
        authBridge.syncFromWebView(webView)
        CookieManager.getInstance().flush()
        webView.onPause()
        super.onPause()
    }

    override fun onStop() {
        authBridge.syncFromWebView(webView)
        CookieManager.getInstance().flush()
        super.onStop()
    }

    override fun onDestroy() {
        cancelWakeUpTimers()
        if (customView != null) {
            exitFullscreen()
        }
        authBridge.detach()
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.destroy()
        super.onDestroy()
    }
}
