# 当前安卓版本保存与视频优化对比

日期：2026-10-23。正式目录：`/home/lpq/climb_wheel_software`。App：**0.8.12，versionCode 27**。

## 当前实测

用户在恢复低延迟直连播放器后，同屏计时器测得端到端延迟约 **240 ms**。这是本次场景的单次近似观察，不是多次统计的中位数或P95，也不代表所有运动、光照和无线条件下都固定为240 ms。

对照：之前用户反馈约300 ms，此次约240 ms，按这两次观察计算约减少60 ms。两次场景和链路状态不完全受控，不能把60 ms全部归因于某一个算法。

当前参数：1920×1080 MJPEG采集60 FPS，1920×1080 H.264输出30 FPS，6000 kbit/s，GOP 10，baseline，无B帧，ultrafast、threads=2、sliced-threads=true；网络为RTSP/RTP/UDP。Orin Nano使用软件x264，不是NVENC。

## 相对早期版本的变化

| 环节 | 早期路径 | 当前实现 | 作用与边界 |
|---|---|---|---|
| 机载像素路径 | 解码→BGR→编码前再转I420 | 解码为I420后直接供编码；独立组件按需转BGR | 避免编码路径往返颜色转换，原图查看与视觉仍可订阅BGR |
| 采集/编码频率 | 采集与编码共用30 FPS | 采集60、编码30 FPS独立配置 | 增加可选择的新帧频率；不保证降低完整一帧周期，设备须支持60 FPS |
| 编码配置 | veryfast、GOP30 | ultrafast、2切片线程、GOP10、无B帧 | 减少编码等待并缩短关键帧恢复间隔；相同码率下需复测运动画质 |
| 原始帧排队 | 早期允许更多排队 | 最新帧槽、appsrc和编码前queue限1帧、旧帧过期丢弃 | 过载时丢旧，不通过积压来保帧数；此前部分版本已实施，此次合并保留 |
| 安卓正常播放 | Media3 RTSP播放调度 | 自有RTSP/RTP解析→MediaCodec→SurfaceView | 不经过Media3待播调度；直接路径与兼容回退需区别观察 |
| 硬件解码 | Qualcomm默认配置 | 启用经实机接受的低延迟配置 | 当前运行日志确认OMX.qcom.video.decoder.avc及decoder_low_latency=true |
| 丢包恢复 | 受损参考链可能继续解码 | 检测RTP缺包、丢弃受损链、等待IDR并请求RTCP PLI | 减少传播性花屏；丢包时可能短暂停顿，PLI恢复依赖服务端 |
| 兼容播放器 | 常规Media3缓冲 | 保留Media3和有限追帧作为失败回退 | 兼容路径有额外待播缓存，不能视为相同低延迟路径 |

## 为什么更新后曾回到300 ms

机载编码参数并未回退。当时Orin eth0无链路，App直连失败后切换为Media3。网线链路恢复后，AdaptiveVideoController未自动切回直连，日志出现约95～171 ms待播缓存。因此正式App包含相同直连代码，并不意味着每次启动都运行在直连路径。

重启App后已重新进入直连：

```text
DIRECT_READY ... decoder=OMX.qcom.video.decoder.avc decoder_low_latency=true
DIRECT_STATS ... packet_gaps=0 ... ingress_decode_avg_us≈20000 pending=0
```

约20 ms只覆盖接收/解码统计，包含的阶段以源码记时点为准；不是从摄像头曝光到屏幕的完整延迟。DIRECT_FIRST_FRAME的after_ms是启动耗时，也不能当作稳态端到端延迟。

**已知未修复项：网络故障后回退Media3，恢复网络后不会自动切回直连。**本次保存当前已验证版本，未额外修改此行为。临时恢复方法是确保机载RTSP运行、以太网正常后重启App。后续应区分网络连接失败与解码不兼容，避免单纯网络不可达触发永久兼容回退。

## 安卓测厚功能一并保存

SD的CH8高位（当前最上档约1950，阈值1750）开始轮次，其他档停止；RUN开始清空上一轮并从零计时，STOP保留曲线并按原逻辑保存有效CSV。实时数值按新鲜度显示，曲线只接收本轮新的THICKNESS；历史、缩放、取点与统计继续保留。该状态只控制安卓曲线/记录，未增加机构动作或更改机载manager默认启用策略。

## 代码、APK与保存方式

- 最新生产源码在根目录`app/`，不是仅存在于`test/camera_delay_optimize`。
- 正式构建`./gradlew testDebugUnitTest assembleDebug`通过，40项安卓测试无失败。
- 遥控器已安装0.8.12（27），本次拉取安装包并与正式构建APK执行SHA-256核对，相同后才认定二者一致。
- 当前APK SHA-256：`51b7967c44e9c13083053847bc4d67da2b00a0c7391edb6964b9fe07be099c68`。
- 当前正式源码、README和docs保存为本地Git提交。未推送远端；实验代码和原始采集日志不并入该正式提交。
- 在`/home/lpq/climbwheel_backups/`保存该提交的源码归档、当前APK与清单；不纳入私钥、local.properties、构建缓存或签名密钥。
- 提交号与归档校验值见备份目录中的`manifest.json`。运行`git log -1 --oneline`可查看当前保存点。

## 后续复测

固定同一摄像头模式、码率和播放器，先确认DIRECT_READY，再同框拍摄源计时器与遥控画面，重复采样记录中位数/P95。同步记录运动时花屏、丢包与PLI计数；先排除回退路径，再比较240 ms附近的波动，不能只凭一次照片宣称稳定低于200 ms。
