package com.imu.pullup.feedback

import com.imu.pullup.core.AlertType

/** Voice cues a task may raise. [Feedback] is the Android implementation; tests use a recording fake. */
interface CueSink {
    fun alert(type: AlertType)
    fun repCounted(index: Int)
    fun fatigueHigh(index0to100: Int)
    fun resetSet()
    fun calibrationDone()
    fun calibrationFailed()
    fun sensorLost()
    fun sensorBack()
    fun cameraLost()
    fun speak(text: String)
}
