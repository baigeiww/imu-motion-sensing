package com.imu.pullup.eval

import com.imu.pullup.core.AlertType
import com.imu.pullup.core.Source
import kotlin.math.abs
import kotlin.math.sqrt

internal fun ratio(numerator: Long, denominator: Long): Double? =
    if (denominator == 0L) null else numerator.toDouble() / denominator

private fun ranks(values: List<Double>): DoubleArray {
    val order = values.indices.sortedBy { values[it] }
    val ranks = DoubleArray(values.size)
    var first = 0
    while (first < values.size) {
        var end = first + 1
        while (end < values.size && values[order[first]] == values[order[end]]) end++
        val meanRank = (first + 1.0 + end) / 2
        for (i in first until end) ranks[order[i]] = meanRank
        first = end
    }
    return ranks
}

internal fun spearman(x: List<Double>, y: List<Double>): Double? {
    require(x.size == y.size)
    if (x.size < 2) return null
    val a = ranks(x)
    val b = ranks(y)
    val center = (x.size + 1.0) / 2
    var xx = 0.0
    var yy = 0.0
    var xy = 0.0
    for (i in a.indices) {
        val u = a[i] - center
        val v = b[i] - center
        xx += u * u
        yy += v * v
        xy += u * v
    }
    return if (xx == 0.0 || yy == 0.0) null else xy / sqrt(xx * yy)
}

internal class FaultCounts {
    var tp = 0L
    var fp = 0L
    var fn = 0L
    var suspectedOnly = 0L
    val precision get() = ratio(tp, tp + fp)
    val recall get() = ratio(tp, tp + fn)
    val f1 get() = ratio(2 * tp, 2 * tp + fp + fn)
}

internal class FormStats(sets: List<SetResult>) {
    val faults = AlertType.entries.associateWith { FaultCounts() }
    var labelled = 0L
    var standard = 0L
    var falseAlerts = 0L
    val falseRate get() = ratio(falseAlerts, standard)
    val faultCount get() = faults.values.sumOf { it.tp + it.fn }
    val suspectedOnly get() = faults.values.sumOf { it.suspectedOnly }

    init {
        for (set in sets) {
            for ((index, expected) in set.label?.forms.orEmpty()) {
                val actual = set.detected.alerts[index].orEmpty()
                val suspected = set.detected.reps[index]?.suspected.orEmpty()
                labelled++
                if (expected.isEmpty()) {
                    standard++
                    if (actual.isNotEmpty()) falseAlerts++
                }
                for ((type, counts) in faults) {
                    when {
                        type in actual && type in expected -> counts.tp++
                        type in actual -> counts.fp++
                        type in expected -> {
                            counts.fn++
                            if (type in suspected) counts.suspectedOnly++
                        }
                    }
                }
            }
        }
    }
}

internal class Stats(val mode: Mode, val subject: String?, sets: List<SetResult>) {
    val forms = FormStats(sets)
    private val errors = sets.mapNotNull { it.error }
    val n = errors.size.toLong()
    val mae = ratio(errors.sumOf { abs(it).toLong() }, n)
    val exact = ratio(errors.count { it == 0 }.toLong(), n)
    val within = ratio(errors.count { abs(it) <= 1 }.toLong(), n)
    val over = errors.sumOf { it.coerceAtLeast(0).toLong() }
    val under = errors.sumOf { -it.coerceAtMost(0).toLong() }
    val large = sets.filter { it.error != null && abs(it.error) >= 2 }
    val unlabelled = sets.count { it.label == null }
    val sources = Source.entries.associateWith { source -> sets.sumOf { it.count(source).toLong() } }
    val reps = sources.values.sum()
    fun share(source: Source) = ratio(sources.getValue(source), reps)

    private val pairs = sets.mapNotNull { set ->
        val label = set.label ?: return@mapNotNull null
        set.detected.last?.let { label to it }
    }
    private val rpe = pairs.map { it.first.rpe }
    val fatigueN = pairs.size
    val indexRho = spearman(rpe, pairs.map { it.second.index0to100.toDouble() })
    val lossRho = spearman(rpe, pairs.map { it.second.velocityLossPct })
    val failure = pairs.filter { it.first.failure }.map { it.second.index0to100 }
    val other = pairs.filterNot { it.first.failure }.map { it.second.index0to100 }
}

internal fun summarize(results: List<SetResult>): List<Stats> = buildList {
    val subjects = results.mapNotNull { it.label?.subject?.ifBlank { null } }.toSortedSet()
    for (subject in listOf(null) + subjects) {
        for (mode in Mode.entries) {
            add(Stats(mode, subject, results.filter {
                it.mode == mode && (subject == null || subject == it.label?.subject)
            }))
        }
    }
}
