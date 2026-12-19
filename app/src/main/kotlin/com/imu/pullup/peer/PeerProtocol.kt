package com.imu.pullup.peer

/** One text line per message, space separated; a free-text tail (label/text) is the last field. */
sealed class PeerMsg {
    data class Hello(val role: String, val appVersion: Int) : PeerMsg()
    data class Ping(val t0: Long) : PeerMsg()
    /** t1 = host receive time, t2 = host send time (host clock); t0 echoed. */
    data class Pong(val t0: Long, val t1: Long, val t2: Long) : PeerMsg()
    /** Start recording when the HOST clock reads [hostStartNanos]; [groupId] pairs the two sessions. */
    data class Start(val hostStartNanos: Long, val groupId: String, val label: String) : PeerMsg()
    data class Stop(val groupId: String) : PeerMsg()
    data class Mark(val hostNanos: Long, val text: String) : PeerMsg()
}

object PeerProtocol {
    const val PORT = 8890
    const val VERSION = 1

    fun encode(m: PeerMsg): String = when (m) {
        is PeerMsg.Hello -> "HELLO ${m.role} ${m.appVersion}"
        is PeerMsg.Ping -> "PING ${m.t0}"
        is PeerMsg.Pong -> "PONG ${m.t0} ${m.t1} ${m.t2}"
        is PeerMsg.Start -> "START ${m.hostStartNanos} ${m.groupId} ${m.label.replace('\n', ' ')}"
        is PeerMsg.Stop -> "STOP ${m.groupId}"
        is PeerMsg.Mark -> "MARK ${m.hostNanos} ${m.text.replace('\n', ' ')}"
    }

    /** Null for anything malformed: a bad line must never break the link. */
    fun decode(line: String): PeerMsg? = try {
        val p = line.trim().split(' ', limit = 4)
        when (p[0]) {
            "HELLO" -> PeerMsg.Hello(p[1], p[2].toInt())
            "PING" -> PeerMsg.Ping(p[1].toLong())
            "PONG" -> { val q = line.trim().split(' '); PeerMsg.Pong(q[1].toLong(), q[2].toLong(), q[3].toLong()) }
            "START" -> PeerMsg.Start(p[1].toLong(), p[2], p.getOrElse(3) { "" })
            "STOP" -> PeerMsg.Stop(p[1])
            "MARK" -> { val q = line.trim().split(' ', limit = 3); PeerMsg.Mark(q[1].toLong(), q.getOrElse(2) { "" }) }
            else -> null
        }
    } catch (_: Exception) {
        null
    }
}
