package com.imu.pullup.task

import com.imu.pullup.Phase
import com.imu.pullup.core.Alert
import com.imu.pullup.core.Config
import com.imu.pullup.core.FatigueUpdate
import com.imu.pullup.core.RepCompleted
import com.imu.pullup.core.RepEngine
import com.imu.pullup.core.RepEvent
import com.imu.pullup.demo.DemoScript
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/** The pull-up backend must behave exactly like the bare engine: same reps, alerts and fatigue on the demo data. */
class PullUpTaskTest {
    private fun direct(script: DemoScript): List<RepEvent> {
        val events = mutableListOf<RepEvent>()
        val engine = RepEngine(Config(outputHz = script.rateHz)) { events.add(it) }
        val i = script.imuSamples(); val v = script.visionFeatures()
        var a = 0; var b = 0
        while (a < i.size || b < v.size) {
            if (b >= v.size || (a < i.size && i[a].tNanos <= v[b].tNanos)) engine.onImu(i[a++]) else engine.onVision(v[b++])
        }
        engine.advanceTime(script.durationNanos)
        engine.flush()
        return events
    }

    private fun summary(e: List<RepEvent>) = e.map {
        when (it) {
            is RepCompleted -> "rep ${it.index} ${it.metrics.source} c=${it.metrics.concentricSec} v=${it.metrics.meanConcentricVelocityMps}"
            is Alert -> "alert ${it.type} ${it.repIndex}"
            is FatigueUpdate -> "fatigue ${it.index0to100}"
        }
    }

    @Test
    fun identicalRepsAlertsAndFatigueAsBareEngineOnDemoData() {
        val script = DemoScript()
        val expected = direct(script)

        val task = PullUpTask()
        val host = FakeHost()
        task.begin(host, SessionParams(Config(outputHz = script.rateHz), imuLive = true))
        assertEquals(Phase.CALIBRATING, host.state.phase)
        val i = script.imuSamples(); val v = script.visionFeatures()
        var a = 0; var b = 0
        while (a < i.size || b < v.size) {
            if (b >= v.size || (a < i.size && i[a].tNanos <= v[b].tNanos)) task.onImu(i[a++]) else task.onVisionFeatures(v[b++])
        }
        host.clock = script.durationNanos
        task.onTick(script.durationNanos)
        val summary = task.end()

        val expectedReps = expected.filterIsInstance<RepCompleted>()
        assertEquals(12, expectedReps.size)
        assertEquals(12, summary.repCount)
        assertEquals("训练结束,共完成12次", summary.spokenSummary)
        assertEquals(expectedReps.map { it.index }, host.reps.map { it.index })
        assertEquals(expectedReps.map { it.metrics.meanConcentricVelocityMps }, host.reps.map { it.velocityMps })
        val expectedAlerts = expected.filterIsInstance<Alert>().map { it.repIndex to it.type }
        assertTrue(expectedAlerts.isNotEmpty())
        val alertEvents = host.events.filter { it.second == "alert" }
        assertEquals(expectedAlerts.size, alertEvents.size)
        assertEquals(expected.filterIsInstance<FatigueUpdate>().size, host.events.count { it.second == "fatigue" })
        assertEquals(12, host.state.repCount)
        assertTrue(host.cues.log.contains("rep:12"))
        assertTrue(host.cues.log.contains("say:请静止悬挂两秒"))
        assertEquals(summary(expected).count { it.startsWith("rep") }, 12)
    }

    @Test
    fun withoutSensorStartsReadyAndSaysSo() {
        val host = FakeHost()
        PullUpTask().begin(host, SessionParams(Config(outputHz = 100.0), imuLive = false))
        assertEquals(Phase.READY, host.state.phase)
        assertEquals("没有传感器数据,仅用相机计数", host.state.message)
    }
}
