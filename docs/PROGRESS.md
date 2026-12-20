# PROGRESS（压缩上下文后先读这份；更新时间 2026-12-19 01:15）

## 0. 目的（不要忘）
做一个**能在安卓手机上直接用、看得出效果**的引体向上助手 APK：**一个 IMU 绑在下背部 + 手机相机（ML Kit 姿态）融合**，实时计数、提示动作不规范、显示疲劳程度；也能录数据、事后回放。这是《人体运动感知技术》期末作业（选题20/算法15/评估10/软件演示15/报告25/答辩15）。工期 2–3 天，**明天才有真人和单杠**，今天做一切不依赖真人的部分。

## 1. 老板（用户）的要求，必须遵守
- 用户发繁体，**我用简体回答**；文件用可点击链接。
- **主动、不间断汇报**，每个节点用三栏：已完成并验证 / 已写未验证 / 还没做。不要让他来问进度。
- **保持 swarm 满负荷**：Codex（gpt-6.3-astra 等，最多 3 个并行）和我自己这一族的子代理（sonnet/haiku）一起干；但**只做真正推进目标的事，不要找无用功、不要无休止轮询**。
- 工作过滤器：一件事只有在推进下面三个目标之一才做：①APK 在手机上跑通 ②明天的数据→结果 ③报告与答辩材料。其余不做。等待用户动作时直接说明在等什么，不空转。
- 要皮实、鲁棒；代码和测试打磨，**不必要的实验能省则省**；最好写完测几轮后装成 APK 直接有效果。
- **传感器必须稳定在 100 Hz，不能停在默认 10 Hz**（他的决定）。允许用保存指令固化。
- 犯过的错要变成规则，写进 [AGENTS.md](../AGENTS.md)，且对子代理和 Codex 也生效（每份任务说明先读它）。
- 用户不要求看代码，只要进度和成果。

## 2. 现状（三栏）
**已完成并验证（我亲自跑过）**
- 环境：Android Studio + SDK(android-37.0)，Gradle 9.9.4(腾讯镜像，哈希校验)，JDK=Studio 自带 JBR(25)。
- `:core` 22 个单元测试通过（**仅合成数据**）；`:app` 36 个单元测试通过；`./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug` 成功；APK：`app/build/outputs/apk/debug/app-debug.apk`（约109MB）。

**已写、编译通过、没上过真机**
- 蓝牙 `app/.../ble/`（连接/重连/看门狗；设100Hz→实测→不足80Hz则补发保存指令再测，结果回调 onRateInfo）。
- 相机 `app/.../camera/`（CameraX预览+录像+ML Kit 姿态+取景检查+骨架叠加）。
- 界面 `app/.../ui/`（训练/报告/记录三页，权限引导，设备选择）。
- 语音震动 `feedback/`、保存导出 `store/`（imu.csv/pose.csv/video.mp4/reps.csv/events.csv/meta.json，zip导出）。
- 控制器 `SessionController.kt`（单线程引擎、校准流程、分组、休息、掉线降级、回放）、`MainActivity.kt`、清单/FileProvider。

**还没做**
- **装机**：adb 看不到手机（等用户连线、开 USB 调试）。
- 真机验证蓝牙是否真到 100Hz、相机/姿态/时间同步偏差。
- 演示模式（无传感器/无人也能演示）。
- 真实数据调参 `core/.../Config.kt`；评估数字；报告；答辩材料。

## 3. 后台任务（完成会自动通知，不要轮询）
- Codex 评审核心算法：job `task-mxt6ln6l-r19mnu` → 报告 `docs/reports/core-review.md`（运行中）。
- Codex 评估工具 `:eval`：job `task-mxt6r6ve-xv4yzr` → `docs/reports/eval-tool.md`（运行中；`eval/` 模块已在 settings 注册，Codex 只写 eval/ 下源码）。
- 演示模式已完成：DemoScript+5测试通过，控制器/界面已接 `startDemo()`；已修引擎盲区（Config.restSpeedMps=0.1，Detectors.kt 静止清除规则），core 22/app 41 测试通过，APK 已重出。采集方案已按标签口径核对修订（docs/reports/label-reconcile.md、protocol-fix.md）。待办：评估工具须对缺失的 reps.csv/events.csv 跳过（Codex 交付后改）；Codex 守卫"首个 RepCompleted 前就有 Alert"时 sets.last() 会抛异常；actual_reps 口径已由我决定：完整往复都算1次（含故意做错）。
- 已完成：采集方案 [data-collection-protocol.md](data-collection-protocol.md)（约26个会话/115分钟；`actual_reps` 口径：故意做错但完整的往复也算1次；每次都要写标签；每会话一组，set=1，需和 :eval 的标签口径核对）。
- 查询：`node ~/.claude/plugins/cache/openai-codex/codex/1.0.6/scripts/codex-companion.mjs status <job-id> --json` / `result <job-id>`。

