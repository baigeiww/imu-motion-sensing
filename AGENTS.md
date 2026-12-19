# Working rules for the pull-up tracker project

Read this first. Every rule below comes from a mistake already made in this project.
Project: Android app (Kotlin, Compose) that counts pull-ups, flags bad form and shows fatigue from one WitMotion WT9011DCL-BT50 IMU (lower back) plus phone camera pose. Modules: `:core` (pure Kotlin algorithm), `:app` (Android). Deadline is days, not weeks.

## 1. Builds and environment (the main session owns them)
- **Only the main (orchestrating) session runs Gradle.** Sub-agents and Codex never run `./gradlew`, not even a compile. Parallel Gradle runs in one project dir fight over file locks, and Codex's sandbox cannot start Gradle at all. Write the code, re-read it for compile errors, and say plainly "not compiled".
- The main session builds with: `JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew ...` (JDK 25; the system `java` is 11 and too old).
- Never use `--offline` for the first resolve of a build. Never hard-code `jvmToolchain(17)`; only JDK 25 is installed. Emit Java 17 bytecode with `compilerOptions`/`targetCompatibility` instead.
- Installed Android platform is **android-37.0 only**. Before choosing or bumping any library version, check its minimum compileSdk. Compose BOM 2026.12.00 needs 37.1, so the project pins BOM **2026.05.00**. A wrong guess costs a 4-minute failed build.
- Android unit tests (`:app`) run on **JUnit 4** (`junit:junit:4.13.2` + `kotlin-test-junit`). `:core` runs on JUnit Platform. Do not mix them.
- "BUILD SUCCESSFUL" is not proof that tests ran, and Android does not print test names. Read the XML under `build/test-results/` and quote the counts.
- GitHub release CDN fails TLS from this machine. Use the Tencent mirror and verify the sha256 against the official `.sha256` file. **Never run two downloads into the same file**; check `pgrep` before retrying (a second curl corrupted a download once).
- Never `find`/`ls -R`/`cat` through `build/`, `.gradle/`, or whole log/output files. They flood the context. Use `tail`, `grep`, and explicit paths.

## 2. Reporting rules (everyone)
- Final report has three parts: **verified** (what you actually ran, the command, exact counts), **written but unverified**, **not done**.
- Never invent UUIDs, register values, API names or numbers. If a doc does not say it, write "unverified" in a comment and in the report.
- Synthetic-data results prove logic only. Never present them as real-world accuracy.
- **Write your final report to `docs/reports/<your-task-name>.md` before you finish**, then also return it. Hand-backs can be lost (see section 3); the file cannot.
- List exactly what you need from the owner: dependencies, manifest permissions, files you could not touch.

## 3. Delegation rules (main session)
- One brief per task, self-contained, with its own directory. Two writers never touch the same file. Sub-agents never edit build files, the manifest, or other modules.
- **Long Codex jobs (> ~3 min): do not use the `codex:codex-rescue` forwarder.** It makes one Bash call, returns early when the tool backgrounds it, and its real final report is then refused ("one report per result"). Instead start the job from the main session:
  `node ~/.claude/plugins/cache/openai-codex/codex/1.0.6/scripts/codex-companion.mjs task --background --write --model <m> --effort <e> --prompt-file <brief.md> --cwd <repo>`
  then poll `... status <job-id> --wait --timeout-ms 170000 --json` and read `... result <job-id>`. Lost reports are recoverable from `~/.claude/plugins/data/codex-openai-codex/state/*/jobs/<id>.json`.
- Always state model and effort explicitly for Codex (gpt-6.3-astra high for complex code, xhigh for review, gpt-6.2-sol medium for grunt work). Max 3 agents at once.
- Do not trust any agent report. The main session re-runs the tests and reads the diff before telling the user something is done.

## 4. Code rules for this app
- One clock everywhere: `SystemClock.elapsedRealtimeNanos()` for BLE bytes, camera frames and recording start.
- The engine (`RepEngine`, `WitParser`) is single-threaded: marshal BLE, camera and timer callbacks onto one executor.
- Every tunable number lives in `core/.../Config.kt`. No magic thresholds elsewhere. Set `Config(outputHz = 100.0)`; its default (10) matches the sensor's default rate, not our setup.
- **Owner decision (2026-12-18): the sensor must run at 100 Hz, never stay at the 10 Hz default** (10 Hz is too weak for pull-up motion). The BLE client follows the vendor flow (unlock, set rate 0x09), measures the real arrival rate (frames = bytes/20), and if it is below 80 Hz repeats unlock, set rate, **save (`FF AA 00 00 00`)** and measures again. Never assume the rate: build `Config(outputHz = measured)` and show the measured Hz in the UI.
- Prefer a missed alert to a false alert. Low-confidence evidence is logged, not announced.
- Never crash on a missing permission, a lost sensor, a lost camera, or a bad packet. Degrade to the other stream and show it in the UI.
- Phone sits on a tripod and the user cannot see the screen: every important event needs voice (no vibration: the phone sits beside the user, owner decision 2026-12-18), not only a visual. Rep counts are spoken by default.
- Keep every session's raw data (IMU CSV, raw keypoints, video, events) so each field failure becomes a regression test.

## 5. Talking to the user (main session)
- The user writes Traditional Chinese; **reply in Simplified Chinese**. Link files as clickable markdown.
- Report progress at every milestone without being asked, in three columns: verified / written-unverified / not done. Do not make the user ask "where are we".
- Do not ask permission for things the user already asked for (building, fetching this project's build dependencies, writing code). Do ask before anything outside the project, and for anything the safety rules require.
- **Decide, don't ask (owner instruction 2026-12-18):** technical and design choices (label definitions, thresholds, formats) are made by the main session, stated in one line with the reason. Ask the user only for physical actions or things the safety rules reserve for them. Decided: `actual_reps` counts every full rep cycle, including deliberately faulty ones.
