package com.imu.pullup.task

import com.imu.pullup.camera.PoseFrame
import com.imu.pullup.core.ImuSample
import com.imu.pullup.core.SessionCsv
import com.imu.pullup.store.SessionHandle

/**
 * One running session = shared storage ([SessionHandle], imu.csv) + the chosen [SportTask].
 * This is the base-layer rule "what is always written, whatever the sport":
 *  - every valid IMU sample goes to imu.csv before the task sees it,
 *  - every RAW pose frame goes to pose.csv; the task gets the processed (smoothed) frame,
 *  - meta.json carries taskId / taskName / label / notes plus whatever the task adds.
 * Pure JVM (no Android classes) so it is unit-testable. Engine thread only.
 */
class SessionRun(
    val handle: SessionHandle,
    val task: SportTask,
    val label: String = "",
    val notes: String = "",
) {
    val csv: SessionCsv = SessionCsv(handle.imuCsvWriter)
    private var imuRows = 0L
    private var poseRows = 0L
    private var ended = false

    private val primaryStats = ImuStats()
    private var marks = 0
    private val primaryTaps = TapDetector()
    private val extraTaps = HashMap<String, TapDetector>()
    private val extras = LinkedHashMap<String, Pair<SessionCsv, ImuStats>>()

    init {
        handle.updateMeta(
            "taskId" to task.info.id,
            "taskName" to task.info.displayName,
            "label" to label,
            "notes" to notes,
        )
    }

    /** Returns false if the sample was invalid and skipped (a bad packet must never stop the session). */
    fun onImu(sample: ImuSample): Boolean {
        if (ended || !isUsable(sample)) return false
        csv.write(sample)
        imuRows++
        primaryStats.add(sample)
        primaryTaps.onSample(sample)?.let { handle.writeEvent(sample.tNanos, "tap", "s1 jerk=%.1fg".format(java.util.Locale.US, it)) }
        task.onImu(sample)
        return true
    }

    /** Same rule as core's internal ImuSample.valid(): three finite values per vector. */
    private fun isUsable(s: ImuSample) =
        listOf(s.accG, s.gyroDps, s.angleDeg).all { v -> v.size == 3 && v.all(Float::isFinite) }

    fun onPose(raw: PoseFrame, processed: PoseFrame) {
        if (ended) return
        handle.writePose(raw)
        poseRows++
        task.onPose(processed)
    }

    private val rawWriters = HashMap<String, java.io.Writer>()
    private val rawCount = HashMap<String, Int>()

    /**
     * One line per BLE notification callback, BEFORE parsing: `cbId,tNanos,nBytes,hex`. tNanos is the callback-entry
     * time (elapsedRealtimeNanos). With it, offline code can attribute every byte to a callback and re-time the samples
     * (see docs/reports/signal-recording-review.md section 1). Write errors are swallowed: never hurt the main stream.
     */
    fun onRaw(slot: String, tNanos: Long, data: ByteArray) {
        if (ended) return
        try {
            val w = rawWriters.getOrPut(slot) {
                handle.csvWriter("raw_$slot.csv").also { it.write("cbId,tNanos,nBytes,hex\n") }
            }
            val id = (rawCount[slot] ?: 0)
            rawCount[slot] = id + 1
            val sb = StringBuilder(data.size * 2 + 32)
            sb.append(id).append(',').append(tNanos).append(',').append(data.size).append(',')
            for (b in data) sb.append(String.format("%02x", b.toInt() and 0xFF))
            sb.append('\n')
            w.write(sb.toString())
        } catch (_: Throwable) {
        }
    }

    /** Auto-detected taps so far per slot, e.g. "s1 3 · s2 3". */
    fun tapSummary(): String = "s1 ${primaryTaps.count}" + extraTaps.entries.sortedBy { it.key }.joinToString("") { " · ${it.key} ${it.value.count}" }

    fun onTick(nowNanos: Long) {
        if (!ended) task.onTick(nowNanos)
    }

    /** A sample from an additional sensor: own CSV (opened on first use), own quality stats; the task may ignore it. */
    fun onExtraImu(slot: String, sample: ImuSample): Boolean {
        if (ended || slot == com.imu.pullup.ble.SensorSlots.PRIMARY || !isUsable(sample)) return false
        val (c, stats) = extras.getOrPut(slot) {
            SessionCsv(handle.csvWriter(com.imu.pullup.ble.SensorSlots.csvName(slot))) to ImuStats()
        }
        c.write(sample)
        stats.add(sample)
        extraTaps.getOrPut(slot) { TapDetector() }.onSample(sample)?.let { handle.writeEvent(sample.tNanos, "tap", "$slot jerk=%.1fg".format(java.util.Locale.US, it)) }
        task.onExtraImu(slot, sample)
        return true
    }

    /** A human marker (sync tap, stroke label ...) in events.csv on the shared clock. Returns its number. */
    fun mark(tNanos: Long, text: String): Int {
        if (ended) return marks
        marks++
        handle.writeEvent(tNanos, "mark", if (text.isBlank()) "#$marks" else "#$marks $text")
        return marks
    }

    fun setLabel(label: String, notes: String) {
        handle.updateMeta("label" to label, "notes" to notes)
    }

    /** Ends the task, then stores duration and the task summary. Idempotent: the second call returns null. */
    fun finish(durationSec: Int, extraMeta: Map<String, String> = emptyMap()): TaskSummary? {
        if (ended) return null
        val summary = try {
            task.end()
        } catch (t: Throwable) {
            handle.writeEvent(0L, "error", "task end: ${t.javaClass.simpleName} ${t.message}")
            TaskSummary(repCount = null)
        }
        ended = true
        val pairs = ArrayList<Pair<String, String>>()
        pairs += "durationSec" to durationSec.toString()
        pairs += "poseRows" to poseRows.toString()
        pairs += "marks" to marks.toString()
        pairs += "autoTaps" to primaryTaps.count.toString()
        for ((slot, n) in rawCount) pairs += "raw_${slot}_callbacks" to n.toString()
        for ((slot, d) in extraTaps) pairs += "${slot}_autoTaps" to d.count.toString()
        pairs += primaryStats.meta("")
        for ((slot, e) in extras) pairs += e.second.meta("${slot}_")
        summary.repCount?.let { pairs += "repCount" to it.toString() }
        for ((k, v) in summary.meta) pairs += k to v
        for ((k, v) in extraMeta) pairs += k to v
        handle.updateMeta(*pairs.toTypedArray())
        return summary
    }
}

