"""Evaluate session,player,t_video_s,score CSVs. Times in seconds, players left/right.
Default scope is all sessions in the reference, even when a CSV has no detections.
Use --sessions to select a subset. --union keeps the first stream's time and score
for each paired detection. Scores are not assumed comparable across modalities.
"""
import argparse
import csv
import math
from collections import defaultdict
from pathlib import Path
from typing import NamedTuple

ROOT = Path(__file__).resolve().parents[3]
LABELS = ROOT / 'docs/labeling/labels_all.csv'
PLAYERS = {'1': 'left', '2': 'right'}
FIELDS = ('session', 'player', 't_video_s', 'score')
TOLS = (.15, .30)


class Event(NamedTuple):
    t: float
    score: float = 1.
    id: str = ''


class Counts(NamedTuple):
    ref: int
    det: int
    tp: int
    shared: int = 0
    excess: int = 0

    @property
    def recall(self):
        return self.tp / self.ref if self.ref else None

    @property
    def precision(self):
        return self.tp / self.det if self.det else None

    @property
    def f1(self):
        return 2 * self.tp / (self.ref + self.det) if self.ref + self.det else None


def total(rows):
    return Counts(*map(sum, zip(*rows)))


def read_csv(path, required=()):
    with open(path, encoding='utf-8-sig', newline='') as f:
        reader = csv.DictReader(f)
        missing = set(required) - set(reader.fieldnames or ())
        if missing:
            raise ValueError(f'{path}: missing {missing}')
        return list(reader)


def write_csv(path, fields, rows):
    with open(path, 'x', encoding='utf-8', newline='') as f:
        w = csv.writer(f, lineterminator='\n')
        w.writerow(fields)
        w.writerows(rows)


def load(paths, reference=False):
    groups = defaultdict(list)
    for path in paths:
        required = ('session', 'player', 'label', 'contact_t_s') if reference else FIELDS
        for i, r in enumerate(read_csv(path, required), 2):
            key = r['session'], r['player']
            if not key[0] or key[1] not in PLAYERS.values() or (
                    r.get('sensor') and PLAYERS[r['sensor']] != key[1]):
                raise ValueError(f'{path}:{i}: invalid session, sensor or player')
            events = groups[key]
            if reference and r['label'] == 'none':
                continue
            t = float(r['contact_t_s' if reference else 't_video_s'])
            score = 1. if reference else float(r['score'])
            if not math.isfinite(t) or not math.isfinite(score):
                raise ValueError(f'{path}:{i}: non-finite time or score')
            events.append(Event(t, score, r.get('id', '')))
    return {k: sorted(v) for k, v in groups.items()}


def save(path, groups):
    write_csv(path, FIELDS, ((s, p, e.t, e.score)
                            for s, e, p in sorted((s, e, p) for (s, p), events in groups.items()
                                                  for e in events)))


def match(a, b, tol):
    """Sorted events. Maximize pair count, then minimize total absolute error.
    Uncrossing two feasible pairs preserves feasibility and never raises L1 cost.
    Thus a prefix DP solves the full assignment. Integer ns keep endpoints inclusive.
    """
    if not math.isfinite(tol) or tol < 0:
        raise ValueError('invalid tolerance')
    x, y = [[round(e.t * 1e9) for e in seq] for seq in (a, b)]
    limit = round(tol * 1e9)
    prev = [(0, 0)] * (len(y) + 1)
    trace = []
    for u in x:
        row, steps = [(0, 0)], bytearray()
        for j, v in enumerate(y):
            best, step = (prev[j+1], 1) if prev[j+1] >= row[j] else (row[j], 2)
            d = abs(u-v)
            if d <= limit:
                n, cost = prev[j]
                if (n+1, cost-d) > best:
                    best, step = (n+1, cost-d), 3
            steps.append(step)
            row.append(best)
        trace.append(steps)
        prev = row
    i, j = len(x), len(y)
    pairs = []
    while i and j:
        step = trace[i-1][j-1]
        if step == 3:
            pairs.append((i-1, j-1))
        i -= step & 1
        j -= step >> 1
    return pairs[::-1]


def count(ref, det, tol):
    pairs = match(ref, det, tol)
    times = [round(r.t*1e9) for r in ref]
    w = round(tol*1e9)
    degree = [sum(abs(round(e.t*1e9)-t) <= w for t in times) for e in det]
    return Counts(len(ref), len(det), len(pairs),
                  sum(n > 1 for n in degree), sum(max(0, n-1) for n in degree))


def evaluate(ref, det, tol, sessions):
    return {k: count(ref.get(k, []), det.get(k, []), tol)
            for k in sorted(ref.keys() | det.keys()) if k[0] in sessions}


def union(a, b, tol=.2):
    merged = {}
    for k in a.keys() | b.keys():
        first, second = a.get(k, []), b.get(k, [])
        used = {j for _, j in match(first, second, tol)}
        merged[k] = sorted(first + [e for j, e in enumerate(second) if j not in used])
    return merged


def pct(x):
    return '—' if x is None else f'{100*x:.1f}'


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('csv', nargs='+', type=Path)
    p.add_argument('--labels', type=Path, default=LABELS)
    p.add_argument('--sessions', nargs='+')
    p.add_argument('--tol', nargs='+', type=float, default=TOLS)
    p.add_argument('--union', nargs='+', type=Path, help='second stream, deduplicate across streams')
    p.add_argument('--gap', type=float, default=.2)
    p.add_argument('--out', type=Path, help='save evaluated detections to a new file')
    args = p.parse_args()
    ref, det = load([args.labels], True), load(args.csv)
    if args.union:
        det = union(det, load(args.union), args.gap)
    known = {k[0] for k in ref}
    sessions = set(args.sessions or known)
    unknown = (sessions | {k[0] for k in det}) - known
    if unknown or not sessions:
        p.error(f'invalid session scope, unknown sessions {unknown}')
    det = {k: v for k, v in det.items() if k[0] in sessions}
    if args.out:
        save(args.out, det)
    print('tol session player ref det tp shared excess recall% precision% F1%')
    for tol in args.tol:
        result = evaluate(ref, det, tol, sessions)
        for k, c in [*result.items(), (('ALL', 'both'), total(result.values()))]:
            print(tol, *k, *c, pct(c.recall), pct(c.precision), pct(c.f1))


if __name__ == '__main__':
    main()
