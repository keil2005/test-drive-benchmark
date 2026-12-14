# Test Drive Benchmark

新车试驾对比 App —— 基准车 vs 试驾车的滤震 / NVH / 加速对比。

## 版本

- **当前版本**：Preview

## 功能

- 录制时不区分基准车 / 试驾车，统一记录，比对时任意两条记录可互选为基准与试驾
- 单地图叠加绘制两条轨迹（基准 + 试驾）
- 对比数据图形化，横坐标为路段距离，展示数据沿路段的分布
- 4 项特征对比：垂向 RMS、峰峰值、簧上能量、簧下能量
- 十字光标：移动光标同步各图读数 + 地图位置点
- 明暗双主题、首页品牌 hero 头、仪表盘图标

## 技术栈

- Kotlin + Jetpack Compose
- Room（本地数据持久化）
- WorkManager（后台数据处理）
- 前台 Service（传感器采集）
- 自研 DSP：Butterworth 带通滤波（2 阶 biquad）、Mahony AHRS 姿态解算、RMS²/峰峰值特征

## 目录结构

```
android/        Android 工程（Compose + Room + WorkManager）
m1_proto/       M1 原型脚本（加速度计时 / 姿态 / 端到端测试 / 配准）
*.md            需求规格书、架构设计草案
```
