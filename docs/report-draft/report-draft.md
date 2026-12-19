# 基于单个腰部 IMU 与手机视觉融合的引体向上计数、动作质量提示与疲劳估计

> 草稿状态：骨架 + 能从现有代码和文档写出的部分。
> 标记约定：【待填:xxx】= 明天真实数据出来后填；【待核实】= 文献/事实未确认；【合成】= 只来自合成数据，只能证明程序逻辑，不是真实精度。
> 所有代码描述以 2026-12-18 的源码为准；多数模块"编译通过 / 单测通过"，但**没有真机验证**（见第 11 节）。
> 评分对应：选题 20 / 算法 15 / 评估 10 / 软件演示 15 / 报告 25 / 答辩 15。

---

## 摘要
【待填:最后写，150–250 字：问题、方法（IMU+视觉融合、单 IMU 下背部）、数据规模、计数误差、告警 P/R、疲劳相关系数、局限】

关键词：引体向上；IMU；姿态估计；传感器融合；速度损失；疲劳

---

## 1. 选题、背景与意义（对应"选题 20 分"）

### 1.1 问题定义
- 场景：单杠引体向上训练。训练者常常无法看到自己的动作质量，也难以量化"这一组做到哪里开始掉速"。
- 本作品要解决三件事：①自动**计数**；②标出**动作不规范**（摆动借力 KIPPING、半程 SHORT_ROM、下放不到底 INCOMPLETE_HANG、快速下放 FAST_DESCENT、扭腰侧倾 TWIST_LEAN，枚举见 `core/.../Models.kt` 的 `AlertType`）；③给出**疲劳程度**（0–100）。
- 约束：训练者在杠上看不到屏幕，手机放在三脚架上，所以关键事件用语音/震动反馈（`app/.../feedback/Feedback.kt`）。

### 1.2 为什么这个题可行、有一定创新
- 硬件只需 1 个 WT9011DCL-BT50 IMU（腰带，下背部）+ 1 部手机，成本低。
- 创新点（只写代码里真有的）：
  1. **单 IMU + 单目视觉的两路独立检测、按底点时间匹配融合**，任一路掉线可降级（`RepEngine.kt`）。
  2. **每组自适应基线**：每组前 3 次建立该组自己的参考，再判断偏离，减少对个人体型和握距的先验（`Config.baselineReps = 3`）。
  3. **"宁可漏报不误报"的告警策略**：只有置信度 ≥ `alertConfidence`(0.8) 才播报；低置信证据只记录日志（`RepMetrics.suspected`）。
  4. 全部原始数据（IMU CSV、关键点、视频、事件）落盘，可离线回放并由 `:eval` 重算三种配置（融合/仅 IMU/仅视觉）。
- 不夸大：不是新算法论文，是一个**工程化的运动感知系统**，价值在系统完整性与诚实评估。【待填:相对"只数次数"的现有 App 的差异化，需核实具体对比对象，勿虚构】

### 1.3 意义
【待填:1–2 段，写智能体育工程里"无教练场景的自助训练反馈"，不引用未核实数据】

---

## 2. 相关工作（对应"论证有据"）

> 只列已能核实的。其余一律【待核实】，不得凭印象补文献。

