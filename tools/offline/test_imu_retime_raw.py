"""Synthetic tests for imu_retime_raw. Synthetic data proves the logic only, not real accuracy."""
import sys
import unittest
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).parent))
import imu_retime_raw as m  # noqa: E402


def simulate(ncb=1500, drop=(), seed=1, T=1.0003e7):
    rng = np.random.default_rng(seed)
    n = ncb * 4
    true = 5e9 + np.arange(n) * T
    ends = true[3::4]  # last frame of each callback
    lat = rng.exponential(15e6, ncb)
    lat[rng.random(ncb) < 0.3] = rng.uniform(0, 1e6, (rng.random(ncb) < 0.3).sum()) if False else 0
    lat = np.where(rng.random(ncb) < 0.3, rng.uniform(0, 1e6, ncb), lat)  # 30% near-min
    R = ends + 2e6 + lat
    R = np.maximum.accumulate(R)
    keep = np.ones(ncb, bool)
    keep[list(drop)] = False
    tf = true.reshape(ncb, 4)[keep].ravel()
    return R[keep].astype(np.int64), np.full(keep.sum(), 4), tf


class T(unittest.TestCase):
    def test_no_loss(self):
        R, nf, tf = simulate()
        r = m.retime(R, nf)
        self.assertEqual(r["segments"], 1)
        self.assertLess(abs(r["T_ns"] - 1.0003e7), 2e3)  # 0.002 ms
        u = np.array([f[4] for f in r["frames"]], float)
        err = u - tf
        err -= np.median(err)  # offset = unobservable min latency
        self.assertLess(np.abs(err).max(), 3e6)
        self.assertGreaterEqual(min(f[5] for f in r["frames"]), 0)

    def test_dropped_callback(self):
        R, nf, tf = simulate(drop=(700,))
        r = m.retime(R, nf)
        self.assertEqual(r["segments"], 2)
        self.assertEqual(r["lost_frames"], 4)
        self.assertEqual(len(r["frames"]), len(tf))
        u = np.array([f[4] for f in r["frames"]], float)
        err = u - tf
        err -= np.median(err)
        self.assertLess(np.abs(err).max(), 4e6)
        # the gap across the loss is preserved (not invented)
        seg_gap = (u[2800] - u[2799]) / 1e7
        self.assertGreater(seg_gap, 4.5)


if __name__ == "__main__":
    unittest.main()
