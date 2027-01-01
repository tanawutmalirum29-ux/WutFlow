// Stateless write-only WP ingress. No D1/R2/cache or raw body logging.
const UUID=/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/;
const HASH=/^[a-f0-9]{64}$/;
const REPO="tanawutmalirum29-ux/WutFlow-Learning";
export async function wpShotRoute(req,env,{response,sha256,github=fetch}) {
  const fail=(status,error)=>response(status,{error});
  const key=req.headers.get("authorization")?.match(/^Bearer ([A-Za-z0-9_-]{32,180})$/)?.[1];
  if(!env.WP_SHOT_KEY_HASH || !env.WP_LAB_GITHUB) return fail(503,"not_configured");
  if(!key || await sha256(new TextEncoder().encode(key))!==env.WP_SHOT_KEY_HASH) return fail(403,"forbidden");
  const base="https://api.github.com/repos/"+REPO;
  const headers={Authorization:"Bearer "+env.WP_LAB_GITHUB,Accept:"application/vnd.github+json","User-Agent":"WutFlow-WP-Shots","X-GitHub-Api-Version":"2022-11-28"};
  const api=(suffix,options={})=>github(base+suffix,{...options,headers:{...headers,...options.headers},redirect:"error"});
  const json=(suffix,body)=>api(suffix,{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify(body)});
  try {
    const info=await api("");
    if(!info.ok || (await info.json()).private!==true) return fail(503,"private_repo_required");
    const path=new URL(req.url).pathname;
    if(path==="/v1/wp-shots/session" && req.method==="GET")return response(200,{ready:true,game_id:"pool"});
    const m=path.match(/^\/v1\/wp-shots\/([a-f0-9-]+)\/(\d{1,8})\/([a-f0-9-]+)\.(mp4|json|part-\d{1,4})$/);
    if(!m || !UUID.test(m[1]) || !UUID.test(m[3]) || req.method!=="PUT")return fail(404,"route");
    const [,session,seq,id,ext]=m;
    const digest=req.headers.get("X-WP-SHA256"),size=Number(req.headers.get("content-length"));
    if(!HASH.test(digest||"") || !Number.isSafeInteger(size) || size<=0 || size>=2147483648 || !req.body)return fail(400,"metadata");
    const parts=Number(req.headers.get("X-WP-Parts")||0),whole=req.headers.get("X-WP-Video-SHA256")||"";
    const part=ext.startsWith("part-");
    const manifest=req.headers.get("X-WP-Manifest-SHA256");
    if ((whole && !HASH.test(whole)) ||
        (manifest!==null && (ext!=="json" || !parts || !HASH.test(manifest))))return fail(400,"pair_metadata");
    if(!Number.isSafeInteger(parts)||parts<0||parts>998||parts>0&&!HASH.test(whole)||
        part&&(parts===0||Number(ext.slice(5))>=parts)||ext==="mp4"&&parts>0)return fail(400,"parts");
    const type=part?"application/octet-stream":ext==="mp4"?"video/mp4":"application/json";
    if(req.headers.get("content-type")!==type)return fail(415,"content_type");
    // <=900 assets per release including review receipts, deterministically partitioned; never store clips in Git history.
    const tag="wp-shots-"+session+"-"+(parts>0?seq+"-large":Math.floor(Number(seq)/300));
    let rr=await api("/releases/tags/"+tag);
    if(rr.status===404){
      rr=await json("/releases",{tag_name:tag,name:"Private WP shots "+session+" / "+Math.floor(Number(seq)/300),prerelease:true,make_latest:"false",body:"Real game clips awaiting review."});
      if(rr.status===422)rr=await api("/releases/tags/"+tag);
    }
    if(!rr.ok)return fail(502,"release");
    const release=await rr.json();
    const name="wp-"+id+"."+ext;
    const assets=async()=>{
      const out=[];
      for(let page=1;page<=10;page++){
        const r=await api("/releases/"+release.id+"/assets?per_page=100&page="+page);
        if(!r.ok)throw Error("assets");
        const a=await r.json();out.push(...a);if(a.length<100)break;
      }
      return out;
    };
    let list=await assets();
    const matches=(a)=>a.state==="uploaded" && a.size===size && a.digest==="sha256:"+digest;
    const reviewed=list.find(a=>a.name==="wp-"+id+".reviewed.json" && a.state==="uploaded");
    if(reviewed) {
      const [videoHash,reportHash]=(reviewed.label||"").split(":");
      if((!whole || videoHash===whole) && (part?videoHash===whole:(ext==="mp4"?videoHash:reportHash)===digest))
        return response(200,{stored:true,sha256:digest,reviewed:true});
      return fail(409,"reviewed_conflict");
    }
    if(ext==="json"){
      // Check even on a lost response followed by a retry. Older senders
      // did not bind the JSON request to the single MP4 or ordered manifest.
      const required=parts>0?Array.from({length:parts},(_,i)=>"wp-"+id+".part-"+i):["wp-"+id+".mp4"];
      const uploaded=new Map(list.filter(a=>a.state==="uploaded").map(a=>[a.name,a]));
      if(!required.every(n=>uploaded.has(n)))return fail(409,"video_first");
      if(!parts && whole && uploaded.get(required[0]).digest!=="sha256:"+whole)return fail(409,"video_conflict");
      if(manifest){
        const rows=required.map(n=>uploaded.get(n));
        if(rows.some(a=>!a.digest?.startsWith("sha256:")||!HASH.test(a.digest.slice(7))))return fail(409,"part_digest");
        const text=rows.map(a=>a.size+":"+a.digest.slice(7)).join("\n");
        if(await sha256(new TextEncoder().encode(text))!==manifest)return fail(409,"part_conflict");
      }
    }
    const existing=list.find(a=>a.name===name);
    if(existing){
      if(matches(existing))return response(200,{stored:true,sha256:digest,asset_id:existing.id});
      if(existing.state!=="starter")return fail(409,"conflict");
      const deleted=await api("/releases/assets/"+existing.id,{method:"DELETE"});
      if(!deleted.ok)return fail(502,"retry");
    }
    // Stream the request directly to GitHub. GitHub computes/checks the uploaded digest.
    const upload="https://uploads.github.com/repos/"+REPO+"/releases/"+release.id+"/assets?name="+encodeURIComponent(name);
    let body=req.body, pumping;
    if(typeof FixedLengthStream==="function"){
      const fixed=new FixedLengthStream(size);
      pumping=req.body.pipeTo(fixed.writable);
      body=fixed.readable;
    }
    const r=await github(upload,{method:"POST",headers:{...headers,"Content-Type":type,"Content-Length":String(size)},body,redirect:"error",duplex:"half"});
    if(pumping)await pumping;
    if(!r.ok)return fail(502,"upload_retry");
    const result=await r.json();
    if(!matches(result)){
      await api("/releases/assets/"+result.id,{method:"DELETE"});
      return fail(422,"digest_mismatch");
    }
    return response(201,{stored:true,sha256:digest,asset_id:result.id});
  }catch{return fail(502,"temporary_error");}
}
