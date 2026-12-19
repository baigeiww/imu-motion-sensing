package com.imu.pullup.camera.remote

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemoteProtocolTest {
    private val eps = 1e-5f

    @Test
    fun headersNormalizeRotation() {
        val h = RemoteProtocol.requestHeaders(90, 123456789012345L)
        assertEquals("90", h["X-Rotation"])
        assertEquals("123456789012345", h["X-T-Nanos"])
        assertEquals("270", RemoteProtocol.requestHeaders(-90, 1)["X-Rotation"])
        assertEquals("0", RemoteProtocol.requestHeaders(360, 1)["X-Rotation"])
    }

    @Test
    fun parsesNormalResponse() {
        val json = """{"t":1700000000123456,"ms":12.4,"w":480,"h":640,
          "landmarks":{"nose":[0.5,0.2,0.9],"left_shoulder":[0.4,0.35,0.8],"mystery":[0.1,0.1,1]},
          "extra":{"left_hand_0":[0.3,0.5,0.7],"face_0":[0.5,0.19,0.6]},"future_field":{"a":[1,2]}}"""
        val r = assertNotNull(RemoteProtocol.parsePose(json, 7L))
        assertEquals(1700000000123456L, r.frame.tNanos)
        assertEquals(12L, r.serverMs)
        assertEquals(12L, r.frame.inferenceMs)
        assertEquals(480, r.width)
        assertEquals(640, r.height)
        assertEquals(setOf("nose", "left_shoulder"), r.frame.landmarks.keys)
        assertEquals(0.4f, r.frame.landmarks.getValue("left_shoulder").x, eps)
        assertEquals(setOf("left_hand_0", "face_0"), r.extra.keys)
        assertEquals(0.7f, r.extra.getValue("left_hand_0").confidence, eps)
    }

    @Test
    fun dropsBadPointsAndClampsConfidence() {
        val json = """{"landmarks":{
          "nose":[NaN,0.2,0.9],
          "left_eye":[0.5,Infinity,0.9],
          "right_eye":[1.5,0.5,0.9],
          "left_ear":[-0.5,0.5,0.9],
          "right_ear":[0.5,0.5],
          "left_shoulder":[0.5,0.5,1.7],
          "right_shoulder":[0.5,0.5,-0.3],
          "left_elbow":[1.15,-0.15,0.5],
          "right_elbow":"oops",
          "left_wrist":[0.5,0.5,null]}}"""
        val r = assertNotNull(RemoteProtocol.parsePose(json, 1L))
        val l = r.frame.landmarks
        assertEquals(setOf("left_shoulder", "right_shoulder", "left_elbow"), l.keys)
        assertEquals(1f, l.getValue("left_shoulder").confidence, eps)
        assertEquals(0f, l.getValue("right_shoulder").confidence, eps)
    }

    @Test
    fun missingKeysTolerated() {
        val r = assertNotNull(RemoteProtocol.parsePose("""{"landmarks":{}}""", 99L))
        assertTrue(r.frame.landmarks.isEmpty())
        assertTrue(r.extra.isEmpty())
        assertEquals(99L, r.frame.tNanos)
        assertEquals(0L, r.serverMs)
        assertEquals(0, r.width)
    }

    @Test
    fun badServerMsAndSizeBecomeZero() {
        val r = assertNotNull(RemoteProtocol.parsePose("""{"ms":NaN,"w":-5,"h":"x","landmarks":{}}""", 1L))
        assertEquals(0L, r.serverMs)
        assertEquals(0, r.width)
        assertEquals(0, r.height)
    }

    @Test
    fun extraNonObjectIgnored() {
        val r = assertNotNull(RemoteProtocol.parsePose("""{"landmarks":{},"extra":[1,2]}""", 1L))
        assertTrue(r.extra.isEmpty())
    }

    @Test
    fun rejectsErrorAndGarbage() {
        assertNull(RemoteProtocol.parsePose("""{"error":"bad jpeg"}""", 1L))
        assertNull(RemoteProtocol.parsePose("", 1L))
        assertNull(RemoteProtocol.parsePose("not json", 1L))
        assertNull(RemoteProtocol.parsePose("""{"landmarks":{"nose":[0.5,0.5,0.5]}""", 1L)) // truncated
        assertNull(RemoteProtocol.parsePose("""{"landmarks":{}} trailing""", 1L))
        assertNull(RemoteProtocol.parsePose("[1,2,3]", 1L))
        assertNull(RemoteProtocol.parsePose("""{"landmarks":[1]}""", 1L))
    }

    @Test
    fun parsesStringEscapesAndExponents() {
        val r = assertNotNull(RemoteProtocol.parsePose("""{"note":"a\"b\u00e9\n","landmarks":{"nose":[5e-1,2E-1,9e-1]}}""", 1L))
        assertEquals(0.5f, r.frame.landmarks.getValue("nose").x, eps)
        assertEquals(0.2f, r.frame.landmarks.getValue("nose").y, eps)
    }

    @Test
    fun deepNestingRejectedNotCrashed() {
        val deep = "[".repeat(5000) + "]".repeat(5000)
        assertNull(RemoteProtocol.parsePose("""{"landmarks":{},"x":$deep}""", 1L))
    }

    @Test
    fun parsesHealth() {
        val h = assertNotNull(RemoteProtocol.parseHealth("""{"ok":true,"model":"rtmw-x","points":133,"warm":true}"""))
        assertTrue(h.ok)
        assertEquals("rtmw-x", h.model)
        assertEquals(133, h.points)
        assertTrue(h.warm)
        val h2 = assertNotNull(RemoteProtocol.parseHealth("""{"ok":false}"""))
        assertFalse(h2.ok)
        assertNull(RemoteProtocol.parseHealth("""{"model":"x"}"""))
        assertNull(RemoteProtocol.parseHealth("xx"))
    }
}
