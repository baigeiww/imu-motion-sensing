# Pull-up core integration

All public types live in `com.imu.pullup.core`. Use one engine per session. Serialize BLE, pose and timer callbacks on a single thread, using the same monotonic nanosecond clock. Keep the belt fixed throughout the session.

```kotlin
val config = Config(outputHz = deviceRateHz)
val parser = WitParser(config)
val engine = RepEngine(config) { event ->
    when (event) {
        is RepCompleted -> displayRep(event.index, event.metrics)
        is Alert -> showCue(event.type, event.repIndex)
        is FatigueUpdate -> displayFatigue(event)
    }
}
val log = SessionCsv(writer)

fun onBytes(bytes: ByteArray, receivedAt: Long) {
    for (sample in parser.feed(bytes, receivedAt)) {
        log.write(sample)
        engine.onImu(sample)
    }
}

fun onPose(t: Long, points: Map<Joint, Keypoint>, barY: Float?) {
    val features = visionFeatures(t, points, barY, config)
    log.write(features)
    engine.onVision(features)
}
```

The app supplies the writer, measured device rate and display callbacks. Start recording before the quiet hang. Wait for `engine.calibration?.successful == true` before starting IMU reps. A failed window returns false and the next window starts automatically. If the belt moves on the body, start a fresh session. For a separate calibration screen, feed a `Calibrator` and pass the successful result to `RepEngine`.

Use image coordinates with y increasing downward. Divide pixel x and y by the same image dimension. Use the same scale for bar height. A missing bar defaults to mean wrist height. The nose-to-chin offset and assumed shoulder width are configurable. A side view with overlapping shoulders can make normalization unreliable. Reject occluded landmarks at the pose adapter. The vision detector requires a usable normalized nose height.

Call `engine.advanceTime(nowNanos)` during silence, then inspect `engine.streamHealth`. Each input also advances deadlines. The last unmatched rep can arrive after a delay. Allow a short stationary tail to establish the bottom, then call `parser.finish()`, `engine.flush()` and close the writer. Flush only drains completed cycles.

## Metrics and feedback

The IMU path estimates up from resting specific force and tracks its direction with a low-pass filter. It integrates projected acceleration over one candidate movement, correcting the mean to enforce zero velocity at both ends. Swing and twist measure angular speed perpendicular and parallel to up. The vision path tracks nose height relative to the bar. Both paths require a rise and return. Matching uses bottom times. Confirmed reps use IMU measurements. Vision-only range and velocity depend on the assumed shoulder width.

Each stream builds its own median reference from the first accepted reps of a set. Read `RepMetrics.suspected` for logging. Use only `Alert` for cues. The default confidence gate suppresses single-stream cues. Short range and fast descent require agreement on the deviation. Fast descent also requires a shorter descent relative to ascent. Incomplete hang compares the bottom height against the visual reference. Rest resets indices and references.

Fatigue is a clipped mapping of mean upward speed loss. Confidence is zero while collecting the baseline. A short rep can lower speed independently of fatigue. `estimatedRepsLeft` stays null. Confidence scores are heuristics.

## Protocol and device checks

`蓝牙5.0协议.docx` gives the default field table, signed little-endian encoding, conversion formulas and pitch bounds. `IMU产品介绍.docx` corroborates the ranges and describes batched high-rate output. The default 20-byte frame starts with `55 61`. Multiply signed words by 16 g, 2000 degrees/s or 180 degrees and divide by 32768. Pitch uses the same scale with a physical limit of ±90 degrees. The WY and WZ formulas repeat the WX bytes. The decoder uses each axis's byte pair from the field table.

Verify register `0x96` is in the default acceleration mode. Displacement mode shares the same header. Check the actual rate against `Config.outputHz` and reconnect with a fresh parser after rate changes. The default frame has no documented checksum, sequence or device timestamp. The parser counts rejected candidates and bytes, preserves plausible repeats and smooths arrival times. Its counters cannot measure total transmission loss.

On hardware, check that static acceleration points up, gyro and acceleration axes stay aligned, the bias remains stable after calibration, and samples arrive in order at approximately uniform intervals within a batch. Measure the BLE and camera time offset before relying on the fusion window. The specifications do not establish these conditions for the worn device and phone.

## Replay and verification

Use UTF-8 and keep callback order. The CSV header gives units. Empty feature fields mean missing observations. Save the chosen config separately, along with any externally supplied calibration. For a recording that includes its calibration hang, use `ReplayRunner.run(file, RepEngine(config, listener = ::handleEvent))`. It feeds rows without sleeping and flushes pending reps. Timer calls and raw BLE fragments are outside the CSV format.

Run from the project root.

```sh
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew :core:test --console=plain
```

The local sandbox blocked Gradle's wrapper lock and its offline lock service. [Recorded verification](core-verification.txt) uses separate main and test compilation and JUnit Platform. The local fallback is `bash core/build/local-verify/run.sh` from the root while the build directory exists.

The clean matrix replays the same synthetic sets in three modes. Signed error equals emitted count minus planned count. The false-alarm denominator includes all planned clean reps, including baseline reps. The numerator counts distinct alerted rep indices per set. The default single-stream confidence cap prevents user-facing alerts in those modes. The variable-cadence test was added after the original matrix. Its before-and-after rows use identical inputs. The fault fixtures exercise one labeled example per category. These are development regressions on generated signals. Real-session counting, coaching accuracy, motion estimates and fatigue interpretation remain unverified.
