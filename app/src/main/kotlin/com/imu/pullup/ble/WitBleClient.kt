package com.imu.pullup.ble

/*
 * THREADING MODEL
 * ---------------
 * WitBleClient owns one HandlerThread ("WitBleClient"). ALL mutable state (gatt, phase,
 * timers, scan results, backoff, ...) is read and written ONLY on that thread.
 *  - Public methods (start/stop/release/connectTo) may be called from any thread; they just
 *    post work to the handler.
 *  - Framework callbacks (GATT callbacks arrive on binder threads, ScanCallback/receiver are
 *    redirected) immediately post to the handler. The single exception is the timestamp +
 *    byte copy in onCharacteristicChanged, which is taken on the binder thread before posting
 *    so that tNanos is as early as possible.
 *  - Listener callbacks (onState, onBytes, onDevicesFound) are invoked ON THE INTERNAL
 *    HANDLER THREAD, never on the main thread. Listener implementations must be fast and
 *    thread-safe (e.g. hand data to a queue / post to the UI themselves).
 *  - After release() the internal thread is stopped; no callbacks are delivered afterwards
 *    except possibly one final IDLE state.
 *
 * PROTOCOL (see WitProtocol below for which values are confirmed by which source)
 * ------------------------------------------------------------------------------
 * connect -> discoverServices -> requestMtu (best effort) -> enable notifications on the data
 * characteristic (CCCD write) -> CONNECTED -> send unlock, then "set rate 100 Hz", then MEASURE
 * the real arrival rate for ~2.5 s. If it is below 80 Hz the vendor procedure is repeated with
 * the save command (unlock, set rate, save) so the sensor keeps 100 Hz, and the rate is measured
 * again. Owner decision (2026-12-18): the sensor must not stay at the 10 Hz default.
 * The result is reported through Listener.onRateInfo.
 */

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import java.util.UUID

enum class LinkState {
    IDLE,
    NEED_PERMISSION,
    BLUETOOTH_OFF,
    SCANNING,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    NOT_FOUND,
    ERROR,
}

data class BleDevice(val address: String, val name: String?, val rssi: Int)

/** Protocol constants. "CONFIRMED" = checked against the named source; "UNVERIFIED" = not. */
object WitProtocol {
    // CONFIRMED by vendor SDK (WITMOTION/WitBluetooth_BWT901BLE5_0, Android_Java .../constant/BleUUID.java):
    val SERVICE_UUID: UUID = UUID.fromString("0000ffe5-0000-1000-8000-00805f9a34fb")
    /** Notify (data out of sensor): SDK name UUID_READ. */
    val NOTIFY_CHAR_UUID: UUID = UUID.fromString("0000ffe4-0000-1000-8000-00805f9a34fb")
    /** Write (commands into sensor): SDK name UUID_SEND. */
    val WRITE_CHAR_UUID: UUID = UUID.fromString("0000ffe9-0000-1000-8000-00805f9a34fb")

    // From vendor SDK DualUUID.java ("dual mode" Bluetooth variants). Used only as a fallback
    // if the FFE5 service is absent. UNVERIFIED for the WT9011DCL-BT50 (the docs we have do not
    // mention it); kept as a harmless fallback.
    val DUAL_SERVICE_UUID: UUID = UUID.fromString("49535343-fe7d-4ae5-8fa9-9fafd205e455")
    val DUAL_NOTIFY_CHAR_UUID: UUID = UUID.fromString("49535343-1e4d-4bd9-ba61-23c647249616")
    val DUAL_WRITE_CHAR_UUID: UUID = UUID.fromString("49535343-8841-43f4-a8d4-ecbe34729bb3")

    /** Standard Client Characteristic Configuration Descriptor (Bluetooth SIG 0x2902). */
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // CONFIRMED by 蓝牙5.0协议.docx ("发送指令流程: 第一步解锁 FF AA 69 88 B5 (10S内完成修改的指令)").
    val CMD_UNLOCK = byteArrayOf(0xFF.toByte(), 0xAA.toByte(), 0x69, 0x88.toByte(), 0xB5.toByte())

