package com.imu.pullup.camera.rtm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SimccDecoderTest {
    private val dec = SimccDecoder()

    private fun build(peaks: Map<Int, Triple<Float, Float, Pair<Float, Float>>>): Pair<FloatArray, FloatArray> {
        // peaks: kp -> (xCoord, yCoord, (valX, valY))
        val sx = FloatArray(17 * dec.xBins)
        val sy = FloatArray(17 * dec.yBins)
        for ((k, p) in peaks) {
            sx[k * dec.xBins + (p.first * 2).toInt()] = p.third.first
            sy[k * dec.yBins + (p.second * 2).toInt()] = p.third.second
        }
        return sx to sy
    }

    @Test
    fun recoversKnownCoordinatesAndMinScore() {
        val (sx, sy) = build(mapOf(0 to Triple(50.5f, 100f, 0.9f to 0.7f), 16 to Triple(191f, 0f, 0.5f to 0.8f)))
        val r = assertNotNull(dec.decode(sx, sy))
        assertEquals(50.5f, r.x[0], 1e-4f)
        assertEquals(100f, r.y[0], 1e-4f)
        assertEquals(0.7f, r.score[0], 1e-6f)
        assertEquals(191f, r.x[16], 1e-4f)
        assertEquals(0f, r.y[16], 1e-4f)
        assertEquals(0.5f, r.score[16], 1e-6f)
    }

    @Test
    fun meanScoreMode() {
        val d = SimccDecoder(scoreMode = SimccDecoder.ScoreMode.MEAN)
        val (sx, sy) = build(mapOf(3 to Triple(10f, 20f, 0.9f to 0.7f)))
        assertEquals(0.8f, assertNotNull(d.decode(sx, sy)).score[3], 1e-6f)
    }

    @Test
    fun outputOrderSwappedStillWorks() {
        val (sx, sy) = build(mapOf(5 to Triple(80f, 130f, 1f to 1f)))
        val r = assertNotNull(dec.decode(sy, sx))
        assertEquals(80f, r.x[5], 1e-4f)
        assertEquals(130f, r.y[5], 1e-4f)
    }

    @Test
    fun wrongSizesReturnNull() {
        assertNull(dec.decode(FloatArray(10), FloatArray(20)))
        assertNull(dec.decode(FloatArray(17 * 384), FloatArray(17 * 384)))
    }

    @Test
    fun nanRowsGiveZeroScoreAndNoCrash() {
        val sx = FloatArray(17 * dec.xBins) { Float.NaN }
        val sy = FloatArray(17 * dec.yBins) { Float.NaN }
        val r = assertNotNull(dec.decode(sx, sy))
        for (k in 0 until 17) {
            assertEquals(0f, r.score[k])
            assertTrue(r.x[k].isFinite() && r.y[k].isFinite())
        }
    }

    @Test
    fun negativePeaksGiveZeroScore() {
        val sx = FloatArray(17 * dec.xBins) { -1f }
        val sy = FloatArray(17 * dec.yBins) { -1f }
        assertEquals(0f, assertNotNull(dec.decode(sx, sy)).score[0])
    }

    @Test
    fun cocoMapKeysAndSafety() {
        assertEquals("nose", CocoMap.KEYS[0])
        assertEquals("left_shoulder", CocoMap.KEYS[5])
        assertEquals("right_wrist", CocoMap.KEYS[10])
        assertEquals("right_ankle", CocoMap.KEYS[16])
        val xs = FloatArray(17) { 0.5f }
        val ys = FloatArray(17) { 0.5f }
        val sc = FloatArray(17) { 2f }
        xs[9] = Float.NaN
        sc[0] = Float.NaN
        val m = CocoMap.toLandmarks(xs, ys, sc)
        assertEquals(16, m.size)            // all 17 COCO points kept, left_wrist dropped (NaN x)
        assertEquals(false, m.containsKey("left_wrist"))
        assertEquals(0f, m.getValue("nose").confidence)   // NaN score -> 0
        assertEquals(1f, m.getValue("left_hip").confidence) // capped at 1
    }
}
