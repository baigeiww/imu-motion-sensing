"""Derive wrist-speed peaks exclusively from a player's own video pose track."""
import csv
import time

import numpy as np

from regions import SIDES, START, WORK

CONF = 0.4
SHOULDER_Q = 75
WRIST_Q = 90
FRACTION = 0.50
REACH_MARGIN = 0.5
BACK_MARGIN = 0.75
GAP_S = 0.5
MAX_FILL = 2
KERNEL = np.array([1., 2., 3., 2., 1.])/9
FIELDS = ['session', 'player', 't_video_s', 'score', 'wrist']


def speed(points, valid, t, width):
    """Central difference and centred smoothing. Do not span long gaps."""
    a = points.astype(float).copy()
    a[~valid] = np.nan
    idx = np.flatnonzero(valid)
    for l, r in zip(idx[:-1], idx[1:]):
        if 1 < r-l <= MAX_FILL+1:
            alpha = (t[l+1:r]-t[l])/(t[r]-t[l])
            a[l+1:r] = a[l]+alpha[:, None]*(a[r]-a[l])
    v = np.full(len(t), np.nan)
    v[1:-1] = np.linalg.norm(a[2:]-a[:-2], axis=1)/(t[2:]-t[:-2])/width
    return np.convolve(v, KERNEL, mode='same')


def peaks(t, v, eligible, threshold):
    # Reject peaks centred on imputed data. Compare actual PTS for refractory time.
    loc = np.flatnonzero(eligible[1:-1] & (v[1:-1] >= threshold) &
                         (v[1:-1] > v[:-2]) & (v[1:-1] >= v[2:]))+1
    chosen = []
    for i in sorted(loc, key=lambda j: -v[j]):
        if all(abs(t[i]-t[j]) >= GAP_S for j in chosen):
            chosen.append(i)
    return sorted(chosen)


def analyse(data):
    pose, scores = data['keypoints'], data['scores']
    t, supported = data['t_video_s'], data['supported']
    x, y, r, b = data['roi']
    visible = ((scores >= CONF) & (pose[:, :, 0] >= x) & (pose[:, :, 0] < r)
               & (pose[:, :, 1] >= y) & (pose[:, :, 1] < b))
    shoulders = visible[:, 5] & visible[:, 6]
    # A fixed scale prevents near-profile shoulder foreshortening from creating spikes.
    widths = np.linalg.norm(pose[:, 5]-pose[:, 6], axis=1)
    width = float(np.percentile(widths[supported & shoulders], SHOULDER_Q))
    assert np.isfinite(width) and width > 0
    centre = pose[:, 5:7].mean(axis=1)
    direction = 1 if x == 0 else -1
    arms, reach = [], []
    for j in (9, 10):
        eligible = supported & visible[:, j] & shoulders
        relative = pose[:, j]-centre
        v = speed(relative, eligible, t, width)
        reach.append(float(np.median(relative[eligible, 0])*direction/width)
                     if eligible.any() else 0.)
        usable = v[eligible & np.isfinite(v)]
        med, fast = np.percentile(usable, [50, WRIST_Q]) if len(usable) else (0., -1.)
        arms.append((fast, med, v, eligible))
    # Reliable table-side separation takes precedence over the faster free arm.
    use_reach = min(a[0] for a in arms) > 0 and abs(reach[0]-reach[1]) >= REACH_MARGIN
    k = int(np.argmax(reach)) if use_reach else int(arms[1][0] > arms[0][0])
    fast, med, v, eligible = arms[k]
    assert fast > 0
    threshold = med+FRACTION*(fast-med)
    # In these camera views, a strongly reversed shoulder order occurs on walk-aways.
    back = pose[:, 6, 0]-pose[:, 5, 0] > BACK_MARGIN*width
    loc = peaks(t, v, eligible & ~back, threshold)
    wrist = SIDES[k]
    low = np.min(scores[:, [5, 6, 9+k]], axis=1) < CONF
    low_both = np.min(scores[:, [5, 6, 9, 10]], axis=1) < CONF
    stats = dict(wrist=wrist, reach=reach, use_reach=bool(use_reach), n=len(t), low=int(low.sum()), low_any=int(low_both.sum()),
                 unsupported=int((~supported).sum()), width=width, median=float(med),
                 p90=[float(a[0]) for a in arms], threshold=float(threshold), count=len(loc),
                 usable=int((eligible & ~back & np.isfinite(v)).sum()))
    return stats, loc, v


def session_rows(s):
    rows, details = [], {}
    for side in SIDES:
        with np.load(WORK/f'pose_{s}_{side}.npz') as data:
            stats, loc, v = analyse(data)
            details[side] = stats
            t = data['t_video_s']
            rows.extend((s, side, f'{t[i]:.6f}', f'{v[i]:.6f}', stats['wrist']) for i in loc)
    return sorted(rows, key=lambda row: float(row[2])), details


if __name__ == '__main__':
    for s in START:
        tic = time.monotonic()
        rows, details = session_rows(s)
        with (WORK/f'vision_detections_{s}.csv').open('x', newline='') as f:
            writer = csv.writer(f)
            writer.writerow(FIELDS)
            writer.writerows(rows)
        print(s, time.monotonic()-tic, details)
