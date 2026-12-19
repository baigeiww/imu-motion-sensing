#!/usr/bin/env python3
"""Mac-side pose server. Protocol: docs/remote-pose-protocol.md (fixed)."""
import argparse
import json
import socket
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import backends

MAX_BODY = 16 * 1024 * 1024


class PoseServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self, addr, backend):
        super().__init__(addr, Handler)
        self.backend = backend
        self.lock = threading.Lock()  # one inference at a time (onnxruntime sessions are shared)
        self.warm = False


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"  # keep-alive; every reply carries Content-Length
    server_version = "PoseServer/1"

    def log_message(self, fmt, *args):  # quiet; errors are printed explicitly
        pass

    def setup(self):
        super().setup()
        try:
            self.connection.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        except OSError:
            pass

    def _send(self, code, obj, close=False):
        data = json.dumps(obj, separators=(",", ":")).encode()
        try:
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            if close:
                self.send_header("Connection", "close")
                self.close_connection = True
            self.end_headers()
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            self.close_connection = True

    def do_GET(self):
        if self.path.split("?")[0] == "/health":
            b = self.server.backend
            self._send(200, {"ok": True, "model": b.name, "points": b.points, "warm": self.server.warm})
        else:
            self._send(404, {"error": "not found"})

    def do_POST(self):
        if self.path.split("?")[0] != "/pose":
            self._send(404, {"error": "not found"}, close=True)
            return
        try:
            n = int(self.headers.get("Content-Length", ""))
        except ValueError:
            self._send(400, {"error": "missing or bad Content-Length"}, close=True)
            return
        if n <= 0:
            self._send(400, {"error": "empty body"})
            return
        if n > MAX_BODY:
            self._send(400, {"error": "body too large"}, close=True)
            return
        try:
            body = self.rfile.read(n)
        except (ConnectionError, OSError):
            self.close_connection = True
            return
        if len(body) != n:
            self.close_connection = True
            return
        try:
            rot = int(self.headers.get("X-Rotation", "0"))
            if rot not in (0, 90, 180, 270):
                raise ValueError
        except ValueError:
            self._send(400, {"error": "X-Rotation must be 0, 90, 180 or 270"})
            return
        t_hdr = self.headers.get("X-T-Nanos", "0")
        try:
            t = int(t_hdr)
        except ValueError:
            self._send(400, {"error": "X-T-Nanos must be an integer"})
            return
        try:
            with self.server.lock:
                t0 = time.perf_counter()
                res = self.server.backend.infer(body, rot, t)
                total_ms = (time.perf_counter() - t0) * 1000.0
        except backends.BadImage as e:
            self._send(400, {"error": str(e)})
            return
        except Exception as e:  # never crash on bad input or model errors
            print("inference error: %r" % (e,), file=sys.stderr)
            self._send(500, {"error": "inference failed: %s" % (e,)})
            return
        out = {"t": t, "ms": round(res.ms or total_ms, 1), "w": res.w, "h": res.h,
               "landmarks": res.landmarks}
        if res.extra:
            out["extra"] = res.extra
        self._send(200, out)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--backend", choices=["mock", "rtmlib"], default="mock")
    ap.add_argument("--model", default="body-balanced", choices=sorted(backends.MODELS))
    ap.add_argument("--device", default="cpu", help="rtmlib device; only cpu confirmed working on this Mac")
    ap.add_argument("--det-every", type=int, default=0, help="rtmlib: also start a background detector run every N frames (0 = only when no box)")
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--host", default="127.0.0.1")
    a = ap.parse_args(argv)
    be = backends.make_backend(a.backend, a.model, a.device, a.det_every)
    srv = PoseServer((a.host, a.port), be)
    print("listening on %s:%d backend=%s model=%s" % (a.host, srv.server_address[1], a.backend, be.name), flush=True)
    print("warming up ...", flush=True)
    be.warmup()
    srv.warm = True
    print("ready", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        print("\nbye")
    finally:
        srv.server_close()


if __name__ == "__main__":
    main()
