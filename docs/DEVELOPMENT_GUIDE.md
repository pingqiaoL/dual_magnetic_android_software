# MK32 安卓客户端开发指南

当前版本：0.8.12（27），更新日期：2026-10-23。正式源码在 `/home/lpq/climb_wheel_software/app`。

## 数据流与职责

```text
Orin THICKNESS ─ UART / MAVLink ─ MavlinkTelemetryDecoder ─┐
MK32 SD / CH8 ─ SDK 0x42 ─ SiyiChannelProtocol ───────────┤
                                                         ▼
                                                MavlinkUartSource
                                                         ▼
                               MainActivity → DashboardView / CSV

Orin RTSP → eth0 → AdaptiveVideoController
                  ├─ DirectRtspVideoController → RTP / H.264 → MediaCodec → SurfaceView
                  └─ Media3 兼容回退
```

SA/SBUS 控制车辆安全和动作，安卓 SD 状态只决定本地测厚轮次；不要把应用文字状态当作机构闭环完成状态。当前没有增加下位机动作。

## 测厚与记录

真实数传为 `/dev/ttyHS0`，115200、8N1、raw。MAVLink 接收 THICKNESS 等字段，发送 HEARTBEAT、PING 并保留原命令/ACK 接口。

测量轮次当前由 SD 决定：CH8 最上档约 1950，阈值 1750；其余档停止。每次进入 RUN 清空上一轮显示并开始计时，离开后冻结轮次并保存有效 CSV。界面缩放、取点、历史查看沿用原实现。实时数值以新 THICKNESS 的接收时间判断有效，1.5 秒无新消息归零。

SDK 通道输出为 10 Hz，启动请求连续发送三次，正常停止请求关闭。该模式与 MAVLink 共用 UART，需要关注 CRC 和丢帧；修改遥控器通道映射或反向设置后必须实测 CH8。

当前 `MEAS_RUN` 是 UI 的运行语义，不要求 Orin 回传才能画曲线。下位机就绪闭环、机载 manager 开关和远端 UI 轮次是不同职责。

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
- 有数字无曲线：检查 `RC CH8`、`SD=TOP` 和 `measure=RUNNING`；只有运行轮次记录点。
- 无视频：先看 eth0 地址、Orin RTSP 服务和客户端日志，再看硬解是否提交/渲染帧。
- 延迟：同屏拍摄源计时器与遥控画面测端到端；播放器缓存和内部解码耗时不能替代真值。

## 文档与测试边界

- [0.8.12 版本说明](RELEASE_0_8_12.md)：文件变化、SD 规则、回退和已知限制。
- [UART 协议](NX_UART_BRIDGE_PROTOCOL.md)：MAVLink 字段；当前 SD 状态来源以版本说明为准。
- [视频诊断](VIDEO_LATENCY_DIAGNOSTICS.md)：测量方法与历史证据。
- `test/camera_delay_optimize`：独立实验、探针、原始日志和迁移前备份。正式构建不依赖这些路径。

每次开发在 `docs/YYYY-MM-DD开发文档.md` 追加实现、验证和未验证项；历史报告保留原测试参数和日期。

## 当前性能与代码保存点

2026-10-23用户实测当前端到端约240 ms。优化对比、回退播放器导致延迟增加的原因、APK一致性和保存方式见 [0.8.12优化对比](VIDEO_0_8_12_COMPARISON.md)。最新生产源码位于根目录app，测试目录只保留实验版本。
