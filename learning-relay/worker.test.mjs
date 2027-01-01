import test from 'node:test';import assert from 'node:assert/strict';import {readFileSync} from 'node:fs';import {DatabaseSync} from 'node:sqlite';import {deflateSync,crc32} from 'node:zlib';import worker,{validate,sha256} from './worker.mjs';
const token='unit-test-only-'+ 'a'.repeat(32), model={model_id:'mobilenetv3-small',model_version:'1.0.0',model_checksum:'f136606991d6b69cba4b2977bbe690296576d77ca268ae515553a150b3dec8b6',preprocessing_version:'rgb-nearest-v1',embedding_dimension:576};
function chunk(tag,data){const name=Buffer.from(tag),block=Buffer.concat([name,data]),out=Buffer.alloc(data.length+12);out.writeUInt32BE(data.length);block.copy(out,4);out.writeUInt32BE(crc32(block),out.length-4);return out;}
function fixture(n=1){const h=Buffer.alloc(13);h.writeUInt32BE(20);h.writeUInt32BE(20,4);h[8]=8;h[9]=2;const rows=Buffer.alloc(20*61);for(let y=0;y<20;y++)for(let x=0;x<20;x++){rows[y*61+x*3+1]=n%256;rows[y*61+x*3+2]=Math.floor(n/256)%256;rows[y*61+x*3+3]=y*x;}const png=Buffer.concat([Buffer.from([137,80,78,71,13,10,26,10]),chunk('IHDR',h),chunk('IDAT',deflateSync(rows)),chunk('IEND',Buffer.alloc(0))]);const vector=Buffer.alloc(576*4);vector.writeFloatLE(1);return {png,vector};}
async function sample(n){const {png,vector}=fixture(n);return {schema:1,confirmed:true,ai_version:'1.6.2',model,label:{id:'machine.bakery',name_th:'เบเกอร์รี่',name_en:'Bakery',category:'machine',kind:'BAKERY',states:[],state:''},quality:.9,embedding_le_f32:vector.toString('base64'),crop_png:png.toString('base64'),crop_sha256:await sha256(png)};}
const raw=e=>Buffer.from(JSON.stringify(e));
function db(){const sql=new DatabaseSync(':memory:');sql.exec(readFileSync(new URL('./schema.sql',import.meta.url),'utf8'));sql.exec(readFileSync(new URL('./video-schema.sql',import.meta.url),'utf8'));sql.exec(readFileSync(new URL('./video-large-schema.sql',import.meta.url),'utf8'));return {prepare(query){const stmt=(args=[])=>({bind(...args){return stmt(args.map(x=>x instanceof ArrayBuffer?new Uint8Array(x):x))},async run(){const result=sql.prepare(query).run(...args);return {meta:{changes:result.changes}}},async first(){return sql.prepare(query).get(...args)??null},async all(){return {results:sql.prepare(query).all(...args)}}});return stmt();},async batch(statements){sql.exec('BEGIN');try{const rows=[];for(const stmt of statements)rows.push(await stmt.run());sql.exec('COMMIT');return rows}catch(e){sql.exec('ROLLBACK');throw e}}};}
const env=()=>({DB:db(),ADMIN_TOKEN:token});
const req=(path,method='GET',headers={},body)=>new Request('https://test.invalid'+path,{method,headers,body});
async function submit(e,v,ip='192.0.2.1'){const body=raw(e),id=await sha256(body);const r=await worker.fetch(req('/v1/submit','POST',{'Content-Type':'application/json','Idempotency-Key':id,'CF-Connecting-IP':ip},body),v);return {r,id,body};}
const auth={Authorization:'Bearer '+token};
test('exact crop hash, model, label and vector only', async()=>{const e=await sample(1);assert.equal((await validate(raw(e))).id,await sha256(raw(e)));for(const mutate of [x=>x.confirmed=false,x=>x.screenshot='private',x=>x.model={...x.model,model_checksum:'a'.repeat(64)},x=>x.crop_sha256='0'.repeat(64),x=>x.label={...x.label,state:'preview',states:['preview']},x=>x.embedding_le_f32=Buffer.alloc(576*4).toString('base64')]){const bad=structuredClone(e);mutate(bad);await assert.rejects(validate(raw(bad)));}});
test('queue, retry, protected admin, exact bytes and idempotent acknowledgement',async()=>{const v=env(),e=await sample(2);const {r,id,body}=await submit(e,v);assert.equal(r.status,201);assert.equal((await submit(e,v)).r.status,200);assert.equal((await worker.fetch(req('/admin/v1/next'),v)).status,404);assert.equal((await worker.fetch(req('/admin/v1/next','GET',{Authorization:'Bearer wrong'}),v)).status,404);const next=await worker.fetch(req('/admin/v1/next','GET',auth),v);assert.equal(next.headers.get('X-WutFlow-SHA256'),id);assert.deepEqual(Buffer.from(await next.arrayBuffer()),body);for(let i=0;i<2;i++)assert.equal((await worker.fetch(req('/admin/v1/ack/'+id,'POST',auth),v)).status,200);assert.equal((await worker.fetch(req('/admin/v1/next','GET',auth),v)).status,204);assert.equal((await (await submit(e,v)).r.json()).status,'stored');});
test('confirmed crop queue accepts beyond former daily, source and pending quotas',async()=>{
 const v=env();
 for(let i=0;i<150;i++)assert.equal((await submit(await sample(i+10),v)).r.status,201);
 const {r,id,body}=await submit(await sample(10),v);assert.equal(r.status,200);
 const next=await worker.fetch(req('/admin/v1/next','GET',auth),v);
 assert.equal(next.headers.get('X-WutFlow-SHA256'),id);assert.deepEqual(Buffer.from(await next.arrayBuffer()),body);
 assert.equal((await worker.fetch(req('/admin/v1/ack/'+id,'POST',auth),v)).status,200);
 assert.equal((await submit(await sample(900),v)).r.status,201);
});
test('bad idempotency key, body, methods and paths rejected',async()=>{const v=env();const body=raw(await sample(3));assert.equal((await worker.fetch(req('/v1/submit','POST',{'Content-Type':'application/json','Idempotency-Key':'0'.repeat(64)},body),v)).status,400);assert.equal((await worker.fetch(req('/v1/submit','GET'),v)).status,404);assert.equal((await worker.fetch(req('/v1/submit','POST',{},body),v)).status,415);assert.equal((await worker.fetch(req('/v1/submit','POST',{'Content-Type':'application/json'},Buffer.alloc(1_500_001)),v)).status,400);assert.equal((await worker.fetch(req('/admin/v1/next','GET',auth),v)).status,204);});
import {VIDEO_CHUNK,VIDEO_MAX} from './video.mjs';
const videoAuth={Authorization:'Bearer '+'c'.repeat(64)};
function mp4(size=64){const data=Buffer.alloc(size,3);data.writeUInt32BE(24,0);data.write('ftyp',4);return data}
async function beginVideo(v,data,id='a'.repeat(32),extra={}){
 const trace=JSON.stringify({schema:1,recording_offset_ms:0,settings:{mode:"SCAN"},dropped_events:0,events:[{t_ms:2,type:"scan",plot:null,data:{matches:[]}}]});
 const payload={id,bytes:data.length,duration_ms:1234,sha256:await sha256(data),confirmed:true,trace,trace_sha256:await sha256(Buffer.from(trace)),...extra};
 return worker.fetch(req('/v1/video/start','POST',videoAuth,raw(payload)),v);
}
async function putVideo(v,id,i,data,headers=videoAuth){
 return worker.fetch(req('/v1/video/'+id+'/chunk/'+i,'PUT',{...headers,'X-Chunk-SHA256':await sha256(data)},data),v);
}
test('confirmed clip can be retrieved by admin only, bytes exact, ack removes chunks',async()=>{
 const v=env(),id='a'.repeat(32),data=mp4(VIDEO_CHUNK+64),first=data.subarray(0,VIDEO_CHUNK),second=data.subarray(VIDEO_CHUNK);
 assert.equal((await beginVideo(v,data,id)).status,201);
 assert.equal((await beginVideo(v,data,id)).status,200);
 assert.equal((await worker.fetch(req('/v1/video/'+id+'/finish','POST',videoAuth),v)).status,409);
 assert.equal((await putVideo(v,id,0,first)).status,201);
 assert.equal((await putVideo(v,id,0,first)).status,200);
 assert.equal((await putVideo(v,id,1,second,{})).status,404);
 assert.equal((await worker.fetch(req('/admin/v1/video/next','GET',auth),v)).status,204);
 assert.equal((await putVideo(v,id,1,second)).status,201);
 assert.equal((await worker.fetch(req('/v1/video/'+id+'/finish','POST',videoAuth),v)).status,200);
 assert.equal((await worker.fetch(req('/admin/v1/video/next'),v)).status,404);
 const next=await (await worker.fetch(req('/admin/v1/video/next','GET',auth),v)).json();
 assert.equal(next.sha256,await sha256(data));assert.equal(next.bytes,data.length);assert.equal(next.state,'queued');
 const trace=await worker.fetch(req('/admin/v1/video/'+id+'/trace','GET',auth),v);assert.equal(trace.status,200);assert.equal(await sha256(Buffer.from(await trace.arrayBuffer())),next.trace_sha256);
 assert.equal((await worker.fetch(req('/admin/v1/video/'+id+'/trace'),v)).status,404);
 const body=await worker.fetch(req('/admin/v1/video/'+id+'/chunk/0','GET',auth),v);
 assert.deepEqual(Buffer.from(await body.arrayBuffer()),first);assert.equal(body.headers.get('X-Chunk-SHA256'),await sha256(first));
 assert.equal((await worker.fetch(req('/admin/v1/video/'+id+'/ack','POST',auth),v)).status,404);
 for(let i=0;i<2;i++)assert.equal((await worker.fetch(req('/admin/v1/video/'+id+'/ack','POST',{...auth,'X-WutFlow-SHA256':next.sha256,'X-Trace-SHA256':next.trace_sha256}),v)).status,200);
 assert.equal((await worker.fetch(req('/admin/v1/video/next','GET',auth),v)).status,204);
 assert.equal((await worker.fetch(req('/admin/v1/video/'+id+'/chunk/0','GET',auth),v)).status,404);
});
test('unconfirmed, oversize, conflicting chunk, expired or aborted session never queue',async()=>{
 const v=env(),id='b'.repeat(32),data=mp4();
 assert.equal((await beginVideo(v,data,id,{confirmed:false})).status,400);
 assert.equal((await beginVideo(v,data,id,{trace_sha256:'0'.repeat(64)})).status,400);
 assert.equal((await beginVideo(v,data,id,{bytes:VIDEO_MAX+1})).status,400);
 assert.equal((await beginVideo(v,data,id)).status,201);
 assert.equal((await putVideo(v,id,0,Buffer.alloc(64))).status,400);
 assert.equal((await putVideo(v,id,0,data)).status,201);
 const changed=Buffer.from(data);changed[10]=21;
 assert.equal((await putVideo(v,id,0,changed)).status,409);
 assert.equal((await worker.fetch(req('/v1/video/'+id+'/abort','POST',videoAuth),v)).status,200);
 assert.equal((await worker.fetch(req('/v1/video/'+id+'/finish','POST',videoAuth),v)).status,404);
 assert.equal((await worker.fetch(req('/admin/v1/video/next','GET',auth),v)).status,204);
});
test('legacy video sessions no longer impose count limits without changing the old D1 protocol',async()=>{
 const v=env(),data=mp4();
 for(let i=1;i<=6;i++)assert.equal((await beginVideo(v,data,String(i).repeat(32))).status,201);
 assert.equal((await beginVideo(v,data,'1'.repeat(32))).status,200);
 assert.equal((await submit(await sample(444),v)).r.status,201);
});
test('schema migration is admin only and idempotent',async()=>{
 const v=env();
 assert.equal((await worker.fetch(req('/admin/v1/video/setup','POST'),v)).status,404);
 for(let i=0;i<2;i++)assert.equal((await worker.fetch(req('/admin/v1/video/setup','POST',auth),v)).status,200);
});
import {VIDEO_CHUNK as LARGE_CHUNK} from './video-large.mjs';
function fakeBucket(){
 const objects=new Map();
 return {
   objects,failDelete:false,
   async head(key){const o=objects.get(key);return o?{size:o.bytes.length,checksums:{toJSON:()=>({sha256:o.digest})}}:null},
   async put(key,body,opts){
     if(objects.has(key)&&opts.onlyIf?.etagDoesNotMatch==="*")return null;
     const bytes=new Uint8Array(await new Response(body).arrayBuffer()),digest=await sha256(bytes);
     if(opts.sha256!==digest)throw Error('checksum'); objects.set(key,{bytes,digest});return this.head(key);
   },
   async get(key){const o=objects.get(key);return o?{...(await this.head(key)),body:o.bytes}:null},
   async list({prefix,limit}){return {objects:[...objects.keys()].filter(x=>x.startsWith(prefix)).slice(0,limit).map(key=>({key}))}},
   async delete(keys){if(this.failDelete)throw Error('cleanup unavailable');for(const k of Array.isArray(keys)?keys:[keys])objects.delete(k)}
 };
}
const traceText=JSON.stringify({schema:1,recording_offset_ms:0,settings:{mode:'SCAN'},dropped_events:0,events:[]});
async function beginLarge(v,id,bytes,digest,extra={}){
 const m={id,bytes,duration_ms:180000,sha256:digest,confirmed:true,trace:traceText,trace_sha256:await sha256(Buffer.from(traceText)),...extra};
 return worker.fetch(req('/v2/video/start','POST',videoAuth,raw(m)),v);
}
async function putLarge(v,id,i,bytes){
 return worker.fetch(req('/v2/video/'+id+'/chunk/'+i,'PUT',{...videoAuth,'Content-Length':String(bytes.byteLength),'X-Chunk-SHA256':await sha256(bytes)},bytes),v);
}
test('large upload crosses old 64MiB ceiling, authenticated chunks and resumable cleanup',async()=>{
 const bucket=fakeBucket(),v={...env(),VIDEO_BUCKET:bucket},id='7'.repeat(32);
 const count=9,part=mp4(LARGE_CHUNK),tail=Buffer.alloc(32,5);
 const total=(count-1)*LARGE_CHUNK+tail.length; // just over 64MiB
 assert(total>VIDEO_MAX);
 const dataHash=await sha256(Buffer.concat([...Array(count-1).fill(part),tail]));
 assert.equal((await beginLarge(v,id,total,dataHash)).status,201);
 assert.equal((await putLarge(v,id,0,part)).status,201);
 assert.equal((await putLarge(v,id,0,part)).status,200);
 assert.equal((await putLarge(v,id,0,Buffer.alloc(LARGE_CHUNK,3))).status,409);
 for(let i=1;i<count-1;i++)assert.equal((await putLarge(v,id,i,part)).status,201);
 assert.equal((await worker.fetch(req('/v2/video/'+id+'/finish','POST',videoAuth),v)).status,409);
 assert.equal((await putLarge(v,id,count-1,tail)).status,201);
 assert.equal((await worker.fetch(req('/v2/video/'+id+'/finish','POST',videoAuth),v)).status,200);
 const meta=await (await worker.fetch(req('/admin/v2/video/next','GET',auth),v)).json();
 assert.equal(meta.bytes,total);assert.equal(meta.sha256,dataHash);assert.equal(meta.state,'queued');
 assert.equal((await worker.fetch(req('/admin/v2/video/'+id+'/chunk/0'),v)).status,404);
 const body=await worker.fetch(req('/admin/v2/video/'+id+'/chunk/'+(count-1),'GET',auth),v);
 assert.deepEqual(Buffer.from(await body.arrayBuffer()),tail);
 const receipt={...auth,'X-WutFlow-SHA256':meta.sha256,'X-Trace-SHA256':meta.trace_sha256};
 bucket.failDelete=true;
 assert.equal((await worker.fetch(req('/admin/v2/video/'+id+'/ack','POST',receipt),v)).status,503);
 assert.equal((await (await worker.fetch(req('/admin/v2/video/next','GET',auth),v)).json()).state,'cleanup');
 const poll=async()=> (await worker.fetch(req('/v2/video/'+id+'/finish','POST',videoAuth),v)).json();
 assert.equal((await poll()).state,'cleanup');
 bucket.failDelete=false;
 assert.equal((await worker.fetch(req('/admin/v2/video/'+id+'/ack','POST',receipt),v)).status,200);
 assert.equal((await poll()).state,'stored');
 assert.equal((await poll()).state,'stored');
 assert.equal(bucket.objects.size,0);
 assert.equal((await worker.fetch(req('/admin/v2/video/next','GET',auth),v)).status,204);
});
test('current V2 has no per-source, day, active queue, duration or staging-byte cap',async()=>{
 const bucket=fakeBucket(),v={...env(),VIDEO_BUCKET:bucket,VIDEO_STAGING_BUDGET_BYTES:150*1024*1024},d='9'.repeat(64);
 assert.equal((await beginLarge(v,'1'.repeat(32),80*1024*1024,d,{confirmed:false})).status,400);
 // Simulate metadata beyond the old 8 GiB reservation; no giant object is allocated.
 for(let i=1;i<=7;i++){
   const id=String(i).repeat(32);const bytes=i===1?9*1024**3:80*1024**2;
   const result=await beginLarge(v,id,bytes,d,{duration_ms:48*60*60*1000});
   assert.equal(result.status,201);assert.equal((await result.json()).bytes,bytes);
 }
 assert.equal(bucket.objects.size,0);
 assert.equal((await beginLarge(v,'1'.repeat(32),9*1024**3,d,{duration_ms:48*60*60*1000})).status,200);
 assert.equal((await beginLarge(v,'1'.repeat(32),1234,d)).status,409);
 for(let i=1;i<=7;i++)assert.equal((await worker.fetch(req('/v2/video/'+String(i).repeat(32)+'/abort','POST',videoAuth),v)).status,200);
 assert.equal((await beginLarge(v,'8'.repeat(32),80*1024*1024,d)).status,201);
 assert.equal((await worker.fetch(req('/admin/v2/video/setup','POST'),v)).status,404);
 assert.equal((await worker.fetch(req('/admin/v2/video/setup','POST',auth),v)).status,200);
 const health=await (await worker.fetch(req('/health'),v)).json();assert.equal(health.submission_count_limited,false);assert.equal(health.large_video_app_size_limited,false);
});

