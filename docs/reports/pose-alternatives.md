# Pose alternatives to ML Kit for pull-ups (research, 2026-12-18)

No code was edited, nothing compiled, nothing run on a phone. All numbers below are from the web or from files I downloaded myself; anything else is marked "unverified".

## Recommendation (decided)

**Switch the pose backend to RTMPose-s (256x192, COCO-17, Apache-2.0) on LiteRT 2.5.0 `CompiledModel` (GPU, CPU fallback), run top-down on a crop that is tracked from the previous frame, with a One Euro filter and a confidence gate. Keep ML Kit as fallback and as the crop seed.**

Why this one:
1. It is a **different model family** from what we have. ML Kit's accurate model is BlazePose/GHUM-based (the ML Kit page does not say so; this is from general knowledge, unverified), and MediaPipe Pose Landmarker is the same family (docs: "BlazePose variant with GHUM"). So MediaPipe heavy would most likely repeat ML Kit's failure mode (arms overhead, bar occlusion) with only modest gain. Swapping family is the only change that can plausibly fix a systematic problem.
2. We need only 13 COCO-style points (nose, shoulders, elbows, wrists, hips). COCO-17 covers all of them. BlazePose's 33 points are not needed.
3. Accuracy/speed on mobile is documented by the model authors: RTMPose-s 72.2 AP (AIC+COCO) / 69.7 (Body8), 13.89 ms ncnn-FP16 on Snapdragon 865 (about 70 FPS); RTMPose-m 75.8 / 74.9 AP, 26.44 ms. Source: mmpose RTMPose README.
4. A ready LiteRT build exists (fp16 tflite, 11.1 MB, Apache-2.0), with Kotlin sample code, and the card reports on-device parity with PyTorch (SimCC correlation 0.999, keypoints within 0.3 px on Pixel 8a).
5. Body7/Body8 weights are trained on 7-8 public datasets including CrowdPose, and with AIC (diverse poses), which suggests better robustness to unusual poses than a model trained on mostly upright people. This is an inference; **no source tests RTMPose on pull-ups (unverified)**.

Honest caveat: **no study I could find tests any of these models on pull-ups or arms-overhead hanging.** The recommendation rests on model-family diversity plus documented speed/AP, not on pull-up evidence. That is why the decision metric below is measured on our own recordings.

## Candidates

