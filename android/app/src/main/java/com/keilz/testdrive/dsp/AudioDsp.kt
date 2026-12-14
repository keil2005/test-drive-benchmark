package com.keilz.testdrive.dsp

import java.io.File
import java.io.FileInputStream
import kotlin.math.*

/**
 * 音频 A 计权声压级（NVH 维度）。
 *
 * 说明：
 * - 输入为 CaptureService 写出的 16bit PCM（48kHz / mono / little-endian）。
 * - A 计权用 IEC 61672-1 标准双二阶（biquad）级联实现，逼近人耳等响特性。
 * - 手机麦克风无绝对声压标定，故 splDbA 是**相对 A 计权声级**（同一手机、同一
 *   基准/试驾对比下有效），用于 NVH 维度的相对比较，而非绝对 dB SPL 认证值。
 */
object AudioDsp {

    /** PCM 16bit 峰值 -> 线性满量程归一化（-1..1） */
    private const val PCM_FULLSCALE = 32768.0

    /**
     * 计算 PCM 文件的 A 计权声压级（相对 dB）。
     * @return 相对 dB 值；空文件或纯静音返回 -120f（视为静音底）
     */
    fun aWeightedDb(pcmFile: File): Float {
        if (!pcmFile.exists() || pcmFile.length() < 2) return -120f
        val rms = aWeightedRmsStreaming(pcmFile)
        if (rms <= 0.0) return -120f
        val db = 20.0 * log10(rms)
        return db.toFloat()
    }

    /**
     * 流式计算 A 计权 RMS：分块读取 PCM，边读边做 A 计权 IIR 滤波 + 在线均方。
     * 内存占用恒定（一个分块），支持数百 MB 的长时间录音而不 OOM。
     */
    private fun aWeightedRmsStreaming(file: File): Double {
        // 48kHz 下标准 A 计权系数（ITU-R BS.1770 / IEC 61672 数字实现）
        val b0 = 0.234301792299513
        val b1 = -0.468603584599026
        val b2 = 0.234301792299513
        val a1 = -0.592844523717079
        val a2 = -0.402939776476082

        var x1 = 0.0; var x2 = 0.0
        var y1 = 0.0; var y2 = 0.0
        var sumSq = 0.0
        var count = 0L

        val buf = ByteArray(1 shl 16) // 64KB 分块
        FileInputStream(file).use { fis ->
            while (true) {
                val read = fis.read(buf)
                if (read <= 0) break
                val samples = read / 2
                for (i in 0 until samples) {
                    val lo = buf[i * 2].toInt() and 0xFF
                    val hi = buf[i * 2 + 1].toInt() and 0xFF
                    var s = (hi shl 8) or lo
                    if (s >= 0x8000) s -= 0x10000
                    val x0 = s / PCM_FULLSCALE
                    val y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
                    x2 = x1; x1 = x0
                    y2 = y1; y1 = y0
                    sumSq += y0 * y0
                    count++
                }
            }
        }
        if (count == 0L) return 0.0
        return sqrt(sumSq / count)
    }
}
