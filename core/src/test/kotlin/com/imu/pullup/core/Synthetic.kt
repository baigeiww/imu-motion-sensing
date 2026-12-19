package com.imu.pullup.core

import java.util.Random
import kotlin.math.*

internal data class Plan(
    val duration: Double = 2.4,
    val travel: Double = 0.4,
    val fault: AlertType? = null,
)

internal data class Tick(val imu: ImuSample, val vision: VisionFeatures?, val rep: Int)

internal fun synth(
    plans: List<Plan>,
    seed: Int = 42,
    hz: Int = 50,
    noise: Double = 0.002,
    pause: Double = 0.4,
    cosine: Boolean = false,
): List<Tick> = buildList {
    val random = Random(seed.toLong())
    // Uniform up vector plus a random rotation about that vector.
    val z = random.nextDouble() * 2 - 1
    val r = sqrt(1 - z * z)
    val phi = random.nextDouble() * 2 * PI
    val roll = random.nextDouble() * 2 * PI
    val up = doubleArrayOf(r * cos(phi), r * sin(phi), z)
    val x = doubleArrayOf(-sin(phi), cos(phi), 0.0)
    val y = doubleArrayOf(-z * cos(phi), -z * sin(phi), r)
    val side = DoubleArray(3) { x[it] * cos(roll) + y[it] * sin(roll) }
    val axis = DoubleArray(3) { y[it] * cos(roll) - x[it] * sin(roll) }
    val bias = DoubleArray(3) { random.nextGaussian() * 0.01 }
    val drift = DoubleArray(3) { random.nextGaussian() * 0.3 }
    var tick = 0
    fun frame(index: Int, height: Double, acceleration: Double, p: Double = 0.0, plan: Plan = Plan()) {
        val t = tick * 1_000_000_000L / hz
        val swing = if (plan.fault == AlertType.KIPPING) 12.0 else 0.7
        val twist = if (plan.fault == AlertType.TWIST_LEAN) 20.0 else 0.5
        val theta = Math.toRadians(swing * (1 - cos(2 * PI * p)))
        val rate = 2 * PI / plan.duration * sin(2 * PI * p)
        val g = DoubleArray(3) { up[it] * cos(theta) - side[it] * sin(theta) }
        val acc = FloatArray(3) {
            (g[it] * (1 + acceleration / 9.80665) + bias[it] + random.nextGaussian() * noise).toFloat()
        }
        val gyro = FloatArray(3) {
            (rate * (axis[it] * swing + g[it] * twist) + drift[it] + random.nextGaussian() * 0.07).toFloat()
        }
        val imu = ImuSample(t, acc, gyro, floatArrayOf(0f, 0f, 0f))
        val vision = if (tick % max(1, hz / 25) == 0) {
            val distance = (0.65 - height / 0.4 + random.nextGaussian() * 0.002).toFloat()
            VisionFeatures(t, distance < -0.22f, distance, (178 - 240 * height).toFloat(),
                (1.5 + random.nextGaussian() * 0.15).toFloat(), 1.4f, 0.98f)
        } else null
        add(Tick(imu, vision, index))
        tick++
    }
    repeat((2.6 * hz).roundToInt()) { frame(0, 0.0, 0.0) }
    plans.forEachIndexed { index, plan ->
        val n = (plan.duration * hz).roundToInt()
        val upTicks = if (plan.fault == AlertType.FAST_DESCENT) (n * 0.8).roundToInt() else n / 2
        val peak = plan.travel * if (plan.fault == AlertType.SHORT_ROM) 0.5 else 1.0
        val end = if (plan.fault == AlertType.INCOMPLETE_HANG) peak * 0.38 else 0.0
        repeat(n) { i ->
            val rise = i < upTicks
            val length = if (rise) upTicks else n - upTicks
            val u = ((if (rise) i else i - upTicks) + 0.5) / length
            val d = length.toDouble() / hz
            // Minimum-jerk position and analytic second derivative, or continuous sinusoidal reps.
            val h = if (cosine) (1 - cos(PI * u)) / 2 else u.pow(3) * (10 - 15 * u + 6 * u * u)
            val a = if (cosine) PI * PI * cos(PI * u) / 2 else 60 * u * (1 - u) * (1 - 2 * u)
            val range = if (rise) peak else end - peak
            frame(index + 1, (if (rise) 0.0 else peak) + range * h, range * a / (d * d), i.toDouble() / n, plan)
        }
        repeat((pause * hz).roundToInt()) { frame(index + 1, end, 0.0) }
    }
    val lastPlan = plans.lastOrNull()
    val rest = if (lastPlan?.fault == AlertType.INCOMPLETE_HANG) lastPlan.travel * 0.38 else 0.0
    repeat(hz) { frame(plans.size, rest, 0.0) }
}

internal fun runSet(
    data: List<Tick>,
    config: Config = Config(),
    imu: (Int) -> Boolean = { true },
    vision: (Int) -> Boolean = { true },
): List<RepEvent> = buildList {
    val engine = RepEngine(config, listener = ::add)
    for (row in data) {
        if (imu(row.rep)) engine.onImu(row.imu)
        if (vision(row.rep)) row.vision?.let(engine::onVision)
    }
    engine.flush()
}

internal fun packet(vararg raw: Int) = ByteArray(20).also { b ->
    b[0] = 0x55
    b[1] = 0x61
    raw.forEachIndexed { i, value ->
        b[2 + i * 2] = value.toByte()
        b[3 + i * 2] = (value shr 8).toByte()
    }
}

/** Adversarial transport with deterministic byte loss, duplication, split points and receive jitter. */
internal fun transport(data: List<Tick>, seed: Long): List<Pair<Long, ByteArray>> = buildList {
    val random = Random(seed)
    data.forEachIndexed { i, tick ->
        val s = tick.imu
        val words = (s.accG + s.gyroDps + s.angleDeg).mapIndexed { j, v ->
            (v * 32768 / listOf(16, 2000, 180)[j / 3]).roundToInt()
        }
        val frame = packet(*words.toIntArray())
        val bytes = when {
            i % 211 == 100 -> frame.copyOf(17)
            i % 137 == 50 -> frame + frame
            else -> frame
        }
        val cut = 1 + random.nextInt(bytes.size - 1)
        val t = s.tNanos + random.nextInt(4_000_000)
        add(t to bytes.copyOfRange(0, cut))
        add(t to bytes.copyOfRange(cut, bytes.size))
    }
}
