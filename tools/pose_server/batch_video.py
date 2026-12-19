#!/usr/bin/env python3
"""Offline re-analysis: video -> pose.csv with the app's columns (see StoreFormat.kt PoseColumns).

tNanos here is the frame time inside the video (CAP_PROP_POS_MSEC * 1e6), relative to video start,
NOT the phone's elapsedRealtimeNanos; add the recording-start offset from meta.json when merging.
"""
import argparse
import csv
import sys

import backends

KEYS = [
    "nose", "left_shoulder", "right_shoulder", "left_elbow", "right_elbow",
    "left_wrist", "right_wrist", "left_hip", "right_hip",
    "left_knee", "right_knee", "left_ankle", "right_ankle",
]


def header():
    cols = ["tNanos", "inferenceMs"]
    for k in KEYS:
        cols += [k + "_x", k + "_y", k + "_conf"]
    return cols


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("video")
    ap.add_argument("out_csv")
    ap.add_argument("--model", default="wholebody-performance", choices=sorted(backends.MODELS))
    ap.add_argument("--device", default="cpu")
    ap.add_argument("--rotate", type=int, default=0, choices=[0, 90, 180, 270],
                    help="clockwise degrees to make the frame upright (only if the video is not already upright)")
    ap.add_argument("--stride", type=int, default=1, help="process every Nth frame")
    a = ap.parse_args()

    import cv2
    be = backends.RtmlibBackend(a.model, a.device)
    cap = cv2.VideoCapture(a.video)
    if not cap.isOpened():
        sys.exit("cannot open video: " + a.video)
    n = 0
    with open(a.out_csv, "w", newline="") as f:
        wr = csv.writer(f, lineterminator="\n")
        wr.writerow(header())
        idx = -1
        while True:
            ok, img = cap.read()
            if not ok:
                break
            idx += 1
            if idx % a.stride:
                continue
            t_ns = int(cap.get(cv2.CAP_PROP_POS_MSEC) * 1e6)
            img = backends.rotate_upright(cv2, img, a.rotate)
            res = be.infer_image(img)
            row = [t_ns, round(res.ms, 1)]
            for k in KEYS:
                p = res.landmarks.get(k)
                row += ["", "", ""] if p is None else p
            wr.writerow(row)
            n += 1
            if n % 100 == 0:
                print("frames:", n, file=sys.stderr)
    print("wrote %d rows to %s" % (n, a.out_csv))


if __name__ == "__main__":
    main()
