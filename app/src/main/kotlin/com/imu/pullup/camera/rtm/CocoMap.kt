package com.imu.pullup.camera.rtm

import com.imu.pullup.camera.Landmark

/** COCO-17 keypoint order (RTMPose output) mapped to our 13 landmark keys. Pure Kotlin. */
object CocoMap {
    const val COUNT = 17

    /** Index = COCO index; all 17 COCO points are kept; the engine only reads the body ones, the face points are for display. */
    val KEYS: Array<String?> = arrayOf(
        "nose", "left_eye", "right_eye", "left_ear", "right_ear",
        "left_shoulder", "right_shoulder",
        "left_elbow", "right_elbow",
        "left_wrist", "right_wrist",
        "left_hip", "right_hip",
        "left_knee", "right_knee",
        "left_ankle", "right_ankle",
    )

    /**
     * Build the landmark map from normalised (0..1, upright image) coordinates and scores, all of length 17.
     * Points with non-finite x/y are dropped; non-finite or negative score becomes 0; score is capped at 1.
     */
    fun toLandmarks(xs: FloatArray, ys: FloatArray, scores: FloatArray): Map<String, Landmark> {
        if (xs.size < COUNT || ys.size < COUNT || scores.size < COUNT) return emptyMap()
        val out = LinkedHashMap<String, Landmark>()
        for (i in 0 until COUNT) {
            val key = KEYS[i] ?: continue
            val x = xs[i]
            val y = ys[i]
            if (!x.isFinite() || !y.isFinite()) continue
            val s = scores[i]
            val c = if (s.isFinite()) s.coerceIn(0f, 1f) else 0f
            out[key] = Landmark(x, y, c)
        }
        return out
    }
}
