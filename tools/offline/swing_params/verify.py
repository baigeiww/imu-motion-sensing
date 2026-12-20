"""Cross-check the exported estimates directly against the named input channels."""
import math
import statistics
from collections import Counter

import numpy as np
from PIL import Image

from analyze import DATA, OUTPUT, METRICS, SMALL, read_csv, at_rail, measure


def check_stroke(row, samples):
    t = [1000 * x['t_rel_contact_s'] for x in samples]
    g = [(x['gxDps'], x['gyDps'], x['gzDps']) for x in samples]
    a = [(x['axG'], x['ayG'], x['azG']) for x in samples]
    norms = [math.hypot(*v) for v in g]
    peak = max(norms)
    p = norms.index(peak)
    i = next(i for i, v in enumerate(norms) if v > peak / 5)
    j = next((k for k in range(p+1, len(t)) if norms[k] < peak / 5), len(t))
    last = min(j, len(t)-1)
    # Use the midpoints to the adjacent raw codes as the rail thresholds.
    def saturated(values, limit):
        return sum(any(c >= limit*32766.5/32768 or c <= -limit*32767.5/32768
                       for c in v) for v in values)
    expected = dict(gyro_peak_dps=peak, gyro_peak_rel_ms=t[p],
                    active_ms=t[last]-t[i], start_to_contact_ms=-t[i],
                    accel_peak_g=max(math.hypot(*v) for v in a),
                    v_rot_peak_mps=.09*math.radians(max(math.hypot(x,y) for x,y,_ in g)),
                    left_censored=i == 0, right_censored=j == len(t), samples=len(t),
                    gyro_sat_samples=saturated(g, 2000), accel_sat_samples=saturated(a, 16))
    for key, val in expected.items():
        assert math.isclose(float(row[key]), val, abs_tol=1e-9), (row['stroke_id'], key)
    if 'complete_timing' in row:
        gaps = [b-a for a,b in zip(t, t[1:])]
        ok = 0 < i < p and j < len(t) and t[0] <= 0 <= t[-1]
        assert int(row['complete_timing']) == (ok and max(gaps) <= 2*statistics.median(gaps))


def check_summary(rows, filename):
    table = read_csv(OUTPUT/filename)
    for line in table:
        key, level = line['group'], line['level']
        values = [float(r[line['metric']]) for r in rows
                  if (key == 'all' or r[key] == level)
                  and ('label' not in line or r['label'] == line['label'])]
        assert len(values) == int(line['n']) and int(line['small_n']) == (len(values)<SMALL)
        if len(values) > 1:
            q1, med, q3 = statistics.quantiles(values, method='inclusive')
        else:
            q1 = med = q3 = values[0]
        np.testing.assert_allclose([float(line[k]) for k in ('median','q1','q3','iqr')],
                                   [med,q1,q3,q3-q1], atol=1e-10)
    return len(table)


def check_effects(rows, filename):
    table = read_csv(OUTPUT/filename)
    rng = np.random.default_rng(int(table[0]['seed']))
    reps = int(table[0]['replicates'])
    for sign, label in ((1,'loop'), (-1,'push')):
        group = [r for r in rows if r['label']==label]
        assert all(int(d['n_'+label]) == len(group) for d in table)
        idx = rng.choice(len(group), (reps,len(group)), replace=True)
        for d in table:
            values = np.array([float(r[d['metric']]) for r in group])
            d['point'] = d.get('point',0) + sign*statistics.median(values)
            mid = len(values)//2
            ordered = np.sort(values[idx], axis=1)
            d['boot'] = d.get('boot',0) + sign*(ordered[:,mid]+ordered[:,(len(values)-1)//2])/2
    for d in table:
        bounds = np.interp([.025,.975], np.linspace(0,1,reps), np.sort(d['boot']))
        np.testing.assert_allclose([float(d[k]) for k in ('loop_minus_push','low95','high95')],
                                   [d['point'],*bounds], atol=1e-9)
    return len(table)


def verify():
    # Synthetic edge cases check logic only.
    for limit in (16, 2000):
        v = np.array([[-32768,0,0],[0,32767,0],[-32767,0,32766]])*limit/32768
        assert at_rail(v, limit).tolist() == [True, True, False]
    x = np.zeros((7,8))
    x[:,1] = np.arange(-3,4)/100
    x[:,7] = [2,3,1,10,10,2,1]
    m = measure(x, [0.,0.,-.09])
    assert (m['active_ms'],m['gyro_peak_rel_ms'],m['v_rot_peak_mps']) == (50,0,0)

    original = {r['stroke_id']:r for r in read_csv(DATA/'strokes.csv') if r['label']!='none'}
    segment = read_csv(OUTPUT/'per_stroke.csv')
    full = read_csv(OUTPUT/'full_windows.csv')
    for table in (segment,full):
        assert [r['stroke_id'] for r in table] == list(original)
    for r,w in zip(segment,full):
        sid = r['stroke_id']
        meta = original[sid]
        assert all(r[k]==w[k]==meta[k] for k in ('label','person','player','sensor','serve','backhand'))
        rows = [{k:float(v) for k,v in s.items()} for s in read_csv(DATA/'strokes_imu'/f'{sid}.csv')]
        check_stroke(w,rows)
        check_stroke(r,[s for s in rows if float(meta['t_start']) <= s['t_video_s'] <= float(meta['t_end'])])
    counts = Counter()
    for table, prefix in [(segment,''),(full,'full_window_'),
                          ([r for r in segment if r['complete_timing']=='1'],'complete_timing_')]:
        counts['summary'] += check_summary(table, prefix+'summary.csv')
        counts['effects'] += check_effects(table, prefix+'loop_vs_push.csv')
    counts['summary'] += check_summary(segment,'by_class_breakdown.csv')
    for name in ('active_time','gyro_accel','peak_gyro','rotation_speed'):
        with Image.open(OUTPUT/(name+'.png')) as im:
            assert im.format=='PNG'
            im.verify()
        counts['png'] += 1
    counts.update(strokes=len(segment),windows=len(full))
    return counts


if __name__ == '__main__':
    print('PASS', dict(verify()))
