"""Compare IMU swings with racket-arm elbow-angle peaks, a visual proxy, not ground truth."""

import argparse
import csv
from decimal import Decimal, InvalidOperation
import json
import math
from pathlib import Path

import numpy as np

from imu_events import NS, local_peaks, separate

ARM = {"left": (5, 7, 9), "right": (6, 8, 10)}


def read_pose(path, side):
    stamps, angles = [], []
    points = [[f"k{index}_{component}" for component in "xys"] for index in ARM[side]]
    previous = -1
    with path.open(newline="", encoding="utf-8-sig") as file:
        reader = csv.DictReader(file)
        required = {"ptsNs", *(key for point in points for key in point)}
        if not required.issubset(reader.fieldnames or []):
            raise ValueError(f"{path}: missing PTS or racket-arm columns")
        for row in reader:
            try:
                stamp = int(row["ptsNs"])
            except (ValueError, TypeError):
                raise ValueError(f"{path}:{reader.line_num}: invalid ptsNs") from None
            if not previous < stamp <= np.iinfo(np.int64).max:
                raise ValueError(f"{path}:{reader.line_num}: invalid PTS order or range")
            previous = stamp
            try:
                keypoints = np.array([[float(row[key]) for key in point] for point in points])
            except (ValueError, TypeError):
                continue
            if not np.isfinite(keypoints).all() or (keypoints[:, 2] < 0.5).any():
                continue
            upper = keypoints[0, :2] - keypoints[1, :2]
            lower = keypoints[2, :2] - keypoints[1, :2]
            length = np.linalg.norm(upper) * np.linalg.norm(lower)
            if length > 0 and np.isfinite(length):
                angle = np.degrees(np.arccos(np.clip(np.dot(upper, lower) / length, -1, 1)))
                stamps.append(stamp)
                angles.append(angle)
    return np.asarray(stamps, dtype=np.int64), np.asarray(angles)


def elbow_peaks(stamps, angles, minimum_prominence):
    if len(angles) < 3:
        return []
    prominences = np.zeros(len(angles))
    candidates = []
    for peak in local_peaks(angles):
        height = angles[peak]
        higher_left = np.flatnonzero(angles[:peak] > height)
        higher_right = np.flatnonzero(angles[peak + 1:] > height)
        left = higher_left[-1] + 1 if higher_left.size else 0
        right = peak + 1 + higher_right[0] if higher_right.size else len(angles)
        base = max(angles[left:peak + 1].min(), angles[peak:right].min())
        prominences[peak] = height - base
        if prominences[peak] >= minimum_prominence:
            candidates.append(peak)
    return [int(stamps[p]) for p in separate(candidates, stamps, prominences, round(0.3 * NS))]


def read_swings(path, need_origin):
    swings = []
    origin = None
    with path.open(newline="", encoding="utf-8-sig") as file:
        reader = csv.DictReader(file)
        required = {"tNanos", "tRelSec"} if need_origin else {"tNanos"}
        if not required.issubset(reader.fieldnames or []):
            raise ValueError(f"{path}: missing IMU event time columns")
        for row in reader:
            try:
                stamp = int(row["tNanos"])
                if stamp < 0:
                    raise ValueError
                if need_origin and origin is None:
                    relative = Decimal(row["tRelSec"])
                    if not relative.is_finite() or relative < 0:
                        raise ValueError
                    origin = stamp - round(relative * NS)
            except (TypeError, ValueError, InvalidOperation, OverflowError):
                raise ValueError(f"{path}:{reader.line_num}: invalid IMU event time") from None
            swings.append(stamp)
    return sorted(swings), origin


