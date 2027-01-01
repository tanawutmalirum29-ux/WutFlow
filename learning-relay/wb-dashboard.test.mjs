import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {wbDashboardCore} from './wb-dashboard-core.mjs';
import {wbDashboardRoute} from './wb-dashboard.mjs';

const c=wbDashboardCore();
const zero=()=>Array.from({length:8},()=>Array(8).fill(0));
const h='a'.repeat(64);
const row={id:h,profile:'com.example.synthetic_test',mask:'10/11',crop_sha256:h,confirmed_ms:1,status:'confirmed',provenance:'owner_confirmed',verified:false};
test('synthetic masks are bounded and preserve orientation',()=>{
  assert.deepEqual(c.mask('10/11').cells,[[0,0],[0,1],[1,1]]);
  assert.notEqual(c.mask('10/11').mask,c.mask('11/10').mask);
  for(const diagonal of ['01/10','100/010/001','001/010/100'])assert.equal(c.mask(diagonal).cells.length,diagonal==='01/10'?2:3);
  for(const invalid of ['0','01/01','1/1/0','10/01','100/000/001','1/11','2'])assert.throws(()=>c.mask(invalid));
});
test('synthetic cross clears simultaneously and input is immutable',()=>{
  const b=zero();for(let x=0;x<8;x++)b[2][x]=1;for(let y=0;y<8;y++)b[y][4]=1;b[2][4]=0;
  const move=c.place(b,'1',4,2);
  assert.deepEqual(move.rows,[2]);assert.deepEqual(move.columns,[4]);
  assert.equal(move.placed.flat().filter(Boolean).length,15);assert.equal(move.after.flat().filter(Boolean).length,0);assert.equal(b[2][4],0);
  assert.throws(()=>c.place(b,'11',7,0));assert.throws(()=>c.place(b,'1',0,2));
});
test('cloud response validates only owner-confirmed records, never promotes',()=>{
  assert.deepEqual(c.page({schema:1,owner:'test',items:[row],next:null}).items,[row]);
  assert.throws(()=>c.page({schema:1,owner:'test',items:[{...row,status:'pending'}],next:null}));
  assert.throws(()=>c.page({schema:1,owner:'test',items:[{...row,verified:true}],next:null}));
  assert.throws(()=>c.page({schema:1,owner:'test',items:[row,row],next:null}));
  assert.throws(()=>c.library([row,{...row,id:'b'.repeat(64)}]));
});
test('training command interpolation accepts bounded integers and whitelisted modes only',()=>{
  const v={mode:'replay',games:10,seed:1,maxBatches:5,beam:2,checkpoint:1,evalGames:2,resume:false};
  assert.match(c.commands(v),/tools\.wb\.training validate --dataset corpus\.json/);
  assert.match(c.commands(v),/train --dataset corpus\.json --out run-dir --games 10/);
  assert.match(c.commands({...v,mode:'solvable-conditioned'}),/generate-hardcases/);
  assert.match(c.commands({...v,mode:'solvable-conditioned'}),/evaluate.*--mode observed/);
  assert.throws(()=>c.commands({...v,mode:'replay; rm -rf /'}));
  assert.throws(()=>c.commands({...v,games:10000001}));
});
test('imported trace checks exact bitboards and intersection clear count',()=>{
  const before=zero();for(let x=0;x<8;x++)before[2][x]=1;for(let y=0;y<8;y++)before[y][4]=1;before[2][4]=0;
  const p=c.place(before,'1',4,2);
  const a={schema_version:1,source:'solver_search_trace',visited_nodes:7,elapsed_ms:1,termination:'EXHAUSTED',complete_batch:true,requested_pieces:1,completed:1,evaluation:123,proven_no_complete_batch:false,alternatives:[],steps:[{
    slot:0,x:4,y:2,mask:'1',before:c.toHex(before),placed:c.toHex(p.placed),after:c.toHex(p.after),cleared_rows_mask:4,cleared_cols_mask:16,removed_cells:15
  }]};
  assert.deepEqual(c.trace(a).steps[0].after,zero());
  assert.equal(c.trace({...a,alternatives:[{steps:a.steps,evaluation:120}]}).alternatives[0].evaluation,120);
  assert.throws(()=>c.trace({...a,alternatives:[{steps:[{...a.steps[0],removed_cells:16}],evaluation:120}]}));
  assert.throws(()=>c.trace({...a,steps:[{...a.steps[0],removed_cells:16}]}));
  assert.throws(()=>c.trace({...a,steps:[{...a.steps[0],after:'0000000000000001'}]}));
});
test('candidate observations preserve raw payload, not verification',()=>{
  const payload_text='{"source":"real","before":"0000000000000000"}';
  const obs={id:createHash('sha256').update(payload_text).digest('hex'),kind:'transition',profile:'com.example.synthetic_test',received_ms:1,review_status:'candidate',verified:false,payload:JSON.parse(payload_text),payload_text};
  const p=c.observationPage({schema:1,owner:'test',items:[obs],next:null});
  assert.equal(p.items[0].payload_text,payload_text);
  assert.throws(()=>c.observationPage({schema:1,owner:'test',items:[{...obs,verified:true}],next:null}));
});
test('candidate review never auto-approves hash or simulator match',()=>{
  const p={source:'real',profile_id:'com.example.synthetic_test',provenance:'observed_full_tray',session_id:'test',capture_sha256:h,capture_evidence_sha256:'b'.repeat(64),board:'0000000000000000',masks:['1','11','1/1']};
  const o={id:h,kind:'batch',profile:p.profile_id,review_status:'candidate',verified:false,payload:p};
  assert.deepEqual(c.reviewCandidate(o).capture,[h]);
  assert.throws(()=>c.decision(o,'fixture reviewer',false));
  assert.throws(()=>c.decision(o,'',true));
  assert.throws(()=>c.decision(o,'fixture reviewer',true));
  assert.throws(()=>c.decision(o,'fixture reviewer',true,new Map([['capture',h]])));
  const d=c.decision(o,'fixture reviewer',true,new Map([['capture','b'.repeat(64)]]));assert.equal(d.attestation,'actual_visible_evidence_reviewed');assert.deepEqual(d.evidence_sha256,['b'.repeat(64)]);
});
test('event crop must match explicit evidence reference, not capture hash',()=>{
  const crop_png="iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAFElEQVR4nGOUW9XEgA0wYRUdtBIABe8BWkXdCEoAAAAASUVORK5CYII=",bytes=Buffer.from(crop_png,'base64'),digest=createHash('sha256').update(bytes).digest('hex');
  const o={id:h,kind:'batch',review_status:'candidate',verified:false,payload:{capture_sha256:h,capture_evidence_sha256:digest}};
  const e={schema:1,id:h,role:'capture',crop_png,crop_sha256:digest,bytes:bytes.length,width:8,height:8,review_status:'candidate',verified:false};
  assert.deepEqual(Buffer.from(c.observationCrop(e,o,'capture')),bytes);
  assert.throws(()=>c.observationCrop({...e,crop_sha256:h},o,'capture'));
  assert.throws(()=>c.observationCrop({...e,width:9},o,'capture'));
  assert.throws(()=>c.expectedEvidence({...o,payload:{capture_sha256:h}}));
});
test('actual-import artifact summary does not manufacture absent metrics',()=>{
  const result=c.importSummary({schema:1,champion:{mean_placements:5},candidate:{mean_placements:6},source:'simulation'});
  assert.deepEqual(result.comparison,[{metric:'mean_placements',champion:5,candidate:6}]);
  assert.equal(result.intervals.conditional,null);
  assert.equal(c.importSummary({schema:1}).fields.length,0);
  assert.throws(()=>c.importSummary({schema:1,cases:[{hard_case_id:'x',source:'synthetic_test',board:'bad',masks:['1'],remaining:[]}]}));
});
test('dashboard route is empty of account data and restricts code/network origins',async()=>{
  const res=await wbDashboardRoute(new Request('https://example.test/wb-dashboard'));
  assert.equal(res.status,200);assert.equal(res.headers.get('cache-control'),'no-store');
  const html=await res.text();assert.match(html,/id="token" type="password"/);assert.match(html,/ยืนยันจากผู้ใช้/);
  assert.doesNotMatch(html,/localStorage|sessionStorage|Authorization:\s*Bearer [a-z0-9]+/);
  const script=html.match(/<script>([\s\S]*)<\/script>/)[1];
  const hash=createHash('sha256').update(script).digest('base64');
  assert.ok(res.headers.get('content-security-policy').includes("script-src 'sha256-"+hash+"'"));
  assert.match(res.headers.get('content-security-policy'),/connect-src 'self'/);
  assert.equal(await (await wbDashboardRoute(new Request('https://example.test/wb-dashboard',{method:'HEAD'}))).text(),'');
  assert.equal((await wbDashboardRoute(new Request('https://example.test/wb-dashboard',{method:'POST'}))).status,405);
  assert.equal(await wbDashboardRoute(new Request('https://example.test/v1/wp-lab/session')),null);
});

test('Auto diagnostic may be inspected but never reviewed as image or training evidence',()=>{
 const p={source:'real',profile_id:'com.example.synthetic_test',provenance:'wb_auto_diagnostic',session_id:'test',events:[{type:'gesture_dispatch',reason:'path_blocked',at_ms:1,mode:'AUTO_PLAY'}]};
 const o={id:h,kind:'discrepancy',profile:p.profile_id,review_status:'candidate',verified:false,payload:p};
 assert.throws(()=>c.expectedEvidence(o));assert.throws(()=>c.reviewCandidate(o));assert.throws(()=>c.decision(o,'fixture reviewer',true,new Map()));
});
