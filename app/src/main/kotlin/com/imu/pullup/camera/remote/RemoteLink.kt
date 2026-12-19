package com.imu.pullup.camera.remote

enum class RemoteState { UNAVAILABLE, CONNECTED }

data class RemoteLinkConfig(
    val healthPeriodNanos: Long = 2_000_000_000L,
    val poseTimeoutNanos: Long = 1_500_000_000L,
    val maxConsecutiveFailures: Int = 2,
)

/**
 * Pure state machine; time is always passed in (same elapsedRealtimeNanos clock). Not thread-safe:
 * call it from the one executor that owns the engine.
 *
 * - Starts UNAVAILABLE; one successful health reply -> CONNECTED.
 * - 2 consecutive failures (health or pose) -> UNAVAILABLE. Any pose success resets the count.
 * - A pose request outstanding longer than the timeout -> UNAVAILABLE (checked in shouldUseRemote).
 * - While UNAVAILABLE only health success can reconnect (late pose results are ignored).
 */
class RemoteLink(private val cfg: RemoteLinkConfig = RemoteLinkConfig()) {
    var state: RemoteState = RemoteState.UNAVAILABLE
        private set
    private var failures = 0
    private var lastHealthNanos: Long? = null
    private var poseStartNanos: Long? = null

    /** True when a health request should be sent now. */
    fun healthDue(nowNanos: Long): Boolean {
        val last = lastHealthNanos ?: return true
        return nowNanos - last >= cfg.healthPeriodNanos
    }

    fun onHealthResult(nowNanos: Long, success: Boolean) {
        lastHealthNanos = nowNanos
        if (success) {
            failures = 0
            state = RemoteState.CONNECTED
        } else {
            noteFailure()
        }
    }

    fun onPoseRequestStarted(nowNanos: Long) {
        poseStartNanos = nowNanos
    }

    fun onPoseResult(nowNanos: Long, success: Boolean) {
        poseStartNanos = null
        if (state != RemoteState.CONNECTED) return
        if (success) failures = 0 else noteFailure()
    }

    /** Whether the caller should send this frame to the Mac instead of using on-device pose. */
    fun shouldUseRemote(nowNanos: Long): Boolean {
        val start = poseStartNanos
        if (start != null && nowNanos - start > cfg.poseTimeoutNanos) {
            poseStartNanos = null
            markUnavailable()
        }
        return state == RemoteState.CONNECTED
    }

    private fun noteFailure() {
        failures++
        if (failures >= cfg.maxConsecutiveFailures) markUnavailable()
    }

    private fun markUnavailable() {
        state = RemoteState.UNAVAILABLE
        failures = 0
    }
}
