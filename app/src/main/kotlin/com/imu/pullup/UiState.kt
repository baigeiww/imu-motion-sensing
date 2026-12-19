package com.imu.pullup

import com.imu.pullup.ble.BleDevice
import com.imu.pullup.ble.LinkState
import com.imu.pullup.camera.Framing
import com.imu.pullup.camera.PoseFrame
import java.io.File

/** What the user is doing right now. Owned by [SessionController]; the UI only reads it. */
enum class PoseChoice { MLKIT, RTMPOSE, MAC }

enum class Phase {
    /** Nothing running. Sensor and camera may be connected. */
    IDLE,

    /** Waiting for the user to hang still for ~2 s so the engine can calibrate. */
    CALIBRATING,

    /** Calibrated; waiting for the first repetition. */
    READY,

    /** Repetitions are being counted. */
    ACTIVE,

    /** Between sets (rest gap detected). Counts reset on the next rep. */
    RESTING,

    /** A recorded session is being replayed offline (no live sensor). */
    REPLAY,
}

/** One additional sensor on this phone (slots s2..s4); the primary sensor keeps using the older fields. */
data class SensorStatus(
    val slot: String,
    val role: String = "持拍手腕",
    val link: LinkState = LinkState.IDLE,
    val address: String = "",
    val hz: Float = 0f,
)

/** One counted repetition, already formatted for display. */
data class RepRow(
    val index: Int,
    val concentricSec: Double,
    val eccentricSec: Double,
    val velocityMps: Double,
    val romCm: Int,
    /** "IMU+视觉", "仅IMU" or "仅视觉". */
    val sourceLabel: String,
    /** Chinese labels of alerts raised on this rep, e.g. "身体晃动". Empty when clean. */
    val alerts: List<String>,
    /** 0..1 */
    val confidence: Float,
)

/** Everything the screens need. Immutable snapshot, published through a StateFlow. */
data class UiState(
    // --- links ---
    val link: LinkState = LinkState.IDLE,
    val linkDetail: String? = null,
    val devicesNearby: List<BleDevice> = emptyList(),
    val imuActive: Boolean = false,
    val visionActive: Boolean = false,
    val imuRateHz: Float = 0f,
    /** Live link quality (5 s window) and auto-detected taps, shown while the recording screen is up. */
    val qualityText: String = "",
    val tapText: String = "",
    val cameraFps: Float = 0f,
    val cameraError: String? = null,
    val poseBackend: String = "",
    val poseDebug: String = "",
    /** False for record-only tasks: no live skeleton, the camera just previews and records. */
    val poseEnabled: Boolean = true,
    val cameraRunning: Boolean = false,
    /** Requested video rate, e.g. "60 fps" or "默认"; empty when the task does not ask for one. */
    val videoFpsText: String = "",
    val smoothingEnabled: Boolean = true,
    val poseChoice: PoseChoice = PoseChoice.MLKIT,
    val framing: Framing = Framing.NO_PERSON,

    // --- task (which sport is selected; see task/TaskRegistry) ---
    val taskId: String = "pullup",
    /** False until the user has picked a sport once: the app then opens on the "选运动" screen. */
    val taskChosen: Boolean = false,
    /** Free text the user types before/while recording; saved into meta.json as `label` and `notes`. */
    val sessionLabel: String = "",
    val sessionNotes: String = "",

    // --- sensors on this phone / camera role ---
    /** This phone only films (e.g. the second camera): no sensor hints or warnings. */
    val cameraOnly: Boolean = false,
    /** Tape-measured camera placement (height, distance to the table, baseline to the other phone); saved in meta.json. */
    val camGeometry: String = "",
    val primaryRole: String = "球拍柄",
    /** 100 or 200; applies to data-collection tasks only (pull-up always keeps its 100 Hz flow). */
    val sensorRateHz: Int = 100,
    val sensors: List<SensorStatus> = listOf(SensorStatus("s2")),
    val extraNearby: List<BleDevice> = emptyList(),
    val discovering: Boolean = false,

    // --- two-phone link (peer/PeerLink): same Wi-Fi/hotspot, TCP, NTP-style clock offset ---
    /** "" = off, otherwise "HOST" or "CLIENT". */
    val peerRole: String = "",
    val peerState: com.imu.pullup.peer.PeerState = com.imu.pullup.peer.PeerState.OFF,
    val peerDetail: String = "",
    /** host clock minus this phone's clock, milliseconds; null until the first exchange (CLIENT only). */
    val peerOffsetMs: Float? = null,
    val peerRttMs: Float? = null,
    val localIps: List<String> = emptyList(),

    // --- session ---
    val phase: Phase = Phase.IDLE,
    /** null = not decided yet, true = ok, false = failed (user must hang still and retry). */
    val calibrationOk: Boolean? = null,
    val recording: Boolean = false,
    val sessionName: String? = null,
    val elapsedSec: Int = 0,

    // --- results ---
    val repCount: Int = 0,
    val reps: List<RepRow> = emptyList(),
    /** 0..100, relative speed-loss heuristic. */
    val fatigue: Int = 0,
    val fatigueHistory: List<Int> = emptyList(),
    val velocityLossPct: Int = 0,
    /** 0..1. Zero while the baseline reps are still being collected. */
    val fatigueConfidence: Float = 0f,
    /** Most recent alert text and when it was raised (elapsedRealtime ms), for a toast-like banner. */
    val lastAlertText: String? = null,
    val lastAlertAtMs: Long = 0L,

    // --- misc ---
    val latestPose: PoseFrame? = null,
    val voiceEnabled: Boolean = true,
    val speakCount: Boolean = true,
    val showCamera: Boolean = true,
    /** One-shot human readable problem or hint, e.g. "蓝牙已关闭". */
    val message: String? = null,
)

