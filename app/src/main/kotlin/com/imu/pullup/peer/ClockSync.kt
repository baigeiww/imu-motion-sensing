package com.imu.pullup.peer

/**
 * NTP-style clock offset between two phones whose clocks are both elapsedRealtimeNanos (unrelated zero points).
 * One exchange: the client stamps t0 (send) and t3 (receive) on ITS clock; the host stamps t1 (receive) and
 * t2 (send) on ITS clock.
 *   offset = host - client = ((t1 - t0) + (t2 - t3)) / 2          (exact if both legs take equally long)
 *   rtt    = (t3 - t0) - (t2 - t1)
 * The error of one exchange is bounded by rtt/2 (asymmetric legs); the exchange with the smallest rtt is the
 * most trustworthy, so [best] picks the min-rtt sample among the last [keep]. Pure, unit-testable.
 */
class ClockSync(private val keep: Int = 12) {
    data class Sample(val offsetNanos: Long, val rttNanos: Long)

    private val samples = ArrayDeque<Sample>()

    fun addExchange(t0: Long, t1: Long, t2: Long, t3: Long): Sample {
        val s = Sample(offsetNanos = ((t1 - t0) + (t2 - t3)) / 2, rttNanos = (t3 - t0) - (t2 - t1))
        if (s.rttNanos >= 0) { // a negative rtt means a bad stamp: ignore
            samples.addLast(s)
            while (samples.size > keep) samples.removeFirst()
        }
        return s
    }

    val count: Int get() = samples.size

    /** Smallest-rtt sample, or null before the first exchange. */
    val best: Sample? get() = samples.minByOrNull { it.rttNanos }

    /** Host-clock time -> this phone's clock. Null until synchronised. */
    fun hostToLocal(hostNanos: Long): Long? = best?.let { hostNanos - it.offsetNanos }

    fun localToHost(localNanos: Long): Long? = best?.let { localNanos + it.offsetNanos }

    fun clear() = samples.clear()
}
