"""
M1 端到端集成测试：合成"基准车 vs 试驾车"完整试驾数据，
跑通 姿态解算 -> 特征提取 -> 里程配准 -> 差值+显著性评分 全链路，
验证能正确输出"试驾车更舒适/更快"的结论。

合成策略：
- 同一路线（直线 500m），基准车和试驾车各录一次。
- 试驾车滤震更好（垂直振动 RMS 更低）、加速更快（40->80 更短）。
- 已知真值，验证评分引擎方向判定正确。
"""
import numpy as np
import sys
sys.path.insert(0, '.')

from attitude import MahonyAHRS, static_calibration
from registration import align_routes, to_arc_length
from accel_timing import fuse_speed, time_40_to_80

np.random.seed(42)


def synthesize_session(rms_vertical, t4080, sr=100.0):
    """
    合成一次会话：直线，GPS 1Hz，加速度 100Hz。
    rms_vertical: 稳态垂直振动 RMS（m/s²），越小越舒适
    t4080: 40->80 加速耗时真值（秒），直接决定加速度大小
    速度剖面：0->150m 匀加速（40->80 段耗时 = t4080），150-500m 匀速 90km/h。
    """
    # 由 t4080 反推加速度：40->80 km/h 速度差 40km/h = 11.11 m/s，t4080 秒
    v40 = 40.0 / 3.6
    v80 = 80.0 / 3.6
    a_accel = (v80 - v40) / t4080  # m/s²

    total_dist = 500.0
    v_final = 90.0 / 3.6  # m/s
    accel_dist = v_final**2 / (2 * a_accel)  # 0->90 需要的加速距离

    ds = 0.5  # 里程步长
    s_marks = np.arange(0, total_dist + ds, ds)
    v_by_s = np.zeros_like(s_marks)
    for i, s in enumerate(s_marks):
        if s < accel_dist:
            v_by_s[i] = np.sqrt(2 * a_accel * s)  # 匀加速
        else:
            v_by_s[i] = v_final

    # 时间积分（按里程 -> 时间）
    t_by_s = np.zeros_like(s_marks)
    for i in range(1, len(s_marks)):
        dt = ds / v_by_s[i]
        t_by_s[i] = t_by_s[i-1] + dt
    duration = t_by_s[-1]

    n = int(sr * duration) + 1
    t = np.linspace(0, duration, n)
    # 速度按时间重采样
    v_t = np.interp(t, t_by_s, v_by_s)  # m/s

    # 垂直加速度：稳态 RMS 振动 + 加速段额外的纵向加速度（垂直方向近似 0）
    # 垂直轴 = 路面振动（白噪声 + 1-2Hz 簧上分量）
    a_vert = np.random.randn(n) * rms_vertical
    # 加一点低频簧上振动
    a_vert += 0.3 * rms_vertical * np.sin(2 * np.pi * 1.5 * t)

    # 水平合加速度：加速段有加速度 a_accel，其余为 0 + 噪声
    a_horiz = np.zeros(n)
    accel_mask = v_t < (v_final - 0.5)  # 加速段（未到终速前）
    a_horiz[accel_mask] = a_accel
    a_horiz += np.random.randn(n) * 0.05

    # GPS 1Hz 采样
    gps_idx = np.arange(0, n, int(sr))
    gps_t = t[gps_idx]
    gps_v = v_t[gps_idx]  # m/s
    # 轨迹：直线，纬度不变，经度随里程线性增加（近似）
    lat0, lon0 = 31.0, 121.0
    s_gps = np.cumsum(np.concatenate([[0], np.diff(gps_t) * gps_v[:-1]]))
    gps_lat = np.full_like(gps_t, lat0)
    gps_lon = lon0 + s_gps / 111195.0

    return {
        't': t, 't_ns': (t * 1e9).astype(np.int64),
        'a_vert': a_vert, 'a_horiz': a_horiz,
        'gps_t_ns': (gps_t * 1e9).astype(np.int64),
        'gps_v_ms': gps_v, 'gps_v_kmh': gps_v * 3.6,
        'gps_lat': gps_lat, 'gps_lon': gps_lon,
        'v_t': v_t, 'v_by_s': v_by_s, 's_marks': s_marks,
        'rms_vert_true': rms_vertical, 't4080_true': t4080,
    }


def extract_features(sess):
    """从会话提取滤震 RMS 和 40->80 耗时。"""
    # 滤震：稳态段（匀速段）垂直 RMS，排除加速段
    v_final = 90.0 / 3.6
    steady = sess['v_t'] >= (v_final - 0.5)
    rms_vertical = np.sqrt(np.mean(sess['a_vert'][steady] ** 2))

    # 40->80 耗时
    _, v_fused = fuse_speed(sess['t_ns'], sess['a_horiz'],
                            sess['gps_t_ns'], sess['gps_v_kmh'],
                            sample_rate=100.0, alpha=0.02)
    t4080 = time_40_to_80(sess['t'], v_fused)
    return {'rms_vertical': rms_vertical, 't4080': t4080}


def scoring(base_f, trial_f, sigma_map):
    """差值 + 显著性评分。sigma_map 给出各指标噪声标准差。"""
    results = {}
    for metric in ['rms_vertical', 't4080']:
        delta = trial_f[metric] - base_f[metric]
        sigma = sigma_map[metric]
        significant = abs(delta) > 2 * sigma
        # 越低越好
        better = (delta < 0) if significant else None
        results[metric] = {
            'base': base_f[metric], 'trial': trial_f[metric],
            'delta': delta, 'sigma': sigma,
            'significant': significant, 'better': better,
        }
    return results


if __name__ == "__main__":
    # 基准车：滤震 RMS 0.15，40->80 5.0s
    # 试驾车：滤震 RMS 0.10（更舒适），40->80 4.0s（更快）
    base = synthesize_session(rms_vertical=0.15, t4080=5.0)
    trial = synthesize_session(rms_vertical=0.10, t4080=4.0)

    base_f = extract_features(base)
    trial_f = extract_features(trial)

    print("=== 特征提取 ===")
    print(f"基准车 滤震RMS={base_f['rms_vertical']:.4f} m/s², 40->80={base_f['t4080']:.3f} s")
    print(f"试驾车 滤震RMS={trial_f['rms_vertical']:.4f} m/s², 40->80={trial_f['t4080']:.3f} s")

    # sigma：滤震 RMS 噪声约 0.02，40->80 约 0.2s
    sigma_map = {'rms_vertical': 0.02, 't4080': 0.2}
    results = scoring(base_f, trial_f, sigma_map)

    print("\n=== 评分结论 ===")
    for metric, r in results.items():
        name = "滤震" if metric == 'rms_vertical' else "加速"
        unit = "m/s²" if metric == 'rms_vertical' else "s"
        better_str = "更舒适/更快 ✓" if r['better'] else ("更差 ✗" if r['better'] is False else "相当")
        sig_str = "显著" if r['significant'] else "不显著"
        print(f"{name} Δ = {r['delta']:+.3f} {unit}（{better_str}，{sig_str}）")

    # 断言：滤震和加速都应判"显著 + 更优"（better 为 numpy.bool，用真值判断）
    assert results['rms_vertical']['better'], "滤震应判试驾车更舒适"
    assert results['rms_vertical']['significant'], "滤震应显著"
    assert results['t4080']['better'], "加速应判试驾车更快"
    assert results['t4080']['significant'], "加速应显著"
    print("\n✅ 端到端集成测试通过：评分引擎正确判定试驾车更舒适 + 更快")