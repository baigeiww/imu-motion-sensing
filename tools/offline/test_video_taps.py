"""Tests for video_taps.py on a synthetic video (two blocks collide at known frames)."""
import csv, json, os, sys, tempfile, unittest
import numpy as np
import cv2

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import video_taps as vt

FPS = 30
W, H = 320, 240


def make_video(path, impact_frames, n=300):
    """Blocks approach, stop (touch) at each impact frame, then slowly retreat."""
    vw = cv2.VideoWriter(path, cv2.VideoWriter_fourcc(*"mp4v"), FPS, (W, H))
    assert vw.isOpened()
    rng = np.random.default_rng(1)
    bg = (rng.integers(90, 110, (H, W, 3))).astype(np.uint8)
    kx, ky = [0], [80]
    for k in impact_frames:  # approach 16 px/frame for 5 frames, touch at k, retreat 4 px/frame
        kx += [k - 5, k, k + 1, k + 21]
        ky += [80, 0, 0, 80]
    kx.append(n)
    ky.append(80)
    for f in range(n):
        fr = bg.copy()
        gap = float(np.interp(f, kx, ky))
        cx = 160
        cv2.rectangle(fr, (int(cx - 40 - gap), 100), (int(cx - gap), 140), (255, 255, 255), -1)
        cv2.rectangle(fr, (int(cx + gap), 100), (int(cx + 40 + gap), 140), (0, 0, 0), -1)
        vw.write(fr)
    vw.release()


class T(unittest.TestCase):
    def setUp(self):
        self.d = tempfile.mkdtemp()
        self.impacts = [60, 88, 130, 200]  # irregular spacing: 28, 42, 70 frames
        make_video(os.path.join(self.d, "video.mp4"), self.impacts)

    def test_impact_frames_found(self):
        t, d, _ = vt.motion_signal(os.path.join(self.d, "video.mp4"))
        found = [i for i, _ in vt.find_impacts(d)]
        # every true impact is found within 1 frame; extra candidates (abrupt end of a retreat) are allowed,
        # the offset matcher discards them because their spacing does not fit the IMU sequence
        for k in self.impacts:
            self.assertTrue(any(abs(k - f) <= 1 for f in found), (k, found))
        self.assertLessEqual(len(found), 2 * len(self.impacts))

    def test_offset_recovered(self):
        true_off = 0.4  # phone clock = videoStart + video_t + true_off
        vstart = 1000.0
        with open(os.path.join(self.d, "meta.json"), "w") as f:
            json.dump({"videoStartNanos": str(int(vstart * 1e9))}, f)
        with open(os.path.join(self.d, "events.csv"), "w", newline="") as f:
            w = csv.writer(f)
            w.writerow(["tNanos", "type", "detail"])
            for k in self.impacts:
                t = vstart + k / FPS + true_off
                w.writerow([int(t * 1e9), "tap", "s1 jerk=5g"])
                w.writerow([int((t + 0.01) * 1e9), "tap", "s2 jerk=5g"])
        o = vt.analyse(self.d, max_offset=3.0)
        b = o["best"]
        self.assertIsNotNone(b)
        self.assertEqual(b["n_match"], 4)
        self.assertLess(abs(b["offset_s"] - true_off), 0.04)
        self.assertIn("HIGH", vt.confidence(o, 0.05))

    def test_single_tap_is_not_confident(self):
        o = {"best": {"n_match": 1, "alts": [], "rms_s": 0.0}, "imu": [0] * 3, "impacts": [0] * 5, "fps": 30.0}
        self.assertIn("NONE", vt.confidence(o, 0.05))

    def test_match_ignores_wrong_spacing(self):
        v = np.array([10.0, 11.0, 12.5, 20.0])
        imu = np.array([5.0, 6.0, 7.5])  # offset -5 exactly
        best, _ = vt.match(v, imu, 10.0, 0.03)
        self.assertEqual(best[1], 3)
        self.assertAlmostEqual(best[0], -5.0, places=2)


if __name__ == "__main__":
    unittest.main()
