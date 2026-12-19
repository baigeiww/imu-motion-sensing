package com.imu.pullup.core

import kotlin.random.Random
import kotlin.test.*

class WitParserTest {
    private val known = packet(-32768, 0, 2048, -16384, 8192, 16384, -8192, 16384, -32768)

    @Test fun signedLittleEndian() {
        val s = WitParser().feed(known, 50L).single()
        assertEquals(50L, s.tNanos)
        assertContentEquals(floatArrayOf(-16f, 0f, 1f), s.accG)
        assertContentEquals(floatArrayOf(-1000f, 500f, 1000f), s.gyroDps)
        assertContentEquals(floatArrayOf(-45f, 90f, -180f), s.angleDeg)
    }

    @Test fun fragmentedAndMerged() {
        val p = WitParser(Config(outputHz = 50.0))
        for (byte in known.take(19)) assertTrue(p.feed(byteArrayOf(byte), 0).isEmpty())
        val rows = p.feed(byteArrayOf(known.last()) + known + known, 100_000_000)
        assertEquals(listOf(60_000_000L, 80_000_000L, 100_000_000L), rows.map { it.tNanos })
        val next = p.feed(known, 124_000_000).single()
        assertTrue(next.tNanos in 120_000_001..123_999_999)
        assertEquals(WitParser.Stats(0, 0), p.stats)
    }

    @Test fun wrongFlagImpossiblePitchGarbageAndTruncation() {
        val p = WitParser()
        val bad = packet(0, 0, 0, 0, 0, 0, 0, -16385, 0)
        val input = byteArrayOf(1, 2, 0x55, 0x71) + bad + known + known.copyOf(9)
        assertEquals(1, p.feed(input, 0).size)
        assertEquals(WitParser.Stats(24, 2), p.stats)
        p.finish()
        assertEquals(WitParser.Stats(33, 3), p.stats)
    }

    @Test fun resyncAfterMissingByteAndEmbeddedSync() {
        val p = WitParser()
        val prefix = known.copyOf(19)
        assertTrue(p.feed(prefix, 0).isEmpty())
        val sample = p.feed(known, 1).single()
        assertEquals(-180f, sample.angleDeg[2])
        assertEquals(WitParser.Stats(19, 1), p.stats)
        val embedded = packet(0x6155, 0, 2048)
        assertEquals(2, p.feed(embedded + known, 100_000_000).size)
    }

    @Test fun fuzz() {
        val rng = Random(101)
        val p = WitParser()
        var bytes = 0L
        var samples = 0L
        repeat(10_000) { i ->
            val block = rng.nextBytes(rng.nextInt(256))
            if (i % 3 == 0 && block.size > 1) {
                block[0] = 0x55
                block[1] = 0x61
            }
            bytes += block.size
            samples += p.feed(block, i * 100_000_000L).size
        }
        p.finish()
        assertEquals(bytes, samples * 20 + p.stats.droppedBytes)
    }

    @Test fun lossDuplicatesAndJitter() {
        val p = WitParser(Config(outputHz = 50.0))
        val data = synth(List(5) { Plan() })
        val decoded = transport(data, 88L).flatMap { (t, bytes) -> p.feed(bytes, t) }
        p.finish()
        assertTrue(decoded.zipWithNext().all { (a, b) -> a.tNanos < b.tNanos })
        assertTrue(p.stats.droppedBytes > 0)
        val events = mutableListOf<RepEvent>()
        val engine = RepEngine(listener = events::add)
        decoded.forEach(engine::onImu)
        engine.flush()
        val count = events.filterIsInstance<RepCompleted>().size
        println("BLE input=${data.size} decoded=${decoded.size} ${p.stats} count=$count")
        assertTrue(count in 4..6)
    }
}