| 方向 | 文献 | 状态 |
|---|---|---|
| 速度损失与疲劳 | Sánchez-Medina & González-Badillo, "Velocity loss as an indicator of neuromuscular fatigue during resistance training", Med Sci Sports Exerc, 2011. https://pubmed.ncbi.nlm.nih.gov/21311352/ | 已用 WebSearch 确认存在，摘要称速度损失与跳跃高度损失、血乳酸等指标高度相关；**只读了摘要**。注意其对象是杠铃抗阻训练，不是自重引体向上。 |
| 移动端人体姿态 | BlazePose: On-device Real-time Body Pose tracking, arXiv:2006.10204. https://arxiv.org/abs/2006.10204 | 已确认（33 关键点，检测-跟踪两阶段）。ML Kit 姿态与它同族这一点来自一般知识，**【待核实】**。 |
| 姿态模型（本项目替换方案） | RTMPose, arXiv:2303.07399. https://arxiv.org/abs/2303.07399 ；mmpose README 的速度/AP 表 https://raw.githubusercontent.com/open-mmlab/mmpose/main/projects/rtmpose/README.md | 前任调研（`docs/reports/pose-alternatives.md`）读过；本次只复核到 arXiv 条目，**具体 AP/时延数字引用前需再核**。 |
| 平滑滤波 | One Euro Filter, Casiez, Roussel, Vogel, CHI 2012. https://cristal.univ-lille.fr/~casiez/1euro | 调研报告中读过；**【待核实】**会议信息再确认。 |
| 姿态库对比 | arXiv:2406.15649 https://arxiv.org/abs/2406.15649 | 调研报告称其结论为遮挡和机位影响精度；**未亲读**，【待核实】。 |
| 基于 IMU 的健身动作识别/计数 | 【待核实】需检索（建议关键词 wearable IMU repetition counting resistance exercise） | 未检索，勿填写 |
| 基于视觉的引体向上计数 | 调研报告称搜索只找到通用开源计数器（如 github.com/TylerVenner/AutoRep），**无带精度数据的研究** | 如实写"未找到带精度评估的文献"，【待核实】 |
| 惯性双积分的漂移与零速修正（ZUPT） | 【待核实】 | 本算法用了"端点零速约束"，应引一篇行人导航里 ZUPT 的经典文献，需检索 |

写法建议：相关工作 1 页，三段——（a）速度基训练与疲劳；（b）穿戴式 IMU 动作计数；（c）单目姿态估计及其在遮挡/过顶姿势下的局限；最后一段点出"IMU 与视觉互补"。

---

## 3. 系统总体设计

### 3.1 架构
```
WT9011DCL-BT50 --BLE(100Hz)--> WitBleClient --> WitParser --ImuSample--+
                                                                       v
手机相机 --CameraX--> 姿态检测(ML Kit; RTMPose 后端已写) --PoseSmoother--> visionFeatures
                                                                       v
                                                    RepEngine(单线程: 校准/IMU检测/视觉检测/融合/告警/疲劳)
                                                                       v
                                       RepCompleted / Alert / FatigueUpdate --> UI + 语音/震动 + SessionHandle(落盘)
```
- 模块：`:core`（纯 Kotlin 算法，22 个 JUnit 测试，合成数据）、`:app`（Android，Compose UI）、`:eval`（离线评估，11 个测试，合成数据）。
- 统一时钟：BLE 字节、相机帧、录像起点都用 `SystemClock.elapsedRealtimeNanos()`；引擎单线程，BLE/相机/定时器回调都切到同一个 executor（AGENTS.md 第 4 节）。
- 【待填:架构图，见 figures-todo.md 图 1】

### 3.2 数据流与文件
每个会话保存 `imu.csv / pose.csv / video.mp4 / reps.csv / events.csv / meta.json`（`app/.../store/StoreFormat.kt`、`SessionHandle.kt`），可 zip 导出；新版存储/导出逻辑**写了、单测过，没上真机**。

---

## 4. 传感器与佩戴位置选择及理由

### 4.1 传感器
- WitMotion WT9011DCL-BT50，BLE 5.0。默认帧 `55 61`，20 字节，含三轴加速度、角速度、角度（`WitParser.kt`）。
- 协议事实（来自厂商文档《蓝牙5.0协议》，代码注释标 CONFIRMED）：服务 FFE5、通知 FFE4、写 FFE9；解锁 `FF AA 69 88 B5`；回传速率 `FF AA 03 09 00`（0x09 = 100 Hz）；保存 `FF AA 00 00 00`（`WitBleClient.kt`）。
- 量程/精度/噪声等规格数字：【待核实：对照厂商数据表，不要引用记忆值】。

