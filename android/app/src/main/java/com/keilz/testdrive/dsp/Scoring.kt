package com.keilz.testdrive.dsp

import com.keilz.testdrive.data.*
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 配准 + 评分引擎（移植自 M1 Python 原型 registration.py + scoring）。
 */

object RegistrationEngine {

    /** DTW 对齐两里程序列，返回匹配索引对 */
    fun dtwPath(a: DoubleArray, b: DoubleArray): Pair<IntArray, IntArray> {
        val n = a.size
        val m = b.size
        val D = Array(n + 1) { DoubleArray(m + 1) { Double.POSITIVE_INFINITY } }
        D[0][0] = 0.0
        for (i in 1..n) {
            for (j in 1..m) {
                val cost = (a[i-1] - b[j-1]) * (a[i-1] - b[j-1])
                D[i][j] = cost + minOf(D[i-1][j], D[i][j-1], D[i-1][j-1])
            }
        }
        var i = n; var j = m
        val pi = mutableListOf<Int>()
        val pj = mutableListOf<Int>()
        while (i > 0 && j > 0) {
            pi.add(i - 1); pj.add(j - 1)
            when {
                D[i-1][j-1] <= D[i-1][j] && D[i-1][j-1] <= D[i][j-1] -> { i--; j-- }
                D[i-1][j] <= D[i][j-1] -> i--
                else -> j--
            }
        }
        while (i > 0) { pi.add(i - 1); pj.add(0); i-- }
        while (j > 0) { pi.add(0); pj.add(j - 1); j-- }
        return Pair(pi.reversed().toIntArray(), pj.reversed().toIntArray())
    }
}

object ScoringEngine {

    /**
     * 评分：每个指标算 Δ = trial - base，方向 better（越低越好/越快越好），
     * |Δ| > 2σ 判显著。
     */
    fun score(
        metric: String,
        base: Float,
        trial: Float,
        sigma: Float,
        lowerIsBetter: Boolean = true
    ): ComparisonResult {
        val delta = trial - base
        val significant = abs(delta) > 2 * sigma
        val better: Boolean? = if (significant) {
            if (lowerIsBetter) delta < 0 else delta > 0
        } else null
        return ComparisonResult(
            dimension = when (metric) {
                "rms_vertical", "pp_vertical", "bandE12", "bandE1015" -> Dimension.FILTER
                "spl_dba" -> Dimension.NVH
                "t4080" -> Dimension.ACCEL
                else -> Dimension.FILTER
            },
            metric = metric,
            base = base,
            trial = trial,
            delta = delta,
            sigma = sigma,
            significant = significant,
            better = better
        )
    }
}
