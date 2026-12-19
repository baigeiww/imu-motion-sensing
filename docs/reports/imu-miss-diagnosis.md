# IMU misses demo rep 12 (INCOMPLETE_HANG): diagnosis

Method: no Gradle (AGENTS.md). I read `Detectors.kt`, `RepEngine.kt`, `Config.kt`, `Calibrator.kt`, `DemoScript.kt` and wrote a line-by-line Python port of the generator and `ImuDetector` in the scratchpad (`/private/tmp/claude-501/s/158728481609/scratchpad/sim.py`). Java's RNG is not reproduced, so noise differs. The port matches the real engine closely: reps 1-11 emitted, rep 10 ROM 0.49 (engine 0.491), rep 11 ROM 0.559 (engine 0.567), same up/down times to about 0.05 s.

## Verified (what I ran)
- `python3 sim.py`: detector emits 12 cycles, but cycle 12 is rejected by `plausible()`/return check (`ok=False`): integrated peak height 0.549 m, final height 0.381 m. Rule needs final <= 0.549*(1-0.42)=0.318. (`Detectors.kt:70`: `h <= height * (1 - c.returnFraction)`.) So `complete()` returns null and nothing reaches `match()`; not a flush or open-cycle problem.
- Ruled out: velocity/braking condition (cycle does complete at t=40.64 s), `flush()` (RepEngine.kt:98, irrelevant: no cycle is pending), min duration (up+down = 3.63 s, inside 1.05..6), travel (0.549 in 0.105..1.1), maxRepSec (3.63 s < 6).
- Root cause of the inflated numbers: cycle 12 starts at t=37.01 s, the exact moment cycle 11 completed, but the real rep 12 starts at 37.70 s. Same for rep 11 (starts 33.60 = end of cycle 10, true start 34.10). Reason: `complete()` fires at `Detectors.kt:128` while the braking tail of the previous descent is still above the gate. `steps` is empty, so lines 103-112 immediately open a new cycle on that tail. It then integrates a positive velocity offset of about +0.065 m/s through the 0.7 s pause.
- The pause does not clear it: the quiet-clear rule at `Detectors.kt:119` only clears while `velocity < gate*9.80665*minPhaseSec`. With gate 0.0055 g that is about 0.015 m/s, far below the 0.065 m/s of contamination. So the cycle stays open, and the constant-bias correction in `complete()` (lines 53-59) cannot remove a non-constant offset. Ascent height is inflated 0.15 m (0.549 vs true 0.40), and the end height is inflated (0.381 vs true 0.152).
- Rep 11 survives only by luck: its true end height is 0, so inflated 0.251 <= 0.325. Rep 12 ends 0.38*ROM above the bottom, so it fails.
- Sweep over end heights (seed 1/2/3, current code): end fraction 0.0 passes all; 0.2 passes seed 1,3; >= 0.25 fails every seed. Even a full descent leaves h/height ~ 0.43 against a 0.58 limit, so the margin is thin.

## Decision: (b) a real engine weakness, and (a) cannot fix it cleanly
- (a) Script only: the vision flag needs `endH - median > hangDeficit*ROM` = 0.23*0.4 = 0.092 m (RepEngine.kt:151), i.e. end fraction >= 0.23, but the IMU cycle passes only for fractions <= ~0.2. No window exists. A pause longer than 6 s before rep 12 would let `maxRepSec` clear the junk cycle (line 114), but that is unrealistic and hides the bug. Not recommended.
- (b) Would also hit a real person: any rep that follows a rep whose braking tail overlaps the end condition (common) starts with a velocity offset; a short-of-full-extension rep then loses its return-fraction margin and is silently dropped (a missed rep, never a false one).

## Smallest safe engine change
Add a Config value and use it in the quiet-clear rule only.

- `Config.kt`: add `val restSpeedMps: Double = 0.1, // Residual speed treated as rest before a movement has reversed.` (plus `require(restSpeedMps > 0)` in `init`).
- `Detectors.kt:119`: replace `velocity < gate * 9.80665 * c.minPhaseSec` with `velocity < max(gate * 9.80665 * c.minPhaseSec, c.restSpeedMps)`.

Why it is safe: the rule only fires when `!falling` (no downward acceleration seen yet) and `abs(filtered) < gate` (quiet). A genuine ascent reaches that quiet moment at its zero-acceleration point with velocity at its peak: min-jerk peak speed is 1.875*ROM/rise, which is at least ~0.3 m/s even for the shortest plausible rep (0.105 m over 0.6 s), three times above 0.1. Tail contamination is about 0.065 m/s. A cleared cycle just restarts at the next motion, so the worst case is a missed rep, consistent with the "prefer a missed alert" rule. It adds no way to create a rep, since `plausible()`, the return check and brake logic are untouched.

Simulated effect of the change (restSpeed 0.08 to 0.2, three seeds): 12/12 cycles accepted every time; rep 12 height 0.40 (true 0.40), final 0.155-0.163 (true 0.152); rep 8 SHORT_ROM unchanged (0.203-0.207). Rep 10/11 inflated ROM (0.49/0.56) should also drop to about 0.40. A lock-out variant ("require one quiet sample before a new cycle") also fixes rep 12 in the sim but I advise against it: in continuous reps braking runs straight into the next ascent (comment at Detectors.kt:126) with no quiet sample, so it would drop the start of the next ascent.

Expected side effect: demo-debug numbers for reps 10/11 change (IMU ROM, concentric time); any test asserting the old 0.49/0.567 values would need updating, and the FAST_DESCENT/TWIST_LEAN flags need re-checking after the change.

## Written but unverified
- The Python port is not the Kotlin code. Numbers above are simulation of the same logic with a different RNG; the mechanism (start time 37.01 = end of previous cycle, velocity offset above the 0.015 m/s clear bound) is read directly from the code.
- The proposed edit is not applied and not compiled; the new threshold has no real-data validation (synthetic only; per AGENTS.md this proves logic, not accuracy).

## Not done
- No edit to `Detectors.kt` / `Config.kt` (instructed to write only this report). Owner must apply the two-line change, add a regression test (a demo-like sequence with an incomplete-hang final rep, IMU only, expecting 12 reps), run `:core:test :app:testDebugUnitTest`, and re-run the demo replay.
- Not checked whether other `Config` call sites or eval tooling construct `Config` positionally (a new defaulted field appended last is safe for named args).
