// Numeric completion reports only. No screenshots, video, credentials or
// free-text fields. Write-only intake with hash receipts; admin-only reads.
const hash=/^[a-f0-9]{64}$/;
const uuid=/^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/;
const version=/^\d{1,6}\.\d{1,6}\.\d{1,6}$/;
const count=n=>Number.isSafeInteger(n)&&n>=0;
const angle=n=>Number.isFinite(n)&&n>=0&&n<=360;
const err=(goal,before)=>(goal-before+540)%360-180;
const band=d=>Math.min(18,Math.max(1,Math.floor((Math.abs(d)+5)/10)))-1+(d<0?18:0);
const only=(o,keys)=>o&&typeof o==='object'&&!Array.isArray(o)&&Object.keys(o).length===keys.length&&keys.every(k=>Object.hasOwn(o,k));
const schema='CREATE TABLE IF NOT EXISTS wp_aim_reports (id TEXT PRIMARY KEY,session_id TEXT NOT NULL UNIQUE,arrived INTEGER NOT NULL,payload TEXT)';
const enc=new TextEncoder(),dec=new TextDecoder('utf-8',{fatal:true});
const MAX=256*1024;

export function validAimMastery(o){
  const keys='schema game_id kind session_id app_version model_version stage rounds locked aligned failed cancelled evaluated_blocks proofs bands'.split(' ');
  const plan=o&&Object.hasOwn(o,'power_pct');
  const session=o?.kind==='aim_session';
  if(plan)keys.push('power_pct','route_kind');
  if(session)keys.push('outcome','recent','drag_histogram','lane_gain');
  const queued=session&&Object.hasOwn(o,'targets');
  if(queued)keys.push('targets');
  if(!only(o,keys)|| (plan&&(o.stage!=='POCKET'||!count(o.power_pct)||o.power_pct<1||o.power_pct>100||!['direct','cut','bank','kick','kick+bank'].includes(o.route_kind)))||
    o.schema!==1||o.game_id!=='pool'||(!session&&o.kind!=='aim_mastery')||typeof o.session_id!=='string'||!uuid.test(o.session_id)||
    typeof o.app_version!=='string'||typeof o.model_version!=='string'||!version.test(o.app_version)||!version.test(o.model_version)||!['BALL','POCKET'].includes(o.stage)||
    ![o.rounds,o.locked,o.aligned,o.failed,o.cancelled,o.evaluated_blocks].every(count)||
    o.rounds!==o.locked+o.aligned+o.failed+o.cancelled||o.rounds<1||
    !Array.isArray(o.bands)||o.bands.length!==36||!o.bands.every(r=>Array.isArray(r)&&r.length===4&&r.every(count)&&r[1]<=r[0])||
    o.bands.reduce((n,r)=>n+r[0],0)>o.rounds||!Array.isArray(o.proofs)||o.proofs.length>3)return false;
  if(session){
    if(!['STOPPED','MASTERED'].includes(o.outcome)|| !sessionDetails(o) || (queued&&!targetDetails(o)) ||
       (o.outcome==='MASTERED'?o.proofs.length!==3:o.proofs.length===3))return false;
  }else if(o.proofs.length!==3)return false;
  if(o.locked<36*o.proofs.length||o.evaluated_blocks<o.proofs.length)return false;
  let last=0;
  for(const block of o.proofs){
    if(!Array.isArray(block)||block.length!==36)return false;
    let fast=0,one=0;const used=new Set();
    for(const r of block){
      if(!only(r,'round before_deg goal_deg actual_deg error_deg elapsed_ms drags parts status planned_band travel_px'.split(' '))||
        !count(r.round)||r.round<=last||r.round>o.rounds||r.status!=='LOCKED'||
        ![r.before_deg,r.goal_deg,r.actual_deg].every(angle)||!Number.isFinite(r.error_deg)||r.error_deg<0||r.error_deg>.2||
        Math.abs(err(r.goal_deg,r.actual_deg))>.200000001||
        Math.abs(Math.abs(err(r.goal_deg,r.actual_deg))-r.error_deg)>.00002||
        ![r.elapsed_ms,r.drags,r.parts,r.planned_band].every(count)||r.drags<1||r.parts<r.drags||
        r.planned_band>=36||Math.abs(err(r.goal_deg,r.before_deg))<5||band(err(r.goal_deg,r.before_deg))!==r.planned_band||
        !Number.isFinite(r.travel_px)||r.travel_px<0||used.has(r.planned_band))return false;
      used.add(r.planned_band);last=r.round;
      fast+=r.elapsed_ms<=4000?1:0;one+=r.drags===1?1:0;
    }
    if(fast<35||one<33)return false;
  }
  return o.bands.every(r=>r[0]>=o.proofs.length);
}

