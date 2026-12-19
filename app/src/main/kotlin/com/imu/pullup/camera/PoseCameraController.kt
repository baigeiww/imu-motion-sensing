package com.imu.pullup.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapabilities
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseDetector
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.accurate.AccuratePoseDetectorOptions
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class CameraHealth(
    /** Pose results per second over the last reporting window (frames actually processed). */
    val fps: Float,
    /** Milliseconds since the camera last delivered any frame to the analyzer. */
    val msSinceLastFrame: Long,
    /** Bound to a started lifecycle and the camera is delivering frames (< 2 s old). */
    val running: Boolean,
    val error: String?,
    /** Which pose model produced the results: "RTMPose" or "ML Kit". */
    val backend: String = "",
    /** One short line with timing and confidence numbers for on-device diagnosis. */
    val debug: String = "",
    /** Requested video frame-rate range, e.g. "60 fps", or "默认" when the camera offers none. */
    val videoFpsText: String = "",
)

/**
 * CameraX Preview + ImageAnalysis (ML Kit pose, STREAM_MODE) + VideoCapture (MP4, no audio), back camera.
 *
 * Threading: call [bind], [unbind], [startRecording], [stopRecording] on the main thread.
 * Listener.onPose is called on a background analysis thread; onCamera / onRecording* on the main thread.
 *
 * Timestamps (SystemClock.elapsedRealtimeNanos clock):
 *  - If SENSOR_INFO_TIMESTAMP_SOURCE == REALTIME, PoseFrame.tNanos = ImageInfo.timestamp (sensor
 *    start-of-exposure time). Expected offset to true frame-centre: roughly 5-20 ms early; clock
 *    jitter is sub-millisecond. Inference latency is NOT included (it is reported in inferenceMs).
 *  - Otherwise (UNKNOWN source: sensor clock unrelated) tNanos = elapsedRealtimeNanos() at analyzer
 *    entry. Expected error: 30-100 ms late with jitter, depending on pipeline depth.
 *  - onRecordingStarted is stamped when the Start event is delivered on the main thread; the first
 *    video frame may differ from it by tens of ms (+/- ~50 ms expected). For tighter sync, align by
 *    motion events (e.g. a clap/IMU spike) after the fact.
 */