| Option | Coordinates (confirmed) | Android effort | FPS, mid-range phone | Arms-overhead / occlusion evidence | License | APK impact |
|---|---|---|---|---|---|---|
| **RTMPose-s/m via LiteRT** (recommended) | `com.google.ai.edge.litert:litert:2.5.0` (Google Maven, lastUpdated 2026-12-17, minSdk 24, AAR 8.5 MB, arm64 libLiteRt.so 6.2 MB). Model `litert-community/RTMPose-s-LiteRT` `rtmpose_s_fp16.tflite` (HF; the file URL redirects, size per card 11.1 MB). The card was tested with LiteRT 2.2.0; 2.2.0 pom exists, 2.5.0 untested with this model (unverified). | Medium: write NCHW preprocessing, crop tracking, SimCC argmax decode (all given on the card). ~250 lines Kotlin. | Card: Pixel 8a GPU via CompiledModel ~4 ms; Galaxy S26 GPU 3.36 ms; classic TFLite GPU delegate on Pixel 8a 15.8 ms; Pi 5 CPU XNNPACK 16.7 ms. Paper: s=13.9 ms, m=26.4 ms on SD865 (ncnn). Our phone is unknown, so unverified. | None specific (unverified). | Apache-2.0 (card; mmpose LICENSE file Apache 2.0, I read it) | about +8 MB lib +11 MB model (+~20 MB) |
| MediaPipe Pose Landmarker | `com.google.mediapipe:tasks-vision` on **Google Maven** (not Maven Central), latest **1.4.0** (lastUpdated 2026-12-15). **1.3.0+ has minSdk 28; our minSdk is 26.** 0.10.35 and 1.2.3 are minSdk 24. AAR 1.4.0: 0.46 MB + tasks-core 34.9 MB; 0.10.35: tasks-core 21.3 MB. Models (downloaded headers): lite 5.8 MB, full 9.4 MB, heavy 30.7 MB, float16. | Low: official Kotlin sample, LIVE_STREAM mode, 33 landmarks | Docs give no latency table (unverified). | Docs say it targets fitness; no overhead-arm data. Same family as ML Kit, so likely same errors (unverified). A study found accuracy depends strongly on view angle and error rises with occlusion (arXiv 2406.15649 comparison). | Apache-2.0 for code (unverified in this session); model terms not stated on docs page (unverified) | +21 to +35 MB lib, + 6 to 31 MB model |
| MoveNet Thunder/Lightning | tflite files from tfhub (`lite-model/movenet/singlepose/thunder/tflite/float16/4`, input 256; lightning 192). Runs on `com.google.ai.edge.litert:litert:2.5.0` | Low-medium; the TF tutorial includes the previous-frame crop algorithm to port | Docs: "30+ FPS on most modern phones" (generic) | A comparison paper (arXiv 2406.15649) reports MoveNet best of OpenPose/PoseNet/MoveNet/MediaPipe on static images; says self-occlusion and camera placement hurt all. Not pull-up specific. | Apache-2.0 widely stated, **not confirmed this session (unverified)** | about +8 MB lib + 3-12 MB |
| RTMPose via ncnn/ONNX | mmpose says Android ncnn examples exist (repo not located, unverified). | High: NDK/JNI build | 9-45 ms SD865 (above) | same as RTMPose | Apache-2.0 | larger, needs native build |
| YOLO-pose (Ultralytics) | not pursued | Medium | not confirmed | not confirmed | **AGPL-3.0 or paid Enterprise** (ultralytics.com/license; Qualcomm AI Hub also lists AGPL-3.0). Course project could live with AGPL if the source is published, but it adds a legal obligation for no demonstrated gain. | n/a |
| Higher resolution 1280x720 | no dependency | Trivial (ImageAnalysis resolution) but see below | Costs CPU for YUV to RGB conversion; ML Kit internally resizes, so gain unverified | n/a | n/a | none |

Notes:
- Qualcomm's RTMPose-Body2d page lists 133 joints (wholebody), 17.9M params, 68.5 MB float. That is a different (wholebody) variant and is not the model to use; ignore the 0.8 ms NPU numbers there.
- One search snippet claimed 1-3 ms ncnn latencies for RTMPose; the mmpose README table says 9.0 / 13.9 / 26.4 / 45.4 ms. I used the README.

## Cheap software fixes (apply to whichever backend)

1. **Crop tracking and re-run.** Top-down models need the person centred. Take the bounding box of confident shoulders/hips/wrists from the previous frame (or the ML Kit pose on the first frame / after loss), pad about 25-30% (extra above, since hands are overhead), make it 3:4, resize to 192x256. This is the same idea as the MoveNet tutorial's crop algorithm (it says previous-frame crop gives "much better prediction quality without sacrificing the speed"). When torso confidence drops, fall back to the full frame. Crop from the camera frame at higher resolution than 640x480 if possible (e.g. 1280x720 ImageAnalysis), since a 3 m person is only about 200-300 px tall at 640x480.
2. **Confidence gate.** Per-keypoint score below a threshold (start 0.3, tune) means "missing"; never feed missing points to the engine; do not interpolate more than a few frames. AGENTS.md rule: log low-confidence, do not announce.
3. **One Euro filter** (Casiez, Roussel, Vogel, CHI 2012; implementations in Kotlin/Java are a ~40 line class). Tuning per the authors (cristal.univ-lille.fr/~casiez/1euro): set beta=0, mincutoff about 1 Hz, move fast and raise beta until lag disappears; lower mincutoff to cut slow jitter. No pose-specific values found; tune on recordings. Apply to x,y in normalised coordinates, timestamp from the camera clock. Do not smooth before saving the raw keypoints (keep raw in pose.csv).
4. **Use angles, not absolute positions,** in the algorithm where possible (a study on MediaPipe with exercises reports joint angles are more reliable than absolute positions).
5. **Camera placement** (side view, bar not between camera and arms, plain background, clothing contrasting with the bar) probably matters as much as the model; the comparison paper names camera position and self-occlusion as the common failures.

