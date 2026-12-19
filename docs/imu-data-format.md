# IMU 数据包格式与时间模型

来源:厂商资料整理 [reports/imu-doc-facts.md](reports/imu-doc-facts.md)、GPT 核对 [reports/frame-gaps-research.md](reports/frame-gaps-research.md)、真实会话 `20261219_183238` 的 `raw_s1.csv`/`raw_s2.csv`。未标注处均已在该会话上核对;"unverified"表示文档或推断,没有实测。

## 1. 连续数据流帧(`0x55 0x61`,20 字节)
| 字节 | 内容 | 换算 |
|---|---|---|
| 0–1 | 帧头 `55 61` | |
| 2–7 | 加速度 x,y,z(小端 int16) | ÷32768×16 g |
| 8–13 | 角速度 x,y,z | ÷32768×2000 dps |
| 14–19 | 角度 roll,pitch,yaw | ÷32768×180° |

没有设备时间戳、包序号、校验和。一个会话里 21516 帧全部帧头正确、20 字节对齐。

## 2. 蓝牙通知(回调)
GATT 服务 FFE5,通知 FFE4,写 FFE9。**每个通知正好 80 字节 = 4 帧**(两路 5379 次回调无例外)。回调间隔中位 ≈30 ms,p5 ≈0.2 ms,p95 ≈90 ms,最大 ≈267 ms;集中在 0 和 30 ms 的倍数。两路回调不同时发生(2 ms 内重合 0%)。
接收帧率 ≈99.1 Hz(接收端),估计采样周期 ≈10.07 ms(99.3 Hz,unverified,无真值)。形成原因:传感器 4 帧打包 + 手机连接事件周期派发,间隔与连接间隔关系未用 HCI 抓包验证(unverified)。

## 3. 寄存器读回包(`0x55 0x71`,20 字节,按需轮询,当前不录)
发 `FF AA 27 XX 00` 读起始地址 XX,回 `55 71 XX 00` + 8 个 int16。

| 项 | 地址 | 换算 | 状态 |
|---|---|---|---|
| 磁场 | 0x3A | HX,HY,HZ,mG(0.0667 mG/LSB 与回传码关系 unverified) | 建议单独低频试录 |
| 四元数 | 0x51 | Q0…Q3 ÷32768 | 与角度重复,低优先 |
| 温度 | 0x40 | ÷100 ℃ | 录前后各读一次 |
| 电量 | 0x64 | 原码÷100 为电压,查表 | 录前读一次 |
| 设备时间 | 0x30–0x33 | 年月/日时/分秒/毫秒 | 与帧的对应关系 unverified,不用 |

轮询风险:每路每项 1 Hz 额外约 25 B/s(1.25%),但解析器需要先分帧,否则 `0x71` 会被误当主帧。

## 4. 配置指令(来自厂商文档)
解锁 `FF AA 69 88 B5`;速率 `FF AA 03 09 00`(100 Hz)、`0B`=200 Hz;带宽 `FF AA 1F BW 00`;保存 `FF AA 00 00 00`;九/六轴算法 `FF AA 24 00/01`。无应答,无配置读回。

## 5. 会话文件列
- `imu.csv`/`imu_s2.csv`:解析后样本,`tNanos` 为到达时间经解析器重排(**不要用它积分**:相邻帧可出现 100 ms 级误差)。
- `raw_s1.csv`/`raw_s2.csv`:`cbId,tNanos,nBytes,hex`,`tNanos` 为回调进入时刻(`elapsedRealtimeNanos`),hex 为 80 字节。
- 离线重建:[tools/offline/imu_retime_raw.py](../tools/offline/imu_retime_raw.py) 输出 `imu_retimed_raw_<slot>.csv`(retimedNs、latencyMs、segmentId)。

## 6. 时间对齐现状(单会话,3 点)
IMU 相对声音晚:s1 ≈120 ms(波动 78–125),s2 ≈59 ms(54–77);s2−s1 ≈ −62 ms。精度 ±11~23 ms。结尾拍击只配上 1 个,漂移未知。
