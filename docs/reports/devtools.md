# 报告：手机 adb 工具脚本（devtools）

## 三栏状态

### 已验证（我实际运行过）
- `bash -n` 对 5 个脚本全部通过语法检查（未报错）。
- 脚本已 `chmod +x`。
- 离线夹具测试（夹具在 scratchpad，未触碰项目数据和手机）：
  - [check-session.sh](../../tools/check-session.sh) 对一个 1000 行 imu.csv（10 ms 间隔）夹具运行：imu 频率 100.00 Hz，PASS；meta.json 必需键全部 PASS；reps.csv 行数 2 与 repCount 2 一致；缺失 video.mp4 与 events.csv 正确输出 WARN，退出码 1；无参数时退出码 2。
  - [pull.sh](../../tools/pull.sh) 用假 adb（`ADB` 与 `IMU_ROOT` 环境变量指向 scratchpad）运行两次：第一次得到 `20261218_090000`，第二次自动改名为 `20261218_090000_2`，没有覆盖已有文件夹；输出了文件大小、imu.csv 行数（1001 含表头）和实测频率 100.00 Hz。
- 未运行任何 Gradle 命令，未执行任何会安装或改动手机的 adb 命令。

### 已写、未验证（没有连接真机，未在手机上运行）
- [install.sh](../../tools/install.sh)：`adb install -r`、`pm grant`（CAMERA、BLUETOOTH_SCAN、BLUETOOTH_CONNECT、POST_NOTIFICATIONS）、`am start -n com.imu.pullup/.MainActivity`、等待 6 秒后用 `pidof`（失败时回退到 `ps -A`）取 pid。未验证项：安装确认框需要用户在手机上点允许；OEM 对 `pm grant` 的输出可能不同。
- [shot.sh](../../tools/shot.sh)：`adb exec-out screencap -p`，校验 PNG 文件头（89504e47）后保存到 `docs/shots/`，同名自动加 _2 后缀。未验证：锁屏时 screencap 的行为。
- [logs.sh](../../tools/logs.sh)：`logcat -d -v threadtime`，按 pid（第 3 列）过滤最后 200 行，另附最后 200 行 FATAL/AndroidRuntime。未验证：应用已崩溃、pid 已变化时，只能显示 FATAL 行。
- [pull.sh](../../tools/pull.sh) 的真机部分：`adb shell ls` 与 `adb pull` 访问 `/storage/emulated/0/Android/data/com.imu.pullup/files/sessions`。未验证：Android 11 及以上版本对 Android/data 的 shell 访问权限可能被拒绝，若被拒会直接报错退出（不会静默失败）。如被拒，需要改用其他路径或 `run-as`，由主会话决定。

### 未完成 / 需要用户或主会话处理
- 需要用户连接手机、开启 USB 调试、接受 RSA 弹窗，然后按顺序运行 `tools/install.sh`、`tools/shot.sh`、`tools/logs.sh`、`tools/pull.sh`。
- 需要主会话先构建 APK（`app/build/outputs/apk/debug/app-debug.apk`）。本脚本集不编译，也不跑 Gradle。

## 脚本说明
- 全部脚本的 adb 路径默认为 `$ANDROID_HOME/platform-tools/adb`，可用 `ADB` 环境变量覆盖；多台设备时用 `ANDROID_SERIAL` 选择。
- `IMU_ROOT` 环境变量默认为 `<repo>`，只用于测试。

## 与任务说明的差异（请注意）
- imu.csv 的第一列是 `type`（值为 `imu` 或 `vision`），纳秒时间戳在**第二列**（`tNanos`）。依据：[SessionCsv.kt](../../core/src/main/kotlin/com/imu/pullup/core/SessionCsv.kt)。脚本按第二列计算频率，没有把第一列当时间戳。
- meta.json 的键来自 [SessionController.kt](../../app/src/main/kotlin/com/imu/pullup/SessionController.kt)（会话开始：startedAtMs、configOutputHz、measuredHz、device、android、clock；结束：durationSec、repCount；另有 videoOk）。`check-session.sh` 对结束键缺失只报 WARN，因为会话可能未正常结束。
- check-session 的频率容差 90–110 Hz 是本脚本里的决定（写在脚本顶部的 `RATE_LO`/`RATE_HI`），不在 `Config.kt` 中。AGENTS.md 规定低于 80 Hz 会触发重发指令；容差可以按需调整。

## 需要主会话 / 用户确认的事项
- 确认 Android/data 路径能否被 `adb shell ls` 与 `adb pull` 访问（真机首次运行 pull.sh 时验证）。
- 确认 install.sh 的 `pm grant` 对 POST_NOTIFICATIONS 等权限在目标 Android 版本上可用。
- 无其他需要的 manifest 或依赖变更。

## 文件清单
- [install.sh](../../tools/install.sh)
- [shot.sh](../../tools/shot.sh)
- [logs.sh](../../tools/logs.sh)
- [pull.sh](../../tools/pull.sh)
- [check-session.sh](../../tools/check-session.sh)
- 本报告：[devtools.md](devtools.md)
