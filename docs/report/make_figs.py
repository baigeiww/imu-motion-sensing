"""Rebuild the course figures from docs CSV/JSON. Run with python -B.

Use --check-only to recompute counts without importing matplotlib. Inputs are
the fixed mix P97 exports, not the separate leave-one-session-out predictions.
The evaluation module supplies the project's matching rules, not data.
"""
import argparse
from collections import Counter
from io import BytesIO
import json
import os
from pathlib import Path
import sys
from tempfile import TemporaryDirectory

import numpy as np

HERE = Path(__file__).resolve().parent
DOC = HERE.parent
DATA = DOC / 'labeling'
sys.path.insert(0, str(DOC.parent / 'tools/offline/fusion_eval'))
import eval_detections as ev

# fusion-eval.md: exported mix P97 times already have these lags subtracted.
OLD = {'left': .120, 'right': .059}
SLOT = {side: 's' + slot for slot, side in ev.PLAYERS.items()}
TOL, MERGE = .30, .20  # complementarity.md, seconds
NAMES = ('IMU', '视觉', '去重并集')
INK, BLUE, TEAL, GOLD, GRAY = '#172E46', '#315D9C', '#007D78', '#C36815', '#697B8E'
COLORS = (BLUE, TEAL, GOLD)


def analyse():
    lag = json.loads((DOC / 'measurements/impact_alignment.json').read_text())
    labels = ev.read_csv(DATA / 'labels_all.csv')
    refs = ev.load([DATA / 'labels_all.csv'], reference=True)
    rows = {x['id']: x for x in labels if x['label'] != 'none'}
    assert len(rows) == sum(map(len, refs.values()))
    assert all(x['manual'] == '0' for x in labels), 'Recheck scope for manual additions'
    print('labels', len(labels), Counter(x['label'] for x in labels),
          'manual additions', sum(x['manual'] == '1' for x in labels),
          'adjusted', sum(float(x['t_contact_ai']) != float(x['contact_t_s']) for x in labels))
    sessions = sorted({s for s, _ in refs})
    assignment = json.loads((DOC / 'sensor-assignment.json').read_text())['sessions']
    people = json.loads((DATA / 'people.json').read_text())['people']
    players = {(a['session'], a['player']): person['name']
               for person in people for a in person['assign']}
    assert all(players[x['session'], x['player']] == x['person'] for x in labels)
    assert all(assignment[s][SLOT[p]].startswith(p) for s, p in refs)
    assert len({x['id'] for x in labels}) == len(labels)
    segments = [x for s in sessions for x in ev.read_csv(DATA / f'segments_{s}.csv')]
    assert {x['seg_id'] for x in segments} == {x['id'] for x in labels}
    print('segments', len(segments), 'without original peak', sum(not x['cand_id'] for x in labels))
    assert set(lag) == {s + '_' + SLOT[p] for s, p in refs}
    for key, x in sorted(lag.items()):
        print(key, x['n'], 'median %.1f MAD %.1f ms' % (1000*x['median_s'], 1000*x['mad_s']))
    imu, vis = [ev.load([DATA / f'{name}_detections_{s}.csv' for s in sessions])
                for name in ('imu', 'vision')]
    assert refs.keys() == imu.keys() == vis.keys()
    for (s, p), peaks in imu.items():
        delta = OLD[p] - lag[s + '_' + SLOT[p]]['median_s']
        imu[s, p] = [e._replace(t=e.t + delta) for e in peaks]

    def score(name, stream, tol=TOL):
        hits = {}
        for key, events in refs.items():
            for i, j in ev.match(events, stream[key], tol):
                hits[events[i].id] = stream[key][j].t
        c = ev.Counts(len(rows), sum(map(len, stream.values())), len(hits))
        print(name, tol, c.det, c.tp, 'extra', c.det-c.tp, 'miss', c.ref-c.tp,
              'R %.1f%% P %.1f%% F1 %.1f%%' % (100*c.recall, 100*c.precision, 100*c.f1))
        return hits, (c.recall, c.precision)

    streams = (imu, vis, ev.union(imu, vis, MERGE))
    hits, metrics = zip(*(score(n, d) for n, d in zip(NAMES, streams)))
    for n, d in zip(NAMES, streams):
        score(n, d, .15)
    all_scores = [e.score for events in vis.values() for e in events]
    print('deduplicated pairs', sum(map(len, imu.values())) + len(all_scores)
          - sum(map(len, streams[2].values())))
    for q in (50, 75, 90):
        cutoff = np.percentile(all_scores, q)
        selected = {k: [x for x in v if x.score >= cutoff] for k, v in vis.items()}
        score(f'IMU + visual >= P{q}', ev.union(imu, selected, MERGE))
    # Compare event membership, not just equal TP counts.
    assert hits[0].keys() | hits[1].keys() == hits[2].keys()
    counts = Counter((k in hits[0], k in hits[1]) for k in rows)
    split = [counts[a, b] for a, b in [(True, True), (True, False), (False, True), (False, False)]]
    print('both / IMU / vision / neither', split)
    groups = []
    for field, values in [('label', {'loop': '拉球', 'push': '推挡·平击', 'other': '其他'}),
                          ('person', {k: '球员 ' + k for k in sorted({x['person'] for x in rows.values()})}),
                          ('player', {'left': '左侧', 'right': '右侧'}),
                          ('session', {s: s for s in sessions})]:
        for value, name in values.items():
            ids = {k for k, x in rows.items() if x[field] == value}
            tp = np.array([len(ids & h.keys()) for h in hits])
            print(name, len(ids), tp, np.round(100*tp/len(ids), 1),
                  'added by vision', tp[2]-tp[0])
            if field != 'session':
                groups.append((name, len(ids), tp/len(ids)))
    for k in ('183238-011', '183238-016', '183238-014'):
        if k in rows:
            print(k, rows[k]['player'], rows[k]['label'], rows[k]['contact_t_s'],
                  [f'{h[k]:.6f}' if k in h else '-' for h in hits])
    return lag, sessions, np.array(metrics), split, groups


