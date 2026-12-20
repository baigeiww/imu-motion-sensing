"""Build offline per-player folders and Windows-friendly ZIP archives."""
import argparse
import csv
import hashlib
import json
import shutil
import zipfile
from pathlib import Path

from assignments import DOCS, ROOT, LABELS, LEGACY_AI, SENSORS, SIDES, load_assignments, read_csv

TEMPLATE = Path(__file__).parent / "template"


def suggestions(docs, session):
    path = docs / f"prelim_{session}.csv"
    result = {}
    if path.exists():
        for row in read_csv(path, "id label serve conf note".split()):
            cid = row.pop("id")
            row["label"] = LEGACY_AI.get(row["label"], row["label"])
            if not cid.isdecimal() or cid in result or row["label"] not in LABELS:
                raise ValueError(f"{path} 编号或动作有误 #{cid}")
            flag = row["serve"].strip().lower()
            if flag not in ("0", "1", "true", "false", ""):
                raise ValueError(f"{path} 发球标记有误 #{cid}")
            row["serve"] = flag in ("1", "true")
            result[cid] = row
    return result


def build(docs, recordings, out):
    people, groups, _, preview = load_assignments(docs)
    prelim = {}
    for session in sorted({s for s, _ in groups}):
        video = recordings / session / "video.mp4"
        if not video.is_file() or not video.stat().st_size:
            raise ValueError(f"找不到有效视频 {video}")
        items = [r for (s, _), rows in groups.items() if s == session for r in rows]
        prelim[session] = suggestions(docs, session)
        linked = sum(r["cand_id"] in prelim[session] for r in items)
        print(f"{session} 击球段 {len(items)}，关联初标 {linked}")

    out.mkdir(parents=True, exist_ok=True)
    for person in people:
        for suffix in ("", ".zip"):
            path = out / ("标注_" + person["display"] + suffix)
            if path.exists() or path.is_symlink():
                raise FileExistsError(f"{path} 已存在，请用 --out 指定新目录")

    for person in people:
        name, display = person["name"], person["display"]
        folder = out / ("标注_" + display)
        folder.mkdir()
        sessions, instructions = [], []
        for assignment in person["assign"]:
            session, player = assignment["session"], assignment["player"]
            rows = groups[session, player]
            filename = "video.mp4" if len(person["assign"]) == 1 else f"video_{session}.mp4"
            shutil.copyfile(recordings / session / "video.mp4", folder / filename)
            instructions.append(f"{session}  {SIDES[player]}  {len(rows)} 条  {filename}")
            sessions.append(dict(session=session, player=player, side=SIDES[player],
                                 sensor=SENSORS[player], video=filename, items=rows))
        data = dict(person=name, display=display, preview=preview, sessions=sessions)
        # Updating suggestions alone must not hide a labeller's saved work.
        fingerprint = hashlib.sha256(json.dumps(data, sort_keys=True).encode()).hexdigest()
        data["packageId"] = "segment-v3-" + fingerprint
        for scene in sessions:
            ai = prelim[scene["session"]]
            scene["suggestions"] = {r["id"]: ai[r["cand_id"]] for r in scene["items"]
                                    if r["cand_id"] in ai}
        (folder / "data.js").write_text(
            "window.STROKES = " + json.dumps(data, ensure_ascii=False) + ";\n", encoding="utf-8")
        shutil.copyfile(TEMPLATE / "index.html", folder / "index.html")
        readme = (TEMPLATE / "README.txt").read_text(encoding="utf-8").format(
            warning="【试用包】姓名和分工待确认，请勿用于正式标注。\n" if preview else "",
            name=name, display=display, assignments="\n".join(instructions))
        (folder / "README.txt").write_bytes(readme.replace("\n", "\r\n").encode("utf-8-sig"))
        archive = folder.with_suffix(".zip")
        size = 0
        with zipfile.ZipFile(archive, "x") as z:
            for path in sorted(folder.iterdir()):
                size += path.stat().st_size
                compression = zipfile.ZIP_STORED if path.suffix == ".mp4" else zipfile.ZIP_DEFLATED
                z.write(path, f"label_{name}/{path.name}", compress_type=compression)
        print(f"{folder}  {sum(len(s['items']) for s in sessions)} 条  "
              f"{size:,} B  {archive.name} {archive.stat().st_size:,} B")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=DOCS / "dist" / "release", help="新输出目录")
    args = parser.parse_args()
    try:
        build(DOCS, ROOT / "测量数据", args.out)
    except (OSError, ValueError, csv.Error) as error:
        parser.error(str(error))
