# 乒乓球击球回放验收记录

## 已验证

[离线回放页](../demo/index.html) 已生成。保留项目目录结构，双击 `docs/demo/index.html`，选择场次和球员，按空格播放。页面通过本地脚本加载 [data.js](../demo/data.js)，视频直接引用 `../../测量数据/<session>/video.mp4`，没有复制录像。

每场打开时定位到当前球员第一次被两种检测器共同命中的触球前 0.6 秒，便于对照标记。切换球员保留播放位置。J 跳到下一次人工触球，K 回到上一次，左右键各步进 1/30 秒。点击标记或曲线可暂停定位。图例开关只影响显示，计分始终覆盖当前球员整场。

**数据与计分**　[标注表](../labeling/labels_all.csv) 中 manual 为 1 的行数为 0。排除 none 后，3 场双方共 231 次人工触球。按场次和球员独立配对，先取时间差绝对值最小的一对，每个事件只用一次，容差为 ±0.30 秒。用[原评测函数](../../tools/offline/fusion_eval/complement_analysis.py)复算，12 组配对索引和计数均一致。下表由 [制图脚本](../../tools/demo/make_snapshots.py) 汇总页面数据。

| 检测器 | 匹配 | 漏检 | 多检 |
|---|---:|---:|---:|
| IMU | 190 | 41 | 73 |
| 视觉 | 172 | 59 | 173 |

按[球拍分配表](../sensor-assignment.json)选择传感器。曲线用 `(retimedNs − videoStartNanos) / 1e9 − lag` 对齐视频，角速度和加速度的三轴模长按 100 Hz 插值，跨段留空。IMU 检出时间加上[旧延迟](../../tools/offline/fusion_eval/imu_eval.py)（左 0.120 秒，右 0.059 秒），再减去[分场分传感器延迟](../../dataset_tt_mini/labels/imu_lag_from_contacts.json)。视觉检出与人工触球直接取视频时间。延迟估计使用了同批触球，表中计数描述这批录像的回放结果，不能据此推断新场次的检测表现。

**静态图**　已逐张查看 [单拍放大图](../demo/figs/stroke.png)、[左侧球员分场时间线](../demo/figs/timeline.png) 和 [双方汇总图](../demo/figs/scores.png)。单拍图与页面首次打开的示例一致。

**复核命令**　在项目根目录运行。4 项单测通过，覆盖时间容差、竞争配对、校时与断段、真实导出。合成用例复现了浮点减法丢失分段端点的问题，改用整数纳秒后通过。数据与页面脚本均通过语法检查。Node 模拟 DOM 的 6 组检查通过，覆盖场次、球员、计分、播放、步进、逐拍跳转、点击、显隐和倍速。

```sh
PY=tools/pose_server/.venv/bin/python
"$PY" -B tools/demo/build_demo.py
"$PY" -B tools/demo/make_snapshots.py
"$PY" -B -m unittest discover -s tools/demo -v
node --check docs/demo/data.js
sed -n '/^<script>$/,/^<\/script>$/p' docs/demo/index.html | sed '1d;$d' | node --check -
node tools/demo/test_player.cjs
```

下列命令单独读取原评测的容差和匹配函数，避免运行其余分析。OpenCV 对 6 组开场示例都能定位并解码视频帧。

```sh
tools/pose_server/.venv/bin/python -B - <<'PY'
import ast, cv2, json, sys
from pathlib import Path
sys.path.insert(0, 'tools/demo')
import build_demo as d
src = Path('tools/offline/fusion_eval/complement_analysis.py')
tree = ast.parse(src.read_text())
tree.body = [n for n in tree.body if (isinstance(n, ast.FunctionDef) and n.name == 'match')
             or (isinstance(n, ast.Assign) and ast.unparse(n.targets[0]) == 'TOL')]
exec(compile(tree, str(src), 'exec'))
data = json.loads((d.OUT/'data.js').read_text(encoding='utf-8').removeprefix(d.PREFIX).strip()[:-1])
rows = d.read_csv(d.ROOT/'docs/labeling/labels_all.csv')
checks = frames = 0
for name, s in data['sessions'].items():
    cap = cv2.VideoCapture(str(d.OUT/s['video']))
    for side, p in s['players'].items():
        refs = [float(r['contact_t_s']) for r in rows if r['session'] == name
                and r['player'] == side and r['manual'] != '1' and r['label'] != 'none']
        assert refs == p['human']
        for k in ('imu', 'vision'):
            pairs = match(refs, [(v, 1) for v in p[k]])
            assert pairs == d.match(refs, p[k])
            n = len(pairs)
            assert p['scores'][k] == dict(matched=n, missed=len(refs)-n, extra=len(p[k])-n)
            checks += 1
        i = next(i for i in range(len(refs)) if all(p['offsets'][k][i] is not None for k in d.DETECTORS))
        cap.set(cv2.CAP_PROP_POS_MSEC, refs[i]*1000)
        assert cap.read()[0]
        assert abs(cap.get(cv2.CAP_PROP_POS_MSEC)/1000 - refs[i]) < 1/30
        frames += 1
    cap.release()
print(checks, 'matches checked,', frames, 'video frames decoded')
PY
```

## 已写未验证

**not tested in Windows/Edge**。本机未在 Chrome 或 Edge 实测双击打开、视频播放、拖动与光标同步。上述模拟检查覆盖脚本逻辑，OpenCV 检查覆盖录像读取。视频随机定位（Range seeking）需要普通浏览器的媒体支持，请用完整浏览器打开，避免在文件预览器中演示。

仅供开发排查本地文件限制时，在项目根目录运行 `python3 -m http.server 8000 --bind 127.0.0.1`，访问 `http://127.0.0.1:8000/docs/demo/`。未启动服务，未验证该服务器的 Range 支持。

## 未完成

还缺目标机实测。请在 Windows 的 Edge 或 Chrome 双击打开页面，检查播放时光标跟随视频，点击三类标记可定位，切换场次后仍能拖动。页面无需安装依赖或修改 Android 权限。未运行 Gradle，Android 未编译（not compiled）。
