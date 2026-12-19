# 双球拍 WT9011DCL-BT50 与手机视频录制链路评审

**先保留每次蓝牙回调的原始时间和字节，给每段录像建立逐帧时间表，开头和结尾各录一组可见的共同敲击。** 建议正式采集维持双路 100 Hz、请求 42 Hz 带宽和本机 30 fps 视频。磁场先做独立低频试录，主流质量达标再合并。以上为设计建议，效果 **unverified**。

最影响挥拍分析的是积分时间。乒乓球实录中有一对相邻样本，按 CSV 时间积分得到 **105.21°**，板载姿态只变了 **3.90°**。同一会话两路全程记录率达 **99.1357、99.1550 Hz**。现有文件无法给出无线丢包率。当前源码也已经请求高连接优先级，实际生效情况 **unverified**。

**证据约定**　本文以当前文件为准。实录属于两次观察，固件行为以文档明示的范围为限。标有 **unverified** 的段落、表格和步骤整体为待验证设计或解释，包括其参数、预期收益和风险。文档明示的命令未上机执行。复核命令在文末，CSV 行号含表头。评审期间相机与会话源码有更新。行号对应复核时 `shasum -a 256` 的文件摘要前缀，BLE 为 `75f7dc5a433a`，SC 为 `e785a731c276`，相机为 `9dc4f5086a66`，解析器为 `96c47f25f4c9`。

- A 为 [自由录制](../../data/sessions/20261219_174504/meta.json)，B 为 [乒乓球](../../data/sessions/20261219_180943/meta.json)。s1、s2 分别对应目录中的 `imu.csv`、`imu_s2.csv`。A 目录缺 `events.csv`，B 有 [events.csv](../../data/sessions/20261219_180943/events.csv)。事件文件按需创建，缺文件不能当作零次敲击（`store/SessionHandle.kt` 43–45、85–92）。
- 产、协分别指 [IMU产品介绍.docx](../../IMU产品介绍.docx)、[蓝牙5.0协议.docx](../../蓝牙5.0协议.docx) 中 `word/document.xml` 的非空段落号，含表格。编号规则见文末。[SDK.txt](../../SDK.txt) 第 1 行仅含网址。未联网核对 SDK。`WitBleClient.kt` 69–86 的 UUID 来源与备用服务在本机是否适用均为 **unverified**，不据此更换。
- 源码路径基于 [应用目录](../../app/src/main/kotlin/com/imu/pullup) 和 [核心目录](../../core/src/main/kotlin/com/imu/pullup/core)。下文用 BLE 指 [WitBleClient.kt](../../app/src/main/kotlin/com/imu/pullup/ble/WitBleClient.kt)，SC 指 [SessionController.kt](../../app/src/main/kotlin/com/imu/pullup/SessionController.kt)，相机指 [PoseCameraController.kt](../../app/src/main/kotlin/com/imu/pullup/camera/PoseCameraController.kt)，解析器指 [WitParser.kt](../../core/src/main/kotlin/com/imu/pullup/core/WitParser.kt)。

## 1. BLE 传输、缺样证据与采样时刻

### 实录复核

假设：开录时的速率记录只代表短窗口。主指标为各路 `(N−1)×10⁹/(末行纳秒−首行纳秒)`，对照 `configOutputHz` 和 `measuredHz`。间隔取同一路相邻 CSV 行之差。它已经过解析器处理，不能直接代表通知或采样间隔。

| 会话与槽位 | 数据行 | 跨度 s | 全程 Hz | 小于 1 ms 的间隔 | 大于 30 ms | 最大间隔 ms | 最大间隔结束行 |
|---|---:|---:|---:|---:|---:|---:|---:|
| [A s1](../../data/sessions/20261219_174504/imu.csv) | 4360 | 43.896510 | 99.3017 | 529/4359，12.14% | 135 | 145.905261 | 3122 |
| [A s2](../../data/sessions/20261219_174504/imu_s2.csv) | 4368 | 43.946648 | 99.3705 | 716/4367，16.40% | 164 | 212.401094 | 3434 |
| [B s1](../../data/sessions/20261219_180943/imu.csv) | 6928 | 69.873954 | 99.1357 | 1668/6927，24.08% | 338 | 269.284635 | 3910 |
| [B s2](../../data/sessions/20261219_180943/imu_s2.csv) | 6932 | 69.900694 | 99.1550 | 1090/6931，15.73% | 234 | 301.382112 | 882 |

A、B 的 `meta.json` 7–8、16 行均给出配置 100 和 `100Hz bw=3`，主路 `measuredHz` 分别为 102.60707、92.777214。行数与长间隔计数逐项吻合 A 36–45、B 40–49 行。`SessionRun.kt` 119–149 将最大间隔向下取整到毫秒。对照 [任务简报](../codex-brief-signal-review.md) 第 11 行，**“约 7% 丢包”和“约三分之一小于 1 ms”均不能从这两次全程数据复现**。真实采样数、丢失位置、重复数仍 **unverified**。仅凭标称频率与记录率之差也不能改报另一丢包率。

**测速有三层口径。** BLE 100–107、753–795、825–839 在配置后用 2.5 s 窗口算总字节数除以 20 再除时间。`ble/SensorProfile.kt` 10–17 的通过线为目标的 0.8 倍。这个门限只决定是否重试，不能证明实际采样周期。SC 218–224、337–353、621–653、796–815 开录时读取主路解析后的最近完成窗口（跨度至少 1 s，过期返回零），选最近标准档，缺测回退 100。`measuredHz` 存这个窗口值，`configOutputHz` 存选档值。上表另算整段。SC 416–445、628–630、678–684 显示开录只重建主解析器，结束只对主路 `finish()`，副路沿用连接时创建的解析器。换档或跨段沿用旧周期、残帧的风险 **unverified**。

### 哪一层改变了时间

