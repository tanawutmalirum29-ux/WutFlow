import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import uuid

import train_pool as pool


def trace(record):
    return dict(schema=1, settings=dict(game_id='pool', mode='POOL_REPLAY'),
                events=[dict(t_ms=0, type='pool_replay', plot=None, data=record)],
                recording_offset_ms=0, dropped_events=0)


def check(t):
    raw = json.dumps(t).encode()
    return pool.verify(raw, hashlib.sha256(raw).hexdigest())


def observation():
    frame = dict(balls=[[0, .3, .4, .03, .92]], confidence=.92, table=[.1, .1, .9, .9],
                 holes=[[x, y] for x in (0, .5, 1) for y in (0, 1)])
    return dict(id=str(uuid.uuid4()), time_ms=1000, source='observation', app_version='0.13.0',
                model_versions=pool.BASELINE, resolution=[720, 400], observations=frame, actual_results=frame,
                trajectories=[[0, 0, .3, .4, 0, 0]], potted=[], usable=False, failed_cases='uncertain')


def simulator(index, speed=2.24):
    row = observation()
    pos = [[0, .3, .4, .03]]
    power = .2 + index*.01
    path = [[0, 0, .3, .4, speed*power, 0], [1100, 0, .55, .4, 0, 0]]
    result = dict(path=path, end=[[0, .55, .4, .03]], duration_ms=1100, stopped=True, potted=[], events=[])
    record = dict(start=pos, shot=[0, power, 0, 0], actual_results=result, predictions=result)
    del row['potted'], row['actual_results']
    return dict(row, source='simulator', stage=2, bin=1, hits=1, expected=1, usable=True,
                trajectories=[record], table=row['observations']['table'], holes=row['observations']['holes'],
                screenshots=[[324, 180, 58320, 0x137f8a]]*2, passed=True, failed_cases='none',
                errors=dict(final=.01, speed=.05, distance=.01, impacts=0, pockets=0))


class PoolTrainingTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)
        self.out = self.folder/'result'

    def test_other_game_secrets_invalid_images_and_unconfirmed_data_rejected(self):
        r = observation()
        self.assertEqual([r], check(trace(r))['records'])
        bad = [trace(r) | {'settings': {'game_id': 'hayday'}},
               trace(r) | {'dropped_events': 1}, trace(r) | {'token': 'private'},
               trace(r | {'id': '../x'}), trace(r | {'screenshot': 'private'}),
               trace(r | {'usable': True}), trace(r | {'model_versions': pool.BASELINE | {'game_id': 'hayday'}}),
               trace(simulator(1) | {'screenshots': [[324, 180, 96700, 123456]]*2}),
               dict(game_id='pool', schema=1, confirmed=False, records=[r])]
        for case in bad:
            with self.assertRaises(ValueError):
                check(case)
        with self.assertRaises(ValueError):
            pool.verify(b'{}', '0'*64)

    def test_no_promotion_for_repeated_or_worse_cases(self):
        same = [simulator(1) for _ in range(10)]
        _, report = pool.fit(same, pool.BASELINE, '1.1.0')
        self.assertFalse(report['passed'])
        self.assertEqual(1, report['train_groups']+report['holdout_groups'])
        rows = [simulator(i) for i in range(12)]
        def sort_key(r):
            s = r['trajectories'][0]
            return hashlib.sha256(json.dumps([s['start'], s['shot']]).encode()).hexdigest()
        for row in sorted(rows, key=sort_key)[::4]:
            s = row['trajectories'][0]
            s['actual_results']['path'][0][4] = pool.BASELINE['coefficients'][0]*s['shot'][1]
        _, report = pool.fit(rows, pool.BASELINE, '1.1.0')
        self.assertGreater(report['parameters']['speed']['new_mae'], report['parameters']['speed']['old_mae'])
        self.assertFalse(report['passed'])

    def test_unique_trials_and_observation_quarantine(self):
        rows = [simulator(i) for i in range(8)] + [observation()]
        for i, item in enumerate(rows+[rows[0]]):
            (self.folder/f'{i}.json').write_text(json.dumps(trace(item)))
        report = pool.process(self.folder, self.out, pool.BASELINE, '1.2.0')
        self.assertEqual((9, 8, 1), (report['total_records'], report['usable'], report['observed_tracks']))
        self.assertIsNone(report['real_detection_accuracy'])
        self.assertEqual(16, len(list((self.out/'screenshots').glob('*.png'))))
        self.assertTrue(report['comparison']['passed'])
        self.assertTrue((self.out/'model_versions/wp-1.2.0.json').is_file())
        self.assertTrue((self.out/'failed_cases'/(rows[-1]['id']+'.json')).is_file())
        with self.assertRaises(ValueError):
            pool.process(self.folder, self.out, pool.BASELINE, '1.3.0')

    def test_conflicting_uuid_stops_before_export(self):
        row = observation()
        for i in range(2):
            (self.folder/f'{i}.json').write_text(json.dumps(trace(dict(row, time_ms=1000+i))))
        with self.assertRaises(ValueError):
            pool.process(self.folder, self.out, pool.BASELINE, '1.2.0')
        self.assertFalse(self.out.exists())
