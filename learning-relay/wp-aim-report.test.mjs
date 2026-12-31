import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {validAimMastery,validAimProfile,wpAimReportRoute} from './wp-aim-report.mjs';
const report=()=>{
  let round=0;
  return {schema:1,game_id:'pool',kind:'aim_mastery',session_id:'e1111111-2222-4333-8444-555555555555',
    app_version:'1.1.10',model_version:'1.0.0',stage:'BALL',rounds:108,locked:108,aligned:0,failed:0,cancelled:0,evaluated_blocks:3,
    bands:Array.from({length:36},()=>[3,0,3000,3]),
    proofs:Array.from({length:3},()=>Array.from({length:36},(_,b)=>({round:++round,planned_band:b,goal_deg:180,
      before_deg:180-(b%18===17?179:(b%18+1)*10)*(b<18?1:-1),actual_deg:180.05,error_deg:.05,elapsed_ms:1000,
      drags:1,parts:2,travel_px:20,status:'LOCKED'})))};
};
test('independent proof verifies 108 distinct measured turns, rejects missing or forged angle',()=>{
  assert.equal(validAimMastery(report()),true);
  for(const f of [r=>r.proofs.pop(),r=>r.proofs[0][0].actual_deg=181,r=>r.proofs[0][0].planned_band=1,
    r=>r.proofs[0][0].drags=0,r=>r.proofs[0][0].before_deg=180,
    r=>r.proofs[0].slice(0,2).forEach(x=>x.elapsed_ms=4100),
    r=>r.proofs[0].slice(0,4).forEach(x=>{x.drags=2;x.parts=2}),
    r=>r.proofs[0][0].screenshot='no']) {
    const r=report();f(r);assert.equal(validAimMastery(r),false);
  }
});
test('pocket mastery may carry only a verified numeric power and route type',()=>{
  const r=report();r.stage='POCKET';r.power_pct=60;r.route_kind='bank';
  assert.equal(validAimMastery(r),true);
  r.power_pct=101;assert.equal(validAimMastery(r),false);
  r.power_pct=60;r.route_kind='anything';assert.equal(validAimMastery(r),false);
});
test('stopped session can upload measured aggregates without completing a proof',()=>{
  const r=report();
  r.kind='aim_session';r.outcome='STOPPED';r.rounds=1;r.locked=1;r.evaluated_blocks=0;r.proofs=[];
  r.bands=Array.from({length:36},(_,i)=>i===0?[1,0,1000,1]:[0,0,0,0]);
  r.recent=[{round:1,before_deg:170,goal_deg:180,actual_deg:180.05,error_deg:.05,elapsed_ms:1000,drags:1,parts:2,status:'LOCKED'}];
  r.drag_histogram=[['LOCKED',1,1]];r.lane_gain=[{geometry:'1280x720/1024x576/24',lane:31270,n:1,mean:.97,mode_count:1,modes:[97]}];
  assert.equal(validAimMastery(r),true);
  r.drag_histogram[0][2]=2;assert.equal(validAimMastery(r),false);
  r.drag_histogram[0][2]=1;r.outcome='MASTERED';assert.equal(validAimMastery(r),false);
});
test('numeric profile recovery preserves the 123 historical counts without inventing raw rounds',()=>{
  const r={schema:1,game_id:'pool',kind:'aim_profile',session_id:report().session_id,
    app_version:'1.2.1',model_version:'1.0.0',coverage_v1:{},coverage_v2:{BALL:{3:{attempts:123,success:118,mean_ms:2900,mean_drags:1.1,mean_px:140,recent_failure:.04}}},
    swipes_v1:{'1280x720/1024x576/24':[[31270,.97414,0,1,900,1]]},last:{round:123,status:'LOCKED'}};
  assert.equal(validAimProfile(r),true);
  r.coverage_v2.BALL[3].success=124;assert.equal(validAimProfile(r),false);
  r.coverage_v2.BALL[3].success=118;r.last.image='no';assert.equal(validAimProfile(r),false);
});
test('write-only intake, idempotent retry, private review and acknowledgement',async()=>{
  const rows=new Map(),token='a'.repeat(40);
  const env={ADMIN_TOKEN:token,WP_REVIEW_TOKEN:'b'.repeat(40),DB:{prepare(sql){let args=[];return {
    bind(...a){args=a;return this},
    async run(){if(sql.startsWith('INSERT')){if(rows.has(args[1]))return {meta:{changes:0}};
      rows.set(args[1],{id:args[0],session_id:args[1],arrived:args[2],payload:args[3]});return {meta:{changes:1}}}
      if(sql.startsWith('UPDATE'))for(const r of rows.values())if(r.id===args[0])r.payload=null;
      return {meta:{changes:0}}},
    async first(){return sql.includes('session_id=?')?rows.get(args[0]):[...rows.values()].find(r=>r.id===args[0])},
    async all(){return {results:[...rows.values()].filter(r=>r.payload).map(({payload,...r})=>r)}}};}}};
  const helpers={sha256:async b=>createHash('sha256').update(b).digest('hex'),equal:async(a,b)=>a===b,response:(status,obj)=>Response.json(obj,{status})};
  const call=async(path,method='GET',body,auth=false,key)=>wpAimReportRoute(new Request('https://test.invalid'+path,{
    method,body,headers:{...(auth?{Authorization:'Bearer '+(auth==='wp'?env.WP_REVIEW_TOKEN:token)}:{}),...(body?{'Content-Type':'application/json','Idempotency-Key':key}: {})}}),env,helpers);
  const body=JSON.stringify(report()),digest=await helpers.sha256(body);
  assert.equal((await call('/v1/wp-aim/submit','POST',body,false,'wrong')).status,400);
  for(const status of [201,200]){
    const result=await call('/v1/wp-aim/submit','POST',body,false,digest);
    assert.equal(result.status,status);assert.equal((await result.json()).sha256,digest);
  }
  const conflict=report();conflict.app_version='1.1.11';const other=JSON.stringify(conflict);
  assert.equal((await call('/v1/wp-aim/submit','POST',other,false,await helpers.sha256(other))).status,409);
  assert.equal((await call('/review/v1/wp-aim/list')).status,401);
  assert.equal((await (await call('/review/v1/wp-aim/list','GET',undefined,'wp')).json()).items.length,1);
  assert.equal((await call('/review/v1/wp-aim/'+digest+'/ack','POST',undefined,'wp')).status,401);
  assert.equal(await (await call('/review/v1/wp-aim/'+digest,'GET',undefined,true)).text(),body);
  assert.equal((await call('/review/v1/wp-aim/'+digest+'/ack','POST',undefined,true)).status,200);
  assert.equal((await (await call('/review/v1/wp-aim/list','GET',undefined,true)).json()).items.length,0);
  assert.equal((await call('/v1/wp-aim/submit','POST',body,false,digest)).status,200);
});

