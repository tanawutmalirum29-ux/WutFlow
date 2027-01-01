import {wbDashboardRoute} from "./wb-dashboard.mjs";
import {wbShapesRoute} from "./wb-shapes.mjs";
import {wpAimReportRoute} from "./wp-aim-report.mjs";
import {wpShotRoute} from "./wp-shot-stream.mjs";
import {wpLabRoute} from "./wp-lab.mjs";
import {largeVideoRoute,VIDEO_CHUNK as LARGE_CHUNK} from "./video-large.mjs";
import {videoRoute,VIDEO_MAX,VIDEO_CHUNK} from "./video.mjs";
// Public intake is write-only and curated; schema bounds are not submission quotas.
export const MAX_PAYLOAD = 1_500_000;
const HASH = /^[a-f0-9]{64}$/;
const VERSION = /^(0|[1-9][0-9]{0,5})(\.(0|[1-9][0-9]{0,5})){2}$/;
const MODEL = {model_id:'mobilenetv3-small',model_version:'1.0.0',model_checksum:'f136606991d6b69cba4b2977bbe690296576d77ca268ae515553a150b3dec8b6',preprocessing_version:'rgb-nearest-v1',embedding_dimension:576};
const KEYS=['schema','confirmed','ai_version','model','label','quality','embedding_le_f32','crop_png','crop_sha256'];
const LABEL=['id','name_th','name_en','category','kind','states','state'];
const enc=new TextEncoder(), dec=new TextDecoder('utf-8',{fatal:true});
const hex=b=>Array.from(new Uint8Array(b),n=>n.toString(16).padStart(2,'0')).join('');
export const sha256=async b=>hex(await crypto.subtle.digest('SHA-256',b));
const only=(o,keys)=>o && typeof o==='object' && !Array.isArray(o) && Object.keys(o).length===keys.length && keys.every(k=>Object.hasOwn(o,k));
const clean=(s,max=70)=>typeof s==='string' && s.length>0 && s.length<=max && !/[\x00-\x1f\x7f-\x9f]/u.test(s);
function base64(s,max){if(typeof s!=='string'||s.length>Math.ceil(max/3)*4||s.length%4!==0||!/^[A-Za-z0-9+/]*={0,2}$/.test(s))throw Error('base64');const decoded=atob(s),a=new Uint8Array(decoded.length);for(let i=0;i<a.length;i++)a[i]=decoded.charCodeAt(i);if(a.length>max)throw Error('size');return a;}
export async function validate(raw){
  if(raw.length===0||raw.length>MAX_PAYLOAD)throw Error('size');
  const e=JSON.parse(dec.decode(raw));
  if(!only(e,KEYS)||e.schema!==1||e.confirmed!==true||typeof e.ai_version!=='string'||!VERSION.test(e.ai_version)||!only(e.model,Object.keys(MODEL))||Object.keys(MODEL).some(k=>e.model[k]!==MODEL[k]))throw Error('schema');
  const l=e.label;if(!only(l,LABEL)||typeof l.id!=='string'||!/^[a-z][a-z0-9_]{0,31}\.[a-z0-9_-]{1,48}$/.test(l.id)||![l.name_th,l.name_en,l.category,l.kind].every(s=>clean(s))||!Array.isArray(l.states)||l.states.length>24||!l.states.every(x=>clean(x))||typeof l.state!=='string'||(l.state!==''&&!l.states.includes(l.state))||l.state==='preview')throw Error('label');
  if(typeof e.quality!=='number'||!Number.isFinite(e.quality)||e.quality<.1||e.quality>1)throw Error('quality');
  const v=base64(e.embedding_le_f32,576*4);if(v.byteLength!==576*4)throw Error('embedding');const view=new DataView(v.buffer);let sum=0;for(let i=0;i<576;i++){const x=view.getFloat32(i*4,true);if(!Number.isFinite(x))throw Error('embedding');sum+=x*x;}if(Math.abs(sum-1)>=.001)throw Error('embedding norm');
  const png=base64(e.crop_png,1_118_000);if(png.length<45||![137,80,78,71,13,10,26,10].every((b,i)=>png[i]===b)||String.fromCharCode(...png.slice(12,16))!=='IHDR')throw Error('image');const dims=new DataView(png.buffer);const w=dims.getUint32(16),h=dims.getUint32(20);if(Math.min(w,h)<12||Math.max(w,h)>1024||dims.getUint32(8)!==13)throw Error('crop dimensions');
  // Reject trailing bytes and metadata-bearing chunks. The curator separately fully decodes PNGs.
  let pos=8,seenHeader=false,seenData=false,ended=false,chunkCount=0;while(pos+12<=png.length&&++chunkCount<=2048){const n=dims.getUint32(pos),tag=String.fromCharCode(...png.slice(pos+4,pos+8));if(n>png.length-pos-12||!['IHDR','PLTE','IDAT','IEND','sRGB','gAMA','cHRM','pHYs','sBIT','tRNS','iCCP'].includes(tag))throw Error('png chunk');if(tag==='IHDR'){if(seenHeader||pos!==8)throw Error('png header');seenHeader=true;}if(tag==='IDAT')seenData=true;pos+=12+n;if(tag==='IEND'){if(n!==0||!seenData||pos!==png.length)throw Error('png end');ended=true;break;}}if(!ended)throw Error('png end');
  if(typeof e.crop_sha256!=='string'||!HASH.test(e.crop_sha256)||await sha256(png)!==e.crop_sha256)throw Error('crop hash');
  return {id:await sha256(raw),text:dec.decode(raw)};
}
async function bounded(req){const size=Number(req.headers.get('Content-Length')||0);if(size>MAX_PAYLOAD)throw Error('size');const r=req.body?.getReader();if(!r)throw Error('body');let count=0,parts=[];try{while(true){const {done,value}=await r.read();if(done)break;count+=value.length;if(count>MAX_PAYLOAD){await r.cancel();throw Error('size');}parts.push(value);}}finally{r.releaseLock();}const result=new Uint8Array(count);let offset=0;for(const p of parts){result.set(p,offset);offset+=p.length;}return result;}
function response(status,body){return Response.json(body,{status,headers:{'Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}})}
async function equal(a,b){if(typeof a!=='string'||typeof b!=='string'||!a||!b||a.length>200||b.length>200)return false;const aa=new Uint8Array(await crypto.subtle.digest('SHA-256',enc.encode(a))),bb=new Uint8Array(await crypto.subtle.digest('SHA-256',enc.encode(b)));let n=0;for(let i=0;i<aa.length;i++)n|=aa[i]^bb[i];return n===0;}
export const INSERT = `INSERT OR IGNORE INTO samples(id,day,device_day,arrived,payload)
VALUES(?,?,?,?,?)`;
export default {async fetch(req,env){
  const path=new URL(req.url).pathname;
  if(path==='/wb-dashboard'||path==='/wb-dashboard/')return wbDashboardRoute(req);
  if(path.startsWith('/v1/wb/'))return wbShapesRoute(req,env,{response,sha256});
  if(path.startsWith('/v1/wp-shots/'))return wpShotRoute(req,env,{response,sha256});
  if(path.startsWith('/v1/wp-lab/'))return wpLabRoute(req,env,{response,sha256});
  if(path==='/health' && req.method==='GET')return response(200,{service:'wutflow-learning',schema:1,mode:'private-inbox',ready:!!env.DB&&typeof env.ADMIN_TOKEN==='string'&&env.ADMIN_TOKEN.length>=32,max_bytes:MAX_PAYLOAD,video_max_bytes:VIDEO_MAX,video_chunk_bytes:VIDEO_CHUNK,large_video_ready:!!env.VIDEO_BUCKET,large_video_chunk_bytes:LARGE_CHUNK,submission_count_limited:false,large_video_app_size_limited:false});
  if(!env.DB || typeof env.ADMIN_TOKEN!=='string'||env.ADMIN_TOKEN.length<32)return response(503,{error:'not_ready'});
  if(path.startsWith('/v1/wp-aim/')||path.startsWith('/review/v1/wp-aim/'))return wpAimReportRoute(req,env,{response,sha256,equal});
  if(path.startsWith('/v2/video/')||path.startsWith('/admin/v2/video/')||path.startsWith('/review/v2/video/'))return largeVideoRoute(req,env,{response,sha256,equal});
  if(path.startsWith('/v1/video/')||path.startsWith('/admin/v1/video/'))return videoRoute(req,env,{response,sha256,equal});
  if(path==='/v1/submit' && req.method==='POST'){
    if(!(req.headers.get('content-type')||'').toLowerCase().startsWith('application/json'))return response(415,{error:'content_type'});
    let item;try{item=await validate(await bounded(req));if(req.headers.get('Idempotency-Key')!==item.id)throw Error('id');}catch{return response(400,{error:'invalid_confirmed_crop'});}
    const day=new Date().toISOString().slice(0,10),source='untracked';
    try{
      const result=await env.DB.prepare(INSERT).bind(item.id,day,source,Date.now(),item.text).run();
      if(result.meta.changes===1)return response(201,{accepted:true,sha256:item.id,status:'queued'});
      const prior=await env.DB.prepare('SELECT delivered FROM samples WHERE id=?').bind(item.id).first();
      if(prior)return response(200,{accepted:true,sha256:item.id,status:prior.delivered===null?'queued':'stored'});
      return response(503,{error:'temporary_inbox_error'});
    }catch{return response(503,{error:'temporary_inbox_error'});}
  }
  if(path.startsWith('/admin/v1/') && await equal(req.headers.get('Authorization')||'',`Bearer ${env.ADMIN_TOKEN}`)){
    try{
      if(req.method==='GET'&&path==='/admin/v1/next'){
        const next=await env.DB.prepare('SELECT id,payload FROM samples WHERE delivered IS NULL ORDER BY arrived LIMIT 1').first();
        if(!next)return new Response(null,{status:204,headers:{'Cache-Control':'no-store'}});
        return new Response(next.payload,{status:200,headers:{'Content-Type':'application/json','Cache-Control':'no-store','X-WutFlow-SHA256':next.id,'X-Content-Type-Options':'nosniff'}});
      }
      const ack=path.match(/^\/admin\/v1\/ack\/([a-f0-9]{64})$/);
      if(req.method==='POST'&&ack){const r=await env.DB.prepare('UPDATE samples SET payload=NULL,delivered=? WHERE id=? AND delivered IS NULL').bind(Date.now(),ack[1]).run();const old=await env.DB.prepare('SELECT delivered FROM samples WHERE id=?').bind(ack[1]).first();return old?.delivered?response(200,{stored:true,sha256:ack[1]}):response(404,{error:'missing'});}
    }catch{return response(503,{error:'temporary_inbox_error'});}
  }
  return response(404,{error:'not_found'});
}};
