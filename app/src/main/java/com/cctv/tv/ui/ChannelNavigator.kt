package com.cctv.tv.ui

object ChannelNavigator {

    fun previousIndex(currentIndex: Int, totalCount: Int): Int {
        if (totalCount <= 0) return -1
        val safe = currentIndex.coerceIn(0, totalCount - 1)
        return (safe - 1 + totalCount) % totalCount
    }

    fun nextIndex(currentIndex: Int, totalCount: Int): Int {
        if (totalCount <= 0) return -1
        val safe = currentIndex.coerceIn(0, totalCount - 1)
        return (safe + 1) % totalCount
    }

    fun resolveChannelNumber(channelNumber: Int, totalCount: Int): Int? {
        if (totalCount <= 0) return null
        return if (channelNumber in 1..totalCount) channelNumber - 1 else null
    }
}
