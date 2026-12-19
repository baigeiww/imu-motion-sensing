package com.imu.pullup.demo

import com.imu.pullup.core.ImuSample
import com.imu.pullup.core.VisionFeatures
import java.util.Random
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/** Kind of repetition (or fault) planned for one demo rep. */
enum class DemoKind { STANDARD, KIPPING, SHORT_ROM, FAST_DESCENT, INCOMPLETE_HANG, TWIST_LEAN }

/** One planned rep. [index] is one-based. */
data class DemoRep(val index: Int, val kind: DemoKind, val label: String)

/**
 * Deterministic fake 12-rep pull-up set (IMU at [rateHz], vision at [visionHz], one shared clock
 * starting at 0 ns). Synthetic data: it proves logic and drives the demo only, not real accuracy.
 * Pure Kotlin, no Android classes. Adapted from the core test generator (Synthetic.kt).
 */
class DemoScript(val rateHz: Double = 100.0, val visionHz: Double = 30.0, private val seed: Long = 1L) {
    init {
        require(rateHz > 0 && visionHz > 0)
    }

    private class Spec(
        val kind: DemoKind,
        val t0: Double,
        val dur: Double,
        val upFraction: Double,
        val startH: Double,
        val peakH: Double,
        val endH: Double,
    ) {
        val swing get() = if (kind == DemoKind.KIPPING) KIP_SWING_DEG else NORMAL_SWING_DEG
        val twist get() = if (kind == DemoKind.TWIST_LEAN) TWIST_DPS_PER_RAD else NORMAL_TWIST
        val tilt get() = if (kind == DemoKind.TWIST_LEAN) TWIST_TILT_DEG else NORMAL_TILT_DEG
    }

    private class State(val height: Double, val acc: Double, val p: Double, val spec: Spec?)

    private val kinds = listOf(
        DemoKind.STANDARD, DemoKind.STANDARD, DemoKind.STANDARD, DemoKind.STANDARD,
        DemoKind.KIPPING, DemoKind.STANDARD, DemoKind.STANDARD, DemoKind.SHORT_ROM,
        DemoKind.STANDARD, DemoKind.FAST_DESCENT, DemoKind.TWIST_LEAN, DemoKind.INCOMPLETE_HANG,
    )

    val plan: List<DemoRep> = kinds.mapIndexed { i, kind -> DemoRep(i + 1, kind, "第${i + 1}次:${labelOf(kind)}") }

    private val specs: List<Spec>
    private val totalSec: Double

    // Sensor mounting: arbitrary fixed rotation, not axis aligned.
    private val up = DoubleArray(3)
    private val side = DoubleArray(3)
    private val axis = DoubleArray(3)
    private val bias = DoubleArray(3)
    private val drift = DoubleArray(3)

    init {
        val random = Random(seed)
        val n = sqrt(0.42 * 0.42 + 0.58 * 0.58 + 0.70 * 0.70)
        val z = 0.70 / n
        val phi = atan2(-0.58, 0.42)
        val r = sqrt(1 - z * z)
        val roll = random.nextDouble() * 2 * PI
        val x = doubleArrayOf(-sin(phi), cos(phi), 0.0)
        val y = doubleArrayOf(-z * cos(phi), -z * sin(phi), r)
        for (i in 0..2) {
            up[i] = doubleArrayOf(r * cos(phi), r * sin(phi), z)[i]
            side[i] = x[i] * cos(roll) + y[i] * sin(roll)
            axis[i] = y[i] * cos(roll) - x[i] * sin(roll)
            bias[i] = random.nextGaussian() * 0.01
            drift[i] = random.nextGaussian() * 0.3
        }
        // Reps slow down gradually (fatigue) while the pause between reps stays constant.
        var t = CALIBRATION_SEC
        var height = 0.0
        val list = mutableListOf<Spec>()
        for ((i, kind) in kinds.withIndex()) {
            val dur = BASE_DURATION_SEC + SLOWDOWN_SEC * i
            val travel = if (kind == DemoKind.SHORT_ROM) TRAVEL_M * 0.5 else TRAVEL_M
            val end = if (kind == DemoKind.INCOMPLETE_HANG) height + TRAVEL_M * 0.38 else 0.0
            val fraction = if (kind == DemoKind.FAST_DESCENT) 0.85 else 0.5
            list.add(Spec(kind, t, dur, fraction, height, height + travel, end))
            height = end
            t += dur + PAUSE_SEC
        }
        specs = list
        totalSec = t + REST_SEC
    }