test('confirmed WP replay reuses V2 without mixing with Hay Day crops or losing a receipt',async()=>{
 const v={...env(),VIDEO_BUCKET:fakeBucket()},id='4'.repeat(32);
 const data=mp4(),digest=await sha256(data);
 const trace=JSON.stringify({schema:1,recording_offset_ms:0,settings:{game_id:'pool',mode:'POOL_REPLAY'},
   dropped_events:0,events:[{t_ms:0,type:'pool_replay',plot:null,data:{source:'simulator'}}]});
 const extra={trace,trace_sha256:await sha256(Buffer.from(trace)),duration_ms:1500};
 const start=()=>beginLarge(v,id,data.length,digest,extra);
 assert.equal((await beginLarge(v,id,data.length,digest,{...extra,confirmed:false})).status,400);
 assert.equal((await start()).status,201);
 assert.equal((await putLarge(v,id,0,data)).status,201);
 assert.equal((await putLarge(v,id,0,data)).status,200);
 assert.equal((await worker.fetch(req('/v2/video/'+id+'/finish','POST',videoAuth),v)).status,200);
 assert.equal((await (await start()).json()).state,'queued');
 assert.equal((await worker.fetch(req('/admin/v1/next','GET',auth),v)).status,204);
 assert.equal((await worker.fetch(req('/admin/v2/video/'+id+'/trace','GET',auth),v)).status,200);
 assert.equal(await (await worker.fetch(req('/admin/v2/video/'+id+'/trace','GET',auth),v)).text(),trace);
 assert.equal((await beginLarge(v,id,data.length,digest)).status,409);
 const receipt={...auth,'X-WutFlow-SHA256':digest,'X-Trace-SHA256':extra.trace_sha256};
 assert.equal((await worker.fetch(req('/admin/v2/video/'+id+'/ack','POST',receipt),v)).status,200);
 assert.equal((await (await start()).json()).state,'stored');
});

