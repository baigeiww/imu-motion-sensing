package com.imu.pullup.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.imu.pullup.Phase
import com.imu.pullup.UiActions
import com.imu.pullup.UiState
import com.imu.pullup.ble.LinkState
import com.imu.pullup.camera.Framing
import androidx.compose.material3.AlertDialog
import com.imu.pullup.ble.SensorSlots
import com.imu.pullup.peer.PeerState
import com.imu.pullup.peer.PeerProtocol
import com.imu.pullup.task.TaskInfo
import com.imu.pullup.task.TaskRegistry
import java.util.Locale

/** "训练" tab: the sport picker, or the chosen sport's screen under a small header with a switch button. */
@Composable
fun TrainTab(state: UiState, actions: UiActions, cameraContent: @Composable (Modifier) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val info = TaskRegistry.infoOf(state.taskId)
    if (!state.taskChosen || picking) {
        TaskPickerScreen(state, actions) { picking = false }
        return
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(info.displayName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = { picking = true }, enabled = state.phase == Phase.IDLE) { Text("切换运动") }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (info.id == TaskRegistry.PULLUP) HomeScreen(state, actions, cameraContent)
            else RecordScreen(info, state, actions, cameraContent)
        }
    }
}

@Composable
fun TaskPickerScreen(state: UiState, actions: UiActions, onDone: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("选运动", style = MaterialTheme.typography.headlineLarge)
        Text("选一个运动开始。蓝牙、相机、录像和存档对所有运动通用。", style = MaterialTheme.typography.bodyMedium, color = ColorMuted)
        if (state.phase != Phase.IDLE) {
            Text("训练进行中,先停止再切换运动", color = ColorWarn, style = MaterialTheme.typography.bodyLarge)
        }
        TaskRegistry.infos.forEach { info ->
            TaskCard(info, selected = state.taskChosen && info.id == state.taskId, enabled = state.phase == Phase.IDLE) {
                actions.selectTask(info.id)
                onDone()
            }
        }
        if (state.taskChosen) TextButton(onClick = onDone) { Text("返回") }
    }
}

