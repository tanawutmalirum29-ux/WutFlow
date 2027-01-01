import test from 'node:test';
import assert from 'node:assert/strict';
import {DatabaseSync} from 'node:sqlite';
import {readFileSync} from 'node:fs';
import {deflateSync} from 'node:zlib';
import {sha256} from './worker.mjs';
import {wbShapesRoute} from './wb-shapes.mjs';
import {validateEvidencePng} from './wb-observation-evidence.mjs';
const owner='abcd1234-abcd-0000-0000-000000000001',other='abcd1234-abcd-0000-0000-000000000002',token='T'.repeat(32),read='R'.repeat(32),otherToken='O'.repeat(32),profile='example.block.test';
const enc=new TextEncoder(),a='a'.repeat(64),b='b'.repeat(64);
function crc(buf){let c=0xffffffff;for(const b of buf){c^=b;for(let i=0;i<8;i++)c=(c>>>1)^((c&1)?0xedb88320:0)}return (c^0xffffffff)>>>0}
function chunk(tag,data){const t=Buffer.from(tag),head=Buffer.alloc(4),tail=Buffer.alloc(4);head.writeUInt32BE(data.length);tail.writeUInt32BE(crc(Buffer.concat([t,data])));return Buffer.concat([head,t,data,tail])}
function png(extra=null){const header=Buffer.alloc(13);header.writeUInt32BE(8);header.writeUInt32BE(8,4);header[8]=8;header[9]=2;
 return Buffer.concat([Buffer.from([137,80,78,71,13,10,26,10]),chunk('IHDR',header),...(extra?[extra]:[]),chunk('IDAT',deflateSync(Buffer.alloc(8*25))),chunk('IEND',Buffer.alloc(0))])}
