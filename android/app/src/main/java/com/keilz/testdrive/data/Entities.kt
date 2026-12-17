package com.keilz.testdrive.data

import androidx.room.*

/** 路线 */
@Entity(tableName = "routes")
data class RouteEntity(
    @PrimaryKey(autoGenerate = true) val routeId: Long = 0,
    val name: String,
    val createdAt: Long
)

/** 路段 */
@Entity(tableName = "segments")
data class SegmentEntity(
    @PrimaryKey(autoGenerate = true) val segmentId: Long = 0,
    val routeId: Long,
    val type: String,              // STEADY / ACCEL
    val targetSpeedKmh: Float,
    val startMeter: Double,        // 里程起
    val endMeter: Double           // 里程止
)

/** 会话 */
@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val sessionId: Long = 0,
    val routeId: Long,
    val role: String,              // BASE / TRIAL
    val startTime: Long,
    val endTime: Long?,
    val status: String,            // RECORDING / PROCESSING / DONE
    val imuFile: String,           // IMU 二进制文件路径
    val pcmFile: String,           // 音频 PCM 文件路径
    val gpsFile: String,           // GPS 轨迹文件路径
    val trackFile: String = "",    // 航位推算轨迹文件路径（室内无 GPS 时用）
    val note: String = "",         // 用户备注（驾驶记录说明）
    val vehicle: String = ""       // 车型（胶囊标签，如"理想one""小米N90"）
)

/** 指标 */
@Entity(tableName = "metrics")
data class MetricEntity(
    @PrimaryKey(autoGenerate = true) val metricId: Long = 0,
    val sessionId: Long,
    val segmentId: Long,
    val dimension: String,         // FILTER / NVH / ACCEL
    val rmsVertical: Float,
    val ppVertical: Float,
    val bandE12: Float,
    val bandE1015: Float,
    val splDbA: Float,
    val t4080: Float,
    val vibSpectrum: String        // 三轴频谱 JSON 序列化
)

/** 对比结果（一个匹配路段一条记录） */
@Entity(tableName = "comparisons")
data class ComparisonEntity(
    @PrimaryKey(autoGenerate = true) val comparisonId: Long = 0,
    val baseSessionId: Long,
    val trialSessionId: Long,
    val segmentIndex: Int,         // 路段序号（0 起）
    val startMeter: Double,        // 路段起点里程（米）
    val endMeter: Double,          // 路段终点里程（米）
    val resultsJson: String,       // 该路段的指标集合 List<ComparisonResult> JSON
    val baseTrackJson: String = "",  // 该路段 base 轨迹点经纬度 JSON
    val trialTrackJson: String = "", // 该路段 trial 轨迹点经纬度 JSON
    val profileJson: String = "",  // 沿距离分窗特征序列 JSON（见 ProfileJson）
    val noiseSpectrumJson: String = "", // 1/3 倍频程噪声频谱 JSON（见 NoiseSpectrumJson）
    val createdAt: Long
)

/** 标签（可自由创建/删除，全局复用，如车型/驾驶员/路况/天气）。
 *  kind 区分：VEHICLE=车型（主标签库），GENERIC=通用附加标签（路况/天气/驾驶员等）。 */
@Entity(
    tableName = "tags",
    indices = [androidx.room.Index(value = ["name"], unique = true)]
)
data class TagEntity(
    @PrimaryKey(autoGenerate = true) val tagId: Long = 0,
    val name: String,
    val kind: String = KIND_GENERIC
) {
    companion object {
        const val KIND_VEHICLE = "VEHICLE"
        const val KIND_GENERIC = "GENERIC"
    }
}

/** 会话-标签关联（多对多；主 tag 存 sessions.vehicle，其余 tag 存这里） */
@Entity(
    tableName = "session_tags",
    primaryKeys = ["sessionId", "tagId"]
)
data class SessionTagEntity(
    val sessionId: Long,
    val tagId: Long
)
