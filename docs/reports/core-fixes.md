# core 缺陷修复与回归

## 已验证

核心 JUnit Platform 共 47 项全部通过，原有 22 项、新增 25 项，失败、跳过、中止均为 0。 演示 JUnit 4 通过 5/5，连续计数 12 次，发出 5 条提示（第 5 次 KIPPING、第 8 次 SHORT_ROM、第 10 次 FAST_DESCENT、第 11 次 TWIST_LEAN、第 12 次 INCOMPLETE_HANG）。末次疲劳分为 51。

原矩阵和按实际采样率配置的矩阵各有 324 组，各自计数全对、来源匹配 1944/1944，误报 0。两轮共用相同合成轨迹。 这是多设置合成逻辑验证，评估对象是程序行为。原有测试和演示源码的校验和未变。

**先复现后修复。** 对照是改动前冻结的核心源码。假设修复能消除评审反例，同时保持干净动作的计数、来源和告警。主指标是逐组计数、逐次来源、提示、疲劳可用性以及事件顺序。原实现通过原测试，新增 22 项反例全部失败。冻结副本复跑的失败清单相同。最终补充实际采样率矩阵、持续肩倾和旧格式兼容检查。M9 在旧版直接调用计时器，新版同时记录该调用。

**事后分析。** 原生成器在未完全悬垂后把下次起点瞬间归零，保留它检查计数，另用连续轨迹检查从半高再拉。确认过杠时不再播报下一次幅度不足。追加的单流停留对照发现积分漂移将顶点推迟，改用连续低速段后，各输入模式均停用该次疲劳。静息肩点抖动对照也复现了固定角度下限遗漏的误报，加入静息波动后通过。

[回归测试](../../core/src/test/kotlin/com/imu/pullup/core/ReviewTest.kt) · [配置](../../core/src/main/kotlin/com/imu/pullup/core/Config.kt) · [融合和反馈](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt) · [检测器](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt) · [解析器](../../core/src/main/kotlin/com/imu/pullup/core/WitParser.kt) · [视觉](../../core/src/main/kotlin/com/imu/pullup/core/Vision.kt) · [标定](../../core/src/main/kotlin/com/imu/pullup/core/Calibrator.kt) · [回放](../../core/src/main/kotlin/com/imu/pullup/core/SessionCsv.kt)

