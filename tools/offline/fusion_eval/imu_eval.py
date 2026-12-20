"""Offline IMU detections and reference evaluation. Run from any directory."""
import argparse
import json
from pathlib import Path
from types import SimpleNamespace

import numpy as np

import eval_detections as ev

HERE = Path(__file__).resolve().parent
DATA = ev.ROOT / '测量数据'
DOC = ev.LABELS.parent
SKIP = {'20261219_183238': 9., '20261219_184821': 12.5, '20261219_185121': 11.5}
LAG = {'left': .120, 'right': .059}
GRID = [(kind, q) for kind in ('gyro', 'jerk', 'mix', 'impact') for q in (97, 98.5, 99.3)]
GAP = .5
BASE = 350.
MAIN = .30


def signal(session, slot):
    player = ev.PLAYERS[slot]
    folder = DATA / session
    meta = json.loads((folder / 'meta.json').read_text())
    rows = ev.read_csv(folder / f'imu_retimed_raw_{slot}.csv')
    ns = np.array([int(r['retimedNs']) for r in rows])
    t0 = int(meta['videoStartNanos'])
    t = (ns-t0)/1e9 - LAG[player]
    dt = np.diff(t)
    assert np.all(dt > 0)
    valid = np.diff([int(r['segmentId']) for r in rows]) == 0
    acc, gyro = [np.array([[float(r[pre+axis+unit]) for axis in 'xyz'] for r in rows])
                 for pre, unit in [('a', 'G'), ('g', 'Dps')]]
    raw = np.linalg.norm(gyro, axis=1)
    smooth = np.convolve(raw, np.ones(5)/5, 'same')
    delta = np.diff(acc, axis=0)
    jerk = np.r_[0., np.where(valid, np.linalg.norm(delta, axis=1)/dt, 0.)]
    # A brief impulse stands out against a smooth swing in the second difference.
    impact = np.r_[0., np.linalg.norm(np.diff(delta, axis=0), axis=1)
                   * (valid[:-1] & valid[1:]), 0.]
    return SimpleNamespace(t=t, ns=ns, t0=t0, acc=acc, a=np.linalg.norm(acc, axis=1),
                           g=smooth, raw=raw, jerk=jerk, impact=impact, valid=valid,
                           use=t >= SKIP[session], session=session, player=player)


def maxima(x):
    return np.flatnonzero((x[1:-1] >= x[:-2]) & (x[1:-1] > x[2:])) + 1


def detect(s, kind, q, contrast=False):
    score = {'gyro': s.g, 'jerk': s.jerk, 'mix': np.sqrt(s.jerk*s.g),
             'impact': s.impact}[kind]
    if contrast:
        windows = np.lib.stride_tricks.sliding_window_view(np.pad(score, 20, mode="edge"), 41)
        score = score / np.sqrt(np.median(windows, axis=1) + np.median(score[s.use]))
    threshold = np.percentile(score[s.use], q)
    peaks = maxima(score)
    peaks = peaks[s.use[peaks] & (score[peaks] >= threshold)]
    blocked = np.zeros(len(score), bool)
    events = []
    for i in peaks[np.argsort(-score[peaks], kind='stable')]:
        if blocked[i]:
            continue
        lo, hi = np.searchsorted(s.t, [s.t[i]-GAP, s.t[i]+GAP])
        blocked[lo:hi] = True
        events.append(ev.Event(float(s.t[i]), float(score[i]/threshold)))
    return sorted(events)


def inputs():
    ref = ev.load([ev.LABELS], True)
    assert set(ref) == {(s, p) for s in SKIP for p in LAG}
    base = {k: [] for k in ref}
    signals = {}
    for session, skip in SKIP.items():
        for r in ev.read_csv(DOC / f'candidates_{session}.csv'):
            assert ev.PLAYERS[r['sensor']] == r['player']
            base[session, r['player']].append(ev.Event(float(r['t_video_s']), float(r['peak_gyro_dps']), r['id']))
        for slot, player in ev.PLAYERS.items():
            key = session, player
            s = signals[key] = signal(session, slot)
            base[key].sort()
            assert ref[key][0].t >= skip
    return ref, base, signals