1. **设备文档。** 产 18 明写 50–200 Hz 打包传输。协 3、44–84 却写每次上传最多 20 B，恰好一帧。`55 61` 格式无设备时间、序号或校验字段（解析器 6–13）。文档没有规定一次 Android 回调对应几个样本、几个连接事件。设备内部成批发送、多个紧邻回调和一次回调含多帧需分别观测，实录的边界 **unverified**。
2. **手机入口。** BLE 566–619 两个通知入口都先取 `elapsedRealtimeNanos()` 并复制字节，随后经 Handler、SC 64–68、193–195、429–437 转到同一引擎线程。入口没有保留回调编号或长度。`deliver` 在核对当前 GATT 前已更新存活时间和字节计数，未核对特征，监听器异常被吞掉。旧连接污染、异步重排、队列积压是否发生均 **unverified**。回调之后排队不会直接改写已经取到的入口时间。
3. **解析与写盘。** 解析器 31–69 会缓冲、重同步并检查 pitch。72–93 按本次产出数重排时间，误差过大时以回调时间锚定末帧，否则用 `min(elapsed/count, period+clockGain×error/count)`。近邻回调可压缩间隔，连严格递增的纳秒都排不下时丢掉整批。`Config.kt` 5–11、44 给出增益 0.25、抖动阈值 0.025 s。一次 `feed` 的输出数还会受跨回调拼帧、等待消歧影响。`Models.kt` 3–4、`SessionCsv.kt` 13–16 只留一个 `tNanos`。缺少入口与解析统计，无法反演通知边界。`SessionHandle.kt` 153–165、175–209 还允许写失败后继续计数。以上是代码路径，实录中各路径损失量 **unverified**。

**事后分析，单次内部一致性检查。** 假设：部分长间隔后有集中补到。检查最长间隔及其后短间隔，比较相邻板载 Z-Y-X 姿态的最短转角与 `‖(ω前+ω后)/2‖×Δt`，对照周期取配置的 10 ms。转换及计算在附录，约定依据协 166。

| B s1 行 | CSV 间隔 ms | 板载相对转角 | 按 CSV 积分 | 按 10 ms 积分 |
|---|---:|---:|---:|---:|
| 3909–3910 | 269.284635 | 3.905° | 105.209° | 3.907° |
| 3913–3914 | 0.091849 | 4.080° | 0.037° | 4.075° |

从 B s1 第 3909 行到 4109 行，200 个间隔合计 2009.098 ms。B s2 第 881–1081 行为 2102.090 ms，且第 881–882 行板载姿态不变，无法靠旋转判别缺样。主路这段支持时间压缩与拉长共存。板载角与陀螺同源，长间隔中间运动未知，故“完整补到”和“精确丢了多少帧”均 **unverified**。

### 优先处理传输的顺序（unverified）

- **先观测，后调参。** 每槽每次连接生成 `connectionEpoch`，在回调入口原子分配 `callbackId`，记录 `rxNs, characteristic, nBytes, rawBytes`，保持复制后快速返回。校验连接与特征后再记有效计数。引擎记 `dequeueNs`、队列深度、拒收原因、写错误。每帧存 `firstCallbackId, lastCallbackId, endByteOffset, indexInCallback, count61, sampleIndex`。保留独立的解析完成回调号。按字节归属处理缓冲帧，禁止按相同数值去重。重连分段。保留单线程解码，原始日志异步有界写入，溢出计数并语音告警。
- **先测优先级。** BLE 648–683 已调用 `requestConnectionPriority(CONNECTION_PRIORITY_HIGH)`，忽略返回值。两份 meta 没有应用版本与协商结果。把每路请求、返回、错误和可取得的实际连接参数落盘。用同机、同摆位、同档位、同录像交替测默认与高优先级，比较入口间隔尾部、有效主帧率和敲击残差。请求成功不作为协商间隔的证据。再分别切换单路与双路、录像开与关，区分共享调度与编码负载。射频干扰、重传、固件缓存、系统派发延迟都属待测假设，精确归因还需设备计数或链路跟踪。
- **MTU 和 PHY 后测。** BLE 119–121、575–582、671–681 已请求 MTU 185，未保存回调中的协商值和状态。记录超时及实际值，先看负载长度直方图。协 3 的单帧 20 B 没有要求提高 MTU。只有验证更大有效载荷后再测收益。当前 BLE 全文无 PHY 请求，先记录可用和实际收发 PHY，再在两端支持时单独试 2M，失败保持原链路。设备支持、功耗、双路公平性和延迟改善均 **unverified**。BLE 689–729 已按能力选通知或指示并等 CCCD 成功，保留此流程并记录实际模式。

### 离线分配样本时间（unverified，保留原始列）

1. 每槽、每连接、每档位独立处理。按回调序与字节偏移组帧。对在回调 `b` 内收齐最后一个字节的每个主帧，取该回调入口 `R_b` 作为完成时间上界。`0x71` 不占主帧序号。若解析器等到后一次调用才确认，仍用原帧末字节所在回调。
2. 设本批有 `m` 个主帧，末帧全段接收序号 `n_b`，批内 `j=0…m−1`。先用已核实的输出周期 `T`，无读回时以配置周期作先验并标注。单批暂定 `u_j=R_b−(m−1−j)T`。这是假设连续采样和末帧零延迟的最晚排法，不能当绝对真时。连续多个单帧回调同样进入下一步。
3. 在无断连、无已知丢弃的连续段，检查 `R_b−n_b T` 随序号的下沿。用相隔较远的低延迟窗口的斜率中位数微调 `T`，短段保留先验。固定周期后，取 `a=min_b(R_b−n_b T)`，输出 `t̂_j=a+(n_b−m+1+j)T`。同时给出 `R_b−t̂_last`。这在连续段内保证单调且不晚于完整接收。先隔离乱序或异常早的回调，避免单点拖动全段。固定传输延迟留给敲击估计。
4. 遇长间隔先向后看。残差回到原下沿且计数追回时保留原网格。持续台阶、重连、已知丢弃或约束冲突时断段，输出 `gapUnknown, segmentId, confidence`。不按一次长间隔填零或推定丢帧数，不跨段积分。旧 CSV 只做原时间与局部名义网格的敏感性对照，缺失的回调号保留为空。

