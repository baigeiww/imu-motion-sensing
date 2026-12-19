"""Extract per-frame COCO-WholeBody keypoints using locally cached models."""

import argparse
import csv
import json
import math
from pathlib import Path
from time import perf_counter

KEYPOINT_COUNT = 133


def run(video, output, stride, device):
    import cv2
    import numpy as np
    from rtmlib import Wholebody

    started = perf_counter()
    sidecar = output.with_name(output.name + ".meta.json")
    for path in (output, sidecar):
        if path.exists():
            raise FileExistsError(path)
    mode = Wholebody.MODE["performance"]
    cache = Path.home() / ".cache/rtmlib/hub/checkpoints"
    models = {kind: cache / (Path(mode[kind]).stem + ".onnx") for kind in ("det", "pose")}
    for path in models.values():
        if not path.is_file():
            raise FileNotFoundError(f"local model missing: {path}")

    cap = cv2.VideoCapture(str(video))
    csv_created = False
    sidecar_created = False
    try:
        if not cap.isOpened():
            raise ValueError(f"cannot open video: {video}")
        fps = cap.get(cv2.CAP_PROP_FPS)
        if not math.isfinite(fps) or fps <= 0:
            raise ValueError("video has no valid FPS")
        model = Wholebody(
            mode="performance", backend="onnxruntime", device=device,
            det=str(models["det"]), pose=str(models["pose"]),
            det_input_size=mode["det_input_size"], pose_input_size=mode["pose_input_size"],
        )
        columns = ["frame", "ptsNs"] + [
            f"k{k}_{part}" for k in range(KEYPOINT_COUNT) for part in ("x", "y", "s")
        ]
        frame = inferred = detected = 0
        first_ms = previous_pts = None
        with output.open("x", newline="", encoding="utf-8") as file:
            csv_created = True
            writer = csv.writer(file)
            writer.writerow(columns)
            while True:
                ok, image = cap.read()
                if not ok:
                    break
                height, width = image.shape[:2]
                pts_ms = cap.get(cv2.CAP_PROP_POS_MSEC)
                if not math.isfinite(pts_ms) or pts_ms < 0:
                    raise ValueError(f"invalid presentation time at frame {frame}")
                if first_ms is None:
                    first_ms = pts_ms
                # PTS is relative to the first frame. The absolute anchor is
                # meta.json videoStartNanos (~±50 ms), refined by sync taps.
                pts = round((pts_ms - first_ms) * 1_000_000)
                if previous_pts is not None and pts <= previous_pts:
                    raise ValueError(f"non-increasing presentation time at frame {frame}")
                previous_pts = pts
                values = [""] * (3 * KEYPOINT_COUNT)
                if frame % stride == 0:
                    inferred += 1
                    # These are the two stages of Wholebody.__call__. Keep the
                    # detector boxes here because __call__ only returns pose.
                    boxes = np.asarray(model.det_model(image)).reshape(-1, 4)
                    if len(boxes):
                        points, scores = model.pose_model(image, bboxes=boxes)
                        xy = np.asarray(points).reshape(len(boxes), KEYPOINT_COUNT, 2)
                        scores = np.asarray(scores).reshape(len(boxes), KEYPOINT_COUNT)
                        areas = np.prod(np.maximum(boxes[:, 2:] - boxes[:, :2], 0), axis=1)
                        ranking = scores.mean(axis=1) * areas
                        valid = np.isfinite(ranking) & np.isfinite(xy).all(axis=(1, 2))
                        if valid.any():
                            best = np.argmax(np.where(valid, ranking, -np.inf))
                            values = np.column_stack((xy[best], scores[best])).ravel()
                            detected += 1
                writer.writerow([frame, pts, *values])
                frame += 1
                if frame % 100 == 0:
                    print(f"{frame} frames", flush=True)
        if not frame:
            raise ValueError("video contains no decodable frames")
        elapsed = perf_counter() - started
        metadata = {
            "width": width, "height": height, "fps": fps, "frameCount": frame,
            "models": {kind: path.name for kind, path in models.items()},
            "wallTimeSec": elapsed, "inferredFrames": inferred, "detectedFrames": detected,
            "stride": stride, "device": device, "inferenceFps": inferred / elapsed,
        }
        with sidecar.open("x", encoding="utf-8") as file:
            sidecar_created = True
            json.dump(metadata, file, indent=2)
            file.write("\n")
    except (Exception, KeyboardInterrupt):
        if sidecar_created:
            sidecar.unlink(missing_ok=True)
        if csv_created:
            output.unlink(missing_ok=True)
        raise
    finally:
        cap.release()
    print(f"{frame} frames, {inferred} inferred, {detected} with pose, "
          f"{elapsed:.3f} s, {inferred / elapsed:.3f} inference fps")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("video", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--stride", type=int, default=1, help="infer every N frames; keep blank rows for skipped frames")
    parser.add_argument("--device", choices=["cpu"], default="cpu")
    args = parser.parse_args(argv)
    if args.stride < 1:
        parser.error("--stride must be at least 1")
    try:
        run(args.video, args.output, args.stride, args.device)
    except Exception as exc:
        parser.exit(1, f"Error: {exc}\n")


if __name__ == "__main__":
    main()