// A queued session cannot graduate because only one target passed. The
// headline counts must exactly equal the sums from all nominated targets.
function targetDetails(o){
  if(o.stage!=='BALL'||!Array.isArray(o.targets)||o.targets.length<1||o.targets.length>15)return false;
  const counts=['rounds','locked','aligned','failed','cancelled'];
  for(const [i,t] of o.targets.entries()){
    if(!only(t,'slot rounds locked aligned failed cancelled deferred proof_sets mastered'.split(' '))||
      t.slot!==i+1||![...counts,'deferred','proof_sets'].every(k=>count(t[k]))||
      t.rounds!==t.locked+t.aligned+t.failed+t.cancelled||t.proof_sets>3||
      t.locked<36*t.proof_sets||typeof t.mastered!=='boolean'||t.mastered!==(t.proof_sets===3))return false;
  }
  return counts.every(k=>o.targets.reduce((n,t)=>n+t[k],0)===o[k])&&
    o.targets.every(t=>t.mastered)===(o.outcome==='MASTERED')&&
    o.targets.reduce((n,t)=>n+t.proof_sets,0)<=o.evaluated_blocks;
}

// STOPPED reports are not a graduation claim. They retain all aggregate
// counts plus recent measured rows and current-session calibration modes.
function sessionDetails(o){
  const states=['LOCKED','ALIGNED','FAILED','CANCELLED'];
  if(!Array.isArray(o.recent)||o.recent.length!==Math.min(o.rounds,32)||
    !Array.isArray(o.drag_histogram)||!Array.isArray(o.lane_gain))return false;
  const totals=Object.fromEntries(states.map(s=>[s,0]));
  const seen=new Set();
  for(const r of o.drag_histogram){
    if(!Array.isArray(r)||r.length!==3||!states.includes(r[0])||!count(r[1])||!count(r[2])||r[2]===0||seen.has(r.slice(0,2).join('/')))return false;
    seen.add(r.slice(0,2).join('/'));totals[r[0]]+=r[2];
  }
  if(states.some(x=>totals[x]!==o[x.toLowerCase()]))return false;
  for(const [i,r] of o.recent.entries()){
    const required='round before_deg elapsed_ms drags parts status'.split(' ');
    const keys=[...required,...['goal_deg','actual_deg','error_deg'].filter(k=>r&&Object.hasOwn(r,k))];
    if(!only(r,keys)||r.round!==o.rounds-o.recent.length+i+1||!angle(r.before_deg)||
       ![r.elapsed_ms,r.drags,r.parts].every(count)||r.parts<r.drags||!states.includes(r.status))return false;
    if('goal_deg' in r&&!angle(r.goal_deg))return false;
    if(r.status==='LOCKED'||r.status==='ALIGNED'){
      if(!angle(r.goal_deg)||!angle(r.actual_deg)||!Number.isFinite(r.error_deg)||r.error_deg<0||r.error_deg>.2||
         Math.abs(Math.abs(err(r.goal_deg,r.actual_deg))-r.error_deg)>.00002||(r.status==='LOCKED')!==(r.drags>0))return false;
    }else if('actual_deg'in r||'error_deg'in r)return false;
  }
  const lanes=new Set();
  for(const g of o.lane_gain){
    if(!only(g,'geometry lane n mean mode_count modes'.split(' '))||
       typeof g.geometry!=='string'||!/^\d{1,5}x\d{1,5}\/\d{1,5}x\d{1,5}\/\d{1,5}$/.test(g.geometry)||
       !count(g.lane)||g.lane>100000||!count(g.n)||g.n<1||!Number.isFinite(g.mean)||Math.abs(g.mean)>2||
       !count(g.mode_count)||g.mode_count<1||g.mode_count>g.n||!Array.isArray(g.modes)||!g.modes.length||
       g.modes.length*g.mode_count>g.n||g.modes.some(m=>!Number.isSafeInteger(m)||Math.abs(m)<1||Math.abs(m)>200)||
       new Set(g.modes).size!==g.modes.length||lanes.has(g.geometry+'/'+g.lane))return false;
    lanes.add(g.geometry+'/'+g.lane);
  }
  return true;
}

