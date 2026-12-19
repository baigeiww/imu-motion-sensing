# 侧面视角骨架模型调研（2026-12-18）

未改代码、未编译、未运行模型、未下载任何东西。数字均来自下列网页；没找到来源的一律写"未验证"。已读 [AGENTS.md](../../AGENTS.md) 与 [pose-alternatives.md](pose-alternatives.md)，不重复其内容。

## 结论先说

1. **没有找到任何公开研究在"侧面、悬挂、手臂过头、被单杠遮挡"的引体向上上比较不同姿态模型。** 找到的最近证据是：深蹲/硬拉（侧面是最可靠视角）、通用遮挡基准（OCHuman、CrowdPose）。所以没有任何"侧面专用模型"的证据；"哪个模型更适合"只能靠自己的录像判断。
2. 侧面视角的本质问题（远侧肢体被近侧遮挡）是**所有 2D 模型共同的**，不是换模型能根治的。更有效的是：只用近侧手臂的点、裁剪跟踪、翻转平均、更高输入分辨率、时间平滑。
3. 明天对比 3 个候选（见末尾）：RTMPose-m 256x192（基线）、RTMPose-x 384x288、ViTPose-B。全部可在 rtmlib 0.0.15 里跑，Mac 上无需新依赖（ViTPose 需 Custom 模式，URL 未验证）。

## 证据

- 侧面是深蹲/硬拉里被推荐的视角：预印本 "Markerless Pose Estimation for Resistance Training Technique Assessment"（BlazePose 单一模型，无模型对比）把矢状面侧视作参考；相机绕深蹲转 270° 时膝角估计变化很大（原文称 "changed substantially"，未给逐视角数值）；深蹲 99.7%、硬拉 99.0% 帧可用，卧推（杠铃遮挡）只有 73.6% 帧可用；动力架部分遮挡下肢时偏差最大。https://arxiv.org/html/2608.24384 。含义：**器械/杠遮挡是主要失败源**，与我们的单杠场景相似，但属推断。
- 引体向上专论：2021 年一篇单目引体向上计数工作（"Monocular keypoint based pull-ups measurement on strict pull-ups benchmark"）用 HRNet 关键点，自建数据集上平均计数准确率 91.5%，并单独用边缘检测+Hough 找单杠（只经搜索摘要读到，原页面加载失败，**未核实**）。https://aminer.org/pub/61caf8d491e0113fe21a9fa0/monocular-keypoint-based-pull-ups-measurement-on-strict-pull-ups-benchmark 。启示：单杠位置用图像方法单独定位，不要指望关键点模型。
- 遮挡基准：ViTPose 论文称在 OCHuman 验证集上比 MIPNet 等遮挡专用方法高 10 AP 以上；OCHuman 上 ViTPose-H 35.4 AP，HRNet-w48 33.5 AP（来自搜索摘要，原文未逐表核对）。https://arxiv.org/pdf/2204.12484 。
- 2025 年协议论文（arXiv 2611.12911）测了 YOLO11s-pose、一个遮挡域微调版、ViTPose-B/L，数据集 COCO、CrowdPose、OCHuman、PoseTrack18：所有组合里被遮挡关键点的 mAP 都显著低于可见关键点（Delta_occ −0.19 到 −0.47）；遮挡层里肘角误差更大；**较小但遮挡域训练的模型在被遮挡的肘部上显著优于更大的 Transformer**；One Euro 平滑把跳变率降 9–10%。摘要里没有 RTMPose/HRNet/MediaPipe，也没有具体 AP 与角度数值。https://arxiv.org/abs/2611.12911 。含义：**训练数据里有遮挡样本比模型更大更重要**，这是该论文的结论，对我们是推断。
- 2D→3D 提升的遮挡基准（arXiv 2504.10350）：9 个提升模型对远端关节（腕、脚）在遮挡下一致脆弱；提升依赖 2D 输入质量，单目本身不适定。MAS 论文的消融里 MotionBERT 在侧视的 FID 为 24.12，全视角为 14.05（生成指标，非关节误差，只是间接证据）。https://arxiv.org/html/2504.10350v3 ，https://arxiv.org/pdf/2310.14729 。
- 其他：手语评测中 MediaPipe 在 15 例遮挡里正确率 73.33%，OpenPose 66.66%（样本小、跨领域，几乎无参考价值）https://arxiv.org/pdf/2604.24609 。MediaPipe 管线以脸部检测为前提（搜索结果的描述，原页面未核实）。