test('direct review lists only requested game, exact bytes, no ack or deletion',async()=>{
 const wf='wf-read-test-'+ 'a'.repeat(32),wp='wp-read-test-'+ 'b'.repeat(32),wg='wg-read-test-'+ 'c'.repeat(32);
 const v={...env(),VIDEO_BUCKET:fakeBucket(),WF_REVIEW_TOKEN:wf,WP_REVIEW_TOKEN:wp,WG_REVIEW_TOKEN:wg};
 const wb='b'.repeat(64);v.WB_REVIEW_TOKEN=wb;
 const scopes={wb:{Authorization:'Bearer '+wb},hayday:{Authorization:'Bearer '+wf},pool:{Authorization:'Bearer '+wp},gardenscapes:{Authorization:'Bearer '+wg}};
 const data=mp4(),digest=await sha256(data);
 const ids={hayday:'1'.repeat(32),pool:'2'.repeat(32),synthetic:'3'.repeat(32),gardenscapes:'4'.repeat(32),wb:'5'.repeat(32)};
 for(const [game,id] of Object.entries(ids)){
  const settings=game==='pool'?{game_id:'pool',mode:'POOL_REPLAY'}:game==='synthetic'?{mode:'SYNTHETIC_TEST'}:game==='gardenscapes'?{game_id:'gardenscapes',mode:'WG_SESSION'}:game==='wb'?{game_id:'wb',mode:'OBSERVE'}:{mode:'SCAN'};
  const trace=JSON.stringify({schema:1,recording_offset_ms:0,settings,dropped_events:0,events:[{t_ms:0,type:'scan',plot:null,data:{source:'screen'}}]});
  assert.equal((await beginLarge(v,id,data.length,digest,{trace,trace_sha256:await sha256(Buffer.from(trace))})).status,201);
  assert.equal((await putLarge(v,id,0,data)).status,201);
  assert.equal((await worker.fetch(req('/v2/video/'+id+'/finish','POST',videoAuth),v)).status,200);
 }
 for(const game of ['hayday','pool','gardenscapes','wb']){
  const base='/review/v2/video/'+game+'/';
  const other=game==='pool'?'hayday':'pool';
  for(const wrong of Object.keys(scopes).filter(x=>x!==game)){
    assert.equal((await worker.fetch(req(base+'list','GET',scopes[wrong]),v)).status,404);
    assert.equal((await worker.fetch(req(base+ids[wrong]+'/trace','GET',scopes[game]),v)).status,404);
  }
  assert.equal((await worker.fetch(req(base+'list'),v)).status,404);
  assert.equal((await worker.fetch(req(base+'list','GET',scopes[other]),v)).status,404);
  const list=await (await worker.fetch(req(base+'list','GET',scopes[game]),v)).json();
  assert.deepEqual(list.items.map(i=>i.id),[ids[game]]);assert.equal(list.next_cursor,null);
  assert.equal(list.items[0].game_id,game);assert.equal(Object.hasOwn(list.items[0],'trace'),false);
  assert.equal((await worker.fetch(req(base+ids[other]+'/trace','GET',scopes[game]),v)).status,404);
  assert.equal((await worker.fetch(req(base+ids[other]+'/chunk/0','GET',scopes[game]),v)).status,404);
  const trace=await worker.fetch(req(base+ids[game]+'/trace','GET',scopes[game]),v);
  assert.equal(trace.status,200);assert.equal(await sha256(Buffer.from(await trace.arrayBuffer())),list.items[0].trace_sha256);
  const chunk=await worker.fetch(req(base+ids[game]+'/chunk/0','GET',scopes[game]),v);
  assert.equal(chunk.status,200);assert.deepEqual(Buffer.from(await chunk.arrayBuffer()),data);
  assert.equal((await worker.fetch(req('/admin/v2/video/'+ids[game]+'/ack','POST',scopes[game]),v)).status,404);
  assert.equal((await (await worker.fetch(req(base+'list','GET',scopes[game]),v)).json()).items.length,1);
 }
});

