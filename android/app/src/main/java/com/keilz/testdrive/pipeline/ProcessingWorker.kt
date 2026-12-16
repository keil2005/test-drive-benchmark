package com.keilz.testdrive.pipeline

import android.content.Context
import androidx.work.*
import com.keilz.testdrive.data.*
import com.keilz.testdrive.dsp.AudioDsp
import com.keilz.testdrive.dsp.Dsp
import com.keilz.testdrive.dsp.MahonyAHRS
import com.keilz.testdrive.dsp.ScoringEngine
import com.keilz.testdrive.dsp.StaticCalibration
import kotlinx.coroutines.runBlocking
import java.io.DataInputStream
import java.io.File
import kotlin.math.sqrt

/**
 * 离线处理管线（M4，WorkManager）。
 * 两车 GPS 轨迹做方向感知的空间匹配，切出重叠路段；所有匹配路段按里程加权
 * 聚合成整体特征，落库**一条** ComparisonEntity（一次对比 = 一对车 = 一张报告卡）。
 */
class ProcessingWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    override fun doWork(): Result {
        val baseSessionId = inputData.getLong("baseSessionId", -1)
        val trialSessionId = inputData.getLong("trialSessionId", -1)
        if (baseSessionId < 0 || trialSessionId < 0) return Result.failure()

        val dao = AppDatabase.get(applicationContext).appDao()