/** Per-sensor data-quality counters stored in meta.json (clipping and packet gaps show up here). */
class ImuStats {
    var rows = 0L; private set
    private var maxAcc = 0f
    private var maxGyro = 0f
    private var last = 0L
    private var maxGap = 0L
    private var gaps = 0L

    fun add(s: ImuSample) {
        rows++
        for (v in s.accG) maxAcc = maxOf(maxAcc, kotlin.math.abs(v))
        for (v in s.gyroDps) maxGyro = maxOf(maxGyro, kotlin.math.abs(v))
        if (last != 0L) {
            val gap = s.tNanos - last
            if (gap > maxGap) maxGap = gap
            if (gap > GAP_NANOS) gaps++
        }
        last = s.tNanos
    }

    fun meta(prefix: String): List<Pair<String, String>> = listOf(
        "${prefix}imuRows" to rows.toString(),
        "${prefix}imuMaxAbsAccG" to maxAcc.toString(),
        "${prefix}imuMaxAbsGyroDps" to maxGyro.toString(),
        "${prefix}imuMaxGapMs" to (maxGap / 1_000_000L).toString(),
        "${prefix}imuGapsOver30ms" to gaps.toString(),
    )

    private companion object { const val GAP_NANOS = 30_000_000L }
}

/**
 * Automatic impact (racket tap / clap) detector: the sample-to-sample change of the acceleration vector
 * ("jerk") exceeds [THRESHOLD_G]. Events are only LOGGED to events.csv (type "tap") so alignment needs no
 * manual marking; false hits from fast strokes are expected and are filtered offline.
 * Tunable kept here because :core must not be edited by this task (move to Config.kt later).
 */
class TapDetector {
    var count = 0
        private set
    private var prev: FloatArray? = null
    private var lastTap = -1L

    /** Returns the jerk in g when this sample starts a new impact, else null. */
    fun onSample(s: ImuSample): Float? {
        val p = prev
        prev = s.accG
        if (p == null) return null
        val dx = s.accG[0] - p[0]; val dy = s.accG[1] - p[1]; val dz = s.accG[2] - p[2]
        val jerk = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
        if (jerk < THRESHOLD_G || (lastTap >= 0 && s.tNanos - lastTap < MIN_GAP_NANOS)) return null
        lastTap = s.tNanos
        count++
        return jerk
    }

    companion object {
        const val THRESHOLD_G = 2.5f
        const val MIN_GAP_NANOS = 150_000_000L
    }
}