@Composable
private fun TaskCard(info: TaskInfo, selected: Boolean, enabled: Boolean, onPick: () -> Unit) {
    val badge = if (info.implemented) ColorGood else ColorWarn
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable(enabled = enabled, onClick = onPick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(info.displayName + if (selected) "  ✓" else "", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                info.statusLabel,
                Modifier.clip(RoundedCornerShape(6.dp)).background(badge.copy(alpha = 0.2f)).padding(horizontal = 8.dp, vertical = 2.dp),
                color = badge, style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(info.description, style = MaterialTheme.typography.bodyLarge)
        val needs = buildList {
            add(if (info.needsImu) "需要传感器" else "传感器可选")
            add(if (info.needsCamera) "需要相机" else "相机可选")
        }.joinToString(" · ")
        Text(needs, style = MaterialTheme.typography.bodySmall, color = ColorMuted)
    }
}

/** Free recording (and the unimplemented sports, which behave the same): video + IMU, no analysis. */
@Composable
fun RecordScreen(info: TaskInfo, state: UiState, actions: UiActions, cameraContent: @Composable (Modifier) -> Unit) {
    val recording = state.phase != Phase.IDLE && state.recording
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val top: @Composable ColumnScope.() -> Unit = {
        if (!info.implemented) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0x33FFB300)).padding(10.dp)) {
                Text("${info.displayName}:未实现", color = ColorWarn, style = MaterialTheme.typography.titleMedium)
                Text("没有计数和动作分析,只录制视频、传感器和姿态原始数据。", color = ColorWarn, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!state.cameraOnly) StatusChip(
                Modifier.weight(1f),
                color = if (state.imuActive) ColorGood else linkColor(state.link),
                title = if (state.imuActive) "传感器 " + String.format(Locale.US, "%.0f Hz", state.imuRateHz) else linkText(state.link),
                sub = if (state.imuActive) "正在收数据" else (state.linkDetail ?: ""),
            )
            StatusChip(
                Modifier.weight(1f),
                color = if (state.cameraRunning && state.cameraError == null) ColorGood else ColorWarn,
                title = if (state.cameraRunning) "相机就绪" else "相机未就绪",
                sub = "目标 " + state.videoFpsText.ifEmpty { "默认" } + " · 不识别骨架",
            )
        }
        if (state.qualityText.isNotEmpty() && !state.cameraOnly) Text("链路 " + state.qualityText, style = MaterialTheme.typography.bodySmall, color = ColorMuted)
        state.cameraError?.let { Text("相机错误:$it", color = ColorBad, style = MaterialTheme.typography.bodyMedium) }
        if (recording) {
            if (!state.imuActive && !state.cameraOnly) StreamWarn("传感器无数据", "继续录视频")
            if (!state.cameraRunning) StreamWarn("相机无画面", "继续录传感器")
        }
    }
    val bottom: @Composable ColumnScope.() -> Unit = {
        if (recording && state.tapText.isNotEmpty()) {
            Text("已检出拍击:" + state.tapText + "(开头要各 3 次)", style = MaterialTheme.typography.bodyMedium, color = ColorGood)
        }
        if (recording) {
            Text(
                "● 录制中  %d:%02d".format(state.elapsedSec / 60, state.elapsedSec % 60),
                style = MaterialTheme.typography.headlineMedium, color = ColorBad,
            )
        }
        OutlinedTextField(
            value = state.sessionLabel,
            onValueChange = { actions.setSessionNotes(it, state.sessionNotes) },
            label = { Text("标签(如:正面_慢速)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = state.sessionNotes,
            onValueChange = { actions.setSessionNotes(state.sessionLabel, it) },
            label = { Text("备注(本次有效,停止后清空)") },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        CameraRolePanel(state, actions)
        if (!state.cameraOnly) SensorPanel(state, actions)
        if (recording) {
            OutlinedButton(onClick = { actions.markEvent(state.sessionLabel) }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Text("打标记(同步敲击/动作开始)", style = MaterialTheme.typography.labelLarge)
            }
        }
        if (state.link != LinkState.CONNECTED && !state.cameraOnly) {
            OutlinedButton(onClick = { actions.connectSensor() }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Text("连接传感器", style = MaterialTheme.typography.labelLarge)
            }
        }
        if (recording) {
            Button(
                onClick = { if (state.peerRole.isNotEmpty()) actions.syncStop() else actions.stopSession() },
                colors = ButtonDefaults.buttonColors(containerColor = ColorBad, contentColor = Color.White),
                modifier = Modifier.fillMaxWidth().height(72.dp),
            ) { Text(if (state.peerRole.isNotEmpty()) "停止(两机)" else "停止", style = MaterialTheme.typography.headlineMedium) }
        } else {
            Button(
                onClick = { if (state.peerRole == "HOST") actions.syncStart() else actions.startSession() },
                enabled = state.phase == Phase.IDLE,
                colors = ButtonDefaults.buttonColors(containerColor = ColorGood, contentColor = Color.Black),
                modifier = Modifier.fillMaxWidth().height(72.dp),
            ) { Text(if (state.peerRole == "HOST" && state.peerState == PeerState.CONNECTED) "两机同时开始" else info.startLabel, style = MaterialTheme.typography.headlineMedium) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToggleChip("显示相机", state.showCamera) { actions.setShowCamera(it) }
            ToggleChip("语音", state.voiceEnabled) { actions.setVoiceEnabled(it) }
        }
        state.message?.let {
            Text(it, Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (landscape) {
        // Landscape (tripod): preview on the left at its real 4:3 shape, controls scroll on the right.
        Row(Modifier.fillMaxSize().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                if (state.showCamera) {
                    Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(RoundedCornerShape(12.dp)).background(Color.Black)) {
                        cameraContent(Modifier.fillMaxSize())
                    }
                }
            }
            Column(
                Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) { top(); bottom() }
        }
    } else {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            top()
        if (state.showCamera) {
            Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(RoundedCornerShape(12.dp)).background(Color.Black)) {
                cameraContent(Modifier.fillMaxWidth().aspectRatio(3f / 4f))
            }
        }
            bottom()
        }
    }
}

/** Two-phone link: HOST shows its IP, CLIENT types it in. Same Wi-Fi or one phone's hotspot. */
@Composable
private fun PeerPanel(state: UiState, actions: UiActions) {
    var ip by rememberSaveable { mutableStateOf("") }
    val busy = state.phase != Phase.IDLE
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("双机同步", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (state.peerRole.isEmpty()) {
            Text("两台手机连同一个 Wi-Fi(或一台开热点)。一台点\"作主机\",另一台输入主机 IP 点\"加入\"。", style = MaterialTheme.typography.bodyMedium, color = ColorMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { actions.peerHost() }, enabled = !busy) { Text("作主机") }
                OutlinedTextField(ip, { ip = it }, label = { Text("主机 IP") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { actions.peerJoin(ip) }, enabled = !busy && ip.isNotBlank()) { Text("加入") }
            }
        } else {
            val color = if (state.peerState == PeerState.CONNECTED) ColorGood else ColorWarn
            Text((if (state.peerRole == "HOST") "主机" else "从机") + ":" + state.peerDetail, color = color, style = MaterialTheme.typography.bodyLarge)
            if (state.peerRole == "HOST" && state.peerState != PeerState.CONNECTED && state.localIps.isNotEmpty()) {
                Text("本机 IP:" + state.localIps.joinToString("  ") + "  端口 ${PeerProtocol.PORT}", style = MaterialTheme.typography.bodyMedium)
            }
            if (state.peerRole == "CLIENT" && state.peerOffsetMs != null) {
                Text(
                    String.format(Locale.US, "时钟差 %.1f ms,往返 %.1f ms(往返越小越准)", state.peerOffsetMs, state.peerRttMs ?: 0f),
                    style = MaterialTheme.typography.bodyMedium, color = ColorMuted,
                )
            }
            TextButton(onClick = { actions.peerLeave() }, enabled = !busy) { Text("断开") }
        }
    }
}

/** This phone's job: film only (second camera) and where the cameras stand (needed to triangulate 3D later). */
@Composable
private fun CameraRolePanel(state: UiState, actions: UiActions) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("机位", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = state.camGeometry,
            onValueChange = { actions.setCamGeometry(it) },
            label = { Text("机位几何(卷尺量):离地高度/离球台距离/朝向,米") },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        Text("手机固定后不要再动、不要变焦;球台角点和球网在画面内,便于事后估计像素尺度。", style = MaterialTheme.typography.bodySmall, color = ColorMuted)
    }
}

/** Primary sensor role, 100/200 Hz, and a second sensor on THIS phone (scan, pick, connect). */
@Composable
private fun SensorPanel(state: UiState, actions: UiActions) {
    val busy = state.phase != Phase.IDLE
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("本机传感器", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text("传感器 1(" + (if (state.imuActive) String.format(Locale.US, "%.0f Hz", state.imuRateHz) else linkText(state.link)) + ")位置:", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SensorSlots.ROLES.forEach { r -> ToggleChip(r, state.primaryRole == r) { actions.setPrimaryRole(r) } }
        }
        state.sensors.forEach { st ->
            val connected = st.link == LinkState.CONNECTED
            Text("传感器 ${st.slot.drop(1)}(" + (if (connected) String.format(Locale.US, "%.0f Hz", st.hz) else linkText(st.link)) + ")位置:", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SensorSlots.ROLES.forEach { r -> ToggleChip(r, st.role == r) { actions.setSensorRole(st.slot, r) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { actions.scanExtraSensors() }, enabled = !busy && !connected) { Text("搜索并选择") }
                if (st.link != LinkState.IDLE) TextButton(onClick = { actions.disconnectExtra(st.slot) }, enabled = !busy) { Text("断开") }
            }
        }
        Text("采样率(数据采集任务):", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ToggleChip("100 Hz", state.sensorRateHz == 100) { actions.setSensorRate(100) }
            ToggleChip("200 Hz", state.sensorRateHz == 200) { actions.setSensorRate(200) }
        }
        Text("实际速率以显示的 Hz 为准;200 Hz 下多传感器的蓝牙吞吐未验证。", style = MaterialTheme.typography.bodySmall, color = ColorMuted)
    }
    if (state.discovering) {
        AlertDialog(
            onDismissRequest = { actions.stopScanExtraSensors() },
            title = { Text("选择第二个传感器") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.extraNearby.isEmpty()) Text("正在搜索…(先按一下传感器按键唤醒)", color = ColorMuted)
                    state.extraNearby.forEach { d ->
                        OutlinedButton(onClick = { actions.connectExtra("s2", d.address) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(d.name ?: "未命名设备", style = MaterialTheme.typography.bodyLarge)
                                Text("${d.address}  ${d.rssi} dBm", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { actions.stopScanExtraSensors() }) { Text("取消") } },
        )
    }
}

