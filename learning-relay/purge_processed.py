#!/usr/bin/env python3
"""Delete only consumed private assets after a verified fix/training release.
Caller must already have verified the real release/signature. Never during intake.
The durable receipt contains hashes, asset names and fix references, no raw media.
"""
import base64,datetime,hashlib,json,re,sys,tempfile
from pathlib import Path
from video_publish import private_repo,release,gh,sha,REPO,HOME
SOURCE='tanawutmalirum29-ux/WutFlow'
SHA=re.compile(r'^[a-f0-9]{64}$'); COMMIT=re.compile(r'^[a-f0-9]{40}$')
def names(kind,tag,digest,trace):
    if kind=='crop' and re.fullmatch(r'learning-crops-\d{4}-\d{2}',tag) and SHA.fullmatch(digest) and trace=='-':
        return re.compile(re.escape('crop-'+digest+'.json')+'$')
    if kind=='clip' and re.fullmatch(r'(?:wp-)?recordings-\d{4}-\d{2}',tag) and SHA.fullmatch(digest) and SHA.fullmatch(trace):
        return re.compile(re.escape('WutFlow-'+digest[:32]+'-'+trace[:16])+r'\.(mp4|json|manifest\.json|part\d+)$')
    raise ValueError('scope')
def check_release(fix,proof):
    match=re.fullmatch(r'(APK|AI) (\d+\.\d+\.\d+)',proof)
    if not COMMIT.fullmatch(fix) or not match:raise ValueError('verified release evidence required')
    comparison=json.loads(gh('api','repos/'+SOURCE+'/compare/'+fix+'...main').stdout)
    if comparison.get('status') not in ('ahead','identical'):raise ValueError('fix not in main')
    typ,version=match.groups()
    if typ=='APK':
        r=json.loads(gh('api','repos/'+SOURCE+'/releases/tags/v'+version).stdout)
        if r.get('draft') or r.get('prerelease') or not any(x['name']=='WutFlow-'+version+'.apk' and x['state']=='uploaded' for x in r['assets']):raise ValueError('release unavailable')
    else:
        path='repos/'+SOURCE+'/contents/wutflow-vision/releases/'+version+'/'
        meta=json.loads(gh('api',path+'manifest.json?ref='+fix).stdout)
        if json.loads(base64.b64decode(meta['content'])).get('ai_version')!=version:raise ValueError('AI snapshot absent')
        gh('api',path+'manifest.sig?ref='+fix)
def download(tag,item,tmp):
    private_repo()
    gh('release','download',tag,'-R',REPO,'--pattern',item['name'],'--dir',str(tmp))
    f=tmp/item['name']
    if not f.is_file() or f.stat().st_size!=item['size']:raise ValueError('asset readback')
    return f
def check_hash(tag,item,expected,tmp):
    if item.get('digest')=='sha256:'+expected:return
    if item.get('digest'):raise ValueError('asset digest')
    if sha(download(tag,item,tmp))!=expected:raise ValueError('asset digest readback')
def exact_media(kind,tag,digest,trace,assets):
    with tempfile.TemporaryDirectory(dir=HOME) as td:
        tmp=Path(td)
        if kind=='crop':
            if len(assets)!=1:raise ValueError('crop asset count')
            check_hash(tag,assets[0],digest,tmp);return
        by_suffix={x['name'].split('.')[-1]:x for x in assets if not x['name'].endswith('.manifest.json')}
        if 'json' not in by_suffix:raise ValueError('session trace absent')
        check_hash(tag,by_suffix['json'],trace,tmp)
        if 'mp4' in by_suffix:
            if len(assets)!=2:raise ValueError('unexpected group')
            check_hash(tag,by_suffix['mp4'],digest,tmp);return
        manifests=[x for x in assets if x['name'].endswith('.manifest.json')]
        if len(manifests)!=1:raise ValueError('manifest absent')
        mf=json.loads(download(tag,manifests[0],tmp).read_bytes())
        if mf.get('sha256')!=digest or len(mf['parts'])+2!=len(assets):raise ValueError('split media mismatch')
        by_name={x['name']:x for x in assets}
        for part in mf['parts']:
            item=by_name[part['name']]
            if item['size']!=part['bytes']:raise ValueError('part size')
            check_hash(tag,item,part['sha256'],tmp)
        if sum(x['bytes'] for x in mf['parts'])!=mf['bytes']:raise ValueError('part lengths')
def run(kind,tag,digest,trace,fix,proof):
    pattern=names(kind,tag,digest,trace)
    private_repo();check_release(fix,proof)
    rel=release(tag)
    if not rel:raise ValueError('private release missing')
    current=[x for x in rel['assets'] if pattern.fullmatch(x['name'])]
    record={'schema':1,'kind':kind,'tag':tag,'sha256':digest,'trace_sha256':trace,'fix_commit':fix,'verified_release':proof}
    key=hashlib.sha256((kind+'|'+tag+'|'+digest+'|'+trace+'|'+fix).encode()).hexdigest()
    path='processed-receipts/'+key+'.json'
    existing=gh('api','repos/'+REPO+'/contents/'+path,check=False)
    if existing.returncode:
        if 'HTTP 404' not in existing.stderr:raise ValueError('receipt lookup')
        if not current:raise ValueError('no exact media matched')
        exact_media(kind,tag,digest,trace,current)
        record.update(assets=[{'id':x['id'],'name':x['name'],'digest':x.get('digest'),'size':x['size']} for x in current],
                      processed_at=datetime.datetime.now(datetime.timezone.utc).isoformat())
        data=base64.b64encode(json.dumps(record,separators=(',',':')).encode()).decode()
        private_repo();gh('api','--method','PUT','repos/'+REPO+'/contents/'+path,'-f','message=Record verified media processing receipt','-f','content='+data)
        saved=json.loads(gh('api','repos/'+REPO+'/contents/'+path).stdout)
        if json.loads(base64.b64decode(saved['content']))!=record:raise ValueError('receipt readback')
    else:
        old=json.loads(base64.b64decode(json.loads(existing.stdout)['content']))
        if any(old.get(k)!=v for k,v in record.items()):raise ValueError('receipt conflict')
        record=old
    allowed={x['id']:x for x in record['assets']}
    for item in current:
        prior=allowed.get(item['id'])
        if not prior or any(prior[k]!=item.get(k) for k in ('name','digest','size')):raise ValueError('asset changed after receipt')
    for item in current:
        private_repo();gh('api','--method','DELETE','repos/'+REPO+'/releases/assets/'+str(item['id']))
    private_repo();after=release(tag)
    if any(pattern.fullmatch(x['name']) for x in after['assets']):raise ValueError('deletion unverified')
    return {'removed':len(current),'receipt':path}
if __name__=='__main__':
    try:print(json.dumps(run(*sys.argv[1:])))
    except Exception as e:print('Retention blocked:',type(e).__name__,file=sys.stderr);sys.exit(1)
