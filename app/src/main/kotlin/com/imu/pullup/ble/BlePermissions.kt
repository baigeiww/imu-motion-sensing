package com.imu.pullup.ble

import android.Manifest
import android.os.Build

/*
 * Threading model: stateless pure function, safe from any thread.
 */

/**
 * Runtime permissions needed to scan for and connect to BLE devices.
 *  - Android 12+ (API 31+): BLUETOOTH_SCAN + BLUETOOTH_CONNECT. (If the manifest does not
 *    declare BLUETOOTH_SCAN with usesPermissionFlags="neverForLocation", scan results on
 *    12+ may still be filtered by the platform only when location is required; this app
 *    does not derive location, so the manifest owner should declare neverForLocation.)
 *  - Android 6-11 (API 23-30): ACCESS_FINE_LOCATION (required for scan results; the
 *    manifest additionally needs BLUETOOTH/BLUETOOTH_ADMIN with maxSdkVersion=30, which are
 *    install-time permissions and not requested at runtime). Location services must also be
 *    switched on in system settings for scanning on these versions.
 */
fun requiredBlePermissions(sdkInt: Int = Build.VERSION.SDK_INT): Array<String> =
    if (sdkInt >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
