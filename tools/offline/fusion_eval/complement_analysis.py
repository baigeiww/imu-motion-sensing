"""Deep dive on IMU vs vision stroke detection. Usage: complement_analysis.py <imu_adj_dir> (imu_adj_<session>.csv with lag-corrected times)."""
import csv, sys, glob, collections
import numpy as np
TOL = 0.30
SESS = ["20261219_183238", "20261219_184821", "20261219_185121"]
D = sys.argv[1]
lab = [r for r in csv.DictReader(open("docs/labeling/labels_all.csv", encoding="utf-8-sig")) if r["manual"] != "1"]
ref = [r for r in lab if r["label"] != "none"]
def load(pat):
    out = collections.defaultdict(list)
    for p in sorted(glob.glob(pat)):
        for r in csv.DictReader(open(p)): out[r["session"], r["player"]].append((float(r["t_video_s"]), float(r["score"])))
    return out
imu, vis = load(f"{D}/imu_adj_*.csv"), load("docs/labeling/vision_detections_2*.csv")
def match(refs, dets):
    """one-to-one greedy by distance. returns dict ref_idx->det_idx, offsets"""
    pairs = sorted((abs(d[0] - c), i, j) for i, c in enumerate(refs) for j, d in enumerate(dets) if abs(d[0] - c) <= TOL)
    ur, ud, m = set(), set(), {}
    for dist, i, j in pairs:
        if i in ur or j in ud: continue
        ur.add(i); ud.add(j); m[i] = j
    return m
cat = collections.Counter(); rows = []
unm = {"imu": [], "vis": []}
for s in SESS:
    for pl in ("left", "right"):
        R = [r for r in ref if r["session"] == s and r["player"] == pl]; c = [float(r["contact_t_s"]) for r in R]
        I, V = imu[s, pl], vis[s, pl]
        mi, mv = match(c, I), match(c, V)
        for k, r in enumerate(R):
            a, b = k in mi, k in mv
            rows.append((s, pl, r, a, b, I[mi[k]][1] if a else None, V[mv[k]][1] if b else None, (I[mi[k]][0] - c[k]) if a else None, (V[mv[k]][0] - c[k]) if b else None))
        for name, dets, m in (("imu", I, mi), ("vis", V, mv)):
            used = set(m.values())
            allseg = [r for r in lab if r["session"] == s and r["player"] == pl]
            other = [float(r["contact_t_s"]) for r in ref if r["session"] == s and r["player"] != pl]
            for j, d in enumerate(dets):
                if j in used: continue
                dist_same = min([abs(d[0] - x) for x in c] or [9]); dist_oth = min([abs(d[0] - x) for x in other] or [9])
                none_near = any(abs(d[0] - float(r["contact_t_s"])) <= 0.5 for r in allseg if r["label"] == "none")
                if dist_same <= TOL: why = "重复命中(同一拍的第二个峰)"
                elif none_near: why = "标注人判为非击球的段"
                elif dist_oth <= 0.5: why = "对手击球时刻附近(串扰)"
                elif dist_same <= 1.0: why = "本方击球±1 s内(随挥/回位)"
                else: why = "其他(无参考击球)"
                unm[name].append(why)
n = len(rows); print("参考击球", n)
tab = collections.Counter((a, b) for *_, a, b, _, _, _, _ in [(0, 0, 0, r[3], r[4], 0, 0, 0, 0) for r in rows]) if False else collections.Counter((r[3], r[4]) for r in rows)
print("两者都命中", tab[(True, True)], "仅IMU", tab[(True, False)], "仅视觉", tab[(False, True)], "都漏", tab[(False, False)])
def brk(key, fn):
    g = collections.defaultdict(list)
    for r in rows: g[fn(r)].append(r)
    for k, v in sorted(g.items(), key=lambda x: str(x[0])):
        a = sum(x[3] for x in v); b = sum(x[4] for x in v); u = sum(x[3] or x[4] for x in v)
        print(f"  {key}={k}: n={len(v)} IMU {a/len(v):.0%} 视觉 {b/len(v):.0%} 并集 {u/len(v):.0%}")
brk("球员", lambda r: r[1]); brk("类型", lambda r: r[2]["label"]); brk("发球", lambda r: r[2]["serve"]); brk("反手", lambda r: r[2]["backhand"])
brk("会话", lambda r: r[0])
off = lambda i: np.array([x[i] for x in rows if x[i] is not None])
for nm, i in (("IMU", 7), ("视觉", 8)):
    o = off(i); print(f"{nm} 命中偏移(检测-触球) 中位{np.median(o):+.3f} P10/P90 {np.percentile(o,10):+.3f}/{np.percentile(o,90):+.3f}")
for nm, key in (("IMU", "imu"), ("视觉", "vis")):
    print(nm, "未匹配检测", len(unm[key]), dict(collections.Counter(unm[key])))
# score thresholds
def pr(name, dets_by):
    allsc = np.array([d[1] for v in dets_by.values() for d in v])
    out = []
    for q in (0, 25, 40, 50, 60, 75):
        th = np.percentile(allsc, q); tp = nd = 0; nref = 0
        for s in SESS:
            for pl in ("left", "right"):
                c = [float(r["contact_t_s"]) for r in ref if r["session"] == s and r["player"] == pl]
                dets = [d for d in dets_by[s, pl] if d[1] >= th]; tp += len(match(c, dets)); nd += len(dets); nref += len(c)
        out.append(f"分位{q}: 召回 {tp/nref:.0%} 精确 {tp/max(nd,1):.0%} 检出 {nd}")
    print(name, " | ".join(out))
pr("IMU", imu); pr("视觉", vis)
# agreement
both_det = 0; only_i = 0; only_v = 0
for s in SESS:
    for pl in ("left", "right"):
        I, V = imu[s, pl], vis[s, pl]
        for t, _ in I:
            if any(abs(t - u) <= 0.2 for u, _ in V): both_det += 1
            else: only_i += 1
        for u, _ in V:
            if not any(abs(t - u) <= 0.2 for t, _ in I): only_v += 1
print("两个检测器 0.2 s 内互相印证", both_det, "仅IMU检出", only_i, "仅视觉检出", only_v)
# fusion rules: IMU plus vision detections only when vision score is high (not already confirmed by IMU within 0.2 s)
vall = np.array([d[1] for v in vis.values() for d in v])
print("融合规则：IMU 全部 + 仅保留分数高于分位q的视觉检测(已被IMU印证的不重复算)")
for q in (0, 50, 60, 75, 90):
    th = np.percentile(vall, q); tp = nd = nref = 0
    for s in SESS:
        for pl in ("left", "right"):
            c = [float(r["contact_t_s"]) for r in ref if r["session"] == s and r["player"] == pl]
            I = imu[s, pl]; add = [d for d in vis[s, pl] if d[1] >= th and not any(abs(d[0] - t) <= 0.2 for t, _ in I)]
            dets = I + add; tp += len(match(c, dets)); nd += len(dets); nref += len(c)
    print(f"  q{q}: 召回 {tp/nref:.1%} 精确 {tp/nd:.1%} 检出 {nd} F1 {2*tp/(nref+nd):.1%}")
