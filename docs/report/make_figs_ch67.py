"""Figures for chapters 6 and 7. Run: tools/pose_server/.venv/bin/python -B docs/report/make_figs_ch67.py
Inputs: docs/swing/per_stroke.csv and the teammate's stroke_features.csv (copied to docs/swing/). Fixed seeds."""
from pathlib import Path
import csv, statistics as st
import numpy as np, pandas as pd
import matplotlib; matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib import font_manager
from sklearn.model_selection import StratifiedKFold, cross_val_predict, LeaveOneGroupOut
from sklearn.ensemble import RandomForestClassifier
from sklearn.linear_model import LogisticRegression
from sklearn.svm import SVC
from sklearn.pipeline import make_pipeline
from sklearn.preprocessing import StandardScaler
from sklearn.metrics import accuracy_score, confusion_matrix
from sklearn.feature_selection import f_classif

ROOT = Path(__file__).resolve().parents[2]
OUT = Path(__file__).resolve().parent / "figs"
FEAT = ROOT / "docs/swing/stroke_features_teammate.csv"  # copied from the teammate's 20261220 package
for f in ("Hiragino Sans GB", "PingFang SC", "Heiti SC", "Noto Sans CJK SC", "Arial Unicode MS"):
    try: font_manager.findfont(f, fallback_to_default=False); plt.rcParams["font.sans-serif"] = [f]; break
    except Exception: pass
plt.rcParams["axes.unicode_minus"] = False
INK, BLUE, TEAL, GOLD, GRAY = "#172E46", "#315D9C", "#007D78", "#C36815", "#697B8E"
CLS = ("loop", "push", "other"); CN = {"loop": "拉球类", "push": "推挡·平击类", "other": "其他"}
COL = {"loop": BLUE, "push": TEAL, "other": GOLD}

def clean(ax):
    for s in ("top", "right"): ax.spines[s].set_visible(False)

def save(fig, name):
    fig.savefig(OUT / name, dpi=185, bbox_inches="tight", pad_inches=.15, facecolor="white"); plt.close(fig); print("wrote", name)

rows = list(csv.DictReader(open(ROOT / "docs/swing/per_stroke.csv")))

# 6-1 composition: label x player, with serve share
fig, ax = plt.subplots(figsize=(6.6, 3.6))
people = ("a", "b", "c"); bottom = np.zeros(3)
for lab in CLS:
    ns = np.array([sum(r["person"] == p and r["label"] == lab and r["serve"] == "0" for r in rows) for p in people])
    sv = np.array([sum(r["person"] == p and r["label"] == lab and r["serve"] == "1" for r in rows) for p in people])
    ax.bar(people, ns, bottom=bottom, color=COL[lab], label=CN[lab]); bottom += ns
    ax.bar(people, sv, bottom=bottom, color=COL[lab], alpha=.45, hatch="//", edgecolor="white", label=CN[lab] + "(发球)"); bottom += sv
ax.set_xlabel("球员"); ax.set_ylabel("拍数"); ax.set_title("击球类型几乎与球员绑定（斜线为发球）", color=INK, fontsize=11)
ax.legend(fontsize=8, frameon=False, loc="upper left", bbox_to_anchor=(1.01, 1)); clean(ax); save(fig, "ch6-composition.png")

# 6-2 all players vs b only, loop vs push, two metrics
def vals(label, col, person=None):
    return [float(r[col]) for r in rows if r["label"] == label and r[col] != "" and (person is None or r["person"] == person)]
fig, axs = plt.subplots(1, 2, figsize=(7.4, 3.5))
for ax, (col, ttl) in zip(axs, (("gyro_peak_dps", "角速度峰 (°/s)"), ("v_rot_peak_mps", "旋转速度峰 (m/s)"))):
    data, labels, colors = [], [], []
    for scope, person in (("全体", None), ("仅 b", "b")):
        for lab in ("loop", "push"):
            data.append(vals(lab, col, person)); labels.append(f"{scope}\n{CN[lab][:2]}"); colors.append(COL[lab])
    bp = ax.boxplot(data, tick_labels=labels, patch_artist=True, showfliers=False, medianprops=dict(color=INK))
    for b, c in zip(bp["boxes"], colors): b.set_facecolor(c); b.set_alpha(.7)
    ax.set_title(ttl, fontsize=10, color=INK); ax.tick_params(labelsize=8); clean(ax)
fig.suptitle("拉球与推挡的差异：全体与仅 b（b 内仍与发球重合）", fontsize=10.5, color=INK, y=1.02)
save(fig, "ch6-within-b.png")

# chapter 7
df = pd.read_csv(FEAT, encoding="utf-8-sig")
meta = ["stroke_id", "session", "player", "person", "sensor", "label", "serve", "backhand"]
X = df.drop(columns=meta).astype(float); y = df["label"].values
F, _ = f_classif(X, y); order = np.argsort(F)[::-1][:12]
fig, ax = plt.subplots(figsize=(6.4, 3.9))
ax.barh([X.columns[i] for i in order][::-1], F[order][::-1], color=BLUE)
ax.set_xlabel("ANOVA F（越大关联越强）"); ax.set_title("与击球类型关联最强的 12 个 IMU 特征", color=INK, fontsize=11); clean(ax)
save(fig, "ch7-feature-f.png")

models = {"LR": make_pipeline(StandardScaler(), LogisticRegression(max_iter=3000)),
          "SVC": make_pipeline(StandardScaler(), SVC(C=3)),
          "RF": RandomForestClassifier(n_estimators=400, min_samples_leaf=2, random_state=0, n_jobs=-1)}
skf = StratifiedKFold(5, shuffle=True, random_state=0)
rand, lopo = {}, {}
for n, m in models.items():
    rand[n] = accuracy_score(y, cross_val_predict(m, X, y, cv=skf))
    lopo[n] = accuracy_score(y, cross_val_predict(m, X, y, cv=LeaveOneGroupOut(), groups=df["person"].values))
print("random", rand, "lopo", lopo)
fig, ax = plt.subplots(figsize=(5.8, 3.5)); w = .36; xs = np.arange(3)
b1 = ax.bar(xs - w/2, [rand[n] for n in models], w, color=BLUE, label="随机 5 折")
b2 = ax.bar(xs + w/2, [lopo[n] for n in models], w, color=GOLD, label="按球员留一")
ax.bar_label(b1, fmt="%.3f", fontsize=8, padding=2); ax.bar_label(b2, fmt="%.3f", fontsize=8, padding=2)
ax.set_xticks(xs, list(models)); ax.set_ylim(0, 1.25); ax.set_ylabel("准确率")
ax.set_title("同一批特征：随机划分高，换球员后大幅下降", color=INK, fontsize=11); ax.legend(frameon=False, fontsize=9); clean(ax)
save(fig, "ch7-random-vs-lopo.png")

pred = cross_val_predict(models["LR"], X, y, cv=skf)
cm = confusion_matrix(y, pred, labels=list(CLS))
fig, ax = plt.subplots(figsize=(4.4, 3.8)); ax.imshow(cm, cmap="Blues")
for i in range(3):
    for j in range(3): ax.text(j, i, cm[i, j], ha="center", va="center", color="white" if cm[i, j] > 60 else INK)
ax.set_xticks(range(3), [CN[c][:2] for c in CLS]); ax.set_yticks(range(3), [CN[c][:2] for c in CLS])
ax.set_xlabel("预测"); ax.set_ylabel("人工标注"); ax.set_title("逻辑回归随机 5 折混淆矩阵", color=INK, fontsize=10.5)
save(fig, "ch7-confusion.png")
