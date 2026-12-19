# Mac 端姿态服务

协议见 [remote-pose-protocol.md](../../docs/remote-pose-protocol.md)。手机经 USB 访问 `127.0.0.1:8765`，Mac 执行 `adb reverse`。

## 文件
- `server.py`：HTTP 服务（`GET /health`、`POST /pose`，keep-alive）。
- `backends.py`：后端。`mock`（仅标准库，固定站姿骨架加微小摆动，用于无模型联调）、`rtmlib`（真模型，按需导入）。
- `test_protocol.py`：标准库单测，`python3 -m unittest`（用 mock，不需要任何依赖）。
- `batch_video.py`：离线把视频逐帧转成与 App 的 `pose.csv` 相同列的 CSV。
- `run.sh`：建 `.venv`、`adb reverse`、启动服务。

## 联调（不需要模型）
```
python3 server.py --backend mock
$ANDROID_HOME/platform-tools/adb reverse tcp:8765 tcp:8765
```

## 真模型
需 Python >= 3.10（系统 python3 是 3.9，run.sh 默认用 `~/.local/bin/python3.11`）。首次运行会下载依赖和模型，需先获批：
```
./run.sh --backend rtmlib --model body-balanced      # 17 点
./run.sh --backend rtmlib --model body-performance   # 17 点，更大
./run.sh --backend rtmlib --model wholebody-performance --device mps   # 133 点含手
```
`--device`：只有 `cpu` 确认可用（`coreml`/`mps` 在本机报错，别用）。
检测器（YOLOX，约 250 ms）在后台线程异步运行，请求从不等待它：每个请求用最新的框（检测结果或上一帧关键点推出的外扩框）只跑姿态模型；还没有框（没人/跟丢）时立刻返回 `"landmarks":{}`。`--det-every N`（默认 0=只在没有框时检测）可额外每 N 帧后台跑一次，但新结果只在当前无框时才被采用。

## 离线重分析
```
.venv/bin/python batch_video.py session/video.mp4 pose_big.csv --model wholebody-performance [--rotate 90]
```
`tNanos` 是视频内时间（相对视频起点），不是手机的 elapsedRealtimeNanos；合并时需加上 meta.json 里的录像起点。若视频没有自动转正，用 `--rotate`。

## 实测（M5, CPU, onnxruntime 1.19.2, rtmlib 0.0.15, 单帧含 JPEG 解码）
| 模式 | 检测帧 | 跟踪帧 |
|---|---|---|
| body-balanced | 约 285 ms | 约 22-28 ms |
| body-performance | 约 1000 ms | 约 154 ms |
| wholebody-performance | 约 404 ms | 约 152 ms |
只有 balanced 达到 60 ms 目标；performance/wholebody 只适合离线（batch_video.py）。
