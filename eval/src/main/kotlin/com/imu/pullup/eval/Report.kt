package com.imu.pullup.eval

import com.imu.pullup.core.Source
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.util.Locale

private const val SMALL_N = 5

private fun List<Int>.mean() = takeIf { it.isNotEmpty() }?.average()
private fun csvCell(v: Any?): String {
    val s = v?.toString() ?: "n/a"
    return if (s.any { it in ",\"\r\n" }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}

private fun StringBuilder.csv(vararg values: Any?) = appendLine(values.joinToString(",", transform = ::csvCell))

private fun StringBuilder.row(vararg values: Any?) {
    appendLine(values.joinToString(" | ", "| ", " |") {
        when (it) {
            null -> "n/a"
            is Double -> String.format(Locale.ROOT, "%.4f", it)
            else -> it.toString().replace("\\", "\\\\").replace("|", "\\|").replace('\n', ' ')
        }
    })
}

private fun StringBuilder.table(vararg columns: String) {
    row(*columns)
    row(*Array(columns.size) { "---" })
}

private fun Map<Int, Set<*>>.byRep() = toSortedMap().entries.joinToString(";") { (i, types) ->
    "$i=" + types.joinToString("+").ifEmpty { "standard" }
}

private fun perSet(results: List<SetResult>) = buildString {
    appendLine("config,session,set,subject,configOutputHz,actual_reps,counted,error,rpe,to_failure," +
        "index0to100,velocityLossPct,confirmed,imu_only,vision_only,labels,alerts,suspected")
    for (s in results) {
        val label = s.label
        val d = s.detected
        csv(s.mode.name.lowercase(), s.key.session, s.key.number, label?.subject.orEmpty(), s.hz,
            label?.actual, s.counted, s.error, label?.rpe, label?.let { if (it.failure) 1 else 0 },
            d.last?.index0to100, d.last?.velocityLossPct,
            s.count(Source.CONFIRMED), s.count(Source.IMU_ONLY), s.count(Source.VISION_ONLY),
            label?.forms?.byRep(), d.alerts.byRep(),
            d.reps.mapValues { it.value.suspected }.filterValues { it.isNotEmpty() }.byRep())
    }
}

private val Stats.scope get() = if (subject == null) "overall" else "subject"
private val Stats.name get() = mode.name.lowercase()
private val Stats.who get() = subject.orEmpty()

private fun counting(stats: List<Stats>) = buildString {
    appendLine("scope,subject,config,n,mae,exact_rate,within_one_rate,over,under,large_errors,unlabelled_sets," +
        "source_n,confirmed,confirmed_share,imu_only,imu_only_share,vision_only,vision_only_share")
    for (s in stats) with(s) {
        csv(scope, who, name, n, mae, exact, within, over, under, large.size, unlabelled, reps,
            sources[Source.CONFIRMED], share(Source.CONFIRMED), sources[Source.IMU_ONLY], share(Source.IMU_ONLY),
            sources[Source.VISION_ONLY], share(Source.VISION_ONLY))
    }
}

private fun alerts(stats: List<Stats>) = buildString {
    appendLine("scope,subject,config,type,labelled_n,predicted_n,positive_n,tp,fp,fn,precision,recall,f1," +
        "suspected_only,standard_n,false_alert_reps,false_alert_rate,total_faults,total_suspected_only")
    for (s in stats) with(s.forms) {
        for ((type, c) in faults) with(c) {
            csv(s.scope, s.who, s.name, type, labelled, tp + fp, tp + fn, tp, fp, fn, precision, recall, f1,
                c.suspectedOnly, standard, falseAlerts, falseRate, faultCount, s.forms.suspectedOnly)
        }
    }
}

private fun fatigue(stats: List<Stats>) = buildString {
    appendLine("scope,subject,config,n,index_rho,velocity_loss_rho,failure_n,failure_mean,other_n,other_mean,small_n")
    for (s in stats) with(s) {
        csv(scope, who, name, fatigueN, indexRho, lossRho, failure.size, failure.mean(),
            other.size, other.mean(), fatigueN < SMALL_N)
    }
}

private fun summary(stats: List<Stats>) = buildString {
    appendLine("# 引体向上离线评估\n")
    appendLine("同一会话按原始顺序分别回放融合（fused）、仅惯性（imu_only）和仅视觉（vision_only）数据。各配置按动作序号重回 1 分组。整组漏检或多检会使后续组号错位，需结合视频复核。\n")
    appendLine("计数以 sets.csv 为准，未检出的标注组计零次。动作按会话、组号和动作序号匹配，只评价 reps.csv 中已标注的动作。一个动作可有多项异常。仅疑似的异常计入漏报。空白受试者只计入总体。\n")
    appendLine("比例以小数表示。分母为零、秩无变化或缺少观测时显示 n/a。样本量小于 $SMALL_N 时，各项结果仅供描述，相关系数没有解释意义。\n")
    for ((subject, group) in stats.groupBy { it.subject }) {
        appendLine("## ${subject?.let { "受试者 " + it.replace('\n', ' ') } ?: "总体"}\n")
        appendLine("### 计数（counting.csv）\n")
        table("配置", "标注组数", "平均绝对误差", "完全一致率", "误差在 ±1 内", "多计次数", "少计次数", "绝对误差 ≥ 2 的组数")
        for (s in group) with(s) { row(name, n, mae, exact, within, over, under, large.size) }
        appendLine()
        if (group.any { it.unlabelled > 0 }) {
            appendLine("以下回放组缺少组标注，仅计入总体来源统计。请在 per_set.csv 中核对。\n")
            table("配置", "未标注组数")
            for (s in group) row(s.name, s.unlabelled)
            appendLine()
        }
        if (group.any { it.large.isNotEmpty() }) {
            appendLine("绝对误差至少为 2 的组见下表。误差为回放次数减人工次数（per_set.csv）。\n")
            table("配置", "会话", "组", "回放次数", "人工次数", "误差")
            for (s in group) for (set in s.large) {
                row(s.name, set.key.session, set.key.number, set.counted, set.label?.actual, set.error)
            }
            appendLine()
        }
        appendLine("### 动作告警（alerts.csv）\n")
        table("配置", "类型", "标注动作数", "告警数", "该类真值数", "TP", "FP", "FN", "精确率", "召回率", "F1", "仅疑似")
        for (s in group) for ((type, c) in s.forms.faults) with(c) {
            row(s.name, type, s.forms.labelled, tp + fp, tp + fn, tp, fp, fn, precision, recall, f1, suspectedOnly)
        }
        appendLine()
        table("配置", "标准动作数", "发生误报的标准动作数", "标准动作误报率", "标注异常项数", "仅疑似项数")
        for (s in group) with(s.forms) { row(s.name, standard, falseAlerts, falseRate, faultCount, suspectedOnly) }
        appendLine()
        appendLine("### 疲劳与主观用力程度（fatigue.csv）\n")
        appendLine("取每组末次更新，计算疲劳指数、速度损失与 RPE 的 Spearman 秩相关。缺少更新的组不参与统计。\n")
        table("配置", "配对组数", "指数 ρ", "速度损失 ρ", "力竭组数", "力竭平均指数", "未力竭组数", "未力竭平均指数")
        for (s in group) with(s) {
            row(name, fatigueN, indexRho, lossRho, failure.size, failure.mean(), other.size, other.mean())
        }
        appendLine()
        appendLine("### 融合回放的计数来源（counting.csv）\n")
        val fused = group.single { it.mode == Mode.FUSED }
        table("来源", "次数", "总次数", "占比")
        for (source in Source.entries) row(source, fused.sources[source], fused.reps, fused.share(source))
        appendLine()
    }
}

internal fun writeReport(results: List<SetResult>, output: File) {
    val stats = summarize(results)
    val files = linkedMapOf(
        "counting.csv" to counting(stats), "alerts.csv" to alerts(stats), "fatigue.csv" to fatigue(stats),
        "per_set.csv" to perSet(results), "summary.md" to summary(stats),
    )
    Files.createDirectories(output.toPath())
    for (name in files.keys) {
        require(!output.resolve(name).exists()) { "已有结果 ${output.resolve(name)}，请指定新的输出目录" }
    }
    for ((name, content) in files) Files.writeString(output.resolve(name).toPath(), content, CREATE_NEW)
}
