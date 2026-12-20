"""Build a file://-compatible replay from the checked contacts and retimed IMU."""
import csv
import json
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
OUT = ROOT / "docs/demo"
HZ = 100
TOL = 0.30
# See tools/offline/fusion_eval/imu_eval.py, signal().
OLD_LAG = {"left": 0.120, "right": 0.059}
DETECTORS = ("imu", "vision")
PREFIX = "window.REPLAY = "


def read_csv(path):
    with path.open(encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def match(refs, detections, tolerance=TOL):
    """Return ref index -> detection index, with complement_analysis.py tie order."""
    pairs = sorted((abs(d - r), i, j)
                   for i, r in enumerate(refs) for j, d in enumerate(detections)
                   if abs(d - r) <= tolerance)
    matched, used = {}, set()
    for _, i, j in pairs:
        if i not in matched and j not in used:
            matched[i] = j
            used.add(j)
    return matched


def curves(path, start_ns, lag):
    rows = read_csv(path)
    # Keep exact sample/segment endpoints when subtracting the calibrated lag.
    t = np.array([int(r["retimedNs"]) for r in rows]) - start_ns - round(lag * 10**9)
    if not np.all(np.diff(t) > 0):
        raise ValueError(f"Non-monotone clock in {path}")
    segments = np.array([int(r["segmentId"]) for r in rows])
    grid = np.arange(0, t[-1] + 1, 10**9 // HZ, dtype=np.int64)
    # Index k means exactly k/HZ seconds of video. Preserve recording gaps.
    inside = (grid >= t[0]) & (grid <= t[-1])
    right = np.searchsorted(t, grid).clip(1, len(t) - 1)
    inside &= ((segments[right] == segments[right - 1]) |
               (t[right] == grid) | (t[right - 1] == grid))

    def norm(prefix, unit):
        xyz = [[float(r[prefix + axis + unit]) for axis in "xyz"] for r in rows]
        values = np.interp(grid, t, np.linalg.norm(xyz, axis=1)).round(3)
        return np.where(inside, values, None).tolist()

    return {"gyro": norm("g", "Dps"), "acc": norm("a", "G")}


def export_player(folder, start_ns, sensor, side, lag, labels, detections):
    strokes = [r for r in labels if r["player"] == side and r["label"] != "none"]
    if any("s" + r["sensor"] != sensor for r in strokes):
        raise ValueError(f"Sensor mismatch for {folder.name} {side}")
    strokes.sort(key=lambda r: float(r["contact_t_s"]))
    refs = [float(r["contact_t_s"]) for r in strokes]
    data = dict(sensor=sensor, lag=lag, human=refs, labels=[r["label"] for r in strokes],
                scores={}, offsets={})
    for key in DETECTORS:
        shift = OLD_LAG[side] - lag if key == "imu" else 0
        times = [float(r["t_video_s"]) + shift for r in detections[key] if r["player"] == side]
        pairs = match(refs, times)
        n = len(pairs)
        data[key] = times
        data["scores"][key] = dict(matched=n, missed=len(refs)-n, extra=len(times)-n)
        data["offsets"][key] = [times[pairs[i]] - t if i in pairs else None
                                for i, t in enumerate(refs)]
    data.update(curves(folder / f"imu_retimed_raw_{sensor[1:]}.csv", start_ns, lag))
    return data


def collect(root=ROOT):
    source = root / "docs/labeling"
    labels = read_csv(source / "labels_all.csv")
    lags = read_json(root / "dataset_tt_mini/labels/imu_lag_from_contacts.json")["lag_s"]
    assignments = read_json(root / "docs/sensor-assignment.json")["sessions"]
    sessions = {}
    for name in sorted({r["session"] for r in labels}):
        folder = root / "测量数据" / name
        if not (folder / "video.mp4").is_file():
            raise FileNotFoundError(folder / "video.mp4")
        start = int(read_json(folder / "meta.json")["videoStartNanos"])
        selected = [r for r in labels if r["session"] == name]
        detections = {k: read_csv(source / f"{k}_detections_{name}.csv") for k in DETECTORS}
        sensors = {desc.split()[0]: sensor for sensor, desc in assignments[name].items()}
        players = {}
        for side in OLD_LAG:
            sensor = sensors[side]
            players[side] = export_player(folder, start, sensor, side, lags[f"{name}_{sensor}"],
                                          selected, detections)
        sessions[name] = dict(video=f"../../测量数据/{name}/video.mp4", players=players)
    return dict(hz=HZ, tolerance=TOL, sessions=sessions)


def build(out=OUT):
    demo = collect()
    out.mkdir(parents=True, exist_ok=True)
    # A classic script works from a local folder without fetch, CORS or a server.
    payload = json.dumps(demo, ensure_ascii=False, allow_nan=False, separators=(",", ":"))
    template = (HERE / "player.html").read_text(encoding="utf-8")
    first = next(iter(demo["sessions"].values()))
    (out / "data.js").write_text(PREFIX + payload + ";\n", encoding="utf-8")
    (out / "index.html").write_text(template.replace("@VIDEO@", first["video"]), encoding="utf-8")
    for name, session in demo["sessions"].items():
        for side, p in session["players"].items():
            print(name, side, p["sensor"], len(p["gyro"]), "samples,", p["gyro"].count(None),
                  "gaps (samples),", len(p["human"]), "contacts,", p["scores"])


if __name__ == "__main__":
    build()
