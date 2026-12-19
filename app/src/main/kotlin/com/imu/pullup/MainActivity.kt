package com.imu.pullup

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.FileProvider
import com.imu.pullup.camera.CameraPreview
import com.imu.pullup.camera.PoseOverlay
import com.imu.pullup.ui.PullUpApp
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var controller: SessionController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The phone sits on a tripod during a set: never let the screen turn off.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        controller = SessionController(this)
        controller.attach(this)

        setContent {
            val state by controller.state.collectAsState()
            // Data-collection tasks (no skeleton) are filmed landscape on a tripod; pull-ups stay portrait.
            androidx.compose.runtime.LaunchedEffect(state.taskChosen, state.poseEnabled) {
                requestedOrientation = if (state.taskChosen && !state.poseEnabled)
                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            val sessions by controller.sessions.collectAsState()
            PullUpApp(
                state = state,
                sessions = sessions,
                actions = controller,
                cameraContent = { modifier ->
                    val cam = controller.camera
                    if (cam != null) {
                        Box(modifier) {
                            CameraPreview(cam, Modifier.fillMaxSize())
                            PoseOverlay(state.latestPose, Modifier.fillMaxSize())
                        }
                    }
                },
                onShareFile = ::shareFile,
                onPermissionsGranted = controller::onPermissionsGranted,
            )
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        controller.camera?.onOrientationChanged()
    }

    private fun shareFile(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "导出训练数据"))
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) controller.release()
    }
}
