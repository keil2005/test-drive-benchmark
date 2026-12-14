package com.keilz.testdrive.capture

import kotlin.math.*

/**
 * 航位推算（Dead Reckoning）：室内无 GPS 时，用陀螺仪积分航向 + 加速度积分里程，
 * 推算出相对轨迹（局部 ENU 坐标，单位米），用于绘制路线缩略图。
 *
 * 精度有限（积分漂移），仅用于"路段形状提示"，不用于精确测量。
 */
class DeadReckoner {

    // 姿态（欧拉角，弧度）
    private var roll = 0.0
    private var pitch = 0.0
    private var yaw = 0.0

    // 速度（水平合速度，m/s，用于判断是否在移动）
    private var vHorizontal = 0.0

    // 位置（局部 ENU，米）
    private var x = 0.0
    private var y = 0.0

    private var lastT: Long = -1L
    private var lastVx = 0.0
    private var lastVy = 0.0

    private val g = 9.81

    /** 输入一帧 IMU（accel m/s², gyro rad/s），返回当前推算位置 (x, y) */
    fun update(tNs: Long, ax: Double, ay: Double, az: Double,
               gx: Double, gy: Double, gz: Double): Pair<Double, Double> {
        val dt = if (lastT < 0) 0.0 else (tNs - lastT) / 1e9
        lastT = tNs
        if (dt <= 0.0 || dt > 0.5) return Pair(x, y) // 首帧或断档，跳过

        // 互补滤波姿态（简化 Mahony 思路：陀螺仪积分 + 加速度校正滚转/俯仰）
        val accelMag = sqrt(ax * ax + ay * ay + az * az)
        if (accelMag > 0.5 && accelMag < 2.0 * g) {
            // 加速度计估计的滚转/俯仰（车辆近似水平，仅用重力方向）
            val rollAcc = atan2(ay, az)
            val pitchAcc = atan2(-ax, sqrt(ay * ay + az * az))
            roll = 0.98 * (roll + gx * dt) + 0.02 * rollAcc
            pitch = 0.98 * (pitch + gy * dt) + 0.02 * pitchAcc
        } else {
            roll += gx * dt
            pitch += gy * dt
        }
        yaw += gz * dt

        // 车体水平加速度：把加速度转到水平面（用 yaw 投影）
        // 简化：用 yaw 旋转 (ax, ay) 到全局水平面
        val cosY = cos(yaw); val sinY = sin(yaw)
        val axWorld = ax * cosY - ay * sinY
        val ayWorld = ax * sinY + ay * cosY

        // 去除重力在水平面的分量（车辆近水平，水平重力分量小，此处用高速/低速判断）
        // 简单一阶去直流：用滑动均值近似，去除传感器偏置导致的漂移
        // 里程：对水平速度积分；速度由加速度积分（带泄漏防漂移）
        val vx = leak(lastVx + axWorld * dt)
        val vy = leak(lastVy + ayWorld * dt)
        lastVx = vx; lastVy = vy

        // 速度阈值：低于 0.3 m/s 视为静止，不累积位移（抑制漂移）
        val speed = sqrt(vx * vx + vy * vy)
        if (speed > 0.3) {
            x += vx * dt
            y += vy * dt
        }

        return Pair(x, y)
    }

    /** 泄漏积分：抑制加速度偏置引起的速度漂移 */
    private fun leak(v: Double): Double {
        return v * 0.99
    }

    fun reset() {
        roll = 0.0; pitch = 0.0; yaw = 0.0
        vHorizontal = 0.0; x = 0.0; y = 0.0
        lastT = -1L
        lastVx = 0.0; lastVy = 0.0
    }
}
