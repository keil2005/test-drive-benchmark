"""
M1 算法原型 - 模块1：Mahony 6轴互补滤波姿态解算
手机系 -> 重力对齐系（Z = 重力方向）

仅依赖陀螺仪积分 + 加速度计校正俯仰/横滚（不依赖磁力计，避免偏航漂移）。
输出四元数 -> 旋转矩阵 R，使得 a_world = R · a_body，且 Z 对齐重力。

关键设计（对齐需求口径）：
- 偏航(yaw)不校正（无磁力计），但滤震/侧倾只依赖 pitch/roll 对齐，yaw 漂移不影响。
- 静止标定：初始 2-3s 用重力向量确定初始 pitch/roll。
"""
import numpy as np


class MahonyAHRS:
    """Mahony 互补滤波器（6轴，无磁力计）。"""

    def __init__(self, kp=1.0, ki=0.0, sample_rate=200.0):
        self.kp = kp
        self.ki = ki
        self.dt = 1.0 / sample_rate
        # 四元数 q = [w, x, y, z]，初始单位四元数（无旋转）
        self.q = np.array([1.0, 0.0, 0.0, 0.0], dtype=np.float64)
        self.integral_fb = np.zeros(3)

    def reset(self):
        self.q = np.array([1.0, 0.0, 0.0, 0.0], dtype=np.float64)
        self.integral_fb = np.zeros(3)

    def update(self, gx, gy, gz, ax, ay, az):
        """gx/gy/gz 角速度 rad/s；ax/ay/az 加速度 m/s²（手机系）。"""
        # 归一化加速度
        a = np.array([ax, ay, az], dtype=np.float64)
        norm = np.linalg.norm(a)
        if norm < 1e-6:
            return
        a = a / norm

        q = self.q
        # 重力方向（在体坐标系中的期望值），由四元数旋转得到
        # R^T 作用于 [0,0,1] 得到体坐标系下的重力方向
        halfvx = q[1] * q[3] - q[0] * q[2]
        halfvy = q[0] * q[1] + q[2] * q[3]
        halfvz = q[0] * q[0] - 0.5 + q[3] * q[3]
        halfv = np.array([halfvx, halfvy, halfvz])

        # 误差 = 加速度方向 叉乘 重力方向
        halfe = np.cross(a, halfv)

        # 积分项
        if self.ki > 0:
            self.integral_fb += halfe * self.ki * self.dt
        else:
            self.integral_fb = np.zeros(3)

        # 角速度修正
        g = np.array([gx, gy, gz], dtype=np.float64)
        g += self.kp * halfe + self.integral_fb

        # 四元数积分
        qw, qx, qy, qz = q
        dq = np.array([
            -qx * g[0] - qy * g[1] - qz * g[2],
             qw * g[0] + qy * g[2] - qz * g[1],
             qw * g[1] + qz * g[0] - qx * g[2],
             qw * g[2] + qx * g[1] - qy * g[0],
        ]) * (0.5 * self.dt)
        q = q + dq
        q = q / np.linalg.norm(q)
        self.q = q

    def rotation_matrix(self):
        """返回旋转矩阵 R，使得 a_world = R · a_body。"""
        w, x, y, z = self.q
        return np.array([
            [1 - 2*(y*y + z*z), 2*(x*y - w*z),     2*(x*z + w*y)],
            [2*(x*y + w*z),     1 - 2*(x*x + z*z), 2*(y*z - w*x)],
            [2*(x*z - w*y),     2*(y*z + w*x),     1 - 2*(x*x + y*y)],
        ])


