# 乒乓球录制离线工具

## 已验证

- 用 OpenCV 从指定的 `media1.mp4` 起点后 **23 秒**处截取 **5.000 秒**比赛画面，保持 **2558 × 1528、30 fps**。运行 `tools/pose_server/.venv/bin/python -B tools/offline/offline_pose.py tools/offline/tmp/match.mp4 tools/offline/tmp/match_pose.csv --device cpu`，Apple Silicon Mac CPU 单次测得 **0.549 帧/秒**。读取 `tools/offline/tmp/match_pose.csv.meta.json` 核对了 **273.334 秒、150 帧推理、150 帧有姿态**。计时包含模型初始化、解码、检测、姿态推理和 CSV 写入。CSV 扫描核对了 **401 列**、严格递增的 PTS，以及每帧 **133 个**关键点的有限数值。相同命令加 `--stride 150` 写入独立输出，核对了 **150 行、1 行有姿态**。源视频开头的桌面片段另用于空检测验证，**150 行关键点均为空**。临时视频和输出已清理。
- `tools/pose_server/.venv/bin/python -B -m unittest discover -s tools/offline -p test_offline.py -v` 通过 **4 项测试**。合成 IMU CSV 检出 **5 次挥拍、3 次同步敲击**，敲击均触发加速度超阈值标记。三个重力窗口的主轴为 **+Z、−X、+Y**。合成肘角序列补偿 **+250 ms** 后得到 **2 个匹配、2 个视觉峰漏检、1 个 IMU 误报**，匹配的中位和平均绝对误差均为 **0 ms**。有无 `--meta` 两种锚定路径在设定的合成输入上输出一致。以上是合成逻辑验证，断言见 `tools/offline/test_offline.py`。
- 从仓库根目录用同一 Python 执行 `tools/offline/imu_events.py data/sessions/20261219_151926 --out tools/offline/tmp/real_final.csv`。命令输出 **2,508 条样本、0 条跳过、95.281 Hz**，最大时间间隔 **420.959 ms**，两路超阈值样本均为 **0**。读取 `tools/offline/tmp/real_final.csv` 和同目录的 `real_final_taps.csv` 核对了 **3 条挥拍候选、0 条同步敲击候选**。执行 `tools/offline/imu_axes.py data/sessions/20261219_151926 --windows 0:1,1:2,2:3`，三个窗口分别读取 **99、97、108** 条样本，主轴均为 **+Y**。这次引体向上会话用于验证录制文件格式。
- 对五个交付脚本运行 `--help`，**5 个入口**均返回用法。通过子进程覆盖缺失视频、缺失会话、非法窗口和缺失对齐输入 **4 个坏输入用例**，均返回错误且没有回溯。模拟空模型缓存时，姿态脚本报告缺少本地模型，CSV 无产出。

## 已写但未验证

真实球拍上的挥拍和敲击检测效果、静止姿势轴向映射及同步后的跨传感器时序一致性仍待现场录制验证。对齐指标以肘角峰为视觉代理，适合检查时序一致性。现场验证需要一段配套的视频、IMU、录制元数据及可在视频中辨认的同步敲击。三种静止姿势各记录一个时间窗口即可验证轴向。

## 未做

自动估计视频与 IMU 的时间偏移未纳入本次交付。`imu_events.py` 打印候选敲击和人工标记，`align_eval.py` 用 `--video-start-offset-ms` 接收估计的修正量。缓存中的模型已足够运行本次冒烟测试。无额外依赖、权限或 Android 改动。

## 运行方式

以下命令从仓库根目录运行。将 `session_dir` 替换为实际会话路径，输出文件使用新路径。

- 姿态提取 `tools/pose_server/.venv/bin/python -B tools/offline/offline_pose.py session_dir/video.mp4 pose.csv --stride 1 --device cpu`
- IMU 事件 `tools/pose_server/.venv/bin/python -B tools/offline/imu_events.py session_dir --min-gap 0.4 --k 6 --out events_imu.csv`，同步敲击另存为 `events_imu_taps.csv`。
- 球拍轴向 `tools/pose_server/.venv/bin/python -B tools/offline/imu_axes.py session_dir --windows 0:1,1:2,2:3`，把三个示例窗口换成拍面朝上平放、柄竖直且拍面向镜头、拍面侧立各自的静止时段。
- 对齐评估 `tools/pose_server/.venv/bin/python -B tools/offline/align_eval.py pose.csv events_imu.csv --side right --meta session_dir/meta.json --video-start-offset-ms 0 --tol-ms 150`
- 单元测试 `tools/pose_server/.venv/bin/python -B -m unittest discover -s tools/offline -p test_offline.py -v`

`--stride` 跳过推理的帧仍保留 PTS，关键点列留空。缺少 `--meta` 时，对齐以事件 CSV 的第一个 `tNanos - tRelSec × 10⁹` 为视频起点假设，有元数据时使用 `videoStartNanos`。正偏移将视频峰移到更晚的 IMU 时刻。`align_report.csv` 默认与 IMU 事件 CSV 同目录。
