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

    def test_power_command_cannot_replace_bar_or_promote_unverified_shots(self):
        row = observation()
        row['observations']['pull'] = .45
        row['stroke'] = dict(pull=.45, samples=4)
        action = dict(id=str(uuid.uuid4()), target_pct=50, screen=[1920,1080],
                      start_px=[77,365], end_px=[77,612], drag_px=247, span_px=494, drag_ms=600,
                      hold_ms=300, frame_ms=79, bucket_ms=100, adjusted=False, aim_deg=0)
        result = dict(action, samples=2, status='MEASURED', measured_pct=47, error_pct=-3,
                      elapsed_ms=927, tip_px=234)
        row['power_action'] = result
        self.assertEqual(47, check(trace(row))['records'][0]['power_action']['measured_pct'])
        for change in [dict(samples=1), dict(end_px=[78,612]), dict(status='UNREADABLE'),
                       dict(measured_pct=50), dict(frame_ms=151), dict(aim_deg=-1),
                       dict(extra='field'), dict(target_pct=0)]:
            with self.assertRaises(ValueError):
                check(trace(dict(row, power_action=dict(result, **change))))
        row['power_action'] = dict(action, samples=0, status='CANCELLED')
        check(trace(row))
        row['impact'] = dict(ms=80, ball=8, point=[.3,.4], post_speed=.8, post_ms=[160,240])
        with self.assertRaises(ValueError):
            check(trace(row))
        row['trajectories'].extend([[80,0,.3,.4,0,0],[80,8,.33,.4,0,0],
                                    [160,8,.36,.4,.75,0],[240,8,.392,.4,.8,0]])
        row['observed_contacts'] = [[80,0,0,8]]
        check(trace(row))
        row['impact']['post_ms'] = [80,160]
        with self.assertRaises(ValueError):
            check(trace(row))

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

    def test_unverified_or_failed_even_if_legacy_client_marked_usable(self):
        rows = [simulator(i) for i in range(10)]
        rows[0]['passed'] = False
        rows[1]['failed_cases'] = 'events'
        rows[2]['hits'] = 0
        rows[3]['observations']['balls'][0][-1] = .3
        rows[4]['errors']['impacts'] = 1
        rows[5]['observations']['holes'].pop()
        rows[6]['trajectories'][0]['actual_results']['stopped'] = False
        rows[7]['failed_cases'] = 'uncertain'
        rows[8]['usable'] = False
        rows[9]['observations'] = None
        self.assertFalse(any(pool.eligible(row) for row in rows))
        self.assertFalse(pool.fit(rows, pool.BASELINE, '1.2.0')[1]['passed'])

    def test_screen_timeline_and_pull_remain_diagnostics(self):
        row = observation()
        row['observations']['pull'] = .42
        row['stroke'] = dict(pull=.42, samples=4)
        item = dict(id=str(uuid.uuid4()), source='screen', time_ms=1200, app_version='0.14.0',
                    resolution=[1024, 576], model_versions=pool.BASELINE, encode_ms=115,
                    frames=[[0, None], [92, row['observations']]], usable=False, failed_cases='uncertain')
        capture = trace(item)
        with self.assertRaises(ValueError):
            check(capture)
        capture['events'][0]['type'] = 'pool_screen'
        (self.folder/'1.json').write_text(json.dumps(capture))
        (self.folder/'2.json').write_text(json.dumps(trace(row)))
        r = pool.process(self.folder, self.out, pool.BASELINE, '1.2.0')
        self.assertEqual((1, 1, 0), (r['screen_segments'], r['measured_pulls'], r['usable']))
        self.assertFalse(r['comparison']['passed'])
        item['usable'] = True
        with self.assertRaises(ValueError):
            check(capture)
        row['stroke']['speed'] = .53
        with self.assertRaises(ValueError):
            check(trace(row))

    def test_roll_prediction_can_only_score_independently_observed_stop(self):
        row=observation()
        roll=dict(ball=6,ms=640,**{'from':[.35,.4]},end=[.5,.4],samples=9,span_ms=640,
                  speed=.2,drag=.086,distance=.3,path=[[.35,.4],[.5,.4]],rails=[],
                  cushion=.78,status='MEASURED',stop_ms=3500,actual=[.49,.4],error=.02)
        row['roll_predictions']=[roll]
        self.assertEqual([row],check(trace(row))['records'])
        anonymous=dict(roll,ball=-1,track=42)
        row['roll_predictions']=[anonymous,dict(anonymous,track=73)]
        self.assertEqual([row],check(trace(row))['records'])
        for invalid in [[anonymous,anonymous],[dict(roll,ball=-1)],[dict(anonymous,track=-2)]]:
            with self.assertRaises(ValueError):
                check(trace(dict(row,roll_predictions=invalid)))
        row['roll_predictions']=[roll]
        roll['status']='GAP'
        with self.assertRaises(ValueError):
            check(trace(row))

    def test_expert_examples_require_a_measured_real_roll(self):
        row=observation()
        row['roll_predictions']=[dict(ball=6,ms=640,**{'from':[.35,.4]},end=[.5,.4],samples=9,span_ms=640,
            speed=.2,drag=.086,distance=.3,path=[[.35,.4],[.5,.4]],rails=[],cushion=.78,
            status='MEASURED',stop_ms=3500,actual=[.49,.4],error=.02)]
        row['physics_session']=str(uuid.uuid4())
        row['physics_examples']=[dict(kind='DRAG',ball=6,speed=.2,incidence=0,measured=.08)]
        row['physics_expert_outputs']=0
        self.assertEqual([row],check(trace(row))['records'])
        row['physics_examples'][0]['ball']=9
        with self.assertRaises(ValueError):
            check(trace(row))

    def test_grid_clip_requires_solo_and_separates_real_and_virtual_paths(self):
        settings = dict(mode='PLAY', cap=100, explore=20, limit=10, group='OPEN', spin=False, depth=2,
                        fixed=False, untimed=True)
        fit = dict(mae_h=.1, stop_h=.2, bank_deg=[2., None], post_bank_h=[.01, .14], extra_banks=0, miss=False)
        result = dict(revision=2, validation=True, origin=[.3, .4], target=[.301, .402], angle=0, power=27.8,
                      before=fit, after=fit)
        path = [[i*100, .6+i*.01, .4, .6+i*.02, .4, i*.01] for i in range(5)]
        shot = dict(t_ms=0, id=str(uuid.uuid4()), failed_cases='none', stop_basis='LEFT_CONTROL',
                    motion_scan=dict(frames=20,local=12,missing_cue=3,span_ms=900,read_us=15610),
                    stroke=dict(cue_continuous=True), survey_start_cell='C2', grid_result=result, grid_path=path)
        log = dict(count=1, omitted=0, events=[dict(kind='SETUP', t_ms=0, shot=1, operation='CUE')])
        item = dict(id=str(uuid.uuid4()), source='screen', time_ms=1200, app_version='1.2.15',
                    resolution=[1024,576], model_versions=pool.BASELINE, encode_ms=0, frames=[[0,None]],
                    usable=False, failed_cases='uncertain', session_id=str(uuid.uuid4()), part=0, session_ms=0,
                    first_frame=0, diagnostics=[['BLANK',0,0,None]], decisions=[None], frame_indices=[0],
                    captured_frames=1, sample_stride=1, frame_issues={'BLANK':1}, unreadable_frames=1,
                    shot_records=[shot], shot_count=1, omitted_shot_details=0, focus_reviews=[], review_count=0,
                    report_sampling='shared surface recording', video_clock='surface_elapsed', lab_control=log,
                    capture_settings=dict(lab=settings, grid_lab=True, board_survey_enabled=True),
                    recording_end_reason='GRID_USER')
        capture = trace(item)
        capture['events'][0]['type'] = 'pool_screen'
        self.assertEqual([item], check(capture)['records'])
        for obj, key, bad in [(settings,'untimed',False), (shot,'stop_basis','PIXEL'), (shot,'failed_cases','uncertain'),
                              (log['events'][0],'operation','CLEAR'), (item,'recording_end_reason','a secret'),
                              (path[3],5,.5), (path[2],0,0), (result,'power',0),
                              (shot['motion_scan'],'missing_cue',21), (shot['motion_scan'],'span_ms',0)]:
            original = obj[key]
            obj[key] = bad
            with self.assertRaises(ValueError):
                check(capture)
            obj[key] = original

    def test_surface_recording_report_does_not_fabricate_ai_frames(self):
        item=dict(id=str(uuid.uuid4()),source='screen',time_ms=1200,app_version='0.14.16',
                  resolution=[1024,576],model_versions=pool.BASELINE,encode_ms=0,
                  frames=[],usable=False,failed_cases='uncertain',session_id=str(uuid.uuid4()),
                  part=0,session_ms=0,first_frame=0,diagnostics=[],decisions=[],frame_indices=[],
                  captured_frames=0,sample_stride=1,frame_issues={},unreadable_frames=0,
                  shot_records=[],shot_count=0,omitted_shot_details=0,focus_reviews=[],review_count=0,
                  report_sampling='shared surface recording',capture_settings={'target_pct':50},video_clock='surface_elapsed')
        capture=trace(item)
        capture['events'][0]['type']='pool_screen'
        self.assertEqual([item],check(capture)['records'])
        del item['video_clock']
        with self.assertRaises(ValueError):check(capture)

    def test_aim_only_session_stays_in_review_and_cannot_supply_shot_examples(self):
        session = str(uuid.uuid4())
        drill = dict(schema=1, session_id=session, game_id='pool', stage='BALL', repetitions=5, rounds=0,
                     attempts=[], omitted=0, locked=0, aligned=0, failed=0, cancelled=0)
        item = dict(id=str(uuid.uuid4()), source='screen', time_ms=1100, app_version='1.0.16',
                    resolution=[1024,576], model_versions=pool.BASELINE, encode_ms=0,
                    frames=[], usable=False, failed_cases='uncertain', session_id=session,
                    part=0, session_ms=0, first_frame=0, diagnostics=[], decisions=[], frame_indices=[],
                    captured_frames=0, sample_stride=1, frame_issues={}, unreadable_frames=0,
                    shot_records=[], shot_count=0, omitted_shot_details=0, focus_reviews=[], review_count=0,
                    report_sampling='shared surface recording', video_clock='surface_elapsed',
                    capture_settings=dict(aim_lesson='BALL', target_pct=50, live_route=False),
                    aim_drill=drill, lab_control=dict(count=0, events=[], omitted=0))
        capture=trace(item)
        capture['events'][0]['type']='pool_screen'
        (self.folder/'aim.json').write_text(json.dumps(capture))
        report=pool.process(self.folder,self.out,pool.BASELINE,'1.2.0')
        self.assertEqual((1,0,0),(report['screen_segments'],report['usable'],report['measured_pulls']))
        stored=json.loads((self.out/'observations'/(item['id']+'.json')).read_text())
        self.assertEqual(drill,stored['aim_drill'])
        self.assertFalse(stored['usable'])
        drill['session_id']=str(uuid.uuid4())
        with self.assertRaises(ValueError):
            check(capture)

    def test_wp_turn_report_keeps_the_last_incomplete_drag_without_learning_from_it(self):
        settings=dict(mode='PLAY',cap=100,explore=20,limit=10,depth=2,group='OPEN',spin=False,fixed=False)
        plan=dict(t_ms=20,shot=1,kind='PLAN',elapsed_ms=12,compute_us=3200,steps=2,simulations=6,
                  expedited=False,route='cut',goal_deg=5.07,power_pct=39,spin=[0,0],pots_of_3=2,pocket=1)
        turn=dict(t_ms=150,shot=1,kind='ROTATE',before_deg=13.20,goal_deg=5.07,turn_deg=-6.91,
                  retry=0,memory=True,gain=.2,drag_ms=114,screen=[1280,720],from_px=[350,310],
                  to_px=[355,278],delivered=True,end_ms=270,read_ms=570,response_deg=-1.38,learned=True)
        pending=dict(turn,t_ms=855)
        for key in ['delivered','end_ms','read_ms','response_deg','learned']:
            del pending[key]
        timer=dict(t_ms=0,shot=1,kind='TURN',clock='LEFT',green=132)
        pull=dict(t_ms=640,shot=1,kind='SHOOT',angle_deg=5.07,power_pct=39,drag_ms=750,hold_ms=450)
        log=dict(count=8,omitted=2,events=[timer,plan,turn,pull,dict(t_ms=680,shot=1,kind='RECHECK',
                                                         stage='AIM',reason='LAYOUT'),pending])
        outcome=dict(before_count=14,after_count=13,count_decrease=1,cue_visible=True,
                     evidence='COUNT_DECREASE_UNCONFIRMED',corroborated_count=None)
        shot=dict(t_ms=0,id=str(uuid.uuid4()),positional_outcome=outcome,
                  cue_route={'class':'kick+combo+bank-4-leftdraw-deep','error_h':.04})
        item=dict(id=str(uuid.uuid4()),source='screen',time_ms=1200,app_version='1.0.6',
                  resolution=[1024,576],model_versions=pool.BASELINE,encode_ms=0,
                  frames=[[0,None],[950,None]],usable=False,failed_cases='uncertain',session_id=str(uuid.uuid4()),
                  part=0,session_ms=0,first_frame=0,diagnostics=[['BLANK',0,0,None]]*2,decisions=[None,None],
                  frame_indices=[0,8],captured_frames=9,sample_stride=8,frame_issues={'BLANK':9},unreadable_frames=9,
                  shot_records=[shot],shot_count=1,omitted_shot_details=0,focus_reviews=[],review_count=0,
                  report_sampling='shared surface recording',capture_settings={'lab':settings},video_clock='surface_elapsed',
                  lab_control=log,lab_stop='ENDED')
        capture=trace(item)
        capture['events'][0]['type']='pool_screen'
        self.assertEqual([item],check(capture)['records'])
        pending.update(arc_part=1, pivot_px=[590, 320])
        with self.assertRaises(ValueError):
            check(capture)  # timed mode has no held practice arcs
        settings['untimed'] = True
        self.assertEqual([item], check(capture)['records'])
        totals = dict(locks=0, one_drag=0, locked_drags=0, lock_ms=0, max_error_mdeg=0)
        log['aim'] = dict(totals, drags=1, parts=2, learned=0, first=totals, recent=totals)
        pending.update(drag_no=1, path_px=[pending['from_px'], [354, 300], pending['to_px']])
        self.assertEqual([item], check(capture)['records'])
        for row,key,value in [(log['aim'],'drags',3), (pending,'drag_no',2),
                              (pending,'path_px',[[350,310],[1400,100],[355,278]])]:
            old=row[key]
            row[key]=value
            with self.assertRaises(ValueError):
                check(capture)
            row[key]=old
        del log['aim'], pending['drag_no'], pending['path_px']
        pending['arc_part'] = 12
        with self.assertRaises(ValueError):
            check(capture)
        del settings['untimed'], pending['arc_part'], pending['pivot_px']
        for source,field,value in [(timer,'clock','RIGHT'),(timer,'green',245),
              (pull,'hold_ms',205),(turn,'delivered',False),(turn,'response_deg',.01),(turn,'read_ms',2000),
              (turn,'from_px',[1400,720]),(turn,'memory',1),(turn,'retry',4),(turn,'photo','unused'),
              (plan,'route',['cut']),(plan,'power_pct',101),(plan,'pots_of_3',4),(log,'omitted',3),
              (pending,'t_ms',679),(pending,'learned',True),(outcome,'corroborated_count',1),
              (shot['cue_route'],'class','free-4-centre')]:
            with self.subTest(field=field):
                old=source.copy()
                source[field]=value
                with self.assertRaises(ValueError):check(capture)
                source.clear()
                source.update(old)

        pending['shot']=settings['limit']+1
        with self.assertRaises(ValueError):check(capture)
        pending['shot']=1
        log['events'].append(dict(t_ms=910,shot=2,kind='RACK',delivered=True,end_ms=980))
        log['count']+=1
        with self.assertRaises(ValueError):check(capture)
        settings['untimed']=True
        pending['shot']=settings['limit']+1
        log['events']=log['events'][1:]
        log['count']-=1
        self.assertEqual([item],check(capture)['records'])
        for field,value in [('mode','LAB'),('group','SOLID'),('untimed',1)]:
            original=settings[field]
            settings[field]=value
            with self.assertRaises(ValueError):check(capture)
            settings[field]=original

    def test_screen_assist_accepts_only_fixed_status_and_bounded_turn_fields(self):
        assist=dict(at_ms=500,assist_state='ACQUIRING',label='รอภาพโต๊ะใหม่',moves=0,pending=False,solver=False)
        decision=dict(state='RETRY',scan_us=100,stable=0,tracks=[],turn_signal='UNKNOWN',
                      practice_control=False,left_rest=False,assist=assist)
        settings=dict(recording_privacy='WP_TABLE_ONLY_HUD_MASK_V1')
        item=dict(id=str(uuid.uuid4()),source='screen',time_ms=1000,app_version='1.2.10',
                  resolution=[720,400],model_versions=pool.BASELINE,encode_ms=0,frames=[[0,None]],
                  usable=False,failed_cases='uncertain',session_id=str(uuid.uuid4()),part=0,session_ms=0,
                  first_frame=0,diagnostics=[['BLANK',0,0,None]],decisions=[decision],frame_indices=[0],
                  captured_frames=1,sample_stride=1,frame_issues={'BLANK':1},unreadable_frames=1,
                  shot_records=[],shot_count=0,omitted_shot_details=0,focus_reviews=[],review_count=0,
                  report_sampling='shared surface recording',capture_settings=settings,video_clock='surface_elapsed')
        capture=trace(item)
        capture['events'][0]['type']='pool_screen'
        self.assertEqual([item],check(capture)['records'])
        assist.update(assist_state='AIMING',label='กำลังเล็ง 60%',control='EDITOR',goal_deg=270,
                      actual_deg=255,power_pct=60,route_kind='direct',editor=True,moves=1,pending=True)
        self.assertEqual([item],check(capture)['records'])
        angle=assist.pop('actual_deg')
        assist['short_rail']=True
        self.assertEqual([item],check(capture)['records'])
        assist.pop('short_rail')
        assist['actual_deg']=angle
        settings['fine_grid_enabled']=False
        decision['fine_grid_enabled']=True
        assist.update(solve_ms=201,solve_phase='SEARCH',prepared=True,replans=1,pocket_slot=5)
        assist.update(turns_completed=2,search_simulations=128,atlas_seed=True)
        row=dict(assist,t_ms=10,kind='ASSIST')
        del row['at_ms']
        vision=dict(t_ms=15,kind='VISION',label='ยังไม่เห็นลูกขาวชัด',code='CUE')
        failure=dict(row,t_ms=20,assist_state='FAILED',from_state='AIMING',label='รอภาพโต๊ะใหม่',
                     reason='FRAME_GAP',frame_gap_ms=870,frame_age_ms=53)
        result=dict(t_ms=30,kind='RESULT',code='CUE_MISS',label='จุดหยุดลูกขาวคลาดเกินหนึ่งลูก',shot_index=1,cue_error_h=.11)
        tracker=dict(t_ms=25,kind='TRACK',label='โต๊ะนิ่ง • รอสอบเทียบ')
        item['wp_events']=dict(count=6,omitted=1,entries=[row,vision,failure,tracker,result])
        interrupted=dict(t_ms=0,id=str(uuid.uuid4()),failed_cases='uncertain',usable=False,potted=[],stop_basis='TIMEOUT')
        item.update(shot_count=1,shot_records=[interrupted])
        self.assertEqual([item],check(capture)['records'])
        for reason in ('SHAFT_MASK','LOCK_MISSED','KICK_RECHECK','GESTURE_CANCELLED','GESTURE_TIMEOUT',
                       'START_REJECTED','CONTINUE_REJECTED','UP_REJECTED','OWNERSHIP_LOST','STOPPED'):
            failure['reason']=reason
            with self.subTest(reason=reason):
                self.assertEqual([item],check(capture)['records'])
        failure['reason']='FRAME_GAP'
        search=dict(t_ms=20,kind='ASSIST',assist_state='FAILED',from_state='CALCULATING',
                    label='ไม่พบวิถีที่ลงหลุมนี้อย่างปลอดภัย',moves=0,pending=False,solver=False,
                    solve_phase='SEARCH',solve_ms=174,actual_deg=46.387,editor=True,control='EDITOR')
        item['wp_events']['entries'][2]=search
        self.assertEqual([item],check(capture)['records'])
        for label in ('เลือกลูก • หาหลุมให้','กำลังเทียบหลุม','ไม่พบหลุมที่เล็งได้ • เลือกลูกใหม่'):
            search['label']=label
            self.assertEqual([item],check(capture)['records'])
        tracker['label']='Lucky Shot • พบลูก 2/2 • งดเล็งลงหลุม'
        self.assertEqual([item],check(capture)['records'])
        tracker['label']='Lucky Shot • พบลูก 3/2 • งดเล็งลงหลุม'
        with self.assertRaises(ValueError):check(capture)
        tracker['label']='โต๊ะนิ่ง • รอสอบเทียบ'
        search['label']='ไม่พบวิถีที่ลงหลุมนี้อย่างปลอดภัย'
        search['pocket_slot']=0
        self.assertEqual([item],check(capture)['records'])
        item['wp_events']['entries'][2]=failure
        for obj,key,value in [(assist,'short_rail',True),(assist,'label','custom'),(assist,'label','กำลังเล็ง 80%'),
                              (assist,'solve_ms',-1),(assist,'solve_ms',1.5),(assist,'prepared',1),(assist,'replans',5),
                              (assist,'turns_completed',-1),(assist,'search_simulations',1.2),(assist,'atlas_seed',1),
                              (assist,'pocket_slot',-1),(assist,'pocket_slot',6),(row,'pocket_slot',2.5),
                              (item['wp_events'],'omitted',0),(row,'t_ms',16),(row,'at_ms',0),(row,'kind','UNKNOWN'),
                              (vision,'label','chat'),(vision,'code','OK'),(vision,'extra','text'),(vision,'t_ms',-1),
                              (tracker,'label','โต๊ะนิ่ง • chat'),
                              (failure,'reason','other'),(failure,'from_state','other'),(failure,'frame_gap_ms',-5),
                              (result,'shot_index',0),(result,'cue_error_h',-1),(result,'label','other'),(row,'solve_phase','other'),
                              (interrupted,'usable',True),(interrupted,'stop_basis','NEXT_AIM'),(interrupted,'potted',[1]),
                              (assist,'photo','extra'),(assist,'assist_state','other'),(assist,'moves',22),
                              (assist,'goal_deg',361),(assist,'control','other'),(assist,'pending',1),
                              (assist,'route_kind','other'),(assist,'editor',1),(decision,'practice_control',1),
                              (decision,'turn_signal','GO'),(decision,'left_rest','yes'),
                              (settings,'fine_grid_enabled',1),(decision,'fine_grid_enabled','yes'),
                              (settings,'recording_privacy','other')]:
            before=obj.copy()
            obj[key]=value
            with self.subTest(field=key), self.assertRaises(ValueError):
                check(capture)
            obj.clear()
            obj.update(before)

    def test_lab_clip_accepts_only_bounded_summary_fields(self):
        settings=dict(mode='HYBRID',cap=75,explore=20,limit=10,depth=2,group='OPEN',spin=False)
        lab=dict(id=str(uuid.uuid4()),mode='HYBRID',model='1.0.0',revision=1,hypothesis='direct-4-centre',
                 exploring=False,target=1,pocket=1,angle_target=270,angle_aligned=270.1,power_target=45,
                 spin_target=[0,0],predicted_pots=[1],evaluation=dict(status='OK',stop_error_h=.02,
                 ball_errors_h=[[0,.02]],learn=True,scratch=False,target_potted=True))
        item=dict(id=str(uuid.uuid4()),source='screen',time_ms=1200,app_version='0.15.19',
                  resolution=[1024,576],model_versions=pool.BASELINE,encode_ms=0,
                  frames=[[0,None]],usable=False,failed_cases='uncertain',session_id=str(uuid.uuid4()),
                  part=0,session_ms=0,first_frame=0,diagnostics=[['BLANK',0,0,None]],decisions=[None],
                  frame_indices=[0],captured_frames=1,sample_stride=1,frame_issues={'BLANK':1},unreadable_frames=1,
                  shot_records=[dict(t_ms=0,id=str(uuid.uuid4()),lab=lab,potted=[1])],
                  shot_count=1,omitted_shot_details=0,focus_reviews=[],review_count=0,
                  report_sampling='shared surface recording',capture_settings={'lab':settings},video_clock='surface_elapsed')
        capture=trace(item)
        capture['events'][0]['type']='pool_screen'
        self.assertEqual([item],check(capture)['records'])
        decision=dict(state='RETRY',scan_us=10,stable=0,tracks=[],lab_stage='AIM',
                      lab_goal_deg=270,lab_turn_deg=-40,lab_turns=2)
        item.update(lab_stop='NO_RESPONSE',decisions=[decision])
        self.assertEqual([item],check(capture)['records'])
        shot=item['shot_records'][0]
        recovery={'reason':'CUE_REACQUIRE','continue':True,'learn':False}
        shot['lab_recovery']=recovery
        self.assertEqual([item],check(capture)['records'])
        for key,value in [('reason','NO_SHOT_EVIDENCE'),('reason','custom'),('learn',True),
                          ('continue',1),('extra','arbitrary')]:
            shot['lab_recovery']=dict(recovery,**{key:value})
            with self.assertRaises(ValueError): check(capture)
        del shot['lab_recovery']
        for key,value in [('lab_turns',29),('lab_turn_deg',57),('lab_goal_deg',361),('lab_stage','WAIT')]:
            item['decisions']=[dict(decision,**{key:value})]
            with self.assertRaises(ValueError): check(capture)
        item['decisions']=[decision]
        item['lab_stop']='arbitrary text'
        with self.assertRaises(ValueError): check(capture)
        item.pop('lab_stop')
        lab['power_target']=80
        with self.assertRaises(ValueError): check(capture)
        lab['power_target']=45
        settings['fixed']=True
        with self.assertRaises(ValueError): check(capture)
        settings['cap']=45
        self.assertEqual([item],check(capture)['records'])
        settings['fixed']='yes'
        with self.assertRaises(ValueError): check(capture)
        settings['fixed']=False
        lab['photo']='forbidden'
        with self.assertRaises(ValueError): check(capture)

    def test_single_long_screen_report_has_real_count_and_shot_data(self):
        item = dict(id=str(uuid.uuid4()), source='screen', time_ms=1200, app_version='0.14.14',
                    resolution=[1024,576], model_versions=pool.BASELINE, encode_ms=105,
                    frames=[[0,None],[12100,None]], usable=False, failed_cases='uncertain',
                    session_id=str(uuid.uuid4()),part=0,session_ms=0,first_frame=0,
                    diagnostics=[['BLANK',0,0,None],['BOUNDS',0,0,None]],decisions=[None,None],
                    frame_indices=[0,121],captured_frames=122,sample_stride=128,
                    frame_issues={'BLANK':1,'BOUNDS':121},unreadable_frames=122,
                    shot_records=[dict(t_ms=700,id=str(uuid.uuid4()),stroke=dict(pull=.5))],
                    shot_count=1,omitted_shot_details=0,focus_reviews=[],review_count=0,
                    report_sampling='video unchanged',capture_settings={'target_pct':50,'live_route':True})
        capture=trace(item)
        capture['events'][0]['type']='pool_screen'
        self.assertEqual([item],check(capture)['records'])
        (self.folder/'1.json').write_text(json.dumps(capture))
        report=pool.process(self.folder,self.out,pool.BASELINE,'1.1.0')
        self.assertEqual((1,122,122,0),(report['screen_segments'], report['screen_frames'],report['unreadable_frames'],report['usable']))
        item['frame_indices']=[0,120]
        with self.assertRaises(ValueError):
            check(capture)

    def test_all_misses_still_form_a_complete_private_screen_record(self):
        item = dict(id=str(uuid.uuid4()), source='screen', time_ms=1200, app_version='0.14.2',
                    resolution=[1024,576], model_versions=pool.BASELINE, encode_ms=105,
                    frames=[[0,None],[100,None],[200,None]], usable=False, failed_cases='uncertain',
                    session_id=str(uuid.uuid4()), part=0,
                    diagnostics=[['BLANK',0,0,None],['BOUNDS',0,0,None],['POCKETS',3,0,[100,100,900,500]]])
        capture=trace(item)
        capture['events'][0]['type']='pool_screen'
        (self.folder/'1.json').write_text(json.dumps(capture))
        report=pool.process(self.folder,self.out,pool.BASELINE,'1.1.0')
        self.assertEqual((3,3,0), (report['screen_frames'],report['unreadable_frames'],report['usable']))
        self.assertEqual({'BLANK':1,'BOUNDS':1,'POCKETS':1},report['frame_issues'])
        item['diagnostics'].pop()
        with self.assertRaises(ValueError):
            check(capture)

    def test_pre_shot_prediction_is_separate_from_observations_and_learning(self):
        row = observation()
        row['observations'].update(pull=.5, aim_deg=18)
        row.update(stroke=dict(pull=.5, samples=4, cue_continuous=True, speed=1.1, drag=.61, travel=.85),
                   forecast=dict(angle_deg=18, speed=1.2, samples=4, lead_ms=70, end=[[0,.5,.4,.03]],
                                 potted=[], first_rail=[[0,2]]), failed_cases='none',
                   endpoint_errors=[[0,.4]], pot_mismatch=[])
        (self.folder/'1.json').write_text(json.dumps(trace(row)))
        report = pool.process(self.folder, self.out, pool.BASELINE, '1.2.0')
        self.assertEqual((1,1,0), (report['screen_forecasts'],report['compared_forecasts'],report['usable']))
        self.assertTrue((self.out/'predictions'/(row['id']+'.json')).exists())
        path=[0,[.3,.4],[.45,.4],[.5,.4],False]
        frozen=dict(row['forecast'],motion=dict(paths=[path]))
        check(trace(dict(row,forecast=frozen)))
        for paths in [[path,path],[[1]+path[1:]],[[0,[.1,.4]]+path[2:]]]:
            with self.assertRaises(ValueError):
                check(trace(dict(row,forecast=dict(frozen,motion=dict(paths=paths)))))
        for field, value in [('samples',2),('lead_ms',0),('angle_deg',90),('end',[[1,.5,.4,.03]])]:
            with self.assertRaises(ValueError):
                check(trace(dict(row,forecast=dict(row['forecast'], **{field:value}))))
        with self.assertRaises(ValueError):
            check(trace(dict(row,failed_cases='uncertain')))

    def test_continuous_clip_decisions_keep_frame_alignment_and_pre_shot_values(self):
        frame = observation()['observations']
        frame.update(pull=.5, aim_deg=18)
        plan = dict(angle_deg=18, speed=1.2, samples=4, end=[[0, .5, .4, .03]],
                    potted=[], first_rail=[])
        decision = dict(state='FORECAST', scan_us=815, stable=3, tracks=[4], plan=plan)
        item = dict(id=str(uuid.uuid4()), source='screen', time_ms=1200, app_version='0.14.4',
                    resolution=[1024, 576], model_versions=pool.BASELINE, encode_ms=105,
                    frames=[[0, frame], [67, None]], usable=False, failed_cases='uncertain',
                    session_id=str(uuid.uuid4()), part=0, session_ms=0, first_frame=0,
                    diagnostics=[['OK', 63, 1, None], ['DETECTOR', 0, 0, None]],
                    decisions=[decision, None])
        capture = trace(item)
        capture['events'][0]['type'] = 'pool_screen'
        check(capture)
        for bad in [[decision], [dict(decision, tracks=[]), None],
                    [dict(decision, plan=dict(plan, lead_ms=90)), None],
                    [dict(decision, state='TRACK'), None], [dict(decision, note='free text'), None]]:
            item['decisions'] = bad
            with self.assertRaises(ValueError):
                check(capture)

    def test_focus_geometry_and_explicit_review_stay_separate_from_forecasts(self):
        frame = observation()['observations']
        frame.update(aim_deg=0)
        frame['balls'].append([-1, .6, .4, .03, .35])
        focus = dict(basis='AIM', end='BALL', path=[[.3,.4],[.57,.4]], target_index=1, touch=[.585,.4])
        preview = dict(target_pct=50, history=False, target_index=1, contact_only=False,
                       paths=[[0,[.57,.4],False],[1,[.95,.4],False]])
        decision = dict(state='WAIT_PULL', scan_us=850, stable=4, tracks=[4,8], focus=focus, preview=preview)
        mark = dict(frame=3, kind='TARGET', point=[.6,.4])
        item = dict(id=str(uuid.uuid4()), source='screen', time_ms=2400, app_version='0.14.4',
                    resolution=[1024,576], model_versions=pool.BASELINE, encode_ms=80,
                    frames=[[0,frame]], usable=False, failed_cases='uncertain',
                    session_id=str(uuid.uuid4()), part=1, session_ms=1200, first_frame=10,
                    diagnostics=[['IDENTITY',63,2,None]], decisions=[decision], focus_review=mark)
        capture = trace(item)
        capture['events'][0]['type']='pool_screen'
        (self.folder/'1.json').write_text(json.dumps(capture))
        report=pool.process(self.folder, self.out, pool.BASELINE, '1.2.0')
        result=json.loads((self.out/'observations'/(item['id']+'.json')).read_text())
        self.assertEqual(0, report['usable'])
        self.assertEqual(0, report['screen_forecasts'])
        self.assertEqual([decision], result['decisions'])
        self.assertEqual(mark, result['focus_review'])
        for bad in [dict(preview,target_pct=0),dict(preview,target_pct=101),dict(preview,history=1),
                    dict(preview,contact_only=True),dict(preview,target_index=0),
                    dict(preview,paths=preview['paths']*2),dict(preview,paths=[[0,[2,1],False]])]:
            decision['preview']=bad
            with self.assertRaises(ValueError):
                check(capture)
        decision['preview']=preview
        for bad in [dict(mark,frame=10),dict(mark,kind='MATCH'),dict(mark,point=[2,1]),dict(mark,note='bad')]:
            item['focus_review']=bad
            with self.assertRaises(ValueError):
                check(capture)
        item['focus_review']=dict(frame=1,kind='MATCH')
        check(capture)
        for bad in [dict(focus,basis='PLAN'),dict(focus,target_index=0),dict(focus,target_index=2),
                    dict(focus,path=[[0,0],[1,1]]),dict(focus,number=2)]:
            decision['focus']=bad
            with self.assertRaises(ValueError):
                check(capture)
        decision.update(focus=focus,state='TRACK')
        with self.assertRaises(ValueError):
            check(capture)

    def test_measured_contacts_require_matching_track_samples(self):
        row = observation()
        row["trajectories"] += [[80, 0, .04, .4, -1, 0], [80, 8, .07, .4, 0, 0]]
        check(trace(dict(row, observed_contacts=[[80, 1, 0, 0], [80, 0, 0, 8]])))
        for event in [[80, 0, 0, 0], [80, 1, 0, 4], [80, 0, 0, 3], [79, 1, 0, 0], [80, 2, 0, 1]]:
            with self.assertRaises(ValueError):
                check(trace(dict(row, observed_contacts=[event])))

    def test_conflicting_uuid_stops_before_export(self):
        row = observation()
        for i in range(2):
            (self.folder/f'{i}.json').write_text(json.dumps(trace(dict(row, time_ms=1000+i))))
        with self.assertRaises(ValueError):
            pool.process(self.folder, self.out, pool.BASELINE, '1.2.0')
        self.assertFalse(self.out.exists())