| 评审项 | 核心状态 | 改动与证据 | 回归方法 |
|---|---|---|---|
| H1 | 已修复 | 用重叠区间、顶点和底点配对，保留近期周期拦截迟到候选。慢降偏移、回调积压和相邻快速动作均按次数断言。 | `h1SlowAndBacklogged` |
| H2 | 已修复 | 从上一底点到本次起动计算静止间隔，计时器不再重建在途检测器。逐一核对停顿后的索引、来源与行程，保留原静默测试。 | `h2RestBeforeOnset` |
| H3 | 已修复 | 保留画面归一化分母，在连续跟踪中固定尺度。支持已标定的 imageScale。投影过窄或缺肩时使用低置信近似尺度，禁止更新参考和高置信告警。固定鼻高变肩宽不计数，侧拍及正拍合成组计数正常。 | `h3ProjectedWidth` |
| H4 | 已修复 | 顶点两侧都有连续可靠直臂证据且未过杠时，整次候选被否决，包括仅 IMU 检出的起伏。肘点遮挡仍允许降级，真实屈肘半程保留计数。 | `h4StraightArmsVeto` |
| H5 | 已修复 | 遇到重叠帧头时跨回调等待后继并核对俯仰范围。遍历每个切点核对航向和丢弃统计，保留原载荷内嵌同步字测试。finish 将仍无法对齐的尾部计入丢弃。 | `h5EverySplit` |
| H6 | 已修复 | 大偏差按接收时刻重新锚定，末帧受接收时刻约束。时间不足记录 timingAnomalies，连纳秒排序空间都不足时丢弃该批。中断达到 gapSec 时清积分，量化丢帧反例不再跨断流计数。 | `h6ReceiveBoundsAndLoss` |
| H7 | 已修复 | 保留原始峰值供 suspected 记录，发声需相邻帧支持。肩倾门槛同时使用绝对下限、参考幅度和静息波动。孤立尖峰静默，持续倾斜、借力和扭转仍提示。 | `h7IsolatedPeaks` |
| H8 | 已修复 | 偏高底点等待继续下放、再次起动或收尾。继续下放会修正下降时长，从半程再拉保留未完全悬垂提示。原 quiet-clear 规则和 restSpeedMps 均保留。 | `h8PausedDescent` |
| H9 | 已修复 | 用顶点附近连续低速区间和视觉高度平台分离停留。短程、停留、参考不稳定或运动不可比时疲劳置信度归零。按原组初参考检查真实减速。 | `h9ComparableSpeedOnly` |
| M1 | 已修复 | 计数、记录嫌疑与纳入参考分别判断。未过杠且屈肘不足、明显旋转、欠伸展均能在参考不足时记录，异常周期不纳入参考。短组疲劳不可用。 | `m1ReferenceQuality` |
| M2 | 已修复 | 重力方向大幅不符时撤销旧方向，等稳定窗复核，期间允许视觉计数。对照固定安装和标定后重装。 | `m2Remount` |
| M3 | 已修复 | 采用保守处理。横向运动明显且两路行程冲突时用视觉行程、降置信并暂停参考和疲劳更新。旋转与横向平移分别验证。未改为陀螺姿态积分。 | `m3MotionConflict` |
| M4 | 已修复 | 标定检查有效采样覆盖、最大间隔和质量。稀疏和恒定慢转均不就绪，后续静止可重试。 | `m4CalibrationCoverageAndRetry` |
| M5 | 已修复 | 完整窗被运动打断时，仅从高质量静止前缀后回送缓冲样本。提供就绪和在途状态。flush 只接纳有制动回程或视觉底点证据的候选，未完成残段丢弃。各截断点来源见日志。 | `m5RecordingEdges` |
| M6 | 已修复 | 将积分预卷与起动时刻分开，扣除滤波尾部，顶端停留从主动阶段拆出。快、临界慢、超慢对照分别拒绝、双流确认、拒绝。保留总时长保护。 | `m6ActiveDuration` |
| M7 | 已修复 | 视觉悬垂及肩倾独立使用视觉参考。两路分别晚加入时验证恢复后的异常提示。 | `m7IndependentReferences` |
| M8 | 已修复 | 鼻杠距离只按实际参与的点打分。肘角和肩倾另检相关点，孤立低分肘点跨阈值不影响借力事件。 | `m8IrrelevantElbow` |
| M9 | 已修复 | 新增时钟行和带时钟回调的读取重载，ReplayRunner 按写入顺序推进时间。静默超时后旧帧抵达时，实时与回放的完整事件序列相等。需要采集端写入时钟行。 | `m9ReplayTimer` |
| M10 | 已修复 | 非有限杠高不生成距离和过杠结论，置信度归零。写出时清空非有限可选值，随后的有效 IMU 行可读。 | `m10FiniteCsv` |
| L1 | 已修复 | 同步回调前取走待发项，嵌套 flush 只发一次。 | `l1NestedFlush` |
| L2 | 已修复 | 外部标定检查轴数、有限性和方向范数，并复制数组。坏输入回到自动标定。 | `l2MalformedCalibration` |
| L3 | 已修复 | 配置构造时拒绝不能用纳秒表示的采样周期。 | `l3UnrepresentablePeriod` |

### 命令和输出

工作目录为 `<repo>`。以下为本次实际调用，临时路径内保存了原源码、启动器和日志。失败复现命令预期返回非零。测试工作目录在临时目录内。

```zsh
D=/private/tmp/core-fixes.QPROpubm
zsh $D/run red2 >$D/red2.log 2>&1
zsh $D/reproduce redCheck >$D/redCheck.log 2>&1
zsh $D/run pass7 >$D/pass7.log 2>&1
python3 $D/verify.py
shasum -c $D/before
```

