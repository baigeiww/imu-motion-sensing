# remote-client (phone side of remote pose protocol)

## Verified
Nothing executed. Gradle not run (AGENTS rule); no kotlinc available. Only re-read for compile errors.

## Written but unverified (NOT compiled, tests NOT run)
Main: `app/src/main/kotlin/com/imu/pullup/camera/remote/`
- `MiniJson.kt` hand-rolled parser (objects, arrays, strings/escapes, Long/Double, true/false/null, also NaN/Infinity/-Infinity; depth limit 32; returns null on malformed, never throws).
- `RemoteProtocol.kt` request headers (X-Rotation snapped to 0/90/180/270, X-T-Nanos), `parsePose`, `parseHealth`, data classes `RemoteHealth`, `RemoteResult(frame, extra, serverMs, width, height)`. Landmarks restricted to the 17 protocol keys; bad point (not [x,y,c], non-finite, x/y outside -0.2..1.2) is dropped; c clamped 0..1; unknown keys ignored; `extra` kept as separate map; error body or missing "landmarks" object -> null.
- `RemoteLink.kt` pure state machine (UNAVAILABLE start; health every 2 s via `healthDue`; `onHealthResult`, `onPoseRequestStarted/Result`, `shouldUseRemote(now)`; 2 consecutive failures (health or pose) or pose pending > 1.5 s -> UNAVAILABLE; 1 health success -> CONNECTED; late pose results while UNAVAILABLE ignored).
- `RemotePoseClient.kt` HttpURLConnection (keep-alive, bodies fully drained, connect 300 ms / read 400 ms, host/port configurable, defaults 127.0.0.1:8765), `infer(jpeg, rotationDegrees, tNanos): RemoteResult?`, `health(): RemoteHealth?`, `bitmapToJpeg(bitmap, quality=80)` with a reused ByteArrayOutputStream (synchronized). Never throws; short reason in `lastError`. Result frame is stamped with the caller's tNanos, not the echo.
Tests: `app/src/test/kotlin/com/imu/pullup/camera/remote/RemoteProtocolTest.kt` (10 tests), `RemoteLinkTest.kt` (10 tests); JUnit4 + kotlin.test.

## Not done
- Compile, run tests (main session: `:app:testDebugUnitTest`, read XML counts).
- Wiring into PoseCameraController / UI (which thread calls infer, when to call health, fallback to on-device pose).
- Owner must add: INTERNET permission, cleartext HTTP (network security config or usesCleartextTraffic) for 127.0.0.1 / LAN host.

## Assertions I am least sure of
1. `deepNestingRejectedNotCrashed`: 5000 nested `[` must yield null (depth limit 32), not StackOverflow.
2. `dropsBadPointsAndClampsConfidence`: `left_elbow [1.15,-0.15,0.5]` kept (inside -0.2..1.2 as float) and `left_wrist [..,null]` dropped.
3. `poseRequestPendingOver1500msDisconnects`: boundary is strictly greater than 1.5 s (1500 ms still OK, 1501 ms not).
4. `parsesNormalResponse`: `"ms":12.4` rounds to 12; `t` as integer literal is kept as exact Long.
5. Kotlin compile details: `while(true)` functions with `continue` inside `when` (needs Kotlin >= 1.4), `assertNotNull` returning the value.
6. Client: `HttpURLConnection` keep-alive reuse relies on draining the body and not calling disconnect(); unverified on device. A 400 ms read timeout may be tight for the first (cold) request.
