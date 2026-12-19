package com.imu.pullup.core

/** Monotonic receive time and XYZ triples in sensor coordinates. Treat arrays as read-only. */
data class ImuSample(val tNanos: Long, val accG: FloatArray, val gyroDps: FloatArray, val angleDeg: FloatArray)

/** Recent usable samples at the latest engine time. Call advanceTime during complete silence. */
data class StreamHealth(val imuActive: Boolean, val visionActive: Boolean)

/** Evidence behind a counted repetition. */
enum class Source { CONFIRMED, IMU_ONLY, VISION_ONLY }

/** Coaching categories relative to the current set's initial repetitions. */
enum class AlertType { KIPPING, SHORT_ROM, INCOMPLETE_HANG, FAST_DESCENT, TWIST_LEAN }

/** Phase times in seconds, range in metres and mean upward speed in m/s. Angular
 * peaks in degrees/s are null without IMU. Log [suspected] even when alerts are suppressed. */
data class RepMetrics(
    val concentricSec: Double,
    val eccentricSec: Double,
    val meanConcentricVelocityMps: Double,
    val rangeOfMotionM: Double,
    val peakSwingDps: Double?,
    val peakTwistDps: Double?,
    val confidence: Float,
    val source: Source,
    val suspected: Set<AlertType>,
)

/** Synchronous event delivered on the caller thread. */
sealed interface RepEvent

/** One-based index within a set. */
data class RepCompleted(val index: Int, val metrics: RepMetrics) : RepEvent

/** A sufficiently confident form deviation on the indicated repetition. */
data class Alert(val type: AlertType, val confidence: Float, val repIndex: Int) : RepEvent

/** Relative speed-loss heuristic. Reps left stays null until validated on real sets. */
data class FatigueUpdate(
    val index0to100: Int,
    val velocityLossPct: Double,
    val estimatedRepsLeft: Int?,
    val confidence: Float,
) : RepEvent

internal fun seconds(nanos: Long) = nanos / 1e9
internal fun ImuSample.valid() = listOf(accG, gyroDps, angleDeg).all { it.size == 3 && it.all(Float::isFinite) }
