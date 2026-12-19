package com.imu.pullup.ble

import kotlin.math.min
import kotlin.math.pow

/*
 * Threading model: this class is pure Kotlin, holds no locks and is NOT thread-safe.
 * WitBleClient only touches it from its single internal handler thread. Unit tests can
 * use it directly on one thread.
 */

/**
 * Exponential reconnect delay: initialMs, initialMs*factor, ... capped at maxMs.
 * Call [nextDelayMs] before each retry and [reset] after a successful connection.
 */
class Backoff(
    private val initialMs: Long = 250L,
    private val maxMs: Long = 5_000L,
    private val factor: Double = 2.0,
) {
    init {
        require(initialMs > 0L) { "initialMs must be > 0" }
        require(maxMs >= initialMs) { "maxMs must be >= initialMs" }
        require(factor >= 1.0) { "factor must be >= 1" }
    }

    /** Number of delays handed out since the last [reset]. */
    var attempts: Int = 0
        private set

    fun nextDelayMs(): Long {
        val raw = initialMs.toDouble() * factor.pow(attempts.toDouble())
        if (attempts < 1000) attempts++
        return min(maxMs.toDouble(), raw).toLong()
    }

    fun reset() {
        attempts = 0
    }
}
