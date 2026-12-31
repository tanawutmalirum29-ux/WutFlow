"""Metric and partition invariants only. No gameplay measurements here."""
import json
from pathlib import Path
import tempfile
import unittest

from review_pool import pixels, score, select, route_errors, match_pts, preview_stability, training_summary, aim_summary


class ReviewTest(unittest.TestCase):
    def test_training_examples_link_only_to_same_session_and_available_pts(self):
        data = dict(session_id='run', video_clock='surface_elapsed', _video_pts=[0, 60, 130, 2100])
        self.assertIsNone(training_summary(data))
        data['training'] = dict(session_id='run', game_id='pool', role='TRAIN', winner='original',
                                shots=2, usable=1, generation=0, history=[], controllers=[],
                                omitted_examples=0, omitted_history=0, checkpoint_sha256='a'*64,
                                examples=[dict(t_ms=100), dict(t_ms=900)])
        data['capture_settings'] = {'training_drill': 'SOLO'}
        summary = training_summary(data)
        self.assertEqual(summary['drill'], 'SOLO')
        self.assertEqual(summary['trigger'], 'AUTO')
        self.assertNotIn('retained_basis', summary)
        data['capture_settings'].update(manual_solo=True, locked_pct=27)
        data['shot_records'] = [dict(t_ms=300, solo_result=dict(basis='STOP', reason='OK')),
                                dict(t_ms=1000, solo_result=dict(basis='SKIP', reason='CONTROL'))]
        manual = training_summary(data)
        self.assertEqual((manual['trigger'], manual['locked_pct']), ('W', 27))
        self.assertEqual(manual['retained_basis'], {'STOP': 1, 'SKIP': 1})
        self.assertEqual(manual['retained_skips'], {'CONTROL': 1})
        self.assertEqual(manual['solo_results'][1]['end_ms'], 1000)
        self.assertEqual([130, None], [x['nearest_video_ms'] for x in summary['examples']])
        self.assertNotIn('nearest_video_ms', data['training']['examples'][0])
        data['session_id'] = 'other'
        with self.assertRaises(ValueError):
            training_summary(data)

    def test_aim_uses_whole_clip_counts_and_keeps_incomplete_attempts_separate(self):
        self.assertIsNone(aim_summary({}))
        totals = dict(locks=2, locked_drags=3, lock_ms=1430, one_drag=1, max_error_mdeg=173)
        aim = dict(totals, first=totals, recent=totals, drags=4, parts=19, learned=2)
        tail = [dict(kind='ROTATE', arc_part=2, drag_no=4)]
        result = aim_summary(dict(lab_control=dict(aim=aim, omitted=20, events=tail)))
        self.assertEqual((1.5, .5, 715, 1), (result['mean_drags'], result['one_drag_rate'],
                                            result['recent']['mean_lock_ms'], result['unlocked_drags']))
        self.assertEqual(tail, result['segments'])
        totals.update(locks=0, one_drag=0, lock_ms=0, locked_drags=0)
        self.assertIsNone(aim_summary(dict(lab_control=dict(aim=aim, omitted=20, events=tail)))['first']['mean_drags'])

    def test_surface_video_has_independent_ai_sample_clock(self):
        record=dict(frames=[[0,None],[180,None],[430,None]],video_clock='surface_elapsed')
        match_pts(record,[0,67,134,201,268,335,402,469])
        with self.assertRaisesRegex(ValueError,'timing'):
            match_pts(dict(record,frames=[[0,None],[2000,None]]),[0,67])

    def test_sampled_report_still_matches_full_video_timestamps(self):
        record=dict(frames=[[0,None],[300,None]],captured_frames=4,frame_indices=[0,3])
        match_pts(record,[0,100,200,300])
        with self.assertRaisesRegex(ValueError,'timestamps'):
            match_pts(record,[0,300])

    def test_target_leg_uses_screen_aspect_and_counts_abstentions(self):
        rows = [[0, dict(table=[0,0,1,1]), None,None,None,None,None,
                 dict(path=[[.5,.5],[.75,1]])], [80,None]]
        labels = {'0':[400,200,450,250], '80':[400,200,450,250]}
        result = route_errors(pixels(rows,(800,400)), labels)
        self.assertEqual(result['abstained'], 1)
        self.assertEqual(result['compared'], 1)
        self.assertAlmostEqual(result['mean_angle_deg'], 0)
        labels['0'] = [410,200,450,250]
        self.assertEqual(route_errors(pixels(rows,(800,400)), labels)['wrong_target'], 1)

    def test_preview_jitter_matches_tracks_and_separates_missing_or_moving_frames(self):
        def sample(t, keys, ends, moving=False, power=50):
            board = dict(moving=moving, preview_pct=power, contact_only=False,
                         lines=[dict(index=i, points=[end]) for i, end in enumerate(ends)])
            return [t, dict(table=[100, 50, 900, 450]), *([None]*6), keys, None, board]

        rows = [sample(0, [1, 2], [[.5, .2], [.8, .2]]),
                sample(50, [2, 1], [[.8, .2], [.5, .2]]),
                sample(100, [2, 1], [[.81, .2]]), [160, None],
                sample(200, [2], [[.1, .5]]), sample(250, [2], [[.6, .5]], moving=True),
                sample(300, [2], [[.9, .5]]), sample(350, [2], [[.1, .5]], power=75),
                sample(750, [2], [[.9, .5]], power=75)]
        result, = preview_stability(rows, [[0, 750]])
        self.assertEqual(result['visible'], 7)
        self.assertEqual(result['compared'], 2)
        self.assertEqual(result['jumps_5px'], 1)
        self.assertEqual(result['line_set_changes'], 1)
        self.assertAlmostEqual(result['max_shift_px'], 8)
        with self.assertRaises(ValueError):
            preview_stability(rows, [[0, 100], [90, 200]])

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

    def test_cue_type_abstention_and_menu(self):
        frame = dict(table=[0, 0, 200, 100], balls=[[0, .5, .5], [-1, .75, .5]])
        labels = {'0': [[0, 100, 50], [2, 150, 50]], '10': []}
        metrics = score([[0, frame], [10, frame]], labels)
        self.assertEqual(.5, metrics['precision'])
        self.assertEqual(1, metrics['recall'])
        self.assertAlmostEqual(2/3, metrics['f1'])
        self.assertEqual(.5, metrics['id_accuracy'])
        self.assertEqual(1, metrics['cue_recall'])
        self.assertEqual(0, metrics['complete'])
        self.assertEqual(1, metrics['negative_false_positive'])

    def test_three_way_split_rejects_overlap(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            a, b = 'a'*32, 'b'*32
            (folder/'split.json').write_text(json.dumps(dict(train=[a], validation=[b], test=[b])))
            with self.assertRaisesRegex(ValueError, 'overlap'):
                select(folder, 'train')
