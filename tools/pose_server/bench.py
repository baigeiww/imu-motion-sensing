"""Measure per-frame ms of the rtmlib backend on one image: python bench.py IMAGE [model] [n]"""
import sys, time
import cv2
import backends
img = cv2.imread(sys.argv[1])
model = sys.argv[2] if len(sys.argv) > 2 else "body-balanced"
n = int(sys.argv[3]) if len(sys.argv) > 3 else 60
ok, buf = cv2.imencode(".jpg", cv2.resize(img, (480, 640)) if False else img)
jpeg = buf.tobytes()
t0 = time.time(); be = backends.RtmlibBackend(model, "cpu", 30); print("load s", round(time.time() - t0, 1))
be.warmup()
tot, det, nodet = [], [], []
for i in range(n):
    t = time.perf_counter(); r = be.infer(jpeg, 0, i * 33_000_000); d = (time.perf_counter() - t) * 1000
    (det if be.last_used_det else nodet).append(d); tot.append(d)
    if i == 0: print("nose", r.landmarks.get("nose"), "extra", len(r.extra), "size", r.w, r.h)
f = lambda a: (round(sum(a) / len(a), 1), round(min(a), 1), round(max(a), 1), len(a)) if a else None
print(model, "all", f(tot), "det frames", f(det), "tracked frames (mean,min,max,n)", f(nodet))
