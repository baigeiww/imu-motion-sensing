"""Synthetic tests for imu_retime. Synthetic data proves the logic only, not real-world accuracy."""
import sys
import unittest
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).parent))
import imu_retime as m  # noqa: E402

P = 1e7  # 10 ms


def simulate(n=1500, drop=(), seed=0, interval_ms=30.0, drift=0.0):
    """True 100 Hz samples; delivered at BLE connection events every interval (all pending at once).

    Returns (arrival_ns, true_ns) of surviving samples, in order.
    """
    rng = np.random.default_rng(seed)
    p = P * (1 + drift)
    true = np.arange(n) * p + 5e9
    keep = np.ones(n, bool)
    keep[list(drop)] = False
    true = true[keep]
    iv = interval_ms * 1e6
    ev_phase = rng.uniform(0, iv)
    # a connection event fires at ev_phase + j*iv (+small jitter); sample is sent at the first event after it
    j = np.ceil((true - ev_phase) / iv)
    arr = ev_phase + j * iv + rng.normal(0, 3e4, len(true))
    # within a burst, callbacks are ~0.1 ms apart
    out = arr.copy()
    for b in np.unique(j):
        idx = np.flatnonzero(j == b)
        out[idx] = arr[idx[-1]] - (len(idx) - 1 - np.arange(len(idx))) * 1e5
    return out.astype(np.int64), true


class RetimeTest(unittest.TestCase):
    def test_bursts_grouped(self):
        arr, _ = simulate(300)
        r = m.retime(arr)
        self.assertEqual(r["burst"][0], 0)
        self.assertTrue(np.all(np.diff(r["burst"]) >= 0))
        self.assertLessEqual(abs(len(np.unique(r["burst"])) - 100), 2)  # 300 samples / 3 per 30 ms event

    def test_error_reduced_no_loss(self):
        arr, true = simulate(1500)
        r = m.retime(arr)
        fit = m.robust_fit(arr, r["segment"], r["gap"])
        off = np.median(arr - true)  # unknown constant latency floor: compare shape, remove median offset
        e_raw = (arr - true) - off
        e_fit = (fit - true) - np.median(fit - true)
        print(f"\nno loss: timing error std raw={e_raw.std()/1e6:.2f} ms, fit={e_fit.std()/1e6:.3f} ms, "
              f"jitter raw={m.jitter_ms(arr):.2f} fit={m.jitter_ms(fit):.3f}")
        self.assertEqual(int(r["gap"].sum()), 0)
        self.assertLess(e_fit.std(), 0.3 * e_raw.std())
        self.assertLess(m.jitter_ms(fit), 0.5 * m.jitter_ms(arr))

    def test_loss_detected_and_timing_survives(self):
        drop = list(range(400, 408)) + [900, 1100, 1101]  # 8-sample hole + 3 more
        arr, true = simulate(1500, drop=drop)
        r = m.retime(arr)
        fit = m.robust_fit(arr, r["segment"], r["gap"])
        lost = int(r["gap"].sum())
        e_fit = fit - true
        e_fit -= np.median(e_fit)
        e_raw = (arr - true) - np.median(arr - true)
        print(f"\nloss: detected {lost} of {len(drop)}, segments={r['segment'].max()+1}, "
              f"timing error std raw={e_raw.std()/1e6:.2f} ms, fit={e_fit.std()/1e6:.3f} ms, max|fit|={abs(e_fit).max()/1e6:.2f} ms")
        self.assertGreaterEqual(lost, 8)
        self.assertLessEqual(lost, len(drop) + 1)
        self.assertLess(e_fit.std(), 0.5 * e_raw.std())
        # a naive uniform grid ignoring loss is off by up to loss*10 ms; fit must not be
        self.assertLess(np.percentile(abs(e_fit), 95), 5e6)  # max is larger (short segments after holes), printed above

    def test_drift_absorbed(self):
        arr, true = simulate(3000, drift=0.009)  # sensor period 0.9 % long -> 99.11 Hz
        eff = 1e9 / m.effective_period(arr)
        print(f"\ndrift: effective rate {eff:.3f} Hz (true 99.11)")
        self.assertLess(abs(eff - 100 / 1.009), 0.3)
        r = m.retime(arr)
        self.assertLess(int(r["gap"].sum()), 5)  # drift must not be mistaken for loss

    def test_retimed_monotonic_and_same_length(self):
        arr, _ = simulate(600, drop=[100, 101, 300])
        r = m.retime(arr)
        self.assertEqual(len(r["retimed"]), len(arr))
        self.assertTrue(np.all(np.diff(r["retimed"]) > 0))

    def test_short_input(self):
        r = m.retime(np.array([1, 2, 3], dtype=np.int64))
        self.assertEqual(len(r["retimed"]), 3)
        r = m.retime(np.array([], dtype=np.int64))
        self.assertEqual(len(r["retimed"]), 0)


if __name__ == "__main__":
    unittest.main()