        return try {
            android.util.Log.i("ProcessingWorker", "开始比对 base=$baseSessionId trial=$trialSessionId")
            val base = runBlocking { dao.getSession(baseSessionId) } ?: return Result.failure()
            val trial = runBlocking { dao.getSession(trialSessionId) } ?: return Result.failure()

            // 1. 读原始数据
            val (baseAccel, baseGyro) = ImuReader.read(File(base.imuFile))
            val (trialAccel, trialGyro) = ImuReader.read(File(trial.imuFile))
            val baseGps = GpsReader.read(File(base.gpsFile))
            val trialGps = GpsReader.read(File(trial.gpsFile))
            android.util.Log.i("ProcessingWorker",
                "读取完成 baseAccel=${baseAccel.size} baseGyro=${baseGyro.size} baseGps=${baseGps.size} trialAccel=${trialAccel.size} trialGps=${trialGps.size}")

            // 2. 空间位置匹配路段（以较短轨迹为参照，按固定里程切段，用最近邻找对应区间）
            val matched = matchSegments(baseGps, trialGps)
            android.util.Log.i("ProcessingWorker", "匹配路段数=${matched.size}")
            if (matched.isEmpty()) {
                // 无空间匹配路段（如室内无 GPS 或路线完全不重叠），退化为整段比对
                return fallbackWholeSession(dao, base, trial, baseAccel, baseGyro,
                    trialAccel, trialGyro, File(base.gpsFile), File(trial.gpsFile),
                    File(base.pcmFile), File(trial.pcmFile))
            }

            // 声压级（NVH）是整段环境量，整段只算一次，各路段共享（避免每段读一遍大 PCM）
            android.util.Log.i("ProcessingWorker", "开始算声压级 basePcm=${File(base.pcmFile).length()}B trialPcm=${File(trial.pcmFile).length()}B")
            val t0 = System.currentTimeMillis()
            val baseSpl = AudioDsp.aWeightedDb(File(base.pcmFile))
            val trialSpl = AudioDsp.aWeightedDb(File(trial.pcmFile))
            android.util.Log.i("ProcessingWorker", "声压级完成 baseSpl=$baseSpl trialSpl=$trialSpl 耗时${System.currentTimeMillis() - t0}ms")

            // 噪声频谱（1/3 倍频程，20Hz-20kHz，整段算一次各路段共享）
            val t1 = System.currentTimeMillis()
            val noiseSpectrumJson = buildNoiseSpectrum(File(base.pcmFile), File(trial.pcmFile))
            android.util.Log.i("ProcessingWorker", "噪声频谱完成 耗时${System.currentTimeMillis() - t1}ms")

            // 3. 逐匹配路段切 IMU 算特征，再按里程加权聚合成整体，落单条 ComparisonEntity
            //    （一次对比 = 一对车 = 一张报告卡，多路段合并，避免数据碎片化）
            val now = System.currentTimeMillis()
            val allBasePoints = mutableListOf<GpsFix>()
            val allTrialPoints = mutableListOf<GpsFix>()
            val profilePoints = mutableListOf<ProfileJson.ProfilePoint>()
            // 路段级特征累积器（按里程加权，base 与 trial 各自独立累积）
            var totalMeters = 0.0
            var baseSumRms2 = 0.0        // base 加权 RMS²
            var trialSumRms2 = 0.0       // trial 加权 RMS²
            var baseMaxPp = 0f
            var trialMaxPp = 0f
            var baseSumE12 = 0.0
            var trialSumE12 = 0.0
            var baseSumE1015 = 0.0
            var trialSumE1015 = 0.0
            var profileMeterOffset = 0.0

            for ((i, seg) in matched.withIndex()) {
                android.util.Log.i("ProcessingWorker", "路段$i 开始切特征 baseNs=[${seg.baseStartNs},${seg.baseEndNs}] trialNs=[${seg.trialStartNs},${seg.trialEndNs}]")
                val segMeters = seg.endMeter - seg.startMeter
                val bF = extractSegmentFeatures(baseAccel, baseGyro, seg.baseStartNs, seg.baseEndNs, baseSpl)
                val tF = extractSegmentFeatures(trialAccel, trialGyro, seg.trialStartNs, seg.trialEndNs, trialSpl)

                // 累积轨迹点（按序拼接所有匹配路段）
                allBasePoints.addAll(seg.basePoints)
                allTrialPoints.addAll(seg.trialPoints)

                // 里程加权聚合特征（权重 = 路段里程，两车独立）
                val w = segMeters.coerceAtLeast(0.0)
                totalMeters += w
                baseSumRms2 += w * bF.rmsVertical * bF.rmsVertical
                trialSumRms2 += w * tF.rmsVertical * tF.rmsVertical
                if (bF.ppVertical > baseMaxPp) baseMaxPp = bF.ppVertical
                if (tF.ppVertical > trialMaxPp) trialMaxPp = tF.ppVertical
                baseSumE12 += w * bF.bandE12
                trialSumE12 += w * tF.bandE12
                baseSumE1015 += w * bF.bandE1015
                trialSumE1015 += w * tF.bandE1015

                // 沿距离剖面：按段内里程偏移累加，拼成整条（跨越多个路段）
                val segProfile = buildProfile(seg, baseAccel, baseGyro, trialAccel, trialGyro)
                if (segProfile.isNotBlank()) {
                    val parsed = ProfileJson.parse(segProfile)
                    for (p in parsed) {
                        profilePoints.add(p.copy(meter = p.meter + profileMeterOffset))
                    }
                    profileMeterOffset += segMeters
                }

                android.util.Log.i("ProcessingWorker", "路段$i 特征提取完成（里程=%.1fm）".format(segMeters))
            }

            // 聚合出整体 FeatureSet（base 与 trial 各自独立：rms 加权均方根，band 加权均值，pp 取全程最大）
            val aggB = FeatureSet("",
                rmsVertical = if (totalMeters > 0) sqrt(baseSumRms2 / totalMeters).toFloat() else 0f,
                ppVertical = baseMaxPp,
                bandE12 = if (totalMeters > 0) (baseSumE12 / totalMeters).toFloat() else 0f,
                bandE1015 = if (totalMeters > 0) (baseSumE1015 / totalMeters).toFloat() else 0f,
                splDbA = baseSpl,
                vibSpectrum3Axis = FloatArray(0),
                t4080 = -1f)
            val aggT = FeatureSet("",
                rmsVertical = if (totalMeters > 0) sqrt(trialSumRms2 / totalMeters).toFloat() else 0f,
                ppVertical = trialMaxPp,
                bandE12 = if (totalMeters > 0) (trialSumE12 / totalMeters).toFloat() else 0f,
                bandE1015 = if (totalMeters > 0) (trialSumE1015 / totalMeters).toFloat() else 0f,
                splDbA = trialSpl,
                vibSpectrum3Axis = FloatArray(0),
                t4080 = -1f)

            // 整体评分
            val results = scoreFeatures(aggB, aggT)
            val baseTrackJson = SegmentTrack.serialize(allBasePoints)
            val trialTrackJson = SegmentTrack.serialize(allTrialPoints)
            val profileJson = ProfileJson.serialize(profilePoints)

            android.util.Log.i("ProcessingWorker", "聚合完成：${matched.size} 路段 -> 1 条对比，总里程=%.1fm".format(totalMeters))
            runBlocking {
                dao.insertComparison(ComparisonEntity(
                    baseSessionId = baseSessionId,
                    trialSessionId = trialSessionId,
                    segmentIndex = 0,
                    startMeter = 0.0,
                    endMeter = totalMeters,
                    resultsJson = ResultsJson.serialize(results),
                    baseTrackJson = baseTrackJson,
                    trialTrackJson = trialTrackJson,
                    profileJson = profileJson,
                    noiseSpectrumJson = noiseSpectrumJson,
                    createdAt = now
                ))
            }

            // 5. 更新会话状态
            runBlocking {
                dao.updateSession(base.copy(status = "DONE"))
                dao.updateSession(trial.copy(status = "DONE"))
            }

            Result.success()
        } catch (e: Throwable) {
            val stack = android.util.Log.getStackTraceString(e)
            android.util.Log.e("ProcessingWorker", "比对失败: ${e.javaClass.name}: ${e.message}\n$stack")
            // 写入文件，便于 adb 拉取诊断
            try {
                File(applicationContext.filesDir, "process_error.log").writeText(
                    "${e.javaClass.name}: ${e.message}\n$stack")
            } catch (_: Throwable) {}
            Result.failure()
        }
    }

    /** 计算 base/trial 的 1/3 倍频程噪声频谱，序列化为 JSON（空则返回空串） */
    private fun buildNoiseSpectrum(basePcm: File, trialPcm: File): String {
        val baseDb = com.keilz.testdrive.dsp.AudioSpectrum.thirdOctaveDb(basePcm)
        val trialDb = com.keilz.testdrive.dsp.AudioSpectrum.thirdOctaveDb(trialPcm)
        if (baseDb.isEmpty() || trialDb.isEmpty()) return ""
        val centers = com.keilz.testdrive.dsp.AudioSpectrum.BAND_CENTERS
        val bands = mutableListOf<NoiseSpectrumJson.Band>()
        for (i in centers.indices) {
            // 两侧都是静音底（-120）则跳过，避免画一条贴底的平线
            if (baseDb[i] <= -119.0 && trialDb[i] <= -119.0) continue
            bands.add(NoiseSpectrumJson.Band(centers[i], baseDb[i], trialDb[i]))
        }
        if (bands.isEmpty()) return ""
        return NoiseSpectrumJson.serialize(bands)
    }

    /** 无有效路段时的兜底：整段比对（室内无 GPS） */
    private fun fallbackWholeSession(
        dao: AppDao, base: SessionEntity, trial: SessionEntity,
        baseAccel: List<ImuReader.ImuFrame>, baseGyro: List<ImuReader.ImuFrame>,
        trialAccel: List<ImuReader.ImuFrame>, trialGyro: List<ImuReader.ImuFrame>,
        baseGpsFile: File, trialGpsFile: File, basePcmFile: File, trialPcmFile: File
    ): Result {
        val baseSpl = AudioDsp.aWeightedDb(basePcmFile)
        val trialSpl = AudioDsp.aWeightedDb(trialPcmFile)
        val noiseSpectrumJson = buildNoiseSpectrum(basePcmFile, trialPcmFile)
        val bF = extractSegmentFeatures(baseAccel, baseGyro, Long.MIN_VALUE, Long.MAX_VALUE, baseSpl)
        val tF = extractSegmentFeatures(trialAccel, trialGyro, Long.MIN_VALUE, Long.MAX_VALUE, trialSpl)
        val results = scoreFeatures(bF, tF)
        runBlocking {
            dao.insertComparison(ComparisonEntity(
                baseSessionId = base.sessionId,
                trialSessionId = trial.sessionId,
                segmentIndex = 0,
                startMeter = 0.0,
                endMeter = 0.0,
                resultsJson = ResultsJson.serialize(results),
                baseTrackJson = "",
                trialTrackJson = "",
                profileJson = "",
                noiseSpectrumJson = noiseSpectrumJson,
                createdAt = System.currentTimeMillis()
            ))
            dao.updateSession(base.copy(status = "DONE"))
            dao.updateSession(trial.copy(status = "DONE"))
        }
        return Result.success()
    }

    /** 一个匹配路段（含两车各自的时间范围 + 轨迹经纬度点） */
    private data class Segment(
        val baseStartNs: Long,
        val baseEndNs: Long,
        val trialStartNs: Long,
        val trialEndNs: Long,
        val startMeter: Double,
        val endMeter: Double,
        val basePoints: List<GpsFix>,
        val trialPoints: List<GpsFix>
    )

    /**
     * 方向感知的路段匹配（GPS 空间 + 行驶方向双条件）。
     *
     * 旧版只做空间最近邻，会把「反向行驶的同一条路」误判为同路段——比对结果全错。
     * 这里在空间匹配基础上叠加行驶方向一致性判断：
     * 1. 以较短轨迹为参照，逐点算其到另一条轨迹的最近距离 gap[i] + 最近点索引；
     * 2. 逐点算参照点的切线方向 vs 另一条轨迹最近点的切线方向，方向差 < DIR_TOLERANCE 记「同向」；
     * 3. 在空间连续区间内，只保留「方向一致」的连续子段，反向子段被自然切掉；
     * 4. 子段里程过短（< MIN_MATCH_METERS）视为噪声丢弃。
     *
     * 方向用「轨迹切线方位角」（相邻 GPS 点连线方位角），不用 GPS 自带 bearing——
     * 低速/静止时 GPS bearing 不可靠（常返回 0），切线方向更稳。
     *
     * @return 按参照轨迹行进顺序排列的、同向匹配路段列表
     */
    private fun matchSegments(baseGps: List<GpsFix>, trialGps: List<GpsFix>): List<Segment> {
        val base = baseGps.filter { it.lat != 0.0 || it.lon != 0.0 }
        val trial = trialGps.filter { it.lat != 0.0 || it.lon != 0.0 }
        if (base.size < 2 || trial.size < 2) return emptyList()

        val baseLen = arcLength(base)
        val trialLen = arcLength(trial)
        if (baseLen < MIN_MATCH_METERS || trialLen < MIN_MATCH_METERS) return emptyList()

        // 以较短轨迹为参照，较长轨迹用最近邻投影
        val trialIsRef = trialLen <= baseLen
        val ref = if (trialIsRef) trial else base
        val other = if (trialIsRef) base else trial

        // 1. 逐点算：最近点索引 + 距离 + 方向一致性
        val refCum = cumulative(ref)
        val n = ref.size
        val gap = DoubleArray(n)
        val nearest = IntArray(n)
        val sameDir = BooleanArray(n)
        for (i in 0 until n) {
            val ni = nearestIndex(other, ref[i].lat, ref[i].lon)
            nearest[i] = ni
            gap[i] = haversine(ref[i].lat, ref[i].lon, other[ni].lat, other[ni].lon)
            val dr = tangentDirection(ref, i)
            val do_ = tangentDirection(other, ni)
            sameDir[i] = dr != null && do_ != null && angDiff(dr, do_) < DIR_TOLERANCE_DEG
        }

        // 2. 在空间连续区间内，切出方向一致的连续子段
        val segments = mutableListOf<Segment>()
        var i = 0
        while (i < n) {
            if (gap[i] > MATCH_GAP_METERS) { i++; continue }
            // 空间连续区间 [i, j)
            var j = i
            while (j < n && gap[j] <= MATCH_GAP_METERS) j++

            // 区间内方向一致的连续子段
            var k = i
            while (k < j) {
                if (!sameDir[k]) { k++; continue }
                var m = k
                while (m < j && sameDir[m]) m++
                // 方向一致子段 [k, m)
                if (m - k >= 2) {
                    val sliceStartMeter = refCum[k]
                    val sliceEndMeter = refCum[m - 1]
                    val sliceLen = sliceEndMeter - sliceStartMeter
                    if (sliceLen >= MIN_MATCH_METERS) {
                        val sIdx = nearest[k]
                        val eIdx = nearest[m - 1]
                        val lo = minOf(sIdx, eIdx)
                        val hi = maxOf(sIdx, eIdx)
                        if (hi - lo >= 1) {
                            val refSlice = ref.subList(k, m)
                            val otherSlice = other.subList(lo, hi + 1)
                            val (basePts, trialPts) =
                                if (trialIsRef) otherSlice to refSlice else refSlice to otherSlice
                            segments.add(Segment(
                                baseStartNs = basePts.first().tNs,
                                baseEndNs = basePts.last().tNs,
                                trialStartNs = trialPts.first().tNs,
                                trialEndNs = trialPts.last().tNs,
                                startMeter = sliceStartMeter,
                                endMeter = sliceEndMeter,
                                basePoints = basePts,
                                trialPoints = trialPts
                            ))
                        }
                    }
                }
                k = m
            }
            i = j
        }
        return segments
    }

    /** 轨迹点 i 的切线方位角（度，0..360）：用前后点连线，避免单点抖动 */
    private fun tangentDirection(pts: List<GpsFix>, i: Int): Double? {
        return when {
            i > 0 && i < pts.size - 1 -> bearing(pts[i - 1], pts[i + 1])
            i == 0 && pts.size > 1 -> bearing(pts[0], pts[1])
            i == pts.size - 1 && pts.size > 1 -> bearing(pts[pts.size - 2], pts[pts.size - 1])
            else -> null
        }
    }

    /** a->b 的方位角（度，0..360） */
    private fun bearing(a: GpsFix, b: GpsFix): Double {
        val dLon = Math.toRadians(b.lon - a.lon)
        val y = Math.sin(dLon) * Math.cos(Math.toRadians(b.lat))
        val x = Math.cos(Math.toRadians(a.lat)) * Math.sin(Math.toRadians(b.lat)) -
            Math.sin(Math.toRadians(a.lat)) * Math.cos(Math.toRadians(b.lat)) * Math.cos(dLon)
        return (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0
    }

    /** 两个方位角的夹角（度，0..180） */
    private fun angDiff(a: Double, b: Double): Double {
        val d = Math.abs(a - b) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }

    /** 弧长参数化：返回与输入等长的累计里程数组 */
    private fun cumulative(pts: List<GpsFix>): DoubleArray {
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size) {
            cum[i] = cum[i - 1] + haversine(pts[i - 1].lat, pts[i - 1].lon,
                pts[i].lat, pts[i].lon)
        }
        return cum
    }

    private fun arcLength(pts: List<GpsFix>): Double {
        val cum = cumulative(pts)
        return cum[cum.size - 1]
    }

    /** 在轨迹中找距 (lat,lon) 最近的点索引（线性扫描，数据量小可接受） */
    private fun nearestIndex(pts: List<GpsFix>, lat: Double, lon: Double): Int {
        var best = -1
        var bestD = Double.MAX_VALUE
        for (i in pts.indices) {
            val d = haversine(lat, lon, pts[i].lat, pts[i].lon)
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        return best
    }

    /** 切该路段 IMU 数据并提取特征（splDbA 由外部整段算好传入，路段级共享） */
    private fun extractSegmentFeatures(
        accel: List<ImuReader.ImuFrame>,
        gyro: List<ImuReader.ImuFrame>,
        startNs: Long,
        endNs: Long,
        splDbA: Float
    ): FeatureSet {
        // 按时间范围切加速度（tNs 单调递增，用二分定位起止索引，避免全量 filter）
        val aSeg = sliceByTime(accel, startNs, endNs)
        val gSeg = sliceByTime(gyro, startNs, endNs)
        android.util.Log.i("ProcessingWorker", "切帧 aSeg=${aSeg.size} gSeg=${gSeg.size} (总accel=${accel.size})")

        if (aSeg.isEmpty()) {
            return FeatureSet("", 0f, 0f, 0f, 0f, -120f, FloatArray(0), -1f)
        }

        // 实测 IMU 采样率：从时间戳序列推算（硬件标称 200Hz 实际约 253Hz，硬编码会导致 Mahony 姿态漂移）
        val fs = measureSampleRate(aSeg)
        android.util.Log.i("ProcessingWorker", "实测 IMU 采样率 = %.1f Hz".format(fs))

        // 静止标定（前 2 秒）
        val calibSamples = aSeg.take(400).map { doubleArrayOf(it.x, it.y, it.z) }
        val q0 = StaticCalibration.calibrate(calibSamples)
        val ahrs = MahonyAHRS(kp = 1.0, sampleRate = fs)
        ahrs.setQuaternion(q0[0], q0[1], q0[2], q0[3])

        // 预分配原始数组，避免 ArrayList<Double> 装箱 + 逐元素扩容
        val n = aSeg.size
        val vertical = DoubleArray(n)
        val horizontal = DoubleArray(n)
        val world = DoubleArray(3) // 复用的投影缓冲区，零分配

        for (i in 0 until n) {
            val a = aSeg[i]
            val g = if (i < gSeg.size) gSeg[i] else ImuReader.ImuFrame(0, 0.0, 0.0, 0.0)
            ahrs.update(g.x, g.y, g.z, a.x, a.y, a.z)
            ahrs.projectToWorldInline(a.x, a.y, a.z, world)
            vertical[i] = world[2]
            horizontal[i] = sqrt(world[0] * world[0] + world[1] * world[1])
            if (i > 0 && i % 50000 == 0) {
                android.util.Log.i("ProcessingWorker", "AHRS进度 $i/$n")
            }
        }

        val rmsVertical = Dsp.rms(vertical).toFloat()
        val ppVertical = Dsp.peakToPeak(vertical).toFloat()
        val bandE12 = Dsp.bandEnergy(vertical, fs, 1.0, 2.0).toFloat()
        val bandE1015 = Dsp.bandEnergy(vertical, fs, 10.0, 15.0).toFloat()

        // 40->80 计时：需要 GPS 速度，此处路段级不做（用整段 GPS 在 fallback 才有意义）
        // 简化：路段级 t4080 由速度曲线估算（无 GPS 速度时置 -1）
        val t4080 = -1f

        return FeatureSet(
            segmentId = "",
            rmsVertical = rmsVertical,
            ppVertical = ppVertical,
            bandE12 = bandE12,
            bandE1015 = bandE1015,
            splDbA = splDbA,
            vibSpectrum3Axis = FloatArray(0),
            t4080 = t4080
        )
    }

    /**
     * 从 IMU 时间戳序列实测采样率（Hz）。
     * 取首尾时间差 / 帧数，稳健估计（中位数间隔更抗抖动，但首尾差已足够）。
     * 兜底：帧数不足或时间戳异常时回退标称 200Hz。
     */
    private fun measureSampleRate(frames: List<ImuReader.ImuFrame>): Double {
        if (frames.size < 10) return 200.0
        val dtNs = (frames.last().tNs - frames.first().tNs).toDouble()
        if (dtNs <= 0.0) return 200.0
        val fs = (frames.size - 1) * 1e9 / dtNs
        // 合理的 IMU 采样率范围（10~1000Hz），异常则回退标称值
        return if (fs in 10.0..1000.0) fs else 200.0
    }

    /**
     * 沿距离分窗特征序列：把匹配路段按固定距离（PROFILE_WINDOW_METERS）切成窗口，
     * 每窗算 base/trial 各 4 项核心特征（垂向RMS/峰峰值/簧上/簧下能量），
     * 横轴为里程，用于观察数据沿路段的分布。
     *
     * 以较短轨迹为里程参照（0..refLen 均匀分窗）；base/trial 各自按自己的轨迹
     * 累计里程把 [m0,m1] 映射到 tNs 范围，切 IMU 算特征。姿态用贯穿路段的连续
     * AHRS 跟踪（每个轨迹一个实例，随窗口顺序推进，避免每窗重新标定跳变）。
     */
    private fun buildProfile(
        seg: Segment,
        baseAccel: List<ImuReader.ImuFrame>,
        baseGyro: List<ImuReader.ImuFrame>,
        trialAccel: List<ImuReader.ImuFrame>,
        trialGyro: List<ImuReader.ImuFrame>
    ): String {
        val basePts = seg.basePoints
        val trialPts = seg.trialPoints
        if (basePts.size < 2 || trialPts.size < 2) return ""

        val baseCum = cumulativeMeters(basePts)
        val trialCum = cumulativeMeters(trialPts)
        val baseLen = baseCum[baseCum.size - 1]
        val trialLen = trialCum[trialCum.size - 1]
        val refLen = minOf(baseLen, trialLen)
        if (refLen < PROFILE_WINDOW_METERS) return ""

        // 两车的连续 AHRS 跟踪（贯穿路段，随窗口推进）
        val baseAhrs = newAhrs(baseAccel, seg.baseStartNs, seg.baseEndNs)
        val trialAhrs = newAhrs(trialAccel, seg.trialStartNs, seg.trialEndNs)

        val points = mutableListOf<ProfileJson.ProfilePoint>()
        var m0 = 0.0
        while (m0 < refLen - 1.0) {
            val m1 = minOf(m0 + PROFILE_WINDOW_METERS, refLen)
            val mid = (m0 + m1) / 2.0

            // 各自轨迹把 [m0,m1] 映射到 tNs 范围
            val baseRange = tnsRangeForMeters(basePts, baseCum, m0, m1)
            val trialRange = tnsRangeForMeters(trialPts, trialCum, m0, m1)

            val bF = windowFeatures(baseAccel, baseGyro, baseRange.first, baseRange.second, baseAhrs)
            val tF = windowFeatures(trialAccel, trialGyro, trialRange.first, trialRange.second, trialAhrs)

            points.add(ProfileJson.ProfilePoint(
                meter = mid,
                baseRms = bF.rmsVertical, trialRms = tF.rmsVertical,
                basePp = bF.ppVertical, trialPp = tF.ppVertical,
                baseE12 = bF.bandE12, trialE12 = tF.bandE12,
                baseE1015 = bF.bandE1015, trialE1015 = tF.bandE1015
            ))
            m0 = m1
        }
        return ProfileJson.serialize(points)
    }

    /** 新建 AHRS，用路段前 400 帧静止标定初始四元数（采样率按实测） */
    private fun newAhrs(accel: List<ImuReader.ImuFrame>, startNs: Long, endNs: Long): MahonyAHRS {
        val aSeg = sliceByTime(accel, startNs, endNs)
        val calibSamples = aSeg.take(400).map { doubleArrayOf(it.x, it.y, it.z) }
        val q0 = StaticCalibration.calibrate(calibSamples)
        val fs = measureSampleRate(aSeg)
        return MahonyAHRS(kp = 1.0, sampleRate = fs).apply {
            setQuaternion(q0[0], q0[1], q0[2], q0[3])
        }
    }

    /** 单个里程窗口的 4 项特征（复用传入的连续 AHRS，姿态跨窗口推进） */
    private fun windowFeatures(
        accel: List<ImuReader.ImuFrame>,
        gyro: List<ImuReader.ImuFrame>,
        startNs: Long,
        endNs: Long,
        ahrs: MahonyAHRS
    ): FeatureSet {
        val aSeg = sliceByTime(accel, startNs, endNs)
        val gSeg = sliceByTime(gyro, startNs, endNs)
        if (aSeg.isEmpty()) return FeatureSet("", 0f, 0f, 0f, 0f, -120f, FloatArray(0), -1f)

        val n = aSeg.size
        val vertical = DoubleArray(n)
        val world = DoubleArray(3)
        for (i in 0 until n) {
            val a = aSeg[i]
            val g = if (i < gSeg.size) gSeg[i] else ImuReader.ImuFrame(0, 0.0, 0.0, 0.0)
            ahrs.update(g.x, g.y, g.z, a.x, a.y, a.z)
            ahrs.projectToWorldInline(a.x, a.y, a.z, world)
            vertical[i] = world[2]
        }
        val fs = measureSampleRate(aSeg)
        return FeatureSet(
            segmentId = "",
            rmsVertical = Dsp.rms(vertical).toFloat(),
            ppVertical = Dsp.peakToPeak(vertical).toFloat(),
            bandE12 = Dsp.bandEnergy(vertical, fs, 1.0, 2.0).toFloat(),
            bandE1015 = Dsp.bandEnergy(vertical, fs, 10.0, 15.0).toFloat(),
            splDbA = -120f,
            vibSpectrum3Axis = FloatArray(0),
            t4080 = -1f
        )
    }

    /** GPS 轨迹累计里程（米），返回与输入等长的数组 */
    private fun cumulativeMeters(pts: List<GpsFix>): DoubleArray {
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size) {
            cum[i] = cum[i - 1] + haversine(pts[i - 1].lat, pts[i - 1].lon, pts[i].lat, pts[i].lon)
        }
        return cum
    }

    /** 在轨迹上按里程 [m0,m1] 定位起止 tNs（线性插值，含头尾点外推） */
    private fun tnsRangeForMeters(pts: List<GpsFix>, cum: DoubleArray, m0: Double, m1: Double): Pair<Long, Long> {
        val startNs = tnsAtMeter(pts, cum, m0)
        val endNs = tnsAtMeter(pts, cum, m1)
        return startNs to endNs
    }

    /** 在轨迹上按里程 meter 线性插值 tNs */
    private fun tnsAtMeter(pts: List<GpsFix>, cum: DoubleArray, meter: Double): Long {
        if (pts.size == 1) return pts[0].tNs
        var lo = 0
        var hi = cum.size - 1
        // 二分找第一个 cum[i] >= meter
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (cum[mid] < meter) lo = mid + 1 else hi = mid
        }
        if (lo == 0) return pts[0].tNs
        val i = lo
        val segLen = cum[i] - cum[i - 1]
        val t0 = pts[i - 1].tNs
        val t1 = pts[i].tNs
        if (segLen < 1e-9) return t0
        val frac = ((meter - cum[i - 1]) / segLen).coerceIn(0.0, 1.0)
        return t0 + ((t1 - t0) * frac).toLong()
    }

    /** 按时间范围切帧：tNs 单调递增，二分定位 [startNs, endNs] 的起止索引，返回子列表视图（零拷贝） */
    private fun sliceByTime(frames: List<ImuReader.ImuFrame>, startNs: Long, endNs: Long): List<ImuReader.ImuFrame> {
        if (startNs == Long.MIN_VALUE && endNs == Long.MAX_VALUE) return frames

        // 二分找第一个 tNs >= startNs 的索引
        var lo = 0
        var hi = frames.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (frames[mid].tNs < startNs) lo = mid + 1 else hi = mid
        }
        val startIdx = lo

        // 二分找第一个 tNs > endNs 的索引
        var lo2 = startIdx
        var hi2 = frames.size
        while (lo2 < hi2) {
            val mid = (lo2 + hi2) ushr 1
            if (frames[mid].tNs <= endNs) lo2 = mid + 1 else hi2 = mid
        }
        val endIdx = lo2

        if (startIdx >= endIdx) return emptyList()
        return frames.subList(startIdx, endIdx)
    }

    /** 一个路段的特征 -> 多指标评分结果 */
    private fun scoreFeatures(base: FeatureSet, trial: FeatureSet): List<ComparisonResult> {
        val results = mutableListOf<ComparisonResult>()
        results.add(ScoringEngine.score("rms_vertical", base.rmsVertical, trial.rmsVertical, sigma = 0.02f))
        results.add(ScoringEngine.score("pp_vertical", base.ppVertical, trial.ppVertical, sigma = 0.05f))
        results.add(ScoringEngine.score("bandE12", base.bandE12, trial.bandE12, sigma = 0.01f))
        results.add(ScoringEngine.score("bandE1015", base.bandE1015, trial.bandE1015, sigma = 0.01f))
        if (base.splDbA > -120f && trial.splDbA > -120f) {
            results.add(ScoringEngine.score("spl_dba", base.splDbA, trial.splDbA, sigma = 1.5f))
        }
        if (base.t4080 >= 0 && trial.t4080 >= 0) {
            results.add(ScoringEngine.score("t4080", base.t4080, trial.t4080, sigma = 0.2f, lowerIsBetter = true))
        }
        return results
    }

    private fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
            Math.sin(dLon / 2) * Math.sin(dLon / 2)
        return 2 * r * Math.asin(sqrt(a))
    }

    companion object {
        /** 匹配度阈值：参照点到另一条轨迹最近点的距离（米），超过视为路线不重叠 */
        const val MATCH_GAP_METERS = 25.0

        /** 方向差阈值（度）：两轨迹切线方向差 < 此值视为同向，超过则判反向、断开路段 */
        const val DIR_TOLERANCE_DEG = 45.0

        /** 一个连续匹配区间的最短里程（米），过短视为噪声丢弃 */
        const val MIN_MATCH_METERS = 15.0

        /** 沿距离分窗的窗口长度（米），用于"数据沿路段分布"图 */
        const val PROFILE_WINDOW_METERS = 50.0

        fun enqueue(context: Context, baseSessionId: Long, trialSessionId: Long) {
            val req = OneTimeWorkRequestBuilder<ProcessingWorker>()
                .setInputData(workDataOf(
                    "baseSessionId" to baseSessionId,
                    "trialSessionId" to trialSessionId
                ))
                .build()
            val wm = WorkManager.getInstance(context)
            // 清理历史上已完成/失败的积压任务，避免旧 enqueue() 留下的无名 worker 反复重试
            wm.pruneWork()
            // 同一对 (base,trial) 用唯一名去重：正在跑或已完成时重复点击不会重复入队
            val name = "compare_${baseSessionId}_$trialSessionId"
            wm.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, req)
        }
    }
}