/** Legacy profile: weighted rolling statistics, not per-round history.
 * Accept only pre-existing numeric calibration fields and fixed labels. */
export function validAimProfile(o){
  if(!only(o,'schema game_id kind session_id app_version model_version coverage_v1 coverage_v2 swipes_v1 last'.split(' '))||
     o.schema!==1||o.game_id!=='pool'||o.kind!=='aim_profile'||typeof o.session_id!=='string'||
     !uuid.test(o.session_id)||typeof o.app_version!=='string'||!version.test(o.app_version)||
     typeof o.model_version!=='string'||!version.test(o.model_version))return false;
  const obj=x=>x&&typeof x==='object'&&!Array.isArray(x);
  for(const [coverage,bands] of [[o.coverage_v1,10],[o.coverage_v2,36]]){
    if(!obj(coverage))return false;
    for(const [lesson,rows] of Object.entries(coverage)){
      if(!['BALL','POCKET'].includes(lesson)||!obj(rows))return false;
      for(const [k,r] of Object.entries(rows)){
        if(!/^\d{1,2}$/.test(k)||Number(k)>=bands||!obj(r))return false;
        const keys='attempts success mean_ms mean_drags mean_px recent_failure'.split(' ');
        if('errors'in r||'mean_error_deg'in r)keys.push('errors','mean_error_deg');
        if(!only(r,keys)||!count(r.attempts)||r.attempts<1||!count(r.success)||r.success>r.attempts||
           ![r.mean_ms,r.mean_drags,r.mean_px,r.recent_failure].every(x=>Number.isFinite(x)&&x>=0)||
           r.recent_failure>1||('errors'in r&&(!count(r.errors)||r.errors>r.success||!Number.isFinite(r.mean_error_deg)||r.mean_error_deg<0||r.mean_error_deg>.2)))return false;
      }
    }
  }
  if(!obj(o.swipes_v1)||Object.keys(o.swipes_v1).length>4)return false;
  for(const [key,rows] of Object.entries(o.swipes_v1)){
    if(!/^\d{1,5}x\d{1,5}\/\d{1,5}x\d{1,5}\/\d{1,5}$/.test(key)||!Array.isArray(rows)||rows.length>16)return false;
    for(const r of rows){
      if(!Array.isArray(r)||![3,6].includes(r.length)||!r.every(Number.isFinite)||
         !count(r[0])||r[0]>100000||Math.abs(r[1])<.01||Math.abs(r[1])>2||!count(r[2])||r[2]>3||
         (r.length===6&&(!count(r[3])||r[3]>2||!count(r[4])||r[4]<1||r[4]>6000||![0,1].includes(r[5]))))return false;
    }
  }
  if(!obj(o.last))return false;
  for(const [key,val] of Object.entries(o.last)){
    if(key==='status'){if(!['LOCKED','ALIGNED','FAILED','CANCELLED'].includes(val))return false;}
    else if(['round','elapsed_ms','drags','parts'].includes(key)){if(!count(val))return false;}
    else if(['before_deg','goal_deg','actual_deg'].includes(key)){if(!angle(val))return false;}
    else if(key==='error_deg'){if(!Number.isFinite(val)||val<0||val>.2)return false;}
    else return false;
  }
  return true;
}

