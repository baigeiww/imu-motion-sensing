"""Render the same exported data as the offline player. No video copies."""
import json
import os
import tempfile

import numpy as np

from build_demo import HERE, OUT, PREFIX

# Keep font discovery and the non-interactive backend local to the demo.
_cache = tempfile.TemporaryDirectory(dir=HERE)
os.environ["MPLCONFIGDIR"] = _cache.name
import matplotlib

matplotlib.use("Agg")
from matplotlib import font_manager, pyplot as plt
from matplotlib.ticker import MaxNLocator, MultipleLocator

INK, SUB, GRID = "#14273b", "#52677a", "#dce5ed"
LANES = [("human", "人工触球", "#bf5019", "D"), ("imu", "IMU 检出", "#1562bd", "o"),
         ("vision", "视觉检出", "#008270", "^")]
FIGS = OUT / "figs"


def setup():
    names = {f.name for f in font_manager.fontManager.ttflist}
    choices = ("Hiragino Sans GB", "Microsoft YaHei", "Noto Sans CJK SC", "Heiti TC", "SimHei")
    font = next((f for f in choices if f in names), None)
    if not font:
        raise RuntimeError("需要中文字体，请在 choices 中指定本机中文字体")
    plt.rcParams.update({"font.family": [font, "DejaVu Sans"], "font.size": 11,
                         "text.color": INK, "axes.labelcolor": SUB, "xtick.color": SUB,
                         "ytick.color": SUB, "axes.spines.top": False, "axes.spines.right": False,
                         "axes.spines.left": False, "axes.spines.bottom": False,
                         "xtick.major.size": 0, "ytick.major.size": 0, "axes.axisbelow": True,
                         "grid.color": GRID, "axes.unicode_minus": False})
    FIGS.mkdir(parents=True, exist_ok=True)


def heading(fig, title, detail):
    fig.text(.045, .94, title, fontsize=20, weight="bold", va="center")
    fig.text(.046, .872, detail, fontsize=11, color=SUB, va="center")


def save(fig, name):
    path = FIGS / (name + ".png")
    fig.savefig(path, dpi=150, facecolor="white")
    plt.close(fig)
    print(path.relative_to(OUT.parent.parent))


def markers(ax, p, start, end, *, counts=False):
    ax.set(xlim=(start, end), ylim=(-.6, 2.6), yticks=[2, 1, 0])
    ax.grid(axis="y")
    labels = []
    for i, (key, label, color, shape) in enumerate(LANES):
        values = [t for t in p[key] if start <= t <= end]
        labels.append(f"{label}   {len(values)}" if counts else label)
        ax.scatter(values, [2-i]*len(values), marker=shape, color=color,
                   s=33 if counts else 65, zorder=3, linewidths=0)
    ax.set_yticklabels(labels)
    for tick, lane in zip(ax.get_yticklabels(), LANES):
        tick.set_color(lane[2])


def closeup(data):
    name, session = next(iter(data["sessions"].items()))
    p = session["players"]["left"]
    # Same opening example as player.html.
    i = next(i for i, (a, b) in enumerate(zip(p["offsets"]["imu"], p["offsets"]["vision"]))
             if a is not None and b is not None)
    t = p["human"][i]
    start, end = t-.6, t+.6
    fig, axes = plt.subplots(3, figsize=(11, 6), sharex=True,
                             gridspec_kw={"height_ratios": [1, 1.45, 1.45]})
    fig.subplots_adjust(left=.139, right=.96, bottom=.13, top=.80, hspace=.23)
    heading(fig, "单拍回放  /  触球与球拍运动",
            f"{name}   ·   左侧球员 {p['sensor'].upper()}   ·   第 {i+1} 拍   ·   触球 {t:.3f} s"
            f"      IMU {p['offsets']['imu'][i]*1000:+.0f} ms     视觉 {p['offsets']['vision'][i]*1000:+.0f} ms")
    markers(axes[0], p, start, end)
    for ax, (key, label, color) in zip(axes[1:], [("gyro", "角速度模长\n°/s", "#215584"),
                                                  ("acc", "加速度模长\ng", "#007c83")]):
        x = np.arange(len(p[key])) / data["hz"]
        mask = (x >= start) & (x <= end)
        y = np.asarray(p[key], dtype=float)[mask]
        ax.fill_between(x[mask], y, color=color, alpha=.09)
        ax.plot(x[mask], y, color=color, lw=1.7)
        ax.set_ylim(bottom=0)
        ax.yaxis.set_major_locator(MaxNLocator(nbins=3))
        ax.grid(axis="y")
        ax.set_ylabel(label, rotation=0, ha="right", va="center", labelpad=12)
        for lane, _, c, _ in LANES:
            for event in p[lane]:
                if start <= event <= end:
                    ax.axvline(event, color=c, lw=1.35, ls="-" if lane=="human" else "--")
    axes[-1].xaxis.set_major_locator(MultipleLocator(.2))
    axes[-1].set_xlabel("视频时间 (s)", labelpad=8)
    save(fig, "stroke")


def timelines(data):
    sessions = data["sessions"]
    fig, axes = plt.subplots(len(sessions), figsize=(11, 7), sharex=True, squeeze=False)
    fig.subplots_adjust(left=.16, right=.96, bottom=.11, top=.765, hspace=.72)
    heading(fig, "整场时间线  /  左侧球员", "各行数字为标记总数，每个符号对应一次触球或检出。所有场次共用视频时间刻度。")
    end = max(len(s["players"]["left"]["gyro"]) / data["hz"] for s in sessions.values())
    for ax, (name, session) in zip(axes[:, 0], sessions.items()):
        p = session["players"]["left"]
        markers(ax, p, 0, end, counts=True)
        ax.grid(axis="x", alpha=.55)
        ax.set_title(f"{name}    ·    {p['sensor'].upper()}", loc="left", fontsize=12, pad=8)
    ax.set_xlabel("视频时间 (s)", labelpad=8)
    save(fig, "timeline")


def totals(data):
    sessions = data["sessions"]
    players = [p for s in sessions.values() for p in s["players"].values()]
    n = sum(len(p["human"]) for p in players)
    fig, ax = plt.subplots(figsize=(10, 5.5))
    fig.subplots_adjust(left=.094, right=.96, bottom=.12, top=.75)
    heading(fig, "检测结果  /  全场次汇总",
            f"{len(sessions)} 场   ·   左右双方共 {n} 次人工触球   ·   每场按球员独立匹配，容差 ±{data['tolerance']:.2f} s")
    x = np.arange(3)
    for shift, (key, label, color, _) in zip([-.16, .16], LANES[1:]):
        vals = [sum(p["scores"][key][k] for p in players) for k in ("matched","missed","extra")]
        print(key, "matched / missed / extra", *vals)
        bars = ax.bar(x+shift, vals, width=.29, color=color, label=label)
        ax.bar_label(bars, padding=5, fontsize=13, color=color)
    ax.margins(y=.17)
    ax.set_xticks(x, ["匹配", "漏检", "多检"], fontsize=13)
    ax.yaxis.set_major_locator(MaxNLocator(nbins=5, integer=True))
    ax.grid(axis="y")
    ax.set_ylabel("次数", labelpad=10)
    ax.legend(frameon=False, ncol=2, loc="upper right")
    save(fig, "scores")


if __name__ == "__main__":
    setup()
    text = (OUT / "data.js").read_text(encoding="utf-8")
    replay = json.loads(text.removeprefix(PREFIX).strip().removesuffix(";"))
    closeup(replay)
    timelines(replay)
    totals(replay)
