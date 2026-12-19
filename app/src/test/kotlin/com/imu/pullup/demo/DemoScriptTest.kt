package com.imu.pullup.demo

import com.imu.pullup.core.Alert
import com.imu.pullup.core.AlertType
import com.imu.pullup.core.Config
import com.imu.pullup.core.FatigueUpdate
import com.imu.pullup.core.RepCompleted
import com.imu.pullup.core.RepEngine
import com.imu.pullup.core.RepEvent
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.Test

class DemoScriptTest {
    private fun replay(script: DemoScript, imu: Boolean = true, vision: Boolean = true): Pair<RepEngine, List<RepEvent>> {
        val events = mutableListOf<RepEvent>()
        val engine = RepEngine(Config(outputHz = script.rateHz), listener = { events.add(it) })
        val i = if (imu) script.imuSamples() else emptyList()
        val v = if (vision) script.visionFeatures() else emptyList()
        var a = 0
        var b = 0
        while (a < i.size || b < v.size) {
            if (b >= v.size || (a < i.size && i[a].tNanos <= v[b].tNanos)) engine.onImu(i[a++])
            else engine.onVision(v[b++])
        }
        engine.advanceTime(script.durationNanos)
        engine.flush()
        return engine to events
    }

    @Test
    fun planMatchesSpec() {
        val plan = DemoScript().plan
        assertEquals((1..12).toList(), plan.map { it.index })
        assertEquals(DemoKind.KIPPING, plan[4].kind)
        assertEquals(DemoKind.SHORT_ROM, plan[7].kind)
        assertEquals(DemoKind.FAST_DESCENT, plan[9].kind)
        assertEquals(DemoKind.TWIST_LEAN, plan[10].kind)
        assertEquals(DemoKind.INCOMPLETE_HANG, plan[11].kind)
        assertEquals("第5次:借力摆荡", plan[4].label)
        assertEquals(setOf(1, 2, 3, 4, 6, 7, 9), plan.filter { it.kind == DemoKind.STANDARD }.map { it.index }.toSet())
    }

    @Test
    fun clocksAreMonotonicAndMountingIsNotAxisAligned() {
        val script = DemoScript()
        val imu = script.imuSamples()
        val vision = script.visionFeatures()
        assertEquals(0L, imu.first().tNanos)
        assertEquals(0L, vision.first().tNanos)
        assertTrue(imu.zipWithNext().all { (a, b) -> b.tNanos > a.tNanos })
        assertTrue(vision.zipWithNext().all { (a, b) -> b.tNanos > a.tNanos })
        assertTrue(imu.last().tNanos <= script.durationNanos && vision.last().tNanos <= script.durationNanos)
        val quiet = imu.filter { it.tNanos < 2_000_000_000L }
        val mean = DoubleArray(3) { k -> quiet.sumOf { it.accG[k].toDouble() } / quiet.size }
        val norm = sqrt(mean.sumOf { it * it })
        assertTrue(abs(norm - 1.0) < 0.05, "gravity norm $norm")
        assertTrue(mean.all { abs(it) / norm < 0.9 && abs(it) / norm > 0.05 }, "axis aligned: ${mean.toList()}")
    }

    @Test
    fun determinism() {
        val a = DemoScript(seed = 5)
        val b = DemoScript(seed = 5)
        val ia = a.imuSamples()
        val ib = b.imuSamples()
        assertEquals(ia.size, ib.size)
        for (k in ia.indices) {
            assertEquals(ia[k].tNanos, ib[k].tNanos)
            assertTrue(ia[k].accG.contentEquals(ib[k].accG) && ia[k].gyroDps.contentEquals(ib[k].gyroDps))
        }
        assertEquals(a.visionFeatures(), b.visionFeatures())
        // A repeated call on the same instance is also identical.
        assertTrue(ia[500].accG.contentEquals(a.imuSamples()[500].accG))
        assertNotEquals(a.visionFeatures(), DemoScript(seed = 6).visionFeatures())
    }

    @Test
    fun fusedReplayCountsAlertsAndFatigue() {
        val (engine, events) = replay(DemoScript())
        assertTrue(engine.calibration?.successful == true, "calibration failed")
        val reps = events.filterIsInstance<RepCompleted>()
        assertEquals((1..12).toList(), reps.map { it.index })
        val alerts = events.filterIsInstance<Alert>().groupBy({ it.repIndex }, { it.type })
        val expected = mapOf(
            5 to AlertType.KIPPING, 8 to AlertType.SHORT_ROM, 10 to AlertType.FAST_DESCENT,
            11 to AlertType.TWIST_LEAN, 12 to AlertType.INCOMPLETE_HANG,
        )
        for ((rep, type) in expected) assertTrue(alerts[rep]?.contains(type) == true, "rep $rep expected $type, got ${alerts[rep]}")
        for (rep in listOf(1, 2, 3, 4, 6, 7, 9)) assertTrue(alerts[rep].isNullOrEmpty(), "false alarm on rep $rep: ${alerts[rep]}")
        val fatigue = events.filterIsInstance<FatigueUpdate>().map { it.index0to100 }
        val first = fatigue.first { it > 0 }
        assertTrue(fatigue.last() >= 35, "last fatigue ${fatigue.last()}")
        assertTrue(fatigue.last() >= first + 20, "fatigue first=$first last=${fatigue.last()} all=$fatigue")
    }

    @Test
    fun singleStreamReplaysStillCountTwelve() {
        val imuOnly = replay(DemoScript(), vision = false).second.filterIsInstance<RepCompleted>()
        assertEquals((1..12).toList(), imuOnly.map { it.index })
        val visionOnly = replay(DemoScript(), imu = false).second.filterIsInstance<RepCompleted>()
        assertEquals((1..12).toList(), visionOnly.map { it.index })
    }
}
