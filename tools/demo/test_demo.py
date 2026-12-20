"""Run with python -B -m unittest discover -s tools/demo -v after build_demo.py."""
import json
import unittest
from unittest.mock import patch

import build_demo as demo


class Matching(unittest.TestCase):
    def test_nearest_first_no_reuse(self):
        # The second reference is closer to the shared peak.
        self.assertEqual(demo.match([1, 1.2], [1.18, 1.45]), {1: 0})
        self.assertEqual(demo.match([1], [1.125, .875]), {0: 0})
        self.assertEqual(demo.match([1, 1], [1, 1]), {0: 0, 1: 1})

    def test_tolerance_and_empty(self):
        self.assertEqual(demo.match([0], [.30]), {0: 0})
        self.assertEqual(demo.match([0], [-.30001]), {})
        self.assertEqual(demo.match([], [0]), {})
        self.assertEqual(demo.match([0], []), {})


class Export(unittest.TestCase):
    def test_shift_norm_and_segment_break(self):
        # After lag correction the samples are at 0, 20, 40 ms.
        rows = [dict(retimedNs=ns, segmentId=segment, gxDps=gx, gyDps=gy, gzDps=0,
                     axG=0, ayG=0, azG=-1)
                for ns, segment, gx, gy in [(1010000000, 0, 3, 4),
                                            (1030000000, 0, 0, 1),
                                            (1050000000, 1, 0, 2)]]
        with patch.object(demo, 'read_csv', return_value=rows):
            curves = demo.curves('fixture', 1000000000, .01)
        self.assertEqual(curves['gyro'], [5, 3, 1, None, 2])
        self.assertEqual(curves['acc'], [1, 1, 1, None, 1])

    def test_built_files_against_sources(self):
        script = (demo.OUT / 'data.js').read_text(encoding='utf-8')
        self.assertTrue(script.startswith('window.REPLAY = '))
        data = json.loads(script.split(' = ', 1)[1].strip().removesuffix(';'))
        self.assertEqual((data['hz'], data['tolerance']), (100, .30))
        html = (demo.OUT / 'index.html').read_text(encoding='utf-8')
        self.assertIn('<script src="data.js">', html)
        source = demo.ROOT / 'docs/labeling'
        rows = demo.read_csv(source / 'labels_all.csv')
        lags = demo.read_json(demo.ROOT / 'dataset_tt_mini/labels/imu_lag_from_contacts.json')['lag_s']
        self.assertEqual(set(data['sessions']), {r['session'] for r in rows})
        for name, session in data['sessions'].items():
            self.assertEqual(session['video'], f'../../测量数据/{name}/video.mp4')
            self.assertTrue((demo.OUT / session['video']).is_file())
            self.assertEqual(set(session['players']), {'left', 'right'})
            for side, p in session['players'].items():
                with self.subTest(session=name, player=side):
                    selected = [r for r in rows if r['session'] == name and
                                r['player'] == side and r['label'] != 'none']
                    self.assertEqual({r['sensor'] for r in selected}, {p['sensor'][1:]})
                    refs = sorted(float(r['contact_t_s']) for r in selected)
                    self.assertEqual(p['human'], refs)
                    lag = lags[name + '_' + p['sensor']]
                    self.assertEqual(p['lag'], lag)
                    self.assertEqual(len(p['gyro']), len(p['acc']))
                    self.assertGreater(len(p['gyro']), max(refs)*100)
                    for key in ('imu', 'vision'):
                        raw = demo.read_csv(source / f'{key}_detections_{name}.csv')
                        times = [float(r['t_video_s']) for r in raw if r['player'] == side]
                        self.assertEqual(len(times), len(p[key]))
                        old = .120 if side == 'left' else .059
                        for t, actual in zip(times, p[key]):
                            expected = t + old - lag if key == 'imu' else t
                            self.assertAlmostEqual(actual, expected, places=9)
                        pairs = demo.match(refs, p[key])
                        n = len(pairs)
                        self.assertEqual(p['scores'][key], dict(matched=n, missed=len(refs)-n,
                                                               extra=len(times)-n))
                        self.assertEqual(p['offsets'][key], [p[key][pairs[i]] - r if i in pairs
                                                           else None for i, r in enumerate(refs)])


if __name__ == '__main__':
    unittest.main()
