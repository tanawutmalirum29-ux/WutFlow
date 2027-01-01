import test from 'node:test';
import assert from 'node:assert/strict';
import {DatabaseSync} from 'node:sqlite';
import {readFileSync} from 'node:fs';
import {sha256} from './worker.mjs';
import {wbShapesRoute,normalizedMask} from './wb-shapes.mjs';
import {validateObservation} from './wb-observations.mjs';
const enc=new TextEncoder(),owner='abcd1234-abcd-0000-0000-000000000001',other='abcd1234-abcd-0000-0000-000000000002';
const token='O'.repeat(32),read='R'.repeat(32),shape='S'.repeat(32),otherToken='T'.repeat(32);
const profile='example.block.test';
const h='a'.repeat(64),h2='b'.repeat(64),common={schema:1,game_id:'wb',source:'real',review_status:'needs_validation',session_id:'session-1',profile_id:profile,game_package:profile,geometry_sha256:h};
const hex=b=>b.toString(16).padStart(16,'0');
const bit=(x,y)=>1n<<BigInt(8*y+x);
const batch={...common,provenance:'observed_full_tray',sequence:0,continuity:false,board:hex(0n),masks:['11','1/1','1'],capture_sha256:h,stamp_ms:1000};
let before=0n;for(let x=0;x<8;x++)if(x!==2&&x!==3)before|=bit(x,3);for(let y=0;y<8;y++)if(y!==3)before|=bit(3,y);
const transition={...common,provenance:'inferred_unique_rule_match',before:hex(before),after:hex(0n),before_tray:['11',null,'1/1'],after_tray:[null,null,'1/1'],before_capture_sha256:h,after_capture_sha256:h2,before_stamp_ms:1000,after_stamp_ms:1500,slot:0,mask:'11',x:2,y:3,candidate_cleared_rows_mask:8,candidate_cleared_cols_mask:8,row_count:1,col_count:1,refill_observed:false,candidate_after_placement:hex(before|bit(2,3)|bit(3,3))};
const helper={normalizedMask,profileAllowed:x=>x===profile};
function db(){const d=new DatabaseSync(':memory:');d.exec(readFileSync(new URL('./wb-observations-schema.sql',import.meta.url),'utf8'));return {d,DB:{prepare(sql){const s=d.prepare(sql);return {bind(...args){return {run:async()=>s.run(...args),first:async()=>s.get(...args),all:async()=>({results:s.all(...args)})}}}}}}}
async function fixture(){return {...db(),WB_KEYS:JSON.stringify({
 [await sha256(enc.encode(token))]:{owner,scopes:['observations_read','observations_write']},
 [await sha256(enc.encode(read))]:{owner,scopes:['observations_read']},
 [await sha256(enc.encode(shape))]:{owner,scopes:['read','write']},
 [await sha256(enc.encode(otherToken))]:{owner:other,scopes:['observations_read','observations_write']}})}}
async function call(e,{method='GET',bearer=token,payload,cursor='',id,raw}={}){
 const headers={authorization:'Bearer '+bearer};const body=raw??(payload?JSON.stringify(payload):undefined);
 if(body){headers['Content-Type']='application/json';headers['Idempotency-Key']=id??await sha256(enc.encode(body))}
 const req=new Request('https://example.test/v1/wb/observations'+(cursor?'?after='+cursor:''),{method,headers,...(body?{body}:{})});
 return wbShapesRoute(req,e,{sha256,response:(status,body)=>Response.json(body,{status})})
}
test('replay simultaneous row+column union, explicit tray states, refill hypothesis',()=>{
 assert.equal(validateObservation(batch,helper),'batch');assert.equal(validateObservation(transition,helper),'transition');
 const gameOver={...common,provenance:'observed_game_over',board:'ffffffffffffffff',remaining_masks:['11'],capture_sha256:h,stamp_ms:1000,ui_proof_type:'verified_template',ui_template_sha256:h,ui_region_sha256:h2,candidate_has_legal_move:false};
 assert.equal(validateObservation(gameOver,helper),'game_over');assert.throws(()=>validateObservation({...gameOver,candidate_has_legal_move:true},helper));
 assert.equal(validateObservation({...gameOver,board:hex(0n),candidate_has_legal_move:true},helper),'game_over');
 assert.equal(validateObservation({...transition,before_tray:['11',null,null],after_tray:['1','11','1/1'],refill_observed:true},helper),'transition');
 for(const bad of [{...transition,after:hex(1n)},{...transition,x:3},{...transition,candidate_cleared_cols_mask:0},{...transition,after_tray:['11',null,'1/1']},{...transition,refill_observed:true},{...transition,score:123},{...transition,review_status:'verified'},{...batch,masks:['11',null,'1']}])
   assert.throws(()=>validateObservation(bad,helper));
});
test('candidate append exact bytes, auth scopes, owner isolation, no promotion',async()=>{
 const e=await fixture(),raw=JSON.stringify(transition,null,1);
 assert.equal((await call(e,{method:'POST',bearer:read,payload:transition})).status,403);
 assert.equal((await call(e,{bearer:shape})).status,403);
 assert.equal((await call(e,{method:'POST',payload:transition,id:'0'.repeat(64)})).status,400);
 const a=await call(e,{method:'POST',raw});assert.equal(a.status,200);
 const receipt=await a.json();assert.equal(receipt.id,await sha256(enc.encode(raw)));assert.equal(receipt.verified,false);
 assert.equal((await call(e,{method:'POST',raw})).status,200);
 assert.equal(e.d.prepare('SELECT COUNT(*) AS n FROM wb_observations').get().n,1);
 const listing=await(await call(e,{bearer:read})).json();
 assert.equal(listing.items[0].payload_text,raw);assert.equal(listing.items[0].payload.review_status,'needs_validation');
 assert.equal(listing.items[0].review_status,'candidate');assert.equal(listing.items[0].verified,false);
 assert.equal((await(await call(e,{bearer:otherToken})).json()).items.length,0);
 e.d.close();
});
test('capacity and pagination retain source, duplicate succeeds at limit',async()=>{
 const e=await fixture();const first=await (await call(e,{method:'POST',payload:batch})).json();
 const s=e.d.prepare('INSERT INTO wb_observations VALUES(?,?,?,?,?,?)');
 e.d.exec('BEGIN');for(let i=0;i<8191;i++)s.run(owner,i.toString(16).padStart(64,'0'),'batch',profile,JSON.stringify(batch),1);e.d.exec('COMMIT');
 assert.equal((await call(e,{method:'POST',payload:{...batch,sequence:1}})).status,429);
 assert.equal((await call(e,{method:'POST',payload:batch})).status,200);
 const page=await(await call(e)).json();assert.equal(page.items.length,32);assert.equal(page.next,page.items.at(-1).id);
 assert.ok((await(await call(e,{cursor:page.next})).json()).items.every(row=>row.id>page.next));assert.equal(first.kind,'batch');
 e.d.close();
});

