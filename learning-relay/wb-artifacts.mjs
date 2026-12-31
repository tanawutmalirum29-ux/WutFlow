// Owner-provisioned immutable signed artifacts. Device capabilities are read-only.
// Configure matching trusted SPKI public key separately; APK also pins/verifies it.
const VERSION=/^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$/, INT=/^[1-9][0-9]{0,9}$/;
const HASH=/^[a-f0-9]{64}$/, PROFILE=/^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)+$/;
function b64(value,max){
  if(typeof value!=='string'||value.length%4||value.length>Math.ceil(max/3)*4||!/^[A-Za-z0-9+/]*={0,2}$/.test(value))throw Error('encoding');
  const a=Uint8Array.from(atob(value),c=>c.charCodeAt(0));
  if(!a.length||a.length>max)throw Error('size');return a;
}
function binary(body,type,digest){return new Response(body,{headers:{'Content-Type':type,'Cache-Control':'private, no-store','X-Content-Type-Options':'nosniff','X-WB-SHA256':digest}})}
function p256Raw(der){
  // Strict minimal DER SEQUENCE of two positive INTEGERs, conversion to WebCrypto IEEE-P1363.
  if(der.length<8||der.length>72||der[0]!==0x30||der[1]!==der.length-2)throw Error('signature');
  let pos=2;const out=new Uint8Array(64);
  for(let i=0;i<2;i++){
    if(der[pos++]!==2)throw Error('signature');const n=der[pos++];
    if(n<1||n>33||pos+n>der.length||der[pos]&0x80||(n>1&&der[pos]===0&&!(der[pos+1]&0x80)))throw Error('signature');
    let start=pos;if(der[start]===0)start++;
    const size=pos+n-start;if(size>32||size<1)throw Error('signature');
    out.set(der.slice(start,pos+n),i*32+32-size);pos+=n;
  }
  if(pos!==der.length)throw Error('signature');return out;
}
async function verify(env,manifest,signature){
  if(!env.WB_ARTIFACT_PUBLIC_KEY_SPKI)return false;
  const keyBytes=b64(env.WB_ARTIFACT_PUBLIC_KEY_SPKI,8192);
  if(env.WB_ARTIFACT_SIGNING_ALG==='RSA-SHA256'){
    const key=await crypto.subtle.importKey('spki',keyBytes,{name:'RSASSA-PKCS1-v1_5',hash:'SHA-256'},false,['verify']);
    if(key.algorithm.modulusLength<2048)return false;
    return crypto.subtle.verify('RSASSA-PKCS1-v1_5',key,signature,manifest);
  }
  if(env.WB_ARTIFACT_SIGNING_ALG!=='ECDSA-P256-SHA256')return false;
  const key=await crypto.subtle.importKey('spki',keyBytes,{name:'ECDSA',namedCurve:'P-256'},false,['verify']);
  return crypto.subtle.verify({name:'ECDSA',hash:'SHA-256'},key,p256Raw(signature),manifest);
}
const keys=['schema','kind','model_type','model_id','model_version','runtime_min','runtime_max','profile_id','rule_sha256','registry_sha256','dataset_sha256','benchmark_sha256','weights_sha256','weights_bytes','status','approval_id'];
const featureKeys=['empty_cells','mobility_permille','largest_empty_rectangle','open_3x3_windows','isolated_empty_cells','empty_components','line_readiness'];
const only=(o,fields)=>o&&typeof o==='object'&&!Array.isArray(o)&&Object.keys(o).length===fields.length&&fields.every(k=>Object.hasOwn(o,k));
async function validated(env,row,kind,profile,version,sha256){
  const manifest=b64(row.manifest_b64,kind==='models'?16384:262144),signature=b64(row.signature_b64,1024);
  if(await sha256(manifest)!==row.manifest_sha256||!await verify(env,manifest,signature))throw Error('signature');
  const decoder=new TextDecoder('utf-8',{fatal:true}),doc=JSON.parse(decoder.decode(manifest));
  let weights=null;
  if(kind==='models'){
    if(!only(doc,keys)||doc.schema!==1||doc.kind!=='wb_weights'||doc.model_type!=='linear_board_features_v1'||doc.status!=='production'||
      doc.profile_id!==profile||String(doc.model_version)!==version||!Number.isSafeInteger(doc.model_version)||
      !Number.isSafeInteger(doc.runtime_min)||!Number.isSafeInteger(doc.runtime_max)||doc.runtime_min<1||doc.runtime_max<doc.runtime_min||
      typeof doc.model_id!=='string'||!doc.model_id.length||doc.model_id.length>120||typeof doc.approval_id!=='string'||!doc.approval_id.length||doc.approval_id.length>120||
      !['rule_sha256','registry_sha256','dataset_sha256','benchmark_sha256','weights_sha256'].every(x=>typeof doc[x]==='string'&&HASH.test(doc[x])))throw Error('manifest');
    weights=b64(row.weights_b64,8192);
    if(doc.weights_bytes!==weights.length||doc.weights_sha256!==row.weights_sha256||await sha256(weights)!==row.weights_sha256)throw Error('weights');
    const w=JSON.parse(decoder.decode(weights));
    if(!only(w,['schema','model_type','weights'])||w.schema!==1||w.model_type!=='linear_board_features_v1'||!only(w.weights,featureKeys)||
       featureKeys.some(k=>!Number.isInteger(w.weights[k])||Math.abs(w.weights[k])>10000))throw Error('weights');
  }else if(doc.schema!==1||doc.profile_id!==profile||doc.validation_status!=='verified'||doc.dataset_sha256!==version||!HASH.test(version))throw Error('dataset');
  return {manifest,signature,weights};
}
export async function wbArtifactRoute(req,env,principal,{response,sha256}){
  const fail=(status,error)=>response(status,{error});
  const url=new URL(req.url),owner=principal.owner;
  const match=/^\/v1\/wb\/(models|datasets)\/([A-Za-z0-9_.-]{3,200})\/(latest|[A-Za-z0-9][A-Za-z0-9._-]{0,79})(?:\/(manifest\.json|manifest\.sig|weights\.json))?$/.exec(url.pathname);
  if(!match||req.method!=='GET')return fail(404,'route');
  const [,kind,profile,requested,file]=match,db=env.DB;
  if(!PROFILE.test(profile)||!principal.scopes.includes(kind==='models'?'models_read':'datasets_read'))return fail(403,'scope');
  if(!env.WB_ARTIFACT_PUBLIC_KEY_SPKI)return fail(503,'signing_key_unconfigured');
  let version=requested;
  if(version==='latest'){
    if(file)return fail(400,'immutable_version_required');
    const pointer=await db.prepare('SELECT version FROM wb_artifact_pointers WHERE owner=? AND kind=? AND profile=?').bind(owner,kind,profile).first();
    if(!pointer||!VERSION.test(pointer.version)||pointer.version==='latest')return fail(404,'missing');
    version=pointer.version;
  }else if(!file)return fail(404,'route');
  if(kind==='models'&&!INT.test(version)||kind==='datasets'&&!HASH.test(version))return fail(400,'version');
  const row=await db.prepare("SELECT manifest_b64,manifest_sha256,signature_b64,weights_b64,weights_sha256 FROM wb_artifacts WHERE owner=? AND kind=? AND profile=? AND version=? AND status='approved'").bind(owner,kind,profile,version).first();
  if(!row)return fail(404,'missing');
  try{
    const data=await validated(env,row,kind,profile,version,sha256);
    if(requested==='latest'){
      const body=new TextEncoder().encode(version);return binary(body,'text/plain',await sha256(body));
    }
    if(file==='manifest.json')return binary(data.manifest,'application/json',row.manifest_sha256);
    if(file==='manifest.sig')return binary(data.signature,'application/octet-stream',await sha256(data.signature));
    if(file==='weights.json'&&data.weights)return binary(data.weights,'application/json',row.weights_sha256);
    return fail(404,'missing');
  }catch{return fail(503,'corrupt_or_unsigned_artifact')}
}
