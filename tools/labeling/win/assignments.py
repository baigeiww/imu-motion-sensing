"""Shared source of truth for packaging and validating returned annotations."""
import csv
import json
import math
import re
import sys
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
DOCS = ROOT / "docs/labeling"
LABELS = ("loop", "push", "other", "none")
# Old AI-suggestion ids -> the three stroke classes (hidden suggestions only).
LEGACY_AI = {"topspin": "loop", "flat": "push", "backspin": "other", "sidespin": "other", "unsure": "other", "none": "none"}
FIELDS = "person session id t_start t_contact_ai contact_t_s cand_id sensor player label serve backhand note manual labelled_at_iso".split()
SENSORS = {"left": "1", "right": "2"}
SIDES = {"left": "左侧黑衣", "right": "右侧灰衣"}


def read_csv(path, fields):
    with path.open(encoding="utf-8-sig", newline="") as f:
        reader = csv.DictReader(f, strict=True)
        headers = reader.fieldnames or []
        if fields == FIELDS and "t_video_s" in headers:
            raise ValueError(f"{path} 旧版候选表无法按击球段合并，请使用分段版导出")
        if set(fields) - set(headers) or len(headers) != len(set(headers)):
            raise ValueError(f"{path} 表头有误，应包含 {fields}")
        for row in reader:
            if None in row or None in row.values():
                raise ValueError(f"{path}:{reader.line_num} 列数有误")
            yield {k: row[k] for k in fields}


def valid_time(value):
    try:
        return math.isfinite(float(value)) and float(value) >= 0
    except ValueError:
        return False


def load_assignments(docs):
    groups = defaultdict(list)
    seen = set()
    fields = "seg_id session player t_start t_contact t_end contact_conf serve nearest_candidate_id".split()
    for path in sorted(docs.glob("segments_*.csv")):
        if path.name.startswith("segments_candidates_"):
            continue
        session = path.stem[len("segments_"):]
        if not re.fullmatch(r"[0-9]{8}_[0-9]{6}", session):
            raise ValueError(f"未知场次格式 {path}")
        for row in read_csv(path, fields):
            player, sid = row["player"], row["seg_id"]
            if player not in SENSORS or row["session"] != session:
                raise ValueError(f"{path} #{sid} 球员或场次不匹配")
            if not re.fullmatch(r"[A-Za-z0-9_-]+", sid) or re.fullmatch(r"m[0-9]+", sid) or sid in seen:
                raise ValueError(f"{path} 击球段编号重复或无效 #{sid}")
            times = [row[k] for k in ("t_start", "t_contact", "t_end")]
            if not all(map(valid_time, times)) or not float(times[0]) <= float(times[1]) <= float(times[2]):
                raise ValueError(f"{path} #{sid} 时间无效")
            cid = row["nearest_candidate_id"]
            if ((cid and not re.fullmatch("[0-9]+", cid)) or row["serve"] not in ("0", "1")
                    or row["contact_conf"] not in ("high", "med", "low")):
                raise ValueError(f"{path} #{sid} 候选链接、发球或触球置信度无效")
            seen.add(sid)
            groups[session, player].append(dict(
                id=sid, t_start=float(times[0]), t_contact=float(times[1]), t_end=float(times[2]),
                contact_conf=row["contact_conf"], serve=row["serve"] == "1", cand_id=cid))
    for items in groups.values():
        items.sort(key=lambda item: item["t_contact"])
    config = json.loads((docs / "people.json").read_text(encoding="utf-8-sig"))
    preview = "TODO_owner_must_set" in config
    if preview:
        print("警告 TODO_owner_must_set：当前分工仅为占位，禁止正式分发。", file=sys.stderr)
    people = config.get("people")
    if not isinstance(people, list) or not people:
        raise ValueError(f"警告：people 为空，以下击球段无人负责 {sorted(groups)}")
    owners, names, displays = {}, set(), set()
    unassigned = []
    for person in people:
        if not isinstance(person, dict):
            raise ValueError("人员配置应为对象")
        name, display = person.get("name"), person.get("display")
        if not isinstance(name, str) or not re.fullmatch("[A-Za-z0-9_-]+", name):
            raise ValueError(f"name 请使用英文、数字、下划线或短横线：{name!r}")
        if not isinstance(display, str) or not re.fullmatch(r"[\w -]+", display) or not display.strip():
            raise ValueError(f"display 请使用中文、字母、数字、空格、下划线或短横线：{display!r}")
        if name.casefold() in names or display.casefold() in displays:
            raise ValueError(f"姓名或编号重复 {name} {display}")
        names.add(name.casefold())
        displays.add(display.casefold())
        if not isinstance(person.get("assign"), list) or not person["assign"]:
            unassigned.append(name)
            continue
        sessions = set()
        for item in person["assign"]:
            if not isinstance(item, dict):
                raise ValueError(f"{name} 分工应包含 session 和 player")
            pair = item.get("session"), item.get("player")
            if pair not in groups:
                raise ValueError(f"{name} 未知分工 {pair}")
            if pair in owners or pair[0] in sessions:
                raise ValueError(f"{name} 重复分工或一人同时负责两侧 {pair}")
            owners[pair] = name
            sessions.add(pair[0])
    missing = sorted(groups.keys() - owners.keys())
    if missing:
        print(f"警告：以下击球段无人负责 {missing}", file=sys.stderr)
    if unassigned:
        raise ValueError(f"{unassigned} 缺少分工 assign")
    if missing:
        raise ValueError("分工不完整，请补齐 people.json")
    return people, dict(groups), owners, preview
