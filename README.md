# MK32 涂层测厚机器人 Android 客户端

当前版本 **0.8.21（36）**。[变更与验证](docs/2026-12-15开发文档.md) · [开发指南](docs/DEVELOPMENT_GUIDE.md)

这是一个面向 SIYI MK32 手持地面站的横屏原生 Android 客户端。视频页用于观察现场，测厚页用于查看当前读数、趋势和记录状态。点击右下角小窗即可切换。

- MK32 摇杆、SA 安全开关经无线链路和天空端 **SBUS** 输出控制 STM32。
- Android 应用通过 MK32 内置数传 **UART 双向 MAVLink 2** 与 ORIN-NX 通信。
- SF 下档启用本轮，首个有效读数启动计时。离开下档后只保存非空轮次。UART 命令/ACK 接口沿用当前协议。
- 车辆解锁和急停只允许由 SA/SBUS 执行，不通过 UART。
- 使用 MK32 的 /dev/ttyHS0。仅显式 Debug 波形测试开启模拟，串口缺失时不自动生成读数。
- SD / CH8 灰色空心灯泡为关灯，绿色下半填充为半亮，绿色全填充为全亮。显示拨杆指令，无法确认灯具供电。
- 紧凑顶栏右侧依次为车辆锁、电量、灯光、速度和测厚探头。绿锁表示车辆反馈正常，红锁表示异常或通信中断。有有效反馈时锁梁开合对应已解锁和未解锁。断联或状态未知也显示红色闭锁，不能据此确认已锁定。点击查看具体状态。探头灰色表示未启用或拨杆未知，黄色表示等待就绪，绿色表示测厚就绪。点探头查看说明。

历史 0.8.10 视频优化：追帧目标 100 ms、触发 180 ms、持续 200 ms 后开始追赶；已完成真实无线链路对照和短暂停顿恢复测试。[实测与部署记录](test/camera_delay/OPTIMIZATION.md)。

## 当前界面

| 区域 | 如何读数 |
|---|---|
| 顶栏 | 两页都取消日期和时钟。历史数据仍保留开始时间。电量来自手持端。 |
| 实时厚度 | 青色大字显示最新厚度，单位为 μm。用有效点数和记录状态区分缺测与实测零值。 |
| 最小值、最大值、平均值 | 三列只统计当前曲线窗口内的实际采样点。缩放或拖动后会重新计算。 |
| 本次测量 | 显示本轮记录状态、时长和有效点数。缩放曲线不会重置本轮计数。 |
| 历史数据 | 列表按已保存的 CSV 汇总。回放时三列统计仍跟随可见窗口，整份文件均值可能不同。 |

**验证范围**　0.8.21 在实机检查断联时的红色闭锁及点击提示，57 项单元测试通过，实车在线状态待联调。0.8.19 已在 MK32 上覆盖安装，51 项单元测试通过。视频页、测厚页、历史列表和回放已在实机检查，升级前后 17 份 CSV 校验一致。带在线图传的整机测厚仍待联调。

- 1600×1000 横屏设计面，自动适配 MK32 的 1280×800 显示屏。
- 默认视频主画面、右下角实时测厚小窗；点击小窗可交换视频和测厚主画面。测厚主画面采用浅灰工业仪表风格，视频小窗仍固定在右下角。
- 内置 RTSP 播放地址 `rtsp://192.168.144.129:8554/live`，优先使用原生 RTSP/RTP/UDP、低延迟 MediaCodec 与 SurfaceView；直接路径失败时使用 Media3 兼容回退。
- 待播积压持续超过 300 ms 时，在新数据和画面都正常更新的条件下短时使用 1.1–1.2 倍速追帧，降至约 180 ms 后恢复正常速度，不进行 H.264 压缩参考帧随机丢弃或频繁 seek。MK32 USB 同机对照测试中，约 635 ms 积压降至约 177 ms；这不是摄像头到屏幕的绝对延迟。
- 播放后持续缓冲约 400 ms、停帧超过 1 秒、网卡消失/IP 改变或播放器报错时释放旧播放器并重建 RTSP 会话；超过 2 秒积压保留紧急重连。连接和首帧等待使用独立超时，Surface 重建后自动恢复监控。无流时显示“暂无视频画面”和自动重连提示。
- SF 下档启用测厚，本轮首个有效读数开始计时。离开下档后保存非空轮次。
- 无读数或连续 1.5 秒没有新读数时，厚度显示 0.0 μm，曲线回到零线。显示补零不计入统计和 CSV，实测零值正常记录。无速度反馈时，灰色 0.00 m/s 仅为占位，不能据此判断车辆已静止。图表支持缩放、取点、拖动和回到实时。
- 历史数据弹窗提供时长、有效点数和均值。查看记录不停止采集，更多菜单支持本地导出 CSV 和确认删除。

- 实时曲线缓存保留最近 30 分钟且不超过 20000 点。每轮 CSV 缓存最多 18000 行，超出时淘汰最早一行。
- 本地记录由 SF 拨杆（CH10）控制。CSV 记录本轮新的测厚读数，心跳携带的旧状态不会增加记录。

