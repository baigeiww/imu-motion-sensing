package com.imu.pullup.core

import java.io.File
import java.io.StringWriter
import kotlin.math.*
import kotlin.test.*

class ReviewTest {
    private val c = Config(outputHz = 100.0)
    private val clean = Plan()
    private val half = Plan(fault = AlertType.SHORT_ROM)
    private val kip = Plan(fault = AlertType.KIPPING)
    private val hang = Plan(fault = AlertType.INCOMPLETE_HANG)
    private val List<RepEvent>.reps get() = filterIsInstance<RepCompleted>()
    private val List<RepEvent>.alerts get() = filterIsInstance<Alert>().map { it.repIndex to it.type }
    private val List<RepEvent>.fatigue get() = filterIsInstance<FatigueUpdate>().last()
    private fun rows(vararg plans: Plan) = synth(plans.toList(), hz = 100)

    // Analytic minimum-jerk segments, 100 Hz IMU and 25 fps camera.
    private fun motion(up: Int = 120, down: Int = 120, height: Double = .4, hold: Int = 0,
                       pause: Int? = null, prefix: Int = 0, repeatLast: Int = 1,
                       pullFromHalf: Boolean = false) = buildList {
        var h = 0.0
        var rep = 0
        fun segment(n: Int, target: Double) {
            val delta = target - h
            repeat(n) { k ->
                val u = (k + .5) / n
                val y = h + delta * u.pow(3) * (10 - 15*u + 6*u*u)
                val a = delta * 60 * u * (1-u) * (1-2*u) / (n / 100.0).pow(2)
                val t = size * 10_000_000L
                val s = ImuSample(t, floatArrayOf(0f, 0f, (1+a/9.80665).toFloat()), FloatArray(3), FloatArray(3))
                val f = if (size % 4 != 0) null else VisionFeatures(t, y > .348, (.65-y/.4).toFloat(),
                    (178-240*y).toFloat(), 1f, 1f, .98f)
                add(Tick(s, f, rep))
            }
            h = target
        }
        segment(260, 0.0)
        repeat(prefix) {
            rep++
            segment(120, .4)
            segment(120, 0.0)
            segment(40, 0.0)
        }
        repeat(repeatLast) {
            rep++
            segment(up, height)
            segment(hold, height)
            if (pause != null) {
                segment(80, height / 2)
                segment(pause, height / 2)
                if (pullFromHalf) {
                    rep++
                    segment(100, height)
                }
            }
            segment(down, 0.0)
            segment(40, 0.0)
        }
        segment(100, 0.0)
    }

    @Test fun measuredRateMatrix() {
        for (source in Source.entries) {
            var sets = 0
            var total = 0
            var alerts = 0
            for (hz in listOf(10, 50, 100)) for (duration in listOf(1.5, 2.5, 4.0))
                for (noise in listOf(.001, .004, .008)) for (seed in 1..4) {
                    val travel = listOf(.3, .35, .45, .5)[seed - 1]
                    val data = synth(List(6) { Plan(duration, travel) }, seed * 7919 + sets, hz, noise)
                    val e = runSet(data, Config(outputHz = hz.toDouble()),
                        imu = { source != Source.VISION_ONLY }, vision = { source != Source.IMU_ONLY })
                    val case = "$source $hz $duration $noise $seed"
                    assertEquals((1..6).toList(), e.reps.map { it.index }, case)
                    assertTrue(e.reps.all { it.metrics.source == source }, case)
                    assertTrue(e.alerts.isEmpty(), case)
                    alerts += e.alerts.size
                    sets++
                    total += e.reps.size
                }
            println("measured $source exactSets=$sets matched=$total alerts=$alerts")
        }
    }

    @Test fun h1SlowAndBacklogged() {
        for (ms in listOf(-50, -100, -150, 0)) {
            val data = motion(down = 420).map { row ->
                row.copy(vision = row.vision?.let { it.copy(tNanos = it.tNanos + ms * 1_000_000L) })
            }
            assertEquals(Source.CONFIRMED, runSet(data, c).reps.single().metrics.source)
        }
        for (lag in listOf(70, 80)) {
            val data = rows(clean)
            val events = mutableListOf<RepEvent>()
            val engine = RepEngine(c, listener = events::add)
            repeat(data.size + lag) { k ->
                data.getOrNull(k)?.let { engine.onImu(it.imu) }
                data.getOrNull(k-lag)?.vision?.let(engine::onVision)
            }
            engine.flush()
            assertEquals(1, events.reps.size)
        }
        val quick = synth(List(2) { Plan(1.5) }, hz = 100, pause = 0.0, cosine = true)
        assertEquals(listOf(1, 2), runSet(quick, c).reps.map { it.index })
    }

