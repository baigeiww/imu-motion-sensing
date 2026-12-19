# pose-smoother report

Files: app/src/main/kotlin/com/imu/pullup/camera/PoseSmoother.kt, app/src/test/kotlin/com/imu/pullup/camera/PoseSmootherTest.kt

## Verified
Nothing run. NOT COMPILED, tests NOT RUN (no Gradle per AGENTS.md; re-read by hand only).

## Written but unverified
- `SmootherConfig` (minCutoffHz 1.0, beta 0.5, dCutoffHz 1.0, minConfidence 0.3, holdSec 0.3, gapSec 0.5, holdConfidenceFactor 0.5) and `PoseSmoother.smooth/reset`. One Euro per key per axis, dt from tNanos.
- Behaviour choices: held landmark confidence = INPUT confidence * 0.5 (not last accepted); non-finite x/y/confidence treated like low confidence (held/dropped); dt<=0 repeats last output with the input confidence; gap > gapSec since last accepted sample resets that key to the raw point; keys absent from a frame are not output, their state is pruned once older than holdSec (empty frame = no person); hold age measured from last accepted sample.
- 10 tests: jitter variance, ramp lag, hold-then-drop, gap reset, empty-frame prune, NaN, bad timestamps, independence, metadata/confidence, reset.

## Least sure assertions
1. `fastRampLagsLessThanTwoFrames`: hand-computed steady-state lag 1.47 frames at step 0.15 (4.5 units/s); with beta 0.5 and normalized coords a realistic speed lags much more (about 4.8/fc frames). Real pull-up speeds (~1 unit/s) lag ~3 frames at defaults; consider beta 2-5 after real data.
2. `jitterVarianceIsReduced`: expects output var < 0.5 * input var; estimated ratio ~0.1. Noise generator constant (0.0173) only needs input var > 1e-5 (est. ~1e-4).
3. `emptyFrameResetsStateOnlyAfterHold`: timing arithmetic (0.35/0.45 s offsets vs hold 0.3 / gap 0.5) done by hand.
4. `landmarksAreIndependent`: right_wrist exact 0.5 relies on lowpass of a constant being exact in Double then Float (should be).
5. `lowConfidenceIsHeldThenDropped`: held x == 0.5 within 1e-5 (constant input, should be exact); `0.1f*0.5f` vs 0.05f within 1e-6.
6. Possible compile nits: `assertNotNull(held)` smart cast on a `val` (should work); `mapOf(*lms)` with vararg of Pair.

## Not done / needs from owner
- Not wired into the camera pipeline (no edits outside the two files). Call `smoother.smooth(frame)` on the pose executor; call `reset()` on session start. Tunables live in SmootherConfig here, not core Config.kt (app-only camera code); move if you want the single-source rule.
