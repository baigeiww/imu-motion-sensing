package com.imu.pullup.camera.remote

/**
 * Tiny JSON reader (org.json is not on the plain-JVM unit-test classpath).
 * Values: Map<String, Any?>, List<Any?>, String, Boolean, null, Long (integral literal), Double.
 * Also accepts the non-standard NaN / Infinity / -Infinity that Python's json.dumps can emit.
 * Returns null on any malformed input; never throws.
 */
internal object MiniJson {
    private class Fail : Exception()

    /** Returns the parsed value, or [FAILED] if malformed (a JSON null parses to null). */
    fun parse(text: String): Any? {
        return try {
            val r = Reader(text)
            r.skipWs()
            val v = r.value(0)
            r.skipWs()
            if (!r.atEnd()) FAILED else v
        } catch (_: Fail) {
            FAILED
        } catch (_: RuntimeException) {
            FAILED
        }
    }

    val FAILED = Any()

    /** Parse and require a top-level object; null otherwise. */
    @Suppress("UNCHECKED_CAST")
    fun parseObject(text: String): Map<String, Any?>? = parse(text) as? Map<String, Any?>

    private class Reader(val s: String) {
        var i = 0
        fun atEnd() = i >= s.length
        fun skipWs() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        fun value(depth: Int): Any? {
            if (depth > 32 || atEnd()) throw Fail()
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                'N' -> lit("NaN", Double.NaN)
                'I' -> lit("Infinity", Double.POSITIVE_INFINITY)
                else -> if (c == '-' || c in '0'..'9') num() else throw Fail()
            }
        }

        private fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw Fail()
            i += word.length
            return v
        }

        private fun num(): Any {
            if (s.startsWith("-Infinity", i)) {
                i += 9
                return Double.NEGATIVE_INFINITY
            }
            val st = i
            while (i < s.length && s[i] in "+-0123456789.eE") i++
            val t = s.substring(st, i)
            if (t.isEmpty()) throw Fail()
            if (t.none { it == '.' || it == 'e' || it == 'E' }) {
                t.toLongOrNull()?.let { return it }
            }
            return t.toDoubleOrNull() ?: throw Fail()
        }

        private fun str(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) throw Fail()
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (atEnd()) throw Fail()
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw Fail()
                                val code = s.substring(i, i + 4).toIntOrNull(16) ?: throw Fail()
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> throw Fail()
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            skipWs()
            if (!atEnd() && s[i] == ']') { i++; return out }
            while (true) {
                skipWs()
                out.add(value(depth + 1))
                skipWs()
                if (atEnd()) throw Fail()
                when (s[i++]) {
                    ',' -> continue
                    ']' -> return out
                    else -> throw Fail()
                }
            }
        }

        private fun obj(depth: Int): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            skipWs()
            if (!atEnd() && s[i] == '}') { i++; return out }
            while (true) {
                skipWs()
                if (atEnd() || s[i] != '"') throw Fail()
                val k = str()
                skipWs()
                if (atEnd() || s[i++] != ':') throw Fail()
                skipWs()
                out[k] = value(depth + 1)
                skipWs()
                if (atEnd()) throw Fail()
                when (s[i++]) {
                    ',' -> continue
                    '}' -> return out
                    else -> throw Fail()
                }
            }
        }
    }
}