    @Test fun h2RestBeforeOnset() {
        for (gap in listOf(4.8, 5.0, 6.5, 7.5, 4.4)) {
            val reps = runSet(synth(List(2) { clean }, hz = 100, pause = gap), c).reps
            assertEquals(listOf(1, if (gap > c.restSec) 1 else 2), reps.map { it.index }, "gap=$gap")
            assertTrue(reps.all { it.metrics.source == Source.CONFIRMED && it.metrics.rangeOfMotionM in .35.. .45 })
        }
    }

    private fun pose(t: Long, y: Float, w: Float, elbow: Float? = null, bar: Float = .3f): VisionFeatures {
        val p = mutableMapOf(Joint.NOSE to Keypoint(.5f, y, .98f),
            Joint.LEFT_SHOULDER to Keypoint(.4f, .5f, .98f),
            Joint.RIGHT_SHOULDER to Keypoint(.4f+w, .5f, .98f))
        if (elbow != null) p[Joint.LEFT_ELBOW] = Keypoint(.4f, .6f, elbow)
        return visionFeatures(t, p, bar, c)
    }

    @Test fun h3ProjectedWidth() {
        val fixed = rows(clean).mapIndexed { j, row ->
            val width = .075 - .015 * cos(2 * PI * (j/4).coerceIn(0, 60) / 60)
            row.copy(vision = row.vision?.let { pose(it.tNanos, .39f, width.toFloat()) })
        }
        assertTrue(runSet(fixed, c, imu = { false }).isEmpty())
        val missing = visionFeatures(0, mapOf(Joint.NOSE to Keypoint(.5f, .39f, .98f),
            Joint.LEFT_SHOULDER to Keypoint(.4f, .5f, .98f)), .3f, c)
        assertNotNull(missing.noseToBarNorm)
        assertTrue(missing.confidence < c.alertConfidence)
        for (w in listOf(0f, .04f, .16f, .2f)) {
            val data = rows(clean, clean, clean, clean).map { row ->
                row.copy(vision = row.vision?.let { pose(it.tNanos, .3f + .16f*it.noseToBarNorm!!, w) })
            }
            assertEquals(4, runSet(data, c, imu = { false }).reps.size)
            if (w < c.minImageWidth) {
                val e = runSet(data, c)
                assertTrue(e.reps.all { it.metrics.confidence < c.alertConfidence })
                assertEquals(0f, e.fatigue.confidence)
            }
        }
    }

    @Test fun h4StraightArmsVeto() {
        for (h in listOf(.15, .11)) {
            val data = motion(60, 60, h, repeatLast = 2).map { r ->
                r.copy(vision = r.vision?.let { it.copy(elbowAngleDeg = 178f, noseToBarNorm = it.noseToBarNorm!! + 1.15f) })
            }
            assertTrue(runSet(data, c).isEmpty())
            assertTrue(runSet(data.map { it.copy(vision = it.vision?.copy(elbowAngleDeg = null)) }, c).reps.isNotEmpty())
        }
        assertEquals(1, runSet(rows(half), c).reps.size)
    }

    private val a = packet(0, 0, 2048)
    @Test fun h5EverySplit() {
        val b = packet(-32768, 0, 2048, -16384, 8192, 16384, -8192, 16384, -32768)
        val prefix = a.sliceArray(a.indices.filter { it != 2 })
        for (cut in 0..20) {
            val p = WitParser(c)
            val result = p.feed(prefix + b.copyOf(cut), 10_000_000) +
                p.feed(b.copyOfRange(cut, 20), 20_000_000) + p.feed(a, 30_000_000)
            p.finish()
            assertEquals(listOf(-180f, 0f), result.map { it.angleDeg[2] }, "cut=$cut")
            assertEquals(WitParser.Stats(19, 1), p.stats)
        }
    }

