"""Audit the original peak-picking and investigate s2 misses without changing labels."""
import sys

import numpy as np

from imu_eval import BASE, DOC, MAIN, SKIP, ev, maxima

sys.path.insert(0, str(ev.ROOT/'tools/labeling'))
from make_candidates import peaks


def replay(s, threshold=BASE, gap=.8):
    return [ev.Event(round(float(s.t[i]), 2), round(float(s.g[i]), 0), str(i))
            for i in peaks(s.t, s.g, threshold, gap) if s.use[i]]


def shift(ref, det, tol):
    """Exact cardinality sweep in ns. Every feasible edge defines a closed shift
    interval. It suffices to check zero, domain bounds and all interval endpoints.
    For sorted times, pairing the earliest compatible pair is cardinality optimal.
    """
    unit = 10**9
    x, y = [[round(e.t*unit) for e in seq] for seq in (ref, det)]
    w = round(tol*unit)
    offsets = {u-v+d for u in x for v in y for d in (-w, w) if abs(u-v+d) <= unit}

    def matches(delta):
        j = n = 0
        for u in x:
            while j < len(y) and y[j]+delta < u-w:
                j += 1
            if j < len(y) and y[j]+delta <= u+w:
                n += 1
                j += 1
        return n

    n, _, delta = max((matches(d), -abs(d), d) for d in offsets | {-unit, 0, unit})
    shifted = [e._replace(t=e.t+delta/unit) for e in det]
    assert n == len(ev.match(ref, shifted, tol))
    return delta/unit, n


def audit(ref, base, signals):
    labels = {r['id']: r for r in ev.read_csv(ev.LABELS) if r['label'] != 'none'}
    segments = {r['seg_id']: r for session in SKIP
                for r in ev.read_csv(DOC / f'segments_{session}.csv')}
    out = []
    for k, s in signals.items():
        original = replay(s)
        assert [(e.t, e.score) for e in original] == [(e.t, e.score) for e in base[k]]
        if s.player != 'right':
            continue
        local = maxima(s.g)
        gaps = np.flatnonzero(~s.valid)
        for r in ref[k]:
            row = labels[r.id]
            t = r.t
            ix = np.flatnonzero(abs(s.t-t) <= MAIN)
            assert len(ix)
            i = ix[np.argmax(s.g[ix])]
            j = ix[np.argmax(s.jerk[ix])]
            loc = local[abs(s.t[local]-t) <= MAIN]
            near = min(base[k], key=lambda e: abs(e.t-t))
            overlap = [g for g in gaps if s.t[g] < t+MAIN and s.t[g+1] > t-MAIN]
            reason, winner = 'covered', ''
            if abs(near.t-t) > MAIN+1e-10:
                if not len(loc):
                    reason = 'no_local_peak'
                elif s.g[i] < BASE:
                    reason = 'below'
                elif max(s.g[loc]) < BASE:
                    reason = 'edge'
                else:
                    reason = 'suppressed'
                    m = loc[np.argmax(s.g[loc])]
                    # In this data every such peak has a strictly stronger retained
                    # neighbour inside the original exclusion interval.
                    stronger = [e for e in original if abs(s.t[int(e.id)]-s.t[m]) < .8
                                and s.g[int(e.id)] > s.g[m]]
                    assert stronger
                    winner = base[k][original.index(max(stronger, key=lambda e: e.score))].id
            out.append(dict(session=k[0], id=r.id, label=row['label'], contact=t,
                            start=float(row['t_start']), end=float(segments[r.id]['t_end']),
                            reason=reason, samples=len(ix),
                            segment_break_ms=round(max((s.t[g+1]-s.t[g] for g in overlap), default=0)*1000, 3),
                            raw_gyro_max_dps=round(max(s.raw[ix]), 2), smooth_max_dps=round(s.g[i], 2),
                            smooth_dt_s=round(s.t[i]-t, 6),
                            local_max_dps=round(max(s.g[loc]), 2) if len(loc) else '',
                            acc_max_g=round(max(s.a[ix]), 3), jerk_max_g_s=round(s.jerk[j], 2),
                            jerk_dt_s=round(s.t[j]-t, 6), nearest_id=near.id,
                            nearest_dt_s=round(near.t-t, 6), suppressor_id=winner))
    return out
