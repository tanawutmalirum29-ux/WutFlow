import test from "node:test";
import assert from "node:assert/strict";
import {wpShotRoute} from "./wp-shot-stream.mjs";
import {sha256} from "./worker.mjs";
const token="a".repeat(48), session="00000000-0000-0000-0000-000000000001",id="00000000-0000-0000-0000-000000000002";
const env={WP_SHOT_KEY_HASH:await sha256(new TextEncoder().encode(token)),WP_LAB_GITHUB:"server-only"};
const response=(s,b)=>Response.json(b,{status:s});
function mock(priv=true){
  let created=false,assets=[],writes=0;
  const github=async(u,opt)=>{
    const path=new URL(u).pathname,method=opt.method||"GET";
    if(path.endsWith("/WutFlow-Learning"))return response(200,{private:priv});
    if(path.includes("/releases/tags/"))return created?response(200,{id:1}):response(404,{});
    if(path.endsWith("/releases")&&method==="POST"){created=true;return response(201,{id:1});}
    if(path.endsWith("/assets")&&method==="GET")return response(200,assets);
    if(u.startsWith("https://uploads.github.com/")){
      const name=new URL(u).searchParams.get("name"), bytes=new Uint8Array(await new Response(opt.body).arrayBuffer());
      const a={id:++writes,name,state:"uploaded",size:bytes.length,digest:"sha256:"+await sha256(bytes)};
      assets.push(a);return response(201,a);
    }
    if(method==="DELETE"){assets=assets.filter(a=>!path.endsWith("/"+a.id));return new Response(null,{status:204});}
    throw Error(u);
  };
  return {github,assets:()=>assets,writes:()=>writes};
}
async function call(m,ext="mp4",body="clip",key=token,digest,more={}){
  const req=new Request("https://worker/v1/wp-shots/"+session+"/0/"+id+"."+ext,{method:"PUT",headers:{
    Authorization:"Bearer "+key,"Content-Length":String(body.length),"Content-Type":ext==="mp4"?"video/mp4":"application/json",
    "X-WP-SHA256":digest||await sha256(new TextEncoder().encode(body)),...more},body});
  return wpShotRoute(req,env,{response,sha256,github:m.github});
}
test("reject unauthorized and public repos",async()=>{
  const m=mock();assert.equal((await call(m,"mp4","clip","b".repeat(48))).status,403);
  assert.equal((await call(mock(false))).status,503);assert.equal(m.writes(),0);
});
test("video before report, idempotent pair and conflict",async()=>{
  const m=mock();assert.equal((await call(m,"json","{}")).status,409);
  assert.equal((await call(m)).status,201);assert.equal((await call(m)).status,200);
  assert.equal((await call(m,"mp4","other")).status,409);
  assert.equal((await call(m,"json","{}")).status,201);assert.equal((await call(m,"json","{}")).status,200);
  assert.equal(m.writes(),2);
});
test("a matching JSON alone cannot acknowledge a missing or different video",async()=>{
  const m=mock();await call(m);
  const put=hash=>call(m,"json","{}",token,undefined,{"X-WP-Video-SHA256":hash});
  const vd=m.assets()[0].digest.slice(7);
  assert.equal((await put("f".repeat(64))).status,409);
  assert.equal((await put(vd)).status,201);
  assert.equal((await put(vd)).status,200);
  m.assets().shift();
  assert.equal((await put(vd)).status,409);
  assert.equal(m.writes(),2);
});
test("digest mismatch removes uploaded corrupt asset",async()=>{
  const m=mock();assert.equal((await call(m,"mp4","clip",token,"0".repeat(64))).status,422);assert.equal(m.assets().length,0);
});
test("review receipt prevents raw re-upload after cleanup",async()=>{
  const m=mock();await call(m);await call(m,"json","{}");
  const vd=m.assets()[0].digest.slice(7),jd=m.assets()[1].digest.slice(7);
  m.assets().splice(0,2,{id:3,name:"wp-"+id+".reviewed.json",state:"uploaded",label:vd+":"+jd});
  assert.equal((await call(m)).status,200);assert.equal((await call(m,"json","{}")).status,200);
  assert.equal(m.writes(),2);
});

test("large shots split at transport limit and report commits only after every part",async()=>{
  const m=mock(),whole=await sha256(new TextEncoder().encode("ab"));
  async function put(ext,body,more={}){
    const req=new Request("https://worker/v1/wp-shots/"+session+"/4/"+id+"."+ext,{method:"PUT",headers:{
      Authorization:"Bearer "+token,"Content-Length":String(body.length),"Content-Type":ext==="json"?"application/json":"application/octet-stream",
      "X-WP-SHA256":await sha256(new TextEncoder().encode(body)),"X-WP-Parts":"2","X-WP-Video-SHA256":whole,...more},body});
    return wpShotRoute(req,env,{response,sha256,github:m.github});
  }
  assert.equal((await put("part-0","a")).status,201);
  assert.equal((await put("json","{}")).status,409);
  assert.equal((await put("part-1","b")).status,201);
  const text=m.assets().map(a=>a.size+":"+a.digest.slice(7)).join("\n");
  const bind={"X-WP-Manifest-SHA256":await sha256(new TextEncoder().encode(text))};
  assert.equal((await put("json","{}",{"X-WP-Manifest-SHA256":"0".repeat(64)})).status,409);
  assert.equal((await put("json","{}",bind)).status,201);
  assert.equal((await put("json","{}",bind)).status,200);
  assert.equal((await put("json","{}")).status,200);
  assert.equal((await put("part-1","b")).status,200);
  assert.equal(m.writes(),3);
});
