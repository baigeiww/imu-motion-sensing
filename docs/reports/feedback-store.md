# Report: feedback + store modules

## Verified
- Nothing compiled or run (rule: sub-agents never run Gradle). Only check run: `date -u -r 1767323045` = `20260102_030405`, which the folder-name test depends on.

## Written but unverified (not compiled, tests not run)
Files, all new:
- app/src/main/kotlin/com/imu/pullup/feedback/: `AlertText.kt` (AlertText, CueText), `CueLimiter.kt` (CuePriority, CueLimiter, FatigueCue, PendingCue, dropStale, VibrationPatterns), `Feedback.kt`
- app/src/main/kotlin/com/imu/pullup/store/: `StoreFormat.kt` (CsvUtil, PoseColumns, SessionNaming, MetaJson, StorePaths), `SessionHandle.kt` (SessionHandle, internal SafeWriter), `SessionStore.kt`
- app/src/test/kotlin/com/imu/pullup/feedback/FeedbackLogicTest.kt (9 tests), .../store/StoreFormatTest.kt (8 tests). JUnit 4 + kotlin.test only.

Final signatures (as specified):
- `object AlertText { fun label(AlertType): String; fun spoken(AlertType): String }`
- `class Feedback(context: Context)`: `val voiceAvailable: Boolean`; `@Volatile var voiceEnabled / vibrationEnabled / speakRepNumbers`; `alert(AlertType)`, `repCounted(Int)`, `fatigueHigh(Int)`, `resetSet()`, `calibrationDone()`, `calibrationFailed()`, `sensorLost()`, `sensorBack()`, `cameraLost()`, `speak(String)`, `release()`. All catch Throwable.
- `class SessionStore(context)`: `val root: File`; `create(nowMs = System.currentTimeMillis()): SessionHandle`; `list(): List<SessionSummary>`; `delete(File)`; `exportZip(File): File`.
- `class SessionHandle(val dir: File)`: `imuCsvWriter: Writer`, `videoFile: File`, `errorCount: Int`, `writePose(PoseFrame)`, `writeEvent(Long, String, String)`, `writeRep(RepRow)`, `updateMeta(vararg Pair<String,String>)`, `flush()`, `close()`.

Behaviour and decisions to know:
- Voice: TTS created once, zh-CN then Locale.CHINESE; async init; calls before init are queued (max 5, entries older than 3 s dropped). `voiceAvailable` is optimistically true during init and becomes false if init fails or no Chinese voice exists; then a short beep (ToneGenerator) replaces speech. Audio focus is GAIN_TRANSIENT_MAY_DUCK, abandoned when the last utterance ends.
- Limits: 1 spoken cue per 2.5 s, same cue key per 6 s. SAFETY (fatigueHigh, sensorLost) ignores the 2.5 s gap and flushes the TTS queue, but still obeys the per-key 6 s. Rep numbers are LOW priority: they are dropped if a cue was just spoken and never delay a following alert. Alert vibration has its own limiter (0.8 s global, 6 s per alert type).
- Fatigue cue thresholds (70/90) are constructor defaults in `FatigueCue`, not in core Config.kt (app cannot edit core). Move them if you want them tunable.
- Vibration uses VibratorManager (API 31+) else Vibrator; `VibrationEffect.createWaveform`, guarded by hasVibrator and try/catch.
- Store: all files appended with "\n" line ends. pose.csv columns: `tNanos,inferenceMs`, then per key `<key>_x,<key>_y,<key>_conf` in this order: nose, left_shoulder, right_shoulder, left_elbow, right_elbow, left_wrist, right_wrist, left_hip, right_hip, left_knee, right_knee, left_ankle, right_ankle (empty cells if missing). reps.csv header: `index,concentricSec,eccentricSec,velocityMps,romCm,source,alerts,confidence`. events.csv header: `tNanos,type,detail`.
- meta.json is a flat string map written by my own mini JSON (all values strings, e.g. `"repCount": "12"`); the decoder also accepts bare numbers. `create()` writes `startedAtMs`. `updateMeta` may be called after `close()`.
- A daemon thread per handle flushes every 2 s; imu.csv writer is a thread-safe wrapper (write errors counted, never thrown). Writing to imuCsvWriter after close() is silently dropped.
- `exportZip` is the one method that can throw (IOException, if the folder is not directly under root or I/O fails); call it off the main thread. Entries are `<folder>/<file>`; `*.tmp` skipped. Zipping a folder still being recorded gives a partial video.mp4.
- `delete` silently ignores folders that are not a direct child of root (symlinks resolved).
- Assumes minSdk >= 26 (AudioFocusRequest, createWaveform, java.nio.file.Files).
- Risk spots to check at compile time: `override fun onError(String?)` with `@Deprecated` in the UtteranceProgressListener anonymous object; `return@safe` inside nested inline `synchronized` in Feedback; `SafeWriter` overriding `Writer.write(String,Int,Int)` with `guard` expression bodies.

## Not done
- No compile, no test run, no on-device check of TTS, audio ducking or vibration feel.
- No integration: nothing calls these classes yet; nobody sets `speakRepNumbers`.
- Fatigue thresholds not in Config.kt (see above).

## What the owner must add
- Manifest: `<uses-permission android:name="android.permission.VIBRATE"/>`. TextToSpeech may need `<queries><intent><action android:name="android.intent.action.TTS_SERVICE"/></intent></queries>` for package visibility (Android 11+), otherwise the engine may not bind on some devices.
- FileProvider for sharing exports: a `<cache-path name="exports" path="exports/"/>` entry in the provider paths XML (zips go to `cacheDir/exports`).
- Dependencies: none beyond existing `:core` project dependency (AlertType) and test deps `junit:junit:4.13.2` + `kotlin-test-junit`.
- Core's `SessionCsv` writes into `handle.imuCsvWriter` itself (write its header there too); the store does not write an imu.csv header.
