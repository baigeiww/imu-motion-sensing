package com.imu.pullup.store

import com.imu.pullup.camera.PoseFrame
import java.io.File
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** CSV helpers. Lines end with "\n". */
object CsvUtil {
    fun escape(cell: String): String {
        val needsQuote = cell.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuote) "\"" + cell.replace("\"", "\"\"") + "\"" else cell
    }

    fun row(cells: List<String>): String = cells.joinToString(",") { escape(it) }
}

/** pose.csv layout: tNanos,inferenceMs, then for each key in [KEYS]: <key>_x,<key>_y,<key>_conf. */
object PoseColumns {
    /** Fixed column order. Must match the 13 keys documented in camera/Framing.kt. */
    val KEYS: List<String> = listOf(
        "nose",
        "left_shoulder", "right_shoulder",
        "left_elbow", "right_elbow",
        "left_wrist", "right_wrist",
        "left_hip", "right_hip",
        "left_knee", "right_knee",
        "left_ankle", "right_ankle",
    )

    fun header(): String {
        val cells = ArrayList<String>()
        cells.add("tNanos")
        cells.add("inferenceMs")
        for (k in KEYS) {
            cells.add(k + "_x")
            cells.add(k + "_y")
            cells.add(k + "_conf")
        }
        return CsvUtil.row(cells)
    }

    /** Missing landmarks give three empty cells. Floats use Kotlin's locale-independent toString. */
    fun row(frame: PoseFrame): String {
        val cells = ArrayList<String>()
        cells.add(frame.tNanos.toString())
        cells.add(frame.inferenceMs.toString())
        for (k in KEYS) {
            val lm = frame.landmarks[k]
            if (lm == null) {
                cells.add(""); cells.add(""); cells.add("")
            } else {
                cells.add(lm.x.toString()); cells.add(lm.y.toString()); cells.add(lm.confidence.toString())
            }
        }
        return CsvUtil.row(cells)
    }
}

object SessionNaming {
    private const val PATTERN = "yyyyMMdd_HHmmss"
    private val NAME_RE = Regex("""\d{8}_\d{6}""")

    /** Local-time folder name for a start time. */
    fun folderName(nowMs: Long, tz: TimeZone = TimeZone.getDefault()): String {
        val f = SimpleDateFormat(PATTERN, Locale.US)
        f.timeZone = tz
        return f.format(Date(nowMs))
    }

    /** Appends _2, _3, ... until [exists] returns false. */
    fun unique(base: String, exists: (String) -> Boolean): String {
        if (!exists(base)) return base
        var i = 2
        while (exists("${base}_$i")) i++
        return "${base}_$i"
    }

    /** Start time encoded in a folder name (a "_N" suffix is ignored), or null if it does not parse. */
    fun parseStartMs(name: String, tz: TimeZone = TimeZone.getDefault()): Long? {
        val base = name.take(15)
        if (!NAME_RE.matches(base)) return null
        return try {
            val f = SimpleDateFormat(PATTERN, Locale.US)
            f.timeZone = tz
            f.isLenient = false
            f.parse(base)?.time
        } catch (e: ParseException) {
            null
        }
    }
}

/** Minimal flat string->string JSON used for meta.json (no org.json so it runs in plain unit tests). */
object MetaJson {
    fun encode(map: Map<String, String>): String {
        val sb = StringBuilder("{\n")
        var first = true
        for ((k, v) in map) {
            if (!first) sb.append(",\n")
            first = false
            sb.append("  ").append(quote(k)).append(": ").append(quote(v))
        }
        sb.append("\n}\n")
        return sb.toString()
    }

    private fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append(String.format("\\u%04x", c.code))
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    /**
     * Decodes a flat JSON object. Strings, numbers, booleans and null become strings (null is dropped).
     * Returns null for text that is not a flat object (corrupt or truncated file).
     */
    fun decode(text: String): Map<String, String>? {
        var i = 0
        val n = text.length
        fun skipWs() { while (i < n && text[i].isWhitespace()) i++ }
        fun parseString(): String? {
            if (i >= n || text[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < n) {
                val c = text[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= n) return null
                        when (text[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > n) return null
                                val code = text.substring(i, i + 4).toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> return null
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return null // unterminated
        }

        skipWs()
        if (i >= n || text[i] != '{') return null
        i++
        val out = LinkedHashMap<String, String>()
        skipWs()
        if (i < n && text[i] == '}') return out
        while (true) {
            skipWs()
            val key = parseString() ?: return null
            skipWs()
            if (i >= n || text[i] != ':') return null
            i++
            skipWs()
            if (i >= n) return null
            if (text[i] == '"') {
                out[key] = parseString() ?: return null
            } else {
                val start = i
                while (i < n && text[i] != ',' && text[i] != '}' && !text[i].isWhitespace()) i++
                val token = text.substring(start, i)
                if (token.isEmpty() || token[0] == '{' || token[0] == '[') return null
                if (token != "null") out[key] = token
            }
            skipWs()
            if (i >= n) return null
            if (text[i] == ',') { i++; continue }
            if (text[i] == '}') return out
            return null
        }
    }
}

/** Folder and zip path rules. */
object StorePaths {
    /** True only if [candidate] is a direct child directory of [root] after resolving symlinks. */
    fun isDirectChild(root: File, candidate: File): Boolean = try {
        val r = root.canonicalFile
        val c = candidate.canonicalFile
        c != r && c.parentFile == r
    } catch (e: Exception) {
        false
    }

    /** Zip entry name: "<folder>/<relative path>" with forward slashes. */
    fun zipEntryName(folderName: String, relativePath: String): String =
        folderName + "/" + relativePath.replace('\\', '/').trimStart('/')
}
