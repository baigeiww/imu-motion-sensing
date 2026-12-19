package com.imu.pullup.task

import com.imu.pullup.Phase
import com.imu.pullup.camera.Landmark
import com.imu.pullup.camera.PoseFrame
import com.imu.pullup.core.Config
import com.imu.pullup.store.MetaJson
import com.imu.pullup.store.SessionHandle
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class RecordOnlyTaskTest {
    private fun session(task: RecordOnlyTask, label: String, notes: String, imuLive: Boolean): Triple<File, SessionRun, FakeHost> {
        val dir = Files.createTempDirectory("free").toFile()
        val run = SessionRun(SessionHandle(dir), task, label, notes)
        val host = FakeHost(run.csv)
        task.begin(host, SessionParams(Config(outputHz = 100.0), imuLive))
        return Triple(dir, run, host)
    }

    @Test
    fun freeRecordStartsRecordingAtOnceWithoutCalibration() {
        val (_, run, host) = session(RecordOnlyTask(RecordOnlyTask.FREE_INFO), "", "", imuLive = false)
        assertEquals(Phase.ACTIVE, host.state.phase)
        assertNull(host.state.calibrationOk)
        assertNull(host.state.message) // free record does not need a sensor
        run.handle.close()
    }

    @Test
    fun stubTaskWarnsWhenThereIsNoSensor() {
        val (_, run, host) = session(RecordOnlyTask(RecordOnlyTask.SQUAT_INFO), "", "", imuLive = false)
        assertTrue(host.state.message!!.contains("仅录制视频"))
        run.handle.close()
    }

    @Test
    fun freeRecordWritesImuPoseAndMetaWithLabelAndNotes() {
        val task = RecordOnlyTask(RecordOnlyTask.FREE_INFO)
        val (dir, run, host) = session(task, "划船_正面", "第二次,光线暗", imuLive = true)
        for (i in 0 until 200) run.onImu(imu(i * 10_000_000L))
        val f = PoseFrame(1_000, mapOf("nose" to Landmark(0.4f, 0.3f, 0.8f)), 7)
        repeat(3) { run.onPose(f, f) }
        run.onTick(2_000_000_000L)
        run.setLabel("划船_侧面", "改了备注")
        host.writeEvent(5L, "x", "y")
        val summary = run.finish(durationSec = 2, extraMeta = mapOf("poseBackendEnd" to "ML Kit"))!!
        run.handle.close()

        assertNull(summary.repCount)
        val m = MetaJson.decode(File(dir, "meta.json").readText())!!
        assertEquals("free", m["taskId"]); assertEquals("自由录制", m["taskName"])
        assertEquals("划船_侧面", m["label"]); assertEquals("改了备注", m["notes"])
        assertFalse(m.containsKey("repCount"))
        assertEquals("200", m["imuRows"]); assertEquals("3", m["poseRows"]); assertEquals("200", m["imuSamplesSeen"])
        assertEquals("ML Kit", m["poseBackendEnd"]); assertEquals("2", m["durationSec"])
        val imuLines = File(dir, "imu.csv").readLines()
        assertEquals(201, imuLines.size)
        assertTrue(imuLines[1].startsWith("imu,0,")) // same row format the offline tools read
        assertEquals(4, File(dir, "pose.csv").readLines().size)
    }

    @Test
    fun qualityStatsAndMarksAreStored() {
        val (dir, run, host) = session(RecordOnlyTask(RecordOnlyTask.TABLETENNIS_INFO), "", "", imuLive = true)
        run.onImu(imu(0L, ax = 3f)); run.onImu(imu(10_000_000L, ax = -15.5f)); run.onImu(imu(100_000_000L))
        assertEquals(1, run.mark(50L, "同步敲击")); assertEquals(2, run.mark(60L, ""))
        run.finish(1); run.handle.close()
        val m = MetaJson.decode(File(dir, "meta.json").readText())!!
        assertEquals("15.5", m["imuMaxAbsAccG"]); assertEquals("90", m["imuMaxGapMs"]); assertEquals("1", m["imuGapsOver30ms"])
        assertEquals("2", m["marks"]); assertEquals("tabletennis", m["taskId"])
        assertTrue(host.meta["sensorMount"]!!.contains("球拍柄")) // the real host forwards this to meta.json
        val ev = File(dir, "events.csv").readText()
        assertTrue(ev.contains("mark,#1 同步敲击") && ev.contains("mark,#2"))
    }

    @Test
    fun extraSensorGetsItsOwnCsvAndQualityStatsWithoutTouchingImuCsv() {
        val (dir, run, _) = session(RecordOnlyTask(RecordOnlyTask.TABLETENNIS_INFO), "", "", imuLive = true)
        run.onImu(imu(0L)); run.onImu(imu(10_000_000L))
        assertTrue(run.onExtraImu("s2", imu(5_000_000L, ax = 9f)))
        assertTrue(run.onExtraImu("s2", imu(95_000_000L)))
        assertFalse(run.onExtraImu("s1", imu(1L)))   // the primary slot never goes through the extra path
        run.finish(1); run.handle.close()
        val m = MetaJson.decode(File(dir, "meta.json").readText())!!
        assertEquals("2", m["imuRows"]); assertEquals("2", m["s2_imuRows"])
        assertEquals("9.0", m["s2_imuMaxAbsAccG"]); assertEquals("90", m["s2_imuMaxGapMs"]); assertEquals("1", m["s2_imuGapsOver30ms"])
        assertEquals(3, File(dir, "imu.csv").readLines().size)     // header + 2, untouched by the extra sensor
        assertEquals(3, File(dir, "imu_s2.csv").readLines().size)
    }

    @Test
    fun rawCallbackLogKeepsEveryNotificationBeforeParsing() {
        val (dir, run, _) = session(RecordOnlyTask(RecordOnlyTask.FREE_INFO), "", "", true)
        run.onRaw("s1", 1_000L, byteArrayOf(0x55, 0x61, 0x7f))
        run.onRaw("s1", 2_000L, byteArrayOf(0x01, 0x02))
        run.onRaw("s2", 3_000L, byteArrayOf(0x0a))
        run.finish(1); run.handle.close()
        val s1 = File(dir, "raw_s1.csv").readLines()
        assertEquals("cbId,tNanos,nBytes,hex", s1[0])
        assertEquals("0,1000,3,55617f", s1[1])
        assertEquals("1,2000,2,0102", s1[2])
        assertEquals("0,3000,1,0a", File(dir, "raw_s2.csv").readLines()[1])
        assertTrue(File(dir, "meta.json").readText().contains("raw_s1_callbacks"))
    }
}
