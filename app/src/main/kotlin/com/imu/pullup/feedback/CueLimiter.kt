package com.imu.pullup.feedback

enum class CuePriority {
    /** Spoken only if the global gap has passed; does not start a new global gap (rep numbers). */
    LOW,

    /** Normal coaching cue. */
    NORMAL,

    /** Safety message: ignores the global gap (still obeys the per-key gap). */
    SAFETY,
}

/**
 * Pure rate limiter for spoken cues. [clock] returns milliseconds on any monotonic clock.
 * - at most one cue per [globalGapMs] (SAFETY bypasses, LOW does not reset it)
 * - the same key at most once per [sameKeyGapMs] (overridable per call)
 */
class CueLimiter(
    private val clock: () -> Long,
    private val globalGapMs: Long = 2500L,
    private val sameKeyGapMs: Long = 6000L,
) {
    private var lastGlobalMs: Long? = null
    private val lastByKey = HashMap<String, Long>()

    /** Returns true and records the cue if it may be played now. */
    @Synchronized
    fun tryAcquire(
        key: String,
        priority: CuePriority = CuePriority.NORMAL,
        keyGapMs: Long = sameKeyGapMs,
    ): Boolean {
        val now = clock()
        val lastGlobal = lastGlobalMs
        if (priority != CuePriority.SAFETY && lastGlobal != null && now - lastGlobal < globalGapMs) return false
        val lastKey = lastByKey[key]
        if (lastKey != null && now - lastKey < keyGapMs) return false
        lastByKey[key] = now
        if (priority != CuePriority.LOW) lastGlobalMs = now
        return true
    }

    @Synchronized
    fun reset() {
        lastGlobalMs = null
        lastByKey.clear()
    }
}

/** Fires each fatigue level at most once per set. Thresholds are cue-specific, not algorithm tunables. */
class FatigueCue(private val high: Int = 70, private val veryHigh: Int = 90) {
    enum class Level { HIGH, VERY_HIGH }

    private var fired = 0 // 0 none, 1 high, 2 very high

    /** Returns the level to announce now, or null if nothing new was crossed. */
    @Synchronized
    fun update(index0to100: Int): Level? {
        val target = when {
            index0to100 >= veryHigh -> 2
            index0to100 >= high -> 1
            else -> 0
        }
        if (target <= fired) return null
        fired = target
        return if (target == 2) Level.VERY_HIGH else Level.HIGH
    }

    @Synchronized
    fun reset() {
        fired = 0
    }
}

/** A cue waiting for the TTS engine to finish initialising. */
data class PendingCue(val text: String, val queuedAtMs: Long, val flush: Boolean)

/** Drops cues older than [maxAgeMs] and keeps order. Pure. */
fun dropStale(items: List<PendingCue>, nowMs: Long, maxAgeMs: Long = 3000L): List<PendingCue> =
    items.filter { nowMs - it.queuedAtMs <= maxAgeMs }
