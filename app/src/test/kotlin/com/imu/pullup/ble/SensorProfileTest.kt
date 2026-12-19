package com.imu.pullup.ble

import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class SensorProfileTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun commandsMatchTheVendorDocument() {
        assertContentEquals(b(0xFF, 0xAA, 0x03, 0x09, 0x00), SensorProfile.DEFAULT.rateCommand())       // 100 Hz
        assertContentEquals(b(0xFF, 0xAA, 0x03, 0x0B, 0x00), SensorProfile.CAPTURE_200.rateCommand())    // 200 Hz
        assertContentEquals(b(0xFF, 0xAA, 0x1F, 0x03, 0x00), SensorProfile.CAPTURE_100.bandwidthCommand()) // 42 Hz
        assertContentEquals(b(0xFF, 0xAA, 0x1F, 0x02, 0x00), SensorProfile.CAPTURE_200.bandwidthCommand()) // 98 Hz
    }

    @Test
    fun legacyProfileSendsNoBandwidthAndKeepsThe80HzThreshold() {
        assertNull(SensorProfile.DEFAULT.bandwidthCommand())
        assertEquals(80f, SensorProfile.DEFAULT.okHz)
        assertEquals(160f, SensorProfile.CAPTURE_200.okHz)
        assertContentEquals(WitProtocol.CMD_SET_RATE_100HZ, SensorProfile.DEFAULT.rateCommand()) // identical to the old constant
        assertEquals(SensorProfile.CAPTURE_200, SensorProfile.capture(200))
        assertEquals(SensorProfile.CAPTURE_100, SensorProfile.capture(100))
    }

    @Test
    fun slotsKeepImuCsvForThePrimarySensor() {
        assertEquals("imu.csv", SensorSlots.csvName("s1"))
        assertEquals("imu_s2.csv", SensorSlots.csvName("s2"))
        assertEquals(listOf("s2", "s3", "s4"), SensorSlots.EXTRA)
    }
}
