#!/usr/bin/env python3
"""Owner-only private GitHub release asset relay; no raw data or tokens logged."""
from pathlib import Path
import datetime, hashlib, json, os, shutil, subprocess, sys, tempfile, uuid
from video_queue import next_clip, ack, HOME
REPO='tanawutmalirum29-ux/WutFlow-Learning'
REPO_ID=1515458017
def gh(*args,check=True):
    return subprocess.run(['gh',*args],text=True,capture_output=True,timeout=300,check=check)
def private_repo():
    repo=json.loads(gh('api','repos/'+REPO).stdout)
    if repo.get('id')!=REPO_ID or repo.get('visibility')!='private' or not repo.get('permissions',{}).get('push'):
        raise ValueError('private repository requirement')
def release(tag):
    r=gh('api','repos/'+REPO+'/releases/tags/'+tag,check=False)
    if r.returncode==0:return json.loads(r.stdout)
    if 'HTTP 404' not in r.stderr:raise ValueError('release lookup')
    return None
def sha(path):
    h=hashlib.sha256()
    with path.open('rb') as f:
        for b in iter(lambda:f.read(1024*1024),b''):h.update(b)
    return h.hexdigest()
def ensure_asset(tag,file,expected,tmp):
    private_repo()
    rel=release(tag)
    if not rel:raise ValueError('missing release')
    assets=[a for a in rel['assets'] if a['name']==file.name]
    if len(assets)>1:raise ValueError('duplicate asset')
    if not assets:
        gh('release','upload',tag,str(file),'-R',REPO)
        private_repo();rel=release(tag)
        assets=[a for a in rel['assets'] if a['name']==file.name]
    if len(assets)!=1:raise ValueError('asset receipt')
    item=assets[0]
    if item['state']!='uploaded' or item['size']!=file.stat().st_size:raise ValueError('asset size/state')
    if item.get('digest')!='sha256:'+expected:
        if item.get('digest'):raise ValueError('asset digest')
        with tempfile.TemporaryDirectory(dir=tmp) as td:
            gh('release','download',tag,'-R',REPO,'--pattern',file.name,'--dir',td)
            downloaded=Path(td)/file.name
            if not downloaded.is_file() or sha(downloaded)!=expected:raise ValueError('asset readback')
    return item['id']
def run(synthetic=False):
    private_repo()
    path=Path('/tmp/wutflow-video-'+uuid.uuid4().hex+'.mp4')
    trace=path.with_suffix('.json')
    try:
        m=next_clip(path)
        if m['empty']:return m
        t=json.loads(trace.read_bytes())
        is_test=t.get('settings',{}).get('mode')=='SYNTHETIC_TEST'
        if is_test!=synthetic:raise ValueError('wrong queue class')
        tag=('video-relay-integration-20261229' if synthetic else
             'recordings-'+datetime.datetime.now(datetime.timezone.utc).strftime('%Y-%m'))
        private_repo()
        if release(tag) is None:
            args=['release','create',tag,'-R',REPO,'--title',('Synthetic integration proof (not training)' if synthetic else 'Confirmed private WutFlow recordings'),'--notes',('Synthetic video and trace only.' if synthetic else 'Explicitly shared clips and their session diagnostics; not AI training inputs.'),'--latest=false']
            if synthetic:args.append('--prerelease')
            gh(*args)
        private_repo()
        with tempfile.TemporaryDirectory(dir=HOME) as td:
            tmp=Path(td); stem='WutFlow-'+m['sha256'][:32]
            movie=tmp/(stem+'.mp4')
            # Include the trace hash so two reports for identical media cannot
            # overwrite one another; the name still groups them together.
            report=tmp/(stem+'-'+m['trace_sha256'][:16]+'.json')
            shutil.copyfile(path,movie);shutil.copyfile(trace,report)
            os.chmod(movie,0o600);os.chmod(report,0o600)
            one=ensure_asset(tag,movie,m['sha256'],tmp)
            two=ensure_asset(tag,report,m['trace_sha256'],tmp)
            private_repo()
            ack(m['id'],m['sha256'],m['trace_sha256'])
        return {'empty':False,'stored':True,'bytes':m['bytes'],'sha256':m['sha256'],'trace_sha256':m['trace_sha256'],'tag':tag,'video_asset':one,'trace_asset':two,'synthetic':synthetic}
    finally:
        path.unlink(missing_ok=True);trace.unlink(missing_ok=True)
if __name__=='__main__':
    try:
        print(json.dumps(run('--synthetic' in sys.argv[1:])))
    except Exception as e:
        print('Video publication blocked:',type(e).__name__,file=sys.stderr);sys.exit(1)
