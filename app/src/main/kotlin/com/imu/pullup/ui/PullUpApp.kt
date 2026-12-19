package com.imu.pullup.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.imu.pullup.SessionSummary
import com.imu.pullup.UiActions
import com.imu.pullup.UiState
import com.imu.pullup.ble.requiredBlePermissions

private enum class Tab(val label: String) { HOME("训练"), REPORT("报告"), SESSIONS("记录") }

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

@Composable
fun PullUpApp(
    state: UiState,
    sessions: List<SessionSummary>,
    actions: UiActions,
    cameraContent: @Composable (Modifier) -> Unit,
    onShareFile: (java.io.File) -> Unit,
    onPermissionsGranted: () -> Unit,
) {
    AppTheme {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) {
            PermissionGate(onPermissionsGranted) {
                var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
                BackHandler(enabled = tab != Tab.HOME) { tab = Tab.HOME }
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        when (tab) {
                            Tab.HOME -> TrainTab(state, actions, cameraContent)
                            Tab.REPORT -> ReportScreen(state)
                            Tab.SESSIONS -> SessionsScreen(sessions, actions, onShareFile)
                        }
                    }
                    BottomTabs(tab) { tab = it }
                }
            }
        }
    }
}

@Composable
private fun BottomTabs(selected: Tab, onSelect: (Tab) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface),
    ) {
        Tab.entries.forEach { t ->
            val sel = t == selected
            Box(
                Modifier.weight(1f).height(60.dp).clickable { onSelect(t) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    t.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (sel) MaterialTheme.colorScheme.primary else ColorMuted,
                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
private fun PermissionGate(onGranted: () -> Unit, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val needed = remember { (requiredBlePermissions().toList() + Manifest.permission.CAMERA).distinct() }
    fun missing(): List<String> = needed.filter {
        context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }
    var missingNow by remember { mutableStateOf(missing()) }
    // Microphone is optional (audio track for offline sync): ask once, never block the app on it.
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var micAsked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(missingNow.isEmpty()) {
        if (missingNow.isEmpty() && !micAsked &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            micAsked = true
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        missingNow = missing()
    }
    LaunchedEffect(missingNow.isEmpty()) {
        if (missingNow.isEmpty()) onGranted()
    }
    if (missingNow.isEmpty()) {
        content()
        return
    }
    val activity = context.findActivity()
    val permanentlyDenied = asked && activity != null &&
        missingNow.none { activity.shouldShowRequestPermissionRationale(it) }
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("需要授权", style = MaterialTheme.typography.headlineLarge)
        Text(
            "蓝牙权限用于连接传感器,相机权限用于识别动作姿态。没有授权将无法训练。",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 16.dp),
        )
        if (permanentlyDenied) {
            Text(
                "权限已被永久拒绝,请在系统设置中手动开启。",
                style = MaterialTheme.typography.bodyMedium,
                color = ColorWarn,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 16.dp),
            )
            Button(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }) { Text("打开应用设置") }
            Button(onClick = { missingNow = missing() }, modifier = Modifier.padding(top = 8.dp)) { Text("我已开启,重新检查") }
        } else {
            Button(onClick = { launcher.launch(missingNow.toTypedArray()) }) {
                Text("授权", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