test('tray snapshot is photo-only candidate, supports uncertain masks and no fabricated board',async()=>{
 const snap={...common,provenance:'observed_tray_snapshot',sequence:0,masks:['01/10',null,'111'],capture_sha256:h,capture_evidence_sha256:h,stamp_ms:1000};
 assert.equal(validateObservation(snap,helper),'batch');
 for(const bad of [{...snap,board:hex(0n)},{...snap,continuity:true},{...snap,capture_evidence_sha256:h2},{...snap,masks:['11','1']},{...snap,review_status:'verified'}])assert.throws(()=>validateObservation(bad,helper));
 const e=await fixture(),r=await call(e,{method:'POST',payload:snap});assert.equal(r.status,200);
 const got=await(await call(e)).json();assert.deepEqual(got.items[0].payload,snap);assert.equal(got.items[0].verified,false);e.d.close();
});

test('score images and exact recommendation annotation stay candidate-only',()=>{
 const recommendation={slot:0,x:2,y:3,expected_board:transition.after,matched_observed:true};
 const r={...transition,before_evidence_sha256:h,after_evidence_sha256:h2,research:{score_layout:'score_board_tray',feedback_in_after:true,before_score_pixels_stable:true,after_score_pixels_stable:false,recommendation}};
 assert.equal(validateObservation(r,helper),'transition');
 assert.throws(()=>validateObservation({...r,research:{...r.research,recommendation:{...recommendation,matched_observed:false}}},helper));
 assert.throws(()=>validateObservation({...r,research:{...r.research,score:999}},helper));
 const {before_evidence_sha256,after_evidence_sha256,...withoutImages}=r;
 assert.throws(()=>validateObservation(withoutImages,helper));
 const unresolved={...common,provenance:'observed_transition_discrepancy',before:transition.before,after:transition.after,before_tray:transition.before_tray,after_tray:transition.after_tray,before_capture_sha256:h,after_capture_sha256:h2,before_stamp_ms:1000,after_stamp_ms:1500,slot:0,mask:'11',refill_observed:false,reason:'unresolved_advice_change',research:{score_layout:'none',feedback_in_after:false,before_score_pixels_stable:false,after_score_pixels_stable:false,recommendation:{...recommendation,matched_observed:null}}};
 assert.equal(validateObservation(unresolved,helper),'discrepancy');
 assert.throws(()=>validateObservation({...unresolved,research:{...unresolved.research,recommendation}},helper));
});

test('WB Auto diagnostics record refused and dispatched gestures without imagery or training promotion',async()=>{
 const start={type:'start',reason:'request_received',at_ms:1000,mode:'PENDING_AUTO',score_context:true};
 const attempt={type:'gesture_dispatch',reason:'path_checked',at_ms:1200,mode:'AUTO_PLAY',state:'EXECUTING',attempt:1,frame_stamp_ms:1100,board:hex(before),expected_board:hex(0n),masks:['11',null,'1/1'],slot:0,x:2,y:3,source_x:100,source_y:500,destination_x:200,destination_y:230,accepted:true,claimed:true};
 const payload={...common,provenance:'wb_auto_diagnostic',sequence:0,stamp_ms:1200,events:[start,attempt]};
 assert.equal(validateObservation(payload,helper),'discrepancy');
 for(const patch of [{type:'with space'},{reason:'http://secret.test'},{mode:'UNKNOWN'},{state:'OTHER'},{at_ms:-1},{accepted:'yes'},{board:'000'},{masks:['1','11']},{source_x:65536},{slot:3},{x:8},{device_private:'secret'},{frame_stamp_ms:0}])assert.throws(()=>validateObservation({...payload,events:[{...attempt,...patch}]},helper));
 for(const bad of [{...payload,events:[]},{...payload,events:Array(7).fill(start)},{...payload,capture_evidence_sha256:h},{...payload,review_status:'verified'}])assert.throws(()=>validateObservation(bad,helper));
 const e=await fixture();assert.equal((await call(e,{method:'POST',bearer:read,payload})).status,403);
 const receipt=await(await call(e,{method:'POST',payload})).json();assert.equal(receipt.kind,'discrepancy');assert.equal(receipt.verified,false);
 assert.equal((await call(e,{method:'POST',payload})).status,200);assert.equal(e.d.prepare('SELECT COUNT(*) AS n FROM wb_observations').get().n,1);
 const got=await(await call(e)).json();assert.deepEqual(got.items[0].payload,payload);assert.equal(got.items[0].verified,false);
 assert.equal((await(await call(e,{bearer:otherToken})).json()).items.length,0);e.d.close();
});