/** Results and banners of the previous run are cleared when a new session starts. */
fun UiState.clearResults(): UiState = copy(
    repCount = 0, reps = emptyList(), fatigue = 0, fatigueHistory = emptyList(),
    velocityLossPct = 0, fatigueConfidence = 0f, lastAlertText = null,
)

/** One saved session on disk, for the history list. */
data class SessionSummary(
    val name: String,
    val dir: File,
    val startedAtMs: Long,
    val durationSec: Int?,
    val repCount: Int?,
    val poseBackend: String? = null,
    val hasVideo: Boolean,
    val hasImu: Boolean,
    /** From meta.json `taskId`; sessions recorded before multi-sport have none and count as pull-ups. */
    val taskId: String = "pullup",
    val label: String = "",
)

/** Everything the UI may ask the controller to do. Implemented by [SessionController]. */
interface UiActions {
    /** Ask the BLE client to scan/connect (uses the saved sensor if any). */
    fun connectSensor()
    fun connectTo(address: String)
    fun disconnectSensor()

    /** Choose the sport/task (persisted). Ignored while a session is running. */
    fun selectTask(id: String)

    fun setCameraOnly(on: Boolean)
    fun setCamGeometry(text: String)

    /** Where each sensor sits (球拍柄/持拍手腕/腰部/其他); written to meta.json as sensor_<slot>_role. */
    fun setPrimaryRole(role: String)
    fun setSensorRole(slot: String, role: String)

    /** 100 or 200 Hz for data-collection tasks (measured rate is always shown and stored). */
    fun setSensorRate(hz: Int)

    /** Second (third..) sensor on THIS phone: scan only, then connect the one picked. */
    fun scanExtraSensors()
    fun stopScanExtraSensors()
    fun connectExtra(slot: String, address: String)
    fun disconnectExtra(slot: String)

    /** Two-phone link. HOST listens (shows its IP), CLIENT joins by IP; both phones must be on the same Wi-Fi/hotspot. */
    fun peerHost()
    fun peerJoin(hostIp: String)
    fun peerLeave()

    /** HOST: both phones start recording together (~2 s countdown). Without a peer it just starts here. */
    fun syncStart()

    /** Either phone: stop here and on the peer. */
    fun syncStop()

    /** Drop a timestamped marker (events.csv, type "mark") into the running session; used for sync taps and stroke labels. */
    fun markEvent(text: String)

    /** Label and notes for the next/current session; written to meta.json (live sessions update it at once). */
    fun setSessionNotes(label: String, notes: String)

    /** Begin a live session with the selected task: start recording; the task decides what happens next. */
    fun startSession()

    /** End the live session, flush pending reps, close files. */
    fun stopSession()

    /** Discard the failed calibration window and ask the user to hang again. */
    fun retryCalibration()

    /** Play a scripted fake session (no sensor, no person) through the real engine, voice and UI. */
    fun startDemo()

    fun setVoiceEnabled(enabled: Boolean)
    /** Count reps aloud. */
    fun setSpeakCount(enabled: Boolean)
    fun setShowCamera(show: Boolean)

    /** Pose smoothing on/off (display and engine); raw keypoints are always what is saved. */
    fun setSmoothing(enabled: Boolean)

    /** Which pose model runs: ML Kit (original), RTMPose on the phone, or the bigger model on the Mac. */
    fun setPoseChoice(choice: PoseChoice)

    /** Re-read the sessions folder; result arrives through [SessionController.sessions]. */
    fun refreshSessions()

    /** Replay a saved session through the engine; UiState.phase becomes REPLAY. */
    fun replay(session: SessionSummary)
    fun stopReplay()

    /** Zip the session folder and return a file to share (via FileProvider). Runs off the main thread. */
    fun exportSession(session: SessionSummary, onReady: (File) -> Unit)

    fun deleteSession(session: SessionSummary)
}
