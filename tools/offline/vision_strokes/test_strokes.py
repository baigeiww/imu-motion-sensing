import unittest

import numpy as np

from strokes import analyse, peaks, speed


class TestStrokes(unittest.TestCase):
    def test_gap_uses_time_and_keeps_strongest(self):
        # In these MP4s, fifteen frames are slightly shorter than half a second.
        t = np.arange(50)/30.02
        v = np.zeros_like(t)
        v[[1, 16, 32, 40]] = [4., 5., 3., 1.]
        self.assertEqual(peaks(t, v, np.ones_like(t, bool), 2.), [16, 32])
        self.assertEqual(peaks(np.arange(50)/30, v, np.ones_like(t, bool), 2.), [1, 16, 32])

    def test_speed_units_and_gaps(self):
        t = np.arange(60)/30.
        points = np.stack([t*30, t*40], axis=1)
        valid = np.ones(60, bool)
        valid[11:13] = valid[30:33] = False
        points[~valid] = 5000
        v = speed(points, valid, t, 10.)
        np.testing.assert_allclose(v[5:20], 5.)
        self.assertTrue(np.isnan(v[27:36]).all())

    def test_weak_frame_cannot_be_peak(self):
        v = np.array([1., 3., 2., 0., 1.])
        self.assertEqual(peaks(np.arange(5), v, np.array([1, 0, 1, 1, 1], bool), 1.), [])

    def test_wrist_choice_and_scale(self):
        t = np.arange(240)/30.
        xy = np.full((len(t), 17, 2), 100.)
        xy[:, 5, 0] += 20.
        xy[:, 9, 0] += 10*np.sin(t*4)
        xy[:, 10, 0] += 30*np.sin(t*4)
        data = dict(keypoints=xy, scores=np.ones(xy.shape[:2]), t_video_s=t,
                    roi=[0, 0, 500, 500], supported=np.ones(len(t), bool))
        a, loc, va = analyse(data)
        self.assertEqual(a['wrist'], 'right')
        self.assertTrue(loc)
        xy *= 2
        xy[:, [9, 10]] = xy[:, [10, 9]]
        b, other, vb = analyse(data)
        self.assertEqual(b['wrist'], 'left')
        self.assertEqual(loc, other)
        np.testing.assert_allclose(va, vb, equal_nan=True)


    def test_camera_motion_and_table_side(self):
        t = np.arange(240)/30.
        xy = np.full((len(t), 17, 2), 800.)
        xy[:, 5, 0] += 30.
        xy[:, 9, 1] += 40*np.sin(4*t)
        xy[:, 10, 0] -= 40
        xy[:, 10, 1] += 20*np.sin(4*t)
        data = dict(keypoints=xy, scores=np.ones(xy.shape[:2]), t_video_s=t,
                    roi=[600, 0, 1024, 1000], supported=np.ones(len(t), bool))
        a, loc, va = analyse(data)
        self.assertEqual(a['wrist'], 'right')
        self.assertTrue(a['use_reach'])
        self.assertTrue(loc)
        xy += (50*np.cos(7*t))[:, None, None]
        _, other, vb = analyse(data)
        self.assertEqual(loc, other)
        np.testing.assert_allclose(va, vb, equal_nan=True)
        xy[:, [5, 6]] = xy[:, [6, 5]]
        self.assertEqual(analyse(data)[1], [])


if __name__ == '__main__':
    unittest.main()
