# protocol-fix report

Edited only `docs/data-collection-protocol.md`.

## Verified
- Re-read the edited file and grepped it: quick card present at top (8 lines); no remaining "格式未验证"; section 5 numbering is 1-6 in order.
- The CLI line comes from `eval/.../EvalMain.kt` (usage string) and `docs/codex-brief-eval.md` line 36.

## Written but unverified
- Applied M2: folder names are `yyyyMMdd_HHmmss` (with `_2` on collision), copied verbatim; examples changed.
- Applied M3: layout `data/sessions` (session folders only), `data/labels`, `data/out`; CLI line `EvalMainKt data/sessions data/labels data/out`; voided sets: delete the sets.csv/reps.csv rows and move the folder to `sessions_void/`.
- Applied M4: numeric cells, no blanks (except notes/subject), 0 for G planned_reps, N2/N3 planned/actual/rpe = 0, UTF-8 CSV, no semicolons.
- Applied M5: `count_mismatch` note and by-rep-order alignment limit.
- Applied M7: gaps <= 5 s (restSec is 7 s), `split_gap` with a set=2 row and rep_index restart at 1.
- Applied M8: form_label lower-case English tokens only.
- Applied M9: reps.csv/events.csv not required for 0-rep sessions; missing pose.csv/video.mp4 is noted, not fatal; `measuredHz` holds the raw number.
- Not compiled or run; nothing in the app or eval was exercised.

## Not done
- M1 (eval skipping absent reps.csv/events.csv) is an eval-side fix and was not touched.
- The owner has not yet confirmed the `actual_reps` definition (M6).
- App button names remain marked unverified.
