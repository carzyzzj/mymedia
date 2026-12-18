package com.cctv.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import coil.load
import com.cctv.tv.data.AppPreferences
import com.cctv.tv.data.BridgeProfileStore
import com.cctv.tv.data.YangshipinChannelParser
import com.cctv.tv.databinding.ActivityMainBinding
import com.cctv.tv.model.ChannelCategory
import com.cctv.tv.model.QualityOption
import com.cctv.tv.model.TvChannel
import com.cctv.tv.player.LivePlayerController
import com.cctv.tv.player.PlatformPlayerFactory
import com.cctv.tv.player.PlaybackState
import com.cctv.tv.player.PlayerCallbacks
import com.cctv.tv.ui.ChannelListAdapter
import com.cctv.tv.ui.ChannelNavigator
import com.cctv.tv.ui.QualityListAdapter
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private enum class WakeRecoveryState { NONE, RECONNECTING, REBUILDING }

    private lateinit var binding: ActivityMainBinding
    private lateinit var playerController: LivePlayerController
    private lateinit var channelAdapter: ChannelListAdapter
    private lateinit var channelLayoutManager: LinearLayoutManager
    private lateinit var qualityAdapter: QualityListAdapter

    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var touchDetector: GestureDetector

    /** 触屏设备（手机平板）走触摸交互；电视盒子上只有遥控器，保持焦点导航 */
    private val isTouchDevice: Boolean by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }

    private val touchUi: Boolean
        get() = isTouchDevice || !BuildConfig.IS_TV

    private var allChannels: List<TvChannel> = emptyList()
    private var currentChannelIndex: Int = -1
    private var activeDrawerCategory: ChannelCategory = ChannelCategory.CCTV
    private var drawerVisibleChannels: List<TvChannel> = emptyList()
    private var drawerFocusedPosition: Int = 0
    private var isDrawerOpen: Boolean = false
    private var hasInitializedAutoPlay: Boolean = false

    /** 冷启动时用于打开页面的 pid（上次记住的默认频道），切换判断要用它做基准 */
    private var launchStartPid: String = ""

    private var availableQualities: List<QualityOption> = emptyList()
    private var activeQualityFn: String = ""
    private var currentQualityLabel: String = ""
    private var qualityFocusedPosition: Int = 0
    private var isQualityMenuOpen: Boolean = false

    private var qualityMenuSettingIndex: Int = -1

    private val menuSettingRows: List<View> by lazy {
        buildList<View> {
            add(binding.bootAutoStartRow)
            add(binding.keepAliveRow)
            add(binding.wakeRefreshRow)
            add(binding.configUpdateRow)
            // 老人版默认是桌面且守护常开，得留一个进系统设置的入口
            if (BuildConfig.IS_ELDER) add(binding.systemSettingsRow)
        }
    }

    /** 刚从系统设置回来时不要触发「唤醒刷新」，否则播放会被重载 */
    private var openedSystemSettings: Boolean = false

    private var isActivityResumed: Boolean = false
    private var screenOffAtElapsed: Long = 0L
    private var pausedAtElapsed: Long = 0L
    private var pendingWakeRefresh: Boolean = false
    private var lastWakeRefreshAt: Long = 0L
    private var sleepWakeReceiverRegistered: Boolean = false

    private var wakeRecoveryState: WakeRecoveryState = WakeRecoveryState.NONE
    private var wakeRebuildAttempted: Boolean = false

    private val wakeTimeoutRunnable = Runnable { onWakeRecoveryTimeout() }

    private var confirmedQualityFn: String = ""
    private var pendingQualityOption: QualityOption? = null
    private var rollbackQualityOption: QualityOption? = null

    private var pendingSwitchRunnable: Runnable? = null
    private var lastBackPressedAtMs: Long = 0L

    private val numberZapBuffer = StringBuilder()
    private val commitNumberZapRunnable = Runnable { commitNumberZap() }
    private val hideOsdRunnable = Runnable { hideOsdBanner() }
    private val hideNoticeRunnable = Runnable {
        binding.noticePillText.animate().alpha(0f).setDuration(200L).withEndAction {
            binding.noticePillText.visibility = View.GONE
            binding.noticePillText.alpha = 1f
        }.start()
    }

    private val qualityConfirmTimeoutRunnable = Runnable {
        val pending = pendingQualityOption
        if (pending != null) {
            pendingQualityOption = null
            if (confirmedQualityFn != pending.fn) {
                revertQualitySelection(getString(R.string.quality_unavailable_format, pending.label))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BridgeProfileStore.init(applicationContext)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyFullscreenImmersiveMode()
        if (intent?.getBooleanExtra(EXTRA_LAUNCHED_FROM_BOOT, false) == true) {
            Log.i(TAG, "launched from boot receiver")
        }
        if (intent?.getBooleanExtra(EXTRA_LAUNCHED_BY_GUARD, false) == true) {
            Log.i(TAG, "relaunched by keep-alive guard")
        }
        setupPlayer()
        setupChannelDrawer()
        setupQualityMenu()
        setupControls()
        registerSleepWakeReceiver()
        registerNetworkRecovery()
        startAppWithYangshipinCctv13()
        refreshBridgeProfileIfEnabled()
    }

    private fun refreshBridgeProfileIfEnabled() {
        if (!AppPreferences.isConfigAutoUpdateEnabled(this)) return
        if (!BridgeProfileStore.isRemoteEnabled()) return
        Thread {
            val result = BridgeProfileStore.refreshFromRemote(applicationContext)
            if (result == BridgeProfileStore.RefreshResult.UPDATED) {
                AppPreferences.setConfigUpdatedAt(applicationContext, System.currentTimeMillis())
                runOnUiThread {
                    bindMenuSettingRows()
                    showNotice(
                        getString(
                            R.string.config_update_applied_notice,
                            BridgeProfileStore.current().generatedAt.take(10),
                        ),
                    )
                    if (allChannels.isNotEmpty()) startAppWithYangshipinCctv13()
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private val sleepWakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOffAtElapsed = SystemClock.elapsedRealtime()
                }
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT,
                -> {
                    if (screenOffAtElapsed <= 0L) return
                    val slept = SystemClock.elapsedRealtime() - screenOffAtElapsed
                    if (slept < WAKE_MIN_SLEEP_MS) return
                    if (isActivityResumed) {
                        refreshPlaybackAfterWake()
                    } else {
                        pendingWakeRefresh = true
                    }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyFullscreenImmersiveMode()
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        applyFullscreenImmersiveMode()
        playerController.onResume()
        syncKeepAliveService()

        if (openedSystemSettings) {
            // 从系统设置回来：守护立刻恢复，但别触发播放刷新
            openedSystemSettings = false
            KeepAliveService.clearGuardPause()
            pausedAtElapsed = 0L
            pendingWakeRefresh = false
        }

        val pausedFor = if (pausedAtElapsed > 0L) {
            SystemClock.elapsedRealtime() - pausedAtElapsed
        } else {
            0L
        }
        val shouldRefresh = pendingWakeRefresh || pausedFor >= BACKGROUND_REFRESH_MS
        pendingWakeRefresh = false
        if (shouldRefresh && AppPreferences.isRefreshOnWakeEnabled(this)) {

            binding.root.post { refreshPlaybackAfterWake() }
        }
    }

    override fun onPause() {
        super.onPause()
        isActivityResumed = false
        pausedAtElapsed = SystemClock.elapsedRealtime()
        playerController.onPause()
    }

    /** 守护开关和通知一起同步，避免开关打开却没服务在跑 */
    private fun syncKeepAliveService() {
        if (AppPreferences.isKeepAliveEnabled(this)) {
            KeepAliveService.startKeepAlive(this)
        } else {
            KeepAliveService.stopKeepAlive(this)
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        unregisterSleepWakeReceiver()
        unregisterNetworkRecovery()
        cancelAutoRetry()
        playerController.destroy()
        super.onDestroy()
    }

    private fun registerSleepWakeReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(
            this,
            sleepWakeReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        sleepWakeReceiverRegistered = true
    }

    private fun unregisterSleepWakeReceiver() {
        if (!sleepWakeReceiverRegistered) return
        sleepWakeReceiverRegistered = false
        try {
            unregisterReceiver(sleepWakeReceiver)
        } catch (t: Throwable) {
            Log.w(TAG, "unregister sleep/wake receiver failed", t)
        }
    }

    private fun refreshPlaybackAfterWake() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastWakeRefreshAt < WAKE_REFRESH_DEBOUNCE_MS) return
        lastWakeRefreshAt = now

        if (isQualityMenuOpen) closeQualityMenu()
        if (isDrawerOpen) closeChannelDrawer()
        hideErrorOverlay()
        hideOsdBanner()

        val channel = allChannels.getOrNull(currentChannelIndex)
        if (channel == null) {
            Log.i(TAG, "wake: no channel yet, start over")
            startAppWithYangshipinCctv13()
            return
        }

        Log.i(TAG, "wake: reconnect ${channel.name} (${channel.pid})")
        wakeRecoveryState = WakeRecoveryState.RECONNECTING
        wakeRebuildAttempted = false
        showLoadingOverlay(channel)
        playerController.reconnect()
        armWakeTimeout(WAKE_RECONNECT_TIMEOUT_MS)
    }

    private fun armWakeTimeout(delayMs: Long) {
        mainHandler.removeCallbacks(wakeTimeoutRunnable)
        mainHandler.postDelayed(wakeTimeoutRunnable, delayMs)
    }

    private fun onWakeRecoveryTimeout() {
        when (wakeRecoveryState) {
            WakeRecoveryState.NONE -> Unit
            WakeRecoveryState.RECONNECTING -> {
                Log.w(TAG, "wake: reconnect timed out, rebuild kernel")
                rebuildPlayerForWake()
            }
            WakeRecoveryState.REBUILDING -> {
                Log.e(TAG, "wake: rebuild timed out, give up")
                finishWakeRecovery(success = false)
            }
        }
    }

    private fun handleWakeRecovered() {
        if (wakeRecoveryState == WakeRecoveryState.NONE) return
        Log.i(TAG, "wake: recovered, reveal picture")
        finishWakeRecovery(success = true)
    }

    private fun handleWakeStalled(reason: String) {
        when (wakeRecoveryState) {
            WakeRecoveryState.NONE -> Unit
            WakeRecoveryState.RECONNECTING -> {
                Log.w(TAG, "wake: stalled ($reason), rebuild kernel")
                rebuildPlayerForWake()
            }
            WakeRecoveryState.REBUILDING -> {
                Log.e(TAG, "wake: still stalled after rebuild ($reason)")
                finishWakeRecovery(success = false)
            }
        }
    }

    private fun rebuildPlayerForWake() {
        val channel = allChannels.getOrNull(currentChannelIndex)
        if (channel == null || wakeRebuildAttempted) {
            finishWakeRecovery(success = false)
            return
        }
        wakeRebuildAttempted = true
        wakeRecoveryState = WakeRecoveryState.REBUILDING
        armWakeTimeout(WAKE_REBUILD_TIMEOUT_MS)

        try {
            playerController.destroy()
        } catch (t: Throwable) {
            Log.w(TAG, "wake: destroy player failed", t)
        }
        playerController = createPlayerController()
        playerController.onResume()
        showLoadingOverlay(channel)
        playerController.switchToChannel(channel)
    }

    private fun finishWakeRecovery(success: Boolean) {
        if (wakeRecoveryState == WakeRecoveryState.NONE) return
        wakeRecoveryState = WakeRecoveryState.NONE
        wakeRebuildAttempted = false
        mainHandler.removeCallbacks(wakeTimeoutRunnable)
        hideLoadingOverlay()
        if (success) {
            showNotice(getString(R.string.wake_recovered_notice))
        } else {
            hideOsdBanner()
            showErrorOverlay(
                getString(R.string.error_title),
                getString(R.string.wake_recover_failed_detail),
            )
        }
    }

    private fun applyFullscreenImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun setupPlayer() {
        val prefs = getSharedPreferences(AppPreferences.FILE_NAME, Context.MODE_PRIVATE)
        val savedFn = prefs.getString(AppPreferences.KEY_PREFERRED_QUALITY_FN, "").orEmpty()
        val savedLabel = prefs.getString(AppPreferences.KEY_PREFERRED_QUALITY_LABEL, "").orEmpty()
        activeQualityFn = savedFn
        currentQualityLabel = savedLabel.ifBlank { getString(R.string.default_quality_label) }
        playerController = createPlayerController()
    }

    private fun createPlayerController(): LivePlayerController {
        return PlatformPlayerFactory.create(
            context = this,
            playerHostContainer = binding.playerHostContainer,
            fullscreenContainer = binding.fullscreenContainer,
            initialPreferredQualityFn = activeQualityFn,
            initialPreferredQualityLabel = currentQualityLabel,
            callbacks = PlayerCallbacks(
                onChannelsExtracted = { extracted ->
                    handleChannelsExtracted(extracted)
                },
                onNowPlayingUpdated = { pid, programTitle ->
                    handleNowPlayingUpdated(pid, programTitle)
                },
                onQualityStateChanged = { activeFn, activeLabel, options ->
                    handleQualityStateChanged(activeFn, activeLabel, options)
                },
                onStateChanged = { state, detail ->
                    handlePlaybackState(state, detail)
                },
                onQualityApplyFailed = { option, _ ->
                    if (pendingQualityOption?.fn == option.fn || activeQualityFn == option.fn) {
                        hideQualityConfirmTimeout()
                        pendingQualityOption = null
                        revertQualitySelection(
                            getString(R.string.quality_unavailable_format, option.label),
                        )
                    }
                },
                onWakeRecovered = {
                    handleWakeRecovered()
                },
                onWakeStalled = { reason ->
                    handleWakeStalled(reason)
                },
            ),
        )
    }

    private fun setupChannelDrawer() {
        channelLayoutManager = LinearLayoutManager(this, LinearLayoutManager.VERTICAL, false)
        channelAdapter = ChannelListAdapter(
            onChannelClick = { channel ->
                closeChannelDrawer()
                val globalIndex = indexOfChannel(channel)
                if (globalIndex >= 0) {
                    selectChannel(globalIndex, immediate = true)
                }
            },
            onChannelFocusChanged = { position ->
                drawerFocusedPosition = position
                channelAdapter.updateHighlightedPosition(position)
            },
        )
        binding.channelRecyclerView.apply {
            layoutManager = channelLayoutManager
            adapter = channelAdapter
            itemAnimator = null
        }
        binding.channelListScrim.setOnClickListener {
            closeChannelDrawer()
        }
        binding.tabCctvButton.setOnClickListener {
            switchDrawerCategory(ChannelCategory.CCTV)
        }
        binding.tabWeishiButton.setOnClickListener {
            switchDrawerCategory(ChannelCategory.WEISHI)
        }
    }

    private fun setupQualityMenu() {
        qualityAdapter = QualityListAdapter(
            onQualityClick = { option ->
                applyQualitySelection(option)
            },
            onQualityFocusChanged = { position ->
                clearMenuSettingRowFocus()
                qualityFocusedPosition = position
                qualityAdapter.updateHighlightedPosition(position)
            },
        )
        binding.qualityRecyclerView.apply {
            layoutManager = LinearLayoutManager(this@MainActivity, LinearLayoutManager.VERTICAL, false)
            adapter = qualityAdapter
            itemAnimator = null
        }
        binding.qualityMenuScrim.setOnClickListener {
            closeQualityMenu()
        }

        menuSettingRows.forEachIndexed { index, row ->
            row.setOnClickListener {
                toggleMenuSetting(index)
            }
            row.setOnFocusChangeListener { view, hasFocus ->
                val scale = if (hasFocus) 1.02f else 1.0f
                view.animate().scaleX(scale).scaleY(scale).setDuration(110L).start()
                if (hasFocus) {
                    qualityMenuSettingIndex = index
                    qualityFocusedPosition = availableQualities.size + index
                    qualityAdapter.updateHighlightedPosition(-1)
                    menuSettingRows.forEach { it.isActivated = false }
                }
            }
        }
        bindMenuSettingRows()
    }

    private fun bindMenuSettingRows() {
        bindMenuSettingRow(
            rowView = binding.bootAutoStartRow,
            valueView = binding.bootAutoStartValue,
            enabled = AppPreferences.isAutoStartEnabled(this),
        )
        bindMenuSettingRow(
            rowView = binding.keepAliveRow,
            valueView = binding.keepAliveValue,
            enabled = AppPreferences.isKeepAliveEnabled(this),
        )
        bindMenuSettingRow(
            rowView = binding.wakeRefreshRow,
            valueView = binding.wakeRefreshValue,
            enabled = AppPreferences.isRefreshOnWakeEnabled(this),
        )
        bindMenuSettingRow(
            rowView = binding.configUpdateRow,
            valueView = binding.configUpdateValue,
            enabled = AppPreferences.isConfigAutoUpdateEnabled(this),
        )
        binding.systemSettingsRow.visibility =
            if (BuildConfig.IS_ELDER) View.VISIBLE else View.GONE
        if (BuildConfig.IS_ELDER) {
            binding.systemSettingsValue.text = getString(R.string.menu_system_settings_value)
            binding.systemSettingsValue.setTextColor(
                ContextCompat.getColor(this, R.color.tv_text_secondary),
            )
        }
    }

    /** 跳系统设置：先让守护暂停，回来再恢复，不然一进设置就被抢回来 */
    private fun openSystemSettings() {
        closeQualityMenu()
        openedSystemSettings = true
        KeepAliveService.pauseGuard(GUARD_PAUSE_FOR_SETTINGS_MS)
        showNotice(getString(R.string.system_settings_opened_notice))
        val intent = Intent(android.provider.Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }.onFailure {
            Log.w(TAG, "open system settings failed", it)
        }
    }

    private fun bindMenuSettingRow(rowView: View, valueView: TextView, enabled: Boolean) {
        valueView.text = getString(
            if (enabled) R.string.menu_toggle_on else R.string.menu_toggle_off,
        )
        valueView.setTextColor(
            ContextCompat.getColor(
                this,
                if (enabled) R.color.tv_accent_red else R.color.tv_text_secondary,
            ),
        )
        rowView.isSelected = enabled
    }

    private fun toggleMenuSetting(index: Int) {
        when (index) {
            MENU_SETTING_BOOT_AUTO_START -> toggleBootAutoStart()
            MENU_SETTING_KEEP_ALIVE -> toggleKeepAlive()
            MENU_SETTING_WAKE_REFRESH -> toggleRefreshOnWake()
            MENU_SETTING_CONFIG_UPDATE -> toggleConfigAutoUpdate()
            MENU_SETTING_SYSTEM_SETTINGS -> openSystemSettings()
        }
    }

    private fun toggleKeepAlive() {
        val enabled = !AppPreferences.isKeepAliveEnabled(this)
        AppPreferences.setKeepAliveEnabled(this, enabled)
        bindMenuSettingRows()
        syncKeepAliveService()
        showNotice(
            getString(
                if (enabled) R.string.keep_alive_enabled_notice else R.string.keep_alive_disabled_notice,
            ),
        )
    }

    private fun toggleConfigAutoUpdate() {
        val enabled = !AppPreferences.isConfigAutoUpdateEnabled(this)
        AppPreferences.setConfigAutoUpdateEnabled(this, enabled)
        bindMenuSettingRows()
        if (!enabled) {
            showNotice(getString(R.string.config_update_disabled_notice))
            return
        }
        showNotice(getString(R.string.config_update_enabled_notice))
        Thread {
            // 用户手动打开开关时无视 12 小时节流，强制拉一次
            val result = BridgeProfileStore.refreshFromRemote(applicationContext, force = true)
            runOnUiThread {
                bindMenuSettingRows()
                when (result) {
                    BridgeProfileStore.RefreshResult.UPDATED -> {
                        AppPreferences.setConfigUpdatedAt(applicationContext, System.currentTimeMillis())
                        showNotice(
                            getString(
                                R.string.config_update_applied_notice,
                                BridgeProfileStore.current().generatedAt.take(10),
                            ),
                        )
                    }
                    BridgeProfileStore.RefreshResult.UNCHANGED ->
                        showNotice(getString(R.string.config_update_uptodate_notice))
                    else ->
                        showNotice(getString(R.string.config_update_failed_notice))
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun toggleBootAutoStart() {
        val enabled = !AppPreferences.isAutoStartEnabled(this)
        AppPreferences.setAutoStartEnabled(this, enabled)
        bindMenuSettingRows()
        showNotice(
            getString(
                if (enabled) {
                    R.string.boot_auto_start_enabled_notice
                } else {
                    R.string.boot_auto_start_disabled_notice
                },
            ),
        )
    }

    private fun toggleRefreshOnWake() {
        val enabled = !AppPreferences.isRefreshOnWakeEnabled(this)
        AppPreferences.setRefreshOnWakeEnabled(this, enabled)
        bindMenuSettingRows()
        showNotice(
            getString(
                if (enabled) {
                    R.string.wake_refresh_enabled_notice
                } else {
                    R.string.wake_refresh_disabled_notice
                },
            ),
        )
    }

    private fun setupControls() {
        setupTouchGestures()
        // 手机上点一下信息条就能进画质/频道，不用找 MENU 键
        binding.osdQualityBadge.setOnClickListener {
            if (allChannels.isNotEmpty()) openQualityMenu()
        }
        val openDrawerFromOsd = View.OnClickListener {
            if (isQualityMenuOpen) closeQualityMenu()
            if (!isDrawerOpen && allChannels.isNotEmpty()) openChannelDrawer()
        }
        // 手机上整条信息条都能点，靶子大一点；画质徽标仍单独走画质菜单
        if (touchUi) {
            binding.osdBanner.setOnClickListener(openDrawerFromOsd)
        }
        binding.osdChannelName.setOnClickListener(openDrawerFromOsd)
        binding.osdLogoContainer.setOnClickListener(openDrawerFromOsd)
        binding.osdChannelNumber.setOnClickListener(openDrawerFromOsd)
        binding.osdProgramText.setOnClickListener(openDrawerFromOsd)

        binding.osdHintText.setText(
            if (touchUi) R.string.osd_hint_mode else R.string.remote_hint_osd,
        )
        if (touchUi) {
            binding.channelDrawerHintText.setText(R.string.hint_drawer_touch)
            binding.qualityMenuHintText.setText(R.string.hint_quality_touch)
        }

        binding.retryButton.setOnClickListener {
            autoRetryCount = 0
            retryPlaybackNow()
        }
        binding.openChannelsFromErrorButton.setOnClickListener {
            hideErrorOverlay()
            if (allChannels.isNotEmpty()) {
                openChannelDrawer()
            }
        }
    }

    private fun setupTouchGestures() {
        touchDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                handleTouchTap()
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                if (e1 == null) return false
                val dy = e2.y - e1.y
                val dx = e2.x - e1.x
                val threshold = resources.displayMetrics.density * 48f
                if (abs(dy) < threshold || abs(dy) < abs(dx) * 1.2f) return false
                if (allChannels.isEmpty()) return false
                if (isQualityMenuOpen) closeQualityMenu()
                if (isDrawerOpen) closeChannelDrawer()
                // 往上滑 = 下一个频道，往下滑 = 上一个
                stepChannel(if (dy < 0) 1 else -1)
                return true
            }
        })
        binding.touchOverlay.setOnTouchListener { _, event ->
            touchDetector.onTouchEvent(event)
            true
        }
    }

    private fun handleTouchTap() {
        when {
            isQualityMenuOpen -> closeQualityMenu()
            isDrawerOpen -> closeChannelDrawer()
            binding.osdBanner.visibility == View.VISIBLE -> hideOsdBanner()
            else -> {
                val channel = allChannels.getOrNull(currentChannelIndex)
                if (channel != null) {
                    showOsdBanner(channel)
                } else if (allChannels.isNotEmpty()) {
                    openChannelDrawer()
                }
            }
        }
    }

    private fun startAppWithYangshipinCctv13() {
        hasInitializedAutoPlay = false
        // 老人版记住上次定位到的默认频道 pid，第二次开机直接带 pid 进
        launchStartPid = AppPreferences.startPid(this)
        showInitialLoadingOverlay()
        playerController.loadTvHomeAutoStart()
    }

    private fun showInitialLoadingOverlay() {
        binding.loadingOverlay.animate().cancel()
        binding.loadingOverlay.alpha = 1f
        binding.loadingOverlay.visibility = View.VISIBLE
        binding.loadingLogoContainer.visibility = View.GONE
        binding.loadingChannelTitle.text = getString(R.string.default_channel_title)
        binding.loadingStatusText.text = getString(R.string.loading_channels)
    }

    private fun handleChannelsExtracted(extracted: List<TvChannel>) {
        if (extracted.isEmpty()) return

        val playing = allChannels.getOrNull(currentChannelIndex)

        val existingPrograms = allChannels
            .filter { !it.nowPlaying.isNullOrBlank() && it.pid.isNotBlank() }
            .associate { it.pid to it.nowPlaying }

        allChannels = extracted.map { ch ->
            val knownProgram = existingPrograms[ch.pid]
            if (knownProgram != null) ch.copy(nowPlaying = knownProgram) else ch
        }

        if (playing != null && currentChannelIndex >= 0) {
            val reResolved = if (playing.pid.isNotBlank()) {
                allChannels.indexOfFirst { it.pid == playing.pid }
            } else {
                allChannels.indexOfFirst {
                    it.name == playing.name && it.category == playing.category
                }
            }
            currentChannelIndex = if (reResolved >= 0) {
                reResolved
            } else {
                currentChannelIndex.coerceIn(0, allChannels.lastIndex)
            }
            allChannels.getOrNull(currentChannelIndex)?.let { channelAdapter.updatePlayingChannel(it) }
        }

        updateCategoryTabLabels()

        if (!hasInitializedAutoPlay) {
            hasInitializedAutoPlay = true
            val startName = getString(R.string.default_channel_name)
            val startIndex = YangshipinChannelParser.findChannelIndexByName(allChannels, startName)
                .takeIf { it >= 0 }
                ?: YangshipinChannelParser.findCctv13Index(allChannels)
            if (startIndex in allChannels.indices) {
                currentChannelIndex = startIndex
                val startChannel = allChannels[startIndex]
                activeDrawerCategory = startChannel.category
                if (binding.loadingOverlay.visibility == View.VISIBLE) {
                    showLoadingOverlay(startChannel)
                }
                if (startChannel.pid.isNotBlank()) {
                    AppPreferences.setStartPid(this, startChannel.pid)
                }
                // 页面是按上次记住的 pid 打开的，频道对不上才需要再切一次
                if (startChannel.pid.isNotBlank() && startChannel.pid != launchStartPid) {
                    playerController.switchToChannel(startChannel)
                }
            }
        } else if (isDrawerOpen) {
            refreshDrawerList(keepFocus = true)
        }
    }

    private fun handleNowPlayingUpdated(pid: String, programTitle: String) {
        val targetIndex = allChannels.indexOfFirst { it.pid == pid }
        if (targetIndex < 0) return
        val existing = allChannels[targetIndex]
        if (existing.nowPlaying == programTitle) return

        allChannels = allChannels.toMutableList().apply {
            set(targetIndex, existing.copy(nowPlaying = programTitle))
        }

        if (targetIndex == currentChannelIndex && binding.osdBanner.visibility == View.VISIBLE) {
            bindOsdBanner(allChannels[targetIndex])
        }
        if (isDrawerOpen) {
            refreshDrawerList(keepFocus = true)
        }
    }

    private fun handleQualityStateChanged(
        activeFn: String,
        activeLabel: String,
        options: List<QualityOption>,
    ) {
        if (options.isNotEmpty()) {
            availableQualities = options
        }
        val pending = pendingQualityOption
        val pendingMismatch = pending != null && activeFn != pending.fn
        if (activeFn.isNotBlank()) {
            confirmedQualityFn = activeFn
            if (!pendingMismatch) {
                activeQualityFn = activeFn
            }
        }
        if (activeLabel.isNotBlank() && !pendingMismatch) {
            currentQualityLabel = activeLabel
            binding.osdQualityBadge.text = activeLabel
        }

        if (pending != null && activeFn == pending.fn) {
            hideQualityConfirmTimeout()
            pendingQualityOption = null
            rollbackQualityOption = null
            persistPreferredQuality(QualityOption(activeFn, currentQualityLabel))
            showNotice(getString(R.string.quality_switched_format, currentQualityLabel))
        }

        if (isQualityMenuOpen && availableQualities.isNotEmpty()) {
            val activePos = availableQualities.indexOfFirst { it.fn == activeQualityFn }
            val highlight = qualityFocusedPosition.coerceIn(0, availableQualities.lastIndex)
            qualityAdapter.submitOptions(
                availableQualities,
                activeQualityFn,
                if (activePos >= 0 && highlight !in availableQualities.indices) activePos else highlight,
            )
            val settingIndex = qualityMenuSettingIndex
            if (settingIndex in menuSettingRows.indices) {

                qualityFocusedPosition = availableQualities.size + settingIndex
                qualityAdapter.updateHighlightedPosition(-1)
                val row = menuSettingRows[settingIndex]
                row.post { row.requestFocus() }
            }
        }
    }

    private fun openQualityMenu() {
        if (availableQualities.isEmpty()) {
            showNotice(getString(R.string.quality_loading_notice))
            return
        }
        closeChannelDrawer()
        hideOsdBanner()
        isQualityMenuOpen = true
        clearMenuSettingRowFocus()

        val activePos = availableQualities.indexOfFirst { it.fn == activeQualityFn }
            .let { if (it >= 0) it else 0 }
        qualityFocusedPosition = activePos
        qualityAdapter.submitOptions(availableQualities, activeQualityFn, activePos)

        binding.qualityMenuOverlay.visibility = View.VISIBLE
        binding.qualityMenuPanel.alpha = 0f
        binding.qualityMenuPanel.translationX = 40f
        binding.qualityMenuPanel.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(160L)
            .start()

        focusQualityPosition(activePos)
    }

    private fun closeQualityMenu() {
        if (!isQualityMenuOpen) return
        isQualityMenuOpen = false
        clearMenuSettingRowFocus()
        // 关键：把落在列表项上的焦点清掉，否则下次打开时系统会恢复焦点到上一次点击的那一行，
        // 出现「当前档」和「焦点行」两行同时高亮的错觉。
        binding.qualityRecyclerView.findFocus()?.clearFocus()
        binding.qualityMenuOverlay.visibility = View.GONE
    }

    private fun qualityMenuEntryCount(): Int = availableQualities.size + menuSettingRows.size

    private fun clearMenuSettingRowFocus() {
        qualityMenuSettingIndex = -1
        menuSettingRows.forEach { it.isActivated = false }
    }

    private fun focusQualityMenuPosition(position: Int) {
        if (availableQualities.isEmpty()) return
        val settingCount = menuSettingRows.size
        if (settingCount > 0 && position >= availableQualities.size) {
            val rowIndex = (position - availableQualities.size).coerceIn(0, settingCount - 1)
            qualityMenuSettingIndex = rowIndex
            qualityFocusedPosition = availableQualities.size + rowIndex
            qualityAdapter.updateHighlightedPosition(-1)
            menuSettingRows.forEach { it.isActivated = false }
            val row = menuSettingRows[rowIndex]
            row.post { row.requestFocus() }
            return
        }
        qualityMenuSettingIndex = -1
        focusQualityPosition(position)
    }

    private fun focusQualityPosition(position: Int, attempt: Int = 0) {
        if (position !in availableQualities.indices) return
        qualityFocusedPosition = position
        qualityAdapter.updateHighlightedPosition(position)
        val recycler = binding.qualityRecyclerView
        recycler.post {
            // 列表刚显示时布局可能还没完成，拿不到 ViewHolder 就退避重试，
            // 避免焦点被系统交给第一行（看起来像另一个档位也被选中）。
            val itemView = recycler.findViewHolderForAdapterPosition(position)?.itemView
            if (itemView != null) {
                recycler.scrollToPosition(position)
                itemView.requestFocus()
            } else if (attempt < 4) {
                focusQualityPosition(position, attempt + 1)
            }
        }
    }

    private fun applyQualitySelection(option: QualityOption) {
        closeQualityMenu()
        hideQualityConfirmTimeout()

        if (option.fn == confirmedQualityFn) {

            activeQualityFn = option.fn
            currentQualityLabel = option.label
            binding.osdQualityBadge.text = option.label
            persistPreferredQuality(option)
        } else {
            pendingQualityOption = option
            rollbackQualityOption = if (activeQualityFn.isNotBlank() && activeQualityFn != option.fn) {
                QualityOption(activeQualityFn, currentQualityLabel)
            } else {
                null
            }
            activeQualityFn = option.fn
            currentQualityLabel = option.label
            binding.osdQualityBadge.text = option.label
            playerController.selectQuality(option)

            mainHandler.postDelayed(qualityConfirmTimeoutRunnable, QUALITY_CONFIRM_TIMEOUT_MS)
        }

        if (currentChannelIndex in allChannels.indices) {
            showOsdBanner(allChannels[currentChannelIndex])
        }
    }

    private fun persistPreferredQuality(option: QualityOption) {
        getSharedPreferences(AppPreferences.FILE_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(AppPreferences.KEY_PREFERRED_QUALITY_FN, option.fn)
            .putString(AppPreferences.KEY_PREFERRED_QUALITY_LABEL, option.label)
            .apply()
    }

    private fun hideQualityConfirmTimeout() {
        mainHandler.removeCallbacks(qualityConfirmTimeoutRunnable)
    }

    private fun revertQualitySelection(message: String) {
        hideQualityConfirmTimeout()
        pendingQualityOption = null
        val fallback = rollbackQualityOption
        rollbackQualityOption = null
        if (fallback != null) {
            activeQualityFn = fallback.fn
            currentQualityLabel = fallback.label
        } else {
            activeQualityFn = ""
            currentQualityLabel = getString(R.string.default_quality_label)
        }
        binding.osdQualityBadge.text = currentQualityLabel
        showNotice(message)
    }

    private fun updateCategoryTabLabels() {
        val cctvCount = allChannels.count { it.category == ChannelCategory.CCTV }
        val weishiCount = allChannels.count { it.category == ChannelCategory.WEISHI }
        binding.channelCountBadge.text = getString(R.string.channel_count_format, allChannels.size)
        binding.tabCctvButton.text = "${getString(R.string.tab_cctv)} ($cctvCount)"
        binding.tabWeishiButton.text = "${getString(R.string.tab_weishi)} ($weishiCount)"
        updateCategoryTabSelectionStyle()
    }

    private fun updateCategoryTabSelectionStyle() {
        val isCctv = activeDrawerCategory == ChannelCategory.CCTV
        binding.tabCctvButton.isSelected = isCctv
        binding.tabWeishiButton.isSelected = !isCctv
        binding.tabCctvButton.setTextColor(
            ContextCompat.getColor(
                this,
                if (isCctv) R.color.tv_text_primary else R.color.tv_text_secondary,
            ),
        )
        binding.tabWeishiButton.setTextColor(
            ContextCompat.getColor(
                this,
                if (!isCctv) R.color.tv_text_primary else R.color.tv_text_secondary,
            ),
        )
    }

    private fun indexOfChannel(channel: TvChannel): Int {
        if (channel.pid.isNotBlank()) {
            val byPid = allChannels.indexOfFirst { it.pid == channel.pid && it.category == channel.category }
            if (byPid >= 0) return byPid
        }
        return allChannels.indexOfFirst { it.name == channel.name && it.category == channel.category }
    }

    private fun selectChannel(index: Int, immediate: Boolean) {
        if (index !in allChannels.indices) return
        val alreadyLoadedSameChannel =
            index == currentChannelIndex && binding.errorOverlay.visibility != View.VISIBLE
        if (alreadyLoadedSameChannel && pendingSwitchRunnable == null) {
            showOsdBanner(allChannels[index])
            return
        }

        currentChannelIndex = index
        val channel = allChannels[index]
        channelAdapter.updatePlayingChannel(channel)
        hideErrorOverlay()
        showOsdBanner(channel)

        pendingSwitchRunnable?.let { mainHandler.removeCallbacks(it) }
        val loadAction = Runnable {
            pendingSwitchRunnable = null
            showLoadingOverlay(channel)
            playerController.switchToChannel(channel)
        }
        if (immediate) {
            loadAction.run()
        } else {
            pendingSwitchRunnable = loadAction
            mainHandler.postDelayed(loadAction, CHANNEL_ZAP_DEBOUNCE_MS)
        }
    }

    private fun stepChannel(delta: Int) {
        if (allChannels.isEmpty()) return
        val next = if (delta < 0) {
            ChannelNavigator.previousIndex(currentChannelIndex, allChannels.size)
        } else {
            ChannelNavigator.nextIndex(currentChannelIndex, allChannels.size)
        }
        if (next in allChannels.indices) {
            selectChannel(next, immediate = false)
        }
    }

    private fun openChannelDrawer() {
        if (allChannels.isEmpty()) {
            showNotice(getString(R.string.loading_channels))
            return
        }
        closeQualityMenu()
        isDrawerOpen = true
        hideOsdBanner()

        val current = allChannels.getOrNull(currentChannelIndex)
        activeDrawerCategory = current?.category ?: ChannelCategory.CCTV
        updateCategoryTabLabels()

        binding.channelListOverlay.visibility = View.VISIBLE
        val startOffset = binding.channelListPanel.width.toFloat().let { if (it > 0f) -it else -440f }
        binding.channelListPanel.translationX = startOffset
        binding.channelListPanel.animate()
            .translationX(0f)
            .setDuration(180L)
            .start()

        refreshDrawerList(keepFocus = false)
    }

    private fun switchDrawerCategory(category: ChannelCategory) {
        if (activeDrawerCategory == category) return
        val targetList = allChannels.filter { it.category == category }
        if (targetList.isEmpty()) return
        activeDrawerCategory = category
        updateCategoryTabSelectionStyle()
        refreshDrawerList(keepFocus = false)
    }

    private fun refreshDrawerList(keepFocus: Boolean) {
        drawerVisibleChannels = allChannels.filter { it.category == activeDrawerCategory }
        if (drawerVisibleChannels.isEmpty()) return

        val current = allChannels.getOrNull(currentChannelIndex)
        val playingPosInTab = if (current != null) {
            drawerVisibleChannels.indexOfFirst {
                (current.pid.isNotBlank() && it.pid == current.pid) || it.name == current.name
            }
        } else {
            -1
        }

        val targetPos = when {
            keepFocus && drawerFocusedPosition in drawerVisibleChannels.indices -> drawerFocusedPosition
            playingPosInTab >= 0 -> playingPosInTab
            else -> 0
        }

        drawerFocusedPosition = targetPos
        channelAdapter.submitChannels(drawerVisibleChannels, current, targetPos)
        focusDrawerPosition(targetPos, centerInViewport = !keepFocus)
    }

    private fun closeChannelDrawer() {
        if (!isDrawerOpen) return
        isDrawerOpen = false
        binding.channelListOverlay.visibility = View.GONE
    }

    private fun focusDrawerPosition(position: Int, centerInViewport: Boolean) {
        if (position !in drawerVisibleChannels.indices) return
        drawerFocusedPosition = position
        channelAdapter.updateHighlightedPosition(position)

        if (centerInViewport) {
            val rvHeight = binding.channelRecyclerView.height
            val offset = if (rvHeight > 0) (rvHeight / 2) - 42 else 120
            channelLayoutManager.scrollToPositionWithOffset(position, offset.coerceAtLeast(0))
        } else {
            val firstVisible = channelLayoutManager.findFirstCompletelyVisibleItemPosition()
            val lastVisible = channelLayoutManager.findLastCompletelyVisibleItemPosition()
            if (position < firstVisible || position > lastVisible || firstVisible == -1) {
                val rvHeight = binding.channelRecyclerView.height
                val offset = if (rvHeight > 0) (rvHeight / 2) - 42 else 120
                channelLayoutManager.scrollToPositionWithOffset(position, offset.coerceAtLeast(0))
            }
        }

        binding.channelRecyclerView.post {
            val vh = binding.channelRecyclerView.findViewHolderForAdapterPosition(position)
            if (vh != null) {
                vh.itemView.requestFocus()
            } else {
                channelLayoutManager.scrollToPositionWithOffset(position, 100)
                binding.channelRecyclerView.post {
                    binding.channelRecyclerView
                        .findViewHolderForAdapterPosition(position)
                        ?.itemView
                        ?.requestFocus()
                }
            }
        }
    }

    private fun handlePlaybackState(state: PlaybackState, detail: String?) {
        when (state) {
            PlaybackState.IDLE -> Unit
            PlaybackState.LOADING -> {
                if (currentChannelIndex in allChannels.indices) {
                    showLoadingOverlay(allChannels[currentChannelIndex])
                } else {
                    showInitialLoadingOverlay()
                }
            }
            PlaybackState.BUFFERING -> Unit
            PlaybackState.PLAYING -> {
                if (wakeRecoveryState == WakeRecoveryState.REBUILDING) {

                    handleWakeRecovered()
                    return
                }
                val wasLoading = binding.loadingOverlay.visibility == View.VISIBLE
                autoRetryCount = 0
                cancelAutoRetry()
                hideErrorOverlay()
                hideLoadingOverlay()
                if (
                    wasLoading &&
                    wakeRecoveryState == WakeRecoveryState.NONE &&
                    !isDrawerOpen &&
                    !isQualityMenuOpen &&
                    currentChannelIndex in allChannels.indices
                ) {
                    showOsdBanner(allChannels[currentChannelIndex])
                }
            }
            PlaybackState.VIP_REQUIRED -> {
                hideLoadingOverlay()
                val msg = detail?.takeIf { it.isNotBlank() } ?: getString(R.string.vip_default_detail)
                showErrorOverlay(getString(R.string.vip_title), msg)
            }
            PlaybackState.QUALITY_FALLBACK -> {

                hideQualityConfirmTimeout()
                pendingQualityOption = null
                rollbackQualityOption = null
                if (activeQualityFn == "fhd" || activeQualityFn == "vr_4k") {
                    val fallback = availableQualities.firstOrNull { it.fn == "hd" }
                    activeQualityFn = fallback?.fn ?: "hd"
                    currentQualityLabel = fallback?.label
                        ?: getString(R.string.default_quality_label)
                    binding.osdQualityBadge.text = currentQualityLabel
                    persistPreferredQuality(QualityOption(activeQualityFn, currentQualityLabel))
                }
                showNotice(getString(R.string.quality_vip_fallback))
            }
            PlaybackState.ERROR -> {
                if (wakeRecoveryState != WakeRecoveryState.NONE) {

                    handleWakeStalled(detail?.takeIf { it.isNotBlank() } ?: "player-error")
                } else {
                    hideLoadingOverlay()
                    val msg = detail?.takeIf { it.isNotBlank() } ?: "请检查网络后重试，或切换其他频道"
                    showErrorOverlay(getString(R.string.error_title), msg)
                    // 老人版：开机时网络常常还没好，别停在这页，自己隔一会儿再试
                    scheduleAutoRetry()
                }
            }
        }
    }

    private fun showLoadingOverlay(channel: TvChannel) {
        binding.loadingOverlay.animate().cancel()
        binding.loadingOverlay.alpha = 1f
        binding.loadingOverlay.visibility = View.VISIBLE
        binding.loadingChannelTitle.text = "${channel.formattedNumber}  ${channel.name}"
        binding.loadingStatusText.text = if (wakeRecoveryState != WakeRecoveryState.NONE) {
            getString(R.string.wake_recovering_status)
        } else {
            getString(R.string.loading_channel_stream, channel.name)
        }
        if (!channel.logoUrl.isNullOrBlank()) {
            binding.loadingLogoContainer.visibility = View.INVISIBLE
            binding.loadingChannelLogo.load(channel.logoUrl) {
                crossfade(false)
                listener(
                    onSuccess = { _, _ ->
                        binding.loadingLogoContainer.visibility = View.VISIBLE
                    },
                    onError = { _, _ ->
                        binding.loadingLogoContainer.visibility = View.GONE
                    },
                )
            }
        } else {
            binding.loadingLogoContainer.visibility = View.GONE
        }
    }

    private fun hideLoadingOverlay() {

        if (wakeRecoveryState != WakeRecoveryState.NONE) return
        if (binding.loadingOverlay.visibility != View.VISIBLE) return
        binding.loadingOverlay.animate()
            .alpha(0f)
            .setDuration(240L)
            .withEndAction {
                binding.loadingOverlay.visibility = View.GONE
                binding.loadingOverlay.alpha = 1f
            }
            .start()
    }

    // ===== 老人版自动重试：网络没起来 / 播放器超时，自己隔几秒重来 =====
    private var autoRetryCount = 0
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null

    private val autoRetryRunnable = Runnable {
        if (isFinishing || isDestroyed) return@Runnable
        if (autoRetryCount >= AUTO_RETRY_MAX) {
            Log.w(TAG, "auto retry giving up after $autoRetryCount attempts")
            return@Runnable
        }
        autoRetryCount++
        Log.i(TAG, "auto retry #$autoRetryCount")
        retryPlaybackNow()
    }

    private fun scheduleAutoRetry() {
        if (!BuildConfig.IS_ELDER) return
        if (autoRetryCount >= AUTO_RETRY_MAX) return
        mainHandler.removeCallbacks(autoRetryRunnable)
        mainHandler.postDelayed(autoRetryRunnable, AUTO_RETRY_DELAY_MS)
    }

    private fun cancelAutoRetry() {
        mainHandler.removeCallbacks(autoRetryRunnable)
    }

    private fun retryPlaybackNow() {
        hideErrorOverlay()
        if (currentChannelIndex in allChannels.indices) {
            showLoadingOverlay(allChannels[currentChannelIndex])
            playerController.switchToChannel(allChannels[currentChannelIndex])
        } else {
            startAppWithYangshipinCctv13()
        }
    }

    /** 网络恢复立刻重试一次，不用干等计时器（开机时网络常常晚于应用起来） */
    private fun registerNetworkRecovery() {
        if (!BuildConfig.IS_ELDER || networkCallback != null) return
        val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager ?: return
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                runOnUiThread {
                    if (binding.errorOverlay.visibility == View.VISIBLE) {
                        Log.i(TAG, "network available, retrying playback")
                        autoRetryCount = 0
                        retryPlaybackNow()
                    }
                }
            }
        }
        runCatching {
            cm.registerNetworkCallback(
                android.net.NetworkRequest.Builder().build(),
                callback,
            )
            networkCallback = callback
        }.onFailure { Log.w(TAG, "register network callback failed", it) }
    }

    private fun unregisterNetworkRecovery() {
        val callback = networkCallback ?: return
        networkCallback = null
        runCatching {
            (getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
                as? android.net.ConnectivityManager)?.unregisterNetworkCallback(callback)
        }
    }

    private fun showErrorOverlay(title: String, message: String) {
        binding.errorTitleText.text = title
        binding.errorDetailText.text = message
        binding.errorOverlay.visibility = View.VISIBLE
        binding.retryButton.requestFocus()
    }

    private fun hideErrorOverlay() {
        binding.errorOverlay.visibility = View.GONE
    }

    private fun showOsdBanner(channel: TvChannel) {
        bindOsdBanner(channel)
        mainHandler.removeCallbacks(hideOsdRunnable)
        binding.osdBanner.animate().cancel()
        binding.osdBanner.alpha = 1f
        binding.osdBanner.visibility = View.VISIBLE
        mainHandler.postDelayed(hideOsdRunnable, OSD_AUTO_HIDE_MS)
    }

    private fun bindOsdBanner(channel: TvChannel) {
        binding.osdChannelNumber.text = channel.formattedNumber
        binding.osdChannelName.text = channel.name
        binding.osdQualityBadge.text = currentQualityLabel.ifBlank {
            getString(R.string.default_quality_label)
        }
        val programDesc = channel.nowPlaying?.takeIf { it.isNotBlank() }
        binding.osdProgramText.text = if (programDesc != null) {
            getString(R.string.now_playing_prefix) + programDesc
        } else if (channel.category == ChannelCategory.WEISHI) {
            getString(R.string.epg_default_weishi)
        } else {
            getString(R.string.epg_default_cctv)
        }
        if (!channel.logoUrl.isNullOrBlank()) {
            binding.osdLogoContainer.visibility = View.INVISIBLE
            binding.osdChannelLogo.load(channel.logoUrl) {
                crossfade(false)
                listener(
                    onSuccess = { _, _ ->
                        binding.osdLogoContainer.visibility = View.VISIBLE
                    },
                    onError = { _, _ ->
                        binding.osdLogoContainer.visibility = View.GONE
                    },
                )
            }
        } else {
            binding.osdLogoContainer.visibility = View.GONE
        }
    }

    private fun hideOsdBanner() {
        mainHandler.removeCallbacks(hideOsdRunnable)
        if (binding.osdBanner.visibility != View.VISIBLE) return
        binding.osdBanner.animate()
            .alpha(0f)
            .setDuration(240L)
            .withEndAction {
                binding.osdBanner.visibility = View.GONE
                binding.osdBanner.alpha = 1f
            }
            .start()
    }

    private fun handleNumberDigit(digit: Int) {
        if (allChannels.isEmpty()) return
        if (numberZapBuffer.length >= 2) {
            numberZapBuffer.clear()
        }
        numberZapBuffer.append(digit)
        binding.numberZapText.text = numberZapBuffer.toString()
        binding.numberZapText.visibility = View.VISIBLE

        mainHandler.removeCallbacks(commitNumberZapRunnable)
        val delayMs = if (numberZapBuffer.length >= 2) 450L else NUMBER_ZAP_TIMEOUT_MS
        mainHandler.postDelayed(commitNumberZapRunnable, delayMs)
    }

    private fun commitNumberZap() {
        val raw = numberZapBuffer.toString()
        numberZapBuffer.clear()
        binding.numberZapText.visibility = View.GONE
        val number = raw.toIntOrNull() ?: return
        val targetIndex = ChannelNavigator.resolveChannelNumber(number, allChannels.size)
        if (targetIndex != null) {
            selectChannel(targetIndex, immediate = true)
        } else {
            showNotice("频道 $number 不存在（共 ${allChannels.size} 个频道）")
        }
    }

    private fun showNotice(text: String) {
        mainHandler.removeCallbacks(hideNoticeRunnable)
        binding.noticePillText.animate().cancel()
        binding.noticePillText.alpha = 1f
        binding.noticePillText.text = text
        binding.noticePillText.visibility = View.VISIBLE
        mainHandler.postDelayed(hideNoticeRunnable, 2200L)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode

        if (isSystemVolumeOrPowerKey(keyCode)) {
            return super.dispatchKeyEvent(event)
        }

        if (isQualityMenuOpen) {
            return handleQualityMenuKeyEvent(event)
        }

        if (isDrawerOpen) {
            return handleDrawerKeyEvent(event)
        }

        if (binding.errorOverlay.visibility == View.VISIBLE) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                        stepChannel(-1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_UP -> {
                        stepChannel(+1)
                        return true
                    }
                    // 错误页文案就是“请按确认键重新加载”，这里必须真的能重载
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER,
                    -> {
                        autoRetryCount = 0
                        retryPlaybackNow()
                        return true
                    }
                    KeyEvent.KEYCODE_BACK -> {
                        // 守护开启时，加载失败页也不允许直接退出，避免老人按返回后黑屏/回到桌面
                        if (AppPreferences.isKeepAliveEnabled(this)) {
                            showNotice(getString(R.string.elder_back_blocked_notice))
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> {
                        hideErrorOverlay()
                        openQualityMenu()
                        return true
                    }
                }
            }
            return super.dispatchKeyEvent(event)
        }

        return handleFullscreenKeyEvent(event)
    }

    private fun handleQualityMenuKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (event.action != KeyEvent.ACTION_DOWN) {
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_SETTINGS,
                KeyEvent.KEYCODE_BACK,
                KeyEvent.KEYCODE_ESCAPE,
                -> true
                else -> super.dispatchKeyEvent(event)
            }
        }

        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                val prev = ChannelNavigator.previousIndex(
                    qualityFocusedPosition,
                    qualityMenuEntryCount(),
                )
                focusQualityMenuPosition(prev)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                val next = ChannelNavigator.nextIndex(
                    qualityFocusedPosition,
                    qualityMenuEntryCount(),
                )
                focusQualityMenuPosition(next)
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            -> {

                val settingIndex = qualityMenuSettingIndex
                if (settingIndex in menuSettingRows.indices) {
                    toggleMenuSetting(settingIndex)
                } else {
                    qualityAdapter.getItemAt(qualityFocusedPosition)?.let(::applyQualitySelection)
                        ?: closeQualityMenu()
                }
                true
            }
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SETTINGS,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            -> {
                closeQualityMenu()
                true
            }
            else -> super.dispatchKeyEvent(event)
        }
    }

    private fun handleDrawerKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (event.action != KeyEvent.ACTION_DOWN) {
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_SETTINGS,
                KeyEvent.KEYCODE_BACK,
                KeyEvent.KEYCODE_ESCAPE,
                -> true
                else -> super.dispatchKeyEvent(event)
            }
        }

        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                val prev = ChannelNavigator.previousIndex(drawerFocusedPosition, drawerVisibleChannels.size)
                focusDrawerPosition(prev, centerInViewport = false)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_UP -> {
                val next = ChannelNavigator.nextIndex(drawerFocusedPosition, drawerVisibleChannels.size)
                focusDrawerPosition(next, centerInViewport = false)
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                switchDrawerCategory(ChannelCategory.CCTV)
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                switchDrawerCategory(ChannelCategory.WEISHI)
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            -> {
                val chosen = channelAdapter.getItemAt(drawerFocusedPosition)
                closeChannelDrawer()
                if (chosen != null) {
                    val globalIndex = indexOfChannel(chosen)
                    if (globalIndex >= 0) {
                        selectChannel(globalIndex, immediate = true)
                    }
                }
                true
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> {
                closeChannelDrawer()
                openQualityMenu()
                true
            }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                closeChannelDrawer()
                true
            }
            else -> super.dispatchKeyEvent(event)
        }
    }

    private fun handleFullscreenKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (event.action != KeyEvent.ACTION_DOWN) {
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_CHANNEL_UP,
                KeyEvent.KEYCODE_CHANNEL_DOWN,
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_SETTINGS,
                KeyEvent.KEYCODE_INFO,
                KeyEvent.KEYCODE_BACK,
                -> true
                else -> super.dispatchKeyEvent(event)
            }
        }

        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_CHANNEL_DOWN,
            KeyEvent.KEYCODE_PAGE_UP,
            -> {
                stepChannel(-1)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_PAGE_DOWN,
            -> {
                stepChannel(+1)
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            -> {
                openChannelDrawer()
                true
            }

            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SETTINGS,
            -> {
                openQualityMenu()
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_INFO,
            -> {
                if (currentChannelIndex in allChannels.indices) {
                    showOsdBanner(allChannels[currentChannelIndex])
                }
                true
            }
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                handleNumberDigit(keyCode - KeyEvent.KEYCODE_0)
                true
            }
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> {
                handleNumberDigit(keyCode - KeyEvent.KEYCODE_NUMPAD_0)
                true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (AppPreferences.isKeepAliveEnabled(this)) {
                    // 守护模式：不给退出，免得老人按到返回就黑屏没画面
                    showNotice(getString(R.string.elder_back_blocked_notice))
                    return true
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressedAtMs <= EXIT_CONFIRM_WINDOW_MS) {
                    AppForegroundState.lastUserExitAtElapsed = SystemClock.elapsedRealtime()
                    finish()
                } else {
                    lastBackPressedAtMs = now
                    showNotice(getString(R.string.press_back_again_to_exit))
                }
                true
            }
            else -> super.dispatchKeyEvent(event)
        }
    }

    private fun isSystemVolumeOrPowerKey(keyCode: Int): Boolean {
        return keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_MUTE ||
            keyCode == KeyEvent.KEYCODE_MUTE ||
            keyCode == KeyEvent.KEYCODE_POWER ||
            keyCode == KeyEvent.KEYCODE_HOME
    }

    companion object {
        const val EXTRA_LAUNCHED_FROM_BOOT = "extra_launched_from_boot"
        const val EXTRA_LAUNCHED_BY_GUARD = "extra_launched_by_guard"
        private const val TAG = "MainActivity"
        private const val CHANNEL_ZAP_DEBOUNCE_MS = 320L
        private const val WAKE_MIN_SLEEP_MS = 2000L
        private const val WAKE_RECONNECT_TIMEOUT_MS = 12_000L
        private const val WAKE_REBUILD_TIMEOUT_MS = 20_000L
        private const val WAKE_REFRESH_DEBOUNCE_MS = 4000L
        private const val BACKGROUND_REFRESH_MS = 20000L
        private const val MENU_SETTING_BOOT_AUTO_START = 0
        private const val MENU_SETTING_KEEP_ALIVE = 1
        private const val MENU_SETTING_WAKE_REFRESH = 2
        private const val MENU_SETTING_CONFIG_UPDATE = 3
        private const val MENU_SETTING_SYSTEM_SETTINGS = 4
        private const val GUARD_PAUSE_FOR_SETTINGS_MS = 120_000L
        private const val AUTO_RETRY_DELAY_MS = 6_000L
        private const val AUTO_RETRY_MAX = 60
        private const val QUALITY_CONFIRM_TIMEOUT_MS = 6000L
        private const val OSD_AUTO_HIDE_MS = 4500L
        private const val NUMBER_ZAP_TIMEOUT_MS = 1100L
        private const val EXIT_CONFIRM_WINDOW_MS = 2000L
    }
}