```text
clean CONFIRMED sets=108 errors={0=108} sourceMatches=648/648 falseAlerts=0/648 rate=0.0
clean IMU_ONLY sets=108 errors={0=108} sourceMatches=648/648 falseAlerts=0/648 rate=0.0
clean VISION_ONLY sets=108 errors={0=108} sourceMatches=648/648 falseAlerts=0/648 rate=0.0
variable sets=24 errors={0=24} falseAlerts=0/144
EngineTest found=11 passed=11 failed=0 skipped=0 aborted=0
InputTest found=5 passed=5 failed=0 skipped=0 aborted=0
WitParserTest found=6 passed=6 failed=0 skipped=0 aborted=0
measured CONFIRMED exactSets=108 matched=648 alerts=0
measured IMU_ONLY exactSets=108 matched=648 alerts=0
measured VISION_ONLY exactSets=108 matched=648 alerts=0
stop tick=500 source=VISION_ONLY
stop tick=504 source=VISION_ONLY
stop tick=506 source=CONFIRMED
ReviewTest found=25 passed=25 failed=0 skipped=0 aborted=0
DemoScriptTest run=5 failures=[] ignored=0
```

<details>
<summary>从项目根目录用 zsh 独立复跑最终版本，无需原临时文件</summary>

```zsh
set -eu
J="/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java"
R=~/.gradle/caches/modules-2/files-2.1
K=$R/org.jetbrains.kotlin
C=$(printf '%s:' $K/{kotlin-compiler-embeddable,kotlin-stdlib,kotlin-script-runtime,kotlin-daemon-embeddable}/2.5.0/*/*.jar $K/kotlin-reflect/2.4.21/*/*.jar $R/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.10.2/*/*.jar $R/org.jetbrains/annotations/13.0/*/*.jar)
L=$(printf '%s:' $K/{kotlin-stdlib,kotlin-test,kotlin-test-junit5}/2.5.0/*/*.jar $R/org.junit*/*/*/*/*.jar $R/org.opentest4j/*/*/*/*.jar $R/org.apiguardian/*/*/*/*.jar)
D=$(mktemp -d /private/tmp/core-check.XXXXXXXX)
F=$(printf '%s:' $R/junit/junit/*/*/*.jar $R/org.hamcrest/hamcrest-core/*/*/*.jar)
M=core/src/main/kotlin/com/imu/pullup/core
O=$D/check
mkdir "$O"
cat >"$D/Run.kt" <<'KOTLIN'
package com.imu.pullup.core
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.launcher.core.*
import org.junit.platform.launcher.listeners.SummaryGeneratingListener
import com.imu.pullup.demo.*
import org.junit.runner.JUnitCore
fun main() {
    var failures = 0L
    for (name in listOf("EngineTest","InputTest","WitParserTest","ReviewTest")) {
        val l = SummaryGeneratingListener()
        val req = LauncherDiscoveryRequestBuilder.request().selectors(selectClass("com.imu.pullup.core.$name")).build()
        LauncherFactory.create().execute(req,l)
        with(l.summary) {
            println("$name found=$testsFoundCount passed=$testsSucceededCount failed=$testsFailedCount skipped=$testsSkippedCount aborted=$testsAbortedCount")
            for(f in this.failures) println("FAIL ${f.testIdentifier.displayName} ${f.exception.toString().take(400)} ${f.exception.stackTrace.firstOrNull{it.fileName == "ReviewTest.kt"}}")
            failures += testsFailedCount
        }
    }
    val demo=JUnitCore.runClasses(DemoScriptTest::class.java)
    println("DemoScriptTest run=${demo.runCount} failures=${demo.failures} ignored=${demo.ignoreCount}")
    val s=DemoScript()
    val e=RepEngine(Config(outputHz=100.0)){ println("DEMO $it") }
    (s.imuSamples().map{it.tNanos to {e.onImu(it)}}+s.visionFeatures().map{it.tNanos to {e.onVision(it)}}).sortedBy{it.first}.forEach{it.second()}
    e.advanceTime(s.durationNanos)
    e.flush()
    check(failures==0L && demo.wasSuccessful())
}
KOTLIN
"$J" -Djava.io.tmpdir="$O" -cp "$C" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 17 -classpath "$L$F" -d "$O/classes" \
    $M/*.kt core/src/test/kotlin/com/imu/pullup/core/*.kt "$D/Run.kt" app/src/{main,test}/kotlin/com/imu/pullup/demo/DemoScript*.kt
cd "$O"
"$J" -Djava.io.tmpdir="$O" -cp "$L$F$O/classes" com.imu.pullup.core.RunKt
```

