import {test} from "node:test";
import assert from "node:assert/strict";
import worker, {sha256} from "./worker.mjs";
import {wpLabRoute} from "./wp-lab.mjs";

const encode=s=>new TextEncoder().encode(s);
const response=(status,body)=>Response.json(body,{status});
async function setup() {
  const owner=crypto.randomUUID(), other=crypto.randomUUID();
  const token=crypto.randomUUID(), token2=crypto.randomUUID(), reviewer=crypto.randomUUID();
  const id=crypto.randomUUID();
  const objects=new Map();
  const grants={
    [await sha256(encode(token))]:{owner,scopes:["backup","proposal","numeric"]},
    [await sha256(encode(token2))]:{owner:other,scopes:["backup"]},
    [await sha256(encode(reviewer))]:{owner,scopes:["review"]}
  };
  const bucket={
    async put(key,body,opts) {
      assert.equal(opts.onlyIf.etagDoesNotMatch,"*");
      if (objects.has(key)) return null;
      const row={customMetadata:opts.customMetadata,body};
      objects.set(key,row);
      return row;
    },
    async head(key) { return objects.get(key); },
    async get(key) { return objects.get(key); }
  };
  const env={WP_LAB_KEYS:JSON.stringify(grants),WP_LAB_BUCKET:bucket};
  async function call(scope,{method="PUT",data=Uint8Array.from([80,75,3,4,...Array(22).fill(1)]),
      who=token,hash,github}={}) {
    const req=new Request("https://unit.invalid/v1/wp-lab/"+scope+"/"+id,{method,
      headers:{Authorization:"Bearer "+who,"X-WP-Owner":owner,"X-WP-SHA256":hash||await sha256(data)},
      body:method==="PUT"?data:undefined});
    return github ? wpLabRoute(req,env,{response,sha256,github}) : worker.fetch(req,env);
  }
  return {call,env,objects,owner,other,token,token2,reviewer,id};
}

test("WP backup retry after a lost receipt stays immutable and private",async()=>{
  const {call,objects,token2,reviewer}=await setup();
  const first=await (await call("backup")).json();
  assert.equal(first.status,"STORED");
  assert.deepEqual(await (await call("backup")).json(),first);
  assert.equal(objects.size,1);
  assert.equal((await call("backup",{method:"GET",who:token2})).status,404);
  assert.equal((await call("backup",{method:"GET",who:reviewer})).status,403);
  const restored=await call("backup",{method:"GET"});
  assert.equal(await sha256(new Uint8Array(await restored.arrayBuffer())),first.sha256);
  assert.equal((await call("backup",{data:Uint8Array.from([80,75,3,4,...Array(23).fill(2)])})).status,409);
});
test("WP rejects revoked capabilities, non-numeric rows and incorrect hashes",async()=>{
  const {call,objects,env}=await setup();
  assert.equal((await call("backup",{hash:"0".repeat(64)})).status,400);
  assert.equal((await call("numeric",{data:encode('{"image":"not allowed"}')})).status,400);
  const row=["b".repeat(64),crypto.randomUUID(),52,1.2,.03];
  const batch=items=>encode(JSON.stringify({schema:1,game_id:"pool",items}));
  assert.equal((await call("numeric",{data:batch([row,row])})).status,400);
  assert.equal((await call("numeric",{data:batch([row])})).status,200);
  assert.equal((await call("numeric",{method:"GET"})).status,405);
  env.WP_LAB_KEYS="{}";
  assert.equal((await call("backup")).status,403);
  assert.equal(objects.size,1);
});
test("Proposal distinguishes private index from storage and permits lookup by reviewer only",async()=>{
  const {call,env,reviewer,id,objects}=await setup();
  assert.equal((await call("proposal")).status,202);
  env.WP_LAB_REPOSITORY="example/WutFlow-Learning";
  env.WP_LAB_GITHUB="test-only";
  let content, writes=0;
  const github=async(url,init)=>{
    if (!url.includes("/contents/")) return response(200,{private:true});
    assert.ok(url.endsWith("/wp-lab-review/"+id+".json"));
    if (init.method==="PUT") {
      writes++;
      content=JSON.parse(init.body).content;
      assert.deepEqual(Object.keys(JSON.parse(atob(content))).sort(),["game_id","id","schema","sha256"]);
      return response(201,{});
    }
    return content?response(200,{content}):response(404,{});
  };
  const status=await (await call("proposal",{github})).json();
  assert.equal(status.status,"STORED");
  assert.deepEqual(await (await call("proposal",{github})).json(),status);
  assert.equal(writes,1);
  assert.equal(objects.size,1);
  assert.equal((await call("review",{method:"GET"})).status,403);
  assert.equal((await call("review",{method:"GET",who:reviewer})).status,200);
  assert.equal((await call("review",{who:reviewer})).status,405);
});
test("No GitHub writes for a public repository or missing owner configuration",async()=>{
  const {call,env}=await setup();
  env.WP_LAB_REPOSITORY="example/WutFlow-Learning";
  env.WP_LAB_GITHUB="test-only";
  const github=async(url,init)=>{ assert.equal(init.method,undefined);return response(200,{private:false}); };
  assert.equal((await call("proposal",{github})).status,202);
  delete env.WP_LAB_BUCKET;
  assert.equal((await call("backup")).status,503);
});