    val durationNanos: Long = (totalSec * 1e9).roundToLong()

    private fun minJerk(u: Double) = u.pow(3) * (10 - 15 * u + 6 * u * u)
    private fun minJerkSecond(u: Double) = 60 * u * (1 - u) * (1 - 2 * u)

    private fun state(t: Double): State {
        var hold = 0.0
        for (s in specs) {
            if (t < s.t0) break
            val tau = t - s.t0
            if (tau >= s.dur) {
                hold = s.endH
                continue
            }
            val rise = s.upFraction * s.dur
            return if (tau < rise) {
                val u = tau / rise
                val range = s.peakH - s.startH
                State(s.startH + range * minJerk(u), range * minJerkSecond(u) / (rise * rise), tau / s.dur, s)
            } else {
                val len = s.dur - rise
                val u = (tau - rise) / len
                val range = s.endH - s.peakH
                State(s.peakH + range * minJerk(u), range * minJerkSecond(u) / (len * len), tau / s.dur, s)
            }
        }
        return State(hold, 0.0, 0.0, null)
    }

    /** All IMU samples, tNanos from 0, strictly increasing. */
    fun imuSamples(): List<ImuSample> {
        val random = Random(seed * 7919L + 1)
        val count = (totalSec * rateHz).toInt()
        return List(count) { k ->
            val t = k / rateHz
            val st = state(t)
            val swing = st.spec?.swing ?: NORMAL_SWING_DEG
            val twist = st.spec?.twist ?: NORMAL_TWIST
            val dur = st.spec?.dur ?: BASE_DURATION_SEC
            val theta = Math.toRadians(swing * (1 - cos(2 * PI * st.p)))
            val rate = 2 * PI / dur * sin(2 * PI * st.p)
            val g = DoubleArray(3) { up[it] * cos(theta) - side[it] * sin(theta) }
            val acc = FloatArray(3) {
                (g[it] * (1 + st.acc / 9.80665) + bias[it] + random.nextGaussian() * ACC_NOISE_G).toFloat()
            }
            val gyro = FloatArray(3) {
                (rate * (axis[it] * swing + g[it] * twist) + drift[it] + random.nextGaussian() * GYRO_NOISE_DPS).toFloat()
            }
            ImuSample((k * 1e9 / rateHz).roundToLong(), acc, gyro, floatArrayOf(0f, 0f, 0f))
        }
    }

    /** Vision features at [visionHz] on the same clock. */
    fun visionFeatures(): List<VisionFeatures> {
        val random = Random(seed * 104729L + 3)
        val count = (totalSec * visionHz).toInt()
        return List(count) { k ->
            val t = k / visionHz
            val st = state(t)
            val distance = (0.65 - st.height / TRAVEL_M + random.nextGaussian() * 0.002).toFloat()
            val tilt = (st.spec?.tilt ?: NORMAL_TILT_DEG) + random.nextGaussian() * 0.15
            VisionFeatures(
                (k * 1e9 / visionHz).roundToLong(), distance < -0.22f, distance,
                (178 - 240 * st.height).toFloat(), tilt.toFloat(), 1.4f, 0.98f,
            )
        }
    }

    private companion object {
        const val CALIBRATION_SEC = 2.5
        const val REST_SEC = 3.0
        const val PAUSE_SEC = 0.6
        const val BASE_DURATION_SEC = 2.2
        const val SLOWDOWN_SEC = 0.08
        const val TRAVEL_M = 0.4
        const val NORMAL_SWING_DEG = 0.7
        const val KIP_SWING_DEG = 9.0
        const val NORMAL_TWIST = 0.5
        const val TWIST_DPS_PER_RAD = 20.0
        const val NORMAL_TILT_DEG = 1.4
        const val TWIST_TILT_DEG = 8.0
        const val ACC_NOISE_G = 0.002
        const val GYRO_NOISE_DPS = 0.07

        fun labelOf(kind: DemoKind) = when (kind) {
            DemoKind.STANDARD -> "标准"
            DemoKind.KIPPING -> "借力摆荡"
            DemoKind.SHORT_ROM -> "幅度不足"
            DemoKind.FAST_DESCENT -> "下放过快"
            DemoKind.INCOMPLETE_HANG -> "没有完全下放"
            DemoKind.TWIST_LEAN -> "身体扭转歪斜"
        }
    }
}
