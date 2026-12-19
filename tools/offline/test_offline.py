"""Exercise the offline CSV pipeline with deterministic synthetic recordings."""

from contextlib import redirect_stdout
import csv
import io
import json
from pathlib import Path
import tempfile
import unittest

import numpy as np

import align_eval
import imu_axes
import imu_events

NS = imu_events.NS
ORIGIN = 526984618410280
CHANNELS = ["axG", "ayG", "azG", "gxDps", "gyDps", "gzDps"]


class OfflineTests(unittest.TestCase):
    def setUp(self):
        local_tmp = Path(__file__).resolve().parent / "tmp"
        local_tmp.mkdir(exist_ok=True)
        self.tmp = tempfile.TemporaryDirectory(dir=local_tmp)
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)

    def write_csv(self, name, header, rows):
        path = self.root / name
        with path.open("w", newline="", encoding="utf-8") as file:
            writer = csv.writer(file)
            writer.writerow(header)
            writer.writerows(rows)
        return path

    def read_csv(self, path):
        with path.open(newline="", encoding="utf-8") as file:
            return list(csv.DictReader(file))

    def test_five_swings_and_three_taps(self):
        times = np.arange(1000) / 100
        swing_times = [1, 2, 3, 4, 5]
        tap_times = [7, 7.5, 8]
        gyro = sum(400 * np.exp(-((times - peak) / 0.05) ** 2) for peak in swing_times)
        acc = 1 + sum(15 * np.exp(-((times - peak) / 0.009) ** 2) for peak in tap_times)
        rows = [["imu", ORIGIN + round(t * NS), 0, 0, a, g, 0, 0]
                for t, a, g in zip(times, acc, gyro)]
        rows.insert(0, ["vision", ORIGIN - NS, "", "", "", "", "", ""])
        self.write_csv("imu.csv", ["type", "tNanos", *CHANNELS], rows)
        output = self.root / "events_imu.csv"
        with redirect_stdout(io.StringIO()) as console:
            imu_events.main([str(self.root), "--out", str(output)])
        swings = self.read_csv(output)
        taps = self.read_csv(self.root / "events_imu_taps.csv")
        self.assertEqual(len(swings), len(swing_times))
        self.assertEqual(len(taps), len(tap_times))
        np.testing.assert_allclose([float(row["tRelSec"]) for row in swings], swing_times, atol=0.01)
        np.testing.assert_allclose([float(row["tRelSec"]) for row in taps], tap_times, atol=0.01)
        self.assertTrue(all(row["accClipped"] == "True" for row in taps))
        self.assertIn("100.000 Hz", console.getvalue())

    def test_gravity_axes(self):
        vectors = [(0, 0, 1), (-1, 0, 0), (0, 1, 0)]
        rows = [["imu", ORIGIN + i * NS // 10, *vectors[i // 10], 0, 0, 0]
                for i in range(30)]
        self.write_csv("imu.csv", ["type", "tNanos", *CHANNELS], rows)
        with redirect_stdout(io.StringIO()) as console:
            imu_axes.main([str(self.root), "--windows", "0:1,1:2,2:3"])
        self.assertEqual(
            [line.rsplit("=", 1)[-1] for line in console.getvalue().splitlines() if "dominant=" in line],
            ["+Z", "-X", "+Y"],
        )

    def test_elbow_alignment_with_offset(self):
        columns = ["ptsNs"] + [f"k{k}_{part}" for k in (6, 8, 10) for part in "xys"]
        peaks = [1, 2, 3, 4]
        pose = []
        for i in range(101):
            time = i / 20
            angle = 70 + 75 * max(0, 1 - min(abs(time - peak) for peak in peaks) / 0.2)
            rad = np.radians(angle)
            score = 0.4 if i == 60 else 0.9
            pose.append([round(time * NS), 1, 0, score, 0, 0, score, np.cos(rad), np.sin(rad), score])
        pose_path = self.write_csv("pose.csv", columns, pose)
        stamps, _ = align_eval.read_pose(pose_path, "right")
        self.assertNotIn(3 * NS, stamps)
        meta = self.root / "meta.json"
        meta.write_text(json.dumps({"videoStartNanos": str(ORIGIN)}), encoding="utf-8")
        offset_ms = 250
        event_times = [ORIGIN + secs * NS + offset_ms * 1_000_000 for secs in (1, 2, 5)]
        events = self.write_csv("events_imu.csv", ["tNanos", "tRelSec"],
                                [[stamp, (stamp - ORIGIN) / NS] for stamp in event_times])
        with redirect_stdout(io.StringIO()) as console:
            align_eval.main([str(pose_path), str(events), "--side", "right", "--meta", str(meta),
                             "--video-start-offset-ms", str(offset_ms), "--tol-ms", "60"])
        rows = self.read_csv(self.root / "align_report.csv")
        self.assertEqual([row["status"] for row in rows],
                         ["match", "match", "miss", "miss", "false_hit"])
        self.assertEqual([float(row["absErrorMs"]) for row in rows[:2]], [0.0, 0.0])
        self.assertIn("median / mean absolute timing error: 0.000 / 0.000 ms", console.getvalue())
        fallback = self.root / "fallback.csv"
        with redirect_stdout(io.StringIO()):
            align_eval.main([str(pose_path), str(events), "--side", "right", "--out", str(fallback),
                             "--video-start-offset-ms", str(offset_ms), "--tol-ms", "60"])
        self.assertEqual(self.read_csv(fallback), rows)

    def test_alignment_maximizes_match_count(self):
        rows = align_eval.match_events([0, 10], [6, 14], 6)
        self.assertEqual(rows, [("match", 0, 6), ("match", 10, 14)])


if __name__ == "__main__":
    unittest.main()
