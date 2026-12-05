package com.cctv.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChannelNavigatorTest {

    @Test
    fun previousIndex_wrapsAroundFromFirstToLast() {
        assertEquals(50, ChannelNavigator.previousIndex(0, 51))
        assertEquals(12, ChannelNavigator.previousIndex(13, 51))
        assertEquals(-1, ChannelNavigator.previousIndex(0, 0))
    }

    @Test
    fun nextIndex_wrapsAroundFromLastToFirst() {
        assertEquals(0, ChannelNavigator.nextIndex(50, 51))
        assertEquals(14, ChannelNavigator.nextIndex(13, 51))
        assertEquals(-1, ChannelNavigator.nextIndex(0, 0))
    }

    @Test
    fun resolveChannelNumber_validatesRange() {
        assertEquals(0, ChannelNavigator.resolveChannelNumber(1, 51))
        assertEquals(13, ChannelNavigator.resolveChannelNumber(14, 51))
        assertEquals(50, ChannelNavigator.resolveChannelNumber(51, 51))
        assertNull(ChannelNavigator.resolveChannelNumber(0, 51))
        assertNull(ChannelNavigator.resolveChannelNumber(52, 51))
        assertNull(ChannelNavigator.resolveChannelNumber(1, 0))
    }
}
