package com.imu.pullup.ui

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.imu.pullup.Phase
import com.imu.pullup.PoseChoice
import com.imu.pullup.UiActions
import com.imu.pullup.UiState
import com.imu.pullup.ble.LinkState
import com.imu.pullup.camera.Framing
import java.util.Locale

internal fun linkText(s: LinkState): String = when (s) {
    LinkState.IDLE -> "传感器未连接"
    LinkState.NEED_PERMISSION -> "缺少蓝牙权限"
    LinkState.BLUETOOTH_OFF -> "蓝牙已关闭"
    LinkState.SCANNING -> "正在搜索传感器"
    LinkState.CONNECTING -> "正在连接"
    LinkState.CONNECTED -> "传感器已连接"
    LinkState.RECONNECTING -> "重新连接中"
    LinkState.NOT_FOUND -> "未找到传感器"
    LinkState.ERROR -> "传感器错误"
}

internal fun linkColor(s: LinkState): Color = when (s) {
    LinkState.CONNECTED -> ColorGood
    LinkState.SCANNING, LinkState.CONNECTING, LinkState.RECONNECTING -> ColorWarn
    LinkState.IDLE -> ColorMuted
    else -> ColorBad
}

internal fun framingText(f: Framing): String = when (f) {
    Framing.OK -> "取景正常"
    Framing.NO_PERSON -> "未检测到人"
    Framing.BODY_CUT_OFF -> "身体被截断"
    Framing.TOO_CLOSE -> "离得太近"
    Framing.TOO_FAR -> "离得太远"
    Framing.LOW_CONFIDENCE -> "识别不清"
}

private fun fatigueColor(v: Int): Color = when {
    v < 40 -> ColorGood
    v < 70 -> ColorWarn
    else -> ColorBad
}

private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)

@Composable
fun HomeScreen(
    state: UiState,
    actions: UiActions,
    cameraContent: @Composable (Modifier) -> Unit,
) {
    val running = state.phase != Phase.IDLE
    var dismissedMessage by remember { mutableStateOf<String?>(null) }
    var dialogDismissed by remember { mutableStateOf(false) }
    val showDialog = state.link == LinkState.SCANNING && state.devicesNearby.size > 1 && !dialogDismissed
    LaunchedEffect(state.link) { if (state.link != LinkState.SCANNING) dialogDismissed = false }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Chips
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusChip(
                Modifier.weight(1f),
                color = linkColor(state.link),
                title = linkText(state.link),
                sub = if (state.link == LinkState.CONNECTED) String.format(Locale.US, "%.0f Hz", state.imuRateHz) else (state.linkDetail ?: ""),
            )
            StatusChip(
                Modifier.weight(1f),
                color = if (state.framing == Framing.OK) ColorGood else ColorWarn,
                title = framingText(state.framing),
                sub = String.format(Locale.US, "%.0f fps", state.cameraFps) + (if (state.poseBackend.isNotEmpty()) " · ${state.poseBackend}" else ""),
            )
        }
        if (state.poseDebug.isNotEmpty()) Text(state.poseDebug, color = ColorMuted, style = MaterialTheme.typography.bodySmall)
        state.cameraError?.let { Text("相机错误:$it", color = ColorBad, style = MaterialTheme.typography.bodyMedium) }

        if (state.phase == Phase.ACTIVE || state.phase == Phase.READY || state.phase == Phase.RESTING || state.phase == Phase.CALIBRATING) {
            if (!state.imuActive) StreamWarn("传感器无数据", if (state.visionActive) "继续用相机计数" else "两路都无数据")
            if (!state.visionActive) StreamWarn("相机无画面", if (state.imuActive) "继续用传感器计数" else "两路都无数据")
        }

        // Camera
        if (state.showCamera) {
            Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(RoundedCornerShape(12.dp)).background(Color.Black)) {
                cameraContent(Modifier.fillMaxWidth().aspectRatio(3f / 4f))
            }
        }

        AlertBanner(state)

        // Counter
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(state.repCount.toString(), style = MaterialTheme.typography.displayLarge, color = Color.White)
            Text("次", style = MaterialTheme.typography.titleMedium, color = ColorMuted)
            Text(phaseText(state.phase), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            if (state.phase == Phase.CALIBRATING && state.calibrationOk == false) {
                Text("校准失败,请保持静止后重试", color = ColorBad, style = MaterialTheme.typography.titleMedium)
                Button(onClick = { actions.retryCalibration() }) { Text("重试") }
            }
        }

        FatigueGauge(state)

        // Last rep
        state.reps.lastOrNull()?.let { r ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(12.dp),
            ) {
                Text("第 ${r.index} 次", style = MaterialTheme.typography.titleMedium)
                Text("上 ${fmt1(r.concentricSec)} 秒 / 下 ${fmt1(r.eccentricSec)} 秒", style = MaterialTheme.typography.bodyLarge)
                Text("速度 ${fmt2(r.velocityMps)} m/s  幅度 ${r.romCm} cm", style = MaterialTheme.typography.bodyLarge)
                Text("来源:${r.sourceLabel}", style = MaterialTheme.typography.bodyMedium, color = ColorMuted)
            }
        }

        // Buttons
        if (state.link != LinkState.CONNECTED && state.phase != Phase.REPLAY) {
            OutlinedButton(onClick = { actions.connectSensor() }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Text("连接传感器", style = MaterialTheme.typography.labelLarge)
            }
        }
        if (state.phase == Phase.IDLE) {
            OutlinedButton(onClick = { actions.startDemo() }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Text("演示模式(无需传感器)", style = MaterialTheme.typography.labelLarge)
            }
        }
        if (state.phase == Phase.REPLAY) {
            Button(onClick = { actions.stopReplay() }, modifier = Modifier.fillMaxWidth().height(72.dp)) {
                Text("停止回放", style = MaterialTheme.typography.headlineMedium)
            }
        } else if (running) {
            Button(
                onClick = { actions.stopSession() },
                colors = ButtonDefaults.buttonColors(containerColor = ColorBad, contentColor = Color.White),
                modifier = Modifier.fillMaxWidth().height(72.dp),
            ) { Text("停止", style = MaterialTheme.typography.headlineMedium) }
        } else {
            Button(
                onClick = { actions.startSession() },
                colors = ButtonDefaults.buttonColors(containerColor = ColorGood, contentColor = Color.Black),
                modifier = Modifier.fillMaxWidth().height(72.dp),
            ) { Text("开始", style = MaterialTheme.typography.headlineMedium) }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToggleChip("语音", state.voiceEnabled) { actions.setVoiceEnabled(it) }
            ToggleChip("报数", state.speakCount) { actions.setSpeakCount(it) }
            ToggleChip("显示相机", state.showCamera) { actions.setShowCamera(it) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToggleChip("平滑", state.smoothingEnabled) { actions.setSmoothing(it) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToggleChip("ML Kit", state.poseChoice == PoseChoice.MLKIT) { actions.setPoseChoice(PoseChoice.MLKIT) }
            ToggleChip("本机RTMPose", state.poseChoice == PoseChoice.RTMPOSE) { actions.setPoseChoice(PoseChoice.RTMPOSE) }
            ToggleChip("电脑模型", state.poseChoice == PoseChoice.MAC) { actions.setPoseChoice(PoseChoice.MAC) }
        }

        // Message
        val msg = state.message
        if (msg != null && msg != dismissedMessage) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(msg, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { dismissedMessage = msg }) { Text("关闭") }
            }
        }
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { dialogDismissed = true },
            title = { Text("选择传感器") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.devicesNearby.forEach { d ->
                        OutlinedButton(onClick = { actions.connectTo(d.address); dialogDismissed = true }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(d.name ?: "未命名设备", style = MaterialTheme.typography.bodyLarge)
                                Text("${d.address}  ${d.rssi} dBm", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { dialogDismissed = true }) { Text("取消") } },
        )
    }
}

