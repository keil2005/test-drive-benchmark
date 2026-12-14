package com.keilz.testdrive.dsp

import kotlin.math.*

/**
 * DSP 特征提取 + 配准 + 评分（移植自 M1 Python 原型）。
 */

object Dsp {

    /** RMS */
    fun rms(x: DoubleArray): Double {
        if (x.isEmpty()) return 0.0
        var s = 0.0
        for (v in x) s += v * v
        return sqrt(s / x.size)
    }

    /** 峰峰值 */
    fun peakToPeak(x: DoubleArray): Double {
        if (x.isEmpty()) return 0.0
        var mn = x[0]; var mx = x[0]
        for (v in x) { if (v < mn) mn = v; if (v > mx) mx = v }
        return mx - mn
    }

    /** 简单 FFT（用 DFT，数据量小可接受；返回幅值谱 [0..n/2]） */
    fun fftMagnitude(x: DoubleArray): DoubleArray {
        val n = x.size
        val half = n / 2 + 1
        val out = DoubleArray(half)
        for (k in 0 until half) {
            var re = 0.0; var im = 0.0
            for (i in 0 until n) {
                val ang = -2.0 * PI * k * i / n
                re += x[i] * cos(ang)
                im += x[i] * sin(ang)
            }
            out[k] = sqrt(re*re + im*im) / n
        }
        return out
    }

    /** 频段能量（给定采样率，取 [f1,f2] Hz 内幅值平方和） */
    fun bandEnergy(x: DoubleArray, sampleRate: Double, f1: Double, f2: Double): Double {
        // 频段能量 = 信号在该频段的总功率。
        // 用带通滤波（2 阶 butterworth 近似为级联 biquad）后求 RMS² 会 O(n) 但需设计系数。
        // 这里用更简单可靠的方案：先整体 RMS²（总功率），再减去带阻掉的成分会复杂。
        // 务实做法：对 [f1,f2] 用 Goertzel 在中心频点 + 少量频点估计能量，O(n·k)。
        // 但对本项目的宽频段（1-2Hz / 10-15Hz），直接用带通滤波后 RMS 最稳。
        return bandpassEnergy(x, sampleRate, f1, f2)
    }

    /**
     * 用级联 biquad 带通滤波（Butterworth 2 阶，中心频率 = 几何平均）后求能量。
     * O(n) 复杂度，替代原 O(n²) 的 DFT，几十万样本也能毫秒级完成。
     */
    private fun bandpassEnergy(x: DoubleArray, sampleRate: Double, f1: Double, f2: Double): Double {
        if (x.isEmpty()) return 0.0
        val f0 = sqrt(f1 * f2)          // 几何中心频率
        val bw = (f2 - f1).coerceAtLeast(0.01)
        val q = f0 / bw                // 品质因数
        // Butterworth 2 阶带通 biquad 系数（RBJ cookbook）
        val w0 = 2.0 * PI * f0 / sampleRate
        val alpha = sin(w0) / (2.0 * q)
        val b0 = alpha
        val b1 = 0.0
        val b2 = -alpha
        val a0 = 1.0 + alpha
        val a1 = -2.0 * cos(w0)
        val a2 = 1.0 - alpha

        var x1 = 0.0; var x2 = 0.0
        var y1 = 0.0; var y2 = 0.0
        var sumSq = 0.0
        for (v in x) {
            val y0 = (b0 / a0) * v + (b1 / a0) * x1 + (b2 / a0) * x2
                - (a1 / a0) * y1 - (a2 / a0) * y2
            x2 = x1; x1 = v
            y2 = y1; y1 = y0
            sumSq += y0 * y0
        }
        return sumSq / x.size  // 平均功率 = RMS²
    }

    /** 弧长（GPS 轨迹 -> 里程） */
    fun arcLength(lats: DoubleArray, lons: DoubleArray): DoubleArray {
        val s = DoubleArray(lats.size)
        for (i in 1 until lats.size) {
            s[i] = s[i-1] + haversine(lats[i-1], lons[i-1], lats[i], lons[i])
        }
        return s
    }

    private fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val R = 6371000.0
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1); val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp/2)*sin(dp/2) + cos(p1)*cos(p2)*sin(dl/2)*sin(dl/2)
        return 2 * R * asin(sqrt(a))
    }

    /** 互补滤波融合加速度+GPS速度，得高频速度曲线（km/h） */
    fun fuseSpeed(
        tSec: DoubleArray, aHoriz: DoubleArray,
        gpsTSec: DoubleArray, gpsVKmh: DoubleArray,
        alpha: Double = 0.02
    ): DoubleArray {
        val n = tSec.size
        val v = DoubleArray(n)
        // GPS 线性插值
        val vGps = DoubleArray(n)
        for (i in 0 until n) vGps[i] = interp(tSec[i], gpsTSec, gpsVKmh)
        v[0] = vGps[0]
        for (k in 1 until n) {
            val dtk = tSec[k] - tSec[k-1]
            val vPred = v[k-1] + aHoriz[k] * dtk * 3.6
            v[k] = alpha * vGps[k] + (1 - alpha) * vPred
        }
        return v
    }

    private fun interp(x: Double, xs: DoubleArray, ys: DoubleArray): Double {
        if (x <= xs[0]) return ys[0]
        if (x >= xs[xs.size-1]) return ys[ys.size-1]
        var i = 0
        while (i < xs.size - 1 && xs[i+1] < x) i++
        if (i >= xs.size - 1) return ys[ys.size-1]
        val frac = (x - xs[i]) / (xs[i+1] - xs[i])
        return ys[i] + frac * (ys[i+1] - ys[i])
    }

    /** 找速度跨越目标值的时刻（秒），rising 表示上升 */
    fun findCrossing(t: DoubleArray, v: DoubleArray, target: Double, rising: Boolean): Double? {
        for (i in 1 until v.size) {
            if (rising && v[i-1] < target && target <= v[i]) {
                val frac = (target - v[i-1]) / (v[i] - v[i-1])
                return t[i-1] + frac * (t[i] - t[i-1])
            }
            if (!rising && v[i-1] > target && target >= v[i]) {
                val frac = (v[i-1] - target) / (v[i-1] - v[i])
                return t[i-1] + frac * (t[i] - t[i-1])
            }
        }
        return null
    }

    /** 40->80 耗时 */
    fun time40to80(t: DoubleArray, v: DoubleArray): Double? {
        val t40 = findCrossing(t, v, 40.0, true) ?: return null
        val t80 = findCrossing(t, v, 80.0, true) ?: return null
        return t80 - t40
    }
}