### 4.2 为什么必须 100 Hz
- 业主决定：10 Hz 默认值对引体运动太弱（一次完整动作约 2–4 秒，坐标上升/下降阶段最短被接受 `minPhaseSec = 0.28 s`，10 Hz 下只有 ~3 个样本，无法积分得到可信位移与制动判据）。
- 实现：连接后依次解锁→设 100 Hz→**实测**到达速率（帧数 = 字节/20，约 2.5 s）；低于 80 Hz（`RATE_OK_HZ`）则补发"解锁→设速率→保存"再测；UI 显示实测 Hz；引擎 `Config(outputHz = 实测值)`。
- 【待填:真机实测 Hz、是否需要保存指令、丢包率（`WitParser.Stats`）】

### 4.3 为什么贴下背部（腰带）
可以写的论据（逻辑论据，不是实验结论）：
- 下背部靠近躯干质心，垂直方向加速度主要反映身体整体升降，受手臂摆动影响小于手腕/手臂佩戴。
- 腰带固定在贴身处，运动中不易滑动；不碍握杆。
- 单个节点即可给出上升/下降相位、行程（积分）和摆动/扭转角速度（把陀螺分解为沿"上"方向的分量=扭转，垂直分量=摆动/前后翻，见 `Detectors.kt` 的 swing/twist）。
不能写的：与手腕/胸部佩戴的**实验对比**——我们没有做，除非明天有时间加做，否则放入局限。【待填/或删:佩戴位置对比实验】

### 4.4 为什么还要摄像头
- IMU 的位移由二次积分得到，易漂移，且无法直接知道"下巴是否过杠、手臂是否伸直"；视觉相反，能看见肘/鼻与杠的关系，但受遮挡与尺度影响。两者互补（见 §6）。

---

## 5. 姿态估计方案（视觉通道）

- 现状（代码）：`PoseCameraController.kt` 使用 **ML Kit Pose Detection accurate**（`18.0.0-beta5`，STREAM_MODE）。`SessionController.kt` 中接入 `PoseSmoother`（One Euro，beta=3）。
- **RTMPose-s 后端已写**：`camera/rtm/`（SimCC 解码、前一帧裁剪跟踪、预处理、LiteRT 推理），模型 `app/src/main/assets/rtmpose_s_fp16.tflite`（11,139,472 B，sha256 见 `docs/PROGRESS.md`），依赖 `litert:2.5.0`。**截至本次阅读，`RtmPoseBackend` 没有被控制器或相机引用（grep 无其他引用）**，即**尚未接入主流程**；单测只覆盖解码/裁剪等纯 Kotlin 部分，推理部分未编译验证（`docs/reports/rtm-backend.md`）。报告里不得写成"我们使用 RTMPose"，除非明天接入并实测。【待填/待核实:最终实际使用的后端】
- 换模型的理由（来自 `pose-alternatives.md`）：ML Kit 与 MediaPipe 同族，过顶姿势/杠遮挡下可能有同类系统误差；ML Kit pose-detection-accurate 最新仍为 2024-08 的 beta5；RTMPose-s 模型小（11.1 MB）、Apache-2.0。**没有任何来源在引体向上上测试过这些模型**，所以决定用自己录的数据比较（关键点检出率、手工标注像素误差、与 IMU 计数一致率、时延）。【待填:对比结果】
- 只用 13 个点：鼻、双肩、双肘、双腕、双髋（`Vision.kt` 的 `Joint` 实际只用鼻/肩/肘/腕）。

---

## 6. 融合算法（对应"算法 15 分"）

> 全部描述来自 `core/src/main/kotlin/com/imu/pullup/core/`。数值阈值全部在 `Config.kt`，下面括号里是**当前默认值**，明天调参后需更新。

