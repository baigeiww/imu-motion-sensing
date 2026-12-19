"""Synthetic-truth tests for imu_fusion (logic only; says nothing about real-world accuracy)."""
import math
import sys
import unittest
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).parent))
import imu_fusion as F


def synth(seconds=20.0, hz=100.0, gyro_bias=(0.5, -0.4, 0.3), static_s=2.0, seed=1):
    """Rotate about a slowly varying axis; truth quaternions, ideal accel + noisy biased gyro."""
    rng = np.random.default_rng(seed)
    n = int(seconds * hz)
    dt = 1.0 / hz
    t = np.arange(n) * dt
    w_true = np.zeros((n, 3))
    for i in range(n):
        if t[i] >= static_s:
            tt = t[i] - static_s
            w_true[i] = np.radians([60 * math.sin(2 * math.pi * 0.3 * tt), 40 * math.sin(2 * math.pi * 0.2 * tt + 1),
                                    30 * math.cos(2 * math.pi * 0.25 * tt)])
    q = F.q_from_euler(0.3, 0.2, 0.0)
    qs = np.empty((n, 4))
    for i in range(n):
        if i:
            q = q + 0.5 * F.qmul(q, np.array([0.0, *w_true[i]])) * dt
            q /= np.linalg.norm(q)
        qs[i] = q
    acc = np.array([F.up_in_body(q) for q in qs]) + rng.normal(0, 0.01, (n, 3))
    gyro = np.degrees(w_true) + np.array(gyro_bias) + rng.normal(0, 0.1, (n, 3))
    rp_true = F.rp_series(qs)
    return t, acc, gyro, qs, rp_true


def tilt_err(qa, qb):
    return F.angle_between_deg(np.array([F.up_in_body(q) for q in qa]), np.array([F.up_in_body(q) for q in qb]))


class FusionTests(unittest.TestCase):
    def setUp(self):
        self.t, self.acc, self.gyro, self.qs, self.rp = synth()
        self.data = {"t": self.t, "acc": self.acc, "gyro": self.gyro, "rp": self.rp, "yaw": np.zeros(len(self.t))}

    def test_static_window_and_bias(self):
        bias, win = F.estimate_bias(self.t, self.acc, self.gyro)
        self.assertIsNotNone(win)
        self.assertLess(self.t[win[1] - 1], 2.2)
        self.assertLess(np.abs(bias - [0.5, -0.4, 0.3]).max(), 0.1)

    def test_filters_converge_from_wrong_start(self):
        dt = F.time_steps(self.t, "fixed")
        bias, _ = F.estimate_bias(self.t, self.acc, self.gyro)
        g = np.radians(self.gyro - bias)
        q0 = F.q_from_euler(math.radians(-60), math.radians(50), 0.0)  # deliberately 90 deg wrong
        for name, qs in (("madgwick", F.madgwick(dt, self.acc, g, q0, beta=0.3)),
                         ("comp", F.complementary(dt, self.acc, g, q0, kp=3.0))):
            e = tilt_err(qs, self.qs)
            self.assertLess(e[int(5 / 0.01):].max(), 3.0, name)  # converged after 5 s
            self.assertLess(e[0], 120)

    def test_bias_removed_gyro_only_beats_biased_drift(self):
        dt = F.time_steps(self.t, "fixed")
        q0 = self.qs[0]
        bias, _ = F.estimate_bias(self.t, self.acc, self.gyro)
        good = F.gyro_integrate(dt, self.acc, np.radians(self.gyro - bias), q0)
        bad = F.gyro_integrate(dt, self.acc, np.radians(self.gyro), q0)
        self.assertLess(tilt_err(good, self.qs)[-1], tilt_err(bad, self.qs)[-1])
        self.assertLess(tilt_err(good, self.qs)[-1], 3.0)

    def test_run_pipeline_rms_small(self):
        res = F.run(self.data, "fixed", beta=0.1, kp=1.0)
        for key in ("madgwick", "comp"):
            rp = F.rp_series(res[key])
            d = F.wrap180(rp - self.rp)
            self.assertLess(F.rms(d[:, 0]), 3.0, key)
            self.assertLess(F.rms(d[:, 1]), 3.0, key)

    def test_linear_acceleration_zero_when_only_gravity(self):
        lin = F.linear_acceleration(self.qs, np.array([F.up_in_body(q) for q in self.qs]))
        self.assertLess(np.abs(lin).max(), 1e-6)

    def test_linear_acceleration_known_push(self):
        # body at rest-level orientation, extra 2 g along world x
        q = np.array([1.0, 0, 0, 0])
        lin = F.linear_acceleration(np.array([q]), np.array([[2.0, 0, 1.0]]))
        self.assertAlmostEqual(lin[0, 0], 2 * F.G, places=6)
        self.assertAlmostEqual(lin[0, 2], 0.0, places=6)

    def test_fixed_dt_ignores_jitter_real_dt_uses_it(self):
        t = np.array([0.0, 0.01, 0.05, 0.06, 0.2])
        self.assertTrue(np.allclose(F.time_steps(t, "fixed"), [0, .05, .05, .05, .05]))
        self.assertTrue(np.allclose(F.time_steps(t, "real", max_dt=0.1), [0, .01, .04, .01, .1]))

    def test_euler_roundtrip_matches_onboard_convention(self):
        for r, p in ((-59.8, 83.7), (10, -20), (170, 5)):
            q = F.q_from_euler(math.radians(r), math.radians(p), 0.3)
            r2, p2 = F.q_to_roll_pitch(q)
            self.assertAlmostEqual(F.wrap180(r2 - r), 0, places=3)
            self.assertAlmostEqual(p2, p, places=3)
            self.assertTrue(np.allclose(F.up_in_body(q), F.up_from_rp(r, p), atol=1e-9))

    def test_swing_detection(self):
        t = np.arange(0, 5, 0.01)
        gyro = np.zeros((len(t), 3))
        gyro[(t > 2) & (t < 2.3), 0] = 800
        sw = F.detect_swings(t, gyro)
        self.assertEqual(len(sw), 1)
        self.assertLess(t[sw[0][0]], 2.0)
        self.assertGreater(t[sw[0][1]], 2.3)

    def test_no_static_window_gives_zero_bias(self):
        rng = np.random.default_rng(0)
        acc = rng.normal(0, 1, (500, 3))
        gyro = rng.normal(0, 100, (500, 3))
        bias, win = F.estimate_bias(np.arange(500) * 0.01, acc, gyro)
        self.assertIsNone(win)
        self.assertTrue((bias == 0).all())


if __name__ == "__main__":
    unittest.main()
