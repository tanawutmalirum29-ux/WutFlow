import unittest,json,subprocess,sqlite3
from pathlib import Path
from unittest.mock import patch
import review_cloudflare_login as c
class LoginReaderTests(unittest.TestCase):
    def test_only_game_and_read_commands(self):
        a=c.Reader('a'*32); calls=[];ident='b'*32
        def run(args):
            calls.append(args)
            if args[:2]==['d1','execute']:
                sql=args[-1];self.assertTrue(sql.startswith('SELECT '));self.assertIn("json_extract(trace,'$.settings.game_id')='pool'",sql)
                if 'p.bytes' in sql:return json.dumps([{'success':True,'results':[{'bytes':3,'sha256':'c'*64}]}]).encode()
                return json.dumps([{'success':True,'results':[{'id':ident,'source':'screen','arrived':123,'state':'queued'}]}]).encode()
            self.assertEqual(args[:3],['r2','object','get']);self.assertEqual(args[3],f'wutflow-video-staging/staged/{ident}/0');Path(args[-1]).write_bytes(b'abc');return b''
        with patch.object(a,'run',side_effect=run):
            self.assertEqual(json.loads(a.get('pool','list',None,500)[0])['items'][0]['game_id'],'pool')
            self.assertEqual(a.get('pool',ident+'/chunk/0',None,3)[0],b'abc')
            with self.assertRaises(ValueError):a.get('pool',ident+'/ack',None,1)
            with self.assertRaises(ValueError):a.select('DELETE FROM large_videos')
            with self.assertRaises(ValueError):a.select('SELECT 1; DELETE FROM large_videos')
    def test_wb_scope_isolated_from_all_other_games(self):
        db=sqlite3.connect(':memory:')
        db.execute('CREATE TABLE clips(trace TEXT)')
        for game,mode in [('wb','OBSERVE'),('wb','SYNTHETIC_TEST'),('pool','POOL_REPLAY'),('gardenscapes','WG_SESSION'),('hayday','SCAN')]:
            db.execute('INSERT INTO clips VALUES (?)',(json.dumps({'settings':{'game_id':game,'mode':mode}}),))
        for game in ['wb','pool','gardenscapes','hayday']:
            rows=db.execute("SELECT json_extract(trace,'$.settings.game_id') FROM clips WHERE "+c.game_filter(game)).fetchall()
            self.assertEqual(rows,[(game,)])
        db.close()
    def test_cleanup_exact_reviewed_clip_and_not_other_game(self):
        a=c.Reader('a'*32); db=sqlite3.connect(':memory:');db.row_factory=sqlite3.Row
        db.executescript(Path(__file__).with_name('video-large-schema.sql').read_text())
        ids={'pool':'b'*32,'hayday':'c'*32};digest='d'*64;trace_digest='e'*64;objects=set()
        for game,ident in ids.items():
            trace=json.dumps({'settings':{'game_id':game,'mode':'POOL_REPLAY' if game=='pool' else 'SCAN'}})
            if game=='pool':
                trace=json.dumps({**json.loads(trace),'events':[{'data':{'training':{'schema':1}}}]})
                objects.add(f'wutflow-video-staging/staged/{ident}/trace.json')
            db.execute("INSERT INTO large_videos(id,token_hash,sha256,bytes,duration_ms,trace,trace_sha256,trace_bytes,chunk_count,day,source_day,arrived,expires,state) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,'queued')",(ident,'f'*64,digest,64,100,trace,trace_digest,len(trace),1,'d','d',0,0))
            db.execute('INSERT INTO large_video_parts VALUES(?,?,?,?)',(ident,0,64,digest));objects.add(f'wutflow-video-staging/staged/{ident}/0')
        def run(args):
            if args[:2]==['d1','execute']:
                rows=[dict(r) for r in db.execute(args[-1])];return json.dumps([{'success':True,'results':rows}]).encode()
            if args[:3]==['r2','object','delete']:objects.discard(args[3]);return b''
            if args[:3]==['r2','object','get']:
                if args[3] not in objects:raise subprocess.CalledProcessError(1,args,stderr=b'Object not found')
                Path(args[-1]).write_bytes(b'data');return b''
            raise AssertionError(args)
        with patch.object(a,'run',side_effect=run):
            self.assertTrue(json.loads(a.get('pool','list',None,4096)[0])['items'][0]['has_training'])
            with self.assertRaises(ValueError):a.cleanup('pool',ids['hayday'],digest,trace_digest,'done')
            self.assertEqual(len(objects),3)
            with self.assertRaises(ValueError):a.cleanup('pool',ids['pool'],'a'*64,trace_digest,'done')
            self.assertEqual(len(objects),3)
            result=a.cleanup('pool',ids['pool'],digest,trace_digest,'verified job');self.assertTrue(result['trace_removed'])
            self.assertEqual(len(objects),1);self.assertEqual(db.execute("SELECT state FROM large_videos WHERE id=?",(ids['hayday'],)).fetchone()[0],'queued')
            self.assertTrue(a.cleanup('pool',ids['pool'],digest,trace_digest,'done')['already_closed'])
            aim='a'*32
            doc=json.dumps(dict(settings=dict(game_id='pool',mode='POOL_REPLAY'),
                                events=[dict(data=dict(aim_drill=dict(schema=1,stage='POCKET')))]))
            db.execute("INSERT INTO large_videos(id,token_hash,sha256,bytes,duration_ms,trace,trace_sha256,trace_bytes,chunk_count,day,source_day,arrived,expires,state) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,'queued')",
                       (aim,'f'*64,digest,64,100,doc,trace_digest,len(doc),1,'d','d',0,0))
            objects.update(f'wutflow-video-staging/staged/{aim}/{k}' for k in ('0','trace.json'))
            row=json.loads(a.get('pool','list',None,4096)[0])['items'][0]
            self.assertEqual('POCKET',row['aim_stage'])
            self.assertFalse(row['has_training'])
            self.assertTrue(a.cleanup('pool',aim,digest,trace_digest,'done')['trace_removed'])
            self.assertEqual(len(objects),1)
        db.close()
if __name__=='__main__':unittest.main()