### 6.1 解析与校准
- `WitParser`：增量解帧，丢弃坏字节并计数；按收包时间戳均匀拆分批次，用 `clockGain=0.25` 的比例纠正时钟漂移；断流超过 `gapSec` 重新锚定。**协议无校验和**，所以"合理的损坏帧"无法识别（代码注释）。
- `Calibrator`：悬挂静止 `calibrationSec=2 s`，要求加速度 RMS 噪声 < `maxNoiseG`(0.035 g)、角速度 RMS < `maxRestDps`(6 dps)、重力模长在 1 g ± 0.15 内。输出：重力方向 `up`、陀螺零偏、噪声底、质量 0..1；失败则自动重试。这样**不要求传感器安装方向**，只要求校准时静止（但佩戴朝向要固定，协议里要求画箭头）。

### 6.2 IMU 通道（`ImuDetector`）
1. 重力方向用时间常数 `gravitySec=0.35 s` 的低通持续跟踪；垂直加速度 = a·up − g，再用 `filterSec=0.06 s` 平滑。
2. 门限 = max(1 LSB 对应量, 噪声 × `noiseMultiplier`(1.6))；超过门限才开始一段运动，并带 `preRollSec` 的预卷。
3. 在一段运动内积分速度；检测到持续向下加速度（"falling"）后，等待制动（速度恢复 `brakeFraction`=55%）与静止，视为一个往复结束。
4. 结束时用"起止速度都为零"的约束去掉恒定偏置，再积分得位移曲线，取峰值为行程 `travel`，峰值前为上升时间、后为下降时间。
5. 合理性筛选 `plausible()`：每个阶段 ≥ 0.28 s，总时长 1.05–6 s（`minRepSec` 防止走路步频），行程 0.105–1.1 m，且回落 ≥ 42% 行程（`returnFraction`）；陀螺 > 350 dps 判为腰带异常旋转并丢弃。
6. 角速度分解：沿"上"方向分量 → `twist`；垂直分量模长 → `swing`。
- 已知处理过的缺陷：一次演示中第 12 次因"上一次制动尾巴"被当作新一段开头，导致积分偏置；加了 `restSpeedMps=0.1` 的静止清除规则（`docs/reports/imu-miss-diagnosis.md`，**用 Python 模拟推导，修改后 core/app 测试通过，仍为合成数据**）。

### 6.3 视觉通道（`VisionDetector`、`Vision.kt`）
- `visionFeatures()`：鼻到杠距离，用肩宽归一化（杠位置取手腕平均高度或外部给定）；置信度取所用点的最小值；另得肘角、肩线倾斜角、握距比。
- 用 `shoulderWidthM = 0.4 m` 把归一化距离转成米（**近似**，个体差异未校正）。
- 用滞回检测转折（`visionTurnFraction`），底部需停留 `bottomHoldSec` 或下一次上升才确认底点；同样做时长/行程/回落合理性筛选。
- 已知局限（Codex 评审 `docs/reports/core-review.md`，H3）：侧拍时两肩重合，肩宽尺度变化会被当成垂直运动；评审在合成对照里复现了"固定鼻/杠、只改肩宽也能计 1 次"。**该问题是否已修复：【待核实】**。

### 6.4 融合（`RepEngine`）
- 两路各自产出"周期"（Cycle）。按**结束（底）时间差 ≤ `fusionSec`=0.6 s** 匹配：匹配成功→`CONFIRMED`，置信度 = √(c_imu · c_vision)，行程/时长采用 IMU；不匹配的候选等待 `fusionSec + bottomHoldSec` 后单独输出：`IMU_ONLY` / `VISION_ONLY`，置信度 = `singleConfidence`(0.68) × 该周期置信度（因此**单路永远低于 `alertConfidence`=0.8，不会触发播报**，只会计数和记日志）。
- 静默 `restSec`=7 s 视为一组结束，下次从第 1 次重新建基线。
- 超时无输入时由 `advanceTime` 推进截止时间；`flush()` 在会话结束时输出未配对周期。
- 已知问题（评审 H1/H2，【待核实:是否已修复】）：视觉把慢速下降当作停留，可能与 IMU 错开 > 0.6 s 而重复计 1 次；组内停顿接近 7 s 会清掉进行中的动作。