    @Test fun h6ReceiveBoundsAndLoss() {
        for ((ms, n) in listOf(10 to 2, 40 to 4, 110 to 1, 560 to 1, 561 to 1, 580 to 4)) {
            val p = WitParser(c)
            p.feed(a, 0)
            val times = p.feed(ByteArray(n*20) { a[it%20] }, ms*1_000_000L).map { it.tNanos }
            assertTrue(times.first() > 0 && times.zipWithNext().all { it.first < it.second })
            assertEquals(ms*1_000_000L, times.last())
            if (ms == 10) assertTrue(p.timingAnomalies > 0)
            if (ms >= 40) assertEquals((ms-(n-1)*10)*1_000_000L, times.first())
        }
        val events = mutableListOf<RepEvent>()
        val engine = RepEngine(c, listener = events::add)
        val p = WitParser(c)
        rows(clean).forEachIndexed { k, (s) ->
            if (k !in 305..359) p.feed(packet(*s.accG.map { (it*2048).roundToInt() }.toIntArray()), s.tNanos)
                .forEach(engine::onImu)
        }
        engine.flush()
        assertTrue(events.isEmpty())
    }

    @Test fun h7IsolatedPeaks() {
        for (gyro in listOf(true, false)) {
            val data = rows(clean, clean, clean, clean).mapIndexed { j, r ->
                if (gyro) {
                    if (j == 1200) r.copy(imu = r.imu.copy(gyroDps = floatArrayOf(80f,0f,0f))) else r
                } else r.copy(vision = r.vision?.copy(shoulderTiltDeg = if (j == 1200) 1f else 0f))
            }
            val e = runSet(data, c)
            assertTrue(e.alerts.isEmpty(), e.alerts.toString())
            assertTrue(e.reps.last().metrics.suspected.isNotEmpty())
        }
    }

    @Test fun sustainedTilt() {
        val data = rows(clean, clean, clean, clean).map { r ->
            r.copy(vision = r.vision?.copy(shoulderTiltDeg = if (r.rep == 4) 8f else 0f))
        }
        assertEquals(listOf(4 to AlertType.TWIST_LEAN), runSet(data, c).alerts)
        // Quiet-frame jitter should raise the audible floor even if motion
        // frames in the reference cycles happened to have zero tilt.
        val noisy = data.mapIndexed { j, r ->
            if (r.rep == 0) r.copy(vision = r.vision?.copy(shoulderTiltDeg = if (j % 8 == 0) 2f else -2f)) else r
        }
        assertTrue(runSet(noisy, c).alerts.isEmpty())
    }

    @Test fun h8PausedDescent() {
        for (pause in listOf(20, 40)) {
            val e = runSet(motion(down = 80, pause = pause, prefix = 3), c)
            assertTrue(e.alerts.isEmpty(), e.alerts.toString())
            assertEquals(4, e.reps.size)
            assertTrue(e.reps.last().metrics.eccentricSec > 1.5)
        }
        // The standard generator jumps back to zero between plans. Check the
        // next count there, and use a continuous half-height restart for form.
        assertEquals(5, runSet(rows(clean, clean, clean, hang, clean), c).reps.size)
        val e = runSet(motion(prefix = 3, pause = 40, pullFromHalf = true), c)
        assertEquals(5, e.reps.size)
        assertEquals(listOf(4 to AlertType.INCOMPLETE_HANG), e.alerts)
    }

    @Test fun h9ComparableSpeedOnly() {
        val short = runSet(rows(clean, clean, clean, half), c)
        assertEquals(0f, short.fatigue.confidence)
        for (hold in listOf(50, 150, 300)) {
            val e = runSet(motion(hold = hold, prefix = 3), c)
            assertEquals(4, e.reps.size)
            assertEquals(0f, e.fatigue.confidence, "hold=$hold")
            assertEquals(0, e.fatigue.index0to100)
            assertTrue(e.reps.last().metrics.concentricSec in .9..1.5)
            assertTrue(e.reps.last().metrics.eccentricSec in .9..1.5)
            for (imuOnly in listOf(true, false)) {
                val single = runSet(motion(hold = hold, prefix = 3), c, imu = { imuOnly }, vision = { !imuOnly })
                assertEquals(4, single.reps.size)
                assertEquals(0f, single.fatigue.confidence, "hold=$hold imuOnly=$imuOnly")
            }
        }
        val slowStart = runSet(synth(listOf(4.0,4.0,4.0,1.8,3.6).map { Plan(it) }, hz = 100), c)
        assertTrue(slowStart.fatigue.confidence < c.alertConfidence)
        assertTrue(runSet(motion(up = 180, prefix = 3), c).fatigue.index0to100 > 0)
    }

