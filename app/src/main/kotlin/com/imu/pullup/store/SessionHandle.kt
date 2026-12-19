package com.imu.pullup.store

import com.imu.pullup.camera.PoseFrame
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Writes one session folder. Thread-safe, never throws; I/O failures are counted in [errorCount].
 * Buffered files are flushed every [FLUSH_SECONDS] s by a daemon thread, so a crash loses at most that much.
 * Files: imu.csv, pose.csv, events.csv, reps.csv, meta.json (video.mp4 is written by the camera module).
 */
class SessionHandle(val dir: File) {
    private val lock = Any()
    private val errors = AtomicInteger(0)
    private val writers = ArrayList<SafeWriter>()
    @Volatile private var closed = false

    val errorCount: Int get() = errors.get()

    private val dirReady: Boolean = try { dir.mkdirs() || dir.isDirectory } catch (e: Exception) { false }

    private val meta = LinkedHashMap<String, String>()

    /** imu.csv, buffered UTF-8. The caller writes its own header and rows ("\n" line ends). */
    val imuCsvWriter: Writer = openWriter("imu.csv", null)

    /** Extra per-sensor CSV (imu_s2.csv ...). The caller writes header and rows; call once per file name. */
    fun csvWriter(name: String): Writer = openWriter(name, null)

    /** Only the path; the camera module writes the file. */
    val videoFile: File = File(dir, "video.mp4")

    private val poseWriter: Writer by lazy { openWriter("pose.csv", PoseColumns.header()) }
    private val eventsWriter: Writer by lazy { openWriter("events.csv", CsvUtil.row(listOf("tNanos", "type", "detail"))) }
    private val repsWriter: Writer by lazy {
        openWriter(
            "reps.csv",
            CsvUtil.row(
                listOf("index", "concentricSec", "eccentricSec", "velocityMps", "romCm", "source", "alerts", "confidence"),
            ),
        )
    }

    private val flusher: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "session-flush").apply { isDaemon = true }
    }

    init {
        if (!dirReady) errors.incrementAndGet()
        synchronized(lock) {
            try {
                val f = File(dir, META_FILE)
                if (f.isFile) MetaJson.decode(f.readText(StandardCharsets.UTF_8))?.let { meta.putAll(it) }
            } catch (e: Exception) {
                errors.incrementAndGet()
            }
        }
        try {
            flusher.scheduleWithFixedDelay({ flush() }, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS)
        } catch (e: Exception) {
            errors.incrementAndGet()
        }
    }

    /** One row per frame; see [PoseColumns] for the column order. */
    fun writePose(frame: PoseFrame) {
        if (closed) return
        try {
            poseWriter.write(PoseColumns.row(frame) + "\n")
        } catch (e: Exception) {
            errors.incrementAndGet()
        }
    }

    fun writeEvent(tNanos: Long, type: String, detail: String) {
        if (closed) return
        try {
            eventsWriter.write(CsvUtil.row(listOf(tNanos.toString(), type, detail)) + "\n")
        } catch (e: Exception) {
            errors.incrementAndGet()
        }
    }

    /** Columns: index,concentricSec,eccentricSec,velocityMps,romCm,source,alerts('|' joined),confidence. */
    fun writeRep(row: com.imu.pullup.RepRow) {
        if (closed) return
        try {
            val cells = listOf(
                row.index.toString(),
                row.concentricSec.toString(),
                row.eccentricSec.toString(),
                row.velocityMps.toString(),
                row.romCm.toString(),
                row.sourceLabel,
                row.alerts.joinToString("|"),
                row.confidence.toString(),
            )
            repsWriter.write(CsvUtil.row(cells) + "\n")
        } catch (e: Exception) {
            errors.incrementAndGet()
        }
    }

    /** Merges pairs into meta.json and rewrites it atomically (temp file, then rename). Still allowed after [close]. */
    fun updateMeta(vararg pairs: Pair<String, String>) {
        synchronized(lock) {
            try {
                for ((k, v) in pairs) meta[k] = v
                val tmp = File(dir, "$META_FILE.tmp")
                val target = File(dir, META_FILE)
                tmp.writeText(MetaJson.encode(meta), StandardCharsets.UTF_8)
                try {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (e: Exception) {
                    if (!tmp.renameTo(target)) throw e
                }
            } catch (e: Exception) {
                errors.incrementAndGet()
            }
        }
    }

    fun flush() {
        try {
            val snapshot = synchronized(lock) { writers.toList() }
            for (w in snapshot) w.flush()
        } catch (e: Exception) {
            errors.incrementAndGet()
        }
    }

    /** Idempotent. Flushes and closes all files. */
    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        try { flusher.shutdown() } catch (e: Exception) { }
        val snapshot = synchronized(lock) { writers.toList() }
        for (w in snapshot) w.close()
    }

    private fun openWriter(name: String, header: String?): Writer {
        val file = File(dir, name)
        return try {
            val isNew = !file.exists() || file.length() == 0L
            val out = BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), StandardCharsets.UTF_8), BUFFER_CHARS)
            val w = SafeWriter(out, lock, errors)
            synchronized(lock) { writers.add(w) }
            if (header != null && isNew) w.write(header + "\n")
            w
        } catch (e: Exception) {
            errors.incrementAndGet()
            SafeWriter(null, lock, errors) // discards everything
        }
    }

    private companion object {
        const val META_FILE = "meta.json"
        const val FLUSH_SECONDS = 2L
        const val BUFFER_CHARS = 16 * 1024
    }
}

/** Writer that serialises access on a shared lock and turns exceptions into a counter. A null inner discards. */
internal class SafeWriter(
    private var inner: Writer?,
    private val sharedLock: Any,
    private val errors: AtomicInteger,
) : Writer() {
    override fun write(cbuf: CharArray, off: Int, len: Int) = guard { it.write(cbuf, off, len) }

    override fun write(str: String, off: Int, len: Int) = guard { it.write(str, off, len) }

    override fun flush() = guard { it.flush() }

    override fun close() {
        synchronized(sharedLock) {
            val w = inner ?: return
            inner = null
            try {
                w.flush()
                w.close()
            } catch (e: Exception) {
                errors.incrementAndGet()
            }
        }
    }

    private inline fun guard(op: (Writer) -> Unit) {
        synchronized(sharedLock) {
            val w = inner ?: return
            try {
                op(w)
            } catch (e: Exception) {
                errors.incrementAndGet()
            }
        }
    }
}
