package com.cctv.tv.model

enum class ChannelCategory(val label: String) {
    CCTV("CCTV"),
    WEISHI("卫视"),
}

data class QualityOption(
    val fn: String,
    val label: String,
)

data class TvChannel(
    val number: Int,
    val pid: String,
    val name: String,
    val category: ChannelCategory,
    val categoryIndex: Int,
    val logoUrl: String? = null,
    val streamId: String? = null,
    val nowPlaying: String? = null,
) {
    val formattedNumber: String
        get() = number.toString().padStart(2, '0')

    val liveUrl: String
        get() = if (pid.isNotBlank()) {
            "https://www.yangshipin.cn/tv/home?pid=$pid"
        } else {
            "https://www.yangshipin.cn/tv/home"
        }
}
