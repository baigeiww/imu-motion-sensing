# 文献依据汇总（阈值）

来源：[lit-kinematics.md](lit-kinematics.md)、[lit-form-standards.md](lit-form-standards.md)、[lit-imu-methods.md](lit-imu-methods.md)

## 已核实（有出处）
- 速度损失可作疲劳指标：Sánchez-Moreno 2017（引体，52人，速度损失%对完成次数% R²=0.88）；Sánchez-Medina 2011（与乳酸 r=0.93–0.97，线性位置传感器）。
- 引体向上速度损失 25% 截止优于 50%（Sánchez-Moreno 2020，29人，训练效果，非安全阈值）。
- 100 Hz 有先例（Abbott 2020）；杠铃速度信号 ≥25 Hz 够用（Bardella 2017）。
- IMU 平均速度误差约 0.03–0.06 m/s（杠铃/腕戴）；位移误差界限 8–11 cm（Held 2021），位移不可靠。
- 官方标准只有定性规则：死悬垂起、下巴过杠、受控下放、不摆动（海军陆战队 PFT）。

## 文献沉默（阈值为经验设定，待实测标定）
rotationRatio 3.0、noiseMargin 5.0、fastRatio 0.56、shortRatio 0.68、hangDeficit 0.23、straightElbowDeg 165、noseToChinNorm 0.22、minRepSec 1.05、maxRepSec 6.0、minTravelM 0.105、maxTravelM 1.1。
minPhaseSec 0.28 低于文献最快上拉段（约 0.72 s 均值，均值-2SD≈0.46 s），偏宽松，保留（宁可多收不漏）。

## 决定
没有来源支持修改任何数值，本轮不改 Config.kt。lossAtMax 0.5 是设计选择，不是文献阈值；报告如实写。
报告须承认：腰部佩戴无文献验证；位移精度有限；相机+IMU 融合计数无同行验证。
