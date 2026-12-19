package com.imu.pullup.core

import java.io.File
import java.io.StringReader
import java.io.StringWriter
import kotlin.test.*

class InputTest {
    @Test fun calibrationAndRetry() {
        val hang = synth(emptyList())
        val engine = RepEngine {}
        for ((sample) in hang) {
            engine.onImu(sample.copy(gyroDps = floatArrayOf(45f, 0f, 0f)))
        }
        assertFalse(assertNotNull(engine.calibration).successful)
        for ((sample) in hang) engine.onImu(sample.copy(tNanos = sample.tNanos + 5_000_000_000))
        val cal = assertNotNull(engine.calibration)
        assertTrue(cal.successful)
        assertEquals(1.0, cal.up.norm(), 1e-6)
        assertTrue(cal.gravityG in 0.95..1.05 && cal.noiseG in 0.001..0.01 && cal.quality > 0.7f)
    }

    /** Field data 2026-12-19: BLE delivered ~100 Hz with an 80 ms hole every ~0.25 s; calibration never completed. */
    @Test fun calibrationSurvivesBleJitter() {
        val c = Calibrator(Config(outputHz = 100.0))
        var t = 1_000_000_000L
        var result: Calibration? = null
        var i = 0
        while (result == null && i < 1000) {
            t += if (i % 25 == 24) 80_000_000L else 8_000_000L // average ~10.9 ms, i.e. ~92 Hz
            result = c.onImu(ImuSample(t, floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, 0f), floatArrayOf(0f, 0f, 0f)))
            i++
        }
        assertTrue(assertNotNull(result).successful)
    }

    @Test fun calibrationRejectsMovingAndSparseInput() {
        val c = Calibrator()
        val frames = synth(emptyList())
        val result = frames.mapIndexedNotNull { i, (s) ->
            c.onImu(s.copy(accG = floatArrayOf(0f, 0f, if (i % 2 == 0) 1.25f else 0.75f)))
        }.single()
        assertFalse(result.successful)
        val sparse = Calibrator()
        frames.filterIndexed { i, _ -> i % 50 == 0 }.forEach { assertNull(sparse.onImu(it.imu)) }
    }

    @Test fun landmarksAndMissingValues() {
        val pose = mapOf(
            Joint.NOSE to Keypoint(0.5f, 0.0f, 0.98f),
            Joint.LEFT_SHOULDER to Keypoint(0.25f, 0.5f, 0.95f),
            Joint.RIGHT_SHOULDER to Keypoint(0.75f, 0.5f, 0.95f),
            Joint.LEFT_ELBOW to Keypoint(0.0f, 0.5f, 0.93f),
            Joint.LEFT_WRIST to Keypoint(0f, 0.25f, 0.99f),
            Joint.RIGHT_WRIST to Keypoint(1f, 0.25f, 0.99f),
        )
        val f = visionFeatures(1, pose)
        assertEquals(-0.5f, f.noseToBarNorm)
        assertEquals(true, f.chinAboveBar)
        assertEquals(0f, f.shoulderTiltDeg)
        assertEquals(2f, f.gripWidthRatio)
        assertEquals(90f, f.elbowAngleDeg!!, 1e-4f)
        val missing = visionFeatures(2, pose + (Joint.NOSE to Keypoint(0f, 0f, 0.1f)))
        assertNull(missing.chinAboveBar)
        assertNull(missing.noseToBarNorm)
        assertEquals(0f, missing.confidence)
        val noGrip = visionFeatures(3, pose - Joint.RIGHT_WRIST, 0.25f)
        assertNull(noGrip.gripWidthRatio)
        assertEquals(f.noseToBarNorm, noGrip.noseToBarNorm)
    }

    @Test fun replayMatchesLive() {
        val dir = File("build/replay").apply { mkdirs() }
        val file = File.createTempFile("session-", ".csv", dir)
        val data = synth(List(3) { Plan() } + Plan(fault = AlertType.SHORT_ROM) + Plan())
        val live = runSet(data, vision = { it != 5 })
        file.bufferedWriter().use { writer ->
            val csv = SessionCsv(writer)
            for ((imu, vision, rep) in data) {
                csv.write(imu)
                if (rep != 5 && vision != null) csv.write(vision)
            }
        }
        val replay = mutableListOf<RepEvent>()
        ReplayRunner.run(file, RepEngine(listener = replay::add))
        assertTrue(live.any { it is Alert })
        assertEquals(live, replay)
    }

    @Test fun nullableCsvAndMalformedRows() {
        val out = StringWriter()
        val row = VisionFeatures(9_876_543_210_123L, null, null, 95f, null, null, 0f)
        SessionCsv(out).write(row)
        val read = mutableListOf<VisionFeatures>()
        SessionCsv.read(StringReader(out.toString()), { fail() }, read::add)
        assertEquals(listOf(row), read)
        assertFailsWith<IllegalArgumentException> {
            SessionCsv.read(StringReader(out.toString() + "bad,row"), {}, {})
        }
    }
}