## 2. 九轴数据、寄存器与带宽

### 文档能确认什么

**默认主流。** 协 3–24、44–84、166、346–351 和解析器 45–60、105–107 一致。`55 61` 共 20 B，后接九个小端有符号短整数，依次为加速度 XYZ、角速度 XYZ、Roll/Pitch/Yaw。各组分别乘 `16 g / 32768`、`2000 °/s / 32768`、`180° / 32768`。后面三列是板载解算角。磁场 XYZ、四元数、温度均不在默认包。产 6–15、31–32、53–54、117–122 列出硬件、板载融合和惯性器件 1 kHz 采样，CSV 里的惯性数据是模块输出值，能否取得滤波前的 ADC 数据 **unverified**。

**防止同头误解码。** 协 44 有“位移”混写，166 的 WY/WZ 公式复用了 WX 字节。按逐轴字段表和 346–351、534–536 的模式定义核对。`FF AA 96 AGPVSEL 00` 中 `0x00` 为默认，`0x01` 把前两组换成位移、速度，包头仍为 `55 61`。`0x02` 在协 373–374 标为保留。文档未提供把磁场追加到默认包的位掩码。建议开录前核实 `0x96`，无法确认时做已知重力和转动检查并标注，自动读回及判别可靠性 **unverified**。

**单次读。** 协 167–200、241–243 定义 `FF AA 27 XX 00`。一次响应为 `55 71 + 起始地址低高字节 + 8 个连续寄存器的 16 B`，总计 20 B。应按起始地址分流。以下命令均为文档列出的读取示例，读回时刻、内部刷新率、同步锁存及本机持续轮询能力均 **unverified**。

| 读取 | 文档与歧义 | 采集取舍（unverified） |
|---|---|---|
| 磁场 `FF AA 27 3A 00` | 协 200–211、479–499，前三个字为 HX/HY/HZ。示例直接按整数给出 mG，产 66–74 列 ±2 Gauss、0.0667 mGauss/LSB。器件分辨率与回传单位关系 **unverified** | 首选附加通道。存有符号原码、整个应答与换算版本，核对参考值后再定标。不能默认它未经固件校正 |
| 四元数 `FF AA 27 51 00` | 协 212–222、516–527 列 Q0…Q3 各除以 32768。小图用 Qx 等标记，校验式提到 `0x59`，与 `0x71` 布局不一致 | 静止和慢转时抽查模长、分量顺序、旋转方向和欧拉重建结果。标量位置、附加校验 **unverified**。不额外消费校验字节，不默认连续轮询 |
| 温度 `FF AA 27 40 00` | 协 223–230、497–499，首字除以 100 得 ℃。产 39–41、61–63 列温漂 | 开始和结束静置时各取一次，和陀螺偏置一起存。跨温度重复静置后再估温漂，单段不拟合 |
| 电量 `FF AA 27 64 00`、版本 `FF AA 27 2E 00` | 协 177–180、231–240、276–285、440–445 | 配置阶段各读一次，记录原码与解码结果，便于区分固件及排查掉线 |

**一读多用。** 按协 181、479–499 推算，从 `0x3A` 连读八个字，第七个字落在 `0x40`。协 211 的磁场示例后续字节全零。温度值有效、与单独读温度一致、与磁场同一时刻均 **unverified**。先与单读交叉核验，末字原样保留。协 449–460 的日期时间寄存器也没有与某一主帧绑定的说明。

### 配置与校准边界

| 事项 | 文件明示 | 边界与处理（unverified） |
|---|---|---|
| 写入流程 | 协 240、246–249 给出解锁 `FF AA 69 88 B5`、10 s 内修改、保存 `FF AA 00 00 00` | BLE 765–839、854–873 首轮不保存，低速才重试保存。固定延时推进，写返回值未检查，`persisted=true` 只说明走到该分支。保存成功、断电保持须另证 |
| 加速度、陀螺 | 协 243–245 给出加速度校准 `FF AA 01 01 00`。协 370–372、382–407 仅列校准与各轴偏置寄存器，其中 `0x08…0x0A` 为陀螺偏置 | 加速度校准姿势、时长、完成标志、独立陀螺校准命令与偏置写入比例均 **unverified**。不猜命令，不把加速度校准当陀螺校准 |
| 磁场 | 产 15、96–106 要求在使用环境校准、远离干扰源，硬磁物至少 20 cm。协 249 给出解锁、等 200 ms、`FF AA 01 07 00`、绕三个轴各转三圈、再解锁、等 200 ms、`FF AA 01 00 00`、保存 | 单独完成并记录结果。校准后仍需检查球桌附近的环境变化，校准质量 **unverified** |
| 算法、安装 | 协 253–265 给出 `FF AA 24 AXIS6 00`，`0x00` 九轴磁航向，`0x01` 六轴积分相对航向。Z 归零要求先切六轴，角度参考需保存。`0x23` 为安装方向，垂直安装要求 Y 箭头朝上 | 两份 meta 均未列实际模式。板载角统一标“模式未知”直至核验。安装选项不能代替传感器到拍面旋转标定 |
| 回传率、低通带宽 | 协 250–252 的 `0x03` 速率码 `0x06 / 0x09 / 0x0B` 分别对应 10/100/200 Hz。协 266–275 的 `0x1F` 低四位 `0x00…0x06` 顺序对应 256/188/98/42/20/10/5 Hz，默认 `0x04`。`ble/SensorProfile.kt` 19–29 请求 100/42 或 200/98 | 此处带宽是传感器滤波设置。实际频响、相位延迟、抗混叠效果与写入是否生效 **unverified**。先维持 100/42，未经读回只写“请求” |

### 额外流量与接入条件

