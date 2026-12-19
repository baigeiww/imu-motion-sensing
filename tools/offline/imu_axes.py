"""Summarize static gravity readings in windows relative to the first IMU sample."""

import argparse
import csv
import math
from pathlib import Path

import numpy as np

from imu_events import NS, read_imu


def parse_windows(text):
    windows = []
    for item in text.split(","):
        try:
            start, end = map(float, item.split(":"))
        except ValueError:
            raise argparse.ArgumentTypeError(f"invalid window {item!r}; expected t0:t1") from None
        if not math.isfinite(start) or not math.isfinite(end) or not 0 <= start < end:
            raise argparse.ArgumentTypeError(f"expected finite seconds with 0 <= t0 < t1 in {item!r}")
        windows.append((start, end))
    return windows


def summarize(times, acc, windows):
    relative = (times - times[0]) / NS
    results = []
    for start, end in windows:
        selected = acc[(relative >= start) & (relative < end)]
        if not len(selected):
            results.append((0, None, None))
            continue
        mean = selected.mean(axis=0)
        axis = int(np.argmax(np.abs(mean)))
        dominant = None if mean[axis] == 0 else ("+" if mean[axis] > 0 else "-") + "XYZ"[axis]
        results.append((len(selected), mean, dominant))
    return results


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("session_dir", type=Path)
    parser.add_argument("--windows", required=True, type=parse_windows,
                        help="comma-separated t0:t1 ranges, including t0 and excluding t1")
    args = parser.parse_args(argv)
    try:
        times, values, skipped = read_imu(args.session_dir / "imu.csv")
        for (start, end), (count, mean, axis) in zip(
            args.windows, summarize(times, values[:, :3], args.windows),
        ):
            prefix = f"{start:g}:{end:g} s"
            if not count:
                print(f"{prefix}: no samples. Hint: choose a stationary interval inside the recording.")
                continue
            print(f"{prefix}: n={count}, mean ({mean[0]:+.4f}, {mean[1]:+.4f}, {mean[2]:+.4f}) g, "
                  f"dominant={axis or 'undetermined'}")
            if axis:
                print(f"  Hint: label this racket pose with {axis}, the sensor direction reading "
                      "most strongly upward while the racket is still.")
            else:
                print("  Hint: repeat this pose while holding the racket still.")
        print(f"Skipped IMU rows: {skipped}")
    except (OSError, ValueError, csv.Error) as exc:
        parser.exit(1, f"Error: {exc}\n")


if __name__ == "__main__":
    main()
