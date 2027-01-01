import {validateAimDrill,validateTraining} from "./wp-practice.mjs";
// Opt-in video uploads have their own short-lived staging session. No public
// read/list route, no GitHub credentials on devices, no automatic upload.
export const VIDEO_CHUNK=8*1048576;
const ID=/^[a-f0-9]{32}$/, HASH=/^[a-f0-9]{64}$/;
export const TRACE_MAX=220*1024;
const EXPIRES=60*60*1000; // idle, not total clip duration
const text=new TextEncoder();
const SCHEMA=["CREATE TABLE IF NOT EXISTS large_videos (\n id TEXT PRIMARY KEY CHECK(length(id)=32),\n token_hash TEXT NOT NULL CHECK(length(token_hash)=64),\n sha256 TEXT NOT NULL CHECK(length(sha256)=64),\n bytes INTEGER NOT NULL CHECK(bytes>=32),\n duration_ms INTEGER NOT NULL CHECK(duration_ms>0),\n trace TEXT, trace_sha256 TEXT NOT NULL, trace_bytes INTEGER NOT NULL,\n chunk_count INTEGER NOT NULL CHECK(chunk_count>0),\n day TEXT NOT NULL, source_day TEXT NOT NULL, arrived INTEGER NOT NULL, expires INTEGER NOT NULL,\n state TEXT NOT NULL CHECK(state IN ('uploading','queued','cleanup','stored','aborting','aborted')),\n delivered INTEGER\n)", "CREATE INDEX IF NOT EXISTS large_video_state ON large_videos(state,arrived)", "CREATE INDEX IF NOT EXISTS large_video_day ON large_videos(day,source_day)", "CREATE TABLE IF NOT EXISTS large_video_parts (\n video_id TEXT NOT NULL REFERENCES large_videos(id) ON DELETE CASCADE,\n idx INTEGER NOT NULL CHECK(idx>=0),\n bytes INTEGER NOT NULL CHECK(bytes>0),\n sha256 TEXT NOT NULL CHECK(length(sha256)=64),\n PRIMARY KEY(video_id,idx)\n)"];
async function bounded(req,max,exact=null){
  const raw=req.headers.get('Content-Length');
  if(raw!==null && (!/^\d+$/.test(raw)||Number(raw)>max||(exact!==null&&Number(raw)!==exact)))throw Error('length');
  const reader=req.body?.getReader();if(!reader)throw Error('body');
  let length=0;const parts=[];
  try{while(true){const {done,value}=await reader.read();if(done)break;length+=value.byteLength;
    if(length>max){await reader.cancel();throw Error('size')}parts.push(value)}}
  finally{reader.releaseLock()}
  if(exact!==null&&length!==exact)throw Error('length');
  const data=new Uint8Array(length);let pos=0;for(const p of parts){data.set(p,pos);pos+=p.byteLength}return data;
}
const info=r=>({id:r.id,sha256:r.sha256,bytes:r.bytes,duration_ms:r.duration_ms,chunk_count:r.chunk_count,trace_sha256:r.trace_sha256,trace_bytes:r.trace_bytes,state:r.state});
export async function largeVideoRoute(req,env,helpers){
  const {response,sha256,equal}=helpers, path=new URL(req.url).pathname;
  const db=env.DB, bucket=env.VIDEO_BUCKET;
  if(!bucket)return response(503,{error:"video_storage_not_ready"});
  const now=Date.now();
  const auth=req.headers.get('Authorization')||'';
  async function session(id){
    if(!ID.test(id)||!auth.startsWith('Bearer ')||!HASH.test(auth.slice(7)))return null;
    const r=await db.prepare('SELECT * FROM large_videos WHERE id=?').bind(id).first();
    if(!r||!await equal(r.token_hash,await sha256(text.encode(auth.slice(7)))))return null;
    if(r.state==='uploading'&&r.expires<now)return null;
    return r;
  }
  const key=(id,i)=>"staged/"+id+"/"+i;
  async function clearParts(id){
    for(;;){
      const found=await bucket.list({prefix:"staged/"+id+"/",limit:1000});
      if(!found.objects.length)break;
      await bucket.delete(found.objects.map(x=>x.key));
    }
    await db.prepare("DELETE FROM large_video_parts WHERE video_id=?").bind(id).run();
  }
  try{
    if(path==='/v2/video/start'&&req.method==='POST'){
      let m;
      try{
        m=JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(await bounded(req,512*1024)));
        if(!m||Object.keys(m).sort().join(',')!=='bytes,confirmed,duration_ms,id,sha256,trace,trace_sha256'||m.confirmed!==true||
          !ID.test(m.id)||!HASH.test(m.sha256)||!Number.isSafeInteger(m.bytes)||m.bytes<32||
          !Number.isSafeInteger(m.duration_ms)||m.duration_ms<=0||
          !auth.startsWith('Bearer ')||!HASH.test(auth.slice(7))||typeof m.trace!=='string'||!HASH.test(m.trace_sha256))throw Error('metadata');
        const t=text.encode(m.trace);if(!t.length||t.length>TRACE_MAX||await sha256(t)!==m.trace_sha256)throw Error('trace hash');
        const trace=JSON.parse(m.trace);
        if(!trace||Object.keys(trace).sort().join(',')!=='dropped_events,events,recording_offset_ms,schema,settings'||trace.schema!==1||
          !Number.isSafeInteger(trace.recording_offset_ms)||trace.recording_offset_ms<0||
          !Number.isSafeInteger(trace.dropped_events)||trace.dropped_events<0||
          !trace.settings||typeof trace.settings!=='object'||Array.isArray(trace.settings)||
          !Array.isArray(trace.events)||trace.events.length>2500||
          trace.events.some(e=>!e||Object.keys(e).sort().join(',')!=='data,plot,t_ms,type'||!Number.isSafeInteger(e.t_ms)||e.t_ms<0||
            typeof e.type!=='string'||e.type.length>64||!(e.plot===null||Number.isSafeInteger(e.plot))||!e.data||typeof e.data!=='object'))
          throw Error('trace schema');
        for(const e of trace.events)if(Object.hasOwn(e.data,'training')||Object.hasOwn(e.data,'aim_drill')||
            (trace.settings.game_id==='pool'&&(e.data.capture_settings?.learning_role==='TRAIN'||e.data.capture_settings?.aim_lesson))){
          if(trace.settings.game_id!=='pool'||trace.settings.mode!=='POOL_REPLAY'||trace.events.length!==1||
              e.type!=='pool_screen'||e.t_ms!==0||e.plot!==null)throw Error('training session');
          if('aim_drill' in e.data||e.data.capture_settings?.aim_lesson){validateAimDrill(e.data);continue;}
          const report=validateTraining(e.data);
          if(await sha256(text.encode(report.checkpoint))!==report.checkpoint_sha256)throw Error('checkpoint hash');
        }
      }catch{return response(400,{error:'invalid_video_metadata'});}
      const old=await db.prepare('SELECT * FROM large_videos WHERE id=?').bind(m.id).first();
      if(old){
        // Only a matching *never accepted* session may be replaced. A
        // metadata conflict must keep the original idempotency key.
        if((['aborted','aborting'].includes(old.state)||(old.state==='uploading'&&old.expires<now))&&
           old.sha256===m.sha256&&old.bytes===m.bytes&&old.trace_sha256===m.trace_sha256&&
           await equal(old.token_hash,await sha256(text.encode(auth.slice(7)))))return response(410,{error:'upload_expired'});
        const prior=await session(m.id);
        if(!prior||prior.sha256!==m.sha256||prior.bytes!==m.bytes||prior.duration_ms!==m.duration_ms||prior.trace_sha256!==m.trace_sha256||['aborted','aborting'].includes(prior.state))return response(409,{error:'session_conflict'});
        return response(200,{accepted:true,...info(prior)});
      }
      // Abandoned partial uploads never become queued. Retain only the small
      // header to make retries and aborts idempotent, not to enforce a quota.
      const expired=await db.prepare("SELECT id FROM large_videos WHERE state='aborting' OR (state='uploading' AND expires<?)").bind(now).all();
      for(const e of expired.results){
        await db.prepare("UPDATE large_videos SET state='aborting',trace=NULL WHERE id=? AND state='uploading' AND expires<?").bind(e.id,now).run();
        const row=await db.prepare("SELECT state FROM large_videos WHERE id=?").bind(e.id).first();
        if(row?.state==='aborting'){await clearParts(e.id);await db.prepare("UPDATE large_videos SET state='aborted' WHERE id=? AND state='aborting'").bind(e.id).run();}
      }
      const day=new Date(now).toISOString().slice(0,10), source='untracked';
      const n=Math.ceil(m.bytes/VIDEO_CHUNK), token=await sha256(text.encode(auth.slice(7)));
      const added=await db.prepare(`INSERT OR IGNORE INTO large_videos(id,token_hash,sha256,bytes,duration_ms,trace,trace_sha256,trace_bytes,chunk_count,day,source_day,arrived,expires,state)
        VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,'uploading')`)
        .bind(m.id,token,m.sha256,m.bytes,m.duration_ms,m.trace,m.trace_sha256,text.encode(m.trace).length,n,day,source,now,now+EXPIRES).run();
      if(added.meta.changes!==1){
        const prior=await session(m.id);
        if(!prior||prior.sha256!==m.sha256||prior.bytes!==m.bytes||prior.duration_ms!==m.duration_ms||prior.trace_sha256!==m.trace_sha256||['aborted','aborting'].includes(prior.state))return response(409,{error:'session_conflict'});
        return response(200,{accepted:true,...info(prior)});
      }
      return response(201,{accepted:true,id:m.id,sha256:m.sha256,bytes:m.bytes,duration_ms:m.duration_ms,chunk_count:n,trace_sha256:m.trace_sha256,trace_bytes:text.encode(m.trace).length,state:'uploading'});
    }
    const chunk=path.match(/^\/v2\/video\/([a-f0-9]{32})\/chunk\/(\d{1,10})$/);
    if(chunk&&req.method==='PUT'){
      const row=await session(chunk[1]), i=Number(chunk[2]);
      if(!row||row.state!=='uploading')return response(404,{error:'video_session'});
      if(i>=row.chunk_count)return response(400,{error:'chunk_index'});
      const size=Math.min(VIDEO_CHUNK,row.bytes-i*VIDEO_CHUNK), expected=req.headers.get('X-Chunk-SHA256')||'';
      const length=req.headers.get('Content-Length');
      if(!HASH.test(expected)||length===null||Number(length)!==size||!req.body)return response(400,{error:'invalid_chunk'});
      const prior=await db.prepare('SELECT bytes,sha256 FROM large_video_parts WHERE video_id=? AND idx=?').bind(row.id,i).first();
      if(prior){
        if(prior.bytes!==size||prior.sha256!==expected)return response(409,{error:'chunk_conflict'});
        await db.prepare("UPDATE large_videos SET expires=? WHERE id=? AND state='uploading'").bind(now+EXPIRES,row.id).run();
        return response(200,{accepted:true,index:i,sha256:expected});
      }
      // R2 verifies the checksum as it consumes the fixed-length stream. A
      // conditional write prevents a conflicting retry replacing stored bytes.
      const name=key(row.id,i);
      let object=await bucket.head(name);
      if(!object){
        try{
          let body=req.body;
          if(i===0){
            const bytes=new Uint8Array(await req.arrayBuffer());
            if(bytes.length!==size||bytes.length<12||new TextDecoder().decode(bytes.subarray(4,8))!=='ftyp')throw Error('mp4');
            body=bytes;
          }
          object=await bucket.put(name,body,{sha256:expected,onlyIf:{etagDoesNotMatch:"*"}})
        }
        catch{return response(400,{error:'invalid_chunk'});}
        if(!object)object=await bucket.head(name);
      }
      const checksum=object?.checksums?.toJSON?.().sha256;
      if(!object||object.size!==size||checksum!==expected)return response(409,{error:'chunk_conflict'});
      const saved=await db.prepare(`INSERT OR IGNORE INTO large_video_parts(video_id,idx,bytes,sha256)
        SELECT ?,?,?,? WHERE EXISTS(SELECT 1 FROM large_videos WHERE id=? AND state='uploading' AND expires>=?)`)
        .bind(row.id,i,size,expected,row.id,now).run();
      const confirmed=await db.prepare('SELECT bytes,sha256 FROM large_video_parts WHERE video_id=? AND idx=?').bind(row.id,i).first();
      if(!confirmed||confirmed.bytes!==size||confirmed.sha256!==expected){const latest=await db.prepare('SELECT state FROM large_videos WHERE id=?').bind(row.id).first();if(['aborting','aborted'].includes(latest?.state))await bucket.delete(name);return response(409,{error:'chunk_conflict'});}
      await db.prepare("UPDATE large_videos SET expires=? WHERE id=? AND state='uploading'").bind(now+EXPIRES,row.id).run();
      return response(saved.meta.changes?201:200,{accepted:true,index:i,sha256:expected});
    }
    const finish=path.match(/^\/v2\/video\/([a-f0-9]{32})\/finish$/);
    if(finish&&req.method==='POST'){
      const row=await session(finish[1]);
      if(!row||['aborted','aborting'].includes(row.state))return response(404,{error:'video_session'});
      let mirror;
      if(row.state==='uploading'){
        // Keep the exact hash-verified JSON beside this upload's MP4 parts.
        // A failed or interrupted conditional R2 write remains retryable.
        const trace=JSON.parse(row.trace);
        if(trace.settings.game_id==='pool'&&(trace.events[0]?.data?.training||trace.events[0]?.data?.aim_drill)){
          const name=mirror=key(row.id,'trace.json');
          const bytes=text.encode(row.trace);
          if(await sha256(bytes)!==row.trace_sha256)return response(409,{error:'trace_conflict'});
          const object=await bucket.put(name,bytes,{sha256:row.trace_sha256,onlyIf:{etagDoesNotMatch:'*'}})??await bucket.head(name);
          if(object?.size!==row.trace_bytes||object.checksums.toJSON().sha256!==row.trace_sha256)
            return response(409,{error:'trace_conflict'});
        }
        await db.prepare(`UPDATE large_videos SET state='queued' WHERE id=? AND state='uploading' AND expires>=? AND
        (SELECT count(*) FROM large_video_parts WHERE video_id=?)=chunk_count AND
        (SELECT coalesce(sum(bytes),0) FROM large_video_parts WHERE video_id=?)=bytes`).bind(row.id,now,row.id,row.id).run();
      }
      const ready=await db.prepare('SELECT * FROM large_videos WHERE id=?').bind(row.id).first();
      if(mirror&&(!ready||['aborted','aborting','cleanup','stored'].includes(ready.state)))await bucket.delete(mirror);
      if(!ready||!['queued','cleanup','stored'].includes(ready.state))return response(409,{error:'incomplete_video'});
      return response(200,{accepted:true,...info(ready)});
    }
    const abort=path.match(/^\/v2\/video\/([a-f0-9]{32})\/abort$/);
    if(abort&&req.method==='POST'){
      const row=await session(abort[1]);
      if(!row||!['uploading','aborting','aborted'].includes(row.state))return response(404,{error:'video_session'});
      await db.prepare("UPDATE large_videos SET state='aborting',trace=NULL WHERE id=? AND state='uploading'").bind(row.id).run();
      const status=await db.prepare("SELECT state FROM large_videos WHERE id=?").bind(row.id).first();
      if(!['aborting','aborted'].includes(status?.state))return response(409,{error:'already_queued'});
      await clearParts(row.id);
      await db.prepare("UPDATE large_videos SET state='aborted' WHERE id=? AND state='aborting'").bind(row.id).run();
      return response(200,{aborted:true});
    }
    // Read-only, game-scoped review of complete owner-confirmed R2 clips.
    // No raw payload in lists, no cross-game reads, no acknowledgement on read.
    const review=path.match(/^\/review\/v2\/video\/(hayday|pool|gardenscapes|wb)\/(list|[a-f0-9]{32}\/(?:trace|chunk\/\d{1,10}))$/);
    if(review&&req.method==='GET'){
      const [,game,action]=review;
      const scoped={pool:env.WP_REVIEW_TOKEN,hayday:env.WF_REVIEW_TOKEN,gardenscapes:env.WG_REVIEW_TOKEN,wb:env.WB_REVIEW_TOKEN}[game];
      if(!await equal(auth,'Bearer '+env.ADMIN_TOKEN)&&!(typeof scoped==='string'&&scoped.length>=32&&await equal(auth,'Bearer '+scoped)))return response(404,{error:'not_found'});
      // The upload validator accepts JSON; exclude unknown/mismatched games
      // and explicit integration fixtures. Legacy WF has no game_id.
      const filter=game==='pool'
        ? "json_extract(trace,'$.settings.game_id')='pool' AND json_extract(trace,'$.settings.mode')='POOL_REPLAY'"
        : game==='gardenscapes'
          ? "json_extract(trace,'$.settings.game_id')='gardenscapes' AND json_extract(trace,'$.settings.mode')='WG_SESSION'"
          : game==='wb'
            ? "json_extract(trace,'$.settings.game_id')='wb' AND json_extract(trace,'$.settings.mode')='OBSERVE'"
            : "COALESCE(json_extract(trace,'$.settings.game_id'),'hayday')='hayday' AND COALESCE(json_extract(trace,'$.settings.mode'),'') NOT IN ('POOL_REPLAY','WG_SESSION','SYNTHETIC_TEST')";
      if(action==='list'){
        const url=new URL(req.url), cursor=url.searchParams.get('cursor');
        let arrived=Number.MAX_SAFE_INTEGER,id='f'.repeat(32);
        if(cursor!==null){
          const m=cursor.match(/^(\d{1,16}):([a-f0-9]{32})$/);
          if(!m||!Number.isSafeInteger(Number(m[1])))return response(400,{error:'cursor'});
          arrived=Number(m[1]);id=m[2];
        }
        const rows=(await db.prepare(`SELECT id,sha256,bytes,duration_ms,chunk_count,trace_sha256,trace_bytes,state,arrived,
          json_array_length(trace,'$.events') AS records,
          json_extract(trace,'$.events[0].data.training.schema') AS training_schema,
          json_extract(trace,'$.events[0].data.aim_drill.stage') AS aim_stage,
          CASE WHEN (SELECT COUNT(DISTINCT coalesce(json_extract(value,'$.data.source'),'')) FROM json_each(trace,'$.events'))>1
          THEN 'mixed' ELSE json_extract(trace,'$.events[0].data.source') END AS source FROM large_videos
          WHERE state='queued' AND (${filter}) AND (arrived<? OR (arrived=? AND id<?))
          ORDER BY arrived DESC,id DESC LIMIT 101`).bind(arrived,arrived,id).all()).results;
        const items=rows.slice(0,100).map(r=>({...info(r),...(game==='pool'?{has_training:r.training_schema===1,...(r.aim_stage?{aim_stage:r.aim_stage}:{})}:{}),records:r.records,arrived:r.arrived,game_id:game,source:game==='pool'?(['screen','observation','simulator','mixed'].includes(r.source)?r.source:'unknown'):'screen'}));
        const last=items.at(-1);
        return response(200,{items,next_cursor:rows.length>100?`${last.arrived}:${last.id}`:null});
      }
      const [id,kind,index]=action.split('/');
      const row=await db.prepare(`SELECT id,trace,trace_sha256 FROM large_videos WHERE id=? AND state='queued' AND (${filter})`).bind(id).first();
      if(!row)return response(404,{error:'missing'});
      if(kind==='trace'&&game==='pool'&&(JSON.parse(row.trace).events[0]?.data?.training||JSON.parse(row.trace).events[0]?.data?.aim_drill)){
        const object=await bucket.get(key(id,'trace.json'));
        if(object&&object.checksums.toJSON().sha256!==row.trace_sha256)return response(503,{error:'bad_trace'});
        // Existing queued D1 reports can predate the R2 mirror.
        if(object)return new Response(object.body,{headers:{'Content-Type':'application/json','Cache-Control':'no-store','X-Trace-SHA256':row.trace_sha256}});
      }
      if(kind==='trace')return new Response(row.trace,{status:200,headers:{'Content-Type':'application/json','Cache-Control':'no-store','X-Trace-SHA256':row.trace_sha256}});
      const part=await db.prepare('SELECT bytes,sha256 FROM large_video_parts WHERE video_id=? AND idx=?').bind(id,Number(index)).first();
      if(!part)return response(404,{error:'missing'});
      const object=await bucket.get(key(id,Number(index)));
      if(!object||object.size!==part.bytes||object.checksums.toJSON().sha256!==part.sha256)return response(503,{error:'bad_chunk'});
      return new Response(object.body,{status:200,headers:{'Content-Type':'application/octet-stream','Cache-Control':'no-store','X-Chunk-SHA256':part.sha256,'Content-Length':String(part.bytes)}});
    }
    if(path.startsWith('/admin/v2/video/')&&await equal(auth,'Bearer '+env.ADMIN_TOKEN)){
      if(path==='/admin/v2/video/setup'&&req.method==='POST'){
        await db.batch(SCHEMA.map(sql=>db.prepare(sql)));return response(200,{ready:true});
      }
      if(path==='/admin/v2/video/next'&&req.method==='GET'){
        const row=await db.prepare("SELECT * FROM large_videos WHERE state IN ('queued','cleanup') ORDER BY CASE WHEN state='cleanup' THEN 0 ELSE 1 END, arrived LIMIT 1").first();
        return row?response(200,info(row)):new Response(null,{status:204,headers:{'Cache-Control':'no-store'}});
      }
      const trace=path.match(/^\/admin\/v2\/video\/([a-f0-9]{32})\/trace$/);
      if(trace&&req.method==='GET'){
        const row=await db.prepare("SELECT trace,trace_sha256 FROM large_videos WHERE id=? AND state='queued'").bind(trace[1]).first();
        return row&&row.trace?new Response(row.trace,{status:200,headers:{'Content-Type':'application/json','Cache-Control':'no-store','X-Trace-SHA256':row.trace_sha256}}):response(404,{error:'missing'});
      }
      const pull=path.match(/^\/admin\/v2\/video\/([a-f0-9]{32})\/chunk\/(\d{1,10})$/);
      if(pull&&req.method==='GET'){
        const row=await db.prepare("SELECT c.sha256,c.bytes FROM large_video_parts c JOIN large_videos v ON v.id=c.video_id WHERE v.id=? AND v.state='queued' AND c.idx=?").bind(pull[1],Number(pull[2])).first();
        if(!row)return response(404,{error:'missing'});
        const object=await bucket.get(key(pull[1],Number(pull[2])));
        if(!object||object.size!==row.bytes||object.checksums.toJSON().sha256!==row.sha256)return response(503,{error:'bad_chunk'});
        return new Response(object.body,{status:200,headers:{'Content-Type':'application/octet-stream','Cache-Control':'no-store','X-Chunk-SHA256':row.sha256,'Content-Length':String(row.bytes)}});
      }
      const ack=path.match(/^\/admin\/v2\/video\/([a-f0-9]{32})\/ack$/);
      if(ack&&req.method==='POST'){
        const hash=req.headers.get('X-WutFlow-SHA256')||'';
        const traceHash=req.headers.get('X-Trace-SHA256')||'';
        const row=await db.prepare('SELECT * FROM large_videos WHERE id=? AND sha256=? AND trace_sha256=?').bind(ack[1],hash,traceHash).first();
        if(!row||!['queued','cleanup','stored'].includes(row.state))return response(404,{error:'missing'});
        await db.prepare("UPDATE large_videos SET state='cleanup' WHERE id=? AND state='queued'").bind(row.id).run();
        await clearParts(row.id);
        await db.prepare("UPDATE large_videos SET state='stored',trace=NULL,delivered=? WHERE id=? AND state='cleanup'").bind(now,row.id).run();
        return response(200,{stored:true,id:row.id,sha256:row.sha256,trace_sha256:row.trace_sha256});
      }
    }
    return response(404,{error:'not_found'});
  }catch{return response(503,{error:'temporary_video_error'});}
}