/** 路段轨迹点经纬度 JSON 序列化（格式：lat,lon;lat,lon;...） */
object SegmentTrack {
    fun serialize(points: List<GpsFix>): String {
        val sb = StringBuilder()
        points.forEach { p ->
            if (sb.isNotEmpty()) sb.append(';')
            sb.append(p.lat).append(',').append(p.lon)
        }
        return sb.toString()
    }

    fun parse(json: String): List<GpsFix> {
        val out = mutableListOf<GpsFix>()
        if (json.isBlank()) return out
        for (seg in json.split(';')) {
            val parts = seg.split(',')
            if (parts.size >= 2) {
                out.add(GpsFix(
                    tNs = 0L,
                    lat = parts[0].toDoubleOrNull() ?: 0.0,
                    lon = parts[1].toDoubleOrNull() ?: 0.0,
                    vKmh = 0f,
                    headingDeg = 0f
                ))
            }
        }
        return out
    }
}

/** IMU 二进制文件读取器（对应 CaptureService 写入格式） */
object ImuReader {
    /** 格式：type(1B: 0=accel,1=gyro) + tNs(8B) + 3 float */
    data class ImuFrame(val tNs: Long, val x: Double, val y: Double, val z: Double)

    fun read(file: File): Pair<List<ImuFrame>, List<ImuFrame>> {
        val accel = mutableListOf<ImuFrame>()
        val gyro = mutableListOf<ImuFrame>()
        if (!file.exists()) return Pair(accel, gyro)
        DataInputStream(file.inputStream().buffered()).use { dis ->
            while (dis.available() > 0) {
                val type = dis.readByte().toInt()
                val tNs = dis.readLong()
                val x = dis.readFloat().toDouble()
                val y = dis.readFloat().toDouble()
                val z = dis.readFloat().toDouble()
                if (type == 0) accel.add(ImuFrame(tNs, x, y, z))
                else gyro.add(ImuFrame(tNs, x, y, z))
            }
        }
        return Pair(accel, gyro)
    }
}

/** GPS 轨迹文件读取器 */
object GpsReader {
    /** 格式：tNs,lat,lon,vKmh,headingDeg */
    fun read(file: File): List<GpsFix> {
        val fixes = mutableListOf<GpsFix>()
        if (!file.exists()) return fixes
        file.forEachLine { line ->
            val parts = line.split(",")
            if (parts.size >= 5) {
                fixes.add(GpsFix(
                    tNs = parts[0].toLongOrNull() ?: return@forEachLine,
                    lat = parts[1].toDoubleOrNull() ?: 0.0,
                    lon = parts[2].toDoubleOrNull() ?: 0.0,
                    vKmh = parts[3].toFloatOrNull() ?: 0f,
                    headingDeg = parts[4].toFloatOrNull() ?: 0f
                ))
            }
        }
        return fixes
    }
}