    // CONFIRMED by 蓝牙5.0协议.docx ("设置回传速率 FF AA 03 RATE 00 ... 0x09: 100Hz").
    const val RATE_CODE_100HZ: Int = 0x09
    val CMD_SET_RATE_100HZ = byteArrayOf(0xFF.toByte(), 0xAA.toByte(), 0x03, RATE_CODE_100HZ.toByte(), 0x00)

    // CONFIRMED by 蓝牙5.0协议.docx (step 3 of the command flow: unlock, command, save).
    // Only sent as a fallback when the measured rate is still below RATE_OK_HZ (owner decision
    // 2026-12-18: keep the sensor at 100 Hz). Persists the rate in the sensor's flash.
    val CMD_SAVE = byteArrayOf(0xFF.toByte(), 0xAA.toByte(), 0x00, 0x00, 0x00)

    /** Frames are 20 bytes each; measured rate = bytes / 20 / seconds. */
    const val FRAME_BYTES: Int = 20

    /** Below this many frames per second the rate change is considered not applied. */
    const val RATE_OK_HZ: Float = 80f

    /** How long to measure after a rate command. */
    const val RATE_MEASURE_MS: Long = 2_500L

    /** Delay between the set-rate and the save command (same as the unlock delay in the docs). */
    const val SAVE_DELAY_MS: Long = 200L

    // Docs show a 200 ms delay after unlock in the calibration sequence; reused here. The exact
    // minimum delay is UNVERIFIED.
    const val UNLOCK_DELAY_MS: Long = 200L

    // UNVERIFIED: whether the rate change takes effect without the save command is not stated in
    // the docs; that is why the rate is measured and the save fallback exists.

    // UNVERIFIED: MTU the sensor accepts (docs: "每次上传数据最大 20Byte", i.e. default MTU 23 is
    // enough). Requested only as best effort.
    const val REQUESTED_MTU: Int = 185
}