private fun phaseText(p: Phase): String = when (p) {
    Phase.IDLE -> "点击开始"
    Phase.CALIBRATING -> "请静止悬垂 2 秒完成校准"
    Phase.READY -> "校准完成,可以开始"
    Phase.ACTIVE -> "训练中"
    Phase.RESTING -> "休息中"
    Phase.REPLAY -> "回放中"
}

@Composable
internal fun StatusChip(modifier: Modifier, color: Color, title: String, sub: String) {
    Row(
        modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.height(14.dp).aspectRatio(1f).clip(RoundedCornerShape(50)).background(color))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = color, fontWeight = FontWeight.Bold)
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = ColorMuted)
        }
    }
}

@Composable
internal fun StreamWarn(title: String, detail: String) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0x33FFB300)).padding(10.dp),
    ) {
        Text(title, color = ColorWarn, style = MaterialTheme.typography.titleMedium)
        Text(detail, color = ColorWarn, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun AlertBanner(state: UiState) {
    val text = state.lastAlertText
    var visible by remember(state.lastAlertAtMs) { mutableStateOf(false) }
    LaunchedEffect(state.lastAlertAtMs) {
        val age = SystemClock.elapsedRealtime() - state.lastAlertAtMs
        if (state.lastAlertAtMs > 0L && age in 0..ALERT_SHOW_MS) {
            visible = true
            kotlinx.coroutines.delay(ALERT_SHOW_MS - age)
        }
        visible = false
    }
    if (visible && text != null) {
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ColorBad).padding(14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, style = MaterialTheme.typography.headlineMedium, color = Color.White, textAlign = TextAlign.Center)
        }
    }
}

private const val ALERT_SHOW_MS = 4000L

@Composable
private fun FatigueGauge(state: UiState) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("疲劳度", style = MaterialTheme.typography.titleMedium)
            Text("${state.fatigue}  速度损失 ${state.velocityLossPct}%", style = MaterialTheme.typography.titleMedium)
        }
        val v = state.fatigue.coerceIn(0, 100)
        val col = fatigueColor(v)
        Canvas(Modifier.fillMaxWidth().height(24.dp).padding(vertical = 2.dp)) {
            drawRoundRect(Color(0xFF333333), Offset.Zero, size, CornerRadius(12f, 12f))
            drawRoundRect(col, Offset.Zero, Size(size.width * v / 100f, size.height), CornerRadius(12f, 12f))
        }
        if (state.fatigueConfidence == 0f) {
            Text("置信度不足,先完成前 3 次", style = MaterialTheme.typography.bodyMedium, color = ColorMuted)
        }
    }
}

@Composable
internal fun ToggleChip(label: String, selected: Boolean, onChange: (Boolean) -> Unit) {
    FilterChip(
        selected = selected,
        onClick = { onChange(!selected) },
        label = { Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 8.dp)) },
    )
}
