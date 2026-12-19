package com.imu.pullup.camera

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class FpsPickTest {
    @Test
    fun prefersExactThenNarrowestContaining() {
        val r = listOf(15 to 30, 30 to 30, 15 to 60, 60 to 60, 30 to 60)
        assertEquals(60 to 60, pickFpsRange(r, 60))
        assertEquals(30 to 30, pickFpsRange(r, 30))
        assertEquals(30 to 60, pickFpsRange(listOf(15 to 60, 30 to 60), 60))
    }

    @Test
    fun noneWhenUnsupportedOrNotRequested() {
        assertNull(pickFpsRange(listOf(15 to 30, 30 to 30), 60))
        assertNull(pickFpsRange(emptyList(), 60))
        assertNull(pickFpsRange(listOf(60 to 60), 0))
        assertEquals("默认", fpsRangeText(null)); assertEquals("60 fps", fpsRangeText(60 to 60)); assertEquals("30-60 fps", fpsRangeText(30 to 60))
    }
}
