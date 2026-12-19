# pose-server report (updated after owner install)

## Verified (ran)
- `python3 -m unittest` in tools/pose_server: 8 tests OK (mock backend, HTTP layer). SIGINT exits cleanly (code 0).
- Real backend (venv python 3.9, rtmlib 0.0.15, onnxruntime 1.19.2, cpu) with detector scheduling: detector only on first frame, every `--det-every` (30) frames, on lost track (<8 body points with conf>0.3, or mean conf<0.4), or after a >2 s gap; otherwise the box comes from the previous keypoints (padded 30%/30%/20%) and `RTMPose(...)(img, bboxes=[box])` runs alone.
- Measured with bench.py on docs/shots/s4.png (1224x2700 PNG, JPEG-encoded, decode included), per frame:
  - body-balanced: detector frames 285 ms; tracked frames mean 27.6 ms (25.6-29.5), 60-frame mean 36 ms.
  - body-performance (yolox_x + rtmpose-x 384x288): detector frames about 1000 ms; tracked 154 ms (147-160).
  - wholebody-performance (yolox_x + RTMW-DW-X-L): detector 404 ms; tracked 152 ms (149-155); 116 extra points returned.
- End-to-end over HTTP (real server, body-balanced, 480x640 JPEG, keep-alive): first frame 274 ms, following 11 frames 21-24 ms round trip, server-reported ms 21.8. /health returned warm:true. Garbage bytes gave 400 `cannot decode JPEG`; the server kept running.
- Nose on s4.png is at about (0.455, 0.15) in both balanced and performance, which is plausible for a standing person; no ground truth, so accuracy is not measured.
- Downloaded by rtmlib during my run (owner-approved): rtmpose-x 176 MB zip, plus yolox_x and rtmw-dw-x-l onnx. Cache: ~/.cache/rtmlib/hub/checkpoints.

## Written but unverified
- Tracking behaviour on moving pull-up footage (box drift, lost-track thresholds are guesses; they live as class constants in backends.py RtmlibBackend). Only a static image was tested.
- batch_video.py (not run; uses the same backend, tNanos is video-relative, `--rotate` needed if the video is not upright). It uses det_every default 30 via the constructor.
- COCO-WholeBody index order for extra points (from memory).
- The 133-point extra uses the same tracking scheme; hand keypoints not checked visually.
- Phone side not tested.

## Not done
- device mps/coreml (errors on this Mac; only cpu supported). 60 ms target is met only by body-balanced on tracked frames; every 30th frame (and every lost-track frame) costs about 285 ms, so the phone must tolerate a spike or the client should skip frames.
- performance/wholebody are far over 60 ms (150 ms tracked): use for offline batch only.

## Owner needs
- Nothing further; no new downloads beyond the above.

## Update: asynchronous detector (owner request)
- RtmlibBackend: one background detector thread (at most one at a time, 100 ms minimum gap between starts). Requests never wait. Box = latest detector result (largest person box, adopted only when there is no box) or the previous frame's keypoints; no box -> `{"landmarks":{}}` at once. Lost track clears the box, which starts a detection. `--det-every` default is now 0 (only when no box).
- Verified (ran, real backend, body-balanced, venv python): `python3 -m unittest` 8 OK (mock unaffected). HTTP run on port 8777 with keep-alive, 480x640 JPEG, 30 ms between frames:
  - 20 blank images in a row: every round trip 1 ms (first 4 ms), all `landmarks` empty, detector running in the background (4 runs).
  - person image: first 11 requests answered in 1-2 ms with empty landmarks while the first detection ran (~0.3 s), then 21-24 ms per request with 17 landmarks.
- Same via bench_async.py directly on the backend: tracked 22-24 ms, no-person 0-1 ms.
- Not verified: behaviour with real moving footage; CPU contention (pose runs slower while the detector runs on the same cores) was not seen in this static test; a detector box comes from a frame ~0.3 s old, so for the first frames after (re)detection the box can lag a fast mover (the pose model pads the box, and later boxes come from keypoints).
- Port 8765 server (owner's) was not touched and still runs the OLD code: restart it to pick this up.
