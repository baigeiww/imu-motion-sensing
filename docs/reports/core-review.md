# 引体向上 core 独立审查

**优先修复重复计数、组内清零和侧拍尺度。** 单个慢速动作只把视觉时钟提前 50 ms，计数就从 1 变成 2。两次标准动作之间休息 5.0 s，第二次完全丢失。鼻子和杠保持静止，仅改变画面里的肩宽也能计出 1 次。三项均在 JVM 合成对照中复现。

原有 JUnit Platform 测试通过 22/22。独立检查复现了 9 项高、10 项中、3 项低严重度行为。现有计数矩阵允许每组相差 1 次，来源匹配只打印。组间静默测试断言了短组索引，尚缺单次慢降、间歇上拉和首次半程的精确断言。对只能做 1–2 次的人，漏掉或多算一次就会改变整组结论。建议优先给短组逐次断言索引、来源和事件顺序，保留原矩阵的评价口径。见 [EngineTest.kt L7–34](../../core/src/test/kotlin/com/imu/pullup/core/EngineTest.kt#L7)、[Synthetic.kt L14–58](../../core/src/test/kotlin/com/imu/pullup/core/Synthetic.kt#L14) 和 [原始规格](../codex-brief-core.md#L18)。

**证据口径**　以下高、中、低各节均为已确认的行为。每项给出触发条件、代码依据和建议回归断言。后文单列待实测风险。结果只描述给定输入的程序行为，不估计真人误差率。

- **S** 使用 [Synthetic.kt L6–94](../../core/src/test/kotlin/com/imu/pullup/core/Synthetic.kt#L6) 的 `synth`、`runSet`，`Config(outputHz=100.0)`，默认种子 42、视觉 25 fps。标准动作 2.4 s、0.4 m，静止前段 2.6 s，组内停顿 0.4 s。按原顺序送入，末尾 `flush()`。
- **P** 是事后分析的无噪声对照。沿用 [Synthetic.kt L69–73](../../core/src/test/kotlin/com/imu/pullup/core/Synthetic.kt#L69) 的最小急动度轨迹（minimum jerk）和解析二阶导数，静止为 1 g，默认上、下各 1.2 s，行程 0.4 m，视觉置信度 0.98。改变的参数逐项标出。文末附可独立运行的关键反例。
- **W** 使用 [Synthetic.kt L96–103](../../core/src/test/kotlin/com/imu/pullup/core/Synthetic.kt#L96) 的小端封包，收包时刻由用例指定。原始数值来自本次临时 JVM 检查的标准输出。动作时长、行程和置信度的对照摘要按输出保留至小数点后三位，源码链接按本次审查快照定位。

## 高严重度 · 已复现

### H1　同一动作会先后生成两次计数

[Detectors.kt L175–189](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L175) · [RepEngine.kt L73–85](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L73) · [RepEngine.kt L105–117](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L105)

**慢下降。** P 上升 1.2 s、下降 4.2 s。视觉把底点定在 7.400 s，IMU 定在 7.990 s。零偏移得到 1 次 `CONFIRMED`。只将视觉时间戳提前 50、100 或 150 ms，三种设置都变成 `VISION_ONLY → IMU_ONLY`。对照的标准速度下，±50、±100、±150 ms 均只计 1 次（S）。视觉把缓慢移动当作停留，融合只比较底点，与 0.6 s 窗口错开后两边都会独立计数。

**回调积压。** S 保留原时间戳，按回调到达时间交错输入。视觉延迟 700 ms 计 1 次，延迟 800 ms 计 2 次，顺序变成 `IMU_ONLY → VISION_ONLY`。第一个候选超时发出后没有保留匹配记录。

**最小修复与补测**　保留最近已发动作的时间区间和来源。对另一流的迟到候选，用区间重叠及顶点时间判重，可补证据但不再递增。待配对时也检查这两个条件。回归覆盖上述偏移、延迟和紧邻的两个快速动作，防止误合并。

### H2　组间休息计时会清掉正在进行的动作

[RepEngine.kt L43–54](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L43) · [RepEngine.kt L67–94](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L67) · [RepEngine.kt L120–123](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L120)

S 连做 2 次，只有两次之间的静止时长变化。4.4 s 输出索引 `[1,2]`，4.8 s 和 5.0 s 都只输出 `[1]`。6.5 s 输出 `[1,1]`，后一次只剩视觉的 0.210 m。7.5 s 才得到两次完整的 `[1,1]`。引擎从上次底点起算 7 s，`pending` 只表示已经完成的周期。下一次上拉期间仍可重建两个检测器。

**最小修复与补测**　按上次结束到本次起动之间的静止间隔决定分组。检测器有在途动作时推迟清空，候选失败后再判断。给以上停顿逐一断言索引、行程和来源，另测无输入期间的定时器。

### H3　侧拍投影肩宽变化能制造动作，也能吞掉整组

[Vision.kt L41–56](../../core/src/main/kotlin/com/imu/pullup/core/Vision.kt#L41) · [Detectors.kt L16–18](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L16) · [Detectors.kt L152–163](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L152) · [Config.kt L20–21](../../core/src/main/kotlin/com/imu/pullup/core/Config.kt#L20) · [Config.kt L29–30](../../core/src/main/kotlin/com/imu/pullup/core/Config.kt#L29)

固定鼻子 `y=0.39`、杠 `y=0.30`，肩膀等高、点置信度 0.98。25 fps 下在 60 个帧间隔内按余弦把肩宽从 0.06 增至 0.09 再还原。仅视觉报告 1 次、行程 0.200 m。固定宽度 0.06 则是 0 次。另一对照把 S 的 4 次标准动作转换成关键点，`鼻高=0.30+0.16×noseToBarNorm`。投影肩宽固定为 0.16 时计 4 次，固定为 0.04 时计 0 次。

**原因与最小修复**　逐帧除以任意非零肩宽，再乘固定 0.4 m。正侧面双肩重叠时，尺度变化直接变成垂直运动。优先用已标定的稳定画面尺度，锁定每组分母，尺度不可靠时停用公制估计并降置信。补测固定鼻高、近重合肩点、遮住一侧及不同体型。现有 [InputTest.kt L34–56](../../core/src/test/kotlin/com/imu/pullup/core/InputTest.kt#L34) 只检查单帧。

### H4　无引体动作的上下位移也能得到双流确认

[Detectors.kt L16–18](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L16) · [Detectors.kt L97–128](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L97) · [Detectors.kt L152–189](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L152) · [RepEngine.kt L105–130](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L105)

P 模拟两次屈膝起伏，每次上下各 0.60 s、行程 0.15 m。`chinAboveBar=false`，肘角始终 178°，`noseToBarNorm=1.8−高度/0.4`。输出 2 次 `CONFIRMED`，置信度均为 0.990。行程降至 0.11 m 仍计 2 次 `IMU_ONLY`。两路都只要求垂直周期，肘部完全没有屈伸也可确认。[EngineTest.kt L105–111](../../core/src/test/kotlin/com/imu/pullup/core/EngineTest.kt#L105) 只测了 0.045 m、0.6 s 的快步和一次超过角速度上限的调整。

**最小修复与补测**　增加开始训练或悬垂就绪状态。可靠的肘部轨迹与上拉明显矛盾时，不升级为双流确认，也不要把同一个候选直接回退为已接受的单流动作。遮挡时保留单流降级。用上面的反例、上杠前走动和真实半程做配对回归，避免把“下巴未过杠”单独作为拒绝条件。

### H5　丢一字节后，分包位置决定是否吞掉下一帧

[WitParser.kt L27–45](../../core/src/main/kotlin/com/imu/pullup/core/WitParser.kt#L27) · [WitParser.kt L72–84](../../core/src/main/kotlin/com/imu/pullup/core/WitParser.kt#L72) · [WitParserTest.kt L37–46](../../core/src/test/kotlin/com/imu/pullup/core/WitParserTest.kt#L37)

W 取 `A=packet(0,0,2048)`，删除零基字节 2，接测试中的 `known` 帧 B，再接 A。残帧与 B 整帧一起到达，或下一次直接交付完整 B，可恢复 B，统计丢弃 19 字节、1 个候选。若第一批只带 B 的前 1 或 10 字节，输出伪帧 `az=0.00390625 g`、`yaw=119.53125°`，B 消失，统计丢弃 19 字节、0 个候选。`shortFrame` 只能在当前批里寻找完整后继。

**最小修复与补测**　对尾部可能借用下一包头的候选保留有界前瞻，下一批到达后比较两种对齐。明确会话结束如何排空并计入统计。遍历 B 的每个切点，断言样本值和统计一致，保留合法载荷内含 `55 61` 的测试。无序号、无独立校验的格式不能保证恢复所有损坏。

### H6　丢包被平滑成连续运动，重复包能把时间推到未来

[WitParser.kt L47–60](../../core/src/main/kotlin/com/imu/pullup/core/WitParser.kt#L47) · [Config.kt L5–13](../../core/src/main/kotlin/com/imu/pullup/core/Config.kt#L5) · [Calibrator.kt L33–42](../../core/src/main/kotlin/com/imu/pullup/core/Calibrator.kt#L33) · [Detectors.kt L84–90](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L84)

W 上一帧在 0 ms。正常 40 ms 收 4 帧，得到 `[10,20,30,40] ms`。10 ms 收同帧两份，得到 `[8.75,17.5] ms`。单帧到 110、560、561 ms 时，分别被标为 35、147.5、561 ms。580 ms 才收 4 帧时，得到 `[43.75,87.5,131.25,175] ms`。判断丢包用的是扣除整批标称时长后的余量，导致实际中断可被压到 0.55 s 以下。

**下游影响**　将 S 量化成 W 并只送 IMU。完整动作行程 0.406 m。删除零基帧 305–359，最大解码间隔仅 147.5 ms，仍跨中断计 1 次、行程 0.296 m，置信度同为 0.610。

**最小修复与补测**　由上次接收时刻与本批首帧预期时刻检测断流，超出正常抖动就按接收时刻重新锚定。整批末帧不超前，时间空间不足时标记异常。对上述时序同时断言单调、末帧上界、跨断流重置与行程。静止时相邻有效载荷也会相同，不宜按字节相等无条件去重。

### H7　单帧异常可以触发两条高置信告警

[Detectors.kt L67–68](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L67) · [Detectors.kt L167–168](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L167) · [RepEngine.kt L129–130](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L129) · [RepEngine.kt L142–171](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L142)

S 的 4 次标准动作，仅将零基帧 1200 的陀螺改为 `[80,0,0] °/s`，第 4 次同时报 `KIPPING` 和 `TWIST_LEAN`，置信度 0.938。另一对照将肩倾基线设为 0°，仅该帧改成 1°，也报 `TWIST_LEAN`。用全程峰值和倍数阈值时，零基线没有误差余量，计数的双流置信度又被直接用于具体告警。

**最小修复与补测**　角速度和肩倾偏差需持续或被邻帧支持，肩倾加入基于静息波动的下限。未获支持只写 `suspected`。补测上述孤立尖峰与持续借力、扭转，分别断言日志和语音事件。

### H8　下降途中短暂停顿会提前判定未完全悬垂

[Detectors.kt L123–128](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L123) · [Detectors.kt L175–189](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L175) · [RepEngine.kt L149–152](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L149) · [RepEngine.kt L161–171](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L161)

P 前 3 次标准，第 4 次从 0.4 m 分两段下降，每段 0.2 m、0.8 s，中间停 0.2 s 或 0.4 s，最后确实回到原底点。两种输入都在半途报 `INCOMPLETE_HANG`，置信度 0.990，记录下降 0.810 s。回撤达到 0.42 后视觉允许 0.12 s 停留作为底点，IMU 同时制动，后面的继续下降无法纠正已经发出的提示。

**最小修复与补测**　先暂存偏高底点。继续下降时更新底点，等下次明确上升或结束时仍缺伸展证据再告警。回归比较中停后完全下放与从半程直接再拉。

### H9　半程或顶端停留被当成高置信疲劳

[Detectors.kt L49–68](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L49) · [RepEngine.kt L137–141](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L137) · [RepEngine.kt L174–176](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L174) · [EngineTest.kt L66–75](../../core/src/test/kotlin/com/imu/pullup/core/EngineTest.kt#L66)

S 前 3 次标准，第 4 次只把幅度减半，节拍不变。已报 `SHORT_ROM`，仍给疲劳 98、置信度 0.938。P 的第 4 次保持原上升轨迹，只在顶端多停 0、0.5、1.5、3.0 s，得分依次为 0、44、91、100，置信度均为 0.990。积分高度的最大点被当成上升终点，停留计入向心时间。相反，S 按 `[4.0,4.0,4.0,1.8,3.6] s` 运动，得分全为 0，慢起步的参考速度掩盖了相对最快一次的下降。

**最小修复与补测**　先把短程、停顿、跨休息及不可比的周期标为本次疲劳不可用，避免给高置信分数。分离主动上升和顶端停留。保留组初基线定义，在基线不稳定时降低置信度。回归分别改变行程、停留、起步速度和真实向心速度，检查置信度及分数。

## 中严重度 · 已复现

### M1　基线接收了坏动作，短组也没有独立的质量证据

[RepEngine.kt L131–157](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L131) · [RepEngine.kt L174–176](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L174) · [Config.kt L33–40](../../core/src/main/kotlin/com/imu/pullup/core/Config.kt#L33) · [EngineTest.kt L55–64](../../core/src/test/kotlin/com/imu/pullup/core/EngineTest.kt#L55)

S 的 1 次或 2 次半程均逐次 `CONFIRMED`，`suspected` 为空，疲劳值与其置信度均为 0。连续 3 次半程仍如此。`[半程,半程,标准,半程]` 的末次行程为 0.205 m，无告警。换成 `[标准,标准,标准,半程]` 则报警。同样，把前两次换成借力，第 4 次借力也不再报警。每路最先通过物理门槛的周期直接进入固定基线。

**最小修复与补测**　区分“计数”和“适合作参考”。首次动作就记录可靠的过杠、伸展及明显借力证据，证据不足只记录未知。剔除明确异常的参考动作。基线未就绪时明确显示疲劳不可用，保留低置信不播报规则。用上述顺序对照补测，避免把半程是否计数与是否提示混为一谈。

### M2　标定后翻转传感器，旧重力方向会继续生效

[Detectors.kt L26–28](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L26) · [Detectors.kt L87–97](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L87) · [RepEngine.kt L86–94](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L86)

P 从开始固定为 0°、90°、180°、245° 安装时，只用 IMU 均计 1 次、行程 0.404 m。另取 2 次动作，起始 210 帧为 0°，之后时钟额外跳过 1 s，余下样本分别按 0°、90°、180° 生成。0° 计 2 次，90° 首次行程只有 0.130 m，180° 计 0 次。断流会清积分，却保留旧方向。完全反向、共线时，逐帧低通再单位化会一直指向旧方向。

**最小修复与补测**　断流或大幅调整后，使用稳定静止窗复核重力方向，明显不一致时重新标定，期间允许视觉计数。加入固定旋转和标定后旋转的成对测试。

### M3　摆动时重力跟踪误差直接进入行程

[Detectors.kt L85–102](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L85) · [RepEngine.kt L120–130](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L120) · [Synthetic.kt L38–48](../../core/src/test/kotlin/com/imu/pullup/core/Synthetic.kt#L38)

P 保持竖直行程 0.4 m，传感器绕 Y 轴转动，`θ=A(1−cos(2πp))`，`p` 为动作进度，陀螺输入对应角速度。A 取 0°、20°、25° 时，输出分别是双流 0.404 m、双流 0.470 m、仅视觉 0.400 m。单独加入横向加速度 `0.3 sin(4πp) g`，固定朝向也得到双流 0.466 m。加速度低通同时吸收平移并滞后于姿态，陀螺没有参与方向更新。

**最小修复与补测**　先在转动较大或两路位移明显冲突时降低 IMU 行程和速度可信度，暂停更新参考。需要保留动态行程时用陀螺短时传播方向，静止时再用重力校正。回归分别施加旋转和横向平移，除计数外还检查行程及置信度。

### M4　稀疏或带慢转的标定仍可成功，成功后不会重试

[Calibrator.kt L30–62](../../core/src/main/kotlin/com/imu/pullup/core/Calibrator.kt#L30) · [RepEngine.kt L45–54](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L45) · [InputTest.kt L23–32](../../core/src/test/kotlin/com/imu/pullup/core/InputTest.kt#L23)

配置 100 Hz，2 s 内每 500 ms 仅送 1 个静止样本，共 5 个，仍获 `successful=true, quality=1.0`，与 201 个等距静止样本相同。现有稀疏测试在默认 50 Hz 的合成流上每 50 帧取样，跨过了 0.55 s 重置门槛。另一输入在 201 帧中令 Z 轴恒为 5°/s，得到 `gyroBiasDps=[0,0,5]`、质量 0.16666667，仍成功。后续安静的 P 动作双流置信度只有 0.404，低于 0.8 告警门槛。

**最小修复与补测**　结合输出频率、独立样本覆盖和最大间隔判定静止窗。低质量成功后允许下一段静止重试。补测密集、稀疏、恒定慢转后恢复，检查偏置、质量及后续可用性。

### M5　录制边界会漏掉初学者的整次动作

[RepEngine.kt L43–54](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L43) · [RepEngine.kt L97–103](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L97) · [Detectors.kt L123–128](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L123) · [Detectors.kt L180–189](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L180)

S 的 2 次动作将静止前段从 2.6 s 缩到 1.6 s，IMU 单流从 2 次变为 0 次，双流时由视觉救回 2 次。另取 S 的 1 次标准动作，到 5.000 s 结束并 `flush()` 时输出 0 次，保留到 5.040 s 得 1 次视觉，保留到 5.060 s 得 1 次双流。标定前的 IMU 样本不进入动作检测，`flush` 只能发出已完成的候选。两点均符合当前 API 的局部约定，风险在会话边界。

**最小修复与补测**　给调用者暴露标定就绪和在途状态，允许在就绪时语音提示。停止采集前等待正在收尾的制动和视觉停留，缺证据的残段只记日志。用上述截断点及确实没回到底部的动作对照测试。

### M6　快慢动作的时长门槛在两路含义不同

[Config.kt L17–25](../../core/src/main/kotlin/com/imu/pullup/core/Config.kt#L17) · [Detectors.kt L16–18](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L16) · [Detectors.kt L103–116](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L103) · [Detectors.kt L159–166](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L159)

P 上下各 0.40 s，IMU 给出 0.640 s 加 0.440 s，仍计 1 次，视觉未计。上下各 3.0 s 时只有视觉计 1 次，各 3.5 s 时两路都不计。IMU 把起动前缓存和滤波尾部计入持续时间，视觉不断向后移动起点。6 s 上限也会舍弃包含长停顿的动作。这里确认的是边界行为，是否接纳超慢或超快动作取决于训练要求。

**最小修复与补测**　将积分缓存起点与动作起点分开，对两路统一主动运动时长定义。超限保留拒绝原因。补测上述时长、顶端停顿及不同身高的有效行程，避免直接放宽全部门槛。

### M7　已就绪的视觉基线被 IMU 基线阻塞

[RepEngine.kt L132–137](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L132) · [RepEngine.kt L149–157](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L149) · [EngineTest.kt L77–87](../../core/src/test/kotlin/com/imu/pullup/core/EngineTest.kt#L77)

S 前 3 次标准，第 4 次未完全悬垂。全程双流会告警。只移除第 1 次的 IMU，保留标定和所有视觉，第 4 次仍是双流、置信度 0.938，连 `suspected` 都为空。视觉基线已满，但最外层 `ready` 取自当前主流 IMU。

**最小修复与补测**　视觉底点和肩倾判断移到独立的 `visionReady` 条件内，保留各自的告警证据要求。分别让两路晚加入，在恢复后的首次异常断言标记和告警。

### M8　无关的肘点足以关闭借力告警

[Vision.kt L31–33](../../core/src/main/kotlin/com/imu/pullup/core/Vision.kt#L31) · [Vision.kt L52–56](../../core/src/main/kotlin/com/imu/pullup/core/Vision.kt#L52) · [Detectors.kt L167–168](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L167) · [RepEngine.kt L129–130](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L129) · [RepEngine.kt L161–172](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L161)

S 前 3 次标准，第 4 次借力。用 H3 的关键点映射、固定肩宽 0.16 和已知杠高，零基帧 1200 额外给一个无配对腕点的左肘。肘点置信度 0.59 时被忽略，动作置信度 0.938 且报借力。改为 0.60 后肘角仍无法计算，动作置信度却降到 0.734，仅记录借力。所有可见点的最小值又被整周期取最小值。

**最小修复与补测**　鼻杠距离只使用参与该计算的点来评分，肩倾和肘角另评。对无关点跨越可见阈值的情形，断言原有证据的置信度不变。

### M9　实时计数与同一 CSV 的回放结果不同

[SessionCsv.kt L12–23](../../core/src/main/kotlin/com/imu/pullup/core/SessionCsv.kt#L12) · [SessionCsv.kt L44–62](../../core/src/main/kotlin/com/imu/pullup/core/SessionCsv.kt#L44) · [RepEngine.kt L73–85](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L73) · [InputTest.kt L58–74](../../core/src/test/kotlin/com/imu/pullup/core/InputTest.kt#L58)

S 的单次动作先送 IMU 至 5.300 s，视觉只送 5.000 s 之前的帧。调用 `advanceTime(6_100_000_000L)` 后，再送积压的其余视觉帧。实时为 2 次单流，`SessionCsv.read` 按相同回调顺序读回再 `flush` 只得 1 次双流。CSV 只有数据帧，丢失了触发超时的定时器输入。H1 修复后仍需比较来源和事件顺序。

**最小修复与补测**　在兼容旧文件的前提下记录影响决策的时钟推进事件，回放时按原顺序送入。增加“静默、超时、旧帧抵达”的实时和回放事件全量一致断言。

### M10　非有限杠高会写出读不回的会话

[Vision.kt L46–56](../../core/src/main/kotlin/com/imu/pullup/core/Vision.kt#L46) · [SessionCsv.kt L19–22](../../core/src/main/kotlin/com/imu/pullup/core/SessionCsv.kt#L19) · [SessionCsv.kt L38–48](../../core/src/main/kotlin/com/imu/pullup/core/SessionCsv.kt#L38) · [RepEngine.kt L63–65](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L63)

鼻点 `(0.5,0.2)`，肩点 `(0.4,0.5)`、`(0.6,0.5)`，置信度均为 1，`barY=NaN`。返回 `noseToBarNorm=NaN, chinAboveBar=false, confidence=1.0`。实时引擎会忽略，CSV 写入成功，读取在第 2 行抛出 `IllegalArgumentException`，后续行无法回放。

**最小修复与补测**　先验证杠高和计算结果有限，缺失时将不可信距离、过杠状态写空并降低置信度。写入端与读取端使用同一有限性约束。补测 NaN、正负无穷及异常行后的正常 IMU。

## 低严重度 · 已复现，需特定调用条件

| 编号与位置 | 触发和结果 | 最小修复与回归 |
|---|---|---|
| L1　同步回调重入 [RepEngine.kt L97–102](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L97)、[RepEngine.kt L158–161](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L158) | S 单次只送前 520 帧 IMU，外部 `flush`。监听者收到索引 1 时再调用一次 `flush`，同一动作发出索引 1 和 2。单线程也会重入。 | 先取走并清空待发项，再调用监听器。回归断言重复或嵌套 `flush` 幂等。 |
| L2　外部标定数组长度 [Calibrator.kt L8–16](../../core/src/main/kotlin/com/imu/pullup/core/Calibrator.kt#L8)、[Calibrator.kt L66](../../core/src/main/kotlin/com/imu/pullup/core/Calibrator.kt#L66)、[Detectors.kt L85–97](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L85) | 外部传入 `successful=true`、`up=DoubleArray(2)`，连续 2 帧有效 IMU 后 `dot` 抛 `ArrayIndexOutOfBoundsException`。内建标定返回的三轴数组未见此问题。 | 接收外部标定时检查长度、有限性和方向范数，复制数组。无效时回到自动标定。补测短数组和坏偏置。 |
| L3　极端配置 [Config.kt L43–50](../../core/src/main/kotlin/com/imu/pullup/core/Config.kt#L43)、[WitParser.kt L19–20](../../core/src/main/kotlin/com/imu/pullup/core/WitParser.kt#L19)、[WitParser.kt L50–56](../../core/src/main/kotlin/com/imu/pullup/core/WitParser.kt#L50) | `outputHz=Double.MIN_VALUE` 通过校验，首个完整 W 帧触发 `IllegalArgumentException: Cannot round NaN value`。100 Hz 下未复现。 | 构造时校验换算后的纳秒周期有限且可表示，补测极小正值和正常频率。 |

## 协议、数值与长会话核对

按 `textutil -convert txt -stdout <文件> | nl -ba` 定位。[蓝牙协议](../../蓝牙5.0协议.docx) 第 3–84、167、253、350–355、477–512 行和[产品规格](../../IMU产品介绍.docx) 第 18、26–31、51–56、82–107 行支持如下判断。

- [WitParser.kt L30–35](../../core/src/main/kotlin/com/imu/pullup/core/WitParser.kt#L30)、[WitParser.kt L87–88](../../core/src/main/kotlin/com/imu/pullup/core/WitParser.kt#L87) 正确实现默认 `55 61`、20 字节、有符号小端、依次加速度 XYZ、角速度 XYZ、Roll/Pitch/Yaw。换算都是原始值除以 32768 后分别乘 16 g、2000°/s、180°。Pitch 有效范围 ±90°，当前 `abs(raw(7)) <= 16384` 与之相符。
- **陀螺仪 Y/Z**　协议第 167 行的 WY、WZ 公式都复制了 WX 的字节名。第 61–72 行独立列出 WXL/H、WYL/H、WZL/H，第 486–494 行分别列 GX、GY、GZ。按字段表取独立轴有更强文档依据。[WitParserTest.kt L7–15](../../core/src/test/kotlin/com/imu/pullup/core/WitParserTest.kt#L7) 的异值样例得到 `[-1000,500,1000] °/s`，验证了解码约定。实机正负方向仍需逐轴转动核对。
- **速率和封包**　默认 10 Hz，协议列有 100 Hz，产品规格指出 50–200 Hz 打包传输，协议同时写明每次上传最多 20 字节。两份资料都没有给出手机回调内的实际批大小和时延分布。H6 的多帧是喂给解析器的合并输入。默认帧布局未列序号或校验字段，`droppedPackets` 是被拒的候选数，不能代表空口丢包总量。
- **数值和长会话**　[Models.kt L46–47](../../core/src/main/kotlin/com/imu/pullup/core/Models.kt#L46) 校验三轴长度与有限性，[Detectors.kt L16–18](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L16) 的有效时长与行程下限保护默认配置下的速度分母。[Detectors.kt L33–46](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L33)、[Detectors.kt L103–117](../../core/src/main/kotlin/com/imu/pullup/core/Detectors.kt#L103) 按时间清理，[RepEngine.kt L35–40](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L35)、[RepEngine.kt L133–136](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L133) 限制参考列表。按正常单调时钟，静止流 360000 帧 IMU 和 90000 帧视觉共输出 0 个事件，末态两流活跃。未见随会话时长持续积累的默认路径。这个检查没有测峰值堆占用。[RepEngine.kt L5–12](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L5) 要求单线程串行输入，定时器也须串行。L1 另涉及同步重入。

## 待实测 · 与已确认行为分开

| 风险与位置 | 需要采集的反例 | 最小处置 |
|---|---|---|
| 中 · 设备输出模式 [WitParser.kt L6–9](../../core/src/main/kotlin/com/imu/pullup/core/WitParser.kt#L6)、[WitParser.kt L32–35](../../core/src/main/kotlin/com/imu/pullup/core/WitParser.kt#L32) | 协议第 350–355 行规定 `0x96=1` 时同样的 `55 61` 表示位移、速度、角度。若曾切换模式，第三个字为 2048 时按默认公式解成 1 g，实机当前模式未知。 | 连接时核对默认输出模式，异常则提示并停止使用该流。两种模式各留原始包，不写闪存。 |
| 中 · 上杠准备与体型 [Config.kt L20–21](../../core/src/main/kotlin/com/imu/pullup/core/Config.kt#L20)、[Config.kt L29–30](../../core/src/main/kotlin/com/imu/pullup/core/Config.kt#L29)、[Vision.kt L46–48](../../core/src/main/kotlin/com/imu/pullup/core/Vision.kt#L46) | H3 和 H4 证明了投影和起伏机制。真人走向杠、调整腰带及不同身高时是否触及 0.105–1.1 m 接受区间未测。 | 同一机位记录不同身高者的准备动作、完整动作和半程，保留投影肩宽、可见性、肘角与人工起止。核对就绪门槛和尺度，暂不重调阈值。 |
| 中 · 实际疲劳解释 [RepEngine.kt L174–176](../../core/src/main/kotlin/com/imu/pullup/core/RepEngine.kt#L174)、[Models.kt L38–44](../../core/src/main/kotlin/com/imu/pullup/core/Models.kt#L38) | 休息后恢复程度、首次慢拉与力竭不能由速度比直接判定。H9 中 0 和 98 都有节奏或幅度解释。 | 给正常组、刻意慢拉、顶端停顿和力竭组同步标注主动向心阶段。短组标为参考不足，保留 `estimatedRepsLeft=null`。 |

## 复核方法

主对照固定动作，分别改变分包、时间戳或回调顺序、投影尺度。主指标为计数、来源、告警和疲劳输出。**事后分析**包括慢下降与偏移组合、停顿、重装、标定质量、边界输入及回放时钟。所有实验为确定性合成对照或单次边界检查。没有更改数据划分、原测试或评价口径。

<details>
<summary>展开本次使用的缓存编译命令和关键反例。可在项目根目录用 zsh 复核，无需 Gradle。</summary>

在临时目录启动 JUnit Platform，避免 [InputTest.kt L58–61](../../core/src/test/kotlin/com/imu/pullup/core/InputTest.kt#L58) 的相对路径在项目内写出 CSV。以下复核入口运行原测试及 H1 的慢下降、H2、H5、H7、H9 和 M1 的代表性输入。其余探针的参数和输出列在对应条目中。

```zsh
set -eu
D=$(mktemp -d /private/tmp/core-audit.XXXXXXXX)
J="/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java"
R=~/.gradle/caches/modules-2/files-2.1
K=$R/org.jetbrains.kotlin
C=$(printf '%s:' $K/{kotlin-compiler-embeddable,kotlin-stdlib,kotlin-script-runtime,kotlin-daemon-embeddable}/2.5.0/*/*.jar $K/kotlin-reflect/2.4.21/*/*.jar $R/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.10.2/*/*.jar $R/org.jetbrains/annotations/13.0/*/*.jar)
L=$(printf '%s:' $K/{kotlin-stdlib,kotlin-test,kotlin-test-junit5}/2.5.0/*/*.jar $R/org.junit*/*/*/*/*.jar $R/org.opentest4j/*/*/*/*.jar $R/org.apiguardian/*/*/*/*.jar)
awk '/^```kotlin$/{code=1;next} /^```$/{code=0} code' docs/reports/core-review.md > "$D/Audit.kt"
"$J" -Djava.io.tmpdir="$D" -cp "$C" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 17 -classpath "$L" -d "$D/classes" \
    core/src/{main,test}/kotlin/com/imu/pullup/core/*.kt "$D/Audit.kt"
(cd "$D" && "$J" -Djava.io.tmpdir="$D" -cp "$L$D/classes" com.imu.pullup.core.AuditKt)
```

```kotlin
package com.imu.pullup.core
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.launcher.core.*
import org.junit.platform.launcher.listeners.SummaryGeneratingListener
import kotlin.math.*

private val cfg = Config(outputHz = 100.0)
private fun show(name: String, rows: List<Tick>, mode: String = "both") {
    val e = runSet(rows, cfg, { mode != "vision" }, { mode != "imu" })
    val r = e.filterIsInstance<RepCompleted>()
    val a = e.filterIsInstance<Alert>()
    val f = e.filterIsInstance<FatigueUpdate>().lastOrNull()
    println("CHECK $name n=${r.size} ${r.map { it.index to it.metrics.source }} " +
        "alerts=${a.map { it.type }} last=$f")
}

private fun slow(down: Int, offsetMs: Int): List<Tick> {
    return (0 until 380 + down + 140).map { j ->
        val t = j * 10_000_000L
        val u = when (j) {
            in 260 until 380 -> (j - 260 + .5) / 120
            in 380 until 380 + down -> 1 - (j - 380 + .5) / down
            else -> 0.0
        }
        val h = .4 * u.pow(3) * (10 - 15*u + 6*u*u)
        val d = if (j < 380) 1.2 else down / 100.0
        val a = .4 * 60 * u * (1-u) * (1-2*u) / (d*d)
        val s = ImuSample(t, floatArrayOf(0f,0f,(1+a/9.80665).toFloat()), FloatArray(3), FloatArray(3))
        val v = if (j % 4 != 0) null else VisionFeatures(t + offsetMs * 1_000_000L,
            h > .348, (.65-h/.4).toFloat(), (178-240*h).toFloat(), 1f, 1f, .98f)
        Tick(s, v, if (j < 260) 0 else 1)
    }
}

fun main() {
    val tests = listOf(EngineTest::class.java, InputTest::class.java, WitParserTest::class.java)
    val l = SummaryGeneratingListener()
    val req = LauncherDiscoveryRequestBuilder.request().selectors(tests.map { selectClass(it) }).build()
    LauncherFactory.create().execute(req, l)
    with(l.summary) {
        println("SUITE found=$testsFoundCount passed=$testsSucceededCount failed=$testsFailedCount " +
            "skipped=$testsSkippedCount aborted=$testsAbortedCount")
        check(testsFoundCount == testsSucceededCount && testsFoundCount > 0)
    }
    for (d in listOf(120, 400, 420)) for (o in listOf(0, -50, -100, -150))
        show("down=$d offset=$o", slow(d, o))
    val p = Plan()
    val h = Plan(fault = AlertType.SHORT_ROM)
    for (gap in listOf(4.4, 4.8, 5.0, 6.5, 7.5))
        show("gap=$gap", synth(listOf(p,p), hz=100, pause=gap))
    show("half", synth(listOf(p,p,p,h), hz=100))
    show("badBase", synth(listOf(h,h,p,h), hz=100))
    show("spike", synth(List(4){p}, hz=100).mapIndexed { j, r ->
        if (j != 1200) r else r.copy(imu=r.imu.copy(gyroDps=floatArrayOf(80f,0f,0f)))
    })
    val a = packet(0,0,2048)
    val b = packet(0,0,2048,-16384,8192,16384,-8192,16384,-32768)
    val prefix = a.sliceArray(a.indices.filter { it != 2 })
    for (cut in listOf(0,1,10,20)) {
        val w = WitParser(cfg)
        val rows = w.feed(prefix + b.copyOf(cut),10_000_000) +
            w.feed(b.copyOfRange(cut,20),20_000_000) + w.feed(a,30_000_000)
        w.finish()
        println("CHECK cut=$cut firstZ=${rows.first().accG[2]} ${w.stats}")
    }
}
```

</details>

## 交付清单

- **已验证**　用 `textutil` 核对两份文档，用 `nl -ba` 检查 [主源码](../../core/src/main/kotlin/com/imu/pullup/core/)和[测试](../../core/src/test/kotlin/com/imu/pullup/core/)。缓存 Kotlin 2.5.0 编译 JVM 17 字节码，JUnit Platform 的 EngineTest 11/11、InputTest 5/5、WitParserTest 6/6，共发现 22，成功 22，失败、跳过、中止均为 0。原 `cleanMatrix` 三种来源各 108 组，计数误差为 0 的各 108 组，各自误报 0/648。独立反例见上。审查前后 `shasum core/src/{main,test}/kotlin/com/imu/pullup/core/*.kt | shasum` 均为 `4d02a9d514a89d5266c34bc1576789b7e05a708a`。唯一项目内交付为 `docs/reports/core-review.md`。
- **推测与待验证**　实机模式、体型与机位对误差的影响、疲劳分数与真实力竭的关系仍需实测。修复建议均未实施。需要采集者提供逐轴转动、带手机接收时间的原始 BLE 包、关键点及回调到达时间、定时器事件、同步视频和动作标注。优先覆盖只能完成 1–2 次的短组、慢降与中停、借力和力竭。审查本身无需新增依赖或清单权限。
- **未检查**　没有真人记录、传感器及 Android 实机验证，未检查 `:app` 的坐标转换、线程调度或录制停止策略。未运行 Gradle，Android 与 Gradle 构建未编译验证。没有修改源码或测试，也没有读取集成或验证笔记。
