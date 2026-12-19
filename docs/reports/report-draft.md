# report-draft 任务报告

产出（均在 docs/report-draft/）：
- [report-draft.md](../report-draft/report-draft.md) 报告骨架（12 节，按评分项）
- [defense-outline.md](../report-draft/defense-outline.md) 10 页提纲 + 5 分钟演示脚本 + 15 条 Q&A
- [figures-todo.md](../report-draft/figures-todo.md) 图表清单与来源

## 已验证（我实际做的）
- 读了 AGENTS.md、PROGRESS.md、评分文件、core 全部源文件、docs/reports/*、采集方案、eval 的 Metrics/Inputs/Report 关键部分。
- WebSearch 确认存在：Sánchez-Medina & González-Badillo 2011（PubMed 21311352，只读摘要）；BlazePose arXiv:2006.10204。
- grep 确认：RtmPoseBackend 没有被控制器或相机代码引用（仅 SessionController 引用了 PoseSmoother）；演示模式按钮在 HomeScreen.kt。
- 未运行 Gradle，未跑任何测试，没有报告任何数值结果。

## 已写未验证
- 报告里所有算法描述来自阅读代码；阈值取自 Config.kt 当前默认值，核对时请以最终代码为准。
- 文献：RTMPose(2303.07399)、One Euro(CHI 2012)、arXiv:2406.15649 来自前任调研报告，未亲自复核，已标【待核实】。
- core-review 中的高危问题（H1 重复计数、H2 组间清零、H3 侧拍肩宽尺度）是否已修复我无法确认，报告里写成【待核实】。
- 演示脚本的告警出现次数（第 5/8/10/11/12 次）来自 demo.md 的设计，真机上是否一致未验证。

## 没做
- 所有结果表、精度、相关系数、实测 Hz、姿态后端对比：全部占位。
- 相关工作里"IMU 动作计数""视觉引体计数""ZUPT"三项没检索到可核实文献，留空。
- 图表只列清单，没生成；画图脚本（plot_eval.py 等）不存在。
- 分工与 AI 使用声明留【待填】。

## 需要你决定/注意
- 关键事实风险：RTMPose 后端代码已写但**未接入主流程**，报告和答辩里不能写"使用 RTMPose"，除非明天接入并实测（报告第 5 节、Q&A 第 4 条已按此措辞）。
- 调参集与评估集必须事先划分（报告 9.4）。
- 评估输出没有 PNG，需要有人写小绘图脚本（figures-todo.md C 节）。
