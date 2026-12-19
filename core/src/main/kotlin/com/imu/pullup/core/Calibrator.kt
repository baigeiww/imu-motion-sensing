package com.imu.pullup.core

import kotlin.math.abs
import kotlin.math.sqrt

/** Static specific force, its direction and vector RMS noise. Quality is 0..1.
 * [successful] requires an uninterrupted quiet window with near-unit gravity. */
data class Calibration(
    val up: DoubleArray,
    val gravityG: Double,
    val noiseG: Double,
    val gyroBiasDps: DoubleArray,
    val gyroNoiseDps: Double,
    val quality: Float,
    val successful: Boolean,
)

/** Feed a stationary hang. A gap starts a new window. Each completed window
 * returns a result including a failure if the wearer moved. */
class Calibrator(private val config: Config = Config()) {
    private var start = 0L
    private var last = 0L
    private var count = 0
    private val acc = DoubleArray(3)
    private val gyro = DoubleArray(3)
    private var accSq = 0.0
    private var gyroSq = 0.0

    /** Sums of one sub-window. A hanging person sways, so only the quietest quarter of the window must be calm. */
    private class Seg {
        var n = 0
        var t0 = 0L
        val acc = DoubleArray(3)
        val gyro = DoubleArray(3)
        var accSq = 0.0
        var gyroSq = 0.0
        fun reset(t: Long) { n = 0; t0 = t; acc.fill(0.0); gyro.fill(0.0); accSq = 0.0; gyroSq = 0.0 }
        fun add(o: Seg) {
            n += o.n; accSq += o.accSq; gyroSq += o.gyroSq
            for (i in 0..2) { acc[i] += o.acc[i]; gyro[i] += o.gyro[i] }
        }
        fun copyFrom(o: Seg) {
            n = o.n; t0 = o.t0; accSq = o.accSq; gyroSq = o.gyroSq
            o.acc.copyInto(acc); o.gyro.copyInto(gyro)
        }
        fun gravity() = acc.norm() / n
        fun accNoise(): Double { val g = gravity(); return sqrt((accSq / n - g * g).coerceAtLeast(0.0)) }
        fun bias() = DoubleArray(3) { gyro[it] / n }
        fun gyroNoise(): Double { val b = bias(); return sqrt((gyroSq / n - b.dot(b)).coerceAtLeast(0.0)) }
        fun gyroRms() = sqrt(gyroSq / n) // includes the mean: a constant rotation is not rest
        fun score(c: Config) = maxOf(accNoise() / c.maxNoiseG, gyroRms() / c.maxRestDps, abs(gravity() - 1) / c.calSegGravityTol) // a steady push is not rest
    }
    private val seg = Seg()
    private val best = Seg()
    private val pool = Seg() // every quarter that is calm enough: more samples, steadier estimates
    private var bestScore = Double.MAX_VALUE
    private var lastScore = Double.MAX_VALUE // the detector starts right after the window, so the window must end calm

    /** Returns null while gathering the next window. */
    fun onImu(sample: ImuSample): Calibration? {
        if (!sample.valid()) return null
        val t = sample.tNanos
        if (count > 0 && t <= last) return null
        if (count == 0 || seconds(t - last) >= config.gapSec ||
            seconds(t - last) > config.maxIntervalPeriods / config.outputHz) {
            count = 0
            start = t
            acc.fill(0.0)
            gyro.fill(0.0)
            accSq = 0.0
            gyroSq = 0.0
            seg.reset(t)
            bestScore = Double.MAX_VALUE
            lastScore = Double.MAX_VALUE
            pool.reset(t)
        }
        last = t
        count++
        for (i in acc.indices) {
            val a = sample.accG[i].toDouble()
            val w = sample.gyroDps[i].toDouble()
            acc[i] += a
            gyro[i] += w
            accSq += a * a
            gyroSq += w * w
            seg.acc[i] += a
            seg.gyro[i] += w
            seg.accSq += a * a
            seg.gyroSq += w * w
        }
        seg.n++
        val segSec = config.calibrationSec / SEGMENTS
        if (seconds(t - seg.t0) >= segSec) {
            if (seg.n >= MIN_SEG) {
                val sc = seg.score(config)
                lastScore = sc
                if (sc < bestScore) { bestScore = sc; best.copyFrom(seg) }
                if (sc <= 1.0) pool.add(seg)
            }
            seg.reset(t)
        }
        if (seconds(t - start) < config.calibrationSec) return null
        val gravity = acc.norm() / count
        val covered = count - 1 >= seconds(t - start) * config.outputHz * config.minCoverage
        val result = if (best.n < MIN_SEG || !covered) {
            Calibration(DoubleArray(3), gravity, 0.0, DoubleArray(3), 0.0, 0f, false)
        } else {
            val use = if (pool.n >= MIN_SEG) pool else best
            val g = use.gravity()
            val up = DoubleArray(3) { if (g > 0) use.acc[it] / (use.n * g) else 0.0 }
            // The calm segment must agree with the whole window: otherwise the window is a movement, not a sway.
            val wholeDir = DoubleArray(3) { if (gravity > 0) acc[it] / (count * gravity) else 0.0 }
            val cos = up.dot(wholeDir)
            val tilt = (1 - cos) / (1 - config.calDirectionCos)
            // A sway is calm in places but moderate overall; a movement is violent overall.
            val wholeNoise = sqrt((accSq / count - gravity * gravity).coerceAtLeast(0.0))
            val wholeGyro = sqrt(gyroSq / count)
            val motion = maxOf(bestScore, lastScore, abs(g - 1) / config.gravityToleranceG, tilt,
                wholeNoise / config.calWholeNoiseG, wholeGyro / config.calWholeGyroDps)
            val quality = (1 - motion).coerceIn(0.0, 1.0).toFloat()
            Calibration(up, g, minOf(use.accNoise(), config.calNoiseCapG), use.bias(), minOf(use.gyroNoise(), config.calGyroCapDps),
                quality, quality >= config.minCalQuality && motion < 1 && g > 0)
        }
        count = 0
        bestScore = Double.MAX_VALUE
        lastScore = Double.MAX_VALUE
        pool.reset(t)
        seg.reset(t)
        return result
    }

    private companion object { const val SEGMENTS = 4; const val MIN_SEG = 3 }
}

internal fun DoubleArray.dot(b: DoubleArray) = this[0] * b[0] + this[1] * b[1] + this[2] * b[2]
internal fun DoubleArray.norm() = sqrt(dot(this))
