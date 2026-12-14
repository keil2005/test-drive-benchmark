package com.keilz.testdrive.capture

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 采集状态桥接（Service -> UI）。
 * 采集期间实时车速经此单例 StateFlow 推给 UI 层。
 */
object CaptureState {
    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording.asStateFlow()

    private val _speedKmh = MutableStateFlow(0f)
    val speedKmh: StateFlow<Float> = _speedKmh.asStateFlow()

    fun setRecording(v: Boolean) { _recording.value = v }
    fun setSpeed(v: Float) { _speedKmh.value = v }
}
