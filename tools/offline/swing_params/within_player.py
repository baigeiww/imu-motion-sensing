"""Loop vs push inside a single player (person b): removes the player confound.
Reads docs/swing/per_stroke.csv; writes docs/swing/within_player_b.csv. Bootstrap seed fixed."""
import csv, random, statistics as st
rows = list(csv.DictReader(open("docs/swing/per_stroke.csv")))
def vals(label, col, person="b", serve=None):
    out = []
    for r in rows:
        if r["person"] != person or r["label"] != label or r[col] == "": continue
        if serve is not None and r["serve"] != serve: continue
        out.append(float(r[col]))
    return out
def boot(a, b, n=5000, seed=1):
    rnd = random.Random(seed); d = []
    for _ in range(n):
        d.append(st.median(rnd.choices(a, k=len(a))) - st.median(rnd.choices(b, k=len(b))))
    d.sort(); return d[int(.025*n)], d[int(.975*n)]
out = [("scope", "metric", "n_loop", "n_push", "median_loop", "median_push", "diff", "ci_lo", "ci_hi")]
for scope, serve in (("b_all", None), ("b_nonserve", "0")):
    for col in ("gyro_peak_dps", "v_rot_peak_mps"):
        a, b = vals("loop", col, serve=serve), vals("push", col, serve=serve)
        if len(a) < 3 or len(b) < 3: continue
        lo, hi = boot(a, b)
        out.append((scope, col, len(a), len(b), round(st.median(a), 3), round(st.median(b), 3),
                    round(st.median(a) - st.median(b), 3), round(lo, 3), round(hi, 3)))
csv.writer(open("docs/swing/within_player_b.csv", "w", newline="")).writerows(out)
for r in out: print(*r, sep=",")
