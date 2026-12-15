# MK32 安卓客户端开发指南

当前版本为 0.8.21（36），更新日期为 2026-12-15。正式源码在 `/home/lpq/climb_wheel_software/app`。

## 数据流与职责

```text
Orin THICKNESS ─ UART / MAVLink ─ MavlinkTelemetryDecoder ─┐
MK32 SF / CH10 ─ SDK 0x42 ─ SiyiChannelProtocol ───────────┤
                                                         ▼
                                                MavlinkUartSource
                                                         ▼
                               MainActivity → DashboardView / CSV

Orin RTSP → eth0 → AdaptiveVideoController
                  ├─ DirectRtspVideoController → RTP / H.264 → MediaCodec → SurfaceView
                  └─ Media3 兼容回退
```

SA 经 SBUS 传递锁定状态，SF 经 SBUS 向 C 板传递探头升降请求。App 的 SF 状态决定本地测厚轮次。推杆到位由 C 板单独确认，经 Orin 发送有效测厚值。

## 测厚与记录

真实数传为 `/dev/ttyHS0`，115200、8N1、raw。MAVLink 接收 THICKNESS 等字段，发送 HEARTBEAT、PING 并保留原命令/ACK 接口。

SF / CH10 下档 900～1250 启用本轮，首个有效读数才开始计时。通道帧失效或超过 1 秒时暂停接纳数据，离开下档后保存非空轮次。无读数或连续 1.5 秒没有新读数时，厚度显示 0.0 μm，曲线回到零线。显示补零不计入统计和 CSV，实测零值正常记录。SD / CH8 900～1250 关、1251～1749 半亮、1750～2100 全亮，通道失效显示问号。灯泡反映遥控器指令，不单独证明硬件状态。

自 0.8.17 起接收可选的 MEAS_READY 标志。新版机载端应周期发送 1 或 0，超过 3.5 秒过期。旧端没有此字段时，按原有协议假定 THICKNESS 已经由 Orin 进行到位筛选。务必先核对机载版本，不能仅凭 Android 端的收到读数推断机械到位。

SDK 通道输出为 10 Hz。启动时连续请求三次，超过 1 秒没收到有效通道帧时定期重新请求，正常停止时关闭通道输出。该模式与 MAVLink 共用 UART，需要关注 CRC 和丢帧；修改遥控器通道映射或反向设置后需核对 CH10。

App 以本地 SF 状态决定记录轮次。收到新 `THICKNESS` 后才绘制和记录真实测厚点。

## 0.8.21 界面与回归检查

- `DashboardView.drawHeader` 在视频、测厚和回放页面共用。只有历史记录保留日期和时刻。VehicleLock 检查通信、遥控通道、心跳、车辆反馈及已接入的 STM_LINK。视频和灯光单独显示。有效 VEH_STATE 为 1 时闭锁，2 时开锁，FAULT 非零时保留开合并显示红色。状态未知或通信中断时显示红色闭锁（点击可确认状态是否未知）。
- `ProbeState.resolve` 区分关闭、等待、就绪、通道未知。关闭和通道未知共用灰色，点击查看原因。已启用时，未接入 `MEAS_READY` 的旧端依赖 1.5 秒内的新读数。已接入的机载端必须持续更新标志，过期后不回退到旧端规则。
- `DashboardView.drawStatistic` 使用当前窗口的真实样本。`drawSessionPanel` 展示整轮信息。检查空轮、四位整数带一位小数的厚度、缩放和历史回放，确认数字不会遮挡单位或邻列。
- `MainActivity` 每轮最多缓存 18000 行，实时曲线另有 30 分钟、20000 点上限。回放点数和均值按保存文件核对。历史查看期间仍可采集，记录轮次中禁用外部导出。

## 视频

默认地址 `rtsp://192.168.144.129:8554/live`，以 eth0 获取的 IPv4 绑定视频网络。直连 RTP/UDP 使用硬件 H.264 解码器和 SurfaceView，默认开启 Qualcomm 低延迟配置；丢包后等待关键帧并发送 PLI。直接播放失败可回退 Media3。

发生参考帧损坏时跳过后续依赖帧可以限制花屏，但会短暂停顿。延迟、画质与网络抗丢包需要共同验收，不单纯缩减缓存。

## 构建、安装、诊断

```bash
cd /home/lpq/climb_wheel_software
./gradlew testDebugUnitTest assembleDebug
ADB=/home/lpq/Android/Sdk/platform-tools/adb
$ADB devices -l
$ADB -s <设备序列号> install -r app/build/outputs/apk/debug/app-debug.apk
$ADB -s <设备序列号> shell am start -n com.climbwheel.mk32/.MainActivity
$ADB -s <设备序列号> logcat -v time -s Mk32Mavlink:D '*:S'
```

- 无厚度：先看日志是否有 THICKNESS 及新的 thicknessAt，再检查 ROS `/measurement/thickness`。
- 有数字无曲线：检查 `RC CH10`、`SF=DOWN` 和 `measure=RUNNING`；只有运行轮次记录点。
- 无视频：先看 eth0 地址、Orin RTSP 服务和客户端日志，再看硬解是否提交/渲染帧。
- 延迟：同屏拍摄源计时器与遥控画面测端到端；播放器缓存和内部解码耗时不能替代真值。

## 文档与测试边界

- [12 月 15 日升级记录与验证范围](2026-12-15开发文档.md)
- [0.8.12 版本说明](RELEASE_0_8_12.md)：文件变化、SD 规则、回退和已知限制。
- [UART 协议](NX_UART_BRIDGE_PROTOCOL.md)：MAVLink 字段；当前 SF 规则见本指南的测厚与记录章节。
- [视频诊断](VIDEO_LATENCY_DIAGNOSTICS.md)：测量方法与历史证据。
- `test/camera_delay_optimize`：独立实验、探针、原始日志和迁移前备份。正式构建不依赖这些路径。

每次开发在 `docs/YYYY-MM-DD开发文档.md` 追加实现、验证和未验证项；历史报告保留原测试参数和日期。

## 当前性能与代码保存点

2026-10-23用户实测当前端到端约240 ms。优化对比、回退播放器导致延迟增加的原因、APK一致性和保存方式见 [0.8.12优化对比](VIDEO_0_8_12_COMPARISON.md)。最新生产源码位于根目录app，测试目录只保留实验版本。
