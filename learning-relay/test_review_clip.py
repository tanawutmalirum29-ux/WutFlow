import json,subprocess,unittest
from pathlib import Path
from unittest.mock import patch
import review_clip as r

class ReviewTests(unittest.TestCase):
    def test_rotation_only_clip_follows_nomination_and_excludes_power(self):
        target=dict(stage='BALL',game_id='pool',session_id='same',repetitions=1,rounds=1,
                    attempts=[{}],omitted=0,locked=1,failed=0,aligned=0,cancelled=0)
        data=dict(aim_drill=target,session_id='same',shot_count=0,capture_settings=dict(aim_lesson='BALL'),
                  lab_control=dict(events=[dict(kind='ROTATE')],aim=dict(drags=2)))
        trace=dict(events=[dict(data=data)])
        self.assertEqual(2,r.aim_drill_info(trace)['aim']['drags'])
        self.assertIsNone(r.training_info(trace))
        data['session_id']='incorrect'
        with self.assertRaises(ValueError):r.aim_drill_info(trace)
        data['session_id']='same'
        data['lab_control']['events'][0]['kind']='SHOOT'
        with self.assertRaises(ValueError):r.aim_drill_info(trace)

    def test_training_follows_recording_and_rejects_changed_checkpoint(self):
        import hashlib,uuid
        sid=str(uuid.uuid4())
        raw=json.dumps(dict(session_id=sid,winner=dict(id='original'),generation=0))
        t=dict(game_id='pool',session_id=sid,shots=12,winner='original',generation=0,role='TRAIN',
               checkpoint=raw,checkpoint_bytes=len(raw),checkpoint_sha256=hashlib.sha256(raw.encode()).hexdigest(),schema=1)
        clip=dict(events=[dict(data=dict(source='screen',capture_settings=dict(learning_role='TRAIN'),
                                         session_id=sid,training=t))])
        self.assertIsNone(r.training_info(dict(events=[])))
        self.assertEqual(r.training_info(clip)['shots'],12)
        clip['events'][0]['data']['lab_control']=dict(aim=dict(drags=5,parts=21))
        self.assertEqual(r.training_info(clip)['aim']['drags'],5)
        t['checkpoint']=raw.replace('original','tampered')
        with self.assertRaises(ValueError):r.training_info(clip)
        t['checkpoint']=raw
        t['session_id']=str(uuid.uuid4())
        with self.assertRaises(ValueError):r.training_info(clip)

    def test_proxy_headers_and_secret_not_in_arguments(self):
        token='x'*64
        def run(args,**kw):
            self.assertNotIn(token,' '.join(args))
            self.assertIn(token,kw['input'])
            self.assertIn('--no-location',args)
            Path(args[args.index('-D')+1]).write_text('HTTP/1.1 200 Connection established\n\nHTTP/2 200\nX-Trace-SHA256: valid\n\n')
            Path(args[args.index('-o')+1]).write_bytes(b'{}')
            return subprocess.CompletedProcess(args,0,'200','')
        with patch.object(r.subprocess,'run',side_effect=run):
            payload,h=r.get('pool','list',token,32)
            self.assertEqual(payload,b'{}');self.assertEqual(h['X-Trace-SHA256'],'valid')
    def test_list_follows_cursor_and_rejects_other_game(self):
        def page(ident,game='pool',cursor=None):
            return json.dumps({'items':[{'id':ident,'game_id':game,'state':'queued'}],'next_cursor':cursor}).encode(),{}
        with patch.object(r,'get',side_effect=[page('a'*32,cursor='12:'+'a'*32),page('b'*32)]):
            self.assertEqual([x['id'] for x in r.items('pool','unused')],['a'*32,'b'*32])
        with patch.object(r,'get',return_value=page('a'*32,game='hayday')):
            with self.assertRaises(ValueError):list(r.items('pool','unused'))
if __name__=='__main__':unittest.main()