## RTMPose 训练数据与规格（mmpose 配置与 README，已读）

- body7/Body8 权重（`rtmpose-m_8xb256-420e_body8-256x192.py`）训练集：COCO、AIC、CrowdPose、MPII、JHMDB、Halpe、PoseTrack18；OCHuman 只用于测试；有 CoarseDropout 随机遮挡增强；**测试配置 `flip_test=True`**（官方评测本身就用了翻转平均）。
- README 数字（AP 为 COCO；ORT CPU 为 i7-11700，不是 Mac）：

| 模型 | 输入 | AP | Body8 PCK@0.1 | ORT CPU ms | 参数 M |
|---|---|---|---|---|---|
| RTMPose-m (body7) | 256x192 | 74.9 | 94.25 | 11.06 | 13.59 |
| RTMPose-l (body7) | 256x192 | 76.7 | 95.08 | 18.85 | 27.66 |
| RTMPose-m (body7) | 384x288 | 76.6 | 94.64 | 24.78 | 13.72 |
| RTMPose-l (body7) | 384x288 | 78.3 | 95.36 | 未给 | 27.79 |
| RTMPose-x (body7) | 384x288 | 78.8 | 未给 | 未给 | 49.43 |

  Mac M5 与手机上的速度：**无来源，未知**。从 256x192 升到 384x288，m 的 AP 只涨 1.7，Body8 PCK 只涨 0.39（均来自上表），所以"更高输入分辨率"的收益在标准基准上很小。
- 来源：https://raw.githubusercontent.com/open-mmlab/mmpose/main/projects/rtmpose/README.md ，https://raw.githubusercontent.com/open-mmlab/mmpose/main/configs/body_2d_keypoint/rtmpose/body8/rtmpose-m_8xb256-420e_body8-256x192.py

## rtmlib 0.0.15 现状（读的是 GitHub main 的源码，与 pip 0.0.15 是否逐字相同未验证）

- `Body` 三个模式：performance = YOLOX-x(640) + RTMPose-x body7 384x288；balanced = YOLOX-m(640) + RTMPose-m body7 256x192；lightweight = YOLOX-tiny(416) + RTMPose-s body7 256x192。
- 其他：`Body_with_feet`（ViTPose s/b/l；Halpe-26 的 RTMPose t/s/m/l 256x192、x 384x288，含脚与髋）；`Wholebody`（DWPose、RTMW、ViTPose++）；RTMO s/m/l 640x640 要用 `Custom`；Custom 可任意搭配检测器+姿态模型，例子里有 ViTPose-b 256x192。
- 设备映射：`device='mps'` 对应 `CoreMLExecutionProvider`（若 onnxruntime 报告可用，否则退回 CPU）。CoreML 对这些 ONNX 的实际加速与是否出错：未验证。
- 协议：rtmlib 与 RTMPose 代码 Apache-2.0；基于 COCO-WholeBody 等非商用数据训练的权重有单独说明（issue #65）。
- 来源：https://raw.githubusercontent.com/Tau-J/rtmlib/main/README.md ，https://raw.githubusercontent.com/Tau-J/rtmlib/main/rtmlib/tools/solution/body.py ，https://raw.githubusercontent.com/Tau-J/rtmlib/main/rtmlib/tools/base.py

## 候选逐项

