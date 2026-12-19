package com.imu.pullup.store

import android.content.Context
import com.imu.pullup.SessionSummary
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Session folders under the app's external files dir (falls back to internal storage). */
class SessionStore(context: Context) {
    private val appContext: Context = context.applicationContext ?: context
    private val createLock = Any()

    val root: File = (appContext.getExternalFilesDir("sessions") ?: File(appContext.filesDir, "sessions"))
        .also { try { it.mkdirs() } catch (e: Exception) { } }

    /** Creates yyyyMMdd_HHmmss (local time; "_2", "_3" ... if that name exists) and records startedAtMs. */
    fun create(nowMs: Long = System.currentTimeMillis()): SessionHandle = synchronized(createLock) {
        try { root.mkdirs() } catch (e: Exception) { }
        val name = SessionNaming.unique(SessionNaming.folderName(nowMs)) { File(root, it).exists() }
        val dir = File(root, name)
        try { dir.mkdirs() } catch (e: Exception) { }
        SessionHandle(dir).also { it.updateMeta("startedAtMs" to nowMs.toString()) }
    }

    /** Newest first. Corrupt or partial folders are still listed. Never throws. */
    fun list(): List<SessionSummary> {
        val dirs = try {
            root.listFiles { f -> f.isDirectory }?.toList().orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        val out = ArrayList<SessionSummary>()
        for (d in dirs) {
            try {
                out.add(summarise(d))
            } catch (e: Exception) {
                out.add(SessionSummary(d.name, d, 0L, null, null, hasVideo = false, hasImu = false))
            }
        }
        return out.sortedWith(compareByDescending<SessionSummary> { it.startedAtMs }.thenByDescending { it.name })
    }

    private fun summarise(d: File): SessionSummary {
        val meta: Map<String, String> = try {
            val f = File(d, "meta.json")
            if (f.isFile) MetaJson.decode(f.readText(StandardCharsets.UTF_8)).orEmpty() else emptyMap()
        } catch (e: Exception) {
            emptyMap()
        }
        val started = meta["startedAtMs"]?.toLongOrNull()
            ?: SessionNaming.parseStartMs(d.name)
            ?: d.lastModified()
        val duration = meta["durationSec"]?.let { it.toIntOrNull() ?: it.toDoubleOrNull()?.toInt() }
        val reps = meta["repCount"]?.toIntOrNull()
        return SessionSummary(
            name = d.name,
            dir = d,
            startedAtMs = started,
            durationSec = duration,
            repCount = reps,
            poseBackend = meta["poseBackend"],
            hasVideo = File(d, "video.mp4").let { it.isFile && it.length() > 0 },
            hasImu = File(d, "imu.csv").let { it.isFile && it.length() > 0 },
            taskId = meta["taskId"]?.takeIf { it.isNotBlank() } ?: "pullup",
            label = meta["label"].orEmpty(),
        )
    }

    /** Deletes a session folder; refuses anything that is not a direct child of [root]. */
    fun delete(dir: File) {
        try {
            if (!StorePaths.isDirectChild(root, dir)) return
            dir.deleteRecursively()
        } catch (e: Exception) {
            // ignore
        }
    }

    /**
     * Zips the folder into cacheDir/exports/<name>.zip (overwritten) and returns it.
     * Blocking disk work: call off the main thread. Throws IOException if the folder is outside [root] or I/O fails.
     */
    @Throws(IOException::class)
    fun exportZip(dir: File): File {
        if (!StorePaths.isDirectChild(root, dir)) throw IOException("not a session folder: ${dir.path}")
        val exports = File(appContext.cacheDir, "exports")
        if (!exports.isDirectory && !exports.mkdirs()) throw IOException("cannot create ${exports.path}")
        val zip = File(exports, dir.name + ".zip")
        if (zip.exists()) zip.delete()
        ZipOutputStream(zip.outputStream().buffered()).use { zos ->
            val buf = ByteArray(32 * 1024)
            for (f in dir.walkTopDown()) {
                if (!f.isFile || f.name.endsWith(".tmp")) continue
                val rel = f.relativeTo(dir).path
                zos.putNextEntry(ZipEntry(StorePaths.zipEntryName(dir.name, rel)))
                FileInputStream(f).use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        zos.write(buf, 0, n)
                    }
                }
                zos.closeEntry()
            }
        }
        return zip
    }
}
