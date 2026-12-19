package com.imu.pullup.core

import kotlin.math.*

internal data class Cycle(
    val end: Long,
    val up: Double,
    val down: Double,
    val travel: Double,
    val confidence: Float,
    val swing: Double? = null,
    val twist: Double? = null,
    val endHeight: Double? = null,
    val tilt: Double? = null,
    val sustainedSwing: Double = 0.0,
    val sustainedTwist: Double = 0.0,
    val sustainedTilt: Double = 0.0,
    val tiltNoise: Double = 0.0,
    val clearedBar: Boolean = false,
    val limitedFlexion: Boolean = false,
    val elevated: Boolean = false,
    val holdSec: Double = 0.0,
    val dynamic: Boolean = false,
    val provisionalEnd: Boolean = false,
) {
    val plateau get() = holdSec > 0
    val top get() = end - ((down + holdSec) * 1e9).roundToLong()
    val start get() = top - (up * 1e9).roundToLong()
    val speed get() = travel / up
    fun plausible(c: Config) = up >= c.minPhaseSec && down >= c.minPhaseSec &&
        up + down in c.minRepSec..c.maxRepSec && travel in c.minTravelM..c.maxTravelM
}

/**
 * Resolve the gyro into components parallel and perpendicular to local up.
 * Integrate smoothed vertical acceleration only within a movement, enforcing
 * zero initial velocity. Stop on braking after a sustained negative velocity.
 */
internal class ImuDetector(private val c: Config, private val cal: Calibration) {
    private val up = cal.up.copyOf()
    private var last: Long? = null
    private var filtered = 0.0
    private data class Step(val start: Long, val end: Long, val a: Double, val swing: Double, val twist: Double, val lateral: Double) {
        val dt = seconds(end - start)
    }
    private val lead = ArrayDeque<Step>()
    private val steps = mutableListOf<Step>()
    private var onset = 0L
    val inProgress get() = steps.isNotEmpty()
    fun tracking(cycle: Cycle) = inProgress && onset <= cycle.top
    private var velocity = 0.0
    private var lowest = 0.0
    private var braking = 0.0
    private var falling = false

    private fun clear() {
        lead.clear()
        steps.clear()
        velocity = 0.0
        lowest = 0.0
        braking = 0.0
        falling = false
    }

    // Correct constant bias by enforcing zero velocity at both endpoints.
    private fun complete(atStop: Boolean = false): Cycle? {
        val start = steps.first().start
        val end = steps.last().end
        val bias = velocity / seconds(end - start)
        var v = 0.0
        var h = 0.0
        var height = 0.0
        var top = start
        val speeds = DoubleArray(steps.size)
        var apex = 0
        for ((k, step) in steps.withIndex()) {
            val change = (step.a - bias) * step.dt
            h += (v + change / 2) * step.dt
            speeds[k] = abs(v)
            v += change
            if (h > height) {
                apex = k
                height = h
                top = step.end
            }
        }
        // A small integration drift can move the maximum to the very end
        // of a static hold. Measure contiguous low speed around that maximum.
        var first = apex
        var last = apex
        while (first > 0 && speeds[first - 1] <= c.topSpeedMps) first--
        while (last < steps.lastIndex && speeds[last + 1] <= c.topSpeedMps) last++
        val hold = seconds(steps[last].end - steps[first].end).takeIf { it >= c.topHoldSec } ?: 0.0
        if (hold > 0) top = steps[first].end
        fun sustained(value: (Step) -> Double) = steps.zipWithNext { a, b ->
            if (b.dt <= c.evidenceGapSec) min(value(a), value(b)) else 0.0
        }.maxOrNull() ?: 0.0
        // Integration needs pre-roll and filter tail. Neither is active movement.
        val finish = max(top, end - (c.filterSec * 1e9).roundToLong())
        val cycle = Cycle(finish, seconds(top - onset), seconds(finish - top) - hold, height, cal.quality,
            steps.maxOf { it.swing }, steps.maxOf { it.twist },
            sustainedSwing = sustained { it.swing }, sustainedTwist = sustained { it.twist },
            holdSec = hold, dynamic = steps.any { it.lateral > c.lateralG }, provisionalEnd = atStop)
        clear()
        val required = if (atStop) c.flushReturn else c.returnFraction
        return cycle.takeIf { it.plausible(c) && h <= height * (1 - required) }
    }

