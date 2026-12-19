package com.imu.pullup.task

import com.imu.pullup.core.ImuSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TapDetectorTest {
    private fun s(tMs: Long, az: Float) = ImuSample(tMs * 1_000_000L, floatArrayOf(0f, 0f, az), floatArrayOf(0f, 0f, 0f), floatArrayOf(0f, 0f, 0f))

    @Test
    fun threeIrregularTapsAreFound() {
        val d = TapDetector()
        var found = 0
        var t = 0L
        val tapAt = setOf(500L, 800L, 1350L)
        for (i in 0 until 200) {
            t = i * 10L
            val az = if (t in tapAt) 6f else 1f
            if (d.onSample(s(t, az)) != null) found++
        }
        // each tap = a rise and a fall within 150 ms -> exactly one event per tap
        assertEquals(3, found)
        assertEquals(3, d.count)
    }

    @Test
    fun gentleMotionIsIgnored() {
        val d = TapDetector()
        for (i in 0 until 100) assertNull(d.onSample(s(i * 10L, 1f + 0.1f * (i % 3))))
    }

    @Test
    fun firstSampleNeverFires() {
        assertNull(TapDetector().onSample(s(0, 9f)))
        assertNotNull(TapDetector().also { it.onSample(s(0, 1f)) }.onSample(s(10, 6f)))
    }
}