### 6.5 动作质量规则（`RepEngine.emit`）
基线 = 本组前 3 次（IMU 与视觉各自一份，**不混用尺度**）的中位数；之后每次与基线比较：
| 告警 | 条件（默认值） | 需要的证据 |
|---|---|---|
| SHORT_ROM | 行程 < 基线 × 0.68 | 另一路也独立支持才播报 |
| FAST_DESCENT | 下降时间 < 基线 × 0.56 且 下降/上升比 < 基线比 × 0.56，且行程不短 | 另一路（视觉）独立支持 |
| KIPPING | 摆动角速度峰值 > max(噪声底×5, 基线×3) | IMU |
| TWIST_LEAN | 扭转峰值同上，或视觉肩线倾斜 > 基线×3 | IMU 或视觉 |
| INCOMPLETE_HANG | 视觉末端鼻高 − 基线末端高 > 全程行程 × 0.23 | 视觉 |
- 以上阈值**不是从真实数据拟合的**，是工程默认值；明天数据用于评估与调参。【待填:调参前后对比，注意不要用同一批数据既调参又报最终精度，见 §9.4】

---

## 7. 疲劳指数定义

代码：`RepEngine.emit` 末尾与 `Models.kt` 的 `FatigueUpdate`。
- 每次的速度 `v = travel / up`（平均向心速度，m/s）。
- 基线速度 `v0` = 本组前 3 次速度的中位数（基线未建立前疲劳为 0，置信度 0）。
- 速度损失 `loss = clamp(1 − v/v0, 0, 1)`，`VelocityLossPct = 100·loss`。
- 疲劳指数 `F = clamp(round(100 · loss / lossAtMax), 0, 100)`，`lossAtMax = 0.5`，即**速度损失 50% 记为 100 分**。
- `estimatedRepsLeft` 当前恒为 null（"未经真实数据验证前不给出"，代码注释）。
- 依据：速度损失作为抗阻训练疲劳指标（Sánchez-Medina & González-Badillo 2011，见 §2；对象是杠铃，**迁移到自重引体向上是假设**）。
- 局限（必须写）：①依赖前 3 次是"新鲜"状态；②单次速度来自积分，噪声大；③`lossAtMax=0.5` 是拍脑袋常数，需用 RPE 数据检验；④与主观用力（RPE）是**秩相关检验**，不是校准。
- 评估：`:eval` 计算每组末次 `index0to100` 与 `velocityLossPct` 对 RPE 的 Spearman 相关（并列取平均秩）。【待填:ρ、样本组数】；注意组数很少时相关系数无统计意义，应报告 n。

---

## 8. 软件实现（对应"软件与演示 15 分"）

| 模块 | 文件 | 作用 | 验证状态 |
|---|---|---|---|
| 蓝牙 | `app/.../ble/WitBleClient.kt` `Backoff.kt` | 连接、重连、看门狗、100 Hz 设置与实测 | 编译通过；**无真机验证** |
| 相机 | `camera/PoseCameraController.kt` `Framing.kt` `CoordMath.kt` `CameraCompose.kt` | CameraX 预览+录像+姿态+取景检查+骨架叠加 | 编译通过；用户在手机上试过，反馈预览可用、骨架线有显示（见下注）|
| 平滑 | `camera/PoseSmoother.kt` | One Euro + 置信度门限 + 短时保持 | 单测通过（`pose-smoother.md` 写时未跑，后由主会话跑 App 51 个测试通过，见 PROGRESS） |
| 控制器 | `SessionController.kt` | 单线程引擎、校准、分组、休息、降级、回放、演示 | 编译通过 |
| 界面 | `ui/PullUpApp.kt` `HomeScreen.kt` `ReportScreen.kt` `SessionsScreen.kt` | 训练/报告/记录三页、权限引导、设备选择 | 编译通过；`docs/shots/s1.png s2.png` 为截图 |
| 反馈 | `feedback/Feedback.kt` `CueLimiter.kt` `AlertText.kt` | 中文语音、震动、限频（1 条/2.5 s，同类 6 s），无中文语音时蜂鸣 | 单测（9 项） |
| 存储 | `store/*` | CSV/视频/meta、zip 导出 | 单测（8 项） |
| 演示 | `demo/DemoScript.kt` | 无传感器合成演示：12 次、疲劳递增、含摆动/半程/扭腰等错误 | 单测通过；**【合成】** |
| 评估 | `eval/…/EvalMain.kt Inputs.kt Metrics.kt Report.kt` | 离线重放 + 指标 | 11 项测试，【合成】 |

