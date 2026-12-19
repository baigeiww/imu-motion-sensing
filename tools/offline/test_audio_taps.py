import json, os, sys, tempfile, wave, unittest
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
import audio_taps as at

SR = 16000
CLAPS = [1.20, 1.93, 2.31, 20.40, 20.95, 21.52]   # irregular, 3 at start + 3 at end (MP4 time, s)
OFFSET = 0.090   # IMU lag = tap - audio onset (phone = videoStart + t_mp4 + OFFSET)
VSTART = 5_000_000_000_000


def make_wav(path, claps, dur=23.0, noise=0.01, seed=1):
    rng = np.random.default_rng(seed)
    x = rng.normal(0, noise, int(dur * SR))
    for c in claps:
        n = int(0.03 * SR); k = int(c * SR)
        x[k:k + n] += rng.normal(0, 1, n) * np.exp(-np.arange(n) / (0.004 * SR)) * 0.6
    x = np.clip(x, -1, 1)
    with wave.open(path, "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR)
        w.writeframes((x * 32767).astype("<i2").tobytes())


def make_imu(path, claps, offset, extra_lag=0.0, hz=100, dur=23.0, seed=2, amp=4.0):
    rng = np.random.default_rng(seed)
    t0 = VSTART + int(0.3e9)
    n = int(dur * hz)
    rows = ["type,tNanos,axG,ayG,azG"]
    tap_samples = {int(round((VSTART / 1e9 + c + offset + extra_lag - t0 / 1e9) * hz)) for c in claps}
    for i in range(n):
        a = [rng.normal(0, .01), rng.normal(0, .01), 1 + rng.normal(0, .01)]
        if i in tap_samples:
            a[0] += amp
        rows.append("imu,%d,%f,%f,%f" % (t0 + int(i * 1e9 / hz), *a))
    open(path, "w").write("\n".join(rows) + "\n")


class T(unittest.TestCase):
    def setUp(self):
        self.d = tempfile.mkdtemp()
        json.dump({"videoStartNanos": str(VSTART)}, open(os.path.join(self.d, "meta.json"), "w"))
        self.wav = os.path.join(self.d, "a.wav")
        make_wav(self.wav, CLAPS)

    def test_onsets(self):
        x, sr = at.read_wav(self.wav)
        on = at.detect_onsets(x, sr)
        self.assertEqual(len(on), 6)
        for o, c in zip(on, CLAPS):
            self.assertLess(abs(o - c), 0.003)

    def test_offset_two_sensors_and_drift(self):
        make_imu(os.path.join(self.d, "imu.csv"), CLAPS, OFFSET)
        make_imu(os.path.join(self.d, "imu_s2.csv"), CLAPS, OFFSET, extra_lag=0.020, seed=3)
        self.assertTrue(True)
        r = at.analyse(self.d, wav=self.wav)
        s1, s2 = r["sensors"]["imu.csv"], r["sensors"]["imu_s2.csv"]
        self.assertTrue(s1["ok"]); self.assertEqual(s1["n_matched"], 6)
        self.assertLess(abs(s1["offset_ms"] - OFFSET * 1000), 5)
        self.assertLess(abs(s2["offset_ms"] - (OFFSET + 0.020) * 1000), 5)
        self.assertLess(abs(r["s2_minus_s1_ms"] - 20), 5)
        self.assertLess(abs(s1["drift_ms"]), 8)
        self.assertEqual(s1["n_start"], 3); self.assertEqual(s1["n_end"], 3)

    def test_wrong_pattern_rejected(self):
        make_imu(os.path.join(self.d, "imu.csv"), [1.0, 1.5, 2.6, 21.0, 21.2, 22.0], OFFSET)
        r = at.analyse(self.d, wav=self.wav)
        self.assertFalse(r["sensors"]["imu.csv"]["ok"])

    def test_drift_detected(self):
        # IMU clock drifts: end taps 30 ms later than start taps (single merged IMU file)
        make_imu(os.path.join(self.d, "a.csv"), CLAPS[:3], OFFSET)
        make_imu(os.path.join(self.d, "e.csv"), CLAPS[3:], OFFSET + 0.030)
        t1, a1 = at.load_imu(os.path.join(self.d, "a.csv")); t2, a2 = at.load_imu(os.path.join(self.d, "e.csv"))
        taps = np.unique(np.concatenate([at.detect_imu_taps(t1, a1), at.detect_imu_taps(t2, a2)]))
        x, sr = at.read_wav(self.wav); env, dd, hop = at.envelope(x, sr)
        s = at.sync_sensor((env, dd, sr, hop), taps, VSTART, 0.015)
        self.assertTrue(s["ok"]); self.assertGreaterEqual(s["n_matched"], 3)
        self.assertLess(abs(s["drift_ms"] - 30), 6)

    def test_noise_and_decoy(self):
        # loud gym noise + a louder non-clap click (no IMU tap) inside one tap's window + random loud clicks elsewhere
        rng = np.random.default_rng(7)
        x, sr = at.read_wav(self.wav)
        x = x + rng.normal(0, 0.04, len(x))
        for tdec in (0.5, 4.0, 9.0, 13.3, 16.0):   # decoys elsewhere
            k = int(tdec * SR); x[k:k + 40] += 0.9 * np.exp(-np.arange(40) / 8.0)
        k = int((CLAPS[1] - 0.20) * SR); x[k:k + 40] += 0.95 * np.exp(-np.arange(40) / 8.0)   # louder decoy 200 ms before a real clap
        p = os.path.join(self.d, "noisy.wav")
        with wave.open(p, "wb") as w:
            w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR)
            w.writeframes((np.clip(x, -1, 1) * 32767).astype("<i2").tobytes())
        make_imu(os.path.join(self.d, "imu.csv"), CLAPS, OFFSET, amp=3.0)
        r = at.analyse(self.d, wav=p)
        s = r["sensors"]["imu.csv"]
        self.assertTrue(s["ok"], s)
        self.assertGreaterEqual(s["n_matched"], 5)
        self.assertLess(abs(s["offset_ms"] - OFFSET * 1000), 8)
        self.assertLess(s["mad_ms"], 8)


if __name__ == "__main__":
    unittest.main()
