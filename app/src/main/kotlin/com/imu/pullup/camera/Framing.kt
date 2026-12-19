package com.imu.pullup.camera

/** Normalised (0..1) coordinates in the upright, user-visible image; y grows downward. */
data class Landmark(val x: Float, val y: Float, val confidence: Float)

/**
 * Keys: "nose","left_shoulder","right_shoulder","left_elbow","right_elbow","left_wrist",
 * "right_wrist","left_hip","right_hip","left_knee","right_knee","left_ankle","right_ankle".
 * [tNanos] is on the SystemClock.elapsedRealtimeNanos() clock. An empty map means no person.
 */
data class PoseFrame(val tNanos: Long, val landmarks: Map<String, Landmark>, val inferenceMs: Long)

enum class Framing { OK, NO_PERSON, BODY_CUT_OFF, TOO_CLOSE, TOO_FAR, LOW_CONFIDENCE }

data class FramingConfig(
    /** Required landmarks must reach this confidence. */
    val minConfidence: Float = 0.5f,
    /** If even the best required landmark is below this, we say NO_PERSON. */
    val noPersonConfidence: Float = 0.1f,
    /** Margin (fraction of image size) the confident-body bounding box must keep from each edge. */
    val edgeMargin: Float = 0.02f,
    /** Bounding-box height / image height below this is TOO_FAR. */
    val minHeightRatio: Float = 0.30f,
    /** Bounding-box height / image height above this is TOO_CLOSE. */
    val maxHeightRatio: Float = 0.92f,
    val requiredKeys: List<String> = listOf(
        "left_shoulder", "right_shoulder",
        "left_wrist", "right_wrist",
        "left_hip", "right_hip",
    ),
)

/**
 * Pure framing check. Order of decisions:
 * 1. no frame / no landmarks / best required confidence < noPersonConfidence -> NO_PERSON
 * 2. a required landmark lies outside the image -> BODY_CUT_OFF
 * 3. a required landmark below minConfidence (or missing) -> LOW_CONFIDENCE
 * 4. bounding box of all confident landmarks touches the edge margin -> BODY_CUT_OFF
 * 5. box height ratio > max -> TOO_CLOSE, < min -> TOO_FAR
 * 6. OK
 */
fun checkFraming(frame: PoseFrame?, config: FramingConfig = FramingConfig()): Framing {
    if (frame == null || frame.landmarks.isEmpty()) return Framing.NO_PERSON
    val lms = frame.landmarks

    val bestRequired = config.requiredKeys.maxOfOrNull { lms[it]?.confidence ?: 0f } ?: 0f
    if (bestRequired < config.noPersonConfidence) return Framing.NO_PERSON

    for (key in config.requiredKeys) {
        val lm = lms[key] ?: continue
        if (lm.x < 0f || lm.x > 1f || lm.y < 0f || lm.y > 1f) return Framing.BODY_CUT_OFF
    }

    for (key in config.requiredKeys) {
        val lm = lms[key]
        if (lm == null || lm.confidence < config.minConfidence) return Framing.LOW_CONFIDENCE
    }

    val confident = lms.values.filter { it.confidence >= config.minConfidence }
    val minX = confident.minOf { it.x }
    val maxX = confident.maxOf { it.x }
    val minY = confident.minOf { it.y }
    val maxY = confident.maxOf { it.y }
    val m = config.edgeMargin
    if (minX < m || maxX > 1f - m || minY < m || maxY > 1f - m) return Framing.BODY_CUT_OFF

    val ratio = maxY - minY
    if (ratio > config.maxHeightRatio) return Framing.TOO_CLOSE
    if (ratio < config.minHeightRatio) return Framing.TOO_FAR
    return Framing.OK
}