注：上表"相机"一行请只写**用户在真机上确认过的现象**——用户反馈"相机预览可用、骨架线有显示"，但用户也反映关键点质量不好（这是换 RTMPose 的动机）。具体措辞【待核实】，正式稿里写"相机预览与骨架叠加可用，关键点质量见 §9"，不要写精度数字。

**测试口径声明**：`:core` 22 项、`:app` 51 项（见 PROGRESS，随后可能变化）、`:eval` 11 项，全部使用合成或手造数据，只证明程序逻辑；最终数字以复跑 XML 为准【待填:复跑后的测试数】。

---

## 9. 评估方案（对应"评估与结果分析 10 分"）

### 9.1 数据采集（见 `docs/data-collection-protocol.md`）
- 约 26 个会话 / 115 分钟；每会话 1 组；被试 S1（熟练者，多次）+ 新手 S2…（只能做 1–2 次）。
- 动作：标准 3 组（3/6/8 次，拉开 RPE）、五种错误各 1×5、力竭组、慢速组、重新戴腰带的稳健性组、新手尝试/半悬挂松手/走动调腰带（负样本，期望 0 次）。
- 标注：`labels/sets.csv`（会话、组号、计划/实际次数、RPE、是否力竭、被试）与 `labels/reps.csv`（逐次 `form_label`）。`actual_reps` 口径：**故意做错但完整的往复也算 1 次**。
- 【待填:实际采集的会话数、人数、总次数、总时长、与计划的偏差】

### 9.2 指标（`:eval` 已实现，计算见 `Metrics.kt`）
| 目标 | 指标 | 定义 |
|---|---|---|
| 计数 | 平均绝对误差 MAE、完全正确率、误差 ≤1 次占比、超计/漏计总数、|误差|≥2 的组清单 | 误差 = 回放次数 − 人工次数；人工有标注而无回放计零 |
| 动作告警 | 每类 TP/FP/FN、Precision、Recall、F1；标准动作的整体误报率 | 按会话/组/动作序号匹配；"仅疑似"（低置信没播报）的漏报单独计数 |
| 疲劳 | 末次 `index0to100` 与 `velocityLossPct` 对 RPE 的 Spearman ρ；力竭组 vs 非力竭组均值 | 缺末次疲劳的组不参与 |
| 配置对比 | 融合 / 仅 IMU / 仅视觉 三种模式的以上全部指标，以及 `CONFIRMED / IMU_ONLY / VISION_ONLY` 的来源占比 | 同一份原始数据按回调顺序分别送入三个引擎 |
- 重要限制：评估按**动作序号**对齐而非时间；整组漏检或多检会使后续序号错位（`eval-tool.md`）。**计数不一致的组，其告警 P/R 只作参考。**

### 9.3 结果（占位）
- 【待填:表 1 计数误差（三种配置 × 总体/每被试）】
- 【待填:表 2 各类告警 P/R/F1，注意每类样本数极小（每类约 5 次/组 × 1 组），P/R 的置信区间很宽】
- 【待填:图 疲劳指数 vs RPE 散点 + Spearman ρ（n=?）】
- 【待填:图 一组的速度/疲劳曲线（来自报告页）】
- 【待填:融合带来的收益——是否只在某些情况有效；失败案例分析（至少 3 例）】
- 【待填:姿态后端比较（ML Kit vs RTMPose）：检出率、手工标注像素误差/肩宽、时延 p50/p95】
- 【待填:IMU–相机时间同步偏差（若测量）】

