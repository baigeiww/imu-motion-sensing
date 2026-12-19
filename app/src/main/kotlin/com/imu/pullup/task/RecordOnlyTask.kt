package com.imu.pullup.task

import com.imu.pullup.camera.PoseFrame
import com.imu.pullup.core.ImuSample
import com.imu.pullup.Phase

/**
 * The generic base task: video + IMU (+ raw keypoints) are recorded by the base layer; this task analyses
 * nothing and counts nothing. Used for 自由录制 and, until a real counter exists, for the 深蹲/俯卧撑 stubs
 * (same behaviour, different id so the recordings are labelled correctly for later work).
 *
 * No calibration gate: recording starts immediately even with no sensor or no person in view.
 */
class RecordOnlyTask(override val info: TaskInfo) : SportTask {
    private var host: TaskHost? = null
    private var imuSamples = 0L
    private var poseFrames = 0L

    override fun begin(host: TaskHost, params: SessionParams) {
        this.host = host
        imuSamples = 0
        poseFrames = 0
        val hint = when {
            !params.imuLive && info.needsImu -> "没有传感器数据,仅录制视频(可稍后连上传感器)"
            else -> null
        }
        host.update { it.copy(phase = Phase.ACTIVE, calibrationOk = null, lastAlertText = null, message = hint) }
        host.updateMeta("analysis" to if (info.implemented) "none" else "none(stub)")
        if (info.defaultMeta.isNotEmpty()) host.updateMeta(*info.defaultMeta.toList().toTypedArray())
    }

    override fun onImu(sample: ImuSample) {
        imuSamples++
    }

    override fun onPose(frame: PoseFrame) {
        poseFrames++
    }

    override fun onTick(nowNanos: Long) {
        // Nothing to evaluate. Liveness (Hz, fps) is published by the base layer.
    }

    override fun end(): TaskSummary = TaskSummary(
        repCount = null,
        spokenSummary = "录制结束",
        meta = mapOf("imuSamplesSeen" to imuSamples.toString(), "poseFramesSeen" to poseFrames.toString()),
    )

    companion object {
        val FREE_INFO = TaskInfo(
            id = TaskRegistry.FREE,
            displayName = "自由录制",
            description = "同时录视频和传感器数据,不分析、不计数。用于采集任何新运动的数据,可写标签和备注。",
            needsImu = false,
            needsCamera = false,
            implemented = true,
            statusLabel = "可用",
            startLabel = "开始录制",
            usesPose = false,
            captureFps = 60,
        )
        val SQUAT_INFO = TaskInfo(
            id = TaskRegistry.SQUAT,
            displayName = "深蹲计数",
            description = "计数与动作分析尚未实现。现在只会录制视频和传感器数据,留作以后的算法数据。",
            needsImu = true,
            needsCamera = true,
            implemented = false,
            statusLabel = "未实现",
            startLabel = "开始录制",
            usesPose = false,
            captureFps = 60,
        )
        val PUSHUP_INFO = TaskInfo(
            id = TaskRegistry.PUSHUP,
            displayName = "俯卧撑计数",
            description = "计数与动作分析尚未实现。现在只会录制视频和传感器数据,留作以后的算法数据。",
            needsImu = true,
            needsCamera = true,
            implemented = false,
            statusLabel = "未实现",
            startLabel = "开始录制",
            usesPose = false,
            captureFps = 60,
        )
        val TABLETENNIS_INFO = TaskInfo(
            id = TaskRegistry.TABLETENNIS,
            defaultMeta = mapOf(
                "sensorMount" to "球拍柄末端(胶带固定,外包保鲜膜)",
                "sensorMountNote" to "轴向与拍面的对应关系须在备注或采集记录里写明(未验证)",
            ),
            displayName = "乒乓球",
            description = "挥拍计数与动作分析尚未实现。现在只录制视频和传感器数据(传感器佩戴位置待定,请在备注里写明),留作以后的算法数据。",
            needsImu = true,
            needsCamera = true,
            implemented = false,
            statusLabel = "未实现",
            startLabel = "开始录制",
            usesPose = false,
            captureFps = 60,
        )
    }
}