## Minimal integration plan (interface unchanged)

Our interface needs 13 landmarks x,y,confidence per frame on the shared clock.
1. Add `PoseBackend` interface: `fun detect(frame, tsNanos): List<Landmark13>?`. Existing ML Kit code becomes `MlKitBackend`.
2. `RtmPoseBackend`: dependency `com.google.ai.edge.litert:litert:2.5.0`; put `rtmpose_s_fp16.tflite` in `assets/`, mark it `noCompress` for `tflite`. `CompiledModel.create(assets, name, Options(Accelerator.GPU))`; on exception or init failure retry with `Accelerator.CPU` (CPU accelerator name unverified; check the 2.5.0 API), and if that fails, fall back to ML Kit.
3. Preprocess: NV21/YUV to RGB, crop box, resize to 192x256, normalise mean [123.675, 116.28, 103.53], std [58.395, 57.12, 57.375], planar CHW float [1,3,256,192]. Outputs: simcc_x [1,17,384], simcc_y [1,17,512]; x = argmax/2 on the 192-wide input scale, y = argmax/2 on the 256-high scale; map back through the crop. Score: use the max SimCC value (peak height) as confidence (the card does not define a score; normalisation unverified, so calibrate on data).
4. Map COCO-17 indices to our 13 (nose 0, shoulders 5/6, elbows 7/8, wrists 9/10, hips 11/12; that is the COCO order, same as the MoveNet table above).
5. Run on the existing single analysis executor with `STRATEGY_KEEP_ONLY_LATEST`; timestamp with the frame's sensor timestamp on the elapsedRealtimeNanos clock (as now).
6. Add the One Euro filter and gate after the backend, before the engine. Keep recording raw outputs.
7. Dev switch in settings to choose ML Kit or RTMPose, so the same session can be compared.

Fallback order: RTMPose GPU, RTMPose CPU, ML Kit accurate. Second fallback for the model (if s is weak): RTMPose-m at the same input (needs a model conversion that I did not find a ready LiteRT file for; unverified; only `RTMPose-s-LiteRT` was found in litert-community, and the same org lists MediaPipe PoseLandmarker lite/full/heavy). If RTMPose is not workable in time, second choice is **MediaPipe Pose Landmarker heavy with tasks-vision 0.10.35** (keeps minSdk 26) or 1.4.0 with minSdk raised to 28.

## What to measure on the phone (decides it, 1 session)

Record one pull-up session with the phone setup and run all backends offline on the saved video, same frames:
- **Per-wrist/elbow/shoulder detection rate** (confidence > gate) over the whole set, particularly at the top and bottom positions.
- **Hand-labelled ground truth on about 40 frames** (wrists, elbows, shoulders; label every 10th frame of 2 reps); report pixel error normalised by shoulder width, per backend.
- **Rep-count agreement** with IMU count (the algorithm outputs already exist), and wrist-y trajectory smoothness (jitter = std of second difference).
- **Latency**: p50/p95 inference ms and effective FPS on the user's phone, GPU vs CPU; check thermals after 5 min.
- **APK size** after adding each.
Decide: choose RTMPose if detection rate for wrists/elbows is clearly higher and p95 latency is under 40 ms; otherwise keep ML Kit plus filter.

## Report in three parts

