"""Detect racket swings and candidate sync taps in a session's IMU CSV."""

import argparse
import csv
import math
from pathlib import Path

import numpy as np

NS = 1_000_000_000
ACC_CLIP_G = 15.9
GYRO_CLIP_DPS = 1990.0


def read_imu(path):
    channels = ("axG", "ayG", "azG", "gxDps", "gyDps", "gzDps")
    times, values = [], []
    skipped = 0
    with path.open(newline="", encoding="utf-8-sig") as file:
        reader = csv.DictReader(file)
        if not {"type", "tNanos", *channels}.issubset(reader.fieldnames or []):
            raise ValueError(f"{path}: missing IMU columns")
        for row in reader:
            if row["type"] != "imu":
                continue
            try:
                stamp = int(row["tNanos"])
                sample = [float(row[key]) for key in channels]
                if not all(map(math.isfinite, sample)) or not 0 <= stamp <= np.iinfo(np.int64).max:
                    raise ValueError
            except (TypeError, ValueError):
                skipped += 1
                continue
            if times and stamp <= times[-1]:
                skipped += 1
                continue
            times.append(stamp)
            values.append(sample)
    if not times:
        raise ValueError(f"{path}: no valid IMU samples")
    return np.asarray(times, dtype=np.int64), np.asarray(values), skipped


def local_peaks(values):
    """Return each strict local maximum, using the middle of flat peaks."""
    edges = np.r_[0, np.flatnonzero(np.diff(values)) + 1, len(values)]
    levels = values[edges[:-1]]
    maxima = np.flatnonzero((levels[1:-1] > levels[:-2]) & (levels[1:-1] > levels[2:])) + 1
    return (edges[maxima] + edges[maxima + 1] - 1) // 2


def separate(peaks, times, priorities, gap):
    """Keep the strongest peaks first and return them in time order."""
    selected = []
    for peak in sorted(peaks, key=lambda p: (-priorities[p], p)):
        if all(abs(times[peak] - times[other]) >= gap for other in selected):
            selected.append(peak)
    return sorted(selected)


def peak_width(times, values, peak, level):
    left = right = peak
    while left > 0 and values[left - 1] >= level:
        left -= 1
    while right + 1 < len(values) and values[right + 1] >= level:
        right += 1
    if left == 0 or right == len(values) - 1:
        return None, slice(left, right + 1)
    start = np.interp(level, values[left - 1:left + 1], times[left - 1:left + 1])
    stop = np.interp(level, values[right:right + 2][::-1], times[right:right + 2][::-1])
    return (stop - start) * 1000, slice(left, right + 1)


def detect(times, values, min_gap=0.4, k=6):
    relative = (times - times[0]) / NS
    acc = np.linalg.norm(values[:, :3], axis=1)
    gyro = np.linalg.norm(values[:, 3:], axis=1)
    # Use a centered time window so the smoothing duration follows timestamps.
    left = np.searchsorted(relative, relative - 0.015)
    right = np.searchsorted(relative, relative + 0.015, side="right")
    sums = np.r_[0, np.cumsum(gyro)]
    smooth = (sums[right] - sums[left]) / (right - left)
    median_gyro = np.median(smooth)
    threshold = median_gyro + k * np.median(np.abs(smooth - median_gyro))

    median_acc = np.median(acc)
    tap_threshold = median_acc + max(0.5, k * np.median(np.abs(acc - median_acc)))
    sharp = []
    for peak in local_peaks(acc):
        if acc[peak] <= tap_threshold:
            continue
        width, _ = peak_width(relative, acc, peak, (acc[peak] + median_acc) / 2)
        if width is not None and width <= 80:
            sharp.append(peak)
    candidates = separate(sharp, relative, acc, 0.1)
    clustered = set()
    for start, peak in enumerate(candidates):
        end = start + 2
        if end < len(candidates) and times[candidates[end]] - times[peak] <= 3 * NS:
            clustered.update(candidates[start:end + 1])
    taps = sorted(clustered)

    def row(peak, acc_region, gyro_region):
        return [int(times[peak]), f"{relative[peak]:.9f}",
                float(gyro[gyro_region].max()), float(acc[acc_region].max())]

    swings = []
    candidates = [p for p in local_peaks(smooth) if smooth[p] > threshold]
    for peak in separate(candidates, relative, smooth, min_gap):
        width, region = peak_width(relative, smooth, peak, smooth[peak] / 2)
        # Interpolate only the width. Retain observed peak magnitudes.
        swings.append([*row(peak, region, region), "" if width is None else width])

    tap_rows = []
    for peak in taps:
        width, region = peak_width(relative, acc, peak, (acc[peak] + median_acc) / 2)
        tap = row(peak, region, region)
        tap_rows.append([*tap, width, tap[3] >= ACC_CLIP_G, tap[2] >= GYRO_CLIP_DPS])
    return swings, tap_rows, threshold, acc, gyro