按协 3、167–181 和两份 meta 的配置计算应用载荷，未含协议开销和重试。主流每路 `20×100=2000 B/s`，双路 `4000 B/s`。改 200 Hz 则双路 `8000 B/s`。任一单读每次下行 5 B、上行 20 B。双路各轮询 `f` 次每秒增加 `50f B/s`。**不据此推断主流会掉多少 Hz**，并发能力 **unverified**。

| 建议试验档位（unverified） | 单路写入 / 回传 | 双路合计新增 |
|---|---:|---:|
| 磁场每路 5 Hz，稳定后单独试 10 Hz | 25 / 100 或 50 / 200 B/s | 250 或 500 B/s |
| 四元数仅诊断时每路 1 Hz | 5 / 20 B/s | 50 B/s |
| 温度每路首尾各一次 | 10 / 40 B 每段 | 100 B 每段 |
| 任一通道每路 100 Hz 的成本对照 | 500 / 2000 B/s | 5000 B/s |

**先分流再轮询（unverified）。** 解析器 45–69 只接收 `0x61`，会在 `0x71` 载荷里继续搜帧头。BLE 609–616、753–757 会把每个完整应答也算进速率。先按帧边界完整消费两类包，分别记主帧、应答、无效字节与尾部残留。按 [AGENTS.md](../../AGENTS.md) 32–39 保留现有低速重设流程，测速期间暂停旁路读取。每路串行写，最多一个未决读，记录发送、返回码、写完成或无响应模式、匹配地址、到达时间、超时和迟到应答。写入受理、读回一致、断电保持分别记录。双路错开读。主流退化时停附加读，保留主流与失败日志。

## 3. 球拍姿态融合与课程评估

**事后分析，B 的量程与静止段。** 主路 `imu.csv` 第 3361 行 gx 为 −1934.4482 °/s，绝对值达量程 96.72%。第 4819 行 az 为 13.998535 g，达 87.49%（产 26–32、48–54）。`tools/offline/imu_events.py` 10–12、74–77、103–118 将矢量模长与 15.9 g、1990 °/s 比较。在整条 B s1 上直接套用这两个阈值，模长分别有 8、3 行触线，按单轴检查均为 0 行。这是逐行复算，非脚本输出的敲击数。`SessionRun.kt` 128–145 存的是单轴峰值。**应分别报告模长、单轴近量程和连续顶格原码**。采样间真实峰值、硬件削顶均 **unverified**。

取首尾各 2 s（窗口长度参照 `Config.kt` 7），陀螺矢量 RMS 单位为 °/s。B s1 第 2–191 行为 0.1368，末段 6729–6929 行为 186.6495。B s2 第 2–192 行为 0.1143，末段 6738–6933 行为 144.7051。起始陀螺均值分别为 `(0.0598, −0.0578, −0.0777)`、`(−0.0173, 0.0211, −0.0799)` °/s。真实静止及零偏 **unverified**。建议用开头估计候选偏置，下次补录静止尾段作为回位基准。

### 可复现的离线对照（unverified，待做）

假设：快速挥拍时抑制非重力加速度校正，磁干扰时停用航向校正，能降低回到已知姿势时的方向误差。**主指标**取独立定位夹具约束下的末端拍面法向夹角，另报拍柄指向误差以观察航向。**基线**为同段板载欧拉角重建姿态、纯陀螺积分。固定同一有效时间段、安装外参、初始朝向、参考标定与筛选规则。若只有自由手持回位，只报重复性和方法间差异。产 96–106 的条件精度不能当本次参考真值。

1. 每只拍独立确认坐标。协 166 给出东北天、模块轴向和 Z-Y-X 顺序，B 两路第 2 行 pitch 为 83.71582°、85.05615°，接近协议提醒的欧拉角耦合区域。以已知转轴验证正负、旋转方向和拍面法向，用旋转矩阵或单位四元数比较。避免直接相减 yaw 或把两只拍的姿态平均。
2. 在低角速、加速度模长接近 1 g、方向稳定且无缺口的静段估计 `b_g=mean(ω)` 与逐轴方差。重力定初始倾斜，已知拍柄方向给初始航向。无航向参考时仅比较相对变化。单姿势不要把重力一起当加速度零偏减掉。多方向静置另估加速度偏置与尺度。
3. 选 Mahony 型互补滤波作为可解释实现。按重建时间差将去偏角速度转 rad/s。取实测与预测单位重力方向的叉积为创新 `e_a`，磁场水平投影的航向创新为 `e_m`。校正角速 `ω_c=ω−b_g+k_a w_a e_a+k_m w_m e_m`，以旋转增量更新并归一化四元数。先用已知转动验符号。静止且置信高时才慢调偏置。冲击、强向心加速度、大方向残差或近量程时降低 `w_a`，断段重初始化。
4. 磁场离线做偏置与椭球校正，保留校正前后值，先检查固件是否已校正。以场地干净区的模长、倾角及预测方向残差建立分布，移近桌架并返回原位做对照。异常、陈旧、读延迟大时令 `w_m=0`，恢复稳定后渐入。仅在新应答处做校正，未证实锁存时刻时以收发中点为候选时间并存往返时长，标注寄存器值可能早于请求。避免把旧磁场反复当新观测。钢架是否造成干扰、磁校正是否改善该场地的航向均 **unverified**。
5. 消融逐项加去偏、重力门控、磁校正、磁门控。另固定算法比较原 CSV 时差和重建时差。报告分场景中位数、尾部误差、有效覆盖、静置漂移率、回位误差和异常段，保留退化结果。用已核验的可见接触区间独立评价击球检测的精确率、召回率和时间残差。单目未标定画面只检验可见事件和投影方向。演示可同步播放视频、拍面法向、角速度、磁异常与时间置信度，呼应 [评分准则](../../人体运动感知技术期末考查方案及评分准则.md) 9、13–20。

## 4. 视频 PTS、两只拍的敲击与漂移

