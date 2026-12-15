# MK32 ↔ ORIN-NX 双向 MAVLink 协议

> 0.8.15 起，安卓测厚轮次由本地 SDK 的 CH10（SF 下档）决定。Orin 等待 C 板到位后发送 `THICKNESS`。`MEAS_RUN` 保留协议解析，App 串口接收层以 SF 状态控制记录。本文的测厚命令和 `MEAS_RUN` 字段用于描述协议约定。当前行为见 [开发指南](DEVELOPMENT_GUIDE.md)。

当前版本的完整实现说明与已知兼容限制见 [开发文档](DEVELOPMENT_GUIDE.md)。本文描述对端联调约定，简洁界面不再逐项显示早期版本的全部链路诊断文字。

## 1. 链路与安全边界

```text
MK32 Android 应用
  │ /dev/ttyHS0，MAVLink 2，115200 8N1
  ▼
MK32 地面端 ⇄ 无线数传 ⇄ 天空端 UART
                              │
                              ▼
                         ORIN-NX 上位机
                              │ 双向 UART / ROS 2 bridge
                              ▼
                            STM32

MK32 SA 拨杆 ──无线遥控──> 天空端 S.Bus OUT ──100000 8E2──> STM32
```

- UART/MAVLink：测厚装置启停、校零、状态、厚度和波形。
- SA/SBUS：车辆解锁和硬件急停。Android 不得通过 UART 解锁车辆。
- NX 是 UART/MAVLink 与 STM32 业务协议之间的唯一桥接端。

## 2. MAVLink 地址

| 节点 | system id | component id |
|---|---:|---:|
| MK32 Android GCS | 255 | 190 (`MAV_COMP_ID_MISSIONPLANNER`) |
| ORIN-NX bridge | 1 | 191 (`MAV_COMP_ID_ONBOARD_COMPUTER`) |

第一阶段统一使用 MAVLink 2。MK32 内部 `/dev/ttyHS0` 固定为 115200；天空端外接 NX 的 UART 也设置为 115200、8N1。

## 3. 链路检测

| 消息 | 方向 | 周期/超时 | 作用 |
|---|---|---|---|
| `HEARTBEAT` | MK32 → NX | 1 Hz | NX 判断地面应用在线 |
| `HEARTBEAT` | NX → MK32 | 1 Hz；3.5 s 超时 | 刷新机载心跳时间，互联就绪还需车辆反馈等条件 |
| `PING` | MK32 → NX → MK32 | 2 s | 确认上行、下行均正常；当前未单独实现 5 s 应答超时状态显示 |
| `NAMED_VALUE_INT STM_LINK` | NX → MK32 | 1 Hz；3.5 s 超时 | NX 报告 STM32 数据链路状态 |

收到目标地址为 `0/0` 的 `PING` 请求后，NX 必须原样返回 `time_usec` 和 `seq`，并把 `target_system/target_component` 设置为请求方 `255/190`。

## 4. 车辆三态

自 0.8.17 起使用有效期内的 VEH_STATE 字段判断车辆状态。Orin 机载计算机的心跳只提供链路和故障信息。HEARTBEAT 与 VEH_STATE 均需在 3.5 秒内更新。STM_LINK 如果已发送也必须保持有效且在线。遥控通道失效时显示红色闭锁（点击可确认状态是否未知）。

| value | UI 状态 |
|---:|---|
| 0 | 异常 |
| 1 | 待解锁 |
| 2 | 已解锁 |

收到 `HEARTBEAT.system_status >= MAV_STATE_CRITICAL (5)` 时更新为异常；当前该状态不是锁存值，后续 VEH_STATE 仍可覆盖，NX 应保证两种消息一致。NX 应从 STM32 的 SBUS/SA 判定结果读取车辆状态，不能根据 Android 按钮推测解锁状态。

## 5. 测厚控制命令

MK32 使用 `COMMAND_LONG`，目标为 `1/191`：

| 命令 | MAV_CMD | 行为 |
|---|---:|---|
| 开始测量 | `MAV_CMD_USER_1` / 31010 | NX 转发给测厚管理节点/STM32 |
| 停止测量 | `MAV_CMD_USER_2` / 31011 | NX 停止测厚任务 |
| 校零 | `MAV_CMD_USER_3` / 31012 | NX 执行测厚传感器校零 |

NX 必须返回同一 command id 的 `COMMAND_ACK`。只有 NX 已接受业务操作后才返回 `MAV_RESULT_ACCEPTED (0)`；不支持、忙、参数错误或执行失败必须返回相应错误。MK32 在约 900 ms 内没有收到 ACK 会重发，最多发送 3 次（首次 + 2 次重发），`confirmation` 依次为 0、1、2。

START/STOP/ZERO 只作用于测厚装置，不改变车辆解锁状态。

## 6. STM32 与测厚数据

NX 向 MK32 转发：

- `THICKNESS`、`THICK_MAX`、`THICK_MIN`、`THICK_AVG`
- `MEAS_READY` 为可选的就绪状态，1 表示到位，0 撤销就绪。收到过此字段后，3.5 秒未刷新会暂停接纳新点。有效点还需 SF 启用、通道有效且 THICKNESS 的接收时间不早于最近一次就绪。旧端由 Orin 保证只发送探头就绪后的有效数据。
- `MEAS_RUN`、`SCAN_SIDE`、`FAULT`、`VEH_BATT`、`SPEED`
- `WAVE_A`、`WAVE_B` (`DEBUG_FLOAT_ARRAY`)
- `STM_LINK=1/0`

NX 在 3.5 秒内未收到 STM32 有效数据时必须发送 `STM_LINK=0`；恢复后发送 `STM_LINK=1`。不能在 STM32 断线时继续重复旧测量值。

## 7. NX 联调程序

先把仓库中的 `tools/nx_mavlink_smoke_test.py` 复制到 ORIN-NX。确认 NX 串口设备名后运行：

```bash
python3 nx_mavlink_smoke_test.py /dev/ttyUSB0 --baud 115200 --vehicle-state locked
```

0.8.21 缺少车辆反馈时显示红色闭锁（点击可确认状态是否未知）。点击查看原因。视频独立显示。NX 下行/双向与 STM32 的详细诊断通过日志和遥测字段核对，不再分别占用主界面。若从保留的动作接口触发开始/停止/校零，NX 终端应输出对应命令及 `ACK accepted`。当前简洁 UI 未显示早期的全部控制按钮；该脚本也不发送真实 THICKNESS。

断开 NX 下行后，心跳或车辆反馈达到 3.5 秒未刷新时应为红色闭锁（点击可确认状态是否未知）。收到过 STM_LINK 时，客户端单独核对该字段的时间戳和在线值。其他业务值不能代替 STM_LINK 刷新。锁梁打开表示已解锁，颜色表示车辆及通信状态。

## 8. 真机检查

MK32：

```bash
adb shell ls -l /dev/ttyHS0
adb shell getenforce
adb shell logcat | grep -E 'climbwheel|ttyHS0'
```

ORIN-NX：

```bash
ls -l /dev/ttyUSB* /dev/ttyTHS* 2>/dev/null
stty -F /dev/ttyUSB0 115200 cs8 -cstopb -parenb -ixon -ixoff
```

关闭 UniGCS/QGC 等可能占用同一串口的应用。正式部署不要使用 `chmod 777` 或关闭 SELinux；MK32 串口权限应通过 SIYI SDK、系统签名或厂商白名单解决。
