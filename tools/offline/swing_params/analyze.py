"""Descriptive swing parameters. Run from the repository with the pose-server Python."""
import csv
import io
import json
import os
import tempfile
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
DATA = ROOT / 'dataset_tt_mini'
OUTPUT = ROOT / 'docs/swing'
LABELS = ('loop', 'push', 'other')
METRICS = {
    'gyro_peak_dps': '角速度峰值 (°/s)',
    'gyro_peak_rel_ms': '峰时相对触球 (ms)',
    'active_ms': '有效挥拍时间（段内观测） (ms)',
    'start_to_contact_ms': '起挥至触球 (ms)',
    'accel_peak_g': '加速度峰值 (g)',
    'v_rot_peak_mps': '拍心旋转速度峰值 (m/s)',
}
SEED, REPS = 42, 10000
THRESHOLD = 0.20
GYRO_LIMIT, ACCEL_LIMIT = 2000, 16
LOW, HIGH = 2, 15  # descriptive screen, not exclusion criteria
SMALL = 10


def read_csv(path):
    with path.open(encoding='utf-8-sig', newline='') as f:
        return list(csv.DictReader(f))


def at_rail(x, limit):
    # Signed 16-bit raw codes. Round back to codes to absorb CSV formatting.
    codes = np.rint(x * (32768 / limit))
    return np.any((codes <= -32768) | (codes >= 32767), axis=1)


def measure(samples, arm):
    t = samples[:, 1] * 1000
    a, g = samples[:, 2:5], samples[:, 5:8]
    gyro = np.linalg.norm(g, axis=1)
    accel = np.linalg.norm(a, axis=1)
    rot = np.linalg.norm(np.cross(np.deg2rad(g), arm), axis=1)
    peak = int(gyro.argmax())
    if gyro[peak] == 0:
        raise ValueError('Zero gyro throughout stroke')
    limit = THRESHOLD * gyro[peak]
    # Include the peak for strokes with no earlier sample above threshold.
    start = int(np.flatnonzero(gyro[:peak+1] > limit)[0])
    falls = np.flatnonzero(gyro[peak+1:] < limit)
    end = peak + 1 + int(falls[0]) if falls.size else len(t) - 1
    return dict(
        gyro_peak_dps=gyro[peak], gyro_peak_rel_ms=t[peak], active_ms=t[end]-t[start],
        start_to_contact_ms=-t[start], accel_peak_g=accel.max(), v_rot_peak_mps=rot.max(),
        start_rel_ms=t[start], end_rel_ms=t[end], left_censored=int(start == 0),
        right_censored=int(not falls.size), start_at_peak=int(start == peak),
        contact_outside_samples=int(not t[0] <= 0 <= t[-1]),
        samples=len(t), max_gap_ms=np.diff(t).max(), gap_over_2_steps=int(
            np.diff(t).max() > 2 * np.median(np.diff(t))),
        gyro_axis_max_abs_dps=np.abs(g).max(), accel_axis_max_abs_g=np.abs(a).max(),
        gyro_sat_samples=at_rail(g, GYRO_LIMIT).sum(),
        accel_sat_samples=at_rail(a, ACCEL_LIMIT).sum(),
        speed_screen='low' if rot.max() < LOW else 'high' if rot.max() > HIGH else 'within')


def extract():
    axes = json.loads((ROOT / 'docs/measurements/s1_axes.json').read_text())
    arm = np.array([0., 0., -0.09])  # same nominal geometry on both rackets
    assert np.allclose(axes['s2_inferred_not_measured_here']['lever_arm_cm_sensor_frame'], arm * 100)
    assert np.isclose(np.linalg.norm(axes['lever_arm_cm_sensor_frame']), 9, atol=.01)
    rows = read_csv(DATA / 'strokes.csv')
    strokes, windows = [], []
    for r in rows:
        if r['label'] == 'none':
            continue
        sid = r['stroke_id']
        assert r['label'] in LABELS and r['sensor'] in ('1', '2'), sid
        x = np.loadtxt(DATA / 'strokes_imu' / f'{sid}.csv', delimiter=',', skiprows=1,
                       usecols=range(8))
        assert np.isfinite(x).all() and np.all(np.diff(x[:, 1]) > 0), sid
        assert np.max(abs(x[:, 0]-x[:, 1]-float(r['t_contact_human']))) <= .000101, sid
        cut = x[(x[:, 0] >= float(r['t_start'])) & (x[:, 0] <= float(r['t_end']))]
        assert len(cut) >= 2, sid
        meta = {k: r[k] for k in ('stroke_id', 'session', 'player', 'person', 'sensor',
                                  't_start', 't_contact_human', 't_end',
                                  'label', 'serve', 'backhand', 'contact_conf')}
        meta['axes'] = 'inferred_estimate' if r['sensor'] == '2' else 'measured_direction'
        strokes.append(dict(**meta, **measure(cut, arm)))
        full = measure(x, arm)
        j = np.argmax(np.linalg.norm(x[:, 5:8], axis=1))
        outside = int(not float(r['t_start']) <= x[j, 0] <= float(r['t_end']))
        windows.append(dict(**meta, **full, peak_outside_segment=outside))
        stroke = strokes[-1]
        stroke['full_peak_outside_segment'] = outside
        stroke['complete_timing'] = int(not any(stroke[k] for k in (
            'left_censored', 'right_censored', 'start_at_peak',
            'contact_outside_samples', 'gap_over_2_steps')))
    assert len(set(r['stroke_id'] for r in strokes)) == len(strokes)
    return strokes, windows, len(rows)


def groups(strokes):
    yield 'all', 'all', strokes
    for key in ('label', 'player', 'serve', 'backhand'):
        for level in LABELS if key == 'label' else sorted({r[key] for r in strokes}):
            yield key, level, [r for r in strokes if r[key] == level]


