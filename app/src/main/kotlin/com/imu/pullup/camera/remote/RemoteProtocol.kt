package com.imu.pullup.camera.remote

import com.imu.pullup.camera.Landmark
import com.imu.pullup.camera.PoseFrame

/** Parsed /health reply. */
data class RemoteHealth(val ok: Boolean, val model: String, val points: Int, val warm: Boolean)

/** One successful /pose reply, already validated. [extra] holds hand/face/foot points. */
data class RemoteResult(
    val frame: PoseFrame,
    val extra: Map<String, Landmark>,
    val serverMs: Long,
    val width: Int,
    val height: Int,
)

/** Pure, JVM-testable client side of docs/remote-pose-protocol.md. */
object RemoteProtocol {
    const val HEADER_ROTATION = "X-Rotation"
    const val HEADER_T_NANOS = "X-T-Nanos"
    const val DEFAULT_HOST = "127.0.0.1"
    const val DEFAULT_PORT = 8765

    /** Accepted coordinate range; outside this a point is dropped (normal values are 0..1). */
    const val MIN_COORD = -0.2f
    const val MAX_COORD = 1.2f

    val LANDMARK_KEYS: Set<String> = setOf(
        "nose", "left_eye", "right_eye", "left_ear", "right_ear",
        "left_shoulder", "right_shoulder", "left_elbow", "right_elbow",
        "left_wrist", "right_wrist", "left_hip", "right_hip",
        "left_knee", "right_knee", "left_ankle", "right_ankle",
    )

    /** Rotation is snapped to 0/90/180/270 (clockwise). */
    fun normalizeRotation(deg: Int): Int = ((deg % 360 + 360) % 360 / 90 * 90)

    fun requestHeaders(rotationDegrees: Int, tNanos: Long): Map<String, String> = mapOf(
        HEADER_ROTATION to normalizeRotation(rotationDegrees).toString(),
        HEADER_T_NANOS to tNanos.toString(),
    )

    fun parseHealth(json: String): RemoteHealth? {
        val o = MiniJson.parseObject(json) ?: return null
        val ok = o["ok"] as? Boolean ?: return null
        val model = o["model"] as? String ?: ""
        val points = (o["points"] as? Number)?.toInt() ?: 0
        val warm = o["warm"] as? Boolean ?: false
        return RemoteHealth(ok, model, points, warm)
    }

    /**
     * Parse a /pose 200 body. [fallbackTNanos] is used when "t" is absent.
     * Returns null for malformed JSON, an error body, or a missing "landmarks" object.
     * Bad individual points (not [x,y,c], non-finite, x/y outside range) are dropped.
     */
    fun parsePose(json: String, fallbackTNanos: Long): RemoteResult? {
        val o = MiniJson.parseObject(json) ?: return null
        val lmObj = o["landmarks"] as? Map<*, *> ?: return null
        val lms = LinkedHashMap<String, Landmark>()
        for ((k, v) in lmObj) {
            if (k !is String || k !in LANDMARK_KEYS) continue
            toLandmark(v)?.let { lms[k] = it }
        }
        val extra = LinkedHashMap<String, Landmark>()
        (o["extra"] as? Map<*, *>)?.forEach { (k, v) ->
            if (k is String) toLandmark(v)?.let { extra[k] = it }
        }
        val t = (o["t"] as? Long) ?: fallbackTNanos
        val ms = finiteOrNull(o["ms"])?.let { Math.round(it).coerceAtLeast(0L) } ?: 0L
        val w = (finiteOrNull(o["w"]) ?: 0.0).toInt().coerceAtLeast(0)
        val h = (finiteOrNull(o["h"]) ?: 0.0).toInt().coerceAtLeast(0)
        return RemoteResult(PoseFrame(t, lms, ms), extra, ms, w, h)
    }

    private fun finiteOrNull(v: Any?): Double? {
        val d = (v as? Number)?.toDouble() ?: return null
        return if (d.isFinite()) d else null
    }

    private fun toLandmark(v: Any?): Landmark? {
        val a = v as? List<*> ?: return null
        if (a.size < 3) return null
        val x = finiteOrNull(a[0]) ?: return null
        val y = finiteOrNull(a[1]) ?: return null
        val c = finiteOrNull(a[2]) ?: return null
        if (x < MIN_COORD || x > MAX_COORD || y < MIN_COORD || y > MAX_COORD) return null
        return Landmark(x.toFloat(), y.toFloat(), c.toFloat().coerceIn(0f, 1f))
    }
}
