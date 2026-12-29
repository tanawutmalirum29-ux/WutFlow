#!/usr/bin/env python3
"""Verified owner-only video transport; never logs headers or raw content."""
from pathlib import Path
import hashlib, json, os, re, shutil, subprocess, sys, tempfile
HOME=Path(__file__).resolve().parent
TOKEN=HOME/'admin-token'
BASE='https://wutflow-learning-inbox.tanawutmalirum29.workers.dev'
CHUNK=8*1048576
LEGACY_CHUNK=1048576
ID=re.compile(r'^[a-f0-9]{32}$'); HASH=re.compile(r'^[a-f0-9]{64}$')
def call(path,method='GET',digest=None,trace_digest=None):
    token=TOKEN.read_text().strip()
    if len(token)<32 or os.stat(TOKEN).st_mode&0o077:raise ValueError('private credential')
    with tempfile.TemporaryDirectory(dir=HOME) as td:
        d=Path(td)
        args=['curl','-sS','--max-time','45','--no-location','--max-filesize',str(CHUNK),'-w','%{http_code}','-D',str(d/'h'),'-o',str(d/'out'),'-X',method,'--config','-',BASE+path]
        cfg='header = '+json.dumps('Authorization: Bearer '+token)+'\n'
        if digest:cfg+='header = '+json.dumps('X-WutFlow-SHA256: '+digest)+'\n'
        if trace_digest:cfg+='header = '+json.dumps('X-Trace-SHA256: '+trace_digest)+'\n'
        r=subprocess.run(args,input=cfg,text=True,capture_output=True,check=True)
        h={line.split(':',1)[0].lower():line.split(':',1)[1].strip() for line in (d/'h').read_text().splitlines() if ':' in line}
        return int(r.stdout),h,(d/'out').read_bytes() if (d/'out').exists() else b''
def validate(meta,version=2):
    if set(meta)!={'id','sha256','bytes','duration_ms','chunk_count','trace_sha256','trace_bytes','state'} or meta['state'] not in ('queued','cleanup'):raise ValueError('metadata')
    if not ID.fullmatch(meta['id']) or not HASH.fullmatch(meta['sha256']) or type(meta['bytes'])!=int or not 32<=meta['bytes']<=2**53-1:raise ValueError('video bounds')
    if not HASH.fullmatch(meta['trace_sha256']) or type(meta['trace_bytes'])!=int or not 1<=meta['trace_bytes']<=220*1024:raise ValueError('trace bounds')
    if type(meta['duration_ms'])!=int or meta['duration_ms']<=0 or meta['chunk_count']!=(meta['bytes']+(CHUNK if version==2 else LEGACY_CHUNK)-1)//(CHUNK if version==2 else LEGACY_CHUNK):raise ValueError('video length')
def next_clip(path,version=2):
    spool=HOME/'video-spool'
    if path.parent.resolve() not in (Path('/tmp'),spool.resolve()) or not path.name.startswith('wutflow-video-') or path.suffix!='.mp4':raise ValueError('temporary path')
    if path.parent.resolve()==spool.resolve() and (not spool.is_dir() or os.stat(spool).st_mode&0o077):raise ValueError('private spool permissions')
    code,_,body=call(f'/admin/v{version}/video/next')
    if code==204:return {'empty':True}
    if code!=200:raise ValueError(f'queue HTTP {code}')
    meta=json.loads(body);validate(meta,version);digest=hashlib.sha256()
    if meta['state']=='cleanup':return {'empty':False,**meta,'cleanup':True,'version':version}
    chunk=CHUNK if version==2 else LEGACY_CHUNK
    if shutil.disk_usage(path.parent).free<meta['bytes']+32*1048576:raise ValueError('local storage unavailable')
    created=False; trace_created=False; trace_path=path.with_suffix('.json')
    try:
        with os.fdopen(os.open(path,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600),'wb') as f:
            created=True
            for i in range(meta['chunk_count']):
                code,h,b=call(f"/admin/v{version}/video/{meta['id']}/chunk/{i}")
                if code!=200 or len(b)!=min(chunk,meta['bytes']-i*chunk) or hashlib.sha256(b).hexdigest()!=h.get('x-chunk-sha256'):raise ValueError('chunk integrity')
                f.write(b);digest.update(b)
        if path.stat().st_size!=meta['bytes'] or digest.hexdigest()!=meta['sha256']:raise ValueError('full integrity')
        code,h,trace=call(f"/admin/v{version}/video/{meta['id']}/trace")
        if code!=200 or len(trace)!=meta['trace_bytes'] or hashlib.sha256(trace).hexdigest()!=meta['trace_sha256'] or h.get('x-trace-sha256')!=meta['trace_sha256']:raise ValueError('trace integrity')
        report=json.loads(trace)
        if report.get('schema')!=1 or not isinstance(report.get('settings'),dict) or not isinstance(report.get('events'),list):raise ValueError('trace schema')
        with os.fdopen(os.open(trace_path,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600),'wb') as tf:
            trace_created=True;tf.write(trace)
        # ffprobe parses media metadata only, never follows external references.
        r=subprocess.run(['ffprobe','-v','error','-protocol_whitelist','file,pipe','-show_entries','format=format_name,duration:stream=codec_type','-of','json',str(path)],capture_output=True,text=True,timeout=20,check=True)
        report=json.loads(r.stdout)
        if 'mp4' not in report['format']['format_name'].split(',') or float(report['format']['duration'])<=0 or not any(x['codec_type']=='video' for x in report['streams']):raise ValueError('not playable')
        return {'empty':False,**meta,'version':version}
    except Exception:
        if created:path.unlink(missing_ok=True)
        if trace_created:trace_path.unlink(missing_ok=True)
        raise
def ack(id,digest,trace_digest,version=2):
    if not ID.fullmatch(id) or not HASH.fullmatch(digest) or not HASH.fullmatch(trace_digest):raise ValueError('receipt')
    code,_,body=call(f'/admin/v{version}/video/'+id+'/ack','POST',digest,trace_digest)
    j=json.loads(body)
    if code!=200 or j!={'stored':True,'id':id,'sha256':digest,'trace_sha256':trace_digest}:raise ValueError('not acknowledged')
    return j
if __name__=='__main__':
    try:
        if sys.argv[1]=='next':print(json.dumps(next_clip(Path(sys.argv[2]))))
        elif sys.argv[1]=='ack':print(json.dumps(ack(sys.argv[2],sys.argv[3],sys.argv[4])))
        else:raise ValueError('command')
    except Exception as e:
        print('Video queue blocked:',type(e).__name__,file=sys.stderr);sys.exit(1)