def print_marks(path):
    if not path.is_file():
        return
    with path.open(newline="", encoding="utf-8-sig") as file:
        reader = csv.DictReader(file)
        for row in reader:
            if row.get("type") == "mark":
                print(f"Human mark: {row.get('tNanos')} ns {row.get('detail', '')}")


def run(session, output, min_gap, k):
    times, values, skipped = read_imu(session / "imu.csv")
    swings, taps, threshold, acc, gyro = detect(times, values, min_gap, k)
    tap_output = output.with_name(output.stem + "_taps.csv")
    fields = ["tNanos", "tRelSec", "peakGyroDps", "peakAccG", "widthMs"]
    for path in (output, tap_output):
        if path.exists():
            raise FileExistsError(path)
    for path, header, rows in (
        (output, fields, swings),
        (tap_output, fields + ["accClipped", "gyroClipped"], taps),
    ):
        with path.open("x", newline="", encoding="utf-8") as file:
            writer = csv.writer(file)
            writer.writerow(header)
            writer.writerows(rows)
    gaps = np.diff(times)
    rate = f"{gaps.size * NS / (times[-1] - times[0]):.3f} Hz" if gaps.size else "n/a"
    median_gap = f"{np.median(gaps) / 1_000_000:.3f} ms" if gaps.size else "n/a"
    max_gap = f"{gaps.max() / 1_000_000:.3f} ms" if gaps.size else "n/a"
    print(f"IMU: {len(times)} samples, {skipped} skipped, rate {rate}, "
          f"median gap {median_gap}, max gap {max_gap}")
    print(f"Clipped samples: acc {np.count_nonzero(acc >= ACC_CLIP_G)}, "
          f"gyro {np.count_nonzero(gyro >= GYRO_CLIP_DPS)}")
    for stamp, _, peak_gyro, peak_acc, _ in swings:
        if peak_acc >= ACC_CLIP_G or peak_gyro >= GYRO_CLIP_DPS:
            print(f"Swing clipping at {stamp} ns: acc={peak_acc >= ACC_CLIP_G}, "
                  f"gyro={peak_gyro >= GYRO_CLIP_DPS}")
    print(f"{len(swings)} swings, gyro threshold {threshold:.3f} dps; {len(taps)} candidate sync taps")
    for stamp, relative, _, _, _, acc_clip, gyro_clip in taps:
        print(f"Sync tap: {stamp} ns ({relative} s), acc clipped={acc_clip}, gyro clipped={gyro_clip}")
    print_marks(session / "events.csv")
    return swings, taps


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("session_dir", type=Path)
    parser.add_argument("--min-gap", type=float, default=0.4, help="minimum swing separation in seconds")
    parser.add_argument("--k", type=float, default=6, help="MAD multiplier")
    parser.add_argument("--out", type=Path, help="swing CSV (default: session_dir/events_imu.csv)")
    args = parser.parse_args(argv)
    if any(not math.isfinite(x) or x <= 0 for x in (args.min_gap, args.k)):
        parser.error("--min-gap and --k must be finite and positive")
    try:
        run(args.session_dir, args.out or args.session_dir / "events_imu.csv", args.min_gap, args.k)
    except (OSError, ValueError, csv.Error) as exc:
        parser.exit(1, f"Error: {exc}\n")


if __name__ == "__main__":
    main()
