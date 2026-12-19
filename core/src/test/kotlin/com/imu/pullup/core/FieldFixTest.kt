package com.imu.pullup.core

import kotlin.test.*

/** Regressions from the first field sessions (2026-12-19). */
class FieldFixTest {
    private val c = Config(outputHz = 100.0)

    /** The camera counted "reps" while the wearer was still settling and the IMU had not calibrated. */
    @Test fun visionHeldWhileSensorStreamsButUncalibrated() {
        val events = mutableListOf<RepEvent>()
        val e = RepEngine(c) { events.add(it) }
        for ((s, f) in synth(listOf(Plan(), Plan()), hz = 100)) {
            e.onImu(s.copy(gyroDps = floatArrayOf(60f, 0f, 0f))) // never calm enough to calibrate
            f?.let(e::onVision)
        }
        assertTrue(events.filterIsInstance<RepCompleted>().isEmpty())
    }

    /** No sensor at all: camera-only counting still works. */
    @Test fun visionCountsWithoutSensor() {
        val events = mutableListOf<RepEvent>()
        val e = RepEngine(c) { events.add(it) }
        for ((_, f) in synth(listOf(Plan(), Plan()), hz = 100)) f?.let(e::onVision)
        e.flush()
        assertTrue(events.filterIsInstance<RepCompleted>().size >= 1)
    }

    /** One violent sample read as "sensor re-mounted" and wiped the detector mid-rep (session 154826). */
    @Test fun singleTiltedSampleDoesNotRemount() {
        val events = mutableListOf<RepEvent>()
        val e = RepEngine(c) { events.add(it) }
        var k = 0
        for ((s, f) in synth(listOf(Plan(), Plan()), hz = 100)) {
            k++
            val cal = e.calibration
            val sample = if (k == 300 && cal != null) {
                val u = cal.up
                val p = if (kotlin.math.abs(u[0]) < 0.9) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 1.0, 0.0)
                val d = p.dot(u)
                val perp = DoubleArray(3) { p[it] - d * u[it] }
                val n = perp.norm()
                s.copy(accG = FloatArray(3) { (perp[it] / n * 1.05).toFloat() })
            } else s
            e.onImu(sample)
            f?.let(e::onVision)
        }
        e.flush()
        assertTrue(events.filterIsInstance<RepCompleted>().size >= 2)
    }
}