### 现有时间锚点

**分开记录手机时钟、曝光时间与视频 PTS。** SC 637–669 先开始记录 IMU，再投递录像请求。相机 648–689 在主线程收到 `VideoRecordEvent.Start` 才取时，SC 280–286 将它记作 `videoStartNanos`。它能作为搜索起点，首个编码帧的曝光时刻 **unverified**。相机 436–441、466–490、517–531 会读 `SENSOR_INFO_TIMESTAMP_SOURCE`，但相机元数据没有输出该值。相机 297–310 可关闭图像分析或只保留最新帧。A、B 的 meta 12–13 行均关闭实时姿态，分别在 34、36 行记录零行姿态，不能用分析帧代替编码帧。

B 的 meta 19、58–62 行记录 60 fps 请求回退与平均 30.0 fps。相机 323–335、722–726 已关闭 CameraX 高速路径。相机 695–711 和 SC 254–264 保存总帧数、时长及平均帧率。**事后分析**读取 MP4 视频轨时间表并用本机 OpenCV 逐帧复核。两文件均为单视频轨，`mdhd` 时基为每秒 90000 刻度，`stbl` 有 `stts`、无 `ctts`，轨道无 `edts`。对这两份文件按 `stts` 累加从零起算，与逐帧读取的下表结果一致。

| 视频与 meta 行号 | 帧数 | 相邻 PTS 范围 ms | `帧序号/30` 相对实际 PTS 最大绝对偏差 ms | 最大偏差所在帧，零起算 |
|---|---:|---:|---:|---:|
| [A](../../data/sessions/20261219_174504/video.mp4)，54–58 | 1315 | 23.300–43.322 | 29.200 | 1314 |
| [B](../../data/sessions/20261219_180943/video.mp4)，58–62 | 2092 | 24.989–41.644 | 56.422 | 2091 |

`tools/offline/offline_pose.py` 53–68 已逐帧取显示位置、减首帧并检查递增。`tools/offline/align_eval.py` 124–147 只加锚点及固定偏移并找肘角峰。输出 PTS 表可与姿态推理解耦。上表是固定帧率近似误差，手机和 IMU 的真实时钟漂移 **unverified**。

**录音需区分版本。** A、B 的 MP4 均无音轨。当前 `app/src/main/AndroidManifest.xml` 14–15 已声明可选录音权限，相机 648–667 在已有权限时启用音频，709–711 和 SC 268–274 写旋转与音轨状态。第 71 行旧注释仍写无声。启用音频抛错时当前分支直接报告失败，未见同处无声重试。建议在未产出有效文件时回退无声录像并记录原因。后续若有音轨，用音频自身 PTS 定位敲击瞬态，保留音视频起点差、声源距离、传播和处理延迟的不确定度，用可见接触交叉检查。新路径及精度 **unverified**。

### 敲击能证明什么

[SessionRun.kt](../../app/src/main/kotlin/com/imu/pullup/task/SessionRun.kt) 43–48、69–76、151–179 按槽取 `‖aᵢ−aᵢ₋₁‖≥2.5 g` 的首次越阈，间隔至少 150 ms。这里的 `jerk` 没有除以时间，单位是 g。事件记录样本的解析时间，既无局部峰值定位也无同步动作标签。B 的 `events.csv` 2–26 行，复算 s1 的 13 次、s2 的 12 次与文件逐路逐项时间一致。第 8、9 行跨槽时间倒序，须分槽排序并保留原行号。

**事后分析。** 采用 `tools/offline/imu_pairs.py` 33–50 的 120 ms 搜索窗对 B 已记录的 tap 做交叉检查，得到以下候选，符号为 s2 减 s1。这里只用于复核，不设为正式判定阈值。

| s1 / s2 事件行 | 解析时间差 ms |
|---|---:|
| 4 / 5 | +23.534856 |
| 7 / 6 | −4.122266 |
| 8 / 9 | −26.726972 |

`imu_pairs.py` 13–30、36–54 重新从 CSV 取局部峰，默认门限 1.2 g、合并窗 0.08 s，遍历窗内所有组合。A 默认得到 2 对，B 默认得到 7 对，范围 −102 到 +118 ms。指定 `--min-jerk 2.5` 仍得到 +21、−24、−28、+118 ms，最后两对复用了同一 s1 峰。这解释了简报范围与事件表的差异。B 视频抽看第 524–528、555、583 帧可见两拍靠近或投影重叠，确切接触帧 **unverified**。这些候选集中在同一短段，文件未标明首尾各组，不能据此推算全程漂移。

### 同步算法（unverified）

1. 以 MP4 **显示顺序**保存 `frameIndex, ptsTicks, timeBase, ptsNs, ptsRelNs`。保留原始首 PTS、异常和缺帧标志，检查重排与编辑表。记录录像请求、Start、首个相机采集时间、该回调的手机时间、可核实对应的首个已编码视频帧手机时间、结束与 Finalize。保存相机时间源原值、帧号、曝光时长、读出时间和映射依据。只有时间源已确认可比且采集帧与编码帧匹配时，才填 `firstVideoFrameElapsedNs`。否则留空并写原因，不能填入 Start 或分析器入口。
2. 以 `V=videoStartNanos` 粗定位。录像逐帧标记每次接触前后可见帧的 PTS 区间，遮挡或模糊则扩大区间或弃用。取中点 `p_i`，保留半宽。两路各自从事件定位到原样本序号，在重建时间上取同一规则的冲击起点或局部峰 `u_si`。保留触发和峰，拒绝跨缺口、跨重连的差分。按指定敲击节奏、顺序与间隔做可跳过的一对一匹配，禁止复用峰。人工核验录像中两个拍的同一次接触。
3. 每槽分别拟合 `u_si−V = a_s + b_s p_i + ε_si`，全部时间同单位，`p_i` 相对首帧。用跨首尾组配对斜率中位数初始化 `b_s`、剩余截距中位数初始化 `a_s`，再按标注半宽、样本时序质量做稳健拟合。`a_s` 是含链路与起录延迟的有效偏移，`(b_s−1)×10⁶` 是相对速率差 ppm。将 IMU 投到视频时间用 `p=(u−V−a_s)/b_s`。同一敲击的 s2−s1 仅约束相对偏移，不能替代视频锚点。
4. 只有单组时固定 `b_s=1`，只估偏移并标注漂移未知。没有可信公共锚点则仅给粗对齐。重连或时间跳变后另分段。保留中途独立敲击或逐个留出，比较仅 Start、仅偏移、偏移加斜率的留出绝对残差中位数、尾部、落在标注区间的比例及未配对数。若斜率对留出无帮助或不稳定，保留仅偏移模型。避免用同步敲击同时充当击球检测测试集。

