package com.imu.pullup.task

/*
 * Pull-up backend: the logic that used to live inside SessionController (calibration flow, rest detection,
 * result accumulation, voice cues, demo mode, replay), moved here unchanged. All methods run on the engine thread.
 */

import com.imu.pullup.Phase
import com.imu.pullup.RepRow
import com.imu.pullup.UiState
import com.imu.pullup.camera.CameraConfig
import com.imu.pullup.camera.PoseFrame
import com.imu.pullup.core.Alert
import com.imu.pullup.core.Config
import com.imu.pullup.core.FatigueUpdate
import com.imu.pullup.core.ImuSample
import com.imu.pullup.core.Joint
import com.imu.pullup.core.Keypoint
import com.imu.pullup.core.RepCompleted
import com.imu.pullup.core.RepEngine
import com.imu.pullup.core.RepEvent
import com.imu.pullup.core.ReplayRunner
import com.imu.pullup.core.Source
import com.imu.pullup.core.VisionFeatures
import com.imu.pullup.core.visionFeatures
import com.imu.pullup.demo.DemoScript
import com.imu.pullup.feedback.AlertText
import com.imu.pullup.store.MetaJson
import java.io.File
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class PullUpTask : SportTask {
    override val info: TaskInfo get() = INFO

    private var host: TaskHost? = null
    private var config = Config(outputHz = DEFAULT_RATE_HZ)
    private var engine: RepEngine? = null
    private val results = PullUpResults()
    private var lastRepNanos = 0L
    private var lastReportedCalibration: Any? = null
    private var demoFuture: ScheduledFuture<*>? = null
    private var demoRunning = false
    private var active = false

    // ---------------------------------------------------------------- session

    override fun begin(host: TaskHost, params: SessionParams) {
        this.host = host
        config = params.config
        engine = RepEngine(config) { e -> safe { onEvent(e) } }
        results.clear()
        lastReportedCalibration = null
        lastRepNanos = host.nowNanos()
        active = true
        val phase = if (params.imuLive) Phase.CALIBRATING else Phase.READY
        host.update {
            it.copy(
                phase = phase,
                calibrationOk = null,
                lastAlertText = null,
                message = if (params.imuLive) null else "没有传感器数据,仅用相机计数",
            )
        }
        host.cues.resetSet()
        if (params.imuLive) {
            host.cues.speak("请静止悬挂两秒")
            host.executor.schedule({
                safe {
                    val s = host.state
                    if (active && s.phase == Phase.CALIBRATING && s.calibrationOk != true)
                        host.cues.speak("还没校准,请保持静止,不要晃动")
                }
            }, 7, TimeUnit.SECONDS)
        }
    }

    override fun onImu(sample: ImuSample) {
        engine?.onImu(sample)
    }

    override fun onPose(frame: PoseFrame) {
        val feats = visionFeatures(frame.tNanos, joints(frame), null, config)
        onVisionFeatures(feats)
    }

    /** Also the entry point for tests and for replays that already have features. */
    fun onVisionFeatures(feats: VisionFeatures) {
        host?.csv?.write(feats)
        engine?.onVision(feats)
    }

    override fun onTick(nowNanos: Long) {
        val h = host ?: return
        val eng = engine ?: return
        eng.advanceTime(nowNanos)
        h.csv?.writeTime(nowNanos) // clock row: lets offline replay advance time exactly like the live run
        val health = eng.streamHealth
        val cal = eng.calibration
        val cur = h.state
        var phase = cur.phase
        var calOk = cur.calibrationOk

        if (phase == Phase.CALIBRATING) {
            if (cal?.successful == true) {
                phase = Phase.READY
                calOk = true
                h.cues.calibrationDone()
                h.writeEvent(nowNanos, "calibration", "ok quality=${cal.quality}")
            } else if (cal != null && lastReportedCalibration !== cal) {
                lastReportedCalibration = cal
                calOk = false
                h.cues.calibrationFailed()
                h.writeEvent(nowNanos, "calibration", "failed quality=${cal.quality}")
            }
        }
        if (phase == Phase.ACTIVE && nowNanos - lastRepNanos > (config.restSec * 1e9).toLong()) {
            phase = Phase.RESTING
            h.cues.resetSet()
        }
        h.update {
            it.copy(
                imuActive = health.imuActive,
                visionActive = health.visionActive,
                phase = phase,
                calibrationOk = calOk,
            )
        }
    }

    override fun end(): TaskSummary {
        active = false
        safe { engine?.flush() }
        engine = null
        val n = results.reps.size
        return TaskSummary(
            repCount = results.repCount,
            spokenSummary = if (n > 0) "训练结束,共完成${n}次" else null,
        )
    }

    // ---------------------------------------------------------------- engine events

    private fun onEvent(event: RepEvent) {
        val h = host ?: return
        val now = h.nowNanos()
        when (event) {
            is RepCompleted -> {
                lastRepNanos = now
                val newSet = event.index == 1 && results.reps.isNotEmpty()
                val row = results.addRep(event)
                if (newSet) h.cues.resetSet()
                h.cues.repCounted(event.index)
                h.writeRep(row)
                h.writeEvent(now, "rep", "index=${event.index} source=${event.metrics.source}")
                h.update { results.applyTo(it).copy(phase = if (demoRunning) Phase.REPLAY else Phase.ACTIVE) }
            }
            is Alert -> {
                results.addAlert(event)
                h.cues.alert(event.type)
                h.writeEvent(now, "alert", "${event.type} rep=${event.repIndex} conf=${event.confidence}")
                h.update {
                    results.applyTo(it).copy(
                        lastAlertText = AlertText.spoken(event.type),
                        lastAlertAtMs = h.nowMillis(),
                    )
                }
            }
            is FatigueUpdate -> {
                results.addFatigue(event)
                h.cues.fatigueHigh(event.index0to100)
                h.writeEvent(now, "fatigue", "index=${event.index0to100} loss=${event.velocityLossPct}")
                h.update { results.applyTo(it) }
            }
        }
    }

    // ---------------------------------------------------------------- replay

    override fun replay(dir: File, host: TaskHost, isCurrent: () -> Boolean) {
        val file = File(dir, "imu.csv")
        if (!file.exists()) {
            host.update { it.copy(message = "这条记录没有传感器数据,无法回放") }
            return
        }
        val rate = readMetaRate(dir) ?: DEFAULT_RATE_HZ
        val replayResults = PullUpResults()
        val replayEngine = RepEngine(Config(outputHz = rate)) { e ->
            when (e) {
                is RepCompleted -> replayResults.addRep(e)
                is Alert -> replayResults.addAlert(e)
                is FatigueUpdate -> replayResults.addFatigue(e)
            }
        }
        host.update { it.copy(phase = Phase.REPLAY, sessionName = dir.name, message = "回放中…") }
        try {
            ReplayRunner.run(file, replayEngine)
        } catch (t: Throwable) {
            host.update { it.copy(phase = Phase.IDLE, message = "回放失败:${t.message}") }
            return
        }
        if (isCurrent()) {
            host.update { replayResults.applyTo(it).copy(phase = Phase.IDLE, message = "回放完成:${replayResults.repCount} 次") }
        }
    }

    private fun readMetaRate(dir: File): Double? = try {
        MetaJson.decode(File(dir, "meta.json").readText())?.get("configOutputHz")?.toDoubleOrNull()
    } catch (_: Throwable) {
        null
    }

    // ---------------------------------------------------------------- demo

    override fun startDemo(host: TaskHost) {
        if (demoRunning) return
        this.host = host
        val script = DemoScript(rateHz = 100.0)
        val imu = script.imuSamples()
        val vision = script.visionFeatures()
        val cfg = Config(outputHz = 100.0)
        config = cfg
        results.clear()
        host.cues.resetSet()
        var calibrationAnnounced = false
        val eng = RepEngine(cfg) { e -> safe { onEvent(e) } }
        var ii = 0
        var vi = 0
        val t0 = host.nowNanos()
        demoRunning = true
        host.update {
            it.copy(
                phase = Phase.REPLAY, sessionName = "演示", calibrationOk = null,
                repCount = 0, reps = emptyList(), fatigue = 0, fatigueHistory = emptyList(),
                velocityLossPct = 0, fatigueConfidence = 0f, lastAlertText = null,
                message = "演示模式:按剧本模拟一组训练(约 1 分钟),不使用传感器和相机",
            )
        }
        demoFuture = host.executor.scheduleWithFixedDelay({
            safe {
                val sim = host.nowNanos() - t0
                while (ii < imu.size && imu[ii].tNanos <= sim) eng.onImu(imu[ii++])
                while (vi < vision.size && vision[vi].tNanos <= sim) eng.onVision(vision[vi++])
                eng.advanceTime(minOf(sim, script.durationNanos))
                if (!calibrationAnnounced && eng.calibration?.successful == true) {
                    calibrationAnnounced = true
                    host.cues.calibrationDone()
                    host.update { it.copy(calibrationOk = true) }
                }
                if (sim >= script.durationNanos && ii >= imu.size && vi >= vision.size) {
                    eng.flush()
                    stopDemo("演示完成:${results.repCount} 次")
                }
            }
        }, 0, 20, TimeUnit.MILLISECONDS)
    }

    override fun stopDemo(message: String) {
        demoFuture?.cancel(false)
        demoFuture = null
        if (demoRunning) {
            demoRunning = false
            host?.update { it.copy(phase = Phase.IDLE, message = message) }
        }
    }

    // ---------------------------------------------------------------- helpers

    /** Core wants x and y divided by the same length: scale x from width units to height units. */
    private fun joints(frame: PoseFrame): Map<Joint, Keypoint> {
        val out = HashMap<Joint, Keypoint>(8)
        fun put(joint: Joint, key: String) {
            val lm = frame.landmarks[key] ?: return
            out[joint] = Keypoint(lm.x * CameraConfig.UPRIGHT_ASPECT, lm.y, lm.confidence)
        }
        put(Joint.NOSE, "nose")
        put(Joint.LEFT_SHOULDER, "left_shoulder")
        put(Joint.RIGHT_SHOULDER, "right_shoulder")
        put(Joint.LEFT_ELBOW, "left_elbow")
        put(Joint.RIGHT_ELBOW, "right_elbow")
        put(Joint.LEFT_WRIST, "left_wrist")
        put(Joint.RIGHT_WRIST, "right_wrist")
        return out
    }

    /** Never let one callback kill the engine thread. */
    private inline fun safe(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            try {
                host?.writeEvent(host?.nowNanos() ?: 0L, "error", "pullup: ${t.javaClass.simpleName} ${t.message}")
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        const val DEFAULT_RATE_HZ = 100.0

        val INFO = TaskInfo(
            id = TaskRegistry.PULLUP,
            displayName = "引体向上",
            description = "IMU(下背部)+手机相机融合:自动计数、提示动作不规范、显示疲劳度,语音播报。",
            needsImu = true,
            needsCamera = true,
            implemented = true,
            statusLabel = "可用",
            supportsDemo = true,
            supportsReplay = true,
        )
    }
}

/** Accumulates what the pull-up screens show. Engine thread only. */
internal class PullUpResults {
    val reps = ArrayList<RepRow>()
    val history = ArrayList<Int>()
    private val pendingAlerts = HashMap<Int, MutableList<String>>()
    var repCount = 0
    var fatigue = 0
    var lossPct = 0
    var fatigueConf = 0f

    fun clear() {
        reps.clear(); history.clear(); pendingAlerts.clear()
        repCount = 0; fatigue = 0; lossPct = 0; fatigueConf = 0f
    }

    fun addRep(e: RepCompleted): RepRow {
        if (e.index == 1 && reps.isNotEmpty()) {
            reps.clear(); history.clear(); pendingAlerts.clear()
            fatigue = 0; lossPct = 0; fatigueConf = 0f
        }
        val m = e.metrics
        val label = when (m.source) {
            Source.CONFIRMED -> "IMU+视觉"
            Source.IMU_ONLY -> "仅IMU"
            Source.VISION_ONLY -> "仅视觉"
        }
        val row = RepRow(
            index = e.index,
            concentricSec = m.concentricSec,
            eccentricSec = m.eccentricSec,
            velocityMps = m.meanConcentricVelocityMps,
            romCm = (m.rangeOfMotionM * 100).toInt(),
            sourceLabel = label,
            alerts = pendingAlerts.remove(e.index)?.toList() ?: emptyList(),
            confidence = m.confidence,
        )
        reps.add(row)
        repCount = e.index
        return row
    }

    fun addAlert(a: Alert) {
        val label = AlertText.label(a.type)
        val i = reps.indexOfFirst { it.index == a.repIndex }
        if (i >= 0) {
            val r = reps[i]
            if (label !in r.alerts) reps[i] = r.copy(alerts = r.alerts + label)
        } else {
            pendingAlerts.getOrPut(a.repIndex) { ArrayList() }.add(label)
        }
    }

    fun addFatigue(f: FatigueUpdate) {
        fatigue = f.index0to100
        lossPct = f.velocityLossPct.toInt()
        fatigueConf = f.confidence
        history.add(f.index0to100)
    }

    fun applyTo(s: UiState) = s.copy(
        repCount = repCount,
        reps = reps.toList(),
        fatigue = fatigue,
        fatigueHistory = history.toList(),
        velocityLossPct = lossPct,
        fatigueConfidence = fatigueConf,
    )
}
