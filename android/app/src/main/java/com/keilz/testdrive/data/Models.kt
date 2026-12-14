package com.keilz.testdrive.data

/**
 * 采集层统一采样数据结构（对应架构草案 §5 数据契约）。
 * 时间戳统一用 elapsedRealtimeNanos。
 */
data class ImuSample(
    val tNs: Long,                                    // elapsedRealtimeNanos
    val ax: Float, val ay: Float, val az: Float,      // 加速度 m/s²
    val gx: Float, val gy: Float, val gz: Float       // 角速度 rad/s
)

data class GpsFix(
    val tNs: Long,
    val lat: Double,
    val lon: Double,
    val vKmh: Float,                                   // 速度 km/h
    val headingDeg: Float                              // 航向
)

/** 特征提取输出（对齐架构草案 §5） */
data class FeatureSet(
    val segmentId: String,
    val rmsVertical: Float,        // 稳态路面加权 RMS
    val ppVertical: Float,         // 冲击事件峰峰值
    val bandE12: Float,            // 簧上 1-2Hz 能量
    val bandE1015: Float,          // 簧下 10-15Hz 能量
    val splDbA: Float,             // A 计权声压级（相对值）
    val vibSpectrum3Axis: FloatArray, // 三轴振动频谱
    val t4080: Float               // 40->80 耗时（秒）
)

/** 对比结果（对齐架构草案 §5） */
enum class Dimension { FILTER, NVH, ACCEL }

data class ComparisonResult(
    val dimension: Dimension,
    val metric: String,
    val base: Float,
    val trial: Float,
    val delta: Float,
    val sigma: Float,
    val significant: Boolean,       // |Δ| > 2σ
    val better: Boolean?            // 试驾车是否更优（null=相当）
)
