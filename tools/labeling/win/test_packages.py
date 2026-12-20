import contextlib
import csv
import io
import json
import tempfile
import unittest
import zipfile
from pathlib import Path

from assignments import FIELDS, load_assignments, read_csv
from build_packages import build
from merge_labels import merge

FIRST, SECOND = "20261219_183238", "20261219_184821"
HERE = Path(__file__).resolve().parent


class Packages(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(dir=HERE)
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.out = self.root / "dist"
        self.returns = self.root / "returns"
        self.returns.mkdir()
        self.output = self.root / "labels_all.csv"
        self.people = [
            dict(name="a", display="甲", assign=[dict(session=s, player="left") for s in (FIRST, SECOND)]),
            dict(name="b", display="乙", assign=[dict(session=FIRST, player="right")]),
            dict(name="c", display="丙", assign=[dict(session=SECOND, player="right")])]
        self.config()
        for s in (FIRST, SECOND):
            (self.root / s).mkdir()
            (self.root / s / "video.mp4").write_bytes(s.encode())
            prefix = s.split("_")[1]
            (self.root / f"segments_{s}.csv").write_text(
                "seg_id,session,player,t_start,t_contact,t_end,contact_conf,serve,nearest_candidate_id,cand_minus_contact,note\n"
                f"{prefix}-001,{s},left,2,2.4,3,high,0,1,-0.1,\n"
                f"{prefix}-002,{s},right,3,3.5,4,low,1,2,-0.1,\n")
            (self.root / f"segments_candidates_{s}.csv").write_text("ignored\n")
        (self.root / f"prelim_{FIRST}.csv").write_text(
            'id,label,serve,conf,note\n1,flat,1,med,"a,b"\n2,unsure,0,low,画面模糊\n3,none,0,high,无关\n', encoding="utf-8")
        self.rows = {}
        for p in self.people:
            name = p["name"]
            self.rows[name] = []
            for assignment in p["assign"]:
                left = assignment["player"] == "left"
                self.rows[name].append(dict(person=name, session=assignment["session"],
                    id=assignment["session"].split("_")[1] + ("-001" if left else "-002"),
                    t_start="2" if left else "3", t_contact_ai="2.4" if left else "3.5",
                    contact_t_s="2.4" if left else "3.5", cand_id="1" if left else "2",
                    sensor="1" if left else "2", player=assignment["player"], label="push",
                    serve="0", backhand="0", note="", manual="0", labelled_at_iso="2026-12-19T08:04:00.000Z"))

    def config(self):
        (self.root / "people.json").write_text(json.dumps(dict(people=self.people)))

    def package(self):
        self.config()
        with contextlib.redirect_stdout(io.StringIO()):
            build(self.root, self.root, self.out)

    def combine(self, a_fields=FIELDS):
        for name, rows in self.rows.items():
            with (self.returns / f"labels_{name}.csv").open("w", encoding="utf-8-sig", newline="") as f:
                writer = csv.DictWriter(f, fieldnames=a_fields if name == "a" else FIELDS, extrasaction="ignore")
                writer.writeheader()
                writer.writerows(rows)
        with contextlib.redirect_stdout(io.StringIO()):
            merge(self.root, self.returns, self.output)

    def test_filtered_packages(self):
        self.package()
        ids = set()
        for p in self.people:
            folder = self.out / ("标注_" + p["display"])
            data = json.loads((folder / "data.js").read_text()[len("window.STROKES = "):-2])
            ids.add(data["packageId"])
            self.assertEqual(data["person"], p["name"])
            self.assertIn(p["display"], (folder / "README.txt").read_text(encoding="utf-8-sig"))
            self.assertEqual(len(data["sessions"]), len(p["assign"]))
            with zipfile.ZipFile(folder.with_suffix(".zip")) as z:
                self.assertIsNone(z.testzip())
                self.assertTrue(all(n.isascii() for n in z.namelist()))
                for f in folder.iterdir():
                    self.assertEqual(f.read_bytes(), z.read(f"label_{p['name']}/{f.name}"))
            for scene in data["sessions"]:
                video = folder / scene["video"]
                self.assertFalse(video.is_symlink())
                self.assertEqual(video.read_bytes(), scene["session"].encode())
                if len(p["assign"]) == 1:
                    self.assertEqual(scene["video"], "video.mp4")
                left = p["name"] == "a"
                cid = scene["session"].split("_")[1] + ("-001" if left else "-002")
                self.assertEqual(scene["items"][0]["serve"], not left)
                self.assertEqual(scene["items"][0]["cand_id"], "1" if left else "2")
                self.assertEqual([r["id"] for r in scene["items"]], [cid])
                if scene["session"] == FIRST:
                    self.assertEqual(list(scene["suggestions"]), [cid])
                    if left:
                        self.assertEqual(scene["suggestions"][cid]["label"], "push")
                        self.assertEqual(scene["suggestions"][cid]["note"], "a,b")
                        self.assertTrue(scene["suggestions"][cid]["serve"])
                    else:
                        self.assertEqual(scene["suggestions"][cid]["label"], "other")
                        self.assertEqual(scene["suggestions"][cid]["note"], "画面模糊")
                else:
                    self.assertFalse(scene["suggestions"])
        self.assertEqual(len(ids), 3)
        with self.assertRaises(FileExistsError):
            self.package()

    def test_unassigned_warns_and_stops(self):
        self.people[0]["assign"].pop()
        err = io.StringIO()
        with contextlib.redirect_stderr(err), self.assertRaises(ValueError):
            self.package()
        self.assertIn(SECOND, err.getvalue())
        self.assertFalse(self.out.exists())

    def test_invalid_assignments(self):
        for bad in ([], [dict(session=FIRST, player="left")],
                    [dict(session=SECOND, player="unknown")], [dict(session="?", player="left")], [{}]):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                self.people[2]["assign"] = bad
                self.package()

    def test_missing_video(self):
        with self.assertRaises(ValueError):
            build(self.root, self.returns, self.out)
        self.assertFalse(self.out.exists())

    def test_merge_repeated_ids_and_manual(self):
        for name in ("a", "b"):
            self.rows[name].append(dict(self.rows[name][0], id="m1", label="other", note="遮挡",
                                        manual="1", serve="1", backhand="1", t_start="", t_contact_ai="", cand_id=""))
        self.combine()
        rows = list(read_csv(self.output, FIELDS))
        self.assertEqual(len(rows), 6)
        self.assertEqual(sum(r["manual"] == "1" for r in rows), 2)
        summary = (self.root / "labels_all_summary.txt").read_text()
        self.assertIn("a total=3 loop=0 push=2 other=1 none=0 "
                      "serve=1 backhand=1 manual=1", summary)
        with self.assertRaises(FileExistsError):
            self.combine()

    def test_note_round_trip(self):
        note = '球拍被挡,疑似"削球"\r\n看不清'
        self.rows["a"][0].update(label="other", note=note, backhand="1")
        self.combine()
        self.assertEqual(list(read_csv(self.output, FIELDS))[0], self.rows["a"][0])

    def test_all_missing_notes_reported(self):
        self.rows["a"][0].update(label="other", note=" \t")
        self.rows["c"][0].update(label="other")
        with self.assertRaisesRegex(ValueError, "other 缺少 note 2 条") as err:
            self.combine()
        self.assertIn(f"labels_a.csv {FIRST} #183238-001", str(err.exception))
        self.assertIn(f"labels_c.csv {SECOND} #184821-002", str(err.exception))
        self.assertFalse(self.output.exists())

    def test_reject_peak_export(self):
        with self.assertRaisesRegex(ValueError, "旧版候选"):
            self.combine("person session id t_video_s sensor player label serve backhand note manual labelled_at_iso".split())

    def test_shared_link_and_missing_link(self):
        with (self.root / f"segments_{FIRST}.csv").open("a") as f:
            f.write(f"183238-003,{FIRST},left,4,4.1,5,med,1,1,-1.8,\n"
                    f"183238-004,{FIRST},left,6,6.1,7,high,0,,,\n")
        self.package()
        data = json.loads((self.out / "标注_甲/data.js").read_text()[len("window.STROKES = "):-2])
        scene = data["sessions"][0]
        self.assertEqual([r["cand_id"] for r in scene["items"]], ["1", "1", ""])
        self.assertEqual(set(scene["suggestions"]), {"183238-001", "183238-003"})
        self.rows["a"].append(dict(self.rows["a"][0], id="183238-004", cand_id="",
                                   t_start="6", t_contact_ai="6.1", contact_t_s="6.1"))
        with self.assertRaisesRegex(ValueError, "183238-003"):
            self.combine()
        self.rows["a"].append(dict(self.rows["a"][0], id="183238-003", t_start="4",
                                   t_contact_ai="4.1", contact_t_s="1.25"))
        self.combine()
        first = next(read_csv(self.output, FIELDS))
        self.assertEqual(first["id"], "183238-003")
        self.assertEqual(first["contact_t_s"], "1.25")
        self.assertEqual(first["t_contact_ai"], "4.1")

    def test_invalid_segments(self):
        source = self.root / f"segments_{FIRST}.csv"
        original = source.read_text()
        for old, new in [("-002", "-001"), (FIRST, SECOND), ("2.4", "3.1"), ("2.4", "nan"),
                         ("2.4", "-1"), ("high", "bad"), ("high,0", "high,2"), ("left", "other")]:
            with self.subTest(new=new), self.assertRaises(ValueError):
                source.write_text(original.replace(old, new))
                load_assignments(self.root)

    def test_partial_schema(self):
        for field in ("note", "backhand", "cand_id", "t_contact_ai", "contact_t_s", "t_start"):
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, "表头"):
                self.combine([k for k in FIELDS if k != field])

    def test_missing_file(self):
        del self.rows["c"]
        with self.assertRaisesRegex(ValueError, "labels_c.csv"):
            self.combine()

    def test_bad_return(self):
        original = self.rows["a"][0]
        for change in [dict(label=""), dict(label="weird"), dict(label="topspin"), dict(backhand="2"),
                       dict(serve="yes"), dict(manual="1"),
                       dict(t_start="2.1"), dict(t_contact_ai="2.2"), dict(cand_id=""),
                       dict(contact_t_s="nan"), dict(contact_t_s=""), dict(contact_t_s="-1"),
                       dict(manual="1", id="m1"), dict(player="right"), dict(sensor="2"), dict(id="9"),
                       dict(person="b"), dict(labelled_at_iso=""), dict(session="20261219_185121")]:
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.rows["a"][0] = dict(original, **change)
                self.combine()
            self.assertFalse(self.output.exists())

    def test_missing_and_duplicate(self):
        row = self.rows["a"].pop()
        with self.assertRaisesRegex(ValueError, SECOND):
            self.combine()
        self.rows["a"].extend([row, row])
        with self.assertRaisesRegex(ValueError, "重复"):
            self.combine()
        self.assertFalse(self.output.exists())


if __name__ == "__main__":
    unittest.main()
