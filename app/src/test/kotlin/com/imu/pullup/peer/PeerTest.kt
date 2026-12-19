package com.imu.pullup.peer

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class PeerTest {
    @Test
    fun offsetIsExactForSymmetricLegsAndBoundedByHalfRttOtherwise() {
        val cs = ClockSync()
        val offset = 5_000_000_000L // host clock = client clock + 5 s
        // symmetric: 3 ms each way, host takes 1 ms to reply
        var t0 = 100_000_000L
        var t1 = t0 + 3_000_000 + offset
        var t2 = t1 + 1_000_000
        var t3 = t2 - offset + 3_000_000
        val s = cs.addExchange(t0, t1, t2, t3)
        assertEquals(offset, s.offsetNanos); assertEquals(6_000_000L, s.rttNanos)
        // asymmetric 2 ms out / 12 ms back: rtt 14 ms, error must stay <= rtt/2 = 7 ms
        t0 = 200_000_000L; t1 = t0 + 2_000_000 + offset; t2 = t1; t3 = t2 - offset + 12_000_000
        val bad = cs.addExchange(t0, t1, t2, t3)
        assertTrue(abs(bad.offsetNanos - offset) <= bad.rttNanos / 2)
        // the min-rtt sample wins
        assertEquals(offset, cs.best!!.offsetNanos)
        assertEquals(1_000_000_000L, cs.hostToLocal(6_000_000_000L))
    }

    @Test
    fun negativeRttIsIgnoredAndEmptyHasNoBest() {
        val cs = ClockSync()
        assertNull(cs.best); assertNull(cs.hostToLocal(1))
        cs.addExchange(100, 50, 60, 90) // rtt = -10 -> bad stamps
        assertEquals(0, cs.count)
    }

    @Test
    fun protocolRoundTripsAndRejectsGarbage() {
        val msgs = listOf(
            PeerMsg.Hello("HOST", 1), PeerMsg.Ping(7), PeerMsg.Pong(7, 8, 9),
            PeerMsg.Start(123456789L, "g1", "正手攻 A 01"), PeerMsg.Stop("g1"), PeerMsg.Mark(5L, "同步 敲击"),
        )
        for (m in msgs) assertEquals(m, PeerProtocol.decode(PeerProtocol.encode(m)), m.toString())
        for (bad in listOf("", "HELLO", "PING x", "PONG 1 2", "NOPE 1", "START abc g")) assertNull(PeerProtocol.decode(bad), bad)
    }

    @Test
    fun loopbackLinkSynchronisesClocksAndDeliversStartStop() {
        val t0 = System.nanoTime()
        val hostClock = { System.nanoTime() - t0 + 10_000_000_000L }
        val clientClock = { System.nanoTime() - t0 + 3_000_000_000L } // 7 s behind the host
        val hostMsgs = LinkedBlockingQueue<PeerMsg>()
        val clientMsgs = LinkedBlockingQueue<PeerMsg>()
        val synced = CountDownLatch(1)
        var offset = 0L
        val connected = CountDownLatch(2)
        val host = PeerLink(PeerRole.HOST, hostClock, object : PeerLink.Listener {
            override fun onState(state: PeerState, detail: String) { if (state == PeerState.CONNECTED) connected.countDown() }
            override fun onMessage(msg: PeerMsg) { hostMsgs.add(msg) }
        })
        val client = PeerLink(PeerRole.CLIENT, clientClock, object : PeerLink.Listener {
            override fun onState(state: PeerState, detail: String) { if (state == PeerState.CONNECTED) connected.countDown() }
            override fun onSync(offsetNanos: Long, rttNanos: Long, exchanges: Int) {
                if (exchanges >= 5) { offset = offsetNanos; synced.countDown() }
            }
            override fun onMessage(msg: PeerMsg) { clientMsgs.add(msg) }
        })
        try {
            host.listen(0)
            val deadline = System.currentTimeMillis() + 3000
            while (host.port == PeerProtocol.PORT && System.currentTimeMillis() < deadline) Thread.sleep(10)
            client.connect("127.0.0.1", host.port)
            assertTrue(connected.await(5, TimeUnit.SECONDS), "not connected")
            assertTrue(synced.await(5, TimeUnit.SECONDS), "no sync")
            // true offset is +7 s; loopback legs are microseconds, so the estimate is very tight.
            assertTrue(abs(offset - 7_000_000_000L) < 20_000_000L, "offset $offset")
            assertTrue(host.send(PeerMsg.Start(99L, "gid", "测试")))
            var got = clientMsgs.poll(3, TimeUnit.SECONDS)
            if (got is PeerMsg.Hello) got = clientMsgs.poll(3, TimeUnit.SECONDS) // the host greets first
            assertNotNull(got)
            assertEquals(PeerMsg.Start(99L, "gid", "测试"), got)
            client.send(PeerMsg.Stop("gid"))
            val first = hostMsgs.poll(3, TimeUnit.SECONDS)
            val second = if (first is PeerMsg.Hello) hostMsgs.poll(3, TimeUnit.SECONDS) else first
            assertEquals(PeerMsg.Stop("gid"), second)
        } finally {
            host.close(); client.close()
        }
    }

    @Test
    fun connectFailureEndsAsLostNotCrash() {
        val lost = CountDownLatch(1)
        val c = PeerLink(PeerRole.CLIENT, { 0L }, object : PeerLink.Listener {
            override fun onState(state: PeerState, detail: String) { if (state == PeerState.LOST) lost.countDown() }
        })
        c.connect("127.0.0.1", 1) // nothing listens on port 1
        assertTrue(lost.await(6, TimeUnit.SECONDS))
        c.close()
    }
}
