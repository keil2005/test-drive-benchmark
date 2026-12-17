# Test Drive Benchmark

新车试驾对比 App —— 基准车 vs 试驾车的滤震 / NVH / 加速对比。

## 截图

| 首页 | 雷达图 | 地图轨迹 | 数据分布 |
|------|--------|----------|----------|
| ![首页](docs/screenshots/home.png) | ![雷达图](docs/screenshots/radar.png) | ![地图轨迹](docs/screenshots/map.jpg) | ![数据分布](docs/screenshots/profile.png) |

## 版本

- **当前版本**：Preview

## 功能

- 录制时不区分基准车 / 试驾车，统一记录，比对时任意两条记录可互选为基准与试驾
- 驾驶记录按日期折叠为抽屉，记录可编辑备注 / 删除
- 标签（胶囊）系统：车型标签（主标签，可新建）+ 附加标签（路况 / 天气 / 驾驶员等，多选），不区分基准与试驾
- 一次对比产出单条合并报告：多匹配路段按里程加权聚合，不再按路段拆分
- 雷达图双车包络对比（滤震 / NVH / 加速），结论与雷达图同口径（全维度综合判定）
- 单地图叠加绘制两条轨迹（基准 + 试驾），无光标显示全貌、点选数据分布图后自动放大 3 倍居中定位
- 数据沿里程分布图：垂向 RMS / 峰峰值 / 簧上能量 / 簧下能量，十字光标同步读数 + 地图定位
- 1/3 倍频程噪声频谱对比，标注不适频段
- 明暗双主题

## 技术栈

- Kotlin + Jetpack Compose
- Room（本地数据持久化）
- WorkManager（后台数据处理）
- 前台 Service（传感器采集）
- osmdroid（OSM 在线瓦片地图 + 轨迹叠加）
- 自研 DSP：Butterworth 带通滤波（2 阶 biquad）、Mahony AHRS 姿态解算、RMS²/峰峰值特征

## 目录结构

```
android/        Android 工程（Compose + Room + WorkManager）
m1_proto/       M1 原型脚本（加速度计时 / 姿态 / 端到端测试 / 配准）
docs/           截图等资源
*.md            需求规格书、架构设计草案
```
