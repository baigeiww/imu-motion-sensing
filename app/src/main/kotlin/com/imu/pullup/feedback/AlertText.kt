package com.imu.pullup.feedback

import com.imu.pullup.core.AlertType

/** Chinese texts for alerts: short table labels and spoken cues. Pure, no Android dependency. */
object AlertText {
    /** Short label for tables and banners. */
    fun label(type: AlertType): String = when (type) {
        AlertType.KIPPING -> "身体晃动"
        AlertType.SHORT_ROM -> "幅度不够"
        AlertType.INCOMPLETE_HANG -> "没有下放到底"
        AlertType.FAST_DESCENT -> "下放过快"
        AlertType.TWIST_LEAN -> "身体扭转"
    }

    /** Sentence for text-to-speech. */
    fun spoken(type: AlertType): String = when (type) {
        AlertType.KIPPING -> "身体晃动太大"
        AlertType.SHORT_ROM -> "幅度不够,拉到下巴过杠"
        AlertType.INCOMPLETE_HANG -> "下放到底,手臂伸直"
        AlertType.FAST_DESCENT -> "下放慢一点"
        AlertType.TWIST_LEAN -> "身体不要扭转"
    }
}

/** Other spoken cues (kept together so they can be reviewed and translated in one place). */
object CueText {
    const val CALIBRATION_DONE = "校准完成,可以开始"
    const val CALIBRATION_FAILED = "校准失败,请挂稳后重试"
    const val SENSOR_LOST = "传感器连接断开"
    const val SENSOR_BACK = "传感器已恢复"
    const val CAMERA_LOST = "摄像头画面丢失"
    const val FATIGUE_HIGH = "疲劳较高,注意安全"
    const val FATIGUE_VERY_HIGH = "疲劳很高,建议停止"
}
