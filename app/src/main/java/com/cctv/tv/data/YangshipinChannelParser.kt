package com.cctv.tv.data

import com.cctv.tv.model.ChannelCategory
import com.cctv.tv.model.QualityOption
import com.cctv.tv.model.TvChannel
import org.json.JSONArray
import org.json.JSONObject

object YangshipinChannelParser {

    const val TV_HOME_URL = "https://www.yangshipin.cn/tv/home"
    const val DEFAULT_CCTV13_PID = "600001811"
    const val DEFAULT_CCTV13_URL = "$TV_HOME_URL?pid=$DEFAULT_CCTV13_PID"

    /** 带 pid 直接进某个频道，比先进首页再切换快一截 */
    fun buildTvHomeUrl(pid: String): String {
        return if (pid.isBlank()) TV_HOME_URL else "$TV_HOME_URL?pid=$pid"
    }

    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    fun parseExtractedChannelsJson(rawJson: String): List<TvChannel> {
        if (rawJson.isBlank()) return emptyList()
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()

        val result = mutableListOf<TvChannel>()
        val seenKeys = LinkedHashSet<String>()

        fun appendArray(key: String, category: ChannelCategory) {
            val arr = root.optJSONArray(key) ?: return
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val rawName = obj.optString("name").trim()
                val isVip = obj.optBoolean("isVip", false) || containsVipTag(rawName)
                val isLimitedFree = obj.optBoolean("isLimitedFree", false) || containsLimitedFreeTag(rawName)
                if (isVip || isLimitedFree) continue

                val cleanedName = cleanChannelName(rawName)
                if (cleanedName.isEmpty()) continue
                val pid = obj.optString("pid").trim()
                val dedupeKey = if (pid.isNotEmpty()) "${category.name}:$pid" else "${category.name}:$cleanedName"
                if (!seenKeys.add(dedupeKey)) continue

                val logo = normalizeUrl(obj.optString("logo"))
                val streamId = obj.optString("streamId").trim().ifEmpty { null }
                val domIndex = if (obj.has("domIndex")) obj.optInt("domIndex", i) else i

                result += TvChannel(
                    number = result.size + 1,
                    pid = pid,
                    name = cleanedName,
                    category = category,
                    categoryIndex = domIndex,
                    logoUrl = logo.ifEmpty { null },
                    streamId = streamId,
                )
            }
        }

        appendArray("cctv", ChannelCategory.CCTV)
        appendArray("weishi", ChannelCategory.WEISHI)
        return result
    }

    fun findCctv13Index(channels: List<TvChannel>): Int {
        if (channels.isEmpty()) return -1
        val byPid = channels.indexOfFirst { it.pid == DEFAULT_CCTV13_PID }
        if (byPid >= 0) return byPid

        val byName = channels.indexOfFirst { ch ->
            val normalized = ch.name.uppercase().replace("-", "").replace(" ", "")
            normalized == "CCTV13" || normalized.startsWith("CCTV13")
        }
        return if (byName >= 0) byName else 0
    }

    /**
     * 按频道名找索引，例如 "CCTV1"。
     * 名称里的 CCTV1 / CCTV-1 / CCTV 1 / CCTV1综合 都认，且不会误中 CCTV10~CCTV19：
     * 取 "CCTV" 后面的数字做精确比较。
     */
    fun findChannelIndexByName(channels: List<TvChannel>, channelName: String): Int {
        val target = channelNumber(channelName) ?: return -1
        // CCTV 优先，卫视类频道名里没有 CCTV 编号
        val cctvFirst = channels.withIndex().sortedBy { (_, ch) ->
            if (ch.category == ChannelCategory.CCTV) 0 else 1
        }
        for ((index, ch) in cctvFirst) {
            if (channelNumber(ch.name) == target) return index
        }
        return -1
    }

    /** 从 "CCTV-1 综合" 这类名字里抠出频道号，没有就返回 null */
    private fun channelNumber(name: String): Int? {
        val match = Regex("CCTV[-\\s_]*0*(\\d{1,2})", RegexOption.IGNORE_CASE).find(name) ?: return null
        return match.groupValues[1].toIntOrNull()
    }

    fun cleanChannelName(raw: String): String {
        return raw
            .replace("(VIP)", "", ignoreCase = true)
            .replace("（VIP）", "", ignoreCase = true)
            .replace("(限免)", "")
            .replace("（限免）", "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun containsVipTag(raw: String): Boolean {
        return raw.contains("(VIP)", ignoreCase = true) || raw.contains("（VIP）", ignoreCase = true)
    }

    private fun containsLimitedFreeTag(raw: String): Boolean {
        return raw.contains("(限免)") || raw.contains("（限免）")
    }

    fun parseQualityListJson(rawJson: String): List<QualityOption> {
        if (rawJson.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(rawJson) }.getOrNull() ?: return emptyList()
        val seen = LinkedHashSet<String>()
        val result = mutableListOf<QualityOption>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val fn = obj.optString("fn").trim()
            val label = obj.optString("label").trim()
            if (fn.isEmpty() || label.isEmpty()) continue
            if (!seen.add(fn)) continue
            result += QualityOption(fn = fn, label = label)
        }
        return result
    }

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.isEmpty() -> ""
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            else -> ""
        }
    }
}