    fun finish(): Cycle? {
        if (falling && braking > 0 && lowest < 0 && velocity >= lowest * (1 - c.brakeFraction))
            return complete(atStop = true)
        clear()
        return null
    }

    private fun append(step: Step) {
        steps.add(step)
        velocity += step.a * step.dt
        lowest = min(lowest, velocity)
    }

    fun feed(s: ImuSample): Cycle? {
        val t = s.tNanos
        val previous = last
        last = t
        if (previous == null) return null
        val dt = seconds(t - previous)
        val a = DoubleArray(3) { s.accG[it].toDouble() }
        val w = DoubleArray(3) { s.gyroDps[it] - cal.gyroBiasDps[it] }
        if (dt >= c.gapSec || w.norm() > c.maxBodyDps) {
            clear()
            filtered = 0.0
            return null
        }
        val alpha = dt / (c.gravitySec + dt)
        for (i in up.indices) up[i] += alpha * (a[i] - up[i])
        val norm = up.norm()
        if (norm > 0) for (i in up.indices) up[i] /= norm
        val axial = w.dot(up)
        val vertical = a.dot(up) - cal.gravityG
        filtered += dt / (c.filterSec + dt) * (vertical - filtered)
        // One accelerometer LSB is the smallest meaningful nonzero change.
        val gate = max(16.0 / 32768, cal.noiseG * c.noiseMultiplier)
        val step = Step(previous, t, filtered * 9.80665,
            sqrt((w.dot(w) - axial * axial).coerceAtLeast(0.0)), abs(axial),
            sqrt((a.dot(a) - a.dot(cal.up).pow(2)).coerceAtLeast(0.0)))
        if (steps.isEmpty()) {
            if (filtered <= gate) {
                lead.addLast(step)
                while (seconds(t - lead.first().end) > c.preRollSec) lead.removeFirst()
                return null
            }
            onset = previous
            lead.forEach(::append)
            lead.clear()
        }
        append(step)
        val duration = seconds(t - onset)
        if (duration > c.maxRepSec + c.filterSec) {
            clear()
            return null
        }
        if (filtered < -gate) falling = true
        if (!falling && abs(filtered) < gate && velocity < max(gate * 9.80665 * c.minPhaseSec, c.restSpeedMps)) {
            clear()
            return null
        }
        if (!falling || lowest >= 0) return null
        braking = max(braking, filtered)
        if (braking < gate || velocity < lowest * (1 - c.brakeFraction)) return null
        // In continuous reps braking runs straight into the next ascent.
        // A quiet dwell can instead absorb a small residual velocity.
        if (velocity >= 0 || filtered <= max(gate, braking * c.stopFraction)) return complete()
        return null
    }
}

/** Track nose height relative to the bar. Hysteresis separates turns from
 * landmark noise. A dwell or the next rise establishes the bottom. */
internal class VisionDetector(private val c: Config) {
    private data class Frame(val t: Long, val height: Double)
    private var bottom: Frame? = null
    private var peak: Frame? = null
    private var low: Frame? = null
    private var last: Long? = null
    private var scale: Float? = null
    private var quietStart: Long? = null
    private var quietCount = 0
    private var quietMean = 0.0
    private var quietM2 = 0.0

    // Estimate signed landmark jitter before the first rise. Later reps
    // should not wash out this noise floor with their own tilt measurements.
    private fun observeQuietTilt(t: Long, tilt: Float?) {
        if (tilt == null || !tilt.isFinite()) return
        val start = quietStart ?: t.also { quietStart = it }
        if (seconds(t - start) > c.calibrationSec) return
        val delta = tilt - quietMean
        quietCount++
        quietMean += delta / quietCount
        quietM2 += delta * (tilt - quietMean)
    }

    private var confidence = 1f
    private var tilt: Double? = null
    private var previousTilt = 0.0
    private var sustainedTilt = 0.0
    private var minElbow: Float? = null
    private var cleared: Boolean? = null
    private val trajectory = mutableListOf<Frame>()
    val inProgress get() = peak != null
    fun tracking(cycle: Cycle) = low != null && bottom!!.t <= cycle.top

