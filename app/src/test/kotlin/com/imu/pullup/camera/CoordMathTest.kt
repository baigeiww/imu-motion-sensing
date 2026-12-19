package com.imu.pullup.camera

import kotlin.test.Test
import kotlin.test.assertEquals

class CoordMathTest {
    private val eps = 1e-5f

    private fun assertPt(ex: Float, ey: Float, p: Pair<Float, Float>) {
        assertEquals(ex, p.first, eps)
        assertEquals(ey, p.second, eps)
    }

    @Test
    fun uprightSizeSwapsFor90And270() {
        assertEquals(Pair(480, 640), CoordMath.uprightSize(640, 480, 90))
        assertEquals(Pair(480, 640), CoordMath.uprightSize(640, 480, 270))
        assertEquals(Pair(640, 480), CoordMath.uprightSize(640, 480, 0))
        assertEquals(Pair(640, 480), CoordMath.uprightSize(640, 480, 180))
    }

    @Test
    fun rotateTopLeftCorner() {
        assertPt(0f, 0f, CoordMath.rotateNormalized(0f, 0f, 0))
        assertPt(1f, 0f, CoordMath.rotateNormalized(0f, 0f, 90))
        assertPt(1f, 1f, CoordMath.rotateNormalized(0f, 0f, 180))
        assertPt(0f, 1f, CoordMath.rotateNormalized(0f, 0f, 270))
    }

    @Test
    fun rotateGeneralPoint() {
        assertPt(0.8f, 0.2f, CoordMath.rotateNormalized(0.2f, 0.2f, 90))
        assertPt(0.8f, 0.8f, CoordMath.rotateNormalized(0.2f, 0.2f, 180))
        assertPt(0.2f, 0.8f, CoordMath.rotateNormalized(0.2f, 0.2f, 270))
    }

    @Test
    fun fourRotationsAreIdentity() {
        var p = Pair(0.3f, 0.7f)
        repeat(4) { p = CoordMath.rotateNormalized(p.first, p.second, 90) }
        assertPt(0.3f, 0.7f, p)
    }

    @Test
    fun negativeAndLargeRotationsNormalised() {
        assertPt(1f, 0f, CoordMath.rotateNormalized(0f, 0f, -270))
        assertPt(1f, 0f, CoordMath.rotateNormalized(0f, 0f, 450))
    }

    @Test
    fun mirrorFlipsX() {
        assertPt(0.8f, 0.3f, CoordMath.rotateNormalized(0.2f, 0.3f, 0, mirror = true))
        assertPt(0.8f, 0.3f, CoordMath.normalizeUpright(96f, 192f, 480, 640, mirror = true))
    }

    @Test
    fun normalizeUprightNotClamped() {
        assertPt(0.2f, 0.3f, CoordMath.normalizeUpright(96f, 192f, 480, 640))
        assertPt(-0.1f, 1.1f, CoordMath.normalizeUpright(-48f, 704f, 480, 640))
    }

    @Test
    fun mapToViewFillCrops() {
        // view 1080x1920, image aspect 0.75 -> scale 1920, image 1440x1920, x offset -180
        assertPt(540f, 960f, CoordMath.mapToView(0.5f, 0.5f, 1080f, 1920f, 0.75f, true))
        assertPt(-180f, 0f, CoordMath.mapToView(0f, 0f, 1080f, 1920f, 0.75f, true))
    }

    @Test
    fun mapToViewFitLetterboxes() {
        // fit: scale 1440 -> image 1080x1440, y offset 240
        assertPt(0f, 240f, CoordMath.mapToView(0f, 0f, 1080f, 1920f, 0.75f, false))
        assertPt(1080f, 1680f, CoordMath.mapToView(1f, 1f, 1080f, 1920f, 0.75f, false))
    }
}
