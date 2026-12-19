package com.imu.pullup.store

import com.imu.pullup.camera.Landmark
import com.imu.pullup.camera.PoseFrame
import java.io.File
import java.nio.file.Files
import java.util.TimeZone
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class StoreFormatTest {
    private val utc = TimeZone.getTimeZone("UTC")

    @Test
    fun csvEscaping() {
        assertEquals("plain", CsvUtil.escape("plain"))
        assertEquals("\"a,b\"", CsvUtil.escape("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", CsvUtil.escape("say \"hi\""))
        assertEquals("\"l1\nl2\"", CsvUtil.escape("l1\nl2"))
        assertEquals("1,\"x,y\",", CsvUtil.row(listOf("1", "x,y", "")))
    }

    @Test
    fun poseHeaderAndRow() {
        assertEquals(13, PoseColumns.KEYS.size)
        assertEquals(2 + 13 * 3, PoseColumns.header().split(",").size)
        assertTrue(PoseColumns.header().startsWith("tNanos,inferenceMs,nose_x,nose_y,nose_conf,left_shoulder_x"))
        val frame = PoseFrame(
            tNanos = 123L,
            landmarks = mapOf("nose" to Landmark(0.5f, 0.25f, 0.75f), "right_ankle" to Landmark(1f, 0f, 0.5f)),
            inferenceMs = 9L,
        )
        val cells = PoseColumns.row(frame).split(",")
        assertEquals(2 + 13 * 3, cells.size)
        assertEquals(listOf("123", "9", "0.5", "0.25", "0.75"), cells.take(5))
        assertEquals(listOf("", "", ""), cells.subList(5, 8)) // left_shoulder missing
        assertEquals(listOf("1.0", "0.0", "0.5"), cells.takeLast(3))
    }

    @Test
    fun emptyPoseFrameGivesEmptyCells() {
        val cells = PoseColumns.row(PoseFrame(1L, emptyMap(), 2L)).split(",")
        assertEquals(2 + 13 * 3, cells.size)
        assertTrue(cells.drop(2).all { it.isEmpty() })
    }

    @Test
    fun folderNaming() {
        assertEquals("20260102_030405", SessionNaming.folderName(1767323045000L, utc))
        val taken = setOf("a", "a_2")
        assertEquals("a_3", SessionNaming.unique("a") { it in taken })
        assertEquals("b", SessionNaming.unique("b") { it in taken })
        assertEquals(1767323045000L, SessionNaming.parseStartMs("20260102_030405", utc))
        assertEquals(1767323045000L, SessionNaming.parseStartMs("20260102_030405_2", utc))
        assertNull(SessionNaming.parseStartMs("garbage", utc))
        assertNull(SessionNaming.parseStartMs("20261302_030405", utc))
    }

    @Test
    fun metaJsonRoundTrip() {
        val m = linkedMapOf("startedAtMs" to "1767323045000", "config" to "{\"a\":\"b\"}\nline2\t\"q\"", "名" to "值\\")
        assertEquals(m, MetaJson.decode(MetaJson.encode(m)))
        assertEquals(emptyMap(), MetaJson.decode("{}"))
    }

    @Test
    fun metaJsonToleratesNumbersAndRejectsCorruption() {
        assertEquals(mapOf("repCount" to "12", "ok" to "true"), MetaJson.decode("{\"repCount\": 12, \"ok\":true, \"x\":null}"))
        assertNull(MetaJson.decode("{\"a\": \"unterminated"))
        assertNull(MetaJson.decode(""))
        assertNull(MetaJson.decode("{\"a\": {\"nested\": 1}}"))
        assertNull(MetaJson.decode("{\"a\": 1"))
    }

    @Test
    fun zipEntryNames() {
        assertEquals("s1/imu.csv", StorePaths.zipEntryName("s1", "imu.csv"))
        assertEquals("s1/sub/x.txt", StorePaths.zipEntryName("s1", "sub\\x.txt"))
    }

    @Test
    fun directChildGuard() {
        val root = Files.createTempDirectory("sessions-root").toFile()
        try {
            val child = File(root, "20260101_000000").also { it.mkdirs() }
            assertTrue(StorePaths.isDirectChild(root, child))
            assertFalse(StorePaths.isDirectChild(root, root))
            assertFalse(StorePaths.isDirectChild(root, root.parentFile))
            assertFalse(StorePaths.isDirectChild(root, File(child, "deeper")))
            assertFalse(StorePaths.isDirectChild(root, File(root, "../elsewhere")))
        } finally {
            root.deleteRecursively()
        }
    }
}
