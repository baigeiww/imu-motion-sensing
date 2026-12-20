"""Validate a directory of returned labels_<person>.csv files before merging."""
import argparse
import csv
import re
from collections import Counter
from datetime import datetime
from pathlib import Path

from assignments import DOCS, FIELDS, LABELS, SENSORS, load_assignments, read_csv, valid_time


def merge(docs, returns, output):
    people, groups, owners, preview = load_assignments(docs)
    expected = {(session, item["id"]): (player, item)
                for (session, player), items in groups.items() for item in items}
    files = {f"labels_{p['name']}.csv": p["name"] for p in people}
    found = {path.name for path in returns.glob("labels_*.csv")}
    if found != files.keys():
        raise ValueError(f"缺少 {sorted(files.keys() - found)}，多余或重复 {sorted(found - files.keys())}")

    counts = {name: Counter() for name in files.values()}
    seen, rows, missing = set(), [], []
    missing_notes = []
    for filename, name in files.items():
        for row in read_csv(returns / filename, FIELDS):
            session, sid = row["session"], row["id"]
            key = session, sid
            pair = session, row["player"]
            where = f"{filename} {session} #{sid}"
            if row["person"] != name or owners.get(pair) != name:
                raise ValueError(f"{where} 人员或场次侧别与分工不符")
            if not valid_time(row["contact_t_s"]) or row["sensor"] != SENSORS[pair[1]]:
                raise ValueError(f"{where} 时间或传感器有误")
            if row["manual"] == "1":
                if not re.fullmatch(r"m[1-9][0-9]*", sid):
                    raise ValueError(f"{where} 补标编号有误")
                if any(row[k] for k in ("t_start", "t_contact_ai", "cand_id")):
                    raise ValueError(f"{where} 补标不应包含分段或候选信息")
                # Both opponents can add m1 in the same recording.
                key = name, session, sid
            elif row["manual"] == "0":
                player, original = expected.get(key, (None, None))
                if (player != pair[1] or row["cand_id"] != original["cand_id"]
                        or not valid_time(row["t_start"]) or float(row["t_start"]) != original["t_start"]
                        or not valid_time(row["t_contact_ai"]) or float(row["t_contact_ai"]) != original["t_contact"]):
                    raise ValueError(f"{where} 击球段与原表不符")
            else:
                raise ValueError(f"{where} manual 必须是 0 或 1")
            if key in seen:
                raise ValueError(f"{where} 编号重复")
            seen.add(key)
            if not row["label"]:
                missing.append(where)
                continue
            if row["label"] not in LABELS:
                raise ValueError(f"{where} 动作无效")
            if row["label"] == "other" and not row["note"].strip():
                missing_notes.append(where)
                continue
            for flag in ("serve", "backhand"):
                if row[flag] not in ("0", "1"):
                    raise ValueError(f"{where} {flag} 必须是 0 或 1")
                counts[name][flag] += int(row[flag])
            try:
                stamp = datetime.fromisoformat(row["labelled_at_iso"].replace("Z", "+00:00"))
                if stamp.tzinfo is None:
                    raise ValueError
            except ValueError:
                raise ValueError(f"{where} 标注时间无效") from None
            counts[name][row["label"]] += 1
            counts[name]["manual"] += int(row["manual"])
            rows.append(row)

    for session, sid in sorted(expected.keys() - seen):
        name = owners[session, expected[session, sid][0]]
        missing.append(f"{name} {session} #{sid}")
    errors = []
    if missing:
        errors.extend([f"缺失或未标 {len(missing)} 条", *missing])
    if missing_notes:
        errors.extend([f"other 缺少 note {len(missing_notes)} 条", *missing_notes])
    if errors:
        raise ValueError("\n".join(errors))

    lines = ["试用分工 TODO_owner_must_set"] if preview else []
    for name, count in counts.items():
        total = sum(count[k] for k in LABELS)
        lines.append(f"{name} total={total} " + " ".join(
            f"{k}={count[k]}" for k in (*LABELS, "serve", "backhand", "manual")))
    lines.append(f"击球段 {len(expected)}，补标 {len(rows)-len(expected)}，合计 {len(rows)}")
    summary = output.with_name(output.stem + "_summary.txt")
    for path in (output, summary):
        if path.exists():
            raise FileExistsError(f"{path} 已存在，请用 --output 指定新文件名")
    rows.sort(key=lambda r: (r["session"], float(r["contact_t_s"]), r["person"], r["id"]))
    with output.open("x", encoding="utf-8-sig", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=FIELDS)
        writer.writeheader()
        writer.writerows(rows)
    with summary.open("x", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    print(*lines, output, summary, sep="\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("returns", type=Path, help="只放每人最新版 labels_<name>.csv 的目录")
    parser.add_argument("--output", type=Path, default=DOCS / "labels_all.csv")
    args = parser.parse_args()
    try:
        merge(DOCS, args.returns, args.output)
    except (OSError, ValueError, csv.Error) as error:
        parser.error(str(error))
