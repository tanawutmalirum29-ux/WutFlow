import {wbObservationEvidenceRoute} from "./wb-observation-evidence.mjs";
import {wbObservationRoute} from "./wb-observations.mjs";
import {wbArtifactRoute} from "./wb-artifacts.mjs";
// Only explicitly confirmed WB crops; separate owner scoped capabilities.
// No model promotion, public read access, score, raw frame or credentials.
const enc=new TextEncoder(),dec=new TextDecoder('utf-8',{fatal:true});
const HASH=/^[a-f0-9]{64}$/, OWNER=/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/;
const PROFILE=/^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)+$/;
export const MAX_PNG=48*1024, MAX_BODY=68*1024, MAX_SHAPES=256;
function profile(s){return typeof s==='string'&&s.length<=200&&PROFILE.test(s)&&!s.startsWith('android.')&&!s.startsWith('com.android.')&&!s.startsWith('com.google.android.')&&!['com.wutflow.app','com.supercell.hayday','com.miniclip.eightballpool','com.playrix.gardenscapes'].includes(s)}
export function normalizedMask(mask){
  if(typeof mask!=='string'||mask.length>71)return false;
  const rows=mask.split('/'),w=rows[0].length,h=rows.length;
  if(w<1||w>8||h>8||rows.some(r=>r.length!==w||!/^[01]+$/.test(r)))return false;
  if(!rows[0].includes('1')||!rows[h-1].includes('1')||!rows.some(r=>r[0]==='1')||!rows.some(r=>r[w-1]==='1'))return false;
  const nodes=new Set();rows.forEach((r,y)=>[...r].forEach((v,x)=>{if(v==='1')nodes.add(y*w+x)}));
  const queue=[nodes.values().next().value],seen=new Set(queue);
  for(let i=0;i<queue.length;i++){const n=queue[i],x=n%w,y=Math.floor(n/w);
    for(const k of [x>0?n-1:-1,x+1<w?n+1:-1,y>0?n-w:-1,y+1<h?n+w:-1])
      if(nodes.has(k)&&!seen.has(k)){seen.add(k);queue.push(k)}
  }
  return seen.size===nodes.size || ["01/10","100/010/001","001/010/100"].includes(mask);
}
const pngTags=new Set(['IHDR','PLTE','IDAT','IEND','sRGB','gAMA','cHRM','pHYs','sBIT','tRNS']);
function cropPng(base){
  if(typeof base!=='string'||base.length>Math.ceil(MAX_PNG/3)*4||base.length%4||!/^[A-Za-z0-9+/]*={0,2}$/.test(base))throw Error('png');
  const a=Uint8Array.from(atob(base),c=>c.charCodeAt(0));
  if(a.length<45||a.length>MAX_PNG||![137,80,78,71,13,10,26,10].every((v,i)=>a[i]===v))throw Error('png');
  const d=new DataView(a.buffer);
  let pos=8,header=false,data=false,end=false;
  while(pos+12<=a.length){
    const n=d.getUint32(pos),tag=String.fromCharCode(...a.slice(pos+4,pos+8));
    if(n>a.length-pos-12||!pngTags.has(tag))throw Error('png');
    if(tag==='IHDR'){
      if(header||pos!==8||n!==13)throw Error('png');
      const w=d.getUint32(pos+8),h=d.getUint32(pos+12);
      if(Math.min(w,h)<8||Math.max(w,h)>512)throw Error('png dimensions');
      header=true;
    }else if(!header)throw Error('png');
    if(tag==='IDAT')data=true;
    pos+=n+12;
    if(tag==='IEND'){end=n===0&&data&&pos===a.length;break}
  }
  if(!end)throw Error('png end');
  return a;
}
async function bounded(req){
  if(Number(req.headers.get('content-length'))>MAX_BODY||!req.body)throw Error('size');
  const reader=req.body.getReader(),parts=[];let length=0;
  try{while(true){const {done,value}=await reader.read();if(done)break;length+=value.length;
    if(length>MAX_BODY){await reader.cancel();throw Error('size')}parts.push(value)}}finally{reader.releaseLock()}
  const bytes=new Uint8Array(length);let pos=0;for(const b of parts){bytes.set(b,pos);pos+=b.length}
  return bytes;
}
export async function validateShape(raw,sha256){
  if(!raw.length||raw.length>MAX_BODY)throw Error('size');
  const e=JSON.parse(dec.decode(raw)),keys=['schema','game_id','profile','mask','status','crop_png','crop_sha256'];
  if(!e||Object.keys(e).length!==keys.length||keys.some(k=>!Object.hasOwn(e,k))||e.schema!==1||e.game_id!=='wb'||
      !profile(e.profile)||!normalizedMask(e.mask)||e.status!=='confirmed'||typeof e.crop_sha256!=='string'||!HASH.test(e.crop_sha256))throw Error('schema');
  const png=cropPng(e.crop_png);
  if(await sha256(png)!==e.crop_sha256)throw Error('hash');
  return {...e,id:await sha256(enc.encode(e.profile+'\0'+e.mask)),bytes:png.length};
}
// Atomic capacity check and insert; conflict retains the first evidence. A retry
// with the same shape is success, not overwritten, even when at capacity.
export const INSERT_SHAPE=`INSERT OR IGNORE INTO wb_shapes(owner,id,profile,mask,crop_png,crop_sha256,bytes,confirmed_ms)
SELECT ?,?,?,?,?,?,?,? WHERE (SELECT COUNT(*) FROM wb_shapes WHERE owner=?) < ${MAX_SHAPES}`;
export async function wbShapesRoute(req,env,{response,sha256}){
  const fail=(status,error)=>response(status,{error});
  if(!env.WB_KEYS||!env.DB)return fail(503,'wb_unconfigured');
  const bearer=/^Bearer ([A-Za-z0-9_-]{32,180})$/.exec(req.headers.get('authorization')||'')?.[1];
  if(!bearer)return fail(401,'unauthorized');
  let principal;
  try{principal=JSON.parse(env.WB_KEYS)[await sha256(enc.encode(bearer))]}catch{return fail(503,'wb_unconfigured')}
  if(!principal||!OWNER.test(principal.owner||'')||!Array.isArray(principal.scopes))return fail(403,'forbidden');
  const owner=principal.owner,u=new URL(req.url),path=u.pathname;
  if(path==='/v1/wb/session'&&req.method==='GET')return response(200,{schema:1,owner,scopes:principal.scopes,max_shapes:MAX_SHAPES,max_png_bytes:MAX_PNG,max_observations:4096,max_observation_evidence_parts:256,max_observation_evidence_png_bytes:65536});
  const db=env.DB;
  try{
    if(path.startsWith('/v1/wb/observations/'))return await wbObservationEvidenceRoute(req,env,principal,{response,sha256});
    if(path==='/v1/wb/observations')return await wbObservationRoute(req,env,principal,{response,sha256,normalizedMask,profileAllowed:profile});
    if(path.startsWith('/v1/wb/models/')||path.startsWith('/v1/wb/datasets/'))return await wbArtifactRoute(req,env,principal,{response,sha256});
    if(path==='/v1/wb/shapes'&&req.method==='POST'){
      if(!principal.scopes.includes('write'))return fail(403,'scope');
      let e;try{e=await validateShape(await bounded(req),sha256)}catch{return fail(400,'invalid')}
      const id=req.headers.get('Idempotency-Key');if(id!==e.id)return fail(400,'idempotency');
      await db.prepare(INSERT_SHAPE).bind(owner,e.id,e.profile,e.mask,e.crop_png,e.crop_sha256,e.bytes,Date.now(),owner).run();
      const row=await db.prepare('SELECT id,profile,mask,crop_sha256,confirmed_ms FROM wb_shapes WHERE owner=? AND id=?').bind(owner,e.id).first();
      if(!row)return fail(429,'shape_capacity_reached');
      if(row.profile!==e.profile||row.mask!==e.mask)return fail(409,'conflict');
      return response(200,{schema:1,owner,...row,status:'confirmed',provenance:'owner_confirmed',verified:false});
    }
    if(!principal.scopes.includes('read'))return fail(403,'scope');
    if(path==='/v1/wb/shapes'&&req.method==='GET'){
      const after=u.searchParams.get('after')||'';
      if(after&&!HASH.test(after))return fail(400,'cursor');
      const q=await db.prepare('SELECT id,profile,mask,crop_sha256,confirmed_ms FROM wb_shapes WHERE owner=? AND id>? ORDER BY id LIMIT 33').bind(owner,after).all();
      const rows=q.results.slice(0,32).map(r=>({...r,status:'confirmed',provenance:'owner_confirmed',verified:false}));
      return response(200,{schema:1,owner,items:rows,next:q.results.length>32?rows[31].id:null});
    }
    const evidence=/^\/v1\/wb\/shapes\/([0-9a-f]{64})\/evidence$/.exec(path);
    if(req.method==='GET'&&evidence){
      const item=await db.prepare('SELECT crop_png,crop_sha256 FROM wb_shapes WHERE owner=? AND id=?').bind(owner,evidence[1]).first();
      return item?response(200,{schema:1,id:evidence[1],...item}):fail(404,'missing');
    }
    return fail(404,'route');
  }catch{return fail(503,'unavailable')}
}
