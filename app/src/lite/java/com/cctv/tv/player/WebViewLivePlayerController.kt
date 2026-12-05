package com.cctv.tv.player

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.cctv.tv.data.YangshipinChannelParser
import com.cctv.tv.model.QualityOption
import com.cctv.tv.model.TvChannel

class WebViewLivePlayerController(
    private val webView: WebView,
    private val fullscreenContainer: FrameLayout,
    initialPreferredQualityFn: String,
    initialPreferredQualityLabel: String,
    private val callbacks: PlayerCallbacks,
) : LivePlayerController {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentUrl: String = YangshipinChannelParser.DEFAULT_CCTV13_URL
    private var loadGeneration: Int = 0
    private var pageReady: Boolean = false
    private var hasReportedPlayingForGen: Boolean = false
    private var lastExtractedSignature: String? = null
    private var preferredQualityFn: String = initialPreferredQualityFn
    private var preferredQualityLabel: String = initialPreferredQualityLabel
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var loadTimeoutPaused: Boolean = false
    private var wakeRecoveryPending: Boolean = false

    private val loadTimeoutRunnable = Runnable {
        callbacks.onStateChanged(PlaybackState.ERROR, "直播加载超时，请重试或切换其他频道")
    }

    init {
        configureWebView()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        webView.setBackgroundColor(Color.BLACK)
        webView.isFocusable = false
        webView.isFocusableInTouchMode = false
        webView.isVerticalScrollBarEnabled = false
        webView.isHorizontalScrollBarEnabled = false
        webView.overScrollMode = View.OVER_SCROLL_NEVER
        webView.setLayerType(View.LAYER_TYPE_NONE, null)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false

        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.userAgentString = YangshipinChannelParser.DESKTOP_USER_AGENT

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.addJavascriptInterface(PlayerJsBridge(), JS_BRIDGE_NAME)

        webView.webChromeClient = object : WebChromeClient() {
            override fun getDefaultVideoPoster(): Bitmap {
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(Color.BLACK)
                }
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) return
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                fullscreenContainer.removeAllViews()
                fullscreenContainer.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
                fullscreenContainer.visibility = View.VISIBLE
            }

            override fun onHideCustomView() {
                customView?.let { fullscreenContainer.removeView(it) }
                customView = null
                fullscreenContainer.visibility = View.GONE
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val uri = request?.url ?: return true
                return shouldBlockNavigation(uri)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                val uri = url?.let(Uri::parse) ?: return true
                return shouldBlockNavigation(uri)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                pageReady = false
                callbacks.onStateChanged(PlaybackState.LOADING, null)
                injectFullscreenAndBridgeScript()
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                injectFullscreenAndBridgeScript()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                pageReady = true
                injectFullscreenAndBridgeScript()
                mainHandler.postDelayed({ injectFullscreenAndBridgeScript() }, 800L)
                mainHandler.postDelayed({ injectFullscreenAndBridgeScript() }, 2000L)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    mainHandler.removeCallbacks(loadTimeoutRunnable)
                    val desc = error?.description?.toString()
                    callbacks.onStateChanged(PlaybackState.ERROR, desc)
                }
            }
        }
    }

    private fun shouldBlockNavigation(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            return true
        }

        val host = uri.host?.lowercase().orEmpty()
        return !isYangshipinHost(host)
    }

    private fun isYangshipinHost(host: String): Boolean {
        return host == "yangshipin.cn" || host.endsWith(".yangshipin.cn")
    }

    override fun loadTvHomeAutoCctv13() {
        loadFullPage(YangshipinChannelParser.DEFAULT_CCTV13_URL)
    }

    override fun switchToChannel(channel: TvChannel) {
        wakeRecoveryPending = false
        currentUrl = channel.liveUrl
        loadGeneration++
        hasReportedPlayingForGen = false
        val gen = loadGeneration
        mainHandler.removeCallbacks(loadTimeoutRunnable)
        callbacks.onStateChanged(PlaybackState.LOADING, null)

        if (!pageReady) {
            loadFullPage(channel.liveUrl, incrementGeneration = false)
            return
        }

        val switchJs = YangshipinBridgeScripts.buildSwitchChannelJs(
            generation = gen,
            channel = channel,
            notifyViaBridge = false,
        )
        webView.evaluateJavascript(switchJs) { rawResult ->
            val result = rawResult?.trim('"')
            if (result != "IN_PAGE") {
                loadFullPage(channel.liveUrl, incrementGeneration = false)
            } else {
                armLoadTimeout()
            }
        }
    }

    override fun selectQuality(option: QualityOption) {
        preferredQualityFn = option.fn
        preferredQualityLabel = option.label
        webView.evaluateJavascript(YangshipinBridgeScripts.buildSelectQualityJs(option)) { raw ->
            val result = raw?.trim('"').orEmpty()
            if (result != "SWITCHED") {

                Log.w(TAG, "selectQuality rejected by page: $result")
                callbacks.onQualityApplyFailed(option, result)
            }
        }
    }

    override fun reload() {
        loadFullPage(currentUrl)
    }

    override fun reconnect() {
        wakeRecoveryPending = true
        val cleaned = stripWakeParam(currentUrl)
        val bustUrl = buildBustUrl(cleaned)

        webView.settings.cacheMode = WebSettings.LOAD_NO_CACHE
        try {
            webView.clearCache(false)
        } catch (t: Throwable) {
            Log.w(TAG, "clearCache failed", t)
        }
        Log.i(TAG, "reconnect after wake: $bustUrl")
        loadFullPage(bustUrl)

        mainHandler.postDelayed(
            { webView.settings.cacheMode = WebSettings.LOAD_DEFAULT },
            WAKE_CACHE_RESET_MS,
        )
        currentUrl = cleaned
    }

    private fun stripWakeParam(url: String): String {
        return url.replace(Regex("[?&]__wake=\\d+"), "")
    }

    private fun buildBustUrl(url: String): String {
        val separator = if (url.contains('?')) "&" else "?"
        return url + separator + "__wake=" + System.currentTimeMillis()
    }

    private fun loadFullPage(url: String, incrementGeneration: Boolean = true) {
        if (incrementGeneration) loadGeneration++
        hasReportedPlayingForGen = false
        currentUrl = url
        pageReady = false
        mainHandler.removeCallbacks(loadTimeoutRunnable)
        callbacks.onStateChanged(PlaybackState.LOADING, null)
        webView.stopLoading()
        webView.loadUrl(url)
        armLoadTimeout(YangshipinBridgeScripts.INITIAL_LOAD_TIMEOUT_MS)
    }

    private fun armLoadTimeout(delayMs: Long = YangshipinBridgeScripts.LOAD_TIMEOUT_MS) {
        mainHandler.removeCallbacks(loadTimeoutRunnable)
        mainHandler.postDelayed(loadTimeoutRunnable, delayMs)
    }

    override fun onResume() {
        webView.onResume()
        webView.resumeTimers()
        if (pageReady) {
            injectFullscreenAndBridgeScript()
        }

        if (loadTimeoutPaused) {
            loadTimeoutPaused = false
            if (!hasReportedPlayingForGen) {
                armLoadTimeout()
            }
        }
    }

    override fun onPause() {
        mainHandler.removeCallbacks(loadTimeoutRunnable)
        loadTimeoutPaused = true
        webView.onPause()
    }

    override fun destroy() {
        mainHandler.removeCallbacksAndMessages(null)
        customViewCallback?.onCustomViewHidden()
        customView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
        }
        customView = null
        customViewCallback = null
        webView.removeJavascriptInterface(JS_BRIDGE_NAME)
        webView.stopLoading()
        webView.loadUrl("about:blank")
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
    }

    private fun injectFullscreenAndBridgeScript() {
        val generation = loadGeneration
        var js = "window.__yspBridge = window.$JS_BRIDGE_NAME;\n" +
            YangshipinBridgeScripts.buildCoreInjectJs(
                generation = generation,
                preferredFn = preferredQualityFn,
                preferredLabel = preferredQualityLabel,
            )
        if (wakeRecoveryPending) {
            js += "\n" + YangshipinBridgeScripts.buildWakeWatchdogJs(generation)
        }
        webView.evaluateJavascript(js, null)
    }

    private inner class PlayerJsBridge {
        @JavascriptInterface
        fun onChannelsJson(signature: String, json: String) {
            if (signature == lastExtractedSignature) return
            val parsed = YangshipinChannelParser.parseExtractedChannelsJson(json)
            if (parsed.isEmpty()) return
            lastExtractedSignature = signature
            mainHandler.post {
                if (!hasReportedPlayingForGen) {
                    armLoadTimeout()
                }
                callbacks.onChannelsExtracted(parsed)
            }
        }

        @JavascriptInterface
        fun onNowPlaying(pid: String, programTitle: String) {
            if (pid.isBlank() || programTitle.isBlank()) return
            mainHandler.post {
                callbacks.onNowPlayingUpdated(pid, programTitle)
            }
        }

        @JavascriptInterface
        fun onQualityState(activeFn: String, activeLabel: String, optionsJson: String) {
            val options = YangshipinChannelParser.parseQualityListJson(optionsJson)
            if (options.isEmpty() && activeLabel.isBlank()) return
            mainHandler.post {
                callbacks.onQualityStateChanged(activeFn, activeLabel, options)
            }
        }

        @JavascriptInterface
        fun onPlayerState(generation: Int, state: String, detail: String?) {
            mainHandler.post {
                if (generation != loadGeneration) return@post
                when (state) {
                    "PLAYING" -> {
                        hasReportedPlayingForGen = true
                        mainHandler.removeCallbacks(loadTimeoutRunnable)
                        callbacks.onStateChanged(PlaybackState.PLAYING, detail)
                    }
                    "BUFFERING" -> {

                        if (hasReportedPlayingForGen) {
                            mainHandler.removeCallbacks(loadTimeoutRunnable)
                        } else {
                            armLoadTimeout()
                        }
                        callbacks.onStateChanged(PlaybackState.BUFFERING, detail)
                    }
                    "VIP_REQUIRED" -> {
                        hasReportedPlayingForGen = true
                        mainHandler.removeCallbacks(loadTimeoutRunnable)
                        callbacks.onStateChanged(PlaybackState.VIP_REQUIRED, detail)
                    }
                    "QUALITY_FALLBACK" -> {
                        callbacks.onStateChanged(PlaybackState.QUALITY_FALLBACK, detail)
                    }
                    "ENGINE_UNSUPPORTED" -> {
                        hasReportedPlayingForGen = true
                        mainHandler.removeCallbacks(loadTimeoutRunnable)
                        callbacks.onStateChanged(PlaybackState.ERROR, detail)
                    }
                    "DIAGNOSTIC" -> {
                        Log.i(TAG, "bridge diag: $detail")
                    }
                    "ERROR" -> {
                        hasReportedPlayingForGen = true
                        mainHandler.removeCallbacks(loadTimeoutRunnable)
                        callbacks.onStateChanged(PlaybackState.ERROR, detail)
                    }
                    "WAKE_READY" -> {
                        wakeRecoveryPending = false
                        Log.i(TAG, "wake watchdog ready ($detail)")
                        callbacks.onWakeRecovered()
                    }
                    "WAKE_STALLED" -> {
                        wakeRecoveryPending = false
                        Log.w(TAG, "wake watchdog stalled ($detail)")
                        callbacks.onWakeStalled(detail.orEmpty())
                    }
                }
            }
        }
    }

    companion object {
        private const val JS_BRIDGE_NAME = "AndroidTvBridge"
        private const val TAG = "WebViewLivePlayer"
        private const val WAKE_CACHE_RESET_MS = 15_000L
    }
}
