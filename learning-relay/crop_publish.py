#!/usr/bin/env python3
"""Owner-only confirmed-crop asset relay; raw crop is not committed to git."""
import datetime,json,os,sys,tempfile
from pathlib import Path
import importlib.util
spec=importlib.util.spec_from_file_location("owner_crop_queue",Path(__file__).with_name("queue.py"))
owner=importlib.util.module_from_spec(spec);spec.loader.exec_module(owner)
call,validate,HOME=owner.call,owner.validate,owner.HOME
from video_publish import private_repo,release,gh,ensure_asset,REPO
def run():
    private_repo()
    code,h,raw=call('/admin/v1/next')
    if code==204:return {'empty':True}
    if code!=200:raise ValueError('queue response')
    digest=h.get('x-wutflow-sha256','')
    validate(raw,digest)
    tag='learning-crops-'+datetime.datetime.now(datetime.timezone.utc).strftime('%Y-%m')
    private_repo()
    if release(tag) is None:
        gh('release','create',tag,'-R',REPO,'--title','Confirmed private WutFlow crops','--notes','Pending curator review; raw sources are removed after verified training.','--latest=false')
    with tempfile.TemporaryDirectory(dir=HOME) as td:
        tmp=Path(td);path=tmp/('crop-'+digest+'.json')
        with os.fdopen(os.open(path,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600),'wb') as f:f.write(raw)
        asset=ensure_asset(tag,path,digest,tmp)
    private_repo()
    code,_,result=call('/admin/v1/ack/'+digest,'POST')
    ack=json.loads(result)
    if code!=200 or ack.get('stored') is not True or ack.get('sha256')!=digest:raise ValueError('ack')
    return {'empty':False,'stored':True,'sha256':digest,'bytes':len(raw),'asset':asset,'tag':tag}
if __name__=='__main__':
    try:print(json.dumps(run()))
    except Exception as e:print('Crop publication blocked:',type(e).__name__,file=sys.stderr);sys.exit(1)
