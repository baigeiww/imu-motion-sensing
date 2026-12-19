package com.imu.pullup.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.imu.pullup.SessionSummary
import com.imu.pullup.UiActions
import com.imu.pullup.task.TaskRegistry

@Composable
fun SessionsScreen(
    sessions: List<SessionSummary>,
    actions: UiActions,
    onShareFile: (java.io.File) -> Unit,
) {
    LaunchedEffect(Unit) { actions.refreshSessions() }
    var pendingDelete by remember { mutableStateOf<SessionSummary?>(null) }
    val sorted = remember(sessions) { sessions.sortedByDescending { it.startedAtMs } }

    if (sorted.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("还没有训练记录", style = MaterialTheme.typography.titleMedium, color = ColorMuted)
        }
    } else {
        LazyColumn(
            Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(sorted, key = { it.name }) { s ->
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val info = TaskRegistry.infoOf(s.taskId)
                    Text(s.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        info.displayName + if (s.label.isNotBlank()) "  ·  ${s.label}" else "",
                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                    )
                    val dur = s.durationSec?.let { "${it / 60} 分 ${it % 60} 秒" } ?: "时长未知"
                    val reps = s.repCount?.let { "$it 次" } ?: if (info.supportsReplay) "次数未知" else "仅录制"
                    Text("$dur  ·  $reps", style = MaterialTheme.typography.bodyLarge)
                    Text("姿态模型:${s.poseBackend ?: "未记录"}", style = MaterialTheme.typography.bodyMedium, color = ColorMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Badge("视频", s.hasVideo)
                        Badge("IMU", s.hasImu)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (info.supportsReplay) Button(onClick = { actions.replay(s) }) { Text("回放") }
                        OutlinedButton(onClick = { actions.exportSession(s) { f -> onShareFile(f) } }) { Text("导出") }
                        OutlinedButton(onClick = { pendingDelete = s }) { Text("删除", color = ColorBad) }
                    }
                }
            }
        }
    }

    pendingDelete?.let { s ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除记录") },
            text = { Text("确定删除 ${s.name} 吗?视频和传感器数据将一并删除,无法恢复。") },
            confirmButton = {
                TextButton(onClick = { actions.deleteSession(s); pendingDelete = null }) { Text("删除", color = ColorBad) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun Badge(label: String, on: Boolean) {
    Text(
        if (on) "$label ✓" else "$label ✗",
        Modifier.clip(RoundedCornerShape(6.dp)).background(if (on) Color(0xFF1B5E20) else Color(0xFF424242)).padding(horizontal = 8.dp, vertical = 2.dp),
        style = MaterialTheme.typography.bodySmall,
        color = if (on) Color.White else ColorMuted,
    )
}
