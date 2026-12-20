# 乒乓球离线标注包 · 视觉击球分段版

## 已验证

[发布目录](../labeling/dist/release/)已按[原分工](../labeling/people.json)重建。3 个包覆盖全部 234 个 `seg_id`，每段恰好分给一人。28 段没有关联峰，照常标注。206 段按同场 `cand_id` 关联初标，建议默认隐藏。同一峰对应的不同拍独立保存。

| 标注包 | 场次与位置 | 击球段 | 预填发球 | 无关联峰 | ZIP 字节 | 回收文件 |
|---|---|---:|---:|---:|---:|---|
| [a](../labeling/dist/release/标注_a.zip) | 183238、184821 左侧黑衣 | 80 | 12 | 0 | 124,772,993 | `labels_a.csv` |
| [b](../labeling/dist/release/标注_b.zip) | 183238、184821、185121 右侧灰衣 | 119 | 25 | 27 | 199,767,023 | `labels_b.csv` |
| [c](../labeling/dist/release/标注_c.zip) | 185121 左侧黑衣 | 35 | 10 | 1 | 75,004,229 | `labels_c.csv` |

[页面](../../tools/labeling/win/template/index.html)默认按 0.5 倍速从起拍前 0.6 秒循环到结束后 0.6 秒，遇视频边界截断。点“触球”定位，拖动到正确帧按 T 校时，空格重放原片段。S 可修改分段表预填的发球标记，采用关联建议只更新动作和相应备注。低置信的 1 拍在列表和当前项中均有提示。详见[标注说明](../../tools/labeling/win/template/README.txt)。

### 导出和回收

```csv
person,session,id,t_start,t_contact_ai,contact_t_s,cand_id,sensor,player,label,serve,backhand,note,manual,labelled_at_iso
```

`id` 取分段表的 `seg_id`。未校时时 `contact_t_s` 等于 `t_contact_ai`，按 T 后只更新实际触球时间并保留原值。N 补标使用当前视频时间，`t_start`、`t_contact_ai`、`cand_id` 留空。[合并器](../../tools/labeling/win/merge_labels.py)逐段检查遗漏、重复、分工、原始时间和候选链接，按场次与校后时间排序。旧版候选与击球段无法一一对应，因此新版使用独立存档，拒收旧候选 CSV。

### 实际运行与结果

在项目根目录核对旧发布目录仅有构建产物，删除该目录后重建。构建器拒绝覆盖现有包。以下命令可复核，重新试建时请给 `--out` 指定空目录，并将该目录传给核验脚本。

```sh
P=/Users/hy/Desktop/imu/tools/pose_server/.venv/bin/python
W=tools/labeling/win
D=docs/labeling
"$P" -B "$W/build_packages.py" --out "$D/dist/release"
"$P" -B -m unittest discover -s "$W" -v
node --check "$W/smoke.js"
node -e 'const s=require("fs").readFileSync("tools/labeling/win/template/index.html","utf8").split("<script>")[1].split("</script>")[0]; new Function(s); console.log("syntax OK")'
for file in "$D"/dist/release/*/data.js; do node --check "$file"; done
"$P" -B "$W/verify_dist.py" --decode
shasum -a 256 "$D"/segments_*.csv "$D"/people.json
```

- [单元测试](../../tools/labeling/win/test_packages.py)通过 14 项。Node 语法检查通过。[模拟页面操作](../../tools/labeling/win/smoke.js)覆盖整拍循环、T 校时及恢复、发球切换、反手、数字键、备注、跨场、补标、删除与导出。
- [包核验](../../tools/labeling/win/verify_dist.py)逐项对照 `docs/labeling/segments_<场次>.csv` 和 `prelim_<场次>.csv`。47 拍预填发球。ZIP 内 15 个文件与目录副本的 SHA-256 一致，6 份视频与源片一致。OpenCV 在每份视频首末击球段的触球时间共解码 12 帧。构建前后分段相关 CSV 与分工文件的哈希一致。
- 每包模拟校正首拍并补标一拍。合并后读回 234 条分段、3 条补标，共 237 条，逐条核对校后时间、动作与标记，22 条“其他”的备注完整往返。模拟结果只验证程序逻辑。

## 已写未验证（unverified）

**not tested on Windows**。需负责人在目标机解压，用 Edge 或 Chrome 检查循环播放、拖动与 T 校时、中文输入、重开恢复和 CSV 下载。原始[视觉分段](segments.md)的触球帧和完整性仍待人工核对。

真实回收命令未运行。将每人最新版 CSV 按表中名称放入独立回收目录后执行以下命令，默认写入 `docs/labeling/labels_all.csv` 和同目录的 `labels_all_summary.txt`。

```sh
"$P" -B "$W/merge_labels.py" docs/labeling/dist/returns
```

## 未做

未分发、回收或合并真实人工标注。未运行 Android 构建（not compiled）。无需新增依赖或权限，没有受限未改的目标文件。发布目录由 Git 忽略，ZIP 保存在本地工作区。
