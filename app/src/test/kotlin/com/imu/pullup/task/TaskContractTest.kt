package com.imu.pullup.task

import com.imu.pullup.Phase
import com.imu.pullup.camera.Landmark
import com.imu.pullup.camera.PoseFrame
import com.imu.pullup.core.ImuSample
import com.imu.pullup.store.MetaJson
import com.imu.pullup.store.SessionHandle
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** A trivial backend that counts one "rep" per 10 IMU samples, to prove the plug-in contract. */
private class FakeTask : SportTask {
    override val info = TaskInfo("fake", "假运动", "测试用", false, false, true, "可用")
    val calls = ArrayList<String>()
    private var host: TaskHost? = null
    private var n = 0
    override fun begin(host: TaskHost, params: SessionParams) {
        this.host = host; calls += "begin"
        host.update { it.copy(phase = Phase.ACTIVE) }
        host.updateMeta("fakeKey" to "fakeValue")
    }
    override fun onImu(sample: ImuSample) { calls += "imu"; n++ }
    override fun onPose(frame: PoseFrame) { calls += "pose" }
    override fun onTick(nowNanos: Long) { calls += "tick"; host?.writeEvent(nowNanos, "tick", "n=$n") }
    override fun end(): TaskSummary { calls += "end"; return TaskSummary(repCount = n / 10, spokenSummary = "完", meta = mapOf("n" to n.toString())) }
}

class TaskContractTest {
    private fun tmp(): File = Files.createTempDirectory("sess").toFile()
    private fun meta(dir: File) = MetaJson.decode(File(dir, "meta.json").readText())!!
    private fun frame(t: Long) = PoseFrame(t, mapOf("nose" to Landmark(0.5f, 0.2f, 0.9f)), 5)

    @Test
    fun baseLayerWritesSharedFilesAndTaskSummaryGoesToMeta() {
        val dir = tmp()
        val h = SessionHandle(dir)
        val task = FakeTask()
        val run = SessionRun(h, task, label = "测试", notes = "n1")
        val host = FakeHost(run.csv)
        task.begin(host, SessionParams(com.imu.pullup.core.Config(outputHz = 100.0), imuLive = true))
        for (i in 0 until 25) assertTrue(run.onImu(imu(i * 10_000_000L)))
        run.onPose(frame(5), frame(5))
        run.onTick(300_000_000L)
        val summary = run.finish(durationSec = 3)!!
        h.close()

        assertEquals(listOf("begin") + List(25) { "imu" } + listOf("pose", "tick", "end"), task.calls)
        assertEquals(2, summary.repCount)
        val m = meta(dir)
        assertEquals("fake", m["taskId"]); assertEquals("假运动", m["taskName"])
        assertEquals("测试", m["label"]); assertEquals("n1", m["notes"])
        assertEquals("2", m["repCount"]); assertEquals("3", m["durationSec"]); assertEquals("25", m["n"])
        assertEquals("25", m["imuRows"]); assertEquals("1", m["poseRows"])
        assertEquals("fakeValue", host.meta["fakeKey"])
        val imuLines = File(dir, "imu.csv").readLines()
        assertTrue(imuLines.first().startsWith("type,tNanos")); assertEquals(26, imuLines.size)
        assertEquals(2, File(dir, "pose.csv").readLines().size) // header + 1 raw frame
    }

    @Test
    fun invalidSamplesAreSkippedAndFinishIsIdempotent() {
        val dir = tmp()
        val h = SessionHandle(dir)
        val task = FakeTask()
        val run = SessionRun(h, task)
        assertFalse(run.onImu(ImuSample(1, floatArrayOf(Float.NaN, 0f, 1f), floatArrayOf(0f, 0f, 0f), floatArrayOf(0f, 0f, 0f))))
        assertTrue(run.onImu(imu(2)))
        assertTrue(run.finish(1) != null)
        assertNull(run.finish(1))
        assertFalse(run.onImu(imu(3))) // nothing after the end
        h.close()
        assertEquals(1, task.calls.count { it == "imu" })
    }

    @Test
    fun taskThatThrowsInEndDoesNotLoseTheSession() {
        val dir = tmp()
        val h = SessionHandle(dir)
        val bad = object : SportTask by FakeTask() {
            override fun end(): TaskSummary = throw IllegalStateException("boom")
        }
        val run = SessionRun(h, bad)
        val s = run.finish(7)!!
        h.close()
        assertNull(s.repCount)
        assertEquals("7", meta(dir)["durationSec"])
        assertTrue(File(dir, "events.csv").readText().contains("boom"))
    }
}
