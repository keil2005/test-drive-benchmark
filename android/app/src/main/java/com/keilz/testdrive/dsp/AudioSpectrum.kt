package com.keilz.testdrive.dsp

import java.io.File
import java.io.FileInputStream
import kotlin.math.*

/**
 * 音频频谱分析（NVH 维度，车内噪声）。
 *
 * - 输入：CaptureService 写出的 16bit PCM（48kHz / mono / little-endian）。
 * - FFT：迭代式 radix-2 Cooley-Tukey，O(n log n)，替代 O(n²) 的 DFT（Dsp.fftMagnitude
 *   只用于极小数据，音频几十万样本绝不能用 DFT）。
 * - 输出：1/3 倍频程声压级（相对 dB），频带中心 20 Hz ~ 20 kHz（GB/T 18697 口径）。
 * - 麦克风无绝对标定，故 dB 为相对值，用于基准/试驾同一手机下的相对对比。
 */
object AudioSpectrum {

    private const val PCM_FULLSCALE = 32768.0
    private const val SAMPLE_RATE = 48000.0

    /** 1/3 倍频程频带中心频率（Hz），20 Hz ~ 20 kHz，共 31 个频带 */
    val BAND_CENTERS: DoubleArray = buildList {
        // 以 1000 Hz 为基准，向上下各推 10 个 1/3 倍频程
        for (k in -10..10) add(1000.0 * 10.0.pow(k / 10.0))
        // 补充低频：20 / 25 / 31.5 / 40 / 50 / 63 / 80
        add(20.0); add(25.0); add(31.5); add(40.0); add(50.0); add(63.0); add(80.0)
    }.sorted().toDoubleArray()

    /** 1/3 倍频程频带边界因子：下限 = fc / 2^(1/6)，上限 = fc * 2^(1/6) */
    private const val BAND_FACTOR = 1.122462048309373  // 2^(1/6)

    /**
     * 计算 PCM 文件的 1/3 倍频程频谱（相对 dB）。
     *
     * @param pcmFile PCM 文件
     * @param fftSize FFT 点数（默认 4096，频率分辨率 48k/4096 ≈ 11.7 Hz）
     * @return 长度 = BAND_CENTERS.size 的 dB 数组；空文件返回全 -120f
     */
    fun thirdOctaveDb(pcmFile: File, fftSize: Int = 4096): DoubleArray {
        val n = BAND_CENTERS.size
        val out = DoubleArray(n) { -120.0 }
        if (!pcmFile.exists() || pcmFile.length() < fftSize * 2) return out

        // 1. 流式读取 PCM，分段做 FFT，累加功率谱（Welch 平均，多段平均降噪）
        val binHz = SAMPLE_RATE / fftSize
        val numBins = fftSize / 2 + 1
        val powerSum = DoubleArray(numBins)
        var windowCount = 0

        // Hann 窗（降低频谱泄漏）
        val window = DoubleArray(fftSize) { i ->
            0.5 - 0.5 * cos(2.0 * PI * i / (fftSize - 1))
        }

        val samples = DoubleArray(fftSize)
        var filled = 0
        val buf = ByteArray(1 shl 16)
        FileInputStream(pcmFile).use { fis ->
            while (true) {
                val read = fis.read(buf)
                if (read <= 0) break
                val nSamples = read / 2
                for (i in 0 until nSamples) {
                    val lo = buf[i * 2].toInt() and 0xFF
                    val hi = buf[i * 2 + 1].toInt() and 0xFF
                    var s = (hi shl 8) or lo
                    if (s >= 0x8000) s -= 0x10000
                    samples[filled++] = s / PCM_FULLSCALE
                    if (filled == fftSize) {
                        // 加窗 + FFT + 累加功率谱
                        val real = DoubleArray(fftSize)
                        val imag = DoubleArray(fftSize)
                        for (j in 0 until fftSize) real[j] = samples[j] * window[j]
                        fft(real, imag)
                        for (k in 0 until numBins) {
                            val re = real[k]; val im = imag[k]
                            powerSum[k] += re * re + im * im
                        }
                        windowCount++
                        filled = 0
                    }
                }
            }
        }

        if (windowCount == 0) return out

        // 2. 归一化：窗口增益补偿（Hann 窗相干增益 = 0.5）+ 平均 + 每段能量
        //    幅值谱归一化：|X|/n；功率谱密度归一化到单边谱
        val winGain = 0.5
        val scale = 1.0 / (windowCount * (fftSize * winGain).pow(2))

        // 3. 聚合成 1/3 倍频程：每个频带 = 带内所有 bin 的功率和
        for (b in 0 until n) {
            val fc = BAND_CENTERS[b]
            val fLo = fc / BAND_FACTOR
            val fHi = fc * BAND_FACTOR
            val kLo = max(1, ceil(fLo / binHz).toInt())
            val kHi = min(numBins - 1, floor(fHi / binHz).toInt())
            if (kLo > kHi) continue
            var bandPower = 0.0
            for (k in kLo..kHi) bandPower += powerSum[k] * scale
            if (bandPower > 1e-18) {
                out[b] = 10.0 * log10(bandPower)
            } else {
                out[b] = -120.0
            }
        }
        return out
    }

    /**
     * 迭代式 radix-2 FFT（就地，Cooley-Tukey）。
     * 输入 real 为时域采样，imag 全 0；输出为频域（real = 实部，imag = 虚部），
     * 索引 0..n/2 对应 0..Nyquist 频率。
     */
    private fun fft(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        require(n > 0 && (n and (n - 1)) == 0) { "FFT size must be power of 2" }

        // 位反转置换
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }

        // 蝶形
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenR = cos(ang)
            val wLenI = sin(ang)
            var i = 0
            while (i < n) {
                var wr = 1.0
                var wi = 0.0
                val half = len / 2
                for (k in 0 until half) {
                    val ur = real[i + k]
                    val ui = imag[i + k]
                    val vr = real[i + k + half] * wr - imag[i + k + half] * wi
                    val vi = real[i + k + half] * wi + imag[i + k + half] * wr
                    real[i + k] = ur + vr
                    imag[i + k] = ui + vi
                    real[i + k + half] = ur - vr
                    imag[i + k + half] = ui - vi
                    // 更新旋转因子
                    val nwr = wr * wLenR - wi * wLenI
                    wi = wr * wLenI + wi * wLenR
                    wr = nwr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