def summarize(strokes, by_label=True):
    for key, level, rows in groups(strokes):
        if not by_label and key in ('all', 'label'):
            continue
        for metric in METRICS:
            q1, med, q3 = np.percentile([r[metric] for r in rows], [25, 50, 75])
            yield dict(group=key, level=level, metric=metric, n=len(rows), median=med,
                       q1=q1, q3=q3, iqr=q3-q1, small_n=int(len(rows) < SMALL))


def effects(strokes):
    rng = np.random.default_rng(SEED)
    samples = [np.array([[r[m] for m in METRICS] for r in strokes if r['label'] == label])
               for label in ('loop', 'push')]
    # Each resampled stroke retains all its parameters.
    def boot(x):
        idx = rng.integers(len(x), size=(REPS, len(x)))
        return np.column_stack([np.median(col[idx], axis=1) for col in x.T])
    x, y = samples
    d = np.median(x, axis=0) - np.median(y, axis=0)
    bounds = np.percentile(boot(x)-boot(y), [2.5, 97.5], axis=0)
    for j, metric in enumerate(METRICS):
        yield dict(metric=metric, n_loop=len(x), n_push=len(y), loop_minus_push=d[j],
                   low95=bounds[0, j], high95=bounds[1, j], replicates=REPS, seed=SEED,
                   small_n=int(min(len(x), len(y)) < SMALL))


def audit(strokes, windows, total):
    for scope, rows in [('stroke', strokes), ('window', windows)]:
        for key, level, group in groups(rows):
            if key not in ('all', 'label', 'player'):
                continue
            result = dict(scope=scope, group=key, level=level, n=len(group),
                          input_rows=total, excluded_none=total-len(rows),
                          sessions=len({r['session'] for r in group}),
                          people=len({r['person'] for r in group}))
            for field in ('samples', 'gyro_sat_samples', 'accel_sat_samples', 'left_censored',
                          'right_censored', 'start_at_peak', 'gap_over_2_steps',
                          'contact_outside_samples'):
                result[field] = sum(r[field] for r in group)
            for field in ('gyro_axis_max_abs_dps', 'accel_axis_max_abs_g', 'gyro_peak_dps',
                          'accel_peak_g', 'v_rot_peak_mps', 'max_gap_ms'):
                result[field if 'max' in field else 'max_'+field] = max(r[field] for r in group)
            if scope == 'stroke':
                result['complete_timing'] = sum(r['complete_timing'] for r in group)
                result['full_peak_outside_segment'] = sum(r['full_peak_outside_segment'] for r in group)
            else:
                result.update(complete_timing='', full_peak_outside_segment='')
            result['min_v_rot_peak_mps'] = min(r['v_rot_peak_mps'] for r in group)
            for name, limit in [('gyro', GYRO_LIMIT), ('accel', ACCEL_LIMIT)]:
                result[name+'_sat_strokes'] = sum(r[name+'_sat_samples'] > 0 for r in group)
                result[name+'_norm_over_axis_limit'] = sum(
                    r['gyro_peak_dps' if name == 'gyro' else 'accel_peak_g'] > limit for r in group)
            result['either_censored'] = sum(bool(r['left_censored'] or r['right_censored']) for r in group)
            result['negative_to_contact'] = sum(r['start_to_contact_ms'] < 0 for r in group)
            result['end_before_contact'] = sum(r['end_rel_ms'] < 0 for r in group)
            result['low_speed'] = sum(r['speed_screen'] == 'low' for r in group)
            result['high_speed'] = sum(r['speed_screen'] == 'high' for r in group)
            yield result


def csv_bytes(rows):
    rows = list(rows)
    buf = io.StringIO()
    w = csv.DictWriter(buf, fieldnames=rows[0], lineterminator='\n')
    w.writeheader()
    w.writerows(rows)
    return buf.getvalue().encode()


def tables():
    strokes, windows, total = extract()
    out = {'per_stroke.csv': csv_bytes(strokes), 'summary.csv': csv_bytes(summarize(strokes)),
           'loop_vs_push.csv': csv_bytes(effects(strokes)),
           'checks.csv': csv_bytes(audit(strokes, windows, total)),
           'full_windows.csv': csv_bytes(windows),
           'full_window_summary.csv': csv_bytes(summarize(windows)),
           'full_window_loop_vs_push.csv': csv_bytes(effects(windows))}
    complete = [r for r in strokes if r['complete_timing']]
    out['by_class_breakdown.csv'] = csv_bytes(
        dict(label=label, **row) for label in LABELS
        for row in summarize([r for r in strokes if r['label'] == label], by_label=False))
    timing = ('active_ms', 'start_to_contact_ms')
    out['complete_timing_summary.csv'] = csv_bytes(
        r for r in summarize(complete) if r['metric'] in timing)
    out['complete_timing_loop_vs_push.csv'] = csv_bytes(
        r for r in effects(complete) if r['metric'] in timing)
    return strokes, out


def save(name, content):
    path = OUTPUT / name
    if path.exists():
        if path.read_bytes() != content:
            raise FileExistsError(f'{path} differs, refusing to replace it')
        return
    with path.open('xb') as f:
        f.write(content)


if __name__ == '__main__':
    from plots import figures

    OUTPUT.mkdir(exist_ok=True)
    data, files = tables()
    with tempfile.TemporaryDirectory(dir=HERE) as cache:
        os.environ['MPLCONFIGDIR'] = cache
        files.update(figures(data, LABELS, METRICS))
    for filename, content in files.items():
        save(filename, content)
    print(f'{len(data)} strokes, {len(files)} outputs saved or matched in {OUTPUT}')
