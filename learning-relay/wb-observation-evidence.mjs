// Event-only visible crop backup. Structural PNG validation is not a
// determination that the capture depicts the claimed game or rule.
const HASH=/^[a-f0-9]{64}$/, MAX=65536, CAP=1024;
const tags=new Set(['IHDR','PLTE','IDAT','IEND','sRGB','gAMA','cHRM','pHYs','sBIT','tRNS']);
const table=Uint32Array.from({length:256},(_,i)=>{let c=i;for(let k=0;k<8;k++)c=(c>>>1)^((c&1)?0xedb88320:0);return c>>>0});
function crc(data,start,end){let c=0xffffffff;for(let i=start;i<end;i++)c=(c>>>8)^table[(c^data[i])&255];return (c^0xffffffff)>>>0}
export function validateEvidencePng(a){
  if(a.length<45||a.length>MAX||![137,80,78,71,13,10,26,10].every((b,i)=>a[i]===b))throw Error('png');
  const d=new DataView(a.buffer,a.byteOffset,a.byteLength);
  let pos=8,w=0,h=0,idat=false,end=false,chunks=0,color=-1;
  while(pos+12<=a.length&&++chunks<=256){
    const n=d.getUint32(pos),tag=String.fromCharCode(...a.slice(pos+4,pos+8));
    if(n>a.length-pos-12||!tags.has(tag)||crc(a,pos+4,pos+8+n)!==d.getUint32(pos+8+n))throw Error('chunk');
    if(tag==='IHDR'){
      if(pos!==8||n!==13)throw Error('header');
      w=d.getUint32(pos+8);h=d.getUint32(pos+12);const depth=a[pos+16];color=a[pos+17];
      if(Math.min(w,h)<8||Math.max(w,h)>768||!([0,2,3,4,6].includes(color))||
        !({0:[1,2,4,8,16],2:[8,16],3:[1,2,4,8],4:[8,16],6:[8,16]}[color].includes(depth))||
        a[pos+18]!==0||a[pos+19]!==0||a[pos+20]!==0)throw Error('dimensions');
    }else if(!w)throw Error('header');
    if(tag==='IDAT')idat=true;
    pos+=n+12;
    if(tag==='IEND'){end=n===0&&idat&&pos===a.length;break}
  }
  if(!end)throw Error('end');return {width:w,height:h};
}
async function bounded(req){
  if(req.headers.get('Content-Type')!=='image/png'||Number(req.headers.get('content-length'))>MAX||!req.body)throw Error('type');
  const reader=req.body.getReader(),chunks=[];let n=0;
  try{while(true){const {done,value}=await reader.read();if(done)break;n+=value.length;if(n>MAX){await reader.cancel();throw Error('size')}chunks.push(value)}}finally{reader.releaseLock()}
  let p=0;const raw=new Uint8Array(n);for(const c of chunks){raw.set(c,p);p+=c.length}return raw;
}
function b64(bytes){let s='';for(let i=0;i<bytes.length;i+=8192)s+=String.fromCharCode(...bytes.subarray(i,i+8192));return btoa(s)}
function expectedHash(record,role){
  // Explicit evidence references are set only when the exact cropped PNG was
  // retained at capture time. Legacy fingerprints are not relabeled as PNGs.
  const allowed=['inferred_unique_rule_match','observed_transition_discrepancy'].includes(record.provenance)?['before','after']:
    ['observed_full_tray','observed_tray_snapshot'].includes(record.provenance)?['capture']:
    record.provenance==='observed_game_over'?['capture','ui']:[];
  if(!allowed.includes(role))return null;
  const digest=record[role+"_evidence_sha256"];
  return typeof digest==='string'&&HASH.test(digest)?digest:null;
}
const INSERT=`INSERT OR IGNORE INTO wb_observation_evidence(owner,observation_id,role,crop_png,crop_sha256,bytes,width,height,received_ms)
SELECT ?,?,?,?,?,?,?,?,? WHERE COALESCE((SELECT used FROM wb_observation_evidence_counts WHERE owner=?),0) < ${CAP}`;
export async function wbObservationEvidenceRoute(req,env,principal,{response,sha256}){
  const fail=(status,error)=>response(status,{error});
  const hit=/^\/v1\/wb\/observations\/([a-f0-9]{64})\/evidence\/(before|after|capture|ui)$/.exec(new URL(req.url).pathname);
  if(!hit)return fail(404,'route');
  const [,id,role]=hit,owner=principal.owner,db=env.DB;
  if(req.method==='POST'&&!principal.scopes.includes('observations_write')||req.method==='GET'&&!principal.scopes.includes('observations_read'))return fail(403,'scope');
  if(req.method!=='POST'&&req.method!=='GET')return fail(405,'method');
  const parent=await db.prepare('SELECT payload FROM wb_observations WHERE owner=? AND id=?').bind(owner,id).first();
  if(!parent)return fail(404,'missing_observation');
  const expected=expectedHash(JSON.parse(parent.payload),role);
  if(!expected)return fail(404,'no_crop_reference');
  if(req.method==='GET'){
    const row=await db.prepare('SELECT crop_png,crop_sha256,width,height,bytes FROM wb_observation_evidence WHERE owner=? AND observation_id=? AND role=?').bind(owner,id,role).first();
    if(!row)return fail(404,'missing_crop');
    if(row.crop_sha256!==expected)return fail(503,'corrupt_crop');
    return response(200,{schema:1,id,role,...row,review_status:'candidate',verified:false});
  }
  let raw,dimensions;
  try{
    if(req.headers.get('Idempotency-Key')!==expected)throw Error('digest');
    raw=await bounded(req);dimensions=validateEvidencePng(raw);
    if(await sha256(raw)!==expected)throw Error('digest');
  }catch{return fail(400,'invalid_crop')}
  await db.prepare(INSERT).bind(owner,id,role,b64(raw),expected,raw.length,dimensions.width,dimensions.height,Date.now(),owner).run();
  const row=await db.prepare('SELECT crop_sha256,width,height,bytes FROM wb_observation_evidence WHERE owner=? AND observation_id=? AND role=?').bind(owner,id,role).first();
  if(!row)return fail(429,'evidence_capacity_reached');
  if(row.crop_sha256!==expected)return fail(409,'conflict');
  return response(200,{schema:1,owner,id,role,...row,review_status:'candidate',verified:false});
}