    @Test fun m1ReferenceQuality() {
        for ((plan, flag) in listOf(half to AlertType.SHORT_ROM, kip to AlertType.KIPPING)) {
            val e = runSet(rows(plan, plan, clean, plan), c)
            assertEquals(4, e.reps.size)
            for (k in listOf(0, 1, 3)) assertContains(e.reps[k].metrics.suspected, flag)
            assertEquals(0f, e.fatigue.confidence)
            assertTrue(e.alerts.isEmpty())
        }
    }

    @Test fun m2Remount() {
        for (deg in listOf(180, 90, 0, 245)) for (start in listOf(210, 0)) {
            val angle = Math.toRadians(deg.toDouble())
            val data = motion(repeatLast = 2).mapIndexed { k, row ->
                val z = row.imu.accG[2]
                if (k < start) row else row.copy(imu = row.imu.copy(tNanos = row.imu.tNanos + 1_000_000_000,
                    accG = floatArrayOf(z*sin(angle).toFloat(), 0f, z*cos(angle).toFloat())))
            }
            val reps = runSet(data, c, vision = { false }).reps
            assertEquals(2, reps.size)
            reps.forEach { assertEquals(.4, it.metrics.rangeOfMotionM, .04) }
        }
    }

    @Test fun m3MotionConflict() {
        for (rotate in listOf(true, false)) {
            val data = motion().mapIndexed { k, row ->
                val p = ((k-260)/240.0).coerceIn(0.0, 1.0)
                val theta = Math.toRadians(20.0 * (1-cos(2*PI*p)))
                val z = row.imu.accG[2]
                val acc = if (rotate) floatArrayOf(-z*sin(theta).toFloat(),0f,z*cos(theta).toFloat())
                    else floatArrayOf((.3*sin(4*PI*p)).toFloat(),0f,z)
                val gyro = if (rotate) floatArrayOf(0f,(20*2*PI/2.4*sin(2*PI*p)).toFloat(),0f) else FloatArray(3)
                row.copy(imu = row.imu.copy(accG = acc, gyroDps = gyro))
            }
            val rep = runSet(data, c).reps.single()
            assertEquals(.4, rep.metrics.rangeOfMotionM, .03)
            assertTrue(rep.metrics.confidence < c.alertConfidence)
        }
    }

    @Test fun m4CalibrationCoverageAndRetry() {
        val sparse = Calibrator(c)
        val data = motion()
        for (j in 0..200 step 50) assertTrue(sparse.onImu(data[j].imu)?.successful != true)
        val e = RepEngine(c) {}
        data.take(201).forEach { e.onImu(it.imu.copy(gyroDps = floatArrayOf(0f,0f,40f))) }
        assertFalse(assertNotNull(e.calibration).successful)
        data.take(230).forEach { e.onImu(it.imu.copy(tNanos = it.imu.tNanos + 2_010_000_000)) }
        assertEquals(1f, e.calibration?.quality)
    }

    @Test fun m5RecordingEdges() {
        assertEquals(2, runSet(rows(clean, clean).drop(100), c, vision = { false }).reps.size)
        for (end in listOf(500, 504, 506)) {
            val e = runSet(rows(clean).take(end+1), c)
            assertEquals(1, e.reps.size, "end=$end")
            println("stop tick=$end source=" + e.reps.single().metrics.source)
        }
        for (end in listOf(415, 460)) assertTrue(runSet(rows(clean).take(end), c).isEmpty())
        val engine = RepEngine(c) {}
        rows(clean).take(415).forEach { (s, f) ->
            engine.onImu(s)
            f?.let(engine::onVision)
        }
        assertTrue(engine.calibrationReady && engine.inProgress)
        engine.flush()
        assertFalse(engine.inProgress)
    }

    @Test fun m6ActiveDuration() {
        assertTrue(runSet(motion(40, 40), c).isEmpty())
        assertEquals(Source.CONFIRMED, runSet(motion(300, 300), c).reps.single().metrics.source)
        assertTrue(runSet(motion(350, 350), c).isEmpty())
    }

    @Test fun m7IndependentReferences() {
        val e = runSet(rows(clean, clean, clean, hang), c, imu = { it != 1 })
        assertEquals(Source.CONFIRMED, e.reps.last().metrics.source)
        assertEquals(listOf(4 to AlertType.INCOMPLETE_HANG), e.alerts)
        assertEquals(listOf(4 to AlertType.KIPPING),
            runSet(rows(clean, clean, clean, kip), c, vision = { it != 1 }).alerts)
    }

