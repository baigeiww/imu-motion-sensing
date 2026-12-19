# 后置想法(暂不做,主线仍是 IMU + 视频记录软件)

## 单目 3D + IMU 融合(调研已做,未实现)
- VIMCAN / RobustCap / DiffCap 都需要全身 6 个 IMU,不能直接用于拍柄 1~2 个 IMU。详见 [reports/mono3d-imu-models.md](reports/mono3d-imu-models.md)。
- 可行路线:单目 3D 提升(MotionBERT 等,需联网下载,未装)→ 用拍柄/前臂 IMU 朝向做一致性检验与修正;第二个 IMU 可绑前臂。
- 报告口径:不声称"融合出全身 3D 骨架"。

## 离线分析(Codex 在做 tools/offline/)
- 离线骨架、IMU 事件检测、静止姿态定轴、视觉节奏与 IMU 事件对齐评估。

## 之前的乒乓球项目经验
- 见 [table-tennis-prior-work.md](table-tennis-prior-work.md)。

## 搁置
- 双机位 3D、两机同步、相机标定(代码保留,界面隐藏)。
