package com.cctv.tv.player

import com.cctv.tv.model.QualityOption
import com.cctv.tv.model.TvChannel

enum class PlaybackState {
    IDLE,
    LOADING,
    BUFFERING,
    PLAYING,
    VIP_REQUIRED,
    QUALITY_FALLBACK,
    ERROR,
}

data class PlayerCallbacks(
    val onChannelsExtracted: (channels: List<TvChannel>) -> Unit,
    val onNowPlayingUpdated: (pid: String, programTitle: String) -> Unit,
    val onQualityStateChanged: (
        activeFn: String,
        activeLabel: String,
        options: List<QualityOption>,
    ) -> Unit,
    val onStateChanged: (state: PlaybackState, detail: String?) -> Unit,
    val onQualityApplyFailed: (option: QualityOption, reason: String) -> Unit = { _, _ -> },

    val onWakeRecovered: () -> Unit = {},

    val onWakeStalled: (reason: String) -> Unit = { _ -> },
)

interface LivePlayerController {
    fun loadTvHomeAutoCctv13()
    fun switchToChannel(channel: TvChannel)
    fun selectQuality(option: QualityOption)
    fun reload()

    fun reconnect()

    fun onResume()
    fun onPause()
    fun destroy()
}
