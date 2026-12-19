package com.imu.pullup.eval

import com.imu.pullup.core.AlertType
import java.io.File

internal data class SetKey(val session: String, val number: Int)
internal data class Label(
    val actual: Int, val rpe: Double, val failure: Boolean, val subject: String,
    // A present key with an empty set means explicitly standard.
    val forms: MutableMap<Int, Set<AlertType>> = mutableMapOf(),
)

internal fun File.input(): File {
    require(isFile) { "$this 第 1 行，缺少输入文件" }
    return this
}

internal class Row(val file: File, val line: Int, private val cells: List<String>) {
    operator fun get(i: Int) = cells[i].trim()
    fun fail(reason: String): Nothing = error("$file 第 $line 行，$reason")
    fun integer(i: Int, min: Int = 1) = get(i).toIntOrNull()?.takeIf { it >= min }
        ?: fail("第 ${i + 1} 列应为大于等于 $min 的整数")
    fun number(i: Int) = get(i).toDoubleOrNull()?.takeIf { it.isFinite() }
        ?: fail("第 ${i + 1} 列需要有效数值")
    fun key() = SetKey(get(0).ifEmpty { fail("会话名为空") }, integer(1))
}

// Notes and live event details can contain commas, doubled quotes and newlines.
internal fun File.rows(header: String, consume: Row.() -> Unit) = input().bufferedReader().use { reader ->
    val columns = header.split(',').size
    if (reader.readLine()?.removePrefix("\uFEFF") != header) error("$this 第 1 行，表头应为 $header")
    var line = 1
    while (true) {
        var text = reader.readLine() ?: break
        val start = ++line
        val cells = mutableListOf<String>()
        val row = Row(this, start, cells)
        var i = 0
        while (true) {
            val cell = StringBuilder()
            if (text.getOrNull(i) == '"') {
                i++
                while (true) {
                    if (i == text.length) {
                        text = reader.readLine() ?: row.fail("引号未闭合")
                        line++
                        i = 0
                        cell.append('\n')
                    } else if (text[i++] != '"') {
                        cell.append(text[i - 1])
                    } else if (text.getOrNull(i) == '"') {
                        cell.append('"')
                        i++
                    } else break
                }
            } else {
                while (i < text.length && text[i] != ',') {
                    if (text[i] == '"') row.fail("字段中的双引号需要转义")
                    cell.append(text[i++])
                }
            }
            cells.add(cell.toString())
            if (i == text.length) break
            if (text[i++] != ',') row.fail("闭引号后应为逗号或行尾")
        }
        if (cells.size != columns) row.fail("应有 $columns 列，实际 ${cells.size} 列")
        row.consume()
    }
}

internal fun labels(dir: File, sessions: Set<String>): Map<SetKey, Label> {
    val result = linkedMapOf<SetKey, Label>()
    dir.resolve("sets.csv").rows("session,set,planned_reps,actual_reps,rpe,to_failure,subject,notes") {
        val key = key()
        if (key.session !in sessions) fail("找不到会话目录 ${key.session}")
        if (key in result) fail("重复的会话和组号")
        integer(2, 0)
        val rpe = number(4)
        if (rpe !in 0.0..10.0) fail("rpe 应在 0 到 10 之间")
        if (get(5) !in listOf("0", "1")) fail("to_failure 应为 0 或 1")
        result[key] = Label(integer(3, 0), rpe, get(5) == "1", get(6))
    }
    dir.resolve("reps.csv").rows("session,set,rep_index,form_label,notes") {
        val forms = result[key()]?.forms ?: fail("sets.csv 中没有对应的会话和组号")
        val index = integer(2)
        val type = get(3)
        val previous = forms[index]
        val standard = type == "standard"
        if (previous != null && previous.isEmpty() != standard) fail("同一动作不能同时标为 standard 和异常")
        forms[index] = if (standard) emptySet() else {
            val fault = AlertType.entries.firstOrNull { it.name.lowercase() == type }
                ?: fail("未知 form_label $type")
            previous.orEmpty() + fault
        }
    }
    return result
}

internal fun checkLiveFiles(dir: File) {
    // The recorder creates these lazily, so a 0-rep session has neither; no metric reads them.
    if (dir.resolve("reps.csv").isFile) dir.resolve("reps.csv").rows("index,concentricSec,eccentricSec,velocityMps,romCm,source,alerts,confidence") {
        integer(0)
        for (i in 1..4) number(i)
        if (get(5).isEmpty() || number(7) !in 0.0..1.0) fail("来源为空或置信度超出范围")
    }
    if (dir.resolve("events.csv").isFile) dir.resolve("events.csv").rows("tNanos,type,detail") {
        if (get(0).toLongOrNull() == null || get(1).isEmpty()) fail("事件时间或类型无效")
    }
}

// Only the flat string dictionary emitted by the recorder is accepted.
internal fun outputHz(file: File): Double {
    val text = file.input().readText().removePrefix("\uFEFF")
    var i = 0
    fun fail(reason: String = "需要由字符串键值组成的 JSON 对象"): Nothing {
        val line = 1 + text.take(i).count { it == '\n' }
        error("$file 第 $line 行，$reason")
    }
    fun take(c: Char): Boolean {
        while (i < text.length && text[i] in " \t\r\n") i++
        if (text.getOrNull(i) != c) return false
        i++
        return true
    }
    fun string(): String {
        if (!take('"')) fail()
        val value = StringBuilder()
        while (i < text.length) {
            val c = text[i++]
            if (c == '"') return value.toString()
            if (c < ' ') { i--; fail() }
            if (c != '\\') value.append(c) else {
                when (val e = text.getOrNull(i++) ?: fail()) {
                    '"', '\\', '/' -> value.append(e)
                    'b' -> value.append('\b')
                    'f' -> value.append('\u000c')
                    'n' -> value.append('\n')
                    'r' -> value.append('\r')
                    't' -> value.append('\t')
                    'u' -> {
                        var code = 0
                        repeat(4) {
                            code = code * 16 + (text.getOrNull(i)?.digitToIntOrNull(16) ?: fail())
                            i++
                        }
                        value.append(code.toChar())
                    }
                    else -> fail()
                }
            }
        }
        fail()
    }
    val keys = mutableSetOf<String>()
    var hz = 100.0
    if (!take('{')) fail()
    if (!take('}')) {
        do {
            val key = string()
            if (!keys.add(key)) fail("重复的键 $key")
            if (!take(':')) fail()
            val value = string()
            if (key == "configOutputHz") {
                hz = value.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
                    ?: fail("configOutputHz 应为正数")
            }
        } while (take(','))
        if (!take('}')) fail()
    }
    if (text.substring(i).isNotBlank()) {
        while (text[i].isWhitespace()) i++
        fail()
    }
    return hz
}
