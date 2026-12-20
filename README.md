# IMU + 视觉运动感知采集与分析(引体向上 / 乒乓球)

《人体运动感知技术》课程作业。Android 应用用**蓝牙 IMU(WitMotion WT9011DCL-BT50,可接两个)**加**手机相机**同步记录运动数据;
引体向上任务可实时计数、提示动作问题、显示疲劳,乒乓球等任务只做高质量采集,事后在电脑上离线分析。

> 状态:课程项目,进行中。所有精度数字目前来自单人少量会话或合成数据,**不是**泛化到他人的准确度。

## 课程成果(乒乓球主线)
**《IMU 与单目视觉在乒乓球击球感知中的互补性评估》**:3 场对打、231 拍人工参考,比较拍柄 IMU 与单目视频各自检出多少拍、互补在哪、代价多大。
- 报告:[docs/report/report.pdf](docs/report/report.pdf)([Markdown 源](docs/report/report.md),答辩问答 [defense-qa.md](docs/report/defense-qa.md))
- 主要结果:IMU 召回 82.3%、精确率 72.2%;视觉召回 74.5%、精确率 49.9%;并集召回 90.9%、精确率 46.7%。融合在精确率不变时 F1 仅 +0.3,结论是"互相确认、弱点互补",不是"大幅提升"。
- 补充:挥拍参数([docs/reports/swing-params.md](docs/reports/swing-params.md))、类型与 IMU 的关联(报告第 7 章,同组同学工作)。两者都受"类型与球员、发球混在一起"的限制,不能外推到新球员。
- 离线回放页:[docs/demo/index.html](docs/demo/index.html)(需要本地视频,仓库不含)。
- 全部数字限于这批录像;校时与评价共用人工触球时刻,详见报告第 8 章。

## 仓库里没有的东西
原始视频、含真人的数据包 `dataset_tt_mini/`、蓝牙地址、标注分发包和中间工作目录**不入库**(组内使用)。复现图表只需要仓库内的 CSV/JSON,命令见报告 10.2 节。

## 目录一览
| 路径 | 内容 |
|---|---|
| `docs/report/` | 报告、图、制图与 PDF 脚本、答辩问答 |
| `docs/reports/` | 各项分析的子报告(互补性、融合、视觉、挥拍、轴向、球员对应等) |
| `docs/labeling/` | 人工标注合并表、视觉分段、两路检测结果;`returns/` 是三位标注者的原始返回 |
| `docs/measurements/` | 每会话每球拍的时间偏移、球拍轴向 |
| `docs/swing/` | 逐拍挥拍参数与统计表 |
| `docs/demo/` | 离线回放页和静态图 |
| `tools/offline/` | 离线分析脚本(融合评估、视觉击球检测、挥拍参数、偏移估计) |
| `tools/labeling/` | Windows 单文件标注工具和测试 |
| `tools/demo/` | 回放页生成与测试 |

## 主要内容
| 模块 | 说明 |
|---|---|
| `core/` | 纯 Kotlin 算法:WitMotion 帧解析、校准、引体向上计数与动作检测、疲劳。JUnit Platform 测试。 |
| `app/` | Android 应用(Kotlin + Compose):蓝牙、CameraX 录像、姿态(ML Kit / RTMPose / 电脑端模型)、语音反馈、会话存储。 |
| `eval/` | 离线评估工具:读会话文件和人工标签,算计数/检测指标。 |
| `tools/offline/` | Python 离线分析:IMU 事件、姿态融合、按原始回调重建时刻、声音对齐。 |
| `tools/pose_server/` | 可选:Mac 上跑的大模型姿态服务。 |
| `docs/` | 采集方案、传感器资料整理、评估框架、各项调研和报告。 |

## 记录什么(每个会话一个文件夹)
`imu.csv`/`imu_s2.csv`(解析后的 100 Hz 样本)、`raw_s1.csv`/`raw_s2.csv`(每次蓝牙回调的原始字节,80 字节 = 4 帧)、
`video.mp4`(含声音)、`pose.csv`、`events.csv`(含自动检测的拍击)、`meta.json`(设备、帧率、旋转、电量、存储、数据质量统计)。
数据包格式、时间模型、已知限制见 [docs/imu-data-format.md](docs/imu-data-format.md)。

## 构建
需要 Android Studio 自带 JDK 和 Android SDK platform 37.0。

```bash
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew :core:test :eval:test :app:testDebugUnitTest :app:assembleDebug
```

- Android 单测用 JUnit 4,`core`/`eval` 用 JUnit Platform,不要混用。
- Compose BOM 固定为 2026.05.00(更新的版本需要 compileSdk 37.1)。
- 本机 RTMPose 模型(`rtmpose_s_fp16.tflite`,约 11 MB,来自 `litert-community/RTMPose-s-LiteRT`)不在仓库里;
  不放也能构建,应用会回退到 ML Kit。放置位置 `app/src/main/assets/`。

## 使用(乒乓球采集)
1. 选「乒乓球」,手机横屏架稳。两个 IMU 绑在拍柄底部,在录制页连接传感器(s1 主,s2 搜索选择)。
2. 看「链路」一行:每个传感器约 99 Hz 再开始。
3. 开始后静止 2 秒,**两个拍子清脆对撞 3 次**(间隔随意);屏幕显示「已检出拍击」两个传感器都有数再继续;结束前再拍 3 次。
4. 停止后用 `tools/pull.sh` 拉数据。详细步骤:[docs/table-tennis-recording-guide.md](docs/table-tennis-recording-guide.md)。

## 评估
评估目标、指标、真值怎么来、消融设计见 [docs/evaluation-framework.md](docs/evaluation-framework.md)。

## 已知限制(诚实清单)
- IMU 时间戳是手机收到时刻,不是采样时刻;蓝牙连接间隔约 30 ms,到达延迟 0~90 ms 起伏。离线重建能把相对抖动压下去,但与视频的绝对偏移只靠拍击声估计,精度约 ±10~25 ms。
- 相机在这台手机上普通模式最高 30 fps;60 fps 需要 Camera2 高速录像(未实现)。
- 磁力计、四元数、温度、电量不在连续数据流里,目前不录。
- 文献里姿态和挥拍的很多数值阈值没有现成可信值,阈值需用本项目数据标定。

## 目录外材料
厂商手册、课程资料和个人录像没有放进仓库(见 `.gitignore`)。需要时请自行获取。

## 许可
尚未选择许可证。公开前请先决定(未设置时默认保留所有权利)。
