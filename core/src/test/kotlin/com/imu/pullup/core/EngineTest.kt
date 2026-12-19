package com.imu.pullup.core

import kotlin.math.abs
import kotlin.test.*

class EngineTest {
    @Test fun cleanMatrix() {
        val plans = 6
        val failures = mutableListOf<String>()
        for (mode in Source.entries) {
            val errors = mutableListOf<Int>()
            var alerts = 0
            var reps = 0
            var matched = 0
            for (hz in listOf(10, 50, 100)) for (duration in listOf(1.5, 2.5, 4.0))
                for (noise in listOf(0.001, 0.004, 0.008)) for (seed in 1..4) {
                    val travel = listOf(0.3, 0.35, 0.45, 0.5)[seed - 1]
                    val data = synth(List(plans) { Plan(duration, travel) }, seed * 7919 + errors.size, hz, noise)
                    val events = runSet(data, imu = { mode != Source.VISION_ONLY }, vision = { mode != Source.IMU_ONLY })
                    val counted = events.filterIsInstance<RepCompleted>()
                    val error = counted.size - plans
                    errors.add(error)
                    matched += counted.count { it.metrics.source == mode }
                    val falseReps = events.filterIsInstance<Alert>().distinctBy { it.repIndex }.size
                    if (falseReps > 0) println("unexpected $events")
                    alerts += falseReps
                    reps += counted.size
                    if (abs(error) > 1 || falseReps != 0)
                        failures.add("$mode hz=$hz duration=$duration noise=$noise seed=$seed error=$error alarms=$falseReps")
                }
            val histogram = errors.groupingBy { it }.eachCount().toSortedMap()
            println("clean $mode sets=${errors.size} errors=$histogram sourceMatches=$matched/$reps falseAlerts=$alerts/${errors.size * plans} rate=${alerts.toDouble() / (errors.size * plans)}")
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun variableCadence() {
        // Change both phase times proportionally, keeping travel and form fixed.
        val plans = listOf(3.8, 3.6, 4.0, 2.6, 1.5, 2.2).map { Plan(it) }
        val failures = mutableListOf<String>()
        val errors = mutableListOf<Int>()
        var alerts = 0
        for (hz in listOf(20, 50, 200)) for (seed in 101..108) {
            val events = runSet(synth(plans, seed, hz, noise = 0.003))
            val error = events.count { it is RepCompleted } - plans.size
            val alarms = events.filterIsInstance<Alert>()
            errors.add(error)
            alerts += alarms.distinctBy { it.repIndex }.size
            if (abs(error) > 1 || alarms.isNotEmpty()) failures.add("hz=$hz seed=$seed error=$error $alarms")
        }
        println("variable sets=${errors.size} errors=${errors.groupingBy { it }.eachCount()} falseAlerts=$alerts/${errors.size * plans.size}")
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun isolatedFaults() {
        val found = AlertType.entries.associateWith { fault ->
            val data = synth(List(3) { Plan() } + Plan(fault = fault))
            val events = runSet(data)
            val alerts = events.filterIsInstance<Alert>()
            println("$fault ${events.filterIsInstance<RepCompleted>().last()} alerts=$alerts")
            alerts.map { it.repIndex to it.type }
        }
        for ((fault, alerts) in found) assertEquals(listOf(4 to fault), alerts)
    }

    @Test fun fatigue() {
        fun trend(plans: List<Plan>) = runSet(synth(plans)).filterIsInstance<FatigueUpdate>().map { it.index0to100 }
        val slow = trend(listOf(1.8, 1.8, 1.8, 2.1, 2.5, 3.0, 3.5, 4.0).map { Plan(it) })
        val steady = trend(List(slow.size) { Plan(1.8) })
        println("fatigue slow=$slow steady=$steady")
        assertEquals(8, slow.size)
        assertEquals(slow.size, steady.size)
        assertTrue(slow.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(slow.last() > steady.max() + 50)
    }

    @Test fun dropoutAndResume() {
        val data = synth(List(7) { Plan() })
        val events = runSet(data, imu = { it !in 4..5 }, vision = { it !in 2..3 })
        val reps = events.filterIsInstance<RepCompleted>()
        assertEquals(listOf(Source.CONFIRMED, Source.IMU_ONLY, Source.IMU_ONLY, Source.VISION_ONLY,
            Source.VISION_ONLY, Source.CONFIRMED, Source.CONFIRMED), reps.map { it.metrics.source })
        assertTrue(reps[0].metrics.confidence > reps[1].metrics.confidence)
        assertTrue(reps[0].metrics.confidence > reps[3].metrics.confidence)
        assertNull(reps[3].metrics.peakSwingDps)
        assertTrue(events.none { it is Alert })
    }

    @Test fun silenceAndRest() {
        val events = mutableListOf<RepEvent>()
        val engine = RepEngine(listener = events::add)
        val data = synth(List(2) { Plan() })
        for (offset in listOf(0L, 20_000_000_000L)) {
            for ((s, f) in data) {
                engine.onImu(s.copy(tNanos = s.tNanos + offset))
                f?.let { engine.onVision(it.copy(tNanos = it.tNanos + offset)) }
            }
            assertEquals(StreamHealth(true, true), engine.streamHealth)
            engine.advanceTime(offset + data.last().imu.tNanos + 1_000_000_000)
            assertEquals(StreamHealth(false, false), engine.streamHealth)
        }
        assertEquals(listOf(1, 2, 1, 2), events.filterIsInstance<RepCompleted>().map { it.index })
    }

    @Test fun walkingAndBeltAdjustment() {
        val walk = synth(List(20) { Plan(0.6, 0.045) }, pause = 0.0, cosine = true)
        val adjusted = walk.mapIndexed { i, row ->
            if (i in 400..415) row.copy(imu = row.imu.copy(gyroDps = floatArrayOf(0f, 500f, 50f))) else row
        }
        assertTrue(runSet(adjusted).isEmpty())
    }

    @Test fun continuousReps() {
        val data = synth(List(8) { Plan() }, pause = 0.0, cosine = true)
        for (mode in Source.entries) {
            val reps = runSet(data, imu = { mode != Source.VISION_ONLY }, vision = { mode != Source.IMU_ONLY })
                .filterIsInstance<RepCompleted>()
            println("continuous $mode ${reps.map { it.metrics.source }}")
            assertTrue(abs(reps.size - 8) <= 1)
        }
    }

    @Test fun bothStreamsResumeWithinSet() {
        val events = mutableListOf<RepEvent>()
        val engine = RepEngine(listener = events::add)
        val data = synth(List(4) { Plan() })
        for ((s, v, index) in data) {
            if (index == 2) {
                engine.advanceTime(s.tNanos)
                continue
            }
            engine.onImu(s)
            v?.let(engine::onVision)
        }
        engine.flush()
        assertEquals(StreamHealth(true, true), engine.streamHealth)
        assertEquals(listOf(1, 2, 3), events.filterIsInstance<RepCompleted>().map { it.index })
    }

    @Test fun motionMetrics() {
        val reps = runSet(synth(List(5) { Plan() })).filterIsInstance<RepCompleted>()
        assertEquals(5, reps.size)
        for ((_, m) in reps) {
            assertEquals(Source.CONFIRMED, m.source)
            assertEquals(0.4, m.rangeOfMotionM, 0.08)
            assertEquals(1.2, m.concentricSec, 0.3)
            assertEquals(1.2, m.eccentricSec, 0.3)
            assertEquals(0.4 / 1.2, m.meanConcentricVelocityMps, 0.09)
        }
    }

    @Test fun uncertainFaultIsLogOnly() {
        val events = runSet(synth(List(3) { Plan() } + Plan(fault = AlertType.KIPPING)), vision = { false })
        assertTrue(events.none { it is Alert })
        assertContains(events.filterIsInstance<RepCompleted>().last().metrics.suspected, AlertType.KIPPING)
    }
}
