# Remote pose protocol (phone -> Mac), decided 2026-12-18

Purpose: run a bigger pose model on the Mac and return keypoints to the phone. Transport is USB: the phone talks to `127.0.0.1:8765`, and the Mac runs `adb reverse tcp:8765 tcp:8765`. LAN IP also possible (configurable host).

## HTTP endpoints (plain HTTP, keep-alive, no TLS)
- `GET /health` -> 200 JSON `{"ok":true,"model":"<name>","points":<17|133>,"warm":true}`. Phone polls it about every 2 s to decide whether to use the Mac.
- `POST /pose` : body = one JPEG (the camera frame, NOT rotated, as delivered by the sensor, e.g. 640x480). Headers: `X-Rotation: <0|90|180|270>` clockwise degrees the frame must be rotated to be upright; `X-T-Nanos: <long>` echoed back unchanged.
  Response 200 JSON:
  `{"t":<X-T-Nanos echoed>,"ms":<server inference ms>,"w":<upright width px>,"h":<upright height px>,"landmarks":{"nose":[x,y,c],"left_eye":[x,y,c],...},"extra":{"left_hand_0":[x,y,c],...}}`
  - x,y are normalised 0..1 in the UPRIGHT image (after applying X-Rotation), y down. c = confidence 0..1.
  - `landmarks` uses exactly these 17 keys: nose,left_eye,right_eye,left_ear,right_ear,left_shoulder,right_shoulder,left_elbow,right_elbow,left_wrist,right_wrist,left_hip,right_hip,left_knee,right_knee,left_ankle,right_ankle. Person with highest score only. No person -> `"landmarks":{}`.
  - `extra` (optional, whole-body model only): hand/face/foot points named `left_hand_0..20`, `right_hand_0..20`, `face_0..67`, `left_foot_*`... same [x,y,c] format. May be empty or absent.
  - Errors: 400 bad JPEG -> `{"error":"..."}`; never crash the server on bad input.
- Latency target: under 60 ms total per frame on an Apple M5 for the default model.
