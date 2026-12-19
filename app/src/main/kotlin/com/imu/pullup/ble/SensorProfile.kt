package com.imu.pullup.ble

/**
 * What the sensor is told after connecting. Codes are CONFIRMED by 蓝牙5.0协议.docx:
 * rate  `FF AA 03 RATE 00`: 0x09 = 100 Hz, 0x0B = 200 Hz;
 * bandwidth register 0x1F `FF AA 1F BW 00`: 0x02 = 98 Hz, 0x03 = 42 Hz, 0x04 = 20 Hz (the vendor DEFAULT).
 * Whether a bandwidth change really takes effect on the WT9011DCL-BT50 is UNVERIFIED (no read-back yet).
 * [bandwidthCode] = null sends nothing, which is exactly the pull-up behaviour that has always been used.
 */
data class SensorProfile(val rateHz: Int, val rateCode: Int, val bandwidthCode: Int? = null) {
    /** Below this many frames per second the rate change counts as not applied (80 Hz for the 100 Hz profile). */
    val okHz: Float get() = rateHz * 0.8f

    fun rateCommand(): ByteArray = byteArrayOf(0xFF.toByte(), 0xAA.toByte(), 0x03, rateCode.toByte(), 0x00)

    fun bandwidthCommand(): ByteArray? =
        bandwidthCode?.let { byteArrayOf(0xFF.toByte(), 0xAA.toByte(), 0x1F, it.toByte(), 0x00) }

    companion object {
        /** Unchanged legacy behaviour: 100 Hz, vendor-default 20 Hz bandwidth left alone. */
        val DEFAULT = SensorProfile(100, 0x09)

        /** Data collection at 100 Hz with the low-pass opened to 42 Hz (about half the sample rate, anti-alias). */
        val CAPTURE_100 = SensorProfile(100, 0x09, 0x03)

        /** Data collection at 200 Hz with the low-pass at 98 Hz. Link capacity with several sensors is UNVERIFIED. */
        val CAPTURE_200 = SensorProfile(200, 0x0B, 0x02)

        fun capture(rateHz: Int): SensorProfile = if (rateHz >= 200) CAPTURE_200 else CAPTURE_100
    }
}

/** The up-to-four sensor positions of one phone. "s1" is the primary one and keeps writing imu.csv. */
object SensorSlots {
    const val PRIMARY = "s1"
    val IDS: List<String> = listOf("s1", "s2", "s3", "s4")
    val EXTRA: List<String> = IDS.drop(1)
    val ROLES: List<String> = listOf("球拍柄", "持拍手腕", "腰部", "其他")

    fun csvName(slot: String): String = if (slot == PRIMARY) "imu.csv" else "imu_$slot.csv"
}
