package com.imu.pullup.camera.rtm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CropTrackerTest {
    private val eps = 1e-3f
    private val w = 480
    private val h = 640

    private fun person(): Triple<FloatArray, FloatArray, FloatArray> {
        val xs = FloatArray(17) { 0.5f }
        val ys = FloatArray(17) { 0.5f }
        // spread points: x 0.4..0.6, y 0.2..0.8
        for (i in 0 until 17) { xs[i] = 0.4f + 0.2f * (i % 2); ys[i] = 0.2f + 0.6f * i / 16f }
        return Triple(xs, ys, FloatArray(17) { 0.9f })
    }

    @Test
    fun fullFrameWhenNothingTracked() {
        val t = CropTracker()
        val c = t.currentCrop(w, h)
        assertEquals(0f, c.left, eps); assertEquals(0f, c.top, eps)
        assertEquals(480f, c.width, eps); assertEquals(640f, c.height, eps)
        val l = t.currentCrop(640, 480) // landscape: contain
        assertEquals(640f, l.width, eps)
        assertEquals(640f / 0.75f, l.height, eps)
        assertEquals((480f - l.height) / 2f, l.top, eps)
    }

    @Test
    fun trackedCropHasAspectContainsPersonAndRoundTrips() {
        val t = CropTracker()
        val (xs, ys, sc) = person()
        assertTrue(t.update(xs, ys, sc))
        val c = t.currentCrop(w, h)
        assertEquals(0.75f, c.width / c.height, eps)
        for (i in 0 until 17) {
            assertTrue(xs[i] * w >= c.left - eps && xs[i] * w <= c.right + eps)
            assertTrue(ys[i] * h >= c.top - eps && ys[i] * h <= c.bottom + eps)
        }
        // round trip: normalised point -> crop input pixel -> normalised
        val px = 0.45f; val py = 0.37f
        val kx = (px * w - c.left) / c.width * 192f
        val ky = (py * h - c.top) / c.height * 256f
        val (nx, ny) = c.toNormalised(kx, ky, 192, 256, w, h)
        assertEquals(px, nx, 1e-5f)
        assertEquals(py, ny, 1e-5f)
    }

    @Test
    fun cropCentreMapsToCropMiddle() {
        val c = CropRect(100f, 50f, 192f, 256f)
        val (nx, ny) = c.toNormalised(96f, 128f, 192, 256, 400, 400)
        assertEquals(c.centerX / 400f, nx, 1e-6f)
        assertEquals(c.centerY / 400f, ny, 1e-6f)
    }

    @Test
    fun lostPersonFallsBackAfterMaxLostFrames() {
        val cfg = CropConfig(maxLostFrames = 2)
        val t = CropTracker(cfg)
        val (xs, ys, sc) = person()
        t.update(xs, ys, sc)
        val low = FloatArray(17) { 0.05f }
        assertFalse(t.update(xs, ys, low))
        assertTrue(t.isTracking)          // 1 lost: keep box
        assertFalse(t.update(xs, ys, low))
        assertTrue(t.isTracking)          // 2 lost: keep
        assertFalse(t.update(xs, ys, low))
        assertFalse(t.isTracking)         // 3 > max: fallback
        val c = t.currentCrop(w, h)
        assertEquals(t.fullFrame(w, h), c)
    }

    @Test
    fun tooFewConfidentPointsDoNotStartTracking() {
        val t = CropTracker()
        val (xs, ys, _) = person()
        val sc = FloatArray(17) { if (it < 3) 0.9f else 0.1f }
        assertFalse(t.update(xs, ys, sc))
        assertFalse(t.isTracking)
    }

    @Test
    fun nanAndInfinityAreIgnored() {
        val t = CropTracker()
        val (xs, ys, sc) = person()
        xs[0] = Float.NaN; ys[1] = Float.POSITIVE_INFINITY; sc[2] = Float.NaN
        assertTrue(t.update(xs, ys, sc))
        val c = t.currentCrop(w, h)
        assertTrue(c.left.isFinite() && c.top.isFinite() && c.width.isFinite() && c.height.isFinite())
        assertTrue(c.width > 0f && c.height > 0f)
    }

    @Test
    fun smallBoxGetsMinimumHeight() {
        val t = CropTracker()
        val xs = FloatArray(17) { 0.5f + 0.001f * it }
        val ys = FloatArray(17) { 0.5f + 0.001f * it }
        t.update(xs, ys, FloatArray(17) { 0.9f })
        val c = t.currentCrop(w, h)
        assertTrue(c.height >= CropConfig().minHeightFrac * h - eps)
    }

    @Test
    fun preprocessNormalisation() {
        val out = FloatArray(3 * 2 * 1)
        // two pixels: pure mean colour -> 0; white -> (255-mean)/std
        val mean = (0xFF shl 24) or (124 shl 16) or (116 shl 8) or 104
        val white = -1
        PreprocessMath.argbToChw(intArrayOf(mean, white), 2, 1, out)
        assertEquals((124 - 123.675f) / 58.395f, out[0], 1e-5f)       // R plane, pixel 0
        assertEquals((255 - 123.675f) / 58.395f, out[1], 1e-5f)       // R plane, pixel 1
        assertEquals((116 - 116.28f) / 57.12f, out[2], 1e-5f)         // G plane
        assertEquals((255 - 103.53f) / 57.375f, out[5], 1e-5f)        // B plane, pixel 1
    }
}
