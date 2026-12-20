"""Offline person detections at sparse frames, using cached balanced weights only."""
import time
from pathlib import Path

import cv2
import numpy as np
from rtmlib import Body, RTMPose, YOLOX

WORK = Path('docs/labeling/work_vis')
START = {'20261219_183238': 9., '20261219_184821': 12.5, '20261219_185121': 11.5}
SIDES = ('left', 'right')
# Full-frame xyxy, right and bottom exclusive. Allow for camera pan and reach.
ROI = {
    '20261219_183238': ((0, 0, 432, 768), (602, 0, 1024, 768)),
    '20261219_184821': ((0, 0, 440, 768), (610, 0, 1024, 768)),
    '20261219_185121': ((0, 0, 448, 768), (602, 0, 1024, 768)),
}
STRIDE = 15


def model(kind):
    mode = Body.MODE['balanced']
    file = Path.home()/'.cache/rtmlib/hub/checkpoints'/Path(mode[kind]).with_suffix('.onnx').name
    if not file.is_file():
        raise FileNotFoundError(file)
    cls = YOLOX if kind == 'det' else RTMPose
    return cls(str(file), model_input_size=mode[kind+'_input_size'], backend='onnxruntime')


def video(s):
    cap = cv2.VideoCapture(f'测量数据/{s}/video.mp4', cv2.CAP_FFMPEG)
    assert cap.isOpened() and (cap.get(3), cap.get(4)) == (1024, 768)
    return cap


def detect(s, detector):
    start = time.monotonic()
    cap = video(s)
    times, rows, anchors = [], [], []
    while cap.grab():
        t = cap.get(cv2.CAP_PROP_POS_MSEC)/1000
        if t < START[s]:
            continue
        i = len(times)
        times.append(t)
        if i % STRIDE:
            continue
        ok, frame = cap.retrieve()
        assert ok
        anchors.append(i)
        for rect in detector(frame):
            x, y, r, b = np.clip(rect[:4], 0, [1024, 768, 1024, 768]).astype(int)
            if b-y < 100 or r-x < 20:
                continue
            # Upper torso colour, central part of detection.
            patch = frame[y+(b-y)//5:y+2*(b-y)//5, x+(r-x)//3:x+2*(r-x)//3]
            rows.append([i, x, y, r, b, *np.median(patch, axis=(0, 1))])
        if i % 300 == 0:
            print(s, i, round(time.monotonic()-start, 2), flush=True)
    assert cap.get(1) == cap.get(7)
    with (WORK/f'boxes_{s}.npz').open('xb') as f:
        np.savez(f, times=times, anchors=anchors, rows=rows, seconds=time.monotonic()-start)
    print(s, len(times), len(anchors), 'done', time.monotonic()-start, flush=True)


if __name__ == '__main__':
    cv2.setNumThreads(1)
    detector = model('det')
    for session in START:
        detect(session, detector)
