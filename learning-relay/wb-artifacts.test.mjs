import test from 'node:test';
import assert from 'node:assert/strict';
import {DatabaseSync} from 'node:sqlite';
import {readFileSync} from 'node:fs';
import {generateKeyPairSync,sign} from 'node:crypto';
import {sha256} from './worker.mjs';
import {wbArtifactRoute} from './wb-artifacts.mjs';
const owner='abcd1234-abcd-0000-0000-000000000001',other='abcd1234-abcd-0000-0000-000000000002',profile='example.block.test';
const weights=Buffer.from(JSON.stringify({schema:1,model_type:'linear_board_features_v1',weights:{empty_cells:12,mobility_permille:2,largest_empty_rectangle:9,open_3x3_windows:3,isolated_empty_cells:-20,empty_components:-35,line_readiness:1}}));
const a='a'.repeat(64);
async function fixture(alg='ECDSA-P256-SHA256'){
 const pair=alg==='ECDSA-P256-SHA256'?generateKeyPairSync('ec',{namedCurve:'prime256v1'}):generateKeyPairSync('rsa',{modulusLength:2048});
 const manifest=Buffer.from(JSON.stringify({schema:1,kind:'wb_weights',model_type:'linear_board_features_v1',model_id:'m1',model_version:1,runtime_min:1,runtime_max:1,profile_id:profile,rule_sha256:a,registry_sha256:a,dataset_sha256:a,benchmark_sha256:a,weights_sha256:await sha256(weights),weights_bytes:weights.length,status:'production',approval_id:'owner-approval'}));
 const sig=sign('sha256',manifest,pair.privateKey);
 const d=new DatabaseSync(':memory:');d.exec(readFileSync(new URL('./wb-artifacts-schema.sql',import.meta.url),'utf8'));
 const insert=d.prepare('INSERT INTO wb_artifacts VALUES(?,?,?,?,?,?,?,?,?,?,?)');
 insert.run(owner,'models',profile,'1',manifest.toString('base64'),await sha256(manifest),sig.toString('base64'),weights.toString('base64'),await sha256(weights),'approved',1);
 d.prepare('INSERT INTO wb_artifact_pointers VALUES(?,?,?,?)').run(owner,'models',profile,'1');
 const DB={prepare(sql){const s=d.prepare(sql);return {bind(...args){return {first:async()=>s.get(...args)}}}}};
 return {d,manifest,sig,env:{DB,WB_ARTIFACT_SIGNING_ALG:alg,WB_ARTIFACT_PUBLIC_KEY_SPKI:pair.publicKey.export({type:'spki',format:'der'}).toString('base64')}};
}
const call=(e,path,principal={owner,scopes:['models_read']},method='GET')=>wbArtifactRoute(new Request('https://example.test/v1/wb/models/'+profile+'/'+path,{method}),e.env,principal,{sha256,response:(status,body)=>Response.json(body,{status})});
test('actual ECDSA DER exact signed version, owner isolation, immutable bytes',async()=>{
 const e=await fixture();const latest=await call(e,'latest');assert.equal(latest.status,200);assert.equal(await latest.text(),'1');
 const m=await call(e,'1/manifest.json');assert.deepEqual(Buffer.from(await m.arrayBuffer()),e.manifest);
 const s=await call(e,'1/manifest.sig');assert.deepEqual(Buffer.from(await s.arrayBuffer()),e.sig);
 const w=await call(e,'1/weights.json');assert.deepEqual(Buffer.from(await w.arrayBuffer()),weights);
 assert.equal((await call(e,'1/weights.json',{owner:other,scopes:['models_read']})).status,404);
 assert.equal((await call(e,'1/weights.json',{owner,scopes:['read']})).status,403);
 assert.equal((await call(e,'latest/manifest.json')).status,400);
 assert.equal((await call(e,'1/weights.json',{owner,scopes:['models_read']},'PUT')).status,404);
 assert.throws(()=>e.d.exec("UPDATE wb_artifacts SET weights_b64='broken'"));
 e.d.exec("UPDATE wb_artifacts SET status='candidate'");assert.equal((await call(e,'latest')).status,404);
 e.d.close();
});
test('RSA supported; missing or wrong trusted public key cannot serve',async()=>{
 const e=await fixture('RSA-SHA256');assert.equal((await call(e,'latest')).status,200);
 delete e.env.WB_ARTIFACT_PUBLIC_KEY_SPKI;assert.equal((await call(e,'latest')).status,503);
 const wrong=generateKeyPairSync('rsa',{modulusLength:2048});e.env.WB_ARTIFACT_PUBLIC_KEY_SPKI=wrong.publicKey.export({type:'spki',format:'der'}).toString('base64');
 assert.equal((await call(e,'1/manifest.json')).status,503);e.d.close();
});

test('signed verified dataset pointer and immutable SHA version',async()=>{
 const e=await fixture(),pair=generateKeyPairSync('ec',{namedCurve:'prime256v1'});
 e.env.WB_ARTIFACT_PUBLIC_KEY_SPKI=pair.publicKey.export({type:'spki',format:'der'}).toString('base64');
 const digest='b'.repeat(64),manifest=Buffer.from(JSON.stringify({schema:1,profile_id:profile,validation_status:'verified',dataset_sha256:digest}));
 const sig=sign('sha256',manifest,pair.privateKey);
 e.d.prepare('INSERT INTO wb_artifacts VALUES(?,?,?,?,?,?,?,?,?,?,?)').run(owner,'datasets',profile,digest,manifest.toString('base64'),await sha256(manifest),sig.toString('base64'),null,null,'approved',1);
 e.d.prepare('INSERT INTO wb_artifact_pointers VALUES(?,?,?,?)').run(owner,'datasets',profile,digest);
 const route=path=>wbArtifactRoute(new Request('https://example.test/v1/wb/datasets/'+profile+'/'+path),e.env,{owner,scopes:['datasets_read']},{sha256,response:(status,body)=>Response.json(body,{status})});
 const latest=await route('latest');assert.equal(latest.status,200);assert.equal(await latest.text(),digest);
 const exact=await route(digest+'/manifest.json');assert.equal(exact.status,200);assert.deepEqual(Buffer.from(await exact.arrayBuffer()),manifest);
 assert.equal((await route(digest+'/weights.json')).status,404);
 e.d.close();
});
