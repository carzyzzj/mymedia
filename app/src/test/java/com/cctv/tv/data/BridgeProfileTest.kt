package com.cctv.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BridgeProfileTest {

    private fun assetJson(): String = File("src/main/assets/profile.json").readText()

    @Test
    fun parsesBundledProfile() {
        val p = BridgeProfile.parse(assetJson(), BridgeProfile.SOURCE_ASSET)
        assertNotNull(p)
        p!!
        assertEquals("TVA", p.componentName)
        assertEquals("tabA", p.groupCctv)
        assertEquals("tabB", p.groupWeishi)
        assertEquals("channelName", p.fieldName)
        assertEquals("tvLogo", p.fieldLogo)
        assertEquals("changeTV", p.actionChange)
        assertEquals("player", p.playerRef)
        assertEquals("myPoster", p.qualityPoster)
        assertEquals("controlBar", p.qualityBar)
        assertEquals("qualityList", p.qualityList)
        assertEquals("myvideo", p.videoIdPrefix)
        assertEquals("jiemudanInfo", p.epgPath)
        assertEquals("sta", p.epgStatus)
    }

    @Test
    fun jsLiteralCarriesCoreKeys() {
        val js = BridgeProfile.DEFAULT.toJsLiteral()
        listOf("comp", "\"g\"", "tabA", "tabB", "channelName", "controlBar", "qualityNum").forEach {
            assertTrue("missing $it in $js", js.contains(it))
        }
    }

    @Test
    fun rejectsWrongSchema() {
        assertEquals(null, BridgeProfile.parse("{\"schemaVersion\":99}"))
        assertEquals(null, BridgeProfile.parse("not json"))
    }

    @Test
    fun shortLiteralIsNotAcceptedAsSource() {
        val short = BridgeProfile.DEFAULT.toJsLiteral()
        assertEquals(null, BridgeProfile.parse(short))
    }
}