    private fun elevated(): Boolean {
        val start = bottom ?: return false
        val travel = (peak ?: return false).height - start.height
        return (low ?: return false).height - start.height > travel * c.hangDeficit
    }

    private fun reset(frame: Frame) {
        bottom = frame
        peak = null
        low = null
        confidence = 1f
        tilt = null
        previousTilt = 0.0
        sustainedTilt = 0.0
        minElbow = null
        cleared = null
        trajectory.clear()
    }

    private fun complete(atStop: Boolean): Cycle? {
        val start = bottom ?: return null
        val high = peak ?: return null
        val end = low ?: return null
        val travel = high.height - start.height
        val band = high.height - travel * c.topBand
        val first = trajectory.first { it.height >= band }.t
        val last = trajectory.last { it.height >= band }.t
        val hold = seconds(last - first).takeIf { it >= c.topHoldSec } ?: 0.0
        val top = if (hold > 0) first else high.t
        val rep = Cycle(end.t, seconds(top - start.t), seconds(end.t - top) - hold, travel,
            confidence, endHeight = end.height, tilt = tilt, sustainedTilt = sustainedTilt,
            tiltNoise = if (quietCount > 0) sqrt(quietM2 / quietCount) else 0.0,
            clearedBar = cleared == true,
            limitedFlexion = cleared == false && minElbow?.let { it > c.shortElbowDeg } == true,
            elevated = elevated(), holdSec = hold, provisionalEnd = atStop)
        reset(end)
        return rep.takeIf { it.plausible(c) }
    }

    fun finish(): Cycle? {
        val trough = low
        if (trough != null) {
            val held = seconds(last!! - trough.t) >= c.bottomHoldSec
            val returned = peak!!.height - trough.height >= (peak!!.height - bottom!!.height) * c.flushReturn
            if (held || returned) return complete(!held)
        }
        trajectory.lastOrNull()?.let(::reset)
        return null
    }

    fun feed(f: VisionFeatures): Cycle? {
        val previous = last
        val gap = previous == null || seconds(f.tNanos - previous) >= c.gapSec
        if (previous == null || seconds(f.tNanos - previous) >= c.restSec) {
            scale = null
            quietStart = null
            quietCount = 0
            quietMean = 0.0
            quietM2 = 0.0
        }
        // Undo per-frame normalization and keep one image scale through the set.
        val width = f.imageWidth
        if (scale == null) scale = width
        val factor = if (width == null) 1.0 else width.toDouble() / scale!!
        val now = Frame(f.tNanos, -f.noseToBarNorm!!.toDouble() * c.shoulderWidthM * factor)
        last = now.t
        if (gap) reset(now)
        val start = bottom!!
        val delta = now.height - start.height
        if (peak == null && delta < c.minTravelM * c.visionTurnFraction) {
            observeQuietTilt(now.t, f.shoulderTiltDeg)
            bottom = Frame(now.t, min(start.height, now.height))
            return null
        }
        if (seconds(now.t - start.t) > c.maxRepSec) {
            val rep = if (low != null && elevated()) finish() else null
            reset(now)
            return rep
        }
        trajectory.add(now)
        confidence = min(confidence, f.confidence)
        val angle = f.shoulderTiltDeg?.takeIf { it.isFinite() }?.let { abs(it.toDouble()) }
        if (angle != null) {
            tilt = max(tilt ?: 0.0, angle)
            if (previous != null && seconds(now.t - previous) <= c.evidenceGapSec)
                sustainedTilt = max(sustainedTilt, min(previousTilt, angle))
        }
        previousTilt = angle ?: 0.0
        f.elbowAngleDeg?.takeIf { it in 0f..180f }?.let { minElbow = min(minElbow ?: it, it) }
        if (cleared != true && f.chinAboveBar != null) cleared = f.chinAboveBar
        val high = peak
        if (high == null || now.height > high.height) {
            peak = now
            low = null
            return null
        }
        val travel = high.height - start.height
        val drop = high.height - now.height
        if (drop < travel * c.returnFraction && low == null) return null
        val trough = low
        if (trough == null || now.height < trough.height - travel * c.dwellFraction) {
            low = now
            return null
        }
        val rising = now.height - trough.height >= travel * c.visionTurnFraction
        if (!rising && (elevated() || seconds(now.t - trough.t) < c.bottomHoldSec)) return null
        return complete(false)
    }
}