**Verified (I ran it)**
- Google Maven metadata for `com.google.mediapipe:tasks-vision`: latest/release 1.4.0 (lastUpdated 20261215); versions include 0.10.35, 1.2.3, 1.3.0.
- AAR manifests: minSdk 24 for 0.10.35 and 1.2.3; **28 for 1.3.0 and 1.4.0**. AAR sizes: tasks-vision 1.4.0 459,594 B, 0.10.35 ~226,903 B (0.10.33 header); tasks-core 1.4.0 34,908,200 B, 0.10.35 21,342,753 B.
- Pose Landmarker model sizes (HTTP headers): lite 5,777,746 B, full 9,398,198 B, heavy 30,664,242 B.
- `com.google.ai.edge.litert:litert` latest 2.5.0 (lastUpdated 20261217), AAR 8,478,069 B, minSdk 24, arm64 libLiteRt.so 6.2 MB.
- ML Kit `pose-detection-accurate` latest is 18.0.0-beta5 (lastUpdated 2024-08-07), i.e. ML Kit has had no update for over two years, which is itself a reason not to expect a fix.
- App currently pins `camera 1.7.0`, minSdk 26, ML Kit pose-detection and -accurate 18.0.0-beta5 (read from app/build.gradle.kts).
- mmpose LICENSE is Apache 2.0.
- Web-read facts (not run): RTMPose table, RTMPose-s LiteRT card, MoveNet tutorial/crop algorithm, ML Kit page, One Euro guidance.

**Written but unverified**
- Everything about expected on-device FPS for our phone; RTMPose accuracy on pull-ups; that RTMPose beats ML Kit on this task; that BlazePose family shares ML Kit's errors; that RTMPose-s with LiteRT 2.5.0 works (card tested 2.2.0); SimCC peak as confidence; MoveNet's license; MediaPipe model license; ncnn Android demo repo existence; whether 1280x720 helps.
- The integration plan and filter parameters have not been written as code or compiled.

**Not done**
- No code changes, no build, no on-device or video benchmark, no pull-up-specific paper found (searches for MediaPipe/MoveNet/YOLO pull-up counters returned only generic Python rep counters, e.g. github.com/TylerVenner/AutoRep, none with accuracy data).
- Did not evaluate RTMO, ViTPose, or Qualcomm AI Hub NPU packaging.

**Needed from the owner**
- Approval to add the dependency `com.google.ai.edge.litert:litert:2.5.0` and the asset `rtmpose_s_fp16.tflite` (download from huggingface.co/litert-community/RTMPose-s-LiteRT, verify size 11.1 MB; the sha256 is not published on the card, so compute and record it), plus `androidResources { noCompress += "tflite" }` in build.gradle.kts.
- Phone model name (for GPU delegate expectations) and one recorded pull-up video when the bar is available.

## Sources
- RTMPose paper abstract: https://arxiv.org/abs/2303.07399
- mmpose RTMPose README (AP, ncnn latencies): https://raw.githubusercontent.com/open-mmlab/mmpose/main/projects/rtmpose/README.md
- mmpose LICENSE: https://raw.githubusercontent.com/open-mmlab/mmpose/main/LICENSE
- RTMPose-s LiteRT card: https://huggingface.co/litert-community/RTMPose-s-LiteRT
- Qualcomm RTMPose-Body2d (wholebody, not used): https://huggingface.co/qualcomm/RTMPose-Body2d
- MediaPipe Pose Landmarker (Android): https://developers.google.com/edge/mediapipe/solutions/vision/pose_landmarker/android
- MediaPipe releases (1.3.0 raised minSdk 24 to 28): https://github.com/google-ai-edge/mediapipe/releases
- Google Maven metadata: https://dl.google.com/dl/android/maven2/com/google/mediapipe/tasks-vision/maven-metadata.xml and https://dl.google.com/dl/android/maven2/com/google/ai/edge/litert/litert/maven-metadata.xml
- MoveNet tutorial and crop algorithm: https://www.tensorflow.org/hub/tutorials/movenet
- ML Kit pose detection: https://developers.google.com/ml-kit/vision/pose-detection
- Pose library comparison (occlusion, camera position): https://arxiv.org/abs/2406.15649
- One Euro filter: https://cristal.univ-lille.fr/~casiez/1euro
- Ultralytics license: https://ultralytics.com/license
