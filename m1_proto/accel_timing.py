"""
M1 算法原型 - 模块3：40→80 加速计时（加速度计 + GPS 互补滤波融合）

纯 GPS 测 40→80 不准（1Hz 下仅 3-5 点）；纯加速度积分漂移。
融合方案（对齐 ADR-4）：
- 加速段预设直线，横向加速度≈0，用水平合加速度 a_horiz = sqrt(ax²+ay²)（重力对齐后）积分。
- v(t) = v_gps（低频锚点）+ ∫a_horiz dt（高频增量），互补滤波。
- 得到 100Hz 速度曲线，精确判定跨越 40/80 km/h 时刻。
"""
import numpy as np


def fuse_speed(t_ns, a_horiz, gps_t, gps_v_kmh, sample_rate=100.0, alpha=0.02):
    """
    互补滤波融合加速度与 GPS 速度，得到高频速度曲线（km/h）。

    t_ns: 加速度时间戳 (N,) 纳秒
    a_horiz: 水平合加速度 (N,) m/s²（已重力对齐、去重力、取水平模长，方向取正）
    gps_t: GPS 时间戳 (M,) 纳秒
    gps_v_kmh: GPS 速度 (M,) km/h
    alpha: 互补滤波系数（越大越信加速度，越小越信 GPS）

    返回 (t_ns, v_kmh) 融合后的 100Hz 速度曲线。
    """
    t = (t_ns - t_ns[0]) / 1e9  # 秒
    gps_t_sec = (gps_t - t_ns[0]) / 1e9

    # GPS 速度线性插值到每个加速度采样点，作为低频锚点
    v_gps_interp = np.interp(t, gps_t_sec, gps_v_kmh)

    # 加速度积分（m/s -> km/h），每步增量
    dt = np.diff(t)
    # 速度从第一个 GPS 锚点开始
    v = np.zeros(len(t))
    v[0] = v_gps_interp[0]
    a_mps2 = np.asarray(a_horiz, dtype=np.float64)

    # 互补滤波：v[k] = alpha*(v_gps) + (1-alpha)*(v[k-1] + a*dt)
    # 更稳健：以 GPS 为锚点做积分漂移校正
    for k in range(1, len(t)):
        dtk = t[k] - t[k-1]
        # 预测（积分）
        v_pred = v[k-1] + a_mps2[k] * dtk * 3.6  # m/s -> km/h
        # 校正（GPS 锚点）
        v[k] = alpha * v_gps_interp[k] + (1 - alpha) * v_pred
    return t_ns, v


def find_crossing_time(t, v_kmh, target_kmh, rising=True):
    """在速度曲线上找跨越 target_kmh 的时刻（返回秒）。
    rising=True 表示速度上升过程（加速段）。"""
    t = np.asarray(t)
    v = np.asarray(v_kmh)
    # 线性插值找精确跨越点
    if rising:
        for i in range(1, len(v)):
            if v[i-1] < target_kmh <= v[i]:
                frac = (target_kmh - v[i-1]) / (v[i] - v[i-1])
                return t[i-1] + frac * (t[i] - t[i-1])
    else:
        for i in range(1, len(v)):
            if v[i-1] > target_kmh >= v[i]:
                frac = (v[i-1] - target_kmh) / (v[i-1] - v[i])
                return t[i-1] + frac * (t[i] - t[i-1])
    return None


def time_40_to_80(t, v_kmh):
    """返回 40→80 km/h 耗时（秒）。"""
    t40 = find_crossing_time(t, v_kmh, 40.0, rising=True)
    t80 = find_crossing_time(t, v_kmh, 80.0, rising=True)
    if t40 is None or t80 is None:
        return None
    return t80 - t40


if __name__ == "__main__":
    # 自测：合成一段已知真值的加速过程
    # 真值：匀加速，40->80 耗时 4.0s
    sr = 100.0
    true_t4080 = 4.0
    # 从 30 -> 90 km/h 全程 6 秒（30 到 90 匀速 60，6s），加速度 = (90-30)/3.6/6 = 2.78 m/s²
    duration = 6.0
    n = int(sr * duration)
    t = np.linspace(0, duration, n)
    v_true = 30.0 + (90.0 - 30.0) * t / duration  # km/h，线性加速
    a_true = (90.0 - 30.0) / 3.6 / duration  # m/s² 恒定加速度

    # 加速度带噪声
    np.random.seed(1)
    a_horiz = np.full(n, a_true) + np.random.randn(n) * 0.05

    # GPS 1Hz 采样，带噪声
    gps_idx = np.arange(0, n, int(sr))  # 每 1 秒
    gps_t = t[gps_idx]
    gps_v = v_true[gps_idx] + np.random.randn(len(gps_idx)) * 0.3

    t_ns = (t * 1e9).astype(np.int64)
    gps_t_ns = (gps_t * 1e9).astype(np.int64)

    # 融合
    _, v_fused = fuse_speed(t_ns, a_horiz, gps_t_ns, gps_v, sample_rate=sr, alpha=0.02)
    t4080_fused = time_40_to_80(t, v_fused)

    # 对比：纯 GPS（1Hz）测 40->80
    t40_gps = find_crossing_time(gps_t, gps_v, 40.0)
    t80_gps = find_crossing_time(gps_t, gps_v, 80.0)
    t4080_gps = (t80_gps - t40_gps) if (t40_gps is not None and t80_gps is not None) else None

    print(f"真值 40->80 耗时: {true_t4080:.3f} s")
    print(f"融合法测得: {t4080_fused:.3f} s (误差 {abs(t4080_fused-true_t4080):.3f} s)")
    if t4080_gps is not None:
        print(f"纯GPS法测得: {t4080_gps:.3f} s (误差 {abs(t4080_gps-true_t4080):.3f} s)")
    else:
        print("纯GPS法测得: 无法判定（1Hz 采样点不足/边界）")
    assert abs(t4080_fused - true_t4080) < 0.2, "融合法误差应 < 0.2s"
    print("✅ 40→80 加速计时融合自测通过（误差 < 0.2s 达标）")
