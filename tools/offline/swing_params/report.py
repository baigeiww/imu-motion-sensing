"""Print the Chinese report from verified CSVs. Run after analyze.py."""
from analyze import read_csv, OUTPUT, METRICS, SMALL, LOW, HIGH, THRESHOLD, GYRO_LIMIT, ACCEL_LIMIT
from verify import verify


def load(name):
    return read_csv(OUTPUT / (name+'.csv'))


def table(headers, rows):
    return '\n'.join('| ' + ' | '.join(row) + ' |' for row in
                     [headers, ['---']+['---:']*(len(headers)-1), *rows])


def fmt(metric, value):
    return format(float(value), '.2f' if metric in ('accel_peak_g', speed) else '.1f')


def count(n):
    return n + ('*' if int(n) < SMALL else '')


def stats(source, keys, groups):
    def line(group, title):
        cells = [source[group,k] for k in keys]
        return [title,count(cells[0]['n'])] + [
            f"{fmt(c['metric'],c['median'])}（{fmt(c['metric'],c['iqr'])}）" for c in cells]
    return table(['分组','拍数']+[short[k] for k in keys],
                 [line(g,t) for g,t in groups.items()])


def interval(d):
    key = d['metric']
    return f"{fmt(key,d['loop_minus_push'])} [{fmt(key,d['low95'])}, {fmt(key,d['high95'])}]"


def summary(prefix=''):
    return {(d['level'] if d['group'] not in ('serve','backhand') else d['group']+d['level'],
             d['metric']):d for d in load(prefix+'summary')}


def effects(prefix=''):
    return {d['metric']:d for d in load(prefix+'loop_vs_push')}


speed = 'v_rot_peak_mps'
active = 'active_ms'
short = dict(zip(METRICS,['角速度峰值 (°/s)','峰时 (ms)','有效挥拍 (ms)','起挥至触球 (ms)',
                          '加速度峰值 (g)','旋转速度峰值 (m/s)']))
classes = {'loop':'拉球类','push':'推挡·平击类','other':'其他'}
groups = {'all':'全部',**classes,'left':'左侧','right':'右侧','serve0':'非发球',
          'serve1':'发球','backhand0':'非反手','backhand1':'反手'}
