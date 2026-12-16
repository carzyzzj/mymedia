package com.cctv.tv.data

import org.json.JSONArray
import org.json.JSONObject

data class BridgeProfile(
    val schemaVersion: Int = SCHEMA_VERSION,
    val componentName: String = "TVA",
    val groupCctv: String = "tabA",
    val groupWeishi: String = "tabB",
    val fieldPid: String = "pid",
    val fieldName: String = "channelName",
    val fieldLogo: String = "tvLogo",
    val fieldStreamId: String = "streamId",
    val fieldVip: String = "isVip",
    val fieldFree: String = "isLimitedFree",
    val actionChange: String = "changeTV",
    val actionReplay: String = "init",
    val playerRef: String = "player",
    val videoIdPrefix: String = "myvideo",
    val qualityPoster: String = "myPoster",
    val qualityBar: String = "controlBar",
    val qualityList: String = "qualityList",
    val qualityActive: String = "qualityNum",
    val qualitySetter: String = "setQuality",
    val qualityFn: String = "fn",
    val qualityName: String = "name",
    val qualityCname: String = "cname",
    val epgPath: String = "jiemudanInfo",
    val epgStatus: String = "sta",
    val epgStart: String = "startTime",
    val epgTitle: String = "name",
    val epgNow: String = "nowPlayItem",
    val epgIndex: String = "tvIndex",
    val generatedAt: String = "",
    val source: String = SOURCE_DEFAULT,
) {

    fun toJsLiteral(): String {
        val fields = JSONObject()
            .put("pid", fieldPid)
            .put("name", fieldName)
            .put("logo", fieldLogo)
            .put("streamId", fieldStreamId)
            .put("vip", fieldVip)
            .put("free", fieldFree)
        val actions = JSONObject()
            .put("change", actionChange)
            .put("replay", actionReplay)
        val quality = JSONObject()
            .put("player", playerRef)
            .put("poster", qualityPoster)
            .put("bar", qualityBar)
            .put("list", qualityList)
            .put("active", qualityActive)
            .put("setter", qualitySetter)
            .put("fn", qualityFn)
            .put("name", qualityName)
            .put("cname", qualityCname)
        val epg = JSONObject()
            .put("path", epgPath)
            .put("status", epgStatus)
            .put("start", epgStart)
            .put("title", epgTitle)
            .put("now", epgNow)
            .put("index", epgIndex)
        val root = JSONObject()
            .put("sv", schemaVersion)
            .put("comp", componentName)
            .put("g", JSONArray().put(groupCctv).put(groupWeishi))
            .put("f", fields)
            .put("a", actions)
            .put("vid", videoIdPrefix)
            .put("q", quality)
            .put("epg", epg)
        return root.toString()
    }

    fun describe(): String = "sv=$schemaVersion comp=$componentName g=$groupCctv/$groupWeishi src=$source"

    companion object {
        const val SCHEMA_VERSION = 1
        const val SOURCE_DEFAULT = "default"
        const val SOURCE_ASSET = "asset"
        const val SOURCE_REMOTE = "remote"

        val DEFAULT = BridgeProfile()

        fun parse(json: String, source: String = SOURCE_REMOTE): BridgeProfile? {
            return try {
                val o = JSONObject(json)
                val sv = o.optInt("schemaVersion", 0)
                if (sv <= 0 || sv > SCHEMA_VERSION) return null

                val comp = o.optJSONObject("component")?.optString("name").orEmpty()
                val channels = o.optJSONObject("channels")
                val groups = channels?.optJSONArray("groups")
                val g1 = groups?.optJSONObject(0)?.optString("key").orEmpty()
                val g2 = groups?.optJSONObject(1)?.optString("key").orEmpty()
                val f = channels?.optJSONObject("fields")

                val actions = o.optJSONObject("actions")
                val player = o.optJSONObject("player")
                val quality = player?.optJSONObject("quality")
                val qFields = quality?.optJSONObject("fields")
                val path = quality?.optString("path").orEmpty()
                val segs = path.split(".")
                val poster = segs.getOrNull(1).orEmpty()
                val bar = segs.getOrNull(3).orEmpty()

                val epg = o.optJSONObject("epg")

                val d = DEFAULT
                BridgeProfile(
                    schemaVersion = sv,
                    componentName = comp.ifBlank { d.componentName },
                    groupCctv = g1.ifBlank { d.groupCctv },
                    groupWeishi = g2.ifBlank { d.groupWeishi },
                    fieldPid = f?.optString("pid").orEmpty().ifBlank { d.fieldPid },
                    fieldName = f?.optString("name").orEmpty().ifBlank { d.fieldName },
                    fieldLogo = f?.optString("logo").orEmpty().ifBlank { d.fieldLogo },
                    fieldStreamId = f?.optString("streamId").orEmpty().ifBlank { d.fieldStreamId },
                    fieldVip = f?.optString("vip").orEmpty().ifBlank { d.fieldVip },
                    fieldFree = f?.optString("free").orEmpty().ifBlank { d.fieldFree },
                    actionChange = actions?.optJSONObject("changeChannel")?.optString("method").orEmpty()
                        .ifBlank { d.actionChange },
                    actionReplay = actions?.optJSONObject("replay")?.optString("method").orEmpty()
                        .ifBlank { d.actionReplay },
                    playerRef = segs.getOrNull(0).orEmpty().ifBlank { d.playerRef },
                    videoIdPrefix = player?.optString("videoIdPrefix").orEmpty()
                        .ifBlank { d.videoIdPrefix },
                    qualityPoster = poster.ifBlank { d.qualityPoster },
                    qualityBar = bar.ifBlank { d.qualityBar },
                    qualityList = quality?.optString("listKey").orEmpty().ifBlank { d.qualityList },
                    qualityActive = quality?.optString("activeKey").orEmpty()
                        .ifBlank { d.qualityActive },
                    qualitySetter = quality?.optJSONObject("setter")?.optString("method").orEmpty()
                        .ifBlank { d.qualitySetter },
                    qualityFn = qFields?.optString("fn").orEmpty().ifBlank { d.qualityFn },
                    qualityName = qFields?.optString("name").orEmpty().ifBlank { d.qualityName },
                    qualityCname = qFields?.optString("cname").orEmpty().ifBlank { d.qualityCname },
                    epgPath = epg?.optString("path").orEmpty().ifBlank { d.epgPath },
                    epgStatus = epg?.optString("statusKey").orEmpty().ifBlank { d.epgStatus },
                    generatedAt = o.optString("generatedAt").orEmpty(),
                    source = source,
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}
