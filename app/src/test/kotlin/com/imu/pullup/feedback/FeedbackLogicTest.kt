package com.imu.pullup.feedback

import com.imu.pullup.core.AlertType
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class FeedbackLogicTest {
    private var now = 0L
    private fun limiter() = CueLimiter({ now })

    @Test
    fun alertTextCoversEveryType() {
        for (t in AlertType.values()) {
            assertTrue(AlertText.label(t).isNotBlank())
            assertTrue(AlertText.spoken(t).isNotBlank())
        }
        assertEquals("身体晃动", AlertText.label(AlertType.KIPPING))
        assertEquals("幅度不够,拉到下巴过杠", AlertText.spoken(AlertType.SHORT_ROM))
    }

    @Test
    fun globalGapBlocksSecondCueWithin2500ms() {
        val l = limiter()
        assertTrue(l.tryAcquire("a"))
        now = 2499
        assertFalse(l.tryAcquire("b"))
        now = 2500
        assertTrue(l.tryAcquire("b"))
    }

    @Test
    fun sameKeyBlockedFor6s() {
        val l = limiter()
        assertTrue(l.tryAcquire("a"))
        now = 3000
        assertTrue(l.tryAcquire("b"))
        now = 5999
        assertFalse(l.tryAcquire("a"))
        now = 6000
        assertTrue(l.tryAcquire("a"))
    }

    @Test
    fun safetyBypassesGlobalGapButNotKeyGap() {
        val l = limiter()
        assertTrue(l.tryAcquire("a"))
        now = 100
        assertTrue(l.tryAcquire("lost", CuePriority.SAFETY))
        now = 200
        assertFalse(l.tryAcquire("lost", CuePriority.SAFETY))
    }

    @Test
    fun lowPriorityDoesNotStartGlobalGap() {
        val l = limiter()
        assertTrue(l.tryAcquire("rep", CuePriority.LOW, 0L))
        now = 10
        assertTrue(l.tryAcquire("alert"))
        now = 20
        assertFalse(l.tryAcquire("rep", CuePriority.LOW, 0L)) // blocked by the alert's global gap
    }

    @Test
    fun resetClearsState() {
        val l = limiter()
        assertTrue(l.tryAcquire("a"))
        l.reset()
        assertTrue(l.tryAcquire("a"))
    }

    @Test
    fun fatigueCueFiresOncePerLevel() {
        val f = FatigueCue()
        assertNull(f.update(69))
        assertEquals(FatigueCue.Level.HIGH, f.update(70))
        assertNull(f.update(80))
        assertEquals(FatigueCue.Level.VERY_HIGH, f.update(90))
        assertNull(f.update(100))
        f.reset()
        assertEquals(FatigueCue.Level.VERY_HIGH, f.update(95))
        assertNull(f.update(72))
    }

    @Test
    fun dropStaleKeepsOnlyRecent() {
        val items = listOf(PendingCue("old", 0, false), PendingCue("new", 2000, true))
        assertEquals(listOf("new"), dropStale(items, 3500).map { it.text })
        assertEquals(listOf("old", "new"), dropStale(items, 3000).map { it.text })
    }
}
