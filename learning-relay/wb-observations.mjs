// Score-free candidate observations from real WB capture. The field replay
// demonstrates consistency with the hypothesis, not verified game rules.
const HASH=/^[a-f0-9]{64}$/, BOARD=/^[a-f0-9]{16}$/, SESSION=/^[A-Za-z0-9_-]{1,120}$/;
const MAX_BODY=4096, CAP=8192;
const common=['schema','game_id','source','review_status','provenance','session_id','profile_id','game_package','geometry_sha256'];
const transitionFields=[...common,'before','after','before_tray','after_tray','before_capture_sha256','after_capture_sha256','before_stamp_ms','after_stamp_ms','slot','mask','x','y','candidate_cleared_rows_mask','candidate_cleared_cols_mask','row_count','col_count','refill_observed','candidate_after_placement'];
const discrepancyFields=[...common,'before','after','before_tray','after_tray','before_capture_sha256','after_capture_sha256','before_stamp_ms','after_stamp_ms','slot','mask','refill_observed','reason'];
const batchFields=[...common,'sequence','continuity','board','masks','capture_sha256','stamp_ms'];
const snapshotFields=[...common,'sequence','masks','capture_sha256','capture_evidence_sha256','stamp_ms'];
const diagnosticFields=[...common,'sequence','stamp_ms','events'];
const diagnosticRequired=['type','reason','at_ms','mode'];
const diagnosticStates=new Set(['OBSERVING','WAIT_STABLE','ASSISTING','PLANNING','EXECUTING','VERIFYING','WAIT_REFILL','SAFE_PAUSE','STOPPED','GAME_OVER']);
const diagnosticModes=new Set(['OBSERVE','ASSIST','AUTO_PLAY','PENDING_AUTO']);
const gameOverFields=[...common,'board','remaining_masks','capture_sha256','stamp_ms','ui_proof_type','ui_template_sha256','ui_region_sha256','candidate_has_legal_move'];
const only=(o,fields)=>o&&typeof o==='object'&&!Array.isArray(o)&&Object.keys(o).length===fields.length&&fields.every(k=>Object.hasOwn(o,k));
const exactWithEvidence=(o,fields,parts,allowResearch=false)=>{
  const evidenceFields=parts.map(r=>r+'_evidence_sha256');
  const actual=allowResearch&&Object.hasOwn(o,'research')?[...fields,'research']:fields;
  return only(o,actual)||only(o,[...actual,...evidenceFields])&&evidenceFields.every(k=>isHash(o[k]));
};
const ints=(n,min,max)=>Number.isSafeInteger(n)&&n>=min&&n<=max;
const isHash=s=>typeof s==='string'&&HASH.test(s);
const board=s=>typeof s==='string'&&BOARD.test(s);
const fromHex=s=>BigInt('0x'+s);
const bit=(x,y)=>1n<<BigInt(y*8+x);
function pop(n){let k=0;while(n){n&=n-1;k++}return k}
function clearPlaced(placed){
  let rr=0,cc=0,clear=0n;
  for(let y=0;y<8;y++){const line=255n<<BigInt(y*8);if((placed&line)===line){rr|=1<<y;clear|=line}}
  for(let x=0;x<8;x++){let line=0n;for(let y=0;y<8;y++)line|=bit(x,y);if((placed&line)===line){cc|=1<<x;clear|=line}}
  return {rr,cc,after:placed&~clear};
}
function replay(e){
  const rows=e.mask.split('/'),w=rows[0].length,h=rows.length;
  if(e.x+w>8||e.y+h>8)return false;
  let placement=0n;
  for(let y=0;y<h;y++)for(let x=0;x<w;x++)if(rows[y][x]==='1')placement|=bit(e.x+x,e.y+y);
  const before=fromHex(e.before);
  if(before&placement)return false;
  const placed=before|placement;
  if(placed!==fromHex(e.candidate_after_placement))return false;
  const {rr,cc,after}=clearPlaced(placed);
  return rr===e.candidate_cleared_rows_mask&&cc===e.candidate_cleared_cols_mask&&
    pop(rr)===e.row_count&&pop(cc)===e.col_count&&after===fromHex(e.after);
}
// Score research is image-only; recommendation metadata is independently
// replayed, and never turns an ambiguous screen change into a labelled move.
function validateResearch(o,transition,normalizedMask){
  if(!Object.hasOwn(o,'research'))return true;
  const r=o.research;if(!r||!only(r,Object.hasOwn(r,'recommendation')?['score_layout','feedback_in_after','before_score_pixels_stable','after_score_pixels_stable','recommendation']:['score_layout','feedback_in_after','before_score_pixels_stable','after_score_pixels_stable']))return false;
  if(!['none','score_board_tray'].includes(r.score_layout)||typeof r.feedback_in_after!=='boolean'||typeof r.before_score_pixels_stable!=='boolean'||typeof r.after_score_pixels_stable!=='boolean')return false;
  if((r.score_layout!=='none'||r.feedback_in_after||r.before_score_pixels_stable||r.after_score_pixels_stable)&&(!isHash(o.before_evidence_sha256)||!isHash(o.after_evidence_sha256)))return false;
  if(!Object.hasOwn(r,'recommendation'))return true;
  const a=r.recommendation;if(!only(a,['slot','x','y','expected_board','matched_observed'])||!ints(a.slot,0,2)||!ints(a.x,0,7)||!ints(a.y,0,7)||!board(a.expected_board))return false;
  const mask=o.before_tray?.[a.slot];if(typeof mask!=='string'||!normalizedMask(mask))return false;
  const rows=mask.split('/');if(a.x+rows[0].length>8||a.y+rows.length>8)return false;
  let placement=0n;for(let y=0;y<rows.length;y++)for(let x=0;x<rows[0].length;x++)if(rows[y][x]==='1')placement|=bit(a.x+x,a.y+y);
  const before=fromHex(o.before);if((before&placement)!==0n||clearPlaced(before|placement).after!==fromHex(a.expected_board))return false;
  return transition?a.matched_observed===(a.slot===o.slot&&a.x===o.x&&a.y===o.y):a.matched_observed===null;
}
function legalMove(boardMask,masks){
  const occupied=fromHex(boardMask);
  for(const mask of masks){
    const rows=mask.split('/'),w=rows[0].length,h=rows.length;
    let piece=0n;for(let y=0;y<h;y++)for(let x=0;x<w;x++)if(rows[y][x]==='1')piece|=bit(x,y);
    for(let y=0;y<=8-h;y++)for(let x=0;x<=8-w;x++)if(!(occupied&(piece<<BigInt(y*8+x))))return true;
  }
  return false;
}
// Bounded device diagnostics are not rule/shape evidence. Accept only
// structured enums, geometry and booleans; never arbitrary text or images.
function validAutoEvent(e,normalizedMask){
  if(!e||typeof e!=='object'||Array.isArray(e)||!diagnosticRequired.every(k=>Object.hasOwn(e,k)))return false;
  const code=(v,n)=>typeof v==='string'&&v.length<=n&&/^[a-z][a-z0-9_]*$/.test(v);
  const checks={type:v=>code(v,48),reason:v=>code(v,64),at_ms:v=>ints(v,0,Number.MAX_SAFE_INTEGER),mode:v=>diagnosticModes.has(v),
    state:v=>diagnosticStates.has(v),attempt:v=>ints(v,0,1000000000),frame_stamp_ms:v=>ints(v,1,Number.MAX_SAFE_INTEGER),
    board,expected_board:board,masks:v=>Array.isArray(v)&&v.length===3&&v.every(m=>m===null||normalizedMask(m)),
    slot:v=>ints(v,0,2),x:v=>ints(v,0,7),y:v=>ints(v,0,7),
    source_x:v=>ints(v,0,65535),source_y:v=>ints(v,0,65535),destination_x:v=>ints(v,0,65535),destination_y:v=>ints(v,0,65535),
    accepted:v=>typeof v==='boolean',claimed:v=>typeof v==='boolean',score_context:v=>typeof v==='boolean',scene_present:v=>typeof v==='boolean',hud_matches:v=>typeof v==='boolean'};
  return Object.entries(e).every(([k,v])=>Object.hasOwn(checks,k)&&checks[k](v));
}
export function validateObservation(o,{normalizedMask,profileAllowed}){
  if(!o||o.schema!==1||o.game_id!=='wb'||o.source!=='real'||o.review_status!=='needs_validation'||
      typeof o.session_id!=='string'||!SESSION.test(o.session_id)||!profileAllowed(o.profile_id)||
      o.game_package!==o.profile_id||!isHash(o.geometry_sha256))throw Error('schema');
  if(o.provenance==='wb_auto_diagnostic'){
    if(!only(o,diagnosticFields)||!ints(o.sequence,0,1000000000)||!ints(o.stamp_ms,1,Number.MAX_SAFE_INTEGER)||
      !Array.isArray(o.events)||o.events.length<1||o.events.length>6||!o.events.every(e=>validAutoEvent(e,normalizedMask)))throw Error('auto_diagnostic');
    return 'discrepancy'; // existing DB kind; distinct provenance, never a training observation
  }
  // Full visible tray crop for discovery alone. Null masks explicitly mean
  // geometry was visible but the identity is uncertain. Never a rule/refill event.
  if(o.provenance==='observed_tray_snapshot'){
    if(!only(o,snapshotFields)||!ints(o.sequence,0,1000000000)||!ints(o.stamp_ms,1,Number.MAX_SAFE_INTEGER)||
      !Array.isArray(o.masks)||o.masks.length!==3||!o.masks.every(m=>m===null||normalizedMask(m))||
      !isHash(o.capture_sha256)||o.capture_sha256!==o.capture_evidence_sha256)throw Error('tray_snapshot');
    return 'batch'; // existing DB kind; provenance distinguishes discovery from rule evidence
  }
  if(o.provenance==='observed_full_tray'){
    if(!exactWithEvidence(o,batchFields,['capture'])||!ints(o.sequence,0,1000000000)||typeof o.continuity!=='boolean'||!board(o.board)||
      !Array.isArray(o.masks)||o.masks.length!==3||!o.masks.every(normalizedMask)||!isHash(o.capture_sha256)||!ints(o.stamp_ms,1,Number.MAX_SAFE_INTEGER))throw Error('batch');
    return 'batch';
  }
  if(o.provenance==='observed_game_over'){
    if(!exactWithEvidence(o,gameOverFields,['capture','ui'])||!board(o.board)||!Array.isArray(o.remaining_masks)||o.remaining_masks.length<1||
      o.remaining_masks.length>3||!o.remaining_masks.every(normalizedMask)||!isHash(o.capture_sha256)||!ints(o.stamp_ms,1,Number.MAX_SAFE_INTEGER)||
      o.ui_proof_type!=='verified_template'||!isHash(o.ui_template_sha256)||!isHash(o.ui_region_sha256)||
      typeof o.candidate_has_legal_move!=='boolean'||legalMove(o.board,o.remaining_masks)!==o.candidate_has_legal_move)throw Error('game_over');
    // The device's claimed visual proof reference is not independently verified
    // here; preserve the candidate (including potential rule contradictions).
    return 'game_over';
  }
  const tray=t=>Array.isArray(t)&&t.length===3&&t.every(x=>x===null||normalizedMask(x));
  if(o.provenance==='observed_transition_discrepancy'){
    if(!exactWithEvidence(o,discrepancyFields,['before','after'],true)||!board(o.before)||!board(o.after)||!tray(o.before_tray)||!tray(o.after_tray)||
      !isHash(o.before_capture_sha256)||!isHash(o.after_capture_sha256)||o.before_capture_sha256===o.after_capture_sha256||
      !ints(o.before_stamp_ms,1,Number.MAX_SAFE_INTEGER)||!ints(o.after_stamp_ms,o.before_stamp_ms+1,Number.MAX_SAFE_INTEGER)||
      !ints(o.slot,0,2)||!normalizedMask(o.mask)||o.before_tray[o.slot]!==o.mask||
      typeof o.refill_observed!=='boolean'||!['no_rule_match','ambiguous_placement','unresolved_advice_change'].includes(o.reason))throw Error('discrepancy');
    if(!validateResearch(o,false,normalizedMask))throw Error('research');
    if(o.reason==='unresolved_advice_change'){
      if(o.refill_observed||o.research?.recommendation?.slot!==o.slot||(o.before===o.after&&o.before_tray.every((m,i)=>m===o.after_tray[i])))throw Error('unresolved_advice');
      return 'discrepancy';
    }
    const expected=o.before_tray.slice();expected[o.slot]=null;
    if(o.refill_observed){if(expected.some(x=>x!==null)||o.after_tray.some(x=>x===null))throw Error('refill')}
    else if(expected.some((x,i)=>x!==o.after_tray[i]))throw Error('tray');
    const rows=o.mask.split('/'),w=rows[0].length,h=rows.length,before=fromHex(o.before),after=fromHex(o.after);
    let piece=0n,count=0;
    for(let y=0;y<h;y++)for(let x=0;x<w;x++)if(rows[y][x]==='1')piece|=bit(x,y);
    for(let y=0;y<=8-h;y++)for(let x=0;x<=8-w;x++){
      const placement=piece<<BigInt(y*8+x);
      if(!(placement&before)&&clearPlaced(placement|before).after===after)count++;
      if(count>1)break;
    }
    if(o.reason==='no_rule_match'?count!==0:count<=1)throw Error('discrepancy_match_count');
    return 'discrepancy';
  }

  if(o.provenance!=='inferred_unique_rule_match'||!exactWithEvidence(o,transitionFields,['before','after'],true)||!board(o.before)||!board(o.after)||!tray(o.before_tray)||!tray(o.after_tray)||
    !isHash(o.before_capture_sha256)||!isHash(o.after_capture_sha256)||o.before_capture_sha256===o.after_capture_sha256||
    !ints(o.before_stamp_ms,1,Number.MAX_SAFE_INTEGER)||!ints(o.after_stamp_ms,o.before_stamp_ms+1,Number.MAX_SAFE_INTEGER)||
    !ints(o.slot,0,2)||!normalizedMask(o.mask)||o.before_tray[o.slot]!==o.mask||
    !ints(o.x,0,7)||!ints(o.y,0,7)||!ints(o.candidate_cleared_rows_mask,0,255)||!ints(o.candidate_cleared_cols_mask,0,255)||
    !ints(o.row_count,0,8)||!ints(o.col_count,0,8)||typeof o.refill_observed!=='boolean'||!board(o.candidate_after_placement))throw Error('transition');
  const expected=o.before_tray.slice();expected[o.slot]=null;
  if(o.refill_observed){
    if(expected.some(x=>x!==null)||o.after_tray.some(x=>x===null))throw Error('refill');
  }else if(expected.some((x,i)=>x!==o.after_tray[i]))throw Error('tray');
  if(!replay(o))throw Error('replay');
  if(!validateResearch(o,true,normalizedMask))throw Error('research');
  return 'transition';
}
async function bounded(req){
  if(Number(req.headers.get('content-length'))>MAX_BODY||!req.body)throw Error('size');
  const reader=req.body.getReader(),chunks=[];let n=0;
  try{while(true){const {done,value}=await reader.read();if(done)break;n+=value.length;if(n>MAX_BODY){await reader.cancel();throw Error('size')}chunks.push(value)}}finally{reader.releaseLock()}
  if(!n)throw Error('empty');
  const raw=new Uint8Array(n);let p=0;for(const c of chunks){raw.set(c,p);p+=c.length}
  return raw;
}
const INSERT=`INSERT OR IGNORE INTO wb_observations(owner,id,kind,profile,payload,received_ms)
SELECT ?,?,?,?,?,? WHERE COALESCE((SELECT used FROM wb_observation_counts WHERE owner=?),0) < ${CAP}`;
export async function wbObservationRoute(req,env,principal,helpers){
  const {response,sha256}=helpers,fail=(status,error)=>response(status,{error}),owner=principal.owner,db=env.DB;
  if(new URL(req.url).pathname!=='/v1/wb/observations')return fail(404,'route');
  if(req.method==='POST'){
    if(!principal.scopes.includes('observations_write'))return fail(403,'scope');
    let raw,text,payload,kind,id;
    try{
      raw=await bounded(req);text=new TextDecoder('utf-8',{fatal:true}).decode(raw);
      payload=JSON.parse(text);kind=validateObservation(payload,helpers);id=await sha256(raw);
    }catch{return fail(400,'invalid_candidate')}
    if(req.headers.get('Idempotency-Key')!==id)return fail(400,'idempotency');
    await db.prepare(INSERT).bind(owner,id,kind,payload.profile_id,text,Date.now(),owner).run();
    const row=await db.prepare('SELECT id,kind,profile,payload,received_ms FROM wb_observations WHERE owner=? AND id=?').bind(owner,id).first();
    if(!row)return fail(429,'observation_capacity_reached');
    if(row.payload!==text)return fail(409,'conflict');
    return response(200,{schema:1,owner,id,kind,profile:row.profile,received_ms:row.received_ms,review_status:'candidate',verified:false});
  }
  if(req.method!=='GET')return fail(405,'method');
  if(!principal.scopes.includes('observations_read'))return fail(403,'scope');
  const after=new URL(req.url).searchParams.get('after')||'';
  if(after&&!HASH.test(after))return fail(400,'cursor');
  const q=await db.prepare('SELECT id,kind,profile,payload,received_ms FROM wb_observations WHERE owner=? AND id>? ORDER BY id LIMIT 33').bind(owner,after).all();
  const rows=q.results.slice(0,32).map(r=>({...r,payload_text:r.payload,payload:JSON.parse(r.payload),review_status:'candidate',verified:false}));
  return response(200,{schema:1,owner,items:rows,next:q.results.length>32?rows[31].id:null});
}
