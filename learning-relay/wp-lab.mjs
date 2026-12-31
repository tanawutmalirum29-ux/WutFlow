// WP numeric data and private review have no access to video or crop routes.
// Provision a dedicated bucket and hashed, owner-scoped bearer capabilities.
const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/;
const hash = /^[0-9a-f]{64}$/;
const LIMIT = 8 * 1024 * 1024;
const enc = new TextEncoder();

async function readBody(req) {
  const reader = req.body?.getReader();
  if (!reader || Number(req.headers.get("content-length")) > LIMIT) throw Error("size");
  const chunks = [];
  let size = 0;
  try {
    while (true) {
      const {done, value} = await reader.read();
      if (done) break;
      size += value.length;
      if (size > LIMIT) { await reader.cancel(); throw Error("size"); }
      chunks.push(value);
    }
  } finally { reader.releaseLock(); }
  const data = new Uint8Array(size);
  let pos = 0;
  for (const chunk of chunks) { data.set(chunk, pos); pos += chunk.length; }
  return data;
}

function numeric(data) {
  const obj = JSON.parse(new TextDecoder("utf-8", {fatal:true}).decode(data));
  if (obj.schema !== 1 || obj.game_id !== "pool" || Object.keys(obj).length !== 3 ||
      !Array.isArray(obj.items) || !obj.items.length || obj.items.length > 256) return false;
  const seen = new Set();
  return obj.items.every(row => {
    if (!Array.isArray(row) || row.length !== 5) return false;
    const [key, group, power, speed, error] = row;
    if (typeof key !== "string" || !hash.test(key) || seen.has(key) ||
        typeof group !== "string" || !uuid.test(group)) return false;
    seen.add(key);
    return Number.isFinite(power) && power >= 0 && power <= 100 &&
        Number.isFinite(speed) && speed > 0 && speed <= 10 &&
        Number.isFinite(error) && error >= 0 && error <= 3;
  });
}

// The private repository receives only a receipt. Read the original bytes
// via the owner-scoped reviewer route. No release request or signing trigger.
async function indexProposal(env, receipt, github) {
  const repo = env.WP_LAB_REPOSITORY;
  if (!/^[A-Za-z0-9_.-]+\/WutFlow-Learning$/.test(repo) || !env.WP_LAB_GITHUB) return false;
  const base = "https://api.github.com/repos/" + repo;
  const headers = {"User-Agent":"WutFlow-WP-Review", Authorization:"Bearer " + env.WP_LAB_GITHUB,
    Accept:"application/vnd.github+json", "Content-Type":"application/json"};
  const info = await github(base, {headers, redirect:"error"});
  if (!info.ok || (await info.json()).private !== true) return false;
  const url = base + "/contents/wp-lab-review/" + receipt.id + ".json";
  const content = btoa(JSON.stringify({schema:1, game_id:"pool", id:receipt.id, sha256:receipt.sha256}));
  const existing = await github(url, {headers, redirect:"error"});
  if (existing.ok) return (await existing.json()).content?.replace(/\s/g,"") === content;
  if (existing.status !== 404) return false;
  const result = await github(url, {headers, method:"PUT", redirect:"error",
    body:JSON.stringify({message:"Queue WP review " + receipt.id, content})});
  return result.status === 201;
}

export async function wpLabRoute(req,env,{response,sha256,github=fetch}) {
  const fail = (status,error) => response(status,{error});
  if (!env.WP_LAB_BUCKET || !env.WP_LAB_KEYS) return fail(503,"lab_unconfigured");
  const token = /^Bearer ([A-Za-z0-9_-]{32,180})$/.exec(req.headers.get("authorization") || "")?.[1];
  if (!token) return fail(401,"unauthorized");
  let principal;
  try { principal = JSON.parse(env.WP_LAB_KEYS)[await sha256(enc.encode(token))]; }
  catch { return fail(503,"lab_unconfigured"); }
  if (!principal || !uuid.test(principal.owner) || !Array.isArray(principal.scopes)) return fail(403,"forbidden");
  const path = new URL(req.url).pathname;
  const owner = principal.owner;
  if (path === "/v1/wp-lab/session" && req.method === "GET")
    return response(200,{owner,scopes:principal.scopes});
  const match = /^\/v1\/wp-lab\/(numeric|backup|proposal|review)\/([a-f0-9-]+)$/.exec(path);
  if (!match || !uuid.test(match[2])) return fail(404,"route");
  const [,scope,id] = match;
  if (!principal.scopes.includes(scope)) return fail(403,"scope");
  const purpose = scope === "review" ? "proposal" : scope;
  const key = "wp/v1/"+owner+"/"+purpose+"/"+id;
  const bucket = env.WP_LAB_BUCKET;
  if (req.method === "GET" && (scope === "review" || scope === "backup")) {
    const item = await bucket.get(key);
    if (!item) return fail(404,"missing");
    return new Response(item.body,{headers:{"Cache-Control":"no-store","Content-Type":"application/zip",
      "X-WP-SHA256":item.customMetadata.sha256,"X-Content-Type-Options":"nosniff"}});
  }
  if (req.method !== "PUT" || scope === "review") return fail(405,"method");
  const digest=req.headers.get("X-WP-SHA256");
  if (req.headers.get("X-WP-Owner") !== owner || !hash.test(digest || "")) return fail(400,"metadata");
  let data;
  try {
    data=await readBody(req);
    if (await sha256(data) !== digest || (scope === "numeric" ? !numeric(data) :
        data.length<22 || data[0]!==80 || data[1]!==75 || data[2]!==3 || data[3]!==4)) return fail(400,"invalid");
  } catch { return fail(400,"invalid"); }
  try {
    const created=String(Date.now());
    const object=await bucket.put(key,data,{onlyIf:{etagDoesNotMatch:"*"},customMetadata:{sha256:digest,created}});
    const saved=object || await bucket.head(key);
    if (!saved || saved.customMetadata.sha256!==digest) return fail(409,"conflict");
    const receipt={schema:1,owner,purpose,id,sha256:digest,stored_ms:Number(saved.customMetadata.created)};
    if (purpose==="proposal" && !(await indexProposal(env,receipt,github)))
      return response(202,{...receipt,status:"QUEUED",error:"private_index_pending"});
    return response(200,{...receipt,status:"STORED"});
  } catch { return fail(503,"unavailable"); }
}
