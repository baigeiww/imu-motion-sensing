package com.imu.pullup.camera.rtm

// UNVERIFIED: this file was NOT compiled (agents may not run Gradle) and never run on a device.
// Needs (owner): implementation("com.google.ai.edge.litert:litert:2.5.0") and probably
// implementation("com.google.ai.edge.litert:litert-gpu:2.5.0") (docs show litert-gpu as optional for GPU at 2.3.0;
// 2.5.0 artifact unverified), asset app/src/main/assets/rtmpose_s_fp16.tflite, noCompress "tflite".

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.os.SystemClock
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.imu.pullup.camera.PoseFrame

/** Thrown by [RtmPoseBackend.load] when the model file is missing or no accelerator works; caller falls back to ML Kit. */
class RtmModelUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * RTMPose-s (COCO-17, input [1,3,256,192] float32 NCHW RGB mean/std, outputs simcc_x [1,17,384], simcc_y [1,17,512]).
 * Not thread-safe: call load/infer/close from the single analysis executor.
 */
class RtmPoseBackend(
    private val decoder: SimccDecoder = SimccDecoder(),
    val tracker: CropTracker = CropTracker(),
) {
    private var model: CompiledModel? = null
    private var inputs: List<Any>? = null
    private var outputs: List<Any>? = null
    var acceleratorName: String = "none"
        private set

    private val inW = decoder.inputW
    private val inH = decoder.inputH
    private val cropBitmap: Bitmap = Bitmap.createBitmap(inW, inH, Bitmap.Config.ARGB_8888)
    private val cropCanvas = Canvas(cropBitmap)
    private val pixels = IntArray(inW * inH)
    private val chw = FloatArray(3 * inW * inH)

    /** @throws RtmModelUnavailableException when the asset is absent or neither GPU nor CPU can create the model. */
    fun load(context: Context) {
        val exists = try {
            context.assets.open(MODEL_ASSET).use { true }
        } catch (e: java.io.IOException) {
            false
        }
        if (!exists) throw RtmModelUnavailableException("Asset $MODEL_ASSET not found; use ML Kit")
        var last: Throwable? = null
        for ((acc, name) in listOf(Accelerator.GPU to "GPU", Accelerator.CPU to "CPU")) {
            try {
                // Signature per official doc + HF card: create(AssetManager, String, Options, Environment?).
                // Passing null for the environment follows the card's sample (unverified for 2.5.0).
                val m = CompiledModel.create(context.assets, MODEL_ASSET, CompiledModel.Options(acc), null)
                val inB = m.createInputBuffers()
                val outB = m.createOutputBuffers()
                model = m; inputs = inB; outputs = outB; acceleratorName = name
                return
            } catch (t: Throwable) {   // GPU init can throw various runtime errors; fall to CPU
                last = t
            }
        }
        throw RtmModelUnavailableException("RTMPose could not be created on GPU or CPU", last)
    }

    /**
     * [frame] is the raw camera bitmap, [rotationDegrees] the clockwise rotation that makes it upright
     * (CameraX ImageInfo.rotationDegrees). Returns landmarks normalised to the upright image, or null on failure
     * (not loaded, bad output sizes). An empty landmark map is never returned: null means "no result".
     * Mirroring (front camera) is not handled.
     */
    @Suppress("UNCHECKED_CAST")
    fun infer(frame: Bitmap, rotationDegrees: Int, tNanos: Long): PoseFrame? {
        val m = model ?: return null
        val inB = inputs as? List<com.google.ai.edge.litert.TensorBuffer> ?: return null
        val outB = outputs as? List<com.google.ai.edge.litert.TensorBuffer> ?: return null
        val t0 = SystemClock.elapsedRealtime()
        val upW = if (rotationDegrees % 180 == 0) frame.width else frame.height
        val upH = if (rotationDegrees % 180 == 0) frame.height else frame.width
        val crop = tracker.currentCrop(upW, upH)

        // frame -> rotate upright -> crop rect -> inW x inH
        val mat = Matrix()
        mat.setRotate(rotationDegrees.toFloat())
        val b = RectF(0f, 0f, frame.width.toFloat(), frame.height.toFloat())
        mat.mapRect(b)
        mat.postTranslate(-b.left, -b.top)                 // upright image now at (0,0)
        mat.postTranslate(-crop.left, -crop.top)
        mat.postScale(inW / crop.width, inH / crop.height)
        cropBitmap.eraseColor(0xFF000000.toInt())
        cropCanvas.drawBitmap(frame, mat, null)
        cropBitmap.getPixels(pixels, 0, inW, 0, 0, inW, inH)
        PreprocessMath.argbToChw(pixels, inW, inH, chw)

        inB[0].writeFloat(chw)
        m.run(inB, outB)
        val o0 = outB[0].readFloat()
        val o1 = outB[1].readFloat()
        val dec = decoder.decode(o0, o1) ?: return null    // order-robust via lengths

        val n = CocoMap.COUNT
        val nx = FloatArray(n); val ny = FloatArray(n)
        for (i in 0 until n) {
            val (px, py) = crop.toNormalised(dec.x[i], dec.y[i], inW, inH, upW, upH)
            nx[i] = px; ny[i] = py
        }
        tracker.update(nx, ny, dec.score)
        val lms = CocoMap.toLandmarks(nx, ny, dec.score)
        return PoseFrame(tNanos, lms, SystemClock.elapsedRealtime() - t0)
    }

    fun close() {
        try { model?.close() } catch (_: Throwable) {}   // close() existence unverified in docs; AutoCloseable assumed
        model = null; inputs = null; outputs = null
        tracker.reset()
    }

    companion object {
        const val MODEL_ASSET = "rtmpose_s_fp16.tflite"
    }
}
