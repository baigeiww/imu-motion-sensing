"""Audit frame-by-frame timestamps against the source, then independently check CSV peaks."""
import csv
import json

import cv2
import numpy as np

from regions import ROI, SIDES, START, WORK, video
from strokes import BACK_MARGIN, CONF, FIELDS, GAP_S, KERNEL, analyse


def audit(s):
    cap = video(s)
    times = []
    while cap.grab():
        times.append(cap.get(cv2.CAP_PROP_POS_MSEC)/1000)
    assert len(times) == cap.get(cv2.CAP_PROP_FRAME_COUNT)
    assert np.min(np.diff(times)) > 0
    first = int(np.searchsorted(times, START[s]))
    t = np.array(times[first:])
    with (WORK/f'vision_detections_{s}.csv').open() as f:
        reader = csv.DictReader(f)
        assert reader.fieldnames == FIELDS
        rows = list(reader)
    assert all(r['session'] == s and r['player'] in SIDES for r in rows)
    assert np.all(np.diff([float(r['t_video_s']) for r in rows]) >= 0)
    with np.load(WORK/f'boxes_{s}.npz') as boxes:
        out = dict(session=s, frames=len(times), first=first, start=t[0], end=t[-1],
                   fps=cap.get(cv2.CAP_PROP_FPS), det_seconds=float(boxes['seconds']),
                   anchors=len(boxes['anchors']), rows=len(rows))
    for side, roi in zip(SIDES, ROI[s]):
        with np.load(WORK/f'pose_{s}_{side}.npz') as data:
            np.testing.assert_array_equal(data['t_video_s'], t)
            np.testing.assert_array_equal(data['frame_idx'], np.arange(first, len(times)))
            np.testing.assert_array_equal(data['roi'], roi)
            for name, shape in [('keypoints', (len(t), 17, 2)), ('scores', (len(t), 17))]:
                assert data[name].shape == shape and np.isfinite(data[name]).all()
            stats, loc, v = analyse(data)
            selected = [r for r in rows if r['player'] == side]
            pts = np.array([float(r['t_video_s']) for r in selected])
            assert len(pts) == stats['count'] and np.all(np.diff(pts) >= GAP_S)
            np.testing.assert_allclose(pts, t[loc], rtol=0, atol=5.1e-7)
            np.testing.assert_allclose([float(r['score']) for r in selected], v[loc],
                                       rtol=0, atol=5.1e-7)
            assert all(r['wrist'] == stats['wrist'] for r in selected)
            j = SIDES.index(stats['wrist'])+9
            poor = (data['scores'][:, [5, 6, j]] < CONF).any(axis=1)
            assert int(poor.sum()) == stats['low']
            # Cross-check the exported score from the raw coordinate window,
            # using interpolation on timestamps instead of the detector's speed routine.
            xy = data['keypoints']
            parts = xy[:, [5, 6, j]]
            in_roi = ((parts >= roi[:2]) & (parts < roi[2:])).all(axis=(1, 2))
            valid = data['supported'] & ~poor & in_roi
            pos = xy[:, j]-xy[:, 5:7].mean(axis=1)
            filled = np.stack([np.interp(t, t[valid], axis[valid]) for axis in pos.T], axis=1)
            for i, row in zip(loc, selected):
                assert valid[i]
                assert xy[i, 6, 0]-xy[i, 5, 0] <= BACK_MARGIN*stats['width']
                delta = filled[i-1:i+4]-filled[i-3:i+2]
                dt = t[i-1:i+4]-t[i-3:i+2]
                expected = KERNEL @ (np.hypot(*delta.T)/dt)/stats['width']
                assert abs(expected-float(row['score'])) < 5.1e-7
                assert v[i] > v[i-1] and v[i] >= max(v[i+1], stats['threshold'])
            stats.update(roi=roi, min_gap=float(np.min(np.diff(pts))) if len(pts)>1 else None)
            out[side] = stats
            out['pose_seconds'] = float(data['session_seconds'])
    return out


if __name__ == '__main__':
    results = [audit(s) for s in START]
    print(json.dumps(results, ensure_ascii=False, indent=2, allow_nan=False))
