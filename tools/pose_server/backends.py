"""Pose backends for the Mac pose server.

Interface: a backend object has
    name: str, points: int (17 or 133)
    warmup() -> None
    infer(jpeg: bytes, rotation: int, t_nanos: int) -> PoseResult
and raises BadImage (a ValueError) when the JPEG cannot be decoded.
Only stdlib is imported at module level; cv2/numpy/rtmlib are imported lazily.
"""
import math
import struct
import sys
import threading
import time

KEYS17 = [
    "nose", "left_eye", "right_eye", "left_ear", "right_ear",
    "left_shoulder", "right_shoulder", "left_elbow", "right_elbow",
    "left_wrist", "right_wrist", "left_hip", "right_hip",
    "left_knee", "right_knee", "left_ankle", "right_ankle",
]

# COCO-WholeBody order: 0-16 body, 17-22 feet, 23-90 face (68), 91-111 left hand, 112-132 right hand.
# Foot order inside 17-22: left big toe, left small toe, left heel, right big toe, right small toe, right heel.
EXTRA_NAMES = (
    [f"left_foot_{i}" for i in range(3)] + [f"right_foot_{i}" for i in range(3)]
    + [f"face_{i}" for i in range(68)]
    + [f"left_hand_{i}" for i in range(21)] + [f"right_hand_{i}" for i in range(21)]
)  # index j here corresponds to wholebody keypoint 17 + j
assert len(EXTRA_NAMES) == 133 - 17

MODELS = {
    # name: (class, mode, points)
    "body-performance": ("Body", "performance", 17),
    "body-balanced": ("Body", "balanced", 17),
    "wholebody-performance": ("Wholebody", "performance", 133),
    "wholebody-balanced": ("Wholebody", "balanced", 133),
}


class BadImage(ValueError):
    pass


class PoseResult:
    def __init__(self, w, h, landmarks, extra=None, ms=0.0):
        self.w, self.h, self.landmarks, self.extra, self.ms = w, h, landmarks, extra or {}, ms


def jpeg_size(data):
    """(width, height) from the JPEG SOF marker using only stdlib, or None."""
    if len(data) < 4 or data[0] != 0xFF or data[1] != 0xD8:
        return None
    i = 2
    n = len(data)
    while i + 9 < n:
        if data[i] != 0xFF:
            i += 1
            continue
        marker = data[i + 1]
        if marker == 0xFF:
            i += 1
            continue
        if marker in (0xD8, 0x01) or 0xD0 <= marker <= 0xD7:
            i += 2
            continue
        seglen = struct.unpack(">H", data[i + 2:i + 4])[0]
        if marker in (0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF):
            h, w = struct.unpack(">HH", data[i + 5:i + 9])
            return (w, h) if w > 0 and h > 0 else None
        i += 2 + seglen
    return None


def upright_size(w, h, rotation):
    return (h, w) if rotation in (90, 270) else (w, h)


class MockBackend:
    """No model. Fixed standing skeleton with a small deterministic sway driven by t_nanos."""
    name = "mock"
    points = 17

    # (x, y) in 0..1 of an upright portrait frame, person standing facing the camera.
    BASE = {
        "nose": (0.50, 0.20), "left_eye": (0.52, 0.19), "right_eye": (0.48, 0.19),
        "left_ear": (0.54, 0.20), "right_ear": (0.46, 0.20),
        "left_shoulder": (0.58, 0.30), "right_shoulder": (0.42, 0.30),
        "left_elbow": (0.62, 0.42), "right_elbow": (0.38, 0.42),
        "left_wrist": (0.62, 0.54), "right_wrist": (0.38, 0.54),
        "left_hip": (0.55, 0.55), "right_hip": (0.45, 0.55),
        "left_knee": (0.56, 0.72), "right_knee": (0.44, 0.72),
        "left_ankle": (0.56, 0.90), "right_ankle": (0.44, 0.90),
    }

    def warmup(self):
        pass

    def infer(self, jpeg, rotation, t_nanos):
        size = jpeg_size(jpeg) or (640, 480)
        w, h = upright_size(size[0], size[1], rotation)
        phase = (t_nanos / 1e9) * 2 * math.pi * 0.5  # 0.5 Hz sway
        dx = 0.01 * math.sin(phase)
        dy = 0.005 * math.sin(2 * phase)
        lm = {}
        for k, (x, y) in self.BASE.items():
            lm[k] = [round(x + dx, 5), round(y + dy, 5), 0.9]
        return PoseResult(w, h, lm, {}, 1.0)