def save(fig, name):
    buf = BytesIO()
    fig.savefig(buf, format='png', dpi=185, bbox_inches='tight', pad_inches=.19, facecolor='white')
    plt.close(fig)
    dest = HERE / 'figs' / (name + '.png')
    dest.parent.mkdir(exist_ok=True)
    if dest.exists():
        if dest.read_bytes() != buf.getvalue():
            raise FileExistsError(f'{dest} differs. Preserve it before rebuilding.')
    else:
        with dest.open('xb') as out:
            out.write(buf.getvalue())
    print(dest.name, dest.stat().st_size)


def diagram():
    from matplotlib.patches import FancyBboxPatch
    fig, ax = plt.subplots(figsize=(11, 4.3))
    ax.set(xlim=(0, 12), ylim=(0, 5))
    ax.axis('off')

    def box(x, y, title, sub, color, width=2.56):
        ax.add_patch(FancyBboxPatch((x-width/2, y-.48), width, .96,
                     boxstyle='round,pad=0.035,rounding_size=.1',
                     facecolor=color+'0E', edgecolor=color, lw=1.25))
        ax.text(x, y+.15, title, color=color, fontsize=13, ha='center', va='center')
        ax.text(x, y-.19, sub, fontsize=10.3, ha='center', va='center')

    def arrow(a, b, style='-'):
        ax.annotate('', b, a, arrowprops=dict(arrowstyle='-|>', color=GRAY,
                    lw=1.45, linestyle=style, shrinkA=1, shrinkB=1))

    for x, title in zip((1.4, 4.45, 7.5, 10.55), ('现场信号', '手机录制', '离线提取', '事件评估')):
        ax.text(x, 4.76, title, color=GRAY, ha='center', fontsize=12)
    for y, c, info in [(3.86, BLUE, [('拍柄 IMU', '左拍 s1  /  右拍 s2'),
                                     ('蓝牙原始回调', '时间戳与字节流'), ('惯性候选', '混合峰与时间校正')]),
                       (2.17, TEAL, [('单目相机', '同框拍摄双方'), ('带声视频', '画面时间与起点'),
                                     ('视觉候选', '相对腕速峰')])]:
        for x, (title, sub) in zip((1.4, 4.45, 7.5), info):
            box(x, y, title, sub, c)
            if x < 7.5:
                arrow((x+1.32, y), (x+1.72, y))
    box(10.55, 3.015, '单路与融合', '同场同侧去重', GOLD, 2.56)
    for y in (3.86, 2.17):
        ax.plot([8.82, 9.0, 9.0], [y, y, (y+3.015)/2], color=GRAY, lw=1.2)
        arrow((9.0, (y+3.015)/2), (9.24, (y+3.015)/2))
    box(4.45, .58, '视频分段', '逐拍检查来球与出球', INK)
    box(7.5, .58, '人工参考', '球员、触球时刻、类型', INK)
    box(10.55, .58, '一对一匹配', '召回率、精确率与 F1', INK)
    arrow((4.45, 1.65), (4.45, 1.1))
    arrow((5.77, .58), (6.18, .58))
    arrow((8.82, .58), (9.23, .58))
    arrow((10.55, 2.50), (10.55, 1.1))
    ax.plot([6.57, 5.96, 5.96], [1.10, 1.34, 2.06], '--', color=GRAY, lw=1.1)
    ax.plot([5.96, 5.96], [2.28, 3.02], '--', color=GRAY, lw=1.1)
    arrow((5.96, 3.02), (7.5, 3.34), '--')
    ax.text(1.4, .58, '虚线表示人工触球时刻\n也用于估计 IMU 偏移', ha='center', va='center', color=GRAY)
    save(fig, 'system')