class WitBleClient(
    context: Context,
    private val listener: Listener,
    /** "" = the original single-sensor client (same saved address as before); "s2".. = extra sensors, own saved address. */
    private val slot: String = "",
    /** Only list nearby sensors; never auto-connect. Used by the "add sensor" picker. */
    private val discoverOnly: Boolean = false,
    profile: SensorProfile = SensorProfile.DEFAULT,
) {
    @Volatile private var profile: SensorProfile = profile

    /** Change the rate/bandwidth profile; if already connected the command flow runs again. */
    fun setProfile(p: SensorProfile) {
        if (p == profile) return
        profile = p
        handler.post {
            if (running && phase == Phase.READY) {
                commandStep = 0
                handler.removeCallbacks(commandRunnable)
                handler.post(commandRunnable)
            }
        }
    }


    interface Listener {
        /** Called on the internal handler thread. */
        fun onState(state: LinkState, detail: String?)

        /** Called on the internal handler thread. [data] is a private copy. */
        fun onBytes(data: ByteArray, tNanos: Long)

        /** Sorted by RSSI (strongest first). Called on the internal handler thread. */
        fun onDevicesFound(devices: List<BleDevice>) {}

        /**
         * Result of the 100 Hz check after connecting. [measuredHz] is frames per second actually
         * received, [persisted] is true when the save command had to be sent, [ok] is true when
         * the measured rate reached the target. [note] is a short Chinese message for the UI.
         * Called on the internal handler thread.
         */
        fun onRateInfo(measuredHz: Float, persisted: Boolean, ok: Boolean, note: String) {}
    }

    /** Which advertised devices to accept. Default: name starts with "WT". Thread-safe to set. */
    @Volatile
    var deviceFilter: (name: String?, address: String) -> Boolean =
        { name, _ -> name?.startsWith("WT") == true }

    private enum class Phase { NONE, DISCOVERING, MTU, NOTIFY, READY }

    private val appContext: Context = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val thread = HandlerThread("WitBleClient$slot").also { it.start() }
    private val handler = Handler(thread.looper)

    // ---- state: handler thread only ----
    private var running = false
    private var released = false
    private var currentState = LinkState.IDLE
    private var gatt: BluetoothGatt? = null
    private var phase = Phase.NONE
    private var connectTarget: String? = null
    private var connectedOnce = false
    private var scanning = false
    private var scanCallback: ScanCallback? = null
    private val found = LinkedHashMap<String, BleDevice>()
    private val backoff = Backoff(250L, 5_000L, 2.0)
    private var writeChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var lastBytesNanos = 0L

    /** Total notification bytes received on this connection (binder thread writes, handler reads). */
    private val bytesTotal = java.util.concurrent.atomic.AtomicLong()

    // ---- runnables ----
    private val scanTimeoutRunnable = Runnable { onScanTimeout() }
    private val autoPickRunnable = Runnable { onAutoPick() }
    private val connectTimeoutRunnable = Runnable { connectFailed("connect timeout") }
    private val setupTimeoutRunnable = Runnable { connectFailed("setup timeout") }
    private val mtuTimeoutRunnable = Runnable { if (phase == Phase.MTU) enableNotifications() }
    private val retryRunnable = Runnable { onRetry() }
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (!running || currentState != LinkState.CONNECTED) return
            val silentNs = SystemClock.elapsedRealtimeNanos() - lastBytesNanos
            if (silentNs > WATCHDOG_NS) {
                connectFailed("no data for 3 s")
            } else {
                handler.postDelayed(this, WATCHDOG_TICK_MS)
            }
        }
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val s = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            handler.post { onAdapterState(s) }
        }
    }

    init {
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(btReceiver, filter, null, handler, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appContext.registerReceiver(btReceiver, filter, null, handler)
        }
    }

    // =====================================================================
    // Public API (any thread)
    // =====================================================================

    /** Begin (or restart) the session: tries the remembered sensor first, else scans. */
    fun start() {
        handler.post {
            if (released) return@post
            running = true
            connectedOnce = false
            connectTarget = lastAddress()
            backoff.reset()
            beginSession()
        }
    }

    /** Stop everything; no further reconnects. State becomes IDLE. */
    fun stop() {
        handler.post { stopInternal() }
    }

    /** stop() + unregister the receiver + end the internal thread. Do not use afterwards. */
    fun release() {
        try {
            appContext.unregisterReceiver(btReceiver)
        } catch (_: IllegalArgumentException) {
        }
        handler.post {
            stopInternal()
            released = true
            thread.quitSafely()
        }
    }

    /** Connect to a specific sensor (e.g. picked from onDevicesFound). Starts the client if needed. */
    fun connectTo(address: String) {
        handler.post {
            if (released) return@post
            val addr = address.uppercase()
            if (!BluetoothAdapter.checkBluetoothAddress(addr)) {
                setState(LinkState.ERROR, "bad address: $address")
                return@post
            }
            running = true
            connectedOnce = false
            connectTarget = addr
            backoff.reset()
            beginSession()
        }
    }

    // =====================================================================
    // Session control (handler thread)
    // =====================================================================

    private fun stopInternal() {
        running = false
        cancelTimers()
        stopScan()
        closeGatt()
        found.clear()
        setState(LinkState.IDLE, null)
    }

    private fun beginSession() {
        cancelTimers()
        stopScan()
        closeGatt()
        if (!hasPermissions()) {
            running = false
            setState(LinkState.NEED_PERMISSION, requiredBlePermissions().joinToString())
            return
        }
        val adapter = adapter()
        if (adapter == null) {
            running = false
            setState(LinkState.ERROR, "no Bluetooth adapter")
            return
        }
        if (!adapter.isEnabled) {
            setState(LinkState.BLUETOOTH_OFF, null) // wait for ACTION_STATE_CHANGED -> STATE_ON
            return
        }
        val target = connectTarget
        if (target != null) connect(target) else startScan()
    }

    private fun onAdapterState(s: Int) {
        if (!running || released) return
        when (s) {
            BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                cancelTimers()
                stopScan()
                closeGatt()
                setState(LinkState.BLUETOOTH_OFF, null)
            }
            BluetoothAdapter.STATE_ON -> {
                backoff.reset()
                beginSession()
            }
        }
    }

    private fun permissionLost() {
        running = false
        cancelTimers()
        stopScan()
        closeGatt()
        setState(LinkState.NEED_PERMISSION, "permission revoked or missing")
    }

    // =====================================================================
    // Scanning
    // =====================================================================

    @SuppressLint("MissingPermission")
    private fun startScan() {
        stopScan()
        found.clear()
        val scanner = try {
            adapter()?.bluetoothLeScanner
        } catch (e: SecurityException) {
            permissionLost()
            return
        }
        if (scanner == null) {
            setState(LinkState.BLUETOOTH_OFF, null)
            return
        }
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName
                val dev = result.device
                val rssi = result.rssi
                handler.post { if (scanCallback === this) onScanHit(dev, name, rssi) }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                for (r in results) onScanResult(0, r)
            }

            override fun onScanFailed(errorCode: Int) {
                handler.post {
                    if (scanCallback === this) {
                        scanning = false
                        scanCallback = null
                        scheduleRetry(LinkState.ERROR, "scan failed: $errorCode")
                    }
                }
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanCallback = cb
            scanner.startScan(null, settings, cb)
            scanning = true
        } catch (e: SecurityException) {
            scanCallback = null
            permissionLost()
            return
        } catch (e: IllegalStateException) {
            scanCallback = null
            scheduleRetry(LinkState.ERROR, "scan start: ${e.message}")
            return
        }
        setState(LinkState.SCANNING, null)
        handler.postDelayed(scanTimeoutRunnable, SCAN_TIMEOUT_MS)
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        handler.removeCallbacks(scanTimeoutRunnable)
        handler.removeCallbacks(autoPickRunnable)
        val cb = scanCallback
        scanCallback = null
        if (scanning && cb != null) {
            try {
                adapter()?.bluetoothLeScanner?.stopScan(cb)
            } catch (_: SecurityException) {
            } catch (_: IllegalStateException) {
            }
        }
        scanning = false
    }

    @SuppressLint("MissingPermission")
    private fun onScanHit(device: BluetoothDevice, advName: String?, rssi: Int) {
        if (!running || !scanning) return
        val address = device.address ?: return
        val name = advName ?: try {
            device.name
        } catch (_: SecurityException) {
            null
        }
        if (!deviceFilter(name, address)) return
        val isNew = !found.containsKey(address)
        found[address] = BleDevice(address, name, rssi)
        if (!isNew) return
        emitDevices()
        if (!discoverOnly && address == lastAddress()) {
            connectTarget = address
            connect(address)
            return
        }
        if (found.size == 1) handler.postDelayed(autoPickRunnable, AUTO_PICK_DELAY_MS)
    }

    private fun emitDevices() {
        val list = found.values.sortedByDescending { it.rssi }
        try {
            listener.onDevicesFound(list)
        } catch (_: Exception) {
        }
    }

    private fun onAutoPick() {
        if (!running || !scanning || discoverOnly) return
        if (found.size == 1) {
            val addr = found.keys.first()
            connectTarget = addr
            connect(addr)
        } // several sensors: stay in SCANNING and let the UI call connectTo()
    }

    private fun onScanTimeout() {
        if (!running || !scanning) return
        if (found.isEmpty()) {
            stopScan()
            scheduleRetry(LinkState.NOT_FOUND, null)
        } // devices present but none auto-picked: keep scanning so the picker stays live
    }

    // =====================================================================
    // Connection
    // =====================================================================

    @SuppressLint("MissingPermission")
    private fun connect(address: String) {
        stopScan()
        cancelTimers()
        closeGatt()
        val device = try {
            adapter()?.getRemoteDevice(address)
        } catch (_: IllegalArgumentException) {
            null
        }
        if (device == null) {
            connectTarget = null
            scheduleRetry(LinkState.ERROR, "bad address $address")
            return
        }
        setState(LinkState.CONNECTING, address)
        phase = Phase.DISCOVERING
        val g = try {
            device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (_: SecurityException) {
            permissionLost()
            return
        }
        if (g == null) {
            connectFailed("connectGatt returned null")
            return
        }
        gatt = g
        handler.postDelayed(connectTimeoutRunnable, CONNECT_TIMEOUT_MS)
    }

    @SuppressLint("MissingPermission")
    private fun closeGatt() {
        val g = gatt
        gatt = null
        writeChar = null
        phase = Phase.NONE
        if (g != null) {
            try {
                g.disconnect()
            } catch (_: Exception) {
            }
            try {
                g.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun cancelTimers() {
        handler.removeCallbacks(connectTimeoutRunnable)
        handler.removeCallbacks(setupTimeoutRunnable)
        handler.removeCallbacks(mtuTimeoutRunnable)
        handler.removeCallbacks(watchdogRunnable)
        handler.removeCallbacks(retryRunnable)
        handler.removeCallbacks(commandRunnable)
    }

    /** Any failure/disconnect/stall: always closes the old gatt, then retries with backoff. */
    private fun connectFailed(detail: String) {
        if (!running) return
        cancelTimers()
        closeGatt()
        if (!connectedOnce) connectTarget = null // direct attempt failed -> fall back to scanning
        scheduleRetry(if (connectedOnce) LinkState.RECONNECTING else LinkState.CONNECTING, detail)
    }

    private fun scheduleRetry(state: LinkState, detail: String?) {
        if (!running) return
        val delay = backoff.nextDelayMs()
        setState(state, detail)
        handler.removeCallbacks(retryRunnable)
        handler.postDelayed(retryRunnable, delay)
    }

    private fun onRetry() {
        if (!running) return
        val adapter = adapter()
        if (adapter == null || !adapter.isEnabled) {
            setState(LinkState.BLUETOOTH_OFF, null)
            return
        }
        if (!hasPermissions()) {
            permissionLost()
            return
        }
        val target = connectTarget
        if (target != null) connect(target) else startScan()
    }

    // =====================================================================
    // GATT callbacks (binder threads) -> post to handler
    // =====================================================================

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post { handleConnectionState(g, status, newState) }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post { handleServices(g, status) }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            handler.post {
                if (g === gatt && phase == Phase.MTU) {
                    handler.removeCallbacks(mtuTimeoutRunnable)
                    enableNotifications()
                }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            handler.post { handleDescriptorWrite(g, descriptor, status) }
        }

        // API 33+ delivers here.
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            val t = SystemClock.elapsedRealtimeNanos()
            deliver(g, value.copyOf(), t)
        }

        // API < 33 delivers here.
        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val t = SystemClock.elapsedRealtimeNanos()
            val v = characteristic.value?.copyOf() ?: return
            deliver(g, v, t)
        }
    }

    /** Binder thread: record liveness immediately, then hand off to the handler thread. */
    private fun deliver(g: BluetoothGatt, copy: ByteArray, tNanos: Long) {
        lastBytesNanos = tNanos
        bytesTotal.addAndGet(copy.size.toLong())
        handler.post {
            if (g !== gatt) return@post
            try {
                listener.onBytes(copy, tNanos)
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleConnectionState(g: BluetoothGatt, status: Int, newState: Int) {
        if (g !== gatt || !running) return
        if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
            handler.removeCallbacks(connectTimeoutRunnable)
            handler.postDelayed(setupTimeoutRunnable, SETUP_TIMEOUT_MS)
            phase = Phase.DISCOVERING
            val ok = try {
                g.discoverServices()
            } catch (_: SecurityException) {
                permissionLost()
                return
            }
            if (!ok) connectFailed("discoverServices failed")
        } else {
            // Covers STATE_DISCONNECTED and every error status (incl. 133).
            connectFailed("gatt state=$newState status=$status")
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleServices(g: BluetoothGatt, status: Int) {
        if (g !== gatt || !running) return
        if (status != BluetoothGatt.GATT_SUCCESS) {
            connectFailed("service discovery status=$status")
            return
        }
        val svc: BluetoothGattService? = g.getService(WitProtocol.SERVICE_UUID)
        var notify = svc?.getCharacteristic(WitProtocol.NOTIFY_CHAR_UUID)
        var write = svc?.getCharacteristic(WitProtocol.WRITE_CHAR_UUID)
        if (notify == null) {
            val dual = g.getService(WitProtocol.DUAL_SERVICE_UUID)
            notify = dual?.getCharacteristic(WitProtocol.DUAL_NOTIFY_CHAR_UUID)
            write = dual?.getCharacteristic(WitProtocol.DUAL_WRITE_CHAR_UUID)
        }
        if (notify == null) {
            connectFailed("data characteristic not found")
            return
        }
        writeChar = write
        notifyChar = notify
        // Shorter connection interval (about 7.5-15 ms instead of the default): less batching and loss at
        // 100 Hz, especially with two sensors plus video encoding. Best effort; effect on this phone unverified.
        try {
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        } catch (_: SecurityException) {
            permissionLost()
            return
        } catch (_: Throwable) {
        }
        phase = Phase.MTU
        val requested = try {
            g.requestMtu(WitProtocol.REQUESTED_MTU)
        } catch (_: SecurityException) {
            permissionLost()
            return
        }
        if (requested) {
            handler.postDelayed(mtuTimeoutRunnable, MTU_TIMEOUT_MS)
        } else {
            enableNotifications()
        }
    }

    private var notifyChar: BluetoothGattCharacteristic? = null

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun enableNotifications() {
        val g = gatt ?: return
        val ch = notifyChar ?: return
        phase = Phase.NOTIFY
        try {
            if (!g.setCharacteristicNotification(ch, true)) {
                connectFailed("setCharacteristicNotification failed")
                return
            }
            val cccd = ch.getDescriptor(WitProtocol.CCCD_UUID)
            if (cccd == null) {
                connectFailed("CCCD not found")
                return
            }
            val useIndicate = (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0 &&
                (ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
            val value = if (useIndicate) {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
            val ok = if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
            } else {
                cccd.value = value
                g.writeDescriptor(cccd)
            }
            if (!ok) connectFailed("CCCD write rejected")
        } catch (_: SecurityException) {
            permissionLost()
        }
    }

    private fun handleDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
        if (g !== gatt || !running || phase != Phase.NOTIFY) return
        if (d.uuid != WitProtocol.CCCD_UUID) return
        if (status != BluetoothGatt.GATT_SUCCESS) {
            connectFailed("CCCD write status=$status")
            return
        }
        phase = Phase.READY
        handler.removeCallbacks(setupTimeoutRunnable)
        connectedOnce = true
        backoff.reset()
        g.device?.address?.let { prefs.edit().putString(KEY_LAST_ADDRESS + slot.let { s -> if (s.isEmpty()) "" else "_$s" }, it).apply() }
        lastBytesNanos = SystemClock.elapsedRealtimeNanos()
        setState(LinkState.CONNECTED, g.device?.address)
        handler.postDelayed(watchdogRunnable, WATCHDOG_TICK_MS)
        commandStep = 0
        savedToFlash = false
        bytesTotal.set(0L)
        handler.removeCallbacks(commandRunnable)
        handler.post(commandRunnable)
    }

    // =====================================================================
    // Commands: unlock, set 100 Hz, measure; if still slow: unlock, set 100 Hz, save, measure
    // =====================================================================

    private var commandStep = 0
    private var measureStartBytes = 0L
    private var measureStartNanos = 0L
    private var savedToFlash = false

    private fun measuredHz(): Float {
        val dt = (SystemClock.elapsedRealtimeNanos() - measureStartNanos) / 1e9
        if (dt <= 0.0) return 0f
        val frames = (bytesTotal.get() - measureStartBytes) / WitProtocol.FRAME_BYTES.toDouble()
        return (frames / dt).toFloat()
    }

    private fun startMeasuring() {
        measureStartBytes = bytesTotal.get()
        measureStartNanos = SystemClock.elapsedRealtimeNanos()
    }

    private val commandRunnable = object : Runnable {
        override fun run() {
            if (!running || phase != Phase.READY) return
            when (commandStep) {
                // First attempt: unlock, then set the rate.
                0 -> {
                    sendCommand(WitProtocol.CMD_UNLOCK)
                    commandStep = 1
                    handler.postDelayed(this, WitProtocol.UNLOCK_DELAY_MS)
                }
                1 -> {
                    sendCommand(profile.rateCommand())
                    // Optional bandwidth command (data-collection profiles); the unlock is valid for 10 s.
                    commandStep = if (profile.bandwidthCode != null) 10 else 2
                    // Let the sensor switch rate, then measure over a clean window.
                    handler.postDelayed(this, if (profile.bandwidthCode != null) 200L else 500L)
                }
                10 -> {
                    profile.bandwidthCommand()?.let { sendCommand(it) }
                    commandStep = 2
                    handler.postDelayed(this, 500L)
                }
                2 -> {
                    startMeasuring()
                    commandStep = 3
                    handler.postDelayed(this, WitProtocol.RATE_MEASURE_MS)
                }
                3 -> {
                    val hz = measuredHz()
                    if (hz >= profile.okHz) {
                        reportRate(hz, persisted = false, ok = true, note = "传感器已是约 ${hz.toInt()} Hz")
                        commandStep = 99
                    } else {
                        // Rate did not change without saving: follow the full vendor flow.
                        commandStep = 4
                        handler.post(this)
                    }
                }
                // Fallback: unlock, set the rate, save.
                4 -> {
                    sendCommand(WitProtocol.CMD_UNLOCK)
                    commandStep = 5
                    handler.postDelayed(this, WitProtocol.UNLOCK_DELAY_MS)
                }
                5 -> {
                    sendCommand(profile.rateCommand())
                    commandStep = if (profile.bandwidthCode != null) 11 else 6
                    handler.postDelayed(this, WitProtocol.SAVE_DELAY_MS)
                }
                11 -> {
                    profile.bandwidthCommand()?.let { sendCommand(it) }
                    commandStep = 6
                    handler.postDelayed(this, WitProtocol.SAVE_DELAY_MS)
                }
                6 -> {
                    sendCommand(WitProtocol.CMD_SAVE)
                    savedToFlash = true
                    commandStep = 7
                    handler.postDelayed(this, 700L)
                }
                7 -> {
                    startMeasuring()
                    commandStep = 8
                    handler.postDelayed(this, WitProtocol.RATE_MEASURE_MS)
                }
                8 -> {
                    val hz = measuredHz()
                    val ok = hz >= profile.okHz
                    val note = if (ok) {
                        "已把传感器固定为约 ${hz.toInt()} Hz"
                    } else {
                        "无法设为 ${profile.rateHz} Hz,当前约 ${hz.toInt()} Hz,请重新开关传感器后重连"
                    }
                    reportRate(hz, persisted = true, ok = ok, note = note)
                    commandStep = 99
                }
            }
        }
    }

    private fun reportRate(hz: Float, persisted: Boolean, ok: Boolean, note: String) {
        try {
            listener.onRateInfo(hz, persisted, ok, note)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun sendCommand(bytes: ByteArray) {
        val g = gatt ?: return
        val ch = writeChar ?: return // no write characteristic: sensor keeps its own rate
        val type = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(ch, bytes, type)
            } else {
                ch.writeType = type
                ch.value = bytes
                g.writeCharacteristic(ch)
            }
        } catch (_: SecurityException) {
            permissionLost()
        }
    }

    // =====================================================================
    // Helpers
    // =====================================================================

    private fun setState(state: LinkState, detail: String?) {
        currentState = state
        try {
            listener.onState(state, detail)
        } catch (_: Exception) {
        }
    }

    private fun adapter(): BluetoothAdapter? =
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun hasPermissions(): Boolean =
        requiredBlePermissions().all {
            appContext.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }

    private fun lastAddress(): String? = prefs.getString(KEY_LAST_ADDRESS + slot.let { if (it.isEmpty()) "" else "_$it" }, null)

    private companion object {
        const val PREFS_NAME = "wit_ble"
        const val KEY_LAST_ADDRESS = "last_address"
        const val SCAN_TIMEOUT_MS = 12_000L
        const val AUTO_PICK_DELAY_MS = 1_500L
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val SETUP_TIMEOUT_MS = 10_000L
        const val MTU_TIMEOUT_MS = 1_500L
        const val WATCHDOG_TICK_MS = 500L
        const val WATCHDOG_NS = 3_000_000_000L
    }
}