## 5. 下一次录制与自包含记录（unverified，建议操作）

**假设：两只拍各装一枚 IMU。** B 的 meta 17–24、32–33 两槽角色同为“球拍柄”，`task/RecordOnlyTask.kt` 87–102 的安装描述是默认文本。哪一路属于哪位持拍者、轴如何对应拍面 **unverified**。若实际装在同一只拍，记录相对安装旋转，共同敲击改为该拍与镜头内清楚可见的固定目标接触。

1. **装拍。** 给槽位、拍和持拍者配对，在镜头里逐只展示并单独轻动确认。记录正反面、握手侧、柄尾位置、轴箭头、固定方式和照片。先在最终安装状态做场地磁校准（第 2 节），再检查干净区与靠近桌架时的读数。无法核实时按六轴离线分析，板载模式仍写未知。
2. **开录。** 固定手机，保证拍面、接触点与两人均在画面内。确认双路稳定、主流测速完成、视频已开始，语音提示。两拍按可复现的拍面朝上、拍柄沿标记线静置至少 2 s，再以另一非平行已知方向静置，轻转已知轴核对符号。以稳定性判定是否延长，起止打标。只在第一段合格静置估初始偏置。
3. **同步与动作。** 镜头能看清两拍靠近和分离时，轻敲三次，节奏短间隔再长间隔，每个间隔明显超过 150 ms。把整组标为开始同步，检查两槽候选与画面，漏记就重做并标组号。正式动作分段标注持拍者、动作、空挥或触球。中途留一组独立敲击供检验。同步段排除出运动标签。三击节奏的现有合成测试见 `app/src/test/kotlin/com/imu/pullup/task/TapDetectorTest.kt` 12–26，实拍检出率 **unverified**。
4. **结束。** 重做相同的可见敲击组，把两拍放回起始标记姿势静置，记录温度、偏置和胶带松动情况，再停录。等待视频结束与写盘核对。语音报告缺路、缺同步、写入失败或文件未就绪。原始段全部保留，问题段另标并补录。

**写盘清单。** `store/StoreFormat.kt` 97–103、127–190 只处理扁平元数据，`SessionCsv.kt` 33–56 严格检查旧表头，`store/SessionStore.kt` 88–107 会打包会话目录内非临时文件。建议保留原 CSV，`meta.json` 用扁平键指向版本化附表。以下字段是设计名，缺测写状态和原因，避免用零表示未知。

| 范围 | 必写信息 |
|---|---|
| 会话 | schema、sessionId、应用构建标识、算法/参数版本、手机与系统、任务、拍与人员匿名编号、左右手、动作标签、环境、墙钟与单调钟配对、开始/结束纳秒、时钟与单位 |
| 各槽 | 稳定设备标识、角色、固件、拍号、位置、轴向照片和旋转矩阵、量程与换算、速率/带宽/内容/算法/安装方向的请求值及读回值、配置命令结果、保存状态、电量、温度 |
| 传输与解析 | 连接分段、断连/重连、优先级、MTU、PHY、通知模式、原始回调表和帧索引、第 1 节各时刻、寄存器请求应答、有效帧率及统计窗、丢弃原因、队列异常、饱和轴、解析器统计与时间重建版本 |
| 视频 | 文件和轨道标识、音轨状态与起点、镜头、分辨率、旋转/镜像/裁剪、内参及标定分辨率、实际防抖状态、目标和实际帧率、时间源、第 4 节时间表、帧数、异常、编码结束状态 |
| 标定与同步 | 静置区间、姿势与偏置方差、磁标定及质量、同步组和动作区间、事件所属槽/序号/阈值/原时间、接触帧区间、配对与排除原因、每段拟合参数及留出误差 |
| 完整性 | 各文件名、格式与单位、预期和实际行数、首尾时间、字节数、校验摘要、写错误和关闭状态、视频校验、导出就绪标志 |

## 6. 按优先级拆分应用改动（unverified，未实施）

