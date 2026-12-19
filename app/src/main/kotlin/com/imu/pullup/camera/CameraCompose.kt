package com.imu.pullup.camera

import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Camera preview. Binds the controller on enter and unbinds on dispose. Uses FILL_CENTER
 * (set in [PoseCameraController.bind]); [PoseOverlay] uses the same (FILL) mapping.
 * Camera permission must already be granted before this is composed.
 */
@Composable
fun CameraPreview(controller: PoseCameraController, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val previewView = remember { PreviewView(context) }
    AndroidView(factory = { previewView }, modifier = modifier)
    DisposableEffect(controller, previewView) {
        controller.bind(previewView)
        onDispose { controller.unbind() }
    }
}

private val SKELETON: List<Pair<String, String>> = listOf(
    "left_shoulder" to "right_shoulder",
    "left_hip" to "right_hip",
    "left_shoulder" to "left_hip",
    "right_shoulder" to "right_hip",
    "left_shoulder" to "left_elbow",
    "left_elbow" to "left_wrist",
    "right_shoulder" to "right_elbow",
    "right_elbow" to "right_wrist",
    "left_hip" to "left_knee",
    "left_knee" to "left_ankle",
    "right_hip" to "right_knee",
    "right_knee" to "right_ankle",
    "nose" to "left_eye",
    "nose" to "right_eye",
    "left_eye" to "left_ear",
    "right_eye" to "right_ear",
)

/**
 * Skeleton overlay. Place it over [CameraPreview] with the same size/modifier.
 * Mapping: FILL_CENTER (crop), matching [CameraConfig.SCALE_TYPE], image aspect 3:4.
 */
@Composable
fun PoseOverlay(
    frame: PoseFrame?,
    modifier: Modifier = Modifier,
    minConfidence: Float = 0.5f,
) {
    Canvas(modifier = modifier) {
        val f = frame ?: return@Canvas
        val vw = size.width
        val vh = size.height

        fun toView(l: Landmark): Offset {
            val p = CoordMath.mapToView(
                l.x, l.y, vw, vh, CameraConfig.UPRIGHT_ASPECT, CameraConfig.SCALE_IS_FILL,
            )
            return Offset(p.first, p.second)
        }

        for ((a, b) in SKELETON) {
            val la = f.landmarks[a] ?: continue
            val lb = f.landmarks[b] ?: continue
            if (la.confidence < minConfidence || lb.confidence < minConfidence) continue
            drawLine(color = Color.Green, start = toView(la), end = toView(lb), strokeWidth = 6f)
        }
        for (l in f.landmarks.values) {
            val color = if (l.confidence >= minConfidence) Color.Yellow else Color.Red.copy(alpha = 0.4f)
            drawCircle(color = color, radius = 8f, center = toView(l))
        }
    }
}