    @Test fun m8IrrelevantElbow() {
        fun test(score: Float) = runSet(rows(clean, clean, clean, kip).mapIndexed { j, r ->
            r.copy(vision = r.vision?.let { pose(it.tNanos, .3f+.16f*it.noseToBarNorm!!, .16f,
                if (j == 1200) score else null) })
        }, c)
        val low = test(.59f)
        val high = test(.60f)
        assertEquals(low, high)
        assertEquals(listOf(4 to AlertType.KIPPING), high.alerts)
    }

    @Test fun m9ReplayTimer() {
        val out = StringWriter()
        val csv = SessionCsv(out)
        val live = mutableListOf<RepEvent>()
        val e = RepEngine(c, listener = live::add)
        val data = rows(clean)
        for ((s, v) in data.take(531)) {
            csv.write(s)
            e.onImu(s)
            if (v != null && v.tNanos < 5_000_000_000) {
                csv.write(v)
                e.onVision(v)
            }
        }
        csv.writeTime(6_100_000_000L)
        e.advanceTime(6_100_000_000L)
        for (v in data.drop(500).mapNotNull { it.vision }) {
            csv.write(v)
            e.onVision(v)
        }
        e.flush()
        val replay = mutableListOf<RepEvent>()
        val file = File.createTempFile("timer-", ".csv").apply { deleteOnExit() }
        file.writeText(out.toString())
        ReplayRunner.run(file, RepEngine(c, listener = replay::add))
        assertEquals(live, replay)
        assertEquals(Source.IMU_ONLY, live.reps.single().metrics.source)
    }

    @Test fun legacyCsvAndImageScale() {
        val out = StringWriter()
        val csv = SessionCsv(out)
        val frame = pose(1, .2f, .2f)
        csv.write(frame)
        csv.write(motion().first().imu)
        val old = out.toString().trimEnd().lines().joinToString("\n") { it.substringBeforeLast(',') }
        for ((text, expected) in listOf(out.toString() to frame, old to frame.copy(imageWidth = null))) {
            val read = mutableListOf<VisionFeatures>()
            var count = 0
            SessionCsv.read(text.reader(), { count++ }, read::add)
            assertEquals(1, count)
            assertEquals(listOf(expected), read)
        }
    }

    @Test fun m10FiniteCsv() {
        for (bar in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)) {
            val f = pose(1, .2f, .2f, bar = bar)
            assertNull(f.noseToBarNorm)
            assertNull(f.chinAboveBar)
            assertEquals(0f, f.confidence)
            val out = StringWriter()
            val csv = SessionCsv(out)
            csv.write(f.copy(noseToBarNorm = bar, shoulderTiltDeg = bar, confidence = bar))
            csv.write(motion().first().imu)
            var count = 0
            SessionCsv.read(out.toString().reader(), { count++ }, { assertNull(it.noseToBarNorm) })
            assertEquals(1, count)
        }
    }

    @Test fun l1NestedFlush() {
        val reps = mutableListOf<Int>()
        lateinit var engine: RepEngine
        engine = RepEngine(c) {
            if (it is RepCompleted) {
                reps.add(it.index)
                if (it.index == 1) engine.flush()
            }
        }
        rows(clean).take(520).forEach { engine.onImu(it.imu) }
        engine.flush()
        assertEquals(listOf(1), reps)
    }

    @Test fun l2MalformedCalibration() {
        val cal = Calibration(DoubleArray(2), 1.0, 0.0, DoubleArray(3), 0.0, 1f, true)
        val engine = RepEngine(c, cal) {}
        motion().take(2).forEach { engine.onImu(it.imu) }
        assertNull(engine.calibration)
        val up = doubleArrayOf(0.0, 0.0, 1.0)
        val bad = cal.copy(up = up, gyroBiasDps = doubleArrayOf(0.0, Double.NaN, 0.0))
        assertNull(RepEngine(c, bad) {}.calibration)
        val copy = RepEngine(c, cal.copy(up = up)) {}
        up.fill(0.0)
        assertEquals(1.0, copy.calibration!!.up.norm())
    }

    @Test fun l3UnrepresentablePeriod() {
        assertFailsWith<IllegalArgumentException> { Config(outputHz = Double.MIN_VALUE) }
    }
}