def static_calibration(accel_samples, gyro_samples):
    """
    静止标定：用 2-3s 静止段的重力向量确定初始 pitch/roll。
    accel_samples: (N,3) 加速度；gyro_samples: (N,3) 角速度（用于确认静止）。
    返回初始四元数（把手机当前朝向对齐到"重力沿 Z"的坐标系）。
    """
    g_mean = np.mean(accel_samples, axis=0)
    g_mean = g_mean / np.linalg.norm(g_mean)
    # 重力向量在体坐标系 = [gx, gy, gz]，需要旋转到 [0,0,1]
    # 用轴角：旋转轴 = g_mean × [0,0,1]，旋转角 = acos(g_mean·[0,0,1])
    z_axis = np.array([0.0, 0.0, 1.0])
    dot = np.clip(np.dot(g_mean, z_axis), -1.0, 1.0)
    angle = np.arccos(dot)
    axis = np.cross(g_mean, z_axis)
    norm = np.linalg.norm(axis)
    if norm < 1e-9:
        # 已经对齐（或完全反平行）
        if dot > 0:
            return np.array([1.0, 0.0, 0.0, 0.0])
        else:
            # 完全反平行，绕任意水平轴转180°
            return np.array([0.0, 1.0, 0.0, 0.0])
    axis = axis / norm
    half = angle / 2.0
    return np.array([np.cos(half),
                     axis[0] * np.sin(half),
                     axis[1] * np.sin(half),
                     axis[2] * np.sin(half)])


def quat_multiply(p, q):
    """四元数乘法 p ⊗ q（p 先作用）。"""
    pw, px, py, pz = p
    qw, qx, qy, qz = q
    return np.array([
        pw*qw - px*qx - py*qy - pz*qz,
        pw*qx + px*qw + py*qz - pz*qy,
        pw*qy - px*qz + py*qw + pz*qx,
        pw*qz + px*qy - py*qx + pz*qw,
    ])


def quat_to_matrix(q):
    w, x, y, z = q
    return np.array([
        [1 - 2*(y*y + z*z), 2*(x*y - w*z),     2*(x*z + w*y)],
        [2*(x*y + w*z),     1 - 2*(x*x + z*z), 2*(y*z - w*x)],
        [2*(x*z - w*y),     2*(y*z + w*x),     1 - 2*(x*x + y*y)],
    ])


if __name__ == "__main__":
    # 自测：生成"手机绕 X 轴倾斜 30°"的合成数据，验证姿态解算收敛
    np.random.seed(0)
    sr = 200.0
    n = sr * 3  # 3 秒
    tilt = np.deg2rad(30.0)

    # 真值：手机绕 X 轴旋转 tilt，则体坐标系下重力 = [0, sin(tilt)*g, cos(tilt)*g]
    g = 9.81
    ax_true = 0.0
    ay_true = g * np.sin(tilt)
    az_true = g * np.cos(tilt)

    # 合成静止数据（加噪声），陀螺仪约 0（静止）
    accel = np.tile([ax_true, ay_true, az_true], (int(n), 1))
    accel += np.random.randn(int(n), 3) * 0.05
    gyro = np.random.randn(int(n), 3) * 0.001  # 微小陀螺噪声

    # 初始四元数用静止标定
    q0 = static_calibration(accel, gyro)
    ahrs = MahonyAHRS(kp=1.0, sample_rate=sr)
    ahrs.q = q0.copy()

    R_final = None
    for i in range(int(n)):
        ahrs.update(gyro[i, 0], gyro[i, 1], gyro[i, 2],
                    accel[i, 0], accel[i, 1], accel[i, 2])
        R_final = ahrs.rotation_matrix()

    # 验证：用 R 把体坐标重力投影到世界坐标，应得到 [0,0,g]
    g_body = np.array([ax_true, ay_true, az_true])
    g_world = R_final @ g_body
    print("体坐标重力真值:", g_body)
    print("投影后世界坐标:", g_world)
    print("期望 [0,0,9.81]")
    err = np.linalg.norm(g_world - np.array([0, 0, g]))
    print(f"对齐误差: {err:.6f} (应接近0)")
    assert err < 0.05, f"姿态解算对齐误差过大: {err}"
    print("✅ Mahony 姿态解算自测通过")
