package com.cctv.tv.data

import com.cctv.tv.model.ChannelCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YangshipinChannelParserTest {

    private val samplePayload = """
        {
          "cctv": [
            {"pid":"600001859","name":"CCTV1","logo":"//img.yangshipin.cn/cctv1.png","streamId":"2024078201","isVip":false,"isLimitedFree":false,"domIndex":0},
            {"pid":"600001811","name":"CCTV13","logo":"https://img.yangshipin.cn/cctv13.png","streamId":"2029797201","isVip":false,"isLimitedFree":false,"domIndex":1},
            {"pid":"600099001","name":"CCTV风云剧场频道 (限免)","logo":"","streamId":"20290001","isVip":false,"isLimitedFree":true,"domIndex":2},
            {"pid":"600099637","name":"CCTV世界地理频道 (VIP)","logo":"","streamId":"20290002","isVip":true,"isLimitedFree":false,"domIndex":3},
            {"pid":"600099638","name":"CCTV怀旧剧场（限免）","logo":"","streamId":"20290003","isVip":false,"isLimitedFree":false,"domIndex":4},
            {"pid":"600099639","name":"CCTV卫生健康 (VIP)","logo":"","streamId":"20290004","isVip":false,"isLimitedFree":false,"domIndex":5},
            {"pid":"600001817","name":"CCTV17","logo":"https://img.yangshipin.cn/cctv17.png","streamId":"2029797217","isVip":false,"isLimitedFree":false,"domIndex":6}
          ],
          "weishi": [
            {"pid":"600002309","name":"北京卫视","logo":"https://img.yangshipin.cn/bjws.png","streamId":"2024050001","isVip":false,"isLimitedFree":false,"domIndex":0},
            {"pid":"600002475","name":"湖南卫视","logo":"https://img.yangshipin.cn/hnws.png","streamId":"2024054803","isVip":false,"isLimitedFree":false,"domIndex":1}
          ]
        }
    """.trimIndent()

    @Test
    fun parseExtractedChannelsJson_excludesVipAndLimitedFreeWhilePreservingDomIndex() {
        val channels = YangshipinChannelParser.parseExtractedChannelsJson(samplePayload)

        assertEquals(5, channels.size)
        assertEquals(listOf("CCTV1", "CCTV13", "CCTV17", "北京卫视", "湖南卫视"), channels.map { it.name })

        assertEquals(listOf(1, 2, 3, 4, 5), channels.map { it.number })

        assertEquals(6, channels[2].categoryIndex)
        assertEquals(ChannelCategory.CCTV, channels[2].category)

        assertEquals("https://img.yangshipin.cn/cctv1.png", channels[0].logoUrl)
        assertEquals(1, YangshipinChannelParser.findCctv13Index(channels))

        assertEquals(ChannelCategory.WEISHI, channels[3].category)
        assertEquals(0, channels[3].categoryIndex)
        assertEquals(ChannelCategory.WEISHI, channels[4].category)
        assertEquals(1, channels[4].categoryIndex)
    }

    @Test
    fun findCctv13Index_matchesByNameWhenPidAbsent() {
        val domOnlyPayload = """
            {
              "cctv": [
                {"pid":"","name":"CCTV1","domIndex":0},
                {"pid":"","name":"CCTV风云剧场 (限免)","domIndex":1},
                {"pid":"","name":"CCTV13","domIndex":2}
              ],
              "weishi": []
            }
        """.trimIndent()
        val channels = YangshipinChannelParser.parseExtractedChannelsJson(domOnlyPayload)
        assertEquals(2, channels.size)
        assertEquals(1, YangshipinChannelParser.findCctv13Index(channels))
        assertEquals(2, channels[1].categoryIndex)
    }

    @Test
    fun parseQualityListJson_parsesAndDeduplicatesOptionsInOrder() {
        val raw = """
            [
              {"fn":"fhd","label":"蓝光 1080P"},
              {"fn":"shd","label":"超清 720P"},
              {"fn":"hd","label":"高清 540P"},
              {"fn":"hd","label":"高清 540P"}
            ]
        """.trimIndent()
        val parsed = YangshipinChannelParser.parseQualityListJson(raw)
        assertEquals(3, parsed.size)
        assertEquals("fhd", parsed[0].fn)
        assertEquals("蓝光 1080P", parsed[0].label)
        assertEquals("shd", parsed[1].fn)
        assertEquals("超清 720P", parsed[1].label)
        assertEquals("hd", parsed[2].fn)
        assertEquals("高清 540P", parsed[2].label)
    }

    @Test
    fun parseExtractedChannelsJson_handlesBlankOrInvalidJson() {
        assertTrue(YangshipinChannelParser.parseExtractedChannelsJson("").isEmpty())
        assertTrue(YangshipinChannelParser.parseExtractedChannelsJson("{bad").isEmpty())
    }
}