test('V2 accepts parallel out-of-order parts and an idempotent retry before finish',async()=>{
 const bucket=fakeBucket(),v={...env(),VIDEO_BUCKET:bucket},id='6'.repeat(32);
 const first=mp4(LARGE_CHUNK),second=Buffer.alloc(LARGE_CHUNK,4),tail=Buffer.alloc(64,5);
 const total=first.length+second.length+tail.length,digest=await sha256(Buffer.concat([first,second,tail]));
 assert.equal((await beginLarge(v,id,total,digest)).status,201);
 const concurrent=await Promise.all([putLarge(v,id,2,tail),putLarge(v,id,0,first)]);
 assert.deepEqual(concurrent.map(x=>x.status),[201,201]);
 assert.equal((await worker.fetch(req('/v2/video/'+id+'/finish','POST',videoAuth),v)).status,409);
 assert.equal((await putLarge(v,id,0,first)).status,200);
 assert.equal((await putLarge(v,id,1,second)).status,201);
 assert.equal((await worker.fetch(req('/v2/video/'+id+'/finish','POST',videoAuth),v)).status,200);
 const metadata=await (await worker.fetch(req('/admin/v2/video/next','GET',auth),v)).json();
 assert.equal(metadata.sha256,digest);assert.equal(metadata.bytes,total);assert.equal(bucket.objects.size,3);
 for(const [i,bytes] of [first,second,tail].entries()){
  const part=await worker.fetch(req('/admin/v2/video/'+id+'/chunk/'+i,'GET',auth),v);
  assert.equal(await sha256(Buffer.from(await part.arrayBuffer())),await sha256(bytes));
 }
});

