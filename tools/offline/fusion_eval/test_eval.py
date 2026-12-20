"""Synthetic matching tests and reproducibility checks against the supplied recordings."""
import itertools
import unittest

import eval_detections as ev
from diagnose import audit, shift
from imu_eval import HERE, SKIP, inputs, sweep


def events(*times):
    return [ev.Event(t) for t in times]


class Logic(unittest.TestCase):
    def test_optimum_against_brute_force(self):
        seqs = [events(*s) for n in range(4) for s in
                itertools.combinations_with_replacement([0, .15, .3, .45], n)]
        for a, b in itertools.product(seqs, repeat=2):
            possible = []
            for n in range(min(len(a), len(b))+1):
                for x in itertools.combinations(a, n):
                    for y in itertools.permutations(b, n):
                        dist = [round(abs(u.t-v.t)*1e9) for u, v in zip(x, y)]
                        if all(d <= 150000000 for d in dist):
                            possible.append((n, -sum(dist)))
            pairs = ev.match(a, b, .15)
            got = len(pairs), -sum(round(abs(a[i].t-b[j].t)*1e9) for i, j in pairs)
            self.assertEqual(got, max(possible))

    def test_boundaries_and_reuse(self):
        self.assertEqual(ev.count(events(.7, 1.3), events(1), .3), ev.Counts(2, 1, 1, 1, 1))
        self.assertEqual(ev.count(events(1.300001), events(1), .3).tp, 0)
        self.assertEqual(ev.count(events(1), [], .3).recall, 0)
        self.assertIsNone(ev.count([], events(1), .3).recall)

    def test_union_keeps_unpaired_events_and_groups(self):
        a = {('x', 'left'): events(1)}
        b = {('x', 'left'): events(.8, 1.1), ('x', 'right'): events(1), ('y', 'left'): events(1)}
        out = ev.union(a, b)
        self.assertEqual(out['x', 'left'], events(.8, 1))
        self.assertEqual(out['x', 'right'], events(1))
        self.assertEqual(out['y', 'left'], events(1))
        self.assertEqual(ev.union(a, {('x','left'): events(1.2)}), a)
        self.assertEqual(ev.union(b, b), b)

    def test_shift_inclusive_and_minimal(self):
        self.assertEqual(shift(events(1, 2), events(1.4, 2.4), .3), (-.1, 2))
        self.assertEqual(shift(events(1), events(2.31), .3), (0., 0))
        self.assertEqual(shift(events(1), events(2.3), .3), (-1., 1))


class Recordings(unittest.TestCase):
    def test_regenerate_and_reload(self):
        ref, base, signals = inputs()
        rows = audit(ref, base, signals)
        self.assertEqual(ev.read_csv(HERE/'s2_audit.csv'),
                         [{k: str(v) for k, v in row.items()} for row in rows])
        grid, _, best, _, held = sweep(ref, signals)
        self.assertEqual(ev.load([HERE/'held_out.csv']), held)
        files = [HERE/f'imu_detections_{s}.csv' for s in SKIP]
        self.assertEqual(ev.load(files), grid[best])
        for det in [grid[best], held]:
            for group in det.values():
                self.assertTrue(all(y.t-x.t >= .5 for x, y in zip(group, group[1:])))
                self.assertTrue(all(e.score >= 1 for e in group))


if __name__ == '__main__':
    unittest.main()