test('queued stop report validates per-target totals and refuses partial graduation',()=>{
  const r=report();
  r.kind='aim_session';r.outcome='STOPPED';r.rounds=2;r.locked=1;r.failed=1;r.evaluated_blocks=0;r.proofs=[];
  r.bands=Array.from({length:36},(_,i)=>i===0?[1,0,1000,1]:[0,0,0,0]);
  r.recent=[{round:1,before_deg:170,goal_deg:180,actual_deg:180.05,error_deg:.05,elapsed_ms:1000,drags:1,parts:1,status:'LOCKED'},
    {round:2,before_deg:100,goal_deg:180,elapsed_ms:4000,drags:0,parts:0,status:'FAILED'}];
  r.drag_histogram=[['LOCKED',1,1],['FAILED',0,1]];r.lane_gain=[];
  r.targets=[{slot:1,rounds:1,locked:1,aligned:0,failed:0,cancelled:0,deferred:0,proof_sets:0,mastered:false},
    {slot:2,rounds:1,locked:0,aligned:0,failed:1,cancelled:0,deferred:1,proof_sets:0,mastered:false}];
  assert.equal(validAimMastery(r),true);
  // The editor may contain more than 15 object balls; the envelope's
  // actual byte budget, not a regulation rack, bounds the report.
  for(let i=3;i<=16;i++)r.targets.push({slot:i,rounds:0,locked:0,aligned:0,failed:0,cancelled:0,deferred:0,proof_sets:0,mastered:false});
  assert.equal(validAimMastery(r),true);
  r.targets[1].rounds=2;assert.equal(validAimMastery(r),false);
  r.targets[1].rounds=1;r.targets[0].mastered=true;assert.equal(validAimMastery(r),false);
  r.targets[0].mastered=false;r.outcome='MASTERED';assert.equal(validAimMastery(r),false);
});
