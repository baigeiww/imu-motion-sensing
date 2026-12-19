package com.imu.pullup.ble

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LinkQualityTest {
    @Test
    fun hundredHzInFourFrameCallbacks() {
        val q = LinkQuality()
        var t = 0L
        for (i in 0 until 200) { t += 40_000_000L; q.add(t, 4) }   // 4 frames every 40 ms = 100 Hz
        val hz = q.rateHz(t)
        assertTrue(hz in 99f..101f, "rate was $hz")
        assertEquals(40, q.maxGapMs())
    }

    @Test
    fun longGapAndStaleLinkAreVisible() {
        val q = LinkQuality()
        var t = 0L
        for (i in 0 until 20) { t += 40_000_000L; q.add(t, 4) }
        t += 300_000_000L; q.add(t, 4)
        assertEquals(300, q.maxGapMs())
        assertEquals(0f, q.rateHz(t + 2_000_000_000L))   // nothing for 2 s: reported as no data
    }

    @Test
    fun tooLittleDataIsZero() {
        val q = LinkQuality()
        q.add(1_000_000L, 4)
        assertEquals(0f, q.rateHz(2_000_000L)); assertEquals(0, q.maxGapMs())
    }
}
