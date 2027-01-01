import test from 'node:test';
import assert from 'node:assert/strict';
import {DatabaseSync} from 'node:sqlite';
import {readFileSync} from 'node:fs';
import {deflateSync} from 'node:zlib';
import {normalizedMask,validateShape,MAX_SHAPES,wbShapesRoute} from './wb-shapes.mjs';
import {sha256} from './worker.mjs';
const enc=new TextEncoder();
const OWNER='abcd1234-abcd-0000-0000-000000000001',OTHER='abcd1234-abcd-0000-0000-000000000002';
const TOKEN='A'.repeat(32),READ='B'.repeat(32),OTHER_TOKEN='C'.repeat(32);
function crc(buf){let c=0xffffffff;for(const b of buf){c^=b;for(let i=0;i<8;i++)c=(c>>>1)^((c&1)?0xedb88320:0)}return (c^0xffffffff)>>>0}
function chunk(tag,data){const t=Buffer.from(tag),head=Buffer.alloc(4),tail=Buffer.alloc(4);head.writeUInt32BE(data.length);tail.writeUInt32BE(crc(Buffer.concat([t,data])));return Buffer.concat([head,t,data,tail])}
function png(){const header=Buffer.alloc(13);header.writeUInt32BE(8);header.writeUInt32BE(8,4);header[8]=8;header[9]=2;
 return Buffer.concat([Buffer.from([137,80,78,71,13,10,26,10]),chunk('IHDR',header),chunk('IDAT',deflateSync(Buffer.alloc(8*25))),chunk('IEND',Buffer.alloc(0))])}
const image=png();
async function payload(mask='111/001/001',profile='example.block.test'){return {schema:1,game_id:'wb',profile,mask,status:'confirmed',crop_png:image.toString('base64'),crop_sha256:await sha256(image)}}
function database(){const d=new DatabaseSync(':memory:');d.exec(readFileSync(new URL('./wb-shapes-schema.sql',import.meta.url),'utf8'));return {d,DB:{prepare(sql){const s=d.prepare(sql);return {bind(...args){return {run:async()=>s.run(...args),first:async()=>s.get(...args),all:async()=>({results:s.all(...args)})}}}}}}}
async function env(){const data=database();return {...data,WB_KEYS:JSON.stringify({[await sha256(enc.encode(TOKEN))]:{owner:OWNER,scopes:['read','write']},[await sha256(enc.encode(READ))]:{owner:OWNER,scopes:['read']},[await sha256(enc.encode(OTHER_TOKEN))]:{owner:OTHER,scopes:['read','write']}})}}
async function call(e,path,method='GET',token=TOKEN,body,overrideId){const headers={};if(token)headers.authorization='Bearer '+token;
 if(body){headers['Content-Type']='application/json';headers['Idempotency-Key']=overrideId??await sha256(enc.encode(body.profile+'\0'+body.mask))}
 const req=new Request('https://localhost/v1/wb/'+path,{method,headers,...(body?{body:JSON.stringify(body)}:{})});
 return wbShapesRoute(req,e,{sha256,response:(status,body)=>Response.json(body,{status})})}
test('canonical geometry ignores color; rejects disconnected, padded and malformed masks',()=>{
 for(const m of ['1','11/10','111/001/001','1/1/1/1','01/10','100/010/001','001/010/100'])assert.equal(normalizedMask(m),true);
 for(const m of ['0','01','10/01','100/000/001','011/010','111111111','11/1','2','1/0'])assert.equal(normalizedMask(m),false)
});
test('only owner confirmed crop and exact hash; rejects full metadata',async()=>{
 const p=await payload();
 assert.equal((await validateShape(enc.encode(JSON.stringify(p)),sha256)).bytes,image.length);
 for(const b of [{...p,status:'pending'},{...p,score:0},{...p,crop_sha256:'0'.repeat(64)},{...p,profile:'com.android.settings'}])
   await assert.rejects(()=>validateShape(enc.encode(JSON.stringify(b)),sha256))
});
test('owner scopes, idempotent duplicate, isolated read and evidence',async()=>{
 const e=await env(),p=await payload();
 assert.equal((await call(e,'session','GET',null)).status,401);
 assert.equal((await call(e,'shapes','POST',READ,p)).status,403);
 assert.equal((await call(e,'shapes','POST',TOKEN,p,'0'.repeat(64))).status,400);
 const first=await call(e,'shapes','POST',TOKEN,p);assert.equal(first.status,200);
 const saved=await first.json();assert.equal(saved.verified,false);assert.equal(saved.status,'confirmed');
 assert.equal((await call(e,'shapes','POST',TOKEN,p)).status,200);
 assert.equal(e.d.prepare('SELECT COUNT(*) AS n FROM wb_shapes').get().n,1);
 const rows=await (await call(e,'shapes','GET',READ)).json();assert.equal(rows.items.length,1);assert.equal(rows.items[0].provenance,'owner_confirmed');
 assert.equal((await (await call(e,'shapes','GET',OTHER_TOKEN)).json()).items.length,0);
 assert.equal((await call(e,'shapes/'+saved.id+'/evidence','GET',OTHER_TOKEN)).status,404);
 const crop=await (await call(e,'shapes/'+saved.id+'/evidence','GET',READ)).json();assert.equal(crop.crop_sha256,p.crop_sha256);
 e.d.close()
});
test('quota retains original; retry still succeeds and pagination bounded',async()=>{
 const e=await env(),s=e.d.prepare('INSERT INTO wb_shapes VALUES(?,?,?,?,?,?,?,?)'),p=await payload();
 const first=await (await call(e,'shapes','POST',TOKEN,p)).json();
 for(let i=0;i<MAX_SHAPES-1;i++)s.run(OWNER,i.toString(16).padStart(64,'0'),'example.block.test','1',image.toString('base64'),p.crop_sha256,image.length,1);
 assert.equal((await call(e,'shapes','POST',TOKEN,await payload('11'))).status,429);
 assert.equal((await call(e,'shapes','POST',TOKEN,p)).status,200);
 assert.equal(e.d.prepare('SELECT COUNT(*) AS n FROM wb_shapes').get().n,MAX_SHAPES);
 const page=await(await call(e,'shapes')).json();assert.equal(page.items.length,32);assert.equal(page.next,page.items.at(-1).id);
 const next=await(await call(e,'shapes?after='+page.next)).json();assert.ok(next.items.every(r=>r.id>page.next));
 assert.equal((await call(e,'shapes/'+first.id+'/evidence')).status,200);
 e.d.close()
});