| 顺序与归属 | 小改动和依据 | 预期收益 | 风险与验收 |
|---|---|---|---|
| P0① `:app` | BLE 588–619 旁路记原始回调、连接代次、队列与错误。SC 416–445、628–630、678–684 对每槽开段、收尾和统计 | 可追踪每个字节到样本 | 日志可能增加负载。回放分片、粘包、迟到回调、换档、重连，核对字节守恒、无串槽，队列溢出可见 |
| P0② `:app` | 相机 679–711、SC 254–286、632–634、694–696 让 Start、Finalize、异步统计都携带文件与会话 ID。保存时间源和 PTS。写完再校验、导出 | 避免迟到回调把上段结果记给 `lastHandle` 指向的新段，定位视频锚点 | 回调乱序、收尾延迟。模拟快速连录、录像失败、存储失败，逐目录核对帧数、`errorCount`、实际行数。现有串写是否发生 **unverified** |
| P0③ `:core` + `:app` | 核心给解析结果增加独立帧索引、质量统计和分段时间估计，保留 `ImuSample` 与旧 CSV。把 `TapDetector` 纯逻辑和阈值迁入核心及 `Config.kt`，应用写事件、打组标记 | 保持旧回放，重建后按序号重定位敲击 | 错误补时、重复触发。测试一批多帧、多个近邻回调、跨批残帧、乱序、真缺口和重连。B 旧口径须复现 13/12 个时间戳 |
| P1④ `:app` | BLE 575–582、662–683、765–873 记录连接参数、写返回与完成状态，串行化配置，区分请求、读回与保存。优先级做可切换对照 | 区分未生效和链路拥堵 | 设备超时、双路争用。注入拒写和迟到响应，保留原低速重试与权限降级。单因素实机对照后再决定 MTU、PHY |
| P1⑤ `:core` + `:app` | 核心按 `0x61/0x71` 分流和解码，应用在测速后先试温度与版本，再限速读磁场 | 获取磁干扰证据且保护测速口径 | 应答挤占主流或误解码。用协 211 示例、夹带帧头的载荷、分片与超时回放，验证主流计数不变。再与零轮询实录对照 |
| P2⑥ 离线优先 | 先离线验证敲击对齐、姿态滤波与消融。需实时复用时将纯数学部分放 `:core`，相机、GATT、存储、语音留 `:app` | 可解释演示和可复核比较 | 过拟合、同源评价。用独立回位参照和留出事件验收，未改善则保留基线 |

**实机对照计划（unverified）。** 假设：高优先级能减小入口延迟波动，低频磁读不会损害主流。以每槽有效 `0x61` 帧率和回调间隔的高分位数为主指标，同时报告两槽较差值、长间隔数、队列延迟、重连、写失败和留出同步残差。基线为同设备、同距离、相同动作脚本、双路 100 Hz、同一 30 fps 录像且无额外轮询。优先级实验只改优先级，轮询实验固定优先级，重复交替采集。任何主流退化先查日志并回退附加读。两次历史会话任务不同，不构成该实验的对照组。

## 复核命令

在项目根目录运行。下列命令只读源文件，文档编号从首个非空段落开始。此次按要求用 `python3 -I` 将两份非空段落分别提取到 `/private/tmp/claude-501/s/206816919832/scratchpad/codex_docx/` 的同名 `.docx.txt`，用 `nl -ba` 定位，以下复核不会重写文件。

<details>
<summary>文档编号、敲击脚本与实录复算</summary>

```bash
python3 -I - <<'PY'
from pathlib import Path
from zipfile import ZipFile
from xml.etree import ElementTree as E
d = Path('/private/tmp/claude-501/s/206816919832/scratchpad/codex_docx')
w = '{http://schemas.openxmlformats.org/wordprocessingml/2006/main}'
for f in ['IMU产品介绍.docx','蓝牙5.0协议.docx']:
    with ZipFile(f) as z:
        xml = E.fromstring(z.read('word/document.xml'))
    lines = [''.join(t.text or '' for t in p.iter(w+'t')).strip() for p in xml.iter(w+'p')]
    lines = [x for x in lines if x]
    path = d/(f+'.txt')
    if path.exists():
        assert lines==path.read_text().splitlines()
    print(f,len(lines),lines[0])
PY
PYTHON=tools/pose_server/.venv/bin/python
for d in data/sessions/20261219_174504 data/sessions/20261219_180943
do
    "$PYTHON" -I -B tools/offline/imu_pairs.py "$d"
done
"$PYTHON" -I -B tools/offline/imu_pairs.py data/sessions/20261219_180943 --min-jerk 2.5
"$PYTHON" -I -B - <<'PY'
from pathlib import Path
import csv, json, math as m, statistics as st, cv2
def read(f):
    with f.open() as h:
        return list(csv.DictReader(h))
def q(r):
    x,y,z = [m.radians(float(r[c]))/2 for c in ('rollDeg','pitchDeg','yawDeg')]
    c,s = m.cos,m.sin
    return (c(z)*c(y)*c(x)+s(z)*s(y)*s(x), c(z)*c(y)*s(x)-s(z)*s(y)*c(x),
            c(z)*s(y)*c(x)+s(z)*c(y)*s(x), s(z)*c(y)*c(x)-c(z)*s(y)*s(x))
for sid in ('20261219_174504','20261219_180943'):
    d = Path('data/sessions')/sid
    meta = json.loads((d/'meta.json').read_text())
    hz = float(meta['configOutputHz'])
    e = read(d/'events.csv') if (d/'events.csv').exists() else []
    print(sid, meta['measuredHz'], hz, len(e))
    def taps(slot):
        return [(i,int(r['tNanos'])) for i,r in enumerate(e,2)
                if r['type']=='tap' and r['detail'].split()[0]==slot]
    print([(i,j,(y-x)/1e6) for i,x in taps('s1') for j,y in taps('s2') if abs(y-x)<120000000])
    for name,p,slot in [('imu.csv','','s1'),('imu_s2.csv','s2_','s2')]:
        rows = read(d/name)
        t = [int(r['tNanos']) for r in rows]
        dt = [y-x for x,y in zip(t,t[1:])]
        n,fast,gaps = len(dt),sum(x<1e6 for x in dt),sum(x>30e6 for x in dt)
        assert min(dt)>0 and all(r['type']=='imu' for r in rows)
        assert [len(t),gaps,max(dt)//10**6]==[int(meta[p+'imu'+x]) for x in ('Rows','GapsOver30ms','MaxGapMs')]
        b = dt.index(max(dt))
        print(name,len(t),sum(dt)/1e9,n*1e9/sum(dt),fast,n,fast*100/n,gaps,max(dt)/1e6,b+3)
        print('200 intervals from gap (ms)',(t[b+200]-t[b])/1e6)
        def vec(cols):
            return [tuple(float(r[c]) for c in cols) for r in rows]
        a,w = vec(('axG','ayG','azG')),vec(('gxDps','gyDps','gzDps'))
        for data,full,flag in [(a,16,15.9),(w,2000,1990)]:
            peak,line = max((max(map(abs,r)),i) for i,r in enumerate(data,2))
            print('peak,line,%,norm flags,axis flags',peak,line,100*peak/full,
                  sum(m.hypot(*r)>=flag for r in data),sum(max(map(abs,r))>=flag for r in data))
        for ix in ([i for i,x in enumerate(t) if x-t[0]<2e9],[i for i,x in enumerate(t) if t[-1]-x<2e9]):
            print('lines,mean w,RMS',ix[0]+2,ix[-1]+2,[round(st.mean(c),4) for c in zip(*(w[i] for i in ix))],
                  round(m.sqrt(st.mean(m.hypot(*w[i])**2 for i in ix)),4))
        hits = []
        for i in range(1,len(t)):
            if m.dist(a[i],a[i-1])>=2.5 and (not hits or t[i]-hits[-1]>=150000000):
                hits.append(t[i])
        if e:
            assert hits==[x for _,x in taps(slot)]
            print(slot,'matched',len(hits))
        for i in (b,b+4):
            dot = sum(x*y for x,y in zip(q(rows[i]),q(rows[i+1])))
            speed = m.hypot(*[(x+y)/2 for x,y in zip(w[i],w[i+1])])
            print(i+2,i+3,dt[i]/1e6,m.degrees(2*m.acos(min(1,abs(dot)))),speed*dt[i]/1e9,speed/hz)
    cap = cv2.VideoCapture(str(d/'video.mp4'))
    pts = []
    while cap.grab():
        pts.append(cap.get(cv2.CAP_PROP_POS_MSEC))
    cap.release()
    diff = [y-x for x,y in zip(pts,pts[1:])]
    assert min(diff)>0 and len(pts)==int(meta['videoFrames'])
    print('PTS',len(pts),min(diff),max(diff),max((abs(x-pts[0]-i*1000/30),i) for i,x in enumerate(pts)))
for f in (1,5,10,100):
    print('poll Hz,TX,RX,both devices',f,5*f,20*f,2*25*f)
PY
```