if __name__ == '__main__':
    passed = verify()
    s, c = summary(), summary('complete_timing_')
    e, w, ce = effects(), effects('full_window_'), effects('complete_timing_')
    checks = load('checks')
    a, b = [d for d in checks if d['group']=='all']
    per = load('per_stroke')
    bad = [d for d in per if d['contact_outside_samples']=='1']
    sides = {(d['label'],d['level']):d['n'] for d in load('by_class_breakdown')
             if d['group']=='player'}
    small = [d for d in load('by_class_breakdown') if d['metric']==speed and d['small_n']=='1']
    warning = '、'.join(classes[d['label']]+'·'+groups[d['level'] if d['group']=='player'
                    else d['group']+d['level']]+' n='+d['n'] for d in small)
    effect_table = table(['参数','标注段','触球整窗'], [
        [short[k],interval(e[k]),interval(w[k])] for k in METRICS])
    def med(label,k):
        return fmt(k,s[label,k]['median'])
    def f(k):
        return f'{float(a[k]):.2f}'
    print(f"""# 乒乓球挥拍参数与拍心旋转速度

在这批击球中，拉球类的拍心旋转速度峰值中位数为 **{med('loop',speed)} m/s**，推挡·平击类为 **{med('push',speed)} m/s**。两类中位数之差为 **{interval(e[speed])} m/s**，方括号为逐拍 bootstrap 95% 区间。这个速度只描述拍心绕柄尾的旋转贡献，未计手部平移。

**有效挥拍时间受标注边界影响。** 拉球类和推挡·平击类的段内观测中位数分别为 {med('loop',active)} 和 {med('push',active)} ms。全部 {a['n']} 拍里有 {a['either_censored']} 拍至少一端受限，完整计时子集只有 {a['complete_timing']} 拍。两类的真实挥拍时长差仍未确定。

## 数据和方法

[击球表](../../dataset_tt_mini/strokes.csv)共 {a['input_rows']} 行，排除 {a['excluded_none']} 行 `none`，保留 {a['sessions']} 场、{a['people']} 人的全部有效标签。按 [数据说明](../../dataset_tt_mini/README.md)，左右指画面位置，左侧包括 a、c，右侧为 b。动作类别不代表球的真实旋转。分析前假设拉球类的旋转速度峰值中位数更高，主指标为拉球类减去推挡·平击类的中位数差，后者为对照。

**时间与峰值。** [IMU 窗口](../../dataset_tt_mini/strokes_imu/)已按场次和传感器校时。以人工触球为零点，负峰时表示触球前，正峰时表示触球后。主表取视频时间落在 `[t_start, t_end]` 的样本，减少相邻动作混入。另对触球前后各 1.5 s 的整窗复算，有 {a['full_peak_outside_segment']} 拍的整窗角速度峰在标注段外。两种口径均独立取三轴角速度模长、加速度模长（含重力影响）和旋转速度的最大值。并列峰取最早样本。

**有效挥拍时间。** 从段首向峰值搜索首次严格超过本拍角速度峰值 {THRESHOLD:.0%} 的采样点，至峰后首次严格低于同一阈值的点。中途回落不重置起点。起挥至触球为零点减起点时间。直接用样本时间差，不插值。首点已超阈值时取首点，峰后未跌破时取末点，分别标记左截断和右截断。峰前没有超阈值点时用峰点并单独标记。主表保留这些段内观测，完整计时另表列出。

**拍心速度。** 按[轴向报告](imu-racket-axes.md)和[实测记录](../measurements/s1_axes.json)，柄尾传感器的 +Z 指向柄尾。s1 估得力臂约 (+0.0028, +0.0077, −0.0896) m，s2 轴向由记录推断，右侧速度均为估计。为统一口径，两拍都取 r = (0, 0, −0.09) m。逐样本将角速度换为 rad/s，计算 **v_rot = ‖ω × r‖ = 0.09 √(ωₓ² + ωᵧ²)**。绕柄轴自转对这个近似值没有贡献。忽略手部平移时，可把它看作偏保守的旋转分量估计。平移和旋转速度按向量相加，方向相反时会抵消，所以它也不是真实拍头速率的严格下界。加速度积分会累积偏置及重力扣除误差，故未积分。

## 分组结果

表格为**中位数（四分位距）**，IQR = Q3 − Q1，分位数用线性插值。各维度分别汇总，同一拍会出现在不同维度中。详见[逐拍值和标记](../swing/per_stroke.csv)、[分组与四分位数](../swing/summary.csv)及[各类内部细分](../swing/by_class_breakdown.csv)。星号或 CSV 中的 `small_n=1` 表示 n < {SMALL}，这类中位数易受个别击球影响。细分小组有{warning}。无样本的组合不计算分位数。

### 强度与速度

{stats(s,['gyro_peak_dps','accel_peak_g',speed],groups)}

### 时间

{stats(s,['gyro_peak_rel_ms',active,'start_to_contact_ms'],groups)}

## 拉球类与推挡·平击类的差值

两列均为拉球类（n={e[speed]['n_loop']}）减推挡·平击类（n={e[speed]['n_push']}）的中位数差及 [95% 区间]。各类内按拍有放回抽取原样本数，保留同拍各参数的对应关系，重复 {e[speed]['replicates']} 次，种子 {e[speed]['seed']}，取差值分布的 2.5% 和 97.5% 分位数。原始结果见[标注段差值](../swing/loop_vs_push.csv)、[整窗差值](../swing/full_window_loop_vs_push.csv)、[整窗逐拍值](../swing/full_windows.csv)和[整窗汇总](../swing/full_window_summary.csv)。

{effect_table}

**证据范围。** 这是同一批实测击球的描述性比较。拉球类有 {sides['loop','left']} 拍来自左侧，推挡·平击类有 {sides['push','right']} 拍来自右侧。类别、球员和球拍分布不均。逐拍重采样未处理同人、同场重复观测的相关性，区间只反映这批击球的重采样波动，不能据此把差异归因于动作类型或推广到新球员。人工触球约有一帧误差，末场 s2 对时较分散，毫秒位数只表示计算精度。

### 完整计时子集

[检查表](../swing/checks.csv)中有 {a['left_censored']} 拍左截断、{a['right_censored']} 拍右截断，两者可重叠。另有 {a['start_at_peak']} 拍从峰点起算，{a['gap_over_2_steps']} 拍的最大相邻采样间隔超过段内中位间隔的两倍，{a['contact_outside_samples']} 拍人工触球落在段内采样范围外（{'、'.join(d['stroke_id'] for d in bad)}）。[完整计时子集](../swing/complete_timing_summary.csv)排除上述情况。全表有 {a['end_before_contact']} 拍在触球前已到达观测终点，阈值计时不要求区间包含触球。

{stats(c,[active,'start_to_contact_ms'],classes)}

子集内拉球类 n={ce[active]['n_loop']}、推挡·平击类 n={ce[active]['n_push']}（小样本）。[有效挥拍时间差](../swing/complete_timing_loop_vs_push.csv)为 {interval(ce[active])} ms，起挥至触球时间差为 {interval(ce['start_to_contact_ms'])} ms。能观测到两端的击球是筛选后的子集。整窗与标注段的起挥至触球差值方向也不同，该指标对取窗尤其敏感。

## 量程和速度检查

[单轴量程检查](../swing/checks.csv)按[解码比例](../../core/src/main/kotlin/com/imu/pullup/core/WitParser.kt)将各轴还原到有符号 16 位码，任何一轴到达或越过端码就计该传感量一个饱和样本。标注段共 {a['samples']} 个样本，整窗共 {b['samples']} 个样本，重叠窗口按拍重复计入。

| 传感量 | 单轴量程 | 段内单轴最大绝对值 | 段内模长最大值 | 段内饱和样本 | 整窗饱和样本 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 角速度 | ±{GYRO_LIMIT} °/s | {f('gyro_axis_max_abs_dps')} | {f('max_gyro_peak_dps')} | {a['gyro_sat_samples']} | {b['gyro_sat_samples']} |
| 加速度 | ±{ACCEL_LIMIT} g | {f('accel_axis_max_abs_g')} | {f('max_accel_peak_g')} | {a['accel_sat_samples']} | {b['accel_sat_samples']} |

有 {a['gyro_norm_over_axis_limit']} 拍角速度模长超过单轴上限。多轴同时运动能产生这种结果，饱和须看各轴。旋转速度峰值范围为 **{f('min_v_rot_peak_mps')}–{f('max_v_rot_peak_mps')} m/s**。把“几米每秒至约 {HIGH} m/s”操作化为 {LOW}–{HIGH} m/s 的粗略核查范围，{a['low_speed']} 拍低于下限，{a['high_speed']} 拍高于上限。作为完整拍头速率，这批数值普遍偏低。短力臂产生的旋转分量可以很小，本次保留所有低值。

## 图形

箱体覆盖中间一半观测，中线为中位数，须延伸至距箱体不超过 1.5 倍 IQR 的最远样本。每个点代表一拍，时间图中空心点表示至少一端受限。

![各类角速度峰值](../swing/peak_gyro.png)

![各类段内有效挥拍时间](../swing/active_time.png)

![各类拍心旋转速度峰值](../swing/rotation_speed.png)

![同一拍角速度和加速度的各自峰值](../swing/gyro_accel.png)

## 已验证

在项目根目录运行以下命令。[提取脚本](../../tools/offline/swing_params/analyze.py)生成 {len(list(OUTPUT.glob('*.csv')))} 份 CSV 和 {passed['png']} 张 PNG。[复核脚本](../../tools/offline/swing_params/verify.py)按列名重读原始窗口，用标量公式核对 {passed['strokes']} 个标注段和 {passed['windows']} 个整窗，复算 {passed['summary']} 行汇总和 {passed['effects']} 行差值及区间，检查 {passed['png']} 张 PNG，均通过。另已目检图中文字、坐标与图例。合成边界用例只检查算法逻辑。

```sh
tools/pose_server/.venv/bin/python -B tools/offline/swing_params/analyze.py
tools/pose_server/.venv/bin/python -B tools/offline/swing_params/verify.py
```

## 已写未验证

s2 轴向未经静态实测。缺少独立的拍心轨迹和起挥、收拍真值，无法验证绝对速度与完整挥拍时间的误差。

## 未做

未积分加速度、训练分类器或做显著性检验。未运行 Gradle，Android 未编译。无需新增依赖、清单权限或项目方操作。""")