async function bounded(req){
  if(Number(req.headers.get('Content-Length'))>MAX)throw Error('size');
  const reader=req.body?.getReader();if(!reader)throw Error('body');
  const chunks=[];let n=0;
  try{while(true){const {done,value}=await reader.read();if(done)break;n+=value.length;if(n>MAX){await reader.cancel();throw Error('size')}chunks.push(value)}}
  finally{reader.releaseLock()}
  const bytes=new Uint8Array(n);let pos=0;for(const chunk of chunks){bytes.set(chunk,pos);pos+=chunk.length}
  return bytes;
}

export async function wpAimReportRoute(req,env,{response,sha256,equal}){
  const path=new URL(req.url).pathname, db=env.DB;
  const submit=path==='/v1/wp-aim/submit'&&req.method==='POST';
  const auth=req.headers.get('Authorization')||'';
  if(!submit&&!await equal(auth,`Bearer ${env.ADMIN_TOKEN}`) &&
      !(req.method==='GET' && typeof env.WP_REVIEW_TOKEN==='string' && env.WP_REVIEW_TOKEN.length>=32 &&
        await equal(auth,`Bearer ${env.WP_REVIEW_TOKEN}`)))return response(401,{error:'unauthorized'});
  try{
    if(submit){
      let text,id,row;
      try{
        if(!(req.headers.get('Content-Type')||'').toLowerCase().startsWith('application/json'))throw Error('type');
        const bytes=await bounded(req);id=await sha256(bytes);text=dec.decode(bytes);row=JSON.parse(text);
        if(!(validAimMastery(row)||validAimProfile(row))||req.headers.get('Idempotency-Key')!==id)throw Error('invalid');
      }catch{return response(400,{error:'invalid_aim_report'});}
      await db.prepare(schema).run();
      const inserted=await db.prepare('INSERT OR IGNORE INTO wp_aim_reports(id,session_id,arrived,payload) VALUES(?,?,?,?)').bind(id,row.session_id,Date.now(),text).run();
      const saved=await db.prepare('SELECT id FROM wp_aim_reports WHERE session_id=?').bind(row.session_id).first();
      if(saved?.id!==id)return response(409,{error:'session_conflict'});
      return response(inserted.meta.changes===1?201:200,{accepted:true,sha256:id});
    }
    await db.prepare(schema).run();
    if(path==='/review/v1/wp-aim/list'&&req.method==='GET'){
      const {results}=await db.prepare('SELECT id,session_id,arrived FROM wp_aim_reports WHERE payload IS NOT NULL ORDER BY arrived').all();
      return response(200,{items:results});
    }
    const m=/^\/review\/v1\/wp-aim\/([a-f0-9]{64})(\/ack)?$/.exec(path);
    if(m&&hash.test(m[1])){
      if(!m[2]&&req.method==='GET'){
        const row=await db.prepare('SELECT payload FROM wp_aim_reports WHERE id=?').bind(m[1]).first();
        return row?.payload?new Response(row.payload,{headers:{'content-type':'application/json','cache-control':'no-store','X-WutFlow-SHA256':m[1]}}):response(404,{error:'missing'});
      }
      if(m[2]&&req.method==='POST'){
        await db.prepare('UPDATE wp_aim_reports SET payload=NULL WHERE id=?').bind(m[1]).run();
        const row=await db.prepare('SELECT id FROM wp_aim_reports WHERE id=?').bind(m[1]).first();
        return row?response(200,{stored:true,sha256:m[1]}):response(404,{error:'missing'});
      }
    }
    return response(404,{error:'not_found'});
  }catch{return response(503,{error:'temporary_inbox_error'});}
}
