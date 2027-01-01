"""Unit tests for offline metrics. Fixtures never contribute to WP calibration."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from wp_motion_metrics import banks, corroborated


class MotionEvidenceTest(unittest.TestCase):
    def test_window_cannot_cross_missing_samples_or_contact(self):
        path = [[0, .21, .45], [72, .12, .45], [133, .035, .45],
                [137, .04, .45], [273, .15, .45]]
        self.assertEqual([(133, 0)], banks(path, {}))
        self.assertEqual([], banks(path, {133: (.09, .45)}))
        path[-1][0] += 100
        self.assertEqual([], banks(path, {}))

    def test_second_detector_cannot_promote_a_rejected_shot_or_supply_an_endpoint(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'motion').mkdir()
            path = [[i*80, .2+i*.01, .45] for i in range(10)]
            rows = [dict(index=i, path=path, exclude=['NO_METER'] if i == 2 else []) for i in range(3)]
            for name in ('fit', 'test'):
                (root / (name+'.json')).write_text(json.dumps(dict(shots=rows)))
                with (root / 'motion' / (name+'-local.csv')).open('w') as output:
                    for n in range(3):
                        for t, x, y in path:
                            if n == 1 and t == path[-1][0]:
                                continue
                            # A large discrepancy must leave a gap, never the old value.
                            measured = x + (.05 if t == 160 else .002)
                            output.write(f'{n},{t},100,1,0,0,{measured},{y}\n')
            corroborated(root, root / 'second')
            scored = json.loads((root / 'second' / 'test.json').read_text())['shots']
            self.assertEqual(9, len(scored[0]['path']))
            self.assertAlmostEqual(.202, scored[0]['path'][0][1])
            self.assertNotIn(160, [row[0] for row in scored[0]['path']])
            self.assertIn('NO_CROSS_CHECK', scored[1]['exclude'])
            self.assertEqual(['NO_METER'], scored[2]['exclude'])
