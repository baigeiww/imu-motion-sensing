# demo report (DemoScript)

Files: app/src/main/kotlin/com/imu/pullup/demo/DemoScript.kt, app/src/test/kotlin/com/imu/pullup/demo/DemoScriptTest.kt. Nothing else touched. Synthetic data: proves logic only.

## Verified
Nothing. Not compiled, tests not run (Gradle forbidden). Code re-read for compile errors only.

## Written but unverified
- DemoScript with the exact API (plan, imuSamples, visionFeatures, durationNanos, DemoKind, DemoRep). Time-continuous model (height/acceleration are functions of t), so IMU 100 Hz and vision 30 Hz share one clock. 2.5 s quiet hang, 12 reps (dur 2.2 s growing +0.08 s per rep to 3.08 s, 0.6 s pause, travel 0.4 m), 1.5 s rest. Fatigue: expected speed loss about 26% at rep 12 (score about 50), about 6% at rep 4. Mount: fixed up-vector (0.42,-0.58,0.70) with seeded random roll, seeded bias/drift, accel noise 0.002 g, gyro noise 0.07 dps. Vision shoulder tilt 1.4 deg (8 deg on the twist rep) so vision also corroborates twist.
- Differences from Synthetic.kt: heights are continuous across reps (rep 12 starts from the incomplete hang height 0.152 m and returns to 0, so vision does not teleport); kipping swing is 9 deg instead of 12 (lower risk of spurious extra cycles from tilt-induced vertical error; peak swing rate still about 8x baseline vs the 3x rule); fast descent uses 85% rise / 15% descent (about 0.46 s) to clear the 0.56 ratio even as reps slow; pause 0.6 s.
- Tests: plan; monotonic clocks and non-axis-aligned mounting; determinism; fused replay (12 RepCompleted 1..12, calibration successful, alerts on 5/8/10/11/12 of expected type, no alert at all on 1-4,6,7,9, fatigue last >= 35 and >= first nonzero + 20); IMU-only and vision-only each count 12.

Least sure of (could not run): (a) fused count exactly 12 for the late slow reps, because IMU/vision cycle end times must be within 0.6 s (vision ends via dwell slightly before true end; rep 12 descent is 1.54 s) - a mismatch would yield 13 reps; (b) the kipping rep not splitting into extra IMU cycles; (c) FAST_DESCENT, since it also needs vision to corroborate (vision down time at 30 Hz); (d) fatigue thresholds 35/+20 (my estimate is about 50 vs about 13); (e) vision-only 12 reps incl. rep 11/12 transition. No engine fault observed from reading the code. If an assertion fails, adjust constants in the companion object (SLOWDOWN_SEC, KIP_SWING_DEG, fast fraction) and report; do not weaken the tests.

## Not done
Not compiled/run. No wiring into SessionController/UI (needs owner: call DemoScript().imuSamples()/visionFeatures() and feed on one executor with the same time-merge as the test helper `replay`). No files needed from the owner beyond that.