### 9.4 评估诚信条款（写进报告）
- 阈值调参与最终评估必须分开：建议按**被试/会话**拆分，例如用 S1 的 A1、A2 调参，A3 与其他会话评估；【待填:最终采用的划分，明天定】。若数据太少无法拆分，则明确写"调参集即评估集，结果为乐观估计"。
- 合成数据的结果（`:core`/`:eval`/演示）一律标【合成】，不进入"精度"表。
- 样本量小：只有极少数被试，结论不推广到人群。

---

## 10. 局限性
1. **单 IMU、单目、单手机**：无法区分"整体摆动"与"局部肢体动作"；侧向视角下双肩重叠导致尺度不稳（评审 H3）。
2. **IMU 位移是二次积分**：靠"每个往复起止速度为零"的假设去偏置，慢速、停顿长或腰带滑动时会失效；ROM 数值是估计，**未与动捕/标尺对比过**。
3. **样本量小、被试少、一名熟练者承担大多数数据**，错误动作是**故意模仿**，与真实疲劳下的自然错误分布不同。
4. **摆动（kipping）判断**只看陀螺相对基线的倍数（3×），是否能区分"小幅摆动"与"正常身体晃动"取决于基线的稳定性；真实借力动作的幅度范围未知。
5. **规则阈值**是工程默认值，不是学习得到的；跨被试泛化未验证。
6. 疲劳指数用速度损失的**迁移假设**（原文是杠铃训练）；`estimatedRepsLeft` 未实现。
7. 蓝牙协议**无校验和**，极少数合理的坏帧无法识别。
8. 手机相机与 IMU 的相对时钟偏差未测量（同一单调时钟，但 BLE 到达时间≠采样时间，用 `clockGain` 平滑）。
9. 已知评审问题（重复计数、组间清零、无肘部屈伸的上下位移被确认）**修复状态【待核实】**，以最终代码为准。
10. 隐私：视频含人脸，仅用于课程评估，报告用骨架图或打码。

---

## 11. 结论与展望
【待填:结论写 3–4 句，只陈述有数据支撑的：计数误差 X；告警在哪些类别可用；疲劳指数与 RPE 的关系；融合的收益/无收益】
- 展望（可写，但标为未来工作）：多被试规模扩大；学习式分类器；可穿戴第二节点；更好的尺度校准；RTMPose 全面替换。

## 12. 分工与致谢
【待填:小组成员分工，与答辩一致，勿虚报】
工具说明：开发过程中使用了 AI 编码助手生成部分代码与评审；全部由我们复跑测试并阅读 diff（AGENTS.md 第 3 节）。【待填:按课程对 AI 使用的要求如实声明】

## 参考文献
1. Sánchez-Medina L, González-Badillo JJ. Velocity loss as an indicator of neuromuscular fatigue during resistance training. Med Sci Sports Exerc. 2011. https://pubmed.ncbi.nlm.nih.gov/21311352/ （摘要已核）
2. Bazarevsky V, et al. BlazePose: On-device Real-time Body Pose tracking. arXiv:2006.10204. https://arxiv.org/abs/2006.10204 （已核）
3. Jiang T, et al. RTMPose: Real-Time Multi-Person Pose Estimation based on MMPose. arXiv:2303.07399. https://arxiv.org/abs/2303.07399 【作者列表待核实】
4. Casiez G, Roussel N, Vogel D. 1€ Filter. CHI 2012. https://cristal.univ-lille.fr/~casiez/1euro 【待核实】
5. 厂商文档《蓝牙5.0协议》（WitMotion，项目内资料，协议字节来源）
6. 姿态库对比 arXiv:2406.15649 【待核实，未亲读】
