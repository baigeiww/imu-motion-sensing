package com.imu.pullup.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PoseSmootherTest {
    private val dtNs = 33_333_333L
    private fun frame(k: Int, vararg lms: Pair<String, Landmark>, inf: Long = 7L) =
        PoseFrame(k * dtNs, mapOf(*lms), inf)

    private fun at(tNanos: Long, vararg lms: Pair<String, Landmark>) =
        PoseFrame(tNanos, mapOf(*lms), 1L)

    private fun lm(x: Float, y: Float, c: Float = 0.9f) = Landmark(x, y, c)

    /** Deterministic approx-Gaussian noise (sum of 4 uniforms from an LCG), std about 0.01. */
    private class Noise(var s: Long = 12345L) {
        private fun u(): Double {
            s = (s * 6364136223846793005L + 1442695040888963407L)
            return ((s ushr 11).toDouble() / (1L shl 53).toDouble())
        }
        fun next(): Double = ((u() + u() + u() + u()) - 2.0) * 0.0173 // var of sum = 4/12 -> std .577
    }

    private fun variance(v: List<Double>): Double {
        val m = v.average()
        return v.sumOf { (it - m) * (it - m) } / v.size
    }

    @Test
    fun jitterVarianceIsReduced() {
        val sm = PoseSmoother()
        val n = Noise()
        val inp = ArrayList<Double>()
        val outp = ArrayList<Double>()
        for (k in 0 until 400) {
            val x = (0.5 + n.next()).toFloat()
            val y = (0.4 + n.next()).toFloat()
            val r = sm.smooth(frame(k, "nose" to lm(x, y)))
            if (k >= 30) {
                inp.add(x.toDouble()); outp.add(r.landmarks.getValue("nose").x.toDouble())
            }
        }
        val vi = variance(inp)
        val vo = variance(outp)
        assertTrue(vi > 1e-5, "input should be noisy, var=$vi")
        assertTrue(vo < 0.5 * vi, "output var $vo not clearly below input var $vi")
    }

    @Test
    fun fastRampLagsLessThanTwoFrames() {
        val sm = PoseSmoother()
        val step = 0.15f // 4.5 units/s at 30 Hz; far beyond a real body, only for the filter
        var last = 0f
        var outX = 0f
        for (k in 0 until 80) {
            last = k * step
            outX = sm.smooth(frame(k, "nose" to lm(last, 0.5f))).landmarks.getValue("nose").x
        }
        val lagFrames = (last - outX) / step
        assertTrue(lagFrames >= 0f, "output must not lead input: $lagFrames")
        assertTrue(lagFrames < 2f, "lag $lagFrames frames")
    }

    @Test
    fun lowConfidenceIsHeldThenDropped() {
        val sm = PoseSmoother()
        for (k in 0..9) sm.smooth(frame(k, "nose" to lm(0.5f, 0.5f)))
        val t0 = 9 * dtNs
        // 0.25 s after last good sample: held at last smoothed position, confidence halved.
        val held = sm.smooth(at(t0 + 250_000_000L, "nose" to lm(0.9f, 0.9f, 0.1f)))
            .landmarks["nose"]
        assertNotNull(held)
        assertEquals(0.5f, held.x, 1e-5f)
        assertEquals(0.5f, held.y, 1e-5f)
        assertEquals(0.05f, held.confidence, 1e-6f)
        // 0.35 s after: dropped.
        assertNull(sm.smooth(at(t0 + 350_000_000L, "nose" to lm(0.9f, 0.9f, 0.1f))).landmarks["nose"])
        // Next good sample starts fresh (equals raw input).
        val back = sm.smooth(at(t0 + 400_000_000L, "nose" to lm(0.2f, 0.3f))).landmarks.getValue("nose")
        assertEquals(0.2f, back.x, 1e-6f)
        assertEquals(0.3f, back.y, 1e-6f)
    }

    @Test
    fun gapResetsLandmark() {
        val sm = PoseSmoother()
        for (k in 0..9) sm.smooth(frame(k, "nose" to lm(0.2f, 0.2f)))
        val t = 9 * dtNs + 1_000_000_000L
        val r = sm.smooth(at(t, "nose" to lm(0.8f, 0.7f))).landmarks.getValue("nose")
        assertEquals(0.8f, r.x, 1e-6f)
        assertEquals(0.7f, r.y, 1e-6f)
    }

    @Test
    fun emptyFrameResetsStateOnlyAfterHold() {
        val sm = PoseSmoother()
        for (k in 0..9) sm.smooth(frame(k, "nose" to lm(0.5f, 0.5f)))
        val t0 = 9 * dtNs
        assertTrue(sm.smooth(at(t0 + 100_000_000L)).landmarks.isEmpty())
        // State kept (age 0.2 s < hold): output is smoothed, strictly between old and new.
        val x = sm.smooth(at(t0 + 200_000_000L, "nose" to lm(0.6f, 0.5f))).landmarks.getValue("nose").x
        assertTrue(x > 0.5f && x < 0.6f, "x=$x")
        val t1 = t0 + 200_000_000L
        // Empty frame 0.35 s after last good sample: state pruned.
        assertTrue(sm.smooth(at(t1 + 350_000_000L)).landmarks.isEmpty())
        // 0.45 s after the last good sample (< gapSec, so only pruning can explain a reset).
        val r = sm.smooth(at(t1 + 450_000_000L, "nose" to lm(0.9f, 0.1f))).landmarks.getValue("nose")
        assertEquals(0.9f, r.x, 1e-6f)
        assertEquals(0.1f, r.y, 1e-6f)
    }

    @Test
    fun nanInputDoesNotPoisonState() {
        val sm = PoseSmoother()
        for (k in 0..9) sm.smooth(frame(k, "nose" to lm(0.5f, 0.5f)))
        val bad = sm.smooth(frame(10, "nose" to lm(Float.NaN, Float.POSITIVE_INFINITY, 0.9f)))
            .landmarks.getValue("nose")
        assertTrue(bad.x.isFinite() && bad.y.isFinite() && bad.confidence.isFinite())
        assertEquals(0.5f, bad.x, 1e-5f)
        val nanConf = sm.smooth(frame(11, "nose" to lm(0.5f, 0.5f, Float.NaN))).landmarks.getValue("nose")
        assertTrue(nanConf.confidence.isFinite())
        for (k in 12..40) {
            val r = sm.smooth(frame(k, "nose" to lm(0.6f, 0.4f))).landmarks.getValue("nose")
            assertTrue(r.x.isFinite() && r.y.isFinite())
            if (k == 40) {
                assertEquals(0.6f, r.x, 0.02f)
                assertEquals(0.4f, r.y, 0.02f)
            }
        }
    }

    @Test
    fun repeatedOrBackwardTimestampsAreSafe() {
        val sm = PoseSmoother()
        sm.smooth(frame(5, "nose" to lm(0.5f, 0.5f)))
        val same = sm.smooth(frame(5, "nose" to lm(0.9f, 0.9f))).landmarks.getValue("nose")
        val back = sm.smooth(frame(3, "nose" to lm(0.9f, 0.9f))).landmarks.getValue("nose")
        assertEquals(0.5f, same.x, 1e-6f)
        assertEquals(0.5f, back.x, 1e-6f)
        val next = sm.smooth(frame(6, "nose" to lm(0.9f, 0.9f))).landmarks.getValue("nose")
        assertTrue(next.x.isFinite() && next.x > 0.5f)
    }

    @Test
    fun landmarksAreIndependent() {
        val sm = PoseSmoother()
        var ramp = 0f
        var still = lm(0f, 0f)
        for (k in 0 until 30) {
            ramp = k * 0.05f
            val r = sm.smooth(frame(k, "left_wrist" to lm(ramp, 0.2f), "right_wrist" to lm(0.5f, 0.5f)))
            still = r.landmarks.getValue("right_wrist")
        }
        assertEquals(0.5f, still.x, 1e-6f)
        assertEquals(0.5f, still.y, 1e-6f)
        // Dropping one key (low confidence beyond hold) leaves the other untouched.
        val t = 29 * dtNs + 400_000_000L
        val r = sm.smooth(at(t, "left_wrist" to lm(0.1f, 0.1f, 0.0f), "right_wrist" to lm(0.5f, 0.5f)))
        assertNull(r.landmarks["left_wrist"])
        assertEquals(0.5f, r.landmarks.getValue("right_wrist").x, 1e-6f)
    }

    @Test
    fun acceptedPointsKeepConfidenceAndFrameMetadata() {
        val sm = PoseSmoother()
        sm.smooth(frame(0, "nose" to lm(0.5f, 0.5f, 0.77f), inf = 12L))
        val r = sm.smooth(frame(1, "nose" to lm(0.5f, 0.5f, 0.66f), inf = 12L))
        assertEquals(0.66f, r.landmarks.getValue("nose").confidence)
        assertEquals(dtNs, r.tNanos)
        assertEquals(12L, r.inferenceMs)
    }

    @Test
    fun resetForgetsHistory() {
        val sm = PoseSmoother()
        for (k in 0..9) sm.smooth(frame(k, "nose" to lm(0.1f, 0.1f)))
        sm.reset()
        val r = sm.smooth(frame(10, "nose" to lm(0.9f, 0.8f))).landmarks.getValue("nose")
        assertEquals(0.9f, r.x, 1e-6f)
        assertEquals(0.8f, r.y, 1e-6f)
        // Low-confidence point right after reset has no state to hold -> absent.
        sm.reset()
        assertNull(sm.smooth(frame(11, "nose" to lm(0.9f, 0.8f, 0.1f))).landmarks["nose"])
    }
}