| 候选 | 协议 | Mac 运行 | Android 运行 | 速度（M5/中端手机） | rtmlib | 侧面/遮挡证据 |
|---|---|---|---|---|---|---|
| RTMPose-m/l/x（body7，256x192 或 384x288） | Apache-2.0（代码；权重见 issue #65 的数据集说明） | rtmlib + onnxruntime CPU（当前方案） | 只找到 RTMPose-s 的 LiteRT 版（litert-community，11.1MB，Apache-2.0）；m/l/x 无现成 LiteRT（未找到） | M5：未知；手机：未知（s 的数字见 pose-alternatives.md） | 有，Body 三个模式 | 训练含 CrowdPose/AIC/Halpe；无引体向上数据 |
| RTMPose Halpe-26（t/s/m/l 256x192，x 384x288） | 同上 | rtmlib `Body_with_feet`（需核对具体类名参数） | 无现成（未找到） | 未知 | 有 | 含脚与髋点，对本任务多余；Halpe 在训练集内 |
| ViTPose-B/L（ViTPose++ 256x192） | Apache-2.0（原仓库，本次未核实） | rtmlib Custom（ONNX，URL 需从 rtmlib Model Zoo 取，未验证） | 无现成，体积大（未验证） | 未知 | 有（Custom/Body_with_feet 里的 ViTPose） | OCHuman 上优于遮挡专用方法（论文，见上）；2611.12911 里 ViTPose-B/L 抖动跳变率低于 YOLO11-pose |
| HRNet-W48 | Apache-2.0（mmpose；未核实） | 需另装 mmpose/PyTorch，不在 rtmlib | 否 | 慢，未知 | 否（未找到） | OCHuman 33.5 AP（低于 ViTPose-H 35.4） |
| DWPose / RTMW（133 点） | 见 issue #65，非商用风险 | rtmlib Wholebody | 无 | 未知 | 有 | 对本任务（13 点）无必要 |
| RTMO（单阶段，640x640） | Apache-2.0（mmpose，未核实） | rtmlib Custom | 无 | 未知 | 间接 | 单人场景不需要；无证据优于 top-down |
| Sapiens（Meta） | **CC BY-NC 4.0**（LICENSE 已读；课程作业可能够用，但不能商用） | PyTorch（MPS 支持：README 未写，未验证） | 否 | 未知 | 否 | README 无遮挡数据 |
| MediaPipe BlazePose heavy（含 world landmarks） | Apache-2.0（未核实） | mediapipe Python | 有，tasks-vision（minSdk 见 pose-alternatives.md） | 无来源 | 否 | 与现用 ML Kit 同族；world landmarks 是模型推断的 3D，不是测量；脸部检测前提可能在头过杠时出问题（未验证） |
| MoveNet Thunder | 未确认 | TFLite | 有 | 未知 | 否 | 只有静态图比较论文，未见侧视遮挡数据 |
| OpenPose | 非商用学术许可（未核实） | 重 | 否 | 慢 | 否 | 不推荐 |
| MotionBERT（2D→3D） | Apache-2.0（仓库侧栏已读） | PyTorch | 否 | 无来源 | 否 | 需 H36M 17 点格式转换；远端关节遮挡下脆弱；侧视生成指标更差（间接）；2 天内不值得 |

## 侧面特有手段：2 天内值不值得

- **只用近侧手臂的点（值得，零成本）**：我们要鼻/肩/肘/腕/髋。取"近侧"那一边（选择规则：每帧取置信度高的一侧，或固定用面向相机的一侧），不要求远侧；远侧置信度低就直接丢弃。这符合 AGENTS.md"宁可漏报"。
- **单人跟踪 / ROI 裁剪（值得）**：rtmlib 的 YOLOX-m 检测器占大部分耗时（PROGRESS.md 记录：检测 250ms、姿态 22ms），单人场景应只每 N 帧检测一次、中间帧用上一帧关键点推 ROI（pose-alternatives.md 已有此设计）。
- **翻转平均（便宜但在 rtmlib 里能否开：未验证）**：mmpose 官方评测用了 `flip_test=True`；rtmlib 的推理循环里是否支持，本次没读到，需要看源码。对侧面人体，水平翻转后左右关节要交换，且远/近侧会互换，对"远侧被遮挡"没有帮助，只能降噪。优先级低。
- **更高输入分辨率（有限）**：见上表，m 从 256x192 到 384x288 只涨约 1.7 AP；更值得做的是**裁剪后再缩放**，让人占满输入，而不是升模型输入尺寸。
- **时间平滑（值得）**：One One-Euro 已在系统里（beta=3）；2611.12911 报告 One Euro 降跳变率 9–10%。仍要保存原始关键点。
- **2D→3D 提升（不值得）**：见上表，且需要格式转换。
- **机位**：杠不要挡在相机与手臂之间；侧视文献都把遮挡/机位列为主要失败源。

