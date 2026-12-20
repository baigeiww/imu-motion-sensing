"""Render the class comparisons in memory, with a common colour per class."""
from pathlib import Path

import numpy as np


def figures(rows, labels, metrics):
    import io
    import matplotlib
    matplotlib.use('Agg')
    import matplotlib.pyplot as plt
    from matplotlib.font_manager import fontManager, FontProperties

    font = Path('/System/Library/Fonts/Hiragino Sans GB.ttc')
    if font.exists():
        fontManager.addfont(str(font))
        plt.rcParams['font.family'] = FontProperties(fname=str(font)).get_name()
    plt.rcParams.update({'axes.spines.top': False, 'axes.spines.right': False,
                         'axes.edgecolor': '#a2afbc', 'axes.labelcolor': '#243952',
                         'text.color': '#192f49', 'xtick.color': '#314961',
                         'ytick.color': '#314961', 'font.size': 12, 'axes.unicode_minus': False})
    colors = ['#007778', '#4356b1', '#c65b20']
    names = ['拉球类', '推挡·平击类', '其他']
    groups = [[r for r in rows if r['label'] == label] for label in labels]
    captions = [f'{name}  n={len(g)}' for name, g in zip(names, groups)]
    output = {}

    def canvas(title, note):
        fig, ax = plt.subplots(figsize=(8.5, 5.2))
        fig.subplots_adjust(left=.115, bottom=.16, right=.965, top=.79)
        fig.text(.055, .902, title, fontsize=18)
        fig.text(.055, .838, note, fontsize=11, color='#465e75')
        ax.set_axisbelow(True)
        ax.grid(axis='y', color='#e0e6ee', linewidth=.8)
        return fig, ax

    def export(fig, name):
        buf = io.BytesIO()
        fig.savefig(buf, format='png', dpi=180, facecolor='white')
        plt.close(fig)
        output[name] = buf.getvalue()

    for metric, name, note in [
        ('gyro_peak_dps', 'peak_gyro.png', '每拍取标注段内三轴角速度模长的最大值'),
        ('active_ms', 'active_time.png', '按峰值的 20% 计时，空心点表示至少一端受标注段边界限制'),
        ('v_rot_peak_mps', 'rotation_speed.png', '按柄尾至拍心 9 cm 估算，未计手部平移，右拍轴向由记录推断')]:
        title, unit = metrics[metric].split(' (')
        fig, ax = canvas(title + '分布', note)
        rng = np.random.default_rng(42)
        for i, (group, color) in enumerate(zip(groups, colors), 1):
            y = [r[metric] for r in group]
            ax.boxplot(y, positions=[i], widths=.45, showfliers=False, patch_artist=True,
                       boxprops=dict(facecolor=color+'20', edgecolor=color, lw=1.6),
                       medianprops=dict(color='#13253e', lw=2.1),
                       capprops=dict(color=color), whiskerprops=dict(color=color))
            x = i + rng.uniform(-.17, .17, len(y))
            hollow = [metric == 'active_ms' and (r['left_censored'] or r['right_censored'])
                      for r in group]
            ax.scatter(x, y, s=15, facecolors=['none' if h else color for h in hollow],
                       edgecolors=color, lw=.7, alpha=.52, zorder=1.6)
        ax.set_xticks([1, 2, 3], captions)
        ax.set_ylabel(unit.rstrip(')'))
        ax.set_ylim(bottom=0)
        export(fig, name)

    fig, ax = canvas('角速度与加速度的峰值', '每个点代表一拍，两项峰值分别在同一标注段内取最大值')
    for group, name, color, marker in zip(groups, captions, colors, ['o', 's', '^']):
        ax.scatter([r['gyro_peak_dps'] for r in group], [r['accel_peak_g'] for r in group],
                   label=name, color=color, s=34, edgecolor='white', lw=.5, alpha=.8, marker=marker)
    ax.set(xlabel=metrics['gyro_peak_dps'], ylabel=metrics['accel_peak_g'], xlim=(0, None),
           ylim=(0, None))
    ax.legend(frameon=False, loc='upper left', fontsize=10)
    export(fig, 'gyro_accel.png')
    return output
