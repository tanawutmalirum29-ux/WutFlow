"""Metric and partition invariants only. No gameplay measurements here."""
import json
from pathlib import Path
import tempfile
import unittest

from review_pool import pixels, score, select


class ReviewTest(unittest.TestCase):
    def test_duplicate_footage_cannot_cross_the_split(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            a, b = 'a'*32, 'b'*32
            (folder/'split.json').write_text(json.dumps(dict(development=[a], test=[b])))
            for key in (a, b):
                (folder/(key+'.receipt')).write_text(json.dumps(dict(id=key, sha256='0'*64)))
            with self.assertRaisesRegex(ValueError, 'repeated video'):
                select(folder, 'test')
            path = folder/(b+'.receipt')
            path.write_text(json.dumps(dict(id=b, sha256='1'*64)))
            self.assertEqual([path], select(folder, 'test'))

    def test_one_to_one_centers_and_no_links_across_gaps(self):
        frame = dict(table=[.1, .1, .9, .9], balls=[[0, .5, .5], [-1, .5, .5]])
        rows = [[0, frame], [23, frame], [40, None], [80, frame]]
        labels = {t: [[0, 100, 50], [2, 150, 50]] for t in ('0', '23', '80')}
        result = score(pixels(rows, [200, 100]), labels)
        self.assertEqual(3, result['matched'])
        self.assertEqual(6, result['detected'])
        self.assertEqual(2, result['links'])
        self.assertEqual(1, result['correct_links'])
        self.assertEqual(0, result['center_mean_px'])
        with self.assertRaisesRegex(ValueError, 'timestamp'):
            score(rows, {'9': []})
