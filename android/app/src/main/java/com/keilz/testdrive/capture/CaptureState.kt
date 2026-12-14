package com.keilz.testdrive.capture

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 采集状态桥接（Service -> UI）。
 * 采集期间实时车速 + 垂向加速度经此单例 StateFlow 推给 UI 层。
 */
object CaptureState {
    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording.asStateFlow()

    private val _speedKmh = MutableStateFlow(0f)
    val speedKmh: StateFlow<Float> = _speedKmh.asStateFlow()

    /**
     * 垂向加速度（m/s²，已去重力分量）。200Hz 更新，供录制界面实时曲线。
     * UI 层据此维护 15 秒滚动窗口。
     */
    private val _vertAccelMs2 = MutableStateFlow(0f)
    val vertAccelMs2: StateFlow<Float> = _vertAccelMs2.asStateFlow()

    /**
     * 实时噪声电平（相对 dB，短时 RMS）。录制界面实时曲线用。
     * 约 10Hz 更新（每读满一帧算一次），手机麦克风无绝对标定，仅用于相对观察。
     */
    private val _noiseLevelDb = MutableStateFlow(-120f)
    val noiseLevelDb: StateFlow<Float> = _noiseLevelDb.asStateFlow()

    fun setRecording(v: Boolean) { _recording.value = v }
    fun setSpeed(v: Float) { _speedKmh.value = v }
    fun setVertAccel(v: Float) { _vertAccelMs2.value = v }
    fun setNoiseLevelDb(v: Float) { _noiseLevelDb.value = v }
}
