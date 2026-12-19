package com.imu.pullup

/*
 * THREADING MODEL
 * ---------------
 * The core engine and parser are single-threaded. Every touch of them (BLE bytes, pose frames,
 * the 200 ms timer, start/stop, replay) is queued onto ONE executor, [engineExec]. The UI reads
 * an immutable [UiState] published through a StateFlow, which is safe from any thread.
 * Camera and BLE callbacks arrive on their own threads and only post work to [engineExec].
 * Camera calls (bind, record) must run on the main thread, so they are posted to [main].
 * One clock everywhere: SystemClock.elapsedRealtimeNanos().
 */

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.LifecycleOwner
import com.imu.pullup.ble.BleDevice
import com.imu.pullup.ble.SensorProfile
import com.imu.pullup.ble.SensorSlots
import com.imu.pullup.ble.LinkState
import com.imu.pullup.ble.WitBleClient
import com.imu.pullup.camera.CameraConfig
import com.imu.pullup.camera.CameraHealth
import com.imu.pullup.camera.Framing
import com.imu.pullup.camera.PoseCameraController
import com.imu.pullup.camera.PoseFrame
import com.imu.pullup.camera.PoseSmoother
import com.imu.pullup.camera.SmootherConfig
import com.imu.pullup.camera.checkFraming
import com.imu.pullup.core.Config
import com.imu.pullup.core.SessionCsv
import com.imu.pullup.core.WitParser
import com.imu.pullup.feedback.CueSink
import com.imu.pullup.feedback.Feedback
import com.imu.pullup.store.SessionHandle
import com.imu.pullup.store.SessionStore
import com.imu.pullup.peer.PeerLink
import com.imu.pullup.peer.PeerMsg
import com.imu.pullup.peer.PeerRole
import com.imu.pullup.peer.PeerState
import com.imu.pullup.peer.localIpv4Addresses
import com.imu.pullup.task.SessionParams
import com.imu.pullup.task.SessionRun
import com.imu.pullup.task.SharedPrefsStore
import com.imu.pullup.task.SportTask
import com.imu.pullup.task.TaskHost
import com.imu.pullup.task.TaskRegistry
import com.imu.pullup.task.TaskSelection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class SessionController(context: Context) : UiActions {

    private val app: Context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    private val engineExec: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "engine").apply { isDaemon = true } }
    private val ioExec = Executors.newSingleThreadExecutor { r -> Thread(r, "session-io").apply { isDaemon = true } }

    private val selection = TaskSelection(SharedPrefsStore(context))
    private val _state = MutableStateFlow(UiState(taskId = selection.current(), taskChosen = selection.saved() != null))
    val state: StateFlow<UiState> = _state

    private val _sessions = MutableStateFlow<List<SessionSummary>>(emptyList())
    val sessions: StateFlow<List<SessionSummary>> = _sessions

    private val store = SessionStore(app)
    private val feedback = Feedback(app)
    private var ble: WitBleClient? = null

    /** Created by [attach]; the Compose preview binds to it. */
    var camera: PoseCameraController? = null
        private set

    // ---- engine-thread-only state -------------------------------------------------------
    private var config = Config(outputHz = DEFAULT_RATE_HZ)
    private var parser = WitParser(config)
    private var run: SessionRun? = null
    private var handle: SessionHandle? = null
    /** Handle of the newest session, kept after close: late video callbacks still write their results to its meta.json. */
    private var lastHandle: SessionHandle? = null
    private val quality = HashMap<String, com.imu.pullup.ble.LinkQuality>()

    private fun qualityText(now: Long): String =
        quality.entries.sortedBy { it.key }.joinToString("  ") { (slot, q) ->
            val hz = q.rateHz(now)
            if (hz <= 0f) "$slot 无数据" else String.format(java.util.Locale.US, "%s %.0f Hz 最大间隔 %d ms", slot, hz, q.maxGapMs())
        }
    private fun phoneBatteryPct(): Int = try {
        (app.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager)
            .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
    } catch (_: Throwable) { -1 }

    private fun freeStorageMb(): Long = try {
        val dir = app.getExternalFilesDir(null) ?: app.filesDir
        android.os.StatFs(dir.absolutePath).availableBytes / (1024 * 1024)
    } catch (_: Throwable) { -1L }

    private fun appVersionText(): String = try {
        val pi = app.packageManager.getPackageInfo(app.packageName, 0)
        "${pi.versionName} (${pi.lastUpdateTime})"
    } catch (_: Throwable) { "unknown" }
    private val recentHandles = ArrayList<SessionHandle>()

    /** A late video callback must land in ITS session folder, not in whichever session started last. */
    private fun handleForVideo(file: File?): SessionHandle? =
        (if (file != null) recentHandles.lastOrNull { it.videoFile.absolutePath == file.absolutePath } else null) ?: lastHandle
    private var sessionActive = false
    private var sessionStartNanos = 0L
    private var lastImuNanos = 0L
    private var lastPoseNanos = 0L
    private var sensorWasConnected = false
    private var cameraWasRunning = false
    private var replayGeneration = 0
    private var demoTask: SportTask? = null

    // additional sensors on this phone (slots s2..s4); each has its own client, parser and rate meter
    private val extraClients = HashMap<String, WitBleClient>()
    private val extraParsers = HashMap<String, WitParser>()
    private val extraMeters = HashMap<String, RateMeter>()
    private var discovery: WitBleClient? = null
    private var primaryAddress = ""
    private var cameraInfo: Map<String, String> = emptyMap()

    // two-phone link (engine thread only, except the link's own threads which only post here)
    private var peer: PeerLink? = null
    private var peerRole: PeerRole? = null
    private var groupId: String? = null
    private var peerStartLateMs: Long = 0L
    private val rateMeter = RateMeter()

    init {
        engineExec.scheduleWithFixedDelay({ safe("tick") { tick() } }, 200, 200, TimeUnit.MILLISECONDS)
        refreshSessions()
    }

    /** What tasks see of the base layer. All calls arrive on the engine thread. */
    private val taskHost = object : TaskHost {
        override val cues: CueSink get() = feedback
        override val executor: ScheduledExecutorService get() = engineExec
        override val csv: SessionCsv? get() = run?.csv
        override val state: UiState get() = _state.value
        override fun update(transform: (UiState) -> UiState) { _state.update(transform) }
        override fun nowNanos(): Long = SystemClock.elapsedRealtimeNanos()
        override fun nowMillis(): Long = SystemClock.elapsedRealtime()
        override fun writeEvent(tNanos: Long, type: String, detail: String) { handle?.writeEvent(tNanos, type, detail) }
        override fun writeRep(row: RepRow) { handle?.writeRep(row) }
        override fun updateMeta(vararg pairs: Pair<String, String>) { handle?.updateMeta(*pairs) }
    }

    // =====================================================================
    // Wiring from the Activity
    // =====================================================================

    /** Create the camera controller tied to the Activity lifecycle. Call once from onCreate. */
    fun attach(owner: LifecycleOwner) {
        if (camera == null) camera = PoseCameraController(app, owner, cameraListener)
        applyCaptureMode()
    }

    /** Called when all permissions are granted: start looking for the sensor. */
    fun onPermissionsGranted() {
        if (ble == null) ble = WitBleClient(app, bleListener, profile = currentProfile())
        ble?.start()
    }

    fun release() {
        extraClients.values.forEach { it.release() }
        discovery?.release()
        peer?.close()
        ble?.release()
        camera?.release()
        feedback.release()
        engineExec.execute { safe("close") { closeSession() } }
        engineExec.shutdown()
        ioExec.shutdown()
    }

    // =====================================================================
    // BLE
    // =====================================================================

    private val bleListener = object : WitBleClient.Listener {
        override fun onState(state: LinkState, detail: String?) {
            _state.update { it.copy(link = state, linkDetail = detail, message = messageFor(state, it.message)) }
            engineExec.execute {
                safe("bleState") {
                    when (state) {
                        LinkState.CONNECTED -> {
                            primaryAddress = detail.orEmpty()
                            parser = WitParser(config) // fresh parser after every (re)connection
                            if (sessionActive && sensorWasConnected) feedback.sensorBack()
                            sensorWasConnected = true
                        }
                        LinkState.RECONNECTING, LinkState.NOT_FOUND, LinkState.ERROR,
                        LinkState.BLUETOOTH_OFF, LinkState.NEED_PERMISSION -> {
                            if (sessionActive && sensorWasConnected) {
                                feedback.sensorLost()
                                handle?.writeEvent(SystemClock.elapsedRealtimeNanos(), "sensor_lost", state.name)
                            }
                            sensorWasConnected = false
                        }
                        else -> Unit
                    }
                }
            }
        }

        override fun onBytes(data: ByteArray, tNanos: Long) {
            engineExec.execute { safe("bytes") { handleBytes(data, tNanos) } }
        }

        override fun onDevicesFound(devices: List<BleDevice>) {
            _state.update { it.copy(devicesNearby = devices) }
        }

        override fun onRateInfo(measuredHz: Float, persisted: Boolean, ok: Boolean, note: String) {
            _state.update { it.copy(imuRateHz = measuredHz, message = note) }
            engineExec.execute {
                safe("rateInfo") {
                    handle?.updateMeta("rateNote" to note, "ratePersisted" to persisted.toString())
                }
            }
        }
    }

    private fun messageFor(state: LinkState, old: String?): String? = when (state) {
        LinkState.BLUETOOTH_OFF -> "蓝牙已关闭,请打开蓝牙"
        LinkState.NEED_PERMISSION -> "缺少蓝牙权限"
        LinkState.NOT_FOUND -> "没找到传感器,请按一下传感器按键唤醒后重试"
        else -> old
    }

    private fun handleBytes(data: ByteArray, tNanos: Long) {
        quality.getOrPut(com.imu.pullup.ble.SensorSlots.PRIMARY) { com.imu.pullup.ble.LinkQuality() }.add(tNanos, data.size / 20)
        if (sessionActive) run?.onRaw(com.imu.pullup.ble.SensorSlots.PRIMARY, tNanos, data)
        val samples = parser.feed(data, tNanos)
        for (s in samples) {
            lastImuNanos = s.tNanos
            rateMeter.add(s.tNanos)
            if (sessionActive) run?.onImu(s)
        }
    }

    // =====================================================================
    // Camera
    // =====================================================================

    private val cameraListener = object : PoseCameraController.Listener {
        override fun onPose(frame: PoseFrame) {
            engineExec.execute { safe("pose") { handlePose(frame) } }
        }

        override fun onCamera(health: CameraHealth) {
            _state.update {
                it.copy(
                    cameraFps = health.fps, cameraError = health.error, poseBackend = health.backend, poseDebug = health.debug,
                    cameraRunning = health.running, videoFpsText = health.videoFpsText,
                )
            }
            engineExec.execute {
                safe("camera") {
                    if (sessionActive && cameraWasRunning && !health.running) {
                        feedback.cameraLost()
                        handle?.writeEvent(SystemClock.elapsedRealtimeNanos(), "camera_lost", health.error.orEmpty())
                    }
                    cameraWasRunning = health.running
                }
            }
        }

        override fun onVideoStats(file: File, frames: Long, durationMs: Long, width: Int, height: Int) {
            engineExec.execute {
                safe("videoStats") {
                    val fps = if (frames > 0 && durationMs > 0) frames * 1000.0 / durationMs else -1.0
                    handleForVideo(file)?.updateMeta(
                        "videoFrames" to frames.toString(), "videoDurationMs" to durationMs.toString(),
                        "videoAvgFps" to (if (fps > 0) String.format(java.util.Locale.US, "%.1f", fps) else "unknown"),
                        "videoSize" to "${width}x$height",
                    )
                    if (fps > 0) _state.update { it.copy(message = String.format(java.util.Locale.US, "视频实测 %.1f fps(%d 帧 / %.1f 秒)", fps, frames, durationMs / 1000.0)) }
                }
            }
        }

        override fun onVideoExtra(file: File, rotationDeg: Int, hasAudio: Boolean) {
            engineExec.execute {
                safe("videoExtra") {
                    handleForVideo(file)?.updateMeta("videoRotation" to rotationDeg.toString(), "videoHasAudio" to hasAudio.toString())
                }
            }
        }

        override fun onCameraInfo(info: Map<String, String>) {
            cameraInfo = info
        }

        override fun onRecordingStarted(tNanosAtStart: Long) {
            engineExec.execute { safe("recStart") { handle?.updateMeta("videoStartNanos" to tNanosAtStart.toString()) } }
        }

        override fun onRecordingFinished(file: File, ok: Boolean) {
            engineExec.execute { safe("recDone") { (handleForVideo(file) ?: handle)?.updateMeta("videoOk" to ok.toString()) } }
        }
    }

    // Raw keypoints are saved to disk; display, framing and the engine use the smoothed frame.
    private val poseSmoother = PoseSmoother(SmootherConfig(beta = 3.0))

    private fun handlePose(raw: PoseFrame) {
        lastPoseNanos = raw.tNanos
        val smoothed = if (_state.value.smoothingEnabled) poseSmoother.smooth(raw) else raw
        val frame = normalizeConfidence(smoothed, _state.value.poseBackend)
        val framing = checkFraming(frame)
        _state.update { it.copy(latestPose = frame, framing = framing) }
        if (!sessionActive) return
        run?.onPose(raw, frame)
    }

    /** RTMPose/Mac scores run about half of ML Kit's; scale them so one gate fits all. Raw values stay on disk. */
    private fun normalizeConfidence(f: PoseFrame, backend: String): PoseFrame {
        if (backend.isEmpty() || backend == "ML Kit" || f.landmarks.isEmpty()) return f
        val gain = config.rtmConfidenceGain
        return f.copy(landmarks = f.landmarks.mapValues { (_, l) -> l.copy(confidence = (l.confidence * gain).coerceAtMost(1f)) })
    }

    // =====================================================================
    // Timer
    // =====================================================================

    private fun tick() {
        val now = SystemClock.elapsedRealtimeNanos()
        val imuLive = lastImuNanos != 0L && now - lastImuNanos < ACTIVE_WINDOW_NS
        val visionLive = lastPoseNanos != 0L && now - lastPoseNanos < ACTIVE_WINDOW_NS
        val hz = rateMeter.hz(now)
        val qText = qualityText(now)
        for ((slot, m) in extraMeters) { val h = m.hz(now); updateSensor(slot) { if (h > 0f) it.copy(hz = h) else it } }

        if (!sessionActive) {
            _state.update { it.copy(imuActive = imuLive, visionActive = visionLive, imuRateHz = if (hz > 0f) hz else it.imuRateHz, qualityText = qText, tapText = "") }
            return
        }

        val r = run ?: return
        _state.update {
            it.copy(
                imuActive = imuLive,
                visionActive = visionLive,
                imuRateHz = if (hz > 0f) hz else it.imuRateHz,
                qualityText = qText,
                tapText = r.tapSummary(),
                elapsedSec = ((now - sessionStartNanos) / 1_000_000_000L).toInt(),
            )
        }
        r.onTick(now) // the task refines phase / stream health
    }

    /** Sliding one-second sample counter for the live Hz display. Engine thread only. */
    private class RateMeter {
        private var windowStart = 0L
        private var count = 0
        private var last = 0f
        fun add(tNanos: Long) {
            if (windowStart == 0L) windowStart = tNanos
            count++
            if (tNanos - windowStart >= 1_000_000_000L) {
                last = count * 1e9f / (tNanos - windowStart)
                windowStart = tNanos
                count = 0
            }
        }

        fun hz(now: Long): Float = if (windowStart != 0L && now - windowStart < 3_000_000_000L) last else 0f
    }

    // =====================================================================
    // UiActions
    // =====================================================================

    override fun connectSensor() {
        if (ble == null) ble = WitBleClient(app, bleListener, profile = currentProfile())
        ble?.start()
    }

    override fun connectTo(address: String) {
        ble?.connectTo(address)
    }

    override fun disconnectSensor() {
        ble?.stop()
    }

    override fun selectTask(id: String) {
        if (_state.value.phase != Phase.IDLE) {
            _state.update { it.copy(message = "训练或回放进行中,先停止再切换运动") }
            return
        }
        if (selection.select(id)) {
            _state.update { it.copy(taskId = id, taskChosen = true, message = null) }
            applyCaptureMode()
            applyProfile()
        }
    }

    /** Per task: skeleton inference on/off and the video frame rate. Rebinds the camera if the preview is showing. */
    private fun applyCaptureMode() {
        val info = TaskRegistry.infoOf(_state.value.taskId)
        _state.update { it.copy(poseEnabled = info.usesPose, latestPose = if (info.usesPose) it.latestPose else null) }
        main.post { camera?.configure(info.usesPose, info.captureFps) }
    }

    override fun setSessionNotes(label: String, notes: String) {
        _state.update { it.copy(sessionLabel = label, sessionNotes = notes) }
        engineExec.execute { safe("notes") { run?.setLabel(label, notes) } }
    }

    // =====================================================================
    // Extra sensors on this phone, camera role, placement
    // =====================================================================

    /** Pull-up keeps its original flow; data-collection tasks use the capture profile (rate + opened bandwidth). */
    private fun currentProfile(): SensorProfile {
        val s = _state.value
        return if (TaskRegistry.infoOf(s.taskId).usesPose) SensorProfile.DEFAULT else SensorProfile.capture(s.sensorRateHz)
    }

    private fun applyProfile() {
        val p = currentProfile()
        ble?.setProfile(p)
        extraClients.values.forEach { it.setProfile(p) }
    }

    private fun updateSensor(slot: String, f: (SensorStatus) -> SensorStatus) {
        _state.update { st -> st.copy(sensors = st.sensors.map { if (it.slot == slot) f(it) else it }) }
    }

    private fun extraListener(slot: String) = object : WitBleClient.Listener {
        override fun onState(state: LinkState, detail: String?) {
            updateSensor(slot) { it.copy(link = state, address = if (state == LinkState.CONNECTED) detail.orEmpty() else it.address) }
            if (state == LinkState.CONNECTED) engineExec.execute { safe("extraConnected") { extraParsers[slot] = WitParser(config) } }
            if (state != LinkState.CONNECTED && state != LinkState.CONNECTING && state != LinkState.SCANNING) {
                engineExec.execute {
                    safe("extraLost") {
                        if (sessionActive) handle?.writeEvent(SystemClock.elapsedRealtimeNanos(), "sensor_lost", "$slot ${state.name}")
                    }
                }
            }
        }

        override fun onBytes(data: ByteArray, tNanos: Long) {
            engineExec.execute {
                safe("extraBytes") {
                    val parser = extraParsers.getOrPut(slot) { WitParser(config) }
                    val meter = extraMeters.getOrPut(slot) { RateMeter() }
                    quality.getOrPut(slot) { com.imu.pullup.ble.LinkQuality() }.add(tNanos, data.size / 20)
                    if (sessionActive) run?.onRaw(slot, tNanos, data)
                    for (s in parser.feed(data, tNanos)) {
                        meter.add(s.tNanos)
                        if (sessionActive) run?.onExtraImu(slot, s)
                    }
                }
            }
        }

        override fun onRateInfo(measuredHz: Float, persisted: Boolean, ok: Boolean, note: String) {
            updateSensor(slot) { it.copy(hz = measuredHz) }
            engineExec.execute { safe("extraRate") { handle?.updateMeta("sensor_${slot}_rateNote" to note) } }
        }
    }

    override fun scanExtraSensors() {
        engineExec.execute {
            safe("scanExtra") {
                if (discovery == null) {
                    discovery = WitBleClient(app, object : WitBleClient.Listener {
                        override fun onState(state: LinkState, detail: String?) {}
                        override fun onBytes(data: ByteArray, tNanos: Long) {}
                        override fun onDevicesFound(devices: List<BleDevice>) {
                            val used = extraClients.keys.mapNotNull { k -> _state.value.sensors.firstOrNull { it.slot == k }?.address } + primaryAddress
                            _state.update { it.copy(extraNearby = devices.filter { d -> d.address !in used }) }
                        }
                    }, slot = "scan", discoverOnly = true)
                }
                _state.update { it.copy(discovering = true, extraNearby = emptyList()) }
                discovery?.start()
            }
        }
    }

    override fun stopScanExtraSensors() {
        engineExec.execute { safe("stopScanExtra") { discovery?.stop(); _state.update { it.copy(discovering = false) } } }
    }

    override fun connectExtra(slot: String, address: String) {
        engineExec.execute {
            safe("connectExtra") {
                if (slot !in SensorSlots.EXTRA) return@safe
                discovery?.stop()
                _state.update { it.copy(discovering = false, extraNearby = emptyList()) }
                val c = extraClients.getOrPut(slot) { WitBleClient(app, extraListener(slot), slot = slot, profile = currentProfile()) }
                updateSensor(slot) { it.copy(address = address) }
                c.connectTo(address)
            }
        }
    }

    override fun disconnectExtra(slot: String) {
        engineExec.execute {
            safe("disconnectExtra") {
                extraClients[slot]?.stop()
                updateSensor(slot) { it.copy(link = LinkState.IDLE, hz = 0f) }
            }
        }
    }

    override fun setPrimaryRole(role: String) { _state.update { it.copy(primaryRole = role) } }

    override fun setSensorRole(slot: String, role: String) { updateSensor(slot) { it.copy(role = role) } }

    override fun setSensorRate(hz: Int) {
        _state.update { it.copy(sensorRateHz = if (hz >= 200) 200 else 100) }
        applyProfile()
    }

    override fun setCameraOnly(on: Boolean) { _state.update { it.copy(cameraOnly = on) } }

    override fun setCamGeometry(text: String) { _state.update { it.copy(camGeometry = text) } }

    // =====================================================================
    // Two-phone link
    // =====================================================================

    private val peerListener = object : PeerLink.Listener {
        override fun onState(state: PeerState, detail: String) {
            _state.update { it.copy(peerState = state, peerDetail = detail) }
            engineExec.execute {
                safe("peerState") {
                    if (state == PeerState.LOST && sessionActive) {
                        handle?.writeEvent(SystemClock.elapsedRealtimeNanos(), "peer_lost", detail) // recording continues alone
                    }
                }
            }
        }

        override fun onSync(offsetNanos: Long, rttNanos: Long, exchanges: Int) {
            _state.update { it.copy(peerOffsetMs = offsetNanos / 1e6f, peerRttMs = rttNanos / 1e6f) }
        }

        override fun onMessage(msg: PeerMsg) {
            engineExec.execute { safe("peerMsg") { onPeerMessage(msg) } }
        }
    }

    private fun onPeerMessage(msg: PeerMsg) {
        val link = peer ?: return
        val now = SystemClock.elapsedRealtimeNanos()
        when (msg) {
            is PeerMsg.Start -> {
                groupId = msg.groupId
                if (_state.value.sessionLabel.isBlank()) _state.update { it.copy(sessionLabel = msg.label) }
                val local = link.sync.hostToLocal(msg.hostStartNanos) // null = not synchronised yet: start at once
                val delayNs = if (local == null) 0L else local - now
                peerStartLateMs = if (delayNs < 0) -delayNs / 1_000_000L else 0L
                engineExec.schedule({ safe("peerStart") { startSession() } }, maxOf(delayNs, 0L), TimeUnit.NANOSECONDS)
            }
            is PeerMsg.Stop -> if (msg.groupId == groupId) closeSession()
            is PeerMsg.Mark -> {
                val local = if (peerRole == PeerRole.CLIENT) link.sync.hostToLocal(msg.hostNanos) ?: now else msg.hostNanos
                run?.mark(local, "对端:" + msg.text)
            }
            else -> Unit
        }
    }

    override fun peerHost() = startPeer(PeerRole.HOST, null)

    override fun peerJoin(hostIp: String) = startPeer(PeerRole.CLIENT, hostIp.trim())

    private fun startPeer(role: PeerRole, ip: String?) {
        engineExec.execute {
            safe("peerStart") {
                peer?.close()
                _state.update { it.copy(peerRole = role.name, peerState = PeerState.WAITING, peerOffsetMs = null, peerRttMs = null, localIps = localIpv4Addresses()) }
                peerRole = role
                val link = PeerLink(role, { SystemClock.elapsedRealtimeNanos() }, peerListener)
                peer = link
                if (role == PeerRole.HOST) link.listen() else if (!ip.isNullOrEmpty()) link.connect(ip)
            }
        }
    }

    override fun peerLeave() {
        engineExec.execute {
            safe("peerLeave") {
                peer?.close(); peer = null; peerRole = null; groupId = null
                _state.update { it.copy(peerRole = "", peerState = PeerState.OFF, peerDetail = "", peerOffsetMs = null, peerRttMs = null) }
            }
        }
    }

    override fun syncStart() {
        engineExec.execute {
            safe("syncStart") {
                val link = peer
                if (link == null || peerRole != PeerRole.HOST || _state.value.peerState != PeerState.CONNECTED) {
                    startSession() // no peer: behaves like the normal start button
                    return@safe
                }
                val gid = "g" + System.currentTimeMillis()
                groupId = gid
                peerStartLateMs = 0L
                val t = SystemClock.elapsedRealtimeNanos() + SYNC_START_DELAY_NS // host clock = this phone's clock
                link.send(PeerMsg.Start(t, gid, _state.value.sessionLabel))
                feedback.speak("两秒后同时开始")
                engineExec.schedule({ safe("syncStartLocal") { startSession() } }, SYNC_START_DELAY_NS, TimeUnit.NANOSECONDS)
            }
        }
    }

    override fun syncStop() {
        engineExec.execute {
            safe("syncStop") {
                groupId?.let { peer?.send(PeerMsg.Stop(it)) }
                closeSession()
            }
        }
    }

    override fun markEvent(text: String) {
        engineExec.execute {
            safe("mark") {
                val t = SystemClock.elapsedRealtimeNanos()
                // The peer logs the same moment (converted through the clock offset) so the two marks can be paired.
                if (peerRole != null && _state.value.peerState == PeerState.CONNECTED) {
                    val hostTime = if (peerRole == PeerRole.HOST) t else peer?.sync?.localToHost(t)
                    if (hostTime != null) peer?.send(PeerMsg.Mark(hostTime, text))
                }
                val n = run?.mark(t, text) ?: return@safe
                _state.update { it.copy(message = "已标记 #$n") }
            }
        }
    }

    override fun startSession() {
        engineExec.execute {
            safe("start") {
                if (sessionActive || _state.value.phase == Phase.REPLAY) return@safe
                // Build the config from the REAL rate, never from an assumption.
                val measured = rateMeter.hz(SystemClock.elapsedRealtimeNanos())
                val rate = if (measured > 0f) nearestStandardRate(measured) else DEFAULT_RATE_HZ
                config = Config(outputHz = rate)
                parser = WitParser(config)
                val snap = _state.value
                val task = TaskRegistry.create(snap.taskId)
                val h = store.create()
                handle = h
                lastHandle = h
                recentHandles.add(h)
                while (recentHandles.size > 4) recentHandles.removeAt(0)
                val r = SessionRun(h, task, snap.sessionLabel.trim(), snap.sessionNotes.trim())
                run = r
                sessionStartNanos = SystemClock.elapsedRealtimeNanos()
                sessionActive = true
                h.updateMeta(
                    "startedAtMs" to System.currentTimeMillis().toString(),
                    "configOutputHz" to rate.toString(),
                    "measuredHz" to measured.toString(),
                    "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
                    "appVersion" to appVersionText(),
                    "phoneBatteryPct" to phoneBatteryPct().toString(),
                    "freeStorageMB" to freeStorageMb().toString(),
                    "rawCallbackLog" to "raw_<slot>.csv",
                    "android" to Build.VERSION.SDK_INT.toString(),
                    "clock" to "elapsedRealtimeNanos",
                    "poseBackend" to (if (!snap.poseEnabled) "无(仅录制)" else snap.poseBackend.ifEmpty { "未知" }),
                    "poseRealtime" to snap.poseEnabled.toString(),
                    "cameraOnly" to snap.cameraOnly.toString(),
                    "camGeometry" to snap.camGeometry,
                    "sensorProfile" to "${currentProfile().rateHz}Hz bw=${currentProfile().bandwidthCode ?: "default"}",
                    "sensor_s1_role" to snap.primaryRole,
                    "sensor_s1_address" to primaryAddress,
                    "videoTargetFps" to snap.videoFpsText.ifEmpty { "默认" },
                    "poseChoice" to snap.poseChoice.name,
                    "smoothing" to snap.smoothingEnabled.toString(),
                )
                val imuLive = lastImuNanos != 0L && sessionStartNanos - lastImuNanos < ACTIVE_WINDOW_NS
                _state.update {
                    it.clearResults().copy(
                        recording = true, sessionName = h.dir.name, elapsedSec = 0,
                        calibrationOk = null, message = null,
                    )
                }
                for (st in snap.sensors) h.updateMeta("sensor_${st.slot}_role" to st.role, "sensor_${st.slot}_address" to st.address, "sensor_${st.slot}_link" to st.link.name)
                if (cameraInfo.isNotEmpty()) h.updateMeta(*cameraInfo.toList().toTypedArray())
                task.begin(taskHost, SessionParams(config, imuLive))
                if (snap.cameraOnly) _state.update { it.copy(message = null) }
                val video = h.videoFile
                main.post { camera?.startRecording(video) }
            }
        }
    }

    override fun stopSession() {
        engineExec.execute { safe("stop") { closeSession() } }
    }

    private fun closeSession() {
        if (!sessionActive) return
        sessionActive = false
        parser.finish()
        val r = run
        val h = handle
        val duration = ((SystemClock.elapsedRealtimeNanos() - sessionStartNanos) / 1_000_000_000L).toInt()
        val summary = r?.finish(duration, mapOf(
            "peerRole" to (peerRole?.name ?: "none"),
            "peerGroupId" to (groupId ?: ""),
            "peerOffsetNs" to (peer?.sync?.best?.offsetNanos?.toString() ?: ""),
            "peerRttNs" to (peer?.sync?.best?.rttNanos?.toString() ?: ""),
            "peerStartLateMs" to peerStartLateMs.toString(),"poseBackendEnd" to (if (!_state.value.poseEnabled) "无(仅录制)" else _state.value.poseBackend.ifEmpty { "未知" })))
        summary?.spokenSummary?.let { feedback.speak(it) }
        main.post { camera?.stopRecording() }
        run = null
        // Keep the handle open briefly: the video callback still writes its result to meta.json.
        if (h != null) {
            engineExec.schedule({ safe("closeHandle") { h.close(); if (handle === h) handle = null } }, 2, TimeUnit.SECONDS)
        }
        // Notes belong to one take; the label usually stays for the next one.
        _state.update { it.copy(phase = Phase.IDLE, recording = false, sessionNotes = "") }
        refreshSessions()
    }

    override fun retryCalibration() {
        // The engine opens a new calibration window by itself; just clear the failure flag.
        _state.update { it.copy(calibrationOk = null) }
    }

    override fun setVoiceEnabled(enabled: Boolean) {
        feedback.voiceEnabled = enabled
        _state.update { it.copy(voiceEnabled = enabled) }
    }

    override fun setSpeakCount(enabled: Boolean) {
        feedback.speakRepNumbers = enabled
        _state.update { it.copy(speakCount = enabled) }
    }

    override fun setPoseChoice(choice: PoseChoice) {
        camera?.setBackend(useMac = choice == PoseChoice.MAC, useLocalRtm = choice == PoseChoice.RTMPOSE)
        poseSmoother.reset()
        _state.update { it.copy(poseChoice = choice) }
    }

    override fun setSmoothing(enabled: Boolean) {
        poseSmoother.reset()
        _state.update { it.copy(smoothingEnabled = enabled) }
    }

    override fun setShowCamera(show: Boolean) {
        _state.update { it.copy(showCamera = show) }
    }

    override fun refreshSessions() {
        ioExec.execute { safe("list") { _sessions.value = store.list() } }
    }

    override fun replay(session: SessionSummary) {
        engineExec.execute {
            safe("replay") {
                if (sessionActive) return@safe
                val task = TaskRegistry.create(session.taskId)
                if (!task.info.supportsReplay) {
                    _state.update { it.copy(message = "「${task.info.displayName}」的记录没有分析可回放;请导出数据查看") }
                    return@safe
                }
                val generation = ++replayGeneration
                task.replay(session.dir, taskHost) { generation == replayGeneration }
            }
        }
    }

    override fun stopReplay() {
        replayGeneration++
        engineExec.execute { safe("stopDemo") { demoTask?.stopDemo("演示已停止") } }
        _state.update { it.copy(phase = Phase.IDLE) }
    }

    // Demo: a scripted fake session through the REAL engine, feedback and UI (task decides what the script is).
    override fun startDemo() {
        engineExec.execute {
            safe("demo") {
                if (sessionActive || _state.value.phase == Phase.REPLAY) return@safe
                val task = TaskRegistry.create(_state.value.taskId)
                if (!task.info.supportsDemo) {
                    _state.update { it.copy(message = "该运动没有演示模式") }
                    return@safe
                }
                demoTask = task
                task.startDemo(taskHost)
            }
        }
    }

    override fun exportSession(session: SessionSummary, onReady: (File) -> Unit) {
        ioExec.execute {
            safe("export") {
                val zip = store.exportZip(session.dir)
                main.post { onReady(zip) }
            }
        }
    }

    override fun deleteSession(session: SessionSummary) {
        ioExec.execute {
            safe("delete") {
                store.delete(session.dir)
                _sessions.value = store.list()
            }
        }
    }

    // =====================================================================
    // Helpers
    // =====================================================================

    private fun nearestStandardRate(measured: Float): Double =
        STANDARD_RATES.minByOrNull { abs(it - measured) } ?: DEFAULT_RATE_HZ

    /** Never let an exception from one callback kill the engine thread or the app. */
    private inline fun safe(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            try {
                handle?.writeEvent(SystemClock.elapsedRealtimeNanos(), "error", "$what: ${t.javaClass.simpleName} ${t.message}")
            } catch (_: Throwable) {
            }
        }
    }

    private companion object {
        const val DEFAULT_RATE_HZ = 100.0
        const val ACTIVE_WINDOW_NS = 600_000_000L
        const val SYNC_START_DELAY_NS = 2_000_000_000L
        val STANDARD_RATES = listOf(10.0, 20.0, 50.0, 100.0, 200.0)
    }
}
