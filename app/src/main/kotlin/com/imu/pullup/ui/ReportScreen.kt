package com.imu.pullup.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.imu.pullup.UiState
import java.util.Locale

@Composable
fun ReportScreen(state: UiState) {
    if (state.reps.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("还没有训练数据,先去完成几次引体向上", style = MaterialTheme.typography.titleMedium, color = ColorMuted)
        }
        return
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("训练报告  共 ${state.reps.size} 次", style = MaterialTheme.typography.headlineMedium)

        SectionTitle("疲劳曲线")
        FatigueCurve(state.fatigueHistory)

        SectionTitle("每次速度 (m/s)")
        SpeedBars(state.reps.map { it.velocityMps.toFloat() })

        SectionTitle("提醒统计")
        val counts = state.reps.flatMap { it.alerts }.groupingBy { it }.eachCount()
        if (counts.isEmpty()) {
            Text("无提醒,动作很标准", style = MaterialTheme.typography.bodyLarge, color = ColorGood)
        } else {
            counts.entries.sortedByDescending { it.value }.forEach { (label, n) ->
                Text("$label:$n 次", style = MaterialTheme.typography.bodyLarge)
            }
        }

        SectionTitle("每次明细")
        Row(Modifier.fillMaxWidth()) {
            Cell("#", 0.6f, true); Cell("上(s)", 1f, true); Cell("下(s)", 1f, true)
            Cell("m/s", 1f, true); Cell("cm", 0.8f, true); Cell("来源", 1.4f, true)
        }
        state.reps.forEach { r ->
            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    Cell(r.index.toString(), 0.6f)
                    Cell(String.format(Locale.US, "%.1f", r.concentricSec), 1f)
                    Cell(String.format(Locale.US, "%.1f", r.eccentricSec), 1f)
                    Cell(String.format(Locale.US, "%.2f", r.velocityMps), 1f)
                    Cell(r.romCm.toString(), 0.8f)
                    Cell(r.sourceLabel, 1.4f)
                }
                if (r.alerts.isNotEmpty()) {
                    Text("  提醒:" + r.alerts.joinToString("、"), style = MaterialTheme.typography.bodySmall, color = ColorWarn)
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(t: String) = Text(t, style = MaterialTheme.typography.titleLarge)

@Composable
private fun androidx.compose.foundation.layout.RowScope.Cell(text: String, weight: Float, header: Boolean = false) {
    Text(
        text,
        Modifier.weight(weight),
        style = MaterialTheme.typography.bodyMedium,
        color = if (header) ColorMuted else Color.White,
    )
}

@Composable
private fun FatigueCurve(history: List<Int>) {
    Box(Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(8.dp)).background(ColorSurface)) {
        if (history.size < 2) {
            Text("数据不足", Modifier.align(Alignment.Center), color = ColorMuted)
            return@Box
        }
        Canvas(Modifier.fillMaxSize().padding(8.dp)) {
            // guide lines at 40 and 70
            listOf(40, 70).forEach { g ->
                val y = size.height * (1f - g / 100f)
                drawLine(Color(0xFF444444), Offset(0f, y), Offset(size.width, y), 1f)
            }
            val path = Path()
            history.forEachIndexed { i, v ->
                val x = size.width * i / (history.size - 1)
                val y = size.height * (1f - v.coerceIn(0, 100) / 100f)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, fatigueColor100(history.last()), style = Stroke(width = 5f))
        }
    }
}

private fun fatigueColor100(v: Int): Color = when {
    v < 40 -> ColorGood
    v < 70 -> ColorWarn
    else -> ColorBad
}

@Composable
private fun SpeedBars(values: List<Float>) {
    Box(Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(8.dp)).background(ColorSurface)) {
        val maxV = (values.maxOrNull() ?: 0f).coerceAtLeast(0.01f)
        Canvas(Modifier.fillMaxSize().padding(8.dp)) {
            val n = values.size
            val slot = size.width / n
            val barW = slot * 0.7f
            values.forEachIndexed { i, v ->
                val h = size.height * (v.coerceAtLeast(0f) / maxV)
                drawRect(
                    Color(0xFF64B5F6),
                    Offset(slot * i + (slot - barW) / 2f, size.height - h),
                    Size(barW, h),
                )
            }
        }
    }
}
