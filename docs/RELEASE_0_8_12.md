# 0.8.12：低延迟视频与 SD 测厚轮次

日期：2026-10-23。版本：`0.8.12`，`versionCode=27`，包名 `com.climbwheel.mk32`。

## 本次合并

将 `test/camera_delay_optimize/workspaces/direct_rtp_20261023` 验证过的改动迁入正式 `app/`。此前正式工程已有的播放器兼容回退、历史数据和缩放交互继续使用。本次不是复制整个测试工程，也不将测试启动参数作为正式功能入口。

| 文件 | 职责和变化 |
|---|---|
| `telemetry/SiyiChannelProtocol.java` | MK32 SDK 0x42 通道请求和 CRC16 校验；解析 CH8 |
| `telemetry/MavlinkUartSource.java` | 同一 UART 读取 MAVLink 和通道帧；SD 状态覆盖显示用的 measureState |
| `ui/DashboardView.java` | 新鲜测厚数值独立显示；曲线采样仍只在运行轮次中执行 |
| `video/DirectRtspVideoController.java` | RTP/UDP 直达硬解，Qualcomm 低延迟解码，丢包后等待关键帧并请求 RTCP PLI |
| `video/H264RtpDepacketizer.java` | 丢包后进入等待关键帧状态 |

## 测厚行为

- 默认映射 CH8 为 SD；当前实机最上档为 1950，中档为 1500。`CH8 >= 1750` 进入 RUNNING，其余为 STOPPED。
- UART 启动时连续三次请求 SDK 通道输出，频率 10 Hz；正常停止时请求关闭输出。通道映射或反向设置改变后必须重新核对该规则。
- SD 进入最上档：清空上一轮曲线、开始计时和记录。持续高位不反复清空。
- SD 离开最上档：停止本轮采样和计时、保留曲线，并按原逻辑自动保存有效 CSV。
- THICKNESS 每个新消息只添加一次；心跳与重复快照不产生新测厚点。
- 实时大号数值仍按 1.5 秒新鲜度显示；曲线显示用零线不作为真实数据写入 CSV。
- 此处 RUN 是安卓曲线/记录状态，未增加下位机机构动作或改变 Orin manager 的启停。NX 回传 MEAS_RUN 仍可解析，但 UART 已获取 SD 状态时，当前规则以 SD 为准。

## 视频行为

正式入口为 AdaptiveVideoController：优先直连 RTSP/RTP/UDP，硬解至 SurfaceView；直接路径失败时保留 Media3 兼容回退。默认直连路径开启 Qualcomm 低延迟解码。TCP 对照能力保留在播放器内部，不作为默认链路。

丢失 RTP 包时丢弃受损参考链并等待关键帧，尝试向服务器 RTCP 端口发送 PLI；实际恢复还依赖服务器、无线网络和后续 IDR。不能保证强干扰时无花屏或端到端固定 200 ms。

## 构建与部署

在 Ubuntu 虚拟机执行：

```bash
cd /home/lpq/climb_wheel_software
./gradlew testDebugUnitTest assembleDebug
ADB=/home/lpq/Android/Sdk/platform-tools/adb
$ADB devices -l
$ADB -s <设备序列号> install -r app/build/outputs/apk/debug/app-debug.apk
$ADB -s <设备序列号> shell am force-stop com.climbwheel.mk32
$ADB -s <设备序列号> shell am start -n com.climbwheel.mk32/.MainActivity
```

无线 ADB 地址以 `adb devices -l` 为准。视频仍经 eth0；不要把 Wi-Fi ADB 连接时间当作图传耗时。

## 验证与限制

合并前实机已验证：最上档进入 RUNNING，中档进入 STOPPED；7 个测厚点形成曲线，停止后保留，范围约 92.2～93.9 μm。正式版构建和单元测试通过；迁移后部署和结果追加到当日开发记录。

软件分段时序与同屏计时器真值分别记录。此前用户实测图传约 200～300 ms 波动，最近反馈约 260 ms；不能将内部解码耗时或推算值写成正式端到端验收值。合并后需要另行进行运动画质和同屏延迟复测。

## 回退

迁移前正式工程归档位于 `test/camera_delay_optimize/migration_20261023/before_app.tgz`，包含 app、README 和 docs。先比较改动再按需恢复，避免覆盖合并后的新开发。已安装 APK 可从正式目录重新构建，保留原应用数据时使用 `install -r`。

## 正式部署结果

2026-10-23：Gradle单元测试与正式APK构建通过，已安装至MK32并启动，系统版本确认0.8.12（27）。当前SD低位CH8=1050识别为STOPPED。机载合成源、真实1080p60采集/30编码的本机RTSP回环通过；视频已停止。迁移后的无线画质、端到端绝对延迟和完整SD轮次待下次开启视频/测厚时复测。

## 当前用户实测与保存点

2026-10-23用户确认当前图传约240 ms；这是单次场景观察，不是稳定上限。正式APK与遥控器安装包SHA-256完全一致。已保存正式源码本地Git提交和独立备份，详细优化对比及回退限制见 [对比文档](VIDEO_0_8_12_COMPARISON.md)。
