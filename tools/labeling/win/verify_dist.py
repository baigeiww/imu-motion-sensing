"""Read-only archive audit and simulated export/merge, using temporary returns."""
import argparse
import hashlib
import json
import subprocess
import tempfile
import zipfile
from pathlib import Path

from assignments import DOCS, ROOT, FIELDS, LABELS, LEGACY_AI, load_assignments, read_csv
from build_packages import TEMPLATE
from merge_labels import merge

HERE = Path(__file__).resolve().parent


def digest(stream):
    h = hashlib.sha256()
    for buf in iter(lambda: stream.read(1024 * 1024), b""):
        h.update(buf)
    return h.digest()


def sample_frames(path, items):
    import cv2
    capture = cv2.VideoCapture(str(path))
    try:
        for item in (items[0], items[-1]):
            capture.set(cv2.CAP_PROP_POS_MSEC, item["t_contact"] * 1000)
            ok, image = capture.read()
            assert ok and image is not None, (path, item["id"])
    finally:
        capture.release()
    return 2


def verify(dist, tmp, decode):
    people, groups, owners, preview = load_assignments(DOCS)
    seen = set()
    expected = {}
    videos = entries = total = ai = decoded = 0
    mapped = flat = unlinked = low = serves = 0
    for person in people:
        name = person["name"]
        folder = dist / ("标注_" + person["display"])
        assert (folder / "index.html").read_bytes() == (TEMPLATE / "index.html").read_bytes()
        with zipfile.ZipFile(folder.with_suffix(".zip")) as z:
            names = {f"label_{name}/{f.name}" for f in folder.iterdir()}
            assert len(z.namelist()) == len(names) == len(person["assign"]) + 3
            assert set(z.namelist()) == names
            for f in folder.iterdir():
                assert f.is_file() and not f.is_symlink() and f.name.isascii()
                with f.open("rb") as source, z.open(f"label_{name}/{f.name}") as copy:
                    assert digest(source) == digest(copy)
                    entries += 1
        data = json.loads((folder / "data.js").read_text(encoding="utf-8")[len("window.STROKES = "):-2])
        assert (data["person"], data["display"], data["preview"]) == (name, person["display"], preview)
        assert data["packageId"].startswith("segment-v3-")
        index = 0
        for scene in data["sessions"]:
            session = scene["session"]
            pair = session, scene["player"]
            assert owners[pair] == name and pair not in seen
            seen.add(pair)
            assert scene["items"] == groups[pair]
            assert scene["sensor"] == {"left": "1", "right": "2"}[scene["player"]]
            fields = "seg_id session player t_start t_contact t_end contact_conf serve nearest_candidate_id".split()
            segments = {r["seg_id"]: r for r in read_csv(DOCS / f"segments_{session}.csv", fields)
                        if r["player"] == scene["player"]}
            assert len(segments) == len(scene["items"])
            prelim = DOCS / f"prelim_{session}.csv"
            source_ai = {r["id"]: r for r in read_csv(prelim, "id label serve conf note".split())} if prelim.exists() else {}
            # Validate optional links without using peaks to determine coverage.
            candidates = DOCS / f"candidates_{session}.csv"
            if candidates.exists():
                lookup = {r["id"]: r for r in read_csv(candidates, ["id", "player", "sensor"])}
                for item in scene["items"]:
                    if item["cand_id"]:
                        peak = lookup[item["cand_id"]]
                        assert peak["player"] == scene["player"]
                        assert peak["sensor"] in (scene["sensor"], "s" + scene["sensor"])
            linked = {}
            for item in scene["items"]:
                sid = item["id"]
                raw = segments.pop(sid)
                assert raw["session"] == session and sid not in expected
                for field in ("t_start", "t_contact", "t_end"):
                    assert item[field] == float(raw[field])
                assert item["serve"] is (raw["serve"] == "1")
                assert item["contact_conf"] == raw["contact_conf"]
                assert item["cand_id"] == raw["nearest_candidate_id"]
                low += raw["contact_conf"] == "low"
                serves += item["serve"]
                unlinked += not item["cand_id"]
                # smoke.js corrects only the first contact in each package.
                expected[sid] = (LABELS[index % len(LABELS)], raw["serve"],
                                 item["t_contact"] + (0.125 if index == 0 else 0))
                index += 1
                suggestion = source_ai.get(item["cand_id"])
                if suggestion:
                    label = suggestion["label"]
                    linked[sid] = dict(label=LEGACY_AI.get(label, label),
                                       serve=suggestion["serve"].strip().lower() in ("1", "true"),
                                       note=suggestion["note"], conf=suggestion["conf"])
                    mapped += label == "unsure"
                    flat += label == "flat"
            assert not segments and scene["suggestions"] == linked
            total += len(scene["items"])
            ai += len(scene["suggestions"])
            with (ROOT / "测量数据" / session / "video.mp4").open("rb") as source, \
                    (folder / scene["video"]).open("rb") as copy:
                assert digest(source) == digest(copy)
            videos += 1
            if decode:
                decoded += sample_frames(folder / scene["video"], scene["items"])
        csv = subprocess.check_output(["node", HERE / "smoke.js", folder])
        assert csv.decode("utf-8-sig").splitlines()[0] == ",".join(FIELDS)
        (tmp / f"labels_{name}.csv").write_bytes(csv)
        print(f"{name} DOM smoke OK, {sum(len(s['items']) for s in data['sessions'])} segments, "
              f"{folder.with_suffix('.zip').stat().st_size:,} bytes")
    assert seen == set(groups)
    print(f"zip={len(people)} entries={entries} videos={videos} segments={total} AI={ai}")
    print(f"no link={unlinked}, low={low}, serve={serves}")
    print(f"AI unsure -> other={mapped}, flat unchanged={flat}")
    if decode:
        print(f"OpenCV samples decoded={decoded}")
    output = tmp / "labels_all.csv"
    merge(DOCS, tmp, output)
    rows = list(read_csv(output, FIELDS))
    assert len(rows) == total + len(people)
    assert sum(r["manual"] == "1" for r in rows) == len(people)
    for r in rows:
        if r["manual"] == "1":
            assert float(r["contact_t_s"]) == 6.125
            assert (r["label"], r["serve"], r["backhand"]) == ("loop", "1", "1")
        else:
            assert (r["label"], r["serve"], float(r["contact_t_s"])) == expected.pop(r["id"])
            assert r["backhand"] == "0"
        assert r["note"] == ('反手,"削球"\r\n遮挡' if r["label"] == "other" else "")
    assert not expected
    print(f"Synthetic CSV round trip OK, other={sum(r['label'] == 'other' for r in rows)}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("dist", type=Path, nargs="?", default=DOCS / "dist" / "release")
    parser.add_argument("--decode", action="store_true", help="用 OpenCV 抽查每份视频的首末击球段的触球帧")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(dir=HERE) as temp:
        verify(args.dist, Path(temp), args.decode)
