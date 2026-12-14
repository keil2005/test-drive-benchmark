package com.keilz.testdrive.capture

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.*
import kotlin.math.sqrt

/**
 * 静止标定：短时采集加速度，用重力向量确定初始姿态（对应 FR-1）。
 * 返回 (初始四元数, 是否静止成功)。
 */
object CalibrationHelper {

    data class CalibrationResult(
        val quaternion: DoubleArray,
        val success: Boolean,
        val message: String
    )

    /** 采集约 2.5s 加速度，判定静止并计算重力方向 */
    suspend fun calibrate(context: Context): CalibrationResult {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return CalibrationResult(
            doubleArrayOf(1.0, 0.0, 0.0, 0.0), false, "无加速度计")

        val samples = mutableListOf<FloatArray>()

        return suspendCancellableCoroutine { cont ->
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    samples.add(event.values.clone())
                    if (samples.size >= 500) { // 2.5s @ 200Hz
                        sm.unregisterListener(this)
                        val result = computeCalibration(samples)
                        if (cont.isActive) cont.resume(result, null)
                    }
                }
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }
            sm.registerListener(listener, accel, 1000000 / 200) // 200Hz

            // 超时兜底（3s）
            val scope = CoroutineScope(Dispatchers.IO)
            scope.launch {
                delay(3000)
                sm.unregisterListener(listener)
                if (cont.isActive) {
                    cont.resume(computeCalibration(samples), null)
                }
            }
        }
    }

    /** 从静止加速度样本计算初始四元数（重力对齐到 Z） */
    private fun computeCalibration(samples: List<FloatArray>): CalibrationResult {
        if (samples.isEmpty()) return CalibrationResult(
            doubleArrayOf(1.0, 0.0, 0.0, 0.0), false, "无数据")

        // 均值重力向量
        var gx = 0.0; var gy = 0.0; var gz = 0.0
        for (s in samples) { gx += s[0]; gy += s[1]; gz += s[2] }
        val n = samples.size.toDouble()
        gx /= n; gy /= n; gz /= n

        // 静止判定：方差小于阈值
        var varSum = 0.0
        for (s in samples) {
            val dx = s[0] - gx; val dy = s[1] - gy; val dz = s[2] - gz
            varSum += dx*dx + dy*dy + dz*dz
        }
        val variance = varSum / n
        val isStatic = variance < 0.05 // 阈值，静止时方差很小

        // 归一化重力向量
        val norm = sqrt(gx*gx + gy*gy + gz*gz)
        gx /= norm; gy /= norm; gz /= norm

        // 轴角法：旋转到 [0,0,1]
        val dot = gz.coerceIn(-1.0, 1.0)
        val angle = Math.acos(dot)
        val ax = gy * 1.0 - gz * 0.0  // g × [0,0,1] = [gy, -gx, 0]
        val ay = gz * 0.0 - gx * 1.0
        val az = gx * 0.0 - gy * 0.0
        val axisNorm = sqrt(ax*ax + ay*ay + az*az)
        val q = if (axisNorm < 1e-9) {
            if (dot > 0) doubleArrayOf(1.0,0.0,0.0,0.0)
            else doubleArrayOf(0.0,1.0,0.0,0.0)
        } else {
            val ux = ax/axisNorm; val uy = ay/axisNorm; val uz = az/axisNorm
            val half = angle/2.0
            doubleArrayOf(Math.cos(half), ux*Math.sin(half), uy*Math.sin(half), uz*Math.sin(half))
        }

        return CalibrationResult(
            quaternion = q,
            success = isStatic,
            message = if (isStatic) "标定完成" else "未检测到静止，请保持手机静止重试"
        )
    }
}
