package com.cctv.tv.player

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.cctv.tv.data.AppPreferences
import com.cctv.tv.data.YangshipinChannelParser
import com.cctv.tv.model.QualityOption
import com.cctv.tv.model.TvChannel
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError

class GeckoLivePlayerController(
    private val appContext: Context,
    private val geckoView: GeckoView,
    initialPreferredQualityFn: String,
    initialPreferredQualityLabel: String,
    private val callbacks: PlayerCallbacks,
) : LivePlayerController {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val runtime: GeckoRuntime = getOrCreateRuntime(appContext)
    private val session: GeckoSession

    private var currentUrl: String = YangshipinChannelParser.DEFAULT_CCTV13_URL
    private var loadGeneration: Int = 0
    private var pageReady: Boolean = false
    private var extensionReady: Boolean = false
    private var pendingLoadUrl: String? = null
    private var activePort: WebExtension.Port? = null
    private var hasReportedPlayingForGen: Boolean = false
    private var lastExtractedSignature: String? = null
    private var preferredQualityFn: String = initialPreferredQualityFn
    private var preferredQualityLabel: String = initialPreferredQualityLabel
    private var pendingSwitchFallbackRunnable: Runnable? = null
    private var lastSelfStopAt: Long = 0L
    private var loadTimeoutPaused: Boolean = false
    private var wakeRecoveryPending: Boolean = false

    private val loadTimeoutRunnable = Runnable {
        callbacks.onStateChanged(PlaybackState.ERROR, "直播加载超时，请重试或切换其他频道")
    }

    init {
        geckoView.isFocusable = false
        geckoView.isFocusableInTouchMode = false
        geckoView.setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW)

        val sessionSettings = GeckoSessionSettings.Builder()
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
            .userAgentOverride(FIREFOX_DESKTOP_USER_AGENT)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
            .useTrackingProtection(false)
            .build()

        session = GeckoSession(sessionSettings)
        configureDelegates()
        session.open(runtime)
        geckoView.setSession(session)
        installBuiltInBridgeExtension()
    }

    private fun configureDelegates() {
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny> {
                if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) {
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                val uri = Uri.parse(request.uri)
                val scheme = uri.scheme?.lowercase().orEmpty()
                if (scheme == "about" || scheme == "blob" || scheme == "data") {
                    return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                }
                if (scheme != "http" && scheme != "https") {
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                val host = uri.host?.lowercase().orEmpty()
                return if (isYangshipinHost(host)) {
                    GeckoResult.fromValue(AllowOrDeny.ALLOW)
                } else {
                    GeckoResult.fromValue(AllowOrDeny.DENY)
                }
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError,
            ): GeckoResult<String>? {

                if (SystemClock.elapsedRealtime() - lastSelfStopAt < 1500L) {
                    Log.i(TAG, "ignore self-caused load error code=${error.code}")
                    return null
                }
                mainHandler.post {
                    mainHandler.removeCallbacks(loadTimeoutRunnable)
                    callbacks.onStateChanged(
                        PlaybackState.ERROR,
                        "页面加载失败（错误码 ${error.code}），请检查网络后重试",
                    )
                }
                return null
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                pageReady = false
                callbacks.onStateChanged(PlaybackState.LOADING, null)
                injectFullscreenAndBridgeScript()
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                pageReady = success
                if (success) {
                    injectFullscreenAndBridgeScript()
                    mainHandler.postDelayed({ injectFullscreenAndBridgeScript() }, 800L)
                    mainHandler.postDelayed({ injectFullscreenAndBridgeScript() }, 2000L)
                }
            }
        }

        session.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onContentPermissionRequest(
                session: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission,
            ): GeckoResult<Int> {
                return when (perm.permission) {
                    GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
                    GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE,
                    -> GeckoResult.fromValue(
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW,
                    )
                    else -> GeckoResult.fromValue(
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY,
                    )
                }
            }
        }
    }

    private fun isYangshipinHost(host: String): Boolean {

        return host == "yangshipin.cn" || host.endsWith(".yangshipin.cn")
    }

    private fun installBuiltInBridgeExtension() {
        val messageDelegate = object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                activePort = port
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        val payload = message as? JSONObject ?: return
                        handleBridgeMessage(payload)
                    }

                    override fun onDisconnect(port: WebExtension.Port) {
                        if (activePort === port) {
                            activePort = null
                        }
                    }
                })
                injectFullscreenAndBridgeScript()
            }
        }

        runtime.webExtensionController
            .ensureBuiltIn(EXTENSION_LOCATION, EXTENSION_ID)
            .accept(
                { extension ->
                    if (extension != null) {
                        session.webExtensionController.setMessageDelegate(
                            extension,
                            messageDelegate,
                            NATIVE_APP_NAME,
                        )
                    }
                    extensionReady = true
                    val queuedUrl = pendingLoadUrl
                    pendingLoadUrl = null
                    if (queuedUrl != null) {
                        session.loadUri(queuedUrl)
                    }
                },
                { error ->
                    Log.e(TAG, "Failed to install built-in bridge extension", error)
                    extensionReady = true
                    pendingLoadUrl = null

                    callbacks.onStateChanged(
                        PlaybackState.ERROR,
                        "内置播放内核初始化失败，请重启应用或改用 lite 轻量版",
                    )
                },
            )
    }

    private fun handleBridgeMessage(payload: JSONObject) {
        when (payload.optString("method")) {
            "onBridgeReady" -> {
                injectFullscreenAndBridgeScript()
            }
            "onChannelsJson" -> {
                val signature = payload.optString("signature")
                val json = payload.optString("json")
                if (signature.isBlank() || signature == lastExtractedSignature) return
                val parsed = YangshipinChannelParser.parseExtractedChannelsJson(json)
                if (parsed.isEmpty()) return
                lastExtractedSignature = signature
                mainHandler.post {
                    if (!hasReportedPlayingForGen) {
                        mainHandler.removeCallbacks(loadTimeoutRunnable)
                        mainHandler.postDelayed(
                            loadTimeoutRunnable,
                            YangshipinBridgeScripts.LOAD_TIMEOUT_MS,
                        )
                    }
                    callbacks.onChannelsExtracted(parsed)
                }
            }
            "onNowPlaying" -> {
                val pid = payload.optString("pid")
                val programTitle = payload.optString("programTitle")
                if (pid.isBlank() || programTitle.isBlank()) return
                mainHandler.post {
                    callbacks.onNowPlayingUpdated(pid, programTitle)
                }
            }
            "onQualityState" -> {
                val activeFn = payload.optString("activeFn")
                val activeLabel = payload.optString("activeLabel")
                val optionsJson = payload.optString("optionsJson")
                val options = YangshipinChannelParser.parseQualityListJson(optionsJson)
                if (options.isEmpty() && activeLabel.isBlank()) return
                mainHandler.post {
                    callbacks.onQualityStateChanged(activeFn, activeLabel, options)
                }
            }
            "onPlayerState" -> {
                val generation = payload.optInt("generation", -1)
                val state = payload.optString("state")
                val detail = payload.optString("detail").takeIf { it.isNotBlank() }
                Log.i(TAG, "onPlayerState gen=$generation state=$state detail=$detail")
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
            "onSwitchResult" -> {
                val generation = payload.optInt("generation", -1)
                val result = payload.optString("result")
                mainHandler.post {
                    if (generation != loadGeneration) return@post
                    pendingSwitchFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                    pendingSwitchFallbackRunnable = null
                    if (result != "IN_PAGE") {
                        loadFullPage(currentUrl, incrementGeneration = false)
                    } else {

                        armLoadTimeout()
                    }
                }
            }
        }
    }

    override fun loadTvHomeAutoStart() {
        loadFullPage(YangshipinChannelParser.buildTvHomeUrl(AppPreferences.startPid(appContext)))
    }

    override fun switchToChannel(channel: TvChannel) {
        wakeRecoveryPending = false
        currentUrl = channel.liveUrl
        loadGeneration++
        hasReportedPlayingForGen = false
        val gen = loadGeneration
        mainHandler.removeCallbacks(loadTimeoutRunnable)
        pendingSwitchFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSwitchFallbackRunnable = null
        callbacks.onStateChanged(PlaybackState.LOADING, null)

        val port = activePort
        if (!pageReady || port == null) {
            loadFullPage(channel.liveUrl, incrementGeneration = false)
            return
        }

        val switchJs = YangshipinBridgeScripts.buildSwitchChannelJs(
            generation = gen,
            channel = channel,
            notifyViaBridge = true,
        )
        postEval(port, switchJs)

        val fallback = Runnable {
            pendingSwitchFallbackRunnable = null
            if (gen == loadGeneration && !hasReportedPlayingForGen) {
                loadFullPage(channel.liveUrl, incrementGeneration = false)
            }
        }
        pendingSwitchFallbackRunnable = fallback
        mainHandler.postDelayed(fallback, 2200L)
    }

    override fun selectQuality(option: QualityOption) {
        preferredQualityFn = option.fn
        preferredQualityLabel = option.label
        val port = activePort
        if (port == null) {

            Log.w(TAG, "selectQuality ignored: bridge port not ready")
            callbacks.onQualityApplyFailed(option, "BRIDGE_NOT_READY")
            return
        }
        postEval(port, YangshipinBridgeScripts.buildSelectQualityJs(option))
    }

    override fun reload() {
        loadFullPage(currentUrl)
    }

    override fun reconnect() {
        wakeRecoveryPending = true
        val cleaned = stripWakeParam(currentUrl)
        val bustUrl = buildBustUrl(cleaned)
        Log.i(TAG, "reconnect after wake: $bustUrl")
        loadFullPage(bustUrl)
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
        pendingSwitchFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSwitchFallbackRunnable = null
        callbacks.onStateChanged(PlaybackState.LOADING, null)

        if (extensionReady) {
            lastSelfStopAt = SystemClock.elapsedRealtime()
            session.stop()
            session.loadUri(url)
        } else {
            pendingLoadUrl = url
        }
        armLoadTimeout(GECKO_INITIAL_LOAD_TIMEOUT_MS)
    }

    private fun armLoadTimeout(delayMs: Long = YangshipinBridgeScripts.LOAD_TIMEOUT_MS) {
        mainHandler.removeCallbacks(loadTimeoutRunnable)
        mainHandler.postDelayed(loadTimeoutRunnable, delayMs)
    }

    override fun onResume() {
        session.setActive(true)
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
        session.setActive(false)
    }

    override fun destroy() {
        mainHandler.removeCallbacksAndMessages(null)
        try {
            activePort?.disconnect()
        } catch (_: Throwable) {
        }
        activePort = null
        geckoView.releaseSession()
        session.close()
    }

    private fun injectFullscreenAndBridgeScript() {
        val port = activePort ?: return
        var fullJs = GECKO_PAGE_BRIDGE_ADAPTER_JS + "\n" +
            YangshipinBridgeScripts.buildCoreInjectJs(
                generation = loadGeneration,
                preferredFn = preferredQualityFn,
                preferredLabel = preferredQualityLabel,
            )
        if (wakeRecoveryPending) {
            fullJs += "\n" + YangshipinBridgeScripts.buildWakeWatchdogJs(loadGeneration)
        }
        postEval(port, fullJs)
    }

    private fun postEval(port: WebExtension.Port, jsCode: String) {
        try {
            val msg = JSONObject().apply {
                put("type", "EVAL")
                put("code", jsCode)
            }
            port.postMessage(msg)
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to post eval to GeckoView port", e)
        }
    }

    companion object {
        private const val TAG = "GeckoLivePlayer"
        private const val GECKO_INITIAL_LOAD_TIMEOUT_MS = 65_000L
        private const val EXTENSION_LOCATION = "resource://android/assets/ysp_bridge/"
        private const val EXTENSION_ID = "ysp-bridge@cctv.tv"
        private const val NATIVE_APP_NAME = "yspBridge"
        private const val FIREFOX_DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:143.0) Gecko/20100101 Firefox/143.0"

        @Volatile
        private var sharedRuntime: GeckoRuntime? = null

        private fun getOrCreateRuntime(appContext: Context): GeckoRuntime {
            return sharedRuntime ?: synchronized(this) {
                sharedRuntime ?: GeckoRuntime.create(
                    appContext,
                    GeckoRuntimeSettings.Builder()
                        .javaScriptEnabled(true)
                        .consoleOutput(true)
                        .aboutConfigEnabled(false)
                        .build(),
                ).also { sharedRuntime = it }
            }
        }

        private val GECKO_PAGE_BRIDGE_ADAPTER_JS = """            (function() {
                if (window.__yspGeckoBridgeInstalled) return;
                window.__yspGeckoBridgeInstalled = true;
                function send(method, payload) {
                    try {
                        payload.__yspFromPage = true;
                        payload.method = method;
                        window.postMessage(payload, '*');
                    } catch (e) {}
                }
                window.__yspBridge = {
                    onChannelsJson: function(signature, json) {
                        send('onChannelsJson', {
                            signature: String(signature || ''),
                            json: String(json || '')
                        });
                    },
                    onNowPlaying: function(pid, programTitle) {
                        send('onNowPlaying', {
                            pid: String(pid || ''),
                            programTitle: String(programTitle || '')
                        });
                    },
                    onQualityState: function(activeFn, activeLabel, optionsJson) {
                        send('onQualityState', {
                            activeFn: String(activeFn || ''),
                            activeLabel: String(activeLabel || ''),
                            optionsJson: String(optionsJson || '')
                        });
                    },
                    onPlayerState: function(generation, state, detail) {
                        send('onPlayerState', {
                            generation: Number(generation || 0),
                            state: String(state || ''),
                            detail: String(detail || '')
                        });
                    },
                    onSwitchResult: function(generation, result) {
                        send('onSwitchResult', {
                            generation: Number(generation || 0),
                            result: String(result || '')
                        });
                    }
                };
            })();
""".trimIndent()
    }
}
