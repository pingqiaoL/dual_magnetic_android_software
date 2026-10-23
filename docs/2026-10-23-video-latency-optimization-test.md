# 2026-10-23 安卓图传缓冲对照

本轮在 Ubuntu 虚拟机的 `test/camera_delay_optimize` 中生成隔离 APK，不修改正式应用源码。候选构建、34 项单元测试、安装、真实以太网播放和诊断日志采集均已完成。

结果摘要见机载仓库 `test/camera_delay_optimize/REPORT_2026-10-23.md`。安卓原始数据位于：

- `test/camera_delay/results/android_20261023_120807`：gentle90、6 Mbps。
- `test/camera_delay/results/android_20261023_121143`：gentle90、4 Mbps。
- `test/camera_delay/results/android_20261023_121545`：正式 0.8.10、4 Mbps 对照。
- `test/camera_delay/results/android_20261023_121943`：stable120、4 Mbps。

`android_20261023_120605` 因遥控器屏幕休眠，没有产生新播放统计，保留为无效轮次。

结论：正式 100/180 追帧策略的稳定性最好。降低阈值没有把稳态缓冲降到 100 ms 左右，反而频繁进入 10–60 ms 的短暂 BUFFERING；因此未把任何候选参数写回正式源码。测试结束后恢复备份的 0.8.10 APK。

候选生成示例：

```bash
cd ~/climb_wheel_software
python3 test/camera_delay_optimize/prepare_variant.py \
  --label gentle90 --target 90 --trigger 150 --hold 200 \
  --fast-buffer 300 --catch-speed 1.04 --fast-speed 1.10
cd test/camera_delay_optimize/workspaces/gentle90
./gradlew testDebugUnitTest assembleDebug --no-daemon
```

生成目录和原始结果已由测试目录的 `.gitignore` 规则排除；正式 `app/src` 与版本号未修改。