test('only a matching abandoned session can rotate the upload id',async()=>{
 const v={...env(),VIDEO_BUCKET:fakeBucket()},id='e'.repeat(32),digest='a'.repeat(64);
 assert.equal((await beginLarge(v,id,64,digest)).status,201);
 await v.DB.prepare("UPDATE large_videos SET expires=0 WHERE id=?").bind(id).run();
 assert.equal((await beginLarge(v,id,64,'b'.repeat(64))).status,409);
 assert.equal((await beginLarge(v,id,64,digest)).status,410);
});

test('WP TRAIN checkpoint travels with its screen clip, survives retry and obeys WP review scope',async()=>{
 const bucket=fakeBucket(),wp='p'.repeat(48),wf='f'.repeat(48);
 const v={...env(),VIDEO_BUCKET:bucket,WP_REVIEW_TOKEN:wp,WF_REVIEW_TOKEN:wf};
 const id='8'.repeat(32),body=mp4(128),digest=await sha256(body);
 const session='11111111-1111-4111-8111-111111111111';
 const original={game_id:'pool',schema:1,version:'1.0.0',coefficients:[2.1,.59,.78,.91,.095]};
 const checkpoint=JSON.stringify({schema:1,session_id:session,run:crypto.randomUUID(),group:crypto.randomUUID(),
   original,elapsed_ms:4000,duration_ms:60000,drill:'BANK',cap:60,winner:{id:'original',model:original},
   shadow:{},live:{},paired:false,shots:0,lessons:0,generation:0,rejected:0,rows:[],fresh:0,shadow_next:true,
   swipes_v1:{'1280x720/1024x576/24':[[31000,.5,0,1,680,1]]},
   criteria:{schema:1,min_fit:12,min_pairs:16,gain_h:.006,clip_h:.05,success_h:.04,bet:.8/.056,alpha:.05,
     coverage:.8,max_regression_h:.01,max_success_drop:.25,tolerance_h:.01,allow_fouls:0,allow_scratches:0},curriculum:{seen:0}});
 const training={schema:1,game_id:'pool',session_id:session,role:'TRAIN',shots:0,usable:0,generation:0,winner:'original',
   checkpoint,checkpoint_bytes:Buffer.byteLength(checkpoint),checkpoint_sha256:await sha256(Buffer.from(checkpoint)),
   transitions:1,controllers:[],history:[{at:0,event:'START',winner:'original',shadow_n:0,live_n:0}],examples:[],omitted_history:0,omitted_examples:0};
 const fixture={schema:1,recording_offset_ms:0,settings:{game_id:'pool',mode:'POOL_REPLAY'},dropped_events:0,
   events:[{t_ms:0,type:'pool_screen',plot:null,data:{source:'screen',session_id:session,video_clock:'surface_elapsed',
     capture_settings:{learning_role:'TRAIN',lab:{untimed:true}},training}}]};
 const report=process.env.WP_SYNTHETIC_TRACE?JSON.parse(readFileSync(process.env.WP_SYNTHETIC_TRACE,'utf8')):fixture;
 const send=async data=>{
   const trace=JSON.stringify(data);
   return beginLarge(v,id,body.length,digest,{trace,trace_sha256:await sha256(Buffer.from(trace))});
 };
 for(const mutate of [x=>x.session_id=crypto.randomUUID(),x=>x.training.token='forbidden',
     x=>x.training.checkpoint_sha256='a'.repeat(64),x=>x.training.checkpoint_bytes++,x=>x.training.role='TEST',
     x=>x.lab_control={events:[],aim:{drags:3,parts:1}},x=>x.training.omitted_examples++,x=>delete x.training,x=>x.training.shots++]){
   const bad=structuredClone(report);mutate(bad.events[0].data);
   assert.equal((await send(bad)).status,400);
 }
 for(const patch of [{training_drill:'INVALID'}, {training_drill:'SOLO',lab:{untimed:true,spin:true,cap:60}}]){
   const bad=structuredClone(fixture);
   Object.assign(bad.events[0].data.capture_settings,patch);
   assert.equal((await send(bad)).status,400);
 }
 const invalid=structuredClone(report),t=invalid.events[0].data.training;
 t.checkpoint=JSON.stringify({...JSON.parse(t.checkpoint),swipes_v1:{secret:[[31000,.5,0,1,680,1]]}});
 t.checkpoint_bytes=Buffer.byteLength(t.checkpoint);
 t.checkpoint_sha256=await sha256(Buffer.from(t.checkpoint));
 assert.equal((await send(invalid)).status,400);
 assert.equal((await send(report)).status,201);
 const read=(game,token)=>worker.fetch(req('/review/v2/video/'+game+'/'+id+'/trace','GET',{Authorization:'Bearer '+token}),v);
 assert.equal((await read('pool',wp)).status,404);
 assert.equal((await putLarge(v,id,0,body)).status,201);
 const finish=()=>worker.fetch(req('/v2/video/'+id+'/finish','POST',videoAuth),v);
 const write=bucket.put;
 bucket.put=async(...args)=>{await write(...args);throw Error('connection lost after R2 write');};
 assert.equal((await finish()).status,503);
 assert.equal((await read('pool',wp)).status,404);
 bucket.put=write;
 assert.equal((await send(report)).status,200);
 assert.equal((await putLarge(v,id,0,body)).status,200);
 assert.equal((await finish()).status,200);
 assert.equal((await (await send(report)).json()).state,'queued');
 assert.equal((await finish()).status,200);
 assert.deepEqual([...bucket.objects.keys()].sort(),['staged/'+id+'/0','staged/'+id+'/trace.json']);
 assert.equal((await read('pool',wf)).status,404);
 assert.equal((await read('hayday',wf)).status,404);
 const list=await worker.fetch(req('/review/v2/video/pool/list','GET',{Authorization:'Bearer '+wp}),v);
 assert.equal((await list.json()).items.find(x=>x.id===id).has_training,true);
 const reply=await read('pool',wp),bytes=Buffer.from(await reply.arrayBuffer());
 const hash=await sha256(bytes);
 assert.equal(reply.headers.get('X-Trace-SHA256'),hash);
 const data=JSON.parse(bytes).events[0].data;
 assert.equal(data.session_id,data.training.session_id);
 assert.equal(JSON.parse(data.training.checkpoint).winner.id,data.training.winner);
 assert.equal((await worker.fetch(req('/admin/v2/video/'+id+'/ack','POST',
   {...auth,'X-WutFlow-SHA256':digest,'X-Trace-SHA256':hash}),v)).status,200);
 assert.equal(bucket.objects.size,0);
});