视频延迟的分层采集、无线 ADB 方法、QGC/GStreamer 对照和判断规则见 [视频延迟诊断](docs/VIDEO_LATENCY_DIAGNOSTICS.md)。

## 两条通信链路

不要把 SBUS 与 Android 数传 UART 混为一条串口：

| 链路 | 方向 | 建议参数 | 用途 |
|---|---|---|---|
| MK32 天空端 SBUS OUT → STM32 SBUS RX | 单向 | 100000, 8E2，反相按接收器硬件要求 | 摇杆、开关、安全控制 |
| ORIN-NX UART ↔ MK32 天空端 UART ↔ MK32 Android | 双向 | 天空端 115200, 8N1；Android `/dev/ttyHS0` 固定 115200 | 测厚命令/ACK、测量值、波形、车辆状态 |

ORIN-NX 与天空端 UART 必须交叉连接 TX/RX 并共地。STM32 数据先进入 NX，再由 NX 转换/转发给 MK32。SBUS 仍使用独立的 S.Bus OUT 接口。禁止在设备分别供电时互接 5V。

## MAVLink 遥测协议

接收层支持 MAVLink 1/2、CRC Extra 验证与错帧恢复；发送层使用 MAVLink 2。标准消息用于心跳、PING、命令 ACK、电池和速度；测厚业务值使用 `NAMED_VALUE_FLOAT/INT`，A/B 扫波形使用 `DEBUG_FLOAT_ARRAY`。完整的 NX 双向协议和联调程序见 [NX UART 协议](docs/NX_UART_BRIDGE_PROTOCOL.md)。

## 虚拟机编译

本机已经安装 Android SDK 到 `/home/lpq/Android/Sdk`，工程包含 Gradle wrapper：

```bash
./gradlew testDebugUnitTest assembleDebug
```

调试 APK 输出到：

```text
app/build/outputs/apk/debug/app-debug.apk
```

当前 VMware 内未开放嵌套 VT-x/AMD-V 时，Android Emulator 只能使用很慢的 TCG 软件模拟。测试 AVD 因此默认使用 1280×720、2 核、1536 MB，并把演示刷新限制为 2 Hz；应用设计面仍会自动适配 MK32 的实际横屏分辨率。若系统反复提示“Emulator 无响应”，应关闭 VMware，勾选虚拟机处理器设置中的“虚拟化 Intel VT-x/EPT 或 AMD-V/RVI”，重新启动后确认 `/dev/kvm` 存在。

## 安装到 MK32

在 MK32 打开开发者模式和 USB 调试后，通过 USB 连接虚拟机，并把 USB 设备透传给虚拟机：

```bash
/home/lpq/Android/Sdk/platform-tools/adb devices
/home/lpq/Android/Sdk/platform-tools/adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> 当前实机固件中，ADB 数据口与内置 USB 集线器共用同一个 OTG 控制器。连接 USB 数据线后控制器会切换到 `peripheral` 模式，内置 CP2102 串口和 USB 以太网卡随即注销，`eth0` 消失，RTSP 视频因此无法访问。该固件拔线后通常不能自动切回 Host，需要断开 USB 数据线并重启一次；需要供电时使用独立供电口或仅充电线。应用会等待 `eth0` 获得 IPv4 后自动连接，不会在无网卡时反复创建播放器。

然后在 SIYI TX 中将数传连接设为 `UART`，飞控类型选 `PX4 / ArduPilot` 或 `Custom`，天空端与 STM32 的数传波特率设为一致。Android 应用侧按官方 SDK 定义读取 `/dev/ttyHS0`。

应用启动时会把 `/dev/ttyHS0` 明确配置并校验为 `115200 8N1 raw`，避免设备默认的 9600、行模式、回显或字符转换破坏 MAVLink 二进制帧。真机实时诊断日志：

```bash
adb logcat -v time -s Mk32Mavlink:D '*:S'
```

调试包可在不占用真实 UART 的情况下自动执行两轮虚拟测厚，用于检查从零计时、自动清屏、停表冻结和自动保存：

```bash
adb shell am force-stop com.climbwheel.mk32
adb shell am start -n com.climbwheel.mk32/.MainActivity --ez demo_wave_test true
```

## MK32 串口权限

普通 Android 第三方 APK 很可能没有直接读写 `/dev/ttyHS0` 的权限。如果 MK32 无法连接 UART：

```bash
adb shell ls -l /dev/ttyHS0
adb shell getenforce
```

不要长期用 `chmod 777` 或关闭 SELinux。正式方案应向 SIYI 获取 MK32 Datalink SDK、系统签名要求或串口权限白名单，再将 SDK 适配到 `TelemetrySource` 接口。现有 UI、协议解析和演示模式可以保留。

## 还需要确认的现场信息

进入硬件联调前，需要确定：MK32/固件版本、STM32 当前遥测协议、天空端 UART 电平、实际串口波特率、视频 RTSP 地址、屏幕实际分辨率，以及 SA 开关映射到哪个 SBUS 通道。

当前约240 ms端到端实测、相对早期版本的优化及当前代码保存方式见 [0.8.12优化对比](docs/VIDEO_0_8_12_COMPARISON.md)。
