package com.keilz.testdrive.dsp

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Mahony 6 轴互补滤波姿态解算（移植自 M1 Python 原型 attitude.py）。
 * 手机系 -> 重力对齐系（Z = 重力方向）。不依赖磁力计，避免偏航漂移。
 */
class MahonyAHRS(
    private val kp: Double = 1.0,
    private val ki: Double = 0.0,
    sampleRate: Double = 200.0
) {
    private val dt = 1.0 / sampleRate
    // 四元数 q = [w, x, y, z]
    private val q = doubleArrayOf(1.0, 0.0, 0.0, 0.0)
    private val integralFb = DoubleArray(3)

    fun reset() {
        q[0] = 1.0; q[1] = 0.0; q[2] = 0.0; q[3] = 0.0
        integralFb[0] = 0.0; integralFb[1] = 0.0; integralFb[2] = 0.0
    }

    fun setQuaternion(w: Double, x: Double, y: Double, z: Double) {
        q[0] = w; q[1] = x; q[2] = y; q[3] = z
    }

    fun update(gx: Double, gy: Double, gz: Double, ax: Double, ay: Double, az: Double) {
        var norm = sqrt(ax * ax + ay * ay + az * az)
        if (norm < 1e-6) return
        val axn = ax / norm; val ayn = ay / norm; val azn = az / norm

        // 重力方向在体坐标系的期望值
        val halfvx = q[1] * q[3] - q[0] * q[2]
        val halfvy = q[0] * q[1] + q[2] * q[3]
        val halfvz = q[0] * q[0] - 0.5 + q[3] * q[3]

        // 误差 = 加速度 叉乘 重力
        val ex = ayn * halfvz - azn * halfvy
        val ey = azn * halfvx - axn * halfvz
        val ez = axn * halfvy - ayn * halfvx

        val igx = if (ki > 0) { integralFb[0] += ex * ki * dt; integralFb[0] } else 0.0
        val igy = if (ki > 0) { integralFb[1] += ey * ki * dt; integralFb[1] } else 0.0
        val igz = if (ki > 0) { integralFb[2] += ez * ki * dt; integralFb[2] } else 0.0

        val gxc = gx + kp * ex + igx
        val gyc = gy + kp * ey + igy
        val gzc = gz + kp * ez + igz

        val qw = q[0]; val qx = q[1]; val qy = q[2]; val qz = q[3]
        val half = 0.5 * dt
        q[0] += (-qx * gxc - qy * gyc - qz * gzc) * half
        q[1] += (qw * gxc + qy * gzc - qz * gyc) * half
        q[2] += (qw * gyc + qz * gxc - qx * gzc) * half
        q[3] += (qw * gzc + qx * gyc - qy * gxc) * half

        norm = sqrt(q[0]*q[0] + q[1]*q[1] + q[2]*q[2] + q[3]*q[3])
        q[0] /= norm; q[1] /= norm; q[2] /= norm; q[3] /= norm
    }

    /** 旋转矩阵 R，a_world = R · a_body */
    fun rotationMatrix(): Array<DoubleArray> {
        val w = q[0]; val x = q[1]; val y = q[2]; val z = q[3]
        return arrayOf(
            doubleArrayOf(1-2*(y*y+z*z), 2*(x*y-w*z), 2*(x*z+w*y)),
            doubleArrayOf(2*(x*y+w*z), 1-2*(x*x+z*z), 2*(y*z-w*x)),
            doubleArrayOf(2*(x*z-w*y), 2*(y*z+w*x), 1-2*(x*x+y*y))
        )
    }

    /** 把体坐标加速度投影到世界坐标（重力对齐），并分离重力分量 */
    fun projectToWorld(ax: Double, ay: Double, az: Double): DoubleArray {
        val r = rotationMatrix()
        val wx = r[0][0]*ax + r[0][1]*ay + r[0][2]*az
        val wy = r[1][0]*ax + r[1][1]*ay + r[1][2]*az
        val wz = r[2][0]*ax + r[2][1]*ay + r[2][2]*az
        // 去重力：Z 轴减去 g
        return doubleArrayOf(wx, wy, wz - 9.81)
    }

    /**
     * 零分配版投影：把世界坐标写进调用方预分配的 [out]（长度 3）。
     * 逐帧处理几十万样本时避免每帧分配 3x3 数组 + DoubleArray，显著降低 GC 压力。
     * 返回值：out[0]=wx, out[1]=wy, out[2]=wz-9.81（已去重力）。
     */
    fun projectToWorldInline(ax: Double, ay: Double, az: Double, out: DoubleArray) {
        val w = q[0]; val x = q[1]; val y = q[2]; val z = q[3]
        // 旋转矩阵 R 各元素（展开，不分配）
        val r00 = 1 - 2*(y*y + z*z); val r01 = 2*(x*y - w*z); val r02 = 2*(x*z + w*y)
        val r10 = 2*(x*y + w*z);     val r11 = 1 - 2*(x*x + z*z); val r12 = 2*(y*z - w*x)
        val r20 = 2*(x*z - w*y);     val r21 = 2*(y*z + w*x);     val r22 = 1 - 2*(x*x + y*y)
        val wx = r00*ax + r01*ay + r02*az
        val wy = r10*ax + r11*ay + r12*az
        val wz = r20*ax + r21*ay + r22*az
        out[0] = wx; out[1] = wy; out[2] = wz - 9.81
    }
}

object StaticCalibration {
    /** 静止标定：用静止段重力向量确定初始四元数 */
    fun calibrate(accelSamples: List<DoubleArray>): DoubleArray {
        var gx = 0.0; var gy = 0.0; var gz = 0.0
        for (a in accelSamples) { gx += a[0]; gy += a[1]; gz += a[2] }
        val n = accelSamples.size.toDouble()
        gx /= n; gy /= n; gz /= n
        var norm = sqrt(gx*gx + gy*gy + gz*gz)
        gx /= norm; gy /= norm; gz /= norm

        val zAxis = doubleArrayOf(0.0, 0.0, 1.0)
        val dot = (gx*zAxis[0] + gy*zAxis[1] + gz*zAxis[2]).coerceIn(-1.0, 1.0)
        val angle = acos(dot)
        // 旋转轴 = g × z
        val ax = gy*zAxis[2] - gz*zAxis[1]
        val ay = gz*zAxis[0] - gx*zAxis[2]
        val az = gx*zAxis[1] - gy*zAxis[0]
        var axisNorm = sqrt(ax*ax + ay*ay + az*az)
        if (axisNorm < 1e-9) {
            return if (dot > 0) doubleArrayOf(1.0,0.0,0.0,0.0)
                   else doubleArrayOf(0.0,1.0,0.0,0.0)
        }
        val ux = ax/axisNorm; val uy = ay/axisNorm; val uz = az/axisNorm
        val half = angle / 2.0
        return doubleArrayOf(cos(half), ux*sin(half), uy*sin(half), uz*sin(half))
    }
}