def axes(size, horizontal=False):
    fig, ax = plt.subplots(figsize=size)
    ax.set_axisbelow(True)
    ax.grid(axis='x' if horizontal else 'y', color='#DFE6EB', lw=.8)
    ax.tick_params(length=0, pad=7)
    for spine in ax.spines.values():
        spine.set_visible(False)
    return fig, ax


def charts(lag, sessions, metrics, split, groups):
    diagram()
    fig, ax = axes((9, 3.9))
    x = np.arange(len(sessions))
    for i, (side, slot) in enumerate(SLOT.items()):
        entries = [lag[s+'_'+slot] for s in sessions]
        y, err = [np.array([d[key] for d in entries])*1000 for key in ('median_s', 'mad_s')]
        centers = x + (i-.5)*.34
        ax.bar(centers, y, .31, yerr=err, color=COLORS[i], capsize=5,
               error_kw={'ecolor': INK, 'elinewidth': 1.35}, label=slot + (' 左拍' if side=='left' else ' 右拍'))
        for cx, v, e in zip(centers, y, err):
            ax.text(cx, v+e+7, f'{v:.1f}', ha='center')
    ax.axhline(0, color=GRAY, lw=.9)
    ax.margins(y=.13)
    ax.set_xticks(x, [s.split('_')[-1] for s in sessions])
    ax.set_ylabel('相对视频的偏移 (ms)')
    ax.legend(ncol=2, loc='lower center', bbox_to_anchor=(.5, 1), frameon=False)
    save(fig, 'delay')

    fig, ax = axes((8.6, 3.8))
    x = np.arange(len(metrics))
    for i, name in enumerate(('召回率', '精确率')):
        bars = ax.bar(x+(i-.5)*.33, 100*metrics[:, i], .30, color=COLORS[i], label=name)
        ax.bar_label(bars, fmt='%.1f', padding=4)
    ax.set_xticks(x, NAMES)
    ax.set(ylim=(0, 102), ylabel='比例 (%)')
    ax.legend(ncol=2, loc='lower center', bbox_to_anchor=(.5, 1), frameon=False)
    save(fig, 'precision-recall')

    fig, ax = axes((8.7, 2.7), True)
    n = sum(split)
    bars = ax.barh(['共同命中', '仅 IMU', '仅视觉', '共同漏检'], split, height=.6,
                   color=[INK, BLUE, TEAL, GRAY])
    ax.bar_label(bars, labels=[f'{v} 拍   ({v/n:.1%})' for v in split], padding=6)
    ax.invert_yaxis()
    ax.set_xlim(0, max(split)*1.27)
    ax.set_xlabel(f'参考击球数 (共 {n} 拍)')
    save(fig, 'coverage')

    fig, ax = axes((10.2, 6.9), True)
    x = np.arange(len(groups))
    for i, name in enumerate(NAMES):
        bars = ax.barh(x+(i-1)*.24, [100*v[i] for _, _, v in groups], height=.21,
                       color=COLORS[i], label=name)
        ax.bar_label(bars, fmt='%.1f', padding=4, fontsize=9)
    for j in (2.5, len(groups)-2.5):
        ax.axhline(j, color='#CBD6DE', lw=1)
    ax.set_yticks(x, [f'{label}  (n={n})' for label, n, _ in groups])
    ax.set(ylim=(len(x)-.5, -.5), xlim=(0, 108), xlabel='召回率 (%)')
    ax.legend(ncol=3, loc='lower center', bbox_to_anchor=(.5, 1), frameon=False)
    save(fig, 'recall-groups')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check-only', action='store_true')
    args = parser.parse_args()
    data = analyse()
    if not args.check_only:
        (HERE / 'figs').mkdir(exist_ok=True)
        with TemporaryDirectory(dir=HERE / 'figs') as cache:
            os.environ['MPLCONFIGDIR'] = cache
            import matplotlib
            matplotlib.use('Agg')
            import matplotlib.pyplot as plt
            from matplotlib import font_manager
            for font in ('Hiragino Sans GB', 'PingFang SC', 'Heiti SC', 'Noto Sans CJK SC',
                         'Microsoft YaHei', 'SimHei', 'Arial Unicode MS'):
                try:
                    font_manager.findfont(font, fallback_to_default=False)
                    break
                except ValueError:
                    continue
            else:
                raise RuntimeError('A Chinese font is required')
            print('Font:', font)
            plt.rcParams.update({'font.family': [font, 'DejaVu Sans'], 'font.size': 11,
                                 'text.color': INK, 'axes.labelcolor': INK, 'xtick.color': INK,
                                 'ytick.color': INK, 'axes.unicode_minus': False})
            charts(*data)
