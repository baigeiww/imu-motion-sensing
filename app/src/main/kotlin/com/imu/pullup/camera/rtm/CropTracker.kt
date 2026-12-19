package com.imu.pullup.camera.rtm

import kotlin.math.max
import kotlin.math.min

/**
 * Axis-aligned crop rectangle in pixels of the UPRIGHT image. May extend beyond the image (caller pads with black).
 * Its aspect ratio is inputW:inputH (3:4 for RTMPose-s 192x256).
 */
data class CropRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
    val centerX: Float get() = left + width / 2f
    val centerY: Float get() = top + height / 2f

    /** Crop-input pixel (0..inputW, 0..inputH) to normalised full-image coordinates. */
    fun toNormalised(kx: Float, ky: Float, inputW: Int, inputH: Int, imgW: Int, imgH: Int): Pair<Float, Float> =
        Pair((left + kx / inputW * width) / imgW, (top + ky / inputH * height) / imgH)
}

data class CropConfig(
    val inputW: Int = 192,
    val inputH: Int = 256,
    /** Keypoint counts as "seen" at or above this score. */
    val minKeypointScore: Float = 0.3f,
    /** Need at least this many seen keypoints to track; otherwise the frame counts as lost. */
    val minKeypoints: Int = 5,
    /** Consecutive lost frames before falling back to the full frame. */
    val maxLostFrames: Int = 5,
    /** Box width multiplier. */
    val padX: Float = 1.25f,
    /** Extra room above/below the keypoint box, as a fraction of its height (hands go overhead). */
    val padTop: Float = 0.20f,
    val padBottom: Float = 0.10f,
    /** Crop height never smaller than this fraction of the image height. */
    val minHeightFrac: Float = 0.35f,
)

/**
 * Previous-frame crop tracker for top-down pose. Single-threaded (call from the analysis executor).
 * Usage per frame: crop = tracker.currentCrop(w, h); run model; map keypoints with crop.toNormalised;
 * tracker.update(normX, normY, score, w, h).
 */
class CropTracker(val config: CropConfig = CropConfig()) {
    private val aspect = config.inputW.toFloat() / config.inputH
    private var minX = 0f; private var maxX = 0f; private var minY = 0f; private var maxY = 0f
    private var hasBox = false
    private var lost = 0

    /** True while tracking a person (crop is not the full-frame fallback). */
    val isTracking: Boolean get() = hasBox

    fun reset() { hasBox = false; lost = 0 }

    /**
     * Feed the previous frame's keypoints (normalised full-image coords, one entry per keypoint).
     * Returns true if the person was seen. Non-finite values are ignored.
     */
    fun update(xs: FloatArray, ys: FloatArray, scores: FloatArray): Boolean {
        var n = 0
        var x0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        val m = minOf(xs.size, ys.size, scores.size)
        for (i in 0 until m) {
            val x = xs[i]; val y = ys[i]; val s = scores[i]
            if (!x.isFinite() || !y.isFinite() || !s.isFinite() || s < config.minKeypointScore) continue
            n++
            x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
        }
        if (n >= config.minKeypoints) {
            minX = x0; maxX = x1; minY = y0; maxY = y1
            hasBox = true; lost = 0
            return true
        }
        lost++
        if (lost > config.maxLostFrames) hasBox = false
        return false
    }

    /** Crop to use for the next frame; full-frame (contain) fallback when no person is tracked. */
    fun currentCrop(imgW: Int, imgH: Int): CropRect {
        if (!hasBox || imgW <= 0 || imgH <= 0) return fullFrame(imgW, imgH)
        val w0 = imgW.toFloat(); val h0 = imgH.toFloat()
        val bw = (maxX - minX) * w0
        val bh = (maxY - minY) * h0
        val cx = (minX + maxX) / 2f * w0
        val top = minY * h0 - config.padTop * bh
        val bottom = maxY * h0 + config.padBottom * bh
        var h = max(bottom - top, config.minHeightFrac * h0)
        var w = bw * config.padX
        if (w < h * aspect) w = h * aspect else h = w / aspect
        val full = fullFrame(imgW, imgH)
        if (h > full.height) { h = full.height; w = full.width }
        val cy = (top + bottom) / 2f
        var left = cx - w / 2f
        var t = cy - h / 2f
        // keep inside the image when it fits
        if (w <= w0) left = left.coerceIn(0f, w0 - w)
        if (h <= h0) t = t.coerceIn(0f, h0 - h)
        return CropRect(left, t, w, h)
    }

    /** Smallest inputW:inputH rectangle, centred, that contains the whole image. */
    fun fullFrame(imgW: Int, imgH: Int): CropRect {
        val w0 = max(imgW, 1).toFloat(); val h0 = max(imgH, 1).toFloat()
        val w = max(w0, h0 * aspect)
        val h = w / aspect
        return CropRect((w0 - w) / 2f, (h0 - h) / 2f, w, h)
    }
}
