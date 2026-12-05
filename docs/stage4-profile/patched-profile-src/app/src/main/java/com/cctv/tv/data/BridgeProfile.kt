package com.cctv.tv.data

import org.json.JSONArray
import org.json.JSONObject

data class BridgeProfile(
    val schemaVersion: Int = SCHEMA_VERSION,
    val componentName: String? = "TVA",

    val groups: List<String> = listOf("tabA", "tabB"),
    val fieldPid: String = "pid",
    val fieldName: String = "channelName",
    val fieldLogo: String = "tvLogo",
    val fieldStreamId: String = "streamId",
    val fieldVip: String = "isVip",
    val fieldLimitedFree: String = "isLimitedFree",
    val changeChannelMethod: String = "changeTV",
    val replayMethod: String = "init",
    val videoIdPrefix: String = "myvideo",

    val playerRef: String = "player",
    val posterField: String = "myPoster",
    val controlBarRef: String = "controlBar",
    val qualityListKey: String = "qualityList",
    val qualityFnKey: String = "fn",
    val qualityNameKey: String = "name",
    val qualityCnameKey: String = "cname",
    val qualityUrlKey: String = "url",

    val qualityActiveKeys: List<String> = listOf("qualityNum", "activeFn"),
    val qualitySetter: String = "setQuality",
    val epgPath: String = "jiemudanInfo",
    val epgStatusKey: String = "sta",
    val epgTitleKey: String = "name",
    val epgStartKey: String = "startTime",

    val directM3u8: Boolean = true,
    val generatedAt: String = "",
    val source: String = SOURCE_BUILTIN,
) {

    fun toJsLiteral(): String {
        val o = JSONObject()
            .put("sv", schemaVersion)
            .put("groups", JSONArray(groups))
            .put(
                "f",
                JSONObject()
                    .put("pid", fieldPid)
                    .put("name", fieldName)
                    .put("logo", fieldLogo)
                    .put("streamId", fieldStreamId)
                    .put("vip", fieldVip)
                    .put("limitedFree", fieldLimitedFree),
            )
            .put(
                "act",
                JSONObject()
                    .put("change", changeChannelMethod)
                    .put("replay", replayMethod),
            )
            .put("vid", videoIdPrefix)
            .put(
                "q",
                JSONObject()
                    .put("playerRef", playerRef)
                    .put("poster", posterField)
                    .put("bar", controlBarRef)
                    .put("list", qualityListKey)
                    .put("fn", qualityFnKey)
                    .put("name", qualityNameKey)
                    .put("cname", qualityCnameKey)
                    .put("url", qualityUrlKey)
                    .put("active", JSONArray(qualityActiveKeys))
                    .put("setter", qualitySetter),
            )
            .put(
                "epg",
                JSONObject()
                    .put("path", epgPath)
                    .put("status", epgStatusKey)
                    .put("title", epgTitleKey)
                    .put("start", epgStartKey),
            )
            .put("directM3u8", directM3u8)
        return o.toString()
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val SOURCE_BUILTIN = "builtin"
        const val SOURCE_ASSET = "asset"
        const val SOURCE_CACHE = "cache"
        const val SOURCE_REMOTE = "remote"

        val DEFAULT = BridgeProfile()

        fun parse(json: String, source: String = SOURCE_REMOTE): BridgeProfile? {
            return try {
                val o = JSONObject(json)
                val sv = o.optInt("schemaVersion", 0)
                if (sv != SCHEMA_VERSION) return null

                val channels = o.optJSONObject("channels")
                val groupsArr = channels?.optJSONArray("groups")
                val groups = buildList {
                    if (groupsArr != null) {
                        for (i in 0 until groupsArr.length()) {
                            val k = groupsArr.optJSONObject(i)?.optString("key").orEmpty()
                            if (k.isNotEmpty()) add(k)
                        }
                    }
                }.ifEmpty { DEFAULT.groups }

                val f = channels?.optJSONObject("fields")
                val actions = o.optJSONObject("actions")
                val player = o.optJSONObject("player")
                val quality = player?.optJSONObject("quality")
                val qFields = quality?.optJSONObject("fields")
                val epg = o.optJSONObject("epg")
                val stream = o.optJSONObject("stream")

                val activeKey = quality?.optString("activeKey").orEmpty()
                val activeKeys = buildList {
                    if (activeKey.isNotEmpty()) add(activeKey)

                    DEFAULT.qualityActiveKeys.forEach { if (it != activeKey) add(it) }
                }

                BridgeProfile(
                    schemaVersion = sv,
                    componentName = o.optJSONObject("component")?.optString("name")?.ifEmpty { null },
                    groups = groups,
                    fieldPid = f?.optString("pid").orEmpty().ifEmpty { DEFAULT.fieldPid },
                    fieldName = f?.optString("name").orEmpty().ifEmpty { DEFAULT.fieldName },
                    fieldLogo = f?.optString("logo").orEmpty().ifEmpty { DEFAULT.fieldLogo },
                    fieldStreamId = f?.optString("streamId").orEmpty().ifEmpty { DEFAULT.fieldStreamId },
                    fieldVip = f?.optString("vip").orEmpty().ifEmpty { DEFAULT.fieldVip },
                    fieldLimitedFree = f?.optString("free").orEmpty().ifEmpty { DEFAULT.fieldLimitedFree },
                    changeChannelMethod = actions?.optJSONObject("changeChannel")?.optString("method")
                        ?.ifEmpty { null } ?: DEFAULT.changeChannelMethod,
                    replayMethod = actions?.optJSONObject("replay")?.optString("method")
                        ?.ifEmpty { null } ?: DEFAULT.replayMethod,
                    videoIdPrefix = player?.optString("videoIdPrefix").orEmpty().ifEmpty { DEFAULT.videoIdPrefix },
                    qualityListKey = quality?.optString("listKey").orEmpty().ifEmpty { DEFAULT.qualityListKey },
                    qualityFnKey = qFields?.optString("fn").orEmpty().ifEmpty { DEFAULT.qualityFnKey },
                    qualityNameKey = qFields?.optString("name").orEmpty().ifEmpty { DEFAULT.qualityNameKey },
                    qualityCnameKey = qFields?.optString("cname").orEmpty().ifEmpty { DEFAULT.qualityCnameKey },
                    qualityUrlKey = qFields?.optString("url").orEmpty().ifEmpty { DEFAULT.qualityUrlKey },
                    qualityActiveKeys = activeKeys,
                    qualitySetter = quality?.optJSONObject("setter")?.optString("method")
                        ?.ifEmpty { null } ?: DEFAULT.qualitySetter,
                    epgPath = epg?.optString("path").orEmpty().ifEmpty { DEFAULT.epgPath },
                    epgStatusKey = epg?.optString("statusKey").orEmpty().ifEmpty { DEFAULT.epgStatusKey },
                    directM3u8 = stream?.optBoolean("directM3u8") ?: DEFAULT.directM3u8,
                    generatedAt = o.optString("generatedAt"),
                    source = source,
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}
