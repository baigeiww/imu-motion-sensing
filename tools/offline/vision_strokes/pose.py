"""Interpolate foreground boxes, infer COCO-17 separately for each player and frame."""
from concurrent.futures import ThreadPoolExecutor
import sys
import time

import cv2
import numpy as np
import onnxruntime as ort

from regions import ROI, SIDES, START, STRIDE, WORK, model, video


def track(data, roi, side):
    anchors, rows = data['anchors'], data['rows']
    chosen = []
    for i in anchors:
        people = []
        for _, x, y, r, b, blue, green, red in rows[rows[:, 0] == i]:
            h, w = b-y, r-x
            if not roi[0] <= (x+r)/2 < roi[2]:
                continue
            if side == 'left':
                if h < 265 or b < 335 or (h < 345 and (green > 105 or red-blue > 43)):
                    continue
            elif h < 145 or b < 258 or (h > 450 and blue < 78):
                continue
            people.append((h+0.35*b+0.2*w, (x, y, r, b)))
        if people:
            chosen.append((i, *max(people)[1]))
    known = np.array(chosen).T
    idx = np.arange(len(data['times']))
    boxes = np.stack([np.interp(idx, known[0], col) for col in known[1:]], axis=1)
    # Bridge isolated misses. Still run pose on longer gaps, but flag unusable frames.
    supported = np.min(np.abs(idx[:, None]-known[0]), axis=1) <= STRIDE
    print(side, len(chosen), '/', len(anchors), 'anchors, unsupported frames', (~supported).sum())
    return boxes, supported


def run(s, pose, pool):
    tic = time.monotonic()
    cap = video(s)
    with np.load(WORK/f'boxes_{s}.npz') as data:
        times = data['times']
        tracks = [track(data, roi, side) for side, roi in zip(SIDES, ROI[s])]
    first = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))-len(times)
    for _ in range(first):
        assert cap.grab()

    def infer(frame, i, p):
        x, y, r, b = ROI[s][p]
        offset = np.array([x, y])
        box = tracks[p][0][i].reshape(2, 2)-offset
        box = np.clip(box, 0, [r-x, b-y])
        points, scores = pose(frame[y:b, x:r], [box.flatten()])
        return points[0]+offset, scores[0]

    kp = np.empty((2, len(times), 17, 2), np.float32)
    sc = np.empty(kp.shape[:-1], np.float32)
    jobs = []
    for i, t in enumerate(times):
        ok, frame = cap.read()
        assert ok and abs(cap.get(cv2.CAP_PROP_POS_MSEC)/1000-t) < 1e-6
        for p in range(2):
            jobs.append((p, i, pool.submit(infer, frame, i, p)))
        if len(jobs) >= 64 or i == len(times)-1:
            for p, j, job in jobs:
                kp[p, j], sc[p, j] = job.result()
            jobs.clear()
            if (i+1) % 320 == 0:
                print(s, i+1, '/', len(times), round(time.monotonic()-tic, 2), flush=True)
    assert not cap.grab()
    elapsed = time.monotonic()-tic
    for p, side in enumerate(SIDES):
        boxes, supported = tracks[p]
        with (WORK/f'pose_{s}_{side}.npz').open('xb') as f:
            np.savez_compressed(f, keypoints=kp[p], scores=sc[p], t_video_s=times,
                                frame_idx=np.arange(first, first+len(times)), roi=ROI[s][p],
                                boxes=boxes, supported=supported, session_seconds=elapsed)
    print(s, 'done', elapsed, flush=True)


if __name__ == '__main__':
    cv2.setNumThreads(1)
    pose = model('pose')
    # One shared session. Parallelise over independent frames, not within a frame.
    options = ort.SessionOptions()
    options.intra_op_num_threads = 1
    pose.session = ort.InferenceSession(pose.onnx_model, sess_options=options,
                                        providers=['CPUExecutionProvider'])
    with ThreadPoolExecutor(6) as pool:
        for session in sys.argv[1:] or START:
            run(session, pose, pool)