## 4. 下一步（按优先级）
1. DemoScript 交付 → 编译 → 跑 `:core:test :app:testDebugUnitTest`（读 XML 确认数字）→ 重新出 APK。
2. 用户连好手机（adb devices 要能看到）→ `adb install -r app/build/outputs/apk/debug/app-debug.apk` → 点"演示模式"验证界面/语音/震动 → 再连传感器验证 100 Hz → logcat → 修。
3. 读 Codex 评审报告，高危项修并加回归测试；演示测试若暴露引擎不报警，一并处理。
4. :eval 交付后跑 `./gradlew :eval:test`；核对采集方案与标签口径。
5. 明天：采数据→跑评估→调 `Config.kt`→写报告/答辩材料。

## 5. 关键事实
- 采样：`Config(outputHz = 实测值)`；解析器每次重连重建。
- 时钟统一 `SystemClock.elapsedRealtimeNanos()`；相机↔蓝牙偏差未测。
- Compose BOM 固定 2026.05.00（37.1 才能用 2026.12.00）；Android 单测用 JUnit4，`:core`/`:eval` 用 JUnit Platform。
- Codex 长任务不要走 codex-rescue 转发器，用 companion `--background`（见 AGENTS.md）。
- 厂商资料：服务 FFE5，通知 FFE4，写 FFE9；指令 解锁 `FF AA 69 88 B5`、速率 `FF AA 03 09 00`(100Hz)、保存 `FF AA 00 00 00`；设备名以 `WT` 开头；无需系统配对。

## 6. 姿态模型更换（2026-12-18，我自己决定）
- 现用 ML Kit pose accurate(BlazePose 系)。决定换 **RTMPose-s**(LiteRT, Apache-2.0)，ML Kit 作后备，保留切换开关。调研：docs/reports/pose-alternatives.md。
- 模型文件已下载(用户批准)：`models_dl/rtmpose_s_fp16.tflite`，11,139,472 字节，sha256 `89f2d5c921bd824a39b37fc718550909cbb60d90e1cba48aa88b3ef71fab631d`，来源 huggingface.co/litert-community/RTMPose-s-LiteRT，文件头 TFL3 校验通过。
- 子代理在写 `app/.../camera/rtm/`（解码、裁剪跟踪、后端），未编译。之后我：放模型到 assets(noCompress tflite)、加依赖 `com.google.ai.edge.litert:litert:2.5.0`、接入控制器、真机测帧率与稳定性，对比 ML Kit。
- 已接入骨架平滑 PoseSmoother(beta=3)，App 测试 51 个通过，新版已装手机。