class PoseCameraController(
    context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val listener: Listener,
    private val useAccurateDetector: Boolean = false,
    private val preferRtm: Boolean = true,
) {
    @Volatile private var rtm: com.imu.pullup.camera.rtm.RtmPoseBackend? = null
    @Volatile private var rtmFailures = 0
    private var rtmLogCounter = 0
    @Volatile private var lastDebug = ""
    private val remoteClient = com.imu.pullup.camera.remote.RemotePoseClient()
    private val remoteLink = com.imu.pullup.camera.remote.RemoteLink()
    @Volatile private var remoteEnabled = false
    /** Phone-side RTMPose is used only when chosen; the default is the original ML Kit model. */
    @Volatile private var localRtmEnabled = false
    @Volatile private var remoteModel = ""
    @Volatile private var usedRemote = false
    private val backendName: String
        get() = if (usedRemote) "Mac·$remoteModel" else if (localRtmEnabled && rtm != null) "RTMPose" else "ML Kit"

    /** Use the bigger model on the Mac when the USB/LAN link is up; falls back to the phone automatically. */
    fun setBackend(useMac: Boolean, useLocalRtm: Boolean) {
        remoteEnabled = useMac
        localRtmEnabled = useLocalRtm || useMac // Mac mode falls back to the phone's RTMPose, then ML Kit
        if (!useMac) usedRemote = false
    }

    private val remoteExec = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "remote-health").apply { isDaemon = true }
    }


    interface Listener {
        fun onPose(frame: PoseFrame)
        fun onCamera(health: CameraHealth)

        /** elapsedRealtimeNanos at the moment recording actually started. */
        fun onRecordingStarted(tNanosAtStart: Long) {}

        fun onRecordingFinished(file: File, ok: Boolean) {}

        /** Measured from the finished MP4: frame count and duration (frames may be -1 if the device cannot tell). */
        /** Static camera facts for 3D reconstruction (focal length, sensor size, factory intrinsics if the phone reports them). */
        fun onCameraInfo(info: Map<String, String>) {}

        fun onVideoStats(file: File, frames: Long, durationMs: Long, width: Int, height: Int) {}
        /** Rotation tag (degrees to turn the stored frames clockwise to be upright) and whether an audio track exists. */
        fun onVideoExtra(file: File, rotationDeg: Int, hasAudio: Boolean) {}
    }

    private val appContext: Context = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val analysisExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pose-analysis").apply { isDaemon = true }
    }

    @Volatile private var generation = 0
    @Volatile private var detector: PoseDetector? = null
    @Volatile private var timestampIsRealtime = false
    @Volatile private var lastError: String? = null
    @Volatile private var bound = false

    // Capture mode (set per task): pose analysis on/off and the frame rate asked of the video stream.
    @Volatile private var poseEnabled = true
    @Volatile private var targetFps = 0
    @Volatile private var videoFpsText = ""
    private var previewViewRef: PreviewView? = null
    private var wantBound = false

    /**
     * Pose analysis off = preview + video only (data collection: no CPU spent on skeletons, so 60 fps is realistic).
     * [fps] = 0 keeps the device default. Takes effect at once if the preview is showing and nothing is recording.
     */
    fun configure(poseEnabled: Boolean, fps: Int) {
        if (this.poseEnabled == poseEnabled && this.targetFps == fps) return
        this.poseEnabled = poseEnabled
        this.targetFps = fps
        val pv = previewViewRef
        if (wantBound && pv != null && recording == null) bind(pv)
    }

    /** The screen rotated (activity is not recreated): rebuild the use cases so preview and video follow the new rotation. */
    fun onOrientationChanged() {
        val pv = previewViewRef
        if (wantBound && pv != null && recording == null) bind(pv)
    }

    private var provider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var camera: Camera? = null
    private var cameraStateObserver: Observer<CameraState>? = null

    private val busy = AtomicBoolean(false)
    private val poseCount = AtomicInteger(0)
    private val lastFrameMs = AtomicLong(0L)
    private var lastHealthMs = 0L

    private val healthRunnable = object : Runnable {
        override fun run() {
            reportHealth()
            mainHandler.postDelayed(this, 1000L)
        }
    }

    // ---------------------------------------------------------------- bind / unbind

    fun bind(previewView: PreviewView) {
        unbind()
        previewViewRef = previewView
        wantBound = true
        val gen = ++generation
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        previewView.scaleType = CameraConfig.SCALE_TYPE
        lastError = null
        val now = SystemClock.elapsedRealtime()
        lastFrameMs.set(now)
        lastHealthMs = now
        poseCount.set(0)
        startHealth()

        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            lastError = "CAMERA permission not granted"
            return
        }

        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener({
            if (gen != generation) return@addListener
            try {
                val p = future.get()
                provider = p
                bindUseCases(previewView, p)
            } catch (t: Throwable) {
                lastError = "bind failed: ${t.javaClass.simpleName}: ${t.message}"
            }
        }, mainExecutor)
    }

    fun unbind() {
        wantBound = false
        generation++
        mainHandler.removeCallbacks(healthRunnable)
        try {
            recording?.stop()
        } catch (ignored: Throwable) {
        }
        analysis?.clearAnalyzer()
        val obs = cameraStateObserver
        val cam = camera
        if (obs != null && cam != null) {
            try {
                cam.cameraInfo.cameraState.removeObserver(obs)
            } catch (ignored: Throwable) {
            }
        }
        cameraStateObserver = null
        camera = null
        val cases = listOfNotNull<UseCase>(preview, analysis, videoCapture)
        if (cases.isNotEmpty()) {
            try {
                provider?.unbind(*cases.toTypedArray())
                provider?.unbindAll() // also clears a SessionConfig (high-speed) binding
            } catch (ignored: Throwable) {
            }
        }
        preview = null
        analysis = null
        videoCapture = null
        bound = false
        val det = detector
        detector = null
        try {
            det?.close()
        } catch (ignored: Throwable) {
        }
        try {
            rtm?.close()
        } catch (ignored: Throwable) {
        }
        rtm = null
        busy.set(false)
    }

    /** Unbind and stop the analysis thread. The controller cannot be used afterwards. */
    fun release() {
        unbind()
        analysisExecutor.shutdown()
        remoteExec.shutdownNow()
    }

    private fun startHealth() {
        mainHandler.removeCallbacks(healthRunnable)
        mainHandler.postDelayed(healthRunnable, 1000L)
    }

    private fun bindUseCases(previewView: PreviewView, p: ProcessCameraProvider) {
        val ratio43 = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY

        val pv = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio43).build())
            .build()
        pv.setSurfaceProvider(previewView.surfaceProvider)

        val withPose = poseEnabled
        val an: ImageAnalysis? = if (!withPose) null else ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(ratio43)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        ),
                    )
                    .build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build()

        val recorder = Recorder.Builder()
            .setAspectRatio(AspectRatio.RATIO_4_3)
            .setQualitySelector(
                QualitySelector.fromOrderedList(
                    listOf(Quality.HD, Quality.SD),
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
                ),
            )
            .build()
        val selector = CameraSelector.DEFAULT_BACK_CAMERA
        var maxSupportedFps = 0
        val fpsRange: Pair<Int, Int>? = try {
            val info = selector.filter(p.availableCameraInfos).firstOrNull()
            val supported = info?.supportedFrameRateRanges.orEmpty().map { it.lower to it.upper }
            maxSupportedFps = supported.maxOfOrNull { it.second } ?: 0
            pickFpsRange(supported, targetFps)
        } catch (t: Throwable) {
            null
        }
        videoFpsText = if (targetFps <= 0) "" else if (fpsRange != null) fpsRangeText(fpsRange)
        else if (maxSupportedFps > 0) "不支持${targetFps}fps(此相机最高${maxSupportedFps},用默认)" else "默认"
        val vc = if (fpsRange != null) {
            VideoCapture.Builder(recorder).setTargetFrameRate(android.util.Range(fpsRange.first, fpsRange.second)).build()
        } else {
            VideoCapture.withOutput(recorder)
        }

        if (withPose) detector = createDetector()
        if (withPose) startRemotePolling()
        if (withPose && preferRtm && rtm == null) {
            try {
                val b = com.imu.pullup.camera.rtm.RtmPoseBackend()
                b.load(appContext)
                rtm = b
                rtmFailures = 0
            } catch (t: Throwable) {
                rtm = null
                lastError = "RTMPose 不可用,已改用 ML Kit:${t.javaClass.simpleName}: ${t.message}"
            }
        }
        an?.setAnalyzer(analysisExecutor, ImageAnalysis.Analyzer { image -> analyze(image) })

        var usedVideo: VideoCapture<Recorder>? = vc
        // 60 fps is not in this phone's normal AE ranges (max 30) but is in its constrained high-speed
        // modes: try a high-speed session first, fall back to the normal path on any failure.
        var hsCam: Camera? = null
        var previewUsed: Preview = pv
        if (HIGH_SPEED_VIA_CAMERAX && an == null && targetFps > 30 && fpsRange == null) {
            try {
                val info = selector.filter(p.availableCameraInfos).firstOrNull()
                if (info != null) {
                    val hsCaps = Recorder.getHighSpeedVideoCapabilities(info)
                    val hsRecorder = Recorder.Builder()
                        .setQualitySelector(
                            QualitySelector.fromOrderedList(
                                listOf(Quality.FHD, Quality.HD, Quality.SD),
                                FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
                            ),
                        )
                        .build()
                    val hsVc = VideoCapture.withOutput(hsRecorder)
                    // High-speed forbids a resolution selector on Preview: use a plain one.
                    val hsPv = Preview.Builder().build()
                    hsPv.setSurfaceProvider(previewView.surfaceProvider)
                    // CameraX reported no ranges for this device, so try the likely ones in order.
                    val candidates = listOf(60 to 60, 60 to 120, 30 to 120, 60 to 240, 120 to 120, 240 to 240)
                    var lastErr = ""
                    var firstErr = ""
                    for (r in candidates) {
                        try { p.unbindAll() } catch (ignored: Throwable) { }
                        try {
                            val cfg = androidx.camera.video.HighSpeedVideoSessionConfig.Builder(hsVc)
                                .setPreview(hsPv)
                                .setFrameRateRange(android.util.Range(r.first, r.second))
                                .build()
                            hsCam = p.bindToLifecycle(lifecycleOwner, selector, cfg)
                            usedVideo = hsVc
                            previewUsed = hsPv
                            videoFpsText = "高速模式 " + fpsRangeText(r)
                            break
                        } catch (t: Throwable) {
                            lastErr = "${r.first}-${r.second}:" + t.javaClass.simpleName + " " + (t.message ?: "") + " / " + (t.cause?.message ?: "")
                            if (firstErr.isEmpty()) firstErr = lastErr
                            try { p.unbindAll() } catch (ignored: Throwable) { }
                        }
                    }
                    if (hsCam == null) {
                        android.util.Log.e("HighSpeed", "all high-speed ranges failed: $lastErr")
                        videoFpsText = ("高速全失败 首个:" + firstErr).take(260)
                        pv.setSurfaceProvider(previewView.surfaceProvider)
                    }
                }
            } catch (t: Throwable) {
                hsCam = null
                try { p.unbindAll() } catch (ignored: Throwable) { }
                pv.setSurfaceProvider(previewView.surfaceProvider)
                android.util.Log.e("HighSpeed", "high-speed bind failed", t)
                videoFpsText = "高速模式失败:" + t.javaClass.simpleName + " " + (t.message ?: "").take(90)
            }
        }
        val cam: Camera = if (hsCam != null) hsCam else if (an == null) {
            try {
                p.bindToLifecycle(lifecycleOwner, selector, pv, vc)
            } catch (e: IllegalArgumentException) {
                try { p.unbind(pv, vc) } catch (ignored: Throwable) { }
                usedVideo = null
                lastError = "video unavailable on this device"
                p.bindToLifecycle(lifecycleOwner, selector, pv)
            }
        } else try {
            p.bindToLifecycle(lifecycleOwner, selector, pv, an, vc)
        } catch (e: IllegalArgumentException) {
            // Device cannot run preview + analysis + video together: drop video.
            try {
                p.unbind(pv, an, vc)
            } catch (ignored: Throwable) {
            }
            usedVideo = null
            lastError = "video unavailable with analysis on this device"
            p.bindToLifecycle(lifecycleOwner, selector, pv, an)
        }

        preview = previewUsed
        analysis = an
        videoCapture = usedVideo
        camera = cam
        timestampIsRealtime = readTimestampIsRealtime(cam)
        bound = true
        try { listener.onCameraInfo(readCameraInfo(cam)) } catch (ignored: Throwable) { }

        val obs = Observer<CameraState> { st ->
            val err = st.error
            lastError = if (err != null) "camera error code ${err.code}" else lastError
        }
        cameraStateObserver = obs
        cam.cameraInfo.cameraState.observe(lifecycleOwner, obs)
    }

    private fun createDetector(): PoseDetector =
        if (useAccurateDetector) {
            PoseDetection.getClient(
                AccuratePoseDetectorOptions.Builder()
                    .setDetectorMode(AccuratePoseDetectorOptions.STREAM_MODE)
                    .build(),
            )
        } else {
            PoseDetection.getClient(
                PoseDetectorOptions.Builder()
                    .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
                    .build(),
            )
        }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun readTimestampIsRealtime(cam: Camera): Boolean = try {
        Camera2CameraInfo.from(cam.cameraInfo)
            .getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
    } catch (ignored: Throwable) {
        false
    }

    /**
     * What the phone reports about its lens. Factory intrinsics are often missing or approximate: a checkerboard
     * calibration at the SAME video resolution is the reliable source; these values are only a cross-check.
     */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun readCameraInfo(cam: Camera): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val info = Camera2CameraInfo.from(cam.cameraInfo)
        fun <T> get(key: CameraCharacteristics.Key<T>): T? = try { info.getCameraCharacteristic(key) } catch (t: Throwable) { null }
        get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.let { out["camFocalMm"] = it.joinToString("/") }
        get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let { out["camSensorMm"] = "${it.width}x${it.height}" }
        get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.let { out["camPixelArray"] = "${it.width}x${it.height}" }
        get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { out["camActiveArray"] = "${it.width()}x${it.height()}" }
        get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)?.let { out["camIntrinsicsFxFyCxCySkew"] = it.joinToString("/") }
        get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.let { out["camStabModesAvailable"] = it.joinToString("/") }
        return out
    }

    private var remotePolling = false

    private fun startRemotePolling() {
        if (remotePolling) return
        remotePolling = true
        remoteExec.scheduleWithFixedDelay({
            try {
                if (!remoteEnabled) return@scheduleWithFixedDelay
                val now = SystemClock.elapsedRealtimeNanos()
                val due = synchronized(remoteLink) { remoteLink.healthDue(now) }
                if (due) {
                    val h = remoteClient.health()
                    if (h != null && h.ok) remoteModel = h.model
                    synchronized(remoteLink) { remoteLink.onHealthResult(SystemClock.elapsedRealtimeNanos(), h != null && h.ok) }
                }
            } catch (ignored: Throwable) {
            }
        }, 0, 500, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    // ---------------------------------------------------------------- analysis

    @OptIn(ExperimentalGetImage::class)
    private fun analyze(image: ImageProxy) {
        val entryNs = SystemClock.elapsedRealtimeNanos()
        lastFrameMs.set(entryNs / 1_000_000L)

        val det = detector
        if (det == null || !busy.compareAndSet(false, true)) {
            image.close() // drop frame: busy or shutting down
            return
        }
        if (remoteEnabled) {
            val nowR = SystemClock.elapsedRealtimeNanos()
            val useRemote = synchronized(remoteLink) { remoteLink.shouldUseRemote(nowR) }
            if (useRemote) {
                try {
                    val rotR = image.imageInfo.rotationDegrees
                    val tR = if (timestampIsRealtime) image.imageInfo.timestamp else entryNs
                    val jpeg = remoteClient.bitmapToJpeg(image.toBitmap(), 80)
                    synchronized(remoteLink) { remoteLink.onPoseRequestStarted(SystemClock.elapsedRealtimeNanos()) }
                    val res = remoteClient.infer(jpeg, rotR, tR)
                    synchronized(remoteLink) { remoteLink.onPoseResult(SystemClock.elapsedRealtimeNanos(), res != null) }
                    if (res != null) {
                        usedRemote = true
                        val msR = (SystemClock.elapsedRealtimeNanos() - entryNs) / 1_000_000L
                        poseCount.incrementAndGet()
                        lastDebug = "Mac 推理 ${res.serverMs}ms · 往返 ${msR}ms"
                        listener.onPose(PoseFrame(tR, res.frame.landmarks, msR))
                        busy.set(false)
                        image.close()
                        return
                    }
                } catch (t: Throwable) {
                    synchronized(remoteLink) { remoteLink.onPoseResult(SystemClock.elapsedRealtimeNanos(), false) }
                }
                usedRemote = false // this frame falls through to the phone model
            } else {
                usedRemote = false
            }
        }
        val backend = if (localRtmEnabled) rtm else null
        if (backend != null) {
            try {
                val rot = image.imageInfo.rotationDegrees
                val tN = if (timestampIsRealtime) image.imageInfo.timestamp else entryNs
                val tB0 = SystemClock.elapsedRealtimeNanos()
                val bmp = image.toBitmap()
                val tB1 = SystemClock.elapsedRealtimeNanos()
                val pf = backend.infer(bmp, rot, tN)
                val tB2 = SystemClock.elapsedRealtimeNanos()
                val infMs = (SystemClock.elapsedRealtimeNanos() - entryNs) / 1_000_000L
                poseCount.incrementAndGet()
                rtmFailures = 0
                listener.onPose(PoseFrame(tN, pf?.landmarks ?: emptyMap(), infMs))
                if (++rtmLogCounter % 10 == 0) {
                    val lm = pf?.landmarks.orEmpty()
                    fun c(k: String) = lm[k]?.confidence?.let { "%.2f".format(it) } ?: "-"
                    lastDebug = "转位图 ${(tB1 - tB0) / 1_000_000}ms 推理 ${(tB2 - tB1) / 1_000_000}ms · 置信度 肩${c("left_shoulder")}/${c("right_shoulder")} 肘${c("left_elbow")}/${c("right_elbow")} 腕${c("left_wrist")}/${c("right_wrist")}"
                }
            } catch (t: Throwable) {
                lastError = "RTMPose: ${t.javaClass.simpleName}: ${t.message}"
                if (++rtmFailures >= 5) {
                    try { rtm?.close() } catch (ignored: Throwable) {}
                    rtm = null
                    lastError = "RTMPose 连续失败,已改用 ML Kit"
                }
            } finally {
                busy.set(false)
                image.close()
            }
            return
        }
        try {
            val media = image.image
            if (media == null) {
                busy.set(false)
                image.close()
                return
            }
            val rotation = image.imageInfo.rotationDegrees
            val tNanos = if (timestampIsRealtime) image.imageInfo.timestamp else entryNs
            val up = CoordMath.uprightSize(media.width, media.height, rotation)
            val upW = up.first
            val upH = up.second
            val input = InputImage.fromMediaImage(media, rotation)

            det.process(input)
                .addOnSuccessListener(analysisExecutor) { pose ->
                    try {
                        val map = LinkedHashMap<String, Landmark>()
                        for ((name, type) in LANDMARK_TYPES) {
                            val lm = pose.getPoseLandmark(type) ?: continue
                            val n = CoordMath.normalizeUpright(
                                lm.position.x, lm.position.y, upW, upH, mirror = false,
                            )
                            map[name] = Landmark(n.first, n.second, lm.inFrameLikelihood)
                        }
                        val infMs = (SystemClock.elapsedRealtimeNanos() - entryNs) / 1_000_000L
                        poseCount.incrementAndGet()
                        listener.onPose(PoseFrame(tNanos, map, infMs))
                    } catch (t: Throwable) {
                        lastError = "pose handling: ${t.javaClass.simpleName}: ${t.message}"
                    }
                }
                .addOnFailureListener(analysisExecutor) { e ->
                    lastError = "pose detect: ${e.javaClass.simpleName}: ${e.message}"
                }
                .addOnCompleteListener(analysisExecutor) {
                    busy.set(false)
                    image.close()
                }
        } catch (t: Throwable) {
            lastError = "analyze: ${t.javaClass.simpleName}: ${t.message}"
            busy.set(false)
            image.close()
        }
    }

    private fun reportHealth() {
        val now = SystemClock.elapsedRealtime()
        val dt = (now - lastHealthMs).coerceAtLeast(1L)
        lastHealthMs = now
        val fps = poseCount.getAndSet(0) * 1000f / dt
        val since = (now - lastFrameMs.get()).coerceAtLeast(0L)
        val started = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val running = if (poseEnabled) bound && started && since < 2000L else bound && started
        try {
            listener.onCamera(CameraHealth(fps, since, running, lastError, if (poseEnabled) backendName else "", lastDebug, videoFpsText))
        } catch (ignored: Throwable) {
        }
    }

    // ---------------------------------------------------------------- recording

    /** Records MP4 (with an audio track when the mic permission is granted) into [outputFile]. Call on the main thread after the camera is bound. */
    fun startRecording(outputFile: File) {
        val vc = videoCapture
        if (vc == null || recording != null) {
            lastError = if (vc == null) "recording unavailable: not bound or no video use case" else "already recording"
            listener.onRecordingFinished(outputFile, false)
            return
        }
        try {
            outputFile.parentFile?.mkdirs()
            val options = FileOutputOptions.Builder(outputFile).build()
            val pending = vc.output.prepareRecording(appContext, options)
            val micOk = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            recording = (if (micOk) pending.withAudioEnabled() else pending)
                .start(mainExecutor) { event -> handleRecordEvent(outputFile, event) }
        } catch (t: Throwable) {
            recording = null
            lastError = "startRecording: ${t.javaClass.simpleName}: ${t.message}"
            listener.onRecordingFinished(outputFile, false)
        }
    }

    fun stopRecording() {
        try {
            recording?.stop()
        } catch (t: Throwable) {
            lastError = "stopRecording: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    private fun handleRecordEvent(file: File, event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> {
                listener.onRecordingStarted(SystemClock.elapsedRealtimeNanos())
            }
            is VideoRecordEvent.Finalize -> {
                recording = null
                val ok = !event.hasError()
                if (!ok) lastError = "recording error code ${event.error}"
                listener.onRecordingFinished(file, ok)
                if (ok) measureVideo(file)
            }
            else -> Unit
        }
    }

    /** Frames and duration of the finished MP4 (what the camera REALLY delivered), off the main thread. */
    private fun measureVideo(file: File) {
        try {
            analysisExecutor.execute {
                val r = android.media.MediaMetadataRetriever()
                try {
                    r.setDataSource(file.absolutePath)
                    val dur = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: -1L
                    val frames = if (android.os.Build.VERSION.SDK_INT >= 28)
                        r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull() ?: -1L
                    else -1L
                    val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    listener.onVideoStats(file, frames, dur, w, h)
                    val rot = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    val audio = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
                    listener.onVideoExtra(file, rot, audio)
                } catch (t: Throwable) {
                    // stats are a bonus; never fail the recording because of them
                } finally {
                    try { r.release() } catch (ignored: Throwable) { }
                }
            }
        } catch (ignored: Throwable) {
        }
    }

    private companion object {
        // Honor 200 Pro (checked on device 2026-12-19): CameraX high-speed fails with "No supported quality on the
        // device for high-speed capture" (no high-speed camcorder profiles) and leaves a SessionConfig bound.
        // Off until a Camera2 constrained-high-speed recorder replaces it.
        const val HIGH_SPEED_VIA_CAMERAX = false
        val LANDMARK_TYPES: List<Pair<String, Int>> = listOf(
            "nose" to PoseLandmark.NOSE,
            "left_shoulder" to PoseLandmark.LEFT_SHOULDER,
            "right_shoulder" to PoseLandmark.RIGHT_SHOULDER,
            "left_elbow" to PoseLandmark.LEFT_ELBOW,
            "right_elbow" to PoseLandmark.RIGHT_ELBOW,
            "left_wrist" to PoseLandmark.LEFT_WRIST,
            "right_wrist" to PoseLandmark.RIGHT_WRIST,
            "left_hip" to PoseLandmark.LEFT_HIP,
            "right_hip" to PoseLandmark.RIGHT_HIP,
            "left_knee" to PoseLandmark.LEFT_KNEE,
            "right_knee" to PoseLandmark.RIGHT_KNEE,
            "left_ankle" to PoseLandmark.LEFT_ANKLE,
            "right_ankle" to PoseLandmark.RIGHT_ANKLE,
        )
    }
}
