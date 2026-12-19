"""python bench_async.py IMAGE_WITH_PERSON [model]: static image then a blank image x20, via the backend directly."""
import sys, time, cv2, numpy as np, backends
img = cv2.imread(sys.argv[1]); model = sys.argv[2] if len(sys.argv) > 2 else "body-balanced"
img = cv2.resize(img, (480, 640))
j1 = cv2.imencode(".jpg", img)[1].tobytes()
j0 = cv2.imencode(".jpg", np.full((640, 480, 3), 127, np.uint8))[1].tobytes()
be = backends.RtmlibBackend(model, "cpu", 0); be.warmup()
def run(j, n, label, gap=0.04):
    ms = []; got = []
    for i in range(n):
        t = time.perf_counter(); r = be.infer(j, 0, int(time.time() * 1e9)); ms.append((time.perf_counter() - t) * 1000); got.append(len(r.landmarks))
        time.sleep(gap)
    print(label, "ms:", [round(x) for x in ms], "landmarks:", got, "det_runs", be.det_runs)
run(j1, 25, "person")
be.reset()
run(j0, 20, "blank")
