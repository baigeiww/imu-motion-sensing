# Label reconcile: protocol vs :eval vs app

Task: read-only comparison of [data-collection-protocol.md](../data-collection-protocol.md), the `:eval` tool (brief [codex-brief-eval.md](../codex-brief-eval.md) and the code now in `eval/src/main/kotlin/com/imu/pullup/eval/{Inputs,EvalMain,Metrics,Report}.kt`), and what the app writes (`store/StoreFormat.kt`, `SessionStore.kt`, `SessionHandle.kt`, `SessionController.kt` meta keys). Nothing was compiled or run. No code or protocol file was edited.

## 1. Verified (what I read)

Matches, no action needed:
- `labels/sets.csv` header, `labels/reps.csv` header: identical in protocol, brief and `Inputs.kt` (`session,set,planned_reps,actual_reps,rpe,to_failure,subject,notes` / `session,set,rep_index,form_label,notes`). Eval is strict on the exact header (a UTF-8 BOM on line 1 is tolerated), and CRLF, quoted commas and newlines in `notes` are handled.
- Label vocabulary: `standard,kipping,short_rom,incomplete_hang,fast_descent,twist_lean` equals `AlertType.entries.lowercase()` plus `standard`. Several rows for one rep are accepted; `standard` mixed with a fault on the same rep is rejected, which matches the protocol (standard only when there is no fault).
- Live-file headers written by the app (`index,concentricSec,eccentricSec,velocityMps,romCm,source,alerts,confidence` and `tNanos,type,detail`) match what `checkLiveFiles` demands. `imu.csv` is written by `SessionCsv` and read by eval via `SessionCsv.read`.
- meta.json: app writes `configOutputHz` (string), `startedAtMs`, `measuredHz`, `device`, `android`, `clock`, `durationSec`, `repCount`, `videoStartNanos`, `videoOk`, `rateNote`, `ratePersisted`. Eval only reads `configOutputHz` (default 100 if absent) and accepts a flat string dictionary (app's `MetaJson` output is such). OK.
- Eval does not read `pose.csv` or `video.mp4`; vision features come from `imu.csv` rows. Protocol's check for pose/video files is only a field sanity check.
- Set numbering: eval numbers sets by order of engine `RepCompleted(index==1)` restarts, 1-based. Protocol "一会话一组, set=1" is consistent. Rest gap that restarts the index is `Config.restSec = 7.0` s.
- Eval fails fast (exit 2, Chinese message with file and line) on: header mismatch, blank/non-numeric `rpe` or `actual_reps`, `rpe` outside 0-10, `to_failure` not 0/1, duplicate (session,set), a `sets.csv` session with no folder under the sessions root, a `reps.csv` row whose (session,set) is not in `sets.csv`, unknown `form_label`.

## 2. Mismatches and fixes

Priority: M1 is a blocker for the negative samples (N3), M2 and M3 will probably each cause a failed or wrong run on the day.

### M1 (BLOCKER, app or eval): zero-rep sessions have no `reps.csv` / `events.csv`
- Fact: in `SessionHandle`, `repsWriter` and `eventsWriter` are `by lazy`, so the files are only created when the first rep or event is written. `eval/Inputs.kt::checkLiveFiles` calls `.rows(...)` -> `input()` which errors "缺少输入文件" if the file is absent. The N3 (walk, adjust belt, 0 reps) sessions, and any session where the engine detects nothing, would abort the whole evaluation run with exit 2.
- Fix, eval side (preferred, one line of risk): in `checkLiveFiles`, skip a file that does not exist (live `reps.csv` and `events.csv` are not used by any metric; only validate the header/rows if present). Do NOT make missing `imu.csv`/`meta.json` optional beyond what already exists (`meta.json` missing currently errors via `outputHz`; also make missing `meta.json` fall back to 100 Hz with a note, or keep the error, owner's choice).
- Alternative app side: make the two writers eager in `SessionHandle`. Rejected as primary because the app is already built and tested, the eval change is smaller, and old/partial sessions would still lack the files.
- Protocol: no change, except the self-check step 7 (section 7 of the protocol) must not demand `reps.csv`/`events.csv` for a 0-rep session.

### M2 (protocol): session folder name format
- Protocol examples use `2026-12-19_10-32-05`. The app writes `yyyyMMdd_HHmmss` (e.g. `20261219_103205`), with `_2`, `_3` appended on a collision (`SessionNaming`).
- Fix (protocol): in 4.1 and 4.2 change the examples to `20261219_103205` and `20261219_104130`; replace "文件夹命名格式未验证" with "格式为 yyyyMMdd_HHmmss（本地时间），同一秒冲突时加 _2；以 App 记录页和导出的文件夹名为准，逐字复制". Also remove "格式未验证" from the header note. Tell the person typing labels to copy the folder name from the exported folder (typos otherwise give "找不到会话目录").

### M3 (protocol + eval): labelled sessions must exist in the sessions root, and the root must contain only session folders
- Eval aborts if any `sets.csv` row names a session folder that is not under `<sessionsRoot>` (so a voided set whose zip was not exported, or a typo, kills the run), and treats every direct subfolder of the root as a session (`labels/` and the output folder are excluded only by canonical path). A stray folder (for example an unzipped `exports/`, `.DS_Store` is a file so fine) would be replayed and fail on missing `imu.csv`.
- Fix (protocol): add to section 5: "解压后的 `sessions/` 里只放会话文件夹；`labels/` 和输出目录放在 `sessions/` 之外（例如 `data/sessions`, `data/labels`, `data/out`）；作废的组（第 6 节安全条款）在 `sets.csv` 里整行删掉，并把该会话文件夹移到 `sessions_void/`。" Add the CLI line: `EvalMainKt data/sessions data/labels data/out`.
- Fix (eval, optional): skip subfolders that do not contain `imu.csv` with a stderr warning instead of failing. Not required if the protocol is followed.

### M4 (protocol): fields eval requires to be numeric on every `sets.csv` row
- Eval requires `planned_reps` integer >= 0, `actual_reps` integer >= 0, `rpe` number 0-10 (blank fails), `to_failure` 0/1. Protocol is silent on G (planned reps unknown), N2, N3.
- Fix (protocol), add under 4.1: "任何单元格不能留空（`notes` 和 `subject` 除外）。力竭组 `planned_reps` 填 0。N2、N3 的 `rpe` 填 0，`planned_reps` 填 0，`actual_reps` 填 0。" Caveat to record in the report: a set with `rpe=0` and a detected fatigue update enters the fatigue Spearman; N2/N3 will normally produce no fatigue update, so they are excluded automatically (eval only pairs sets that have a `FatigueUpdate`). Do not give N2/N3 fake RPE values.
- Also: say in the protocol that the file must be saved as UTF-8 CSV (Excel "CSV UTF-8"); BOM and CRLF are tolerated, semicolon separators and a localised header are not.

### M5 (protocol): `rep_index` alignment is by index, not by time
- Eval compares alerts to labels by `(session,set,rep_index)` where the engine's index is its own counter. The protocol (correctly) says `rep_index` follows the video, "不是 App 的计数". If the engine misses or double-counts rep 3, every later rep is shifted, and per-type TP/FP/FN for that set become wrong (silently, no error).
- Fix (protocol): add a sentence: "评估按次序号对齐。若 App 计数与实际次数不等（`reps.csv` 的 `index`），该组的告警 P/R 只能作参考；在 `sets.csv` 的 `notes` 里写 `count_mismatch`。" Also keep forms-per-set short (<= 8 reps, already the plan) to limit the damage.
- Fix (eval, optional, only if time): flag sets where `counted != actual_reps` in the form-alert table (exclude them from the "clean" P/R, or report both). Not required for the first run; the report should state the limitation.

### M6 (protocol, eval-side check): meaning of `actual_reps` and "valid"
- Brief says `actual_reps` is "the true number of valid reps"; protocol counts every complete up/down cycle including deliberately faulty ones (kipping etc.), excluding jitter, drop-offs, and the failed last attempt. Eval compares `counted - actual_reps` with `counted = detected RepCompleted`, i.e. engine reps including faulty ones, so the protocol's definition is the one that matches. "valid" in the brief is ambiguous but does not change the arithmetic.
- Fix: no code change. Protocol stays. Add the sentence to `summary.md` header of the eval report when it is written ("actual_reps 含故意做错但完整的往复；不含力竭最后一次未完成的尝试"). Ask the owner to confirm once. Unverified: whether the engine counts a very short_rom or kipping repetition as a rep at all; if it does not, that shows up as an under count and is a genuine detection result, not a labelling problem.

### M7 (protocol): set splitting by rest and 7 s limit
- `Config.restSec = 7.0`: a pause of 7 s or more inside a session restarts `index` and begins a new eval set. Protocol step 4 says rest 10 s after the set (fine), but the slow tempo set H (3 s up, 3 s down), the failure set G (long grind), or a long hang at the bottom could contain a gap near 7 s and produce two engine sets for one labelled set. Eval then misaligns: labelled set 1 is compared with engine set 1 only, and engine set 2 shows up as an unlabelled set (counted in `unlabelled`).
- Fix (protocol): add "组内任意两次之间悬挂不超过 5 秒；超过 7 秒 App 会当作新的一组。若发生，在 `sets.csv` 该行 `notes` 写 `split_gap`，并同时在 `sets.csv` 用 set=2 补一行（actual_reps 填后半段次数，rep_index 在 reps.csv 对应后半段从 1 重新编号）。" This matches how eval numbers sets (by index restart), so the labeller must also restart `rep_index` at 1 for the second part. Confirm `restSec` against what the app config actually uses (read from `Config` default; the app builds `Config(outputHz = rate)` so default 7.0).
- Protocol currently says "同一个会话里连做多组会被休息间隔切成多个 set，编号按出现顺序 1、2、3" which is right; only the rep_index restart rule is missing.

### M8 (protocol): label vocabulary, naming only
- No mismatch in the six strings. One trap: protocol section 3.1 table puts `standard`/`H`/`G` in the label column and `notes` examples like `standard_A3`; fine. But the doc also uses the words 摆动/半程 in prose; the CSV must use the English tokens, case-sensitive lower case (eval compares `AlertType.name.lowercase() == type` after trim; `Standard` or `Kipping` fails).
- Fix (protocol): add "form_label 必须小写英文，不加引号，不用中文".

### M9 (protocol, minor): extra files and keys the protocol mentions but the app does not guarantee
- Section 5 step 3 and self-check step 7 require `reps.csv`, `events.csv`, `pose.csv`, `video.mp4` in every session. By M1, `reps.csv`/`events.csv` are absent for 0-rep sessions and `pose.csv` is absent when the camera stream never ran (lazy). Fix (protocol): "N3（0 次）会话允许没有 reps.csv/events.csv；缺 pose.csv 或 video.mp4 表示相机流没启动，需记在异常页". Do not treat it as a fatal check on the day.
- Self-check step 8 `configOutputHz`: the key exists exactly as written, value is the nearest standard rate string (e.g. `100.0`); it is never "measured raw". Protocol wording "约为实测值" is fine; add that `measuredHz` holds the raw number.

### M10 (set numbering by the labeller): single-set sessions
- Protocol: set always 1. Eval: engine set 1 is the first `RepCompleted(index==1)` block. If the app has an engine warm-up that produces a spurious first block (for example 1 stray rep before the real set), the real set becomes engine set 2 and the label for set 1 compares against the stray. Unverified (not observable without data). Mitigation: protocol already requires 2 s static calibration and "stand still at the start"; keep it. If seen, tell the labeller to use the engine's set number, which is visible in the eval `per_set.csv`.

## 3. Proposed protocol edits in one list (all small)

1. 4.1 and 4.2 examples: session names `20261219_103205`; drop "格式未验证".
2. 4.1: no empty cells except `notes`/`subject`; G `planned_reps=0`; N2/N3 `planned_reps=0, actual_reps=0, rpe=0`; UTF-8 CSV.
3. 4.1: voided sets deleted from `sets.csv`, session folder moved out of `sessions/`.
4. 4.2: lower-case English `form_label`; `rep_index` restarts at 1 in each engine set; `notes=count_mismatch`/`split_gap` conventions; alignment is by order.
5. Section 2: gaps between reps in a set <= 5 s (engine rest limit 7 s).
6. Section 5: directory layout `data/sessions`, `data/labels`, `data/out` and the CLI line; allowed missing files for 0-rep sessions.

Eval-side edits: only M1 is required (skip absent live `reps.csv`/`events.csv`). App-side edits: none required.

## 4. Written but unverified

- Everything above is by reading code; no test was run, nothing compiled (eval code is still being written by Codex; files read: Inputs.kt, EvalMain.kt, Metrics.kt, Report.kt as of now, later changes could move behaviour). I did not read `EvalTest.kt` or the full `Report.kt`.
- M1 root cause (lazy writers) is read from `SessionHandle.kt` lines 40-50 and `Inputs.kt` `checkLiveFiles`; not reproduced.
- Whether `RepEngine` can emit an `Alert` before any `RepCompleted` (in `EvalMain.replay`, `sets.last()` would throw `NoSuchElementException` caught by `runCli` as a generic failure): not checked; ask the Codex author to guard it.
- `Config.restSec = 7.0` taken from `Config.kt`; the app's `Config(outputHz = rate)` leaves it default.

## 5. Not done

- No edits to the protocol, eval, or app (task was read-only except this report); no test of a labelled sample; did not check `docs/reports/protocol.md`.
