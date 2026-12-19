package com.imu.pullup.camera

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min

/** Tunables of [PoseSmoother]. Times in seconds, cutoffs in Hz. Coordinates are normalised 0..1. */
data class SmootherConfig(
    val minCutoffHz: Double = 1.0,
    val beta: Double = 0.5,
    val dCutoffHz: Double = 1.0,
    /** Landmarks below this confidence (or with non-finite values) are not fed into the filter. */
    val minConfidence: Float = 0.3f,
    /** A rejected landmark is held at its last smoothed position at most this long. */
    val holdSec: Double = 0.3,
    /** A gap longer than this since a landmark's last accepted sample resets that landmark. */
    val gapSec: Double = 0.5,
    /** Held landmarks report (input confidence * this factor). */
    val holdConfidenceFactor: Float = 0.5f,
)

/**
 * Pure-Kotlin temporal smoother (One Euro filter per landmark and axis) with confidence gating.
 * Single-threaded: call from the same thread/executor as the rest of the pose pipeline.
 */
class PoseSmoother(private val config: SmootherConfig = SmootherConfig()) {

    private class Axis {
        var xPrev = 0.0
        var rawPrev = 0.0
        var dxPrev = 0.0

        fun start(x: Double) {
            xPrev = x; rawPrev = x; dxPrev = 0.0
        }

        fun step(x: Double, dt: Double, c: SmootherConfig): Double {
            val dx = (x - rawPrev) / dt
            val edx = dxPrev + alpha(c.dCutoffHz, dt) * (dx - dxPrev)
            val cutoff = c.minCutoffHz + c.beta * abs(edx)
            val out = xPrev + alpha(cutoff, dt) * (x - xPrev)
            if (!out.isFinite() || !edx.isFinite()) {
                start(x)
                return x
            }
            rawPrev = x
            dxPrev = edx
            xPrev = out
            return out
        }

        private fun alpha(cutoffHz: Double, dt: Double): Double {
            val tau = 1.0 / (2.0 * PI * cutoffHz)
            return 1.0 / (1.0 + tau / dt)
        }
    }

    private class State(t: Long, x: Double, y: Double) {
        val ax = Axis().also { it.start(x) }
        val ay = Axis().also { it.start(y) }
        var lastT = t
        var outX = x
        var outY = y
    }

    private val states = HashMap<String, State>()

    fun reset() {
        states.clear()
    }

    fun smooth(frame: PoseFrame): PoseFrame {
        val t = frame.tNanos
        val out = LinkedHashMap<String, Landmark>(frame.landmarks.size * 2)

        for ((key, lm) in frame.landmarks) {
            val valid = lm.x.isFinite() && lm.y.isFinite() && lm.confidence.isFinite()
            val st = states[key]
            if (valid && lm.confidence >= config.minConfidence) {
                if (st == null) {
                    states[key] = State(t, lm.x.toDouble(), lm.y.toDouble())
                    out[key] = lm
                    continue
                }
                val dt = (t - st.lastT) / 1e9
                if (dt > config.gapSec) {
                    states[key] = State(t, lm.x.toDouble(), lm.y.toDouble())
                    out[key] = lm
                } else if (dt <= 0.0) {
                    // Non-increasing timestamp: cannot filter, repeat the last output.
                    out[key] = Landmark(st.outX.toFloat(), st.outY.toFloat(), lm.confidence)
                } else {
                    st.outX = st.ax.step(lm.x.toDouble(), dt, config)
                    st.outY = st.ay.step(lm.y.toDouble(), dt, config)
                    st.lastT = t
                    out[key] = Landmark(st.outX.toFloat(), st.outY.toFloat(), lm.confidence)
                }
            } else if (st != null) {
                val age = (t - st.lastT) / 1e9
                if (age <= config.holdSec) {
                    val conf = if (lm.confidence.isFinite()) lm.confidence else 0f
                    out[key] = Landmark(
                        st.outX.toFloat(), st.outY.toFloat(),
                        conf * config.holdConfidenceFactor,
                    )
                } else {
                    states.remove(key)
                }
            }
        }

        // Landmarks absent from this frame (e.g. empty frame = no person) are not output;
        // their state is dropped once older than holdSec.
        if (states.size > 0) {
            val it = states.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (!frame.landmarks.containsKey(e.key) &&
                    (t - e.value.lastT) / 1e9 > config.holdSec
                ) it.remove()
            }
        }
        return PoseFrame(frame.tNanos, out, frame.inferenceMs)
    }
}
