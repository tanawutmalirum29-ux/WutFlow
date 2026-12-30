from test_review_cloudflare_login import LoginReaderTests
from test_review_clip import ReviewTests
"""Regression tests for the one intake, separate private destinations policy."""
import datetime
import hashlib
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import video_publish as publisher
from purge_processed import names

NOW=datetime.datetime(2026,12,30,tzinfo=datetime.timezone.utc)

def trace(mode, game=None):
    settings={'mode': mode}
    if game is not None:settings['game_id']=game
    return {'schema':1, 'settings':settings, 'events':[]}

class RouteTests(unittest.TestCase):
    def test_route(self):
        self.assertEqual(publisher.recording_route(trace('PLANTING'), now=NOW)[0],'recordings-2026-12')
        self.assertEqual(publisher.recording_route(trace('SELLING','hayday'), now=NOW)[0],'recordings-2026-12')
        self.assertEqual(publisher.recording_route(trace('POOL_REPLAY','pool'), now=NOW)[0],'wp-recordings-2026-12')
        self.assertEqual(publisher.recording_route(trace('SYNTHETIC_TEST'), True, NOW)[0],'video-relay-large-integration-20261229')
    def test_mismatch(self):
        for t in [trace('POOL_REPLAY','hayday'),trace('POOL_REPLAY'),trace('SELLING','pool'),trace('SELLING','other'),trace('SYNTHETIC_TEST')]:
            with self.subTest(settings=t['settings']), self.assertRaises(ValueError):
                publisher.recording_route(t,now=NOW)
    def test_upload_and_ack(self):
        for game,mode,tag in [('pool','POOL_REPLAY','wp-recordings-2026-12'),('hayday','SELLING','recordings-2026-12')]:
            with self.subTest(game=game), tempfile.TemporaryDirectory() as tmp:
                movie=b'mock test movie'
                raw=json.dumps(trace(mode,game)).encode()
                dig=hashlib.sha256(movie).hexdigest(); td=hashlib.sha256(raw).hexdigest()
                def next_clip(path,version):
                    path.write_bytes(movie); path.with_suffix('.json').write_bytes(raw)
                    return {'empty':False,'bytes':len(movie),'id':'test','sha256':dig,'trace_sha256':td,'version':2}
                events=[]
                def ensure_asset(t,path,digest,_):
                    self.assertEqual(t,tag); self.assertEqual(publisher.sha(path),digest)
                    events.append(path.suffix); return len(events)
                def ack(*_):
                    self.assertEqual(events,['.mp4','.json']);events.append('ack')
                route=publisher.recording_route
                with patch.object(publisher,'HOME',Path(tmp)),patch.object(publisher,'private_repo'),patch.object(publisher,'next_clip',next_clip),patch.object(publisher,'release',return_value=None),patch.object(publisher,'gh') as gh,patch.object(publisher,'recording_route',side_effect=lambda t,s:route(t,s,NOW)),patch.object(publisher,'ensure_asset',ensure_asset),patch.object(publisher,'ack',ack):
                    r=publisher.run()
                    self.assertEqual(r['tag'],tag);self.assertEqual(r['game_id'],game)
                    self.assertEqual(gh.call_args.args[:3],('release','create',tag))
                    self.assertEqual(events,['.mp4','.json','ack'])
    def test_cleanup_scope(self):
        for tag in ['recordings-2026-12','wp-recordings-2026-12']:
            self.assertTrue(names('clip',tag,'a'*64,'b'*64).fullmatch('WutFlow-'+'a'*32+'-'+'b'*16+'.json'))

if __name__=='__main__':unittest.main()