</details>

<details>
<summary>独立读取两份 MP4 的视频轨时间表</summary>

```bash
python3 -I - <<'PY'
from pathlib import Path
from struct import unpack_from
from itertools import accumulate
from collections import Counter
def boxes(b):
    i=0
    while i+8<=len(b):
        n,key=unpack_from('>I4s',b,i)
        h=8
        if n==1:
            n=unpack_from('>Q',b,i+8)[0]
            h=16
        if n==0: n=len(b)-i
        assert h<=n<=len(b)-i
        yield key.decode('ascii'),b[i+h:i+n]
        i+=n
for p in map(Path,('data/sessions/20261219_174504/video.mp4','data/sessions/20261219_180943/video.mp4')):
    root=dict(boxes(memoryview(p.read_bytes())))
    moov=list(boxes(root['moov']))
    print(p,[k for k,v in moov])
    for k,v in moov:
        if k!='trak': continue
        tr=dict(boxes(v))
        md=dict(boxes(tr['mdia']))
        if md['hdlr'][8:12]!=b'vide': continue
        st=dict(boxes(dict(boxes(md['minf']))['stbl']))
        print(list(tr),list(st),md['mdhd'][0])
        if 'edts' in tr: print('elst',dict(boxes(tr['edts']))['elst'].hex()[:100])
        scale=unpack_from('>I',md['mdhd'],20 if md['mdhd'][0] else 12)[0]
        n=unpack_from('>I',st['stsz'],8)[0]
        def runs(key):
            b=st[key]
            r=unpack_from('>I',b,4)[0]
            for i in range(r):
                count,x=unpack_from('>Ii' if key=='ctts' and b[0] else '>II',b,8+i*8)
                yield from [x]*count
        dt=list(runs('stts'))
        ct=list(runs('ctts')) if 'ctts' in st else [0]*n
        assert n==len(dt)==len(ct)
        pts=sorted(a+b for a,b in zip(accumulate([0]+dt),ct))
        diff=[b-a for a,b in zip(pts,pts[1:])]
        print('scale',scale,'samples',n,'first/last pts',pts[0],pts[-1],'stts sum',sum(dt),'dt top',Counter(diff).most_common(8))
        print('min/max ms',min(diff)*1000/scale,max(diff)*1000/scale,'max at 0-based',diff.index(max(diff)),'relative end ms',1000*(pts[-1]-pts[0])/scale,'vs i/30 max abs ms',max(abs((x-pts[0])/scale-i/30)*1000 for i,x in enumerate(pts)))
PY
```

</details>

## 核验结单

- **已核实 / verified**　以 `nl -ba`、`sed -n`、`rg -n` 审阅上列源码及元数据，`python3 -I` 核对产品 171 段、协议 536 段。执行上方只读复算，4 份 IMU CSV 合计 22588 行数据，行数、长间隔次数和取整后的最大间隔均与 meta 一致。B 的 25 个 tap 时间戳全部复现。两份 MP4 合计 3407 帧，轨道计数与逐帧读取、meta 一致。另用本地 OpenCV 抽看 B 指定帧。当前代码与历史安装包的对应关系 **unverified**。
- **已写未验证 / unverified**　回调归属、样本重建、链路对照、寄存器读回、磁场试录、融合消融、音视频同步与录制流程均为设计。真实丢包率与归因、实际带宽和融合模式、精确接触时刻与漂移、削顶及现场精度没有独立证据。
- **未做 / not done**　仅写本报告和指定临时提取物。未改应用、核心、脚本、数据、依赖或清单，未联网，未用 adb 或 Gradle，未编译（not compiled），未跑 JVM/Android 测试、未下发设备命令。本轮无需负责人增补依赖、权限或文件。后续实机验证需要持拍者按第 5 节录制带槽位标识、首尾静置和可见同步组的新会话。实现后由主会话执行 `JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew :core:test :app:testDebugUnitTest`，按 `AGENTS.md` 7–12 读取测试 XML 核对用例数。
