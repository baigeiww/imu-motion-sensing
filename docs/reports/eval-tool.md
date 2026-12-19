# 引体向上离线评估工具

## 已验证

[评估入口](../../eval/src/main/kotlin/com/imu/pullup/eval/EvalMain.kt) 已独立编译。JUnit Platform 发现 11 项测试，通过 11 项，失败 0 项，跳过 0 项，中止 0 项。见[启动器记录](../../eval/build/local-verify/run.mos8Q2/results.txt)和[测试代码](../../eval/src/test/kotlin/com/imu/pullup/eval/EvalTest.kt)。证据来自合成会话，只验证程序逻辑。

从项目根目录执行的验证命令如下。首条命令使用缓存的 Kotlin 编译器分别编译 core、eval 和测试，每次创建新的运行目录。复跑第二条命令时替换成本次打印的目录。

```sh
bash eval/build/local-verify/run.sh
python3 eval/build/local-verify/check_cli.py eval/build/local-verify/run.mos8Q2
```

[命令行检查](../../eval/build/local-verify/run.mos8Q2/cli.txt)使用 6 个合成会话，成功退出码为 0。坏行与缺文件的退出码分别为 2 和 2，中文错误包含文件和行号。独立脚本从 [per_set.csv](../../eval/build/local-verify/run.mos8Q2/smoke/out/per_set.csv) 的 18 条明细复算计数和来源、KIPPING 的 TP/FP/FN、疲劳秩相关和分组均值，核对通过。可查看[中文示例](../../eval/build/local-verify/run.mos8Q2/smoke/out/summary.md)、[计数表](../../eval/build/local-verify/run.mos8Q2/smoke/out/counting.csv)、[告警表](../../eval/build/local-verify/run.mos8Q2/smoke/out/alerts.csv)和[疲劳表](../../eval/build/local-verify/run.mos8Q2/smoke/out/fatigue.csv)。

同一会话按回调顺序分别送入融合、仅 IMU、仅视觉引擎。现场日志用于输入校验。人工标注组没有匹配的回放组时按零次计，未标注的回放组保留在明细和总体来源统计中。各配置独立按动作序号重启划组，整组漏检或多检会使后续组号错位。

动作评分限于显式标注的动作。重复标签去重，多个异常分别计分。标准动作收到多项告警时，整体误报率只记该动作一次。仅疑似的标注异常计入漏报。缺少末次疲劳更新的组不参与相关和均值计算。相关采用并列平均秩。

## 已写未验证

尚未用真实录制的会话与人工标签验证。以下命令可直接使用本次编译产物，参数依次替换为会话根目录、标注目录和新输出目录。工具会拒绝覆盖已有同名结果。

```sh
"/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java" \
  -cp "$(head -n 1 eval/build/local-verify/run.mos8Q2/cli.cp)" \
  com.imu.pullup.eval.EvalMainKt "<sessionsRoot>" "<labelsDir>" "<outDir>"
```

[App 录制器](../../app/src/main/kotlin/com/imu/pullup/store/SessionHandle.kt)按需创建现场日志。零次会话可能缺少 reps.csv 或 events.csv。按任务约定，缺文件会报错。确认没有现场记录后，可在评估副本中补齐相应表头，保留原始数据。

## 未做

按项目要求没有运行 Gradle。主会话可用以下命令验证 Gradle 集成，并核对 `eval/build/test-results/test/` 下的 XML。

```sh
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew :eval:test
```

未改构建文件、core、app 或 Android 清单，无需增加依赖或权限。实测还需要录制会话和对应的人工标注 sets.csv、reps.csv。
