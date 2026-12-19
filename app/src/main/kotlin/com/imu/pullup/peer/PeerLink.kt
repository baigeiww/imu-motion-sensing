package com.imu.pullup.peer

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

enum class PeerRole { HOST, CLIENT }
enum class PeerState { OFF, WAITING, CONNECTED, LOST }

/**
 * Two-phone link over TCP on the same Wi-Fi / hotspot. HOST listens, CLIENT connects to the host's IP.
 * The CLIENT measures the clock offset to the host (see [ClockSync]) and both sides can start/stop together.
 * Never throws; every failure ends as [PeerState.LOST] with a detail string.
 * Callbacks arrive on internal threads: the owner must hop to its own executor.
 */
class PeerLink(
    private val role: PeerRole,
    private val clock: () -> Long,
    private val listener: Listener,
) {
    interface Listener {
        fun onState(state: PeerState, detail: String)
        /** Client only: a fresh best offset (host - client) and rtt. */
        fun onSync(offsetNanos: Long, rttNanos: Long, exchanges: Int) {}
        fun onMessage(msg: PeerMsg) {}
    }

    val sync = ClockSync()
    private val exec: ScheduledExecutorService = Executors.newScheduledThreadPool(2) { r -> Thread(r, "peer-link").apply { isDaemon = true } }
    @Volatile private var closed = false
    @Volatile private var socket: Socket? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var out: PrintWriter? = null
    @Volatile var port: Int = PeerProtocol.PORT
        private set

    /** HOST: open the port and wait for one client. Pass 0 for an ephemeral port (tests). */
    fun listen(listenPort: Int = PeerProtocol.PORT) {
        exec.execute {
            try {
                val s = ServerSocket(listenPort)
                server = s
                port = s.localPort
                listener.onState(PeerState.WAITING, "等待从机连接,端口 ${s.localPort}")
                val c = s.accept()
                attach(c)
            } catch (t: Throwable) {
                if (!closed) listener.onState(PeerState.LOST, "监听失败:${t.message}")
            }
        }
    }

    /** CLIENT: connect to the host. */
    fun connect(host: String, hostPort: Int = PeerProtocol.PORT) {
        exec.execute {
            try {
                listener.onState(PeerState.WAITING, "正在连接 $host")
                val c = Socket()
                c.connect(InetSocketAddress(host, hostPort), 4_000)
                attach(c)
            } catch (t: Throwable) {
                if (!closed) listener.onState(PeerState.LOST, "连接失败:${t.message}")
            }
        }
    }

    fun send(msg: PeerMsg): Boolean {
        val w = out ?: return false
        return try {
            synchronized(w) { w.println(PeerProtocol.encode(msg)); !w.checkError() }
        } catch (_: Throwable) {
            false
        }
    }

    fun close() {
        closed = true
        try { socket?.close() } catch (_: Throwable) { }
        try { server?.close() } catch (_: Throwable) { }
        exec.shutdownNow()
    }

    private fun attach(c: Socket) {
        c.tcpNoDelay = true
        socket = c
        val w = PrintWriter(c.getOutputStream().bufferedWriter(Charsets.UTF_8), true)
        out = w
        send(PeerMsg.Hello(role.name, PeerProtocol.VERSION))
        listener.onState(PeerState.CONNECTED, "已连接 ${c.inetAddress?.hostAddress}")
        if (role == PeerRole.CLIENT) {
            // A burst first (fast, picks the min-rtt exchange), then a slow refresh for drift.
            for (i in 0 until BURST) exec.schedule({ ping() }, i * BURST_GAP_MS, TimeUnit.MILLISECONDS)
            exec.scheduleWithFixedDelay({ ping() }, REFRESH_S, REFRESH_S, TimeUnit.SECONDS)
        }
        exec.execute { readLoop(c) }
    }

    private fun ping() { if (!closed) send(PeerMsg.Ping(clock())) }

    private fun readLoop(c: Socket) {
        try {
            val r = BufferedReader(InputStreamReader(c.getInputStream(), Charsets.UTF_8))
            while (!closed) {
                val line = r.readLine() ?: break
                val msg = PeerProtocol.decode(line) ?: continue
                when (msg) {
                    is PeerMsg.Ping -> { val t1 = clock(); send(PeerMsg.Pong(msg.t0, t1, clock())) }
                    is PeerMsg.Pong -> {
                        val t3 = clock()
                        sync.addExchange(msg.t0, msg.t1, msg.t2, t3)
                        sync.best?.let { listener.onSync(it.offsetNanos, it.rttNanos, sync.count) }
                    }
                    else -> listener.onMessage(msg)
                }
            }
            if (!closed) listener.onState(PeerState.LOST, "对方已断开")
        } catch (t: Throwable) {
            if (!closed) listener.onState(PeerState.LOST, "连接中断:${t.message}")
        }
    }

    private companion object {
        const val BURST = 12
        const val BURST_GAP_MS = 40L
        const val REFRESH_S = 5L
    }
}

/** This phone's IPv4 addresses on non-loopback interfaces, to show on the host screen. Never throws. */
fun localIpv4Addresses(): List<String> = try {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .mapNotNull { it.hostAddress }
} catch (_: Throwable) {
    emptyList()
}
