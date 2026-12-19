package com.imu.pullup.core

import kotlin.math.abs
import kotlin.math.roundToLong

/** Incremental default-mode WT9011DCL decoder. No checksum or sequence number is
 * present on 55 61. Plausible corruptions and duplicates cannot be distinguished.
 * Feed notifications in order. Recreate on reconnect or after a rate change. */
class WitParser(private val config: Config = Config()) {
    /** Rejected candidates include truncated or ambiguous suffixes at finish. */
    data class Stats(val droppedBytes: Long, val droppedPackets: Long)

    private val length = 20
    // At most one candidate plus the rest of an overlapping successor.
    private val frame = ByteArray(2 * length - 1)
    private var size = 0
    private var dropped = 0L
    private var rejected = 0L
    private var last: Long? = null
    private val period = 1e9 / config.outputHz

    val stats get() = Stats(dropped, rejected)
    var timingAnomalies = 0L
        private set

    private fun consume(n: Int) {
        frame.copyInto(frame, 0, n, size)
        size -= n
    }

    /** A final 55 may be the next header after losing a byte. Wait for enough
     * bytes to validate the alternative, preferring normal alignment on a tie. */
    private fun overlap(): Int? {
        if (size > length && frame[length] == 0x55.toByte()) return 0
        for (offset in 2 until length) {
            if (frame[offset] != 0x55.toByte()) continue
            if (offset + 1 == size) return null
            if (frame[offset + 1] != 0x61.toByte()) continue
            if (size < offset + length) return null
            if (abs(raw(7, offset)) <= 16384) return offset
        }
        return 0
    }

    fun feed(bytes: ByteArray, tNanos: Long): List<ImuSample> {
        val result = mutableListOf<ImuSample>()
        for (byte in bytes) {
            frame[size++] = byte
            while (size > 0) {
                var skip = 1
                if (frame[0] == 0x55.toByte()) {
                    if (size < 2) break
                    if (frame[1] == 0x61.toByte()) {
                        if (size < length) break
                        if (abs(raw(7)) <= 16384) {
                            val offset = overlap() ?: break
                            if (offset == 0) {
                                result.add(ImuSample(0, triple(0, 16), triple(3, 2000), triple(6, 180)))
                                consume(length)
                                continue
                            }
                            skip = offset
                        }
                    }
                    rejected++
                }
                dropped += skip
                consume(skip)
            }
        }
        if (result.isEmpty()) return result
        val previous = last
        val count = result.size
        val elapsed = previous?.let { tNanos.toDouble() - it } ?: period * count
        if (elapsed < count) {
            // No strictly increasing nanosecond allocation fits this callback.
            timingAnomalies++
            dropped += length.toLong() * count
            rejected += count
            return emptyList()
        }
        val error = elapsed - period * count
        val anchor = previous == null || error > config.jitterSec * 1e9 ||
            elapsed - period * (count - 1) >= config.gapSec * 1e9
        if (error < -config.jitterSec * 1e9 || elapsed <= period * (count - 1)) timingAnomalies++
        val step = if (anchor) period else minOf(elapsed / count, period + config.clockGain * error / count)
        val end = if (anchor) tNanos else minOf(tNanos, previous + (step * count).roundToLong())
        for (i in result.indices) {
            val time = end - (step * (result.lastIndex - i)).roundToLong()
            result[i] = result[i].copy(tNanos = time)
        }
        last = end
        return result
    }

    /** Discard unresolved alignment at EOF rather than emit a possible false frame. */
    fun finish() {
        if (size > 0) {
            dropped += size
            rejected++
            size = 0
        }
    }

    private fun raw(i: Int, start: Int = 0) =
        (frame[start + 3 + 2 * i].toInt() shl 8) or (frame[start + 2 + 2 * i].toInt() and 255)
    private fun triple(start: Int, range: Int) = FloatArray(3) { raw(start + it) * range / 32768f }
}
