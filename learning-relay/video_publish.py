#!/usr/bin/env python3
"""Owner-only private GitHub release asset relay; no raw data or tokens logged."""
from pathlib import Path
import datetime, hashlib, json, os, shutil, subprocess, sys, tempfile, uuid
from video_queue import next_clip, ack, HOME
REPO='tanawutmalirum29-ux/WutFlow-Learning'
REPO_ID=1515458017
# GitHub individual release asset limit is <2 GiB. Split only at that platform boundary.
ASSET_PART=1_900_000_000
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
def recording_route(trace, synthetic=False, now=None):
    """Only accept the two known game namespaces; legacy WF lacked game_id."""
    settings=trace.get('settings')
    if not isinstance(settings,dict):raise ValueError('trace settings')
    game=settings.get('game_id')
    mode=settings.get('mode')
    if synthetic:
        if mode!='SYNTHETIC_TEST' or game not in (None,'hayday'):raise ValueError('wrong queue class')
        return ('video-relay-large-integration-20261229','Synthetic integration proof (not training)')
    if mode=='SYNTHETIC_TEST':raise ValueError('wrong queue class')
    month=(now or datetime.datetime.now(datetime.timezone.utc)).strftime('%Y-%m')
    if game=='pool':
        if mode!='POOL_REPLAY':raise ValueError('wrong WP mode')
        return ('wp-recordings-'+month,'Confirmed private WP learning recordings')
    if game not in (None,'hayday') or mode=='POOL_REPLAY':raise ValueError('unknown game/mode')
    return ('recordings-'+month,'Confirmed private WF recordings')

def run(synthetic=False):
    private_repo()
    spool=HOME/'video-spool';spool.mkdir(mode=0o700,exist_ok=True)
    if os.stat(spool).st_mode&0o077:raise ValueError('private spool permissions')
    path=spool/('wutflow-video-'+uuid.uuid4().hex+'.mp4')
    trace=path.with_suffix('.json')
    try:
        m=next_clip(path,2)
        if m['empty']:return m
        if m.get('cleanup'):
            # Server enters cleanup only after the owner verified every asset
            # and submitted both exact digests. Finish interrupted deletion.
            private_repo();ack(m['id'],m['sha256'],m['trace_sha256'],m['version'])
            return {'empty':False,'stored':True,'cleanup_only':True,'sha256':m['sha256']}
        t=json.loads(trace.read_bytes())
        tag,title=recording_route(t,synthetic)
        private_repo()
        if release(tag) is None:
            args=['release','create',tag,'-R',REPO,'--title',title,'--notes',('Synthetic video and trace only.' if synthetic else 'Explicitly shared clips and their session diagnostics; not AI training inputs.'),'--latest=false']
            if synthetic:args.append('--prerelease')
            gh(*args)
        private_repo()
        with tempfile.TemporaryDirectory(dir=HOME) as td:
            tmp=Path(td); stem='WutFlow-'+m['sha256'][:32]+'-'+m['trace_sha256'][:16]
            report=tmp/(stem+'.json')
            shutil.copyfile(trace,report);os.chmod(report,0o600)
            ids=[]
            if m['bytes']<2*1024**3:
                movie=tmp/(stem+'.mp4')
                # Rename in a private temp directory if possible; avoid a
                # second full-size copy on systems with limited space.
                try:os.link(path,movie)
                except OSError:shutil.copyfile(path,movie)
                os.chmod(movie,0o600)
                ids.append(ensure_asset(tag,movie,m['sha256'],tmp));movie.unlink()
            else:
                manifest={'schema':1,'sha256':m['sha256'],'bytes':m['bytes'],'format':'mp4','parts':[]}
                with path.open('rb') as f:
                    index=1
                    while True:
                        part=tmp/(stem+f'.part{index:04d}')
                        size=0; digest=hashlib.sha256()
                        with part.open('wb') as out:
                            while size<ASSET_PART:
                                data=f.read(min(1024*1024,ASSET_PART-size))
                                if not data:break
                                out.write(data);digest.update(data);size+=len(data)
                        if not size:part.unlink();break
                        os.chmod(part,0o600)
                        ids.append(ensure_asset(tag,part,digest.hexdigest(),tmp))
                        manifest['parts'].append({'name':part.name,'bytes':size,'sha256':digest.hexdigest()})
                        part.unlink();index+=1
                if sum(x['bytes'] for x in manifest['parts'])!=m['bytes']:raise ValueError('parts length')
                item=tmp/(stem+'.manifest.json')
                item.write_text(json.dumps(manifest,separators=(',',':')))
                ids.append(ensure_asset(tag,item,sha(item),tmp));item.unlink()
            two=ensure_asset(tag,report,m['trace_sha256'],tmp)
            private_repo()
            ack(m['id'],m['sha256'],m['trace_sha256'],m['version'])
        return {'empty':False,'stored':True,'bytes':m['bytes'],'sha256':m['sha256'],'trace_sha256':m['trace_sha256'],'tag':tag,'game_id':('pool' if tag.startswith('wp-recordings-') else 'hayday'),'video_assets':ids,'trace_asset':two,'synthetic':synthetic}
    finally:
        path.unlink(missing_ok=True);trace.unlink(missing_ok=True)
if __name__=='__main__':
    try:
        print(json.dumps(run('--synthetic' in sys.argv[1:])))
    except Exception as e:
        print('Video publication blocked:',type(e).__name__,file=sys.stderr);sys.exit(1)