class RtmlibBackend:
    """rtmlib (pip name rtmlib) with onnxruntime. Imports lazily so the mock works without them.

    The YOLOX detector costs ~250 ms on CPU, the pose model ~22 ms. The detector runs asynchronously
    in one background thread (first frame, lost track, optionally every `det_every` frames); requests
    never wait for it. Each request uses the latest box (detector result or previous keypoints); with
    no box it returns no landmarks immediately.
    """

    # tracking thresholds (all tunables here, not in the app's Config.kt)
    TRACK_CONF = 0.3        # a body point counts as visible above this
    TRACK_MIN_POINTS = 8    # fewer visible points of 17 -> tracking lost
    TRACK_MIN_MEAN = 0.4    # mean visible-point conf below this -> lost
    PAD_X, PAD_TOP, PAD_BOTTOM = 0.30, 0.30, 0.20  # box padding as a fraction of box size
    MIN_DET_GAP_S = 0.1     # leave the CPU to the pose model between detector runs
    MAX_GAP_S = 2.0         # longer pause between frames -> redetect

    def __init__(self, model="body-balanced", device="cpu", det_every=0):
        if model not in MODELS:
            raise ValueError("unknown model %r, choose from %s" % (model, sorted(MODELS)))
        cls_name, mode, self.points = MODELS[model]
        self.name = model
        self.det_every = max(0, int(det_every))  # 0 = detector only when there is no box
        import cv2  # noqa
        import numpy as np  # noqa
        import rtmlib
        self.cv2, self.np = cv2, np
        cls = getattr(rtmlib, cls_name)
        # NOTE: only 'cpu' is confirmed to work here ('mps'/'coreml' raised an error in rtmlib on this Mac).
        self.model = cls(mode=mode, backend="onnxruntime", device=device)
        self.det = self.model.det_model
        self.pose = self.model.pose_model
        self._lock = threading.Lock()   # guards _box, _det_busy, _since_det, _last_t, _det_started
        self._box = None
        self._det_busy = False
        self._since_det = 0
        self._det_started = 0.0
        self._last_t = None
        self.det_runs = 0

    def reset(self):
        with self._lock:
            self._box = None

    def warmup(self):
        img = self.np.zeros((480, 640, 3), dtype=self.np.uint8)
        self.det(img)
        self.pose(img, bboxes=[[0, 0, 640, 480]])
        self.reset()

    def _detect_worker(self, img):
        """Background thread: run the slow detector, adopt the largest person box if we have none."""
        np = self.np
        try:
            bboxes = np.asarray(self.det(img))
            best = None
            if bboxes.size:
                bboxes = bboxes.reshape(-1, 4)
                area = (bboxes[:, 2] - bboxes[:, 0]) * (bboxes[:, 3] - bboxes[:, 1])
                best = [float(v) for v in bboxes[int(np.argmax(area))]]
            with self._lock:
                self.det_runs += 1
                if best is not None and self._box is None:
                    self._box = best
        except Exception as e:  # keep the server alive
            print("detector error: %r" % (e,), file=sys.stderr)
        finally:
            with self._lock:
                self._det_busy = False

    def _decode(self, jpeg, rotation):
        cv2, np = self.cv2, self.np
        arr = np.frombuffer(jpeg, dtype=np.uint8)
        img = cv2.imdecode(arr, cv2.IMREAD_COLOR) if arr.size else None
        if img is None:
            raise BadImage("cannot decode JPEG")
        return rotate_upright(cv2, img, rotation)

    def _box_from(self, k, s, w, h):
        """Padded box from visible body keypoints, or None if tracking is lost."""
        np = self.np
        vis = s[:17] > self.TRACK_CONF
        if int(vis.sum()) < self.TRACK_MIN_POINTS or float(s[:17][vis].mean()) < self.TRACK_MIN_MEAN:
            return None
        p = k[:17][vis]
        x1, y1 = p.min(axis=0)
        x2, y2 = p.max(axis=0)
        bw, bh = max(x2 - x1, 1.0), max(y2 - y1, 1.0)
        x1 -= bw * self.PAD_X; x2 += bw * self.PAD_X
        y1 -= bh * self.PAD_TOP; y2 += bh * self.PAD_BOTTOM
        return [float(max(x1, 0)), float(max(y1, 0)), float(min(x2, w)), float(min(y2, h))]

    def infer_image(self, img, t_nanos=None):
        """img: upright BGR ndarray. Never waits for the detector. ms = this call's time."""
        np = self.np
        h, w = img.shape[:2]
        t0 = time.perf_counter()
        start_det = False
        with self._lock:
            if t_nanos is not None:
                if self._last_t is not None and abs(t_nanos - self._last_t) > self.MAX_GAP_S * 1e9:
                    self._box = None
                self._last_t = t_nanos
            self._since_det += 1
            box = self._box
            wanted = box is None or (self.det_every > 0 and self._since_det >= self.det_every)
            if (wanted and not self._det_busy
                    and time.monotonic() - self._det_started >= self.MIN_DET_GAP_S):
                self._det_busy = True
                self._since_det = 0
                self._det_started = time.monotonic()
                start_det = True
        if start_det:
            threading.Thread(target=self._detect_worker, args=(img,), daemon=True).start()
        if box is None:
            return PoseResult(w, h, {}, {}, (time.perf_counter() - t0) * 1000.0)
        kpts, scores = self.pose(img, bboxes=[box])
        kpts = np.asarray(kpts)
        scores = np.asarray(scores)
        if kpts.ndim != 3 or kpts.shape[0] == 0:
            with self._lock:
                self._box = None
            return PoseResult(w, h, {}, {}, (time.perf_counter() - t0) * 1000.0)
        k, s = kpts[0], scores[0]
        nb = self._box_from(k, s, w, h)  # None -> lost; the detector will be started on the next frame
        with self._lock:
            self._box = nb
        ms = (time.perf_counter() - t0) * 1000.0

        def pt(i):
            x = min(max(float(k[i][0]) / w, 0.0), 1.0)
            y = min(max(float(k[i][1]) / h, 0.0), 1.0)
            c = min(max(float(s[i]), 0.0), 1.0)
            return [round(x, 5), round(y, 5), round(c, 4)]

        lm = {name: pt(i) for i, name in enumerate(KEYS17)}
        extra = {}
        if k.shape[0] >= 133:
            for j, name in enumerate(EXTRA_NAMES):
                extra[name] = pt(17 + j)
        return PoseResult(w, h, lm, extra, ms)

    def infer(self, jpeg, rotation, t_nanos):
        t0 = time.perf_counter()
        img = self._decode(jpeg, rotation)
        res = self.infer_image(img, t_nanos)
        res.ms = (time.perf_counter() - t0) * 1000.0  # include JPEG decode
        return res


def rotate_upright(cv2, img, rotation):
    """Rotate clockwise by `rotation` degrees (0/90/180/270)."""
    if rotation == 90:
        return cv2.rotate(img, cv2.ROTATE_90_CLOCKWISE)
    if rotation == 180:
        return cv2.rotate(img, cv2.ROTATE_180)
    if rotation == 270:
        return cv2.rotate(img, cv2.ROTATE_90_COUNTERCLOCKWISE)
    return img


def make_backend(kind, model, device, det_every=0):
    if kind == "mock":
        return MockBackend()
    if kind == "rtmlib":
        return RtmlibBackend(model, device, det_every)
    raise ValueError("unknown backend %r" % kind)
