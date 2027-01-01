#!/usr/bin/env python3
"""Read selected WutFlow game with the reviewer's own Cloudflare CLI login.
No manual token, secret extraction or upload. Normal review is read-only.
Cleanup is explicit, exact-ID/hash and only after the requested work is complete.
Wrangler must already authenticate to the correct owner account.
"""
import argparse,json,os,re,subprocess,tempfile,urllib.parse,time
from pathlib import Path
import review_clip as r
DB='wutflow-learning-inbox';BUCKET='wutflow-video-staging'
HEX32=re.compile(r'^[a-f0-9]{32}$')

def game_filter(game):
    if game=='pool':return "json_extract(trace,'$.settings.game_id')='pool' AND json_extract(trace,'$.settings.mode')='POOL_REPLAY'"
    if game=='gardenscapes':return "json_extract(trace,'$.settings.game_id')='gardenscapes' AND json_extract(trace,'$.settings.mode')='WG_SESSION'"
    if game=='wb':return "json_extract(trace,'$.settings.game_id')='wb' AND json_extract(trace,'$.settings.mode')='OBSERVE'"
    if game=='hayday':return "COALESCE(json_extract(trace,'$.settings.game_id'),'hayday')='hayday' AND COALESCE(json_extract(trace,'$.settings.mode'),'') NOT IN ('POOL_REPLAY','WG_SESSION','SYNTHETIC_TEST')"
    raise ValueError('unknown game')

class Reader:
    def __init__(self,account,cli=None):
        if not HEX32.fullmatch(account):raise ValueError('select verified Cloudflare account ID from wrangler whoami')
        self.cli=cli or ['npx','--yes','wrangler@4.177.0']
        self.env={**os.environ,'CLOUDFLARE_ACCOUNT_ID':account,'WRANGLER_HIDE_BANNER':'true','WRANGLER_SEND_METRICS':'false'}
    def run(self,args):
        # No credentials are extracted from Wrangler or sent to other services.
        p=subprocess.run(self.cli+args,capture_output=True,env=self.env,timeout=120,check=True)
        return p.stdout
    def _sql(self,sql):
        if ';' in sql:raise ValueError('one statement only')
        data=json.loads(self.run(['d1','execute',DB,'--remote','--json','--command',sql]))
        if not isinstance(data,list) or len(data)!=1 or data[0].get('success') is not True:raise ValueError('D1 query failed')
        return data[0]
    def select(self,sql):
        if not sql.startswith('SELECT '):raise ValueError('only SELECT allowed')
        return self._sql(sql)['results']
    def get(self,game,route,unused,max_bytes):
        # Reuse the same exact-hash downloader and pagination as scoped review.
        filt=game_filter(game)
        if route=='list' or route.startswith('list?'):
            q=urllib.parse.parse_qs(urllib.parse.urlsplit(route).query);cursor=q.get('cursor',[None])[0]
            time=9007199254740991;ident='f'*32
            if cursor:
                m=re.fullmatch(r'(\d{1,16}):([a-f0-9]{32})',cursor)
                if not m:raise ValueError('cursor')
                time=int(m[1]);ident=m[2]
            rows=self.select(f"SELECT id,sha256,bytes,duration_ms,chunk_count,trace_sha256,trace_bytes,state,arrived,json_extract(trace,'$.events[0].data.training.schema') AS training_schema,json_extract(trace,'$.events[0].data.aim_drill.stage') AS aim_stage,json_array_length(trace,'$.events') AS records, CASE WHEN (SELECT COUNT(DISTINCT coalesce(json_extract(value,'$.data.source'),'')) FROM json_each(trace,'$.events'))>1 THEN 'mixed' ELSE json_extract(trace,'$.events[0].data.source') END AS source FROM large_videos WHERE state='queued' AND ({filt}) AND (arrived<{time} OR (arrived={time} AND id<'{ident}')) ORDER BY arrived DESC,id DESC LIMIT 101")
            items=[]
            for row in rows[:100]:
                training=row.pop('training_schema',None)
                if game!='pool' or not row.get('aim_stage'):row.pop('aim_stage',None)
                if game=='pool':row['has_training']=training==1
                row['game_id']=game;row['source']=row['source'] if game=='pool' and row['source'] in ('screen','observation','simulator','mixed') else ('screen' if game in ('hayday','gardenscapes','wb') else 'unknown');items.append(row)
            last=items[-1] if items else None
            return json.dumps({'items':items,'next_cursor':f"{last['arrived']}:{last['id']}" if len(rows)>100 else None}).encode(),{}
        m=re.fullmatch(r'([a-f0-9]{32})/(trace|chunk/(\d{1,10}))',route)
        if not m:raise ValueError('route')
        ident,kind,index=m.groups()
        if kind=='trace':
            rows=self.select(f"SELECT trace,trace_sha256 FROM large_videos WHERE state='queued' AND id='{ident}' AND ({filt})")
            if len(rows)!=1:raise ValueError('clip not found in requested game')
            b=rows[0]['trace'].encode('utf-8');h={'X-Trace-SHA256':rows[0]['trace_sha256']}
        else:
            n=int(index);rows=self.select(f"SELECT p.bytes,p.sha256 FROM large_video_parts p JOIN large_videos v ON v.id=p.video_id WHERE v.state='queued' AND v.id='{ident}' AND p.idx={n} AND ({filt})")
            if len(rows)!=1 or rows[0]['bytes']>max_bytes:raise ValueError('chunk not found or wrong length')
            with tempfile.TemporaryDirectory() as d:
                p=Path(d)/'part';self.run(['r2','object','get',f'{BUCKET}/staged/{ident}/{n}','--remote','--file',str(p)])
                if p.stat().st_size!=rows[0]['bytes']:raise ValueError('part length')
                b=p.read_bytes();h={'X-Chunk-SHA256':rows[0]['sha256']}
        if len(b)>max_bytes:raise ValueError('response exceeds expected size')
        return b,h


    def cleanup(self,game,ident,sha,trace_sha,proof):
        # The user authorizes deletion of the reviewed clip after the assigned
        # job is complete. Do not call this at intake or during failed analysis.
        if not r.ID.fullmatch(ident) or not r.HASH.fullmatch(sha) or not r.HASH.fullmatch(trace_sha):raise ValueError('exact clip ID and both hashes required')
        if not proof.strip():raise ValueError('completed job evidence required')
        filt=game_filter(game)
        exact=f"id='{ident}' AND sha256='{sha}' AND trace_sha256='{trace_sha}'"
        rows=self.select(f"SELECT id,state,chunk_count,coalesce(json_extract(trace,'$.events[0].data.training.schema'),json_extract(trace,'$.events[0].data.aim_drill.schema')) AS training_schema FROM large_videos WHERE {exact} AND state IN ('queued','cleanup') AND ({filt})")
        if len(rows)!=1:
            old=self.select(f"SELECT state FROM large_videos WHERE {exact} AND state='stored' AND trace IS NULL")
            if len(old)==1:return {'id':ident,'closed':True,'already_closed':True}
            raise ValueError('clip or game/hash mismatch')
        count=rows[0]['chunk_count']
        if type(count)!=int or count<1:raise ValueError('invalid chunk count')
        # Start cleanup before deleting parts. Keep the original trace in D1
        # until completion, so an interrupted job is resumable by exact game.
        self._sql(f"UPDATE large_videos SET state='cleanup' WHERE {exact} AND state='queued' AND ({filt})")
        checked=self.select(f"SELECT state FROM large_videos WHERE {exact} AND state='cleanup' AND ({filt})")
        if len(checked)!=1:raise ValueError('cleanup state changed')
        from itertools import chain
        extra=('trace.json',) if game=='pool' and rows[0]['training_schema']==1 else ()
        for i in chain(range(count),extra):
            key=f'{BUCKET}/staged/{ident}/{i}'
            self.run(['r2','object','delete',key,'--remote'])
            # Verify the object no longer exists. A generic auth or network
            # failure is not proof of deletion. Never print raw stderr.
            with tempfile.TemporaryDirectory() as d:
                try:self.run(['r2','object','get',key,'--remote','--file',str(Path(d)/'check')])
                except subprocess.CalledProcessError as e:
                    err=(e.stderr or b'').decode('utf-8','replace').lower()
                    if not re.search(r'(?:no such key|nosuchkey|object[^\n]*not found|specified key[^\n]*does not exist|the specified object[^\n]*does not exist)',err):raise ValueError('cannot verify R2 deletion') from e
                else:raise ValueError('R2 object still present')
        self._sql(f"DELETE FROM large_video_parts WHERE video_id='{ident}' AND EXISTS(SELECT 1 FROM large_videos WHERE {exact} AND state='cleanup' AND ({filt}))")
        remaining=self.select(f"SELECT COUNT(*) AS n FROM large_video_parts WHERE video_id='{ident}'")
        if remaining!=[{'n':0}]:raise ValueError('parts remain')
        self._sql(f"UPDATE large_videos SET state='stored',trace=NULL,delivered={int(time.time()*1000)} WHERE {exact} AND state='cleanup' AND ({filt})")
        result=self.select(f"SELECT state,trace IS NULL AS trace_removed FROM large_videos WHERE {exact}")
        if result!=[{'state':'stored','trace_removed':1}]:raise ValueError('trace deletion unverified')
        return {'game':game,'id':ident,'closed':True,'parts_removed':count,'trace_removed':True}

