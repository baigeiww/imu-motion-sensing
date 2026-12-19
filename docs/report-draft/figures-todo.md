# 图表清单（每项：用途 → 数据来源 → 生成命令/文件）

> 约定：评估输出目录 `data/out/`（由 `:eval` 生成）；会话在 `data/sessions/`，标签在 `data/labels/`。
> 评估命令（来自 `docs/reports/eval-tool.md`，需先编译；主会话执行，子代理不跑 Gradle）：
> `"/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java" -cp "<eval 的 classpath>" com.imu.pullup.eval.EvalMainKt data/sessions data/labels data/out`
> 该工具生成：`counting.csv`、`alerts.csv`、`fatigue.csv`、`per_set.csv`、`summary.md`。**不会生成 PNG**，所以画图需写一个小脚本（见下"待写脚本"）读这些 CSV；脚本的写入位置和作者【待定】。

## A. 不依赖数据（现在就能做）
| 编号 | 内容 | 来源 |
|---|---|---|
| 图 1 | 系统架构图（BLE/相机→引擎→UI/反馈/存储） | 手画，依据 `report-draft.md` §3.1 的框图 |
| 图 2 | 融合流程图：两路周期、按底点时间差≤0.6 s 匹配、三种来源、告警门槛 | 手画，依据 `RepEngine.kt` match/emit |
| 图 3 | IMU 检测状态图（校准→门限→上升→下落→制动→结束/清除） | 手画，依据 `Detectors.kt` `ImuDetector.feed` |
| 图 4 | 佩戴与机位示意：腰带位置、三脚架距 3–4 m、侧前方 30–45° | 手画/拍照，依据 `docs/data-collection-protocol.md` §1 |
| 图 5 | App 界面截图（训练页、报告页、记录页） | 现有 `docs/shots/s1.png`、`s2.png`；明天用演示模式补截 |
| 表 1 | 阈值表（Config 默认值+含义） | 从 `core/src/main/kotlin/com/imu/pullup/core/Config.kt` 抄；**明天调参后更新**并注明"调参前/后" |
| 表 2 | 告警规则表（5 类条件） | `report-draft.md` §6.5，来自 `RepEngine.emit` |
| 表 3 | 模块/文件与验证状态表 | `report-draft.md` §8；测试数用 `core/build/test-results/`、`app/build/test-results/`、`eval/build/test-results/` 里的 XML 复数（AGENTS.md 要求读 XML，不凭 BUILD SUCCESSFUL） |
| 表 4 | 姿态后端候选比较（RTMPose/MediaPipe/MoveNet/YOLO 的许可、体积、minSdk） | `docs/reports/pose-alternatives.md` 的表（取其"Verified"部分） |
| 图 6（可选，合成） | 演示模式的计数/疲劳曲线，**图注必须写"合成数据，仅逻辑验证"** | App 演示模式后在报告页截图；或用 `DemoScript` 重放 |

## B. 依赖明天数据
| 编号 | 内容 | 数据文件 | 生成方式 |
|---|---|---|---|
| 表 5 | 数据集概况：会话数、被试数、总次数、时长、各动作组数 | `labels/sets.csv`、`labels/reps.csv`、各会话 `meta.json` | 脚本统计（待写）；或 `summary.md` 头部 |
| 表 6 | 计数误差：MAE、完全正确率、≤1 次占比、超计/漏计；融合/仅 IMU/仅视觉 × 总体/每被试 | `data/out/counting.csv`、`per_set.csv` | 直接用 `:eval` 输出整理 |
| 图 7 | 每组"人工次数 vs 检测次数"散点或 Bland–Altman | `data/out/per_set.csv` | 待写脚本（matplotlib） |
| 表 7 | 各类告警 TP/FP/FN、P、R、F1；标准动作误报率 | `data/out/alerts.csv` | 直接用输出；**每格写 n** |
| 图 8 | 融合来源占比（CONFIRMED/IMU_ONLY/VISION_ONLY） | `data/out/counting.csv`（来源统计） | 待写脚本 |
| 图 9 | 疲劳指数 vs RPE 散点 + Spearman ρ；力竭 vs 非力竭 | `data/out/fatigue.csv`、`per_set.csv` | 待写脚本 |
| 图 10 | 一组的逐次速度/疲劳曲线（典型例） | 该会话 `reps.csv`（列 `index,concentricSec,eccentricSec,velocityMps,romCm,source,alerts,confidence`） | 待写脚本，或 App 报告页截图 |
| 图 11 | 一次典型动作的 IMU 垂直加速度/积分速度/位移与视觉鼻高对齐曲线，标注检测到的底点 | 会话 `imu.csv`、`pose.csv`（时间戳同一时钟） | 待写脚本；需在 `:core` 外复现 `ImuDetector` 积分或增加调试导出——**属新增工作，时间不够就用 `imu.csv` 原始垂直轴曲线代替** |
| 图 12 | 实测蓝牙到达速率与丢包 | `meta.json`（App 写入的速率信息，字段名【待核实】）、`events.csv` | 读文件整理 |
| 表 8 | 姿态后端比较：检出率、像素误差/肩宽、时延 p50/p95 | 同一会话视频离线跑两后端 + 手工标注约 40 帧（方案见 `pose-alternatives.md`“What to measure”） | **目前无脚本，且 RTMPose 未接入主流程**；若来不及，删此表并在局限里说明 |
| 图 13 | 失败案例（≥3 个）：视频截图+对应曲线+原因 | 从 `per_set.csv` 找 |误差|≥2 的组（`summary.md` 列出） | 手工截取 |
| 表 9 | 调参前后对比（仅用于调参集，注明划分） | 两次 `:eval` 输出 | 需**事先**决定划分，见报告 §9.4 |

## C. 待写脚本（目前不存在）
1. `plot_eval.py`：读 `data/out/*.csv` 画图 7/8/9/10。
2. `dataset_stats.py`：读 `labels/*.csv` 与 `meta.json` 出表 5。
3. （可选）`plot_signal.py`：图 11。
4. （可选）后端比较脚本：表 8。
均应放在 `data/` 或 `tools/` 下（不要放进 `build/`），且遵守 `python3 -I` 读不可信下载数据的规则不适用于自己生成的数据，但**不要在含数据的目录里运行脚本**。

## D. 引用核对清单（报告交稿前）
- 参考文献 3、4、6 标【待核实】的条目逐一打开确认作者、年份、会议。
- 相关工作里"IMU 动作计数""视觉引体计数""ZUPT"三行目前为空，检索后补，找不到就如实写"未找到"。
