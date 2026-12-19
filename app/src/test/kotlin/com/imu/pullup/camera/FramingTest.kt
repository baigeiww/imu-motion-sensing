package com.imu.pullup.camera

import kotlin.test.Test
import kotlin.test.assertEquals

class FramingTest {

    private fun good(): MutableMap<String, Landmark> = mutableMapOf(
        "nose" to Landmark(0.50f, 0.20f, 0.9f),
        "left_shoulder" to Landmark(0.45f, 0.28f, 0.9f),
        "right_shoulder" to Landmark(0.55f, 0.28f, 0.9f),
        "left_elbow" to Landmark(0.42f, 0.20f, 0.9f),
        "right_elbow" to Landmark(0.58f, 0.20f, 0.9f),
        "left_wrist" to Landmark(0.44f, 0.10f, 0.9f),
        "right_wrist" to Landmark(0.56f, 0.10f, 0.9f),
        "left_hip" to Landmark(0.46f, 0.55f, 0.9f),
        "right_hip" to Landmark(0.54f, 0.55f, 0.9f),
        "left_knee" to Landmark(0.46f, 0.70f, 0.9f),
        "right_knee" to Landmark(0.54f, 0.70f, 0.9f),
        "left_ankle" to Landmark(0.46f, 0.85f, 0.9f),
        "right_ankle" to Landmark(0.54f, 0.85f, 0.9f),
    )

    private fun frame(m: Map<String, Landmark>) = PoseFrame(0L, m, 10L)

    @Test
    fun nullAndEmptyAreNoPerson() {
        assertEquals(Framing.NO_PERSON, checkFraming(null))
        assertEquals(Framing.NO_PERSON, checkFraming(frame(emptyMap())))
    }

    @Test
    fun allZeroConfidenceIsNoPerson() {
        val m = good().mapValues { it.value.copy(confidence = 0.01f) }
        assertEquals(Framing.NO_PERSON, checkFraming(frame(m)))
    }

    @Test
    fun goodFrameIsOk() {
        assertEquals(Framing.OK, checkFraming(frame(good())))
    }

    @Test
    fun wristOutsideImageIsCutOff() {
        val m = good()
        m["left_wrist"] = Landmark(0.44f, -0.1f, 0.2f)
        assertEquals(Framing.BODY_CUT_OFF, checkFraming(frame(m)))
    }

    @Test
    fun lowConfidenceInsideImage() {
        val m = good()
        m["left_wrist"] = Landmark(0.44f, 0.1f, 0.2f)
        assertEquals(Framing.LOW_CONFIDENCE, checkFraming(frame(m)))
    }

    @Test
    fun missingRequiredIsLowConfidence() {
        val m = good()
        m.remove("right_hip")
        assertEquals(Framing.LOW_CONFIDENCE, checkFraming(frame(m)))
    }

    @Test
    fun ankleAtEdgeIsCutOff() {
        val m = good()
        m["left_ankle"] = Landmark(0.46f, 0.995f, 0.9f)
        assertEquals(Framing.BODY_CUT_OFF, checkFraming(frame(m)))
    }

    @Test
    fun smallPersonIsTooFar() {
        val m = good()
        m["left_wrist"] = Landmark(0.44f, 0.40f, 0.9f)
        m["right_wrist"] = Landmark(0.56f, 0.40f, 0.9f)
        m["nose"] = Landmark(0.5f, 0.42f, 0.9f)
        m["left_elbow"] = Landmark(0.42f, 0.45f, 0.9f)
        m["right_elbow"] = Landmark(0.58f, 0.45f, 0.9f)
        m["left_shoulder"] = Landmark(0.45f, 0.48f, 0.9f)
        m["right_shoulder"] = Landmark(0.55f, 0.48f, 0.9f)
        m["left_hip"] = Landmark(0.46f, 0.60f, 0.9f)
        m["right_hip"] = Landmark(0.54f, 0.60f, 0.9f)
        m["left_knee"] = Landmark(0.46f, 0.60f, 0.1f)
        m["right_knee"] = Landmark(0.54f, 0.60f, 0.1f)
        m["left_ankle"] = Landmark(0.46f, 0.60f, 0.1f)
        m["right_ankle"] = Landmark(0.54f, 0.60f, 0.1f)
        assertEquals(Framing.TOO_FAR, checkFraming(frame(m)))
    }

    @Test
    fun fillsImageIsTooClose() {
        val m = good()
        m["left_wrist"] = Landmark(0.44f, 0.03f, 0.9f)
        m["right_wrist"] = Landmark(0.56f, 0.03f, 0.9f)
        m["left_ankle"] = Landmark(0.46f, 0.97f, 0.9f)
        m["right_ankle"] = Landmark(0.54f, 0.97f, 0.9f)
        assertEquals(Framing.TOO_CLOSE, checkFraming(frame(m)))
    }

    @Test
    fun customConfigRelaxesThreshold() {
        val m = good()
        m["left_wrist"] = Landmark(0.44f, 0.1f, 0.3f)
        val cfg = FramingConfig(minConfidence = 0.2f)
        assertEquals(Framing.OK, checkFraming(frame(m), cfg))
    }
}
