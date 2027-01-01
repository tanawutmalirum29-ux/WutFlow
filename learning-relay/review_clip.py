#!/usr/bin/env python3
"""Read only an explicitly requested game's private Cloudflare clips.
No upload, delete, acknowledgement, public URL, or automatic training.
"""
import argparse, hashlib, json, os, re, subprocess, tempfile, urllib.error, urllib.parse
from pathlib import Path
BASE='https://wutflow-learning-inbox.tanawutmalirum29.workers.dev/review/v2/video/'
ID=re.compile(r'^[a-f0-9]{32}$'); HASH=re.compile(r'^[a-f0-9]{64}$')
CHUNK=8*1048576
def read_token(path):
    p=Path(path)
    if not p.is_file() or p.stat().st_mode&0o077: raise ValueError('private read-token file required')
    value=p.read_text().strip()
    if not 32<=len(value)<=180 or any(c.isspace() for c in value):raise ValueError('invalid read token')
    return value

def get(game,route,token,max_bytes):
    # curl works on managed/cloud computers with their configured HTTPS proxy.
    # Bearer secret goes via stdin, not process arguments or logs.
    url=BASE+game+'/'+route
    with tempfile.TemporaryDirectory() as tmp:
        body=Path(tmp)/'body';headers=Path(tmp)/'headers'
        args=['curl','-sS','--no-location','--max-time','60','--max-filesize',str(max_bytes),
              '-D',str(headers),'-o',str(body),'-w','%{http_code}','--config','-',url]
        config='header = '+json.dumps('Authorization: Bearer '+token)+'\n'
        result=subprocess.run(args,input=config,text=True,capture_output=True,check=True)
        code=int(result.stdout)
        if code!=200:raise urllib.error.HTTPError(url,code,'review request rejected',None,None)
        b=body.read_bytes()
        if len(b)>max_bytes:raise ValueError('response exceeds protocol bound')
        from email.parser import Parser
        # Proxies may prepend an HTTP CONNECT header block; use the final one.
        blocks=headers.read_text().strip().split('\n\n')
        h=Parser().parsestr(blocks[-1].partition('\n')[2])
        return b,h

def items(game,token,getter=None):
    getter=getter or get
    cursor=None;seen=set()
    while True:
        path='list'+('?' + urllib.parse.urlencode({'cursor':cursor}) if cursor else '')
        data=json.loads(getter(game,path,token,512*1024)[0])
        for m in data['items']:
            if m['game_id']!=game or not ID.fullmatch(m['id']) or m['state']!='queued' or m['id'] in seen:raise ValueError('review metadata')
            seen.add(m['id']);yield m
        cursor=data['next_cursor']
        if cursor is None:break
        if not re.fullmatch(r'\d{1,16}:[a-f0-9]{32}',cursor):raise ValueError('invalid cursor')

def aim_drill_info(trace):
    events=trace.get('events',[])
    rows=[e['data'] for e in events if 'aim_drill' in e.get('data',{}) or
          'aim_lesson' in e.get('data',{}).get('capture_settings',{})]
    if not rows:return None
    if len(events)!=1:raise ValueError('aim sessions')
    data=rows[0];report=data.get('aim_drill',{})
    if (not report or report.get('session_id')!=data.get('session_id') or report.get('game_id')!='pool'
            or report.get('stage') not in ('BALL','POCKET') or report['stage']!=data['capture_settings'].get('aim_lesson')
            or report['rounds']!=report['omitted']+len(report['attempts']) or 'training' in data or data['shot_count']
            or any(e['kind']!='ROTATE' for e in data['lab_control']['events'])):
        raise ValueError('aim drill mismatch')
    summary={k:report[k] for k in ('session_id','stage','repetitions','rounds','locked','aligned','failed','cancelled')}
    return dict(summary,aim=data['lab_control'].get('aim'))


def training_info(trace):
    reports=[e['data'] for e in trace.get('events',[]) if 'training' in e.get('data',{})]
    if not reports:
        if any(e.get('data',{}).get('capture_settings',{}).get('learning_role')=='TRAIN' for e in trace.get('events',[])):
            raise ValueError('missing training report')
        return None
    if len(trace['events'])!=1:raise ValueError('training events')
    data=reports[0];t=data['training'];session=data['session_id']
    if (data.get('source')!='screen' or data['capture_settings'].get('learning_role')!='TRAIN'
            or t['role']!='TRAIN' or t['game_id']!='pool' or t['schema']!=1 or t['session_id']!=session):
        raise ValueError('training session')
    raw=t['checkpoint'].encode('utf-8')
    if len(raw)!=t['checkpoint_bytes'] or len(raw)>72*1024 or hashlib.sha256(raw).hexdigest()!=t['checkpoint_sha256']:
        raise ValueError('training checkpoint integrity')
    state=json.loads(raw)
    if state['session_id']!=session or state['winner']['id']!=t['winner'] or state['generation']!=t['generation']:
        raise ValueError('training checkpoint mismatch')
    result={k:t[k] for k in ('session_id','shots','winner','generation','checkpoint_sha256')}
    if data['capture_settings'].get('training_drill')=='SOLO':result['drill']='SOLO'
    aim=data.get('lab_control',{}).get('aim')
    if aim is not None:result['aim']=aim
    return result

