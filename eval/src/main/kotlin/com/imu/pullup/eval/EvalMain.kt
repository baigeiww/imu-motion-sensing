package com.imu.pullup.eval

import com.imu.pullup.core.*
import java.io.File
import java.io.LineNumberReader
import kotlin.system.exitProcess

internal enum class Mode { FUSED, IMU_ONLY, VISION_ONLY }

internal class DetectedSet {
    val reps = mutableMapOf<Int, RepMetrics>()
    val alerts = mutableMapOf<Int, MutableSet<AlertType>>()
    var last: FatigueUpdate? = null
}

internal data class SetResult(
    val mode: Mode, val key: SetKey, val hz: Double, val label: Label?, val detected: DetectedSet,
) {
    val counted = detected.reps.size
    val error = label?.let { counted - it.actual }
    fun count(source: Source) = detected.reps.values.count { it.source == source }
}

private fun replay(file: File, config: Config, mode: Mode): List<DetectedSet> {
    val sets = mutableListOf<DetectedSet>()
    val engine = RepEngine(config) { event ->
        when (event) {
            is RepCompleted -> {
                if (event.index == 1) sets.add(DetectedSet())
                sets.last().reps[event.index] = event.metrics
            }
            is Alert -> sets.last().alerts.getOrPut(event.repIndex) { mutableSetOf() }.add(event.type)
            is FatigueUpdate -> sets.last().last = event
        }
    }
    LineNumberReader(file.input().reader()).use { reader ->
        try {
            SessionCsv.read(reader, { sample ->
                if (mode != Mode.VISION_ONLY) engine.onImu(sample)
            }, { frame ->
                if (mode != Mode.IMU_ONLY) engine.onVision(frame)
            })
        } catch (e: IllegalArgumentException) {
            val line = reader.lineNumber.coerceAtLeast(1)
            error("$file 第 $line 行，${if (line == 1) "会话表头错误" else "无效的传感器或视觉数据"}")
        }
    }
    engine.flush()
    return sets
}

internal fun evaluate(root: File, labelsDir: File, output: File): List<SetResult> {
    val excluded = setOf(labelsDir.canonicalFile, output.canonicalFile)
    val sessions = root.listFiles()?.filter { it.isDirectory && it.canonicalFile !in excluded }
        ?.sortedBy { it.name } ?: error("$root 第 1 行，找不到或无法读取会话目录")
    require(sessions.isNotEmpty()) { "$root 第 1 行，没有会话子目录" }
    val labels = labels(labelsDir, sessions.map { it.name }.toSet())
    val bySession = labels.keys.groupBy { it.session }
    val results = mutableListOf<SetResult>()
    for (dir in sessions) {
        val config = Config(outputHz = outputHz(dir.resolve("meta.json")))
        checkLiveFiles(dir)
        val numbered = bySession[dir.name].orEmpty().map { it.number }
        for (mode in Mode.entries) {
            val sets = replay(dir.resolve("imu.csv"), config, mode)
            for (number in (numbered + (1..sets.size)).toSortedSet()) {
                val key = SetKey(dir.name, number)
                val detected = sets.getOrNull(number - 1) ?: DetectedSet()
                results.add(SetResult(mode, key, config.outputHz, labels[key], detected))
            }
        }
    }
    writeReport(results, output)
    return results
}

internal fun runCli(args: Array<String>, stderr: (String) -> Unit): Int = try {
    require(args.size == 3) { "用法 EvalMainKt <会话根目录> <标注目录> <输出目录>" }
    evaluate(File(args[0]), File(args[1]), File(args[2]))
    0
} catch (e: Exception) {
    stderr("评估失败，${e.message ?: "请检查文件内容和目录权限"}")
    2
}

fun main(args: Array<String>) {
    exitProcess(runCli(args, System.err::println))
}
