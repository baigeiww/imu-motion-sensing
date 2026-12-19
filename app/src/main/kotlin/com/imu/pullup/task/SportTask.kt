package com.imu.pullup.task

import com.imu.pullup.RepRow
import com.imu.pullup.UiState
import com.imu.pullup.camera.PoseFrame
import com.imu.pullup.core.Config
import com.imu.pullup.core.ImuSample
import com.imu.pullup.core.SessionCsv
import com.imu.pullup.feedback.CueSink
import java.io.File
import java.util.concurrent.ScheduledExecutorService

/**
 * Static description of a sport/task, shown on the "选运动" screen and written to meta.json.
 * [implemented] = false marks a stub: the task only records data and says so in the UI.
 */
data class TaskInfo(
    val id: String,
    val displayName: String,
    val description: String,
    val needsImu: Boolean,
    val needsCamera: Boolean,
    val implemented: Boolean,
    /** Short badge text on the card, e.g. "可用" or "未实现". */
    val statusLabel: String,
    val supportsDemo: Boolean = false,
    val supportsReplay: Boolean = false,
    /** What the Start button is called on this task's screen. */
    val startLabel: String = "开始",
    /** Extra meta.json keys written at session start (e.g. where the sensor is mounted). */
    val defaultMeta: Map<String, String> = emptyMap(),
    /** False = no live skeleton inference: the camera only previews and records video (data collection). */
    val usesPose: Boolean = true,
    /** Video frame rate to request; 0 = device default (what pull-up has always used). */
    val captureFps: Int = 0,
)

/** Facts the base layer hands the task when a session begins. */
data class SessionParams(
    /** Built from the MEASURED sensor rate (AGENTS.md section 4). */
    val config: Config,
    /** True when IMU bytes were arriving right before the start. */
    val imuLive: Boolean,
)

/** What a task reports when the session ends. The base layer writes it into meta.json. */
data class TaskSummary(
    /** null = this task does not count anything; no `repCount` key is written. */
    val repCount: Int?,
    /** Spoken once at the end, or null. */
    val spokenSummary: String? = null,
    val meta: Map<String, String> = emptyMap(),
)

/**
 * Services the base layer offers a task. Every call from the base layer into a task, and every call a
 * task makes here, happens on the single engine thread ([executor]).
 */
interface TaskHost {
    val cues: CueSink

    /** The engine thread. Tasks may schedule delayed or periodic work on it (demo, hints). */
    val executor: ScheduledExecutorService

    /** imu.csv writer of the running session, or null outside a session. Pull-up writes its vision/time rows here. */
    val csv: SessionCsv?

    /** Latest published UI state (read-only snapshot). */
    val state: UiState

    /** Publish a new UI state derived from the current one. */
    fun update(transform: (UiState) -> UiState)

    /** The one clock: SystemClock.elapsedRealtimeNanos() on the phone. */
    fun nowNanos(): Long

    /** SystemClock.elapsedRealtime() on the phone; only for UI banner timing. */
    fun nowMillis(): Long

    /** No-ops outside a session. */
    fun writeEvent(tNanos: Long, type: String, detail: String)
    fun writeRep(row: RepRow)
    fun updateMeta(vararg pairs: Pair<String, String>)
}

/**
 * A pluggable sport backend. The base layer owns BLE (100 Hz), camera, pose model choice and smoothing,
 * storage, export and history; a task only interprets the streams.
 *
 * A new instance is created for every session (see [TaskRegistry.create]), so a task may keep state in fields.
 * Single-threaded: all methods are called on the engine thread.
 */
interface SportTask {
    val info: TaskInfo

    /** Session starts. Publish the initial phase/message through [host]. */
    fun begin(host: TaskHost, params: SessionParams)

    /** One valid IMU sample (the base layer has already written it to imu.csv). */
    fun onImu(sample: ImuSample)

    /** One valid sample from an ADDITIONAL sensor (slot s2..s4); already stored in imu_<slot>.csv. Default: ignored. */
    fun onExtraImu(slot: String, sample: ImuSample) {}

    /** One pose frame, already smoothed and confidence-normalised (raw keypoints are saved by the base layer). */
    fun onPose(frame: PoseFrame)

    /** Called about every 200 ms while the session runs. */
    fun onTick(nowNanos: Long)

    /** Session ends: flush, and return what to store. Must not throw. */
    fun end(): TaskSummary

    // ---- optional capabilities -------------------------------------------------------------

    /** Replay a stored session folder through this task. Blocking; runs on the engine thread. */
    fun replay(dir: File, host: TaskHost, isCurrent: () -> Boolean) {
        host.update { it.copy(message = "这类记录不支持回放") }
    }

    /** Scripted demo without sensor or person (only if [TaskInfo.supportsDemo]). */
    fun startDemo(host: TaskHost) {
        host.update { it.copy(message = "该运动没有演示模式") }
    }

    fun stopDemo(message: String) {}
}
