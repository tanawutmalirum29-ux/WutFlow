// Optional synthetic browser QA; no remote service, no account data, no actual gameplay claim.
import {createServer} from 'node:http';
import {createHash} from 'node:crypto';
import {createRequire} from 'node:module';
import assert from 'node:assert/strict';
import {wbDashboardRoute} from './wb-dashboard.mjs';
const {chromium}=createRequire(import.meta.url)('playwright');
const hash=s=>createHash('sha256').update(s).digest('hex');
const crop_png='iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAFElEQVR4nGOUW9XEgA0wYRUdtBIABe8BWkXdCEoAAAAASUVORK5CYII=';
const crop_sha256=hash(Buffer.from(crop_png,'base64'));
const profile='com.example.synthetic_test';
const id=hash(profile+'\0'+'11');
const record={id,profile,mask:'11',crop_sha256,confirmed_ms:1,status:'confirmed',provenance:'owner_confirmed',verified:false};
const payload_text=JSON.stringify({source:'real',profile_id:profile,provenance:'observed_full_tray',session_id:'synthetic-only',capture_sha256:hash('synthetic capture'),capture_evidence_sha256:crop_sha256,board:'0000000000000000',masks:['11','1','1/1'],example:'SYNTHETIC TEST FIXTURE'});
const obs={id:hash(payload_text),kind:'batch',profile,received_ms:1,review_status:'candidate',verified:false,payload:JSON.parse(payload_text),payload_text};
const server=createServer(async(req,res)=>{
  try{
    const url=new URL(req.url,'http://localhost');
    const page=await wbDashboardRoute(new Request(url,{method:req.method}));
    if(page){res.writeHead(page.status,Object.fromEntries(page.headers));res.end(await page.text());return;}
    if(req.headers.authorization!=='Bearer fixture-only'){res.writeHead(403);res.end();return;}
    const json=v=>{res.writeHead(200,{'Content-Type':'application/json'});res.end(JSON.stringify(v));};
    if(url.pathname==='/v1/wb/session')return json({schema:1,owner:'fixture'});
    if(url.pathname==='/v1/wb/shapes')return json({schema:1,owner:'fixture',items:[record],next:null});
    if(url.pathname==='/v1/wb/shapes/'+id+'/evidence')return json({schema:1,id,crop_png,crop_sha256});
    if(url.pathname==='/v1/wb/observations')return json({schema:1,owner:'fixture',items:[obs],next:null});
    if(url.pathname==='/v1/wb/observations/'+obs.id+'/evidence/capture')return json({schema:1,id:obs.id,role:'capture',crop_png,crop_sha256,bytes:Buffer.from(crop_png,'base64').length,width:8,height:8,review_status:'candidate',verified:false});
    res.writeHead(404);res.end();
  }catch(e){res.writeHead(500);res.end(String(e));}
});
await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
async function assertLayout(page,viewport,stage){
  const diagnosis=await page.evaluate(()=>{
    const root=document.documentElement,w=root.clientWidth,extent=root.scrollWidth;
    const offenders=[...document.querySelectorAll('body *')].flatMap(el=>{
      const r=el.getBoundingClientRect(),style=getComputedStyle(el);
      if(style.display==='none'||r.width===0||r.height===0)return [];
      const excess=Math.max(0,r.right-w,-r.left,el.scrollWidth-el.clientWidth);
      if(excess<=1)return [];
      const parent=el.parentElement;
      return [{tag:el.tagName,id:el.id,cls:typeof el.className==='string'?el.className:'',left:Math.round(r.left),right:Math.round(r.right),width:Math.round(r.width),client:el.clientWidth,scroll:el.scrollWidth,excess:Math.round(excess),display:style.display,minWidth:style.minWidth,parentDisplay:parent?getComputedStyle(parent).display:'',parentGrid:parent?getComputedStyle(parent).gridTemplateColumns:''}];
    }).sort((a,b)=>b.excess-a.excess).slice(0,20);
    return {viewport:w,scrollWidth:extent,offenders};
  });
  assert.ok(diagnosis.scrollWidth<=diagnosis.viewport+1,'horizontal overflow at '+viewport.width+' / '+stage+': '+JSON.stringify(diagnosis));
}
let browser;
try{
  browser=await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_PATH||'/usr/bin/chromium',args:['--no-sandbox']});
  for(const viewport of [{width:1180,height:900},{width:390,height:844}]){
    const p=await browser.newPage({viewport,acceptDownloads:true}),errors=[];
    p.on('pageerror',e=>errors.push(String(e)));
    await p.goto('http://127.0.0.1:'+server.address().port+'/wb-dashboard');
    assert.equal(await p.locator('#confirmed').textContent(),'—');await assertLayout(p,viewport,'empty shell');
    await p.locator('#token').fill('fixture-only');
    await p.locator('#connect').click();
    await p.waitForFunction(()=>document.getElementById('confirmed').textContent==='1');
    await p.locator('.shape-card').first().click();
    await p.getByText('SHA-256 ตรงกับคลัง Cloudflare').waitFor();await assertLayout(p,viewport,'shape library with evidence');
    await p.locator('#load-observations').click();
    await p.waitForFunction(()=>document.getElementById('observation-count').textContent==='1');
    await p.getByText('ตรวจหลักฐานจริงและเตรียมชุดฝึก',{exact:true}).click();
    await p.locator('#review-select').selectOption(obs.id);
    await p.locator('#reviewer').fill('Synthetic QA');
    assert.equal(await p.locator('#review-accept').isDisabled(),true);
    await p.locator('#review-load').click();
    await p.waitForFunction(()=>!document.getElementById('review-accept').disabled);
    assert.equal(await p.locator('#review-evidence img').count(),1);await assertLayout(p,viewport,'raw event evidence and review');
    await p.locator('#review-accept').click();
    assert.equal(await p.locator('#review-count').textContent(),'0');
    await p.locator('#review-attest').check();
    await p.locator('#review-accept').click();
    assert.equal(await p.locator('#review-count').textContent(),'1');
    const reviewed=p.waitForEvent('download');await p.locator('#export-decisions').click();
    assert.equal((await reviewed).suggestedFilename(),'decisions.json');
    await p.locator('#paint').click();
    await p.locator('#board button').nth(0).click();
    assert.equal(await p.locator('#board .filled').count(),2);
    await p.locator('#undo').click();assert.equal(await p.locator('#board .filled').count(),0);
    const pending=p.waitForEvent('download');
    await p.locator('#export-registry').click();
    const dl=await pending;assert.equal(dl.suggestedFilename(),'registry.json');
    const trace={schema_version:1,source:'solver_search_trace',steps:[{slot:0,x:0,y:0,mask:'11',before:'0000000000000000',placed:'0000000000000003',after:'0000000000000003',cleared_rows_mask:0,cleared_cols_mask:0,removed_cells:0}],completed:1,requested_pieces:1,complete_batch:true,termination:'EXHAUSTED',visited_nodes:2,elapsed_ms:1,evaluation:3,alternatives:[],proven_no_complete_batch:false};
    await p.locator('#artifact').setInputFiles({name:'synthetic-trace.json',mimeType:'application/json',buffer:Buffer.from(JSON.stringify(trace))});
    await p.locator('#trace-nav').waitFor();
    assert.equal(await p.locator('#trace-detail .filled').count(),4);
    await assertLayout(p,viewport,'artifact search trace and training');
    await p.locator('#disconnect').click();assert.equal(await p.locator('#confirmed').textContent(),'—');
    assert.deepEqual(errors,[]);
    console.log('PASS synthetic browser workflow '+viewport.width+'x'+viewport.height);
    await p.close();
  }
}finally{await browser?.close();await new Promise(resolve=>server.close(resolve));}
