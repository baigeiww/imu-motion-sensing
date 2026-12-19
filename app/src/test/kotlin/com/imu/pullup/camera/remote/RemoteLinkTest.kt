package com.imu.pullup.camera.remote

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RemoteLinkTest {
    private val s = 1_000_000_000L
    private fun ms(n: Long) = n * 1_000_000L

    private fun connected(): RemoteLink {
        val l = RemoteLink()
        l.onHealthResult(0, true)
        return l
    }

    @Test
    fun startsUnavailableAndHealthDueImmediately() {
        val l = RemoteLink()
        assertEquals(RemoteState.UNAVAILABLE, l.state)
        assertFalse(l.shouldUseRemote(0))
        assertTrue(l.healthDue(0))
    }

    @Test
    fun oneHealthSuccessConnects() {
        val l = connected()
        assertEquals(RemoteState.CONNECTED, l.state)
        assertTrue(l.shouldUseRemote(ms(10)))
    }

    @Test
    fun healthPolledEvery2Seconds() {
        val l = connected()
        assertFalse(l.healthDue(s + ms(900)))
        assertFalse(l.healthDue(2 * s - 1))
        assertTrue(l.healthDue(2 * s))
    }

    @Test
    fun twoConsecutiveHealthFailuresDisconnect() {
        val l = connected()
        l.onHealthResult(2 * s, false)
        assertEquals(RemoteState.CONNECTED, l.state)
        l.onHealthResult(4 * s, false)
        assertEquals(RemoteState.UNAVAILABLE, l.state)
        assertFalse(l.shouldUseRemote(4 * s))
    }

    @Test
    fun successBetweenFailuresResetsCount() {
        val l = connected()
        l.onHealthResult(2 * s, false)
        l.onHealthResult(4 * s, true)
        l.onHealthResult(6 * s, false)
        assertEquals(RemoteState.CONNECTED, l.state)
    }

    @Test
    fun poseFailuresCountAndPoseSuccessResets() {
        val l = connected()
        l.onPoseRequestStarted(ms(100)); l.onPoseResult(ms(120), false)
        l.onPoseRequestStarted(ms(130)); l.onPoseResult(ms(150), true)
        l.onPoseRequestStarted(ms(160)); l.onPoseResult(ms(180), false)
        assertEquals(RemoteState.CONNECTED, l.state)
        l.onPoseRequestStarted(ms(190)); l.onPoseResult(ms(210), false)
        assertEquals(RemoteState.UNAVAILABLE, l.state)
    }

    @Test
    fun poseRequestPendingOver1500msDisconnects() {
        val l = connected()
        l.onPoseRequestStarted(s)
        assertTrue(l.shouldUseRemote(s + ms(1500))) // exactly at the limit: still ok
        assertFalse(l.shouldUseRemote(s + ms(1501)))
        assertEquals(RemoteState.UNAVAILABLE, l.state)
    }

    @Test
    fun finishedPoseRequestDoesNotTimeOut() {
        val l = connected()
        l.onPoseRequestStarted(s)
        l.onPoseResult(s + ms(50), true)
        assertTrue(l.shouldUseRemote(10 * s))
    }

    @Test
    fun reconnectsAfterOneHealthSuccess() {
        val l = connected()
        l.onHealthResult(2 * s, false)
        l.onHealthResult(4 * s, false)
        assertEquals(RemoteState.UNAVAILABLE, l.state)
        l.onHealthResult(6 * s, true)
        assertEquals(RemoteState.CONNECTED, l.state)
        // fresh failure budget after reconnect
        l.onHealthResult(8 * s, false)
        assertEquals(RemoteState.CONNECTED, l.state)
    }

    @Test
    fun latePoseSuccessWhileUnavailableIgnored() {
        val l = connected()
        l.onPoseRequestStarted(s)
        assertFalse(l.shouldUseRemote(3 * s))
        l.onPoseResult(3 * s + ms(1), true)
        assertEquals(RemoteState.UNAVAILABLE, l.state)
    }
}
