# 多运动前端重构报告

## 已完成并验证(我亲自跑过)
- 命令:`JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew :core:test :eval:test :app:testDebugUnitTest :app:assembleDebug` → BUILD SUCCESSFUL,APK 已出(未装机)。
- 读 `*/build/test-results/` XML 的计数:**core 51、eval 11、app 98**,失败 0、错误 0、跳过 0(app 原 85,新增 13)。core/eval 本次未改动(Gradle 复用缓存结果,计数来自其 XML)。
- 新增测试:`TaskRegistryTest`(5:id 唯一稳定、桩标注、未知 id 回退、每次新实例、选择持久化)、`TaskContractTest`(3:假后端走完契约、无效样本跳过、`end()` 抛异常不丢会话)、`RecordOnlyTaskTest`(3:自由录制无需校准、桩无传感器提示、imu.csv/pose.csv/meta.json 写入含标签备注)、`PullUpTaskTest`(2:演示数据上与裸 `RepEngine` 的 12 次计数、速度、警报数、疲劳事件数完全一致)。注意:这是合成/演示数据,只证明逻辑一致,不代表真实精度。

## 已写、未验证
- 全部 Compose 界面(选运动卡片页、自由录制页、记录页的运动/标签显示、切换运动按钮)只编译通过,**没有上过真机/模拟器**。
- SessionController 重构后的真机行为(BLE→任务→存档、停止后 2 秒关句柄、演示/回放路由)只靠编译和单元测试,未实机跑。
- 自由录制页的 IMU Hz / 相机 fps 指示、标签备注输入(每次输入会重写一次 meta.json)未实测。

## 没做
- 乒乓球(id `tabletennis`,12-19 追加):和深蹲/俯卧撑一样是"未实现"仅录制桩,没有挥拍检测;传感器佩戴位置未定,卡片提示在备注里写明。app 测试仍 98 个全过(注册表测试改为 5 个 id)。
- 深蹲/俯卧撑没有计数算法(不声称任何精度);现在只是"仅录制"桩,id 分别为 `squat`/`pushup`,数据可留作日后算法素材。
- 没装机,没用 adb(按要求)。没改 `core/`、`eval/`。

## 设计决定(各一句)
- `SportTask` 在 `:app`,每次会话新建实例(状态放字段最简单);所有调用都在引擎单线程。
- 任务通过 `TaskHost` 使用基础层(语音 `CueSink`、UI 状态、事件/次数/meta、时钟),所以任务可在 JVM 里用假宿主测试;`Feedback` 实现 `CueSink`。
- `SessionRun`(纯 JVM)规定基础层永远写什么:有效 IMU→imu.csv→再给任务;原始姿态→pose.csv,任务拿平滑后的帧;无效 IMU 样本被跳过(原先会抛异常中断该包)。
- 文件格式向后兼容:imu.csv/pose.csv/events.csv/reps.csv 不变,meta.json 只加键 `taskId taskName label notes imuRows poseRows analysis`;旧记录无 taskId 视为引体向上。`:eval` 与 tools/*.sh 未改。
- 备注只对本次有效(停止后清空),标签保留,避免旧备注混进下一条数据。
- 选运动持久化在 SharedPreferences(`selectedTaskId`);首次启动进"选运动"页;训练/回放中禁止切换。
- 回放只对声明 `supportsReplay` 的任务开放(引体向上);其他记录只能导出。
- 回放读 meta 速率改用纯 Kotlin 的 `MetaJson`(原用 `org.json`,单测里不可用)。

## 需要主会话/用户
- 主会话:装机一次并实测——选运动页、自由录制(IMU 100 Hz 指示、录像)、引体向上演示/真人流程、历史列表显示。
- core 改动:无需要。