def match_events(visual, imu, tolerance):
    """Find chronological one-to-one matches, maximizing count then minimizing total error."""
    n, m = len(visual), len(imu)
    choice = np.zeros((n + 1, m + 1), dtype=np.uint8)
    previous = [(0, 0)] * (m + 1)
    for i, video_time in enumerate(visual, 1):
        current = [(0, 0)] * (m + 1)
        for j, imu_time in enumerate(imu, 1):
            score, action = max((previous[j], 1), (current[j - 1], 2))
            error = abs(video_time - imu_time)
            if error <= tolerance:
                count, cost = previous[j - 1]
                score, action = max((score, action), ((count + 1, cost - error), 3))
            current[j], choice[i, j] = score, action
        previous = current
    rows = []
    i, j = n, m
    while i or j:
        action = choice[i, j]
        if action == 3:
            rows.append(("match", visual[i - 1], imu[j - 1]))
            i -= 1
            j -= 1
        elif j == 0 or action == 1:
            rows.append(("miss", visual[i - 1], None))
            i -= 1
        else:
            rows.append(("false_hit", None, imu[j - 1]))
            j -= 1
    return sorted(rows, key=lambda row: min(time for time in row[1:] if time is not None))


def run(pose, events, side, meta, offset_ms, tol_ms, prominence, output):
    imu, origin = read_swings(events, need_origin=meta is None)
    if meta is not None:
        with meta.open(encoding="utf-8-sig") as file:
            data = json.load(file)
        try:
            anchor = int(str(data["videoStartNanos"]))
            if anchor < 0:
                raise ValueError
        except (KeyError, TypeError, ValueError):
            raise ValueError(f"{meta}: invalid videoStartNanos") from None
        print(f"Video anchor: {anchor} ns from {meta}")
    elif origin is not None:
        anchor = origin
        print(f"Video anchor assumption: first IMU sample ({anchor} ns); "
              "use --meta or enter its offset from the first IMU sample.")
    else:
        anchor = 0
        print("Video times are relative to zero because the IMU event CSV has no events and --meta is absent.")

    pts, angles = read_pose(pose, side)
    offset = round(offset_ms * 1_000_000)
    visual = [stamp + anchor + offset for stamp in elbow_peaks(pts, angles, prominence)]
    rows = match_events(visual, imu, round(tol_ms * 1_000_000))
    errors = []
    with output.open("x", newline="", encoding="utf-8") as file:
        writer = csv.writer(file)
        writer.writerow(["status", "poseTNanos", "imuTNanos", "signedErrorMs", "absErrorMs"])
        for status, video_time, imu_time in rows:
            signed = absolute = None
            if status == "match":
                signed = (imu_time - video_time) / 1_000_000
                absolute = abs(signed)
                errors.append(absolute)
            writer.writerow([status, video_time, imu_time, signed, absolute])
    count = len(errors)
    precision = f"{count / len(imu):.6f}" if imu else "n/a"
    recall = f"{count / len(visual):.6f}" if visual else "n/a"
    timing = f"{np.median(errors):.3f} / {np.mean(errors):.3f} ms" if errors else "n/a"
    print(f"{len(angles)} usable poses, {len(visual)} visual peaks, {len(imu)} IMU swings")
    print(f"{count} matches, {len(visual) - count} misses, {len(imu) - count} false hits")
    print(f"Precision: {precision}; recall: {recall}; median / mean absolute timing error: {timing}")
    return rows


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pose", type=Path)
    parser.add_argument("events", type=Path)
    parser.add_argument("--side", required=True, choices=ARM)
    parser.add_argument("--meta", type=Path, help="session meta.json with videoStartNanos")
    parser.add_argument("--video-start-offset-ms", type=float, default=0, help="positive shifts video later")
    parser.add_argument("--tol-ms", type=float, default=150)
    parser.add_argument("--prominence", type=float, default=10, help="minimum elbow peak prominence in degrees")
    parser.add_argument("--out", type=Path, help="default: align_report.csv next to the IMU events CSV")
    args = parser.parse_args(argv)
    if any(not math.isfinite(x) for x in (args.video_start_offset_ms, args.tol_ms, args.prominence)):
        parser.error("offset, tolerance and prominence must be finite")
    if args.tol_ms < 0 or args.prominence < 0:
        parser.error("tolerance and prominence must be nonnegative")
    try:
        run(args.pose, args.events, args.side, args.meta, args.video_start_offset_ms,
            args.tol_ms, args.prominence, args.out or args.events.with_name("align_report.csv"))
    except (OSError, ValueError, OverflowError, csv.Error) as exc:
        parser.exit(1, f"Error: {exc}\n")


if __name__ == "__main__":
    main()