test('aim-only WP practice accepts rotation data on the same video and refuses shot controls',async()=>{
 const bucket=fakeBucket(),wp='p'.repeat(48),v={...env(),VIDEO_BUCKET:bucket,WP_REVIEW_TOKEN:wp};
 const id='d'.repeat(32),body=mp4(128),digest=await sha256(body),session=crypto.randomUUID();
 const fixture={schema:1,recording_offset_ms:0,settings:{game_id:'pool',mode:'POOL_REPLAY'},dropped_events:0,
   events:[{t_ms:0,type:'pool_screen',plot:null,data:{source:'screen',session_id:session,video_clock:'surface_elapsed',
     capture_settings:{aim_lesson:'POCKET',target_pct:75,live_route:false},shot_count:0,shot_records:[],
     lab_control:{count:0,events:[],omitted:0},aim_drill:{schema:1,session_id:session,stage:'POCKET',game_id:'pool',
       repetitions:5,rounds:0,locked:0,failed:0,cancelled:0,aligned:0,attempts:[],omitted:0}}}]};
 const report=process.env.WP_AIM_TRACE?JSON.parse(readFileSync(process.env.WP_AIM_TRACE,'utf8')):fixture;
 const send=async data=>{
   const trace=JSON.stringify(data);
   return beginLarge(v,id,body.length,digest,{trace,trace_sha256:await sha256(Buffer.from(trace))});
 };
 for(const mutate of [d=>d.session_id=crypto.randomUUID(),d=>d.shot_count++,d=>d.aim_drill.token='invalid',
     d=>d.capture_settings.aim_lesson='BALL',d=>d.aim_drill.rounds++,d=>delete d.aim_drill,
     d=>{d.lab_control.count++;d.lab_control.events.push({kind:'SHOOT'});}]){
   const bad=structuredClone(report);mutate(bad.events[0].data);
   assert.equal((await send(bad)).status,400);
 }
 assert.equal((await send(report)).status,201);
 assert.equal((await putLarge(v,id,0,body)).status,201);
 assert.equal((await worker.fetch(req('/v2/video/'+id+'/finish','POST',videoAuth),v)).status,200);
 assert.deepEqual([...bucket.objects.keys()].sort(),['staged/'+id+'/0','staged/'+id+'/trace.json']);
 const read=path=>worker.fetch(req('/review/v2/video/pool/'+path,'GET',{Authorization:'Bearer '+wp}),v);
 const meta=(await (await read('list')).json()).items.find(r=>r.id===id);
 assert.equal(meta.aim_stage,'POCKET');
 assert.equal(meta.has_training,false);
 const trace=await (await read(id+'/trace')).json();
 assert.deepEqual(trace.events[0].data.aim_drill,report.events[0].data.aim_drill);
 assert.deepEqual(trace.events[0].data.lab_control,report.events[0].data.lab_control);
});
