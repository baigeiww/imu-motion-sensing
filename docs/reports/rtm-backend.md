# RTMPose-s backend code (written 2026-12-18) - NOTHING COMPILED, NOTHING RUN

## Model card facts (huggingface.co/litert-community/RTMPose-s-LiteRT, read today)
- Asset `rtmpose_s_fp16.tflite`, 11.1 MB, fp16 weights, float32 I/O.
- Input: `[1,3,256,192]` NCHW planar float32, RGB, 0-255 scale, `(v-mean)/std` with mean [123.675,116.28,103.53], std [58.395,57.12,57.375]. Input is a roughly centred single-person crop resized to 192 wide x 256 high. Input tensor name not stated.
- Outputs in order: 0 `simcc_x` `[1,17,384]`, 1 `simcc_y` `[1,17,512]`. Split ratio 2: coordinate = argmax/2 in input-pixel space. The card's Python sample swaps by bin count; the Kotlin sample assumes this order. Our decoder checks lengths so either order works.
- Score is NOT defined by the card. mmpose convention (min of the two peak values) is implemented; scale on this build is unverified, so calibrate the gate (framing uses 0.5, tracker uses 0.3).
- Card Kotlin sample: `CompiledModel.create(context.assets, "rtmpose_s_fp16.tflite", CompiledModel.Options(Accelerator.GPU), null)`, `createInputBuffers()/createOutputBuffers()`, `inputs[0].writeFloat(chw)`, `model.run(inputs, outputs)`, `outputs[i].readFloat()`.
- LiteRT docs page (developers.google.com/edge/litert/next/android_kotlin) shows version 2.3.0 for `litert` and an optional `litert-gpu`; it does not document close(), tensor name/shape reading, or the Options constructor shape. Tensor names/shapes are therefore not read; I rely on the documented order plus length checks.

## Files (all new)
- main `app/src/main/kotlin/com/imu/pullup/camera/rtm/`: `CocoMap.kt`, `SimccDecoder.kt`, `CropTracker.kt` (+ `CropRect`, `CropConfig`), `PreprocessMath.kt` (pure Kotlin); `RtmPoseBackend.kt` (Android, UNVERIFIED).
- test `app/src/test/kotlin/com/imu/pullup/camera/rtm/`: `SimccDecoderTest.kt` (7 tests, incl. CocoMap), `CropTrackerTest.kt` (8 tests incl. preprocess).

## API
- `RtmPoseBackend().load(context)` throws `RtmModelUnavailableException` if the asset is missing or GPU and CPU both fail (caller falls back to ML Kit). `infer(bitmap, rotationDegrees, tNanos): PoseFrame?` (Bitmap in sensor orientation + CameraX rotation; normalised upright coords; null = no result). `close()`. `acceleratorName` tells which one loaded.
- The tracker lives inside the backend and updates itself per frame; after a lost streak it falls back to the full frame (contain, black padding). Cropping uses Canvas+Matrix (black outside image). Full-frame seeding from ML Kit is not wired.

## Report
**Verified:** nothing. No compile, no tests run. Web facts above were read from the model card and the LiteRT doc page.

**Written but unverified:** all code. Least sure about:
- Compile: `CompiledModel`, `Accelerator`, `TensorBuffer` import paths (`com.google.ai.edge.litert.*`), `Options(acc)` constructor, `create(assets, name, options, null)` (null environment), `createInputBuffers()` return type (I cast to `List<TensorBuffer>`; may be a different type or already typed, in which case drop the casts), `close()` on CompiledModel (wrapped in try).
- Dependencies: whether 2.5.0 needs `litert-gpu` separately and whether the card's model works on 2.5.0 (card tested 2.2.0).
- Rotation matrix direction (setRotate clockwise for CameraX rotationDegrees) and front-camera mirroring (not handled).
- Tests I am least sure of: `outputOrderSwappedStillWorks` (fine unless xBins==yBins), `trackedCropHasAspectContainsPersonAndRoundTrips` (the containment assertion depends on padding defaults and the clamp into the image; person spans y 0.2..0.8 and the full-frame size cap could shrink it, so this may fail at the edges and need a looser check), `smallBoxGetsMinimumHeight`, the `nanAndInfinityAreIgnored` count (needs 5 confident points; 14 remain), and `cocoMapKeysAndSafety` expecting 12 landmarks. Float equality of `fullFrame` data-class compare in the lost test relies on identical computation (it is).
- Score calibration and crop paddings (padTop 0.2 etc.) are guesses.

**Not done:** model file download/sha256, gradle dependency, noCompress, wiring into PoseCameraController/SessionController, One Euro filter, ML Kit seeding, YUV-to-Bitmap path, ByteArray overload, on-device timing.

**Needed from owner:** dependency `com.google.ai.edge.litert:litert:2.5.0` (+ maybe `litert-gpu`), the asset in `app/src/main/assets/`, `androidResources { noCompress += "tflite" }`, then a main-session compile and test run.
