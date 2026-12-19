package com.imu.pullup.task

import com.imu.pullup.RepRow
import com.imu.pullup.UiState
import com.imu.pullup.core.AlertType
import com.imu.pullup.core.ImuSample
import com.imu.pullup.core.SessionCsv
import com.imu.pullup.feedback.CueSink
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

class FakeCues : CueSink {
    val log = ArrayList<String>()
    override fun alert(type: AlertType) { log += "alert:$type" }
    override fun repCounted(index: Int) { log += "rep:$index" }
    override fun fatigueHigh(index0to100: Int) { log += "fatigue:$index0to100" }
    override fun resetSet() { log += "resetSet" }
    override fun calibrationDone() { log += "calOk" }
    override fun calibrationFailed() { log += "calFail" }
    override fun sensorLost() { log += "sensorLost" }
    override fun sensorBack() { log += "sensorBack" }
    override fun cameraLost() { log += "cameraLost" }
    override fun speak(text: String) { log += "say:$text" }
}

/** In-memory host. [clock] is driven by the test. */
class FakeHost(var csvOut: SessionCsv? = null) : TaskHost {
    override val cues = FakeCues()
    override val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r -> Thread(r).apply { isDaemon = true } }
    override val csv: SessionCsv? get() = csvOut
    override var state: UiState = UiState()
        private set
    var clock = 0L
    val events = ArrayList<Triple<Long, String, String>>()
    val reps = ArrayList<RepRow>()
    val meta = LinkedHashMap<String, String>()

    override fun update(transform: (UiState) -> UiState) { state = transform(state) }
    override fun nowNanos() = clock
    override fun nowMillis() = clock / 1_000_000
    override fun writeEvent(tNanos: Long, type: String, detail: String) { events += Triple(tNanos, type, detail) }
    override fun writeRep(row: RepRow) { reps += row }
    override fun updateMeta(vararg pairs: Pair<String, String>) { for ((k, v) in pairs) meta[k] = v }
}

fun imu(t: Long, ax: Float = 0f, az: Float = 1f) =
    ImuSample(t, floatArrayOf(ax, 0f, az), floatArrayOf(0f, 0f, 0f), floatArrayOf(0f, 0f, 0f))
