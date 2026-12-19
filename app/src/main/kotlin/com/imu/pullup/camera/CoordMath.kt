package com.imu.pullup.camera

/**
 * Camera-wide constants shared by the controller, the preview and the overlay.
 */
object CameraConfig {
    /** Analysis/preview/video are all requested at 4:3. In portrait the upright image is 3:4 (w/h). */
    const val UPRIGHT_ASPECT: Float = 3f / 4f

    /** Preview scale type used by [PoseCameraController.bind]; [PoseOverlay] assumes the same (FILL). */
    val SCALE_TYPE: androidx.camera.view.PreviewView.ScaleType =
        androidx.camera.view.PreviewView.ScaleType.FILL_CENTER

    /** True when [SCALE_TYPE] crops (fill) rather than letterboxes (fit). */
    const val SCALE_IS_FILL: Boolean = true
}

/**
 * Pure coordinate math. No Android dependencies, unit tested.
 */
object CoordMath {

    /** Size of the image after rotating the raw buffer upright by [rotationDegrees] (0/90/180/270). */
    fun uprightSize(bufferWidth: Int, bufferHeight: Int, rotationDegrees: Int): Pair<Int, Int> =
        if (normalizeRotation(rotationDegrees) % 180 == 90) {
            Pair(bufferHeight, bufferWidth)
        } else {
            Pair(bufferWidth, bufferHeight)
        }

    /**
     * Rotate a normalised (0..1, y down) point in the raw buffer clockwise by [rotationDegrees]
     * (this is ImageInfo.rotationDegrees: how far the buffer must be rotated clockwise to be upright).
     * Result is normalised in the upright image. Optionally mirrors horizontally afterwards.
     */
    fun rotateNormalized(x: Float, y: Float, rotationDegrees: Int, mirror: Boolean = false): Pair<Float, Float> {
        val (rx, ry) = when (normalizeRotation(rotationDegrees)) {
            90 -> Pair(1f - y, x)
            180 -> Pair(1f - x, 1f - y)
            270 -> Pair(y, 1f - x)
            else -> Pair(x, y)
        }
        return Pair(if (mirror) 1f - rx else rx, ry)
    }

    /**
     * Convert pixel coordinates in the already-upright image (what ML Kit returns when the
     * InputImage was built with the rotation) to normalised 0..1. Not clamped, so points outside
     * the image stay outside (needed to detect a cut-off body).
     */
    fun normalizeUpright(
        xPx: Float,
        yPx: Float,
        uprightWidth: Int,
        uprightHeight: Int,
        mirror: Boolean = false,
    ): Pair<Float, Float> {
        val w = if (uprightWidth > 0) uprightWidth.toFloat() else 1f
        val h = if (uprightHeight > 0) uprightHeight.toFloat() else 1f
        val nx = xPx / w
        return Pair(if (mirror) 1f - nx else nx, yPx / h)
    }

    /**
     * Map a normalised point of an upright image with aspect [imageAspect] (width/height) to view
     * pixels, assuming the image is centred in the view and scaled like PreviewView FILL_CENTER
     * ([fill] = true, crops) or FIT_CENTER ([fill] = false, letterbox).
     */
    fun mapToView(
        nx: Float,
        ny: Float,
        viewWidth: Float,
        viewHeight: Float,
        imageAspect: Float,
        fill: Boolean,
    ): Pair<Float, Float> {
        val imgW = imageAspect
        val imgH = 1f
        val sx = viewWidth / imgW
        val sy = viewHeight / imgH
        val scale = if (fill) maxOf(sx, sy) else minOf(sx, sy)
        val w = imgW * scale
        val h = imgH * scale
        val ox = (viewWidth - w) / 2f
        val oy = (viewHeight - h) / 2f
        return Pair(ox + nx * w, oy + ny * h)
    }

    private fun normalizeRotation(deg: Int): Int = ((deg % 360) + 360) % 360
}