async function fixture(){const d=new DatabaseSync(':memory:');for(const name of ['wb-observations-schema.sql','wb-observation-evidence-schema.sql'])d.exec(readFileSync(new URL('./'+name,import.meta.url),'utf8'));
 const DB={prepare(sql){const s=d.prepare(sql);return {bind(...args){return {run:async()=>s.run(...args),first:async()=>s.get(...args),all:async()=>({results:s.all(...args)})}}}}};
 return {d,DB,WB_KEYS:JSON.stringify({[await sha256(enc.encode(token))]:{owner,scopes:['observations_read','observations_write']},[await sha256(enc.encode(read))]:{owner,scopes:['observations_read']},[await sha256(enc.encode(otherToken))]:{owner:other,scopes:['observations_read','observations_write']}})};
}
const image=png();
const common={schema:1,game_id:'wb',source:'real',review_status:'needs_validation',session_id:'session',profile_id:profile,game_package:profile,geometry_sha256:a};
async function batch(ref=true){return {...common,provenance:'observed_full_tray',sequence:0,continuity:false,board:'0000000000000000',masks:['1','11','1/1'],capture_sha256:b,stamp_ms:1000,...(ref?{capture_evidence_sha256:await sha256(image)}:{})}}
async function call(e,path,{method='GET',bearer=token,body,type='application/json',id}={}){
 const headers={authorization:'Bearer '+bearer};
 if(body){headers['Content-Type']=type;headers['Idempotency-Key']=id??await sha256(typeof body==='string'?enc.encode(body):body)}
 const req=new Request('https://example.test/v1/wb/observations'+path,{method,headers,...(body?{body}:{})});
 return wbShapesRoute(req,e,{sha256,response:(status,obj)=>Response.json(obj,{status})});
}
test('strict PNG checksum, metadata rejection, no trailing bytes',()=>{
 assert.deepEqual(validateEvidencePng(image),{width:8,height:8});
 const corrupted=Buffer.from(image);corrupted[corrupted.length-5]^=1;assert.throws(()=>validateEvidencePng(corrupted));
 assert.throws(()=>validateEvidencePng(png(chunk('tEXt',Buffer.from('private')))));
 assert.throws(()=>validateEvidencePng(Buffer.concat([image,Buffer.from('tail')])));
});
test('crop immutable exact hash owner-bound, only reference role, legacy record not relabeled',async()=>{
 const e=await fixture(),record=await batch();
 const parent=await(await call(e,'',{method:'POST',body:JSON.stringify(record)})).json(),path='/'+parent.id+'/evidence/capture';
 assert.equal((await call(e,path)).status,404);
 assert.equal((await call(e,path,{method:'POST',bearer:read,body:image,type:'image/png'})).status,403);
 assert.equal((await call(e,path,{method:'POST',bearer:otherToken,body:image,type:'image/png'})).status,404);
 assert.equal((await call(e,'/'+parent.id+'/evidence/before',{method:'POST',body:image,type:'image/png'})).status,404);
 assert.equal((await call(e,path,{method:'POST',body:image,type:'image/png',id:a})).status,400);
 const saved=await call(e,path,{method:'POST',body:image,type:'image/png'});assert.equal(saved.status,200);
 assert.equal((await saved.json()).verified,false);
 assert.equal((await call(e,path,{method:'POST',body:image,type:'image/png'})).status,200);
 assert.equal(e.d.prepare('SELECT COUNT(*) AS n FROM wb_observation_evidence').get().n,1);
 assert.equal((await call(e,path,{bearer:otherToken})).status,404);
 const got=await(await call(e,path,{bearer:read})).json();assert.equal(got.crop_sha256,await sha256(image));assert.deepEqual(Buffer.from(got.crop_png,'base64'),image);
 const legacy=await(await call(e,'',{method:'POST',body:JSON.stringify(await batch(false))})).json();
 assert.equal((await call(e,'/'+legacy.id+'/evidence/capture',{method:'POST',body:image,type:'image/png'})).status,404);e.d.close();
});
test('1024 part cap preserves already stored crop and blocks new until space',async()=>{
 const e=await fixture(),record=await batch(),parent=await(await call(e,'',{method:'POST',body:JSON.stringify(record)})).json();
 const path='/'+parent.id+'/evidence/capture';assert.equal((await call(e,path,{method:'POST',body:image,type:'image/png'})).status,200);
 const s=e.d.prepare('INSERT INTO wb_observation_evidence VALUES(?,?,?,?,?,?,?,?,?)');
 e.d.exec('BEGIN');for(let i=0;i<1023;i++)s.run(owner,i.toString(16).padStart(64,'0'),'capture',image.toString('base64'),record.capture_evidence_sha256,image.length,8,8,1);e.d.exec('COMMIT');
 const next=await(await call(e,'',{method:'POST',body:JSON.stringify({...record,sequence:1})})).json();
 assert.equal((await call(e,'/'+next.id+'/evidence/capture',{method:'POST',body:image,type:'image/png'})).status,429);
 assert.equal((await call(e,path,{method:'POST',body:image,type:'image/png'})).status,200);
 assert.equal(e.d.prepare('SELECT used FROM wb_observation_evidence_counts WHERE owner=?').get(owner).used,1024);e.d.close()
});
test('partial evidence pair rejected; explicit discrepancy has no guessed action',async()=>{
 const e=await fixture(),pngHash=await sha256(image),base={...common,provenance:'observed_transition_discrepancy',before:'0000000000000000',after:'0000000000000000',before_tray:['11',null,null],after_tray:[null,null,null],before_capture_sha256:a,after_capture_sha256:b,before_stamp_ms:1000,after_stamp_ms:2000,slot:0,mask:'11',refill_observed:false,reason:'no_rule_match'};
 assert.equal((await call(e,'',{method:'POST',body:JSON.stringify({...base,before_evidence_sha256:pngHash})})).status,400);
 const result=await call(e,'',{method:'POST',body:JSON.stringify({...base,before_evidence_sha256:pngHash,after_evidence_sha256:pngHash})});assert.equal(result.status,200);
 assert.equal((await result.json()).kind,'discrepancy');
 assert.equal((await call(e,'',{method:'POST',body:JSON.stringify({...base,reason:'ambiguous_placement'})})).status,400);e.d.close()
});

test('snapshot exact original crop uploads once and reads privately',async()=>{
 const e=await fixture(),digest=await sha256(image),snap={...common,provenance:'observed_tray_snapshot',sequence:0,masks:['01/10',null,'1'],capture_sha256:digest,capture_evidence_sha256:digest,stamp_ms:1000};
 const result=await call(e,'',{method:'POST',body:JSON.stringify(snap)});assert.equal(result.status,200);const p=await result.json(),path='/'+p.id+'/evidence/capture';
 assert.equal((await call(e,path,{method:'POST',body:image,type:'image/png'})).status,200);
 assert.equal((await call(e,path,{method:'POST',body:image,type:'image/png'})).status,200);
 assert.equal((await call(e,path,{bearer:otherToken})).status,404);
 const got=await(await call(e,path,{bearer:read})).json();assert.equal(got.crop_sha256,digest);assert.equal(got.verified,false);e.d.close();
});
