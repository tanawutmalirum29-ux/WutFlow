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
  if(plan)keys.push('power_pct','route_kind');
  if(!only(o,keys)|| (plan&&(o.stage!=='POCKET'||!count(o.power_pct)||o.power_pct<1||o.power_pct>100||!['direct','cut','bank','kick','kick+bank'].includes(o.route_kind)))||
    o.schema!==1||o.game_id!=='pool'||o.kind!=='aim_mastery'||typeof o.session_id!=='string'||!uuid.test(o.session_id)||
    typeof o.app_version!=='string'||typeof o.model_version!=='string'||!version.test(o.app_version)||!version.test(o.model_version)||!['BALL','POCKET'].includes(o.stage)||
    ![o.rounds,o.locked,o.aligned,o.failed,o.cancelled,o.evaluated_blocks].every(count)||
    o.rounds!==o.locked+o.aligned+o.failed+o.cancelled||o.locked<108||o.evaluated_blocks<3||
    !Array.isArray(o.bands)||o.bands.length!==36||!o.bands.every(r=>Array.isArray(r)&&r.length===4&&r.every(count)&&r[1]<=r[0])||
    o.bands.reduce((n,r)=>n+r[0],0)>o.rounds||!Array.isArray(o.proofs)||o.proofs.length!==3)return false;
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
  return o.bands.every(r=>r[0]>=3);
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
        if(!validAimMastery(row)||req.headers.get('Idempotency-Key')!==id)throw Error('invalid');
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
