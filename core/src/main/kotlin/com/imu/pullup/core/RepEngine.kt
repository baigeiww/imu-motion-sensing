package com.imu.pullup.core

import kotlin.math.*

/** Serialize inputs on one thread with a shared monotonic nanosecond clock.
 * Match overlapping cycles before timing out to single-stream evidence.
 * Keep separate set references so a dropout never mixes length scales. */
class RepEngine(
    private val config: Config = Config(),
    calibration: Calibration? = null,
    private val listener: (RepEvent) -> Unit,
) {
    private fun validated(value: Calibration?): Calibration? {
        if (value == null || !value.successful || value.up.size != 3 || value.gyroBiasDps.size != 3 ||
            value.gyroBiasDps.any { !it.isFinite() } || value.quality !in config.minCalQuality..1f ||
            abs(value.up.norm() - 1) !in 0.0..config.gravityToleranceG ||
            abs(value.gravityG - 1) !in 0.0..config.gravityToleranceG ||
            value.noiseG !in 0.0..config.maxNoiseG || value.gyroNoiseDps !in 0.0..config.maxRestDps) return null
        return value.copy(up = value.up.copyOf(), gyroBiasDps = value.gyroBiasDps.copyOf())
    }

    var calibration: Calibration? = validated(calibration)
        private set
    var streamHealth = StreamHealth(false, false)
        private set
    /** True after a usable static window, false while checking a remount. */
    val calibrationReady get() = imu != null
    /** A capture controller can keep recording through braking or visual dwell. */
    val inProgress get() = imu?.inProgress == true || vision.inProgress || pendingImu != null || pendingVision != null

    private var calibrator = Calibrator(config)
    private val early = Calibrator(config.copy(calibrationSec = config.earlyWindowSec))
    private var prefix: Calibration? = null
    private val buffer = ArrayDeque<ImuSample>()
    private var imu = this.calibration?.let { ImuDetector(config, it) }
    private val vision = VisionDetector(config)
    private var lastImu: Long? = null
    private var firstImu: Long? = null
    private var tiltedSince: Long? = null
    private var lastVision: Long? = null
    private var now = Long.MIN_VALUE
    private var pendingImu: Cycle? = null
    private var pendingVision: Cycle? = null
    private val recent = ArrayDeque<Cycle>()
    private val elbows = ArrayDeque<VisionFeatures>()
    private var lastRep: Long? = null
    private var index = 0
    private val imuBase = mutableListOf<Cycle>()
    private val visionBase = mutableListOf<Cycle>()
    private var unstable = false

    fun onImu(sample: ImuSample) {
        val t = sample.tNanos
        if (!sample.valid() || lastImu?.let { t <= it } == true) return
        val gap = lastImu?.let { seconds(t - it) >= config.gapSec } == true
        lastImu = t
        if (firstImu == null) firstImu = t
        advanceTime(t)
        val cal = calibration
        if (imu != null && cal != null) {
            val a = DoubleArray(3) { sample.accG[it].toDouble() }
            val tilted = abs(a.norm() - 1) <= config.gravityToleranceG && a.dot(cal.up) < a.norm() * config.remountCos
            if (!tilted) tiltedSince = null else if (tiltedSince == null) tiltedSince = t
            if (tilted && seconds(t - (tiltedSince ?: t)) >= config.remountHoldSec) {
                tiltedSince = null
                imu = null
                calibration = null
                imuBase.clear()
                calibrator = Calibrator(config.copy(calibrationSec = config.remountSec))
            }
        }
        val detector = imu
        if (detector != null) {
            detector.feed(sample)?.let { match(it, true) }
            return
        }
        if (gap) {
            prefix = null
            buffer.clear()
        }
        // If movement interrupts the first full window, replay only the suffix
        // after a dense, unusually quiet prefix. Never integrate uncalibrated samples.
        if (prefix == null) {
            prefix = early.onImu(sample)?.takeIf { it.successful && it.quality >= config.earlyQuality }
        }
        if (prefix != null) {
            buffer.addLast(sample)
            if (seconds(t - buffer.first().tNanos) > config.calibrationSec) {
                buffer.clear()
                prefix = null
            }
        }
        val result = calibrator.onImu(sample) ?: return
        val chosen = if (result.successful) result else prefix ?: result
        calibration = chosen
        if (chosen.successful) {
            val next = ImuDetector(config, chosen)
            imu = next
            if (!result.successful) buffer.forEach { next.feed(it)?.let { cycle -> match(cycle, true) } }
        }
        prefix = null
        buffer.clear()
    }

    fun onVision(features: VisionFeatures) {
        val t = features.tNanos
        if (lastVision?.let { t <= it } == true) return
        if (features.confidence !in config.minPointConfidence..1f || features.noseToBarNorm?.isFinite() != true ||
            features.imageWidth?.let { !it.isFinite() || it <= 0 } == true) {
            advanceTime(t)
            return
        }
        lastVision = t
        advanceTime(t)
        elbows.addLast(features)
        while (seconds(t - elbows.first().tNanos) > config.maxRepSec + config.fusionSec + config.bottomHoldSec)
            elbows.removeFirst()
        vision.feed(features)?.let { cycle ->
            // Grabbing the bar or settling in looks like a rep to the camera. While a sensor is streaming but not
            // calibrated yet, hold vision-only counts (give up after visionNeedsImuSec so a bad sensor cannot block counting).
            val waiting = streamHealth.imuActive && imu == null &&
                firstImu?.let { seconds(now - it) < config.visionNeedsImuSec } == true
            if (!waiting) match(cycle, false)
        }
    }

    fun advanceTime(tNanos: Long) {
        now = max(now, tNanos)
        fun active(t: Long?) = t != null && seconds(now - t) < config.gapSec
        streamHealth = StreamHealth(active(lastImu), active(lastVision))
        val hold = config.fusionSec + config.bottomHoldSec
        pendingImu?.takeIf {
            seconds(now - it.end) > hold && !(streamHealth.visionActive && vision.tracking(it))
        }?.let {
            pendingImu = null
            emit(it, null)
        }
        pendingVision?.takeIf {
            seconds(now - it.end) > hold && !(streamHealth.imuActive && imu?.tracking(it) == true)
        }?.let {
            pendingVision = null
            emit(null, it)
        }
    }

    /** At recording stop accept only braked returns or visual bottom evidence.
     * Remove pending work before calling any synchronous listener. */
    fun flush() {
        imu?.finish()?.let { match(it, true) }
        vision.finish()?.let { match(it, false) }
        val i = pendingImu
        val v = pendingVision
        pendingImu = null
        pendingVision = null
        if (i != null) emit(i, null)
        if (v != null) emit(null, v)
    }

    private fun same(a: Cycle, b: Cycle): Boolean {
        val shared = seconds(min(a.end, b.end) - max(a.start, b.start))
        return shared >= config.overlapFraction * min(a.up + a.down, b.up + b.down) &&
            (abs(seconds(a.top - b.top)) <= config.peakMatchSec ||
                abs(seconds(a.end - b.end)) <= config.fusionSec)
    }

    private fun match(cycle: Cycle, fromImu: Boolean) {
        if (recent.any { same(cycle, it) }) return
        val other = if (fromImu) pendingVision else pendingImu
        if (other != null && same(cycle, other)) {
            pendingVision = null
            pendingImu = null
            if (fromImu) emit(cycle, other) else emit(other, cycle)
        } else if (fromImu) {
            val prior = pendingImu
            pendingImu = cycle
            if (prior != null) emit(prior, null)
        } else {
            val prior = pendingVision
            pendingVision = cycle
            if (prior != null) emit(null, prior)
        }
    }

    private fun straightArms(cycle: Cycle): Boolean {
        val frames = elbows.filter { abs(seconds(it.tNanos - cycle.top)) <= config.elbowWindowSec }
        if (frames.isEmpty() || frames.any { it.confidence < config.alertConfidence ||
                it.chinAboveBar != false || (it.elbowAngleDeg ?: return false) !in config.straightElbowDeg..180f })
            return false
        return seconds(frames.last().tNanos - frames.first().tNanos) >= config.elbowWindowSec &&
            frames.first().tNanos < cycle.top && frames.last().tNanos > cycle.top &&
            frames.zipWithNext().all { (a,b) -> seconds(b.tNanos - a.tNanos) <= config.evidenceGapSec }
    }

    private fun emit(i: Cycle?, v: Cycle?) {
        val cycle = i ?: checkNotNull(v)
        if (recent.any { same(it, cycle) }) return
        recent.addLast(cycle)
        while (seconds(cycle.end - recent.first().end) > config.restSec + config.maxRepSec) recent.removeFirst()
        if (straightArms(v ?: cycle)) return
        // Group by quiet time BEFORE the rise. A timer cannot reset an active detector.
        if (lastRep?.let { seconds(cycle.start - it) >= config.restSec } == true) {
            index = 0
            imuBase.clear()
            visionBase.clear()
            unstable = false
        }
        lastRep = max(cycle.end, v?.end ?: cycle.end)
        index++
        val source = when {
            i == null -> Source.VISION_ONLY
            v == null -> Source.IMU_ONLY
            else -> Source.CONFIRMED
        }
        val conflict = i != null && v != null && i.dynamic &&
            abs(i.travel - v.travel) > config.travelConflict * v.travel
        // Braking at a mid-descent pause may have ended IMU integration early.
        val extended = i != null && v != null && seconds(v.end - i.end) > config.fusionSec
        val primary = when {
            conflict -> v
            extended -> i.copy(end = v.end, down = seconds(v.end - i.top) - i.holdSec)
            else -> cycle
        }
        val weakVision = v != null && v.confidence < config.alertConfidence
        val provisional = i?.provisionalEnd == true || v?.provisionalEnd == true
        val confidence = if (i != null && v != null && !conflict && !provisional && !weakVision)
            sqrt(i.confidence * v.confidence) else config.singleConfidence * primary.confidence
        val flags = mutableSetOf<AlertType>()
        val supported = mutableSetOf<AlertType>()
        val base = if (i != null && !conflict) imuBase else visionBase
        val ready = base.size == config.baselineReps
        val visionReady = visionBase.size == config.baselineReps
        val imuReady = imuBase.size == config.baselineReps
        if (v?.limitedFlexion == true) flags.add(AlertType.SHORT_ROM)
        if (v?.elevated == true) flags.add(AlertType.INCOMPLETE_HANG)
        if (ready) {
            if (primary.travel < base.median { it.travel } * config.shortRatio) {
                flags.add(AlertType.SHORT_ROM)
                if (v != null && !v.clearedBar && visionReady && v.travel < visionBase.median { it.travel } * config.shortRatio)
                    supported.add(AlertType.SHORT_ROM)
            } else if (!primary.plateau && fastDescent(primary, base)) {
                flags.add(AlertType.FAST_DESCENT)
                if (v != null && visionReady && fastDescent(v, visionBase)) supported.add(AlertType.FAST_DESCENT)
            }
        }
        if (i != null) {
            val floor = (calibration?.gyroNoiseDps ?: 0.0) * config.noiseMargin
            fun rotation(flag: AlertType, peak: Double, sustained: Double, value: (Cycle) -> Double) {
                val gate = if (imuReady) max(floor, imuBase.median(value) * config.rotationRatio)
                    else config.obviousRotationDps
                if (peak > gate) flags.add(flag)
                if (imuReady && sustained > gate) supported.add(flag)
            }
            rotation(AlertType.KIPPING, i.swing!!, i.sustainedSwing) { it.swing!! }
            rotation(AlertType.TWIST_LEAN, i.twist!!, i.sustainedTwist) { it.twist!! }
        }
        if (v != null && visionReady) {
            val full = visionBase.median { it.travel }
            if (v.endHeight!! - visionBase.median { it.endHeight!! } > full * config.hangDeficit) {
                flags.add(AlertType.INCOMPLETE_HANG)
                supported.add(AlertType.INCOMPLETE_HANG)
            }
            val tilts = visionBase.mapNotNull { it.tilt }
            if (v.tilt != null && tilts.size >= config.baselineReps) {
                val gate = tilts.median { it } * config.rotationRatio
                if (v.tilt > gate) flags.add(AlertType.TWIST_LEAN)
                val floor = max(config.minTiltDeg, v.tiltNoise * config.noiseMargin)
                if (v.sustainedTilt > max(floor, gate)) supported.add(AlertType.TWIST_LEAN)
            }
        }
        val comparable = !extended && !conflict && !primary.dynamic && !provisional && !weakVision &&
            i?.plateau != true && v?.plateau != true && AlertType.SHORT_ROM !in flags
        if (comparable && flags.isEmpty()) {
            if (i != null && !imuReady) imuBase.add(i)
            if (v != null && !visionReady) visionBase.add(v)
        }
        if (ready && comparable && (primary.speed > base.median { it.speed } * config.speedSpread ||
                base.maxOf { it.speed } > base.minOf { it.speed } * config.speedSpread)) unstable = true
        val usable = ready && comparable && !unstable
        val loss = if (usable) (1 - primary.speed / base.median { it.speed }).coerceIn(0.0, 1.0) else 0.0
        val score = (100 * loss / config.lossAtMax).roundToInt().coerceIn(0, 100)
        val metrics = RepMetrics(primary.up, primary.down, primary.speed, primary.travel,
            i?.swing, i?.twist, confidence, source, flags.toSet())
        val repIndex = index
        listener(RepCompleted(repIndex, metrics))
        if (confidence >= config.alertConfidence) {
            for (flag in flags) if (flag in supported) listener(Alert(flag, confidence, repIndex))
        }
        listener(FatigueUpdate(score, 100 * loss, null, if (usable) confidence else 0f))
    }

    private fun fastDescent(rep: Cycle, base: List<Cycle>) =
        rep.down < base.median { it.down } * config.fastRatio &&
            rep.down / rep.up < base.median { it.down / it.up } * config.fastRatio

    private fun <T> List<T>.median(value: (T) -> Double): Double {
        val sorted = map(value).sorted()
        return (sorted[(size - 1) / 2] + sorted[size / 2]) / 2
    }
}