## 7. 状态更新（09:50）
- Codex 修复核心 H1~H9、M1~M10 完成（docs/reports/core-fixes.md）；我复跑：core 47、eval 11、app 86 测试全过（读 XML）。App 已在 tick 里写时钟行（M9 需要）。
- 评估工具已修：0 次会话缺 reps/events 文件不再中止；eval 11 测试通过。
- 电脑端大模型：协议 docs/remote-pose-protocol.md；Mac 服务 tools/pose_server/（venv=.venv, rtmlib 0.0.15 + onnxruntime 1.19.2 已装，模型 yolox_m+rtmpose-m 已下载到 ~/.cache/rtmlib，用户批准）；实测 balanced 全流程 270ms/帧（检测器占 250ms），姿态模型单独 22ms → 服务要做检测器跳帧（子代理在做）。手机端 camera/remote/ 已接入 PoseCameraController（自动回退本机 RTMPose→ML Kit），界面有"电脑模型""平滑"开关，骨架 17 点。
- 手机上现在装的是更早的版本；**等服务端优化完、端到端联调后再装一次完整版（用户要求：不要频繁装包）**。
- 报告/答辩草稿：docs/report-draft/（骨架+占位，未写结果）；adb 脚本：tools/*.sh。

## 8. 状态更新（01:15）
- 已删震动（代码/开关/权限）；语音报数默认开；无语音引擎时用"滴"；停止时念"训练结束，共完成X次"。AGENTS.md 已改为纯语音。
- 姿态模型改为三选一（ML Kit / 本机RTMPose / 电脑模型），**默认回到 ML Kit**（用户要求"换回原来的小模型"）。真机：ML Kit 24 fps、取景正常、传感器 99 Hz。
- 异步检测的 Mac 服务在 8765（adb reverse 已建）；本机 RTMPose 约 19–20 fps，电脑模型约 12–16 fps（没人时测的）。
- 测试：core 47、eval 11、app 85 全过。手机装的是最新版（01:10）。
- 待做：有人做动作时的帧率/骨架对比；置信度门槛按真实数据校准；明天真人采集→评估→调参→报告。

## 9. 文献调研（12-19）
- 三份文献报告 + 汇总 docs/reports/lit-summary.md：文献对晃动/扭转/时长/行程等数值沉默，不改阈值，明天实测标定；方法（100Hz、速度损失疲劳）有先例。
- 侧面骨架模型调研 docs/reports/side-view-models.md：无侧面专用模型；明天用自录侧面视频在 Mac 对比 RTMPose-m vs -x。
- IMU 欧拉角只存盘未用；明天离线对比后再定。

## 10. 首次实测分析（12-19 15:30）
- 6个会话已拉到 data/sessions。结论：IMU 从未校准（用户没悬挂 + BLE 丢包使校准窗口被 maxIntervalPeriods=4 反复重置）→全部仅视觉、无提示；RTMPose 置信度约为 ML Kit 一半，被 0.6 门槛丢掉（会话152007 874帧丢714）。会话014529 IMU 数据冻结(未解释)。
- 已改：maxIntervalPeriods 4→15、minCoverage 0.75→0.6、rtmConfidenceGain=2（非ML Kit模型的置信度×2后再门控，原始值仍落盘）、开始时语音"请静止悬挂两秒"+7秒未校准再提醒、meta.json 记录 poseBackend/poseChoice/smoothing、记录页显示姿态模型。core 48/eval 11/app 85 通过。已装手机。

## 11. 校准重设计（12-19 16:00）
- 原因：人悬挂会摆动，旧校准要求整窗静止→永远失败（docs/reports/calibration-mechanism.md 为子代理机理报告）。
- 新 Calibrator：2s窗分4段(0.5s)，用"够安静的段"池化估计 up/噪声/零偏；整窗须未剧烈运动(噪声<=0.12g,陀螺<=45dps)、末段须安静(检测器紧接窗口后启动)、段重力在1±0.05g、方向与整窗一致(cos>=0.99)。Config 新增 calDirectionCos/calWholeNoiseG/calWholeGyroDps/calSegGravityTol；maxNoiseG 0.05、maxRestDps 12、minCalQuality 0.15、maxIntervalPeriods 15、minCoverage 0.6。
- 真实数据重放(python 移植)：153700 在第10s可校准(旧:从不)；153127 第22s；没悬挂的会话仍不通过(预期)。core 48/eval 11/app 85 通过，已装手机 16:0x。

## 12. 校准二次修正（12-19）
- 真人悬挂时"较安静段"陀螺 9-24dps、噪声 0.02-0.05g：门槛改 maxNoiseG 0.06/maxRestDps 25；交给检测器的参考噪声封顶 calNoiseCapG 0.03、calGyroCapDps 6（摆动不是传感器噪声）。
- 新增：有 IMU 数据流但未校准时，视觉独自成的"次"被忽略，最多 visionNeedsImuSec=20s（修"校准时误识别引体"）。
- 重放：154437 第4-6s 即可校准；core 50/eval 11/app 85 通过；已装手机。

## 13. 误判"换位"修复（12-19）
- 会话154826：校准成功，但开始拉的瞬间有单个样本 cos=0.13 被判"传感器重新佩戴"→检测器被清空、重新校准失败→两次都漏。已改：倾斜须持续 remountHoldSec=0.03s(>=几个样本)才算重装；回归测试 singleTiltedSampleDoesNotRemount。
- 重放154826：现在 IMU 数到 1 次(rom 14.6cm，swing 321dps，下放1.49s)，第 2 次仍未识别(待查)。core 51/eval 11/app 85 通过，已装手机。

## 14. 多运动前端(12-19,子会话完成)
- App 改成"先选运动":新增 `app/.../task/`(SportTask 接口、TaskRegistry、SessionRun、PullUpTask、RecordOnlyTask)。引体向上逻辑原样搬进 PullUpTask;自由录制完整可用;深蹲/俯卧撑是明确标"未实现"的仅录制桩。meta.json 新增 taskId/taskName/label/notes,记录页显示运动与标签。所选运动持久化。
- 测试:core 51 / eval 11 / app 98(新增 13)全过(读 XML)。**未装机**。详见 docs/reports/multi-sport-frontend.md。

## 15. IMU 阈值按真实会话修正（12-19）
- 会话154826 重放：maxBodyDps 350→600（374 dps 的摆动峰值把检测器清空）；minPhaseSec 0.28→0.15、minTravelM 0.105→0.03（腰部 IMU 估计位移只有视觉位移的约 1/3，与文献"位移不可靠"一致）。重放后 IMU 数到 2 次（与实际 2 次一致，第3个小动作因总时长<1.05s被拒）。
- 多运动前端（子会话）已合入：core 51/eval 11/app 98 通过，复跑确认；已与上述修复合并装机。

## 15. 乒乓球任务与感知要素(12-19)
- 乒乓球(id tabletennis)为仅录制桩;传感器在拍柄末端。新增:录制页"打标记"(events.csv `mark`)、meta 数据质量统计(imuMaxAbsAccG/GyroDps、imuMaxGapMs、imuGapsOver30ms、marks)、sensorMount。app 测试 99、core 51、eval 11 全过,未装机。
- 作业方案/采集要素/评估设计:docs/table-tennis-sensing-plan.md(IMU 击球检测、分类、融合均未实现)。

## 16. 采集模式(12-19)
- 录制类任务(自由/深蹲/俯卧撑/乒乓球)不跑骨架识别,相机只预览+录像并请求 60 fps(`pickFpsRange` 选范围,无则默认);引体向上不变。停止后用 MediaMetadataRetriever 写 meta `videoFrames/videoAvgFps`(实测)。采集操作说明:docs/table-tennis-recording-guide.md。core 51/eval 11/app 102 通过,未装机、60 fps 未真机验证。


## 17. 两机位 + 双 IMU 同步(12-19)
- 新增 `app/.../peer/`(ClockSync、PeerProtocol、PeerLink:TCP 偏移估计、两机同时开始/停止、对端打标记),录制页"双机同步"面板;meta 写 peerRole/peerGroupId/peerOffsetNs/peerRttNs。`WitBleClient` 增加槽位/只扫描/传感器档位(SensorProfile,带宽指令);SessionRun 支持额外传感器 imu_sN.csv。core 51/eval 11/app 111 通过,未装机。
- 方案与限制:docs/multi-device-sync-plan.md(同步靠两拍对碰的物理事件;测距非必需;多 IMU 控制器未接)。
- 更新:目标改为双机位合成 3D。两个 IMU 接同一部手机(第二传感器槽位 s2,imu_s2.csv),另一部"仅作机位";新增机位几何框、镜头信息进 meta、100/200 Hz 开关。机位距离靠标定(球台角点 PnP),不做无线测距。见 docs/multi-device-sync-plan.md 第 8 节。core 51/eval 11/app 111 通过,未装机。
- 决定(12-19):**只做单目**。双机位/3D/两机同步搁置(代码与测试保留,界面入口已隐藏:双机同步面板、仅作机位开关)。保留:本机两个 IMU(s2)、机位几何框、100/200 Hz 开关、同步敲击+打标记。
- 读了《乒乓球姿态分析.pptx》(之前的纯视觉单目项目:RTMPose Wholebody 133 点、关节角、挥拍节奏):总结与复用方案见 docs/table-tennis-prior-work.md;本作业的新意=用拍柄 IMU 当独立真值评估并融合视觉节奏。录制指南新增 3 个静止姿态标定(重力定轴)。
- 单目 3D+IMU 模型调研(12-19):VIMCAN/RobustCap/DiffCap 都需 6 个全身 IMU,不能直接用于拍柄 1~2 个 IMU;可行路线=单目 3D 提升+拍柄/前臂 IMU 朝向做一致性修正。见 docs/reports/mono3d-imu-models.md。未下载未运行任何模型。

## 18. 传感器与球员对应(12-19)
- 三个对打会话(183238/184821/185121):**s1 = 画面左边黑衣球员,s2 = 右边灰衣球员**。依据:GPT 隐藏编号目检 47/48(高把握 38/38)、我的运动相关(s1 主导窗口偏左 76–90%)、用户用实物确认。配置见 [sensor-assignment.json](sensor-assignment.json),详情 [reports/who-is-who.md](reports/who-is-who.md)。
- 未覆盖 174504、180943(装法不同,未判断)。
- 旋转识别仍缺:旋转类型标签、拍柄轴方向、力臂实测。