def main():
    p=argparse.ArgumentParser();p.add_argument('--game',choices=['hayday','pool','gardenscapes','wb'],required=True);p.add_argument('--account-id',required=True)
    sub=p.add_subparsers(dest='operation',required=True);sub.add_parser('list');d=sub.add_parser('download');d.add_argument('id');d.add_argument('--directory',required=True)
    clean=sub.add_parser('cleanup');clean.add_argument('id');clean.add_argument('--sha256',required=True);clean.add_argument('--trace-sha256',required=True);clean.add_argument('--job-complete',required=True,help='Completed task evidence, e.g. verified commit/test or completed analysis reference')
    a=p.parse_args();reader=Reader(a.account_id)
    if a.operation=='list':
        for m in r.items(a.game,None,reader.get):print(json.dumps(m),flush=True)
    elif a.operation=='cleanup':
        print(json.dumps(reader.cleanup(a.game,a.id,a.sha256,a.trace_sha256,a.job_complete)))
    else:
        if not r.ID.fullmatch(a.id):raise ValueError('invalid clip id')
        m=next((m for m in r.items(a.game,None,reader.get) if m['id']==a.id),None)
        if m is None:raise ValueError('clip not found in requested game')
        print(json.dumps(r.download(a.game,None,m,a.directory,reader.get)))
if __name__=='__main__':
    try:main()
    except Exception as e:
        print('Cloudflare login review failed: '+type(e).__name__,file=__import__('sys').stderr);raise SystemExit(1)