</details>

### 接口和文件格式

原应用调用保持 Kotlin 源码兼容。`RepEngine` 的构造和原方法、`WitParser.feed/finish`、`visionFeatures(...)`、`ReplayRunner.run` 和 `Models.kt` 事件签名均保留。增加 `RepEngine.calibrationReady: Boolean`、`RepEngine.inProgress: Boolean`、`WitParser.timingAnomalies: Long`。`SessionCsv` 保留原读取方法，增加以下方法。

```kotlin
fun writeTime(tNanos: Long): Unit
fun read(input: Reader, onImu: (ImuSample) -> Unit, onVision: (VisionFeatures) -> Unit, onTime: (Long) -> Unit): Unit
```

`VisionFeatures` 主构造末尾追加 `val imageWidth: Float? = null`。`Config` 主构造在 `lossAtMax` 后追加以下默认参数。数据类构造器和 `copy` 的 JVM 签名随之改变，预编译调用方需重编。新增 CSV 列 `imageWidth` 保留画面分母，`time` 行记录外部时钟推进。新读取器兼容旧表头，旧文件没有保存的时钟无法恢复。

```kotlin
    val jitterSec: Double = 0.025,
    val minCoverage: Double = 0.75,
    val maxIntervalPeriods: Double = 4.0,
    val minCalQuality: Float = 0.5f,
    val earlyWindowSec: Double = 1.5,
    val earlyQuality: Float = 0.8f,
    val remountCos: Double = 0.5,
    val remountSec: Double = 0.4,
    val peakMatchSec: Double = 0.5,
    val overlapFraction: Double = 0.5,
    val imageScale: Float? = null,
    val minImageWidth: Float = 0.10f,
    val fallbackWidth: Float = 0.16f,
    val straightElbowDeg: Float = 165f,
    val elbowWindowSec: Double = 0.2,
    val evidenceGapSec: Double = 0.15,
    val minTiltDeg: Double = 3.0,
    val obviousRotationDps: Double = 15.0,
    val shortElbowDeg: Float = 120f,
    val topSpeedMps: Double = 0.025,
    val topBand: Double = 0.006,
    val topHoldSec: Double = 0.5,
    val speedSpread: Double = 1.45,
    val travelConflict: Double = 0.14,
    val lateralG: Double = 0.24,
    val flushReturn: Double = 0.96,
```

## 已写未验证

侧拍缺少已标定尺度时，视觉米制行程是低置信近似值。姿态偏转、实际 BLE 批大小和抖动、重装静止窗、真实短组、疲劳与力竭关系均待实测。没有序号或校验时，合法载荷与损坏帧仍可能无法区分，丢弃统计不能表示空口总丢包数。单流证据不足的截断动作仍会漏计。

## 未做

按范围未改 `app/`、`eval/`、构建文件或清单。未运行 Gradle，Android 应用与 Gradle 构建未编译验证（not compiled）。未做真人或设备采集。无需新增依赖或清单权限。

**需要主会话接入。** 在 [SessionController.kt](../../app/src/main/kotlin/com/imu/pullup/SessionController.kt) 每次外部 `eng.advanceTime(now)` 前按相同回调顺序执行 `csv?.writeTime(now)`。需要复现超时的 [EvalMain.kt](../../eval/src/main/kotlin/com/imu/pullup/eval/EvalMain.kt) 调用带 `engine::advanceTime` 的读取重载。原三参数读取只分发传感器与视觉行。录制端可依据 `calibrationReady` 提示就绪，依据 `inProgress` 等待收尾后再停止采集。现场复核需保留手机接收时间、原始 BLE、关键点、视频、时钟推进及人工动作边界。
