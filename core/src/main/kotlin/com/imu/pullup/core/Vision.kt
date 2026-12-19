package com.imu.pullup.core

import kotlin.math.*

/** Positive nose distance means below the bar. Lengths use shoulder widths.
 * Nulls indicate missing evidence. Confidence is in [0,1]. */
data class VisionFeatures(
    val tNanos: Long,
    val chinAboveBar: Boolean?,
    val noseToBarNorm: Float?,
    val elbowAngleDeg: Float?,
    val shoulderTiltDeg: Float?,
    val gripWidthRatio: Float?,
    val confidence: Float,
    // Denominator used by the landmark extractor. Null for pre-normalized input.
    val imageWidth: Float? = null,
)

/** Named pose inputs. */
enum class Joint { NOSE, LEFT_SHOULDER, RIGHT_SHOULDER, LEFT_ELBOW, RIGHT_ELBOW, LEFT_WRIST, RIGHT_WRIST }

/** Image coordinates normalized by a common length, y increasing downwards. */
data class Keypoint(val x: Float, val y: Float, val confidence: Float)

/** Use the supplied bar height or the mean wrist height. Chin clearance is
 * estimated from nose offset. A visible arm suffices for elbow angle. */
fun visionFeatures(
    tNanos: Long,
    points: Map<Joint, Keypoint>,
    barY: Float? = null,
    config: Config = Config(),
): VisionFeatures {
    fun point(joint: Joint) = points[joint]?.takeIf {
        it.confidence in config.minPointConfidence..1f && it.x.isFinite() && it.y.isFinite()
    }
    fun angle(s: Keypoint?, e: Keypoint?, w: Keypoint?): Float? {
        if (s == null || e == null || w == null) return null
        if (minOf(s.confidence, e.confidence, w.confidence) < config.alertConfidence) return null
        val a = atan2(s.y - e.y, s.x - e.x)
        val b = atan2(w.y - e.y, w.x - e.x)
        if ((s.x == e.x && s.y == e.y) || (w.x == e.x && w.y == e.y)) return null
        return Math.toDegrees(acos(cos(a - b)).toDouble()).toFloat()
    }
    val l = point(Joint.LEFT_SHOULDER)
    val r = point(Joint.RIGHT_SHOULDER)
    val lw = point(Joint.LEFT_WRIST)
    val rw = point(Joint.RIGHT_WRIST)
    val nose = point(Joint.NOSE)
    val width = if (l != null && r != null)
        hypot(l.x - r.x, l.y - r.y).takeIf { it.isFinite() && it > 0 } else null
    val scale = config.imageScale ?: width?.takeIf { it >= config.minImageWidth } ?: config.fallbackWidth
    val bar = (barY ?: if (lw != null && rw != null) (lw.y + rw.y) / 2 else null)?.takeIf(Float::isFinite)
    val distance = if (nose != null && bar != null)
        ((nose.y - bar) / scale).takeIf(Float::isFinite) else null
    val tilt = if (width != null && width >= config.minImageWidth && l != null && r != null &&
        min(l.confidence, r.confidence) >= config.alertConfidence)
        Math.toDegrees(atan2(r.y - l.y, abs(r.x - l.x)).toDouble()).toFloat() else null
    val grip = if (lw != null && rw != null && width != null)
        (hypot(lw.x - rw.x, lw.y - rw.y) / width).takeIf(Float::isFinite) else null
    val elbow = listOfNotNull(angle(l, point(Joint.LEFT_ELBOW), lw), angle(r, point(Joint.RIGHT_ELBOW), rw))
        .takeIf { it.isNotEmpty() }?.average()?.toFloat()
    val confidence = if (distance == null) 0f else {
        val barScore = if (barY == null) min(lw!!.confidence, rw!!.confidence) else 1f
        val scaleScore = when {
            config.imageScale != null -> 1f
            width == null || width < config.minImageWidth -> config.singleConfidence
            else -> min(l!!.confidence, r!!.confidence)
        }
        minOf(nose!!.confidence, barScore, scaleScore)
    }
    return VisionFeatures(tNanos, distance?.let { it < -config.noseToChinNorm }, distance, elbow,
        tilt, grip, confidence, scale)
}
