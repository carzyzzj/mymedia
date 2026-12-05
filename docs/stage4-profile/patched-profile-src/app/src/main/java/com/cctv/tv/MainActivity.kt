package com.cctv.tv

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import coil.load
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

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var playerController: LivePlayerController
    private lateinit var channelAdapter: ChannelListAdapter
    private lateinit var channelLayoutManager: LinearLayoutManager
    private lateinit var qualityAdapter: QualityListAdapter

    private val mainHandler = Handler(Looper.getMainLooper())

    private var allChannels: List<TvChannel> = emptyList()
    private var currentChannelIndex: Int = -1
    private var activeDrawerCategory: ChannelCategory = ChannelCategory.CCTV
    private var drawerVisibleChannels: List<TvChannel> = emptyList()
    private var drawerFocusedPosition: Int = 0
    private var isDrawerOpen: Boolean = false
    private var hasInitializedAutoPlay: Boolean = false

    private var availableQualities: List<QualityOption> = emptyList()
    private var activeQualityFn: String = ""
    private var currentQualityLabel: String = ""
    private var qualityFocusedPosition: Int = 0
    private var isQualityMenuOpen: Boolean = false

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        BridgeProfileStore.init(applicationContext)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyFullscreenImmersiveMode()
        setupPlayer()
        setupChannelDrawer()
        setupQualityMenu()
        setupControls()
        startAppWithYangshipinCctv13()

        if (BridgeProfileStore.isRemoteEnabled()) {
            Thread {
                BridgeProfileStore.refreshFromRemote(applicationContext)
            }.apply { isDaemon = true }.start()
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
        applyFullscreenImmersiveMode()
        playerController.onResume()
    }

    override fun onPause() {
        super.onPause()
        playerController.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        playerController.destroy()
        super.onDestroy()
    }

    private fun applyFullscreenImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun setupPlayer() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedFn = prefs.getString(KEY_PREFERRED_QUALITY_FN, "").orEmpty()
        val savedLabel = prefs.getString(KEY_PREFERRED_QUALITY_LABEL, "").orEmpty()
        activeQualityFn = savedFn
        currentQualityLabel = savedLabel.ifBlank { getString(R.string.default_quality_label) }

        playerController = PlatformPlayerFactory.create(
            context = this,
            playerHostContainer = binding.playerHostContainer,
            fullscreenContainer = binding.fullscreenContainer,
            initialPreferredQualityFn = savedFn,
            initialPreferredQualityLabel = savedLabel,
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
    }

    private fun setupControls() {
        binding.touchOverlay.setOnClickListener {
            when {
                isQualityMenuOpen -> closeQualityMenu()
                isDrawerOpen -> closeChannelDrawer()
                allChannels.isNotEmpty() -> openChannelDrawer()
            }
        }
        binding.retryButton.setOnClickListener {
            hideErrorOverlay()
            if (currentChannelIndex in allChannels.indices) {
                showLoadingOverlay(allChannels[currentChannelIndex])
                playerController.switchToChannel(allChannels[currentChannelIndex])
            } else {
                startAppWithYangshipinCctv13()
            }
        }
        binding.openChannelsFromErrorButton.setOnClickListener {
            hideErrorOverlay()
            if (allChannels.isNotEmpty()) {
                openChannelDrawer()
            }
        }
    }

    private fun startAppWithYangshipinCctv13() {
        hasInitializedAutoPlay = false
        showInitialLoadingOverlay()
        playerController.loadTvHomeAutoCctv13()
    }

    private fun showInitialLoadingOverlay() {
        binding.loadingOverlay.animate().cancel()
        binding.loadingOverlay.alpha = 1f
        binding.loadingOverlay.visibility = View.VISIBLE
        binding.loadingLogoContainer.visibility = View.GONE
        binding.loadingChannelTitle.text = "CCTV13"
        binding.loadingStatusText.text = getString(R.string.loading_channels)
    }

    private fun handleChannelsExtracted(extracted: List<TvChannel>) {
        if (extracted.isEmpty()) return

        val existingPrograms = allChannels
            .filter { !it.nowPlaying.isNullOrBlank() && it.pid.isNotBlank() }
            .associate { it.pid to it.nowPlaying }

        allChannels = extracted.map { ch ->
            val knownProgram = existingPrograms[ch.pid]
            if (knownProgram != null) ch.copy(nowPlaying = knownProgram) else ch
        }

        updateCategoryTabLabels()

        if (!hasInitializedAutoPlay) {
            hasInitializedAutoPlay = true
            val cctv13Index = YangshipinChannelParser.findCctv13Index(allChannels)
            if (cctv13Index in allChannels.indices) {
                currentChannelIndex = cctv13Index
                val cctv13 = allChannels[cctv13Index]
                activeDrawerCategory = cctv13.category
                if (binding.loadingOverlay.visibility == View.VISIBLE) {
                    showLoadingOverlay(cctv13)
                }
                if (cctv13.pid != YangshipinChannelParser.DEFAULT_CCTV13_PID) {
                    playerController.switchToChannel(cctv13)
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
        if (activeFn.isNotBlank()) {
            activeQualityFn = activeFn
        }
        if (activeLabel.isNotBlank()) {
            currentQualityLabel = activeLabel
            binding.osdQualityBadge.text = activeLabel
        }
        if (isQualityMenuOpen && availableQualities.isNotEmpty()) {
            val activePos = availableQualities.indexOfFirst { it.fn == activeQualityFn }
            val highlight = qualityFocusedPosition.coerceIn(0, availableQualities.lastIndex)
            qualityAdapter.submitOptions(
                availableQualities,
                activeQualityFn,
                if (activePos >= 0 && highlight !in availableQualities.indices) activePos else highlight,
            )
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
        binding.qualityMenuOverlay.visibility = View.GONE
    }

    private fun focusQualityPosition(position: Int) {
        if (position !in availableQualities.indices) return
        qualityFocusedPosition = position
        qualityAdapter.updateHighlightedPosition(position)
        binding.qualityRecyclerView.post {
            binding.qualityRecyclerView
                .findViewHolderForAdapterPosition(position)
                ?.itemView
                ?.requestFocus()
        }
    }

    private fun applyQualitySelection(option: QualityOption) {
        closeQualityMenu()
        val alreadyActive = option.fn == activeQualityFn
        activeQualityFn = option.fn
        currentQualityLabel = option.label
        binding.osdQualityBadge.text = option.label

        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PREFERRED_QUALITY_FN, option.fn)
            .putString(KEY_PREFERRED_QUALITY_LABEL, option.label)
            .apply()

        if (!alreadyActive) {
            playerController.selectQuality(option)
            showNotice(getString(R.string.quality_switched_format, option.label))
        }
        if (currentChannelIndex in allChannels.indices) {
            showOsdBanner(allChannels[currentChannelIndex])
        }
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
                val wasLoading = binding.loadingOverlay.visibility == View.VISIBLE
                hideErrorOverlay()
                hideLoadingOverlay()
                if (wasLoading && !isDrawerOpen && !isQualityMenuOpen && currentChannelIndex in allChannels.indices) {
                    showOsdBanner(allChannels[currentChannelIndex])
                }
            }
            PlaybackState.VIP_REQUIRED -> {
                hideLoadingOverlay()
                val msg = detail?.takeIf { it.isNotBlank() } ?: getString(R.string.vip_default_detail)
                showErrorOverlay(getString(R.string.vip_title), msg)
            }
            PlaybackState.ERROR -> {
                hideLoadingOverlay()
                val msg = detail?.takeIf { it.isNotBlank() } ?: "请检查网络后重试，或切换其他频道"
                showErrorOverlay(getString(R.string.error_title), msg)
            }
        }
    }

    private fun showLoadingOverlay(channel: TvChannel) {
        binding.loadingOverlay.animate().cancel()
        binding.loadingOverlay.alpha = 1f
        binding.loadingOverlay.visibility = View.VISIBLE
        binding.loadingChannelTitle.text = "${channel.formattedNumber}  ${channel.name}"
        binding.loadingStatusText.text = getString(R.string.loading_channel_stream, channel.name)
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
                val prev = ChannelNavigator.previousIndex(qualityFocusedPosition, availableQualities.size)
                focusQualityPosition(prev)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                val next = ChannelNavigator.nextIndex(qualityFocusedPosition, availableQualities.size)
                focusQualityPosition(next)
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            -> {
                qualityAdapter.getItemAt(qualityFocusedPosition)?.let(::applyQualitySelection)
                    ?: closeQualityMenu()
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
            KeyEvent.KEYCODE_PAGE_DOWN,
            -> {
                stepChannel(-1)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_PAGE_UP,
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
                val now = System.currentTimeMillis()
                if (now - lastBackPressedAtMs <= EXIT_CONFIRM_WINDOW_MS) {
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
        private const val PREFS_NAME = "cctv_tv_prefs"
        private const val KEY_PREFERRED_QUALITY_FN = "preferred_quality_fn"
        private const val KEY_PREFERRED_QUALITY_LABEL = "preferred_quality_label"
        private const val CHANNEL_ZAP_DEBOUNCE_MS = 320L
        private const val OSD_AUTO_HIDE_MS = 4500L
        private const val NUMBER_ZAP_TIMEOUT_MS = 1100L
        private const val EXIT_CONFIRM_WINDOW_MS = 2000L
    }
}