def sweep(ref, signals):
    grid = {h: {k: detect(s, *h) for k, s in signals.items()} for h in GRID}
    stats = {h: {tol: ev.evaluate(ref, det, tol, SKIP) for tol in ev.TOLS}
             for h, det in grid.items()}

    def choose(sessions):
        def objective(h):
            c = ev.total(v for k, v in stats[h][MAIN].items() if k[0] in sessions)
            return c.f1, c.precision
        return max(GRID, key=objective)
    folds = {s: choose(SKIP.keys()-{s}) for s in SKIP}
    held = {k: grid[folds[k[0]]][k] for k in ref}
    return grid, stats, choose(SKIP), folds, held


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--out', type=Path, help='write new result files here (no overwrite)')
    p.add_argument('--claps', action='store_true', help='check MP4 sync with local FFmpeg')
    args = p.parse_args()
    from diagnose import audit, replay, shift
    from collections import Counter

    ref, base, signals = inputs()
    grid, stats, best, folds, held = sweep(ref, signals)
    rows = audit(ref, base, signals)
    print('reference', len(ev.read_csv(ev.LABELS)), sum(map(len, ref.values())))
    print('best', best, 'folds', folds)

    def metrics(c):
        return f'{c.tp} | {ev.pct(c.recall)} | {ev.pct(c.precision)} | {ev.pct(c.f1)}'

    def both(counts):
        a, b = counts
        return f'{a.ref} | {a.det} | {metrics(a)} | {metrics(b)} | {a.shared}/{b.shared}'

    for name, det in [('base', base), ('fixed', grid[best]), ('held', held)]:
        by_tol = [ev.evaluate(ref, det, tol, SKIP) for tol in ev.TOLS]
        print(name)
        for k in sorted(ref):
            print('|', k[0][-6:], k[1], '|', both([d[k] for d in by_tol]), '|')
        for player in [*LAG, 'all']:
            print('|', player, '|', both([ev.total(v for k, v in d.items()
                  if player == 'all' or k[1] == player) for d in by_tol]), '|')
        if name == 'held':
            for session, h in folds.items():
                train = ev.total(v for k, v in stats[h][MAIN].items() if k[0] != session)
                print('|', session[-6:], '|', *h, '|', ev.pct(train.f1), '|',
                      both([ev.total(v for k, v in d.items() if k[0] == session) for d in by_tol]), '|')

    for h, table in stats.items():
        print('|', *h, '|', both([ev.total(d.values()) for d in table.values()]), '|')

    for session in [*SKIP, 'all']:
        subset = [r for r in rows if session in (r['session'], 'all')]
        misses = [r for r in subset if r['reason'] != 'covered']
        reasons = Counter(r['reason'] for r in misses)
        print('|', session[-6:], '|', len(misses), '|', reasons['below'], '|',
              reasons['suppressed'], '|', reasons['edge'], '|', reasons['no_local_peak'], '|',
              sum(r['segment_break_ms'] > 0 for r in misses), '|',
              ' | '.join(f'{np.median([r[f] for r in misses]):.2f}' for f in
                         ['smooth_max_dps', 'acc_max_g', 'jerk_max_g_s']), '|')
        if session != 'all':
            k = session, 'right'
            zero_lag = [e._replace(t=e.t+LAG['right']) for e in base[k]]
            results = []
            for tol in ev.TOLS:
                delta, n = shift(ref[k], base[k], tol)
                results.append(f'{len(ev.match(ref[k], base[k], tol))} → {n} | {delta*1000:+.3f}'
                               f' | {len(ev.match(ref[k], zero_lag, tol))}')
            print('shift |', session[-6:], '|', ' | '.join(results), '|')
            print('min contact spacing', min(b.t-a.t for a, b in zip(ref[k], ref[k][1:])))
            print('jerk median dt', np.median([r['jerk_dt_s'] for r in subset]))
    print('out of segment', [r['id'] for r in rows if not r['start'] <= r['contact'] <= r['end']])
    print('label breakdown', Counter((r['label'], r['reason']) for r in rows))
    print('near outside', sum(MAIN < abs(r['nearest_dt_s']) <= 2*MAIN for r in rows))
    for k, events in grid['jerk', 97].items():
        for e in events:
            covered = [r for r in ref[k] if abs(e.t-r.t) <= MAIN]
            if len(covered) > 1:
                print('shared jerk', k, e.t, covered)
    for thr in [350, 200]:
        for gap in [.8, .5]:
            c = ev.total(ev.count(ref[k], replay(signals[k], thr, gap), MAIN)
                         for k in ref if k[1] == 'right')
            print('|', thr, '|', gap, '|', c.det, '|', metrics(c), '|')
    for h in GRID:
        if h[0] != 'gyro':
            c = ev.total(ev.count(ref[k], detect(signals[k], *h, contrast=True), MAIN) for k in ref)
            print('contrast', h, c.det, metrics(c))
    if args.claps:
        from clap_check import check
        import pprint
        pprint.pprint(check(signals), width=120)
    if args.out:
        args.out.mkdir(exist_ok=True, parents=True)
        for session in SKIP:
            path = args.out / f'imu_detections_{session}.csv'
            ev.save(path, {k: v for k, v in grid[best].items() if k[0] == session})
        ev.save(args.out/'held_out.csv', held)
        ev.write_csv(args.out/'s2_audit.csv', rows[0].keys(), (r.values() for r in rows))


if __name__ == '__main__':
    main()