## 明天对比什么（只比 3 个，全部在 Mac 上离线跑同一段侧面引体视频，同样的帧）

1. **RTMPose-m body7 256x192**：rtmlib `Body(mode='balanced')`（当前基线），模型文件 `rtmpose-m_simcc-body7_pt-body7_420e-256x192-e48f03d0_20230504`，基址 https://download.openmmlab.com/mmpose/v1/projects/rtmposev1/onnx_sdk/ 。
2. **RTMPose-x body7 384x288**：`Body(mode='performance')`，`rtmpose-x_simcc-body7_pt-body7_700e-384x288-71d7b7e9_20230629`，同一基址。作为"重模型上限"，看贵 5 倍以上的模型是否值得（耗时：未知）。
3. **ViTPose-B 256x192**：rtmlib `Custom`（YOLOX + ViTPose-b）。**精确 ONNX URL 本次没读到，需从 https://github.com/Tau-J/rtmlib 的 Model Zoo 取，标为未验证**。它是不同模型家族，且有遮挡基准上的正面证据。若 URL 取不到，用 RTMPose-l body7 256x192 顶替。

指标（先手标，再算）：
- 在录像里均匀抽约 60 帧（覆盖最低点、最高点、下降段），手工标近侧的鼻、肩、肘、腕、髋，以及单杠的杠高线。
- **主指标：近侧五点的 PCK，阈值为 0.1 倍躯干长度（肩到髋的像素距离）**，按关键点分别报告，特别是"腕、肘"。
- 辅助：①近侧五点在整组中的检出率（置信度高于门限）；②下巴/鼻相对杠高的符号是否正确（过杠判定的帧准确率，这就是我们最终要的量）；③腕 y 序列的二阶差分标准差（抖动）；④与 IMU 计数的一致性；⑤每帧耗时 p50/p95。
- 决策：任何候选只有在腕/肘 PCK 和"过杠判定"明显更好且耗时可接受时才换；否则保持 RTMPose-m + 近侧点 + 平滑。

## 三栏汇报

**已验证（我实际读取的网页/文件）**
- mmpose RTMPose README 表格、body8 配置（训练集 7 个、`flip_test=True`、CoarseDropout）、rtmlib README / `body.py` 的三个模式映射 / `base.py` 的 mps→CoreML 映射、Sapiens LICENSE（CC BY-NC 4.0）、MotionBERT 仓库协议（Apache-2.0）、RTMPose-s LiteRT 卡（Apache-2.0，仅 256x192）。
- 抗遮挡/侧视的几篇论文的摘要级结论（见上，部分来自搜索摘要而非全文）。

**已写、未验证**
- 所有"协议未核实"项；ViTPose 的 rtmlib ONNX URL；rtmlib pip 0.0.15 是否与 main 一致；rtmlib 是否支持翻转测试；CoreML 对这些模型是否真的加速；M5 与手机速度（全部未知）；"遮挡域训练比模型大小更重要"是 2611.12911 的结论，是否适用于引体向上未验证；引体向上 HRNet 论文只读到搜索摘要。

**没做**
- 没有任何模型实际运行，没有侧面引体视频，没有手标真值；没有评估 RTMO、Sapiens、HRNet 的真实表现；没有找到任何引体向上姿态模型对比论文。

**需要老板提供**
- 一段侧面引体视频（含全程、杠在画面内），以及 ViTPose-B ONNX 下载批准（若取到 URL）。