def download(game,token,m,directory,getter=None):
    getter=getter or get
    for k in ['sha256','trace_sha256']:
        if not HASH.fullmatch(m[k]):raise ValueError('invalid hash')
    n=m['bytes'];count=m['chunk_count'];ident=m['id']
    if type(n)!=int or n<32 or count!=(n+CHUNK-1)//CHUNK:raise ValueError('length')
    directory=Path(directory)
    directory.mkdir(mode=0o700,parents=True,exist_ok=True)
    if directory.stat().st_mode&0o077:raise ValueError('use a private directory (0700)')
    mp4=directory/(ident+'.mp4');trace=directory/(ident+'.json')
    if mp4.exists() or trace.exists():raise ValueError('destination already exists')
    with tempfile.TemporaryDirectory(dir=directory) as tmp:
        t=Path(tmp); movie=t/'movie.mp4'; side=t/'trace.json';digest=hashlib.sha256()
        with movie.open('wb') as out:
            for i in range(count):
                size=min(CHUNK,n-i*CHUNK);b,h=getter(game,f'{ident}/chunk/{i}',token,size)
                if len(b)!=size or hashlib.sha256(b).hexdigest()!=h.get('X-Chunk-SHA256'):raise ValueError('chunk integrity')
                digest.update(b);out.write(b)
        if movie.stat().st_size!=n or digest.hexdigest()!=m['sha256']:raise ValueError('video integrity')
        b,h=getter(game,ident+'/trace',token,m['trace_bytes'])
        if len(b)!=m['trace_bytes'] or hashlib.sha256(b).hexdigest()!=m['trace_sha256'] or h.get('X-Trace-SHA256')!=m['trace_sha256']:raise ValueError('trace integrity')
        j=json.loads(b);settings=j['settings'];mode=settings.get('mode');g=settings.get('game_id')
        if (game=='pool' and (g!='pool' or mode!='POOL_REPLAY')) or (game=='gardenscapes' and (g!='gardenscapes' or mode!='WG_SESSION')) or (game=='wb' and (g!='wb' or mode!='OBSERVE')) or (game=='hayday' and (g not in (None,'hayday') or mode in ('POOL_REPLAY','WG_SESSION','SYNTHETIC_TEST'))):raise ValueError('game mismatch')
        training=training_info(j) if game=='pool' else None
        aim=aim_drill_info(j) if game=='pool' else None
        side.write_bytes(b)
        probe=subprocess.run(['ffprobe','-v','error','-protocol_whitelist','file,pipe','-show_entries','format=format_name,duration:stream=codec_type','-of','json',str(movie)],capture_output=True,check=True,timeout=30)
        meta=json.loads(probe.stdout)
        if 'mp4' not in meta['format']['format_name'].split(',') or float(meta['format']['duration'])<=0 or not any(x['codec_type']=='video' for x in meta['streams']):raise ValueError('not playable')
        os.chmod(movie,0o600);os.chmod(side,0o600);movie.rename(mp4);side.rename(trace)
    result={'game':game,'id':ident,'video':str(mp4),'trace':str(trace),'sha256':m['sha256'],'trace_sha256':m['trace_sha256']}
    if training:result['training']=training
    if aim:result['aim_drill']=aim
    return result

def main():
    p=argparse.ArgumentParser();p.add_argument('--game',choices=['hayday','pool','gardenscapes','wb'],required=True);p.add_argument('--token-file',required=True)
    subs=p.add_subparsers(dest='operation',required=True);subs.add_parser('list');sub=subs.add_parser('download');sub.add_argument('id');sub.add_argument('--directory',required=True)
    args=p.parse_args();token=read_token(args.token_file)
    if args.operation=='list':
        for item in items(args.game,token):print(json.dumps(item),flush=True)
    else:
        if not ID.fullmatch(args.id):raise ValueError('invalid clip ID')
        target=next((m for m in items(args.game,token) if m['id']==args.id),None)
        if target is None:raise ValueError('clip not found in selected game')
        print(json.dumps(download(args.game,token,target,args.directory)))
if __name__=='__main__':
    try:main()
    except Exception as e:
        print('Review failed: '+type(e).__name__,file=__import__('sys').stderr);raise SystemExit(1)
