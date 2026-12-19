import http.client
import json
import threading
import unittest

import backends
import server

# Minimal valid 1x1 JPEG (baseline); the mock does not decode it, only reads the SOF size.
TINY_JPEG = bytes.fromhex(
    "ffd8ffe000104a46494600010100000100010000ffdb004300080606070605080707070909080a0c140d0c0b0b0c1912130f141d1a1f1e1d1a1c1c20242e2720222c231c1c2837292c30313434341f27393d38323c2e333432"
    "ffc0000b080001000101011100ffc4001f0000010501010101010100000000000000000102030405060708090a0bffda0008010100003f00d2cf20ffd9")
LM = ["nose", "left_eye", "right_eye", "left_ear", "right_ear", "left_shoulder", "right_shoulder", "left_elbow",
      "right_elbow", "left_wrist", "right_wrist", "left_hip", "right_hip", "left_knee", "right_knee",
      "left_ankle", "right_ankle"]


class ProtocolTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.srv = server.PoseServer(("127.0.0.1", 0), backends.MockBackend())
        cls.srv.warm = True
        cls.port = cls.srv.server_address[1]
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()
        cls.conn = http.client.HTTPConnection("127.0.0.1", cls.port, timeout=5)  # one keep-alive connection

    @classmethod
    def tearDownClass(cls):
        cls.conn.close()
        cls.srv.shutdown()
        cls.srv.server_close()

    def post(self, body, rot="0", t="123456789012"):
        self.conn.request("POST", "/pose", body=body, headers={"X-Rotation": rot, "X-T-Nanos": t})
        r = self.conn.getresponse()
        return r.status, json.loads(r.read())

    def test_health(self):
        self.conn.request("GET", "/health")
        r = self.conn.getresponse()
        d = json.loads(r.read())
        self.assertEqual(r.status, 200)
        self.assertEqual(d, {"ok": True, "model": "mock", "points": 17, "warm": True})

    def test_pose_schema_and_echo(self):
        st, d = self.post(TINY_JPEG, "90", "987654321098")
        self.assertEqual(st, 200)
        self.assertEqual(d["t"], 987654321098)
        self.assertIsInstance(d["ms"], (int, float))
        self.assertEqual(sorted(d["landmarks"]), sorted(LM))
        for v in d["landmarks"].values():
            self.assertEqual(len(v), 3)
            self.assertTrue(all(0.0 <= c <= 1.0 for c in v))
        self.assertTrue(d["w"] > 0 and d["h"] > 0)

    def test_rotation_swaps_size(self):
        _, a = self.post(TINY_JPEG, "0")
        _, b = self.post(TINY_JPEG, "90")
        self.assertEqual((a["w"], a["h"]), (b["h"], b["w"]))

    def test_arbitrary_bytes_ok_for_mock(self):
        st, d = self.post(b"not a jpeg")
        self.assertEqual(st, 200)
        self.assertIn("landmarks", d)

    def test_empty_body_400(self):
        st, d = self.post(b"")
        self.assertEqual(st, 400)
        self.assertIn("error", d)

    def test_bad_rotation_400_and_connection_survives(self):
        st, _ = self.post(TINY_JPEG, rot="45")
        self.assertEqual(st, 400)
        st, _ = self.post(TINY_JPEG, rot="0")
        self.assertEqual(st, 200)

    def test_unknown_path_404(self):
        self.conn.request("GET", "/nope")
        r = self.conn.getresponse()
        r.read()
        self.assertEqual(r.status, 404)

    def test_jpeg_size_parser(self):
        self.assertEqual(backends.jpeg_size(TINY_JPEG), (1, 1))
        self.assertIsNone(backends.jpeg_size(b"xx"))


if __name__ == "__main__":
    unittest.main()
