package com.imu.pullup.ble

/**
 * Live quality of one sensor link over the last [windowNanos] (default 5 s): real frame rate and the longest gap
 * between BLE callbacks. Pure and single-threaded (engine thread). Callbacks carry 4 frames each (80 bytes), so the
 * rate counts frames, not callbacks.
 */
class LinkQuality(private val windowNanos: Long = 5_000_000_000L) {
    private val times = ArrayDeque<Long>()
    private val frames = ArrayDeque<Int>()

    fun add(tNanos: Long, frameCount: Int) {
        times.addLast(tNanos); frames.addLast(frameCount)
        while (times.isNotEmpty() && tNanos - times.first() > windowNanos) { times.removeFirst(); frames.removeFirst() }
    }

    /** Frames per second over the window, 0 when there is not enough data or the link is stale (no callback for 1.5 s). */
    fun rateHz(now: Long): Float {
        if (times.size < 3 || now - times.last() > 1_500_000_000L) return 0f
        val span = (times.last() - times.first()) / 1e9
        if (span <= 0.0) return 0f
        // the first callback's frames belong to the time before the window start
        return (frames.drop(1).sum() / span).toFloat()
    }

    /** Longest gap between two callbacks inside the window, in ms (0 with fewer than 2 callbacks). */
    fun maxGapMs(): Int {
        if (times.size < 2) return 0
        var m = 0L
        for (i in 1 until times.size) m = maxOf(m, times.elementAt(i) - times.elementAt(i - 1))
        return (m / 1_000_000L).toInt()
    }
}
